package com.marrow.mc264;

import com.marrow.hostcore.LodBridgeCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.object.banner.BannerFlagModel;
import net.minecraft.client.model.object.banner.BannerModel;
import net.minecraft.client.renderer.blockentity.state.BannerRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BannerBlock;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Client-only, per-frame placed banner cloth table and subdivided renderer backing
 * {@code Gpu.banner_cloth_set} on Minecraft {@code 26.4.1}.
 *
 * <p>When no mod shapes a banner this frame, {@link #selectFlagModel} performs a single volatile
 * {@code activeCount == 0} read and returns the untouched vanilla {@link BannerFlagModel}. Items,
 * shields, and worn/carried banners go through {@code BannerRenderer.submitSpecial} and are never
 * hooked.
 *
 * <p>Each of the at most {@value #MAX_BANNERS} slots owns its own lazily allocated
 * {@link ShapedClothCube} and standing/wall {@link ShapedBannerFlagModel} wrappers so deferred
 * {@code SubmitNodeCollector} flushing across multiple banners, pattern layers, and crumbling
 * overlays never overwrites another banner's geometry.
 */
public final class Mc264BannerCloth {

    /** Maximum distinct placed banners shaped in one frame. */
    public static final int MAX_BANNERS = LodBridgeCodec.BANNER_CLOTH_MAX_PER_FRAME;
    /** Number of vertical cloth rows (topmost row first). */
    public static final int ROWS = LodBridgeCodec.BANNER_CLOTH_ROWS;
    /** Number of horizontal cloth columns. */
    public static final int COLS = LodBridgeCodec.BANNER_CLOTH_COLS;
    /** Number of floats per row edge: {@code [right, up, out, twist, curl]}. */
    public static final int FLOATS_PER_ROW = LodBridgeCodec.BANNER_CLOTH_FLOATS_PER_ROW;
    /** Total floats per banner shape ({@code 8 * 5 = 40}). */
    public static final int ROW_FLOATS = LodBridgeCodec.BANNER_CLOTH_ROW_FLOATS;
    /** Maximum allowed absolute value for any element of {@code rows}. */
    public static final float MAX_ABS = LodBridgeCodec.BANNER_CLOTH_MAX_ABS;
    /** Total quads emitted per shaped banner ({@code 32 front + 32 back + 8 west + 8 east + 4 top + 4 bottom}). */
    public static final int QUADS_PER_BANNER = ROWS * COLS * 2 + ROWS * 2 + COLS * 2;

    // Vanilla BannerFlagModel.createFlagLayer constants (26.4.1):
    // addBox(-10, 0, -2, 20, 40, 1), texOffs(0, 0), texSize(64, 64).
    // BannerRenderer.MODEL_SCALE = (2/3, -2/3, -2/3), so 1 world block = 1.5 ModelPart units (24 px).
    private static final float STANDING_OFFSET_Y = -44.0f;
    private static final float STANDING_OFFSET_Z = 0.0f;
    private static final float WALL_OFFSET_Y = -20.5f;
    private static final float WALL_OFFSET_Z = 10.5f;
    private static final float INV_16 = 1.0f / 16.0f;
    private static final float INV_64 = 1.0f / 64.0f;
    private static final float BLOCKS_TO_MODEL = 1.5f;
    private static final float HALF_WIDTH = 10.0f * INV_16;
    private static final float ROW_HEIGHT = (40.0f / ROWS) * INV_16;
    private static final float Z_MID = -1.5f * INV_16;
    private static final float HALF_THICKNESS = 0.5f * INV_16;
    private static final float NORMAL_EPS_SQ = 1.0e-12f;

    private static final int GRID_ROWS = ROWS + 1; // 9
    private static final int GRID_COLS = COLS + 1; // 5
    private static final int GRID_VERTS = GRID_ROWS * GRID_COLS; // 45

    private static final int HASH_CAP = 512; // power of two, load factor <= 0.5
    private static final int HASH_MASK = HASH_CAP - 1;

    private static volatile int activeCount;
    private static volatile boolean hasCullEntries;
    private static long nextGen;

    // Active frame table (open addressing; hashSlots[i] == -1 means empty, so (0, 0, 0) is valid).
    private static int[] hashSlots;
    private static int[] slotHashIdx;
    private static int[] slotX;
    private static int[] slotY;
    private static int[] slotZ;
    private static float[] slotRows;
    private static float[] slotCullPad;
    private static long[] slotGen;

    // Previous-frame cull bounds table. In 26.4.1, Minecraft.runTick executes
    // GameRenderer.extract (including EntityCullBridge.extractVisibleBlockEntities) BEFORE
    // GameRenderer.render (where onFrameBegin runs). Retaining only the previous frame's
    // (x, y, z) -> cullPad for one frame prevents wind-blown banners from popping at screen edges
    // while keeping activeCount == 0 for rendering as soon as clearFrame() runs.
    private static int prevCullCount;
    private static int[] prevHashSlots;
    private static int[] prevSlotHashIdx;
    private static int[] prevSlotX;
    private static int[] prevSlotY;
    private static int[] prevSlotZ;
    private static float[] prevSlotPad;

    // Lazily pooled per-slot geometry and model wrappers (reused across frames, zero GC).
    private static ShapedClothCube[] slotCubes;
    private static ShapedBannerFlagModel[] standingModels;
    private static ShapedBannerFlagModel[] wallModels;

    // Reusable scratch buffer for applyResourcePacket (render thread only).
    private static float[] decodeScratch;

    private Mc264BannerCloth() {}

    /** Installs the immediate {@link RenderpearlWorldBridge#RES_BANNER_CLOTH} packet sink. */
    public static void installSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setBannerClothSink(Mc264BannerCloth::applyResourcePacket);
        }
    }

    /** Detaches the {@link RenderpearlWorldBridge#RES_BANNER_CLOTH} packet sink. */
    public static void detachSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setBannerClothSink(null);
        }
    }

    /** Returns the number of distinct placed banners actively shaped in the current frame. */
    public static int activeCount() {
        return activeCount;
    }

    /** Fast single-volatile check for {@link EntityCullBridge#extractVisibleBlockEntities}. */
    public static boolean hasCullEntries() {
        return hasCullEntries;
    }

    /**
     * Returns the extra conservative frustum-cull margin in blocks for a banner at {@code (x, y, z)},
     * or {@code 0.0} when unshaped. Checks the current frame's active table first, then the
     * immediately preceding frame's table to bridge {@code GameRenderer.extract} running before
     * {@code GameRenderer.render} ({@code on_frame_begin}).
     */
    public static double cullMargin(int x, int y, int z) {
        if (!hasCullEntries) {
            return 0.0;
        }
        if (activeCount > 0) {
            int slot = findSlot(hashSlots, slotX, slotY, slotZ, x, y, z);
            if (slot >= 0) {
                return slotCullPad[slot];
            }
        }
        if (prevCullCount > 0) {
            int prev = findSlot(prevHashSlots, prevSlotX, prevSlotY, prevSlotZ, x, y, z);
            if (prev >= 0) {
                return prevSlotPad[prev];
            }
        }
        return 0.0;
    }

    /**
     * Hook invoked immediately after {@code BannerRenderer.flagModel(AttachmentType)} inside
     * {@code BannerRenderer.submit}. Returns {@code vanilla} untouched when no shape is active for
     * {@code state.blockPos}; otherwise returns a pooled per-slot {@link BannerFlagModel} subclass
     * used for the base cloth, every pattern layer, and the crumbling overlay.
     */
    public static BannerFlagModel selectFlagModel(BannerFlagModel vanilla, BannerRenderState state) {
        if (activeCount == 0 || state == null) {
            return vanilla;
        }
        BlockPos pos = state.blockPos;
        if (pos == null) {
            return vanilla;
        }
        int slot = findSlot(hashSlots, slotX, slotY, slotZ, pos.getX(), pos.getY(), pos.getZ());
        if (slot < 0) {
            return vanilla;
        }
        boolean standing = state.attachmentType == BannerBlock.AttachmentType.GROUND;
        return modelForSlot(slot, standing);
    }

    /**
     * Validates and applies one {@link LodBridgeCodec#MRHI_RES_BANNER_CLOTH} packet on the render
     * thread with zero heap allocation once initialized. Malformed packets (including any
     * non-finite or {@code > +-4.0} float) fail closed without mutating the table.
     */
    public static boolean applyResourcePacket(ByteBuffer bb) {
        if (bb == null) {
            return false;
        }
        int base = bb.position();
        int rem = bb.remaining();
        if (rem < LodBridgeCodec.MRHI_RES_BANNER_CLOTH_HDR_BYTES) {
            return false;
        }
        ByteOrder prevOrder = bb.order();
        boolean restoreOrder = prevOrder != ByteOrder.LITTLE_ENDIAN;
        if (restoreOrder) {
            bb.order(ByteOrder.LITTLE_ENDIAN);
        }
        try {
            int subop = bb.getInt(base);
            int flags = bb.getInt(base + 4);
            int count = bb.getInt(base + 8);
            int reserved = bb.getInt(base + 12);
            if (!LodBridgeCodec.isValidBannerClothHeader(subop, flags, count, reserved, rem)) {
                return false;
            }
            // Validate every entry before mutating state (including FLAG_CLEAR).
            for (int i = 0; i < count; i++) {
                int p = base + LodBridgeCodec.MRHI_RES_BANNER_CLOTH_HDR_BYTES
                    + i * LodBridgeCodec.MRHI_RES_BANNER_CLOTH_ENTRY_BYTES;
                for (int f = 0; f < ROW_FLOATS; f++) {
                    float v = Float.intBitsToFloat(bb.getInt(p + 12 + f * 4));
                    if (!LodBridgeCodec.isValidBannerClothValue(v)) {
                        return false;
                    }
                }
            }
            if ((flags & LodBridgeCodec.BANNER_CLOTH_FLAG_CLEAR) != 0) {
                clearAll();
            }
            if (count > 0) {
                ensureAllocated();
                float[] scratch = decodeScratch;
                for (int i = 0; i < count; i++) {
                    int p = base + LodBridgeCodec.MRHI_RES_BANNER_CLOTH_HDR_BYTES
                        + i * LodBridgeCodec.MRHI_RES_BANNER_CLOTH_ENTRY_BYTES;
                    int x = bb.getInt(p);
                    int y = bb.getInt(p + 4);
                    int z = bb.getInt(p + 8);
                    for (int f = 0; f < ROW_FLOATS; f++) {
                        scratch[f] = Float.intBitsToFloat(bb.getInt(p + 12 + f * 4));
                    }
                    setClothValidated(x, y, z, scratch, 0);
                }
            }
            return true;
        } finally {
            if (restoreOrder) {
                bb.order(prevOrder);
            }
        }
    }

    /**
     * Inserts or overwrites the cloth shape for {@code (x, y, z)} in the current frame.
     * Rejects null/short arrays, non-finite values, values beyond {@code +-4.0}, and new distinct
     * positions past {@link #MAX_BANNERS}. Later writes win on the same {@code (x, y, z)}.
     */
    public static boolean setCloth(int x, int y, int z, float[] rows) {
        if (rows == null || rows.length < ROW_FLOATS) {
            return false;
        }
        for (int i = 0; i < ROW_FLOATS; i++) {
            if (!LodBridgeCodec.isValidBannerClothValue(rows[i])) {
                return false;
            }
        }
        ensureAllocated();
        return setClothValidated(x, y, z, rows, 0);
    }

    /** Copies the active 40-float shape for {@code (x, y, z)} into {@code out40}, or returns {@code false}. */
    public static boolean readCloth(int x, int y, int z, float[] out40) {
        if (activeCount == 0 || out40 == null || out40.length < ROW_FLOATS) {
            return false;
        }
        int slot = findSlot(hashSlots, slotX, slotY, slotZ, x, y, z);
        if (slot < 0) {
            return false;
        }
        System.arraycopy(slotRows, slot * ROW_FLOATS, out40, 0, ROW_FLOATS);
        return true;
    }

    /**
     * Clears the active render table at the end of a frame while rotating active positions and
     * cull margins into the 1-frame {@code prevCull} window for the next frame's
     * {@code GameRenderer.extract}. Zero allocation once initialized.
     */
    public static void clearFrame() {
        int n = activeCount;
        int pn = prevCullCount;
        if (n == 0 && pn == 0) {
            return;
        }
        clearPrevCull();
        if (n > 0) {
            for (int i = 0; i < n; i++) {
                int x = slotX[i];
                int y = slotY[i];
                int z = slotZ[i];
                int h = findEmptyBucket(prevHashSlots, x, y, z);
                prevHashSlots[h] = i;
                prevSlotHashIdx[i] = h;
                prevSlotX[i] = x;
                prevSlotY[i] = y;
                prevSlotZ[i] = z;
                prevSlotPad[i] = slotCullPad[i];
                hashSlots[slotHashIdx[i]] = -1;
            }
            prevCullCount = n;
            activeCount = 0;
            hasCullEntries = true;
        } else {
            hasCullEntries = false;
        }
    }

    /** Clears both the active render table and the 1-frame cull window, keeping pooled arrays. */
    public static void clearAll() {
        int n = activeCount;
        if (n > 0 && hashSlots != null) {
            for (int i = 0; i < n; i++) {
                hashSlots[slotHashIdx[i]] = -1;
            }
            activeCount = 0;
        }
        clearPrevCull();
        hasCullEntries = false;
    }

    /** Clears all active and previous-frame banner cloth state on disconnect, world change, or shutdown. */
    public static void reset() {
        clearAll();
    }

    /** Package-private test hook returning the pooled {@link ShapedClothCube} for an active position. */
    static ShapedClothCube cubeForPos(int x, int y, int z) {
        if (activeCount == 0) {
            return null;
        }
        int slot = findSlot(hashSlots, slotX, slotY, slotZ, x, y, z);
        return slot >= 0 ? ensureCube(slot) : null;
    }

    private static void clearPrevCull() {
        int pn = prevCullCount;
        if (pn > 0 && prevHashSlots != null) {
            for (int i = 0; i < pn; i++) {
                prevHashSlots[prevSlotHashIdx[i]] = -1;
            }
            prevCullCount = 0;
        }
    }

    private static boolean setClothValidated(int x, int y, int z, float[] src, int srcOff) {
        int slot = findOrInsertSlot(x, y, z);
        if (slot < 0) {
            return false;
        }
        int dstOff = slot * ROW_FLOATS;
        System.arraycopy(src, srcOff, slotRows, dstOff, ROW_FLOATS);
        slotCullPad[slot] = computeCullPad(slotRows, dstOff);
        long g = ++nextGen;
        if (g == 0L) {
            g = ++nextGen;
        }
        slotGen[slot] = g;
        hasCullEntries = true;
        return true;
    }

    private static float computeCullPad(float[] rows, int base) {
        float maxPad = 0.0f;
        for (int r = 0; r < ROWS; r++) {
            int o = base + r * FLOATS_PER_ROW;
            float right = rows[o];
            float up = Math.abs(rows[o + 1]);
            float out = rows[o + 2];
            float curl = Math.abs(rows[o + 4]);
            float horiz = (float) Math.sqrt(right * right + out * out) + curl;
            if (horiz > maxPad) {
                maxPad = horiz;
            }
            if (up > maxPad) {
                maxPad = up;
            }
        }
        return maxPad;
    }

    private static void ensureAllocated() {
        if (hashSlots != null) {
            return;
        }
        int[] hs = new int[HASH_CAP];
        Arrays.fill(hs, -1);
        int[] phs = new int[HASH_CAP];
        Arrays.fill(phs, -1);
        hashSlots = hs;
        slotHashIdx = new int[MAX_BANNERS];
        slotX = new int[MAX_BANNERS];
        slotY = new int[MAX_BANNERS];
        slotZ = new int[MAX_BANNERS];
        slotRows = new float[MAX_BANNERS * ROW_FLOATS];
        slotCullPad = new float[MAX_BANNERS];
        slotGen = new long[MAX_BANNERS];
        prevHashSlots = phs;
        prevSlotHashIdx = new int[MAX_BANNERS];
        prevSlotX = new int[MAX_BANNERS];
        prevSlotY = new int[MAX_BANNERS];
        prevSlotZ = new int[MAX_BANNERS];
        prevSlotPad = new float[MAX_BANNERS];
        slotCubes = new ShapedClothCube[MAX_BANNERS];
        standingModels = new ShapedBannerFlagModel[MAX_BANNERS];
        wallModels = new ShapedBannerFlagModel[MAX_BANNERS];
        decodeScratch = new float[ROW_FLOATS];
    }

    private static int mixHash(int x, int y, int z) {
        int h = x * 0x9E3779B1 ^ y * 0x85EBCA77 ^ z * 0xC2B2AE3D;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        return h & HASH_MASK;
    }

    private static int findSlot(int[] table, int[] xs, int[] ys, int[] zs, int x, int y, int z) {
        if (table == null) {
            return -1;
        }
        int idx = mixHash(x, y, z);
        while (true) {
            int s = table[idx];
            if (s < 0) {
                return -1;
            }
            if (xs[s] == x && ys[s] == y && zs[s] == z) {
                return s;
            }
            idx = (idx + 1) & HASH_MASK;
        }
    }

    private static int findEmptyBucket(int[] table, int x, int y, int z) {
        int idx = mixHash(x, y, z);
        while (table[idx] >= 0) {
            idx = (idx + 1) & HASH_MASK;
        }
        return idx;
    }

    private static int findOrInsertSlot(int x, int y, int z) {
        int[] table = hashSlots;
        int idx = mixHash(x, y, z);
        while (true) {
            int s = table[idx];
            if (s < 0) {
                int n = activeCount;
                if (n >= MAX_BANNERS) {
                    return -1;
                }
                table[idx] = n;
                slotHashIdx[n] = idx;
                slotX[n] = x;
                slotY[n] = y;
                slotZ[n] = z;
                activeCount = n + 1;
                return n;
            }
            if (slotX[s] == x && slotY[s] == y && slotZ[s] == z) {
                return s;
            }
            idx = (idx + 1) & HASH_MASK;
        }
    }

    private static ShapedClothCube ensureCube(int slot) {
        ShapedClothCube cube = slotCubes[slot];
        if (cube == null) {
            cube = new ShapedClothCube(slot);
            slotCubes[slot] = cube;
        }
        return cube;
    }

    private static ShapedBannerFlagModel modelForSlot(int slot, boolean standing) {
        ShapedBannerFlagModel[] pool = standing ? standingModels : wallModels;
        ShapedBannerFlagModel model = pool[slot];
        if (model == null) {
            ShapedClothCube cube = ensureCube(slot);
            ModelPart flag = new ModelPart(List.of(cube), Map.of());
            flag.setInitialPose(PartPose.offset(
                0.0f,
                standing ? STANDING_OFFSET_Y : WALL_OFFSET_Y,
                standing ? STANDING_OFFSET_Z : WALL_OFFSET_Z));
            flag.resetPose();
            ModelPart root = new ModelPart(List.of(), Map.of(BannerModel.FLAG, flag));
            model = new ShapedBannerFlagModel(root);
            pool[slot] = model;
        }
        return model;
    }

    /** {@link BannerFlagModel} subclass that suppresses vanilla's stiff {@code xRot} sway. */
    static final class ShapedBannerFlagModel extends BannerFlagModel {
        ShapedBannerFlagModel(ModelPart root) {
            super(root);
        }

        @Override
        public void setupAnim(Float phase) {
            // Keep the flag part at its exact attachment offset with xRot = 0; the mod owns motion.
            resetPose();
        }
    }

    /**
     * {@link ModelPart.Cube} subclass emitting an 8x4-subdivided {@code 20 x 40 x 1} banner cloth
     * with exact vanilla UVs, winding, and per-quad outward normals. Caches its deformed {@code 9x5}
     * front/back grids by slot generation so base cloth, pattern layers, and crumbling overlays
     * share one rebuild per frame with zero heap allocation.
     */
    static final class ShapedClothCube extends ModelPart.Cube {
        private final int slot;
        private long builtGen;
        private final float[] midX = new float[GRID_VERTS];
        private final float[] midY = new float[GRID_VERTS];
        private final float[] midZ = new float[GRID_VERTS];
        private final float[] rowSin = new float[GRID_ROWS];
        private final float[] rowCos = new float[GRID_ROWS];
        private final float[] frontX = new float[GRID_VERTS];
        private final float[] frontY = new float[GRID_VERTS];
        private final float[] frontZ = new float[GRID_VERTS];
        private final float[] backX = new float[GRID_VERTS];
        private final float[] backY = new float[GRID_VERTS];
        private final float[] backZ = new float[GRID_VERTS];

        ShapedClothCube(int slot) {
            super(0, 0, -10.0f, 0.0f, -2.0f, 20.0f, 40.0f, 1.0f,
                0.0f, 0.0f, 0.0f, false, 64.0f, 64.0f, Set.of());
            this.slot = slot;
        }

        private void ensureBuilt() {
            long gen = slotGen[slot];
            if (gen == builtGen && gen != 0L) {
                return;
            }
            builtGen = gen;
            int base = slot * ROW_FLOATS;
            float[] rows = slotRows;

            // Row edge 0 is pinned to the wooden crossbar; edges 1..8 are the lower edges of rows 0..7.
            for (int r = 0; r < GRID_ROWS; r++) {
                float rightM = 0.0f;
                float upM = 0.0f;
                float outM = 0.0f;
                float twist = 0.0f;
                float curlM = 0.0f;
                if (r > 0) {
                    int o = base + (r - 1) * FLOATS_PER_ROW;
                    rightM = rows[o] * BLOCKS_TO_MODEL;
                    upM = rows[o + 1] * BLOCKS_TO_MODEL;
                    outM = rows[o + 2] * BLOCKS_TO_MODEL;
                    twist = rows[o + 3];
                    curlM = rows[o + 4] * BLOCKS_TO_MODEL;
                }
                float sinT = twist == 0.0f ? 0.0f : (float) Math.sin(twist);
                float cosT = twist == 0.0f ? 1.0f : (float) Math.cos(twist);
                rowSin[r] = sinT;
                rowCos[r] = cosT;
                float yRest = r * ROW_HEIGHT;
                int rowOff = r * GRID_COLS;
                for (int c = 0; c < GRID_COLS; c++) {
                    float s = c * 0.5f - 1.0f; // [-1, -0.5, 0, +0.5, +1]
                    float localR = s * HALF_WIDTH;
                    float localO = curlM * s * s;
                    // Right-handed rotation around +Y (up) in the banner-front (R, U, O) frame.
                    float rotR = localR * cosT + localO * sinT;
                    float rotO = -localR * sinT + localO * cosT;
                    // BannerRenderer.MODEL_SCALE = (+2/3, -2/3, -2/3): +R -> +x, +U -> -y, +O -> -z.
                    int idx = rowOff + c;
                    midX[idx] = rightM + rotR;
                    midY[idx] = yRest - upM;
                    midZ[idx] = Z_MID - (outM + rotO);
                }
            }

            // Offset front/back surfaces by +-0.5 px along the local front-facing surface normal
            // so a cloth blown horizontal keeps its full 1-pixel thickness.
            for (int r = 0; r < GRID_ROWS; r++) {
                int r0 = r > 0 ? r - 1 : 0;
                int r1 = r < ROWS ? r + 1 : ROWS;
                int rowOff = r * GRID_COLS;
                for (int c = 0; c < GRID_COLS; c++) {
                    int c0 = c > 0 ? c - 1 : 0;
                    int c1 = c < COLS ? c + 1 : COLS;
                    int iL = rowOff + c0;
                    int iR = rowOff + c1;
                    int iU = r0 * GRID_COLS + c;
                    int iD = r1 * GRID_COLS + c;
                    float tRx = midX[iR] - midX[iL];
                    float tRy = midY[iR] - midY[iL];
                    float tRz = midZ[iR] - midZ[iL];
                    float tDx = midX[iD] - midX[iU];
                    float tDy = midY[iD] - midY[iU];
                    float tDz = midZ[iD] - midZ[iU];
                    // tD x tR points toward -Z (front / Direction.NORTH) when hanging straight down.
                    float nx = tDy * tRz - tDz * tRy;
                    float ny = tDz * tRx - tDx * tRz;
                    float nz = tDx * tRy - tDy * tRx;
                    float lenSq = nx * nx + ny * ny + nz * nz;
                    if (lenSq > NORMAL_EPS_SQ) {
                        float invLen = 1.0f / (float) Math.sqrt(lenSq);
                        nx *= invLen;
                        ny *= invLen;
                        nz *= invLen;
                    } else {
                        nx = rowSin[r];
                        ny = 0.0f;
                        nz = -rowCos[r];
                    }
                    int idx = rowOff + c;
                    float ox = nx * HALF_THICKNESS;
                    float oy = ny * HALF_THICKNESS;
                    float oz = nz * HALF_THICKNESS;
                    frontX[idx] = midX[idx] + ox;
                    frontY[idx] = midY[idx] + oy;
                    frontZ[idx] = midZ[idx] + oz;
                    backX[idx] = midX[idx] - ox;
                    backY[idx] = midY[idx] - oy;
                    backZ[idx] = midZ[idx] - oz;
                }
            }
        }

        @Override
        public void compile(
            PoseStack.Pose pose,
            VertexConsumer consumer,
            int lightCoords,
            int overlayCoords,
            int color
        ) {
            ensureBuilt();
            Matrix4f pm = pose.pose();
            Matrix3f nm = pose.normal();

            // Front (Direction.NORTH, z = -2): u in [1, 21], v in [1, 41].
            // Back (Direction.SOUTH, z = -1): u in [22, 42] (c=0 -> 42, c=4 -> 22), v in [1, 41].
            for (int r = 0; r < ROWS; r++) {
                float v0 = (1 + r * 5) * INV_64;
                float v1 = (1 + (r + 1) * 5) * INV_64;
                int r0 = r * GRID_COLS;
                int r1 = (r + 1) * GRID_COLS;
                for (int c = 0; c < COLS; c++) {
                    int i00 = r0 + c;
                    int i01 = r0 + c + 1;
                    int i10 = r1 + c;
                    int i11 = r1 + c + 1;
                    float fu0 = (1 + c * 5) * INV_64;
                    float fu1 = (1 + (c + 1) * 5) * INV_64;
                    emitQuad(pm, nm, consumer, lightCoords, overlayCoords, color,
                        frontX[i01], frontY[i01], frontZ[i01],
                        frontX[i00], frontY[i00], frontZ[i00],
                        frontX[i10], frontY[i10], frontZ[i10],
                        frontX[i11], frontY[i11], frontZ[i11],
                        fu0, v0, fu1, v1, 0.0f, 0.0f, -1.0f);

                    float bu0 = (42 - (c + 1) * 5) * INV_64;
                    float bu1 = (42 - c * 5) * INV_64;
                    emitQuad(pm, nm, consumer, lightCoords, overlayCoords, color,
                        backX[i00], backY[i00], backZ[i00],
                        backX[i01], backY[i01], backZ[i01],
                        backX[i11], backY[i11], backZ[i11],
                        backX[i10], backY[i10], backZ[i10],
                        bu0, v0, bu1, v1, 0.0f, 0.0f, 1.0f);
                }

                // West edge (c = 0, x = -10): u in [0, 1], v in [1, 41].
                int w0 = r0;
                int w1 = r1;
                emitQuad(pm, nm, consumer, lightCoords, overlayCoords, color,
                    frontX[w0], frontY[w0], frontZ[w0],
                    backX[w0], backY[w0], backZ[w0],
                    backX[w1], backY[w1], backZ[w1],
                    frontX[w1], frontY[w1], frontZ[w1],
                    0.0f, v0, INV_64, v1, -1.0f, 0.0f, 0.0f);

                // East edge (c = 4, x = +10): u in [21, 22], v in [1, 41].
                int e0 = r0 + COLS;
                int e1 = r1 + COLS;
                emitQuad(pm, nm, consumer, lightCoords, overlayCoords, color,
                    backX[e0], backY[e0], backZ[e0],
                    frontX[e0], frontY[e0], frontZ[e0],
                    frontX[e1], frontY[e1], frontZ[e1],
                    backX[e1], backY[e1], backZ[e1],
                    21.0f * INV_64, v0, 22.0f * INV_64, v1, 1.0f, 0.0f, 0.0f);
            }

            // Top edge (model Direction.DOWN, r = 0, y = 0): u in [1, 21], v in [0, 1].
            // Bottom edge (model Direction.UP, r = 8, y = 40): u in [21, 41], v0 = 1, v1 = 0.
            int botRow = ROWS * GRID_COLS;
            for (int c = 0; c < COLS; c++) {
                int t0 = c;
                int t1 = c + 1;
                float tu0 = (1 + c * 5) * INV_64;
                float tu1 = (1 + (c + 1) * 5) * INV_64;
                emitQuad(pm, nm, consumer, lightCoords, overlayCoords, color,
                    backX[t1], backY[t1], backZ[t1],
                    backX[t0], backY[t0], backZ[t0],
                    frontX[t0], frontY[t0], frontZ[t0],
                    frontX[t1], frontY[t1], frontZ[t1],
                    tu0, 0.0f, tu1, INV_64, 0.0f, -1.0f, 0.0f);

                int b0 = botRow + c;
                int b1 = botRow + c + 1;
                float bu0 = (21 + c * 5) * INV_64;
                float bu1 = (21 + (c + 1) * 5) * INV_64;
                emitQuad(pm, nm, consumer, lightCoords, overlayCoords, color,
                    frontX[b1], frontY[b1], frontZ[b1],
                    frontX[b0], frontY[b0], frontZ[b0],
                    backX[b0], backY[b0], backZ[b0],
                    backX[b1], backY[b1], backZ[b1],
                    bu0, INV_64, bu1, 0.0f, 0.0f, 1.0f, 0.0f);
            }
        }

        /**
         * Emits one quad using vanilla {@code ModelPart.Polygon} UV assignment:
         * {@code p0 -> (u1, v0), p1 -> (u0, v0), p2 -> (u0, v1), p3 -> (u1, v1)},
         * and outward normal {@code normalize((p2 - p0) x (p3 - p1))}.
         */
        private static void emitQuad(
            Matrix4f pm, Matrix3f nm, VertexConsumer consumer,
            int lightCoords, int overlayCoords, int color,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float u0, float v0, float u1, float v1,
            float fbNx, float fbNy, float fbNz
        ) {
            float d0x = x2 - x0;
            float d0y = y2 - y0;
            float d0z = z2 - z0;
            float d1x = x3 - x1;
            float d1y = y3 - y1;
            float d1z = z3 - z1;
            float lnx = d0y * d1z - d0z * d1y;
            float lny = d0z * d1x - d0x * d1z;
            float lnz = d0x * d1y - d0y * d1x;
            float lSq = lnx * lnx + lny * lny + lnz * lnz;
            if (lSq <= NORMAL_EPS_SQ) {
                lnx = fbNx;
                lny = fbNy;
                lnz = fbNz;
            }
            float nx = nm.m00() * lnx + nm.m10() * lny + nm.m20() * lnz;
            float ny = nm.m01() * lnx + nm.m11() * lny + nm.m21() * lnz;
            float nz = nm.m02() * lnx + nm.m12() * lny + nm.m22() * lnz;
            float nSq = nx * nx + ny * ny + nz * nz;
            if (nSq > NORMAL_EPS_SQ) {
                float inv = 1.0f / (float) Math.sqrt(nSq);
                nx *= inv;
                ny *= inv;
                nz *= inv;
            } else {
                nx = 0.0f;
                ny = 1.0f;
                nz = 0.0f;
            }
            emitVertex(pm, consumer, x0, y0, z0, color, u1, v0, overlayCoords, lightCoords, nx, ny, nz);
            emitVertex(pm, consumer, x1, y1, z1, color, u0, v0, overlayCoords, lightCoords, nx, ny, nz);
            emitVertex(pm, consumer, x2, y2, z2, color, u0, v1, overlayCoords, lightCoords, nx, ny, nz);
            emitVertex(pm, consumer, x3, y3, z3, color, u1, v1, overlayCoords, lightCoords, nx, ny, nz);
        }

        private static void emitVertex(
            Matrix4f pm, VertexConsumer consumer,
            float x, float y, float z,
            int color, float u, float v,
            int overlayCoords, int lightCoords,
            float nx, float ny, float nz
        ) {
            float tx = pm.m00() * x + pm.m10() * y + pm.m20() * z + pm.m30();
            float ty = pm.m01() * x + pm.m11() * y + pm.m21() * z + pm.m31();
            float tz = pm.m02() * x + pm.m12() * y + pm.m22() * z + pm.m32();
            consumer.addVertex(tx, ty, tz, color, u, v, overlayCoords, lightCoords, nx, ny, nz);
        }
    }
}
