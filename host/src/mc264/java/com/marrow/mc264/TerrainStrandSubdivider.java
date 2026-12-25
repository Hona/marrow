package com.marrow.mc264;

import com.marrow.hostcore.LodBridgeCodec;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

/**
 * Client-only, strictly opt-in, zero-reflection, sprite-aware {@link BakedQuad} subdivider for
 * flexible terrain foliage during Minecraft {@code 26.4.1} chunk baking.
 *
 * <p>When {@link #effectiveMask()} is {@code 0} (the default), both {@link #tryAddSubdivided} and
 * {@link #stampAux} return immediately after a single {@code volatile int} read with zero
 * allocations and leave {@code packedData2.w} ({@code facePtr + 28}) untouched.
 *
 * <p>When enabled for one or more {@link TerrainMaterialClassifier} classes via
 * {@code Gpu.set_terrain_subdivision}, {@link #stampAux} writes {@code 0} into
 * {@code packedData2.w} on every non-subdivided, rigid, and fluid face (clearing stale
 * {@code ByteBufferBuilder} memory) and writes the v1 32-bit strand metadata word on every emitted
 * sub-quad.
 *
 * <p>Bit layout of {@code packedData2.w} (v1, all 32 bits disjoint, {@code 0xFFFF_FFFF}):
 * <ul>
 *   <li>Bits {@code 0..4}: {@code centerX} ({@code 0..31}, block-local X = {@code centerX / 31.0}).</li>
 *   <li>Bits {@code 5..9}: {@code centerZ} ({@code 0..31}, block-local Z = {@code centerZ / 31.0}).</li>
 *   <li>Bits {@code 10..12}: {@code tangentIdx} ({@code 0..7}, undirected horizontal tangent angle {@code idx * pi / 8} in {@code [0, pi)}).</li>
 *   <li>Bits {@code 13..15}: {@code strandIdx} ({@code 0..7}, ordered along the canonical tangent so front/back faces match).</li>
 *   <li>Bits {@code 16..19}: {@code uMin} ({@code 0..15}, inclusive start column in canonical {@code 16x16} sprite space).</li>
 *   <li>Bits {@code 20..23}: {@code uMaxMinus1} ({@code 0..15}, decode exclusive {@code uMax = uMaxMinus1 + 1} in {@code 1..16}).</li>
 *   <li>Bits {@code 24..27}: {@code topRow} ({@code 0..15}, topmost opaque row of the strand, {@code 0} = top of sprite).</li>
 *   <li>Bit {@code 28}: {@link #FLAG_SUBDIVIDED_VERT} (strand emitted {@code >= 2} vertical bend tiers).</li>
 *   <li>Bit {@code 29}: {@link #FLAG_OPEN_EDGES} (both left and right edges of the strand are transparent).</li>
 *   <li>Bit {@code 30}: {@link #FLAG_MULTI_STRAND} (parent quad split into {@code >= 2} horizontal strands).</li>
 *   <li>Bit {@code 31}: {@link #FLAG_HAS_STRAND} sentinel ({@code 1 << 31}).</li>
 * </ul>
 *
 * <p>Never loaded on a dedicated server; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class TerrainStrandSubdivider {
    /** Canonical {@code packedData2.w} strand metadata bit-layout version. */
    public static final int AUX_FORMAT_VERSION = 1;

    /** Byte offset of {@code packedData2.w} inside each 32-byte {@code TerrainVertexBuffer} face record. */
    public static final long FACE_AUX_OFFSET = TerrainMaterialClassifier.FACE_AUX_OFFSET;

    /** Canonical sprite-pixel grid resolution used for alpha projection and {@code auxBits}. */
    public static final int GRID_SIZE = 16;
    /** Maximum horizontal strands emitted per parent {@link BakedQuad}. */
    public static final int MAX_STRANDS = 8;
    /** Maximum vertical bend tiers emitted per parent {@link BakedQuad}. */
    public static final int MAX_VERT_TIERS = 3;
    /** Hard cap on cached {@code (BakedQuad, mode) -> SubQuad[]} entries (cleared on resource reload). */
    public static final int MAX_CACHE_ENTRIES = 4096;
    /** Hard cap on cached {@code SpriteContents -> int[16]} projected alpha masks (cleared on resource reload). */
    public static final int MAX_SPRITE_CACHE_ENTRIES = 1024;
    /** Maximum sprite width or height sampled before failing closed to the original quad. */
    public static final int MAX_SPRITE_DIM = 256;
    /** Maximum unique animation frames unioned before failing closed to the original quad. */
    public static final int MAX_ANIM_FRAMES = 64;

    /**
     * Bitmask of all {@link TerrainMaterialClassifier} classes eligible for subdivision
     * ({@code 0x057E}). Always excludes {@code MAT_RIGID} (0), {@code MAT_LEAVES} (7), and
     * {@code MAT_GROUND_COVER} (9).
     */
    public static final int VALID_CLASS_MASK = LodBridgeCodec.TERRAIN_SUBDIV_VALID_MASK;

    // packedData2.w (auxBits) v1 shifts and masks (32 bits total, zero overlap).
    /** Shift of the 5-bit {@code centerX} field (bits {@code 0..4}). */
    public static final int CENTER_X_SHIFT = 0;
    /** Mask of the 5-bit {@code centerX} field. */
    public static final int CENTER_X_MASK = 0x1F;

    /** Shift of the 5-bit {@code centerZ} field (bits {@code 5..9}). */
    public static final int CENTER_Z_SHIFT = 5;
    /** Shifted mask of the 5-bit {@code centerZ} field. */
    public static final int CENTER_Z_MASK = 0x1F << CENTER_Z_SHIFT;

    /** Shift of the 3-bit {@code tangentIdx} field (bits {@code 10..12}). */
    public static final int TANGENT_SHIFT = 10;
    /** Shifted mask of the 3-bit {@code tangentIdx} field. */
    public static final int TANGENT_MASK = 0x7 << TANGENT_SHIFT;

    /** Shift of the 3-bit {@code strandIdx} field (bits {@code 13..15}). */
    public static final int STRAND_IDX_SHIFT = 13;
    /** Shifted mask of the 3-bit {@code strandIdx} field. */
    public static final int STRAND_IDX_MASK = 0x7 << STRAND_IDX_SHIFT;

    /** Shift of the 4-bit inclusive {@code uMin} field (bits {@code 16..19}). */
    public static final int U_MIN_SHIFT = 16;
    /** Shifted mask of the 4-bit {@code uMin} field. */
    public static final int U_MIN_MASK = 0xF << U_MIN_SHIFT;

    /** Shift of the 4-bit {@code uMaxMinus1} field (bits {@code 20..23}). */
    public static final int U_MAX_SHIFT = 20;
    /** Shifted mask of the 4-bit {@code uMaxMinus1} field. */
    public static final int U_MAX_MASK = 0xF << U_MAX_SHIFT;

    /** Shift of the 4-bit {@code topRow} field (bits {@code 24..27}). */
    public static final int TOP_ROW_SHIFT = 24;
    /** Shifted mask of the 4-bit {@code topRow} field. */
    public static final int TOP_ROW_MASK = 0xF << TOP_ROW_SHIFT;

    /** Flag: strand emitted at least two vertical bend tiers (bit {@code 28}). */
    public static final int FLAG_SUBDIVIDED_VERT = 1 << 28;
    /** Flag: both left and right edges of the strand are transparent (bit {@code 29}). */
    public static final int FLAG_OPEN_EDGES = 1 << 29;
    /** Flag: parent quad was split into at least two horizontal strands (bit {@code 30}). */
    public static final int FLAG_MULTI_STRAND = 1 << 30;
    /** Sentinel bit set on every valid Marrow strand metadata word (bit {@code 31}). */
    public static final int FLAG_HAS_STRAND = 1 << 31;

    /** Combined mask of caller-supplied strand flags (excluding {@link #FLAG_HAS_STRAND}). */
    public static final int ALL_FLAGS_MASK =
        FLAG_SUBDIVIDED_VERT | FLAG_OPEN_EDGES | FLAG_MULTI_STRAND;

    /** Maximum quantized {@code centerX}/{@code centerZ} value. */
    public static final int MAX_CENTER = 31;

    private static final int MODE_SINGLE_STEM = 1;
    private static final int MODE_TOP_ANCHORED = 2;

    private static final float EPS_UV = 1.0e-4f;
    private static final float EPS_GEOM = 1.0e-3f;
    private static final float EPS_TANGENT = 1.0e-4f;
    private static final float UV_BOUNDS_TOL = 0.02f;
    private static final float INV_GRID = 1.0f / GRID_SIZE;

    /** Sentinel cached for quads that should remain unsubdivided. */
    static final SubQuad[] NO_SPLIT = new SubQuad[0];
    /** Sentinel cached for sprites whose alpha mask cannot be read safely. */
    private static final int[] UNREADABLE_MASK = new int[0];

    /** Single volatile read on the disabled fast path ({@code 0} = disabled). */
    private static volatile int effectiveMask;
    private static final Object MASK_LOCK = new Object();

    private static final Object CACHE_LOCK = new Object();
    private static volatile ConcurrentHashMap<CacheKey, SubQuad[]> quadCache = new ConcurrentHashMap<>(256);
    private static final ArrayDeque<CacheKey> quadCacheOrder = new ArrayDeque<>();
    private static volatile ConcurrentHashMap<IdentityKey, int[]> spriteCache = new ConcurrentHashMap<>(128);
    private static final ArrayDeque<IdentityKey> spriteCacheOrder = new ArrayDeque<>();

    /** Immutable cached bilinear sub-quad and its packed {@code packedData2.w} word. */
    static final class SubQuad {
        final BakedQuad quad;
        final float a0;
        final float a1;
        final float b0;
        final float b1;
        final int auxBits;

        SubQuad(BakedQuad quad, float a0, float a1, float b0, float b1, int auxBits) {
            this.quad = quad;
            this.a0 = a0;
            this.a1 = a1;
            this.b0 = b0;
            this.b1 = b1;
            this.auxBits = auxBits;
        }
    }

    /** Identity-keyed {@code (BakedQuad, mode)} lookup key; thread-local probe clears {@code quad} after lookup. */
    private static final class CacheKey {
        BakedQuad quad;
        int mode;

        CacheKey() {}

        CacheKey(BakedQuad quad, int mode) {
            this.quad = quad;
            this.mode = mode;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(quad) * 31 + mode;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof CacheKey other)) return false;
            return this.quad == other.quad && this.mode == other.mode;
        }
    }

    /** Identity-keyed wrapper for {@link SpriteContents} alpha-mask caching. */
    private static final class IdentityKey {
        final Object ref;

        IdentityKey(Object ref) {
            this.ref = ref;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(ref);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof IdentityKey other && this.ref == other.ref;
        }
    }

    /** Per-thread mutable scratch state; never retains a {@link BakedQuad} or sprite across calls. */
    private static final class ThreadState {
        boolean emitting;
        int auxBits;
        int parentTag = TerrainMaterialClassifier.TAG_RIGID;
        final CacheKey probe = new CacheKey();
        QuadInstance scratch;

        QuadInstance scratchInstance() {
            QuadInstance q = this.scratch;
            if (q == null) {
                q = new QuadInstance();
                this.scratch = q;
            }
            return q;
        }
    }

    private static final ThreadLocal<ThreadState> TL_STATE = ThreadLocal.withInitial(ThreadState::new);

    private TerrainStrandSubdivider() {}

    // -------------------------------------------------------------------------
    // Host toggle, MRHI resource sink, and cache lifecycle
    // -------------------------------------------------------------------------

    /** Installs the immediate {@link RenderpearlWorldBridge#RES_TERRAIN_SUBDIV} packet sink. */
    public static void installSink(RenderpearlWorldBridge bridge, Supplier<Minecraft> clientSupplier) {
        if (bridge != null) {
            bridge.setTerrainSubdivSink(bb -> applyResourcePacket(
                bb, clientSupplier != null ? clientSupplier.get() : null));
        }
    }

    /** Detaches the {@link RenderpearlWorldBridge#RES_TERRAIN_SUBDIV} packet sink. */
    public static void detachSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setTerrainSubdivSink(null);
        }
    }

    /**
     * Decodes and applies a 16-byte {@link LodBridgeCodec#MRHI_RES_TERRAIN_SUBDIV} packet.
     * Returns {@code true} when the packet was valid (even if the effective mask did not change).
     */
    public static boolean applyResourcePacket(ByteBuffer bb, Minecraft mc) {
        int mask = LodBridgeCodec.decodeTerrainSubdivMask(bb);
        if (mask < 0) {
            return false;
        }
        setEffectiveMask(mask, mc);
        return true;
    }

    /** Returns the current OR-composed effective material-class bitmask ({@code 0} = disabled). */
    public static int effectiveMask() {
        return effectiveMask;
    }

    /** Returns {@code true} when at least one material class currently has subdivision enabled. */
    public static boolean isEnabled() {
        return effectiveMask != 0;
    }

    /**
     * Updates the effective material-class bitmask (masked to {@link #VALID_CLASS_MASK}).
     * When the mask changes, triggers a clean chunk-section rebuild via
     * {@code mc.levelExtractor.allChanged()} on the client thread; when transitioning to {@code 0},
     * also clears cached sub-quads. Returns {@code true} if the effective mask changed.
     */
    public static boolean setEffectiveMask(int classMask, Minecraft mc) {
        int sanitized = classMask & VALID_CLASS_MASK;
        synchronized (MASK_LOCK) {
            if (effectiveMask == sanitized) {
                return false;
            }
            effectiveMask = sanitized;
        }
        if (sanitized == 0) {
            clearCache();
        }
        requestSectionRebuild(mc);
        return true;
    }

    /** Clears all cached sub-quads and projected sprite alpha masks (called on resource reload). */
    public static void clearCache() {
        synchronized (CACHE_LOCK) {
            if (!quadCache.isEmpty() || !quadCacheOrder.isEmpty()) {
                quadCache = new ConcurrentHashMap<>(256);
                quadCacheOrder.clear();
            }
            if (!spriteCache.isEmpty() || !spriteCacheOrder.isEmpty()) {
                spriteCache = new ConcurrentHashMap<>(128);
                spriteCacheOrder.clear();
            }
        }
    }

    /** Disables subdivision and clears all cached sub-quads and sprite masks (called on shutdown). */
    public static void reset() {
        synchronized (MASK_LOCK) {
            effectiveMask = 0;
        }
        clearCache();
    }

    /** Returns the current number of cached {@code (BakedQuad, mode)} entries. */
    public static int cacheSize() {
        return quadCache.size();
    }

    /** Returns the current number of cached sprite alpha-mask entries. */
    public static int spriteCacheSize() {
        return spriteCache.size();
    }

    private static void requestSectionRebuild(Minecraft mc) {
        if (mc == null) {
            return;
        }
        if (mc.isSameThread()) {
            runAllChanged(mc);
        } else {
            mc.execute(() -> runAllChanged(mc));
        }
    }

    private static void runAllChanged(Minecraft mc) {
        if (mc.levelExtractor != null && mc.gameRenderer != null && mc.options != null) {
            mc.levelExtractor.allChanged();
        }
    }

    // -------------------------------------------------------------------------
    // packedData2.w (auxBits) pack / unpack helpers
    // -------------------------------------------------------------------------

    /**
     * Packs a v1 {@code packedData2.w} strand metadata word, always setting {@link #FLAG_HAS_STRAND}.
     * {@code uMin} is inclusive ({@code 0..15}) and {@code uMax} is exclusive ({@code uMin+1..16}).
     * Out-of-range numeric fields are clamped and unknown flag bits are masked off.
     */
    public static int packAux(
        int centerX,
        int centerZ,
        int tangentIdx,
        int strandIdx,
        int uMin,
        int uMax,
        int topRow,
        int flags
    ) {
        int cx = clamp(centerX, 0, MAX_CENTER);
        int cz = clamp(centerZ, 0, MAX_CENTER);
        int ti = tangentIdx & 0x7;
        int si = clamp(strandIdx, 0, MAX_STRANDS - 1);
        int u0 = clamp(uMin, 0, GRID_SIZE - 1);
        int u1Minus1 = clamp(uMax, u0 + 1, GRID_SIZE) - 1;
        int tr = clamp(topRow, 0, GRID_SIZE - 1);
        int fl = flags & ALL_FLAGS_MASK;
        return FLAG_HAS_STRAND
            | (cx << CENTER_X_SHIFT)
            | (cz << CENTER_Z_SHIFT)
            | (ti << TANGENT_SHIFT)
            | (si << STRAND_IDX_SHIFT)
            | (u0 << U_MIN_SHIFT)
            | (u1Minus1 << U_MAX_SHIFT)
            | (tr << TOP_ROW_SHIFT)
            | fl;
    }

    /** Returns {@code true} when {@link #FLAG_HAS_STRAND} is set. */
    public static boolean hasStrand(int auxBits) {
        return (auxBits & FLAG_HAS_STRAND) != 0;
    }

    /** Extracts the 5-bit quantized block-local X center ({@code 0..31}). */
    public static int unpackCenterX(int auxBits) {
        return (auxBits & CENTER_X_MASK) >>> CENTER_X_SHIFT;
    }

    /** Extracts the 5-bit quantized block-local Z center ({@code 0..31}). */
    public static int unpackCenterZ(int auxBits) {
        return (auxBits & CENTER_Z_MASK) >>> CENTER_Z_SHIFT;
    }

    /** Extracts the 3-bit canonical horizontal tangent index ({@code 0..7}, {@code idx * pi / 8}). */
    public static int unpackTangentIdx(int auxBits) {
        return (auxBits & TANGENT_MASK) >>> TANGENT_SHIFT;
    }

    /** Extracts the 3-bit stable strand index ({@code 0..7}). */
    public static int unpackStrandIdx(int auxBits) {
        return (auxBits & STRAND_IDX_MASK) >>> STRAND_IDX_SHIFT;
    }

    /** Extracts the inclusive canonical sprite-pixel {@code uMin} ({@code 0..15}). */
    public static int unpackUMin(int auxBits) {
        return (auxBits & U_MIN_MASK) >>> U_MIN_SHIFT;
    }

    /** Extracts the exclusive canonical sprite-pixel {@code uMax} ({@code 1..16}). */
    public static int unpackUMax(int auxBits) {
        return ((auxBits & U_MAX_MASK) >>> U_MAX_SHIFT) + 1;
    }

    /** Extracts the topmost opaque canonical sprite-pixel row ({@code 0..15}). */
    public static int unpackTopRow(int auxBits) {
        return (auxBits & TOP_ROW_MASK) >>> TOP_ROW_SHIFT;
    }

    /** Extracts all strand flag bits (excluding {@link #FLAG_HAS_STRAND}). */
    public static int unpackFlags(int auxBits) {
        return auxBits & ALL_FLAGS_MASK;
    }

    /** Quantizes a block-local X or Z coordinate in {@code [0, 1]} into {@code 0..31}. */
    public static int quantizeCenter(float localCoord) {
        if (!Float.isFinite(localCoord)) {
            return 0;
        }
        return clamp(Math.round(localCoord * MAX_CENTER), 0, MAX_CENTER);
    }

    /**
     * Quantizes an undirected horizontal tangent vector {@code (tx, tz)} into {@code 0..7}
     * representing {@code idx * pi / 8} ({@code 22.5 deg} steps) in {@code [0, pi)}.
     * Opposite vectors {@code (tx, tz)} and {@code (-tx, -tz)} always return the same index.
     */
    public static int quantizeTangent(float tx, float tz) {
        if (!Float.isFinite(tx) || !Float.isFinite(tz)) {
            return 0;
        }
        float cx = tx;
        float cz = tz;
        if (cz < -EPS_TANGENT || (Math.abs(cz) <= EPS_TANGENT && cx < 0.0f)) {
            cx = -cx;
            cz = -cz;
        }
        double angle = Math.atan2(cz, cx);
        if (angle < 0.0) {
            angle += Math.PI;
        }
        return ((int) Math.round(angle * (8.0 / Math.PI))) & 0x7;
    }

    /**
     * Returns {@code true} when {@code (tx, tz)} points opposite to the canonical half-plane
     * direction for {@code tangentIdx}, so front and back faces sort strands in identical order.
     */
    static boolean isCanonicalTangentFlipped(float tx, float tz, int tangentIdx) {
        boolean flip = tz < -EPS_TANGENT || (Math.abs(tz) <= EPS_TANGENT && tx < 0.0f);
        if (tangentIdx == 0) {
            float cx = flip ? -tx : tx;
            if (cx < 0.0f) {
                flip = !flip;
            }
        }
        return flip;
    }

    // -------------------------------------------------------------------------
    // Bytecode-hook entrypoints (called from Mc264Hooks on the client only)
    // -------------------------------------------------------------------------

    /**
     * Head hook on {@code SectionBufferBuilder.addQuad(float, float, float, BakedQuad, QuadInstance)}.
     * Returns {@code true} when {@code quad} was subdivided and emitted as sub-quads (caller returns
     * early), or {@code false} to emit the original quad unchanged.
     */
    public static boolean tryAddSubdivided(
        SectionBufferBuilder builder,
        float x,
        float y,
        float z,
        BakedQuad quad,
        QuadInstance instance
    ) {
        int mask = effectiveMask;
        if (mask == 0 || builder == null || quad == null || instance == null) {
            return false;
        }
        int blockTag = TerrainMaterialClassifier.currentTag();
        int blockMat = blockTag & TerrainMaterialClassifier.MAT_MASK;
        if ((mask & VALID_CLASS_MASK & (1 << blockMat)) == 0) {
            return false;
        }
        ThreadState ts = TL_STATE.get();
        if (ts.emitting) {
            return false;
        }
        Direction dir = quad.direction();
        if (dir != null && (dir == Direction.UP || dir == Direction.DOWN)) {
            return false;
        }
        int tag = blockTag;
        if (blockMat == TerrainMaterialClassifier.MAT_POTTED_PLANT) {
            tag = TerrainMaterialClassifier.resolveQuadTag(quad);
            if ((tag & TerrainMaterialClassifier.MAT_MASK) != TerrainMaterialClassifier.MAT_POTTED_PLANT) {
                return false;
            }
        }
        SubQuad[] subs = getOrBuildSubQuads(quad, blockMat, tag, ts);
        if (subs == null || subs.length == 0) {
            return false;
        }
        emitSubQuads(builder, x, y, z, instance, subs, tag, ts);
        return true;
    }

    /**
     * Hook inside {@code SectionBufferBuilder.addQuad(BakedQuad, float, float, float, int, int, long)}
     * immediately after {@link TerrainMaterialClassifier#stampFace}.
     *
     * <p>Does nothing when subdivision is disabled ({@code effectiveMask == 0}). While enabled,
     * writes the active sub-quad's {@code auxBits} (or {@code 0} for non-subdivided, rigid, and
     * fluid quads) to {@code facePtr + 28}, and preserves the validated parent {@code packedData2.z}
     * tag on emitted sub-quads (so a potted-plant bottom tier below {@code y = 6/16} keeps
     * {@code MAT_POTTED_PLANT}).
     */
    public static void stampAux(long facePtr) {
        if (effectiveMask == 0) {
            return;
        }
        ThreadState ts = TL_STATE.get();
        MemoryUtil.memPutInt(facePtr + FACE_AUX_OFFSET, ts.auxBits);
        if (ts.emitting) {
            MemoryUtil.memPutInt(facePtr + TerrainMaterialClassifier.FACE_META_OFFSET, ts.parentTag);
        }
    }

    /** Returns {@code true} when the current thread is currently emitting subdivided sub-quads. */
    static boolean isEmittingOnCurrentThread() {
        return TL_STATE.get().emitting;
    }

    private static void emitSubQuads(
        SectionBufferBuilder builder,
        float x,
        float y,
        float z,
        QuadInstance instance,
        SubQuad[] subs,
        int parentTag,
        ThreadState ts
    ) {
        int br0 = instance.getBrightness(0) & 0xFF;
        int br1 = instance.getBrightness(1) & 0xFF;
        int br2 = instance.getBrightness(2) & 0xFF;
        int br3 = instance.getBrightness(3) & 0xFF;
        int lc0 = instance.getLightCoords(0);
        int lc1 = instance.getLightCoords(1);
        int lc2 = instance.getLightCoords(2);
        int lc3 = instance.getLightCoords(3);
        boolean uniform = (br0 == br1 && br0 == br2 && br0 == br3)
            && (lc0 == lc1 && lc0 == lc2 && lc0 == lc3);
        QuadInstance scratch = null;
        if (!uniform) {
            scratch = ts.scratchInstance();
            scratch.setColor(instance.getColor());
            scratch.setOverlayCoords(instance.overlayCoords());
        }
        ts.emitting = true;
        ts.parentTag = parentTag;
        try {
            for (int i = 0; i < subs.length; i++) {
                SubQuad sq = subs[i];
                ts.auxBits = sq.auxBits;
                QuadInstance out = instance;
                if (!uniform) {
                    interpolateInstance(scratch, sq, br0, br1, br2, br3, lc0, lc1, lc2, lc3);
                    out = scratch;
                }
                builder.addQuad(x, y, z, sq.quad, out);
            }
        } finally {
            ts.auxBits = 0;
            ts.parentTag = TerrainMaterialClassifier.TAG_RIGID;
            ts.emitting = false;
        }
    }

    private static void interpolateInstance(
        QuadInstance dst,
        SubQuad sq,
        int br0, int br1, int br2, int br3,
        int lc0, int lc1, int lc2, int lc3
    ) {
        float a0 = sq.a0, a1 = sq.a1, b0 = sq.b0, b1 = sq.b1;
        dst.setBrightness(0, interpolateBrightness(br0, br1, br2, br3, a0, b0));
        dst.setBrightness(1, interpolateBrightness(br0, br1, br2, br3, a1, b0));
        dst.setBrightness(2, interpolateBrightness(br0, br1, br2, br3, a1, b1));
        dst.setBrightness(3, interpolateBrightness(br0, br1, br2, br3, a0, b1));
        dst.setLightCoords(0, interpolateLightCoords(lc0, lc1, lc2, lc3, a0, b0));
        dst.setLightCoords(1, interpolateLightCoords(lc0, lc1, lc2, lc3, a1, b0));
        dst.setLightCoords(2, interpolateLightCoords(lc0, lc1, lc2, lc3, a1, b1));
        dst.setLightCoords(3, interpolateLightCoords(lc0, lc1, lc2, lc3, a0, b1));
    }

    /** Bilinearly interpolates a corner {@code u8} brightness value ({@code 0..255}). */
    static short interpolateBrightness(int b0, int b1, int b2, int b3, float a, float b) {
        int v = Math.round(bilerp(b0 & 0xFF, b1 & 0xFF, b2 & 0xFF, b3 & 0xFF, a, b));
        return (short) clamp(v, 0, 255);
    }

    /**
     * Bilinearly interpolates packed Minecraft lightmap coordinates (block light in bits
     * {@code 0..7}, sky light in bits {@code 16..23}) independently.
     */
    static int interpolateLightCoords(int lc0, int lc1, int lc2, int lc3, float a, float b) {
        int blk = clamp(Math.round(bilerp(lc0 & 0xFF, lc1 & 0xFF, lc2 & 0xFF, lc3 & 0xFF, a, b)), 0, 255);
        int sky = clamp(Math.round(bilerp(
            (lc0 >>> 16) & 0xFF, (lc1 >>> 16) & 0xFF, (lc2 >>> 16) & 0xFF, (lc3 >>> 16) & 0xFF, a, b)), 0, 255);
        return blk | (sky << 16);
    }

    /** Bilinear interpolation on cyclic quad corners {@code (0, 1, 2, 3)}: {@code a} along {@code 0->1}, {@code b} along {@code 0->3}. */
    static float bilerp(float c0, float c1, float c2, float c3, float a, float b) {
        float e0 = c0 + (c1 - c0) * a;
        float e1 = c3 + (c2 - c3) * a;
        return e0 + (e1 - e0) * b;
    }

    // -------------------------------------------------------------------------
    // Cache lookup & sprite alpha projection
    // -------------------------------------------------------------------------

    private static SubQuad[] getOrBuildSubQuads(BakedQuad quad, int mat, int tag, ThreadState ts) {
        BakedQuad.MaterialInfo info = quad.materialInfo();
        if (info == null) {
            return NO_SPLIT;
        }
        TextureAtlasSprite sprite = info.sprite();
        if (sprite == null) {
            return NO_SPLIT;
        }
        SpriteContents contents = sprite.contents();
        if (contents == null) {
            return NO_SPLIT;
        }
        Identifier name = contents.name();
        if (name != null && isMissingSprite(name.getNamespace(), name.getPath())) {
            return NO_SPLIT;
        }
        boolean singleStem = isSingleStem(
            mat,
            name != null ? name.getNamespace() : null,
            name != null ? name.getPath() : null
        );
        boolean topAnchored = (tag & TerrainMaterialClassifier.FLAG_TOP_ANCHORED) != 0;
        int mode = (singleStem ? MODE_SINGLE_STEM : 0) | (topAnchored ? MODE_TOP_ANCHORED : 0);

        ConcurrentHashMap<CacheKey, SubQuad[]> snapshot = quadCache;
        CacheKey probe = ts.probe;
        probe.quad = quad;
        probe.mode = mode;
        SubQuad[] hit;
        try {
            hit = snapshot.get(probe);
        } finally {
            probe.quad = null;
        }
        if (hit != null) {
            return hit;
        }

        SubQuad[] built = NO_SPLIT;
        if (!isHorizontalQuad(quad)) {
            int[] rowMask = getOrReadSpriteMask(contents);
            if (rowMask != null && rowMask.length == GRID_SIZE) {
                SubQuad[] res = buildSubQuadsFromMask(
                    quad,
                    sprite.getU0(), sprite.getU1(),
                    sprite.getV0(), sprite.getV1(),
                    rowMask, singleStem, topAnchored
                );
                if (res != null && res.length > 0) {
                    built = res;
                }
            }
        }
        return storeInQuadCache(snapshot, quad, mode, built);
    }

    /** Package-private cache insertion used by both live baking and pure bounded-cache tests. */
    static SubQuad[] storeInQuadCache(
        ConcurrentHashMap<CacheKey, SubQuad[]> snapshot,
        BakedQuad quad,
        int mode,
        SubQuad[] built
    ) {
        CacheKey key = new CacheKey(quad, mode);
        synchronized (CACHE_LOCK) {
            ConcurrentHashMap<CacheKey, SubQuad[]> cur = quadCache;
            if (snapshot != null && cur != snapshot) {
                // Resource reload cleared the cache while we were building; do not retain stale quads.
                return built;
            }
            SubQuad[] existing = cur.get(key);
            if (existing != null) {
                return existing;
            }
            while (cur.size() >= MAX_CACHE_ENTRIES && !quadCacheOrder.isEmpty()) {
                CacheKey victim = quadCacheOrder.pollFirst();
                cur.remove(victim);
            }
            cur.put(key, built);
            quadCacheOrder.addLast(key);
            return built;
        }
    }

    /** Package-private helper for compile-only-safe cache cap and identity-dedup tests. */
    static SubQuad[] getOrBuildCachedForTest(
        BakedQuad quad,
        int mode,
        int[] rowMask
    ) {
        ConcurrentHashMap<CacheKey, SubQuad[]> snapshot = quadCache;
        ThreadState ts = TL_STATE.get();
        ts.probe.quad = quad;
        ts.probe.mode = mode;
        SubQuad[] hit;
        try {
            hit = snapshot.get(ts.probe);
        } finally {
            ts.probe.quad = null;
        }
        if (hit != null) {
            return hit;
        }
        SubQuad[] built = buildSubQuadsFromMask(
            quad, 0.0f, 1.0f, 0.0f, 1.0f, rowMask,
            (mode & MODE_SINGLE_STEM) != 0, (mode & MODE_TOP_ANCHORED) != 0);
        if (built == null || built.length == 0) {
            built = NO_SPLIT;
        }
        return storeInQuadCache(snapshot, quad, mode, built);
    }

    private static int[] getOrReadSpriteMask(SpriteContents contents) {
        ConcurrentHashMap<IdentityKey, int[]> snapshot = spriteCache;
        IdentityKey key = new IdentityKey(contents);
        int[] hit = snapshot.get(key);
        if (hit != null) {
            return hit == UNREADABLE_MASK ? null : hit;
        }
        int[] read = readSpriteAlphaMask(contents);
        int[] stored = read != null ? read : UNREADABLE_MASK;
        synchronized (CACHE_LOCK) {
            ConcurrentHashMap<IdentityKey, int[]> cur = spriteCache;
            if (cur != snapshot) {
                return read;
            }
            int[] existing = cur.get(key);
            if (existing != null) {
                return existing == UNREADABLE_MASK ? null : existing;
            }
            while (cur.size() >= MAX_SPRITE_CACHE_ENTRIES && !spriteCacheOrder.isEmpty()) {
                IdentityKey victim = spriteCacheOrder.pollFirst();
                cur.remove(victim);
            }
            cur.put(key, stored);
            spriteCacheOrder.addLast(key);
            return read;
        }
    }

    /**
     * Conservatively projects {@code contents}'s non-transparent pixels (unioned across all unique
     * animation frames) onto a {@code 16x16} canonical bitmask ({@code rowMask[y]} bit {@code x}).
     * Returns {@code null} (fail closed) on null, closed, non-RGBA, out-of-range, or oversized sprites.
     */
    static int[] readSpriteAlphaMask(SpriteContents contents) {
        if (contents == null) {
            return null;
        }
        try {
            int w = contents.width();
            int h = contents.height();
            if (w <= 0 || h <= 0 || w > MAX_SPRITE_DIM || h > MAX_SPRITE_DIM) {
                return null;
            }
            boolean animated = contents.isAnimated();
            IntList frames = null;
            int frameCount = 1;
            if (animated) {
                frames = contents.getUniqueFrames();
                if (frames == null || frames.isEmpty() || frames.size() > MAX_ANIM_FRAMES) {
                    return null;
                }
                frameCount = frames.size();
            }
            int[] rowMask = new int[GRID_SIZE];
            for (int cy = 0; cy < GRID_SIZE; cy++) {
                int py0 = (cy * h) / GRID_SIZE;
                int py1 = Math.min(h, ((cy + 1) * h + GRID_SIZE - 1) / GRID_SIZE);
                if (py1 <= py0) py1 = Math.min(h, py0 + 1);
                int bits = 0;
                for (int cx = 0; cx < GRID_SIZE; cx++) {
                    int px0 = (cx * w) / GRID_SIZE;
                    int px1 = Math.min(w, ((cx + 1) * w + GRID_SIZE - 1) / GRID_SIZE);
                    if (px1 <= px0) px1 = Math.min(w, px0 + 1);
                    if (anyOpaque(contents, frames, frameCount, px0, px1, py0, py1)) {
                        bits |= (1 << cx);
                    }
                }
                rowMask[cy] = bits;
            }
            return rowMask;
        } catch (RuntimeException ex) {
            // Closed NativeImage (IllegalStateException), non-RGBA format (IllegalArgumentException),
            // or concurrent reload invalidation: fail closed to the original unsubdivided quad.
            return null;
        }
    }

    private static boolean anyOpaque(
        SpriteContents contents,
        IntList frames,
        int frameCount,
        int px0, int px1,
        int py0, int py1
    ) {
        for (int fi = 0; fi < frameCount; fi++) {
            int frame = frames != null ? frames.getInt(fi) : 0;
            for (int py = py0; py < py1; py++) {
                for (int px = px0; px < px1; px++) {
                    if (!contents.isTransparent(frame, px, py)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean isMissingSprite(String namespace, String path) {
        return "missingno".equals(path) && (namespace == null || "minecraft".equals(namespace));
    }

    /**
     * Returns {@code true} when a quad of material class {@code mat} and sprite {@code namespace:path}
     * must be subdivided vertically only (never split horizontally down a stem, blossom, or frond).
     */
    static boolean isSingleStem(int mat, String namespace, String path) {
        if (mat == TerrainMaterialClassifier.MAT_FLOWER
            || mat == TerrainMaterialClassifier.MAT_SAPLING
            || mat == TerrainMaterialClassifier.MAT_POTTED_PLANT) {
            return true;
        }
        if (path == null || path.isEmpty()) {
            return false;
        }
        String p = path.startsWith("block/") ? path.substring(6) : path;
        if (p.equals("fern") || p.startsWith("large_fern") || p.endsWith("_fern") || p.contains("_fern_")) {
            return true;
        }
        if (namespace != null && !"minecraft".equals(namespace)) {
            return false;
        }
        return p.startsWith("sunflower")
            || p.startsWith("lilac")
            || p.startsWith("rose_bush")
            || p.startsWith("peony")
            || p.startsWith("pitcher_")
            || p.startsWith("torchflower")
            || p.equals("dead_bush")
            || p.contains("mushroom")
            || p.contains("fungus")
            || p.startsWith("bamboo_")
            || p.contains("dripleaf")
            || p.startsWith("spore_blossom")
            || p.startsWith("mangrove_propagule")
            || p.startsWith("cocoa_")
            || p.startsWith("sea_pickle")
            || p.endsWith("_stem")
            || p.contains("coral");
    }

    /** Returns {@code true} when {@code quad} faces {@code UP}/{@code DOWN} or has a dominant {@code |ny|} normal. */
    static boolean isHorizontalQuad(BakedQuad quad) {
        if (quad == null) {
            return true;
        }
        Direction dir = quad.direction();
        if (dir != null && (dir == Direction.UP || dir == Direction.DOWN)) {
            return true;
        }
        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();
        float d1x = p2.x() - p0.x(), d1y = p2.y() - p0.y(), d1z = p2.z() - p0.z();
        float d2x = p3.x() - p1.x(), d2y = p3.y() - p1.y(), d2z = p3.z() - p1.z();
        float nx = d1y * d2z - d1z * d2y;
        float ny = d1z * d2x - d1x * d2z;
        float nz = d1x * d2y - d1y * d2x;
        float ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        if (!Float.isFinite(ax) || !Float.isFinite(ay) || !Float.isFinite(az)) {
            return true;
        }
        float horiz = (float) Math.hypot(ax, az);
        if (horiz < 1.0e-6f && ay < 1.0e-6f) {
            return true;
        }
        return ay >= horiz;
    }

    // -------------------------------------------------------------------------
    // Geometry + UV subdivision and valley detection
    // -------------------------------------------------------------------------

    /**
     * Builds bilinear sub-quads for {@code quad} from a canonical {@code 16x16} opaque bitmask.
     * Returns {@link #NO_SPLIT} when no valid split applies or when the quad/UVs cannot be safely
     * subdivided (preserving the original quad unchanged).
     */
    static SubQuad[] buildSubQuadsFromMask(
        BakedQuad quad,
        float spriteU0, float spriteU1,
        float spriteV0, float spriteV1,
        int[] rowMask,
        boolean singleStem,
        boolean topAnchored
    ) {
        if (quad == null || rowMask == null || rowMask.length != GRID_SIZE || isHorizontalQuad(quad)) {
            return NO_SPLIT;
        }
        float duSprite = spriteU1 - spriteU0;
        float dvSprite = spriteV1 - spriteV0;
        if (!Float.isFinite(duSprite) || !Float.isFinite(dvSprite)
            || Math.abs(duSprite) < 1.0e-7f || Math.abs(dvSprite) < 1.0e-7f) {
            return NO_SPLIT;
        }

        Vector3fc p0 = quad.position0();
        Vector3fc p1 = quad.position1();
        Vector3fc p2 = quad.position2();
        Vector3fc p3 = quad.position3();
        float x0 = p0.x(), y0 = p0.y(), z0 = p0.z();
        float x1 = p1.x(), y1 = p1.y(), z1 = p1.z();
        float x2 = p2.x(), y2 = p2.y(), z2 = p2.z();
        float x3 = p3.x(), y3 = p3.y(), z3 = p3.z();

        float u0 = UVPair.unpackU(quad.packedUV0()), v0 = UVPair.unpackV(quad.packedUV0());
        float u1 = UVPair.unpackU(quad.packedUV1()), v1 = UVPair.unpackV(quad.packedUV1());
        float u2 = UVPair.unpackU(quad.packedUV2()), v2 = UVPair.unpackV(quad.packedUV2());
        float u3 = UVPair.unpackU(quad.packedUV3()), v3 = UVPair.unpackV(quad.packedUV3());

        float su0 = (u0 - spriteU0) / duSprite, sv0 = (v0 - spriteV0) / dvSprite;
        float su1 = (u1 - spriteU0) / duSprite, sv1 = (v1 - spriteV0) / dvSprite;
        float su2 = (u2 - spriteU0) / duSprite, sv2 = (v2 - spriteV0) / dvSprite;
        float su3 = (u3 - spriteU0) / duSprite, sv3 = (v3 - spriteV0) / dvSprite;
        if (!inUnitUv(su0) || !inUnitUv(su1) || !inUnitUv(su2) || !inUnitUv(su3)
            || !inUnitUv(sv0) || !inUnitUv(sv1) || !inUnitUv(sv2) || !inUnitUv(sv3)) {
            return NO_SPLIT;
        }
        su0 = clamp01(su0); su1 = clamp01(su1); su2 = clamp01(su2); su3 = clamp01(su3);
        sv0 = clamp01(sv0); sv1 = clamp01(sv1); sv2 = clamp01(sv2); sv3 = clamp01(sv3);

        // Identify which opposite-edge pair is horizontal (s) vs vertical (t).
        float vertA = Math.abs(y1 - y0) + Math.abs(y2 - y3);
        float vertB = Math.abs(y3 - y0) + Math.abs(y2 - y1);
        float horizA = (float) (Math.hypot(x1 - x0, z1 - z0) + Math.hypot(x2 - x3, z2 - z3));
        float horizB = (float) (Math.hypot(x3 - x0, z3 - z0) + Math.hypot(x2 - x1, z2 - z1));
        boolean aIsHoriz = vertB > vertA;
        float horizLen = aIsHoriz ? horizA : horizB;
        float horizDy = aIsHoriz ? vertA : vertB;
        float vertDy = aIsHoriz ? vertB : vertA;
        if (horizLen < EPS_GEOM || vertDy < EPS_GEOM || horizDy > 0.5f * horizLen) {
            return NO_SPLIT;
        }

        float suS0, suS1, svS0, svS1, svT0, svT1, suT0, suT1;
        float xS0, xS1, zS0, zS1;
        if (aIsHoriz) {
            suS0 = 0.5f * (su0 + su3); suS1 = 0.5f * (su1 + su2);
            svS0 = 0.5f * (sv0 + sv3); svS1 = 0.5f * (sv1 + sv2);
            svT0 = 0.5f * (sv0 + sv1); svT1 = 0.5f * (sv3 + sv2);
            suT0 = 0.5f * (su0 + su1); suT1 = 0.5f * (su3 + su2);
            xS0 = 0.5f * (x0 + x3); xS1 = 0.5f * (x1 + x2);
            zS0 = 0.5f * (z0 + z3); zS1 = 0.5f * (z1 + z2);
        } else {
            suS0 = 0.5f * (su0 + su1); suS1 = 0.5f * (su3 + su2);
            svS0 = 0.5f * (sv0 + sv1); svS1 = 0.5f * (sv3 + sv2);
            svT0 = 0.5f * (sv0 + sv3); svT1 = 0.5f * (sv1 + sv2);
            suT0 = 0.5f * (su0 + su3); suT1 = 0.5f * (su1 + su2);
            xS0 = 0.5f * (x0 + x1); xS1 = 0.5f * (x3 + x2);
            zS0 = 0.5f * (z0 + z1); zS1 = 0.5f * (z3 + z2);
        }

        float dSu = suS1 - suS0;
        float dSv = svT1 - svT0;
        if (Math.abs(dSu) < EPS_GEOM || Math.abs(dSv) < EPS_GEOM
            || Math.abs(svS1 - svS0) > 0.1f * Math.abs(dSu)
            || Math.abs(suT1 - suT0) > 0.1f * Math.abs(dSv)) {
            return NO_SPLIT;
        }

        float minSu = Math.min(suS0, suS1), maxSu = Math.max(suS0, suS1);
        float minSv = Math.min(svT0, svT1), maxSv = Math.max(svT0, svT1);
        int qCol0 = clamp((int) Math.floor(minSu * GRID_SIZE + EPS_UV), 0, GRID_SIZE - 1);
        int qCol1 = clamp((int) Math.ceil(maxSu * GRID_SIZE - EPS_UV), qCol0 + 1, GRID_SIZE);
        int qRow0 = clamp((int) Math.floor(minSv * GRID_SIZE + EPS_UV), 0, GRID_SIZE - 1);
        int qRow1 = clamp((int) Math.ceil(maxSv * GRID_SIZE - EPS_UV), qRow0 + 1, GRID_SIZE);

        int[] strands = detectStrands(rowMask, qCol0, qCol1, qRow0, qRow1, singleStem, topAnchored);
        int strandCount = strands.length;
        if (strandCount == 0) {
            return NO_SPLIT;
        }

        // Compute overall opaque row span [qTop, qBot) within the quad's UV rectangle.
        int qTop = GRID_SIZE;
        int qBot = -1;
        int colSliceMask = ((1 << (qCol1 - qCol0)) - 1) << qCol0;
        for (int r = qRow0; r < qRow1; r++) {
            if ((rowMask[r] & colSliceMask) != 0) {
                if (r < qTop) qTop = r;
                qBot = r + 1;
            }
        }
        if (qBot <= qTop) {
            return NO_SPLIT;
        }
        int opaqueRows = qBot - qTop;
        int tiers = chooseVerticalTiers(opaqueRows);
        if (strandCount == 1 && tiers == 1) {
            return NO_SPLIT;
        }

        // Full-sprite column occupancy for honest FLAG_OPEN_EDGES (no neighbor/atlas bleed).
        int[] fullColOpaque = new int[GRID_SIZE];
        int anyRow = 0;
        for (int r = 0; r < GRID_SIZE; r++) {
            anyRow |= rowMask[r];
        }
        for (int c = 0; c < GRID_SIZE; c++) {
            fullColOpaque[c] = (anyRow >>> c) & 1;
        }

        // Canonical undirected horizontal tangent and stable front/back strand ordering.
        float tx = xS1 - xS0;
        float tz = zS1 - zS0;
        if (Math.hypot(tx, tz) < EPS_GEOM) {
            return NO_SPLIT;
        }
        int tangentIdx = quantizeTangent(tx, tz);
        boolean canonFlipped = isCanonicalTangentFlipped(tx, tz, tangentIdx);
        float cx0 = canonFlipped ? xS1 : xS0;
        float cx1 = canonFlipped ? xS0 : xS1;
        float cz0 = canonFlipped ? zS1 : zS0;
        float cz1 = canonFlipped ? zS0 : zS1;

        // Sort strand indices by canonical world-space midpoint along the undirected tangent.
        float[] sGeom0 = new float[strandCount];
        float[] sGeom1 = new float[strandCount];
        float[] cMids = new float[strandCount];
        int[] order = new int[strandCount];
        boolean multiStrand = strandCount >= 2;
        for (int i = 0; i < strandCount; i++) {
            int uMin = strands[i] & 0xFF;
            int uMax = (strands[i] >>> 8) & 0xFF;
            float suA = clampFloat(uMin * INV_GRID, minSu, maxSu);
            float suB = clampFloat(uMax * INV_GRID, minSu, maxSu);
            float sA = clamp01((suA - suS0) / dSu);
            float sB = clamp01((suB - suS0) / dSu);
            float sOp0 = Math.min(sA, sB);
            float sOp1 = Math.max(sA, sB);
            if (multiStrand) {
                sGeom0[i] = sOp0;
                sGeom1[i] = sOp1;
            } else {
                // Single-stem / unsplit horizontally: preserve full horizontal quad extent.
                sGeom0[i] = 0.0f;
                sGeom1[i] = 1.0f;
            }
            float sOpMid = 0.5f * (sOp0 + sOp1);
            cMids[i] = canonFlipped ? (1.0f - sOpMid) : sOpMid;
            order[i] = i;
        }
        // Insertion sort (strandCount <= 8, zero allocation).
        for (int i = 1; i < strandCount; i++) {
            int key = order[i];
            float km = cMids[key];
            int j = i - 1;
            while (j >= 0 && cMids[order[j]] > km) {
                order[j + 1] = order[j];
                j--;
            }
            order[j + 1] = key;
        }

        // Row-aligned vertical tier boundaries over [qTop, qBot).
        int[] tierRows = new int[tiers + 1];
        tierRows[0] = qTop;
        for (int k = 1; k < tiers; k++) {
            tierRows[k] = qTop + (opaqueRows * k) / tiers;
        }
        tierRows[tiers] = qBot;

        ArrayList<SubQuad> out = new ArrayList<>(strandCount * tiers);
        Direction dir = quad.direction();
        BakedQuad.MaterialInfo matInfo = quad.materialInfo();
        float[] t0Buf = new float[MAX_VERT_TIERS];
        float[] t1Buf = new float[MAX_VERT_TIERS];

        for (int rank = 0; rank < strandCount; rank++) {
            int si = order[rank];
            float s0 = sGeom0[si];
            float s1 = sGeom1[si];
            if (s1 - s0 < EPS_UV) {
                continue;
            }
            int uMin = strands[si] & 0xFF;
            int uMax = (strands[si] >>> 8) & 0xFF;
            int sMask = ((1 << (uMax - uMin)) - 1) << uMin;

            // Strand-specific topmost opaque row and surviving (non-transparent) vertical tiers.
            int topRow = GRID_SIZE - 1;
            for (int r = qTop; r < qBot; r++) {
                if ((rowMask[r] & sMask) != 0) {
                    topRow = r;
                    break;
                }
            }
            int liveTiers = 0;
            for (int k = 0; k < tiers; k++) {
                int r0 = tierRows[k];
                int r1 = tierRows[k + 1];
                if (r1 <= r0 || !hasOpaqueInRows(rowMask, r0, r1, sMask)) {
                    continue;
                }
                float svA = clampFloat(r0 * INV_GRID, minSv, maxSv);
                float svB = clampFloat(r1 * INV_GRID, minSv, maxSv);
                float tA = clamp01((svA - svT0) / dSv);
                float tB = clamp01((svB - svT0) / dSv);
                float t0 = Math.min(tA, tB);
                float t1 = Math.max(tA, tB);
                if (t1 - t0 < EPS_UV) {
                    continue;
                }
                t0Buf[liveTiers] = t0;
                t1Buf[liveTiers] = t1;
                liveTiers++;
            }
            if (liveTiers == 0) {
                continue;
            }

            float cMid = cMids[si];
            int qcx = quantizeCenter(cx0 + (cx1 - cx0) * cMid);
            int qcz = quantizeCenter(cz0 + (cz1 - cz0) * cMid);
            boolean leftOpen = (uMin > 0 && fullColOpaque[uMin - 1] == 0)
                || (uMin == 0 && fullColOpaque[0] == 0);
            boolean rightOpen = (uMax < GRID_SIZE && fullColOpaque[uMax] == 0)
                || (uMax == GRID_SIZE && fullColOpaque[GRID_SIZE - 1] == 0);
            int flags = 0;
            if (multiStrand) flags |= FLAG_MULTI_STRAND;
            if (leftOpen && rightOpen) flags |= FLAG_OPEN_EDGES;
            if (liveTiers >= 2) flags |= FLAG_SUBDIVIDED_VERT;
            int auxBits = packAux(qcx, qcz, tangentIdx, rank, uMin, uMax, topRow, flags);

            for (int k = 0; k < liveTiers; k++) {
                float a0 = aIsHoriz ? s0 : t0Buf[k];
                float a1 = aIsHoriz ? s1 : t1Buf[k];
                float b0 = aIsHoriz ? t0Buf[k] : s0;
                float b1 = aIsHoriz ? t1Buf[k] : s1;
                BakedQuad sub = new BakedQuad(
                    new Vector3f(
                        bilerp(x0, x1, x2, x3, a0, b0),
                        bilerp(y0, y1, y2, y3, a0, b0),
                        bilerp(z0, z1, z2, z3, a0, b0)),
                    new Vector3f(
                        bilerp(x0, x1, x2, x3, a1, b0),
                        bilerp(y0, y1, y2, y3, a1, b0),
                        bilerp(z0, z1, z2, z3, a1, b0)),
                    new Vector3f(
                        bilerp(x0, x1, x2, x3, a1, b1),
                        bilerp(y0, y1, y2, y3, a1, b1),
                        bilerp(z0, z1, z2, z3, a1, b1)),
                    new Vector3f(
                        bilerp(x0, x1, x2, x3, a0, b1),
                        bilerp(y0, y1, y2, y3, a0, b1),
                        bilerp(z0, z1, z2, z3, a0, b1)),
                    UVPair.pack(bilerp(u0, u1, u2, u3, a0, b0), bilerp(v0, v1, v2, v3, a0, b0)),
                    UVPair.pack(bilerp(u0, u1, u2, u3, a1, b0), bilerp(v0, v1, v2, v3, a1, b0)),
                    UVPair.pack(bilerp(u0, u1, u2, u3, a1, b1), bilerp(v0, v1, v2, v3, a1, b1)),
                    UVPair.pack(bilerp(u0, u1, u2, u3, a0, b1), bilerp(v0, v1, v2, v3, a0, b1)),
                    dir,
                    matInfo
                );
                out.add(new SubQuad(sub, a0, a1, b0, b1, auxBits));
            }
        }

        if (out.isEmpty()) {
            return NO_SPLIT;
        }
        if (out.size() == 1 && !multiStrand) {
            SubQuad only = out.get(0);
            if (only.a0 <= EPS_UV && only.a1 >= 1.0f - EPS_UV
                && only.b0 <= EPS_UV && only.b1 >= 1.0f - EPS_UV) {
                return NO_SPLIT;
            }
        }
        return out.toArray(new SubQuad[0]);
    }

    /** Chooses 1, 2, or 3 vertical bend tiers from the quad's opaque canonical row height. */
    static int chooseVerticalTiers(int opaqueRows) {
        if (opaqueRows >= 10) {
            return 3;
        }
        if (opaqueRows >= 4) {
            return 2;
        }
        return 1;
    }

    /**
     * Detects horizontal strand spans in canonical {@code [qCol0, qCol1)} sprite-pixel space.
     * Each returned {@code int} encodes {@code uMin | (uMax << 8)} (ascending, {@code <= MAX_STRANDS}).
     * Returns an empty array when the region is 100% transparent.
     */
    static int[] detectStrands(
        int[] rowMask,
        int qCol0, int qCol1,
        int qRow0, int qRow1,
        boolean singleStem,
        boolean topAnchored
    ) {
        if (rowMask == null || rowMask.length != GRID_SIZE
            || qCol0 < 0 || qCol1 > GRID_SIZE || qCol0 >= qCol1
            || qRow0 < 0 || qRow1 > GRID_SIZE || qRow0 >= qRow1) {
            return new int[0];
        }
        int[] colCount = new int[GRID_SIZE];
        int firstOp = -1;
        int lastOp = -1;
        for (int c = qCol0; c < qCol1; c++) {
            int bit = 1 << c;
            int cnt = 0;
            for (int r = qRow0; r < qRow1; r++) {
                if ((rowMask[r] & bit) != 0) cnt++;
            }
            colCount[c] = cnt;
            if (cnt > 0) {
                if (firstOp < 0) firstOp = c;
                lastOp = c;
            }
        }
        if (firstOp < 0) {
            return new int[0];
        }
        if (singleStem) {
            return new int[] { packSpan(firstOp, lastOp + 1) };
        }

        // Pass 1: split on 100% transparent columns and zero-adjacency seams (zero cut pixels).
        int[] starts = new int[GRID_SIZE];
        int[] ends = new int[GRID_SIZE];
        int count = 0;
        int c = firstOp;
        while (c <= lastOp) {
            while (c <= lastOp && colCount[c] == 0) c++;
            if (c > lastOp) break;
            int r0 = c;
            while (c <= lastOp && colCount[c] > 0) c++;
            int r1 = c;
            int segStart = r0;
            for (int x = r0 + 2; x <= r1 - 2; x++) {
                if (x - segStart >= 2 && seamCount(rowMask, qRow0, qRow1, x) == 0) {
                    starts[count] = segStart;
                    ends[count] = x;
                    count++;
                    segStart = x;
                }
            }
            starts[count] = segStart;
            ends[count] = r1;
            count++;
        }

        // Pass 2: greedily split wide runs (>= 6 px) at deep valleys in the free (non-root) 75% band.
        int[] outStarts = new int[GRID_SIZE];
        int[] outEnds = new int[GRID_SIZE];
        int outCount = 0;
        int[] stackS = new int[GRID_SIZE];
        int[] stackE = new int[GRID_SIZE];
        for (int i = 0; i < count; i++) {
            int sp = 0;
            stackS[sp] = starts[i];
            stackE[sp] = ends[i];
            sp++;
            while (sp > 0) {
                sp--;
                int r0 = stackS[sp];
                int r1 = stackE[sp];
                int remainingRuns = (count - 1 - i) + sp;
                int split = -1;
                if (r1 - r0 >= 6 && outCount + 1 + remainingRuns < MAX_STRANDS) {
                    split = findBestTipValley(rowMask, r0, r1, qRow0, qRow1, topAnchored);
                }
                if (split > r0 && split < r1) {
                    // Push right first so left is popped first (keeps ascending order).
                    stackS[sp] = split;
                    stackE[sp] = r1;
                    sp++;
                    stackS[sp] = r0;
                    stackE[sp] = split;
                    sp++;
                } else {
                    outStarts[outCount] = r0;
                    outEnds[outCount] = r1;
                    outCount++;
                }
            }
        }

        // Pass 3: cap at MAX_STRANDS by merging the closest/narrowest adjacent pair.
        while (outCount > MAX_STRANDS) {
            int bestIdx = 0;
            int bestGap = Integer.MAX_VALUE;
            int bestWidth = Integer.MAX_VALUE;
            for (int i = 0; i < outCount - 1; i++) {
                int gap = outStarts[i + 1] - outEnds[i];
                int width = outEnds[i + 1] - outStarts[i];
                if (gap < bestGap || (gap == bestGap && width < bestWidth)) {
                    bestGap = gap;
                    bestWidth = width;
                    bestIdx = i;
                }
            }
            outEnds[bestIdx] = outEnds[bestIdx + 1];
            for (int j = bestIdx + 1; j < outCount - 1; j++) {
                outStarts[j] = outStarts[j + 1];
                outEnds[j] = outEnds[j + 1];
            }
            outCount--;
        }

        int[] res = new int[outCount];
        for (int i = 0; i < outCount; i++) {
            res[i] = packSpan(outStarts[i], outEnds[i]);
        }
        Arrays.sort(res);
        return res;
    }

    private static int findBestTipValley(
        int[] rowMask,
        int r0, int r1,
        int qRow0, int qRow1,
        boolean topAnchored
    ) {
        int runMask = ((1 << (r1 - r0)) - 1) << r0;
        int runTop = GRID_SIZE;
        int runBot = -1;
        for (int r = qRow0; r < qRow1; r++) {
            if ((rowMask[r] & runMask) != 0) {
                if (r < runTop) runTop = r;
                runBot = r + 1;
            }
        }
        int spanH = runBot - runTop;
        if (spanH < 5) {
            return -1;
        }
        int freeH = Math.max(1, (spanH * 3) / 4);
        int freeR0 = topAnchored ? (runBot - freeH) : runTop;
        int freeR1 = topAnchored ? runBot : (runTop + freeH);

        int[] freeCol = new int[GRID_SIZE];
        for (int c = r0; c < r1; c++) {
            int bit = 1 << c;
            int cnt = 0;
            for (int r = freeR0; r < freeR1; r++) {
                if ((rowMask[r] & bit) != 0) cnt++;
            }
            freeCol[c] = cnt;
        }
        int[] freeSeam = new int[GRID_SIZE];
        for (int x = r0 + 1; x < r1; x++) {
            freeSeam[x] = seamCount(rowMask, freeR0, freeR1, x);
        }

        int bestX = -1;
        int bestFs = Integer.MAX_VALUE;
        int bestFull = Integer.MAX_VALUE;
        int bestDist2 = Integer.MAX_VALUE;
        int mid2 = r0 + r1;
        for (int x = r0 + 2; x <= r1 - 2; x++) {
            int fs = freeSeam[x];
            int minW = (fs == 0) ? 2 : 3;
            if (x - r0 < minW || r1 - x < minW) {
                continue;
            }
            if (fs > freeSeam[x - 1] || fs > freeSeam[x + 1]) {
                continue;
            }
            boolean strictlyLower = fs < freeSeam[x - 1] || fs < freeSeam[x + 1];
            if (!strictlyLower) {
                if (x - 2 > r0 && fs < freeSeam[x - 2]) strictlyLower = true;
                if (x + 2 < r1 && fs < freeSeam[x + 2]) strictlyLower = true;
            }
            if (!strictlyLower) {
                continue;
            }
            int leftPeak = 0;
            for (int c = Math.max(r0, x - 3); c < x; c++) {
                if (freeCol[c] > leftPeak) leftPeak = freeCol[c];
            }
            int rightPeak = 0;
            for (int c = x; c < Math.min(r1, x + 3); c++) {
                if (freeCol[c] > rightPeak) rightPeak = freeCol[c];
            }
            int minPeak = Math.min(leftPeak, rightPeak);
            boolean valid = (fs == 0 && minPeak >= 2) || (minPeak >= 4 && fs <= 3 && fs * 2 <= minPeak);
            if (!valid) {
                continue;
            }
            int full = seamCount(rowMask, qRow0, qRow1, x);
            int dist2 = Math.abs(x * 2 - mid2);
            if (fs < bestFs
                || (fs == bestFs && full < bestFull)
                || (fs == bestFs && full == bestFull && dist2 < bestDist2)) {
                bestFs = fs;
                bestFull = full;
                bestDist2 = dist2;
                bestX = x;
            }
        }
        return bestX;
    }

    private static int seamCount(int[] rowMask, int r0, int r1, int x) {
        int pair = 3 << (x - 1);
        int cnt = 0;
        for (int r = r0; r < r1; r++) {
            if ((rowMask[r] & pair) == pair) {
                cnt++;
            }
        }
        return cnt;
    }

    private static boolean hasOpaqueInRows(int[] rowMask, int r0, int r1, int colMask) {
        for (int r = r0; r < r1; r++) {
            if ((rowMask[r] & colMask) != 0) {
                return true;
            }
        }
        return false;
    }

    private static int packSpan(int uMin, int uMax) {
        return (uMin & 0xFF) | ((uMax & 0xFF) << 8);
    }

    private static boolean inUnitUv(float v) {
        return Float.isFinite(v) && v >= -UV_BOUNDS_TOL && v <= 1.0f + UV_BOUNDS_TOL;
    }

    private static float clamp01(float v) {
        if (v < 0.0f) return 0.0f;
        if (v > 1.0f) return 1.0f;
        return v;
    }

    private static float clampFloat(float v, float lo, float hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }

    private static int clamp(int v, int lo, int hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }
}