package com.marrow.mc264;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.attribute.AmbientParticle;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.SingleThreadedRandomSource;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * Visible-only, pipeline-sorted animated sprite uploads and cached {@code ClientLevel.animateTick}
 * for Minecraft 26.4.1 (hook bit 44/41).
 *
 * <p>Disabled by default on bare Marrow. Enabled via {@link #enabled} or {@code -Dmarrow.accel.force=true}.
 * Ablate with {@code -Dmarrow.accel.disable=anim_sprites,fast_animate_tick}.
 *
 * <p>Block-atlas visibility filtering fails open (all animated sprites upload, still sorted by
 * {@code BLIT} vs {@code INTERPOLATE} with zero stream allocation) until
 * {@link #updateVisibleTerrainSprites(Object[], long)} has been called at least once after atlas upload.
 * Non-block atlases always upload all dirty sprites.
 */
public final class AnimatedSpriteAccel {
    /** Canonical hook bit associated with render-state/tick acceleration. */
    public static final int HOOK_BIT = 44;

    private static final boolean FORCE = Boolean.getBoolean("marrow.accel.force");
    private static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Master enable switch; defaults to {@code false} on bare Marrow. */
    public static volatile boolean enabled = FORCE;

    private static volatile boolean disableAnimSprites;
    private static volatile boolean disableFastAnimateTick;

    private static final GpuTextureView[] EMPTY_VIEWS = new GpuTextureView[0];
    private static final Supplier<String> PASS_LABEL = () -> "Animate sprites";
    private static final LevelChunkSection[] EMPTY_SECTIONS = new LevelChunkSection[0];
    private static final int ANIM_GRID = 5;

    private static final VarHandle VH_STATE_FRAME;
    private static final VarHandle VH_STATE_SUBFRAME;
    private static final VarHandle VH_STATE_ANIM_INFO;
    private static final VarHandle VH_STATE_FRAME_TEX;
    private static final VarHandle VH_INFO_FRAMES;
    private static final VarHandle VH_INFO_INTERPOLATE;
    private static final VarHandle VH_INFO_OWNER;
    private static final VarHandle VH_FRAME_INDEX;
    private static final VarHandle VH_FRAME_TIME;
    private static final VarHandle VH_ATLAS_MIP_VIEWS;
    private static final VarHandle VH_ATLAS_MAX_MIP;
    private static final MethodHandle MH_TRY_SPAWN_DRIP;
    private static final VarHandle VH_LEGACY_SEED;
    private static final VarHandle VH_ST_SEED;
    private static final VarHandle VH_ENV_SAMPLERS;
    private static final VarHandle VH_VS_BASE;
    private static final VarHandle VH_VS_LAYERS;
    private static final VarHandle VH_VS_POSITIONAL;
    private static final VarHandle VH_BL_RESOLVER;
    private static final Class<?> CLS_BIOME_LAYER;
    private static final boolean ENV_HANDLES_OK;
    private static final boolean SPRITE_HANDLES_OK;

    // Visibility tracking state (block atlas only).
    private static final Object VIS_LOCK = new Object();
    private static volatile Thread renderThread;
    private static volatile boolean hasTerrainVisibility;
    private static volatile long lastTerrainEpoch = Long.MIN_VALUE;
    private static volatile boolean pendingFlushNeeded;
    private static volatile TextureAtlas blockAtlasRef;

    private static final ReferenceOpenHashSet<SpriteContents> visibleTerrainSprites = new ReferenceOpenHashSet<>(64);
    private static final ReferenceOpenHashSet<SpriteContents> offThreadExtraVisible = new ReferenceOpenHashSet<>(16);
    private static ReferenceOpenHashSet<SpriteContents> currExtraVisible = new ReferenceOpenHashSet<>(32);
    private static ReferenceOpenHashSet<SpriteContents> prevExtraVisible = new ReferenceOpenHashSet<>(32);
    private static final ReferenceOpenHashSet<SpriteContents.AnimationState> pendingUpload =
        new ReferenceOpenHashSet<>(64);
    private static final ReferenceOpenHashSet<SpriteContents> pendingContents = new ReferenceOpenHashSet<>(64);

    // Reused per-upload sorted draw buckets (render thread only).
    private static final ArrayList<SpriteContents.AnimationState> blitList = new ArrayList<>(64);
    private static final ArrayList<SpriteContents.AnimationState> interpList = new ArrayList<>(64);
    private static final ArrayList<SpriteContents.AnimationState> flushScratch = new ArrayList<>(16);

    // Reused 5x5 chunk section cache for ClientLevel.animateTick (render/client thread only).
    private static final LevelChunkSection[][] animSections = new LevelChunkSection[ANIM_GRID * ANIM_GRID][];
    private static boolean animateTickActive;
    private static ClientLevel animLevel;
    private static ClientChunkCache animChunkSource;
    private static final SingleThreadedRandomSource ANIM_FAST_RANDOM = new SingleThreadedRandomSource(0L);
    private static RandomSource animLevelRandom;
    private static AtomicLong animLegacySeed;
    private static List<AmbientParticle> animAmbientConst;
    private static List<AmbientParticle> animAmbientBase;
    private static BiomeResolver animAmbientBiomeResolver;
    private static Biome animLastBiome;
    private static List<AmbientParticle> animLastBiomeParticles;
    private static int animBaseCx;
    private static int animBaseCz;
    private static int animMinSectionY;

    // Telemetry counters.
    private static long uploadCalls;
    private static long emptyUploadsSkipped;
    private static long mipPassesExecuted;
    private static long mipPassesSkipped;
    private static long spritesBlitted;
    private static long spritesInterpolated;
    private static long spritesSkipped;
    private static long pendingFlushed;
    private static long sortedMixedBatches;
    private static long terrainVisUpdates;
    private static long animateTicks;
    private static long animateTickSamples;
    private static long animateTickAirSkips;
    private static long animateTickChunkFetches;
    private static long handleErrors;

    static {
        reloadFlags();
        VarHandle stFrame = null;
        VarHandle stSub = null;
        VarHandle stInfo = null;
        VarHandle stTex = null;
        VarHandle inFrames = null;
        VarHandle inInterp = null;
        VarHandle inOwner = null;
        VarHandle frIdx = null;
        VarHandle frTime = null;
        VarHandle atMips = null;
        VarHandle atMaxMip = null;
        boolean ok = false;
        MethodHandles.Lookup self = MethodHandles.lookup();
        try {
            Class<?> animTexCls = Class.forName(
                "net.minecraft.client.renderer.texture.SpriteContents$AnimatedTexture"
            );
            Class<?> frameInfoCls = Class.forName(
                "net.minecraft.client.renderer.texture.SpriteContents$FrameInfo"
            );
            MethodHandles.Lookup sl = MethodHandles.privateLookupIn(SpriteContents.AnimationState.class, self);
            stFrame = sl.findVarHandle(SpriteContents.AnimationState.class, "frame", int.class);
            stSub = sl.findVarHandle(SpriteContents.AnimationState.class, "subFrame", int.class);
            stInfo = sl.findVarHandle(SpriteContents.AnimationState.class, "animationInfo", animTexCls);
            stTex = sl.findVarHandle(SpriteContents.AnimationState.class, "frameTexturesByIndex", Int2ObjectMap.class);

            MethodHandles.Lookup il = MethodHandles.privateLookupIn(animTexCls, self);
            inFrames = il.findVarHandle(animTexCls, "frames", List.class);
            inInterp = il.findVarHandle(animTexCls, "interpolateFrames", boolean.class);
            inOwner = il.findVarHandle(animTexCls, "this$0", SpriteContents.class);

            MethodHandles.Lookup fl = MethodHandles.privateLookupIn(frameInfoCls, self);
            frIdx = fl.findVarHandle(frameInfoCls, "index", int.class);
            frTime = fl.findVarHandle(frameInfoCls, "time", int.class);

            MethodHandles.Lookup al = MethodHandles.privateLookupIn(TextureAtlas.class, self);
            atMips = al.findVarHandle(TextureAtlas.class, "mipViews", GpuTextureView[].class);
            atMaxMip = al.findVarHandle(TextureAtlas.class, "maxMipLevel", int.class);
            ok = true;
        } catch (ReflectiveOperationException ignored) {
            ok = false;
        }
        VH_STATE_FRAME = stFrame;
        VH_STATE_SUBFRAME = stSub;
        VH_STATE_ANIM_INFO = stInfo;
        VH_STATE_FRAME_TEX = stTex;
        VH_INFO_FRAMES = inFrames;
        VH_INFO_INTERPOLATE = inInterp;
        VH_INFO_OWNER = inOwner;
        VH_FRAME_INDEX = frIdx;
        VH_FRAME_TIME = frTime;
        VH_ATLAS_MIP_VIEWS = atMips;
        VH_ATLAS_MAX_MIP = atMaxMip;
        SPRITE_HANDLES_OK = ok;

        MethodHandle drip = null;
        try {
            MethodHandles.Lookup cl = MethodHandles.privateLookupIn(ClientLevel.class, self);
            drip = cl.findVirtual(
                ClientLevel.class,
                "trySpawnDripParticles",
                MethodType.methodType(
                    void.class, BlockPos.class, BlockState.class, ParticleOptions.class, boolean.class
                )
            );
        } catch (ReflectiveOperationException ignored) {
            drip = null;
        }
        MH_TRY_SPAWN_DRIP = drip;

        VarHandle legSeed = null;
        VarHandle stSeed = null;
        try {
            legSeed = MethodHandles.privateLookupIn(LegacyRandomSource.class, self)
                .findVarHandle(LegacyRandomSource.class, "seed", AtomicLong.class);
            stSeed = MethodHandles.privateLookupIn(SingleThreadedRandomSource.class, self)
                .findVarHandle(SingleThreadedRandomSource.class, "seed", long.class);
        } catch (ReflectiveOperationException ignored) {
            legSeed = null;
            stSeed = null;
        }
        VH_LEGACY_SEED = legSeed;
        VH_ST_SEED = stSeed;

        VarHandle envSamplers = null, vsBase = null, vsLayers = null, vsPos = null, blRes = null;
        Class<?> blCls = null;
        boolean envOk = false;
        try {
            Class<?> vsCls = Class.forName("net.minecraft.world.attribute.EnvironmentAttributeSystem$ValueSampler");
            blCls = Class.forName("net.minecraft.world.attribute.EnvironmentAttributeSystem$BiomeLayer");
            envSamplers = MethodHandles.privateLookupIn(EnvironmentAttributeSystem.class, self)
                .findVarHandle(EnvironmentAttributeSystem.class, "attributeSamplers", Map.class);
            MethodHandles.Lookup vsl = MethodHandles.privateLookupIn(vsCls, self);
            vsBase = vsl.findVarHandle(vsCls, "baseValue", Object.class);
            vsLayers = vsl.findVarHandle(vsCls, "layers", List.class);
            vsPos = vsl.findVarHandle(vsCls, "isAffectedByPosition", boolean.class);
            blRes = MethodHandles.privateLookupIn(blCls, self)
                .findVarHandle(blCls, "biomeResolver", BiomeResolver.class);
            envOk = true;
        } catch (ReflectiveOperationException ignored) {
            envOk = false;
        }
        VH_ENV_SAMPLERS = envSamplers;
        VH_VS_BASE = vsBase;
        VH_VS_LAYERS = vsLayers;
        VH_VS_POSITIONAL = vsPos;
        VH_BL_RESOLVER = blRes;
        CLS_BIOME_LAYER = blCls;
        ENV_HANDLES_OK = envOk;

        if (STATS) {
            Runtime.getRuntime().addShutdownHook(new Thread(
                () -> EntityCullBridge.printStatsLine(statsSummary()),
                "marrow-anim-sprite-stats"
            ));
        }
    }

    private AnimatedSpriteAccel() {}

    /** Reloads {@code -Dmarrow.accel.disable} ablation tokens. */
    public static void reloadFlags() {
        String raw = System.getProperty("marrow.accel.disable", "");
        disableAnimSprites = EntityCullBridge.hasToken(raw, "anim_sprites");
        disableFastAnimateTick = EntityCullBridge.hasToken(raw, "fast_animate_tick");
    }

    private static boolean isActive() {
        return enabled || FORCE;
    }

    /** Returns {@code true} when sorted / visible-only sprite animation uploads are active. */
    public static boolean isAnimSpritesActive() {
        return isActive() && !disableAnimSprites && SPRITE_HANDLES_OK;
    }

    /** Returns {@code true} when the cached {@code ClientLevel.animateTick} path is active. */
    public static boolean isFastAnimateTickActive() {
        return isActive() && !disableFastAnimateTick && MH_TRY_SPAWN_DRIP != null;
    }

    /**
     * Replaces the set of animated block-atlas sprites currently referenced by visible terrain
     * sections. Elements may be {@link SpriteContents} or {@link TextureAtlasSprite}. Passing
     * {@code null} resets tracking to fail-open (all animated sprites upload).
     */
    public static void updateVisibleTerrainSprites(Object[] sprites, long epoch) {
        if (sprites == null) {
            synchronized (VIS_LOCK) {
                visibleTerrainSprites.clear();
                hasTerrainVisibility = false;
                lastTerrainEpoch = Long.MIN_VALUE;
            }
            pendingFlushNeeded = true;
            if (Thread.currentThread() == renderThread) {
                flushPendingIfNeeded();
            }
            return;
        }
        if (hasTerrainVisibility && epoch == lastTerrainEpoch) {
            return;
        }
        synchronized (VIS_LOCK) {
            visibleTerrainSprites.clear();
            for (int i = 0; i < sprites.length; i++) {
                Object obj = sprites[i];
                if (obj instanceof SpriteContents sc) {
                    visibleTerrainSprites.add(sc);
                } else if (obj instanceof TextureAtlasSprite tas) {
                    SpriteContents sc = tas.contents();
                    if (sc != null) {
                        visibleTerrainSprites.add(sc);
                    }
                }
            }
            lastTerrainEpoch = epoch;
            hasTerrainVisibility = true;
            terrainVisUpdates++;
        }
        if (!pendingUpload.isEmpty()) {
            pendingFlushNeeded = true;
            if (Thread.currentThread() == renderThread) {
                flushPendingIfNeeded();
            }
        }
    }

    /** Marks a single {@link SpriteContents} as visible this tick (items, BEs, particles, overlays). */
    public static void markSpriteVisible(SpriteContents sc) {
        if (sc == null || !hasTerrainVisibility || !isAnimSpritesActive()) {
            return;
        }
        if (!sc.isAnimated()) {
            return;
        }
        if (Thread.currentThread() == renderThread) {
            currExtraVisible.add(sc);
            if (!pendingContents.isEmpty() && pendingContents.contains(sc)) {
                pendingFlushNeeded = true;
            }
        } else {
            synchronized (VIS_LOCK) {
                offThreadExtraVisible.add(sc);
            }
            pendingFlushNeeded = true;
        }
    }

    /** Marks a {@link TextureAtlasSprite}'s contents as visible this tick. */
    public static void markAtlasSpriteVisible(TextureAtlasSprite sprite) {
        if (!hasTerrainVisibility || sprite == null || !isAnimSpritesActive()) {
            return;
        }
        markSpriteVisible(sprite.contents());
    }

    /** Marks two {@link TextureAtlasSprite}s (used by {@code FlameFeatureRenderer.prepare}). */
    public static void markFlameSpritesVisible(TextureAtlasSprite s0, TextureAtlasSprite s1) {
        if (!hasTerrainVisibility || !isAnimSpritesActive()) {
            return;
        }
        if (s0 != null) {
            markSpriteVisible(s0.contents());
        }
        if (s1 != null) {
            markSpriteVisible(s1.contents());
        }
    }

    /** Marks a {@link BakedQuad}'s sprite as visible when drawn outside terrain chunks. */
    public static void markQuadVisible(BakedQuad quad) {
        if (!hasTerrainVisibility || quad == null || !isAnimSpritesActive()) {
            return;
        }
        TextureAtlasSprite sprite = quad.materialInfo().sprite();
        if (sprite != null) {
            markSpriteVisible(sprite.contents());
        }
    }

    /** Redirect target for {@code Hud.extractPortalOverlay}'s {@code blitSprite} call. */
    public static void blitPortalSprite(
        GuiGraphicsExtractor gfx,
        GuiPipeline pipeline,
        TextureAtlasSprite sprite,
        int x,
        int y,
        int width,
        int height,
        int color
    ) {
        if (hasTerrainVisibility && sprite != null && isAnimSpritesActive()) {
            markSpriteVisible(sprite.contents());
        }
        gfx.blitSprite(pipeline, sprite, x, y, width, height, color);
    }

    @SuppressWarnings("deprecation")
    private static boolean isBlockAtlas(TextureAtlas atlas) {
        return TextureAtlas.LOCATION_BLOCKS.equals(atlas.location());
    }

    /** Hooked at {@code TextureAtlas.clearTextureData} head; resets block-atlas visibility on reload. */
    public static void onAtlasClear(TextureAtlas atlas) {
        if (atlas == null || !isBlockAtlas(atlas)) {
            return;
        }
        synchronized (VIS_LOCK) {
            visibleTerrainSprites.clear();
            offThreadExtraVisible.clear();
            hasTerrainVisibility = false;
            lastTerrainEpoch = Long.MIN_VALUE;
        }
        currExtraVisible.clear();
        prevExtraVisible.clear();
        pendingUpload.clear();
        pendingContents.clear();
        pendingFlushNeeded = false;
        blockAtlasRef = null;
    }

    /**
     * Immediately uploads any deferred block-atlas sprites that just became visible.
     * Must be called on the render thread outside an active {@link RenderPass}.
     */
    public static void flushPendingIfNeeded() {
        if (!pendingFlushNeeded || !isAnimSpritesActive()) {
            return;
        }
        if (Thread.currentThread() != renderThread) {
            return;
        }
        pendingFlushNeeded = false;
        TextureAtlas atlas = blockAtlasRef;
        if (atlas == null || pendingUpload.isEmpty()) {
            return;
        }
        drainOffThreadExtra();
        boolean filter = hasTerrainVisibility;
        blitList.clear();
        interpList.clear();
        flushScratch.clear();
        try {
            for (SpriteContents.AnimationState st : pendingUpload) {
                Object info = VH_STATE_ANIM_INFO.get(st);
                SpriteContents sc = (SpriteContents) VH_INFO_OWNER.get(info);
                if (!filter || isSpriteCurrentlyVisible(sc)) {
                    flushScratch.add(st);
                    pendingContents.remove(sc);
                    if ((boolean) VH_INFO_INTERPOLATE.get(info)) {
                        interpList.add(st);
                    } else {
                        blitList.add(st);
                    }
                }
            }
            for (int i = 0; i < flushScratch.size(); i++) {
                pendingUpload.remove(flushScratch.get(i));
            }
            flushScratch.clear();
            if (!blitList.isEmpty() || !interpList.isEmpty()) {
                GpuTextureView[] mipViews = (GpuTextureView[]) VH_ATLAS_MIP_VIEWS.get(atlas);
                int maxMip = (int) VH_ATLAS_MAX_MIP.get(atlas);
                if (mipViews != null && maxMip >= 0 && maxMip < mipViews.length) {
                    pendingFlushed += blitList.size() + interpList.size();
                    drawSortedBuckets(mipViews, maxMip);
                }
            }
        } catch (RuntimeException ex) {
            handleErrors++;
        } finally {
            blitList.clear();
            interpList.clear();
            flushScratch.clear();
        }
    }

    /**
     * Hooked at {@code TextureAtlas.uploadAnimationFrames} head (veto).
     * Note: {@code TextureAtlas.cycleAnimationFrames} still ticks every sprite beforehand so
     * animation phase stays 100% synchronized with vanilla.
     */
    public static boolean uploadAnimationFrames(
        TextureAtlas atlas,
        List<SpriteContents.AnimationState> states,
        GpuTextureView[] mipViews,
        int maxMipLevel
    ) {
        if (!isAnimSpritesActive() || atlas == null || states == null || mipViews == null) {
            return false;
        }
        if (maxMipLevel < 0 || maxMipLevel >= mipViews.length) {
            return false;
        }
        renderThread = Thread.currentThread();
        uploadCalls++;
        int n = states.size();
        if (n == 0) {
            emptyUploadsSkipped++;
            return true;
        }

        boolean isBlockAtlas = isBlockAtlas(atlas);
        if (isBlockAtlas) {
            blockAtlasRef = atlas;
            drainOffThreadExtra();
        }
        boolean filterVisible = isBlockAtlas && hasTerrainVisibility;
        boolean hasPending = isBlockAtlas && !pendingUpload.isEmpty();

        blitList.clear();
        interpList.clear();
        try {
            for (int i = 0; i < n; i++) {
                SpriteContents.AnimationState st = states.get(i);
                boolean needs = st.needsToDraw();
                boolean wasPending = hasPending && pendingUpload.contains(st);
                if (!needs && !wasPending) {
                    continue;
                }
                Object info = VH_STATE_ANIM_INFO.get(st);
                boolean interp = (boolean) VH_INFO_INTERPOLATE.get(info);
                if (filterVisible) {
                    SpriteContents sc = (SpriteContents) VH_INFO_OWNER.get(info);
                    if (!isSpriteCurrentlyVisible(sc)) {
                        if (needs && pendingUpload.add(st)) {
                            pendingContents.add(sc);
                            hasPending = true;
                        }
                        spritesSkipped++;
                        continue;
                    }
                    if (wasPending) {
                        pendingUpload.remove(st);
                        pendingContents.remove(sc);
                        pendingFlushed++;
                    }
                } else if (wasPending) {
                    SpriteContents sc = (SpriteContents) VH_INFO_OWNER.get(info);
                    pendingUpload.remove(st);
                    pendingContents.remove(sc);
                    pendingFlushed++;
                }
                if (interp) {
                    interpList.add(st);
                } else {
                    blitList.add(st);
                }
            }

            if (isBlockAtlas) {
                ReferenceOpenHashSet<SpriteContents> tmp = prevExtraVisible;
                prevExtraVisible = currExtraVisible;
                currExtraVisible = tmp;
                currExtraVisible.clear();
                pendingFlushNeeded = false;
            }

            if (blitList.isEmpty() && interpList.isEmpty()) {
                emptyUploadsSkipped++;
                mipPassesSkipped += (maxMipLevel + 1);
                return true;
            }

            drawSortedBuckets(mipViews, maxMipLevel);
            return true;
        } catch (RuntimeException ex) {
            handleErrors++;
            return false;
        } finally {
            blitList.clear();
            interpList.clear();
        }
    }

    @SuppressWarnings("unchecked")
    private static void drawSortedBuckets(GpuTextureView[] mipViews, int maxMipLevel) {
        int blitCount = blitList.size();
        int interpCount = interpList.size();
        if (blitCount > 0 && interpCount > 0) {
            sortedMixedBatches++;
        }
        GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true);
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();

        for (int mip = 0; mip <= maxMipLevel; mip++) {
            try (RenderPass pass = encoder.createRenderPass(
                PASS_LABEL, RenderPassLayouts.COLOR_ONLY, mipViews[mip], EMPTY_VIEWS
            )) {
                RenderSystem.bindDefaultUniforms(pass);
                if (blitCount > 0) {
                    CompiledRenderPipeline blitPipe = RenderSystem.getCompiledPipeline(
                        RenderPipelines.ANIMATE_SPRITE_BLIT, pass.activeSubpass()
                    );
                    pass.setPipeline(blitPipe);
                    for (int i = 0; i < blitCount; i++) {
                        SpriteContents.AnimationState st = blitList.get(i);
                        Object info = VH_STATE_ANIM_INFO.get(st);
                        List<?> frames = (List<?>) VH_INFO_FRAMES.get(info);
                        int frame = (int) VH_STATE_FRAME.get(st);
                        int subFrame = (int) VH_STATE_SUBFRAME.get(st);
                        Object fi = frames.get(frame);
                        int curIdx = (int) VH_FRAME_INDEX.get(fi);
                        int time = (int) VH_FRAME_TIME.get(fi);
                        int progress = (int) (((float) subFrame / (float) time) * 1000.0f);
                        Int2ObjectMap<GpuTextureView> texMap =
                            (Int2ObjectMap<GpuTextureView>) VH_STATE_FRAME_TEX.get(st);
                        pass.setUniform("Sprite", texMap.get(curIdx), sampler);
                        pass.setUniform("SpriteAnimationInfo", st.getDrawUbo(mip));
                        pass.draw(6, 1, progress << 3, 0);
                    }
                }
                if (interpCount > 0) {
                    CompiledRenderPipeline interpPipe = RenderSystem.getCompiledPipeline(
                        RenderPipelines.ANIMATE_SPRITE_INTERPOLATE, pass.activeSubpass()
                    );
                    pass.setPipeline(interpPipe);
                    for (int i = 0; i < interpCount; i++) {
                        SpriteContents.AnimationState st = interpList.get(i);
                        Object info = VH_STATE_ANIM_INFO.get(st);
                        List<?> frames = (List<?>) VH_INFO_FRAMES.get(info);
                        int frame = (int) VH_STATE_FRAME.get(st);
                        int subFrame = (int) VH_STATE_SUBFRAME.get(st);
                        Object fi = frames.get(frame);
                        int curIdx = (int) VH_FRAME_INDEX.get(fi);
                        int time = (int) VH_FRAME_TIME.get(fi);
                        int progress = (int) (((float) subFrame / (float) time) * 1000.0f);
                        Object nextFi = frames.get((frame + 1) % frames.size());
                        int nextIdx = (int) VH_FRAME_INDEX.get(nextFi);
                        Int2ObjectMap<GpuTextureView> texMap =
                            (Int2ObjectMap<GpuTextureView>) VH_STATE_FRAME_TEX.get(st);
                        pass.setUniform("CurrentSprite", texMap.get(curIdx), sampler);
                        pass.setUniform("NextSprite", texMap.get(nextIdx), sampler);
                        pass.setUniform("SpriteAnimationInfo", st.getDrawUbo(mip));
                        pass.draw(6, 1, progress << 3, 0);
                    }
                }
            }
            mipPassesExecuted++;
        }
        spritesBlitted += blitCount;
        spritesInterpolated += interpCount;
    }

    private static void drainOffThreadExtra() {
        synchronized (VIS_LOCK) {
            if (!offThreadExtraVisible.isEmpty()) {
                currExtraVisible.addAll(offThreadExtraVisible);
                offThreadExtraVisible.clear();
            }
        }
    }

    private static boolean isSpriteCurrentlyVisible(SpriteContents sc) {
        if (sc == null) {
            return true;
        }
        if (currExtraVisible.contains(sc) || prevExtraVisible.contains(sc)) {
            return true;
        }
        synchronized (VIS_LOCK) {
            return visibleTerrainSprites.contains(sc);
        }
    }

    /** Hooked at {@code ClientLevel.animateTick} head; opens the 5x5 chunk-section lookup cache. */
    public static void beginAnimateTick(ClientLevel level, int x, int y, int z) {
        if (!isFastAnimateTickActive() || level == null || animateTickActive) {
            return;
        }
        animLevel = level;
        animChunkSource = level.getChunkSource();
        RandomSource rawRandom = level.getRandom();
        if (rawRandom != null && rawRandom.getClass() == LegacyRandomSource.class
            && VH_LEGACY_SEED != null && VH_ST_SEED != null) {
            // Mirror LegacyRandomSource's exact 48-bit LCG state into a single-threaded
            // instance to eliminate ~8,000 AtomicLong CAS operations per 20 Hz tick.
            AtomicLong seedRef = (AtomicLong) VH_LEGACY_SEED.get(rawRandom);
            VH_ST_SEED.set(ANIM_FAST_RANDOM, seedRef.get());
            animLegacySeed = seedRef;
            animLevelRandom = ANIM_FAST_RANDOM;
        } else {
            animLegacySeed = null;
            animLevelRandom = rawRandom;
        }
        prepareAmbientParticleLookup(level);
        animBaseCx = (x - 32) >> 4;
        animBaseCz = (z - 32) >> 4;
        animMinSectionY = level.getMinSectionY();
        animateTickActive = true;
        animateTicks++;
    }

    @SuppressWarnings("unchecked")
    private static void prepareAmbientParticleLookup(ClientLevel level) {
        animAmbientConst = null;
        animAmbientBase = null;
        animAmbientBiomeResolver = null;
        animLastBiome = null;
        animLastBiomeParticles = null;
        if (!ENV_HANDLES_OK) {
            return;
        }
        if (!(level.environmentAttributes() instanceof EnvironmentAttributeSystem env)) {
            return;
        }
        Map<?, ?> samplers = (Map<?, ?>) VH_ENV_SAMPLERS.get(env);
        Object sampler = samplers != null ? samplers.get(EnvironmentAttributes.AMBIENT_PARTICLES) : null;
        if (sampler == null) {
            animAmbientConst = EnvironmentAttributes.AMBIENT_PARTICLES.defaultValue();
            return;
        }
        boolean positional = (boolean) VH_VS_POSITIONAL.get(sampler);
        List<?> layers = (List<?>) VH_VS_LAYERS.get(sampler);
        if (!positional || layers == null || layers.isEmpty()) {
            animAmbientConst = env.getValue(EnvironmentAttributes.AMBIENT_PARTICLES, Vec3.ZERO, null);
            return;
        }
        if (layers.size() == 1) {
            Object layer = layers.get(0);
            if (CLS_BIOME_LAYER.isInstance(layer)) {
                animAmbientBase = (List<AmbientParticle>) VH_VS_BASE.get(sampler);
                animAmbientBiomeResolver = (BiomeResolver) VH_BL_RESOLVER.get(layer);
            }
        }
    }

    /** Hooked at {@code ClientLevel.animateTick} tail; clears cached chunk-section references. */
    public static void endAnimateTick() {
        if (!animateTickActive) {
            return;
        }
        if (animLegacySeed != null) {
            animLegacySeed.set((long) VH_ST_SEED.get(ANIM_FAST_RANDOM));
            animLegacySeed = null;
        }
        Arrays.fill(animSections, null);
        animLevel = null;
        animChunkSource = null;
        animLevelRandom = null;
        animAmbientConst = null;
        animAmbientBase = null;
        animAmbientBiomeResolver = null;
        animLastBiome = null;
        animLastBiomeParticles = null;
        animateTickActive = false;
    }

    /**
     * Hooked at {@code ClientLevel.doAnimateTick} head (veto).
     * Preserves the exact {@link RandomSource} call sequence and ambient-particle spawns while
     * replacing repeated {@code getBlockState} + {@code getFluidState} chunk lookups with a cached
     * 5x5 {@link LevelChunkSection} table.
     */
    public static boolean doAnimateTick(
        ClientLevel level,
        int x,
        int y,
        int z,
        int radius,
        RandomSource random,
        Block markerTarget,
        BlockPos.MutableBlockPos pos
    ) {
        if (!animateTickActive || level != animLevel) {
            return false;
        }
        animateTickSamples++;
        RandomSource lr = animLevelRandom;
        int bx = x + lr.nextInt(radius) - lr.nextInt(radius);
        int by = y + lr.nextInt(radius) - lr.nextInt(radius);
        int bz = z + lr.nextInt(radius) - lr.nextInt(radius);
        pos.set(bx, by, bz);

        LevelChunkSection[] sections = getCachedSections(bx >> 4, bz >> 4);
        int sIdx = (by >> 4) - animMinSectionY;
        LevelChunkSection sec = (sIdx >= 0 && sIdx < sections.length) ? sections[sIdx] : null;

        if (sec == null || sec.hasOnlyAir()) {
            animateTickAirSkips++;
            if (markerTarget == Blocks.AIR) {
                level.addParticle(
                    new BlockParticleOption(ParticleTypes.BLOCK_MARKER, Blocks.AIR.defaultBlockState()),
                    bx + 0.5, by + 0.5, bz + 0.5, 0.0, 0.0, 0.0
                );
            }
            spawnAmbientParticles(level, lr, pos);
            return true;
        }

        BlockState state = sec.getBlockState(bx & 15, by & 15, bz & 15);
        if (state.isAir()) {
            animateTickAirSkips++;
            if (markerTarget == state.getBlock()) {
                level.addParticle(
                    new BlockParticleOption(ParticleTypes.BLOCK_MARKER, state),
                    bx + 0.5, by + 0.5, bz + 0.5, 0.0, 0.0, 0.0
                );
            }
            spawnAmbientParticles(level, lr, pos);
            return true;
        }

        Block block = state.getBlock();
        block.animateTick(state, level, pos, random);

        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            fluid.animateTick(level, pos, random);
            ParticleOptions drip = fluid.getDripParticle();
            if (drip != null && lr.nextInt(10) == 0) {
                boolean sturdy = state.isFaceSturdy(level, pos, Direction.DOWN);
                BlockPos below = pos.below();
                BlockState belowState = lookupCachedState(sections, bx, by - 1, bz);
                try {
                    MH_TRY_SPAWN_DRIP.invokeExact(level, below, belowState, drip, sturdy);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError vme) {
                        throw vme;
                    }
                    handleErrors++;
                }
            }
        }

        if (markerTarget == block) {
            level.addParticle(
                new BlockParticleOption(ParticleTypes.BLOCK_MARKER, state),
                bx + 0.5, by + 0.5, bz + 0.5, 0.0, 0.0, 0.0
            );
        }

        if (!state.isCollisionShapeFullBlock(level, pos)) {
            spawnAmbientParticles(level, lr, pos);
        }
        return true;
    }

    private static LevelChunkSection[] getCachedSections(int cx, int cz) {
        int dx = cx - animBaseCx;
        int dz = cz - animBaseCz;
        if (dx >= 0 && dx < ANIM_GRID && dz >= 0 && dz < ANIM_GRID) {
            int slot = dz * ANIM_GRID + dx;
            LevelChunkSection[] cached = animSections[slot];
            if (cached != null) {
                return cached;
            }
            animateTickChunkFetches++;
            LevelChunk chunk = animChunkSource.getChunk(cx, cz, ChunkStatus.FULL, false);
            cached = (chunk == null || chunk.isEmpty()) ? EMPTY_SECTIONS : chunk.getSections();
            animSections[slot] = cached;
            return cached;
        }
        animateTickChunkFetches++;
        LevelChunk chunk = animChunkSource.getChunk(cx, cz, ChunkStatus.FULL, false);
        return (chunk == null || chunk.isEmpty()) ? EMPTY_SECTIONS : chunk.getSections();
    }

    private static BlockState lookupCachedState(LevelChunkSection[] sections, int bx, int by, int bz) {
        int sIdx = (by >> 4) - animMinSectionY;
        if (sIdx >= 0 && sIdx < sections.length) {
            LevelChunkSection sec = sections[sIdx];
            if (sec != null && !sec.hasOnlyAir()) {
                return sec.getBlockState(bx & 15, by & 15, bz & 15);
            }
        }
        return Blocks.AIR.defaultBlockState();
    }

    private static void spawnAmbientParticles(ClientLevel level, RandomSource lr, BlockPos.MutableBlockPos pos) {
        List<AmbientParticle> list = resolveAmbientParticles(level, pos);
        if (list == null) {
            return;
        }
        int n = list.size();
        if (n == 0) {
            return;
        }
        double px = pos.getX();
        double py = pos.getY();
        double pz = pos.getZ();
        for (int i = 0; i < n; i++) {
            AmbientParticle ap = list.get(i);
            if (ap.canSpawn(lr)) {
                level.addParticle(
                    ap.particle(),
                    px + lr.nextDouble(),
                    py + lr.nextDouble(),
                    pz + lr.nextDouble(),
                    0.0, 0.0, 0.0
                );
            }
        }
    }

    private static List<AmbientParticle> resolveAmbientParticles(ClientLevel level, BlockPos.MutableBlockPos pos) {
        List<AmbientParticle> c = animAmbientConst;
        if (c != null) {
            return c;
        }
        BiomeResolver resolver = animAmbientBiomeResolver;
        if (resolver != null) {
            // Avoids Vec3.atCenterOf(pos) and ValueSampler's immutable-list iterator allocation;
            // Mth.floor(pos + 0.5) equals pos for every integer coordinate.
            Holder<Biome> holder = resolver.getBiome(pos.getX(), pos.getY(), pos.getZ());
            if (holder != null) {
                Biome biome = holder.value();
                if (biome == animLastBiome) {
                    return animLastBiomeParticles;
                }
                List<AmbientParticle> out = biome.getAttributes()
                    .applyModifier(EnvironmentAttributes.AMBIENT_PARTICLES, animAmbientBase);
                animLastBiome = biome;
                animLastBiomeParticles = out;
                return out;
            }
        }
        return level.environmentAttributes().getValue(EnvironmentAttributes.AMBIENT_PARTICLES, pos);
    }

    /** Resets all telemetry counters. */
    public static void resetStats() {
        uploadCalls = 0L;
        emptyUploadsSkipped = 0L;
        mipPassesExecuted = 0L;
        mipPassesSkipped = 0L;
        spritesBlitted = 0L;
        spritesInterpolated = 0L;
        spritesSkipped = 0L;
        pendingFlushed = 0L;
        sortedMixedBatches = 0L;
        terrainVisUpdates = 0L;
        animateTicks = 0L;
        animateTickSamples = 0L;
        animateTickAirSkips = 0L;
        animateTickChunkFetches = 0L;
        handleErrors = 0L;
    }

    /** Returns a single-line summary of animated-sprite and {@code animateTick} counters. */
    public static String statsSummary() {
        return "[marrow-accel] anim_sprites"
            + " active=" + isAnimSpritesActive()
            + " fast_animate_tick=" + isFastAnimateTickActive()
            + " tracking=" + hasTerrainVisibility
            + " visUpdates=" + terrainVisUpdates
            + " uploads=" + uploadCalls
            + " emptySkipped=" + emptyUploadsSkipped
            + " mipPasses=" + mipPassesExecuted
            + " mipSkipped=" + mipPassesSkipped
            + " blitted=" + spritesBlitted
            + " interpolated=" + spritesInterpolated
            + " skipped=" + spritesSkipped
            + " pendingFlushed=" + pendingFlushed
            + " sortedMixed=" + sortedMixedBatches
            + " animTicks=" + animateTicks
            + " animSamples=" + animateTickSamples
            + " animAirSkips=" + animateTickAirSkips
            + " animChunkFetches=" + animateTickChunkFetches
            + " handleErrs=" + handleErrors;
    }
}