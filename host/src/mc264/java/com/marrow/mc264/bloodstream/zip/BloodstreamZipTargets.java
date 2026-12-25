package com.marrow.mc264.bloodstream.zip;

import com.marrow.hostcore.BszpBundle;
import com.marrow.mc264.RenderpearlWorldBridge;
import com.marrow.mc264.metal.MetalBackend;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.ShaderCompileException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * Owns all offscreen Renderpearl textures, ping-pong {@code colortex0..15}, hazard-free scratch
 * mipmap chains, {@code depthtex0..2}, {@code shadowtex0..1}, {@code shadowcolor0..1},
 * {@code noisetex}, embedded PNG custom textures, {@code marrow_BlockIdLut}, samplers, cached
 * {@link RenderPassLayout}s, and helper pipelines (2x2 box mipmap downsample, depth invert, blit).
 */
public final class BloodstreamZipTargets implements AutoCloseable {
    public static final int COLORTEX_COUNT = BszpBundle.COLORTEX_COUNT;
    public static final int SHADOWCOLOR_COUNT = BszpBundle.SHADOWCOLOR_COUNT;

    static final Vector4fc CLEAR_SHADOW_COLOR = new Vector4f(1.0f, 1.0f, 1.0f, 0.0f);
    private static final int RT_ALL = GpuTexture.USAGE_RENDER_ATTACHMENT
        | GpuTexture.USAGE_TEXTURE_BINDING
        | GpuTexture.USAGE_COPY_SRC
        | GpuTexture.USAGE_COPY_DST;
    private static final int STATIC_TEX = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;
    private static final int MAX_LUT_DIM = 1024;
    /** Hard aggregate VRAM cap for {@code colortex0..15} (ping-pong pairs plus mip scratch). */
    public static final long MAX_COLORTEX_VRAM_BYTES = 2L * 1024L * 1024L * 1024L;

    @SuppressWarnings("deprecation")
    static final Identifier BLOCKS_ATLAS = TextureAtlas.LOCATION_BLOCKS;

    // Minimal GLSL 450 helper shaders (compiled via BloodstreamShaderc and cached on disk).
    static final String FULLSCREEN_HELPER_VERT = """
        #version 450
        layout(location = 0) out vec2 vUv;
        void main() {
            vec2 p = vec2(float((gl_VertexIndex & 1) * 2), float(gl_VertexIndex & 2));
            vUv = p;
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }
        """;

    static final String MIP_DOWN_FRAG = """
        #version 450
        layout(set = 0, binding = 0) uniform sampler2D uSrc;
        layout(location = 0) in vec2 vUv;
        layout(location = 0) out vec4 oColor;
        void main() {
            ivec2 sz = max(textureSize(uSrc, 0), ivec2(1));
            ivec2 base = ivec2(gl_FragCoord.xy) * 2;
            ivec2 hi = sz - ivec2(1);
            vec4 c00 = texelFetch(uSrc, clamp(base, ivec2(0), hi), 0);
            vec4 c10 = texelFetch(uSrc, clamp(base + ivec2(1, 0), ivec2(0), hi), 0);
            vec4 c01 = texelFetch(uSrc, clamp(base + ivec2(0, 1), ivec2(0), hi), 0);
            vec4 c11 = texelFetch(uSrc, clamp(base + ivec2(1, 1), ivec2(0), hi), 0);
            oColor = (c00 + c10 + c01 + c11) * 0.25;
        }
        """;

    static final String DEPTH_INVERT_FRAG = """
        #version 450
        layout(set = 0, binding = 0) uniform sampler2D uSrc;
        layout(location = 0) in vec2 vUv;
        void main() {
            float d = clamp(textureLod(uSrc, vUv, 0.0).r, 0.0, 1.0);
            gl_FragDepth = 1.0 - d;
        }
        """;

    static final String BLIT_FRAG = """
        #version 450
        layout(set = 0, binding = 0) uniform sampler2D uSrc;
        layout(location = 0) in vec2 vUv;
        layout(location = 0) out vec4 oColor;
        void main() {
            oColor = textureLod(uSrc, vUv, 0.0);
        }
        """;

    private static final String[] SPRITE_SUFFIXES = {
        "_side_overlay", "_front_on", "_top_lit", "_log_lit", "_still", "_flow", "_overlay",
        "_side", "_top", "_bottom", "_front", "_back", "_end", "_inner", "_outer", "_plant",
        "_lit", "_on", "_off", "_open", "_moist", "_snow", "_fire", "_log", "_upper", "_lower",
        "_stem", "_attached", "_corner", "_post", "_cap", "_tip", "_base", "_frustum", "_middle",
        "_merge", "_stage0", "_stage1", "_stage2", "_stage3", "_stage4", "_stage5", "_stage6",
        "_stage7", "_stage_0", "_stage_1", "_stage_2", "_stage_3", "_stage_4", "_stage_5",
        "_stage_6", "_stage_7", "_0", "_1", "_2", "_3"
    };

    /** Key for cached single-subpass {@link RenderPassLayout}s. */
    public record LayoutKey(List<GpuFormat> colors, GpuFormat depth) {
        public LayoutKey {
            colors = List.copyOf(colors);
        }
    }

    /** Bound custom PNG texture view + sampler. */
    record CustomTexBinding(GpuTextureView view, GpuSampler sampler) {}

    private record SpriteRect(String ns, String path, float u0, float v0, float u1, float v1) {}
    private record AtlasSnapshot(int width, int height, SpriteRect[] sprites, long seq) {}

    // Samplers.
    GpuSampler nearestClamp;
    GpuSampler linearClamp;
    GpuSampler nearestRepeat;
    GpuSampler linearRepeat;

    // 1x1 sentinel dummy textures.
    private GpuTexture whiteTex, blackTex, flatNormalTex, depthOneTex, zeroSintTex, zeroUintTex;
    GpuTextureView whiteView, blackView, flatNormalView, depthOneView, zeroSintView, zeroUintView;

    // Pack configuration.
    private BszpBundle activeBundle;
    private int usedColortexMask;
    private int gbufferAttachedMask;
    private final GpuFormat[] colortexFmt = new GpuFormat[COLORTEX_COUNT];
    private final boolean[] colortexClear = new boolean[COLORTEX_COUNT];
    private final boolean[] colortexMipmap = new boolean[COLORTEX_COUNT];
    private final Vector4f[] colortexClearColor = new Vector4f[COLORTEX_COUNT];
    private final BszpBundle.BufferSize[] colortexSizeSpec = new BszpBundle.BufferSize[COLORTEX_COUNT];
    private final GpuFormat[] shadowcolorFmt = new GpuFormat[SHADOWCOLOR_COUNT];
    private boolean hasShadow;
    private boolean hasShadowComp;
    private int wantShadowRes = 1024;
    private int wantNoiseRes = 256;

    // Viewport-dependent ping-pong colortex0..15.
    int width;
    int height;
    private final int[] ctW = new int[COLORTEX_COUNT];
    private final int[] ctH = new int[COLORTEX_COUNT];
    private final int[] ctMips = new int[COLORTEX_COUNT];
    private final GpuTexture[][] ctTex = new GpuTexture[COLORTEX_COUNT][2];
    private final GpuTextureView[][] ctSampleView = new GpuTextureView[COLORTEX_COUNT][2];
    private final GpuTextureView[][][] ctMipView = new GpuTextureView[COLORTEX_COUNT][2][];
    private final GpuTexture[] ctScratchTex = new GpuTexture[COLORTEX_COUNT];
    private final GpuTextureView[][] ctScratchMipView = new GpuTextureView[COLORTEX_COUNT][];
    private final boolean[][] ctMipDirty = new boolean[COLORTEX_COUNT][2];
    final int[] readIdx = new int[COLORTEX_COUNT];

    // Depth textures (D32_FLOAT, forward-Z [0..1], cleared to 1.0).
    GpuTexture depthTex0, depthTex1, depthTex2;
    GpuTextureView depthView0, depthView1, depthView2;

    // Shadow textures (D32_FLOAT cleared to 1.0 + ping-pong shadowcolor0..1).
    int shadowRes;
    GpuTexture shadowTex0, shadowTex1;
    GpuTextureView shadowView0, shadowView1;
    private final GpuTexture[][] scTex = new GpuTexture[SHADOWCOLOR_COUNT][2];
    private final GpuTextureView[][] scView = new GpuTextureView[SHADOWCOLOR_COUNT][2];
    final int[] scReadIdx = new int[SHADOWCOLOR_COUNT];
    private final PendingClears pendingClears = new PendingClears();

    // Noise & custom PNG textures (per-bundle, uploaded lazily on first frame with an encoder).
    private boolean packTexturesReady;
    private GpuTexture procNoiseTex;
    private GpuTextureView procNoiseView;
    private GpuTextureView noiseView;
    private GpuSampler noiseSampler;
    private final List<GpuTexture> ownedCustomTex = new ArrayList<>();
    private final List<GpuTextureView> ownedCustomViews = new ArrayList<>();
    private final Map<String, CustomTexBinding> customTexMap = new HashMap<>();

    // Block-ID LUT (marrow_BlockIdLut, RGBA8_UNORM).
    private volatile AtlasSnapshot atlasSnapshot;
    private long nextAtlasSeq;
    private long uploadedAtlasSeq = -1L;
    private long bundleSeq;
    private long uploadedBundleSeq = -1L;
    private int atlasW = 1024;
    private int atlasH = 1024;
    private int lutW;
    private int lutH;
    private GpuTexture blockIdLutTex;
    private GpuTextureView blockIdLutView;

    // Cached layouts & helper pipelines.
    private final Map<LayoutKey, RenderPassLayout> layoutCache = new HashMap<>();
    private final EnumMap<GpuFormat, CompiledRenderPipeline> mipDownPipes = new EnumMap<>(GpuFormat.class);
    private final EnumMap<GpuFormat, CompiledRenderPipeline> blitPipes = new EnumMap<>(GpuFormat.class);
    private CompiledRenderPipeline depthInvertPipe;
    private RenderPassLayout depthOnlyLayout;
    private byte[] helperVertSpv;
    private byte[] mipDownFragSpv;
    private byte[] depthInvertFragSpv;
    private byte[] blitFragSpv;
    private Path helperCacheDir;
    private BloodstreamShaderc.TargetEnv helperEnv = BloodstreamShaderc.TargetEnv.VULKAN_1_0;

    /**
     * Zero-allocation bitmask tracker for lazy per-frame {@code LoadOp.CLEAR} folding across
     * {@code colortex0..15} (both ping-pong sides), {@code shadowcolor0..1}, {@code depthtex0..2},
     * and {@code shadowtex0..1}. Kept standalone so unit tests can exercise every transition
     * without a live {@link GpuDevice}.
     */
    public static final class PendingClears {
        private final int[] ct = new int[2];
        private final int[] sc = new int[2];
        private int depth;
        private int shadow;

        /** Clears all pending-clear bits. */
        public void resetAll() {
            resetViewport();
            resetShadow();
        }

        /** Clears pending-clear bits for viewport-sized {@code colortex} and {@code depthtex} buffers. */
        public void resetViewport() {
            ct[0] = 0;
            ct[1] = 0;
            depth = 0;
        }

        /** Clears pending-clear bits for {@code shadowtex} and {@code shadowcolor} buffers. */
        public void resetShadow() {
            sc[0] = 0;
            sc[1] = 0;
            shadow = 0;
        }

        /** Arms per-frame pending clears for the active read sides of all clear-enabled targets. */
        public void beginFrame(
            int ctClearMask,
            int[] ctReadIdx,
            boolean clearDepth1,
            boolean clearDepth2,
            boolean hasShadow,
            boolean clearShadow1,
            int scAllocMask,
            int[] scReadIdx
        ) {
            ct[0] = 0;
            ct[1] = 0;
            int m = ctClearMask & ((1 << COLORTEX_COUNT) - 1);
            while (m != 0) {
                int c = Integer.numberOfTrailingZeros(m);
                m &= m - 1;
                ct[ctReadIdx[c] & 1] |= 1 << c;
            }
            depth = 1 | (clearDepth1 ? 2 : 0) | (clearDepth2 ? 4 : 0);
            sc[0] = 0;
            sc[1] = 0;
            if (hasShadow) {
                shadow = 1 | (clearShadow1 ? 2 : 0);
                for (int i = 0; i < SHADOWCOLOR_COUNT; i++) {
                    if ((scAllocMask & (1 << i)) != 0) {
                        sc[scReadIdx[i] & 1] |= 1 << i;
                    }
                }
            } else {
                shadow = 0;
            }
        }

        public boolean isColortex(int c, int side) { return (ct[side & 1] & (1 << c)) != 0; }
        public void markColortex(int c, int side) { ct[side & 1] |= 1 << c; }
        public void dropColortex(int c, int side) { ct[side & 1] &= ~(1 << c); }

        public boolean consumeColortex(int c, int side) {
            int s = side & 1;
            int bit = 1 << c;
            if ((ct[s] & bit) == 0) return false;
            ct[s] &= ~bit;
            return true;
        }

        public boolean isShadowcolor(int si, int side) { return (sc[side & 1] & (1 << si)) != 0; }
        public void dropShadowcolor(int si, int side) { sc[side & 1] &= ~(1 << si); }

        public boolean consumeShadowcolor(int si, int side) {
            int s = side & 1;
            int bit = 1 << si;
            if ((sc[s] & bit) == 0) return false;
            sc[s] &= ~bit;
            return true;
        }

        public boolean isDepth(int idx) { return (depth & (1 << idx)) != 0; }
        public void dropDepth(int idx) { depth &= ~(1 << idx); }

        public boolean consumeDepth(int idx) {
            int bit = 1 << idx;
            if ((depth & bit) == 0) return false;
            depth &= ~bit;
            return true;
        }

        public boolean isShadow(int idx) { return (shadow & (1 << idx)) != 0; }
        public void dropShadow(int idx) { shadow &= ~(1 << idx); }

        public boolean consumeShadow(int idx) {
            int bit = 1 << idx;
            if ((shadow & bit) == 0) return false;
            shadow &= ~bit;
            return true;
        }

        /**
         * Updates state for a full mip-0 copy of {@code colortex[c]} from {@code srcSide} to
         * {@code dstSide}. Returns {@code true} when the GPU copy must execute, or {@code false}
         * when {@code srcSide} is still pending clear (propagating the pending clear to
         * {@code dstSide} so {@code srcSide} can still fold {@code LoadOp.CLEAR}).
         */
        public boolean onCopyColortexMip0(int c, int srcSide, int dstSide) {
            if (isColortex(c, srcSide)) {
                markColortex(c, dstSide);
                return false;
            }
            dropColortex(c, dstSide);
            return true;
        }

        /**
         * Updates state for a full copy of {@code depthtex0} to {@code depthtex[dstIdx]} (1 or 2).
         * Returns {@code true} when the GPU copy must execute, or {@code false} when
         * {@code depthtex0} is still pending clear to {@code 1.0}.
         */
        public boolean onCopyDepth0To(int dstIdx) {
            if (isDepth(0)) {
                depth |= 1 << dstIdx;
                return false;
            }
            dropDepth(dstIdx);
            return true;
        }

        /**
         * Updates state for a full copy of {@code shadowtex0} to {@code shadowtex1}.
         * Returns {@code true} when the GPU copy must execute, or {@code false} when
         * {@code shadowtex0} is still pending clear to {@code 1.0}.
         */
        public boolean onCopyShadow0To1() {
            if (isShadow(0)) {
                shadow |= 2;
                return false;
            }
            dropShadow(1);
            return true;
        }

        /** Remaps {@code depthtex0} (bit 0) to {@code depthtex1} (bit 1) when {@code depthtex0} is attached. */
        public static int resolveSampledDepthMask(int sampledDepthMask, boolean attachedDepth0) {
            if (attachedDepth0 && (sampledDepthMask & 1) != 0) {
                return (sampledDepthMask & ~1) | 2;
            }
            return sampledDepthMask;
        }

        /** Remaps {@code shadowtex0} (bit 0) to {@code shadowtex1} (bit 1) when {@code shadowtex0} is attached. */
        public static int resolveSampledShadowMask(int sampledShadowMask, boolean attachedShadow0) {
            if (attachedShadow0 && (sampledShadowMask & 1) != 0) {
                return (sampledShadowMask & ~1) | 2;
            }
            return sampledShadowMask;
        }

        /** Resolves the effective sampled ping-pong side for {@code colortex[c]}. */
        public static int resolveSampledColortexSide(
            int c, int[] sampleSide, int attachedCtMask, int[] attachedCtSide
        ) {
            int side = sampleSide[c] & 1;
            if ((attachedCtMask & (1 << c)) != 0 && side == (attachedCtSide[c] & 1)) {
                side ^= 1;
            }
            return side;
        }

        /**
         * Resolves the effective sampled ping-pong side for {@code shadowcolor[si]}, or {@code -1}
         * when both sides alias a single attached texture (the caller binds a dummy texture).
         */
        public static int resolveSampledShadowcolorSide(
            int si, int[] scReadIdx, int attachedScMask, int[] attachedScSide, boolean aliasedSides
        ) {
            int side = scReadIdx[si] & 1;
            if ((attachedScMask & (1 << si)) != 0 && side == (attachedScSide[si] & 1)) {
                if (aliasedSides) return -1;
                side ^= 1;
            }
            return side;
        }
    }

    public BloodstreamZipTargets() {
        for (int i = 0; i < COLORTEX_COUNT; i++) {
            colortexFmt[i] = GpuFormat.RGBA8_UNORM;
            colortexClearColor[i] = new Vector4f();
            colortexSizeSpec[i] = BszpBundle.BufferSize.FULL;
        }
        shadowcolorFmt[0] = GpuFormat.RGBA8_UNORM;
        shadowcolorFmt[1] = GpuFormat.RGBA8_UNORM;
    }

    /** Configures target formats/sizes/masks for a newly loaded {@link BszpBundle}. */
    void configureBundle(
        BszpBundle bundle,
        int usedColortexMask,
        int gbufferAttachedMask,
        Path cacheDir,
        BloodstreamShaderc.TargetEnv env
    ) {
        closeViewportTargets();
        closeShadowTargets();
        closePackTextures();
        this.activeBundle = bundle;
        this.helperCacheDir = cacheDir;
        this.helperEnv = env;
        this.bundleSeq++;
        this.usedColortexMask = usedColortexMask | 1; // always keep colortex0
        this.gbufferAttachedMask = gbufferAttachedMask;

        BszpBundle.Header h = bundle.header();
        for (int i = 0; i < COLORTEX_COUNT; i++) {
            GpuFormat fmt = mapGlFormat(h.colortexFormat(i));
            colortexFmt[i] = fmt;
            colortexClear[i] = h.isColortexCleared(i);
            colortexMipmap[i] = h.isColortexMipmapped(i) && !isIntegerFormat(fmt);
            colortexClearColor[i].set(
                h.colortexClearColor(i, 0),
                h.colortexClearColor(i, 1),
                h.colortexClearColor(i, 2),
                h.colortexClearColor(i, 3));
            colortexSizeSpec[i] = h.colortexSize(i);
            readIdx[i] = 0;
        }
        shadowcolorFmt[0] = mapGlFormat(h.shadowcolorFormat(0));
        shadowcolorFmt[1] = mapGlFormat(h.shadowcolorFormat(1));
        scReadIdx[0] = 0;
        scReadIdx[1] = 0;

        this.hasShadow = h.hasFlag(BszpBundle.FLAG_HAS_SHADOW);
        this.hasShadowComp = false;
        for (BszpBundle.Pass p : bundle.passes()) {
            if (p.kind() == BszpBundle.KIND_SHADOW) this.hasShadow = true;
            if (p.kind() == BszpBundle.KIND_SHADOW_COMP) this.hasShadowComp = true;
        }
        this.wantShadowRes = h.shadowMapRes() > 0 ? Math.max(64, Math.min(BszpBundle.MAX_SHADOW_MAP_RES, h.shadowMapRes())) : 1024;
        this.wantNoiseRes = h.noiseTexRes() > 0 ? Math.max(16, Math.min(BszpBundle.MAX_NOISE_TEX_RES, h.noiseTexRes())) : 256;
    }

    /** Returns (or creates and caches) a single-subpass {@link RenderPassLayout} for a format tuple. */
    public RenderPassLayout getOrCreateLayout(List<GpuFormat> colors, GpuFormat depthOrNull) {
        LayoutKey key = new LayoutKey(colors, depthOrNull);
        RenderPassLayout existing = layoutCache.get(key);
        if (existing != null) {
            return existing;
        }
        RenderPassLayout created = createLayout(buildLayoutName(colors, depthOrNull), colors, depthOrNull);
        layoutCache.put(key, created);
        return created;
    }

    /** Creates a single-subpass {@link RenderPassLayout} (usable offline without a {@link GpuDevice}). */
    public static RenderPassLayout createLayout(String name, List<GpuFormat> colors, GpuFormat depthOrNull) {
        int total = colors.size() + (depthOrNull != null ? 1 : 0);
        if (total == 0) {
            throw new IllegalArgumentException("RenderPassLayout requires at least one attachment: " + name);
        }
        if (colors.size() > RenderPassLayout.MAX_COLOR_ATTACHMENTS) {
            throw new IllegalArgumentException(
                "Color attachment count " + colors.size() + " exceeds MAX_COLOR_ATTACHMENTS "
                    + RenderPassLayout.MAX_COLOR_ATTACHMENTS);
        }
        GpuFormat first = colors.isEmpty() ? depthOrNull : colors.get(0);
        GpuFormat[] rest = new GpuFormat[total - 1];
        int ri = 0;
        for (int i = 1; i < colors.size(); i++) {
            rest[ri++] = colors.get(i);
        }
        if (!colors.isEmpty() && depthOrNull != null) {
            rest[ri] = depthOrNull;
        }
        return RenderPassLayout.simple(name, first, rest);
    }

    private static String buildLayoutName(List<GpuFormat> colors, GpuFormat depth) {
        StringBuilder sb = new StringBuilder("bsz");
        for (int i = 0; i < colors.size(); i++) {
            sb.append('_').append(colors.get(i).name());
        }
        if (depth != null) {
            sb.append("_D_").append(depth.name());
        }
        return sb.toString();
    }

    /**
     * Ensures samplers, dummies, pack custom textures, shadow targets, and viewport-sized targets
     * exist. Returns {@code true} when viewport targets were (re)allocated.
     */
    boolean ensureReady(GpuDevice device, CommandEncoder encoder, int w, int h) {
        ensureSamplers(device);
        ensureDummies(device, encoder);
        ensurePackTextures(device, encoder);
        ensureShadowTargets(device, encoder);

        if (width == w && height == h && depthTex0 != null) {
            return false;
        }
        closeViewportTargets();
        int maxDim = Math.max(1, Math.min(BszpBundle.MAX_FIXED_BUFFER_DIM, device.getDeviceInfo().limits().maxTextureSize()));
        long totalCtBytes = 0L;
        for (int c = 0; c < COLORTEX_COUNT; c++) {
            if ((usedColortexMask & (1 << c)) == 0) {
                continue;
            }
            boolean forceFull = (gbufferAttachedMask & (1 << c)) != 0;
            int cw = forceFull ? w : colortexSizeSpec[c].resolveWidth(w, maxDim);
            int ch = forceFull ? h : colortexSizeSpec[c].resolveHeight(h, maxDim);
            int mips = colortexMipmap[c] ? computeMipCount(cw, ch) : 1;
            int bpp = Math.max(1, colortexFmt[c].blockSize());
            long chain = 0L;
            int mw = cw;
            int mh = ch;
            for (int m = 0; m < mips; m++) {
                long lvl = (long) mw * (long) mh * (long) bpp;
                if (lvl < 0L || lvl > MAX_COLORTEX_VRAM_BYTES - chain) {
                    throw new IllegalStateException("colortex VRAM budget exceeded (limit 2 GiB)");
                }
                chain += lvl;
                mw = Math.max(1, mw >>> 1);
                mh = Math.max(1, mh >>> 1);
            }
            int copies = mips > 1 ? 3 : 2;
            if (chain > (MAX_COLORTEX_VRAM_BYTES - totalCtBytes) / copies) {
                throw new IllegalStateException("colortex VRAM budget exceeded (limit 2 GiB)");
            }
            totalCtBytes += chain * copies;
        }
        width = w;
        height = h;

        depthTex0 = device.createTexture("bsz_depthtex0", RT_ALL, GpuFormat.D32_FLOAT, w, h, 1, 1);
        depthView0 = device.createTextureView(depthTex0);
        depthTex1 = device.createTexture("bsz_depthtex1", RT_ALL, GpuFormat.D32_FLOAT, w, h, 1, 1);
        depthView1 = device.createTextureView(depthTex1);
        depthTex2 = device.createTexture("bsz_depthtex2", RT_ALL, GpuFormat.D32_FLOAT, w, h, 1, 1);
        depthView2 = device.createTextureView(depthTex2);
        encoder.clearDepthTexture(depthTex0, 1.0);
        encoder.clearDepthTexture(depthTex1, 1.0);
        encoder.clearDepthTexture(depthTex2, 1.0);

        for (int c = 0; c < COLORTEX_COUNT; c++) {
            if ((usedColortexMask & (1 << c)) == 0) {
                continue;
            }
            // Buffers attached alongside depthtex0 in gbuffers_* must match viewport dimensions.
            boolean forceFull = (gbufferAttachedMask & (1 << c)) != 0;
            int cw = forceFull ? w : colortexSizeSpec[c].resolveWidth(w, maxDim);
            int ch = forceFull ? h : colortexSizeSpec[c].resolveHeight(h, maxDim);
            int mips = colortexMipmap[c] ? computeMipCount(cw, ch) : 1;
            GpuFormat fmt = colortexFmt[c];
            ctW[c] = cw;
            ctH[c] = ch;
            ctMips[c] = mips;
            readIdx[c] = 0;

            for (int s = 0; s < 2; s++) {
                GpuTexture t = device.createTexture("bsz_colortex" + c + "_" + s, RT_ALL, fmt, cw, ch, 1, mips);
                ctTex[c][s] = t;
                ctSampleView[c][s] = device.createTextureView(t);
                ctMipView[c][s] = new GpuTextureView[mips];
                if (mips == 1) {
                    ctMipView[c][s][0] = ctSampleView[c][s];
                } else {
                    for (int m = 0; m < mips; m++) {
                        ctMipView[c][s][m] = device.createTextureView(t, m, 1);
                    }
                }
                encoder.clearColorTexture(t, colortexClearColor[c]);
                ctMipDirty[c][s] = false;
            }
            // ctScratchTex[c] is allocated lazily in ensureMipScratch() only if the shader
            // downsample path runs (Metal 3 uses hardware generateMipmapsForTexture: instead).
        }
        return true;
    }

    /**
     * Arms lazy per-frame clears for depth, shadow, and {@code Clear}-enabled {@code colortex}
     * buffers. Clears fold into the first {@link RenderPass} attachment as {@code LoadOp.CLEAR},
     * drop on {@code DontLoad} or full-texture overwrite, and flush via {@link CommandEncoder}
     * only when a texture is sampled while still pending.
     */
    void beginFrameClears(boolean clearDepth1, boolean clearDepth2, boolean clearShadow1) {
        int ctMask = 0;
        for (int c = 0; c < COLORTEX_COUNT; c++) {
            if (!colortexClear[c] || ctTex[c][0] == null) {
                continue;
            }
            ctMask |= 1 << c;
            int ri = readIdx[c];
            if (ctMips[c] > 1) {
                ctMipDirty[c][ri] = true;
            }
        }
        int scMask = 0;
        boolean hasSh = shadowTex0 != null;
        if (hasSh) {
            for (int i = 0; i < SHADOWCOLOR_COUNT; i++) {
                if (scTex[i][scReadIdx[i]] != null) {
                    scMask |= 1 << i;
                }
            }
        }
        pendingClears.beginFrame(ctMask, readIdx, clearDepth1, clearDepth2, hasSh, clearShadow1, scMask, scReadIdx);
    }

    /** Attaches {@code colortex[c][side]} mip 0, folding or dropping any pending clear. */
    void attachColortex(RenderPassDescriptor.Builder b, int c, int side, boolean dontLoad) {
        GpuTextureView av = ctMipView[c][side][0];
        if (dontLoad) {
            pendingClears.dropColortex(c, side);
            b.withAttachmentDontLoad(av);
        } else if (pendingClears.consumeColortex(c, side)) {
            b.withAttachment(av, colortexClearColor[c]);
        } else {
            b.withAttachment(av);
        }
    }

    /** Attaches {@code depthtex0}, folding any pending {@code 1.0} clear into {@code LoadOp.CLEAR}. */
    void attachDepth0(RenderPassDescriptor.Builder b) {
        if (pendingClears.consumeDepth(0)) {
            b.withAttachment(depthView0, 1.0f);
        } else {
            b.withAttachment(depthView0);
        }
    }

    /** Attaches {@code shadowtex0}, folding any pending {@code 1.0} clear into {@code LoadOp.CLEAR}. */
    void attachShadow0(RenderPassDescriptor.Builder b) {
        if (pendingClears.consumeShadow(0)) {
            b.withAttachment(shadowView0, 1.0f);
        } else {
            b.withAttachment(shadowView0);
        }
    }

    /** Attaches {@code shadowcolor[si][side]}, folding or dropping any pending clear. */
    void attachShadowcolor(RenderPassDescriptor.Builder b, int si, int side, boolean dontLoad) {
        GpuTextureView sv = scView[si][side];
        if (dontLoad) {
            pendingClears.dropShadowcolor(si, side);
            b.withAttachmentDontLoad(sv);
        } else if (pendingClears.consumeShadowcolor(si, side)) {
            b.withAttachment(sv, CLEAR_SHADOW_COLOR);
        } else {
            b.withAttachment(sv);
        }
    }

    /** Flushes a still-pending clear on {@code colortex[c][side]} before sampling or mipgen. */
    void flushColortexClear(CommandEncoder encoder, int c, int side) {
        if (isColortexAllocated(c) && pendingClears.consumeColortex(c, side)) {
            encoder.clearColorTexture(ctTex[c][side], colortexClearColor[c]);
        }
    }

    /** Flushes a still-pending clear on {@code depthtex[idx]} (0, 1, or 2) before sampling. */
    void flushDepthClear(CommandEncoder encoder, int idx) {
        if (!pendingClears.consumeDepth(idx)) return;
        GpuTexture t = idx == 0 ? depthTex0 : (idx == 1 ? depthTex1 : depthTex2);
        if (t != null) {
            encoder.clearDepthTexture(t, 1.0);
        }
    }

    /** Flushes a still-pending clear on {@code shadowtex[idx]} (0 or 1) before sampling. */
    void flushShadowClear(CommandEncoder encoder, int idx) {
        if (!pendingClears.consumeShadow(idx)) return;
        GpuTexture t = idx == 0 ? shadowTex0 : shadowTex1;
        if (t != null) {
            encoder.clearDepthTexture(t, 1.0);
        }
    }

    /** Flushes a still-pending clear on {@code shadowcolor[si][side]} before sampling. */
    void flushShadowcolorClear(CommandEncoder encoder, int si, int side) {
        if (si >= 0 && si < SHADOWCOLOR_COUNT && scTex[si][side] != null
            && pendingClears.consumeShadowcolor(si, side)) {
            encoder.clearColorTexture(scTex[si][side], CLEAR_SHADOW_COLOR);
        }
    }

    /**
     * Flushes still-pending clears only for textures actually sampled by the upcoming render pass,
     * applying the exact same attachment-hazard redirections as {@code bindOneSampler}.
     */
    void flushSampledClears(
        CommandEncoder encoder,
        int sampledCtMask,
        int[] sampleCtSide,
        int attachedCtMask,
        int[] attachedCtSide,
        int sampledScMask,
        int attachedScMask,
        int[] attachedScSide,
        int sampledDepthMask,
        boolean attachedDepth0,
        int sampledShadowMask,
        boolean attachedShadow0,
        String overridePassName,
        int overridePassKind
    ) {
        int cm = sampledCtMask;
        while (cm != 0) {
            int c = Integer.numberOfTrailingZeros(cm);
            cm &= cm - 1;
            if (isColortexAllocated(c)) {
                int side = PendingClears.resolveSampledColortexSide(c, sampleCtSide, attachedCtMask, attachedCtSide);
                if (pendingClears.isColortex(c, side)) {
                    if (overridePassName != null && !isIntegerFormat(colortexFmt[c])
                        && resolveCustomTexture(overridePassName, overridePassKind, "colortex" + c) != null) {
                        continue;
                    }
                    flushColortexClear(encoder, c, side);
                }
            }
        }
        int dm = PendingClears.resolveSampledDepthMask(sampledDepthMask, attachedDepth0);
        while (dm != 0) {
            int d = Integer.numberOfTrailingZeros(dm);
            dm &= dm - 1;
            flushDepthClear(encoder, d);
        }
        if (shadowTex0 != null) {
            int shm = PendingClears.resolveSampledShadowMask(sampledShadowMask, attachedShadow0);
            while (shm != 0) {
                int s = Integer.numberOfTrailingZeros(shm);
                shm &= shm - 1;
                flushShadowClear(encoder, s);
            }
            int scm = sampledScMask;
            while (scm != 0) {
                int si = Integer.numberOfTrailingZeros(scm);
                scm &= scm - 1;
                if (si < SHADOWCOLOR_COUNT) {
                    boolean aliased = scTex[si][0] == scTex[si][1];
                    int side = PendingClears.resolveSampledShadowcolorSide(
                        si, scReadIdx, attachedScMask, attachedScSide, aliased);
                    if (side >= 0) {
                        flushShadowcolorClear(encoder, si, side);
                    }
                }
            }
        }
    }

    /** Copies {@code depthtex0} to {@code depthtex[dstIdx]} (1 or 2), skipping if still pending clear. */
    void copyDepth0To(CommandEncoder encoder, int dstIdx) {
        GpuTexture dst = dstIdx == 1 ? depthTex1 : depthTex2;
        if (depthTex0 == null || dst == null) return;
        if (pendingClears.onCopyDepth0To(dstIdx)) {
            encoder.copyTextureToTexture(depthTex0, dst, 0, 0, 0, 0, 0, width, height);
        }
    }

    /** Copies {@code shadowtex0} to {@code shadowtex1}, skipping if still pending clear. */
    void copyShadow0To1(CommandEncoder encoder) {
        if (shadowTex0 == null || shadowTex1 == null) return;
        if (pendingClears.onCopyShadow0To1()) {
            encoder.copyTextureToTexture(shadowTex0, shadowTex1, 0, 0, 0, 0, 0, shadowRes, shadowRes);
        }
    }

    boolean isColortexAllocated(int c) {
        return c >= 0 && c < COLORTEX_COUNT && ctTex[c][0] != null;
    }

    GpuFormat colortexFormat(int c) { return colortexFmt[c]; }
    GpuFormat shadowcolorFormat(int i) { return shadowcolorFmt[i]; }
    int colortexWidth(int c) { return ctW[c]; }
    int colortexHeight(int c) { return ctH[c]; }
    GpuTexture colortexTexture(int c, int side) { return ctTex[c][side]; }
    GpuTextureView colortexSampleView(int c, int side) { return ctSampleView[c][side]; }
    GpuTextureView colortexAttachView(int c, int side) { return ctMipView[c][side][0]; }
    GpuTextureView shadowcolorView(int i, int side) { return scView[i][side]; }
    GpuTexture shadowcolorTexture(int i, int side) { return scTex[i][side]; }
    boolean hasShadowTargets() { return shadowTex0 != null; }
    GpuTextureView noiseView() { return noiseView != null ? noiseView : whiteView; }
    GpuSampler noiseSampler() { return noiseSampler != null ? noiseSampler : linearRepeat; }

    void markColortexWritten(int c, int side) {
        if (c >= 0 && c < COLORTEX_COUNT && ctMips[c] > 1) {
            ctMipDirty[c][side] = true;
        }
    }

    /** Copies mip 0 of {@code colortex[c][srcSide]} to {@code colortex[c][dstSide]}. */
    void copyColortexMip0(CommandEncoder encoder, int c, int srcSide, int dstSide) {
        if (!isColortexAllocated(c) || srcSide == dstSide) return;
        if (pendingClears.onCopyColortexMip0(c, srcSide, dstSide)) {
            encoder.copyTextureToTexture(ctTex[c][srcSide], ctTex[c][dstSide], 0, 0, 0, 0, 0, ctW[c], ctH[c]);
        }
        if (ctMips[c] > 1) {
            ctMipDirty[c][dstSide] = true;
        }
    }

    /** Regenerates mipmaps for all dirty, mipmap-enabled {@code colortex} slots in {@code mask}. */
    void ensureMipmaps(GpuDevice device, CommandEncoder encoder, int mask, int[] sideOverride) {
        int m = mask;
        while (m != 0) {
            int c = Integer.numberOfTrailingZeros(m);
            m &= m - 1;
            if (c >= COLORTEX_COUNT || ctMips[c] <= 1 || ctTex[c][0] == null) {
                continue;
            }
            int side = sideOverride != null ? sideOverride[c] : readIdx[c];
            if (ctMipDirty[c][side]) {
                generateMipmaps(device, encoder, c, side);
            }
        }
    }

    /**
     * Generates the full mip chain of {@code colortex[c][side]} using a separate scratch texture
     * and {@link CommandEncoder#copyTextureToTexture} so a single {@link GpuTexture} is never
     * simultaneously attached and sampled inside a {@link RenderPass}.
     */
    void generateMipmaps(GpuDevice device, CommandEncoder encoder, int c, int side) {
        int mips = ctMips[c];
        GpuTexture dst = ctTex[c][side];
        if (mips <= 1 || dst == null) {
            return;
        }
        flushColortexClear(encoder, c, side);
        if (MetalBackend.tryGenerateMipmaps(dst)) {
            ctMipDirty[c][side] = false;
            return;
        }
        GpuTexture scratch = ensureMipScratch(device, c);
        if (scratch == null) {
            return;
        }
        CompiledRenderPipeline pipe = getOrCompileMipDown(device, colortexFmt[c]);
        if (pipe == null) {
            return;
        }
        RenderPassLayout layout = getOrCreateLayout(List.of(colortexFmt[c]), null);
        for (int level = 1; level < mips; level++) {
            boolean odd = (level & 1) == 1;
            GpuTextureView srcView = odd ? ctMipView[c][side][level - 1] : ctScratchMipView[c][level - 1];
            GpuTextureView dstView = odd ? ctScratchMipView[c][level] : ctMipView[c][side][level];
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:mipgen", layout);
            b.withAttachmentDontLoad(dstView);
            try (RenderPass pass = encoder.createRenderPass(b.build())) {
                pass.setPipeline(pipe);
                pass.setUniform("uSrc", srcView, nearestClamp);
                pass.draw(3, 1, 0, 0);
            }
            if (odd) {
                int mw = dst.getWidth(level);
                int mh = dst.getHeight(level);
                encoder.copyTextureToTexture(scratch, dst, level, 0, 0, 0, 0, mw, mh);
            }
        }
        ctMipDirty[c][side] = false;
    }

    private GpuTexture ensureMipScratch(GpuDevice device, int c) {
        GpuTexture existing = ctScratchTex[c];
        if (existing != null) {
            return existing;
        }
        int mips = ctMips[c];
        if (mips <= 1 || ctW[c] <= 0 || ctH[c] <= 0) {
            return null;
        }
        // Separate scratch texture with identical mip count so copyTextureToTexture and
        // FrontendRenderPass's same-texture hazard check are both strictly satisfied.
        GpuTexture sc = device.createTexture("bsz_colortex" + c + "_mipscratch", RT_ALL, colortexFmt[c], ctW[c], ctH[c], 1, mips);
        GpuTextureView[] views = new GpuTextureView[mips];
        boolean owned = false;
        try {
            for (int m = 0; m < mips; m++) {
                views[m] = device.createTextureView(sc, m, 1);
            }
            ctScratchTex[c] = sc;
            ctScratchMipView[c] = views;
            owned = true;
            return sc;
        } finally {
            if (!owned) {
                for (GpuTextureView v : views) closeView(v);
                closeTex(sc);
            }
        }
    }

    /** Converts forward-Z {@code depthtex0} ({@code [0..1]}) to reversed-Z ({@code 1.0 - d}) into {@code mainDepth}. */
    void writeInvertedDepth(GpuDevice device, CommandEncoder encoder, GpuTextureView mainDepthView) {
        if (depthView0 == null || mainDepthView == null) return;
        flushDepthClear(encoder, 0);
        CompiledRenderPipeline pipe = getOrCompileDepthInvert(device);
        if (pipe == null) return;
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:depth_invert", depthOnlyLayout);
        b.withAttachmentDontLoad(mainDepthView);
        try (RenderPass pass = encoder.createRenderPass(b.build())) {
            pass.setPipeline(pipe);
            pass.setUniform("uSrc", depthView0, nearestClamp);
            pass.draw(3, 1, 0, 0);
        }
    }

    /** Blits {@code src} into {@code dst} (fallback when a pack omits {@code final}). */
    void blitColor(GpuDevice device, CommandEncoder encoder, GpuTextureView src, GpuTextureView dst) {
        if (src == null || dst == null) return;
        GpuFormat fmt = dst.texture().getFormat();
        CompiledRenderPipeline pipe = getOrCompileBlit(device, fmt);
        if (pipe == null) return;
        RenderPassLayout layout = getOrCreateLayout(List.of(fmt), null);
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:blit", layout);
        b.withAttachmentDontLoad(dst);
        try (RenderPass pass = encoder.createRenderPass(b.build())) {
            pass.setPipeline(pipe);
            pass.setUniform("uSrc", src, isFilterable(src.texture().getFormat()) ? linearClamp : nearestClamp);
            pass.draw(3, 1, 0, 0);
        }
    }

    /** Resolves a pack-supplied custom PNG texture override for a pass and sampler name, or {@code null}. */
    CustomTexBinding resolveCustomTexture(String passName, int passKind, String samplerName) {
        if (customTexMap.isEmpty()) return null;
        String group = stageGroupForKind(passKind);
        int ci = canonicalColortexIndex(samplerName);
        String canon = ci >= 0 ? ("colortex" + ci) : null;

        CustomTexBinding hit = lookupCustom(passName, samplerName, canon);
        if (hit != null) return hit;
        hit = lookupCustom(group, samplerName, canon);
        if (hit != null) return hit;
        if (passKind == BszpBundle.KIND_FINAL) {
            hit = lookupCustom("composite", samplerName, canon);
            if (hit != null) return hit;
        }
        return lookupCustom("", samplerName, canon);
    }

    private CustomTexBinding lookupCustom(String stage, String raw, String canon) {
        CustomTexBinding b = customTexMap.get(stage + "|" + raw);
        if (b != null || canon == null) return b;
        return customTexMap.get(stage + "|" + canon);
    }

    GpuSampler samplerForColortex(int c) {
        GpuFormat fmt = colortexFmt[c];
        if (!isFilterable(fmt)) return nearestClamp;
        return linearClamp;
    }

    GpuSampler samplerFor(boolean linear, boolean clamp) {
        if (linear) return clamp ? linearClamp : linearRepeat;
        return clamp ? nearestClamp : nearestRepeat;
    }

    // -------------------------------------------------------------------------
    // Block-atlas LUT (marrow_BlockIdLut)
    // -------------------------------------------------------------------------

    /** Records sprite rectangles from {@code TextureAtlas.upload} for {@link TextureAtlas#LOCATION_BLOCKS}. */
    void onBlockAtlasUpload(TextureAtlas atlas, SpriteLoader.Preparations prep) {
        if (atlas == null || prep == null || !BLOCKS_ATLAS.equals(atlas.location())) {
            return;
        }
        int aw = Math.max(1, prep.width());
        int ah = Math.max(1, prep.height());
        Map<Identifier, TextureAtlasSprite> regions = prep.regions();
        List<SpriteRect> list = new ArrayList<>(regions != null ? regions.size() : 0);
        if (regions != null) {
            for (Map.Entry<Identifier, TextureAtlasSprite> e : regions.entrySet()) {
                TextureAtlasSprite sp = e.getValue();
                if (sp == null) continue;
                Identifier id = e.getKey();
                if (id == null && sp.contents() != null) {
                    id = sp.contents().name();
                }
                if (id == null) continue;
                list.add(new SpriteRect(id.getNamespace(), id.getPath(), sp.getU0(), sp.getV0(), sp.getU1(), sp.getV1()));
            }
        }
        this.atlasSnapshot = new AtlasSnapshot(aw, ah, list.toArray(new SpriteRect[0]), ++nextAtlasSeq);
    }

    /** Ensures {@code marrow_BlockIdLut} is uploaded for the active bundle and latest block atlas. */
    GpuTextureView ensureBlockIdLut(GpuDevice device, CommandEncoder encoder, GpuTextureView blockAtlasView) {
        AtlasSnapshot snap = this.atlasSnapshot;
        if (snap != null && activeBundle != null
            && (blockIdLutView == null || snap.seq != uploadedAtlasSeq || bundleSeq != uploadedBundleSeq)) {
            int lw = Math.min(MAX_LUT_DIM, Math.max(1, snap.width / 4));
            int lh = Math.min(MAX_LUT_DIM, Math.max(1, snap.height / 4));
            byte[] rgba = buildBlockIdLutBytes(snap, lw, lh, activeBundle.blockIdEntries());
            if (blockIdLutTex == null || lutW != lw || lutH != lh) {
                blockIdLutView = closeView(blockIdLutView);
                blockIdLutTex = closeTex(blockIdLutTex);
                blockIdLutTex = device.createTexture("bsz_block_id_lut", STATIC_TEX, GpuFormat.RGBA8_UNORM, lw, lh, 1, 1);
                blockIdLutView = device.createTextureView(blockIdLutTex);
                lutW = lw;
                lutH = lh;
            }
            ByteBuffer direct = ByteBuffer.allocateDirect(rgba.length).order(ByteOrder.LITTLE_ENDIAN);
            direct.put(rgba).flip();
            encoder.writeToTexture(blockIdLutTex, direct, 0, 0, 0, 0, lw, lh);
            this.atlasW = snap.width;
            this.atlasH = snap.height;
            this.uploadedAtlasSeq = snap.seq;
            this.uploadedBundleSeq = bundleSeq;
            return blockIdLutView;
        }
        if (blockIdLutView == null) {
            blockIdLutTex = create1x1Rgba8(device, encoder, "bsz_block_id_lut_default", 0, 0, 0, 0);
            blockIdLutView = device.createTextureView(blockIdLutTex);
            lutW = 1;
            lutH = 1;
        }
        if (blockAtlasView != null) {
            int bw = blockAtlasView.getWidth(0);
            int bh = blockAtlasView.getHeight(0);
            if (bw > 0 && bh > 0) {
                this.atlasW = bw;
                this.atlasH = bh;
            }
        }
        return blockIdLutView;
    }

    int atlasWidth() { return atlasW; }
    int atlasHeight() { return atlasH; }

    static TextureHandle lookupBlockAtlas(Minecraft mc) {
        if (mc == null || mc.getTextureManager() == null) return null;
        return mc.getTextureManager().getTexture(BLOCKS_ATLAS);
    }

    private static byte[] buildBlockIdLutBytes(
        AtlasSnapshot snap, int lw, int lh, List<BszpBundle.BlockIdEntry> entries
    ) {
        Map<String, Integer> baseIds = new HashMap<>(entries.size() * 2);
        Map<String, Integer> stateFallback = new HashMap<>();
        Map<String, Integer> upperIds = new HashMap<>();
        Map<String, Integer> lowerIds = new HashMap<>();
        Map<String, Integer> litIds = new HashMap<>();

        for (int i = 0, n = entries.size(); i < n; i++) {
            BszpBundle.BlockIdEntry e = entries.get(i);
            if (e.id() <= 0) continue;
            String raw = e.blockName();
            int c1 = raw.indexOf(':');
            if (c1 < 0) {
                baseIds.putIfAbsent("minecraft:" + raw, e.id());
                continue;
            }
            int c2 = raw.indexOf(':', c1 + 1);
            if (c2 < 0) {
                baseIds.putIfAbsent(raw, e.id());
            } else {
                String base = raw.substring(0, c2);
                String states = raw.substring(c2 + 1);
                if (states.contains("half=upper")) upperIds.putIfAbsent(base, e.id());
                if (states.contains("half=lower")) lowerIds.putIfAbsent(base, e.id());
                if (states.contains("lit=true")) litIds.putIfAbsent(base, e.id());
                stateFallback.putIfAbsent(base, e.id());
            }
        }
        for (Map.Entry<String, Integer> e : stateFallback.entrySet()) {
            baseIds.putIfAbsent(e.getKey(), e.getValue());
        }

        byte[] rgba = new byte[lw * lh * 4];
        for (SpriteRect sr : snap.sprites) {
            String p = sr.path;
            int slash = p.lastIndexOf('/');
            String name = slash >= 0 ? p.substring(slash + 1) : p;
            String matchedBlock = name;
            Integer id = baseIds.get(sr.ns + ":" + name);

            if (id == null && name.endsWith("_top")) {
                String stem = name.substring(0, name.length() - 4);
                id = upperIds.get(sr.ns + ":" + stem);
                if (id != null) matchedBlock = stem;
            } else if (id == null && name.endsWith("_bottom")) {
                String stem = name.substring(0, name.length() - 7);
                id = lowerIds.get(sr.ns + ":" + stem);
                if (id != null) matchedBlock = stem;
            } else if (id == null && (name.endsWith("_on") || name.endsWith("_lit"))) {
                String stem = name.substring(0, name.length() - (name.endsWith("_on") ? 3 : 4));
                id = litIds.get(sr.ns + ":" + stem);
                if (id != null) matchedBlock = stem;
            }
            if (id == null) {
                for (String suf : SPRITE_SUFFIXES) {
                    if (name.endsWith(suf) && name.length() > suf.length()) {
                        String stem = name.substring(0, name.length() - suf.length());
                        Integer hit = baseIds.get(sr.ns + ":" + stem);
                        if (hit != null) {
                            id = hit;
                            matchedBlock = stem;
                            break;
                        }
                    }
                }
            }
            int blockId = id != null ? id : 0;
            int renderType = classifyRenderType(name);
            int light = lookupLightEmission(sr.ns, matchedBlock, name);
            if (blockId == 0 && renderType == 0 && light == 0) {
                continue;
            }
            byte r = (byte) (blockId & 0xFF);
            byte g = (byte) ((blockId >>> 8) & 0xFF);
            byte b = (byte) (renderType & 0xFF);
            byte a = (byte) (light & 0x0F);

            int x0 = clamp((int) Math.floor(sr.u0 * lw), 0, lw - 1);
            int y0 = clamp((int) Math.floor(sr.v0 * lh), 0, lh - 1);
            int x1 = clamp((int) Math.ceil(sr.u1 * lw), x0 + 1, lw);
            int y1 = clamp((int) Math.ceil(sr.v1 * lh), y0 + 1, lh);
            for (int y = y0; y < y1; y++) {
                int row = y * lw;
                for (int x = x0; x < x1; x++) {
                    int off = (row + x) << 2;
                    rgba[off] = r;
                    rgba[off + 1] = g;
                    rgba[off + 2] = b;
                    rgba[off + 3] = a;
                }
            }
        }
        return rgba;
    }

    private static int classifyRenderType(String name) {
        if (name.startsWith("water_") || name.equals("water") || name.startsWith("lava_") || name.equals("lava")) {
            return 1;
        }
        if (name.contains("glass") || name.equals("ice") || name.equals("frosted_ice")
            || name.startsWith("nether_portal") || name.equals("slime_block") || name.startsWith("honey_block")) {
            return 3;
        }
        if (name.contains("leaves") || name.contains("grass") || name.contains("fern")
            || name.contains("vine") || name.contains("flower") || name.contains("sapling")
            || name.contains("torch") || name.contains("stage")) {
            return 2;
        }
        return 0;
    }

    private static int lookupLightEmission(String ns, String blockName, String spriteName) {
        if (spriteName.startsWith("lava_") || spriteName.equals("fire_0") || spriteName.equals("fire_1")
            || spriteName.equals("campfire_fire")) {
            return 15;
        }
        if (spriteName.startsWith("soul_fire_") || spriteName.equals("soul_campfire_fire")) {
            return 10;
        }
        Identifier id = Identifier.tryParse(ns + ":" + blockName);
        if (id != null) {
            Optional<Block> opt = BuiltInRegistries.BLOCK.getOptional(id);
            if (opt.isPresent()) {
                int em = opt.get().defaultBlockState().getLightEmission();
                if (em > 0) return Math.min(15, em);
            }
        }
        if (spriteName.endsWith("_on") || spriteName.endsWith("_lit")) {
            return 12;
        }
        return 0;
    }

    // -------------------------------------------------------------------------
    // Format & sampler-name mapping
    // -------------------------------------------------------------------------

    /** Maps an OpenGL internal format ({@code glsl.FMT_*}) to Renderpearl {@link GpuFormat} with RGB->RGBA widening. */
    public static GpuFormat mapGlFormat(int glFmt) {
        return switch (glFmt) {
            case BszpBundle.FMT_R8 -> GpuFormat.R8_UNORM;
            case BszpBundle.FMT_R16 -> GpuFormat.R16_UNORM;
            case BszpBundle.FMT_RG8 -> GpuFormat.RG8_UNORM;
            case BszpBundle.FMT_RG16 -> GpuFormat.RG16_UNORM;
            case BszpBundle.FMT_R16F -> GpuFormat.R16_FLOAT;
            case BszpBundle.FMT_R32F -> GpuFormat.R32_FLOAT;
            case BszpBundle.FMT_RG16F -> GpuFormat.RG16_FLOAT;
            case BszpBundle.FMT_RG32F -> GpuFormat.RG32_FLOAT;
            case BszpBundle.FMT_RGB10, BszpBundle.FMT_RGB10_A2 -> GpuFormat.RGB10A2_UNORM;
            case BszpBundle.FMT_RGB12, BszpBundle.FMT_RGB16, BszpBundle.FMT_RGBA12, BszpBundle.FMT_RGBA16 ->
                GpuFormat.RGBA16_UNORM;
            case BszpBundle.FMT_RGB16F, BszpBundle.FMT_RGBA16F -> GpuFormat.RGBA16_FLOAT;
            case BszpBundle.FMT_RGB32F, BszpBundle.FMT_RGBA32F -> GpuFormat.RGBA32_FLOAT;
            case BszpBundle.FMT_R11F_G11F_B10F, BszpBundle.FMT_RGB9_E5 -> GpuFormat.RG11B10_FLOAT;
            case BszpBundle.FMT_R8_SNORM -> GpuFormat.R8_SNORM;
            case BszpBundle.FMT_RG8_SNORM -> GpuFormat.RG8_SNORM;
            case BszpBundle.FMT_RGB8_SNORM, BszpBundle.FMT_RGBA8_SNORM -> GpuFormat.RGBA8_SNORM;
            case BszpBundle.FMT_R16_SNORM -> GpuFormat.R16_SNORM;
            case BszpBundle.FMT_RG16_SNORM -> GpuFormat.RG16_SNORM;
            case BszpBundle.FMT_RGB16_SNORM, BszpBundle.FMT_RGBA16_SNORM -> GpuFormat.RGBA16_SNORM;
            case BszpBundle.FMT_R8I -> GpuFormat.R8_SINT;
            case BszpBundle.FMT_R8UI -> GpuFormat.R8_UINT;
            case BszpBundle.FMT_RG8I -> GpuFormat.RG8_SINT;
            case BszpBundle.FMT_RG8UI -> GpuFormat.RG8_UINT;
            case BszpBundle.FMT_RGB8I, BszpBundle.FMT_RGBA8I -> GpuFormat.RGBA8_SINT;
            case BszpBundle.FMT_RGB8UI, BszpBundle.FMT_RGBA8UI -> GpuFormat.RGBA8_UINT;
            case BszpBundle.FMT_R16I -> GpuFormat.R16_SINT;
            case BszpBundle.FMT_R16UI -> GpuFormat.R16_UINT;
            case BszpBundle.FMT_RG16I -> GpuFormat.RG16_SINT;
            case BszpBundle.FMT_RG16UI -> GpuFormat.RG16_UINT;
            case BszpBundle.FMT_RGB16I, BszpBundle.FMT_RGBA16I -> GpuFormat.RGBA16_SINT;
            case BszpBundle.FMT_RGB16UI, BszpBundle.FMT_RGBA16UI -> GpuFormat.RGBA16_UINT;
            case BszpBundle.FMT_R32I -> GpuFormat.R32_SINT;
            case BszpBundle.FMT_R32UI -> GpuFormat.R32_UINT;
            case BszpBundle.FMT_RG32I -> GpuFormat.RG32_SINT;
            case BszpBundle.FMT_RG32UI -> GpuFormat.RG32_UINT;
            case BszpBundle.FMT_RGB32I, BszpBundle.FMT_RGBA32I -> GpuFormat.RGBA32_SINT;
            case BszpBundle.FMT_RGB32UI, BszpBundle.FMT_RGBA32UI -> GpuFormat.RGBA32_UINT;
            case BszpBundle.FMT_RGB10_A2UI -> GpuFormat.RGB10A2_UINT;
            default -> GpuFormat.RGBA8_UNORM;
        };
    }

    /** Returns {@code true} for signed/unsigned integer color formats (no blending, no linear filter). */
    public static boolean isIntegerFormat(GpuFormat fmt) {
        if (fmt == null) return false;
        if (fmt == GpuFormat.RGB10A2_UINT) return true;
        return switch (fmt.componentType()) {
            case UINT_8, SINT_8, UINT_16, SINT_16, UINT_32, SINT_32 -> true;
            default -> false;
        };
    }

    /** Returns {@code true} if linear filtering is universally safe on Vulkan and Metal 3. */
    public static boolean isFilterable(GpuFormat fmt) {
        if (fmt == null || isIntegerFormat(fmt) || fmt.hasDepthAspect() || fmt.hasStencilAspect()) {
            return false;
        }
        return fmt.componentType() != GpuFormat.ComponentType.FLOAT_32;
    }

    /** Maps {@code colortex0..15} and legacy OptiFine aliases ({@code gcolor}, {@code gaux1..4}, etc.) to {@code 0..15}. */
    public static int canonicalColortexIndex(String name) {
        if (name == null) return -1;
        return switch (name) {
            case "colortex0", "gcolor" -> 0;
            case "colortex1", "gdepth" -> 1;
            case "colortex2", "gnormal" -> 2;
            case "colortex3", "composite" -> 3;
            case "colortex4", "gaux1" -> 4;
            case "colortex5", "gaux2" -> 5;
            case "colortex6", "gaux3" -> 6;
            case "colortex7", "gaux4" -> 7;
            case "colortex8" -> 8;
            case "colortex9" -> 9;
            case "colortex10" -> 10;
            case "colortex11" -> 11;
            case "colortex12" -> 12;
            case "colortex13" -> 13;
            case "colortex14" -> 14;
            case "colortex15" -> 15;
            default -> -1;
        };
    }

    /** Maps {@code shadowcolor}/{@code shadowcolor0}/{@code shadowcolor1} to {@code 0..1}, else {@code -1}. */
    public static int canonicalShadowcolorIndex(String name) {
        if (name == null) return -1;
        return switch (name) {
            case "shadowcolor", "shadowcolor0" -> 0;
            case "shadowcolor1" -> 1;
            default -> -1;
        };
    }

    /** Maps a {@code BszpBundle.KIND_*} tag to its {@code shaders.properties} texture stage group. */
    public static String stageGroupForKind(int kind) {
        return switch (kind) {
            case BszpBundle.KIND_SETUP -> "setup";
            case BszpBundle.KIND_BEGIN -> "begin";
            case BszpBundle.KIND_SHADOW -> "shadow";
            case BszpBundle.KIND_SHADOW_COMP -> "shadowcomp";
            case BszpBundle.KIND_PREPARE -> "prepare";
            case BszpBundle.KIND_GBUFFER -> "gbuffers";
            case BszpBundle.KIND_DEFERRED -> "deferred";
            case BszpBundle.KIND_COMPOSITE -> "composite";
            case BszpBundle.KIND_FINAL -> "final";
            default -> "";
        };
    }

    // -------------------------------------------------------------------------
    // Internal resource creation & helpers
    // -------------------------------------------------------------------------

    private void ensureSamplers(GpuDevice device) {
        if (nearestClamp == null) {
            nearestClamp = device.createSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty());
        }
        if (linearClamp == null) {
            linearClamp = device.createSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        }
        if (nearestRepeat == null) {
            nearestRepeat = device.createSampler(
                AddressMode.REPEAT, AddressMode.REPEAT,
                FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty());
        }
        if (linearRepeat == null) {
            linearRepeat = device.createSampler(
                AddressMode.REPEAT, AddressMode.REPEAT,
                FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        }
    }

    private void ensureDummies(GpuDevice device, CommandEncoder encoder) {
        if (whiteView != null) return;
        whiteTex = create1x1Rgba8(device, encoder, "bsz_white", 255, 255, 255, 255);
        whiteView = device.createTextureView(whiteTex);
        blackTex = create1x1Rgba8(device, encoder, "bsz_black", 0, 0, 0, 0);
        blackView = device.createTextureView(blackTex);
        flatNormalTex = create1x1Rgba8(device, encoder, "bsz_flat_normal", 128, 128, 255, 255);
        flatNormalView = device.createTextureView(flatNormalTex);

        depthOneTex = device.createTexture(
            "bsz_depth_one",
            GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
            GpuFormat.D32_FLOAT, 1, 1, 1, 1);
        encoder.clearDepthTexture(depthOneTex, 1.0);
        depthOneView = device.createTextureView(depthOneTex);

        zeroSintTex = device.createTexture("bsz_zero_sint", STATIC_TEX, GpuFormat.RGBA8_SINT, 1, 1, 1, 1);
        ByteBuffer z4 = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).flip();
        encoder.writeToTexture(zeroSintTex, z4, 0, 0, 0, 0, 1, 1);
        zeroSintView = device.createTextureView(zeroSintTex);

        zeroUintTex = device.createTexture("bsz_zero_uint", STATIC_TEX, GpuFormat.RGBA8_UINT, 1, 1, 1, 1);
        z4.rewind();
        encoder.writeToTexture(zeroUintTex, z4, 0, 0, 0, 0, 1, 1);
        zeroUintView = device.createTextureView(zeroUintTex);
    }

    private void ensureShadowTargets(GpuDevice device, CommandEncoder encoder) {
        if (!hasShadow && !hasShadowComp) {
            return;
        }
        int maxDim = Math.max(64, device.getDeviceInfo().limits().maxTextureSize());
        int res = Math.min(wantShadowRes, maxDim);
        if (shadowTex0 != null && shadowRes == res) {
            return;
        }
        closeShadowTargets();
        shadowRes = res;
        shadowTex0 = device.createTexture("bsz_shadowtex0", RT_ALL, GpuFormat.D32_FLOAT, res, res, 1, 1);
        shadowView0 = device.createTextureView(shadowTex0);
        shadowTex1 = device.createTexture("bsz_shadowtex1", RT_ALL, GpuFormat.D32_FLOAT, res, res, 1, 1);
        shadowView1 = device.createTextureView(shadowTex1);
        encoder.clearDepthTexture(shadowTex0, 1.0);
        encoder.clearDepthTexture(shadowTex1, 1.0);

        int sides = hasShadowComp ? 2 : 1;
        for (int i = 0; i < SHADOWCOLOR_COUNT; i++) {
            for (int s = 0; s < sides; s++) {
                GpuTexture t = device.createTexture("bsz_shadowcolor" + i + "_" + s, RT_ALL, shadowcolorFmt[i], res, res, 1, 1);
                scTex[i][s] = t;
                scView[i][s] = device.createTextureView(t);
                encoder.clearColorTexture(t, CLEAR_SHADOW_COLOR);
            }
            if (sides == 1) {
                scTex[i][1] = scTex[i][0];
                scView[i][1] = scView[i][0];
            }
            scReadIdx[i] = 0;
        }
    }

    private void ensurePackTextures(GpuDevice device, CommandEncoder encoder) {
        if (packTexturesReady || activeBundle == null) return;
        packTexturesReady = true;
        int maxDim = Math.min(BszpBundle.MAX_PNG_DIM, Math.max(1, device.getDeviceInfo().limits().maxTextureSize()));

        List<BszpBundle.CustomTexture> list = activeBundle.customTextures();
        GpuTextureView[] decoded = new GpuTextureView[list.size()];
        long totalDecodedPixels = 0L;
        for (int i = 0; i < list.size(); i++) {
            BszpBundle.CustomTexture ct = list.get(i);
            GpuTextureView view = null;
            for (int j = 0; j < i; j++) {
                if (decoded[j] != null && BszpBundle.samePngBytes(ct, list.get(j))) {
                    view = decoded[j];
                    break;
                }
            }
            if (view == null) {
                long remaining = BszpBundle.MAX_TOTAL_PNG_PIXELS - totalDecodedPixels;
                long est = (long) ct.pngWidth() * (long) ct.pngHeight();
                if (est <= 0L || est > remaining) {
                    System.err.println("[bloodstream-zip] WARN: skipping custom PNG " + ct.samplerName()
                        + " (cumulative pixel budget exceeded)");
                    continue;
                }
                view = decodeAndUploadPng(device, encoder, ct, i, maxDim, remaining);
                if (view != null) {
                    totalDecodedPixels += (long) view.getWidth(0) * (long) view.getHeight(0);
                }
            }
            decoded[i] = view;
            if (view == null) continue;

            CustomTexBinding binding = new CustomTexBinding(view, samplerFor(ct.linear(), ct.clamp()));
            customTexMap.put(ct.stage() + "|" + ct.samplerName(), binding);
            int ci = canonicalColortexIndex(ct.samplerName());
            if (ci >= 0) {
                customTexMap.putIfAbsent(ct.stage() + "|colortex" + ci, binding);
            }
            if (ct.stage().isEmpty() && "noisetex".equals(ct.samplerName())) {
                noiseView = binding.view;
                noiseSampler = binding.sampler;
            }
        }

        if (noiseView == null) {
            int res = Math.min(wantNoiseRes, maxDim);
            ByteBuffer buf = generateDeterministicNoise(res);
            procNoiseTex = device.createTexture("bsz_noisetex_" + res, STATIC_TEX, GpuFormat.RGBA8_UNORM, res, res, 1, 1);
            encoder.writeToTexture(procNoiseTex, buf, 0, 0, 0, 0, res, res);
            procNoiseView = device.createTextureView(procNoiseTex);
            noiseView = procNoiseView;
            noiseSampler = linearRepeat;
        }
    }

    private GpuTextureView decodeAndUploadPng(
        GpuDevice device, CommandEncoder encoder, BszpBundle.CustomTexture ct, int idx, int maxDim,
        long maxRemainingPixels
    ) {
        byte[] raw = ct.rawPngBytes();
        try {
            BszpBundle.validatePngHeader(raw, maxDim);
            try (NativeImage img = NativeImage.read(raw)) {
                int w = img.getWidth();
                int h = img.getHeight();
                long px = (long) w * (long) h;
                if (w <= 0 || h <= 0 || w > maxDim || h > maxDim
                    || px > BszpBundle.MAX_PNG_PIXELS || px > maxRemainingPixels) {
                    System.err.println("[bloodstream-zip] WARN: skipping oversized custom PNG " + ct.samplerName() + " (" + w + "x" + h + ")");
                    return null;
                }
                GpuTexture tex = device.createTexture(
                    "bsz_custom_" + idx + "_" + ct.samplerName(),
                    STATIC_TEX, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
                GpuTextureView view = null;
                boolean owned = false;
                try {
                    if (img.format().components() == 4) {
                        img.writeToGpuTexture(encoder, tex);
                    } else {
                        ByteBuffer rgba = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
                        for (int y = 0; y < h; y++) {
                            for (int x = 0; x < w; x++) {
                                int argb = img.getPixel(x, y);
                                rgba.put((byte) ((argb >>> 16) & 0xFF));
                                rgba.put((byte) ((argb >>> 8) & 0xFF));
                                rgba.put((byte) (argb & 0xFF));
                                rgba.put((byte) ((argb >>> 24) & 0xFF));
                            }
                        }
                        rgba.flip();
                        encoder.writeToTexture(tex, rgba, 0, 0, 0, 0, w, h);
                    }
                    view = device.createTextureView(tex);
                    ownedCustomTex.add(tex);
                    ownedCustomViews.add(view);
                    owned = true;
                    return view;
                } finally {
                    if (!owned) {
                        ownedCustomTex.remove(tex);
                        closeView(view);
                        closeTex(tex);
                    }
                }
            }
        } catch (IOException | IllegalArgumentException ex) {
            System.err.println("[bloodstream-zip] WARN: failed to decode custom PNG "
                + ct.stage() + "/" + ct.samplerName() + ": " + ex.getMessage());
            return null;
        }
    }

    private static ByteBuffer generateDeterministicNoise(int res) {
        ByteBuffer buf = ByteBuffer.allocateDirect(res * res * 4).order(ByteOrder.LITTLE_ENDIAN);
        int state = 0x5EED_BEEF ^ (res * 0x9E37_79B1);
        int count = res * res;
        for (int i = 0; i < count; i++) {
            state += 0x9E37_79B9;
            int z = state;
            z = (z ^ (z >>> 16)) * 0x85EB_CA6B;
            z = (z ^ (z >>> 13)) * 0xC2B2_AE35;
            z ^= (z >>> 16);
            buf.putInt(z);
        }
        buf.flip();
        return buf;
    }

    private CompiledRenderPipeline getOrCompileMipDown(GpuDevice device, GpuFormat fmt) {
        CompiledRenderPipeline cached = mipDownPipes.get(fmt);
        if (cached != null) return cached;
        try {
            if (helperVertSpv == null) {
                helperVertSpv = BloodstreamShaderc.compileSingle(
                    "bsz_helper.vert", ShaderType.VERTEX, FULLSCREEN_HELPER_VERT, helperCacheDir, helperEnv);
            }
            if (mipDownFragSpv == null) {
                mipDownFragSpv = BloodstreamShaderc.compileSingle(
                    "bsz_mipdown.frag", ShaderType.FRAGMENT, MIP_DOWN_FRAG, helperCacheDir, helperEnv);
            }
            RenderPassLayout layout = getOrCreateLayout(List.of(fmt), null);
            CompiledRenderPipeline p = compileSimpleHelper(
                device, "bsz:mipdown_" + fmt.name(), helperVertSpv, mipDownFragSpv,
                new DepthStencilState(CompareOp.ALWAYS_PASS, false),
                List.of(ColorTargetState.DEFAULT), layout.subpass(0));
            mipDownPipes.put(fmt, p);
            return p;
        } catch (ShaderCompileException | RuntimeException ex) {
            System.err.println("[bloodstream-zip] WARN: mipdown pipeline failed for " + fmt + ": " + ex.getMessage());
            return null;
        }
    }

    private CompiledRenderPipeline getOrCompileBlit(GpuDevice device, GpuFormat fmt) {
        CompiledRenderPipeline cached = blitPipes.get(fmt);
        if (cached != null) return cached;
        try {
            if (helperVertSpv == null) {
                helperVertSpv = BloodstreamShaderc.compileSingle(
                    "bsz_helper.vert", ShaderType.VERTEX, FULLSCREEN_HELPER_VERT, helperCacheDir, helperEnv);
            }
            if (blitFragSpv == null) {
                blitFragSpv = BloodstreamShaderc.compileSingle(
                    "bsz_blit.frag", ShaderType.FRAGMENT, BLIT_FRAG, helperCacheDir, helperEnv);
            }
            RenderPassLayout layout = getOrCreateLayout(List.of(fmt), null);
            CompiledRenderPipeline p = compileSimpleHelper(
                device, "bsz:blit_" + fmt.name(), helperVertSpv, blitFragSpv,
                new DepthStencilState(CompareOp.ALWAYS_PASS, false),
                List.of(ColorTargetState.DEFAULT), layout.subpass(0));
            blitPipes.put(fmt, p);
            return p;
        } catch (ShaderCompileException | RuntimeException ex) {
            System.err.println("[bloodstream-zip] WARN: blit pipeline failed for " + fmt + ": " + ex.getMessage());
            return null;
        }
    }

    private CompiledRenderPipeline getOrCompileDepthInvert(GpuDevice device) {
        if (depthInvertPipe != null) return depthInvertPipe;
        try {
            if (helperVertSpv == null) {
                helperVertSpv = BloodstreamShaderc.compileSingle(
                    "bsz_helper.vert", ShaderType.VERTEX, FULLSCREEN_HELPER_VERT, helperCacheDir, helperEnv);
            }
            if (depthInvertFragSpv == null) {
                depthInvertFragSpv = BloodstreamShaderc.compileSingle(
                    "bsz_depth_invert.frag", ShaderType.FRAGMENT, DEPTH_INVERT_FRAG, helperCacheDir, helperEnv);
            }
            if (depthOnlyLayout == null) {
                depthOnlyLayout = getOrCreateLayout(List.of(), GpuFormat.D32_FLOAT);
            }
            depthInvertPipe = compileSimpleHelper(
                device, "bsz:depth_invert", helperVertSpv, depthInvertFragSpv,
                new DepthStencilState(CompareOp.ALWAYS_PASS, true),
                List.of(), depthOnlyLayout.subpass(0));
            return depthInvertPipe;
        } catch (ShaderCompileException | RuntimeException ex) {
            System.err.println("[bloodstream-zip] WARN: depth_invert pipeline failed: " + ex.getMessage());
            return null;
        }
    }

    private static CompiledRenderPipeline compileSimpleHelper(
        GpuDevice device, String name, byte[] vsSpv, byte[] fsSpv,
        DepthStencilState ds, List<ColorTargetState> cts, RenderPassLayout.Subpass subpass
    ) throws ShaderCompileException {
        try (SpvModule vs = RenderpearlWorldBridge.createSpvModule(device, name + ".vert", vsSpv, ShaderType.VERTEX, "main");
             SpvModule fs = RenderpearlWorldBridge.createSpvModule(device, name + ".frag", fsSpv, ShaderType.FRAGMENT, "main")) {
            List<CreateInfo.Uniform> unis = List.of(
                new CreateInfo.Uniform("uSrc", 0, 0, UniformType.COMBINED_IMAGE_SAMPLER, null));
            CreateInfo ci = new CreateInfo(
                name, List.of(vs, fs), List.of(), List.of(), unis,
                0, ds, PolygonMode.FILL, false, cts, PrimitiveTopology.TRIANGLES, subpass);
            CompiledRenderPipeline p = device.compilePipeline(ci).finishCompile();
            if (p == null) {
                throw new ShaderCompileException("finishCompile returned null for " + name);
            }
            return p;
        }
    }

    private static GpuTexture create1x1Rgba8(
        GpuDevice device, CommandEncoder encoder, String name, int r, int g, int b, int a
    ) {
        GpuTexture tex = device.createTexture(name, STATIC_TEX, GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
        ByteBuffer buf = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) r).put((byte) g).put((byte) b).put((byte) a).flip();
        encoder.writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
        return tex;
    }

    private static int computeMipCount(int w, int h) {
        int m = Math.max(w, h);
        return 32 - Integer.numberOfLeadingZeros(Math.max(1, m));
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    private void closeViewportTargets() {
        depthView0 = closeView(depthView0); depthTex0 = closeTex(depthTex0);
        depthView1 = closeView(depthView1); depthTex1 = closeTex(depthTex1);
        depthView2 = closeView(depthView2); depthTex2 = closeTex(depthTex2);
        for (int c = 0; c < COLORTEX_COUNT; c++) {
            for (int s = 0; s < 2; s++) {
                if (ctMipView[c][s] != null) {
                    for (int m = 0; m < ctMipView[c][s].length; m++) {
                        if (ctMipView[c][s][m] != ctSampleView[c][s]) {
                            closeView(ctMipView[c][s][m]);
                        }
                    }
                    ctMipView[c][s] = null;
                }
                ctSampleView[c][s] = closeView(ctSampleView[c][s]);
                ctTex[c][s] = closeTex(ctTex[c][s]);
                ctMipDirty[c][s] = false;
            }
            if (ctScratchMipView[c] != null) {
                for (GpuTextureView v : ctScratchMipView[c]) closeView(v);
                ctScratchMipView[c] = null;
            }
            ctScratchTex[c] = closeTex(ctScratchTex[c]);
            ctW[c] = 0;
            ctH[c] = 0;
            ctMips[c] = 0;
        }
        width = 0;
        height = 0;
        pendingClears.resetViewport();
    }

    private void closeShadowTargets() {
        shadowView0 = closeView(shadowView0); shadowTex0 = closeTex(shadowTex0);
        shadowView1 = closeView(shadowView1); shadowTex1 = closeTex(shadowTex1);
        for (int i = 0; i < SHADOWCOLOR_COUNT; i++) {
            if (scView[i][1] != scView[i][0]) closeView(scView[i][1]);
            if (scTex[i][1] != scTex[i][0]) closeTex(scTex[i][1]);
            scView[i][1] = null; scTex[i][1] = null;
            scView[i][0] = closeView(scView[i][0]);
            scTex[i][0] = closeTex(scTex[i][0]);
        }
        shadowRes = 0;
        pendingClears.resetShadow();
    }

    private void closePackTextures() {
        customTexMap.clear();
        for (GpuTextureView v : ownedCustomViews) closeView(v);
        for (GpuTexture t : ownedCustomTex) closeTex(t);
        ownedCustomViews.clear();
        ownedCustomTex.clear();
        procNoiseView = closeView(procNoiseView);
        procNoiseTex = closeTex(procNoiseTex);
        noiseView = null;
        noiseSampler = null;
        packTexturesReady = false;
    }

    @Override
    public void close() {
        closeViewportTargets();
        closeShadowTargets();
        closePackTextures();
        blockIdLutView = closeView(blockIdLutView);
        blockIdLutTex = closeTex(blockIdLutTex);
        lutW = 0; lutH = 0;
        uploadedAtlasSeq = -1L;
        uploadedBundleSeq = -1L;
        for (CompiledRenderPipeline p : mipDownPipes.values()) closePipe(p);
        mipDownPipes.clear();
        for (CompiledRenderPipeline p : blitPipes.values()) closePipe(p);
        blitPipes.clear();
        depthInvertPipe = closePipe(depthInvertPipe);
        whiteView = closeView(whiteView); whiteTex = closeTex(whiteTex);
        blackView = closeView(blackView); blackTex = closeTex(blackTex);
        flatNormalView = closeView(flatNormalView); flatNormalTex = closeTex(flatNormalTex);
        depthOneView = closeView(depthOneView); depthOneTex = closeTex(depthOneTex);
        zeroSintView = closeView(zeroSintView); zeroSintTex = closeTex(zeroSintTex);
        zeroUintView = closeView(zeroUintView); zeroUintTex = closeTex(zeroUintTex);
        nearestClamp = closeSampler(nearestClamp);
        linearClamp = closeSampler(linearClamp);
        nearestRepeat = closeSampler(nearestRepeat);
        linearRepeat = closeSampler(linearRepeat);
        layoutCache.clear();
        depthOnlyLayout = null;
        activeBundle = null;
        Arrays.fill(readIdx, 0);
        Arrays.fill(scReadIdx, 0);
        pendingClears.resetAll();
    }

    private static GpuTextureView closeView(GpuTextureView v) {
        if (v != null && !v.isClosed()) v.close();
        return null;
    }

    private static GpuTexture closeTex(GpuTexture t) {
        if (t != null && !t.isClosed()) t.close();
        return null;
    }

    private static GpuSampler closeSampler(GpuSampler s) {
        if (s != null && !s.isClosed()) s.close();
        return null;
    }

    private static CompiledRenderPipeline closePipe(CompiledRenderPipeline p) {
        if (p != null && !p.isClosed()) p.close();
        return null;
    }
}