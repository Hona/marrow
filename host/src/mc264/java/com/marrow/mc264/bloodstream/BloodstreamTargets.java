package com.marrow.mc264.bloodstream;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.OptionalDouble;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * Owns all Bloodstream v2 offscreen {@link GpuTexture}s, {@link GpuTextureView}s,
 * {@link GpuSampler}s, single-subpass {@link RenderPassLayout}s (all {@code <= 4} MRT,
 * {@code D32_FLOAT} depth, Vulkan + Metal 3 safe), and cached immutable
 * {@link RenderPassDescriptor}s (zero per-frame descriptor/builder allocations).
 */
final class BloodstreamTargets implements AutoCloseable {
    static final int SKY_LUT_W = 192;
    static final int SKY_LUT_H = 108;
    static final int COLOR_SHADOW_SIZE = 1024;
    static final int BLOOM_LEVELS = 5;

    static final Vector4fc CLEAR_ZERO = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    static final Vector4fc CLEAR_TRANSMIT = new Vector4f(0.0f, 0.0f, 0.0f, 1.0f);
    static final Vector4fc CLEAR_COLOR_SHADOW = new Vector4f(1.0f, 1.0f, 1.0f, 0.0f);
    // Fits cleanly below R16_FLOAT max (65504); matches BS_HALF_DEPTH_SKY in bs_common.glsl.
    static final Vector4fc CLEAR_FAR_DEPTH = new Vector4f(60000.0f, 0.0f, 0.0f, 0.0f);

    private static final int RT_SAMPLE = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING;
    private static final int RT_SAMPLE_DST = RT_SAMPLE | GpuTexture.USAGE_COPY_DST;
    private static final int RT_SAMPLE_SRC = RT_SAMPLE | GpuTexture.USAGE_COPY_SRC;
    private static final int RT_SAMPLE_COPY = RT_SAMPLE | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST;

    // Cached single-subpass RenderPassLayouts (immutable, identity-checked by pipeline redirection).
    final RenderPassLayout shadowLayout = RenderPassLayout.simple("bs_shadow", GpuFormat.D32_FLOAT);
    final RenderPassLayout.Subpass shadowSubpass = shadowLayout.subpass(0);

    final RenderPassLayout colorShadowLayout = RenderPassLayout.simple(
        "bs_color_shadow", GpuFormat.RGBA16_FLOAT, GpuFormat.D32_FLOAT);

    final RenderPassLayout gbufferLayout = RenderPassLayout.simple(
        "bs_gbuffer",
        GpuFormat.RGBA8_UNORM,
        GpuFormat.RGB10A2_UNORM,
        GpuFormat.RGBA8_UNORM,
        GpuFormat.RGBA8_UNORM,
        GpuFormat.D32_FLOAT);
    final RenderPassLayout.Subpass gbufferSubpass = gbufferLayout.subpass(0);

    // RG11B10_FLOAT (4 B/px, 2x lower bandwidth than RGBA16_FLOAT) for hdrOpaque and hdrScene:
    // no vanilla world pipeline uses DST_ALPHA, and all Bloodstream consumers read .rgb only.
    // taaTex[2] stays RGBA16_FLOAT for zero temporal accumulation drift.
    final RenderPassLayout hdrLayout = RenderPassLayout.simple("bs_hdr", GpuFormat.RG11B10_FLOAT);
    final RenderPassLayout rgba16fLayout = RenderPassLayout.simple("bs_rgba16f", GpuFormat.RGBA16_FLOAT);
    // R16_FLOAT half-res linear depth is 8x smaller than full-res D32_FLOAT (fits in L2 for SSR/GI/vol).
    final RenderPassLayout giLayout = RenderPassLayout.simple("bs_gi", GpuFormat.RGBA16_FLOAT, GpuFormat.R16_FLOAT);
    final RenderPassLayout volLayout = RenderPassLayout.simple("bs_vol", GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA16_FLOAT);

    final RenderPassLayout hdrTranslucentLayout = RenderPassLayout.simple(
        "bs_hdr_translucent", GpuFormat.RG11B10_FLOAT, GpuFormat.D32_FLOAT);
    final RenderPassLayout.Subpass hdrTranslucentSubpass = hdrTranslucentLayout.subpass(0);
    // Dedicated depth-only layout (distinct from shadowLayout, whose subpass is identity-checked).
    final RenderPassLayout waterDepthLayout = RenderPassLayout.simple("bs_water_depth", GpuFormat.D32_FLOAT);
    final RenderPassLayout.Subpass waterDepthSubpass = waterDepthLayout.subpass(0);

    final RenderPassLayout bloomLayout = RenderPassLayout.simple("bs_bloom", GpuFormat.RG11B10_FLOAT);
    final RenderPassLayout exposureLayout = RenderPassLayout.simple("bs_exposure", GpuFormat.R16_FLOAT);

    private GpuFormat finalColorFormat;
    private RenderPassLayout finalLayout;

    // Samplers.
    GpuSampler nearestClamp;
    GpuSampler linearClamp;
    GpuSampler nearestRepeat;
    GpuSampler linearRepeat;

    // Viewport dimensions.
    int width;
    int height;
    int halfW;
    int halfH;

    // Shadow atlas (reallocated only when dimensions change).
    int shadowW;
    int shadowH;
    GpuTexture shadowAtlasTex;
    GpuTextureView shadowAtlasView;
    boolean shadowAtlasCleared;
    RenderPassDescriptor shadowClearDesc;
    RenderPassDescriptor shadowLoadDesc;

    // Lazy colored translucent shadow map (crimson/overdrive).
    GpuTexture colorShadowTex;
    GpuTextureView colorShadowView;
    GpuTexture colorShadowDepthTex;
    GpuTextureView colorShadowDepthView;
    RenderPassDescriptor colorShadowDesc;

    // Full-res 4-MRT G-buffer + opaque depth.
    GpuTexture gbuf0Tex, gbuf1Tex, gbuf2Tex, gbuf3Tex, opaqueDepthTex;
    GpuTextureView gbuf0View, gbuf1View, gbuf2View, gbuf3View, opaqueDepthView;
    RenderPassDescriptor gbufferDesc;

    // Fixed-size sky LUT (192x108) and 1x1 exposure ping-pong.
    GpuTexture skyLutTex;
    GpuTextureView skyLutView;
    RenderPassDescriptor skyLutDesc;
    boolean skyLutValid;
    final GpuTexture[] exposureTex = new GpuTexture[2];
    final GpuTextureView[] exposureView = new GpuTextureView[2];
    final RenderPassDescriptor[] exposureDesc = new RenderPassDescriptor[2];

    // Half-res ping-pong GI & volumetrics.
    final GpuTexture[] giTex = new GpuTexture[2];
    final GpuTextureView[] giView = new GpuTextureView[2];
    final GpuTexture[] giDepthTex = new GpuTexture[2];
    final GpuTextureView[] giDepthView = new GpuTextureView[2];
    final RenderPassDescriptor[] giDesc = new RenderPassDescriptor[2];
    final GpuTexture[] cloudTex = new GpuTexture[2];
    final GpuTextureView[] cloudView = new GpuTextureView[2];
    final GpuTexture[] volFogTex = new GpuTexture[2];
    final GpuTextureView[] volFogView = new GpuTextureView[2];
    final RenderPassDescriptor[] volDesc = new RenderPassDescriptor[2];

    // Full-res HDR (RG11B10_FLOAT) & TAA ping-pong (RGBA16_FLOAT).
    GpuTexture hdrOpaqueTex, hdrSceneTex;
    GpuTextureView hdrOpaqueView, hdrSceneView;
    // Lazy full-res D32_FLOAT scratch depth for mixed water + non-water translucent frames:
    // holds frontmost water depth in Pass 6a, then opaque + behind-water translucent depth in Pass 6b.
    GpuTexture waterDepthTex;
    GpuTextureView waterDepthView;
    RenderPassDescriptor waterDepthDesc;
    RenderPassDescriptor deferredOpaqueDesc;
    RenderPassDescriptor deferredDirectDesc;
    final GpuTexture[] taaTex = new GpuTexture[2];
    final GpuTextureView[] taaView = new GpuTextureView[2];
    final RenderPassDescriptor[] taaDesc = new RenderPassDescriptor[2];

    // Lazy RG11B10_FLOAT prevHdr copy used only when TAA is manually disabled on Pulse..Overdrive
    // while GI or wet-SSR (ssrSteps >= 12) still needs prevHdr (matches hdrScene's 4 B/px block size).
    GpuTexture prevHdrFallbackTex;
    GpuTextureView prevHdrFallbackView;

    // 5 SEPARATE bloom textures (never same-texture mip-to-mip).
    final GpuTexture[] bloomTex = new GpuTexture[BLOOM_LEVELS];
    final GpuTextureView[] bloomView = new GpuTextureView[BLOOM_LEVELS];
    final RenderPassDescriptor[] bloomDownDesc = new RenderPassDescriptor[BLOOM_LEVELS];
    final RenderPassDescriptor[] bloomUpDesc = new RenderPassDescriptor[BLOOM_LEVELS];
    final int[] bloomW = new int[BLOOM_LEVELS];
    final int[] bloomH = new int[BLOOM_LEVELS];

    // Lazily allocated full-res optional targets.
    GpuTexture styleTex;
    GpuTextureView styleView;
    RenderPassDescriptor styleDesc;
    GpuTexture prevFinalTex;
    GpuTextureView prevFinalView;
    private GpuFormat prevFinalFormat;
    boolean hasPrevFinal;

    // Cached descriptors referencing Minecraft's borrowed mainColor/mainDepth views.
    private GpuTextureView cachedTransDepthView;
    private RenderPassDescriptor cachedTransDesc;
    private GpuTextureView cachedFinalColorView;
    private RenderPassDescriptor cachedFinalDesc;

    RenderPassLayout finalLayout(GpuFormat colorFormat) {
        if (finalLayout == null || finalColorFormat != colorFormat) {
            finalColorFormat = colorFormat;
            finalLayout = RenderPassLayout.simple("bs_final_" + colorFormat.name(), colorFormat);
            cachedFinalColorView = null;
            cachedFinalDesc = null;
        }
        return finalLayout;
    }

    RenderPassDescriptor hdrTranslucentDesc(GpuTextureView mainDepthView) {
        if (cachedTransDesc == null || cachedTransDepthView != mainDepthView) {
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(
                () -> "bs:hdr_translucent", hdrTranslucentLayout);
            b.withAttachment(hdrSceneView);
            b.withAttachment(mainDepthView);
            cachedTransDesc = b.build();
            cachedTransDepthView = mainDepthView;
        }
        return cachedTransDesc;
    }

    RenderPassDescriptor finalDesc(GpuTextureView mainColorView, GpuFormat colorFormat) {
        if (cachedFinalDesc == null || cachedFinalColorView != mainColorView || finalColorFormat != colorFormat) {
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(
                () -> "bs:final", finalLayout(colorFormat));
            b.withAttachmentDontLoad(mainColorView);
            cachedFinalDesc = b.build();
            cachedFinalColorView = mainColorView;
        }
        return cachedFinalDesc;
    }

    /**
     * Ensures samplers, fixed-size targets, and viewport-sized targets exist.
     *
     * @return {@code true} if viewport-sized targets were (re)allocated (caller must reset temporal history).
     */
    boolean ensureViewport(GpuDevice device, CommandEncoder encoder, int w, int h) {
        ensureSamplers(device);
        ensureFixed(device, encoder);

        if (width == w && height == h && gbuf0Tex != null) {
            return false;
        }
        closeViewportTargets();
        width = w;
        height = h;
        halfW = Math.max(1, w / 2);
        halfH = Math.max(1, h / 2);

        gbuf0Tex = device.createTexture("bs_gbuf0", RT_SAMPLE, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
        gbuf0View = device.createTextureView(gbuf0Tex);
        gbuf1Tex = device.createTexture("bs_gbuf1", RT_SAMPLE, GpuFormat.RGB10A2_UNORM, w, h, 1, 1);
        gbuf1View = device.createTextureView(gbuf1Tex);
        gbuf2Tex = device.createTexture("bs_gbuf2", RT_SAMPLE, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
        gbuf2View = device.createTextureView(gbuf2Tex);
        gbuf3Tex = device.createTexture("bs_gbuf3", RT_SAMPLE, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
        gbuf3View = device.createTextureView(gbuf3Tex);
        opaqueDepthTex = device.createTexture("bs_opaque_depth", RT_SAMPLE_SRC, GpuFormat.D32_FLOAT, w, h, 1, 1);
        opaqueDepthView = device.createTextureView(opaqueDepthTex);
        {
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bs:gbuffer", gbufferLayout);
            b.withAttachment(gbuf0View, CLEAR_ZERO);
            b.withAttachment(gbuf1View, CLEAR_ZERO);
            b.withAttachment(gbuf2View, CLEAR_ZERO);
            b.withAttachment(gbuf3View, CLEAR_ZERO);
            b.withAttachment(opaqueDepthView, 0.0f);
            gbufferDesc = b.build();
        }

        for (int i = 0; i < 2; i++) {
            giTex[i] = device.createTexture("bs_gi_" + i, RT_SAMPLE_DST, GpuFormat.RGBA16_FLOAT, halfW, halfH, 1, 1);
            giView[i] = device.createTextureView(giTex[i]);
            encoder.clearColorTexture(giTex[i], CLEAR_TRANSMIT);

            giDepthTex[i] = device.createTexture("bs_gi_depth_" + i, RT_SAMPLE_DST, GpuFormat.R16_FLOAT, halfW, halfH, 1, 1);
            giDepthView[i] = device.createTextureView(giDepthTex[i]);
            encoder.clearColorTexture(giDepthTex[i], CLEAR_FAR_DEPTH);

            RenderPassDescriptor.Builder gb = RenderPassDescriptor.builder(() -> "bs:gi", giLayout);
            gb.withAttachmentDontLoad(giView[i]);
            gb.withAttachmentDontLoad(giDepthView[i]);
            giDesc[i] = gb.build();

            cloudTex[i] = device.createTexture("bs_cloud_" + i, RT_SAMPLE_DST, GpuFormat.RGBA16_FLOAT, halfW, halfH, 1, 1);
            cloudView[i] = device.createTextureView(cloudTex[i]);
            encoder.clearColorTexture(cloudTex[i], CLEAR_TRANSMIT);

            volFogTex[i] = device.createTexture("bs_vol_fog_" + i, RT_SAMPLE_DST, GpuFormat.RGBA16_FLOAT, halfW, halfH, 1, 1);
            volFogView[i] = device.createTextureView(volFogTex[i]);
            encoder.clearColorTexture(volFogTex[i], CLEAR_TRANSMIT);

            RenderPassDescriptor.Builder vb = RenderPassDescriptor.builder(() -> "bs:volumetrics", volLayout);
            vb.withAttachmentDontLoad(cloudView[i]);
            vb.withAttachmentDontLoad(volFogView[i]);
            volDesc[i] = vb.build();

            taaTex[i] = device.createTexture("bs_taa_" + i, RT_SAMPLE_DST, GpuFormat.RGBA16_FLOAT, w, h, 1, 1);
            taaView[i] = device.createTextureView(taaTex[i]);
            encoder.clearColorTexture(taaTex[i], CLEAR_ZERO);

            RenderPassDescriptor.Builder tb = RenderPassDescriptor.builder(() -> "bs:taa", rgba16fLayout);
            tb.withAttachmentDontLoad(taaView[i]);
            taaDesc[i] = tb.build();
        }

        hdrOpaqueTex = device.createTexture("bs_hdr_opaque", RT_SAMPLE_COPY, GpuFormat.RG11B10_FLOAT, w, h, 1, 1);
        hdrOpaqueView = device.createTextureView(hdrOpaqueTex);
        hdrSceneTex = device.createTexture("bs_hdr_scene", RT_SAMPLE_COPY, GpuFormat.RG11B10_FLOAT, w, h, 1, 1);
        hdrSceneView = device.createTextureView(hdrSceneTex);
        {
            RenderPassDescriptor.Builder b0 = RenderPassDescriptor.builder(() -> "bs:deferred", hdrLayout);
            b0.withAttachmentDontLoad(hdrOpaqueView);
            deferredOpaqueDesc = b0.build();
            RenderPassDescriptor.Builder b1 = RenderPassDescriptor.builder(() -> "bs:deferred", hdrLayout);
            b1.withAttachmentDontLoad(hdrSceneView);
            deferredDirectDesc = b1.build();
        }

        int bw = w;
        int bh = h;
        for (int i = 0; i < BLOOM_LEVELS; i++) {
            bw = Math.max(1, bw / 2);
            bh = Math.max(1, bh / 2);
            bloomW[i] = bw;
            bloomH[i] = bh;
            bloomTex[i] = device.createTexture("bs_bloom_" + i, RT_SAMPLE_DST, GpuFormat.RG11B10_FLOAT, bw, bh, 1, 1);
            bloomView[i] = device.createTextureView(bloomTex[i]);
            encoder.clearColorTexture(bloomTex[i], CLEAR_ZERO);

            RenderPassDescriptor.Builder db = RenderPassDescriptor.builder(() -> "bs:bloom_down", bloomLayout);
            db.withAttachmentDontLoad(bloomView[i]);
            bloomDownDesc[i] = db.build();

            RenderPassDescriptor.Builder ub = RenderPassDescriptor.builder(() -> "bs:bloom_up", bloomLayout);
            ub.withAttachment(bloomView[i]); // LoadOp.LOAD for additive upsample
            bloomUpDesc[i] = ub.build();
        }

        hasPrevFinal = false;
        skyLutValid = false;
        return true;
    }

    /**
     * Ensures {@code shadowAtlas} matches {@code (wantW, wantH)}, reallocating only when dimensions change.
     *
     * @return {@code true} if reallocated (caller must invalidate shadow cascade cache).
     */
    boolean ensureShadowAtlas(GpuDevice device, CommandEncoder encoder, int wantW, int wantH) {
        if (shadowAtlasTex != null && shadowW == wantW && shadowH == wantH) {
            return false;
        }
        shadowAtlasView = closeView(shadowAtlasView);
        shadowAtlasTex = closeTex(shadowAtlasTex);
        shadowW = wantW;
        shadowH = wantH;
        shadowAtlasTex = device.createTexture("bs_shadow_atlas", RT_SAMPLE_DST, GpuFormat.D32_FLOAT, wantW, wantH, 1, 1);
        shadowAtlasView = device.createTextureView(shadowAtlasTex);
        encoder.clearDepthTexture(shadowAtlasTex, 0.0);
        shadowAtlasCleared = true;

        RenderPassDescriptor.Builder bc = RenderPassDescriptor.builder(() -> "bs:shadow_atlas", shadowLayout);
        bc.withAttachment(shadowAtlasView, 0.0f);
        shadowClearDesc = bc.build();

        RenderPassDescriptor.Builder bl = RenderPassDescriptor.builder(() -> "bs:shadow_atlas", shadowLayout);
        bl.withAttachment(shadowAtlasView);
        shadowLoadDesc = bl.build();
        return true;
    }

    void ensureColorShadow(GpuDevice device) {
        if (colorShadowTex != null) {
            return;
        }
        colorShadowTex = device.createTexture(
            "bs_color_shadow", RT_SAMPLE, GpuFormat.RGBA16_FLOAT, COLOR_SHADOW_SIZE, COLOR_SHADOW_SIZE, 1, 1);
        colorShadowView = device.createTextureView(colorShadowTex);
        colorShadowDepthTex = device.createTexture(
            "bs_color_shadow_depth", GpuTexture.USAGE_RENDER_ATTACHMENT, GpuFormat.D32_FLOAT,
            COLOR_SHADOW_SIZE, COLOR_SHADOW_SIZE, 1, 1);
        colorShadowDepthView = device.createTextureView(colorShadowDepthTex);

        RenderPassDescriptor.Builder cb = RenderPassDescriptor.builder(() -> "bs:color_shadow", colorShadowLayout);
        cb.withAttachment(colorShadowView, CLEAR_COLOR_SHADOW);
        cb.withAttachmentDontStore(colorShadowDepthView, 0.0f);
        colorShadowDesc = cb.build();
    }

    GpuTextureView ensureWaterDepth(GpuDevice device) {
        if (waterDepthTex == null) {
            waterDepthTex = device.createTexture(
                "bs_water_depth", RT_SAMPLE_COPY, GpuFormat.D32_FLOAT, width, height, 1, 1);
            waterDepthView = device.createTextureView(waterDepthTex);
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(
                () -> "bs:water_depth", waterDepthLayout);
            b.withAttachment(waterDepthView);
            waterDepthDesc = b.build();
        }
        return waterDepthView;
    }

    GpuTexture ensurePrevHdrFallback(GpuDevice device) {
        if (prevHdrFallbackTex == null) {
            prevHdrFallbackTex = device.createTexture(
                "bs_prev_hdr_fallback",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RG11B10_FLOAT, width, height, 1, 1);
            prevHdrFallbackView = device.createTextureView(prevHdrFallbackTex);
        }
        return prevHdrFallbackTex;
    }

    GpuTextureView ensureStyleTex(GpuDevice device) {
        if (styleTex == null) {
            styleTex = device.createTexture("bs_style", RT_SAMPLE, GpuFormat.RGBA16_FLOAT, width, height, 1, 1);
            styleView = device.createTextureView(styleTex);
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bs:style_post", rgba16fLayout);
            b.withAttachmentDontLoad(styleView);
            styleDesc = b.build();
        }
        return styleView;
    }

    GpuTexture ensurePrevFinalTex(GpuDevice device, GpuFormat format) {
        if (prevFinalTex == null || prevFinalFormat != format) {
            prevFinalView = closeView(prevFinalView);
            prevFinalTex = closeTex(prevFinalTex);
            prevFinalFormat = format;
            prevFinalTex = device.createTexture(
                "bs_prev_final",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                format, width, height, 1, 1);
            prevFinalView = device.createTextureView(prevFinalTex);
            hasPrevFinal = false;
        }
        return prevFinalTex;
    }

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

    private void ensureFixed(GpuDevice device, CommandEncoder encoder) {
        if (skyLutTex == null) {
            skyLutTex = device.createTexture(
                "bs_sky_lut", RT_SAMPLE, GpuFormat.RGBA16_FLOAT, SKY_LUT_W, SKY_LUT_H, 1, 1);
            skyLutView = device.createTextureView(skyLutTex);
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bs:sky_lut", rgba16fLayout);
            b.withAttachmentDontLoad(skyLutView);
            skyLutDesc = b.build();
            skyLutValid = false;
        }
        if (exposureTex[0] == null) {
            short one = Float.floatToFloat16(1.0f);
            for (int i = 0; i < 2; i++) {
                exposureTex[i] = device.createTexture(
                    "bs_exposure_" + i, RT_SAMPLE_DST, GpuFormat.R16_FLOAT, 1, 1, 1, 1);
                exposureView[i] = device.createTextureView(exposureTex[i]);
                ByteBuffer buf = ByteBuffer.allocateDirect(2).order(ByteOrder.LITTLE_ENDIAN);
                buf.putShort(one).flip();
                encoder.writeToTexture(exposureTex[i], buf, 0, 0, 0, 0, 1, 1);

                RenderPassDescriptor.Builder eb = RenderPassDescriptor.builder(() -> "bs:exposure", exposureLayout);
                eb.withAttachmentDontLoad(exposureView[i]);
                exposureDesc[i] = eb.build();
            }
        }
    }

    private void closeViewportTargets() {
        gbufferDesc = null;
        gbuf0View = closeView(gbuf0View); gbuf0Tex = closeTex(gbuf0Tex);
        gbuf1View = closeView(gbuf1View); gbuf1Tex = closeTex(gbuf1Tex);
        gbuf2View = closeView(gbuf2View); gbuf2Tex = closeTex(gbuf2Tex);
        gbuf3View = closeView(gbuf3View); gbuf3Tex = closeTex(gbuf3Tex);
        opaqueDepthView = closeView(opaqueDepthView); opaqueDepthTex = closeTex(opaqueDepthTex);
        for (int i = 0; i < 2; i++) {
            giDesc[i] = null; volDesc[i] = null; taaDesc[i] = null;
            giView[i] = closeView(giView[i]); giTex[i] = closeTex(giTex[i]);
            giDepthView[i] = closeView(giDepthView[i]); giDepthTex[i] = closeTex(giDepthTex[i]);
            cloudView[i] = closeView(cloudView[i]); cloudTex[i] = closeTex(cloudTex[i]);
            volFogView[i] = closeView(volFogView[i]); volFogTex[i] = closeTex(volFogTex[i]);
            taaView[i] = closeView(taaView[i]); taaTex[i] = closeTex(taaTex[i]);
        }
        deferredOpaqueDesc = null;
        deferredDirectDesc = null;
        hdrOpaqueView = closeView(hdrOpaqueView); hdrOpaqueTex = closeTex(hdrOpaqueTex);
        hdrSceneView = closeView(hdrSceneView); hdrSceneTex = closeTex(hdrSceneTex);
        waterDepthDesc = null;
        waterDepthView = closeView(waterDepthView); waterDepthTex = closeTex(waterDepthTex);
        prevHdrFallbackView = closeView(prevHdrFallbackView); prevHdrFallbackTex = closeTex(prevHdrFallbackTex);
        for (int i = 0; i < BLOOM_LEVELS; i++) {
            bloomDownDesc[i] = null; bloomUpDesc[i] = null;
            bloomView[i] = closeView(bloomView[i]); bloomTex[i] = closeTex(bloomTex[i]);
            bloomW[i] = 0;
            bloomH[i] = 0;
        }
        styleDesc = null;
        styleView = closeView(styleView); styleTex = closeTex(styleTex);
        prevFinalView = closeView(prevFinalView); prevFinalTex = closeTex(prevFinalTex);
        prevFinalFormat = null;
        hasPrevFinal = false;
        cachedTransDepthView = null;
        cachedTransDesc = null;
        cachedFinalColorView = null;
        cachedFinalDesc = null;
        width = 0;
        height = 0;
        halfW = 0;
        halfH = 0;
    }

    @Override
    public void close() {
        closeViewportTargets();
        shadowClearDesc = null; shadowLoadDesc = null;
        shadowAtlasView = closeView(shadowAtlasView); shadowAtlasTex = closeTex(shadowAtlasTex);
        shadowW = 0; shadowH = 0; shadowAtlasCleared = false;
        colorShadowDesc = null;
        colorShadowView = closeView(colorShadowView); colorShadowTex = closeTex(colorShadowTex);
        colorShadowDepthView = closeView(colorShadowDepthView); colorShadowDepthTex = closeTex(colorShadowDepthTex);
        skyLutDesc = null; skyLutValid = false;
        skyLutView = closeView(skyLutView); skyLutTex = closeTex(skyLutTex);
        for (int i = 0; i < 2; i++) {
            exposureDesc[i] = null;
            exposureView[i] = closeView(exposureView[i]); exposureTex[i] = closeTex(exposureTex[i]);
        }
        nearestClamp = closeSampler(nearestClamp);
        linearClamp = closeSampler(linearClamp);
        nearestRepeat = closeSampler(nearestRepeat);
        linearRepeat = closeSampler(linearRepeat);
    }

    private static GpuTextureView closeView(GpuTextureView v) {
        if (v != null && !v.isClosed()) {
            v.close();
        }
        return null;
    }

    private static GpuTexture closeTex(GpuTexture t) {
        if (t != null && !t.isClosed()) {
            t.close();
        }
        return null;
    }

    private static GpuSampler closeSampler(GpuSampler s) {
        if (s != null && !s.isClosed()) {
            s.close();
        }
        return null;
    }
}