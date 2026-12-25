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
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
import java.util.function.Predicate;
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
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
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
    private static final int SLABS_PER_BUCKET = 16;
    private static final int SUB_BUCKET_UNASSIGNED = 6 * SLABS_PER_BUCKET;
    private static final int SUB_BUCKET_COUNT = SUB_BUCKET_UNASSIGNED + 1;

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
    /** Ablation flag: {@code sw_occ}. */
    public static final boolean DISABLE_SW_OCC = DISABLED.contains("sw_occ") || DISABLED.contains("all");
    /** Ablation flag: {@code terrain_mvp}. */
    public static final boolean DISABLE_TERRAIN_MVP = DISABLED.contains("terrain_mvp") || DISABLED.contains("all");
    /** Ablation flag: {@code bucket_slabs}. */
    public static final boolean DISABLE_BUCKET_SLABS = DISABLED.contains("bucket_slabs") || DISABLED.contains("all");
    /** Ablation flag: {@code frustum_pad}. */
    public static final boolean DISABLE_FRUSTUM_PAD = DISABLED.contains("frustum_pad") || DISABLED.contains("all");
    /** Ablation flag: {@code sw_occ_gate}. */
    public static final boolean DISABLE_SW_OCC_GATE = DISABLED.contains("sw_occ_gate") || DISABLED.contains("all");

    /** Monotonic epoch bumped whenever {@code LevelRenderer.visibleSections} is modified. */
    public static volatile long visibleSectionsEpoch = 1L;
    /** Monotonic epoch bumped whenever any section mesh or GPU buffer allocation changes. */
    public static volatile long meshUploadEpoch = 1L;
    /** Monotonic epoch bumped whenever any {@code SectionUpdateTracker} entry becomes dirty. */
    public static volatile long dirtyMutationEpoch = 1L;
    /** Monotonic epoch bumped whenever an existing opaque section occluder may shrink or vanish. */
    public static volatile long occInvalidateEpoch = 1L;

    private static final VarHandle VH_VIS_EPOCH;
    private static final VarHandle VH_MESH_EPOCH;
    private static final VarHandle VH_DIRTY_EPOCH;
    private static final VarHandle VH_OCC_INV_EPOCH;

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
    private static final float BOUNDS_PAD = 0.05f;
    private static final float FRUSTUM_MARGIN = 0.05f;
    // ~0.85 deg per-side clip-space guard band applied only while actively rotating (0 on static).
    private static final float FRUSTUM_PAD_SCALE = 0.97f;
    private static final int STATIC_UNPAD_FRAMES = 4;
    private static final int OCC_STATIC_STALE_REFRESH = 32;
    private static final long MIN_FRAME_EMA_NS = 50_000L;
    private static final long MAX_FRAME_EMA_NS = 100_000_000L;
    private static final long DEFAULT_SW_OCC_EST_NS = 500_000L;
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

    // Strictly-opaque 16x16x16 compiled section keys (SectionPos.asLong) for empty-mesh occluders.
    private static final Object ALL_OPAQUE_LOCK = new Object();
    private static final LongOpenHashSet ALL_OPAQUE_SECTIONS = new LongOpenHashSet();
    private static volatile boolean hasAnyAllOpaqueSection;
    private static final Predicate<BlockState> NOT_STRICTLY_OPAQUE =
        s -> !(s.canOcclude() && s.isSolidRender() && s.getRenderShape() == RenderShape.MODEL);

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
    private static long statSectionsOccCulled;
    private static long statSectionsHookCulled;
    private static long statSectionsDrawn;
    private static long statQuadsTotal;
    private static long statQuadsDrawn;
    private static long statQuadsBucketCulled;
    private static long statQuadsOccCulled;
    private static long statQuadsUnassigned;
    private static long statQuadsUnbucketed;
    private static long statIndirectCmds;
    private static long statDrawGroups;
    private static long statLastVisSections;
    private static long statLastFrustumCulled;
    private static long statLastFogCulled;
    private static long statLastOccCulled;
    private static long statLastOccQuads;
    private static long statLastOccBoxes;
    private static long statOccRuns;
    private static long statOccReuses;
    private static long statOccSkips;
    private static long statOccNanos;
    private static long statLastQuadsTotal;
    private static long statLastQuadsCulled;
    private static long statLastQuadsUnassigned;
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
            VH_OCC_INV_EPOCH = lookup.findStaticVarHandle(
                RenderpearlTerrainAccel.class, "occInvalidateEpoch", long.class);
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

    /** Atomically increments {@link #occInvalidateEpoch}. */
    public static void bumpOccInvalidateEpoch() {
        VH_OCC_INV_EPOCH.getAndAdd(1L);
    }

    /** Hook for {@code RenderSection.reset} and {@code UberGpuBuffer.close}. */
    public static void bumpMeshAndOccEpoch() {
        VH_OCC_INV_EPOCH.getAndAdd(1L);
        VH_MESH_EPOCH.getAndAdd(1L);
    }

    /**
     * Hook before {@code areturn} of {@code RenderSection.setSectionMesh}.
     * Invalidates cached {@code sw_occ} depth only when replacing an existing occluder mesh
     * (not when a brand-new {@code UNCOMPILED} section finishes compiling).
     */
    public static void onSectionMeshReplaced(SectionMesh oldMesh, SectionRenderDispatcher.RenderSection sec) {
        if (oldMesh instanceof CompiledSectionMesh && oldMesh instanceof MetaHolder mh) {
            MeshMeta meta = (MeshMeta) mh.marrow$getMeta();
            if (meta != null && meta.occMask != 0 && (meta.solid == null || meta.solid.ready)) {
                bumpOccInvalidateEpoch();
            }
        } else if (oldMesh == CompiledSectionMesh.EMPTY && hasAnyAllOpaqueSection
            && sec != null && isAllOpaqueSection(sec.getSectionNode())) {
            bumpOccInvalidateEpoch();
        }
        bumpMeshUploadEpoch();
    }

    /** Invalidates cached draw lists and dirty-scan state on level/geometry reset. */
    public static void onLevelReset() {
        bumpVisibleSectionsEpoch();
        bumpMeshUploadEpoch();
        bumpDirtyMutationEpoch();
        bumpOccInvalidateEpoch();
        DRAW.invalidateCache();
        DRAW.resetAnimIds();
        synchronized (ALL_OPAQUE_LOCK) {
            ALL_OPAQUE_SECTIONS.clear();
            hasAnyAllOpaqueSection = false;
        }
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
        double avgOccUs = statOccRuns > 0
            ? (statOccNanos / 1000.0) / statOccRuns : 0.0;
        long lHits = STAT_LIGHT_HITS.get();
        long lMiss = STAT_LIGHT_MISSES.get();
        double lightHitPct = (lHits + lMiss) > 0 ? (100.0 * lHits) / (lHits + lMiss) : 0.0;
        return String.format(
            Locale.ROOT,
            "[MarrowTerrainAccel] rebuild=%s draw=%s compactQuad=%s mvp=%s shaders(vsh=%s,fsh=%s,samp=%s,earlyZ=%d) "
                + "prepare=%d hits=%d uboHits=%d fadeUpdates=%d rebuilds=%d fadeRebuilds=%d (hit=%.1f%%, avgRebuild=%.1fus cpu=%.1fus up=%.1fus) "
                + "occ(run=%d,reuse=%d,skip=%d,avg=%.1fus) "
                + "sec(vis=%d,nonEmpty=%d,frustumCulled=%d,fogCulled=%d,occCulled=%d,hookCulled=%d,drawn=%d) "
                + "quads(total=%d,drawn=%d,bucketCulled=%d,%.1f%%,occCulled=%d,unassigned=%d,unbucketed=%d) cmds=%d groups=%d "
                + "last(vis=%d,frustum=%d,fog=%d,occ=%d/%dq/%db,quads=%d,culled=%d/%.1f%%,unassigned=%d,cmds=%d,groups=%d) "
                + "uploads(skip=%d,run=%d) dirtyScan(skip=%d,def=%d,full=%d) resort(skip=%d,run=%d) "
                + "compile(sec=%d,bucketed=%d,compactQuads=%d,clamped=%d,lightHit=%.1f%%) "
                + "heaps(v=%dMiB,i=%dMiB,stg=%dMiB) animSprites=%d disabled=%s",
            terrainRebuildEnabled, terrainDrawEnabled, TerrainShaderAccel.compactQuadActive,
            TerrainShaderAccel.terrainMvpActive,
            TerrainShaderAccel.vshPatched, TerrainShaderAccel.fshPatched,
            TerrainShaderAccel.samplingPatched, TerrainShaderAccel.earlyZInjectedCount,
            statPrepareCalls, statCacheHits, statCacheUboOnlyHits, statFadeUpdates, statRebuilds, statFadeRebuilds, hitPct, avgRebuildUs, avgCpuUs, avgUpUs,
            statOccRuns, statOccReuses, statOccSkips, avgOccUs,
            statSectionsVisited, statSectionsNonEmpty, statSectionsFrustumCulled,
            statSectionsFogCulled, statSectionsOccCulled, statSectionsHookCulled, statSectionsDrawn,
            statQuadsTotal, statQuadsDrawn, statQuadsBucketCulled, quadCullPct,
            statQuadsOccCulled, statQuadsUnassigned, statQuadsUnbucketed,
            statIndirectCmds, statDrawGroups,
            statLastVisSections, statLastFrustumCulled, statLastFogCulled,
            statLastOccCulled, statLastOccQuads, statLastOccBoxes,
            statLastQuadsTotal, statLastQuadsCulled, lastQuadCullPct, statLastQuadsUnassigned,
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
        bumpMeshAndOccEpoch();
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
        if ((!terrainRebuildEnabled && !terrainDrawEnabled)
            || !(mesh instanceof MetaHolder holder) || results == null) {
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
                if (ctx.occMask != 0 && !results.blockEntities.isEmpty()) {
                    MeshMeta occOnly = new MeshMeta();
                    copyOccluderMeta(ctx, occOnly);
                    holder.marrow$setMeta(occOnly);
                }
                ctx.clearOutputs();
            }
            return;
        }
        MeshMeta meta = new MeshMeta();
        applyMeshBounds(meta, hasCtx ? ctx : null);
        populateMeshLayers(meta, rendered, hasCtx ? ctx : null);
        if (hasCtx) {
            copyOccluderMeta(ctx, meta);
            if (!ctx.animatedSprites.isEmpty()) {
                meta.animatedSprites = ctx.animatedSprites.toArray(new SpriteContents[0]);
            }
            ctx.clearOutputs();
        }
        holder.marrow$setMeta(meta);
    }

    private static void applyMeshBounds(MeshMeta meta, CompileContext ctx) {
        if (ctx != null && ctx.hasBounds) {
            meta.minX = ctx.minX - BOUNDS_PAD;
            meta.minY = ctx.minY - BOUNDS_PAD;
            meta.minZ = ctx.minZ - BOUNDS_PAD;
            meta.maxX = ctx.maxX + BOUNDS_PAD;
            meta.maxY = ctx.maxY + BOUNDS_PAD;
            meta.maxZ = ctx.maxZ + BOUNDS_PAD;
        } else {
            meta.minX = -1.0f;
            meta.minY = -1.0f;
            meta.minZ = -1.0f;
            meta.maxX = 17.0f;
            meta.maxY = 17.0f;
            meta.maxZ = 17.0f;
        }
    }

    private static void populateMeshLayers(
        MeshMeta meta, Map<ChunkSectionLayer, MeshData> rendered, CompileContext ctx
    ) {
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            MeshData md = rendered.get(LAYERS[ord]);
            if (md == null) {
                continue;
            }
            MeshData.DrawState ds = md.drawState();
            boolean customIdx = md.indexBuffer() != null;
            BucketData bd = ctx != null ? ctx.layerBuckets[ord] : null;
            meta.setLayer(ord, new LayerMeta(ds.indexCount(), ds.indexType(), customIdx, bd));
        }
    }

    private static void copyOccluderMeta(CompileContext ctx, MeshMeta meta) {
        meta.occMask = ctx.occMask;
        meta.occLo = ctx.occLo;
        meta.occHi = ctx.occHi;
        meta.occTouchesBottom = ctx.occTouchesBottom;
    }

    /** Hook at the head of {@code CompiledSectionMesh.close}. */
    public static void onCompiledSectionMeshClose(CompiledSectionMesh mesh) {
        if (mesh instanceof MetaHolder holder) {
            MeshMeta meta = (MeshMeta) holder.marrow$getMeta();
            if (meta != null) {
                if (meta.occMask != 0 && (meta.solid == null || meta.solid.ready)) {
                    bumpOccInvalidateEpoch();
                }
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
                                boolean wasReady = lm.ready;
                                lm.vertexBuffer = null;
                                if (wasReady && ord == LAYER_SOLID && meta.occMask != 0) {
                                    bumpOccInvalidateEpoch();
                                }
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
                    // uploadStagedAllocations calls freeAllocation before inserting brand-new keys;
                    // only invalidate sw_occ when an already-ready solid buffer is actually freed.
                    boolean wasReady = lm.ready;
                    lm.ready = false;
                    if (wasReady && ord == LAYER_SOLID && !isIndex && meta.occMask != 0) {
                        bumpOccInvalidateEpoch();
                    }
                }
            }
            bumpMeshUploadEpoch();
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
        applyMeshBounds(meta, null);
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
     * Redirects {@code DynamicGpuData.writeTerrainTransform} in vanilla's
     * {@code LevelRenderer.prepareChunkRenders} and fallback {@code prepareChunkRendersIndirect}
     * so CPU and GPU stay in lockstep whenever {@link TerrainShaderAccel#terrainMvpActive} is latched.
     */
    public static GpuBufferSlice writeTerrainTransform(
        DynamicGpuData dyn,
        Matrix4fc modelView,
        int texW,
        int texH,
        LevelRenderState levelRenderState,
        OptionsRenderState optionsRenderState
    ) {
        if (!TerrainShaderAccel.terrainMvpActive) {
            return dyn.writeTerrainTransform(modelView, texW, texH);
        }
        DrawState st = DRAW;
        CameraRenderState cam = levelRenderState != null ? levelRenderState.cameraRenderState : null;
        PlayerRenderState player = levelRenderState != null ? levelRenderState.playerRenderState : null;
        computeEffectiveMvp(st.scratchProj, st.scratchMvp, cam, player, optionsRenderState, modelView);
        return dyn.writeTerrainTransform(st.scratchMvp, texW, texH);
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
        st.curTexW = atlasView.getWidth(0);
        st.curTexH = atlasView.getHeight(0);
        st.curSortTranslucent = sortTranslucent;
        st.curDispatcher = levelRenderer.sectionRenderDispatcher();
        initFrameParams(st, modelView, levelRenderState, optionsRenderState, sortTranslucent);
        updateFrameTimingAndMotion(st);

        long visEpoch = visibleSectionsEpoch;
        long meshEpoch = meshUploadEpoch;
        ChunkSectionsToRender out;
        if (isDrawCacheHit(st, levelRenderer, visEpoch, meshEpoch)) {
            if (st.curUseFrustum || st.curUseSwOcc) {
                st.cachedLastSeenMvp.set(st.scratchMvp);
            }
            out = handleCacheHit(st);
        } else {
            st.curPadFrustum = !DISABLE_FRUSTUM_PAD && st.cacheValid
                && (st.curUseFrustum || st.curUseSwOcc)
                && st.curZZeroToOne && st.curEyeAtOrigin
                && st.curCamX == st.cachedCamX && st.curCamY == st.cachedCamY && st.curCamZ == st.cachedCamZ
                && (!matrixEquals(st.scratchMvp, st.cachedLastSeenMvp)
                    || (st.cachedFrustumPadded && st.staticCamFrames < STATIC_UNPAD_FRAMES));
            out = rebuildDrawLists(st, levelRenderer);
        }
        st.curUboMat = null;
        return out;
    }

    private static void initFrameParams(
        DrawState st,
        Matrix4fc modelView,
        LevelRenderState lrs,
        OptionsRenderState opts,
        boolean sortTranslucent
    ) {
        CameraRenderState cam = lrs.cameraRenderState;
        Vec3 camPos = cam != null && cam.pos != null ? cam.pos : Vec3.ZERO;
        st.curCamX = camPos.x;
        st.curCamY = camPos.y;
        st.curCamZ = camPos.z;

        long fadeMs = Util.toMillis(opts.chunkSectionFadeInTime);
        st.curFadeDurationMs = fadeMs;
        st.curNowMs = fadeMs > 0L ? Util.getMillis() : 0L;

        boolean hasCamProj = cam != null && !cam.isFrustumCaptured && cam.projectionMatrix != null;
        boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
        st.curZZeroToOne = zZeroToOne;
        st.curUseFrustum = !DISABLE_FRUSTUM_TIGHT && hasCamProj;
        st.curUseSwOcc = !DISABLE_SW_OCC && zZeroToOne && hasCamProj
            && cam.smartCull && !lrs.renderWireframeTerrain;
        boolean useMvpUbo = TerrainShaderAccel.terrainMvpActive;
        if (st.curUseFrustum || st.curUseSwOcc || useMvpUbo || sectionCullHook != null) {
            computeEffectiveMvp(st.scratchProj, st.scratchMvp, cam, lrs.playerRenderState, opts, modelView);
            st.curEyeAtOrigin = isEyeAtOrigin(st.scratchMvp);
        } else {
            st.curEyeAtOrigin = false;
        }
        st.curUboMat = useMvpUbo ? st.scratchMvp : modelView;
        st.curBucketEps = computeBucketEps(cam, opts);
        initFogParams(st, cam, lrs, opts, sortTranslucent);
    }

    private static float computeBucketEps(CameraRenderState cam, OptionsRenderState opts) {
        float eps = BASE_BUCKET_EPS;
        if (opts.bobView && cam != null && cam.entityRenderState != null
            && cam.entityRenderState.isPlayer) {
            float bob = Math.abs(cam.entityRenderState.bob);
            if (bob > 0.0f) {
                eps += 1.2f * bob;
            }
        }
        return eps;
    }

    private static void initFogParams(
        DrawState st,
        CameraRenderState cam,
        LevelRenderState lrs,
        OptionsRenderState opts,
        boolean sortTranslucent
    ) {
        // Exact fog-end culling is 100% pixel-identical to blitSky when improvedFog is active and !OIT.
        FogData fog = cam != null ? cam.fogData : null;
        boolean useFog = !DISABLE_FOG_CULL && opts.improvedFog && sortTranslucent && fog != null;
        float rdEnd = Float.POSITIVE_INFINITY;
        float envEnd = Float.POSITIVE_INFINITY;
        boolean clouds = false;
        float cloudH = 0.0f;
        float cloudDist = 0.0f;
        if (useFog) {
            if (fog.renderDistanceEnd > 0.0f && fog.renderDistanceEnd < 1.0e6f) {
                rdEnd = Math.max(fog.renderDistanceStart, fog.renderDistanceEnd) + 1.0f;
            }
            if (fog.environmentalEnd > 0.0f && fog.environmentalEnd < 1.0e6f) {
                envEnd = Math.max(fog.environmentalStart, fog.environmentalEnd) + 1.0f;
            }
            if (Float.isInfinite(rdEnd) && Float.isInfinite(envEnd)) {
                useFog = false;
            } else {
                clouds = opts.cloudStatus != CloudStatus.OFF && ARGB.alpha(lrs.cloudColor) > 0;
                if (clouds) {
                    cloudH = lrs.cloudHeight;
                    cloudDist = Math.max(fog.cloudEnd, opts.cloudRange * 16.0f) + 16.0f;
                }
            }
        }
        st.curUseFogCull = useFog;
        st.curFogRdEnd = rdEnd;
        st.curFogEnvEnd = envEnd;
        st.curCloudsActive = clouds;
        st.curCloudHeight = cloudH;
        st.curCloudCullDist = cloudDist;
    }

    private static boolean isDrawCacheHit(
        DrawState st, LevelRenderer levelRenderer, long visEpoch, long meshEpoch
    ) {
        if (DISABLE_TERRAIN_CACHE || !st.cacheValid
            || st.cachedDispatcher != st.curDispatcher
            || st.cachedMeshEpoch != meshEpoch
            || st.cachedSortTranslucent != st.curSortTranslucent
            || st.cachedFadeDurationMs != st.curFadeDurationMs
            || st.cachedUseFrustum != st.curUseFrustum
            || st.cachedUseSwOcc != st.curUseSwOcc
            || st.cachedZZeroToOne != st.curZZeroToOne
            || st.curBucketEps > st.cachedBucketEps
            || st.cachedCullHook != sectionCullHook) {
            return false;
        }
        if (st.cachedAnyFading && st.curNowMs != st.cachedFadeNowMs
            && (DISABLE_FADE_FAST || st.curNowMs <= st.cachedFadeNowMs)) {
            return false;
        }
        if (!isFogCacheMatch(st)) {
            return false;
        }
        if (!isMvpCacheMatch(st)) {
            return false;
        }
        if (!st.isCameraValid(st.curCamX, st.curCamY, st.curCamZ)) {
            return false;
        }
        if (st.cachedVisEpoch != visEpoch
            && !isVisibleSectionsUnchanged(st, levelRenderer.visibleSections(), visEpoch)) {
            return false;
        }
        long de = dirtyMutationEpoch;
        if (st.cachedUsedBelowExtend && st.cachedDirtyEpoch != de) {
            return revalidateExtendedBelow(st, de);
        }
        return true;
    }

    private static boolean revalidateExtendedBelow(DrawState st, long dirtyEpoch) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        if (level == null) {
            return false;
        }
        int n = st.extendedBelowCount;
        long[] keys = st.extendedBelowKeys;
        for (int i = 0; i < n; i++) {
            long k = keys[i];
            if (!isChunkSectionAllOpaque(level, SectionPos.x(k), SectionPos.y(k), SectionPos.z(k))) {
                st.occValid = false;
                return false;
            }
        }
        st.cachedDirtyEpoch = dirtyEpoch;
        st.occDirtyEpoch = dirtyEpoch;
        return true;
    }

    private static boolean isEyeAtOrigin(Matrix4fc m) {
        return m.m30() == 0.0f && m.m31() == 0.0f && m.m33() == 0.0f && m.m32() != 0.0f;
    }

    private static void scaleMvpXy(Matrix4fc src, float s, Matrix4f dst) {
        dst.set(
            src.m00() * s, src.m01() * s, src.m02(), src.m03(),
            src.m10() * s, src.m11() * s, src.m12(), src.m13(),
            src.m20() * s, src.m21() * s, src.m22(), src.m23(),
            src.m30() * s, src.m31() * s, src.m32(), src.m33()
        );
    }

    /**
     * Checks whether the current frame's frustum is equal to the cached frustum, or (during pure
     * rotation around the same pinhole origin) strictly contained inside the cached padded frustum
     * so the cached draw list and {@code sw_occ} result stay 100% pixel-exact with only a UBO update.
     */
    private static boolean isMvpCacheMatch(DrawState st) {
        if (!st.curUseFrustum && !st.curUseSwOcc) {
            return true;
        }
        if (matrixEquals(st.scratchMvp, st.cachedLastSeenMvp)) {
            boolean staleReady = st.cachedOccStale
                && (!st.cachedAnyFading || st.occStaleUploads >= OCC_STATIC_STALE_REFRESH);
            if (st.cachedFrustumPadded || st.cachedSwOccSkipped || staleReady) {
                if (st.staticCamFrames > 0) {
                    if (++st.staticPaddedFrames >= STATIC_UNPAD_FRAMES) {
                        st.forceFreshOcc = st.cachedSwOccSkipped || st.cachedOccStale || st.occPadded;
                        return false;
                    }
                } else {
                    st.staticPaddedFrames = 0;
                }
            }
            return true;
        }
        st.staticPaddedFrames = 0;
        if (DISABLE_FRUSTUM_PAD || !st.cachedFrustumPadded || st.cachedNearFarCulled
            || !st.cachedEyeAtOrigin || !st.curEyeAtOrigin || !st.curZZeroToOne
            || st.curCamX != st.cachedCamX || st.curCamY != st.cachedCamY || st.curCamZ != st.cachedCamZ) {
            return false;
        }
        return isFrustumInsidePadded(st.cachedPadMvp, st.scratchMvp, st.scratchInvMvp, st.scratchRelMvp,
            st.cachedOccCulled > 0);
    }

    /**
     * Returns {@code true} iff all 4 near-plane corner rays of reverse-Z {@code curMvp} lie
     * strictly inside {@code padMvp}'s {@code [-1, 1]^2} clip pyramid (and, when {@code checkOccNear}
     * is set, {@code curMvp}'s near plane does not clip past {@link TerrainSwOccluder#MAX_CLIPPED_Z}).
     */
    static boolean isFrustumInsidePadded(
        Matrix4fc padMvp, Matrix4fc curMvp, Matrix4f scratchInv, Matrix4f scratchRel, boolean checkOccNear
    ) {
        float det = curMvp.determinant();
        if (!Float.isFinite(det) || Math.abs(det) < 1.0e-18f) {
            return false;
        }
        curMvp.invert(scratchInv);
        padMvp.mul(scratchInv, scratchRel);
        for (int c = 0; c < 4; c++) {
            float sx = (c & 1) == 0 ? -1.0f : 1.0f;
            float sy = (c & 2) == 0 ? -1.0f : 1.0f;
            float qw = scratchInv.m03() * sx + scratchInv.m13() * sy + scratchInv.m23() + scratchInv.m33();
            if (!(qw > 0.0f)) {
                return false;
            }
            float cw = scratchRel.m03() * sx + scratchRel.m13() * sy + scratchRel.m23() + scratchRel.m33();
            if (!(cw > 0.0f)) {
                return false;
            }
            float lim = cw * 0.999f;
            float cx = scratchRel.m00() * sx + scratchRel.m10() * sy + scratchRel.m20() + scratchRel.m30();
            float cy = scratchRel.m01() * sx + scratchRel.m11() * sy + scratchRel.m21() + scratchRel.m31();
            if (Math.abs(cx) > lim || Math.abs(cy) > lim) {
                return false;
            }
            if (checkOccNear) {
                float cz = scratchRel.m02() * sx + scratchRel.m12() * sy + scratchRel.m22() + scratchRel.m32();
                if (cz < cw * TerrainSwOccluder.MAX_CLIPPED_Z) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isVisibleSectionsUnchanged(
        DrawState st, ObjectArrayList<SectionRenderDispatcher.RenderSection> visList, long visEpoch
    ) {
        int n = visList.size();
        if (n != st.cachedVisSize) {
            return false;
        }
        Object[] cur = visList.elements();
        Object[] prev = st.cachedVisSecs;
        for (int i = 0; i < n; i++) {
            if (cur[i] != prev[i]) {
                return false;
            }
        }
        st.cachedVisEpoch = visEpoch;
        return true;
    }

    private static boolean isFogCacheMatch(DrawState st) {
        if (st.cachedUseFogCull != st.curUseFogCull) {
            return false;
        }
        if (!st.curUseFogCull) {
            return true;
        }
        if (st.cachedFogRdEnd != st.curFogRdEnd
            || st.cachedFogEnvEnd != st.curFogEnvEnd
            || st.cachedCloudsActive != st.curCloudsActive) {
            return false;
        }
        return !st.curCloudsActive
            || (st.cachedCloudHeight == st.curCloudHeight
                && st.cachedCloudCullDist == st.curCloudCullDist);
    }

    private static ChunkSectionsToRender handleCacheHit(DrawState st) {
        Matrix4fc uboMat = st.curUboMat;
        int texW = st.curTexW;
        int texH = st.curTexH;
        if (st.cachedAnyFading && st.curNowMs != st.cachedFadeNowMs) {
            return updateFadeOnly(st, uboMat, texW, texH, st.curNowMs, st.curFadeDurationMs);
        }
        if (st.cachedMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.cachedMaxIndices);
        }
        if (st.cachedTexW == texW && st.cachedTexH == texH && matrixEquals(uboMat, st.cachedModelView)) {
            statCacheHits++;
            return st.cachedResult;
        }
        // Only the 72 B TerrainUniform changed (e.g. rotation with frustum_tight/sw_occ disabled).
        GpuBufferSlice uboSlice = st.writeTerrainUbo(uboMat, texW, texH);
        st.cachedModelView.set(uboMat);
        st.cachedTexW = texW;
        st.cachedTexH = texH;
        st.cachedResult = new ChunkSectionsToRender.DrawIndirect(
            uboSlice, st.cachedDrawMap, st.cachedMaxIndices, st.cachedSectionInfoSlice
        );
        statCacheUboOnlyHits++;
        return st.cachedResult;
    }

    /**
     * Fade-only fast path: updates only the 4-byte {@code ChunkVisibility} float of still-fading
     * sections in {@code st.infoInts} and re-uploads the cached {@code ChunkSectionInfo} and
     * identical {@code IndexedDraw} arrays into the next {@code drawDataRing} slot, skipping
     * section culling, sorting, and draw-command construction.
     */
    private static ChunkSectionsToRender updateFadeOnly(
        DrawState st,
        Matrix4fc uboMat,
        int texW,
        int texH,
        long nowMs,
        long fadeDurationMs
    ) {
        boolean changed = refreshFadeVisibilities(st, nowMs, fadeDurationMs);
        if (st.cachedMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.cachedMaxIndices);
        }
        boolean uboSame = st.cachedUboSlice != null && st.cachedTexW == texW && st.cachedTexH == texH
            && matrixEquals(uboMat, st.cachedModelView);
        if (!changed && uboSame) {
            statFadeUpdates++;
            return st.cachedResult;
        }
        if (changed) {
            int infoBytes = st.cachedInfoBytes;
            int totalCmds = st.cachedTotalCmds;
            GpuBuffer drawDataBuf = st.uploadDrawData(infoBytes, st.cachedIndirectBaseOffset, totalCmds);
            st.cachedSectionInfoSlice = (drawDataBuf != null && infoBytes > 0)
                ? drawDataBuf.slice(0L, infoBytes) : null;
            if (totalCmds > 0 && drawDataBuf != null && st.cachedDrawMap != null) {
                st.cachedDrawMap = remapDrawMap(st.cachedDrawMap, drawDataBuf);
            }
        }
        GpuBufferSlice uboSlice = uboSame ? st.cachedUboSlice : resolveTerrainUbo(st, uboMat, texW, texH);
        st.cachedResult = new ChunkSectionsToRender.DrawIndirect(
            uboSlice, st.cachedDrawMap, st.cachedMaxIndices, st.cachedSectionInfoSlice
        );
        statFadeUpdates++;
        return st.cachedResult;
    }

    private static boolean refreshFadeVisibilities(DrawState st, long nowMs, long fadeDurationMs) {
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
        // Once the last fading occluder reaches full opacity, rebuild once so sw_occ can use it.
        if (keep == 0 && st.cachedHadFadingOccluder) {
            st.cachedOccStale = true;
        }
        return changed;
    }

    private static EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> remapDrawMap(
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> prevMap,
        GpuBuffer drawDataBuf
    ) {
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> nextMap =
            new EnumMap<>(ChunkSectionLayer.class);
        for (int ord = 0; ord < LAYER_COUNT; ord++) {
            ChunkSectionLayer layer = LAYERS[ord];
            List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect> prevList = prevMap.get(layer);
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
        return nextMap;
    }

    /**
     * Zero-per-section-allocation draw-list rebuild split into compact helpers so C2 compiles each
     * stage independently without large OSR recompilations.
     */
    private static ChunkSectionsToRender rebuildDrawLists(DrawState st, LevelRenderer levelRenderer) {
        boolean timeRebuild = STATS_ENABLED || (st.curUseSwOcc && !DISABLE_SW_OCC_GATE);
        long t0 = timeRebuild ? System.nanoTime() : 0L;
        st.beginRebuild();
        SectionCullHook hook = sectionCullHook;
        if (canReuseSwOcc(st, hook)) {
            // Keep the exact frustum that built occ.zbuf so later uboOnlyHit checks stay sound.
            st.curReuseOcc = true;
            st.curPadFrustum = st.occPadded;
            st.scratchCullMvp.set(st.occMvp);
        } else if (st.curPadFrustum) {
            scaleMvpXy(st.scratchMvp, FRUSTUM_PAD_SCALE, st.scratchCullMvp);
        } else if (st.curUseFrustum || st.curUseSwOcc || hook != null) {
            st.scratchCullMvp.set(st.scratchMvp);
        }
        if (st.curUseFrustum || hook != null) {
            extractFrustumPlanes(st.scratchCullMvp, st.curZZeroToOne, st.frustumPlanes);
        }
        if (st.curDispatcher != null) {
            collectAndEmitLocked(st, levelRenderer, hook);
        } else {
            st.snapshotVisibleSections(null, 0);
        }
        long tCpu = timeRebuild ? System.nanoTime() : 0L;
        if (timeRebuild) {
            long baseNs = Math.max(1_000L, Math.min(20_000_000L, (tCpu - t0) - st.curOccNs));
            long ema = st.emaBaseRebuildNs;
            st.emaBaseRebuildNs = ema == 0L ? baseNs : ema + ((baseNs - ema) >> 3);
        }
        ChunkSectionsToRender.DrawIndirect result = uploadAndBuildResult(st);
        publishAnimatedSprites(st);
        commitCacheState(st, hook, result);
        recordRebuildStats(st, t0, tCpu);
        return result;
    }

    private static void collectAndEmitLocked(
        DrawState st, LevelRenderer levelRenderer, SectionCullHook hook
    ) {
        SectionRenderDispatcher dispatcher = st.curDispatcher;
        dispatcher.lock();
        try {
            // Read epochs under copyLock so concurrent worker updates after unlock invalidate next frame.
            st.curVisEpoch = visibleSectionsEpoch;
            st.curMeshEpoch = meshUploadEpoch;
            st.curDirtyEpoch = dirtyMutationEpoch;
            st.curOccInvEpoch = occInvalidateEpoch;

            collectCandidates(st, dispatcher, levelRenderer.visibleSections());
            if (hook != null && st.curCandCount > 0) {
                applyCullHook(st, hook);
            }
            int opaqueCount = st.opaqueCount;
            if (!DISABLE_FTB_SORT && opaqueCount > 1 && st.curOpaqueUnsorted) {
                sortOpaqueKeys(st.opaqueSortKeys, opaqueCount);
            }
            if (st.curUseSwOcc && st.curCandCount > 0) {
                runSwOcclusion(st, hook);
            }
            collectAnimatedSprites(st);
            emitOpaqueCandidates(st);
            emitTranslucentCandidates(st);

            int candCount = st.curCandCount;
            if (candCount > 0) {
                Arrays.fill(st.candMeta, 0, candCount, null);
                Arrays.fill(st.candSec, 0, candCount, null);
            }
        } finally {
            dispatcher.unlock();
        }
    }

    private static void collectCandidates(
        DrawState st,
        SectionRenderDispatcher dispatcher,
        ObjectArrayList<SectionRenderDispatcher.RenderSection> visList
    ) {
        int visSize = visList.size();
        Object[] visElems = visList.elements();
        st.curVisited = visSize;
        st.ensureCandidateCapacity(visSize);
        st.snapshotVisibleSections(visElems, visSize);
        boolean useSwOcc = st.curUseSwOcc;
        for (int i = 0; i < visSize; i++) {
            SectionRenderDispatcher.RenderSection sec =
                (SectionRenderDispatcher.RenderSection) visElems[i];
            SectionMesh rawMesh = sec.getSectionMesh();
            if (rawMesh instanceof CompiledSectionMesh csm) {
                visitCompiledSection(st, dispatcher, sec, csm);
            } else if (rawMesh == CompiledSectionMesh.UNCOMPILED) {
                st.curAnyUncompiled = true;
            } else if (useSwOcc && rawMesh == CompiledSectionMesh.EMPTY
                && isAllOpaqueSection(sec.getSectionNode())) {
                BlockPos o = sec.getRenderOrigin();
                st.pushEmptyOccluder(o.getX(), o.getY(), o.getZ());
            }
        }
    }

    private static void visitCompiledSection(
        DrawState st,
        SectionRenderDispatcher dispatcher,
        SectionRenderDispatcher.RenderSection sec,
        CompiledSectionMesh csm
    ) {
        MeshMeta meta = getOrInitMeshMeta(dispatcher, csm);
        if (meta == null) {
            return;
        }
        if (meta.layerMask == 0) {
            if (st.curUseSwOcc && meta.isAllOpaque()) {
                BlockPos o = sec.getRenderOrigin();
                st.pushEmptyOccluder(o.getX(), o.getY(), o.getZ());
            }
            return;
        }
        st.curNonEmpty++;
        BlockPos origin = sec.getRenderOrigin();
        int ox = origin.getX();
        int oy = origin.getY();
        int oz = origin.getZ();
        float relX = (float) (ox - st.curCamX);
        float relY = (float) (oy - st.curCamY);
        float relZ = (float) (oz - st.curCamZ);
        float bMinX = relX + meta.minX;
        float bMinY = relY + meta.minY;
        float bMinZ = relZ + meta.minZ;
        float bMaxX = relX + meta.maxX;
        float bMaxY = relY + meta.maxY;
        float bMaxZ = relZ + meta.maxZ;
        if (st.curUseFrustum && isFrustumCulled(st, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ)) {
            return;
        }
        if (st.curUseFogCull && isFogCulled(st, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, oy + meta.maxY)) {
            return;
        }
        recordCandidate(st, sec, meta, ox, oy, oz, relX, relY, relZ);
    }

    private static boolean isFrustumCulled(
        DrawState st, float minX, float minY, float minZ, float maxX, float maxY, float maxZ
    ) {
        float[] p = st.frustumPlanes;
        // On padded rotation frustums, test only the 4 side planes so near/far never block reuse.
        int limit = st.curPadFrustum ? 16 : 24;
        for (int off = 0; off < limit; off += 4) {
            float a = p[off], b = p[off + 1], c = p[off + 2];
            float px = a >= 0.0f ? maxX : minX;
            float py = b >= 0.0f ? maxY : minY;
            float pz = c >= 0.0f ? maxZ : minZ;
            float dist = a * px + b * py + c * pz + p[off + 3];
            if (dist < 0.0f) {
                st.curFrustumCulled++;
                st.curMinCullSlack = Math.min(st.curMinCullSlack, -dist);
                if (off >= 16) {
                    st.curNearFarCulled = true;
                }
                return true;
            }
        }
        return false;
    }

    private static boolean isFogCulled(
        DrawState st,
        float bMinX, float bMinY, float bMinZ,
        float bMaxX, float bMaxY, float bMaxZ,
        double secMaxY
    ) {
        float dx = Math.max(0.0f, Math.max(bMinX, -bMaxX));
        float dy = Math.max(0.0f, Math.max(bMinY, -bMaxY));
        float dz = Math.max(0.0f, Math.max(bMinZ, -bMaxZ));
        float distXZSq = dx * dx + dz * dz;
        boolean cylFogged = distXZSq >= st.curFogRdEndSq || dy >= st.curFogRdEnd;
        if (!cylFogged && (distXZSq + dy * dy) < st.curFogEnvEndSq) {
            return false;
        }
        boolean usedCloudRay = false;
        if (st.curCloudsActive) {
            if (!isCloudSafeForFogCull(st, distXZSq, secMaxY)) {
                return false;
            }
            usedCloudRay = true;
        }
        st.curFogCulled++;
        if (usedCloudRay) {
            st.curMinCullSlack = 0.0;
        } else {
            float slack = cylFogged
                ? Math.max(0.0f, Math.max((float) Math.sqrt(distXZSq), dy) - st.curFogRdEnd)
                : Math.max(0.0f, (float) Math.sqrt(distXZSq + dy * dy) - st.curFogEnvEnd);
            st.curMinCullSlack = Math.min(st.curMinCullSlack, slack);
        }
        return true;
    }

    private static boolean isCloudSafeForFogCull(DrawState st, float distXZSq, double secMaxY) {
        double camY = st.curCamY;
        double cloudBottom = st.curCloudHeight - 1.0;
        if (camY < cloudBottom && secMaxY <= camY) {
            return true;
        }
        float distXZ = (float) Math.sqrt(distXZSq);
        float cullDist = st.curCloudCullDist;
        if (distXZ >= cullDist) {
            return true;
        }
        return camY < cloudBottom && secMaxY < cloudBottom
            && distXZ * (cloudBottom - camY) >= cullDist * (secMaxY - camY);
    }

    private static void recordCandidate(
        DrawState st,
        SectionRenderDispatcher.RenderSection sec,
        MeshMeta meta,
        int ox, int oy, int oz,
        float relX, float relY, float relZ
    ) {
        long fadeMs = st.curFadeDurationMs;
        float vis = fadeMs > 0L ? sec.getVisibility(st.curNowMs, fadeMs) : 1.0f;
        boolean fading = vis < 1.0f;
        st.curAnyFading |= fading;
        int ci = st.curCandCount++;
        st.candMeta[ci] = meta;
        st.candSec[ci] = fading ? sec : null;
        st.candOx[ci] = ox;
        st.candOy[ci] = oy;
        st.candOz[ci] = oz;
        st.candVis[ci] = vis;
        if ((meta.layerMask & 0x3) != 0) {
            long key = ci & 0xFFFFFFFFL;
            if (!DISABLE_FTB_SORT) {
                float cx = relX + 8.0f;
                float cy = relY + 8.0f;
                float cz = relZ + 8.0f;
                float distSq = Math.max(0.0f, cx * cx + cy * cy + cz * cz);
                key |= ((long) Float.floatToRawIntBits(distSq) << 32);
                if (st.opaqueCount > 0 && key < st.curPrevOpaqueKey) {
                    st.curOpaqueUnsorted = true;
                }
                st.curPrevOpaqueKey = key;
            }
            st.opaqueSortKeys[st.opaqueCount++] = key;
        }
        if ((meta.layerMask & 0x4) != 0) {
            st.transIndices[st.curTransCount++] = ci;
        }
    }

    private static void applyCullHook(DrawState st, SectionCullHook hook) {
        int candCount = st.curCandCount;
        st.ensureHookCapacity(candCount);
        for (int ci = 0; ci < candCount; ci++) {
            int p = ci * 3;
            st.hookOrigins[p] = st.candOx[ci];
            st.hookOrigins[p + 1] = st.candOy[ci];
            st.hookOrigins[p + 2] = st.candOz[ci];
            st.hookKeep[ci] = 1;
        }
        boolean applied = hook.cull(
            candCount, st.hookOrigins, st.frustumPlanes,
            st.curCamX, st.curCamY, st.curCamZ, st.hookKeep);
        if (applied) {
            st.curHasKeepMask = true;
            st.curMinCullSlack = 0.0;
            int culled = 0;
            for (int ci = 0; ci < candCount; ci++) {
                if (st.hookKeep[ci] == 0) {
                    culled++;
                }
            }
            st.curHookCulled = culled;
        }
    }

    private static void updateFrameTimingAndMotion(DrawState st) {
        if (st.curUseSwOcc && !DISABLE_SW_OCC_GATE) {
            long nowNs = System.nanoTime();
            long prevNs = st.lastPrepareNs;
            st.lastPrepareNs = nowNs;
            if (prevNs != 0L) {
                long dt = Math.max(MIN_FRAME_EMA_NS, Math.min(MAX_FRAME_EMA_NS, nowNs - prevNs));
                long ema = st.emaFrameNs;
                if (ema == 0L) {
                    st.emaFrameNs = dt;
                } else {
                    // Cap upward step so a single hitch does not flip sw_occ on mid-spike.
                    long capped = Math.min(dt, ema << 1);
                    st.emaFrameNs = ema + ((capped - ema) >> 4);
                }
            }
        }
        boolean hasMvp = st.curUseFrustum || st.curUseSwOcc;
        if (!st.hasPrevCam) {
            st.hasPrevCam = true;
            st.staticCamFrames = 2;
            st.lastMotionTranslated = false;
            st.curTranslating = false;
        } else {
            boolean camMoved = st.curCamX != st.prevCamX
                || st.curCamY != st.prevCamY
                || st.curCamZ != st.prevCamZ;
            boolean mvpMoved = hasMvp && !matrixEquals(st.scratchMvp, st.prevMvp);
            if (camMoved) {
                st.staticCamFrames = 0;
                st.lastMotionTranslated = true;
                st.curTranslating = true;
            } else if (mvpMoved) {
                st.staticCamFrames = 0;
                st.lastMotionTranslated = false;
                st.curTranslating = false;
            } else {
                if (st.staticCamFrames < 1_000_000) {
                    st.staticCamFrames++;
                }
                st.curTranslating = st.staticCamFrames < 2 && st.lastMotionTranslated;
            }
        }
        st.prevCamX = st.curCamX;
        st.prevCamY = st.curCamY;
        st.prevCamZ = st.curCamZ;
        if (hasMvp) {
            st.prevMvp.set(st.scratchMvp);
        }
    }

    /**
     * Returns {@code true} when {@code st.swOcc}'s existing reverse-Z depth buffer can be reused
     * without re-rasterizing: no existing occluder could have shrunk/vanished, camera pinhole is
     * identical, and the current frustum equals or lies strictly inside {@code st.occMvp}.
     */
    private static boolean canReuseSwOcc(DrawState st, SectionCullHook hook) {
        if (!st.curUseSwOcc || st.curForceFreshOcc || !st.occValid
            || hook != null || st.occCullHook != null
            || st.curDispatcher != st.occDispatcher
            || occInvalidateEpoch != st.occInvEpoch
            || st.curCamX != st.occCamX || st.curCamY != st.occCamY || st.curCamZ != st.occCamZ
            || st.curFadeDurationMs != st.occFadeDurationMs
            || st.curUseFogCull != st.occUseFogCull
            || (st.curUseFogCull && (st.curFogRdEnd != st.occFogRdEnd
                || st.curFogEnvEnd != st.occFogEnvEnd
                || st.curCloudsActive != st.occCloudsActive))) {
            return false;
        }
        if (st.staticCamFrames >= STATIC_UNPAD_FRAMES
            && (st.occPadded || st.occStaleUploads >= OCC_STATIC_STALE_REFRESH)) {
            return false;
        }
        if (matrixEquals(st.scratchMvp, st.occMvp)) {
            return true;
        }
        return st.occPadded && !st.occNearFarCulled
            && st.occEyeAtOrigin && st.curEyeAtOrigin && st.curZZeroToOne
            && isFrustumInsidePadded(st.occMvp, st.scratchMvp, st.scratchInvMvp, st.scratchRelMvp, true);
    }

    private static boolean shouldRunFreshSwOcc(DrawState st) {
        if (DISABLE_SW_OCC_GATE || !st.cacheValid || st.curForceFreshOcc || st.staticCamFrames >= 2) {
            return true;
        }
        long frameNs = st.emaFrameNs;
        if (frameNs <= 0L) {
            return true;
        }
        long occNs = st.emaSwOccNs > 0L ? st.emaSwOccNs : DEFAULT_SW_OCC_EST_NS;
        if (st.curTranslating) {
            // Running sw_occ while translating zeroes minCullSlack and forces a full rebuild next frame.
            return (occNs + st.emaBaseRebuildNs) * 8L <= frameNs;
        }
        // Pure rotation amortizes a padded zbuf across many uboHits and additive-upload reuses,
        // so allow up to 1.0x frame time when padded (0.33x when unpadded).
        long rotBudget = st.curPadFrustum ? frameNs : frameNs / 3L;
        if (occNs <= rotBudget) {
            st.rotOccSkipStreak = 0;
            return true;
        }
        // Rare probe during pure rotation in case C2 finished compiling TerrainSwOccluder after settle.
        if (occNs <= frameNs * 4L && ++st.rotOccSkipStreak >= 64) {
            st.rotOccSkipStreak = 0;
            return true;
        }
        return false;
    }

    private static void runSwOcclusion(DrawState st, SectionCullHook hook) {
        TerrainSwOccluder occ = st.swOcc;
        if (st.curReuseOcc && tryReuseSwOcclusion(st, occ)) {
            return;
        }
        if (!shouldRunFreshSwOcc(st)) {
            statOccSkips++;
            st.curSwOccSkipped = true;
            return;
        }
        long t0 = System.nanoTime();
        st.occValid = false;
        st.extendedBelowCount = 0;
        st.curUsedBelowExtend = false;
        st.curUsedChunkBelow = false;
        if (!occ.begin(st.scratchCullMvp, st.curCamX, st.curCamY, st.curCamZ)) {
            return;
        }
        feedSwOccluders(st, occ);
        int boxes = occ.buildAndRasterize();
        long dt = System.nanoTime() - t0;
        st.curOccNs = dt;
        st.curOccBoxes = boxes;
        recordSwOccTiming(st, dt);
        commitOccCache(st, hook, boxes);
        if (occ.hasOccluders()) {
            testSwOcclusionCandidates(st, occ);
        }
    }

    private static boolean tryReuseSwOcclusion(DrawState st, TerrainSwOccluder occ) {
        if (st.curOccInvEpoch != st.occInvEpoch) {
            return false;
        }
        if (st.occUsedChunkBelow && (st.curAnyUncompiled || st.curAnyFading)) {
            return false;
        }
        if (st.occUsedBelowExtend && st.occDirtyEpoch != st.curDirtyEpoch
            && !revalidateExtendedBelow(st, st.curDirtyEpoch)) {
            return false;
        }
        if (st.curMeshEpoch != st.occMeshEpoch) {
            st.occStaleUploads++;
        }
        st.curOccStale = st.occStaleUploads > 0 || (st.occHadFadingOccluder && !st.curAnyFading);
        st.curHadFadingOccluder = st.occHadFadingOccluder;
        st.curUsedBelowExtend = st.occUsedBelowExtend;
        st.curOccBoxes = st.occBoxes;
        statOccReuses++;
        if (occ.hasOccluders()) {
            testSwOcclusionCandidates(st, occ);
        }
        return true;
    }

    private static void recordSwOccTiming(DrawState st, long dt) {
        statOccRuns++;
        statOccNanos += Math.max(0L, dt);
        long clamped = Math.max(1_000L, Math.min(20_000_000L, dt));
        long ema = st.emaSwOccNs;
        if (ema == 0L) {
            st.emaSwOccNs = clamped;
        } else {
            // Decay cold-JIT/GC outliers quickly; stay symmetric (1/4) in steady state.
            int shift = (clamped << 1) < ema ? 1 : 2;
            st.emaSwOccNs = ema + ((clamped - ema) >> shift);
        }
    }

    private static void commitOccCache(DrawState st, SectionCullHook hook, int boxes) {
        st.occValid = true;
        st.occDispatcher = st.curDispatcher;
        st.occCullHook = hook;
        st.occInvEpoch = st.curOccInvEpoch;
        st.occMeshEpoch = st.curMeshEpoch;
        st.occDirtyEpoch = st.curDirtyEpoch;
        st.occCamX = st.curCamX;
        st.occCamY = st.curCamY;
        st.occCamZ = st.curCamZ;
        st.occFadeDurationMs = st.curFadeDurationMs;
        st.occUseFogCull = st.curUseFogCull;
        st.occCloudsActive = st.curCloudsActive;
        st.occFogRdEnd = st.curFogRdEnd;
        st.occFogEnvEnd = st.curFogEnvEnd;
        st.occMvp.set(st.scratchCullMvp);
        st.occPadded = st.curPadFrustum;
        st.occEyeAtOrigin = st.curEyeAtOrigin;
        st.occNearFarCulled = st.curNearFarCulled;
        st.occUsedBelowExtend = st.curUsedBelowExtend;
        st.occUsedChunkBelow = st.curUsedChunkBelow;
        st.occHadFadingOccluder = st.curHadFadingOccluder;
        st.occBoxes = boxes;
        st.occStaleUploads = 0;
        st.curOccStale = false;
    }

    private static void feedSwOccluders(DrawState st, TerrainSwOccluder occ) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        int emptyN = st.emptyOccCount;
        int[] eXyz = st.emptyOccXyz;
        for (int i = 0; i < emptyN; i++) {
            int p = i * 3;
            int ox = eXyz[p], oy = eXyz[p + 1], oz = eXyz[p + 2];
            if (level == null || isChunkSectionAllOpaque(level, ox >> 4, oy >> 4, oz >> 4)) {
                if (level != null) {
                    st.pushExtendedBelow(SectionPos.asLong(ox >> 4, oy >> 4, oz >> 4));
                }
                occ.addFullSection(ox, oy, oz);
            }
        }
        boolean canExtendBelow = level != null && !st.curAnyUncompiled && !st.curAnyFading;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        int candCount = st.curCandCount;
        for (int ci = 0; ci < candCount; ci++) {
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            if (meta.occMask == 0) {
                continue;
            }
            if (st.candVis[ci] < 1.0f) {
                st.curHadFadingOccluder = true;
                continue;
            }
            LayerMeta solid = meta.solid;
            if (solid != null && !solid.ready) {
                continue;
            }
            int ox = st.candOx[ci], oy = st.candOy[ci], oz = st.candOz[ci];
            int extendDown = (canExtendBelow && meta.occTouchesBottom)
                ? computeBelowExtend(st, level, ox >> 4, oy >> 4, oz >> 4) : 0;
            occ.addSection(ox, oy, oz, meta.occMask, meta.occLo, meta.occHi, extendDown);
        }
    }

    private static void testSwOcclusionCandidates(DrawState st, TerrainSwOccluder occ) {
        int candCount = st.curCandCount;
        double camX = st.curCamX, camY = st.curCamY, camZ = st.curCamZ;
        boolean hasMask = st.curHasKeepMask;
        for (int ci = 0; ci < candCount; ci++) {
            if (hasMask && st.hookKeep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            float rx = (float) (st.candOx[ci] - camX);
            float ry = (float) (st.candOy[ci] - camY);
            float rz = (float) (st.candOz[ci] - camZ);
            if (!occ.isOccluded(rx + meta.minX, ry + meta.minY, rz + meta.minZ,
                rx + meta.maxX, ry + meta.maxY, rz + meta.maxZ)) {
                continue;
            }
            if (!hasMask) {
                st.ensureHookCapacity(candCount);
                Arrays.fill(st.hookKeep, 0, candCount, (byte) 1);
                hasMask = true;
                st.curHasKeepMask = true;
            }
            st.hookKeep[ci] = 0;
            st.curOccCulled++;
            st.curOccQuads += meta.totalFaces();
        }
        if (st.curOccCulled > 0) {
            st.curMinCullSlack = 0.0;
        }
    }

    private static int computeBelowExtend(DrawState st, ClientLevel level, int sx, int sy, int sz) {
        if (!isChunkSectionAllOpaque(level, sx, sy - 1, sz)) {
            return 0;
        }
        st.curUsedChunkBelow = true;
        st.pushExtendedBelow(SectionPos.asLong(sx, sy - 1, sz));
        if (isChunkSectionAllOpaque(level, sx, sy - 2, sz)) {
            st.pushExtendedBelow(SectionPos.asLong(sx, sy - 2, sz));
            return 32;
        }
        return 16;
    }

    private static boolean isChunkSectionAllOpaque(ClientLevel level, int sx, int sy, int sz) {
        int minSy = level.getMinSectionY();
        if (sy < minSy || sy > level.getMaxSectionY()) {
            return false;
        }
        LevelChunk chunk = level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
        if (chunk == null) {
            return false;
        }
        LevelChunkSection sec = chunk.getSection(sy - minSy);
        return sec != null && !sec.hasOnlyAir() && !sec.maybeHas(NOT_STRICTLY_OPAQUE);
    }

    private static void collectAnimatedSprites(DrawState st) {
        int candCount = st.curCandCount;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        int stamp = st.nextAnimStamp();
        int gen = st.animIdGen;
        int[] seen = st.animSeenStamp;
        for (int ci = 0; ci < candCount; ci++) {
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            SpriteContents[] anim = meta.animatedSprites;
            if (anim == null) {
                continue;
            }
            int[] ids = meta.animSpriteIds;
            if (ids == null || meta.animIdGen != gen) {
                ids = st.assignAnimIds(meta, anim);
                seen = st.animSeenStamp;
            }
            for (int j = 0, n = ids.length; j < n; j++) {
                int id = ids[j];
                if (seen[id] != stamp) {
                    seen[id] = stamp;
                    st.pushAnimSprite(anim[j], id);
                }
            }
        }
    }

    private static void emitOpaqueCandidates(DrawState st) {
        int opaqueCount = st.opaqueCount;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        for (int oi = 0; oi < opaqueCount; oi++) {
            int ci = (int) st.opaqueSortKeys[oi];
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            boolean e0 = emitOpaqueLayer(st, ci, LAYER_SOLID, meta.solid);
            boolean e1 = emitOpaqueLayer(st, ci, LAYER_CUTOUT, meta.cutout);
            if (e0 || e1) {
                st.curSectionsDrawn++;
            }
        }
    }

    private static boolean emitOpaqueLayer(DrawState st, int ci, int ord, LayerMeta lm) {
        if (lm == null || !lm.ready || lm.indexCount <= 0) {
            return false;
        }
        int fc = lm.faceCount;
        st.curQuadsTotal += fc;
        BucketData bd = (!DISABLE_FACE_BUCKETS && !lm.hasCustomIndexBuffer) ? lm.buckets : null;
        if (bd == null) {
            st.curQuadsUnbucketed += fc;
            emitUnbucketedLayer(st, ci, ord, lm, false);
            return true;
        }
        st.curQuadsUnassigned += bd.c6;
        int ox = st.candOx[ci], oy = st.candOy[ci], oz = st.candOz[ci];
        int visMask = computeBucketVisMask(st, bd, ox, oy, oz);
        if (visMask == 0) {
            st.curQuadsCulled += fc;
            return false;
        }
        float vis = st.candVis[ci];
        int infoIdx = st.pushSectionInfo(ox, oy, oz, vis, lm.vertexTexelOffset, lm.bakedTexelOffset);
        if (vis < 1.0f) {
            st.recordFading(infoIdx, st.candSec[ci]);
        }
        GroupBuilder gb = st.findOrAddOpaqueGroup(ord, lm.vertexBuffer);
        int drawn = emitBucketRuns(st, gb, bd, visMask, infoIdx, ox, oy, oz);
        st.curQuadsDrawn += drawn;
        st.curQuadsCulled += (fc - drawn);
        return drawn > 0;
    }

    /**
     * Branchless 7-bucket visibility mask and exact camera-validity box update.
     * Empty buckets store {@code -Inf} (neg) or {@code +Inf} (pos), making them exact no-ops
     * without one-sided per-axis branches that trigger C2 {@code unstable_if} deopts on pan.
     */
    private static int computeBucketVisMask(DrawState st, BucketData bd, int ox, int oy, int oz) {
        double eps = st.curBucketEps;
        int mask = testNegAxis(st, 0, st.curCamX, ox + bd.maxNegX + eps, 1 << BUCKET_NEG_X);
        mask |= testPosAxis(st, 0, st.curCamX, ox + bd.minPosX - eps, 1 << BUCKET_POS_X);
        mask |= testNegAxis(st, 1, st.curCamY, oy + bd.maxNegY + eps, 1 << BUCKET_NEG_Y);
        mask |= testPosAxis(st, 1, st.curCamY, oy + bd.minPosY - eps, 1 << BUCKET_POS_Y);
        mask |= testNegAxis(st, 2, st.curCamZ, oz + bd.maxNegZ + eps, 1 << BUCKET_NEG_Z);
        mask |= testPosAxis(st, 2, st.curCamZ, oz + bd.minPosZ - eps, 1 << BUCKET_POS_Z);
        mask |= ((-bd.c6) >>> 31) << BUCKET_UNASSIGNED;
        return mask;
    }

    private static int testNegAxis(DrawState st, int axis, double cam, double t, int bit) {
        long negMask = Double.doubleToRawLongBits((cam - t) + 0.0) >> 63;
        double curMin = st.curValidMin[axis];
        double curMax = st.curValidMax[axis];
        long minB = Double.doubleToRawLongBits(curMin);
        long maxB = Double.doubleToRawLongBits(curMax);
        long newMaxB = Double.doubleToRawLongBits(Math.min(curMax, t));
        long newMinB = Double.doubleToRawLongBits(Math.max(curMin, t));
        st.curValidMax[axis] = Double.longBitsToDouble((negMask & newMaxB) | (~negMask & maxB));
        st.curValidMin[axis] = Double.longBitsToDouble((~negMask & newMinB) | (negMask & minB));
        return ((int) negMask) & bit;
    }

    private static int testPosAxis(DrawState st, int axis, double cam, double t, int bit) {
        long posMask = Double.doubleToRawLongBits((t - cam) + 0.0) >> 63;
        double curMin = st.curValidMin[axis];
        double curMax = st.curValidMax[axis];
        long minB = Double.doubleToRawLongBits(curMin);
        long maxB = Double.doubleToRawLongBits(curMax);
        long newMinB = Double.doubleToRawLongBits(Math.max(curMin, t));
        long newMaxB = Double.doubleToRawLongBits(Math.min(curMax, t));
        st.curValidMin[axis] = Double.longBitsToDouble((posMask & newMinB) | (~posMask & minB));
        st.curValidMax[axis] = Double.longBitsToDouble((~posMask & newMaxB) | (posMask & maxB));
        return ((int) posMask) & bit;
    }

    private static int emitBucketRuns(
        DrawState st, GroupBuilder gb, BucketData bd, int visMask, int infoIdx,
        int ox, int oy, int oz
    ) {
        int runStart = -1;
        int runEnd = -1;
        int layerDrawn = 0;
        int[] pStart = bd.physStart;
        int[] pCount = bd.physCount;
        char[] slabs = bd.slabStarts;
        for (int p = 0; p < BUCKET_COUNT; p++) {
            int b = EMIT_ORDER[p];
            if ((visMask & (1 << b)) == 0) {
                continue;
            }
            int bc = pCount[p];
            if (bc == 0) {
                continue;
            }
            int bs = pStart[p];
            int be = bs + bc;
            if (slabs != null && b < 6) {
                long span = trimBucketSlabs(st, slabs, b, bs, be, ox, oy, oz);
                bs = (int) span;
                be = (int) (span >>> 32);
                if (bs >= be) {
                    continue;
                }
            }
            layerDrawn += (be - bs);
            if (runStart < 0) {
                runStart = bs;
            } else if (bs != runEnd) {
                gb.addCmd((runEnd - runStart) * 6, 1, runStart * 6, 0, infoIdx);
                runStart = bs;
            }
            runEnd = be;
        }
        if (runStart >= 0) {
            int endIdx = runEnd * 6;
            gb.addCmd((runEnd - runStart) * 6, 1, runStart * 6, 0, infoIdx);
            st.curMaxIndices = Math.max(st.curMaxIndices, endIdx);
        }
        return layerDrawn;
    }

    /**
     * Trims a visible directional bucket to its front-facing 1-block plane slabs when the
     * camera straddles the section along that axis. Packs {@code (be << 32) | bs}.
     */
    private static long trimBucketSlabs(
        DrawState st, char[] slabs, int b, int bs, int be, int ox, int oy, int oz
    ) {
        int axis = b >>> 1;
        int origin = axis == 0 ? ox : (axis == 1 ? oy : oz);
        double cam = axis == 0 ? st.curCamX : (axis == 1 ? st.curCamY : st.curCamZ);
        double eps = st.curBucketEps;
        if ((b & 1) == 0) {
            // NEG slab s in 0..14 holds plane <= s + 1; cull s < first <= cam - origin - eps.
            double cut = (cam - origin) - eps;
            if (cut >= 1.0) {
                int first = Math.min(15, (int) Math.floor(cut));
                int newBs = slabs[(b << 4) | first];
                if (newBs > bs) {
                    bs = newBs;
                    st.curValidMin[axis] = Math.max(st.curValidMin[axis], origin + first + eps);
                }
            }
        } else {
            // POS slab s in 1..15 holds plane >= s; cull s >= end >= cam - origin + eps.
            double cut = (cam - origin) + eps;
            if (cut <= 15.0) {
                int end = Math.max(1, (int) Math.ceil(cut));
                int newBe = slabs[(b << 4) | end];
                if (newBe < be) {
                    be = newBe;
                    st.curValidMax[axis] = Math.min(st.curValidMax[axis], origin + end - eps);
                }
            }
        }
        return ((long) be << 32) | (bs & 0xFFFFFFFFL);
    }

    private static void emitUnbucketedLayer(
        DrawState st, int ci, int ord, LayerMeta lm, boolean contiguous
    ) {
        float vis = st.candVis[ci];
        int infoIdx = st.pushSectionInfo(
            st.candOx[ci], st.candOy[ci], st.candOz[ci], vis,
            lm.vertexTexelOffset, lm.bakedTexelOffset);
        if (vis < 1.0f) {
            st.recordFading(infoIdx, st.candSec[ci]);
        }
        boolean custom = lm.hasCustomIndexBuffer;
        GroupBuilder gb = st.findOrAddGroup(
            ord, lm.vertexBuffer, custom ? lm.indexBuffer : null, custom ? lm.indexType : null, contiguous);
        gb.addCmd(lm.indexCount, 1, custom ? lm.firstIndex : 0, 0, infoIdx);
        if (!custom) {
            st.curMaxIndices = Math.max(st.curMaxIndices, lm.indexCount);
        }
        st.curQuadsDrawn += lm.faceCount;
    }

    private static void emitTranslucentCandidates(DrawState st) {
        int transCount = st.curTransCount;
        boolean sort = st.curSortTranslucent;
        boolean hasMask = st.curHasKeepMask;
        byte[] keep = st.hookKeep;
        for (int ti = 0; ti < transCount; ti++) {
            int ci = st.transIndices[sort ? (transCount - 1 - ti) : ti];
            if (hasMask && keep[ci] == 0) {
                continue;
            }
            MeshMeta meta = st.candMeta[ci];
            LayerMeta lm = meta.translucent;
            if (lm == null || !lm.ready || lm.indexCount <= 0) {
                continue;
            }
            st.curQuadsTotal += lm.faceCount;
            emitUnbucketedLayer(st, ci, LAYER_TRANSLUCENT, lm, sort);
            if ((meta.layerMask & 0x3) == 0) {
                st.curSectionsDrawn++;
            }
        }
    }

    private static ChunkSectionsToRender.DrawIndirect uploadAndBuildResult(DrawState st) {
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
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> drawMap =
            buildDrawMap(st, totalCmds > 0 ? drawDataBuf : null, indirectBaseOffset);
        GpuBufferSlice uboSlice = resolveTerrainUbo(st, st.curUboMat, st.curTexW, st.curTexH);
        if (st.curMaxIndices > 0) {
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(st.curMaxIndices);
        }
        st.cachedInfoBytes = infoBytes;
        st.cachedIndirectBaseOffset = indirectBaseOffset;
        st.cachedTotalCmds = totalCmds;
        st.curTotalGroups = totalGroups;
        st.cachedDrawMap = drawMap;
        st.cachedSectionInfoSlice = sectionInfoSlice;
        return new ChunkSectionsToRender.DrawIndirect(uboSlice, drawMap, st.curMaxIndices, sectionInfoSlice);
    }

    private static EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> buildDrawMap(
        DrawState st, GpuBuffer indirectBuf, long cmdByteOffset
    ) {
        EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> drawMap =
            new EnumMap<>(ChunkSectionLayer.class);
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
        return drawMap;
    }

    private static GpuBufferSlice resolveTerrainUbo(DrawState st, Matrix4fc uboMat, int texW, int texH) {
        if (st.cachedUboSlice != null && st.cachedTexW == texW && st.cachedTexH == texH
            && matrixEquals(uboMat, st.cachedModelView)) {
            return st.cachedUboSlice;
        }
        GpuBufferSlice slice = st.writeTerrainUbo(uboMat, texW, texH);
        st.cachedModelView.set(uboMat);
        st.cachedTexW = texW;
        st.cachedTexH = texH;
        return slice;
    }

    private static void commitCacheState(
        DrawState st, SectionCullHook hook, ChunkSectionsToRender.DrawIndirect result
    ) {
        st.cacheValid = !DISABLE_TERRAIN_CACHE;
        st.cachedDispatcher = st.curDispatcher;
        st.cachedVisEpoch = st.curVisEpoch;
        st.cachedMeshEpoch = st.curMeshEpoch;
        st.cachedDirtyEpoch = st.curDirtyEpoch;
        st.cachedUsedBelowExtend = st.curUsedBelowExtend;
        st.cachedHadFadingOccluder = st.curHadFadingOccluder;
        st.cachedSortTranslucent = st.curSortTranslucent;
        st.cachedFadeDurationMs = st.curFadeDurationMs;
        st.cachedFadeNowMs = st.curNowMs;
        st.cachedAnyFading = st.fadeCount > 0;
        st.cachedUseFrustum = st.curUseFrustum;
        st.cachedUseSwOcc = st.curUseSwOcc;
        st.cachedZZeroToOne = st.curZZeroToOne;
        st.cachedUseFogCull = st.curUseFogCull;
        st.cachedFogRdEnd = st.curFogRdEnd;
        st.cachedFogEnvEnd = st.curFogEnvEnd;
        st.cachedCloudsActive = st.curCloudsActive;
        st.cachedCloudHeight = st.curCloudHeight;
        st.cachedCloudCullDist = st.curCloudCullDist;
        st.cachedBucketEps = st.curBucketEps;
        st.cachedCullHook = hook;
        st.cachedSwOccSkipped = st.curSwOccSkipped;
        st.cachedOccStale = st.curOccStale;
        st.cachedMaxIndices = st.curMaxIndices;
        st.cachedResult = result;
        commitCacheFrustumAndCam(st);
    }

    private static void commitCacheFrustumAndCam(DrawState st) {
        if (st.curUseFrustum || st.curUseSwOcc) {
            st.cachedMvp.set(st.scratchMvp);
            st.cachedLastSeenMvp.set(st.scratchMvp);
            st.cachedPadMvp.set(st.scratchCullMvp);
        }
        st.cachedFrustumPadded = st.curPadFrustum;
        st.cachedEyeAtOrigin = st.curEyeAtOrigin;
        st.cachedNearFarCulled = st.curNearFarCulled;
        st.cachedOccCulled = st.curOccCulled;
        st.staticPaddedFrames = 0;
        st.cachedCamX = st.curCamX;
        st.cachedCamY = st.curCamY;
        st.cachedCamZ = st.curCamZ;
        st.validMinX = st.curValidMin[0];
        st.validMaxX = st.curValidMax[0];
        st.validMinY = st.curValidMin[1];
        st.validMaxY = st.curValidMax[1];
        st.validMinZ = st.curValidMin[2];
        st.validMaxZ = st.curValidMax[2];
        double slack = st.curMinCullSlack;
        st.cachedCullSlackSq = Double.isInfinite(slack)
            ? Double.POSITIVE_INFINITY
            : (slack <= 0.0 ? 0.0 : slack * slack);
    }

    private static void recordRebuildStats(DrawState st, long t0, long tCpu) {
        statRebuilds++;
        if (st.curAnyFading) {
            statFadeRebuilds++;
        }
        if (STATS_ENABLED) {
            long tEnd = System.nanoTime();
            statRebuildNanos += tEnd - t0;
            statRebuildCpuNanos += tCpu - t0;
            statRebuildUploadNanos += tEnd - tCpu;
        }
        statSectionsVisited += st.curVisited;
        statSectionsNonEmpty += st.curNonEmpty;
        statSectionsFrustumCulled += st.curFrustumCulled;
        statSectionsFogCulled += st.curFogCulled;
        statSectionsOccCulled += st.curOccCulled;
        statSectionsHookCulled += st.curHookCulled;
        statSectionsDrawn += st.curSectionsDrawn;
        statQuadsTotal += st.curQuadsTotal;
        statQuadsDrawn += st.curQuadsDrawn;
        statQuadsBucketCulled += st.curQuadsCulled;
        statQuadsOccCulled += st.curOccQuads;
        statQuadsUnassigned += st.curQuadsUnassigned;
        statQuadsUnbucketed += st.curQuadsUnbucketed;
        statIndirectCmds += st.cachedTotalCmds;
        statDrawGroups += st.curTotalGroups;
        statLastVisSections = st.curVisited;
        statLastFrustumCulled = st.curFrustumCulled;
        statLastFogCulled = st.curFogCulled;
        statLastOccCulled = st.curOccCulled;
        statLastOccQuads = st.curOccQuads;
        statLastOccBoxes = st.curOccBoxes;
        statLastQuadsTotal = st.curQuadsTotal;
        statLastQuadsCulled = st.curQuadsCulled;
        statLastQuadsUnassigned = st.curQuadsUnassigned;
        statLastIndirectCmds = st.cachedTotalCmds;
        statLastDrawGroups = st.curTotalGroups;
    }

    private static void publishAnimatedSprites(DrawState st) {
        int count = st.animCount;
        if (count == 0) {
            if (st.prevAnimCount != 0 || visibleAnimatedSpritesEpoch == 0L) {
                st.prevAnimCount = 0;
                Object[] empty = new Object[0];
                visibleAnimatedSpriteSet = Set.of();
                visibleAnimatedSprites = empty;
                long ep = ++visibleAnimatedSpritesEpoch;
                AnimatedSpriteAccel.updateVisibleTerrainSprites(empty, ep);
            }
            return;
        }
        if (count == st.prevAnimCount && st.prevAnimIdsAllStamped()) {
            Arrays.fill(st.animList, 0, count, null);
            return;
        }
        Object[] arr = new Object[count];
        ReferenceOpenHashSet<SpriteContents> copy = new ReferenceOpenHashSet<>(count);
        if (st.prevAnimIds.length < count) {
            st.prevAnimIds = new int[Math.max(count, st.prevAnimIds.length << 1)];
        }
        for (int i = 0; i < count; i++) {
            SpriteContents sc = st.animList[i];
            st.animList[i] = null;
            arr[i] = sc;
            copy.add(sc);
            st.prevAnimIds[i] = st.animListIds[i];
        }
        st.prevAnimCount = count;
        visibleAnimatedSpriteSet = Collections.unmodifiableSet(copy);
        visibleAnimatedSprites = arr;
        if (count > statPeakAnimSprites) {
            statPeakAnimSprites = count;
        }
        long ep = ++visibleAnimatedSpritesEpoch;
        AnimatedSpriteAccel.updateVisibleTerrainSprites(arr, ep);
    }

    /**
     * Sorts front-to-back opaque section keys. Uses insertion sort for small or nearly-sorted
     * arrays (with a bounded shift budget) and falls back to {@link Arrays#sort} otherwise.
     */
    private static void sortOpaqueKeys(long[] arr, int len) {
        if (len <= 48) {
            insertionSortKeys(arr, len, Integer.MAX_VALUE);
            return;
        }
        if (!insertionSortKeys(arr, len, len << 2)) {
            Arrays.sort(arr, 0, len);
        }
    }

    private static boolean insertionSortKeys(long[] arr, int len, int maxShifts) {
        int shifts = 0;
        for (int i = 1; i < len; i++) {
            long v = arr[i];
            if (v >= arr[i - 1]) {
                continue;
            }
            int j = i - 1;
            do {
                arr[j + 1] = arr[j];
                j--;
                shifts++;
            } while (j >= 0 && arr[j] > v);
            arr[j + 1] = v;
            if (shifts > maxShifts) {
                return false;
            }
        }
        return true;
    }

    /**
     * Computes the exact {@code ProjMat * ModelViewMat} sent to {@code core/terrain.vsh}.
     * Prefers the exact matrix most recently uploaded to {@link RenderSystem#getProjectionMatrixBuffer()},
     * falling back to reconstructing {@code bobHurt}, {@code bobView}, and portal/nausea warp.
     */
    private static void computeEffectiveMvp(
        Matrix4f proj,
        Matrix4f outMvp,
        CameraRenderState cam,
        PlayerRenderState player,
        OptionsRenderState opts,
        Matrix4fc modelView
    ) {
        if (RenderpearlFrameAccel.copyCurrentProjectionMatrix(proj)) {
            proj.mul(modelView, outMvp);
            return;
        }
        if (cam == null || cam.projectionMatrix == null) {
            outMvp.set(modelView);
            return;
        }
        proj.set(cam.projectionMatrix);
        if (opts != null) {
            if (cam.entityRenderState != null) {
                applyEntityCameraEffects(proj, cam.entityRenderState, opts);
            }
            if (player != null) {
                applyPortalWarp(proj, player, opts);
            }
        }
        float fovPs = Mc264Adapter.activeProjectionScale();
        if (Float.floatToIntBits(fovPs) != Float.floatToIntBits(1.0f)) {
            proj.scaleLocal(fovPs, fovPs, 1.0f);
        }
        proj.mul(modelView, outMvp);
    }

    static boolean applyEntityCameraEffects(
        Matrix4f proj, CameraEntityRenderState ent, OptionsRenderState opts
    ) {
        boolean applied = false;
        if (ent.isLiving) {
            if (ent.isDeadOrDying) {
                float dt = Math.min(ent.deathTime, 20.0f);
                proj.rotateZ((40.0f - 8000.0f / (dt + 200.0f)) * DEG_TO_RAD);
                applied = true;
            }
            if (ent.hurtTime >= 0.0f && ent.hurtDuration > 0) {
                float ht = ent.hurtTime / ent.hurtDuration;
                ht = Mth.sin(ht * ht * ht * ht * (float) Math.PI);
                float dir = ent.hurtDir;
                float tilt = (float) (-ht * 14.0 * opts.damageTiltStrength);
                proj.rotateY(-dir * DEG_TO_RAD);
                proj.rotateZ(tilt * DEG_TO_RAD);
                proj.rotateY(dir * DEG_TO_RAD);
                if (tilt != 0.0f) {
                    applied = true;
                }
            }
        }
        if (opts.bobView && ent.isPlayer && ent.bob != 0.0f) {
            float bob = ent.bob;
            float wp = ent.backwardsInterpolatedWalkDistance * (float) Math.PI;
            float s = Mth.sin(wp);
            float c = Mth.cos(wp);
            proj.translate(s * bob * 0.5f, -Math.abs(c * bob), 0.0f);
            proj.rotateZ(s * bob * 3.0f * DEG_TO_RAD);
            proj.rotateX(Math.abs(Mth.cos(wp - 0.2f) * bob) * 5.0f * DEG_TO_RAD);
            applied = true;
        }
        return applied;
    }

    static boolean applyPortalWarp(Matrix4f proj, PlayerRenderState player, OptionsRenderState opts) {
        float scale = opts.screenEffectScale;
        float intensity = Math.max(player.portalEffectIntensity, player.nauseaEffectIntensity) * scale * scale;
        if (intensity <= 0.0f) {
            return false;
        }
        float warp = 5.0f / (intensity * intensity + 5.0f) - intensity * 0.04f;
        warp *= warp;
        if (warp != 0.0f) {
            float angle = player.spinningEffectAngle * DEG_TO_RAD;
            float axis = Mth.SQRT_OF_TWO * 0.5f;
            proj.rotate(angle, 0.0f, axis, axis);
            proj.scale(1.0f / warp, 1.0f, 1.0f);
            proj.rotate(-angle, 0.0f, axis, axis);
            return true;
        }
        return false;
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
            if (deferredDirtyCount == 0) {
                statDirtyScansSkipped++;
                return true;
            }
            extractDeferredDirty(tracker, level, levelRenderState.sectionUpdateRenderStates);
            return true;
        }
        extractAllDirty(tracker, level, levelRenderer, levelRenderState.sectionUpdateRenderStates);
        lastDirtyTracker = tracker;
        lastDirtyEpoch = de;
        lastDirtyVisEpoch = ve;
        return true;
    }

    private static void extractDeferredDirty(
        SectionUpdateTracker tracker, ClientLevel level, List<SectionUpdateRenderState> out
    ) {
        statDirtyScansDeferredOnly++;
        int defCount = deferredDirtyCount;
        RenderRegionCache cache = null;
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
    }

    private static void extractAllDirty(
        SectionUpdateTracker tracker,
        ClientLevel level,
        LevelRenderer levelRenderer,
        List<SectionUpdateRenderState> out
    ) {
        statDirtyScansFull++;
        clearDeferredDirty();
        ObjectArrayList<SectionRenderDispatcher.RenderSection> vis = levelRenderer.visibleSections();
        int n = vis.size();
        Object[] elems = vis.elements();
        RenderRegionCache cache = null;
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

    /**
     * Hook at the head of {@code SectionCompiler.compile}. Returns a thread-local 256-byte
     * opaque-block counter table when {@code sw_occ} is active, or {@code null} otherwise.
     */
    public static byte[] onSectionCompileStart(SectionPos sectionPos) {
        if (!terrainRebuildEnabled && !terrainDrawEnabled && !TerrainShaderAccel.compactQuadActive) {
            return null;
        }
        CompileContext ctx = TL_COMPILE.get();
        boolean trackOcc = terrainDrawEnabled && !DISABLE_SW_OCC;
        ctx.begin(sectionPos, trackOcc);
        return trackOcc ? ctx.occCounts : null;
    }

    /** Hook before {@code VisGraph.setOpaque} inside {@code SectionCompiler.compile}. */
    public static void onSectionOpaqueBlock(BlockPos pos, byte[] occCounts, BlockState state) {
        if (state != null && state.canOcclude() && state.isSolidRender()
            && state.getRenderShape() == RenderShape.MODEL) {
            int col = (((pos.getZ() & 15) >>> 2) << 2) | ((pos.getX() & 15) >>> 2);
            occCounts[(col << 4) | (pos.getY() & 15)]++;
        }
    }

    private static boolean isAllOpaqueSection(long sectionKey) {
        if (!hasAnyAllOpaqueSection) {
            return false;
        }
        synchronized (ALL_OPAQUE_LOCK) {
            return ALL_OPAQUE_SECTIONS.contains(sectionKey);
        }
    }

    private static void setAllOpaqueSection(long sectionKey, boolean allOpaque) {
        if (!allOpaque && !hasAnyAllOpaqueSection) {
            return;
        }
        synchronized (ALL_OPAQUE_LOCK) {
            if (allOpaque) {
                ALL_OPAQUE_SECTIONS.add(sectionKey);
                hasAnyAllOpaqueSection = true;
            } else if (ALL_OPAQUE_SECTIONS.remove(sectionKey)) {
                hasAnyAllOpaqueSection = !ALL_OPAQUE_SECTIONS.isEmpty();
                bumpOccInvalidateEpoch();
            }
        }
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
        if (ctx.occActive) {
            boolean allOpaque = ctx.finalizeOccluder();
            setAllOpaqueSection(ctx.sectionKey, allOpaque);
        }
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
        BuilderState bs = detachBuilderState(builder);
        boolean compact = bs != null && bs.compact;
        boolean trackMeta = terrainRebuildEnabled || terrainDrawEnabled;
        if (!compact && !trackMeta && bs == null) {
            return;
        }
        CompileContext ctx = TL_COMPILE.get();
        releaseBuilderState(ctx, bs);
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
        classifyUniqueQuads(ctx, bakedQuads, quadCount, doBuckets);
        if (!doBuckets) {
            scanFacesBoundsOnly(ctx, base, faceCount, compact);
            return;
        }
        scanFacesAndBucket(ctx, base, faceCount, compact);
        BucketData bd = partitionFacesIntoBuckets(ctx, base, faceCount);
        int ord = layer.ordinal();
        if (ord >= 0 && ord < LAYER_COUNT) {
            ctx.layerBuckets[ord] = bd;
        }
        STAT_LAYERS_BUCKETED.incrementAndGet();
    }

    private static BuilderState detachBuilderState(SectionBufferBuilder builder) {
        if (builder instanceof MetaHolder mh) {
            BuilderState bs = (BuilderState) mh.marrow$getMeta();
            if (bs != null) {
                mh.marrow$setMeta(null);
                return bs;
            }
        }
        return null;
    }

    private static void releaseBuilderState(CompileContext ctx, BuilderState bs) {
        if (bs != null && bs.pooledSlot >= 0) {
            if (bs.refMap != null) {
                bs.refMap.clear();
            }
            bs.compact = false;
            ctx.builderInUse[bs.pooledSlot] = false;
        }
    }

    private static void classifyUniqueQuads(
        CompileContext ctx, ArrayList<BakedQuad> bakedQuads, int quadCount, boolean doBuckets
    ) {
        ctx.ensureQuadCapacity(quadCount);
        for (int q = 0; q < quadCount; q++) {
            BakedQuad quad = bakedQuads.get(q);
            classifyOneQuad(ctx, q, quad, doBuckets);
            recordQuadSprite(ctx, quad);
        }
    }

    private static void classifyOneQuad(CompileContext ctx, int q, BakedQuad quad, boolean doBuckets) {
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
        ctx.qMinX[q] = mnX;
        ctx.qMaxX[q] = mxX;
        ctx.qMinY[q] = mnY;
        ctx.qMaxY[q] = mxY;
        ctx.qMinZ[q] = mnZ;
        ctx.qMaxZ[q] = mxZ;
        if (doBuckets) {
            int b = classifyQuad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                mnX, mxX, mnY, mxY, mnZ, mxZ);
            ctx.qBucket[q] = (byte) b;
            ctx.qPlane[q] = selectQuadPlane(b, mnX, mxX, mnY, mxY, mnZ, mxZ);
        }
    }

    private static float selectQuadPlane(
        int b, float mnX, float mxX, float mnY, float mxY, float mnZ, float mxZ
    ) {
        return switch (b) {
            case BUCKET_NEG_X -> mxX;
            case BUCKET_POS_X -> mnX;
            case BUCKET_NEG_Y -> mxY;
            case BUCKET_POS_Y -> mnY;
            case BUCKET_NEG_Z -> mxZ;
            case BUCKET_POS_Z -> mnZ;
            default -> 0.0f;
        };
    }

    private static void recordQuadSprite(CompileContext ctx, BakedQuad quad) {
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

    private static void scanFacesBoundsOnly(
        CompileContext ctx, long base, int faceCount, boolean compact
    ) {
        float[] qMinX = ctx.qMinX, qMaxX = ctx.qMaxX;
        float[] qMinY = ctx.qMinY, qMaxY = ctx.qMaxY;
        float[] qMinZ = ctx.qMinZ, qMaxZ = ctx.qMaxZ;
        float sMinX = ctx.minX, sMinY = ctx.minY, sMinZ = ctx.minZ;
        float sMaxX = ctx.maxX, sMaxY = ctx.maxY, sMaxZ = ctx.maxZ;
        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int posPacked = MemoryUtil.memGetInt(fp);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            if (compact) {
                stuffOneCompactIndex(fp, bqIdx);
            }
            float ox = ((posPacked & 0xFF) - 7) * INV_15;
            float oy = (((posPacked >>> 8) & 0xFF) - 7) * INV_15;
            float oz = (((posPacked >>> 16) & 0xFF) - 7) * INV_15;
            sMinX = Math.min(sMinX, ox + qMinX[bqIdx]);
            sMaxX = Math.max(sMaxX, ox + qMaxX[bqIdx]);
            sMinY = Math.min(sMinY, oy + qMinY[bqIdx]);
            sMaxY = Math.max(sMaxY, oy + qMaxY[bqIdx]);
            sMinZ = Math.min(sMinZ, oz + qMinZ[bqIdx]);
            sMaxZ = Math.max(sMaxZ, oz + qMaxZ[bqIdx]);
        }
        ctx.storeBounds(sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
    }

    private static void scanFacesAndBucket(
        CompileContext ctx, long base, int faceCount, boolean compact
    ) {
        ctx.ensureFaceCapacity(faceCount);
        byte[] qBucket = ctx.qBucket;
        float[] qPlane = ctx.qPlane;
        byte[] fBucket = ctx.fBucket;
        int[] counts = ctx.counts;
        int[] subCounts = ctx.subCounts;
        float[] ext = ctx.planeExt;
        ctx.resetBucketScan();
        float sMinX = ctx.minX, sMinY = ctx.minY, sMinZ = ctx.minZ;
        float sMaxX = ctx.maxX, sMaxY = ctx.maxY, sMaxZ = ctx.maxZ;
        for (int f = 0; f < faceCount; f++) {
            long fp = base + ((long) f << 5);
            int posPacked = MemoryUtil.memGetInt(fp);
            int bqIdx = MemoryUtil.memGetInt(fp + 20L);
            if (compact) {
                stuffOneCompactIndex(fp, bqIdx);
            }
            float ox = ((posPacked & 0xFF) - 7) * INV_15;
            float oy = (((posPacked >>> 8) & 0xFF) - 7) * INV_15;
            float oz = (((posPacked >>> 16) & 0xFF) - 7) * INV_15;
            sMinX = Math.min(sMinX, ox + ctx.qMinX[bqIdx]);
            sMaxX = Math.max(sMaxX, ox + ctx.qMaxX[bqIdx]);
            sMinY = Math.min(sMinY, oy + ctx.qMinY[bqIdx]);
            sMaxY = Math.max(sMaxY, oy + ctx.qMaxY[bqIdx]);
            sMinZ = Math.min(sMinZ, oz + ctx.qMinZ[bqIdx]);
            sMaxZ = Math.max(sMaxZ, oz + ctx.qMaxZ[bqIdx]);
            int b = qBucket[bqIdx];
            counts[b]++;
            int sub = updateBucketPlane(ext, b, ox, oy, oz, qPlane[bqIdx]);
            fBucket[f] = (byte) sub;
            subCounts[sub]++;
        }
        ctx.storeBounds(sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
    }

    private static int updateBucketPlane(float[] ext, int b, float ox, float oy, float oz, float qp) {
        float plane;
        switch (b) {
            case BUCKET_NEG_X -> { plane = ox + qp; ext[0] = Math.max(ext[0], plane); }
            case BUCKET_POS_X -> { plane = ox + qp; ext[1] = Math.min(ext[1], plane); }
            case BUCKET_NEG_Y -> { plane = oy + qp; ext[2] = Math.max(ext[2], plane); }
            case BUCKET_POS_Y -> { plane = oy + qp; ext[3] = Math.min(ext[3], plane); }
            case BUCKET_NEG_Z -> { plane = oz + qp; ext[4] = Math.max(ext[4], plane); }
            case BUCKET_POS_Z -> { plane = oz + qp; ext[5] = Math.min(ext[5], plane); }
            default -> { return SUB_BUCKET_UNASSIGNED; }
        }
        if (DISABLE_BUCKET_SLABS) {
            return b << 4;
        }
        int s = (b & 1) == 0 ? ((int) Math.ceil(plane) - 1) : (int) Math.floor(plane);
        if (s < 0) s = 0;
        else if (s > 15) s = 15;
        return (b << 4) | s;
    }

    private static BucketData partitionFacesIntoBuckets(CompileContext ctx, long base, int faceCount) {
        int[] counts = ctx.counts;
        int[] subCounts = ctx.subCounts;
        int[] cursor = ctx.cursor;
        int[] physStart = new int[BUCKET_COUNT];
        int[] physCount = new int[BUCKET_COUNT];
        boolean useSlabs = !DISABLE_BUCKET_SLABS && faceCount <= 0xFFFF && counts[BUCKET_UNASSIGNED] < faceCount;
        char[] slabs = useSlabs ? new char[SUB_BUCKET_UNASSIGNED] : null;
        int offset = 0;
        int nonEmptySubs = 0;
        for (int p = 0; p < BUCKET_COUNT; p++) {
            int b = EMIT_ORDER[p];
            physStart[p] = offset;
            if (b == BUCKET_UNASSIGNED) {
                int c = subCounts[SUB_BUCKET_UNASSIGNED];
                cursor[SUB_BUCKET_UNASSIGNED] = offset;
                physCount[p] = c;
                if (c > 0) nonEmptySubs++;
                offset += c;
                continue;
            }
            int bStart = offset;
            int sb = b << 4;
            for (int s = 0; s < SLABS_PER_BUCKET; s++) {
                int sub = sb | s;
                if (slabs != null) slabs[sub] = (char) offset;
                cursor[sub] = offset;
                int c = subCounts[sub];
                if (c > 0) nonEmptySubs++;
                offset += c;
            }
            physCount[p] = offset - bStart;
        }
        if (nonEmptySubs > 1) {
            scatterFaces(ctx, base, faceCount);
        }
        float[] ext = ctx.planeExt;
        return new BucketData(
            physStart, physCount, slabs,
            counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6],
            ext[0], ext[1], ext[2], ext[3], ext[4], ext[5]
        );
    }

    private static void scatterFaces(CompileContext ctx, long base, int faceCount) {
        int totalBytes = faceCount << 5;
        long scratch = ctx.ensureScratchBytes(totalBytes);
        byte[] fBucket = ctx.fBucket;
        int[] cursor = ctx.cursor;
        for (int f = 0; f < faceCount; f++) {
            int dstFace = cursor[fBucket[f]]++;
            long sp = base + ((long) f << 5);
            long dp = scratch + ((long) dstFace << 5);
            MemoryUtil.memPutLong(dp, MemoryUtil.memGetLong(sp));
            MemoryUtil.memPutLong(dp + 8L, MemoryUtil.memGetLong(sp + 8L));
            MemoryUtil.memPutLong(dp + 16L, MemoryUtil.memGetLong(sp + 16L));
            // Preserve packedData2.z (+24, TerrainMaterialClassifier) and packedData2.w (+28, TerrainStrandSubdivider).
            MemoryUtil.memPutLong(dp + 24L, MemoryUtil.memGetLong(sp + 24L));
        }
        MemoryUtil.memCopy(scratch, base, totalBytes);
    }

    /** Packs a 16-bit quad index into unused bytes +3/+4 of packedData1, leaving +24..+31 intact. */
    private static void stuffOneCompactIndex(long fp, int bqIdx) {
        int s = (bqIdx >= 0 && bqIdx < 0xFFFF) ? bqIdx : 0xFFFF;
        MemoryUtil.memPutByte(fp + 3L, (byte) s);
        MemoryUtil.memPutByte(fp + 4L, (byte) (s >>> 8));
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
        final char[] slabStarts;
        final int c0, c1, c2, c3, c4, c5, c6;
        final float maxNegX, minPosX, maxNegY, minPosY, maxNegZ, minPosZ;

        BucketData(
            int[] physStart, int[] physCount, char[] slabStarts,
            int c0, int c1, int c2, int c3, int c4, int c5, int c6,
            float maxNegX, float minPosX, float maxNegY, float minPosY, float maxNegZ, float minPosZ
        ) {
            this.physStart = physStart;
            this.physCount = physCount;
            this.slabStarts = slabStarts;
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
        volatile boolean ready;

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
        short occMask;
        boolean occTouchesBottom;
        long occLo;
        long occHi;
        SpriteContents[] animatedSprites;
        int[] animSpriteIds;
        int animIdGen;

        boolean isAllOpaque() {
            return occMask == (short) 0xFFFF
                && occLo == TerrainSwOccluder.ALL_OPAQUE_PACKED
                && occHi == TerrainSwOccluder.ALL_OPAQUE_PACKED;
        }

        int totalFaces() {
            int n = 0;
            if (solid != null && solid.ready) n += solid.faceCount;
            if (cutout != null && cutout.ready) n += cutout.faceCount;
            if (translucent != null && translucent.ready) n += translucent.faceCount;
            return n;
        }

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
            occMask = 0;
            occTouchesBottom = false;
            animatedSprites = null;
            animSpriteIds = null;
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
        long sectionKey;
        boolean occActive;
        short occMask;
        boolean occTouchesBottom;
        long occLo;
        long occHi;
        final byte[] occCounts = new byte[256];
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
        final int[] subCounts = new int[SUB_BUCKET_COUNT];
        final int[] cursor = new int[SUB_BUCKET_COUNT];
        final float[] planeExt = new float[6];
        ByteBuffer scratchBuf;

        void begin(SectionPos pos, boolean trackOcc) {
            active = true;
            sectionKey = pos.asLong();
            originX = pos.minBlockX();
            originY = pos.minBlockY();
            originZ = pos.minBlockZ();
            occActive = trackOcc;
            if (trackOcc) {
                Arrays.fill(occCounts, (byte) 0);
            }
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
            occMask = 0;
            occTouchesBottom = false;
            occLo = 0L;
            occHi = 0L;
            animatedSprites.clear();
        }

        void resetBucketScan() {
            Arrays.fill(counts, 0);
            Arrays.fill(subCounts, 0);
            planeExt[0] = Float.NEGATIVE_INFINITY; planeExt[1] = Float.POSITIVE_INFINITY;
            planeExt[2] = Float.NEGATIVE_INFINITY; planeExt[3] = Float.POSITIVE_INFINITY;
            planeExt[4] = Float.NEGATIVE_INFINITY; planeExt[5] = Float.POSITIVE_INFINITY;
        }

        void storeBounds(float mnX, float mnY, float mnZ, float mxX, float mxY, float mxZ) {
            minX = mnX; minY = mnY; minZ = mnZ;
            maxX = mxX; maxY = mxY; maxZ = mxZ;
            hasBounds = true;
        }

        /** Packs the longest (tie-break highest) all-opaque Y run of each 4x4 column. */
        boolean finalizeOccluder() {
            occActive = false;
            int mask = 0;
            long lo = 0L;
            long hi = 0L;
            boolean touchesBot = false;
            for (int col = 0; col < 16; col++) {
                int base = col << 4;
                int bestY0 = 0, bestLen = 0, runY0 = 0, runLen = 0;
                for (int y = 0; y < 16; y++) {
                    if (occCounts[base + y] == 16) {
                        if (runLen == 0) runY0 = y;
                        runLen++;
                        if (runLen >= bestLen) {
                            bestLen = runLen;
                            bestY0 = runY0;
                        }
                    } else {
                        runLen = 0;
                    }
                }
                if (bestLen > 0) {
                    mask |= (1 << col);
                    if (bestY0 == 0) touchesBot = true;
                    long packed = ((bestY0 + bestLen - 1) << 4) | bestY0;
                    if (col < 8) lo |= packed << (col << 3);
                    else hi |= packed << ((col - 8) << 3);
                }
            }
            occMask = (short) mask;
            occLo = lo;
            occHi = hi;
            occTouchesBottom = touchesBot;
            return mask == 0xFFFF
                && lo == TerrainSwOccluder.ALL_OPAQUE_PACKED
                && hi == TerrainSwOccluder.ALL_OPAQUE_PACKED;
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
        final Matrix4f scratchCullMvp = new Matrix4f();
        final Matrix4f scratchInvMvp = new Matrix4f();
        final Matrix4f scratchRelMvp = new Matrix4f();
        final float[] frustumPlanes = new float[24];
        final TerrainSwOccluder swOcc = new TerrainSwOccluder();
        int[] emptyOccXyz = new int[64 * 3];
        int emptyOccCount;
        long[] extendedBelowKeys = new long[64];
        int extendedBelowCount;

        // Current-frame scratch parameters and per-rebuild accumulators (zero allocation).
        SectionRenderDispatcher curDispatcher;
        Matrix4fc curUboMat;
        boolean curSortTranslucent;
        int curTexW, curTexH;
        double curCamX, curCamY, curCamZ;
        long curNowMs, curFadeDurationMs;
        boolean curUseFrustum, curUseSwOcc, curZZeroToOne, curUseFogCull, curCloudsActive;
        float curBucketEps, curFogRdEnd, curFogEnvEnd, curFogRdEndSq, curFogEnvEndSq;
        float curCloudHeight, curCloudCullDist;
        final double[] curValidMin = new double[3];
        final double[] curValidMax = new double[3];
        double curMinCullSlack;
        long curVisEpoch, curMeshEpoch, curDirtyEpoch, curOccInvEpoch, curOccNs;
        boolean curReuseOcc, curSwOccSkipped, curOccStale, curForceFreshOcc, curTranslating, curUsedChunkBelow;
        boolean curAnyFading, curAnyUncompiled, curHasKeepMask, curUsedBelowExtend, curHadFadingOccluder;
        boolean curOpaqueUnsorted, curEyeAtOrigin, curPadFrustum, curNearFarCulled;
        long curPrevOpaqueKey;
        int curCandCount, curTransCount, curMaxIndices, curTotalGroups;
        int curVisited, curNonEmpty, curFrustumCulled, curFogCulled, curOccCulled, curOccBoxes;
        int curHookCulled, curSectionsDrawn;
        long curQuadsTotal, curQuadsDrawn, curQuadsCulled, curOccQuads, curQuadsUnassigned, curQuadsUnbucketed;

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
        GroupBuilder lastSolidGroup;
        GroupBuilder lastCutoutGroup;
        GroupBuilder lastTransGroup;

        // O(1) stamp-based animated sprite dedup (zero hashing per section on rebuild).
        final Reference2IntOpenHashMap<SpriteContents> animIdMap = new Reference2IntOpenHashMap<>(32);
        int[] animSeenStamp = new int[64];
        int animStamp;
        int animIdGen = 1;
        SpriteContents[] animList = new SpriteContents[32];
        int[] animListIds = new int[32];
        int animCount;
        int[] prevAnimIds = new int[32];
        int prevAnimCount;

        // O(1) cache fields.
        boolean cacheValid;
        SectionRenderDispatcher cachedDispatcher;
        long cachedVisEpoch;
        long cachedMeshEpoch;
        long cachedDirtyEpoch;
        boolean cachedUsedBelowExtend;
        boolean cachedHadFadingOccluder;
        boolean cachedSwOccSkipped;
        boolean cachedOccStale;
        boolean forceFreshOcc;

        // Cached sw_occ zbuf metadata (reused across additive chunk uploads & padded rotations).
        boolean occValid;
        SectionRenderDispatcher occDispatcher;
        SectionCullHook occCullHook;
        long occInvEpoch, occMeshEpoch, occDirtyEpoch, occFadeDurationMs;
        double occCamX, occCamY, occCamZ;
        boolean occUseFogCull, occCloudsActive, occPadded, occEyeAtOrigin, occNearFarCulled;
        boolean occUsedBelowExtend, occUsedChunkBelow, occHadFadingOccluder;
        float occFogRdEnd, occFogEnvEnd;
        int occBoxes, occStaleUploads;
        final Matrix4f occMvp = new Matrix4f();

        // Frame-budget EWMA and camera-motion tracking for sw_occ_gate.
        long lastPrepareNs, emaFrameNs, emaSwOccNs, emaBaseRebuildNs;
        boolean hasPrevCam, lastMotionTranslated;
        double prevCamX, prevCamY, prevCamZ;
        final Matrix4f prevMvp = new Matrix4f();
        int staticCamFrames, rotOccSkipStreak;
        boolean cachedSortTranslucent;
        long cachedFadeDurationMs;
        long cachedFadeNowMs;
        boolean cachedAnyFading;
        boolean cachedUseFrustum;
        boolean cachedUseSwOcc;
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
        final Matrix4f cachedLastSeenMvp = new Matrix4f();
        final Matrix4f cachedPadMvp = new Matrix4f();
        boolean cachedFrustumPadded;
        boolean cachedEyeAtOrigin;
        boolean cachedNearFarCulled;
        int cachedOccCulled;
        int staticPaddedFrames;
        Object[] cachedVisSecs = new Object[1024];
        int cachedVisSize;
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

        void beginRebuild() {
            resetGroups();
            clearFading();
            infoCount = 0;
            emptyOccCount = 0;
            curOccNs = 0L;
            curReuseOcc = false;
            curSwOccSkipped = false;
            curOccStale = false;
            curForceFreshOcc = forceFreshOcc;
            forceFreshOcc = false;
            animCount = 0;
            curOpaqueUnsorted = false;
            curNearFarCulled = false;
            curValidMin[0] = Double.NEGATIVE_INFINITY;
            curValidMin[1] = Double.NEGATIVE_INFINITY;
            curValidMin[2] = Double.NEGATIVE_INFINITY;
            curValidMax[0] = Double.POSITIVE_INFINITY;
            curValidMax[1] = Double.POSITIVE_INFINITY;
            curValidMax[2] = Double.POSITIVE_INFINITY;
            curMinCullSlack = Double.POSITIVE_INFINITY;
            curVisEpoch = visibleSectionsEpoch;
            curMeshEpoch = meshUploadEpoch;
            curDirtyEpoch = dirtyMutationEpoch;
            curOccInvEpoch = occInvalidateEpoch;
            curAnyFading = false;
            curAnyUncompiled = false;
            curHasKeepMask = false;
            curUsedBelowExtend = false;
            curUsedChunkBelow = false;
            curHadFadingOccluder = false;
            curCandCount = 0;
            curTransCount = 0;
            curMaxIndices = 0;
            curTotalGroups = 0;
            curVisited = 0;
            curNonEmpty = 0;
            curFrustumCulled = 0;
            curFogCulled = 0;
            curOccCulled = 0;
            curOccBoxes = 0;
            curHookCulled = 0;
            curSectionsDrawn = 0;
            curQuadsTotal = 0L;
            curQuadsDrawn = 0L;
            curQuadsCulled = 0L;
            curOccQuads = 0L;
            curQuadsUnassigned = 0L;
            curQuadsUnbucketed = 0L;
            curFogRdEndSq = Float.isInfinite(curFogRdEnd) ? Float.POSITIVE_INFINITY : curFogRdEnd * curFogRdEnd;
            curFogEnvEndSq = Float.isInfinite(curFogEnvEnd) ? Float.POSITIVE_INFINITY : curFogEnvEnd * curFogEnvEnd;
        }

        void pushExtendedBelow(long sectionKey) {
            int n = extendedBelowCount;
            if (n == extendedBelowKeys.length) {
                extendedBelowKeys = Arrays.copyOf(extendedBelowKeys, n << 1);
            }
            extendedBelowKeys[n] = sectionKey;
            extendedBelowCount = n + 1;
            curUsedBelowExtend = true;
        }

        void pushEmptyOccluder(int ox, int oy, int oz) {
            int p = emptyOccCount * 3;
            if (p + 3 > emptyOccXyz.length) {
                emptyOccXyz = Arrays.copyOf(emptyOccXyz, emptyOccXyz.length << 1);
            }
            emptyOccXyz[p] = ox;
            emptyOccXyz[p + 1] = oy;
            emptyOccXyz[p + 2] = oz;
            emptyOccCount++;
        }

        void snapshotVisibleSections(Object[] elems, int n) {
            if (n > cachedVisSecs.length) {
                cachedVisSecs = new Object[Math.max(n, cachedVisSecs.length << 1)];
            } else if (cachedVisSize > n) {
                Arrays.fill(cachedVisSecs, n, cachedVisSize, null);
            }
            if (n > 0) {
                System.arraycopy(elems, 0, cachedVisSecs, 0, n);
            }
            cachedVisSize = n;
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

        int nextAnimStamp() {
            int s = ++animStamp;
            if (s == 0) {
                Arrays.fill(animSeenStamp, 0);
                s = ++animStamp;
            }
            return s;
        }

        int[] assignAnimIds(MeshMeta meta, SpriteContents[] anim) {
            int n = anim.length;
            int[] ids = meta.animSpriteIds;
            if (ids == null || ids.length != n) {
                ids = new int[n];
            }
            animIdMap.defaultReturnValue(-1);
            for (int i = 0; i < n; i++) {
                SpriteContents sc = anim[i];
                int id = animIdMap.getInt(sc);
                if (id < 0) {
                    id = animIdMap.size();
                    animIdMap.put(sc, id);
                    if (id >= animSeenStamp.length) {
                        animSeenStamp = Arrays.copyOf(animSeenStamp, animSeenStamp.length << 1);
                    }
                }
                ids[i] = id;
            }
            meta.animSpriteIds = ids;
            meta.animIdGen = animIdGen;
            return ids;
        }

        void pushAnimSprite(SpriteContents sc, int id) {
            int n = animCount;
            if (n == animList.length) {
                int cap = n << 1;
                animList = Arrays.copyOf(animList, cap);
                animListIds = Arrays.copyOf(animListIds, cap);
            }
            animList[n] = sc;
            animListIds[n] = id;
            animCount = n + 1;
        }

        boolean prevAnimIdsAllStamped() {
            int s = animStamp;
            int[] seen = animSeenStamp;
            int[] prev = prevAnimIds;
            for (int i = 0, n = prevAnimCount; i < n; i++) {
                if (seen[prev[i]] != s) {
                    return false;
                }
            }
            return true;
        }

        void resetAnimIds() {
            animIdMap.clear();
            Arrays.fill(animSeenStamp, 0);
            Arrays.fill(animList, null);
            animStamp = 0;
            animCount = 0;
            prevAnimCount = 0;
            if (++animIdGen == 0) {
                animIdGen = 1;
            }
        }

        void resetGroups() {
            lastSolidGroup = null;
            lastCutoutGroup = null;
            lastTransGroup = null;
            for (int ord = 0; ord < LAYER_COUNT; ord++) {
                int gc = groupCounts[ord];
                GroupBuilder[] gs = groups[ord];
                for (int i = 0; i < gc; i++) {
                    gs[i].clearRefs();
                }
                groupCounts[ord] = 0;
            }
        }

        /** O(1) fast path for bucketed SOLID/CUTOUT layers (no custom index buffer). */
        GroupBuilder findOrAddOpaqueGroup(int ord, GpuBuffer vb) {
            GroupBuilder g = ord == LAYER_SOLID ? lastSolidGroup : lastCutoutGroup;
            if (g != null && g.vb == vb && g.ib == null) {
                return g;
            }
            return findOrAddGroup(ord, vb, null, null, false);
        }

        GroupBuilder findOrAddGroup(
            int ord, GpuBuffer vb, GpuBuffer ib, IndexType it, boolean contiguousOnly
        ) {
            GroupBuilder last = ord == LAYER_SOLID ? lastSolidGroup
                : (ord == LAYER_CUTOUT ? lastCutoutGroup : lastTransGroup);
            if (last != null && last.vb == vb && last.ib == ib && last.it == it) {
                return last;
            }
            GroupBuilder[] gs = groups[ord];
            int gc = groupCounts[ord];
            if (!contiguousOnly) {
                for (int i = 0; i < gc; i++) {
                    GroupBuilder g = gs[i];
                    if (g.vb == vb && g.ib == ib && g.it == it) {
                        cacheLastGroup(ord, g);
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
            cacheLastGroup(ord, g);
            return g;
        }

        private void cacheLastGroup(int ord, GroupBuilder g) {
            if (ord == LAYER_SOLID) lastSolidGroup = g;
            else if (ord == LAYER_CUTOUT) lastCutoutGroup = g;
            else lastTransGroup = g;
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
                    copyDrawDataDirect(data, infoBytes, indirectBaseOffset, cmdBytes);
                } else {
                    copyDrawDataHeap(data, indirectBaseOffset);
                }
            }
            return buf;
        }

        private void copyDrawDataDirect(ByteBuffer data, int infoBytes, int indirectBaseOffset, int cmdBytes) {
            MemorySegment dst = MemorySegment.ofBuffer(data);
            if (infoBytes > 0) {
                MemorySegment.copy(infoInts, 0, dst, ValueLayout.JAVA_INT_UNALIGNED, 0L, infoCount * 6);
            }
            if (cmdBytes <= 0) {
                return;
            }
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

        private void copyDrawDataHeap(ByteBuffer data, int indirectBaseOffset) {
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

        GpuBufferSlice writeTerrainUbo(Matrix4fc mvMat, int texW, int texH) {
            int align = Math.max(1, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment());
            int blockSize = Mth.roundToward(DynamicGpuData.TERRAIN_TRANSFORM_UBO_SIZE, align);
            GpuBuffer buf = terrainUboRing.acquireForWrite(blockSize, retired);
            try (GpuBufferSlice.MappedView mv = buf.map(0L, blockSize, false, true)) {
                ByteBuffer data = mv.data();
                if (data.isDirect()) {
                    long a = MemoryUtil.memAddress(data);
                    putMatrixDirect(a, mvMat);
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

        private static void putMatrixDirect(long a, Matrix4fc m) {
            MemoryUtil.memPutFloat(a, m.m00());
            MemoryUtil.memPutFloat(a + 4L, m.m01());
            MemoryUtil.memPutFloat(a + 8L, m.m02());
            MemoryUtil.memPutFloat(a + 12L, m.m03());
            MemoryUtil.memPutFloat(a + 16L, m.m10());
            MemoryUtil.memPutFloat(a + 20L, m.m11());
            MemoryUtil.memPutFloat(a + 24L, m.m12());
            MemoryUtil.memPutFloat(a + 28L, m.m13());
            MemoryUtil.memPutFloat(a + 32L, m.m20());
            MemoryUtil.memPutFloat(a + 36L, m.m21());
            MemoryUtil.memPutFloat(a + 40L, m.m22());
            MemoryUtil.memPutFloat(a + 44L, m.m23());
            MemoryUtil.memPutFloat(a + 48L, m.m30());
            MemoryUtil.memPutFloat(a + 52L, m.m31());
            MemoryUtil.memPutFloat(a + 56L, m.m32());
            MemoryUtil.memPutFloat(a + 60L, m.m33());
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
            curDispatcher = null;
            curUboMat = null;
            cachedUsedBelowExtend = false;
            extendedBelowCount = 0;
            cachedHadFadingOccluder = false;
            cachedSwOccSkipped = false;
            cachedOccStale = false;
            forceFreshOcc = false;
            occValid = false;
            occDispatcher = null;
            occCullHook = null;
            occUsedBelowExtend = false;
            occUsedChunkBelow = false;
            occStaleUploads = 0;
            hasPrevCam = false;
            lastPrepareNs = 0L;
            staticCamFrames = 0;
            rotOccSkipStreak = 0;
            cachedFrustumPadded = false;
            cachedOccCulled = 0;
            staticPaddedFrames = 0;
            if (cachedVisSize > 0) {
                Arrays.fill(cachedVisSecs, 0, cachedVisSize, null);
                cachedVisSize = 0;
            }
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
