package com.marrow.mc264;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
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
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.WeakHashMap;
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
        if ((!dedup && !trackForSky) || self == null || mat == null || slice == null) {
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
        int w = skyTex.getWidth(0);
        int h = skyTex.getHeight(0);
        FogData fog = lrs.cameraRenderState.fogData;
        Vector4f fc = fog.color;
        if (fc == null) {
            return false;
        }
        boolean shouldRender = computeShouldRenderSky(lrs);
        int fc0 = Float.floatToRawIntBits(fc.x);
        int fc1 = Float.floatToRawIntBits(fc.y);
        int fc2 = Float.floatToRawIntBits(fc.z);
        int fc3 = Float.floatToRawIntBits(fc.w);

        if (!shouldRender) {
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
        Vector4fc sr = s.sunriseAndSunsetColor;
        Vector3fc sc = s.skyColor;
        boolean hasSr = sr != null;
        boolean hasSc = sc != null;

        int[] f = scratchSkyFloats;
        f[0] = fc0;
        f[1] = fc1;
        f[2] = fc2;
        f[3] = fc3;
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
        f[17] = hasSr ? Float.floatToRawIntBits(sr.x()) : 0;
        f[18] = hasSr ? Float.floatToRawIntBits(sr.y()) : 0;
        f[19] = hasSr ? Float.floatToRawIntBits(sr.z()) : 0;
        f[20] = hasSr ? Float.floatToRawIntBits(sr.w()) : 0;
        f[21] = hasSc ? Float.floatToRawIntBits(sc.x()) : 0;
        f[22] = hasSc ? Float.floatToRawIntBits(sc.y()) : 0;
        f[23] = hasSc ? Float.floatToRawIntBits(sc.z()) : 0;
        f[24] = Float.floatToRawIntBits(s.endFlashIntensity);
        f[25] = Float.floatToRawIntBits(s.endFlashXAngle);
        f[26] = Float.floatToRawIntBits(s.endFlashYAngle);

        if (cachedSkyTex == skyTex
            && cachedSkyRenderer == skyRenderer
            && cachedSkyW == w && cachedSkyH == h
            && cachedShouldRenderSky
            && cachedSkybox == s.skybox
            && cachedMoonPhase == s.moonPhase
            && cachedHasOccluder == s.hasSkyOccluder
            && cachedBossFog == fog.shouldCreateBossFog
            && cachedHasSunrise == hasSr
            && cachedHasSkyColor == hasSc
            && Arrays.equals(cachedSkyFloats, f)
            && Arrays.equals(cachedSkyProj, projBits)
            && matrixMatches(cachedSkyMv, mv)) {
            RenderSystem.setShaderFog(fogBuffer);
            RenderAccelState.skyCacheHits++;
            return true;
        }

        cachedSkyTex = null;
        cachedSkyRenderer = skyRenderer;
        cachedSkyW = w;
        cachedSkyH = h;
        cachedShouldRenderSky = true;
        cachedSkybox = s.skybox;
        cachedMoonPhase = s.moonPhase;
        cachedHasOccluder = s.hasSkyOccluder;
        cachedBossFog = fog.shouldCreateBossFog;
        cachedHasSunrise = hasSr;
        cachedHasSkyColor = hasSc;
        System.arraycopy(f, 0, cachedSkyFloats, 0, f.length);
        System.arraycopy(projBits, 0, cachedSkyProj, 0, 16);
        storeMatrix(cachedSkyMv, mv);
        pendingSkyTex = skyTex;
        RenderAccelState.skyCacheMisses++;
        return false;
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
    }
}
