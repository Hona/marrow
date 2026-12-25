package com.marrow.mc264;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreAgent;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.GlobalSettingsUniform;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.lwjgl.sdl.SDL_Event;

/**
 * Backend-agnostic Renderpearl frontend and frame-graph optimizations for Minecraft 26.4.1.
 *
 * <p>Contains zero Vulkan imports so every optimization runs identically on Vulkan, Metal 3,
 * and Lavapipe. All hooks are gated on {@link RenderAccelState#stateDedup} and per-feature
 * ablation kill-switches, and preserve exact pixel output.
 */
public final class RenderpearlFrameAccel {

    private RenderpearlFrameAccel() {}

    // =========================================================================
    // FrontendRenderPass state & uniform deduplication (backend-agnostic)
    // =========================================================================

    /** Replaces {@code views.stream().map(GpuTextureView::texture).toList()} in {@code FrontendRenderPass.<init>}. */
    public static List<GpuTexture> extractAttachmentTextures(List<GpuTextureView> views) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FE_DEDUP) {
            return views.stream().map(GpuTextureView::texture).toList();
        }
        int n = views.size();
        if (n == 0) {
            return List.of();
        }
        if (n == 1) {
            GpuTexture t0 = views.get(0).texture();
            return t0 != null ? List.of(t0) : java.util.Collections.singletonList(null);
        }
        if (n == 2) {
            GpuTexture t0 = views.get(0).texture();
            GpuTexture t1 = views.get(1).texture();
            if (t0 != null && t1 != null) {
                return List.of(t0, t1);
            }
        }
        ArrayList<GpuTexture> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(views.get(i).texture());
        }
        return out;
    }

    /** {@code HEAD_VETO} on {@code FrontendRenderPass.setPipeline}. */
    public static boolean shouldSkipFeSetPipeline(Object boundPipeline, CompiledRenderPipeline pipeline) {
        if (RenderAccelState.stateDedup && !RenderAccelState.DISABLE_FE_DEDUP
            && boundPipeline != null && boundPipeline == pipeline) {
            RenderAccelState.fePipelineSkipped++;
            return true;
        }
        return false;
    }

    /**
     * Replaces {@code this.uniforms.forEach(this::setUniform)} in
     * {@code FrontendRenderPass.setPipeline}. Re-pushes active uniforms to {@code backend}
     * without re-inserting every entry into {@code this.uniforms} or traversing the
     * {@code Object2IntMaps$UnmodifiableMap} wrapper when uniform names are unique.
     */
    public static void repushFeUniforms(
        HashMap<String, Object> uniforms,
        FrontendRenderPipeline pipeline,
        RenderPassBackend backend
    ) {
        if (uniforms.isEmpty() || pipeline == null) {
            return;
        }
        Object2IntMap<String> indices = pipeline.uniformIndices();
        if (RenderAccelState.stateDedup && !RenderAccelState.DISABLE_FE_DEDUP) {
            List<CompiledRenderPipeline.CreateInfo.Uniform> pipeUniforms = pipeline.uniforms();
            int n = pipeUniforms.size();
            if (n == 0) {
                return;
            }
            if (indices.size() == n) {
                for (int i = 0; i < n; i++) {
                    CompiledRenderPipeline.CreateInfo.Uniform u = pipeUniforms.get(i);
                    Object val = uniforms.get(u.name());
                    if (val != null) {
                        int binding = u.binding();
                        if (binding != -1) {
                            backend.setUniform(binding, val);
                        }
                    }
                }
                RenderAccelState.feUniformRepushFast++;
                return;
            }
        }
        for (Map.Entry<String, Object> e : uniforms.entrySet()) {
            int idx = indices.getOrDefault(e.getKey(), -1);
            if (idx != -1) {
                backend.setUniform(idx, e.getValue());
            }
        }
    }

    /** {@code HEAD_VETO} on {@code FrontendRenderPass.setUniform(String, GpuTextureView)}. */
    public static boolean shouldSkipFeSetUniformView(
        HashMap<String, Object> uniforms, String name, GpuTextureView view
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FE_DEDUP) {
            return false;
        }
        if (uniforms.get(name) == view) {
            RenderAccelState.feUniformSkipped++;
            return true;
        }
        return false;
    }

    /** {@code HEAD_VETO} on {@code FrontendRenderPass.setUniform(String, GpuTextureView, GpuSampler)}. */
    public static boolean shouldSkipFeSetUniformSampler(
        HashMap<String, Object> uniforms, String name, GpuTextureView view, GpuSampler sampler
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FE_DEDUP) {
            return false;
        }
        if (view == null && sampler == null) {
            if (uniforms.get(name) == null) {
                RenderAccelState.feUniformSkipped++;
                return true;
            }
            return false;
        }
        if (view == null || sampler == null) {
            return false; // Let vanilla throw IllegalArgumentException.
        }
        Object prev = uniforms.get(name);
        if (prev instanceof TextureViewAndSampler tvs && tvs.view() == view && tvs.sampler() == sampler) {
            RenderAccelState.feUniformSkipped++;
            return true;
        }
        return false;
    }

    /** {@code HEAD_VETO} on {@code FrontendRenderPass.setUniform(String, GpuBuffer)}. */
    public static boolean shouldSkipFeSetUniformBuffer(
        HashMap<String, Object> uniforms, String name, GpuBuffer buffer
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FE_DEDUP || buffer == null) {
            return false;
        }
        Object prev = uniforms.get(name);
        if (prev instanceof GpuBufferSlice s && s.buffer() == buffer && s.offset() == 0L && s.length() == buffer.size()) {
            RenderAccelState.feUniformSkipped++;
            return true;
        }
        return false;
    }

    /** {@code HEAD_VETO} on {@code FrontendRenderPass.setUniform(String, GpuBufferSlice)}. */
    public static boolean shouldSkipFeSetUniformSlice(
        HashMap<String, Object> uniforms, String name, GpuBufferSlice slice
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_FE_DEDUP || slice == null) {
            return false;
        }
        Object prev = uniforms.get(name);
        if (prev instanceof GpuBufferSlice s
            && s.buffer() == slice.buffer()
            && s.offset() == slice.offset()
            && s.length() == slice.length()) {
            RenderAccelState.feUniformSkipped++;
            return true;
        }
        return false;
    }

    // =========================================================================
    // Texture-write invalidation for water_mask and targets.sky caches
    // =========================================================================

    private static GpuTexture clearedWaterMaskTex;
    private static boolean frameHasWaterMask = true;

    private static GpuTexture cachedSkyTex;
    private static GpuTexture pendingSkyTex;

    /** {@code HEAD} on {@code FrontendCommandEncoder.createRenderPass}. */
    public static void onFrontendCreateRenderPass(RenderPassDescriptor desc) {
        if ((clearedWaterMaskTex == null && cachedSkyTex == null) || desc == null) {
            return;
        }
        List<RenderPassDescriptor.Attachment> atts = desc.attachments();
        for (int i = 0, n = atts.size(); i < n; i++) {
            GpuTextureView v = atts.get(i).textureView();
            if (v != null) {
                onTextureWritten(v.texture());
            }
        }
    }

    /** {@code HEAD} on {@code FrontendCommandEncoder} color-clear / texture-write methods. */
    public static void onTextureWritten(GpuTexture tex) {
        if (tex == null) {
            return;
        }
        if (tex == clearedWaterMaskTex) {
            clearedWaterMaskTex = null;
        }
        if (tex == cachedSkyTex) {
            cachedSkyTex = null;
        }
    }

    /** {@code HEAD} on {@code RenderTargetDescriptor.free(RenderTarget)}. */
    public static void onRenderTargetFree(RenderTarget rt) {
        if (rt != null) {
            onTextureWritten(rt.getColorTexture());
        }
    }

    // =========================================================================
    // (a) Dead full-screen clears (water_mask, render3dHud, pre-GUI, OIT clouds)
    // =========================================================================

    private static boolean deadClearsEnabled() {
        return RenderAccelState.stateDedup && !RenderAccelState.DISABLE_DEAD_CLEARS;
    }

    /** {@code HEAD} on {@code LevelRenderer.addMainPass}. */
    public static void onAddMainPass(FeatureRenderDispatcher.PreparedFrame preparedFrame) {
        frameHasWaterMask = preparedFrame == null || preparedFrame.hasAnyWaterMask();
    }

    private static final long WORLD_DEPTH_HOOKS_MASK =
        HostAbi.HOOK_WORLD_POST
            | HostAbi.HOOK_WORLD_RENDER_INSTANCED
            | HostAbi.HOOK_WORLD_SHADOW
            | HostAbi.HOOK_WORLD_GBUFFER
            | HostAbi.HOOK_WORLD_DEFERRED
            | HostAbi.HOOK_WORLD_TRANSLUCENT;

    /**
     * {@code REDIRECT_INVOKE} on {@code CommandEncoder.createRenderPass} inside
     * {@code LevelRenderer.lambda$addMainPass$0}. Switches the {@code main} color attachment's
     * load op from {@code CLEAR} to {@code DONT_CARE} when {@code improvedFog && shouldRenderSky}
     * (every pixel is overwritten by opaque geometry or {@code blitSky}), and switches the
     * {@code main} depth attachment's store op to {@code DONT_CARE} when nothing reads world
     * depth after the {@code main} pass closes.
     */
    public static RenderPass createMainRenderPass(
        CommandEncoder encoder,
        Supplier<String> label,
        RenderPassLayout layout,
        GpuTextureView colorView,
        Optional<Vector4fc> clearColor,
        GpuTextureView depthView,
        OptionalDouble clearDepth,
        FeatureRenderDispatcher.PreparedFrame preparedFrame,
        boolean useImprovedTransparency,
        boolean hasAlwaysOnTopGizmos,
        boolean hasPostEffectsArg,
        boolean shouldRenderSky,
        OptionsRenderState opts,
        LevelRenderState lrs,
        GameRenderer gameRenderer,
        boolean rendersEntityOutline
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_MAIN_LOAD_STORE
            || colorView == null || depthView == null) {
            return encoder.createRenderPass(label, layout, colorView, clearColor, depthView, clearDepth);
        }
        boolean skipColorClear = opts != null && opts.improvedFog && shouldRenderSky
            && (lrs == null || !lrs.renderWireframeTerrain)
            && clearColor != null && clearColor.isPresent();
        boolean skipDepthStore = !useImprovedTransparency
            && !hasPostEffectsArg
            && !rendersEntityOutline
            && !hasAlwaysOnTopGizmos
            && preparedFrame != null && !preparedFrame.hasAnySeeThrough()
            && !hasActivePostEffects(gameRenderer)
            && !hasActiveWorldDepthHooks()
            && !RenderAccelState.opaqueDepthCaptureArmed
            && clearDepth != null && clearDepth.isPresent();
        if (!skipColorClear && !skipDepthStore) {
            return encoder.createRenderPass(label, layout, colorView, clearColor, depthView, clearDepth);
        }
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(label, layout);
        if (skipColorClear) {
            b.withAttachmentDontLoad(colorView);
            RenderAccelState.mainColorClearsSkipped++;
        } else if (clearColor != null && clearColor.isPresent()) {
            b.withAttachment(colorView, clearColor.get());
        } else {
            b.withAttachment(colorView);
        }
        if (skipDepthStore) {
            b.withAttachmentDontStore(depthView, (float) clearDepth.getAsDouble());
            RenderAccelState.mainDepthStoresSkipped++;
        } else if (clearDepth != null && clearDepth.isPresent()) {
            b.withAttachment(depthView, (float) clearDepth.getAsDouble());
        } else {
            b.withAttachment(depthView);
        }
        RenderPass.RenderArea area =
            new RenderPass.RenderArea(0, 0, colorView.getWidth(0), colorView.getHeight(0));
        return encoder.createRenderPass(b.build(area));
    }

    private static boolean hasActivePostEffects(GameRenderer gr) {
        // Note: GameRenderer.END_OF_FRAME_POST_EFFECT is always added to requestedPostEffects;
        // preparePostEffects filters valid chains into appliedPostEffects before renderLevel.
        return gr == null
            || !gr.getAppliedPostEffects().isEmpty()
            || gr.spectatedEntityPostEffect() != null;
    }

    private static boolean hasActiveWorldDepthHooks() {
        long mask = MarrowBridge.activeHooksMask;
        HostCoreRuntime rt = HostCoreAgent.Boot.activeRuntime();
        if (rt != null) {
            mask |= rt.activeHooksMask();
        }
        return (mask & WORLD_DEPTH_HOOKS_MASK) != 0L;
    }

    /** {@code REDIRECT_INVOKE} on {@code CommandEncoder.clearColorTexture} in {@code RenderTargetDescriptor.prepare}. */
    public static void maybeClearPreparedColor(CommandEncoder encoder, GpuTexture tex, Vector4fc color) {
        boolean isWaterMaskClear = tex != null && color != null
            && tex.getFormat() == GpuFormat.R32_FLOAT
            && Float.floatToRawIntBits(color.x()) == 0xBF80_0000; // -1.0f
        if (isWaterMaskClear && deadClearsEnabled() && !frameHasWaterMask
            && tex == clearedWaterMaskTex && !tex.isClosed()) {
            RenderAccelState.clearsSkipped++;
            return;
        }
        encoder.clearColorTexture(tex, color);
        if (isWaterMaskClear && deadClearsEnabled()) {
            clearedWaterMaskTex = tex;
        }
    }

    /** {@code REDIRECT_INVOKE} on {@code CommandEncoder.clearDepthTexture} in {@code GameRenderer.render3dHud}. */
    public static void maybeClear3dHudDepth(
        CommandEncoder encoder,
        GpuTexture depthTex,
        double depth,
        CameraRenderState cam,
        PlayerRenderState player,
        OptionsRenderState opts,
        boolean hasPostEffects,
        GameRenderState grs,
        Minecraft mc
    ) {
        if (deadClearsEnabled() && !hasPostEffects && cam != null && player != null && opts != null && grs != null) {
            boolean hudHidden = grs.guiRenderState.isHudHidden;
            boolean sleeping = cam.entityRenderState.isSleeping;
            boolean willRenderHand = !cam.isPanoramicMode
                && player.hasPlayer
                && grs.optionsRenderState.cameraType.isFirstPerson()
                && !sleeping
                && !hudHidden
                && (mc == null || mc.gameMode == null || mc.gameMode.getPlayerMode() != GameType.SPECTATOR);
            boolean willRenderScreenEffects =
                (!sleeping && player.hasPlayer && player.avatarRenderState != null
                    && (player.blockOverlay != null
                        || (cam.isFirstPerson && !player.avatarRenderState.isSpectator
                            && (player.waterOverlay != null || player.isOnFire))))
                || (!hudHidden && player.itemActivation != null);
            boolean willRenderCrosshair = grs.levelRenderState.render3dCrosshair
                && opts.cameraType.isFirstPerson()
                && !hudHidden;
            if (!willRenderHand && !willRenderScreenEffects && !willRenderCrosshair) {
                RenderAccelState.clearsSkipped++;
                return;
            }
        }
        encoder.clearDepthTexture(depthTex, depth);
    }

    /** {@code REDIRECT_INVOKE} on {@code CommandEncoder.clearDepthTexture} in {@code GameRenderer.render()}. */
    public static void maybeClearPreGuiDepth(CommandEncoder encoder, GpuTexture depthTex, double depth) {
        // GuiRenderer.executeDrawRange, CubeMap.render, and Marrow's 2D UI pipeline are all COLOR_ONLY;
        // GuiItemAtlas and PictureInPicture renderers own separate depth textures.
        if (deadClearsEnabled()) {
            RenderAccelState.clearsSkipped++;
            return;
        }
        encoder.clearDepthTexture(depthTex, depth);
    }

    /** {@code REDIRECT_INVOKE} on {@code CommandEncoder.clearColorAndDepthTextures} in {@code LevelRenderer.lambda$addCloudsPass$0}. */
    public static void maybeClearUnusedOitClouds(
        CommandEncoder encoder, GpuTexture colorTex, Vector4fc color, GpuTexture depthTex, double depth
    ) {
        if (deadClearsEnabled()) {
            RenderAccelState.clearsSkipped++;
            return;
        }
        encoder.clearColorAndDepthTextures(colorTex, color, depthTex, depth);
    }

    /** {@code REDIRECT_INVOKE} on {@code GameRenderer.useImprovedTransparency()} in {@code LevelRenderer.getImprovedFogTextures}. */
    public static boolean shouldAttachCloudsInFog(
        GameRenderer gameRenderer, OptionsRenderState opts, LevelRenderState lrs
    ) {
        if (!gameRenderer.useImprovedTransparency()) {
            return false;
        }
        if (deadClearsEnabled() && opts != null && lrs != null) {
            return opts.cloudStatus != CloudStatus.OFF && ARGB.alpha(lrs.cloudColor) > 0;
        }
        return true;
    }

    // =========================================================================
    // (b) ProjectionMatrixBuffer.writeBuffer(Matrix4f) dedup
    // =========================================================================

    private static final WeakHashMap<ProjectionMatrixBuffer, int[]> PROJ_BITS = new WeakHashMap<>();
    private static final WeakHashMap<GpuBufferSlice, int[]> SLICE_PROJ_BITS = new WeakHashMap<>();
    private static ProjectionMatrixBuffer lastPmb;
    private static int[] lastPmbBits;
    private static GpuBufferSlice lastProjSlice;
    private static int[] lastProjSliceBits;

    /** {@code HEAD_OVERRIDE_REF} on {@code ProjectionMatrixBuffer.writeBuffer(Matrix4f)}. */
    public static GpuBufferSlice maybeSkipProjectionWrite(
        ProjectionMatrixBuffer self, Matrix4f mat, GpuBufferSlice slice
    ) {
        boolean dedup = RenderAccelState.stateDedup && !RenderAccelState.DISABLE_UBO_DEDUP;
        boolean trackForSky = RenderAccelState.stateDedup && !RenderAccelState.DISABLE_SKY_CACHE;
        boolean trackForTerrain = TerrainShaderAccel.terrainMvpActive || RenderpearlTerrainAccel.terrainDrawEnabled;
        if ((!dedup && !trackForSky && !trackForTerrain) || self == null || mat == null || slice == null) {
            if (self != null && !PROJ_BITS.isEmpty()) {
                onProjectionBufferClose(self, slice);
            }
            return null;
        }
        int[] bits = (self == lastPmb) ? lastPmbBits : PROJ_BITS.get(self);
        if (bits != null && matrixMatches(bits, mat)) {
            lastPmb = self;
            lastPmbBits = bits;
            lastProjSlice = slice;
            lastProjSliceBits = bits;
            if (dedup) {
                RenderAccelState.uboWritesSkipped++;
                return slice;
            }
            return null;
        }
        if (bits == null) {
            bits = new int[16];
            PROJ_BITS.put(self, bits);
            SLICE_PROJ_BITS.put(slice, bits);
        }
        storeMatrix(bits, mat);
        lastPmb = self;
        lastPmbBits = bits;
        lastProjSlice = slice;
        lastProjSliceBits = bits;
        return null;
    }

    /**
     * Copies the exact {@code Matrix4f} most recently written to the currently bound
     * {@link RenderSystem#getProjectionMatrixBuffer()} into {@code out}.
     * Returns {@code false} if that slice has not been observed yet.
     */
    public static boolean copyCurrentProjectionMatrix(Matrix4f out) {
        if (out == null) {
            return false;
        }
        GpuBufferSlice slice = RenderSystem.getProjectionMatrixBuffer();
        if (slice == null) {
            return false;
        }
        int[] b = (slice == lastProjSlice) ? lastProjSliceBits : SLICE_PROJ_BITS.get(slice);
        if (b == null) {
            return false;
        }
        out.set(
            Float.intBitsToFloat(b[0]), Float.intBitsToFloat(b[1]),
            Float.intBitsToFloat(b[2]), Float.intBitsToFloat(b[3]),
            Float.intBitsToFloat(b[4]), Float.intBitsToFloat(b[5]),
            Float.intBitsToFloat(b[6]), Float.intBitsToFloat(b[7]),
            Float.intBitsToFloat(b[8]), Float.intBitsToFloat(b[9]),
            Float.intBitsToFloat(b[10]), Float.intBitsToFloat(b[11]),
            Float.intBitsToFloat(b[12]), Float.intBitsToFloat(b[13]),
            Float.intBitsToFloat(b[14]), Float.intBitsToFloat(b[15])
        );
        return true;
    }

    /** {@code HEAD} on {@code ProjectionMatrixBuffer.close()}. */
    public static void onProjectionBufferClose(ProjectionMatrixBuffer self, GpuBufferSlice slice) {
        PROJ_BITS.remove(self);
        if (slice != null) {
            SLICE_PROJ_BITS.remove(slice);
        }
        if (lastPmb == self) {
            lastPmb = null;
            lastPmbBits = null;
        }
        if (lastProjSlice == slice) {
            lastProjSlice = null;
            lastProjSliceBits = null;
        }
    }

    private static boolean matrixMatches(int[] b, Matrix4fc m) {
        return b[0] == Float.floatToRawIntBits(m.m00())
            && b[1] == Float.floatToRawIntBits(m.m01())
            && b[2] == Float.floatToRawIntBits(m.m02())
            && b[3] == Float.floatToRawIntBits(m.m03())
            && b[4] == Float.floatToRawIntBits(m.m10())
            && b[5] == Float.floatToRawIntBits(m.m11())
            && b[6] == Float.floatToRawIntBits(m.m12())
            && b[7] == Float.floatToRawIntBits(m.m13())
            && b[8] == Float.floatToRawIntBits(m.m20())
            && b[9] == Float.floatToRawIntBits(m.m21())
            && b[10] == Float.floatToRawIntBits(m.m22())
            && b[11] == Float.floatToRawIntBits(m.m23())
            && b[12] == Float.floatToRawIntBits(m.m30())
            && b[13] == Float.floatToRawIntBits(m.m31())
            && b[14] == Float.floatToRawIntBits(m.m32())
            && b[15] == Float.floatToRawIntBits(m.m33());
    }

    private static void storeMatrix(int[] b, Matrix4fc m) {
        b[0] = Float.floatToRawIntBits(m.m00());
        b[1] = Float.floatToRawIntBits(m.m01());
        b[2] = Float.floatToRawIntBits(m.m02());
        b[3] = Float.floatToRawIntBits(m.m03());
        b[4] = Float.floatToRawIntBits(m.m10());
        b[5] = Float.floatToRawIntBits(m.m11());
        b[6] = Float.floatToRawIntBits(m.m12());
        b[7] = Float.floatToRawIntBits(m.m13());
        b[8] = Float.floatToRawIntBits(m.m20());
        b[9] = Float.floatToRawIntBits(m.m21());
        b[10] = Float.floatToRawIntBits(m.m22());
        b[11] = Float.floatToRawIntBits(m.m23());
        b[12] = Float.floatToRawIntBits(m.m30());
        b[13] = Float.floatToRawIntBits(m.m31());
        b[14] = Float.floatToRawIntBits(m.m32());
        b[15] = Float.floatToRawIntBits(m.m33());
    }

    // =========================================================================
    // (c) GlobalSettingsUniform.update(...) dedup
    // =========================================================================

    private static GlobalSettingsUniform lastGsu;
    private static int gsuFx, gsuFy, gsuFz, gsuDx, gsuDy, gsuDz;
    private static int gsuGlint, gsuTime, gsuW, gsuH, gsuBlur;
    private static boolean gsuFlag;

    /** {@code HEAD_VETO} on {@code GlobalSettingsUniform.update}. */
    public static boolean shouldSkipGlobalSettingsUpdate(
        GlobalSettingsUniform self,
        GpuBuffer buffer,
        int width,
        int height,
        double glintStrength,
        long gameTime,
        float partialTick,
        int menuBlurRadius,
        Vec3 cameraPos,
        boolean flag
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_UBO_DEDUP || cameraPos == null) {
            lastGsu = null;
            return false;
        }
        int fx = Mth.floor(cameraPos.x);
        int fy = Mth.floor(cameraPos.y);
        int fz = Mth.floor(cameraPos.z);
        int dx = Float.floatToRawIntBits((float) (fx - cameraPos.x));
        int dy = Float.floatToRawIntBits((float) (fy - cameraPos.y));
        int dz = Float.floatToRawIntBits((float) (fz - cameraPos.z));
        int glint = Float.floatToRawIntBits((float) glintStrength);
        int time = Float.floatToRawIntBits(((float) (gameTime % 24000L) + partialTick) / 24000.0f);
        if (lastGsu == self
            && gsuFx == fx && gsuFy == fy && gsuFz == fz
            && gsuDx == dx && gsuDy == dy && gsuDz == dz
            && gsuGlint == glint && gsuTime == time
            && gsuW == width && gsuH == height
            && gsuBlur == menuBlurRadius && gsuFlag == flag) {
            RenderSystem.setGlobalSettingsUniform(buffer);
            RenderAccelState.uboWritesSkipped++;
            return true;
        }
        lastGsu = self;
        gsuFx = fx;
        gsuFy = fy;
        gsuFz = fz;
        gsuDx = dx;
        gsuDy = dy;
        gsuDz = dz;
        gsuGlint = glint;
        gsuTime = time;
        gsuW = width;
        gsuH = height;
        gsuBlur = menuBlurRadius;
        gsuFlag = flag;
        return false;
    }

    /** {@code HEAD} on {@code GlobalSettingsUniform.close()}. */
    public static void onGlobalSettingsClose(GlobalSettingsUniform self) {
        if (lastGsu == self) {
            lastGsu = null;
        }
    }

    // =========================================================================
    // (d) CloudRenderer.endFrame() skip when clouds did not prepare/render
    // =========================================================================

    private static boolean cloudUboUsed;

    /** {@code HEAD} on {@code CloudRenderer.prepare(...)} and {@code CloudRenderer.render(...)}. */
    public static void onCloudUboUsed() {
        cloudUboUsed = true;
    }

    /** {@code HEAD_VETO} on {@code CloudRenderer.endFrame()}. */
    public static boolean shouldSkipCloudEndFrame() {
        if (RenderAccelState.stateDedup && !RenderAccelState.DISABLE_CLOUD_UBO && !cloudUboUsed) {
            RenderAccelState.cloudRotatesSkipped++;
            return true;
        }
        cloudUboUsed = false;
        return false;
    }

    // =========================================================================
    // (e) SDLEventHandler.pollEvents() persistent SDL_Event
    // =========================================================================

    private static SDL_Event sharedSdlEvent;
    private static Thread sdlEventOwner;
    private static boolean sdlEventInUse;

    /** {@code REDIRECT_INVOKE} on {@code SDL_Event.malloc()} in {@code SDLEventHandler.pollEvents()}. */
    public static SDL_Event acquireSdlEvent() {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_SDL_EVENT) {
            return SDL_Event.malloc();
        }
        Thread cur = Thread.currentThread();
        if (sdlEventOwner == null) {
            sdlEventOwner = cur;
        }
        if (sdlEventOwner != cur || sdlEventInUse) {
            return SDL_Event.malloc();
        }
        SDL_Event ev = sharedSdlEvent;
        if (ev == null) {
            ev = SDL_Event.malloc();
            sharedSdlEvent = ev;
        } else {
            RenderAccelState.sdlEventReuses++;
        }
        sdlEventInUse = true;
        return ev;
    }

    /** {@code REDIRECT_INVOKE} on {@code SDL_Event.close()} in {@code SDLEventHandler.pollEvents()}. */
    public static void releaseSdlEvent(SDL_Event ev) {
        if (ev == sharedSdlEvent && ev != null) {
            sdlEventInUse = false;
            return;
        }
        if (ev != null) {
            ev.close();
        }
    }

    // =========================================================================
    // (f) targets.sky caching (improvedFog=true, exact bit-identical snapshot)
    // =========================================================================

    private static SkyRenderer cachedSkyRenderer;
    private static int cachedSkyW, cachedSkyH;
    private static boolean cachedShouldRenderSky;
    private static final int[] cachedSkyMv = new int[16];
    private static final int[] cachedSkyProj = new int[16];
    private static final int[] cachedSkyFloats = new int[27];
    private static DimensionType.Skybox cachedSkybox;
    private static MoonPhase cachedMoonPhase;
    private static boolean cachedHasOccluder;
    private static boolean cachedBossFog;
    private static boolean cachedHasSunrise;
    private static boolean cachedHasSkyColor;
    private static final int[] scratchSkyFloats = new int[27];

    private static boolean computeShouldRenderSky(LevelRenderState lrs) {
        CameraRenderState cam = lrs.cameraRenderState;
        if (cam.fogData.shouldCreateBossFog) {
            return false;
        }
        FogType ft = cam.fogType;
        if (ft == FogType.POWDER_SNOW || ft == FogType.LAVA || cam.entityRenderState.doesMobEffectBlockSky) {
            return false;
        }
        return lrs.skyRenderState.skybox != DimensionType.Skybox.NONE;
    }

    /** {@code HEAD_VETO} on {@code LevelRenderer.lambda$addSkyPass$0}. */
    public static boolean shouldSkipSkyPass(
        GpuBufferSlice fogBuffer,
        LevelTargetBundle targets,
        LevelRenderState lrs,
        SkyRenderer skyRenderer
    ) {
        pendingSkyTex = null;
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_SKY_CACHE
            || targets == null || targets.sky == null || lrs == null) {
            return false;
        }
        RenderTarget skyRt = targets.sky.get();
        GpuTexture skyTex = skyRt != null ? skyRt.getColorTexture() : null;
        if (skyTex == null || skyTex.isClosed()) {
            return false;
        }
        FogData fog = lrs.cameraRenderState.fogData;
        Vector4f fc = fog.color;
        if (fc == null) {
            return false;
        }
        int w = skyTex.getWidth(0);
        int h = skyTex.getHeight(0);
        if (!computeShouldRenderSky(lrs)) {
            return checkNoSkyCache(skyTex, skyRenderer, w, h, fc);
        }
        if (skyRenderer == null) {
            return false;
        }
        GpuBufferSlice projSlice = RenderSystem.getProjectionMatrixBuffer();
        int[] projBits = (projSlice == lastProjSlice) ? lastProjSliceBits : SLICE_PROJ_BITS.get(projSlice);
        if (projBits == null) {
            cachedSkyTex = null;
            RenderAccelState.skyCacheMisses++;
            return false;
        }
        Matrix4fc mv = RenderSystem.getModelViewStack();
        SkyRenderState s = lrs.skyRenderState;
        fillSkyFloats(scratchSkyFloats, fog, fc, s);
        if (skyCacheMatches(skyTex, skyRenderer, w, h, fog, s, projBits, mv)) {
            RenderSystem.setShaderFog(fogBuffer);
            RenderAccelState.skyCacheHits++;
            return true;
        }
        storeSkyCache(skyTex, skyRenderer, w, h, fog, s, projBits, mv);
        RenderAccelState.skyCacheMisses++;
        return false;
    }

    private static boolean checkNoSkyCache(
        GpuTexture skyTex, SkyRenderer skyRenderer, int w, int h, Vector4f fc
    ) {
        int fc0 = Float.floatToRawIntBits(fc.x);
        int fc1 = Float.floatToRawIntBits(fc.y);
        int fc2 = Float.floatToRawIntBits(fc.z);
        int fc3 = Float.floatToRawIntBits(fc.w);
        if (cachedSkyTex == skyTex && cachedSkyW == w && cachedSkyH == h
            && !cachedShouldRenderSky
            && cachedSkyFloats[0] == fc0 && cachedSkyFloats[1] == fc1
            && cachedSkyFloats[2] == fc2 && cachedSkyFloats[3] == fc3) {
            RenderAccelState.skyCacheHits++;
            return true;
        }
        cachedSkyTex = null;
        cachedSkyRenderer = skyRenderer;
        cachedSkyW = w;
        cachedSkyH = h;
        cachedShouldRenderSky = false;
        cachedSkyFloats[0] = fc0;
        cachedSkyFloats[1] = fc1;
        cachedSkyFloats[2] = fc2;
        cachedSkyFloats[3] = fc3;
        pendingSkyTex = skyTex;
        RenderAccelState.skyCacheMisses++;
        return false;
    }

    private static void fillSkyFloats(int[] f, FogData fog, Vector4f fc, SkyRenderState s) {
        f[0] = Float.floatToRawIntBits(fc.x);
        f[1] = Float.floatToRawIntBits(fc.y);
        f[2] = Float.floatToRawIntBits(fc.z);
        f[3] = Float.floatToRawIntBits(fc.w);
        f[4] = Float.floatToRawIntBits(fog.environmentalStart);
        f[5] = Float.floatToRawIntBits(fog.renderDistanceStart);
        f[6] = Float.floatToRawIntBits(fog.environmentalEnd);
        f[7] = Float.floatToRawIntBits(fog.renderDistanceEnd);
        f[8] = Float.floatToRawIntBits(fog.skyEnd);
        f[9] = Float.floatToRawIntBits(fog.cloudEnd);
        f[10] = Float.floatToRawIntBits(s.occluderStartAngle);
        f[11] = Float.floatToRawIntBits(s.occluderEndAngle);
        f[12] = Float.floatToRawIntBits(s.sunAngle);
        f[13] = Float.floatToRawIntBits(s.moonAngle);
        f[14] = Float.floatToRawIntBits(s.starAngle);
        f[15] = Float.floatToRawIntBits(s.rainBrightness);
        f[16] = Float.floatToRawIntBits(s.starBrightness);
        Vector4fc sr = s.sunriseAndSunsetColor;
        f[17] = sr != null ? Float.floatToRawIntBits(sr.x()) : 0;
        f[18] = sr != null ? Float.floatToRawIntBits(sr.y()) : 0;
        f[19] = sr != null ? Float.floatToRawIntBits(sr.z()) : 0;
        f[20] = sr != null ? Float.floatToRawIntBits(sr.w()) : 0;
        Vector3fc sc = s.skyColor;
        f[21] = sc != null ? Float.floatToRawIntBits(sc.x()) : 0;
        f[22] = sc != null ? Float.floatToRawIntBits(sc.y()) : 0;
        f[23] = sc != null ? Float.floatToRawIntBits(sc.z()) : 0;
        f[24] = Float.floatToRawIntBits(s.endFlashIntensity);
        f[25] = Float.floatToRawIntBits(s.endFlashXAngle);
        f[26] = Float.floatToRawIntBits(s.endFlashYAngle);
    }

    private static boolean skyCacheMatches(
        GpuTexture skyTex, SkyRenderer skyRenderer, int w, int h,
        FogData fog, SkyRenderState s, int[] projBits, Matrix4fc mv
    ) {
        return cachedSkyTex == skyTex
            && cachedSkyRenderer == skyRenderer
            && cachedSkyW == w && cachedSkyH == h
            && cachedShouldRenderSky
            && cachedSkybox == s.skybox
            && cachedMoonPhase == s.moonPhase
            && cachedHasOccluder == s.hasSkyOccluder
            && cachedBossFog == fog.shouldCreateBossFog
            && cachedHasSunrise == (s.sunriseAndSunsetColor != null)
            && cachedHasSkyColor == (s.skyColor != null)
            && Arrays.equals(cachedSkyFloats, scratchSkyFloats)
            && Arrays.equals(cachedSkyProj, projBits)
            && matrixMatches(cachedSkyMv, mv);
    }

    private static void storeSkyCache(
        GpuTexture skyTex, SkyRenderer skyRenderer, int w, int h,
        FogData fog, SkyRenderState s, int[] projBits, Matrix4fc mv
    ) {
        cachedSkyTex = null;
        cachedSkyRenderer = skyRenderer;
        cachedSkyW = w;
        cachedSkyH = h;
        cachedShouldRenderSky = true;
        cachedSkybox = s.skybox;
        cachedMoonPhase = s.moonPhase;
        cachedHasOccluder = s.hasSkyOccluder;
        cachedBossFog = fog.shouldCreateBossFog;
        cachedHasSunrise = s.sunriseAndSunsetColor != null;
        cachedHasSkyColor = s.skyColor != null;
        System.arraycopy(scratchSkyFloats, 0, cachedSkyFloats, 0, scratchSkyFloats.length);
        System.arraycopy(projBits, 0, cachedSkyProj, 0, 16);
        storeMatrix(cachedSkyMv, mv);
        pendingSkyTex = skyTex;
    }

    /** {@code TAIL} on {@code LevelRenderer.lambda$addSkyPass$0}. */
    public static void commitSkyCache() {
        GpuTexture tex = pendingSkyTex;
        if (tex != null) {
            pendingSkyTex = null;
            cachedSkyTex = tex;
        }
    }

    // =========================================================================
    // (g) BLIT_SKY writeDepth = false (screentriangle writes z=0.0 with >= on 0.0-cleared depth)
    // =========================================================================

    private static RenderPipeline blitSkyNoDepthWrite;

    /** {@code REDIRECT_INVOKE} on {@code RenderSystem.getCompiledPipeline} in {@code LevelRenderer.blitSky}. */
    public static CompiledRenderPipeline getBlitSkyPipeline(
        RenderPipeline pipeline, RenderPassLayout.Subpass subpass
    ) {
        if (RenderAccelState.stateDedup && !RenderAccelState.DISABLE_BLIT_SKY_DEPTH
            && pipeline == RenderPipelines.BLIT_SKY) {
            RenderPipeline p = blitSkyNoDepthWrite;
            if (p == null) {
                p = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                    .withLocation("pipeline/blit_sky_no_depth_write")
                    .withVertexShader("core/screentriangle")
                    .withFragmentShader("core/blit_screen")
                    .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
                    .withColorTargetState(ColorTargetState.DEFAULT)
                    .build();
                blitSkyNoDepthWrite = p;
            }
            return RenderSystem.getCompiledPipeline(p, subpass);
        }
        return RenderSystem.getCompiledPipeline(pipeline, subpass);
    }

    // =========================================================================
    // (h) Lightmap.render dedup
    // =========================================================================

    private static Lightmap lastLightmap;
    private static final int[] lastLightmapBits = new int[18];
    private static final int[] scratchLightmapBits = new int[18];

    /** {@code HEAD_VETO} on {@code Lightmap.render(LightmapRenderState)}. */
    public static boolean shouldSkipLightmapRender(Lightmap self, LightmapRenderState state) {
        Mc264DetachedCamera.onLightmapRender(state);
        if (state == null || !state.needsUpdate) {
            return false;
        }
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_LIGHTMAP_DEDUP
            || state.blockLightTint == null || state.skyLightColor == null
            || state.ambientColor == null || state.nightVisionColor == null) {
            lastLightmap = null;
            return false;
        }
        int[] b = scratchLightmapBits;
        b[0] = Float.floatToRawIntBits(state.skyFactor);
        b[1] = Float.floatToRawIntBits(state.blockFactor);
        b[2] = Float.floatToRawIntBits(state.nightVisionEffectIntensity);
        b[3] = Float.floatToRawIntBits(state.darknessEffectScale);
        b[4] = Float.floatToRawIntBits(state.bossOverlayWorldDarkening);
        b[5] = Float.floatToRawIntBits(state.brightness);
        b[6] = Float.floatToRawIntBits(state.blockLightTint.x());
        b[7] = Float.floatToRawIntBits(state.blockLightTint.y());
        b[8] = Float.floatToRawIntBits(state.blockLightTint.z());
        b[9] = Float.floatToRawIntBits(state.skyLightColor.x());
        b[10] = Float.floatToRawIntBits(state.skyLightColor.y());
        b[11] = Float.floatToRawIntBits(state.skyLightColor.z());
        b[12] = Float.floatToRawIntBits(state.ambientColor.x());
        b[13] = Float.floatToRawIntBits(state.ambientColor.y());
        b[14] = Float.floatToRawIntBits(state.ambientColor.z());
        b[15] = Float.floatToRawIntBits(state.nightVisionColor.x());
        b[16] = Float.floatToRawIntBits(state.nightVisionColor.y());
        b[17] = Float.floatToRawIntBits(state.nightVisionColor.z());
        if (lastLightmap == self && Arrays.equals(lastLightmapBits, b)) {
            RenderAccelState.lightmapSkipped++;
            return true;
        }
        lastLightmap = self;
        System.arraycopy(b, 0, lastLightmapBits, 0, b.length);
        return false;
    }

    /** {@code HEAD} on {@code Lightmap.close()}. */
    public static void onLightmapClose(Lightmap self) {
        if (lastLightmap == self) {
            lastLightmap = null;
        }
        clearMovingBlockCache();
    }

    // =========================================================================
    // (i) MovingBlockFeatureRenderer exact tessellation & renderer reuse cache
    // =========================================================================

    private static final int MB_CACHE_SLOTS = 64;
    private static final int MB_CACHE_MASK = MB_CACHE_SLOTS - 1;
    private static final int MB_MAX_QUADS = 128;

    private static final VarHandle VH_LLE_BLOCK;
    private static final VarHandle VH_LLE_SKY;
    private static final VarHandle VH_LE_STORAGE;
    private static final VarHandle VH_LLSS_VISIBLE;
    private static final boolean MB_LIGHT_HANDLES_OK;

    static {
        VarHandle lleBlock = null;
        VarHandle lleSky = null;
        VarHandle leStorage = null;
        VarHandle llssVis = null;
        boolean ok = false;
        try {
            MethodHandles.Lookup base = MethodHandles.lookup();
            MethodHandles.Lookup lle = MethodHandles.privateLookupIn(LevelLightEngine.class, base);
            lleBlock = lle.findVarHandle(LevelLightEngine.class, "blockEngine", LightEngine.class);
            lleSky = lle.findVarHandle(LevelLightEngine.class, "skyEngine", LightEngine.class);
            MethodHandles.Lookup le = MethodHandles.privateLookupIn(LightEngine.class, base);
            leStorage = le.findVarHandle(LightEngine.class, "storage", LayerLightSectionStorage.class);
            MethodHandles.Lookup llss = MethodHandles.privateLookupIn(LayerLightSectionStorage.class, base);
            llssVis = llss.findVarHandle(LayerLightSectionStorage.class, "visibleSectionData", DataLayerStorageMap.class);
            ok = true;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Fail open to vanilla tessellation if field layout is unavailable.
        }
        VH_LLE_BLOCK = lleBlock;
        VH_LLE_SKY = lleSky;
        VH_LE_STORAGE = leStorage;
        VH_LLSS_VISIBLE = llssVis;
        MB_LIGHT_HANDLES_OK = ok;
    }

    private static final class MovingBlockEntry {
        BlockState state;
        BlockStateModel model;
        BlockColors blockColors;
        boolean ao;
        long posLong;
        long seed;
        Object biome;
        CardinalLighting cardinalLighting;
        LevelLightEngine lightEngine;
        Object blockVis;
        Object skyVis;
        int count;
        float[] xyz;
        BakedQuad[] quads;
        short[] brightness;
        int[] lightCoords;
        int[] overlayAndColor;
    }

    private static final MovingBlockEntry[] MB_CACHE = new MovingBlockEntry[MB_CACHE_SLOTS];
    private static LevelLightEngine mbLastLightEngine;
    private static ModelBlockRenderer mbCachedRenderer;
    private static boolean mbCachedRendererAo;
    private static boolean mbCachedRendererCull;
    private static BlockColors mbCachedRendererColors;
    private static QuadInstance mbScratchQi;

    // Reusable miss-capture buffers (Render thread only).
    private static final float[] MB_CAP_XYZ = new float[MB_MAX_QUADS * 3];
    private static final BakedQuad[] MB_CAP_QUADS = new BakedQuad[MB_MAX_QUADS];
    private static final short[] MB_CAP_BRIGHT = new short[MB_MAX_QUADS * 4];
    private static final int[] MB_CAP_LIGHT = new int[MB_MAX_QUADS * 4];
    private static final int[] MB_CAP_OC = new int[MB_MAX_QUADS * 2];
    private static int mbCapCount;
    private static boolean mbCapOverflow;
    private static BlockQuadOutput mbCapDelegate;
    private static final BlockQuadOutput MB_CAP_OUTPUT = (x, y, z, quad, qi) -> {
        int i = mbCapCount;
        if (!mbCapOverflow) {
            if (i < MB_MAX_QUADS) {
                int p3 = i * 3;
                MB_CAP_XYZ[p3] = x;
                MB_CAP_XYZ[p3 + 1] = y;
                MB_CAP_XYZ[p3 + 2] = z;
                MB_CAP_QUADS[i] = quad;
                int p4 = i * 4;
                MB_CAP_BRIGHT[p4] = qi.getBrightness(0);
                MB_CAP_BRIGHT[p4 + 1] = qi.getBrightness(1);
                MB_CAP_BRIGHT[p4 + 2] = qi.getBrightness(2);
                MB_CAP_BRIGHT[p4 + 3] = qi.getBrightness(3);
                MB_CAP_LIGHT[p4] = qi.getLightCoords(0);
                MB_CAP_LIGHT[p4 + 1] = qi.getLightCoords(1);
                MB_CAP_LIGHT[p4 + 2] = qi.getLightCoords(2);
                MB_CAP_LIGHT[p4 + 3] = qi.getLightCoords(3);
                int p2 = i * 2;
                MB_CAP_OC[p2] = qi.overlayCoords();
                MB_CAP_OC[p2 + 1] = qi.getColor();
                mbCapCount = i + 1;
            } else {
                mbCapOverflow = true;
            }
        }
        mbCapDelegate.put(x, y, z, quad, qi);
    };

    /** Clears cached moving-block quads and the reused {@link ModelBlockRenderer} on level reset. */
    public static void clearMovingBlockCache() {
        Arrays.fill(MB_CACHE, null);
        mbLastLightEngine = null;
        mbCachedRenderer = null;
        mbCachedRendererColors = null;
    }

    /** {@code HEAD_VETO} on {@code MovingBlockFeatureRenderer.buildGroup}. */
    public static boolean shouldSkipEmptyMovingBlockGroup(List<?> submits) {
        return RenderAccelState.stateDedup && !RenderAccelState.DISABLE_MOVING_BLOCK
            && submits != null && submits.isEmpty();
    }

    /**
     * Reuses a single Render-thread {@link ModelBlockRenderer} for
     * {@code MovingBlockFeatureRenderer.buildGroup}. {@code ModelBlockRenderer.tesselateBlock}
     * resets its seed, parts list, and tint cache in a {@code finally} block.
     */
    public static ModelBlockRenderer acquireMovingBlockRenderer(boolean ao, boolean cull, BlockColors blockColors) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_MOVING_BLOCK
            || !RenderSystem.isOnRenderThread()) {
            return new ModelBlockRenderer(ao, cull, blockColors);
        }
        ModelBlockRenderer cached = mbCachedRenderer;
        if (cached != null && mbCachedRendererAo == ao && mbCachedRendererCull == cull
            && mbCachedRendererColors == blockColors) {
            return cached;
        }
        cached = new ModelBlockRenderer(ao, cull, blockColors);
        mbCachedRenderer = cached;
        mbCachedRendererAo = ao;
        mbCachedRendererCull = cull;
        mbCachedRendererColors = blockColors;
        return cached;
    }

    private static Object readVisibleLightData(LevelLightEngine engine, VarHandle engineHandle) {
        if (engine == null || engine == LevelLightEngine.EMPTY) {
            return null;
        }
        LightEngine<?, ?> sub = (LightEngine<?, ?>) engineHandle.get(engine);
        if (sub == null) {
            return null;
        }
        LayerLightSectionStorage<?> storage = (LayerLightSectionStorage<?>) VH_LE_STORAGE.get(sub);
        return storage != null ? VH_LLSS_VISIBLE.getVolatile(storage) : null;
    }

    /**
     * {@code REDIRECT_INVOKE} on {@code ModelBlockRenderer.tesselateBlock} inside
     * {@code MovingBlockFeatureRenderer.buildGroup}. Caches the exact emitted
     * {@code (x, y, z, BakedQuad, QuadInstance)} stream keyed on all inputs plus the immutable
     * copy-on-write {@code LayerLightSectionStorage.visibleSectionData} snapshots for block and
     * sky light, keeping output 100% bit-identical while skipping repeated AO light lookups.
     */
    public static void tesselateMovingBlock(
        ModelBlockRenderer renderer,
        BlockQuadOutput out,
        float ox,
        float oy,
        float oz,
        BlockAndTintGetter getter,
        BlockPos pos,
        BlockState state,
        BlockStateModel model,
        long seed,
        boolean ao,
        FeatureFrameContext ctx
    ) {
        if (!RenderAccelState.stateDedup || RenderAccelState.DISABLE_MOVING_BLOCK
            || !MB_LIGHT_HANDLES_OK || ox != 0.0f || oy != 0.0f || oz != 0.0f
            || getter == null || getter.getClass() != MovingBlockRenderState.class
            || pos == null || state == null || model == null || ctx == null
            || mbCapDelegate != null || !RenderSystem.isOnRenderThread()) {
            renderer.tesselateBlock(out, ox, oy, oz, getter, pos, state, model, seed);
            return;
        }
        MovingBlockRenderState mrs = (MovingBlockRenderState) getter;
        LevelLightEngine le = mrs.lightEngine;
        if (le != null && le != LevelLightEngine.EMPTY && le.getClass() != LevelLightEngine.class) {
            renderer.tesselateBlock(out, ox, oy, oz, getter, pos, state, model, seed);
            return;
        }
        if (le != null && le != LevelLightEngine.EMPTY && le != mbLastLightEngine) {
            Arrays.fill(MB_CACHE, null);
            mbLastLightEngine = le;
        }
        Object blockVis = readVisibleLightData(le, VH_LLE_BLOCK);
        Object skyVis = readVisibleLightData(le, VH_LLE_SKY);
        BlockColors colors = ctx.blockColors();
        long posLong = pos.asLong();
        Object biome = mrs.biome;
        CardinalLighting card = mrs.cardinalLighting;

        int h = Long.hashCode(posLong) * 31 + System.identityHashCode(state);
        h = h * 31 + Long.hashCode(seed);
        h ^= (h >>> 16);
        int slot = h & MB_CACHE_MASK;

        MovingBlockEntry e = MB_CACHE[slot];
        if (e != null
            && e.state == state
            && e.model == model
            && e.blockColors == colors
            && e.ao == ao
            && e.posLong == posLong
            && e.seed == seed
            && e.biome == biome
            && e.lightEngine == le
            && e.blockVis == blockVis
            && e.skyVis == skyVis
            && Objects.equals(e.cardinalLighting, card)) {
            RenderAccelState.movingBlockHits++;
            QuadInstance qi = mbScratchQi;
            if (qi == null) {
                qi = new QuadInstance();
                mbScratchQi = qi;
            }
            int n = e.count;
            float[] xyz = e.xyz;
            BakedQuad[] quads = e.quads;
            short[] br = e.brightness;
            int[] lc = e.lightCoords;
            int[] oc = e.overlayAndColor;
            for (int i = 0; i < n; i++) {
                int p4 = i * 4;
                qi.setBrightness(0, br[p4]);
                qi.setBrightness(1, br[p4 + 1]);
                qi.setBrightness(2, br[p4 + 2]);
                qi.setBrightness(3, br[p4 + 3]);
                qi.setLightCoords(0, lc[p4]);
                qi.setLightCoords(1, lc[p4 + 1]);
                qi.setLightCoords(2, lc[p4 + 2]);
                qi.setLightCoords(3, lc[p4 + 3]);
                int p2 = i * 2;
                qi.setOverlayCoords(oc[p2]);
                qi.setColor(oc[p2 + 1]);
                int p3 = i * 3;
                out.put(xyz[p3], xyz[p3 + 1], xyz[p3 + 2], quads[i], qi);
            }
            return;
        }

        RenderAccelState.movingBlockMisses++;
        mbCapCount = 0;
        mbCapOverflow = false;
        mbCapDelegate = out;
        try {
            renderer.tesselateBlock(MB_CAP_OUTPUT, 0.0f, 0.0f, 0.0f, getter, pos, state, model, seed);
        } finally {
            mbCapDelegate = null;
        }
        int n = mbCapCount;
        boolean overflow = mbCapOverflow;
        if (!overflow
            && readVisibleLightData(le, VH_LLE_BLOCK) == blockVis
            && readVisibleLightData(le, VH_LLE_SKY) == skyVis) {
            MovingBlockEntry ne = new MovingBlockEntry();
            ne.state = state;
            ne.model = model;
            ne.blockColors = colors;
            ne.ao = ao;
            ne.posLong = posLong;
            ne.seed = seed;
            ne.biome = biome;
            ne.cardinalLighting = card;
            ne.lightEngine = le;
            ne.blockVis = blockVis;
            ne.skyVis = skyVis;
            ne.count = n;
            ne.xyz = Arrays.copyOf(MB_CAP_XYZ, n * 3);
            ne.quads = Arrays.copyOf(MB_CAP_QUADS, n);
            ne.brightness = Arrays.copyOf(MB_CAP_BRIGHT, n * 4);
            ne.lightCoords = Arrays.copyOf(MB_CAP_LIGHT, n * 4);
            ne.overlayAndColor = Arrays.copyOf(MB_CAP_OC, n * 2);
            MB_CACHE[slot] = ne;
        }
        if (n > 0) {
            Arrays.fill(MB_CAP_QUADS, 0, n, null);
        }
    }
}
