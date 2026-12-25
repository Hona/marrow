package com.marrow.mc264.bloodstream;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.mc264.RenderpearlWorldBridge;
import com.marrow.mc264.TerrainShaderHooks;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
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
import com.mojang.renderpearl.util.ShaderCompileException;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;

/**
 * Lazily compiles all Bloodstream v2 {@link CompiledRenderPipeline}s from {@link BloodstreamSpirv}
 * and redirects vanilla {@code PreparedFrame} pipelines targeting Bloodstream's shadow, G-buffer,
 * and HDR translucent subpasses.
 *
 * <p>Every {@link CreateInfo.Uniform} list is filtered against {@link SpvModule#reflect()} so
 * declared bindings always match the exact active SPIR-V descriptors (even if {@code glslc -O}
 * stripped an unused binding).
 */
final class BloodstreamPipelines implements AutoCloseable {
    static final int SHADOW_PC_BYTES = 16;
    static final int WATER_PC_BYTES = 16;
    static final int BLOOM_DOWN_PC_BYTES = 32;
    static final int BLOOM_UP_PC_BYTES = 16;

    // Matches BS_TRANS_PASS_* in bs_common.glsl (WaterPc.passMode).
    static final int TRANS_PASS_ALL = 0;
    static final int TRANS_PASS_WATER_DEPTH = 1;
    static final int TRANS_PASS_BEHIND_WATER = 2;
    static final int TRANS_PASS_WATER = 3;
    static final int TRANS_PASS_FRONT_OTHER = 4;

    private static final DepthStencilState DS_NONE = new DepthStencilState(CompareOp.ALWAYS_PASS, false);
    private static final DepthStencilState DS_DEPTH_CLEAR = new DepthStencilState(CompareOp.ALWAYS_PASS, true);
    private static final DepthStencilState DS_DISCARD = new DepthStencilState(CompareOp.NEVER_PASS, false);
    private static final DepthStencilState DS_OPAQUE = new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true);
    private static final DepthStencilState DS_SHADOW = new DepthStencilState(
        CompareOp.GREATER_THAN_OR_EQUAL, true, -1.5f, -2.0f);
    private static final DepthStencilState DS_COLOR_SHADOW = new DepthStencilState(
        CompareOp.GREATER_THAN_OR_EQUAL, true, -1.0f, -1.0f);

    private static final ColorTargetState CT_WRITE_NONE =
        new ColorTargetState(Optional.empty(), ColorTargetState.WRITE_NONE);
    private static final List<ColorTargetState> CT_EMPTY = List.of();
    private static final List<ColorTargetState> CT_1_OPAQUE = List.of(ColorTargetState.DEFAULT);
    private static final List<ColorTargetState> CT_2_OPAQUE = List.of(
        ColorTargetState.DEFAULT, ColorTargetState.DEFAULT);
    private static final List<ColorTargetState> CT_4_OPAQUE = List.of(
        ColorTargetState.DEFAULT, ColorTargetState.DEFAULT, ColorTargetState.DEFAULT, ColorTargetState.DEFAULT);
    private static final List<ColorTargetState> CT_4_NONE = List.of(
        CT_WRITE_NONE, CT_WRITE_NONE, CT_WRITE_NONE, CT_WRITE_NONE);
    private static final List<ColorTargetState> CT_1_NONE = List.of(CT_WRITE_NONE);
    private static final List<ColorTargetState> CT_1_TRANSLUCENT = List.of(
        new ColorTargetState(BlendFunction.TRANSLUCENT));
    private static final List<ColorTargetState> CT_1_ADDITIVE = List.of(
        new ColorTargetState(BlendFunction.ADDITIVE));

    private static final List<CreateInfo.VertexBuffer> CHUNK_VBS = List.of(
        new CreateInfo.VertexBuffer(0, BloodstreamTerrainBatch.INSTANCE_STRIDE, 1));
    private static final List<CreateInfo.AttribBinding> CHUNK_ATTRIBS = List.of(
        new CreateInfo.AttribBinding(0, 0, 0, GpuFormat.RGB32_SINT),
        new CreateInfo.AttribBinding(0, 1, 12, GpuFormat.R32_FLOAT),
        new CreateInfo.AttribBinding(0, 2, 16, GpuFormat.RG32_SINT));

    private static final List<CreateInfo.Uniform> VANILLA_ENTITY_UNIFORMS = List.of(
        ubo("Projection", 0),
        ubo("DynamicTransforms", 1),
        tex("Sampler0", 2),
        tex("Sampler1", 3),
        ubo("BsFrame", 4));

    // Core pipelines.
    CompiledRenderPipeline shadowTerrainSolid;
    CompiledRenderPipeline shadowTerrainCutout;
    CompiledRenderPipeline shadowColor;
    CompiledRenderPipeline depthClear;
    CompiledRenderPipeline terrainGbufSolid;
    CompiledRenderPipeline terrainGbufCutout;
    private CompiledRenderPipeline baseShadowTerrainSolid;
    private CompiledRenderPipeline baseShadowTerrainCutout;
    private CompiledRenderPipeline baseTerrainGbufSolid;
    private CompiledRenderPipeline baseTerrainGbufCutout;
    private CompiledRenderPipeline hookedShadowTerrainSolid;
    private CompiledRenderPipeline hookedShadowTerrainCutout;
    private CompiledRenderPipeline hookedTerrainGbufSolid;
    private CompiledRenderPipeline hookedTerrainGbufCutout;
    private long appliedTerrainHookGen;
    private TerrainShaderHooks.Plan appliedTerrainHookPlan = TerrainShaderHooks.Plan.EMPTY;
    CompiledRenderPipeline skyLut;
    CompiledRenderPipeline gi;
    CompiledRenderPipeline volumetrics;
    CompiledRenderPipeline deferred;
    CompiledRenderPipeline water;
    CompiledRenderPipeline waterDepthOnly;
    CompiledRenderPipeline taa;
    CompiledRenderPipeline bloomDown;
    CompiledRenderPipeline bloomUp;
    CompiledRenderPipeline exposure;
    CompiledRenderPipeline stylePost;
    CompiledRenderPipeline finalPass;
    private GpuFormat finalPassFormat;

    // Cached SPIR-V bytes for lazy redirected vanilla pipelines.
    private byte[] spvEntityGbufVert;
    private byte[] spvEntityGbufOpaqueFrag;
    private byte[] spvEntityGbufCutoutFrag;
    private byte[] spvEntityGbufSimpleFrag;
    private byte[] spvEntityGbufEmissiveFrag;
    private byte[] spvEntityShadowVert;
    private byte[] spvEntityShadowCutoutFrag;
    private byte[] spvShadowSolidFrag;
    private byte[] spvBlockGbufVert;
    private byte[] spvBlockGbufFrag;
    private byte[] spvPosColorGbufVert;
    private byte[] spvPosColorGbufFrag;
    private byte[] spvDiscardVert;
    private byte[] spvDiscardGbufFrag;
    private byte[] spvDiscardShadowFrag;
    private byte[] spvDiscardColorFrag;

    // Fast-path subpass references (volatile for safe reads from RenderSystem hook).
    private volatile RenderPassLayout.Subpass shadowSubpass;
    private volatile RenderPassLayout.Subpass gbufferSubpass;
    private volatile RenderPassLayout.Subpass hdrTranslucentSubpass;
    private volatile boolean suppressEntityShadow;

    private GpuDevice activeDevice;
    private HostCoreRuntime activeRuntime;
    private boolean compiled;
    private volatile boolean compileFailed;
    private String lastError;

    // Redirect caches (render-thread only).
    private final IdentityHashMap<RenderPipeline, CompiledRenderPipeline> shadowRedirects = new IdentityHashMap<>();
    private final IdentityHashMap<RenderPipeline, CompiledRenderPipeline> gbufferRedirects = new IdentityHashMap<>();
    private final IdentityHashMap<RenderPipeline, Boolean> entityShadowFlags = new IdentityHashMap<>();
    private final EnumMap<PrimitiveTopology, CompiledRenderPipeline> discardShadowByTopo = new EnumMap<>(PrimitiveTopology.class);
    private final EnumMap<PrimitiveTopology, CompiledRenderPipeline> discardGbufByTopo = new EnumMap<>(PrimitiveTopology.class);
    private final EnumMap<PrimitiveTopology, CompiledRenderPipeline> discardColorByTopo = new EnumMap<>(PrimitiveTopology.class);
    private final List<CompiledRenderPipeline> ownedRedirects = new ArrayList<>();
    private final Set<String> loggedUnmapped = new HashSet<>();

    boolean isCompileFailed() {
        return compileFailed;
    }

    String lastError() {
        return lastError;
    }

    void setSuppressEntityShadow(boolean suppress) {
        this.suppressEntityShadow = suppress;
    }

    boolean ensureCompiled(
        GpuDevice device,
        BloodstreamTargets targets,
        GpuFormat mainColorFormat,
        HostCoreRuntime runtime,
        boolean allowCustomTerrainBindings
    ) {
        if (compileFailed) {
            return false;
        }
        this.activeDevice = device;
        this.activeRuntime = runtime;
        this.shadowSubpass = targets.shadowSubpass;
        this.gbufferSubpass = targets.gbufferSubpass;
        this.hdrTranslucentSubpass = targets.hdrTranslucentSubpass;

        if (compiled && finalPass != null && finalPassFormat == mainColorFormat) {
            syncTerrainHookPipelines(device, targets, runtime, allowCustomTerrainBindings);
            return true;
        }
        try {
            byte[] fsVert = BloodstreamSpirv.fullscreenVert();
            if (!compiled) {
                spvShadowSolidFrag = BloodstreamSpirv.shadowSolidFrag();
                byte[] shadowVert = BloodstreamSpirv.shadowTerrainVert();
                byte[] gbufVert = BloodstreamSpirv.terrainGbufVert();

                shadowTerrainSolid = compile(
                    device, "bs:shadow_terrain_solid",
                    BloodstreamSpirv.shadowTerrainSolidVert(), spvShadowSolidFrag,
                    CHUNK_VBS, CHUNK_ATTRIBS,
                    List.of(ubo("u0", 0), texel("u1", 1)),
                    SHADOW_PC_BYTES, DS_SHADOW, true, CT_EMPTY,
                    PrimitiveTopology.QUADS, targets.shadowSubpass);

                // Vanilla RenderPipelines.terrain defaults cull=true for all layers (cross.json bakes both sides).
                shadowTerrainCutout = compile(
                    device, "bs:shadow_terrain_cutout",
                    shadowVert, BloodstreamSpirv.shadowCutoutFrag(),
                    CHUNK_VBS, CHUNK_ATTRIBS,
                    List.of(ubo("u0", 0), texel("u1", 1), tex("u2", 2), tex("u3", 3)),
                    SHADOW_PC_BYTES, DS_SHADOW, true, CT_EMPTY,
                    PrimitiveTopology.QUADS, targets.shadowSubpass);

                shadowColor = compile(
                    device, "bs:shadow_color",
                    shadowVert, BloodstreamSpirv.shadowColorFrag(),
                    CHUNK_VBS, CHUNK_ATTRIBS,
                    List.of(ubo("u0", 0), texel("u1", 1), tex("u2", 2), tex("u3", 3)),
                    SHADOW_PC_BYTES, DS_COLOR_SHADOW, true, CT_1_OPAQUE,
                    PrimitiveTopology.QUADS, targets.colorShadowLayout.subpass(0));

                depthClear = compile(
                    device, "bs:depth_clear",
                    fsVert, BloodstreamSpirv.depthClearFrag(),
                    List.of(), List.of(), List.of(),
                    0, DS_DEPTH_CLEAR, false, CT_EMPTY,
                    PrimitiveTopology.TRIANGLES, targets.shadowSubpass);

                List<CreateInfo.Uniform> gbufUnis = List.of(
                    ubo("u0", 0), texel("u1", 1), tex("u2", 2), tex("u3", 3));
                terrainGbufSolid = compile(
                    device, "bs:terrain_gbuf_solid",
                    gbufVert, BloodstreamSpirv.terrainGbufSolidFrag(),
                    CHUNK_VBS, CHUNK_ATTRIBS, gbufUnis,
                    0, DS_OPAQUE, true, CT_4_OPAQUE,
                    PrimitiveTopology.QUADS, targets.gbufferSubpass);

                terrainGbufCutout = compile(
                    device, "bs:terrain_gbuf_cutout",
                    gbufVert, BloodstreamSpirv.terrainGbufCutoutFrag(),
                    CHUNK_VBS, CHUNK_ATTRIBS, gbufUnis,
                    0, DS_OPAQUE, true, CT_4_OPAQUE,
                    PrimitiveTopology.QUADS, targets.gbufferSubpass);
                baseShadowTerrainSolid = shadowTerrainSolid;
                baseShadowTerrainCutout = shadowTerrainCutout;
                baseTerrainGbufSolid = terrainGbufSolid;
                baseTerrainGbufCutout = terrainGbufCutout;

                skyLut = compileFullscreen(
                    device, "bs:sky_lut", fsVert, BloodstreamSpirv.skyLutFrag(),
                    List.of(ubo("u0", 0), tex("u1", 1)),
                    0, CT_1_OPAQUE, targets.rgba16fLayout.subpass(0));

                gi = compileFullscreen(
                    device, "bs:gi", fsVert, BloodstreamSpirv.giFrag(),
                    uboPlusTextures(1, 8),
                    0, CT_2_OPAQUE, targets.giLayout.subpass(0));

                volumetrics = compileFullscreen(
                    device, "bs:volumetrics", fsVert, BloodstreamSpirv.volumetricsFrag(),
                    uboPlusTextures(1, 8),
                    0, CT_2_OPAQUE, targets.volLayout.subpass(0));

                deferred = compileFullscreen(
                    device, "bs:deferred", fsVert, BloodstreamSpirv.deferredFrag(),
                    uboPlusTextures(2, 14),
                    0, CT_1_OPAQUE, targets.hdrLayout.subpass(0));

                List<CreateInfo.Uniform> waterUnis = new ArrayList<>(15);
                waterUnis.add(ubo("u0", 0));
                waterUnis.add(ubo("u1", 1));
                waterUnis.add(texel("u2", 2));
                for (int b = 3; b <= 14; b++) {
                    waterUnis.add(tex("u" + b, b));
                }
                byte[] waterVertSpv = BloodstreamSpirv.waterVert();
                byte[] waterFragSpv = BloodstreamSpirv.waterFrag();
                // Vanilla MC 26.4.1 RenderPipelines.terrain always uses cull=true, including underwater:
                // FluidRenderer emits reversed UP quads whenever shouldRenderBackwardUpFace(pos.above())
                // holds (open ocean, under glass, etc.) and double-sided quads for water_flow, while
                // keeping water_overlay (against glass/leaves) and DOWN faces single-sided outward so
                // they are culled from inside a tank instead of covering adjacent glass walls/floors.
                water = compile(
                    device, "bs:water",
                    waterVertSpv, waterFragSpv,
                    CHUNK_VBS, CHUNK_ATTRIBS, waterUnis,
                    WATER_PC_BYTES, DS_OPAQUE, true, CT_1_TRANSLUCENT,
                    PrimitiveTopology.QUADS, targets.hdrTranslucentSubpass);
                // Dedicated minimal depth-only fragment shader (waterMask discard only, no BsFrame,
                // BsLights, SSR, or color output). Compiling full water.frag with color writes off
                // crashes NVIDIA's nvgpucomp64.dll in vkCreateGraphicsPipelines (#418).
                waterDepthOnly = compile(
                    device, "bs:water_depth",
                    waterVertSpv, BloodstreamSpirv.waterDepthFrag(),
                    CHUNK_VBS, CHUNK_ATTRIBS,
                    List.of(ubo("u0", 0), texel("u2", 2), tex("u3", 3), tex("u13", 13)),
                    WATER_PC_BYTES, DS_OPAQUE, true, CT_EMPTY,
                    PrimitiveTopology.QUADS, targets.waterDepthSubpass);

                taa = compileFullscreen(
                    device, "bs:taa", fsVert, BloodstreamSpirv.taaFrag(),
                    uboPlusTextures(1, 5),
                    0, CT_1_OPAQUE, targets.rgba16fLayout.subpass(0));

                bloomDown = compileFullscreen(
                    device, "bs:bloom_down", fsVert, BloodstreamSpirv.bloomDownFrag(),
                    List.of(tex("u0", 0)),
                    BLOOM_DOWN_PC_BYTES, CT_1_OPAQUE, targets.bloomLayout.subpass(0));

                bloomUp = compileFullscreen(
                    device, "bs:bloom_up", fsVert, BloodstreamSpirv.bloomUpFrag(),
                    List.of(tex("u0", 0)),
                    BLOOM_UP_PC_BYTES, CT_1_ADDITIVE, targets.bloomLayout.subpass(0));

                exposure = compileFullscreen(
                    device, "bs:exposure", fsVert, BloodstreamSpirv.exposureFrag(),
                    uboPlusTextures(1, 2),
                    0, CT_1_OPAQUE, targets.exposureLayout.subpass(0));

                stylePost = compileFullscreen(
                    device, "bs:style_post", fsVert, BloodstreamSpirv.stylePostFrag(),
                    uboPlusTextures(1, 4),
                    0, CT_1_OPAQUE, targets.rgba16fLayout.subpass(0));

                spvEntityGbufVert = BloodstreamSpirv.entityGbufVert();
                spvEntityGbufOpaqueFrag = BloodstreamSpirv.entityGbufOpaqueFrag();
                spvEntityGbufCutoutFrag = BloodstreamSpirv.entityGbufCutoutFrag();
                spvEntityGbufSimpleFrag = BloodstreamSpirv.entityGbufSimpleFrag();
                spvEntityGbufEmissiveFrag = BloodstreamSpirv.entityGbufEmissiveFrag();
                spvEntityShadowVert = BloodstreamSpirv.entityShadowVert();
                spvEntityShadowCutoutFrag = BloodstreamSpirv.entityShadowCutoutFrag();
                spvBlockGbufVert = BloodstreamSpirv.blockGbufVert();
                spvBlockGbufFrag = BloodstreamSpirv.blockGbufFrag();
                spvPosColorGbufVert = BloodstreamSpirv.posColorGbufVert();
                spvPosColorGbufFrag = BloodstreamSpirv.posColorGbufFrag();
                spvDiscardVert = BloodstreamSpirv.discardVert();
                spvDiscardGbufFrag = BloodstreamSpirv.discardGbufFrag();
                spvDiscardShadowFrag = BloodstreamSpirv.discardShadowFrag();
                spvDiscardColorFrag = BloodstreamSpirv.discardColorFrag();

                compiled = true;
            }

            if (finalPass == null || finalPassFormat != mainColorFormat) {
                finalPass = closePipe(finalPass);
                finalPass = compileFullscreen(
                    device, "bs:final", fsVert, BloodstreamSpirv.finalFrag(),
                    uboPlusTextures(1, 12),
                    0, CT_1_OPAQUE, targets.finalLayout(mainColorFormat).subpass(0));
                finalPassFormat = mainColorFormat;
            }
            syncTerrainHookPipelines(device, targets, runtime, allowCustomTerrainBindings);
            return true;
        } catch (ShaderCompileException | RuntimeException ex) {
            compileFailed = true;
            lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            System.err.println("[bloodstream] ERROR: pipeline compilation failed; falling back to vanilla: " + lastError);
            if (runtime != null) {
                runtime.diagnostics().error("BS_PIPELINE_COMPILE_FAIL", lastError);
            }
            closeCorePipelines();
            return false;
        }
    }

    /**
     * Redirects a vanilla {@link RenderPipeline} when {@code subpass} is one of Bloodstream's
     * three active subpasses. Returns {@code null} to delegate straight to vanilla
     * {@code PipelineCache.get} (3 reference-equality checks on the non-Bloodstream fast path).
     */
    CompiledRenderPipeline redirectPipeline(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        if (subpass != gbufferSubpass && subpass != shadowSubpass && subpass != hdrTranslucentSubpass) {
            return null;
        }
        if (subpass == null || pipeline == null || !compiled || compileFailed || activeDevice == null) {
            return null;
        }
        if (subpass == hdrTranslucentSubpass) {
            if (suppressEntityShadow && isEntityShadow(pipeline)) {
                return getOrCompileDiscard(discardColorByTopo, pipeline, spvDiscardColorFrag, CT_1_NONE, subpass, "color");
            }
            return null;
        }
        if (subpass == shadowSubpass) {
            CompiledRenderPipeline cached = shadowRedirects.get(pipeline);
            if (cached != null) {
                return cached;
            }
            CompiledRenderPipeline built = buildShadowRedirect(pipeline, subpass);
            shadowRedirects.put(pipeline, built);
            return built;
        }
        CompiledRenderPipeline cached = gbufferRedirects.get(pipeline);
        if (cached != null) {
            return cached;
        }
        CompiledRenderPipeline built = buildGbufferRedirect(pipeline, subpass);
        gbufferRedirects.put(pipeline, built);
        return built;
    }

    private CompiledRenderPipeline buildShadowRedirect(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        String key = pipelineKey(pipeline);
        if (isEntityShadow(pipeline) || isNonShadowCaster(key) || isBlended(pipeline)) {
            return getOrCompileDiscard(discardShadowByTopo, pipeline, spvDiscardShadowFrag, CT_EMPTY, subpass, "shadow");
        }
        DepthStencilState origDs = pipeline.getDepthStencilState();
        if (origDs != null && !origDs.writeDepth()) {
            return getOrCompileDiscard(discardShadowByTopo, pipeline, spvDiscardShadowFrag, CT_EMPTY, subpass, "shadow");
        }
        FoundElem pos = findElement(pipeline, DefaultVertexFormat.POSITION_SEMANTIC_NAME);
        FoundElem uv0 = findElement(pipeline, DefaultVertexFormat.UV0_SEMANTIC_NAME);
        if (pos == null || uv0 == null || !hasUniform(pipeline, "Projection") || !hasUniform(pipeline, "DynamicTransforms")) {
            return getOrCompileDiscard(discardShadowByTopo, pipeline, spvDiscardShadowFrag, CT_EMPTY, subpass, "shadow");
        }
        boolean cutout = hasDefine(pipeline, "ALPHA_CUTOUT")
            || key.contains("cutout")
            || key.contains("translucent")
            || key.contains("item");
        boolean hasSampler0 = hasUniform(pipeline, "Sampler0");
        boolean useCutout = cutout && hasSampler0;
        byte[] fsBytes = useCutout ? spvEntityShadowCutoutFrag : spvShadowSolidFrag;
        try {
            List<CreateInfo.AttribBinding> attribs = List.of(
                pos.toBinding(0),
                uv0.toBinding(1));
            List<CreateInfo.VertexBuffer> vbs = collectVertexBuffers(pipeline, attribs);
            CompiledRenderPipeline p = compile(
                activeDevice, "bs:shadow_redir:" + pipeline.getLocation(),
                spvEntityShadowVert, fsBytes,
                vbs, attribs, VANILLA_ENTITY_UNIFORMS,
                0, DS_SHADOW, !useCutout && pipeline.isCull(), CT_EMPTY,
                pipeline.getPrimitiveTopology(), subpass);
            ownedRedirects.add(p);
            return p;
        } catch (ShaderCompileException | RuntimeException ex) {
            logRedirectWarn(pipeline, "shadow", ex);
            return getOrCompileDiscard(discardShadowByTopo, pipeline, spvDiscardShadowFrag, CT_EMPTY, subpass, "shadow");
        }
    }

    private CompiledRenderPipeline buildGbufferRedirect(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        String key = pipelineKey(pipeline);
        if (isEntityShadow(pipeline) || isBlended(pipeline)
            || key.contains("rendertype_lines") || key.contains("debug_point")
            || key.contains("end_portal") || key.contains("crumbling")
            || key.contains("lightning") || key.contains("additive_visual_effect")) {
            if (key.contains("end_portal")) {
                logUnmappedOnce(pipeline, "gbuffer:end_portal");
            }
            return getOrCompileDiscard(discardGbufByTopo, pipeline, spvDiscardGbufFrag, CT_4_NONE, subpass, "gbuf");
        }
        if (!hasUniform(pipeline, "Projection") || !hasUniform(pipeline, "DynamicTransforms")) {
            logUnmappedOnce(pipeline, "gbuffer:missing_transforms");
            return getOrCompileDiscard(discardGbufByTopo, pipeline, spvDiscardGbufFrag, CT_4_NONE, subpass, "gbuf");
        }

        FoundElem pos = findElement(pipeline, DefaultVertexFormat.POSITION_SEMANTIC_NAME);
        FoundElem col = findElement(pipeline, DefaultVertexFormat.COLOR_SEMANTIC_NAME);
        FoundElem uv0 = findElement(pipeline, DefaultVertexFormat.UV0_SEMANTIC_NAME);
        FoundElem uv1 = findElement(pipeline, DefaultVertexFormat.UV1_SEMANTIC_NAME);
        FoundElem uv2 = findElement(pipeline, DefaultVertexFormat.UV2_SEMANTIC_NAME);
        FoundElem nrm = findElement(pipeline, DefaultVertexFormat.NORMAL_SEMANTIC_NAME);

        DepthStencilState ds = pipeline.getDepthStencilState() != null ? pipeline.getDepthStencilState() : DS_OPAQUE;
        boolean cull = pipeline.isCull();
        PrimitiveTopology topo = pipeline.getPrimitiveTopology();
        boolean hasSampler0 = hasUniform(pipeline, "Sampler0");

        try {
            if (pos != null && col != null && uv0 != null && uv1 != null && uv2 != null && nrm != null && hasSampler0) {
                byte[] fsBytes;
                boolean emissive = hasDefine(pipeline, "EMISSIVE") || key.contains("emissive") || key.contains("eyes");
                boolean noOverlay = hasDefine(pipeline, "NO_OVERLAY") || !hasUniform(pipeline, "Sampler1");
                boolean cutout = hasDefine(pipeline, "ALPHA_CUTOUT") || key.contains("cutout");
                if (emissive) {
                    fsBytes = spvEntityGbufEmissiveFrag;
                } else if (noOverlay) {
                    fsBytes = spvEntityGbufSimpleFrag;
                } else if (cutout) {
                    fsBytes = spvEntityGbufCutoutFrag;
                } else {
                    fsBytes = spvEntityGbufOpaqueFrag;
                }
                List<CreateInfo.AttribBinding> attribs = List.of(
                    pos.toBinding(0),
                    col.toBinding(1),
                    uv0.toBinding(2),
                    uv1.toBinding(3),
                    uv2.toBinding(4),
                    nrm.toBinding(5));
                List<CreateInfo.VertexBuffer> vbs = collectVertexBuffers(pipeline, attribs);
                CompiledRenderPipeline p = compile(
                    activeDevice, "bs:gbuf_entity:" + pipeline.getLocation(),
                    spvEntityGbufVert, fsBytes,
                    vbs, attribs, VANILLA_ENTITY_UNIFORMS,
                    0, ds, cull, CT_4_OPAQUE, topo, subpass);
                ownedRedirects.add(p);
                return p;
            }

            if (pos != null && col != null && uv0 != null && uv2 != null && hasSampler0) {
                List<CreateInfo.AttribBinding> attribs = List.of(
                    pos.toBinding(0),
                    col.toBinding(1),
                    uv0.toBinding(2),
                    uv2.toBinding(3));
                List<CreateInfo.VertexBuffer> vbs = collectVertexBuffers(pipeline, attribs);
                CompiledRenderPipeline p = compile(
                    activeDevice, "bs:gbuf_block:" + pipeline.getLocation(),
                    spvBlockGbufVert, spvBlockGbufFrag,
                    vbs, attribs, VANILLA_ENTITY_UNIFORMS,
                    0, ds, cull, CT_4_OPAQUE, topo, subpass);
                ownedRedirects.add(p);
                return p;
            }

            if (pos != null && col != null) {
                List<CreateInfo.AttribBinding> attribs = List.of(
                    pos.toBinding(0),
                    col.toBinding(1));
                List<CreateInfo.VertexBuffer> vbs = collectVertexBuffers(pipeline, attribs);
                CompiledRenderPipeline p = compile(
                    activeDevice, "bs:gbuf_poscol:" + pipeline.getLocation(),
                    spvPosColorGbufVert, spvPosColorGbufFrag,
                    vbs, attribs, VANILLA_ENTITY_UNIFORMS,
                    0, ds, cull, CT_4_OPAQUE, topo, subpass);
                ownedRedirects.add(p);
                return p;
            }
        } catch (ShaderCompileException | RuntimeException ex) {
            logRedirectWarn(pipeline, "gbuffer", ex);
            return getOrCompileDiscard(discardGbufByTopo, pipeline, spvDiscardGbufFrag, CT_4_NONE, subpass, "gbuf");
        }

        logUnmappedOnce(pipeline, "gbuffer:unsupported_format");
        return getOrCompileDiscard(discardGbufByTopo, pipeline, spvDiscardGbufFrag, CT_4_NONE, subpass, "gbuf");
    }

    private CompiledRenderPipeline getOrCompileDiscard(
        EnumMap<PrimitiveTopology, CompiledRenderPipeline> cache,
        RenderPipeline orig,
        byte[] fragSpv,
        List<ColorTargetState> colorTargets,
        RenderPassLayout.Subpass subpass,
        String tag
    ) {
        PrimitiveTopology topo = orig.getPrimitiveTopology();
        CompiledRenderPipeline cached = cache.get(topo);
        if (cached != null) {
            return cached;
        }
        try (SpvModule vs = RenderpearlWorldBridge.createSpvModule(
                 activeDevice, "bs:discard_" + tag + ".vert", spvDiscardVert, ShaderType.VERTEX, "main");
             SpvModule fs = RenderpearlWorldBridge.createSpvModule(
                 activeDevice, "bs:discard_" + tag + ".frag", fragSpv, ShaderType.FRAGMENT, "main")) {
            List<CreateInfo.VertexBuffer> vbs = List.of();
            List<CreateInfo.AttribBinding> attribs = List.of();
            boolean needsPos = !vs.reflect().inputs().isEmpty();
            if (needsPos) {
                FoundElem pos = findElement(orig, DefaultVertexFormat.POSITION_SEMANTIC_NAME);
                if (pos != null) {
                    attribs = List.of(pos.toBinding(0));
                    vbs = collectVertexBuffers(orig, attribs);
                }
            }
            CreateInfo ci = new CreateInfo(
                "bs:discard_" + tag + "_" + topo.name(),
                List.of(vs, fs), vbs, attribs, List.of(),
                0, DS_DISCARD, PolygonMode.FILL, false, colorTargets, topo, subpass);
            CompiledRenderPipeline p = activeDevice.compilePipeline(ci).finishCompile();
            if (p == null) {
                throw new IllegalStateException("finishCompile returned null for discard_" + tag);
            }
            if (!needsPos) {
                cache.put(topo, p);
            }
            ownedRedirects.add(p);
            return p;
        } catch (ShaderCompileException | RuntimeException ex) {
            logRedirectWarn(orig, "discard_" + tag, ex);
            return null;
        }
    }

    private boolean isEntityShadow(RenderPipeline pipeline) {
        Boolean cached = entityShadowFlags.get(pipeline);
        if (cached != null) {
            return cached;
        }
        boolean match = pipelineKey(pipeline).contains("entity_shadow");
        entityShadowFlags.put(pipeline, match);
        return match;
    }

    private static boolean isNonShadowCaster(String key) {
        return key.contains("lines") || key.contains("text") || key.contains("particle")
            || key.contains("beacon") || key.contains("lightning") || key.contains("additive_visual_effect")
            || key.contains("end_portal") || key.contains("crumbling") || key.contains("leash")
            || key.contains("debug") || key.contains("eyes")
            || key.contains("world_border") || key.contains("clouds") || key.contains("sky")
            || key.contains("gui") || key.contains("outline") || key.contains("water_mask");
    }

    private static boolean isBlended(RenderPipeline pipeline) {
        List<ColorTargetState> states = pipeline.getColorTargetStates();
        if (states == null) {
            return false;
        }
        for (int i = 0, n = states.size(); i < n; i++) {
            ColorTargetState s = states.get(i);
            if (s != null && s.blendFunction().isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDefine(RenderPipeline pipeline, String name) {
        ShaderDefines defs = pipeline.getShaderDefines();
        if (defs == null) {
            return false;
        }
        return defs.flags().contains(name) || defs.values().containsKey(name);
    }

    private static boolean hasUniform(RenderPipeline pipeline, String name) {
        List<BindGroupLayout> layouts = pipeline.getBindGroupLayouts();
        if (layouts == null) {
            return false;
        }
        for (int i = 0, n = layouts.size(); i < n; i++) {
            BindGroupLayout bgl = layouts.get(i);
            if (bgl == null) {
                continue;
            }
            List<BindGroupLayout.UniformDescription> unis = bgl.uniforms();
            for (int j = 0, m = unis.size(); j < m; j++) {
                if (name.equals(unis.get(j).name())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String pipelineKey(RenderPipeline pipeline) {
        Identifier loc = pipeline.getLocation();
        Identifier vs = pipeline.getShaders().get(ShaderType.VERTEX);
        String lp = loc != null ? loc.getPath() : "";
        String vp = vs != null ? vs.getPath() : "";
        return lp + "|" + vp;
    }

    private record FoundElem(int slot, VertexFormatElement elem) {
        CreateInfo.AttribBinding toBinding(int location) {
            return new CreateInfo.AttribBinding(slot, location, elem.offset(), elem.format());
        }
    }

    private static FoundElem findElement(RenderPipeline pipeline, String semantic) {
        List<VertexFormat> bindings = pipeline.getVertexFormatBindings();
        if (bindings == null) {
            return null;
        }
        for (int slot = 0, n = bindings.size(); slot < n; slot++) {
            VertexFormat vf = bindings.get(slot);
            if (vf == null) {
                continue;
            }
            VertexFormatElement el = vf.getElement(semantic);
            if (el != null) {
                return new FoundElem(slot, el);
            }
        }
        return null;
    }

    private static List<CreateInfo.VertexBuffer> collectVertexBuffers(
        RenderPipeline pipeline, List<CreateInfo.AttribBinding> attribs
    ) {
        List<VertexFormat> bindings = pipeline.getVertexFormatBindings();
        int usedMask = 0;
        for (int i = 0, n = attribs.size(); i < n; i++) {
            usedMask |= 1 << attribs.get(i).bufferSlot();
        }
        List<CreateInfo.VertexBuffer> out = new ArrayList<>(Integer.bitCount(usedMask));
        for (int slot = 0, n = bindings.size(); slot < n; slot++) {
            if ((usedMask & (1 << slot)) != 0) {
                VertexFormat vf = bindings.get(slot);
                out.add(new CreateInfo.VertexBuffer(slot, vf.getVertexSize(), vf.getStepRate()));
            }
        }
        return out;
    }

    private static CompiledRenderPipeline compileFullscreen(
        GpuDevice device,
        String name,
        byte[] vertSpv,
        byte[] fragSpv,
        List<CreateInfo.Uniform> candidateUniforms,
        int pushConstBytes,
        List<ColorTargetState> colorTargets,
        RenderPassLayout.Subpass subpass
    ) throws ShaderCompileException {
        return compile(
            device, name, vertSpv, fragSpv,
            List.of(), List.of(), candidateUniforms,
            pushConstBytes, DS_NONE, false, colorTargets,
            PrimitiveTopology.TRIANGLES, subpass);
    }

    private static CompiledRenderPipeline compile(
        GpuDevice device,
        String name,
        byte[] vertSpv,
        byte[] fragSpv,
        List<CreateInfo.VertexBuffer> vertexBuffers,
        List<CreateInfo.AttribBinding> attribBindings,
        List<CreateInfo.Uniform> candidateUniforms,
        int pushConstBytes,
        DepthStencilState depthStencil,
        boolean cull,
        List<ColorTargetState> colorTargets,
        PrimitiveTopology topology,
        RenderPassLayout.Subpass subpass
    ) throws ShaderCompileException {
        try (SpvModule vs = RenderpearlWorldBridge.createSpvModule(
                 device, name + ".vert", vertSpv, ShaderType.VERTEX, "main");
             SpvModule fs = RenderpearlWorldBridge.createSpvModule(
                 device, name + ".frag", fragSpv, ShaderType.FRAGMENT, "main")) {
            List<CreateInfo.Uniform> activeUniforms = filterUniforms(candidateUniforms, vs, fs);
            List<CreateInfo.AttribBinding> activeAttribs = filterAttribs(attribBindings, vs);
            List<CreateInfo.VertexBuffer> activeVbs = filterVertexBuffers(vertexBuffers, activeAttribs);
            CreateInfo ci = new CreateInfo(
                name, List.of(vs, fs), activeVbs, activeAttribs, activeUniforms,
                pushConstBytes, depthStencil, PolygonMode.FILL, cull, colorTargets, topology, subpass);
            CompiledRenderPipeline p = device.compilePipeline(ci).finishCompile();
            if (p == null) {
                throw new ShaderCompileException("finishCompile returned null for " + name);
            }
            return p;
        }
    }

    private static List<CreateInfo.Uniform> filterUniforms(
        List<CreateInfo.Uniform> candidates, SpvModule vs, SpvModule fs
    ) throws ShaderCompileException {
        if (candidates.isEmpty()) {
            return List.of();
        }
        IntOpenHashSet activeBindings = new IntOpenHashSet(candidates.size());
        collectBindings(vs.reflect(), activeBindings);
        collectBindings(fs.reflect(), activeBindings);
        if (activeBindings.isEmpty()) {
            return List.of();
        }
        List<CreateInfo.Uniform> out = new ArrayList<>(activeBindings.size());
        for (int i = 0, n = candidates.size(); i < n; i++) {
            CreateInfo.Uniform u = candidates.get(i);
            if (activeBindings.contains(u.binding())) {
                out.add(u);
            }
        }
        return out;
    }

    private static void collectBindings(SpvModule.Reflection refl, IntOpenHashSet out) {
        if (refl == null) {
            return;
        }
        List<SpvModule.Reflection.Descriptor> descs = refl.descriptors();
        for (int i = 0, n = descs.size(); i < n; i++) {
            SpvModule.Reflection.Descriptor d = descs.get(i);
            if (d.descriptorSetIndex() == 0) {
                out.add(d.binding());
            }
        }
    }

    private static List<CreateInfo.AttribBinding> filterAttribs(
        List<CreateInfo.AttribBinding> candidates, SpvModule vs
    ) throws ShaderCompileException {
        if (candidates.isEmpty()) {
            return List.of();
        }
        SpvModule.Reflection refl = vs.reflect();
        if (refl == null) {
            return candidates;
        }
        List<SpvModule.Reflection.InterfaceVariable> inputs = refl.inputs();
        if (inputs.isEmpty()) {
            return List.of();
        }
        int locMask = 0;
        for (int i = 0, n = inputs.size(); i < n; i++) {
            int loc = inputs.get(i).location();
            if (loc >= 0 && loc < 32) {
                locMask |= 1 << loc;
            }
        }
        List<CreateInfo.AttribBinding> out = new ArrayList<>(inputs.size());
        for (int i = 0, n = candidates.size(); i < n; i++) {
            CreateInfo.AttribBinding a = candidates.get(i);
            if (a.location() >= 32 || (locMask & (1 << a.location())) != 0) {
                out.add(a);
            }
        }
        return out;
    }

    private static List<CreateInfo.VertexBuffer> filterVertexBuffers(
        List<CreateInfo.VertexBuffer> vbs, List<CreateInfo.AttribBinding> activeAttribs
    ) {
        if (vbs.isEmpty() || activeAttribs.isEmpty()) {
            return List.of();
        }
        int slotMask = 0;
        for (int i = 0, n = activeAttribs.size(); i < n; i++) {
            slotMask |= 1 << activeAttribs.get(i).bufferSlot();
        }
        List<CreateInfo.VertexBuffer> out = new ArrayList<>(vbs.size());
        for (int i = 0, n = vbs.size(); i < n; i++) {
            CreateInfo.VertexBuffer vb = vbs.get(i);
            if ((slotMask & (1 << vb.bufferSlot())) != 0) {
                out.add(vb);
            }
        }
        return out;
    }

    private static List<CreateInfo.Uniform> uboPlusTextures(int uboCount, int texCount) {
        List<CreateInfo.Uniform> list = new ArrayList<>(uboCount + texCount);
        for (int i = 0; i < uboCount; i++) {
            list.add(ubo("u" + i, i));
        }
        for (int i = 0; i < texCount; i++) {
            int b = uboCount + i;
            list.add(tex("u" + b, b));
        }
        return list;
    }

    private static CreateInfo.Uniform ubo(String name, int binding) {
        return new CreateInfo.Uniform(name, 0, binding, UniformType.UNIFORM_BUFFER, null);
    }

    private static CreateInfo.Uniform tex(String name, int binding) {
        return new CreateInfo.Uniform(name, 0, binding, UniformType.COMBINED_IMAGE_SAMPLER, null);
    }

    private static CreateInfo.Uniform texel(String name, int binding) {
        return new CreateInfo.Uniform(name, 0, binding, UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_UINT);
    }

    private void logUnmappedOnce(RenderPipeline pipeline, String reason) {
        String id = reason + ":" + pipeline.getLocation();
        if (loggedUnmapped.add(id)) {
            System.err.println("[bloodstream] Skipping unmapped vanilla pipeline (" + id + ")");
            if (activeRuntime != null) {
                activeRuntime.diagnostics().info("BS_PIPELINE_UNMAPPED", id);
            }
        }
    }

    private void logRedirectWarn(RenderPipeline pipeline, String stage, Exception ex) {
        String id = stage + ":" + pipeline.getLocation();
        if (loggedUnmapped.add(id)) {
            String msg = id + " -> " + ex.getMessage();
            System.err.println("[bloodstream] WARN: failed to redirect pipeline " + msg);
            if (activeRuntime != null) {
                activeRuntime.diagnostics().warn("BS_PIPELINE_REDIRECT_FAIL", msg);
            }
        }
    }

    /** Clears all cached redirected vanilla pipelines (called on {@code F3+T} reload and {@link #close()}). */
    void clearRedirectCaches() {
        shadowRedirects.clear();
        gbufferRedirects.clear();
        entityShadowFlags.clear();
        discardShadowByTopo.clear();
        discardGbufByTopo.clear();
        discardColorByTopo.clear();
        for (int i = 0, n = ownedRedirects.size(); i < n; i++) {
            closePipe(ownedRedirects.get(i));
        }
        ownedRedirects.clear();
        loggedUnmapped.clear();
    }

    /** Returns the terrain-hook plan currently bound to the active G-buffer/shadow terrain pipelines. */
    TerrainShaderHooks.Plan activeTerrainHookPlan() {
        return appliedTerrainHookPlan;
    }

    private void syncTerrainHookPipelines(
        GpuDevice device,
        BloodstreamTargets targets,
        HostCoreRuntime runtime,
        boolean allowCustomBindings
    ) {
        TerrainShaderHooks.Plan desired = TerrainShaderHooks.activePlan();
        if (!allowCustomBindings && !desired.bindings().isEmpty()) {
            desired = TerrainShaderHooks.Plan.EMPTY;
        }
        long desiredGen = desired.isEmpty() ? 0L : desired.generation();
        if (desiredGen == appliedTerrainHookGen) {
            return;
        }
        appliedTerrainHookGen = desiredGen;
        if (desired.isEmpty()) {
            restoreBaseTerrainPipelines();
            return;
        }

        java.nio.file.Path cacheDir = (runtime != null && runtime.gameDir() != null)
            ? runtime.gameDir().resolve(".marrow").resolve("shader-cache").resolve("terrain-hooks")
            : null;
        TerrainShaderHooks.BloodstreamCompiled bc = TerrainShaderHooks.compileBloodstreamShaders(desired, cacheDir);
        for (TerrainShaderHooks.Diagnostic d : bc.diagnostics()) {
            String msg = d.format();
            System.err.println("[bloodstream] WARN " + d.code() + ": " + msg);
            if (runtime != null) {
                runtime.diagnostics().warn(d.code(), msg);
            }
        }
        if (!bc.hasOverrides()) {
            restoreBaseTerrainPipelines();
            return;
        }

        TerrainShaderHooks.Plan eff = bc.effectivePlan();
        List<CreateInfo.Uniform> extra = eff.bloodstreamUniforms();
        List<CreateInfo.Uniform> gbufUnis = withExtraUniforms(
            List.of(ubo("u0", 0), texel("u1", 1), tex("u2", 2), tex("u3", 3)), extra);
        List<CreateInfo.Uniform> shadowSolidUnis = withExtraUniforms(
            List.of(ubo("u0", 0), texel("u1", 1)), extra);

        CompiledRenderPipeline newGbufSolid = null;
        CompiledRenderPipeline newGbufCutout = null;
        CompiledRenderPipeline newShadowSolid = null;
        CompiledRenderPipeline newShadowCutout = null;
        try {
            byte[] solidFrag = bc.gbufSolidFragSpv() != null
                ? bc.gbufSolidFragSpv() : BloodstreamSpirv.terrainGbufSolidFrag();
            byte[] cutoutFrag = bc.gbufCutoutFragSpv() != null
                ? bc.gbufCutoutFragSpv() : BloodstreamSpirv.terrainGbufCutoutFrag();
            newGbufSolid = compile(
                device, "bs:terrain_gbuf_solid",
                bc.gbufVertSpv(), solidFrag,
                CHUNK_VBS, CHUNK_ATTRIBS, gbufUnis,
                0, DS_OPAQUE, true, CT_4_OPAQUE,
                PrimitiveTopology.QUADS, targets.gbufferSubpass);
            newGbufCutout = compile(
                device, "bs:terrain_gbuf_cutout",
                bc.gbufVertSpv(), cutoutFrag,
                CHUNK_VBS, CHUNK_ATTRIBS, gbufUnis,
                0, DS_OPAQUE, true, CT_4_OPAQUE,
                PrimitiveTopology.QUADS, targets.gbufferSubpass);
            if (bc.shadowSolidVertSpv() != null) {
                newShadowSolid = compile(
                    device, "bs:shadow_terrain_solid",
                    bc.shadowSolidVertSpv(), spvShadowSolidFrag,
                    CHUNK_VBS, CHUNK_ATTRIBS, shadowSolidUnis,
                    SHADOW_PC_BYTES, DS_SHADOW, true, CT_EMPTY,
                    PrimitiveTopology.QUADS, targets.shadowSubpass);
            }
            if (bc.shadowCutoutVertSpv() != null) {
                byte[] shadowCutoutFrag = bc.shadowCutoutFragSpv() != null
                    ? bc.shadowCutoutFragSpv() : BloodstreamSpirv.shadowCutoutFrag();
                newShadowCutout = compile(
                    device, "bs:shadow_terrain_cutout",
                    bc.shadowCutoutVertSpv(), shadowCutoutFrag,
                    CHUNK_VBS, CHUNK_ATTRIBS, gbufUnis,
                    SHADOW_PC_BYTES, DS_SHADOW, true, CT_EMPTY,
                    PrimitiveTopology.QUADS, targets.shadowSubpass);
            }
        } catch (ShaderCompileException | RuntimeException ex) {
            closePipe(newGbufSolid);
            closePipe(newGbufCutout);
            closePipe(newShadowSolid);
            closePipe(newShadowCutout);
            String msg = String.join(",", eff.modIds()) + ": " + ex.getMessage();
            System.err.println("[bloodstream] WARN BS_TERRAIN_HOOK_FALLBACK: " + msg);
            if (runtime != null) {
                runtime.diagnostics().warn("BS_TERRAIN_HOOK_FALLBACK", msg);
            }
            restoreBaseTerrainPipelines();
            return;
        }

        closeHookedTerrainPipelines();
        hookedTerrainGbufSolid = newGbufSolid;
        hookedTerrainGbufCutout = newGbufCutout;
        hookedShadowTerrainSolid = newShadowSolid;
        hookedShadowTerrainCutout = newShadowCutout;
        terrainGbufSolid = newGbufSolid;
        terrainGbufCutout = newGbufCutout;
        shadowTerrainSolid = newShadowSolid != null ? newShadowSolid : baseShadowTerrainSolid;
        shadowTerrainCutout = newShadowCutout != null ? newShadowCutout : baseShadowTerrainCutout;
        appliedTerrainHookPlan = eff;
    }

    private static List<CreateInfo.Uniform> withExtraUniforms(
        List<CreateInfo.Uniform> base, List<CreateInfo.Uniform> extra
    ) {
        if (extra.isEmpty()) return base;
        List<CreateInfo.Uniform> out = new ArrayList<>(base.size() + extra.size());
        out.addAll(base);
        out.addAll(extra);
        return out;
    }

    private void restoreBaseTerrainPipelines() {
        closeHookedTerrainPipelines();
        shadowTerrainSolid = baseShadowTerrainSolid;
        shadowTerrainCutout = baseShadowTerrainCutout;
        terrainGbufSolid = baseTerrainGbufSolid;
        terrainGbufCutout = baseTerrainGbufCutout;
        appliedTerrainHookPlan = TerrainShaderHooks.Plan.EMPTY;
    }

    private void closeHookedTerrainPipelines() {
        hookedShadowTerrainSolid = closePipe(hookedShadowTerrainSolid);
        hookedShadowTerrainCutout = closePipe(hookedShadowTerrainCutout);
        hookedTerrainGbufSolid = closePipe(hookedTerrainGbufSolid);
        hookedTerrainGbufCutout = closePipe(hookedTerrainGbufCutout);
    }

    private void closeCorePipelines() {
        closeHookedTerrainPipelines();
        baseShadowTerrainSolid = closePipe(baseShadowTerrainSolid);
        baseShadowTerrainCutout = closePipe(baseShadowTerrainCutout);
        baseTerrainGbufSolid = closePipe(baseTerrainGbufSolid);
        baseTerrainGbufCutout = closePipe(baseTerrainGbufCutout);
        shadowTerrainSolid = closePipe(shadowTerrainSolid);
        shadowTerrainCutout = closePipe(shadowTerrainCutout);
        shadowColor = closePipe(shadowColor);
        depthClear = closePipe(depthClear);
        terrainGbufSolid = closePipe(terrainGbufSolid);
        terrainGbufCutout = closePipe(terrainGbufCutout);
        appliedTerrainHookGen = 0L;
        appliedTerrainHookPlan = TerrainShaderHooks.Plan.EMPTY;
        skyLut = closePipe(skyLut);
        gi = closePipe(gi);
        volumetrics = closePipe(volumetrics);
        deferred = closePipe(deferred);
        water = closePipe(water);
        waterDepthOnly = closePipe(waterDepthOnly);
        taa = closePipe(taa);
        bloomDown = closePipe(bloomDown);
        bloomUp = closePipe(bloomUp);
        exposure = closePipe(exposure);
        stylePost = closePipe(stylePost);
        finalPass = closePipe(finalPass);
        finalPassFormat = null;
        compiled = false;
    }

    @Override
    public void close() {
        shadowSubpass = null;
        gbufferSubpass = null;
        hdrTranslucentSubpass = null;
        clearRedirectCaches();
        closeCorePipelines();
        activeDevice = null;
        activeRuntime = null;
        compileFailed = false;
        lastError = null;
    }

    private static CompiledRenderPipeline closePipe(CompiledRenderPipeline p) {
        if (p != null && !p.isClosed()) {
            p.close();
        }
        return null;
    }
}