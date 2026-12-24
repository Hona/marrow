package com.marrow.mc264;

import com.google.common.collect.ImmutableMap;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.Mc264TerrainHooks.MetaHolder;
import com.marrow.hostcore.Mc264TerrainHooks.UberTagHolder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.TlsfAllocator;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.level.BlockAndLightGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

/**
 * Backend-agnostic Renderpearl terrain pipeline accelerator for Minecraft {@code 26.4.1}.
 *
 * <p>Works identically on Vulkan, Metal 3, Lavapipe, and OpenGL without importing any
 * backend-specific APIs. All optimizations are 100% visually identical to vanilla {@code 26.4.1}
 * and are gated on {@link #terrainRebuildEnabled} (hook bit 40) and {@link #terrainDrawEnabled}
 * (hook bit 41), both {@code false} by default on bare Marrow unless {@code -Dmarrow.accel.force=true}
 * is supplied.
 */
public final class RenderpearlTerrainAccel {
    /** Logical face-direction bucket indices. */
    public static final int BUCKET_NEG_X = 0;
    /** Logical bucket index for {@code +X} facing coplanar quads. */
    public static final int BUCKET_POS_X = 1;
    /** Logical bucket index for {@code -Y} facing coplanar quads. */
    public static final int BUCKET_NEG_Y = 2;
    /** Logical bucket index for {@code +Y} facing coplanar quads. */
    public static final int BUCKET_POS_Y = 3;
    /** Logical bucket index for {@code -Z} facing coplanar quads. */
    public static final int BUCKET_NEG_Z = 4;
    /** Logical bucket index for {@code +Z} facing coplanar quads. */
    public static final int BUCKET_POS_Z = 5;
    /** Logical bucket index for non-axis-aligned or degenerate quads (always visible). */
    public static final int BUCKET_UNASSIGNED = 6;
    /** Total number of face-direction buckets. */
    public static final int BUCKET_COUNT = 7;

    /**
     * Physical emission order in the section vertex buffer. Placing the three negative faces,
     * unassigned, and three positive faces in this order lets 4 of the 8 camera octants merge
     * into a single {@code IndexedDraw} command (average 2.0 runs instead of 3.0).
     */
    private static final int[] EMIT_ORDER = {
        BUCKET_NEG_X, BUCKET_NEG_Y, BUCKET_NEG_Z,
        BUCKET_UNASSIGNED,
        BUCKET_POS_X, BUCKET_POS_Y, BUCKET_POS_Z
    };

    /** Standalone smoke-test override ({@code -Dmarrow.accel.force=true}). */
    public static final boolean FORCE_ENABLED = Boolean.getBoolean("marrow.accel.force");
    /** Print summary stats on shutdown ({@code -Dmarrow.accel.stats=true}). */
    public static final boolean STATS_ENABLED = Boolean.getBoolean("marrow.accel.stats");

    /** Gate for terrain rebuild/compile/upload optimizations ({@link HostAbi#HOOK_TERRAIN_REBUILD}, bit 40). */
    public static volatile boolean terrainRebuildEnabled = FORCE_ENABLED;
    /** Gate for terrain draw-list/culling/shader optimizations ({@link HostAbi#HOOK_TERRAIN_DRAW}, bit 41). */
    public static volatile boolean terrainDrawEnabled = FORCE_ENABLED;

    private static final Set<String> DISABLED = parseDisabled(System.getProperty("marrow.accel.disable", ""));

    /** Ablation flag: {@code terrain_cache}. */
    public static final boolean DISABLE_TERRAIN_CACHE = DISABLED.contains("terrain_cache");
    /** Ablation flag: {@code fade_fast}. */
    public static final boolean DISABLE_FADE_FAST = DISABLED.contains("fade_fast");
    /** Ablation flag: {@code face_buckets}. */
    public static final boolean DISABLE_FACE_BUCKETS = DISABLED.contains("face_buckets");
    /** Ablation flag: {@code frustum_tight}. */
    public static final boolean DISABLE_FRUSTUM_TIGHT = DISABLED.contains("frustum_tight");
    /** Ablation flag: {@code fog_cull}. */
    public static final boolean DISABLE_FOG_CULL = DISABLED.contains("fog_cull");
    /** Ablation flag: {@code ftb_sort}. */
    public static final boolean DISABLE_FTB_SORT = DISABLED.contains("ftb_sort");
    /** Ablation flag: {@code compact_quad}. */
    public static final boolean DISABLE_COMPACT_QUAD = DISABLED.contains("compact_quad");
    /** Ablation flag: {@code terrain_shader}. */
    public static final boolean DISABLE_TERRAIN_SHADER = DISABLED.contains("terrain_shader");
    /** Ablation flag: {@code fast_compile}. */
    public static final boolean DISABLE_FAST_COMPILE = DISABLED.contains("fast_compile");
    /** Ablation flag: {@code dirty_scan}. */
    public static final boolean DISABLE_DIRTY_SCAN = DISABLED.contains("dirty_scan");
    /** Ablation flag: {@code heap_size}. */
    public static final boolean DISABLE_HEAP_SIZE = DISABLED.contains("heap_size");
    /** Ablation flag: {@code resort_skip}. */
    public static final boolean DISABLE_RESORT_SKIP = DISABLED.contains("resort_skip");

    /** Monotonic epoch bumped whenever {@code LevelRenderer.visibleSections} is modified. */
    public static volatile long visibleSectionsEpoch = 1L;
    /** Monotonic epoch bumped whenever any section mesh or GPU buffer allocation changes. */
    public static volatile long meshUploadEpoch = 1L;
    /** Monotonic epoch bumped whenever any {@code SectionUpdateTracker} entry becomes dirty. */
    public static volatile long dirtyMutationEpoch = 1L;

    private static final VarHandle VH_VIS_EPOCH;
    private static final VarHandle VH_MESH_EPOCH;
    private static final VarHandle VH_DIRTY_EPOCH;

    /** Latest snapshot of animated {@link SpriteContents} referenced by visible terrain sections. */
    public static volatile Object[] visibleAnimatedSprites = new Object[0];
    /** Monotonic epoch bumped whenever {@link #visibleAnimatedSprites} changes. */
    public static volatile long visibleAnimatedSpritesEpoch;
    private static volatile Set<SpriteContents> visibleAnimatedSpriteSet = Set.of();

    /**
     * Optional batch section-cull hook for native {@link HostAbi#HOOK_TERRAIN_DRAW} integration.
     * Implementations write {@code 0} into {@code outKeep[i]} to cull section {@code i} (already
     * pre-filled with {@code 1}) and return {@code true} when {@code outKeep} was populated.
     */
    @FunctionalInterface
    public interface SectionCullHook {
        /**
         * Evaluates visibility for {@code count} candidate sections.
         *
         * @param count number of candidate sections
         * @param originsXyz flat {@code [x0, y0, z0, x1, y1, z1, ...]} block-space origins
         * @param frustumPlanes24 6 normalized camera-relative planes {@code [a, b, c, d] * 6}
         * @param camX camera world X
         * @param camY camera world Y
         * @param camZ camera world Z
         * @param outKeep output mask ({@code 1} = keep, {@code 0} = cull)
         * @return {@code true} if {@code outKeep} should be applied
         */
        boolean cull(
            int count,
            int[] originsXyz,
            float[] frustumPlanes24,
            double camX,
            double camY,
            double camZ,
            byte[] outKeep
        );
    }

    /** Optional native batch section-cull callback; {@code null} when unused. */
    public static volatile SectionCullHook sectionCullHook;

    // Layer ordinals verified against ChunkSectionLayer: SOLID=0, CUTOUT=1, TRANSLUCENT=2.
    private static final int LAYER_SOLID = 0;
    private static final int LAYER_CUTOUT = 1;
    private static final int LAYER_TRANSLUCENT = 2;
    private static final int LAYER_COUNT = 3;
    private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();

    private static final int FACE_BYTES = 32;
    private static final int COMPACT_BAKED_CORNER_BYTES = 16;
    private static final int COMPACT_BAKED_QUAD_BYTES = 64;
    private static final int SECTION_INFO_BYTES = 24;
    private static final int INDIRECT_CMD_BYTES = 20;
    private static final int INDIRECT_CMD_INTS = 5;

    // 21-bit biased fixed-point in [-16, 16) with scale 2^16 = 65536 (exact for all 1/2^k, k <= 16).
    private static final float COMPACT_POS_SCALE = 65536.0f;
    private static final float COMPACT_POS_INV_SCALE = 1.0f / 65536.0f;
    private static final int COMPACT_POS_BIAS = 1_048_576;
    private static final int COMPACT_POS_MAX = 2_097_151;
    private static final long COMPACT_POS_MASK = 0x1FFFFFL;

    private static final float COPLANAR_EPS = 1.0e-5f;
    private static final float AREA_EPS = 1.0e-8f;
    private static final float BASE_BUCKET_EPS = 0.05f;
    private static final float BOUNDS_PAD = 0.1f;
    private static final float FRUSTUM_MARGIN = 0.05f;
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final float INV_15 = 1.0f / 15.0f;

    // Right-sized heap limits (UberGpuBuffer auto-allocates additional heaps if exceeded).
    private static final long LOW_MEM_THRESHOLD_BYTES = 2L << 30;
    private static final int HEAP_TIER_OFF = 0;
    private static final int HEAP_TIER_LOW_MEM = 1;
    private static final int HEAP_TIER_COMPACT = 2; // RD <= 12
    private static final int HEAP_TIER_LARGE = 3;   // RD > 12
    private static final int COMPACT_VERTEX_SOLID_BYTES = 16 * 1024 * 1024;
    private static final int COMPACT_VERTEX_OTHER_BYTES = 8 * 1024 * 1024;
    private static final int COMPACT_INDEX_HEAP_BYTES = 4 * 1024 * 1024;
    private static final int COMPACT_STAGING_LOW_MEM_BYTES = 8 * 1024 * 1024;
    private static final int COMPACT_STAGING_BYTES = 16 * 1024 * 1024;
    private static final int LARGE_VERTEX_SOLID_BYTES = 32 * 1024 * 1024;
    private static final int LARGE_VERTEX_OTHER_BYTES = 16 * 1024 * 1024;
    private static final int LARGE_INDEX_HEAP_BYTES = 8 * 1024 * 1024;
    private static final int LARGE_STAGING_BYTES = 16 * 1024 * 1024;

    // Render-thread-only draw-list state.
    private static final DrawState DRAW = new DrawState();

    // Render-thread-only dirty-section scan state.
    private static SectionUpdateTracker lastDirtyTracker;
    private static long lastDirtyEpoch = -1L;
    private static long lastDirtyVisEpoch = -1L;
    private static SectionRenderDispatcher.RenderSection[] deferredDirty =
        new SectionRenderDispatcher.RenderSection[64];
    private static int deferredDirtyCount;

    // Render-thread-only translucent resort skip state.
    private static int lastResortBx = Integer.MIN_VALUE;
    private static int lastResortBy = Integer.MIN_VALUE;
    private static int lastResortBz = Integer.MIN_VALUE;
    private static long lastResortVisEpoch = -1L;
    private static long lastResortMeshEpoch = -1L;
    private static int resortVisitedSinceChange;

    // Thread-local compile scratch for SectionCompiler & SectionBufferBuilder.
    private static final ThreadLocal<CompileContext> TL_COMPILE = ThreadLocal.withInitial(CompileContext::new);

    // Statistics (render-thread counters + atomic compile counters).
    private static long statPrepareCalls;
    private static long statCacheHits;
    private static long statCacheUboOnlyHits;
    private static long statRebuilds;
    private static long statFadeRebuilds;
    private static long statFadeUpdates;
    private static long statRebuildNanos;
    private static long statRebuildCpuNanos;
    private static long statRebuildUploadNanos;
    private static long statSectionsVisited;
    private static long statSectionsNonEmpty;
    private static long statSectionsFrustumCulled;
    private static long statSectionsFogCulled;
    private static long statSectionsHookCulled;
    private static long statSectionsDrawn;
    private static long statQuadsTotal;
    private static long statQuadsDrawn;
    private static long statQuadsBucketCulled;
    private static long statIndirectCmds;
    private static long statDrawGroups;
    private static long statLastVisSections;
    private static long statLastFrustumCulled;
    private static long statLastFogCulled;
    private static long statLastQuadsTotal;
    private static long statLastQuadsCulled;
    private static long statLastIndirectCmds;
    private static long statLastDrawGroups;
    private static int statPeakAnimSprites;
    private static long statUploadsSkipped;
    private static long statUploadsRun;
    private static long statDirtyScansSkipped;
    private static long statDirtyScansDeferredOnly;
    private static long statDirtyScansFull;
    private static long statResortsSkipped;
    private static long statResortsRun;
    private static int statLastVertexHeapBytes;
    private static int statLastIndexHeapBytes;
    private static int statLastStagingBytes;
    private static final AtomicLong STAT_SECTIONS_COMPILED = new AtomicLong();
    private static final AtomicLong STAT_LAYERS_BUCKETED = new AtomicLong();
    private static final AtomicLong STAT_COMPACT_QUADS_WRITTEN = new AtomicLong();
    private static final AtomicLong STAT_COMPACT_QUADS_CLAMPED = new AtomicLong();
    private static final AtomicLong STAT_LIGHT_HITS = new AtomicLong();
    private static final AtomicLong STAT_LIGHT_MISSES = new AtomicLong();
    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean();

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            VH_VIS_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "visibleSectionsEpoch", long.class);
            VH_MESH_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "meshUploadEpoch", long.class);
            VH_DIRTY_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "dirtyMutationEpoch", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
        if (STATS_ENABLED) {
            Thread hook = new Thread(RenderpearlTerrainAccel::printStatsOnce, "marrow-terrain-accel-stats");
            Runtime.getRuntime().addShutdownHook(hook);
        }
    }

    private RenderpearlTerrainAccel() {}

    private static Set<String> parseDisabled(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> set = new HashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return Set.copyOf(set);
    }

    /** Returns {@code true} when the named ablation key is listed in {@code -Dmarrow.accel.disable}. */
    public static boolean isDisabled(String key) {
        return key != null && DISABLED.contains(key.toLowerCase(Locale.ROOT));
    }

    /** Updates {@link #terrainRebuildEnabled} and {@link #terrainDrawEnabled} from a Marrow hook mask. */
    public static void syncFromHooksMask(long activeHooksMask) {
        terrainRebuildEnabled = FORCE_ENABLED || (activeHooksMask & HostAbi.HOOK_TERRAIN_REBUILD) != 0L;
        terrainDrawEnabled = FORCE_ENABLED || (activeHooksMask & HostAbi.HOOK_TERRAIN_DRAW) != 0L;
    }

    /** Returns an unmodifiable snapshot of animated sprites referenced by visible terrain sections. */
    public static Set<SpriteContents> getVisibleAnimatedSprites() {
        return visibleAnimatedSpriteSet;
    }

    /** Atomically increments {@link #visibleSectionsEpoch}. */
    public static void bumpVisibleSectionsEpoch() {
        VH_VIS_EPOCH.getAndAdd(1L);
    }

    /** Atomically increments {@link #meshUploadEpoch}. */
    public static void bumpMeshUploadEpoch() {
        VH_MESH_EPOCH.getAndAdd(1L);
    }

    /** Atomically increments {@link #dirtyMutationEpoch}. */
    public static void bumpDirtyMutationEpoch() {
        VH_DIRTY_EPOCH.getAndAdd(1L);
    }

    /** Invalidates cached draw lists and dirty-scan state on level/geometry reset. */
    public static void onLevelReset() {
        bumpVisibleSectionsEpoch();
        bumpMeshUploadEpoch();
        bumpDirtyMutationEpoch();
        DRAW.invalidateCache();
        clearDeferredDirty();
        lastDirtyTracker = null;
        lastDirtyEpoch = -1L;
        lastDirtyVisEpoch = -1L;
        lastResortVisEpoch = -1L;
        lastResortMeshEpoch = -1L;
        resortVisitedSinceChange = 0;
        visibleAnimatedSpriteSet = Set.of();
        visibleAnimatedSprites = new Object[0];
        visibleAnimatedSpritesEpoch = 0L;
        AnimatedSpriteAccel.updateVisibleTerrainSprites(null, 0L);
        RenderpearlFrameAccel.clearMovingBlockCache();
    }

    /** Releases GPU ring buffers and prints shutdown statistics when enabled. */
    public static void onLevelRendererClose() {
        if (STATS_ENABLED) {
            printStatsOnce();
        }
        onLevelReset();
        DRAW.close();
    }

    /** Prints {@link #statsSummary()} to standard output at most once. */
    public static void printStatsOnce() {
        if (STATS_PRINTED.compareAndSet(false, true)) {
            String line = statsSummary() + System.lineSeparator();
            // Write directly to fd 1 so Log4j's shutdown hook cannot swallow stats on System.exit.
            try {
                FileOutputStream rawOut = new FileOutputStream(FileDescriptor.out);
                rawOut.write(line.getBytes(StandardCharsets.UTF_8));
                rawOut.flush();
            } catch (IOException ignored) {
                System.out.print(line);
                System.out.flush();
            }
        }
    }

    /** Returns a single-line human-readable summary of terrain acceleration counters. */
    public static String statsSummary() {
        double hitPct = statPrepareCalls > 0
            ? (100.0 * (statCacheHits + statCacheUboOnlyHits)) / statPrepareCalls : 0.0;
        double quadCullPct = statQuadsTotal > 0
            ? (100.0 * statQuadsBucketCulled) / statQuadsTotal : 0.0;
        double lastQuadCullPct = statLastQuadsTotal > 0
            ? (100.0 * statLastQuadsCulled) / statLastQuadsTotal : 0.0;
        double avgRebuildUs = statRebuilds > 0
            ? (statRebuildNanos / 1000.0) / statRebuilds : 0.0;
        double avgCpuUs = statRebuilds > 0
            ? (statRebuildCpuNanos / 1000.0) / statRebuilds : 0.0;
        double avgUpUs = statRebuilds > 0
            ? (statRebuildUploadNanos / 1000.0) / statRebuilds : 0.0;
        long lHits = STAT_LIGHT_HITS.get();
        long lMiss = STAT_LIGHT_MISSES.get();
        double lightHitPct = (lHits + lMiss) > 0 ? (100.0 * lHits) / (lHits + lMiss) : 0.0;
        return String.format(
            Locale.ROOT,
            "[MarrowTerrainAccel] rebuild=%s draw=%s compactQuad=%s shaders(vsh=%s,fsh=%s,samp=%s,earlyZ=%d) "
                + "prepare=%d hits=%d uboHits=%d fadeUpdates=%d rebuilds=%d fadeRebuilds=%d (hit=%.1f%%, avgRebuild=%.1fus cpu=%.1fus up=%.1fus) "
                + "sec(vis=%d,nonEmpty=%d,frustumCulled=%d,fogCulled=%d,hookCulled=%d,drawn=%d) "
                + "quads(total=%d,drawn=%d,bucketCulled=%d,%.1f%%) cmds=%d groups=%d "
                + "last(vis=%d,frustum=%d,fog=%d,quads=%d,culled=%d/%.1f%%,cmds=%d,groups=%d) "
                + "uploads(skip=%d,run=%d) dirtyScan(skip=%d,def=%d,full=%d) resort(skip=%d,run=%d) "
                + "compile(sec=%d,bucketed=%d,compactQuads=%d,clamped=%d,lightHit=%.1f%%) "
                + "heaps(v=%dMiB,i=%dMiB,stg=%dMiB) animSprites=%d disabled=%s",
            terrainRebuildEnabled, terrainDrawEnabled, TerrainShaderAccel.compactQuadActive,
            TerrainShaderAccel.vshPatched, TerrainShaderAccel.fshPatched,
            TerrainShaderAccel.samplingPatched, TerrainShaderAccel.earlyZInjectedCount,
            statPrepareCalls, statCacheHits, statCacheUboOnlyHits, statFadeUpdates, statRebuilds, statFadeRebuilds, hitPct, avgRebuildUs, avgCpuUs, avgUpUs,
            statSectionsVisited, statSectionsNonEmpty, statSectionsFrustumCulled,
            statSectionsFogCulled, statSectionsHookCulled, statSectionsDrawn,
            statQuadsTotal, statQuadsDrawn, statQuadsBucketCulled, quadCullPct,
            statIndirectCmds, statDrawGroups,
            statLastVisSections, statLastFrustumCulled, statLastFogCulled,
            statLastQuadsTotal, statLastQuadsCulled, lastQuadCullPct,
            statLastIndirectCmds, statLastDrawGroups,
            statUploadsSkipped, statUploadsRun,
            statDirtyScansSkipped, statDirtyScansDeferredOnly, statDirtyScansFull,
            statResortsSkipped, statResortsRun,
            STAT_SECTIONS_COMPILED.get(), STAT_LAYERS_BUCKETED.get(),
            STAT_COMPACT_QUADS_WRITTEN.get(), STAT_COMPACT_QUADS_CLAMPED.get(), lightHitPct,
            statLastVertexHeapBytes >>> 20, statLastIndexHeapBytes >>> 20, statLastStagingBytes >>> 20,
            Math.max(visibleAnimatedSprites.length, statPeakAnimSprites), DISABLED
        );
    }

    // -------------------------------------------------------------------------
    // 1. Right-sized UberGpuBuffer / StagingBuffer & empty-upload early-out
    // -------------------------------------------------------------------------

    private static int heapSizingTier() {
        if (DISABLE_HEAP_SIZE
            || (!terrainRebuildEnabled && !RenderAccelState.isEarlyHookRequested(HostAbi.HOOK_TERRAIN_REBUILD))) {
            return HEAP_TIER_OFF;
        }
        if (Runtime.getRuntime().maxMemory() <= LOW_MEM_THRESHOLD_BYTES) {
            return HEAP_TIER_LOW_MEM;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null) {
            return HEAP_TIER_OFF;
        }
        int rd = Math.max(mc.options.renderDistance().get(), mc.options.getEffectiveRenderDistance());
        return rd <= 12 ? HEAP_TIER_COMPACT : HEAP_TIER_LARGE;
    }

    /** Hook redirecting {@code StagingBuffer.create} in {@code SectionRenderDispatcher.<init>}. */
    public static StagingBuffer createStagingBuffer(String name, GpuDevice device, int requestedBytes) {
        int size = switch (heapSizingTier()) {
            case HEAP_TIER_LOW_MEM -> Math.min(requestedBytes, COMPACT_STAGING_LOW_MEM_BYTES);
            case HEAP_TIER_COMPACT -> Math.min(requestedBytes, COMPACT_STAGING_BYTES);
            case HEAP_TIER_LARGE -> Math.min(requestedBytes, LARGE_STAGING_BYTES);
            default -> requestedBytes;
        };
        statLastStagingBytes = size;
        return StagingBuffer.create(name, device, size);
    }

    /** Hook adjusting the per-layer vertex {@code UberGpuBuffer} heap size. */
    public static int adjustVertexHeapSize(int requestedBytes, ChunkSectionLayer layer) {
        boolean solid = layer == ChunkSectionLayer.SOLID;
        int size = switch (heapSizingTier()) {
            case HEAP_TIER_LOW_MEM, HEAP_TIER_COMPACT ->
                Math.min(requestedBytes, solid ? COMPACT_VERTEX_SOLID_BYTES : COMPACT_VERTEX_OTHER_BYTES);
            case HEAP_TIER_LARGE ->
                Math.min(requestedBytes, solid ? LARGE_VERTEX_SOLID_BYTES : LARGE_VERTEX_OTHER_BYTES);
            default -> requestedBytes;
        };
        if (solid) {
            statLastVertexHeapBytes = size;
        }
        return size;
    }

    /** Hook adjusting the per-layer index {@code UberGpuBuffer} heap size. */
    public static int adjustIndexHeapSize(int requestedBytes, ChunkSectionLayer layer) {
        int size = switch (heapSizingTier()) {
            case HEAP_TIER_LOW_MEM, HEAP_TIER_COMPACT -> Math.min(requestedBytes, COMPACT_INDEX_HEAP_BYTES);
            case HEAP_TIER_LARGE -> Math.min(requestedBytes, LARGE_INDEX_HEAP_BYTES);
            default -> requestedBytes;
        };
        if (layer == ChunkSectionLayer.TRANSLUCENT) {
            statLastIndexHeapBytes = size;
        }
        return size;
    }

    /** Hook registering a dispatcher's 6 {@code UberGpuBuffer} instances for O(1) access. */
    public static void registerUberBuffers(
        SectionRenderDispatcher dispatcher,
        ChunkSectionLayer layer,
        UberGpuBuffer<SectionMesh> vertexBuffer,
        UberGpuBuffer<SectionMesh> indexBuffer
    ) {
        if (!(dispatcher instanceof MetaHolder holder) || layer == null) {
            return;
        }
        DispatcherMeta dm = (DispatcherMeta) holder.marrow$getMeta();
        if (dm == null) {
            dm = new DispatcherMeta();
            holder.marrow$setMeta(dm);
        }
        int ord = layer.ordinal();
        if (ord < 0 || ord >= LAYER_COUNT) {
            return;
        }
        dm.vertexBufs[ord] = vertexBuffer;
        dm.indexBufs[ord] = indexBuffer;
        if (vertexBuffer instanceof UberTagHolder vt) {
            vt.marrow$setTag(1 + ord * 2);
            dm.vertexTags[ord] = vt;
        }
        if (indexBuffer instanceof UberTagHolder it) {
            it.marrow$setTag(2 + ord * 2);
            dm.indexTags[ord] = it;
        }
    }

    /** Hook at the head of {@code SectionRenderDispatcher.uploadTerrainBuffersToGpu}. */
    public static boolean shouldSkipUpload(SectionRenderDispatcher dispatcher) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE) {
            return false;
        }
        if (!(dispatcher instanceof MetaHolder holder)) {
            return false;
        }
        DispatcherMeta dm = (DispatcherMeta) holder.marrow$getMeta();
        if (dm == null) {
            return false;
        }
        for (int i = 0; i < LAYER_COUNT; i++) {
            UberTagHolder vt = dm.vertexTags[i];
            UberTagHolder it = dm.indexTags[i];
            if (vt == null || it == null || vt.marrow$isDirty() || it.marrow$isDirty()) {
                statUploadsRun++;
                return false;
            }
        }
        statUploadsSkipped++;
        return true;
    }

    /** Hook at the head of {@code SectionRenderDispatcher.dispose}. */
    public static void onDispatcherDispose(SectionRenderDispatcher dispatcher) {
        bumpMeshUploadEpoch();
        DRAW.invalidateCache();
    }

    // -------------------------------------------------------------------------
    // 2. CompiledSectionMesh flat metadata & UberGpuBuffer sync
    // -------------------------------------------------------------------------

    /** Hook at the tail of {@code CompiledSectionMesh.<init>}. */
    public static void onCompiledSectionMeshInit(
        CompiledSectionMesh mesh,
        SectionCompiler.Results results
    ) {
        if (!terrainRebuildEnabled && !terrainDrawEnabled) {
            return;
        }
        if (!(mesh instanceof MetaHolder holder) || results == null) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        boolean hasCtx = ctx.finishedResults == results;
        if (hasCtx) {
            ctx.finishedResults = null;
        }
        Map<ChunkSectionLayer, MeshData> rendered = results.renderedLayers;
        if (rendered.isEmpty()) {
            if (hasCtx) {
                ctx.clearOutputs();
            }
            return;
        }
        MeshMeta meta = new MeshMeta();
        if (hasCtx && ctx.hasBounds) {
            meta.minX = ctx.minX - BOUNDS_PAD;
            meta.minY = ctx.minY - BOUNDS_PAD;
            meta.minZ = ctx.minZ - BOUNDS_PAD;
            meta.maxX = ctx.maxX + BOUNDS_PAD;
            meta.maxY = ctx.maxY + BOUNDS_PAD;
            meta.maxZ = ctx.maxZ + BOUNDS_PAD;
        } else {
            meta.minX = -2.0f;
            meta.minY = -2.0f;
            meta.minZ = -2.0f;
            meta.maxX = 18.0f;
            meta.maxY = 18.0f;
            meta.maxZ = 18.0f;
        }
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            MeshData md = rendered.get(LAYERS[ord]);
            if (md == null) {
                continue;
            }
            MeshData.DrawState ds = md.drawState();
            int indexCount = ds.indexCount();
            boolean customIdx = md.indexBuffer() != null;
            BucketData bd = hasCtx ? ctx.layerBuckets[ord] : null;
            LayerMeta lm = new LayerMeta(indexCount, ds.indexType(), customIdx, bd);
            meta.setLayer(ord, lm);
        }
        if (hasCtx && !ctx.animatedSprites.isEmpty()) {
            meta.animatedSprites = ctx.animatedSprites.toArray(new SpriteContents[0]);
        }
        if (hasCtx) {
            ctx.clearOutputs();
        }
        holder.marrow$setMeta(meta);
    }

    /** Hook at the head of {@code CompiledSectionMesh.close}. */
    public static void onCompiledSectionMeshClose(CompiledSectionMesh mesh) {
        if (mesh instanceof MetaHolder holder) {
            MeshMeta meta = (MeshMeta) holder.marrow$getMeta();
            if (meta != null) {
                meta.clear();
                holder.marrow$setMeta(null);
            }
        }
        bumpMeshUploadEpoch();
    }

    /**
     * Hook at the head of {@code RenderSection.vertexBufferUploadCallback} and
     * {@code indexBufferUploadCallback} (called under {@code copyLock} after
     * {@code UberGpuBuffer.allocationMap.put}).
     */
    public static void onLayerBufferUploaded(
        SectionRenderDispatcher dispatcher,
        CompiledSectionMesh mesh,
        ChunkSectionLayer layer,
        boolean isIndex
    ) {
        if (mesh instanceof MetaHolder mh && layer != null) {
            MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
            if (meta != null && dispatcher instanceof MetaHolder dh) {
                int ord = layer.ordinal();
                LayerMeta lm = meta.getLayer(ord);
                DispatcherMeta dm = (DispatcherMeta) dh.marrow$getMeta();
                if (lm != null && dm != null) {
                    if (!isIndex) {
                        UberGpuBuffer<SectionMesh> vb = dm.vertexBufs[ord];
                        if (vb != null) {
                            TlsfAllocator.Allocation alloc = vb.getAllocation(mesh);
                            if (alloc != null) {
                                long off = alloc.getOffsetFromHeap();
                                lm.vertexBuffer = vb.getGpuBuffer(alloc);
                                lm.vertexTexelOffset = (int) (off >>> 4);
                                lm.bakedTexelOffset = (int) ((off + (long) lm.faceCount * FACE_BYTES) >>> 4);
                            } else {
                                lm.vertexBuffer = null;
                            }
                        }
                    } else {
                        UberGpuBuffer<SectionMesh> ib = dm.indexBufs[ord];
                        if (ib != null) {
                            TlsfAllocator.Allocation alloc = ib.getAllocation(mesh);
                            if (alloc != null && lm.indexType != null) {
                                long off = alloc.getOffsetFromHeap();
                                lm.indexBuffer = ib.getGpuBuffer(alloc);
                                lm.firstIndex = (int) (off / lm.indexType.bytes);
                            } else {
                                lm.indexBuffer = null;
                            }
                        }
                    }
                    lm.updateReady();
                }
            }
        }
        bumpMeshUploadEpoch();
    }

    /** Hook at the head of {@code UberGpuBuffer.freeAllocation} (called under {@code copyLock}). */
    public static void onUberFree(int tag, Object key) {
        if (tag > 0 && key instanceof CompiledSectionMesh && key instanceof MetaHolder mh) {
            MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
            if (meta != null) {
                int idx = tag - 1;
                int ord = idx >>> 1;
                boolean isIndex = (idx & 1) != 0;
                LayerMeta lm = meta.getLayer(ord);
                if (lm != null) {
                    if (isIndex) {
                        lm.indexBuffer = null;
                        lm.firstIndex = 0;
                    } else {
                        lm.vertexBuffer = null;
                        lm.vertexTexelOffset = 0;
                        lm.bakedTexelOffset = 0;
                    }
                    lm.ready = false;
                }
                bumpMeshUploadEpoch();
            }
        }
    }

    /** Lazily populates {@link MeshMeta} for a mesh compiled before {@link #terrainDrawEnabled} turned on. */
    private static MeshMeta getOrInitMeshMeta(
        SectionRenderDispatcher dispatcher,
        CompiledSectionMesh mesh
    ) {
        if (!(mesh instanceof MetaHolder mh)) {
            return null;
        }
        MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
        if (meta != null) {
            return meta;
        }
        if (!mesh.hasRenderableLayers()) {
            return null;
        }
        meta = new MeshMeta();
        meta.minX = -2.0f;
        meta.minY = -2.0f;
        meta.minZ = -2.0f;
        meta.maxX = 18.0f;
        meta.maxY = 18.0f;
        meta.maxZ = 18.0f;
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            ChunkSectionLayer layer = LAYERS[ord];
            SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
            if (draw == null) {
                continue;
            }
            LayerMeta lm = new LayerMeta(draw.indexCount(), draw.indexType(), draw.hasCustomIndexBuffer(), null);
            SectionRenderDispatcher.RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (slice != null) {
                long vOff = slice.vertexBufferOffset();
                lm.vertexBuffer = slice.vertexBuffer();
                lm.vertexTexelOffset = (int) (vOff >>> 4);
                lm.bakedTexelOffset = (int) ((vOff + (long) lm.faceCount * FACE_BYTES) >>> 4);
                if (lm.hasCustomIndexBuffer && slice.indexBuffer() != null && lm.indexType != null) {
                    lm.indexBuffer = slice.indexBuffer();
                    lm.firstIndex = (int) (slice.indexBufferOffset() / lm.indexType.bytes);
                }
                lm.updateReady();
            }
            meta.setLayer(ord, lm);
        }
        mh.marrow$setMeta(meta);
        return meta;
    }

    // -------------------------------------------------------------------------
    // 3. Zero-alloc, cached prepareChunkRendersIndirect
    // -------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private static GpuTextureView getBlockAtlasView(TextureManager textureManager) {
        return textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
    }

    /**
     * Hook at the head of {@code LevelRenderer.prepareChunkRendersIndirect}.
     * Returns {@code null} to fall back to vanilla when {@link #terrainDrawEnabled} is {@code false}.
     */
    public static ChunkSectionsToRender prepareChunkRendersIndirect(
        LevelRenderer levelRenderer,
        Matrix4fc modelView,
        boolean sortTranslucent,
        TextureManager textureManager,
        LevelRenderState levelRenderState,
        OptionsRenderState optionsRenderState
    ) {
        if (!terrainDrawEnabled) {
            return null;
        }
        statPrepareCalls++;
        DrawState st = DRAW;
        st.reapRetired();

        GpuTextureView atlasView = getBlockAtlasView(textureManager);
        int texW = atlasView.getWidth(0);
        int texH = atlasView.getHeight(0);

        CameraRenderState cam = levelRenderState.cameraRenderState;
        Vec3 camPos = cam != null && cam.pos != null ? cam.pos : Vec3.ZERO;
        double camX = camPos.x;
        double camY = camPos.y;
        double camZ = camPos.z;

        long fadeDurationMs = Util.toMillis(optionsRenderState.chunkSectionFadeInTime);
        long nowMs = fadeDurationMs > 0L ? Util.getMillis() : 0L;

        boolean useFrustum = !DISABLE_FRUSTUM_TIGHT && cam != null && !cam.isFrustumCaptured
            && cam.projectionMatrix != null;
        boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        if (useFrustum || sectionCullHook != null) {
            computeEffectiveMvp(st.scratchProj, st.scratchMvp, cam, levelRenderState.playerRenderState,
                optionsRenderState, modelView);
        }

        float bucketEps = BASE_BUCKET_EPS;
        if (optionsRenderState.bobView && cam != null && cam.entityRenderState != null
            && cam.entityRenderState.isPlayer) {
            float bob = Math.abs(cam.entityRenderState.bob);
            if (bob > 0.0f) {
                bucketEps += 1.2f * bob;
            }
        }

        // Exact fog-end culling is 100% pixel-identical to blitSky when improvedFog is active and !OIT.
        FogData fog = cam != null ? cam.fogData : null;
        boolean useFogCull = !DISABLE_FOG_CULL && optionsRenderState.improvedFog && sortTranslucent && fog != null;
        float fogRdEnd = Float.POSITIVE_INFINITY;
        float fogEnvEnd = Float.POSITIVE_INFINITY;
        boolean cloudsActive = false;
        float cloudHeight = 0.0f;
        float cloudCullDist = 0.0f;
        if (useFogCull) {
            if (fog.renderDistanceEnd > 0.0f && fog.renderDistanceEnd < 1.0e6f) {
                fogRdEnd = Math.max(fog.renderDistanceStart, fog.renderDistanceEnd) + 1.0f;
            }
            if (fog.environmentalEnd > 0.0f && fog.environmentalEnd < 1.0e6f) {
                fogEnvEnd = Math.max(fog.environmentalStart, fog.environmentalEnd) + 1.0f;
            }
            if (Float.isInfinite(fogRdEnd) && Float.isInfinite(fogEnvEnd)) {
                useFogCull = false;
            } else {
                cloudsActive = optionsRenderState.cloudStatus != CloudStatus.OFF
                    && ARGB.alpha(levelRenderState.cloudColor) > 0;
                if (cloudsActive) {
                    cloudHeight = levelRenderState.cloudHeight;
                    cloudCullDist = Math.max(fog.cloudEnd, optionsRenderState.cloudRange * 16.0f) + 16.0f;
                }
            }
        }

        SectionRenderDispatcher dispatcher = levelRenderer.sectionRenderDispatcher();
        long visEpoch = visibleSectionsEpoch;
        long meshEpoch = meshUploadEpoch;

        // O(1) cache-hit check.
        if (!DISABLE_TERRAIN_CACHE && st.cacheValid
            && st.cachedDispatcher == dispatcher
            && st.cachedVisEpoch == visEpoch
            && st.cachedMeshEpoch == meshEpoch
            && st.cachedSortTranslucent == sortTranslucent
            && st.cachedFadeDurationMs == fadeDurationMs
            && (!st.cachedAnyFading || nowMs == st.cachedFadeNowMs
                || (!DISABLE_FADE_FAST && nowMs > st.cachedFadeNowMs))
            && st.cachedUseFrustum == useFrustum
            && st.cachedZZeroToOne == zZeroToOne
            && st.cachedUseFogCull == useFogCull
            && (!useFogCull || (st.cachedFogRdEnd == fogRdEnd
                && st.cachedFogEnvEnd == fogEnvEnd
                && st.cachedCloudsActive == cloudsActive
                && (!cloudsActive || (st.cachedCloudHeight == cloudHeight
                    && st.cachedCloudCullDist == cloudCullDist))))
            && bucketEps <= st.cachedBucketEps
            && st.cachedCullHook == sectionCullHook
            && (!useFrustum || matrixEquals(st.scratchMvp, st.cachedMvp))
            && st.isCameraValid(camX, camY, camZ)) {

            if (st.cachedAnyFading && nowMs != st.cachedFadeNowMs) {
                return updateFadeOnly(st, modelView, texW, texH, nowMs, fadeDurationMs);
            }
            if (st.cachedMaxIndices > 0) {
                RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.cachedMaxIndices);
            }
            if (st.cachedTexW == texW && st.cachedTexH == texH && matrixEquals(modelView, st.cachedModelView)) {
                statCacheHits++;
                return st.cachedResult;
            }
            // Only the 72 B TerrainUniform changed (e.g. rotation with frustum_tight disabled).
            GpuBufferSlice uboSlice = st.writeTerrainUbo(modelView, texW, texH);
            st.cachedModelView.set(modelView);
            st.cachedTexW = texW;
            st.cachedTexH = texH;
            st.cachedResult = new ChunkSectionsToRender.DrawIndirect(
                uboSlice, st.cachedDrawMap, st.cachedMaxIndices, st.cachedSectionInfoSlice
            );
            statCacheUboOnlyHits++;
            return st.cachedResult;
        }

        return rebuildDrawLists(
            levelRenderer, dispatcher, modelView, sortTranslucent, texW, texH,
            camX, camY, camZ, nowMs, fadeDurationMs,
            useFrustum, zZeroToOne, bucketEps,
            useFogCull, fogRdEnd, fogEnvEnd, cloudsActive, cloudHeight, cloudCullDist
        );
    }

    /**
     * Fade-only fast path: updates only the 4-byte {@code ChunkVisibility} float of still-fading
     * sections in {@code st.infoInts} and re-uploads the cached {@code ChunkSectionInfo} and
     * identical {@code IndexedDraw} arrays into the next {@code drawDataRing} slot, skipping
     * section culling, sorting, and draw-command construction.
     */
    private static ChunkSectionsToRender updateFadeOnly(
        DrawState st,
        Matrix4fc modelView,
        int texW,
        int texH,
        long nowMs,
        long fadeDurationMs
    ) {
        int fc = st.fadeCount;
        int keep = 0;
        boolean changed = false;
        for (int i = 0; i < fc; i++) {
            SectionRenderDispatcher.RenderSection sec = st.fadeSecs[i];
            int infoIdx = st.fadeInfoIdx[i];
            float vis = sec != null ? sec.getVisibility(nowMs, fadeDurationMs) : 1.0f;
            int bits = Float.floatToRawIntBits(vis);
            int slot = infoIdx * 6 + 3;
            if (st.infoInts[slot] != bits) {
                st.infoInts[slot] = bits;
                changed = true;
            }
            if (vis < 1.0f && sec != null) {
                st.fadeSecs[keep] = sec;
                st.fadeInfoIdx[keep] = infoIdx;
                keep++;
            }
        }
        if (keep < fc) {
            Arrays.fill(st.fadeSecs, keep, fc, null);
        }
        st.fadeCount = keep;
        st.cachedAnyFading = keep > 0;
        st.cachedFadeNowMs = nowMs;

        if (st.cachedMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.cachedMaxIndices);
        }

        boolean uboSame = st.cachedUboSlice != null && st.cachedTexW == texW && st.cachedTexH == texH
            && matrixEquals(modelView, st.cachedModelView);
        if (!changed && uboSame) {
            statFadeUpdates++;
            return st.cachedResult;
        }

        if (changed) {
            int infoBytes = st.cachedInfoBytes;
            int indirectBaseOffset = st.cachedIndirectBaseOffset;
            int totalCmds = st.cachedTotalCmds;
            GpuBuffer drawDataBuf = st.uploadDrawData(infoBytes, indirectBaseOffset, totalCmds);
            st.cachedSectionInfoSlice = (drawDataBuf != null && infoBytes > 0)
                ? drawDataBuf.slice(0L, infoBytes) : null;
            if (totalCmds > 0 && drawDataBuf != null && st.cachedDrawMap != null) {
                EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> nextMap =
                    new EnumMap<>(ChunkSectionLayer.class);
                for (int ord = 0; ord < LAYER_COUNT; ord++) {
                    ChunkSectionLayer layer = LAYERS[ord];
                    List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect> prevList = st.cachedDrawMap.get(layer);
                    if (prevList == null || prevList.isEmpty()) {
                        nextMap.put(layer, List.of());
                        continue;
                    }
                    int n = prevList.size();
                    List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect> nextList = new ArrayList<>(n);
                    for (int g = 0; g < n; g++) {
                        ChunkSectionsToRender.GpuMultiDrawIndexedIndirect prev = prevList.get(g);
                        GpuBufferSlice oldInd = prev.indirectCommandBuffer();
                        nextList.add(new ChunkSectionsToRender.GpuMultiDrawIndexedIndirect(
                            prev.vertexBuffer(),
                            prev.indexBuffer(),
                            prev.indexType(),
                            drawDataBuf.slice(oldInd.offset(), oldInd.length()),
                            prev.drawCount()
                        ));
                    }
                    nextMap.put(layer, nextList);
                }
                st.cachedDrawMap = nextMap;
            }
        }

        GpuBufferSlice uboSlice;
        if (uboSame) {
            uboSlice = st.cachedUboSlice;
        } else {
            uboSlice = st.writeTerrainUbo(modelView, texW, texH);
            st.cachedModelView.set(modelView);
            st.cachedTexW = texW;
            st.cachedTexH = texH;
        }
        st.cachedResult = new ChunkSectionsToRender.DrawIndirect(
            uboSlice, st.cachedDrawMap, st.cachedMaxIndices, st.cachedSectionInfoSlice
        );
        statFadeUpdates++;
        return st.cachedResult;
    }

    /**
     * Self-contained, zero-per-section-allocation draw-list rebuild entry point.
     * Exposed as {@code public} for direct {@link HostAbi#HOOK_TERRAIN_DRAW} integration.
     */
    public static ChunkSectionsToRender rebuildDrawLists(
        LevelRenderer levelRenderer,
        SectionRenderDispatcher dispatcher,
        Matrix4fc modelView,
        boolean sortTranslucent,
        int texW,
        int texH,
        double camX,
        double camY,
        double camZ,
        long nowMs,
        long fadeDurationMs,
        boolean useFrustum,
        boolean zZeroToOne,
        float bucketEps,
        boolean useFogCull,
        float fogRdEnd,
        float fogEnvEnd,
        boolean cloudsActive,
        float cloudHeight,
        float cloudCullDist
    ) {
        long t0 = STATS_ENABLED ? System.nanoTime() : 0L;
        DrawState st = DRAW;
        st.resetGroups();
        st.clearFading();
        st.infoCount = 0;
        st.animScratch.clear();

        if (useFrustum || sectionCullHook != null) {
            extractFrustumPlanes(st.scratchMvp, zZeroToOne, st.frustumPlanes);
        }

        double validMinX = Double.NEGATIVE_INFINITY;
        double validMaxX = Double.POSITIVE_INFINITY;
        double validMinY = Double.NEGATIVE_INFINITY;
        double validMaxY = Double.POSITIVE_INFINITY;
        double validMinZ = Double.NEGATIVE_INFINITY;
        double validMaxZ = Double.POSITIVE_INFINITY;
        double minCullSlack = Double.POSITIVE_INFINITY;

        boolean anyFading = false;
        int maxIndices = 0;
        long visEpoch = visibleSectionsEpoch;
        long meshEpoch = meshUploadEpoch;

        int visited = 0;
        int nonEmpty = 0;
        int frustumCulled = 0;
        int fogCulled = 0;
        int hookCulled = 0;
        int sectionsDrawn = 0;
        long quadsTotal = 0L;
        long quadsDrawn = 0L;
        long quadsCulled = 0L;

        float fogRdEndSq = Float.isInfinite(fogRdEnd) ? Float.POSITIVE_INFINITY : fogRdEnd * fogRdEnd;
        float fogEnvEndSq = Float.isInfinite(fogEnvEnd) ? Float.POSITIVE_INFINITY : fogEnvEnd * fogEnvEnd;
        boolean doBuckets = !DISABLE_FACE_BUCKETS;
        boolean doFtb = !DISABLE_FTB_SORT;
        SectionCullHook hook = sectionCullHook;

        if (dispatcher != null) {
            dispatcher.lock();
            try {
                // Read epochs under copyLock so concurrent worker updates after unlock invalidate next frame.
                visEpoch = visibleSectionsEpoch;
                meshEpoch = meshUploadEpoch;

                ObjectArrayList<SectionRenderDispatcher.RenderSection> visList = levelRenderer.visibleSections();
                int visSize = visList.size();
                Object[] visElems = visList.elements();
                visited = visSize;
                st.ensureCandidateCapacity(visSize);

                int candCount = 0;
                int transCount = 0;
                float[] planes = st.frustumPlanes;
                double cloudBottom = cloudHeight - 1.0;

                for (int i = 0; i < visSize; i++) {
                    SectionRenderDispatcher.RenderSection sec =
                        (SectionRenderDispatcher.RenderSection) visElems[i];
                    SectionMesh rawMesh = sec.getSectionMesh();
                    if (!(rawMesh instanceof CompiledSectionMesh csm)) {
                        continue;
                    }
                    MeshMeta meta = getOrInitMeshMeta(dispatcher, csm);
                    if (meta == null || meta.layerMask == 0) {
                        continue;
                    }
                    nonEmpty++;

                    BlockPos origin = sec.getRenderOrigin();
                    int ox = origin.getX();
                    int oy = origin.getY();
                    int oz = origin.getZ();

                    float relX = (float) (ox - camX);
                    float relY = (float) (oy - camY);
                    float relZ = (float) (oz - camZ);
                    float bMinX = relX + meta.minX;
                    float bMinY = relY + meta.minY;
                    float bMinZ = relZ + meta.minZ;
                    float bMaxX = relX + meta.maxX;
                    float bMaxY = relY + meta.maxY;
                    float bMaxZ = relZ + meta.maxZ;

                    if (useFrustum) {
                        float outsideDist = frustumOutsideDistance(planes, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ);
                        if (outsideDist > 0.0f) {
                            frustumCulled++;
                            if (outsideDist < minCullSlack) {
                                minCullSlack = outsideDist;
                            }
                            continue;
                        }
                    }

                    if (useFogCull) {
                        float dx = bMinX > 0.0f ? bMinX : (bMaxX < 0.0f ? -bMaxX : 0.0f);
                        float dy = bMinY > 0.0f ? bMinY : (bMaxY < 0.0f ? -bMaxY : 0.0f);
                        float dz = bMinZ > 0.0f ? bMinZ : (bMaxZ < 0.0f ? -bMaxZ : 0.0f);
                        float distXZSq = dx * dx + dz * dz;
                        boolean cylFogged = distXZSq >= fogRdEndSq || dy >= fogRdEnd;
                        boolean sphFogged = !cylFogged && (distXZSq + dy * dy) >= fogEnvEndSq;
                        if (cylFogged || sphFogged) {
                            boolean cloudSafe = true;
                            boolean usedCloudRay = false;
                            if (cloudsActive) {
                                double secMaxY = oy + meta.maxY;
                                if (camY < cloudBottom && secMaxY <= camY) {
                                    usedCloudRay = true;
                                } else {
                                    float distXZ = (float) Math.sqrt(distXZSq);
                                    if (distXZ >= cloudCullDist) {
                                        usedCloudRay = true;
                                    } else if (camY < cloudBottom && secMaxY < cloudBottom
                                        && distXZ * (cloudBottom - camY) >= cloudCullDist * (secMaxY - camY)) {
                                        usedCloudRay = true;
                                    } else {
                                        cloudSafe = false;
                                    }
                                }
                            }
                            if (cloudSafe) {
                                fogCulled++;
                                if (usedCloudRay) {
                                    minCullSlack = 0.0;
                                } else {
                                    float slack;
                                    if (cylFogged) {
                                        float cyl = Math.max((float) Math.sqrt(distXZSq), dy);
                                        slack = Math.max(0.0f, cyl - fogRdEnd);
                                    } else {
                                        float sph = (float) Math.sqrt(distXZSq + dy * dy);
                                        slack = Math.max(0.0f, sph - fogEnvEnd);
                                    }
                                    if (slack < minCullSlack) {
                                        minCullSlack = slack;
                                    }
                                }
                                continue;
                            }
                        }
                    }

                    float vis = fadeDurationMs > 0L ? sec.getVisibility(nowMs, fadeDurationMs) : 1.0f;
                    if (vis < 1.0f) {
                        anyFading = true;
                    }

                    int ci = candCount++;
                    st.candMeta[ci] = meta;
                    st.candSec[ci] = vis < 1.0f ? sec : null;
                    st.candOx[ci] = ox;
                    st.candOy[ci] = oy;
                    st.candOz[ci] = oz;
                    st.candVis[ci] = vis;

                    if (doFtb && (meta.layerMask & 0x3) != 0) {
                        float cx = relX + 8.0f;
                        float cy = relY + 8.0f;
                        float cz = relZ + 8.0f;
                        float distSq = cx * cx + cy * cy + cz * cz;
                        if (!(distSq >= 0.0f)) {
                            distSq = 0.0f;
                        }
                        st.opaqueSortKeys[st.opaqueCount++] =
                            ((long) Float.floatToRawIntBits(distSq) << 32) | (ci & 0xFFFFFFFFL);
                    } else if ((meta.layerMask & 0x3) != 0) {
                        st.opaqueSortKeys[st.opaqueCount++] = ci & 0xFFFFFFFFL;
                    }

                    if ((meta.layerMask & 0x4) != 0) {
                        st.transIndices[transCount++] = ci;
                    }
                }

                // Optional native batch cull hook (HOOK_TERRAIN_DRAW).
                boolean hasHookMask = false;
                if (hook != null && candCount > 0) {
                    st.ensureHookCapacity(candCount);
                    for (int ci = 0; ci < candCount; ci++) {
                        int p = ci * 3;
                        st.hookOrigins[p] = st.candOx[ci];
                        st.hookOrigins[p + 1] = st.candOy[ci];
                        st.hookOrigins[p + 2] = st.candOz[ci];
                        st.hookKeep[ci] = 1;
                    }
                    hasHookMask = hook.cull(candCount, st.hookOrigins, planes, camX, camY, camZ, st.hookKeep);
                    if (hasHookMask) {
                        minCullSlack = 0.0;
                    }
                }

                // Collect animated sprites from surviving visible sections.
                for (int ci = 0; ci < candCount; ci++) {
                    if (hasHookMask && st.hookKeep[ci] == 0) {
                        hookCulled++;
                        continue;
                    }
                    SpriteContents[] anim = st.candMeta[ci].animatedSprites;
                    if (anim != null) {
                        for (SpriteContents sc : anim) {
                            st.animScratch.add(sc);
                        }
                    }
                }

                // Front-to-back sort for SOLID and CUTOUT (maximizes early-Z).
                int opaqueCount = st.opaqueCount;
                if (doFtb && opaqueCount > 1 && !isSorted(st.opaqueSortKeys, opaqueCount)) {
                    Arrays.sort(st.opaqueSortKeys, 0, opaqueCount);
                }

                // Emit SOLID and CUTOUT in front-to-back order.
                for (int oi = 0; oi < opaqueCount; oi++) {
                    int ci = (int) st.opaqueSortKeys[oi];
                    if (hasHookMask && st.hookKeep[ci] == 0) {
                        continue;
                    }
                    MeshMeta meta = st.candMeta[ci];
                    int ox = st.candOx[ci];
                    int oy = st.candOy[ci];
                    int oz = st.candOz[ci];
                    float vis = st.candVis[ci];
                    boolean emittedAny = false;

                    for (int ord = LAYER_SOLID; ord <= LAYER_CUTOUT; ord++) {
                        LayerMeta lm = ord == LAYER_SOLID ? meta.solid : meta.cutout;
                        if (lm == null || !lm.ready || lm.indexCount <= 0) {
                            continue;
                        }
                        int fc = lm.faceCount;
                        quadsTotal += fc;

                        BucketData bd = (doBuckets && !lm.hasCustomIndexBuffer) ? lm.buckets : null;
                        if (bd == null) {
                            int infoIdx = st.pushSectionInfo(
                                ox, oy, oz, vis, lm.vertexTexelOffset, lm.bakedTexelOffset);
                            if (vis < 1.0f) {
                                st.recordFading(infoIdx, st.candSec[ci]);
                            }
                            GroupBuilder gb = st.findOrAddGroup(
                                ord, lm.vertexBuffer,
                                lm.hasCustomIndexBuffer ? lm.indexBuffer : null,
                                lm.hasCustomIndexBuffer ? lm.indexType : null,
                                false
                            );
                            int firstIdx = lm.hasCustomIndexBuffer ? lm.firstIndex : 0;
                            gb.addCmd(lm.indexCount, 1, firstIdx, 0, infoIdx);
                            if (!lm.hasCustomIndexBuffer && lm.indexCount > maxIndices) {
                                maxIndices = lm.indexCount;
                            }
                            quadsDrawn += fc;
                            emittedAny = true;
                            continue;
                        }

                        // Compute 7-bucket visibility mask and tighten exact camera validity box.
                        int visMask = 0;
                        if (bd.c0 > 0) {
                            double t = ox + bd.maxNegX + bucketEps;
                            if (camX < t) {
                                visMask |= (1 << BUCKET_NEG_X);
                                if (t < validMaxX) {
                                    validMaxX = t;
                                }
                            } else if (t > validMinX) {
                                validMinX = t;
                            }
                        }
                        if (bd.c1 > 0) {
                            double t = ox + bd.minPosX - bucketEps;
                            if (camX > t) {
                                visMask |= (1 << BUCKET_POS_X);
                                if (t > validMinX) {
                                    validMinX = t;
                                }
                            } else if (t < validMaxX) {
                                validMaxX = t;
                            }
                        }
                        if (bd.c2 > 0) {
                            double t = oy + bd.maxNegY + bucketEps;
                            if (camY < t) {
                                visMask |= (1 << BUCKET_NEG_Y);
                                if (t < validMaxY) {
                                    validMaxY = t;
                                }
                            } else if (t > validMinY) {
                                validMinY = t;
                            }
                        }
                        if (bd.c3 > 0) {
                            double t = oy + bd.minPosY - bucketEps;
                            if (camY > t) {
                                visMask |= (1 << BUCKET_POS_Y);
                                if (t > validMinY) {
                                    validMinY = t;
                                }
                            } else if (t < validMaxY) {
                                validMaxY = t;
                            }
                        }
                        if (bd.c4 > 0) {
                            double t = oz + bd.maxNegZ + bucketEps;
                            if (camZ < t) {
                                visMask |= (1 << BUCKET_NEG_Z);
                                if (t < validMaxZ) {
                                    validMaxZ = t;
                                }
                            } else if (t > validMinZ) {
                                validMinZ = t;
                            }
                        }
                        if (bd.c5 > 0) {
                            double t = oz + bd.minPosZ - bucketEps;
                            if (camZ > t) {
                                visMask |= (1 << BUCKET_POS_Z);
                                if (t > validMinZ) {
                                    validMinZ = t;
                                }
                            } else if (t < validMaxZ) {
                                validMaxZ = t;
                            }
                        }
                        if (bd.c6 > 0) {
                            visMask |= (1 << BUCKET_UNASSIGNED);
                        }

                        if (visMask == 0) {
                            quadsCulled += fc;
                            continue;
                        }

                        int infoIdx = st.pushSectionInfo(
                            ox, oy, oz, vis, lm.vertexTexelOffset, lm.bakedTexelOffset);
                        if (vis < 1.0f) {
                            st.recordFading(infoIdx, st.candSec[ci]);
                        }
                        GroupBuilder gb = st.findOrAddGroup(ord, lm.vertexBuffer, null, null, false);

                        // Merge adjacent visible non-empty buckets in physical EMIT_ORDER.
                        int runStart = -1;
                        int runEnd = -1;
                        int layerDrawn = 0;
                        int[] pStart = bd.physStart;
                        int[] pCount = bd.physCount;
                        for (int p = 0; p < BUCKET_COUNT; p++) {
                            int b = EMIT_ORDER[p];
                            if ((visMask & (1 << b)) == 0) {
                                continue;
                            }
                            int bs = pStart[p];
                            int bc = pCount[p];
                            if (bc == 0) {
                                continue;
                            }
                            layerDrawn += bc;
                            if (runStart < 0) {
                                runStart = bs;
                                runEnd = bs + bc;
                            } else if (bs == runEnd) {
                                runEnd = bs + bc;
                            } else {
                                gb.addCmd((runEnd - runStart) * 6, 1, runStart * 6, 0, infoIdx);
                                runStart = bs;
                                runEnd = bs + bc;
                            }
                        }
                        if (runStart >= 0) {
                            int endIdx = runEnd * 6;
                            gb.addCmd((runEnd - runStart) * 6, 1, runStart * 6, 0, infoIdx);
                            if (endIdx > maxIndices) {
                                maxIndices = endIdx;
                            }
                        }
                        quadsDrawn += layerDrawn;
                        quadsCulled += (fc - layerDrawn);
                        emittedAny = true;
                    }
                    if (emittedAny) {
                        sectionsDrawn++;
                    }
                }

                // Emit TRANSLUCENT strictly back-to-front (matching vanilla's reversed visibleSections order)
                // when sortTranslucent is true; otherwise group by heap (OIT).
                for (int ti = 0; ti < transCount; ti++) {
                    int ci = st.transIndices[sortTranslucent ? (transCount - 1 - ti) : ti];
                    if (hasHookMask && st.hookKeep[ci] == 0) {
                        continue;
                    }
                    MeshMeta meta = st.candMeta[ci];
                    LayerMeta lm = meta.translucent;
                    if (lm == null || !lm.ready || lm.indexCount <= 0) {
                        continue;
                    }
                    float tVis = st.candVis[ci];
                    int infoIdx = st.pushSectionInfo(
                        st.candOx[ci], st.candOy[ci], st.candOz[ci], tVis,
                        lm.vertexTexelOffset, lm.bakedTexelOffset
                    );
                    if (tVis < 1.0f) {
                        st.recordFading(infoIdx, st.candSec[ci]);
                    }
                    GroupBuilder gb = st.findOrAddGroup(
                        LAYER_TRANSLUCENT,
                        lm.vertexBuffer,
                        lm.hasCustomIndexBuffer ? lm.indexBuffer : null,
                        lm.hasCustomIndexBuffer ? lm.indexType : null,
                        sortTranslucent
                    );
                    int firstIdx = lm.hasCustomIndexBuffer ? lm.firstIndex : 0;
                    gb.addCmd(lm.indexCount, 1, firstIdx, 0, infoIdx);
                    if (!lm.hasCustomIndexBuffer && lm.indexCount > maxIndices) {
                        maxIndices = lm.indexCount;
                    }
                    quadsTotal += lm.faceCount;
                    quadsDrawn += lm.faceCount;
                    if ((meta.layerMask & 0x3) == 0) {
                        sectionsDrawn++;
                    }
                }

                // Clear strong references to MeshMeta/RenderSection so evicted sections can be GC'd.
                Arrays.fill(st.candMeta, 0, candCount, null);
                Arrays.fill(st.candSec, 0, candCount, null);
            } finally {
                dispatcher.unlock();
            }
        }

        long tCpu = STATS_ENABLED ? System.nanoTime() : 0L;
        // Upload ChunkSectionInfo (24 B each) and IndexedDraw (20 B each) into one 3-slot fenced ring
        // so each cache miss pays only a single fence + map/unmap pair across all backends.
        int totalCmds = 0;
        int totalGroups = 0;
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            int gc = st.groupCounts[ord];
            GroupBuilder[] gs = st.groups[ord];
            for (int g = 0; g < gc; g++) {
                int cc = gs[g].cmdCount;
                if (cc > 0) {
                    totalCmds += cc;
                    totalGroups++;
                }
            }
        }

        int infoBytes = st.infoCount * SECTION_INFO_BYTES;
        int indirectBaseOffset = (infoBytes + 15) & ~15;
        GpuBuffer drawDataBuf = st.uploadDrawData(infoBytes, indirectBaseOffset, totalCmds);
        GpuBufferSlice sectionInfoSlice = (drawDataBuf != null && infoBytes > 0)
            ? drawDataBuf.slice(0L, infoBytes) : null;
        GpuBuffer indirectBuf = totalCmds > 0 ? drawDataBuf : null;
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> drawMap =
            new EnumMap<>(ChunkSectionLayer.class);
        long cmdByteOffset = indirectBaseOffset;
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            int gc = st.groupCounts[ord];
            if (gc == 0 || indirectBuf == null) {
                drawMap.put(LAYERS[ord], List.of());
                continue;
            }
            GroupBuilder[] gs = st.groups[ord];
            List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect> list = new ArrayList<>(gc);
            for (int g = 0; g < gc; g++) {
                GroupBuilder gb = gs[g];
                int cc = gb.cmdCount;
                if (cc <= 0) {
                    continue;
                }
                long len = (long) cc * INDIRECT_CMD_BYTES;
                list.add(new ChunkSectionsToRender.GpuMultiDrawIndexedIndirect(
                    gb.vb.slice(),
                    gb.ib != null ? gb.ib.slice() : null,
                    gb.it,
                    indirectBuf.slice(cmdByteOffset, len),
                    cc
                ));
                cmdByteOffset += len;
                gb.clearBufferRefs();
            }
            drawMap.put(LAYERS[ord], list);
        }

        GpuBufferSlice uboSlice;
        if (st.cachedUboSlice != null && st.cachedTexW == texW && st.cachedTexH == texH
            && matrixEquals(modelView, st.cachedModelView)) {
            uboSlice = st.cachedUboSlice;
        } else {
            uboSlice = st.writeTerrainUbo(modelView, texW, texH);
            st.cachedModelView.set(modelView);
            st.cachedTexW = texW;
            st.cachedTexH = texH;
        }

        if (maxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(maxIndices);
        }

        ChunkSectionsToRender.DrawIndirect result =
            new ChunkSectionsToRender.DrawIndirect(uboSlice, drawMap, maxIndices, sectionInfoSlice);

        // Publish visible animated sprites only when the set actually changed.
        publishAnimatedSprites(st.animScratch);

        // Update O(1) cache key.
        st.cacheValid = !DISABLE_TERRAIN_CACHE;
        st.cachedDispatcher = dispatcher;
        st.cachedVisEpoch = visEpoch;
        st.cachedMeshEpoch = meshEpoch;
        st.cachedSortTranslucent = sortTranslucent;
        st.cachedFadeDurationMs = fadeDurationMs;
        st.cachedFadeNowMs = nowMs;
        st.cachedAnyFading = st.fadeCount > 0;
        st.cachedInfoBytes = infoBytes;
        st.cachedIndirectBaseOffset = indirectBaseOffset;
        st.cachedTotalCmds = totalCmds;
        st.cachedUseFrustum = useFrustum;
        st.cachedZZeroToOne = zZeroToOne;
        st.cachedUseFogCull = useFogCull;
        st.cachedFogRdEnd = fogRdEnd;
        st.cachedFogEnvEnd = fogEnvEnd;
        st.cachedCloudsActive = cloudsActive;
        st.cachedCloudHeight = cloudHeight;
        st.cachedCloudCullDist = cloudCullDist;
        st.cachedBucketEps = bucketEps;
        st.cachedCullHook = hook;
        if (useFrustum) {
            st.cachedMvp.set(st.scratchMvp);
        }
        st.cachedCamX = camX;
        st.cachedCamY = camY;
        st.cachedCamZ = camZ;
        st.validMinX = validMinX;
        st.validMaxX = validMaxX;
        st.validMinY = validMinY;
        st.validMaxY = validMaxY;
        st.validMinZ = validMinZ;
        st.validMaxZ = validMaxZ;
        st.cachedCullSlackSq = Double.isInfinite(minCullSlack)
            ? Double.POSITIVE_INFINITY
            : (minCullSlack <= 0.0 ? 0.0 : minCullSlack * minCullSlack);
        st.cachedMaxIndices = maxIndices;
        st.cachedDrawMap = drawMap;
        st.cachedSectionInfoSlice = sectionInfoSlice;
        st.cachedResult = result;

        // Stats.
        statRebuilds++;
        if (anyFading) {
            statFadeRebuilds++;
        }
        if (STATS_ENABLED) {
            long tEnd = System.nanoTime();
            statRebuildNanos += tEnd - t0;
            statRebuildCpuNanos += tCpu - t0;
            statRebuildUploadNanos += tEnd - tCpu;
        }
        statSectionsVisited += visited;
        statSectionsNonEmpty += nonEmpty;
        statSectionsFrustumCulled += frustumCulled;
        statSectionsFogCulled += fogCulled;
        statSectionsHookCulled += hookCulled;
        statSectionsDrawn += sectionsDrawn;
        statQuadsTotal += quadsTotal;
        statQuadsDrawn += quadsDrawn;
        statQuadsBucketCulled += quadsCulled;
        statIndirectCmds += totalCmds;
        statDrawGroups += totalGroups;
        statLastVisSections = visited;
        statLastFrustumCulled = frustumCulled;
        statLastFogCulled = fogCulled;
        statLastQuadsTotal = quadsTotal;
        statLastQuadsCulled = quadsCulled;
        statLastIndirectCmds = totalCmds;
        statLastDrawGroups = totalGroups;

        return result;
    }

    private static void publishAnimatedSprites(Set<SpriteContents> next) {
        Set<SpriteContents> prev = visibleAnimatedSpriteSet;
        if (next.isEmpty()) {
            if (!prev.isEmpty() || visibleAnimatedSpritesEpoch == 0L) {
                Object[] empty = new Object[0];
                visibleAnimatedSpriteSet = Set.of();
                visibleAnimatedSprites = empty;
                long ep = ++visibleAnimatedSpritesEpoch;
                AnimatedSpriteAccel.updateVisibleTerrainSprites(empty, ep);
            }
            return;
        }
        if (prev.size() == next.size() && prev.containsAll(next)) {
            return;
        }
        ReferenceOpenHashSet<SpriteContents> copy = new ReferenceOpenHashSet<>(next);
        visibleAnimatedSpriteSet = Collections.unmodifiableSet(copy);
        Object[] arr = copy.toArray(new Object[0]);
        visibleAnimatedSprites = arr;
        if (arr.length > statPeakAnimSprites) {
            statPeakAnimSprites = arr.length;
        }
        long ep = ++visibleAnimatedSpritesEpoch;
        AnimatedSpriteAccel.updateVisibleTerrainSprites(arr, ep);
    }

    private static boolean isSorted(long[] arr, int len) {
        long prev = arr[0];
        for (int i = 1; i < len; i++) {
            long cur = arr[i];
            if (cur < prev) {
                return false;
            }
            prev = cur;
        }
        return true;
    }

    /**
     * Reconstructs the exact {@code ProjMat * ModelViewMat} sent to {@code core/terrain.vsh},
     * including {@code GameRenderer}'s {@code bobHurt}, {@code bobView}, and portal/nausea warp,
     * with zero heap allocations and without hooking {@code GameRenderer}.
     */
    private static void computeEffectiveMvp(
        Matrix4f proj,
        Matrix4f outMvp,
        CameraRenderState cam,
        PlayerRenderState player,
        OptionsRenderState opts,
        Matrix4fc modelView
    ) {
        if (cam == null || cam.projectionMatrix == null) {
            outMvp.set(modelView);
            return;
        }
        proj.set(cam.projectionMatrix);
        CameraEntityRenderState ent = cam.entityRenderState;
        if (ent != null) {
            if (ent.isLiving) {
                if (ent.isDeadOrDying) {
                    float dt = Math.min(ent.deathTime, 20.0f);
                    proj.rotateZ((40.0f - 8000.0f / (dt + 200.0f)) * DEG_TO_RAD);
                }
                if (ent.hurtTime >= 0.0f && ent.hurtDuration > 0) {
                    float ht = ent.hurtTime / ent.hurtDuration;
                    ht = Mth.sin(ht * ht * ht * ht * (float) Math.PI);
                    float dir = ent.hurtDir;
                    float tilt = (float) (-ht * 14.0 * opts.damageTiltStrength);
                    proj.rotateY(-dir * DEG_TO_RAD);
                    proj.rotateZ(tilt * DEG_TO_RAD);
                    proj.rotateY(dir * DEG_TO_RAD);
                }
            }
            if (opts.bobView && ent.isPlayer && ent.bob != 0.0f) {
                float walk = ent.backwardsInterpolatedWalkDistance;
                float bob = ent.bob;
                float wp = walk * (float) Math.PI;
                float s = Mth.sin(wp);
                float c = Mth.cos(wp);
                proj.translate(s * bob * 0.5f, -Math.abs(c * bob), 0.0f);
                proj.rotateZ(s * bob * 3.0f * DEG_TO_RAD);
                proj.rotateX(Math.abs(Mth.cos(wp - 0.2f) * bob) * 5.0f * DEG_TO_RAD);
            }
        }
        if (player != null) {
            float scale = opts.screenEffectScale;
            float intensity = Math.max(player.portalEffectIntensity, player.nauseaEffectIntensity) * scale * scale;
            if (intensity > 0.0f) {
                float warp = 5.0f / (intensity * intensity + 5.0f) - intensity * 0.04f;
                warp *= warp;
                if (warp != 0.0f) {
                    float angle = player.spinningEffectAngle * DEG_TO_RAD;
                    float axis = Mth.SQRT_OF_TWO * 0.5f;
                    proj.rotate(angle, 0.0f, axis, axis);
                    proj.scale(1.0f / warp, 1.0f, 1.0f);
                    proj.rotate(-angle, 0.0f, axis, axis);
                }
            }
        }
        proj.mul(modelView, outMvp);
    }

    /**
     * Extracts 6 normalized inward-facing clip planes from column-major {@code mvp}.
     * Handles both {@code [0, 1]} (Vulkan/Metal, including reverse-Z) and {@code [-1, 1]} (OpenGL).
     */
    public static void extractFrustumPlanes(Matrix4fc m, boolean zZeroToOne, float[] out24) {
        // Left: w + x >= 0
        setPlane(out24, 0, m.m03() + m.m00(), m.m13() + m.m10(), m.m23() + m.m20(), m.m33() + m.m30());
        // Right: w - x >= 0
        setPlane(out24, 4, m.m03() - m.m00(), m.m13() - m.m10(), m.m23() - m.m20(), m.m33() - m.m30());
        // Bottom: w + y >= 0
        setPlane(out24, 8, m.m03() + m.m01(), m.m13() + m.m11(), m.m23() + m.m21(), m.m33() + m.m31());
        // Top: w - y >= 0
        setPlane(out24, 12, m.m03() - m.m01(), m.m13() - m.m11(), m.m23() - m.m21(), m.m33() - m.m31());
        // Depth min: z >= 0 (for [0, 1], both standard and reverse-Z) or w + z >= 0 (for [-1, 1]).
        if (zZeroToOne) {
            setPlane(out24, 16, m.m02(), m.m12(), m.m22(), m.m32());
        } else {
            setPlane(out24, 16, m.m03() + m.m02(), m.m13() + m.m12(), m.m23() + m.m22(), m.m33() + m.m32());
        }
        // Depth max: w - z >= 0
        setPlane(out24, 20, m.m03() - m.m02(), m.m13() - m.m12(), m.m23() - m.m22(), m.m33() - m.m32());
    }

    private static void setPlane(float[] out, int off, float a, float b, float c, float d) {
        float lenSq = a * a + b * b + c * c;
        if (lenSq <= 1.0e-20f || !Float.isFinite(lenSq)) {
            // Degenerate plane: never cull.
            out[off] = 0.0f;
            out[off + 1] = 0.0f;
            out[off + 2] = 0.0f;
            out[off + 3] = 1.0f;
            return;
        }
        float invLen = 1.0f / (float) Math.sqrt(lenSq);
        out[off] = a * invLen;
        out[off + 1] = b * invLen;
        out[off + 2] = c * invLen;
        out[off + 3] = d * invLen + FRUSTUM_MARGIN;
    }

    /**
     * Returns {@code > 0} (distance in blocks outside the first rejecting plane) when the AABB is
     * strictly outside the frustum, or {@code 0} when it intersects or is inside.
     */
    public static float frustumOutsideDistance(
        float[] p, float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) {
        for (int off = 0; off < 24; off += 4) {
            float a = p[off];
            float b = p[off + 1];
            float c = p[off + 2];
            float px = a >= 0.0f ? maxX : minX;
            float py = b >= 0.0f ? maxY : minY;
            float pz = c >= 0.0f ? maxZ : minZ;
            float dist = a * px + b * py + c * pz + p[off + 3];
            if (dist < 0.0f) {
                return -dist;
            }
        }
        return 0.0f;
    }

    private static boolean matrixEquals(Matrix4fc a, Matrix4fc b) {
        return Float.floatToRawIntBits(a.m00()) == Float.floatToRawIntBits(b.m00())
            && Float.floatToRawIntBits(a.m01()) == Float.floatToRawIntBits(b.m01())
            && Float.floatToRawIntBits(a.m02()) == Float.floatToRawIntBits(b.m02())
            && Float.floatToRawIntBits(a.m03()) == Float.floatToRawIntBits(b.m03())
            && Float.floatToRawIntBits(a.m10()) == Float.floatToRawIntBits(b.m10())
            && Float.floatToRawIntBits(a.m11()) == Float.floatToRawIntBits(b.m11())
            && Float.floatToRawIntBits(a.m12()) == Float.floatToRawIntBits(b.m12())
            && Float.floatToRawIntBits(a.m13()) == Float.floatToRawIntBits(b.m13())
            && Float.floatToRawIntBits(a.m20()) == Float.floatToRawIntBits(b.m20())
            && Float.floatToRawIntBits(a.m21()) == Float.floatToRawIntBits(b.m21())
            && Float.floatToRawIntBits(a.m22()) == Float.floatToRawIntBits(b.m22())
            && Float.floatToRawIntBits(a.m23()) == Float.floatToRawIntBits(b.m23())
            && Float.floatToRawIntBits(a.m30()) == Float.floatToRawIntBits(b.m30())
            && Float.floatToRawIntBits(a.m31()) == Float.floatToRawIntBits(b.m31())
            && Float.floatToRawIntBits(a.m32()) == Float.floatToRawIntBits(b.m32())
            && Float.floatToRawIntBits(a.m33()) == Float.floatToRawIntBits(b.m33());
    }

    // -------------------------------------------------------------------------
    // 4. Translucent resort skip & dirty-only SectionUpdateTracker scan
    // -------------------------------------------------------------------------

    /**
     * Hook at the head of {@code LevelRenderer.scheduleTranslucentSectionResort}.
     * Skips immediately when OIT is enabled, or once vanilla's rolling 1/8 slice has visited
     * every section in {@code visibleSections} since the last camera-block or epoch change.
     */
    public static boolean shouldSkipTranslucentResort(
        LevelRenderer levelRenderer,
        GameRenderer gameRenderer,
        Vec3 camPos
    ) {
        if ((!terrainRebuildEnabled && !terrainDrawEnabled) || DISABLE_RESORT_SKIP) {
            return false;
        }
        if (gameRenderer != null && gameRenderer.useImprovedTransparency()) {
            statResortsSkipped++;
            return true;
        }
        int visSize = levelRenderer.visibleSections().size();
        if (visSize == 0) {
            statResortsSkipped++;
            return true;
        }
        int bx = Mth.floor(camPos.x);
        int by = Mth.floor(camPos.y);
        int bz = Mth.floor(camPos.z);
        long ve = visibleSectionsEpoch;
        long me = meshUploadEpoch;
        if (bx != lastResortBx || by != lastResortBy || bz != lastResortBz
            || ve != lastResortVisEpoch || me != lastResortMeshEpoch) {
            lastResortBx = bx;
            lastResortBy = by;
            lastResortBz = bz;
            lastResortVisEpoch = ve;
            lastResortMeshEpoch = me;
            resortVisitedSinceChange = Math.max(15, visSize / 8);
            statResortsRun++;
            return false;
        }
        if (resortVisitedSinceChange >= visSize) {
            statResortsSkipped++;
            return true;
        }
        resortVisitedSinceChange += Math.max(15, visSize / 8);
        statResortsRun++;
        return false;
    }

    /**
     * Hook replacing the {@code visibleSections} dirty-section scan in {@code LevelExtractor.extract}.
     * Returns {@code true} when handled (either skipped in O(1) or scanned with lazy
     * {@link RenderRegionCache} allocation), or {@code false} to run vanilla's loop.
     */
    public static boolean tryExtractDirtySections(
        SectionUpdateTracker tracker,
        ClientLevel level,
        LevelRenderer levelRenderer,
        LevelRenderState levelRenderState
    ) {
        if (!terrainRebuildEnabled || DISABLE_DIRTY_SCAN) {
            return false;
        }
        long de = dirtyMutationEpoch;
        long ve = visibleSectionsEpoch;
        if (tracker == lastDirtyTracker && de == lastDirtyEpoch && ve == lastDirtyVisEpoch) {
            int defCount = deferredDirtyCount;
            if (defCount == 0) {
                statDirtyScansSkipped++;
                return true;
            }
            statDirtyScansDeferredOnly++;
            RenderRegionCache cache = null;
            List<SectionUpdateRenderState> out = levelRenderState.sectionUpdateRenderStates;
            int keep = 0;
            for (int i = 0; i < defCount; i++) {
                SectionRenderDispatcher.RenderSection sec = deferredDirty[i];
                long node = sec.getSectionNode();
                SectionUpdateTracker.SectionDirtyState ds = tracker.getDirtyState(node);
                if (ds == null || !ds.isDirty()) {
                    continue;
                }
                if (sec.sectionMesh.get() == CompiledSectionMesh.UNCOMPILED
                    && !tracker.hasAllNeighbors(level, node)) {
                    deferredDirty[keep++] = sec;
                    continue;
                }
                if (cache == null) {
                    cache = new RenderRegionCache();
                }
                out.add(new SectionUpdateRenderState(node, ds.isDirtyFromPlayer(), cache.createRegion(level, node)));
                ds.setNotDirty();
            }
            if (keep < defCount) {
                Arrays.fill(deferredDirty, keep, defCount, null);
            }
            deferredDirtyCount = keep;
            return true;
        }

        statDirtyScansFull++;
        clearDeferredDirty();
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis = levelRenderer.visibleSections();
        int n = vis.size();
        Object[] elems = vis.elements();
        RenderRegionCache cache = null;
        List<SectionUpdateRenderState> out = levelRenderState.sectionUpdateRenderStates;
        for (int i = 0; i < n; i++) {
            SectionRenderDispatcher.RenderSection sec = (SectionRenderDispatcher.RenderSection) elems[i];
            long node = sec.getSectionNode();
            SectionUpdateTracker.SectionDirtyState ds = tracker.getDirtyState(node);
            if (ds == null || !ds.isDirty()) {
                continue;
            }
            if (sec.sectionMesh.get() == CompiledSectionMesh.UNCOMPILED
                && !tracker.hasAllNeighbors(level, node)) {
                pushDeferredDirty(sec);
                continue;
            }
            if (cache == null) {
                cache = new RenderRegionCache();
            }
            out.add(new SectionUpdateRenderState(node, ds.isDirtyFromPlayer(), cache.createRegion(level, node)));
            ds.setNotDirty();
        }
        lastDirtyTracker = tracker;
        lastDirtyEpoch = de;
        lastDirtyVisEpoch = ve;
        return true;
    }

    private static void pushDeferredDirty(SectionRenderDispatcher.RenderSection sec) {
        int c = deferredDirtyCount;
        if (c == deferredDirty.length) {
            deferredDirty = Arrays.copyOf(deferredDirty, c << 1);
        }
        deferredDirty[c] = sec;
        deferredDirtyCount = c + 1;
    }

    private static void clearDeferredDirty() {
        if (deferredDirtyCount > 0) {
            Arrays.fill(deferredDirty, 0, deferredDirtyCount, null);
            deferredDirtyCount = 0;
        }
    }

    // -------------------------------------------------------------------------
    // 5. Fast SectionCompiler, SectionCopy, BlockModelLighter$Cache,
    //    SectionBufferBuilder (identity dedup, 7-bucket, compact BakedQuad)
    // -------------------------------------------------------------------------

    /** Hook redirecting {@code ImmutableMap.copyOf} in {@code SectionCopy.<init>}. */
    public static <K, V> ImmutableMap<K, V> copyBlockEntities(Map<K, V> map) {
        if (terrainRebuildEnabled && !DISABLE_FAST_COMPILE && map.isEmpty()) {
            return ImmutableMap.of();
        }
        return ImmutableMap.copyOf(map);
    }

    /** Hook at the head of {@code SectionCompiler.compile}. */
    public static void onSectionCompileStart(SectionPos sectionPos) {
        if (!terrainRebuildEnabled && !terrainDrawEnabled && !TerrainShaderAccel.compactQuadActive) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        ctx.begin(sectionPos);
    }

    /** Hook before {@code FluidRenderer.tesselate} inside {@code SectionCompiler.compile}. */
    public static void onSectionFluid(FluidStateModelSet fluidModelSet, FluidState fluidState) {
        if ((!terrainRebuildEnabled && !terrainDrawEnabled) || fluidModelSet == null || fluidState == null) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        if (!ctx.active) {
            return;
        }
        Fluid type = fluidState.getType();
        if (type == ctx.lastFluid) {
            return;
        }
        ctx.lastFluid = type;
        FluidModel model = fluidModelSet.get(fluidState);
        if (model == null) {
            return;
        }
        recordMaterialSprite(ctx, model.stillMaterial());
        recordMaterialSprite(ctx, model.flowingMaterial());
        recordMaterialSprite(ctx, model.overlayMaterial());
    }

    private static void recordMaterialSprite(CompileContext ctx, Material.Baked mat) {
        if (mat == null) {
            return;
        }
        TextureAtlasSprite sprite = mat.sprite();
        if (sprite != null) {
            SpriteContents contents = sprite.contents();
            if (contents != null && contents.isAnimated()) {
                ctx.animatedSprites.add(contents);
            }
        }
    }

    /** Hook before {@code areturn} of {@code SectionCompiler.compile}. */
    public static void onSectionCompileEnd(SectionCompiler.Results results) {
        if (!terrainRebuildEnabled && !terrainDrawEnabled && !TerrainShaderAccel.compactQuadActive) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        ctx.active = false;
        ctx.lastFluid = null;
        ctx.finishedResults = results;
        STAT_SECTIONS_COMPILED.incrementAndGet();
    }

    /**
     * Hook at the head of {@code SectionBufferBuilder.getOrRegisterBakedQuad}.
     * Uses identity equality ({@link Reference2IntOpenHashMap}) for shared immutable block
     * {@link BakedQuad}s ({@code materialInfo != null}), while returning {@code -1} so freshly
     * allocated fluid quads ({@code materialInfo == null}) still deduplicate by value in vanilla's
     * {@code Object2IntOpenHashMap}.
     */
    public static int tryGetOrRegisterBakedQuad(
        SectionBufferBuilder builder,
        BakedQuad quad,
        ArrayList<BakedQuad> bakedQuads,
        ChunkSectionLayer layer
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE || quad == null || quad.materialInfo() == null) {
            return -1;
        }
        if (!(builder instanceof MetaHolder mh)) {
            return -1;
        }
        BuilderState bs = (BuilderState) mh.marrow$getMeta();
        if (bs == null) {
            bs = acquireBuilderState(layer);
            mh.marrow$setMeta(bs);
        }
        Reference2IntOpenHashMap<BakedQuad> map = bs.refMap;
        if (map == null) {
            map = new Reference2IntOpenHashMap<>(64);
            map.defaultReturnValue(-1);
            bs.refMap = map;
        }
        int next = bakedQuads.size();
        int existing = map.putIfAbsent(quad, next);
        if (existing != -1) {
            return existing;
        }
        bakedQuads.add(quad);
        return next;
    }

    private static BuilderState acquireBuilderState(ChunkSectionLayer layer) {
        CompileContext ctx = TL_COMPILE.get();
        int ord = layer != null ? layer.ordinal() : -1;
        if (ord >= 0 && ord < LAYER_COUNT && !ctx.builderInUse[ord]) {
            ctx.builderInUse[ord] = true;
            BuilderState bs = ctx.builderStates[ord];
            bs.compact = false;
            return bs;
        }
        return new BuilderState(-1);
    }

    /** Hook at the head of {@code SectionBufferBuilder.build}. */
    public static void onSectionBufferBuildStart(SectionBufferBuilder builder) {
        boolean compact = TerrainShaderAccel.compactQuadActive;
        if (!compact && !terrainRebuildEnabled && !terrainDrawEnabled) {
            return;
        }
        if (!(builder instanceof MetaHolder mh)) {
            return;
        }
        BuilderState bs = (BuilderState) mh.marrow$getMeta();
        if (bs == null) {
            bs = new BuilderState(-1);
            mh.marrow$setMeta(bs);
        }
        bs.compact = compact;
    }

    /**
     * Hook at the head of {@code SectionBufferBuilder.writeBakedQuad}.
     * Writes a 64-byte (4 x 16 B) compact {@link BakedQuad} when the builder latched
     * {@link TerrainShaderAccel#compactQuadActive}.
     */
    public static boolean tryWriteCompactBakedQuad(
        SectionBufferBuilder builder,
        ByteBufferBuilder buffer,
        BakedQuad quad
    ) {
        if (!(builder instanceof MetaHolder mh)) {
            return false;
        }
        BuilderState bs = (BuilderState) mh.marrow$getMeta();
        if (bs == null || !bs.compact) {
            return false;
        }
        long ptr = buffer.reserve(COMPACT_BAKED_QUAD_BYTES);
        for (int c = 0; c < 4; c++) {
            Vector3fc p = quad.position(c);
            long packedPos = packCompactPos(p.x(), p.y(), p.z());
            MemoryUtil.memPutLong(ptr, packedPos);
            MemoryUtil.memPutLong(ptr + 8L, quad.packedUV(c));
            ptr += COMPACT_BAKED_CORNER_BYTES;
        }
        STAT_COMPACT_QUADS_WRITTEN.incrementAndGet();
        return true;
    }

    /** Packs 3 floats in {@code [-16, 16)} into 3 x 21-bit biased unsigned fixed-point (63 bits). */
    public static long packCompactPos(float x, float y, float z) {
        int qx = packCompactCoord(x);
        int qy = packCompactCoord(y);
        int qz = packCompactCoord(z);
        return (qx & COMPACT_POS_MASK)
            | ((qy & COMPACT_POS_MASK) << 21)
            | ((qz & COMPACT_POS_MASK) << 42);
    }

    private static int packCompactCoord(float v) {
        long raw = Math.round((double) v * COMPACT_POS_SCALE) + COMPACT_POS_BIAS;
        if (raw < 0L) {
            STAT_COMPACT_QUADS_CLAMPED.incrementAndGet();
            return 0;
        }
        if (raw > COMPACT_POS_MAX) {
            STAT_COMPACT_QUADS_CLAMPED.incrementAndGet();
            return COMPACT_POS_MAX;
        }
        return (int) raw;
    }

    /** Unpacks one 21-bit biased fixed-point coordinate (matching {@code core/terrain.vsh}). */
    public static float unpackCompactCoord(int u21) {
        return ((u21 & 0x1FFFFF) - COMPACT_POS_BIAS) * COMPACT_POS_INV_SCALE;
    }

    /**
     * Hook at the head of {@code MeshData.decodeQuadCentroidsFromPerFaceData} so translucent
     * quad sorting reads 64-byte compact {@link BakedQuad} records when active.
     */
    public static boolean tryDecodeCompactQuadCentroids(
        ByteBuffer buf,
        int vertexCount,
        ChunkSectionLayer layer,
        CompactVectorArray out,
        int outOffset
    ) {
        boolean compact = TerrainShaderAccel.compactQuadActive;
        if (!compact && !terrainRebuildEnabled && !terrainDrawEnabled) {
            return false;
        }
        CompileContext ctx = TL_COMPILE.get();
        if (ctx.hasLastBuiltCompact) {
            compact = ctx.lastBuiltCompact;
            ctx.hasLastBuiltCompact = false;
        }
        if (!compact) {
            return false;
        }
        int faceCount = vertexCount >>> 2;
        int faceSize = layer.vertexBufferFaceSize();
        long faceBase = MemoryUtil.memAddress(buf);
        long bakedBase = faceBase + (long) faceCount * faceSize;
        for (int i = 0; i < faceCount; i++) {
            long fp = faceBase + (long) i * faceSize;
            int posPacked = MemoryUtil.memGetInt(fp);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            float ox = SectionBufferBuilder.unpackPositionChannel(posPacked);
            float oy = SectionBufferBuilder.unpackPositionChannel(posPacked >> 8);
            float oz = SectionBufferBuilder.unpackPositionChannel(posPacked >> 16);
            long qp = bakedBase + (long) bqIdx * COMPACT_BAKED_QUAD_BYTES;
            long c0 = MemoryUtil.memGetLong(qp);
            long c2 = MemoryUtil.memGetLong(qp + 32L);
            float x0 = unpackCompactCoord((int) c0) + ox;
            float y0 = unpackCompactCoord((int) (c0 >>> 21)) + oy;
            float z0 = unpackCompactCoord((int) (c0 >>> 42)) + oz;
            float x2 = unpackCompactCoord((int) c2) + ox;
            float y2 = unpackCompactCoord((int) (c2 >>> 21)) + oy;
            float z2 = unpackCompactCoord((int) (c2 >>> 42)) + oz;
            out.set(outOffset + i, (x0 + x2) * 0.5f, (y0 + y2) * 0.5f, (z0 + z2) * 0.5f);
        }
        return true;
    }

    /**
     * Hook right before {@code SectionBufferBuilder.build} returns its {@link MeshData}.
     * Performs (1) {@code packedData1} 16-bit {@code bakedQuadIndex} stuffing when compact quads
     * are active, (2) per-unique-quad animated sprite and exact AABB collection, and (3) stable
     * 7-bucket per-face-direction partitioning for {@code SOLID} and {@code CUTOUT}.
     */
    public static void onSectionBufferBuilt(
        MeshData meshData,
        SectionBufferBuilder builder,
        ChunkSectionLayer layer,
        PrimitiveTopology topology,
        ArrayList<BakedQuad> bakedQuads
    ) {
        boolean compact = false;
        BuilderState bs = null;
        if (builder instanceof MetaHolder mh) {
            bs = (BuilderState) mh.marrow$getMeta();
            if (bs != null) {
                compact = bs.compact;
                mh.marrow$setMeta(null);
            }
        }
        boolean trackMeta = terrainRebuildEnabled || terrainDrawEnabled;
        if (!compact && !trackMeta && bs == null) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        if (bs != null && bs.pooledSlot >= 0) {
            if (bs.refMap != null) {
                bs.refMap.clear();
            }
            bs.compact = false;
            ctx.builderInUse[bs.pooledSlot] = false;
        }
        ctx.lastBuiltCompact = compact;
        ctx.hasLastBuiltCompact = true;

        if (meshData == null || layer == null || topology != PrimitiveTopology.QUADS) {
            return;
        }
        int faceCount = meshData.drawState().vertexCount() >>> 2;
        int quadCount = bakedQuads.size();
        if (faceCount <= 0 || quadCount <= 0) {
            return;
        }
        ByteBuffer vb = meshData.vertexBuffer();
        if (!vb.isDirect() || layer.vertexBufferFaceSize() != FACE_BYTES) {
            return;
        }
        long base = MemoryUtil.memAddress(vb);

        boolean doBuckets = terrainRebuildEnabled && !DISABLE_FACE_BUCKETS
            && !layer.translucent() && ctx.active;
        boolean doMeta = trackMeta && ctx.active;

        if (!doMeta && !doBuckets) {
            if (compact) {
                stuffCompactQuadIndices(base, faceCount);
            }
            return;
        }

        // Classify each UNIQUE BakedQuad once (typically 10-100x fewer than faceCount).
        ctx.ensureQuadCapacity(quadCount);
        byte[] qBucket = ctx.qBucket;
        float[] qPlane = ctx.qPlane;
        float[] qMinX = ctx.qMinX;
        float[] qMinY = ctx.qMinY;
        float[] qMinZ = ctx.qMinZ;
        float[] qMaxX = ctx.qMaxX;
        float[] qMaxY = ctx.qMaxY;
        float[] qMaxZ = ctx.qMaxZ;

        for (int q = 0; q < quadCount; q++) {
            BakedQuad quad = bakedQuads.get(q);
            Vector3fc p0 = quad.position0();
            Vector3fc p1 = quad.position1();
            Vector3fc p2 = quad.position2();
            Vector3fc p3 = quad.position3();
            float x0 = p0.x(), y0 = p0.y(), z0 = p0.z();
            float x1 = p1.x(), y1 = p1.y(), z1 = p1.z();
            float x2 = p2.x(), y2 = p2.y(), z2 = p2.z();
            float x3 = p3.x(), y3 = p3.y(), z3 = p3.z();

            float mnX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            float mxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            float mnY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            float mxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            float mnZ = Math.min(Math.min(z0, z1), Math.min(z2, z3));
            float mxZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));
            qMinX[q] = mnX;
            qMaxX[q] = mxX;
            qMinY[q] = mnY;
            qMaxY[q] = mxY;
            qMinZ[q] = mnZ;
            qMaxZ[q] = mxZ;

            if (doBuckets) {
                int b = classifyQuad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                    mnX, mxX, mnY, mxY, mnZ, mxZ);
                qBucket[q] = (byte) b;
                qPlane[q] = switch (b) {
                    case BUCKET_NEG_X -> mxX;
                    case BUCKET_POS_X -> mnX;
                    case BUCKET_NEG_Y -> mxY;
                    case BUCKET_POS_Y -> mnY;
                    case BUCKET_NEG_Z -> mxZ;
                    case BUCKET_POS_Z -> mnZ;
                    default -> 0.0f;
                };
            }

            BakedQuad.MaterialInfo mi = quad.materialInfo();
            if (mi != null) {
                TextureAtlasSprite sprite = mi.sprite();
                if (sprite != null) {
                    SpriteContents contents = sprite.contents();
                    if (contents != null && contents.isAnimated()) {
                        ctx.animatedSprites.add(contents);
                    }
                }
            }
        }

        float sMinX = ctx.minX;
        float sMinY = ctx.minY;
        float sMinZ = ctx.minZ;
        float sMaxX = ctx.maxX;
        float sMaxY = ctx.maxY;
        float sMaxZ = ctx.maxZ;

        if (!doBuckets) {
            for (int f = 0; f < faceCount; f++) {
                long fp = base + ((long) f << 5);
                int posPacked = MemoryUtil.memGetInt(fp);
                int bqIdx = MemoryUtil.memGetInt(fp + 20L);
                if (compact) {
                    int s = (bqIdx >= 0 && bqIdx < 0xFFFF) ? bqIdx : 0xFFFF;
                    MemoryUtil.memPutByte(fp + 3L, (byte) s);
                    MemoryUtil.memPutByte(fp + 4L, (byte) (s >>> 8));
                }
                float ox = ((posPacked & 0xFF) - 7) * INV_15;
                float oy = (((posPacked >>> 8) & 0xFF) - 7) * INV_15;
                float oz = (((posPacked >>> 16) & 0xFF) - 7) * INV_15;
                float t;
                if ((t = ox + qMinX[bqIdx]) < sMinX) sMinX = t;
                if ((t = ox + qMaxX[bqIdx]) > sMaxX) sMaxX = t;
                if ((t = oy + qMinY[bqIdx]) < sMinY) sMinY = t;
                if ((t = oy + qMaxY[bqIdx]) > sMaxY) sMaxY = t;
                if ((t = oz + qMinZ[bqIdx]) < sMinZ) sMinZ = t;
                if ((t = oz + qMaxZ[bqIdx]) > sMaxZ) sMaxZ = t;
            }
            ctx.minX = sMinX;
            ctx.minY = sMinY;
            ctx.minZ = sMinZ;
            ctx.maxX = sMaxX;
            ctx.maxY = sMaxY;
            ctx.maxZ = sMaxZ;
            ctx.hasBounds = true;
            return;
        }

        ctx.ensureFaceCapacity(faceCount);
        byte[] fBucket = ctx.fBucket;
        int[] counts = ctx.counts;
        Arrays.fill(counts, 0);
        float maxNegX = Float.NEGATIVE_INFINITY;
        float minPosX = Float.POSITIVE_INFINITY;
        float maxNegY = Float.NEGATIVE_INFINITY;
        float minPosY = Float.POSITIVE_INFINITY;
        float maxNegZ = Float.NEGATIVE_INFINITY;
        float minPosZ = Float.POSITIVE_INFINITY;

        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int posPacked = MemoryUtil.memGetInt(fp);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            if (compact) {
                int s = (bqIdx >= 0 && bqIdx < 0xFFFF) ? bqIdx : 0xFFFF;
                MemoryUtil.memPutByte(fp + 3L, (byte) s);
                MemoryUtil.memPutByte(fp + 4L, (byte) (s >>> 8));
            }
            float ox = ((posPacked & 0xFF) - 7) * INV_15;
            float oy = (((posPacked >>> 8) & 0xFF) - 7) * INV_15;
            float oz = (((posPacked >>> 16) & 0xFF) - 7) * INV_15;
            float t;
            if ((t = ox + qMinX[bqIdx]) < sMinX) sMinX = t;
            if ((t = ox + qMaxX[bqIdx]) > sMaxX) sMaxX = t;
            if ((t = oy + qMinY[bqIdx]) < sMinY) sMinY = t;
            if ((t = oy + qMaxY[bqIdx]) > sMaxY) sMaxY = t;
            if ((t = oz + qMinZ[bqIdx]) < sMinZ) sMinZ = t;
            if ((t = oz + qMaxZ[bqIdx]) > sMaxZ) sMaxZ = t;

            int b = qBucket[bqIdx];
            fBucket[f] = (byte) b;
            counts[b]++;
            switch (b) {
                case BUCKET_NEG_X -> {
                    float p = ox + qPlane[bqIdx];
                    if (p > maxNegX) maxNegX = p;
                }
                case BUCKET_POS_X -> {
                    float p = ox + qPlane[bqIdx];
                    if (p < minPosX) minPosX = p;
                }
                case BUCKET_NEG_Y -> {
                    float p = oy + qPlane[bqIdx];
                    if (p > maxNegY) maxNegY = p;
                }
                case BUCKET_POS_Y -> {
                    float p = oy + qPlane[bqIdx];
                    if (p < minPosY) minPosY = p;
                }
                case BUCKET_NEG_Z -> {
                    float p = oz + qPlane[bqIdx];
                    if (p > maxNegZ) maxNegZ = p;
                }
                case BUCKET_POS_Z -> {
                    float p = oz + qPlane[bqIdx];
                    if (p < minPosZ) minPosZ = p;
                }
                default -> {}
            }
        }
        ctx.minX = sMinX;
        ctx.minY = sMinY;
        ctx.minZ = sMinZ;
        ctx.maxX = sMaxX;
        ctx.maxY = sMaxY;
        ctx.maxZ = sMaxZ;
        ctx.hasBounds = true;

        int[] physStart = new int[BUCKET_COUNT];
        int[] physCount = new int[BUCKET_COUNT];
        int[] cursor = ctx.cursor;
        int offset = 0;
        int nonEmptyBuckets = 0;
        for (int p = 0; p < BUCKET_COUNT; p++) {
            int b = EMIT_ORDER[p];
            int c = counts[b];
            physStart[p] = offset;
            physCount[p] = c;
            cursor[b] = offset;
            if (c > 0) {
                nonEmptyBuckets++;
            }
            offset += c;
        }

        if (nonEmptyBuckets > 1) {
            int totalBytes = faceCount << 5;
            long scratch = ctx.ensureScratchBytes(totalBytes);
            for (int f = 0; f < faceCount; f++) {
                int dstFace = cursor[fBucket[f]]++;
                long sp = base + ((long) f << 5);
                long dp = scratch + ((long) dstFace << 5);
                MemoryUtil.memPutLong(dp, MemoryUtil.memGetLong(sp));
                MemoryUtil.memPutLong(dp + 8L, MemoryUtil.memGetLong(sp + 8L));
                MemoryUtil.memPutLong(dp + 16L, MemoryUtil.memGetLong(sp + 16L));
                MemoryUtil.memPutLong(dp + 24L, MemoryUtil.memGetLong(sp + 24L));
            }
            MemoryUtil.memCopy(scratch, base, totalBytes);
        }

        BucketData bd = new BucketData(
            physStart, physCount,
            counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6],
            maxNegX, minPosX, maxNegY, minPosY, maxNegZ, minPosZ
        );
        int ord = layer.ordinal();
        if (ord >= 0 && ord < LAYER_COUNT) {
            ctx.layerBuckets[ord] = bd;
        }
        STAT_LAYERS_BUCKETED.incrementAndGet();
    }

    private static void stuffCompactQuadIndices(long base, int faceCount) {
        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            int s = (bqIdx >= 0 && bqIdx < 0xFFFF) ? bqIdx : 0xFFFF;
            MemoryUtil.memPutByte(fp + 3L, (byte) s);
            MemoryUtil.memPutByte(fp + 4L, (byte) (s >>> 8));
        }
    }

    /**
     * Classifies a quad from its actual 4 corner positions using strict axis-aligned coplanarity
     * ({@code 1e-5f}) and CCW cross-product winding on both triangles {@code (0,1,2)} and
     * {@code (2,3,0)}. Any tilted, non-coplanar, bowtie, or degenerate quad returns
     * {@link #BUCKET_UNASSIGNED}.
     */
    public static int classifyQuad(
        float x0, float y0, float z0,
        float x1, float y1, float z1,
        float x2, float y2, float z2,
        float x3, float y3, float z3,
        float minX, float maxX,
        float minY, float maxY,
        float minZ, float maxZ
    ) {
        if (maxX - minX <= COPLANAR_EPS) {
            float nx1 = (y1 - y0) * (z2 - z0) - (z1 - z0) * (y2 - y0);
            float nx2 = (y3 - y2) * (z0 - z2) - (z3 - z2) * (y0 - y2);
            if (nx1 > AREA_EPS && nx2 > AREA_EPS) return BUCKET_POS_X;
            if (nx1 < -AREA_EPS && nx2 < -AREA_EPS) return BUCKET_NEG_X;
            return BUCKET_UNASSIGNED;
        }
        if (maxY - minY <= COPLANAR_EPS) {
            float ny1 = (z1 - z0) * (x2 - x0) - (x1 - x0) * (z2 - z0);
            float ny2 = (z3 - z2) * (x0 - x2) - (x3 - x2) * (z0 - z2);
            if (ny1 > AREA_EPS && ny2 > AREA_EPS) return BUCKET_POS_Y;
            if (ny1 < -AREA_EPS && ny2 < -AREA_EPS) return BUCKET_NEG_Y;
            return BUCKET_UNASSIGNED;
        }
        if (maxZ - minZ <= COPLANAR_EPS) {
            float nz1 = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
            float nz2 = (x3 - x2) * (y0 - y2) - (y3 - y2) * (x0 - x2);
            if (nz1 > AREA_EPS && nz2 > AREA_EPS) return BUCKET_POS_Z;
            if (nz1 < -AREA_EPS && nz2 < -AREA_EPS) return BUCKET_NEG_Z;
            return BUCKET_UNASSIGNED;
        }
        return BUCKET_UNASSIGNED;
    }

    // -------------------------------------------------------------------------
    // 6. Flat 20x20x20 generation-stamped BlockModelLighter$Cache
    // -------------------------------------------------------------------------

    /** Hook at the tail of {@code BlockModelLighter$Cache.enable}. */
    public static void onLightCacheEnable(Object cache) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE) {
            return;
        }
        if (cache instanceof MetaHolder mh) {
            FastLightCache flc = (FastLightCache) mh.marrow$getMeta();
            if (flc != null) {
                flc.reset();
            }
        }
    }

    /** Hook at the tail of {@code BlockModelLighter$Cache.disable}. */
    public static void onLightCacheDisable(Object cache) {
        if (cache instanceof MetaHolder mh) {
            FastLightCache flc = (FastLightCache) mh.marrow$getMeta();
            if (flc != null) {
                flc.reset();
            }
        }
    }

    /**
     * Hook at the head of {@code BlockModelLighter$Cache.getShadeBrightness} (only called when
     * {@code enabled == true}). Returns {@link Float#NaN} to fall back to vanilla.
     */
    public static float tryGetShadeBrightness(
        Object cache,
        BlockState state,
        BlockAndTintGetter getter,
        BlockPos pos
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE || !(cache instanceof MetaHolder mh)) {
            return Float.NaN;
        }
        FastLightCache flc = getOrCreateLightCache(mh);
        return flc.getShade(state, getter, pos);
    }

    /**
     * Hook at the head of {@code BlockModelLighter$Cache.lambda$new$2} (the cached
     * {@code BrightnessGetter}). Returns {@link Integer#MAX_VALUE} to fall back to vanilla.
     */
    public static int tryGetPackedBrightness(
        Object cache,
        BlockAndLightGetter getter,
        BlockPos pos
    ) {
        if (!terrainRebuildEnabled || DISABLE_FAST_COMPILE || !(cache instanceof MetaHolder mh)) {
            return Integer.MAX_VALUE;
        }
        FastLightCache flc = getOrCreateLightCache(mh);
        return flc.getPacked(getter, pos);
    }

    private static FastLightCache getOrCreateLightCache(MetaHolder mh) {
        FastLightCache flc = (FastLightCache) mh.marrow$getMeta();
        if (flc == null) {
            flc = new FastLightCache();
            mh.marrow$setMeta(flc);
        }
        return flc;
    }

    // -------------------------------------------------------------------------
    // Internal compact data structures
    // -------------------------------------------------------------------------

    private static final class DispatcherMeta {
        @SuppressWarnings("unchecked")
        final UberGpuBuffer<SectionMesh>[] vertexBufs =
            (UberGpuBuffer<SectionMesh>[]) new UberGpuBuffer<?>[LAYER_COUNT];
        @SuppressWarnings("unchecked")
        final UberGpuBuffer<SectionMesh>[] indexBufs =
            (UberGpuBuffer<SectionMesh>[]) new UberGpuBuffer<?>[LAYER_COUNT];
        final UberTagHolder[] vertexTags = new UberTagHolder[LAYER_COUNT];
        final UberTagHolder[] indexTags = new UberTagHolder[LAYER_COUNT];
    }

    private static final class BucketData {
        final int[] physStart;
        final int[] physCount;
        final int c0, c1, c2, c3, c4, c5, c6;
        final float maxNegX, minPosX, maxNegY, minPosY, maxNegZ, minPosZ;

        BucketData(
            int[] physStart, int[] physCount,
            int c0, int c1, int c2, int c3, int c4, int c5, int c6,
            float maxNegX, float minPosX, float maxNegY, float minPosY, float maxNegZ, float minPosZ
        ) {
            this.physStart = physStart;
            this.physCount = physCount;
            this.c0 = c0;
            this.c1 = c1;
            this.c2 = c2;
            this.c3 = c3;
            this.c4 = c4;
            this.c5 = c5;
            this.c6 = c6;
            this.maxNegX = maxNegX;
            this.minPosX = minPosX;
            this.maxNegY = maxNegY;
            this.minPosY = minPosY;
            this.maxNegZ = maxNegZ;
            this.minPosZ = minPosZ;
        }
    }

    private static final class LayerMeta {
        final int indexCount;
        final int faceCount;
        final IndexType indexType;
        final boolean hasCustomIndexBuffer;
        final BucketData buckets;
        GpuBuffer vertexBuffer;
        int vertexTexelOffset;
        int bakedTexelOffset;
        GpuBuffer indexBuffer;
        int firstIndex;
        boolean ready;

        LayerMeta(int indexCount, IndexType indexType, boolean hasCustomIndexBuffer, BucketData buckets) {
            this.indexCount = indexCount;
            this.faceCount = indexCount / 6;
            this.indexType = indexType;
            this.hasCustomIndexBuffer = hasCustomIndexBuffer;
            this.buckets = buckets;
        }

        void updateReady() {
            this.ready = vertexBuffer != null && (!hasCustomIndexBuffer || indexBuffer != null);
        }
    }

    private static final class MeshMeta {
        int layerMask;
        LayerMeta solid;
        LayerMeta cutout;
        LayerMeta translucent;
        float minX, minY, minZ, maxX, maxY, maxZ;
        SpriteContents[] animatedSprites;

        LayerMeta getLayer(int ord) {
            return switch (ord) {
                case LAYER_SOLID -> solid;
                case LAYER_CUTOUT -> cutout;
                case LAYER_TRANSLUCENT -> translucent;
                default -> null;
            };
        }

        void setLayer(int ord, LayerMeta lm) {
            switch (ord) {
                case LAYER_SOLID -> solid = lm;
                case LAYER_CUTOUT -> cutout = lm;
                case LAYER_TRANSLUCENT -> translucent = lm;
                default -> {
                    return;
                }
            }
            layerMask |= (1 << ord);
        }

        void clear() {
            layerMask = 0;
            if (solid != null) {
                solid.ready = false;
                solid.vertexBuffer = null;
                solid.indexBuffer = null;
            }
            if (cutout != null) {
                cutout.ready = false;
                cutout.vertexBuffer = null;
                cutout.indexBuffer = null;
            }
            if (translucent != null) {
                translucent.ready = false;
                translucent.vertexBuffer = null;
                translucent.indexBuffer = null;
            }
            animatedSprites = null;
        }
    }

    private static final class BuilderState {
        final int pooledSlot;
        Reference2IntOpenHashMap<BakedQuad> refMap;
        boolean compact;

        BuilderState(int pooledSlot) {
            this.pooledSlot = pooledSlot;
        }
    }

    private static final class CompileContext {
        boolean active;
        int originX, originY, originZ;
        Fluid lastFluid;
        boolean hasBounds;
        float minX, minY, minZ, maxX, maxY, maxZ;
        final BucketData[] layerBuckets = new BucketData[LAYER_COUNT];
        final ReferenceOpenHashSet<SpriteContents> animatedSprites = new ReferenceOpenHashSet<>(8);
        SectionCompiler.Results finishedResults;
        boolean hasLastBuiltCompact;
        boolean lastBuiltCompact;

        final BuilderState[] builderStates = {
            new BuilderState(0), new BuilderState(1), new BuilderState(2)
        };
        final boolean[] builderInUse = new boolean[LAYER_COUNT];

        byte[] qBucket = new byte[128];
        float[] qPlane = new float[128];
        float[] qMinX = new float[128];
        float[] qMinY = new float[128];
        float[] qMinZ = new float[128];
        float[] qMaxX = new float[128];
        float[] qMaxY = new float[128];
        float[] qMaxZ = new float[128];

        byte[] fBucket = new byte[1024];
        final int[] counts = new int[BUCKET_COUNT];
        final int[] cursor = new int[BUCKET_COUNT];
        ByteBuffer scratchBuf;

        void begin(SectionPos pos) {
            active = true;
            originX = pos.minBlockX();
            originY = pos.minBlockY();
            originZ = pos.minBlockZ();
            lastFluid = null;
            finishedResults = null;
            hasLastBuiltCompact = false;
            clearOutputs();
            for (int i = 0; i < LAYER_COUNT; i++) {
                if (builderInUse[i]) {
                    if (builderStates[i].refMap != null) {
                        builderStates[i].refMap.clear();
                    }
                    builderInUse[i] = false;
                }
            }
        }

        void clearOutputs() {
            hasBounds = false;
            minX = Float.POSITIVE_INFINITY;
            minY = Float.POSITIVE_INFINITY;
            minZ = Float.POSITIVE_INFINITY;
            maxX = Float.NEGATIVE_INFINITY;
            maxY = Float.NEGATIVE_INFINITY;
            maxZ = Float.NEGATIVE_INFINITY;
            layerBuckets[0] = null;
            layerBuckets[1] = null;
            layerBuckets[2] = null;
            animatedSprites.clear();
        }

        void ensureQuadCapacity(int n) {
            if (n <= qBucket.length) {
                return;
            }
            int cap = Math.max(n, qBucket.length << 1);
            qBucket = new byte[cap];
            qPlane = new float[cap];
            qMinX = new float[cap];
            qMinY = new float[cap];
            qMinZ = new float[cap];
            qMaxX = new float[cap];
            qMaxY = new float[cap];
            qMaxZ = new float[cap];
        }

        void ensureFaceCapacity(int n) {
            if (n > fBucket.length) {
                fBucket = new byte[Math.max(n, fBucket.length << 1)];
            }
        }

        long ensureScratchBytes(int bytes) {
            if (scratchBuf == null || scratchBuf.capacity() < bytes) {
                int cap = Math.max(65_536, Integer.highestOneBit(Math.max(1, bytes - 1)) << 1);
                if (cap < bytes) {
                    cap = bytes;
                }
                // Managed direct ByteBuffer so worker-thread termination reclaims memory cleanly.
                scratchBuf = ByteBuffer.allocateDirect(cap).order(ByteOrder.nativeOrder());
            }
            return MemoryUtil.memAddress0(scratchBuf);
        }
    }

    private static final class FastLightCache {
        private static final int DIM = 20;
        private static final int SIZE = DIM * DIM * DIM;
        private static final int FB_MASK = 255;

        private final int[] colorVal = new int[SIZE];
        private final short[] colorStamp = new short[SIZE];
        private final float[] shadeVal = new float[SIZE];
        private final short[] shadeStamp = new short[SIZE];

        private final long[] fbColorKey = new long[FB_MASK + 1];
        private final int[] fbColorVal = new int[FB_MASK + 1];
        private final short[] fbColorStamp = new short[FB_MASK + 1];

        private final long[] fbShadeKey = new long[FB_MASK + 1];
        private final float[] fbShadeVal = new float[FB_MASK + 1];
        private final short[] fbShadeStamp = new short[FB_MASK + 1];

        private short stamp = 1;
        private boolean anchored;
        private int baseX, baseY, baseZ;
        private Object lastGetter;

        void reset() {
            lastGetter = null;
            anchored = false;
            int next = (stamp & 0xFFFF) + 1;
            if (next > 0xFFFF) {
                Arrays.fill(colorStamp, (short) 0);
                Arrays.fill(shadeStamp, (short) 0);
                Arrays.fill(fbColorStamp, (short) 0);
                Arrays.fill(fbShadeStamp, (short) 0);
                next = 1;
            }
            stamp = (short) next;
        }

        private void ensureAnchor(Object getter, int x, int y, int z) {
            if (getter != lastGetter) {
                reset();
                lastGetter = getter;
            }
            if (!anchored) {
                CompileContext ctx = TL_COMPILE.get();
                if (ctx.active) {
                    baseX = ctx.originX - 2;
                    baseY = ctx.originY - 2;
                    baseZ = ctx.originZ - 2;
                } else {
                    baseX = (x & ~15) - 2;
                    baseY = (y & ~15) - 2;
                    baseZ = (z & ~15) - 2;
                }
                anchored = true;
            }
        }

        int getPacked(BlockAndLightGetter getter, BlockPos pos) {
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();
            ensureAnchor(getter, x, y, z);
            int dx = x - baseX;
            int dy = y - baseY;
            int dz = z - baseZ;
            short s = stamp;
            if ((dx | dy | dz) >= 0 && dx < DIM && dy < DIM && dz < DIM) {
                int idx = (dy * DIM + dz) * DIM + dx;
                if (colorStamp[idx] == s) {
                    if (STATS_ENABLED) STAT_LIGHT_HITS.incrementAndGet();
                    return colorVal[idx];
                }
                int v = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(getter, pos);
                colorVal[idx] = v;
                colorStamp[idx] = s;
                if (STATS_ENABLED) STAT_LIGHT_MISSES.incrementAndGet();
                return v;
            }
            long key = pos.asLong();
            int slot = mixSlot(key);
            if (fbColorStamp[slot] == s && fbColorKey[slot] == key) {
                if (STATS_ENABLED) STAT_LIGHT_HITS.incrementAndGet();
                return fbColorVal[slot];
            }
            int v = LightCoordsUtil.BrightnessGetter.DEFAULT.packedBrightness(getter, pos);
            fbColorKey[slot] = key;
            fbColorVal[slot] = v;
            fbColorStamp[slot] = s;
            if (STATS_ENABLED) STAT_LIGHT_MISSES.incrementAndGet();
            return v;
        }

        float getShade(BlockState state, BlockAndTintGetter getter, BlockPos pos) {
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();
            ensureAnchor(getter, x, y, z);
            int dx = x - baseX;
            int dy = y - baseY;
            int dz = z - baseZ;
            short s = stamp;
            if ((dx | dy | dz) >= 0 && dx < DIM && dy < DIM && dz < DIM) {
                int idx = (dy * DIM + dz) * DIM + dx;
                if (shadeStamp[idx] == s) {
                    if (STATS_ENABLED) STAT_LIGHT_HITS.incrementAndGet();
                    return shadeVal[idx];
                }
                float v = state.getShadeBrightness(getter, pos);
                shadeVal[idx] = v;
                shadeStamp[idx] = s;
                if (STATS_ENABLED) STAT_LIGHT_MISSES.incrementAndGet();
                return v;
            }
            long key = pos.asLong();
            int slot = mixSlot(key);
            if (fbShadeStamp[slot] == s && fbShadeKey[slot] == key) {
                if (STATS_ENABLED) STAT_LIGHT_HITS.incrementAndGet();
                return fbShadeVal[slot];
            }
            float v = state.getShadeBrightness(getter, pos);
            fbShadeKey[slot] = key;
            fbShadeVal[slot] = v;
            fbShadeStamp[slot] = s;
            if (STATS_ENABLED) STAT_LIGHT_MISSES.incrementAndGet();
            return v;
        }

        private static int mixSlot(long key) {
            long h = key ^ (key >>> 30);
            h *= 0xBF58476D1CE4E5B9L;
            h ^= (h >>> 27);
            return (int) h & FB_MASK;
        }
    }

    private static final class GroupBuilder {
        GpuBuffer vb;
        GpuBuffer ib;
        IndexType it;
        int[] cmds = new int[256 * INDIRECT_CMD_INTS];
        int cmdCount;

        void reset(GpuBuffer vb, GpuBuffer ib, IndexType it) {
            this.vb = vb;
            this.ib = ib;
            this.it = it;
            this.cmdCount = 0;
        }

        void clearBufferRefs() {
            this.vb = null;
            this.ib = null;
            this.it = null;
        }

        void clearRefs() {
            this.vb = null;
            this.ib = null;
            this.it = null;
            this.cmdCount = 0;
        }

        void addCmd(int indexCount, int instanceCount, int firstIndex, int baseVertex, int baseInstance) {
            int p = cmdCount * INDIRECT_CMD_INTS;
            if (p + INDIRECT_CMD_INTS > cmds.length) {
                cmds = Arrays.copyOf(cmds, cmds.length << 1);
            }
            cmds[p] = indexCount;
            cmds[p + 1] = instanceCount;
            cmds[p + 2] = firstIndex;
            cmds[p + 3] = baseVertex;
            cmds[p + 4] = baseInstance;
            cmdCount++;
        }
    }

    private record RetiredRing(MappableRingBuffer ring, GpuFence fence) {}

    private static final class FencedRing {
        private final Supplier<String> label;
        private final int usage;
        private final int minBytes;
        private MappableRingBuffer ring;
        private boolean usedCurrent;

        FencedRing(String label, int usage, int minBytes) {
            this.label = () -> label;
            this.usage = usage;
            this.minBytes = minBytes;
        }

        GpuBuffer acquireForWrite(int neededBytes, List<RetiredRing> retired) {
            if (ring == null || neededBytes > ring.size()) {
                if (ring != null) {
                    GpuFence fence = usedCurrent
                        ? RenderSystem.getDevice().createCommandEncoder().createFence()
                        : null;
                    retired.add(new RetiredRing(ring, fence));
                }
                int cap = Math.max(minBytes, nextPow2(neededBytes));
                ring = new MappableRingBuffer(label, usage, cap);
                usedCurrent = true;
                return ring.currentBuffer();
            }
            if (usedCurrent) {
                ring.rotate();
            }
            usedCurrent = true;
            return ring.currentBuffer();
        }

        void close() {
            if (ring != null) {
                ring.close();
                ring = null;
            }
            usedCurrent = false;
        }

        private static int nextPow2(int v) {
            if (v <= 1) {
                return 1;
            }
            int h = Integer.highestOneBit(v - 1);
            return h >= (1 << 30) ? v : (h << 1);
        }
    }

    private static final class DrawState {
        final FencedRing drawDataRing = new FencedRing(
            "Marrow Terrain DrawData",
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_MAP_WRITE,
            131_072);
        final FencedRing terrainUboRing = new FencedRing(
            "Marrow Terrain UBO", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, 256);
        final List<RetiredRing> retired = new ArrayList<>(4);

        final Matrix4f scratchProj = new Matrix4f();
        final Matrix4f scratchMvp = new Matrix4f();
        final float[] frustumPlanes = new float[24];

        // Candidate section scratch arrays (reused across rebuilds).
        MeshMeta[] candMeta = new MeshMeta[1024];
        SectionRenderDispatcher.RenderSection[] candSec = new SectionRenderDispatcher.RenderSection[1024];
        // Emitted ChunkSectionInfo entries currently fading (vis < 1.0f), for fade-only updates.
        SectionRenderDispatcher.RenderSection[] fadeSecs = new SectionRenderDispatcher.RenderSection[64];
        int[] fadeInfoIdx = new int[64];
        int fadeCount;
        int cachedInfoBytes;
        int cachedIndirectBaseOffset;
        int cachedTotalCmds;
        int[] candOx = new int[1024];
        int[] candOy = new int[1024];
        int[] candOz = new int[1024];
        float[] candVis = new float[1024];
        long[] opaqueSortKeys = new long[1024];
        int opaqueCount;
        int[] transIndices = new int[1024];

        // Optional native batch-cull scratch arrays.
        int[] hookOrigins = new int[0];
        byte[] hookKeep = new byte[0];

        // Flat ChunkSectionInfo scratch (6 ints = 24 B per entry).
        int[] infoInts = new int[1024 * 6];
        int infoCount;

        // Per-layer draw groups (typically 1-2 per layer).
        final GroupBuilder[][] groups = {
            new GroupBuilder[4], new GroupBuilder[4], new GroupBuilder[4]
        };
        final int[] groupCounts = new int[LAYER_COUNT];

        final ReferenceOpenHashSet<SpriteContents> animScratch = new ReferenceOpenHashSet<>(32);

        // O(1) cache fields.
        boolean cacheValid;
        SectionRenderDispatcher cachedDispatcher;
        long cachedVisEpoch;
        long cachedMeshEpoch;
        boolean cachedSortTranslucent;
        long cachedFadeDurationMs;
        long cachedFadeNowMs;
        boolean cachedAnyFading;
        boolean cachedUseFrustum;
        boolean cachedZZeroToOne;
        boolean cachedUseFogCull;
        float cachedFogRdEnd;
        float cachedFogEnvEnd;
        boolean cachedCloudsActive;
        float cachedCloudHeight;
        float cachedCloudCullDist;
        float cachedBucketEps;
        SectionCullHook cachedCullHook;
        final Matrix4f cachedMvp = new Matrix4f();
        final Matrix4f cachedModelView = new Matrix4f();
        int cachedTexW = -1;
        int cachedTexH = -1;
        double cachedCamX, cachedCamY, cachedCamZ;
        double validMinX, validMaxX, validMinY, validMaxY, validMinZ, validMaxZ;
        double cachedCullSlackSq;
        int cachedMaxIndices;
        GpuBufferSlice cachedUboSlice;
        GpuBufferSlice cachedSectionInfoSlice;
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> cachedDrawMap;
        ChunkSectionsToRender.DrawIndirect cachedResult;

        boolean isCameraValid(double x, double y, double z) {
            if (x == cachedCamX && y == cachedCamY && z == cachedCamZ) {
                return true;
            }
            if (x < validMinX || x > validMaxX
                || y < validMinY || y > validMaxY
                || z < validMinZ || z > validMaxZ) {
                return false;
            }
            if (Double.isInfinite(cachedCullSlackSq)) {
                return true;
            }
            if (cachedCullSlackSq <= 0.0) {
                return false;
            }
            double dx = x - cachedCamX;
            double dy = y - cachedCamY;
            double dz = z - cachedCamZ;
            return (dx * dx + dy * dy + dz * dz) < cachedCullSlackSq;
        }

        void ensureCandidateCapacity(int n) {
            opaqueCount = 0;
            if (n <= candMeta.length) {
                return;
            }
            int cap = Math.max(n, candMeta.length << 1);
            candMeta = new MeshMeta[cap];
            candSec = new SectionRenderDispatcher.RenderSection[cap];
            candOx = new int[cap];
            candOy = new int[cap];
            candOz = new int[cap];
            candVis = new float[cap];
            opaqueSortKeys = new long[cap];
            transIndices = new int[cap];
        }

        void ensureHookCapacity(int n) {
            if (n > hookKeep.length) {
                int cap = Math.max(n, Math.max(256, hookKeep.length << 1));
                hookKeep = new byte[cap];
                hookOrigins = new int[cap * 3];
            }
        }

        void resetGroups() {
            for (int ord = 0; ord < LAYER_COUNT; ord++) {
                int gc = groupCounts[ord];
                GroupBuilder[] gs = groups[ord];
                for (int i = 0; i < gc; i++) {
                    gs[i].clearRefs();
                }
                groupCounts[ord] = 0;
            }
        }

        GroupBuilder findOrAddGroup(
            int ord, GpuBuffer vb, GpuBuffer ib, IndexType it, boolean contiguousOnly
        ) {
            GroupBuilder[] gs = groups[ord];
            int gc = groupCounts[ord];
            if (contiguousOnly) {
                if (gc > 0) {
                    GroupBuilder last = gs[gc - 1];
                    if (last.vb == vb && last.ib == ib && last.it == it) {
                        return last;
                    }
                }
            } else {
                for (int i = 0; i < gc; i++) {
                    GroupBuilder g = gs[i];
                    if (g.vb == vb && g.ib == ib && g.it == it) {
                        return g;
                    }
                }
            }
            if (gc == gs.length) {
                gs = Arrays.copyOf(gs, gc << 1);
                groups[ord] = gs;
            }
            GroupBuilder g = gs[gc];
            if (g == null) {
                g = new GroupBuilder();
                gs[gc] = g;
            }
            g.reset(vb, ib, it);
            groupCounts[ord] = gc + 1;
            return g;
        }

        int pushSectionInfo(int x, int y, int z, float vis, int vOff, int bOff) {
            int idx = infoCount++;
            int p = idx * 6;
            if (p + 6 > infoInts.length) {
                infoInts = Arrays.copyOf(infoInts, infoInts.length << 1);
            }
            infoInts[p] = x;
            infoInts[p + 1] = y;
            infoInts[p + 2] = z;
            infoInts[p + 3] = Float.floatToRawIntBits(vis);
            infoInts[p + 4] = vOff;
            infoInts[p + 5] = bOff;
            return idx;
        }

        GpuBuffer uploadDrawData(int infoBytes, int indirectBaseOffset, int totalCmds) {
            int cmdBytes = totalCmds * INDIRECT_CMD_BYTES;
            int totalBytes = cmdBytes > 0 ? (indirectBaseOffset + cmdBytes) : infoBytes;
            if (totalBytes <= 0) {
                return null;
            }
            GpuBuffer buf = drawDataRing.acquireForWrite(totalBytes, retired);
            try (GpuBufferSlice.MappedView mv = buf.map(0L, totalBytes, false, true)) {
                ByteBuffer data = mv.data();
                if (data.isDirect()) {
                    MemorySegment dst = MemorySegment.ofBuffer(data);
                    if (infoBytes > 0) {
                        MemorySegment.copy(infoInts, 0, dst, ValueLayout.JAVA_INT_UNALIGNED, 0L, infoCount * 6);
                    }
                    if (cmdBytes > 0) {
                        long off = indirectBaseOffset;
                        for (int ord = 0; ord < LAYER_COUNT; ord++) {
                            int gc = groupCounts[ord];
                            GroupBuilder[] gs = groups[ord];
                            for (int g = 0; g < gc; g++) {
                                GroupBuilder gb = gs[g];
                                int ints = gb.cmdCount * INDIRECT_CMD_INTS;
                                if (ints > 0) {
                                    MemorySegment.copy(gb.cmds, 0, dst, ValueLayout.JAVA_INT_UNALIGNED, off, ints);
                                    off += (long) ints << 2;
                                }
                            }
                        }
                    }
                } else {
                    data.order(ByteOrder.LITTLE_ENDIAN);
                    int infoIntsLen = infoCount * 6;
                    for (int i = 0; i < infoIntsLen; i++) {
                        data.putInt(i << 2, infoInts[i]);
                    }
                    int pos = indirectBaseOffset;
                    for (int ord = 0; ord < LAYER_COUNT; ord++) {
                        int gc = groupCounts[ord];
                        GroupBuilder[] gs = groups[ord];
                        for (int g = 0; g < gc; g++) {
                            GroupBuilder gb = gs[g];
                            int ints = gb.cmdCount * INDIRECT_CMD_INTS;
                            int[] src = gb.cmds;
                            for (int i = 0; i < ints; i++) {
                                data.putInt(pos, src[i]);
                                pos += 4;
                            }
                        }
                    }
                }
            }
            return buf;
        }

        GpuBufferSlice writeTerrainUbo(Matrix4fc mvMat, int texW, int texH) {
            int align = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment());
            int blockSize = Mth.roundToward(DynamicGpuData.TERRAIN_TRANSFORM_UBO_SIZE, align);
            GpuBuffer buf = terrainUboRing.acquireForWrite(blockSize, retired);
            try (GpuBufferSlice.MappedView mv = buf.map(0L, blockSize, false, true)) {
                ByteBuffer data = mv.data();
                if (data.isDirect()) {
                    long a = MemoryUtil.memAddress(data);
                    MemoryUtil.memPutFloat(a, mvMat.m00());
                    MemoryUtil.memPutFloat(a + 4L, mvMat.m01());
                    MemoryUtil.memPutFloat(a + 8L, mvMat.m02());
                    MemoryUtil.memPutFloat(a + 12L, mvMat.m03());
                    MemoryUtil.memPutFloat(a + 16L, mvMat.m10());
                    MemoryUtil.memPutFloat(a + 20L, mvMat.m11());
                    MemoryUtil.memPutFloat(a + 24L, mvMat.m12());
                    MemoryUtil.memPutFloat(a + 28L, mvMat.m13());
                    MemoryUtil.memPutFloat(a + 32L, mvMat.m20());
                    MemoryUtil.memPutFloat(a + 36L, mvMat.m21());
                    MemoryUtil.memPutFloat(a + 40L, mvMat.m22());
                    MemoryUtil.memPutFloat(a + 44L, mvMat.m23());
                    MemoryUtil.memPutFloat(a + 48L, mvMat.m30());
                    MemoryUtil.memPutFloat(a + 52L, mvMat.m31());
                    MemoryUtil.memPutFloat(a + 56L, mvMat.m32());
                    MemoryUtil.memPutFloat(a + 60L, mvMat.m33());
                    MemoryUtil.memPutInt(a + 64L, texW);
                    MemoryUtil.memPutInt(a + 68L, texH);
                } else {
                    data.order(ByteOrder.LITTLE_ENDIAN);
                    mvMat.get(0, data);
                    data.putInt(64, texW);
                    data.putInt(68, texH);
                }
            }
            GpuBufferSlice slice = buf.slice(0L, blockSize);
            cachedUboSlice = slice;
            return slice;
        }

        void reapRetired() {
            if (retired.isEmpty()) {
                return;
            }
            for (int i = retired.size() - 1; i >= 0; i--) {
                RetiredRing rr = retired.get(i);
                if (rr.fence() == null || rr.fence().awaitCompletion(0L)) {
                    if (rr.fence() != null) {
                        rr.fence().close();
                    }
                    rr.ring().close();
                    retired.remove(i);
                }
            }
        }

        void recordFading(int infoIdx, SectionRenderDispatcher.RenderSection sec) {
            if (sec == null) {
                return;
            }
            int n = fadeCount;
            if (n == fadeSecs.length) {
                int cap = n << 1;
                fadeSecs = Arrays.copyOf(fadeSecs, cap);
                fadeInfoIdx = Arrays.copyOf(fadeInfoIdx, cap);
            }
            fadeSecs[n] = sec;
            fadeInfoIdx[n] = infoIdx;
            fadeCount = n + 1;
        }

        void clearFading() {
            if (fadeCount > 0) {
                Arrays.fill(fadeSecs, 0, fadeCount, null);
                fadeCount = 0;
            }
        }

        void invalidateCache() {
            cacheValid = false;
            cachedDispatcher = null;
            cachedDrawMap = null;
            cachedSectionInfoSlice = null;
            cachedResult = null;
            cachedCullHook = null;
            cachedInfoBytes = 0;
            cachedIndirectBaseOffset = 0;
            cachedTotalCmds = 0;
            clearFading();
            resetGroups();
        }

        void close() {
            invalidateCache();
            cachedUboSlice = null;
            cachedTexW = -1;
            cachedTexH = -1;
            for (RetiredRing rr : retired) {
                if (rr.fence() != null) {
                    rr.fence().close();
                }
                rr.ring().close();
            }
            retired.clear();
            drawDataRing.close();
            terrainUboRing.close();
        }
    }
}
