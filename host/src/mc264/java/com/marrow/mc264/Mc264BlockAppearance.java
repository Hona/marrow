package com.marrow.mc264;

import com.marrow.hostcore.BlockAppearanceCodec;
import com.marrow.hostcore.BlockAppearanceCodec.BiomeTintEntry;
import com.marrow.hostcore.BlockAppearanceCodec.FaceAccumulator;
import com.marrow.hostcore.BlockAppearanceCodec.SpriteThumb;
import com.marrow.hostcore.BlockAppearanceCodec.StateAppearance;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.blaze3d.platform.NativeImage;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.block.AzaleaBlock;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CoralFanBlock;
import net.minecraft.world.level.block.CoralPlantBlock;
import net.minecraft.world.level.block.CoralWallFanBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.GrowingPlantBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.MangroveRootsBlock;
import net.minecraft.world.level.block.MossyCarpetBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SporeBlossomBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WebBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3fc;

/**
 * Client-only {@code 26.4.1} baker for {@code MBA1} block-state appearance and {@code MBT1}
 * biome-tint retained regions (zero reflection).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never
 * load or verify client rendering classes. Captures transient {@code <= 16x16} frame-0 thumbnails
 * for {@link TextureAtlas#LOCATION_BLOCKS} sprites during {@code TextureAtlas.upload} (both static
 * {@code SpriteContents.uploadFirstFrame} and animated {@code SpriteContents.createAnimationState}),
 * bakes {@code MBA1} on {@code ModelManager.apply} / {@code Minecraft.onResourceLoadFinished} when
 * a loaded mod holds {@code CAP_WORLD_READ}, and frees the thumbnails right after baking.
 */
public final class Mc264BlockAppearance {
    private static final int MAX_CAPTURED_SPRITES = 32_768;
    private static final long BAKE_RNG_SEED = 42L;
    private static final Direction[] DIRECTIONS = Direction.values();

    private static final Object LOCK = new Object();
    private static final HashMap<Identifier, SpriteThumb> THUMBS = new HashMap<>();
    private static volatile boolean capturingBlockAtlas;
    private static boolean atlasUploadedForReload;
    private static boolean modelsDirty;
    private static boolean biomeTintsDirty;
    private static boolean mbaPublished;
    private static long epoch;
    private static WeakReference<Registry<Biome>> lastBiomeRegistry = new WeakReference<>(null);
    private static int lastBiomeRegistrySize = -1;

    private Mc264BlockAppearance() {}

    /** Resets all cached state and drops transient sprite thumbnails. */
    public static void reset() {
        synchronized (LOCK) {
            capturingBlockAtlas = false;
            atlasUploadedForReload = false;
            modelsDirty = false;
            biomeTintsDirty = false;
            mbaPublished = false;
            epoch = 0L;
            lastBiomeRegistry = new WeakReference<>(null);
            lastBiomeRegistrySize = -1;
            THUMBS.clear();
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isBlockAtlas(TextureAtlas atlas) {
        return atlas != null && TextureAtlas.LOCATION_BLOCKS.equals(atlas.location());
    }

    /** Head hook on {@code TextureAtlas.upload(SpriteLoader$Preparations)}. */
    public static void onTextureAtlasUploadHead(TextureAtlas atlas) {
        if (!isBlockAtlas(atlas)) {
            capturingBlockAtlas = false;
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        if (rt == null || rt.isDedicatedServer() || (rt.isInitialized() && !rt.isBlockAppearanceActive())) {
            synchronized (LOCK) {
                capturingBlockAtlas = false;
                THUMBS.clear();
            }
            return;
        }
        synchronized (LOCK) {
            THUMBS.clear();
            atlasUploadedForReload = false;
            capturingBlockAtlas = true;
        }
    }

    /** Called from the tail of {@code TextureAtlas.upload(SpriteLoader$Preparations)}. */
    public static void onTextureAtlasUploadTail(TextureAtlas atlas) {
        if (!isBlockAtlas(atlas)) {
            return;
        }
        synchronized (LOCK) {
            if (capturingBlockAtlas) {
                capturingBlockAtlas = false;
                atlasUploadedForReload = true;
            }
        }
    }

    /**
     * Head hook on {@code SpriteContents.uploadFirstFrame(GpuTexture, int)} reading the private
     * {@code originalImage} field directly via bytecode {@code Arg.field} (zero reflection).
     */
    public static void onSpriteUploadFirstFrame(SpriteContents contents, int mipLevel, NativeImage originalImage) {
        if (mipLevel != 0 || !capturingBlockAtlas) {
            return;
        }
        captureSprite(contents, originalImage);
    }

    /**
     * Head hook on {@code SpriteContents.createAnimationState(GpuBufferSlice, int)} so animated
     * block-atlas sprites (water, lava, sea lantern, magma, kelp, fire) are captured too;
     * {@code TextureAtlas.uploadInitialContents} skips animated sprites.
     */
    public static void onSpriteCreateAnimationState(SpriteContents contents, NativeImage originalImage) {
        if (!capturingBlockAtlas) {
            return;
        }
        captureSprite(contents, originalImage);
    }

    private static void captureSprite(SpriteContents contents, NativeImage image) {
        if (contents == null || image == null || image.isClosed()) {
            return;
        }
        if (image.format() != NativeImage.Format.RGBA) {
            return;
        }
        Identifier name = contents.name();
        if (name == null) {
            return;
        }
        int frameW = Math.min(contents.width(), image.getWidth());
        int frameH = Math.min(contents.height(), image.getHeight());
        if (frameW <= 0 || frameH <= 0) {
            return;
        }
        synchronized (LOCK) {
            if (!capturingBlockAtlas || THUMBS.size() >= MAX_CAPTURED_SPRITES || THUMBS.containsKey(name)) {
                return;
            }
        }
        // NativeImage.getPixel returns 0xAARRGGBB (ARGB.fromABGR).
        SpriteThumb thumb = BlockAppearanceCodec.captureThumbFromArgb(
            frameW, frameH, image::getPixel, contents.isAnimated()
        );
        if (thumb == null) {
            return;
        }
        synchronized (LOCK) {
            if (capturingBlockAtlas && THUMBS.size() < MAX_CAPTURED_SPRITES) {
                THUMBS.put(name, thumb);
            }
        }
    }

    /** Tail hook on {@code ModelManager.apply(ModelManager$ReloadState)}. */
    public static void onModelManagerApply(ModelManager modelManager) {
        TerrainStrandSubdivider.clearCache();
        Mc264MimicModels.onModelsReloaded(modelManager);
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Mc264BlockTintsClient.applyFromAdapter(ad);
        if (ad == null || modelManager == null) {
            return;
        }
        boolean ready;
        synchronized (LOCK) {
            capturingBlockAtlas = false;
            modelsDirty = true;
            biomeTintsDirty = true;
            ready = atlasUploadedForReload;
        }
        if (ready) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                flushPending(ad, mc, modelManager, true);
            }
        }
    }

    /** Tail hook on {@code Minecraft.onResourceLoadFinished(GameLoadCookie)}. */
    public static void onResourceLoadFinished(Minecraft mc) {
        TerrainStrandSubdivider.clearCache();
        Mc264HeldItemTint.clearQuadCache();
        Mc264ConnectedModels.onResourceLoadFinished(mc);
        Mc264ConnectedRadiusModel.onResourceLoadFinished(mc);
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || mc == null) {
            synchronized (LOCK) {
                capturingBlockAtlas = false;
                THUMBS.clear();
            }
            return;
        }
        synchronized (LOCK) {
            capturingBlockAtlas = false;
        }
        // Invalidate cached client ResourceManager listings/bytes before bumping appearance_epoch.
        ad.invalidateClientDataResources();
        flushPending(ad, mc, mc.getModelManager(), true);
        Mc264HostAssets.onResourceLoadFinished(ad, mc);
        Mc264Keybinds.markDirty();
    }

    /** Called when {@code Minecraft.updateLevelInEngines} changes the active {@link ClientLevel}. */
    public static void onClientLevelChanged(Mc264Adapter ad, ClientLevel newLevel) {
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            return;
        }
        if (newLevel == null) {
            synchronized (LOCK) {
                lastBiomeRegistry = new WeakReference<>(null);
                lastBiomeRegistrySize = -1;
                biomeTintsDirty = false;
            }
            rt.clearBiomeTintsRegion();
            return;
        }
        syncBiomeTintsIfNeeded(rt, newLevel);
    }

    /** Lightweight per-client-tick check for capability drops and biome-registry updates. */
    public static void onClientTick(Mc264Adapter ad, Minecraft mc) {
        if (ad == null || mc == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer() || !rt.isInitialized()) {
            return;
        }
        if (!rt.isBlockAppearanceActive()) {
            boolean had;
            synchronized (LOCK) {
                had = mbaPublished || !THUMBS.isEmpty() || lastBiomeRegistrySize >= 0;
                capturingBlockAtlas = false;
                THUMBS.clear();
                mbaPublished = false;
                lastBiomeRegistry = new WeakReference<>(null);
                lastBiomeRegistrySize = -1;
            }
            if (had || rt.hasBlockAppearanceRegion() || rt.hasBiomeTintsRegion()) {
                rt.clearBiomeTintsRegion();
                rt.clearBlockAppearanceRegion();
            }
            return;
        }
        boolean needModels;
        synchronized (LOCK) {
            needModels = modelsDirty && mc.isGameLoadFinished();
        }
        if (needModels) {
            flushPending(ad, mc, mc.getModelManager(), true);
            return;
        }
        if (mc.level != null) {
            syncBiomeTintsIfNeeded(rt, mc.level);
        }
    }

    private static void flushPending(
        Mc264Adapter ad,
        Minecraft mc,
        ModelManager modelManager,
        boolean releaseThumbsWhenInactive
    ) {
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            return;
        }
        if (!rt.isInitialized()) {
            return;
        }
        if (!rt.isBlockAppearanceActive()) {
            if (releaseThumbsWhenInactive) {
                synchronized (LOCK) {
                    THUMBS.clear();
                    atlasUploadedForReload = false;
                    modelsDirty = false;
                    biomeTintsDirty = false;
                }
            }
            return;
        }
        HashMap<Identifier, SpriteThumb> snapshot = null;
        boolean doBake;
        long bakeEpoch = 0L;
        synchronized (LOCK) {
            doBake = modelsDirty;
            if (doBake) {
                snapshot = new HashMap<>(THUMBS);
                THUMBS.clear();
                atlasUploadedForReload = false;
                modelsDirty = false;
                bakeEpoch = nextEpochLocked();
            } else {
                THUMBS.clear();
            }
        }
        if (doBake && modelManager != null) {
            BlockColors blockColors = mc.getBlockColors();
            byte[] mba1 = buildMba1(bakeEpoch, modelManager, blockColors, snapshot, ad.registeredBlocks());
            int thumbCount = snapshot.size();
            snapshot.clear();
            if (mba1 != null && rt.publishBlockAppearanceRegion(mba1)) {
                synchronized (LOCK) {
                    mbaPublished = true;
                }
                rt.diagnostics().info(
                    "BLOCK_APPEARANCE_BAKED",
                    "Published MBA1=" + mba1.length + " B (epoch=" + bakeEpoch + ", sprites=" + thumbCount + ")"
                );
            }
        }
        if (mc.level != null) {
            syncBiomeTintsIfNeeded(rt, mc.level);
        }
    }

    private static void syncBiomeTintsIfNeeded(HostCoreRuntime rt, ClientLevel level) {
        if (!rt.isInitialized() || !rt.isBlockAppearanceActive()) {
            return;
        }
        Registry<Biome> biomeReg = level.registryAccess().lookup(Registries.BIOME).orElse(null);
        if (biomeReg == null) {
            return;
        }
        int size = biomeReg.size();
        long tintEpoch;
        synchronized (LOCK) {
            // Keep appearance_epoch == 0 until the first MBA1 bake finishes (and colormaps are loaded).
            if (!mbaPublished) {
                biomeTintsDirty = true;
                return;
            }
            if (!biomeTintsDirty && lastBiomeRegistry.get() == biomeReg && lastBiomeRegistrySize == size) {
                return;
            }
            tintEpoch = nextEpochLocked();
        }
        byte[] mbt1 = buildMbt1(tintEpoch, biomeReg);
        if (mbt1 != null && rt.publishBiomeTintsRegion(mbt1)) {
            synchronized (LOCK) {
                lastBiomeRegistry = new WeakReference<>(biomeReg);
                lastBiomeRegistrySize = size;
                biomeTintsDirty = false;
            }
            rt.diagnostics().info(
                "BIOME_TINTS_BAKED",
                "Published MBT1=" + mbt1.length + " B (epoch=" + tintEpoch + ", biomes=" + size + ")"
            );
        }
    }

    private static long nextEpochLocked() {
        if (epoch != Long.MAX_VALUE) {
            epoch++;
        }
        return epoch;
    }

    /** Builds an {@code MBT1} v1 snapshot for every biome in {@code biomeReg}. */
    static byte[] buildMbt1(long tintEpoch, Registry<Biome> biomeReg) {
        if (biomeReg == null) {
            return null;
        }
        int size = biomeReg.size();
        List<BiomeTintEntry> entries = new ArrayList<>(Math.max(size, 1));
        for (Biome biome : biomeReg) {
            if (biome == null) {
                continue;
            }
            int id = biomeReg.getId(biome);
            if (id < 0) {
                continue;
            }
            int grass;
            int grassAlt;
            BiomeSpecialEffects fx = biome.getSpecialEffects();
            if (fx != null && fx.grassColorModifier() == BiomeSpecialEffects.GrassColorModifier.SWAMP) {
                grass = BlockAppearanceCodec.SWAMP_GRASS_RGB;
                grassAlt = BlockAppearanceCodec.SWAMP_GRASS_ALT_RGB;
            } else {
                grass = biome.getGrassColor(0.0, 0.0) & 0x00FF_FFFF;
                grassAlt = grass;
            }
            int foliage = biome.getFoliageColor() & 0x00FF_FFFF;
            int dryFoliage = biome.getDryFoliageColor() & 0x00FF_FFFF;
            int water = biome.getWaterColor() & 0x00FF_FFFF;
            entries.add(new BiomeTintEntry(id, grass, grassAlt, foliage, dryFoliage, water));
        }
        return BlockAppearanceCodec.encodeMbt1(tintEpoch, entries);
    }

    /** Builds an {@code MBA1} v1 snapshot covering all entries of {@link Block#BLOCK_STATE_REGISTRY}. */
    static byte[] buildMba1(
        long bakeEpoch,
        ModelManager modelManager,
        BlockColors blockColors,
        Map<Identifier, SpriteThumb> thumbs,
        Map<Integer, Block> registeredBlocksByDefId
    ) {
        int stateCount = Block.BLOCK_STATE_REGISTRY.size();
        if (stateCount <= 0 || modelManager == null) {
            return null;
        }
        BlockStateModelSet blockModels = modelManager.getBlockStateModelSet();
        FluidStateModelSet fluidModels = modelManager.getFluidStateModelSet();
        if (blockModels == null) {
            return null;
        }
        Map<Integer, Integer> modMap = new HashMap<>();
        if (registeredBlocksByDefId != null && !registeredBlocksByDefId.isEmpty()) {
            for (Map.Entry<Integer, Block> me : registeredBlocksByDefId.entrySet()) {
                Block b = me.getValue();
                if (b == null || me.getKey() == null) {
                    continue;
                }
                int sid = Block.getId(b.defaultBlockState());
                if (sid >= 0 && sid < stateCount) {
                    modMap.put(me.getKey(), Integer.valueOf(sid));
                }
            }
        }
        byte[] out = BlockAppearanceCodec.allocateMba1(bakeEpoch, stateCount, modMap);
        if (out == null) {
            return null;
        }

        TintProbeGetter probeA = new TintProbeGetter(false);
        TintProbeGetter probeB = new TintProbeGetter(true);
        RandomSource rng = RandomSource.create(BAKE_RNG_SEED);
        List<BlockStateModelPart> parts = new ArrayList<>(8);
        IdentityHashMap<BakedQuad, double[]> quadColorCache = new IdentityHashMap<>(4096);
        FaceAccumulator[] faces = new FaceAccumulator[BlockAppearanceCodec.FACE_COUNT];
        for (int f = 0; f < faces.length; f++) {
            faces[f] = new FaceAccumulator();
        }
        FaceAccumulator crossAvg = new FaceAccumulator();
        StateAppearance rec = new StateAppearance();
        double[] sample = new double[4];
        int[] tintOut = new int[2]; // [tintKind, constantArgb]
        QuadStats stats = new QuadStats();

        for (int i = 0; i < stateCount; i++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(i);
            if (state == null || state.isAir()) {
                continue;
            }
            rec.reset();
            probeA.currentState = state;
            probeB.currentState = state;
            Block block = state.getBlock();
            FluidState fluid = state.getFluidState();
            boolean hasFluid = fluid != null && !fluid.isEmpty();
            RenderShape renderShape = state.getRenderShape();
            int lightEmission = Math.clamp(state.getLightEmission(), 0, 15);
            int lightBlock = Math.clamp(state.getLightDampening(), 0, 15);

            if (hasFluid && (block instanceof LiquidBlock || renderShape == RenderShape.INVISIBLE)) {
                bakeFluidState(state, fluid, fluidModels, thumbs, probeA, probeB, lightEmission, lightBlock, sample, tintOut, rec);
                BlockAppearanceCodec.writeAppearance(out, BlockAppearanceCodec.MBA1_HEADER_BYTES + i * BlockAppearanceCodec.MBA1_RECORD_BYTES, rec);
                continue;
            }

            if (renderShape == RenderShape.INVISIBLE) {
                rec.renderKind = BlockAppearanceCodec.RENDER_INVISIBLE;
                rec.shapeKind = BlockAppearanceCodec.SHAPE_EMPTY;
                rec.lightEmission = lightEmission;
                rec.lightBlock = lightBlock;
                if (lightEmission > 0) {
                    rec.flags |= BlockAppearanceCodec.FLAG_EMISSIVE;
                }
                BlockAppearanceCodec.writeAppearance(out, BlockAppearanceCodec.MBA1_HEADER_BYTES + i * BlockAppearanceCodec.MBA1_RECORD_BYTES, rec);
                continue;
            }

            BlockStateModel model = blockModels.get(state);
            if (model == null) {
                continue;
            }
            for (int f = 0; f < faces.length; f++) {
                faces[f].reset();
            }
            stats.reset(lightEmission, model.hasMaterialFlag(BakedQuad.FLAG_ANIMATED));
            parts.clear();
            rng.setSeed(BAKE_RNG_SEED);
            model.collectParts(rng, parts);

            for (int p = 0; p < parts.size(); p++) {
                BlockStateModelPart part = parts.get(p);
                if (part == null) {
                    continue;
                }
                for (int d = 0; d < DIRECTIONS.length; d++) {
                    Direction dir = DIRECTIONS[d];
                    List<BakedQuad> quads = part.getQuads(dir);
                    if (quads != null && !quads.isEmpty()) {
                        int faceIdx = dir.get3DDataValue();
                        for (int q = 0; q < quads.size(); q++) {
                            accumulateQuad(
                                state, quads.get(q), faceIdx, true, blockColors, thumbs,
                                quadColorCache, probeA, probeB, faces, tintOut, stats
                            );
                        }
                    }
                }
                List<BakedQuad> unculled = part.getQuads(null);
                if (unculled != null && !unculled.isEmpty()) {
                    for (int q = 0; q < unculled.size(); q++) {
                        BakedQuad quad = unculled.get(q);
                        if (quad == null) {
                            continue;
                        }
                        Direction qd = quad.direction();
                        int faceIdx = qd != null ? qd.get3DDataValue() : BlockAppearanceCodec.FACE_UP;
                        accumulateQuad(
                            state, quad, faceIdx, false, blockColors, thumbs,
                            quadColorCache, probeA, probeB, faces, tintOut, stats
                        );
                    }
                }
            }

            int flags = 0;
            boolean canOcclude = state.canOcclude();
            if (canOcclude) {
                flags |= BlockAppearanceCodec.FLAG_OCCLUDES;
                VoxelShape occ = state.getOcclusionShape();
                if (occ != null && !occ.isEmpty()) {
                    for (int d = 0; d < DIRECTIONS.length; d++) {
                        Direction dir = DIRECTIONS[d];
                        if (Block.isFaceFull(occ, dir)) {
                            flags |= 1 << dir.get3DDataValue();
                        }
                    }
                }
            }
            int fullFaceMask = flags & BlockAppearanceCodec.FLAG_FULL_FACE_MASK;

            boolean waterlogged = hasFluid
                || (state.hasProperty(BlockStateProperties.WATERLOGGED)
                    && Boolean.TRUE.equals(state.getValue(BlockStateProperties.WATERLOGGED)));
            if (waterlogged) {
                flags |= BlockAppearanceCodec.FLAG_WATERLOGGED;
            }
            if (stats.animated) {
                flags |= BlockAppearanceCodec.FLAG_ANIMATED;
            }
            if (stats.lightEmission > 0) {
                flags |= BlockAppearanceCodec.FLAG_EMISSIVE;
            }
            if (stats.quadCount > 0 && stats.unshadedQuads == stats.quadCount) {
                flags |= BlockAppearanceCodec.FLAG_NO_SHADE;
            }

            boolean smallPlant = isSmallPlantBlock(block);
            if (smallPlant) {
                flags |= BlockAppearanceCodec.FLAG_SMALL_PLANT;
            }

            int yMin16 = 0;
            int yMax16 = 0;
            if (stats.quadCount > 0 && stats.minY <= stats.maxY) {
                double cy0 = Math.clamp(stats.minY, 0.0, 1.0);
                double cy1 = Math.clamp(stats.maxY, cy0, 1.0);
                yMin16 = Math.clamp((int) Math.floor(cy0 * 16.0 + 1e-4), 0, 16);
                yMax16 = Math.clamp((int) Math.ceil(cy1 * 16.0 - 1e-4), yMin16, 16);
            }

            int renderKind;
            if (stats.quadCount == 0) {
                renderKind = BlockAppearanceCodec.RENDER_INVISIBLE;
            } else if (state.isSolidRender()) {
                renderKind = BlockAppearanceCodec.RENDER_SOLID;
            } else if (stats.hasTranslucent) {
                renderKind = BlockAppearanceCodec.RENDER_TRANSLUCENT;
            } else if (stats.hasCutout) {
                renderKind = BlockAppearanceCodec.RENDER_CUTOUT;
            } else {
                renderKind = BlockAppearanceCodec.RENDER_SOLID;
            }

            int shapeKind = classifyShape(state, block, probeA, fullFaceMask, yMin16, yMax16, smallPlant, stats);

            // Cross plants only emit diagonal vertical quads (and 45-degree tie-breaking can leave
            // UP, DOWN, or two side buckets empty), so fill empty buckets from the combined average.
            if (shapeKind == BlockAppearanceCodec.SHAPE_CROSS_PLANT) {
                crossAvg.reset();
                for (int f = 0; f < faces.length; f++) {
                    if (faces[f].hasAnyColor()) {
                        crossAvg.addFrom(faces[f]);
                    }
                }
                if (crossAvg.hasAnyColor()) {
                    for (int f = 0; f < faces.length; f++) {
                        if (!faces[f].hasAnyColor()) {
                            faces[f].addFrom(crossAvg);
                        }
                    }
                }
            }

            boolean foliage = isFoliageBlock(block);
            double alphaSum = 0.0;
            int alphaFaces = 0;
            for (int f = 0; f < faces.length; f++) {
                FaceAccumulator fa = faces[f];
                int base = fa.baseRgba();
                int tk = fa.dominantTintKind();
                int tint = tk != BlockAppearanceCodec.TINT_NONE ? fa.tintRgba(tk) : 0;
                if (tint == 0) {
                    tk = BlockAppearanceCodec.TINT_NONE;
                }
                rec.faceRgba[f] = base;
                rec.faceTintRgba[f] = tint;
                rec.faceTintKind[f] = (byte) tk;
                if (tk == BlockAppearanceCodec.TINT_FOLIAGE || tk == BlockAppearanceCodec.TINT_DRY_FOLIAGE) {
                    foliage = true;
                }
                if (base != 0 || tint != 0) {
                    alphaSum += fa.effectiveAlpha();
                    alphaFaces++;
                }
            }
            if (foliage) {
                flags |= BlockAppearanceCodec.FLAG_FOLIAGE;
            }

            int opacity;
            if (renderKind == BlockAppearanceCodec.RENDER_INVISIBLE) {
                opacity = 0;
            } else if (renderKind == BlockAppearanceCodec.RENDER_SOLID && state.isSolidRender()) {
                opacity = 255;
            } else if (alphaFaces > 0) {
                opacity = Math.clamp((int) Math.round((alphaSum / alphaFaces) * 255.0), 0, 255);
            } else {
                opacity = renderKind == BlockAppearanceCodec.RENDER_SOLID ? 255 : 0;
            }

            rec.renderKind = renderKind;
            rec.shapeKind = shapeKind;
            rec.lightEmission = stats.lightEmission;
            rec.lightBlock = lightBlock;
            rec.opacity = opacity;
            rec.yMin16 = yMin16;
            rec.yMax16 = yMax16;
            rec.flags = flags;
            BlockAppearanceCodec.writeAppearance(
                out, BlockAppearanceCodec.MBA1_HEADER_BYTES + i * BlockAppearanceCodec.MBA1_RECORD_BYTES, rec
            );
        }
        return out;
    }

    private static void bakeFluidState(
        BlockState state,
        FluidState fluid,
        FluidStateModelSet fluidModels,
        Map<Identifier, SpriteThumb> thumbs,
        TintProbeGetter probeA,
        TintProbeGetter probeB,
        int lightEmission,
        int lightBlock,
        double[] sample,
        int[] tintOut,
        StateAppearance rec
    ) {
        rec.renderKind = BlockAppearanceCodec.RENDER_FLUID;
        rec.shapeKind = BlockAppearanceCodec.SHAPE_FLUID;
        rec.lightEmission = lightEmission;
        rec.lightBlock = lightBlock;
        rec.yMin16 = 0;
        float h = fluid.getOwnHeight();
        rec.yMax16 = Float.isFinite(h) ? Math.clamp(Math.round(h * 16.0f), 1, 16) : 14;
        int flags = 0;
        if (state.canOcclude()) {
            flags |= BlockAppearanceCodec.FLAG_OCCLUDES;
        }
        if (lightEmission > 0) {
            flags |= BlockAppearanceCodec.FLAG_EMISSIVE;
        }
        FluidModel fm = fluidModels != null ? fluidModels.get(fluid) : null;
        if (fm != null) {
            TextureAtlasSprite stillSprite = spriteOf(fm.stillMaterial());
            TextureAtlasSprite flowSprite = spriteOf(fm.flowingMaterial());
            if (flowSprite == null) {
                flowSprite = stillSprite;
            }
            if (stillSprite == null) {
                stillSprite = flowSprite;
            }
            if ((stillSprite != null && stillSprite.isAnimated())
                    || (flowSprite != null && flowSprite.isAnimated())) {
                flags |= BlockAppearanceCodec.FLAG_ANIMATED;
            }
            probeTintSource(fm.tintSource(), state, probeA, probeB, tintOut);
            int tintKind = tintOut[0];
            int constArgb = tintOut[1];

            int stillRgba = sampleFullSprite(stillSprite, thumbs, tintKind, constArgb, sample);
            double stillAlpha = sample[3];
            int flowRgba = (flowSprite == stillSprite)
                ? stillRgba
                : sampleFullSprite(flowSprite, thumbs, tintKind, constArgb, sample);
            double topAlpha = fluid.isSource() ? stillAlpha : sample[3];
            int topRgba = fluid.isSource() ? stillRgba : flowRgba;

            for (int f = 0; f < BlockAppearanceCodec.FACE_COUNT; f++) {
                int c = (f == BlockAppearanceCodec.FACE_UP) ? topRgba
                    : (f == BlockAppearanceCodec.FACE_DOWN ? stillRgba : flowRgba);
                if (tintKind != BlockAppearanceCodec.TINT_NONE && c != 0) {
                    rec.faceTintRgba[f] = c;
                    rec.faceTintKind[f] = (byte) tintKind;
                } else {
                    rec.faceRgba[f] = c;
                }
            }
            if (fm.layer() == ChunkSectionLayer.SOLID) {
                rec.opacity = 255;
            } else {
                rec.opacity = Math.clamp((int) Math.round(topAlpha * 255.0), 0, 255);
            }
        }
        rec.flags = flags;
    }

    private static TextureAtlasSprite spriteOf(Material.Baked mat) {
        return mat != null ? mat.sprite() : null;
    }

    private static int sampleFullSprite(
        TextureAtlasSprite sprite,
        Map<Identifier, SpriteThumb> thumbs,
        int tintKind,
        int constArgb,
        double[] sample
    ) {
        sample[0] = 0.0;
        sample[1] = 0.0;
        sample[2] = 0.0;
        sample[3] = 0.0;
        if (sprite == null || sprite.contents() == null) {
            return 0;
        }
        SpriteThumb thumb = thumbs.get(sprite.contents().name());
        if (thumb == null) {
            return 0;
        }
        BlockAppearanceCodec.averageUvRectLinear(thumb, 0.0f, 0.0f, 1.0f, 1.0f, sample);
        if (tintKind == BlockAppearanceCodec.TINT_NONE && (constArgb & 0x00FF_FFFF) != 0x00FF_FFFF) {
            sample[0] *= BlockAppearanceCodec.srgbToLinear((constArgb >>> 16) & 0xFF);
            sample[1] *= BlockAppearanceCodec.srgbToLinear((constArgb >>> 8) & 0xFF);
            sample[2] *= BlockAppearanceCodec.srgbToLinear(constArgb & 0xFF);
        }
        return BlockAppearanceCodec.packLinearRgba(sample[0], sample[1], sample[2], sample[3]);
    }

    private static void accumulateQuad(
        BlockState state,
        BakedQuad quad,
        int faceIdx,
        boolean culled,
        BlockColors blockColors,
        Map<Identifier, SpriteThumb> thumbs,
        IdentityHashMap<BakedQuad, double[]> quadColorCache,
        TintProbeGetter probeA,
        TintProbeGetter probeB,
        FaceAccumulator[] faces,
        int[] tintOut,
        QuadStats stats
    ) {
        if (quad == null || faceIdx < 0 || faceIdx >= BlockAppearanceCodec.FACE_COUNT) {
            return;
        }
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();
        if (p0 == null || p1 == null || p2 == null || p3 == null) {
            return;
        }
        double e1x = p1.x() - p0.x();
        double e1y = p1.y() - p0.y();
        double e1z = p1.z() - p0.z();
        double e2x = p2.x() - p0.x();
        double e2y = p2.y() - p0.y();
        double e2z = p2.z() - p0.z();
        double c1x = e1y * e2z - e1z * e2y;
        double c1y = e1z * e2x - e1x * e2z;
        double c1z = e1x * e2y - e1y * e2x;
        double e3x = p3.x() - p0.x();
        double e3y = p3.y() - p0.y();
        double e3z = p3.z() - p0.z();
        double c2x = e2y * e3z - e2z * e3y;
        double c2y = e2z * e3x - e2x * e3z;
        double c2z = e2x * e3y - e2y * e3x;
        double n1Len = Math.sqrt(c1x * c1x + c1y * c1y + c1z * c1z);
        double n2Len = Math.sqrt(c2x * c2x + c2y * c2y + c2z * c2z);
        double area = 0.5 * (n1Len + n2Len);
        if (!(area > 1e-8) || !Double.isFinite(area)) {
            return;
        }

        stats.quadCount++;
        if (culled) {
            stats.hasCulledQuad = true;
        } else if (n1Len > 1e-6) {
            double nx = Math.abs(c1x / n1Len);
            double ny = Math.abs(c1y / n1Len);
            double nz = Math.abs(c1z / n1Len);
            if (ny < 0.25 && nx > 0.35 && nz > 0.35) {
                stats.hasDiagonalQuad = true;
            }
        }
        stats.includeY(p0.y());
        stats.includeY(p1.y());
        stats.includeY(p2.y());
        stats.includeY(p3.y());

        BakedQuad.MaterialInfo mi = quad.materialInfo();
        if (mi == null) {
            return;
        }
        int qLight = Math.clamp(mi.lightEmission(), 0, 15);
        if (qLight > stats.lightEmission) {
            stats.lightEmission = qLight;
        }
        if (mi.shadeDirectionOverride() != null) {
            stats.unshadedQuads++;
        }
        ChunkSectionLayer layer = mi.layer();
        if (layer == ChunkSectionLayer.TRANSLUCENT) {
            stats.hasTranslucent = true;
        } else if (layer == ChunkSectionLayer.CUTOUT) {
            stats.hasCutout = true;
        }
        TextureAtlasSprite sprite = mi.sprite();
        if (sprite == null || sprite.contents() == null) {
            return;
        }
        if (sprite.isAnimated()) {
            stats.animated = true;
        }
        double[] lin = quadColorCache.get(quad);
        if (lin == null) {
            lin = new double[4];
            SpriteThumb thumb = thumbs.get(sprite.contents().name());
            if (thumb != null) {
                float su0 = sprite.getU0();
                float su1 = sprite.getU1();
                float sv0 = sprite.getV0();
                float sv1 = sprite.getV1();
                float du = su1 - su0;
                float dv = sv1 - sv0;
                if (Math.abs(du) > 1e-7f && Math.abs(dv) > 1e-7f) {
                    float uMin = Float.POSITIVE_INFINITY;
                    float uMax = Float.NEGATIVE_INFINITY;
                    float vMin = Float.POSITIVE_INFINITY;
                    float vMax = Float.NEGATIVE_INFINITY;
                    for (int v = 0; v < BakedQuad.VERTEX_COUNT; v++) {
                        long packed = quad.packedUV(v);
                        float lu = (UVPair.unpackU(packed) - su0) / du;
                        float lv = (UVPair.unpackV(packed) - sv0) / dv;
                        if (lu < uMin) {
                            uMin = lu;
                        }
                        if (lu > uMax) {
                            uMax = lu;
                        }
                        if (lv < vMin) {
                            vMin = lv;
                        }
                        if (lv > vMax) {
                            vMax = lv;
                        }
                    }
                    BlockAppearanceCodec.averageUvRectLinear(thumb, uMin, vMin, uMax, vMax, lin);
                } else {
                    BlockAppearanceCodec.averageUvRectLinear(thumb, 0.0f, 0.0f, 1.0f, 1.0f, lin);
                }
            }
            quadColorCache.put(quad, lin);
        }

        if (mi.isTinted() && blockColors != null) {
            BlockTintSource src = blockColors.getTintSource(state, mi.tintIndex());
            probeTintSource(src, state, probeA, probeB, tintOut);
            int tk = tintOut[0];
            if (tk != BlockAppearanceCodec.TINT_NONE) {
                faces[faceIdx].addTinted(tk, area, lin[0], lin[1], lin[2], lin[3]);
                return;
            }
            int argb = tintOut[1];
            double tr = BlockAppearanceCodec.srgbToLinear((argb >>> 16) & 0xFF);
            double tg = BlockAppearanceCodec.srgbToLinear((argb >>> 8) & 0xFF);
            double tb = BlockAppearanceCodec.srgbToLinear(argb & 0xFF);
            faces[faceIdx].addBase(area, lin[0] * tr, lin[1] * tg, lin[2] * tb, lin[3]);
            return;
        }
        faces[faceIdx].addBase(area, lin[0], lin[1], lin[2], lin[3]);
    }

    private static void probeTintSource(
        BlockTintSource src,
        BlockState state,
        TintProbeGetter probeA,
        TintProbeGetter probeB,
        int[] out2
    ) {
        if (src == null) {
            out2[0] = BlockAppearanceCodec.TINT_NONE;
            out2[1] = 0xFFFF_FFFF;
            return;
        }
        int cA;
        try {
            cA = src.colorInWorld(state, probeA, BlockPos.ZERO);
        } catch (RuntimeException ex) {
            out2[0] = BlockAppearanceCodec.TINT_NONE;
            out2[1] = 0xFFFF_FFFF;
            return;
        }
        int kind = BlockAppearanceCodec.classifyTint(cA);
        if (kind != BlockAppearanceCodec.TINT_NONE) {
            try {
                int cB = src.colorInWorld(state, probeB, BlockPos.ZERO);
                kind = BlockAppearanceCodec.classifyTintConfirmed(cA, cB);
            } catch (RuntimeException ex) {
                kind = BlockAppearanceCodec.TINT_NONE;
            }
        }
        out2[0] = kind;
        out2[1] = cA;
    }

    private static int classifyShape(
        BlockState state,
        Block block,
        TintProbeGetter probe,
        int fullFaceMask,
        int yMin16,
        int yMax16,
        boolean smallPlant,
        QuadStats stats
    ) {
        if (stats.quadCount == 0) {
            return BlockAppearanceCodec.SHAPE_EMPTY;
        }
        if (block instanceof SlabBlock && state.hasProperty(SlabBlock.TYPE)) {
            SlabType type = state.getValue(SlabBlock.TYPE);
            if (type == SlabType.BOTTOM) {
                return BlockAppearanceCodec.SHAPE_SLAB_BOT;
            }
            if (type == SlabType.TOP) {
                return BlockAppearanceCodec.SHAPE_SLAB_TOP;
            }
            return BlockAppearanceCodec.SHAPE_FULL_CUBE;
        }
        if (block instanceof StairBlock) {
            return BlockAppearanceCodec.SHAPE_STAIRS;
        }
        if (block instanceof SnowLayerBlock && state.hasProperty(SnowLayerBlock.LAYERS)) {
            int layers = state.getValue(SnowLayerBlock.LAYERS).intValue();
            if (layers >= 8) {
                return BlockAppearanceCodec.SHAPE_FULL_CUBE;
            }
            if (layers <= 2) {
                return BlockAppearanceCodec.SHAPE_THIN;
            }
            if (layers == 4) {
                return BlockAppearanceCodec.SHAPE_SLAB_BOT;
            }
            return BlockAppearanceCodec.SHAPE_PARTIAL;
        }
        if (fullFaceMask == BlockAppearanceCodec.FLAG_FULL_FACE_MASK) {
            return BlockAppearanceCodec.SHAPE_FULL_CUBE;
        }
        if (block instanceof LeavesBlock) {
            return BlockAppearanceCodec.SHAPE_FULL_CUBE;
        }
        if (block instanceof CarpetBlock
                || block instanceof BasePressurePlateBlock
                || block instanceof BaseRailBlock
                || block instanceof RedstoneWireBlock
                || block instanceof FlowerBedBlock
                || block instanceof LeafLitterBlock
                || block instanceof VineBlock
                || block instanceof MultifaceBlock) {
            return BlockAppearanceCodec.SHAPE_THIN;
        }
        if (stats.hasDiagonalQuad && !stats.hasCulledQuad && (smallPlant || block instanceof WebBlock)) {
            return BlockAppearanceCodec.SHAPE_CROSS_PLANT;
        }
        if (yMin16 == 0 && yMax16 == 16) {
            try {
                VoxelShape outline = state.getShape(probe, BlockPos.ZERO, CollisionContext.empty());
                if (outline != null && Block.isShapeFullBlock(outline)) {
                    return BlockAppearanceCodec.SHAPE_FULL_CUBE;
                }
            } catch (RuntimeException ex) {
                // Context-dependent shape; fall through to quad-derived classification.
            }
        }
        if (fullFaceMask == (1 << BlockAppearanceCodec.FACE_DOWN) && yMin16 == 0 && yMax16 == 8) {
            return BlockAppearanceCodec.SHAPE_SLAB_BOT;
        }
        if (fullFaceMask == (1 << BlockAppearanceCodec.FACE_UP) && yMin16 == 8 && yMax16 == 16) {
            return BlockAppearanceCodec.SHAPE_SLAB_TOP;
        }
        if (yMax16 - yMin16 <= 2) {
            return BlockAppearanceCodec.SHAPE_THIN;
        }
        if (smallPlant && !stats.hasCulledQuad) {
            return BlockAppearanceCodec.SHAPE_CROSS_PLANT;
        }
        return BlockAppearanceCodec.SHAPE_PARTIAL;
    }

    private static boolean isFoliageBlock(Block block) {
        return block instanceof LeavesBlock
            || block instanceof VineBlock
            || block instanceof AzaleaBlock
            || block instanceof MangroveRootsBlock
            || block instanceof MossyCarpetBlock
            || block instanceof SporeBlossomBlock
            || block instanceof HangingRootsBlock;
    }

    private static boolean isSmallPlantBlock(Block block) {
        if (block instanceof AzaleaBlock) {
            return false;
        }
        return block instanceof VegetationBlock
            || block instanceof GrowingPlantBlock
            || block instanceof SugarCaneBlock
            || block instanceof BambooSaplingBlock
            || block instanceof HangingRootsBlock
            || block instanceof SporeBlossomBlock
            || block instanceof CoralPlantBlock
            || block instanceof CoralFanBlock
            || block instanceof CoralWallFanBlock
            || block instanceof CocoaBlock;
    }

    private static final class QuadStats {
        int quadCount;
        int unshadedQuads;
        int lightEmission;
        boolean animated;
        boolean hasCutout;
        boolean hasTranslucent;
        boolean hasCulledQuad;
        boolean hasDiagonalQuad;
        double minY;
        double maxY;

        void reset(int baseLight, boolean baseAnimated) {
            quadCount = 0;
            unshadedQuads = 0;
            lightEmission = baseLight;
            animated = baseAnimated;
            hasCutout = false;
            hasTranslucent = false;
            hasCulledQuad = false;
            hasDiagonalQuad = false;
            minY = Double.POSITIVE_INFINITY;
            maxY = Double.NEGATIVE_INFINITY;
        }

        void includeY(float y) {
            if (Float.isFinite(y)) {
                if (y < minY) {
                    minY = y;
                }
                if (y > maxY) {
                    maxY = y;
                }
            }
        }
    }

    /** Synthetic {@link BlockAndTintGetter} returning the 4 biome-tint probe sentinels. */
    private static final class TintProbeGetter implements BlockAndTintGetter {
        private final boolean alt;
        BlockState currentState = Blocks.AIR.defaultBlockState();

        TintProbeGetter(boolean alt) {
            this.alt = alt;
        }

        @Override
        public CardinalLighting cardinalLighting() {
            return CardinalLighting.DEFAULT;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return LevelLightEngine.EMPTY;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (resolver == BiomeColors.GRASS_COLOR_RESOLVER) {
                return alt ? BlockAppearanceCodec.SENTINEL_GRASS_ALT : BlockAppearanceCodec.SENTINEL_GRASS;
            }
            if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) {
                return alt ? BlockAppearanceCodec.SENTINEL_FOLIAGE_ALT : BlockAppearanceCodec.SENTINEL_FOLIAGE;
            }
            if (resolver == BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER) {
                return alt ? BlockAppearanceCodec.SENTINEL_DRY_FOLIAGE_ALT : BlockAppearanceCodec.SENTINEL_DRY_FOLIAGE;
            }
            if (resolver == BiomeColors.WATER_COLOR_RESOLVER) {
                return alt ? BlockAppearanceCodec.SENTINEL_WATER_ALT : BlockAppearanceCodec.SENTINEL_WATER;
            }
            return 0xFFFF_FFFF;
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            if (pos != null && pos.equals(BlockPos.ZERO) && currentState != null) {
                return currentState;
            }
            return Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            if (pos != null && pos.equals(BlockPos.ZERO) && currentState != null) {
                return currentState.getFluidState();
            }
            return Fluids.EMPTY.defaultFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }
}
