package com.marrow.mc264;

import com.marrow.hostcore.LodBridgeCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.joml.Quaternionf;

/**
 * Client-only, per-frame block entity pose offset table backing
 * {@code Gpu.block_entity_pose_offset} on Minecraft {@code 26.4.1}.
 *
 * <p>When no mod poses a block entity this frame, {@link #submitWithPose} performs a single
 * volatile {@code activeCount == 0} read and calls {@link BlockEntityRenderer#submit} directly.
 * When a matching {@code (dim, x, y, z)} entry is present, it wraps {@code renderer.submit} in
 * {@code pushPose()} / {@code try { translate(pos_off + pivot); rotate(rot); translate(-pivot);
 * ... } finally { popPose(); }} so an exception can never leave {@link PoseStack} unbalanced.
 */
public final class Mc264BlockEntityPose {

    /** Maximum distinct {@code (dim, x, y, z)} block entities posed in one frame. */
    public static final int MAX_POSES = LodBridgeCodec.BE_POSE_MAX;
    /** Maximum absolute {@code pivot} component per axis in blocks. */
    public static final float PIVOT_MAX_BLOCKS = LodBridgeCodec.BE_POSE_PIVOT_MAX_BLOCKS;
    /** Maximum absolute {@code pos_off} component per axis in blocks. */
    public static final float POS_MAX_BLOCKS = LodBridgeCodec.BE_POSE_POS_MAX_BLOCKS;
    /** Maximum allowed {@code |len^2 - 1.0|} tolerance for the input rotation quaternion. */
    public static final float QUAT_LEN_SQ_TOL = LodBridgeCodec.BE_POSE_QUAT_LEN_SQ_TOL;
    /** Number of floats stored per slot: {@code [px, py, pz, qx, qy, qz, qw, ox, oy, oz]}. */
    public static final int FLOATS_PER_SLOT = 10;

    // Matches EntityCullBridge's base per-block-entity local frustum box [-1, 2] x [-1, 2.5] x [-1, 2].
    private static final double CULL_MIN_X = -1.0;
    private static final double CULL_MAX_X = 2.0;
    private static final double CULL_MIN_Y = -1.0;
    private static final double CULL_MAX_Y = 2.5;
    private static final double CULL_MIN_Z = -1.0;
    private static final double CULL_MAX_Z = 2.0;

    private static final int HASH_CAP = 512; // power of two, load factor <= 0.5
    private static final int HASH_MASK = HASH_CAP - 1;

    private static volatile int activeCount;
    private static volatile boolean hasCullEntries;
    private static volatile int activeDim;

    // Active frame table (open addressing; hashSlots[i] == -1 means empty, so (0, 0, 0, 0) is valid).
    private static int[] hashSlots;
    private static int[] slotHashIdx;
    private static int[] slotDim;
    private static int[] slotX;
    private static int[] slotY;
    private static int[] slotZ;
    private static float[] slotVals;
    private static float[] slotCullPad;

    // Previous-frame cull bounds table. In 26.4.1, Minecraft.runTick executes
    // GameRenderer.extract (including EntityCullBridge.extractVisibleBlockEntities) BEFORE
    // GameRenderer.render (where onFrameBegin runs). Retaining only the previous frame's
    // (dim, x, y, z) -> cullPad for one frame prevents shifted/rotated block entities from
    // popping at screen edges while keeping activeCount == 0 for rendering after clearFrame().
    private static int prevCullCount;
    private static int[] prevHashSlots;
    private static int[] prevSlotHashIdx;
    private static int[] prevSlotDim;
    private static int[] prevSlotX;
    private static int[] prevSlotY;
    private static int[] prevSlotZ;
    private static float[] prevSlotPad;

    // Reusable render-thread scratch quaternion; consumed synchronously by PoseStack.rotate before
    // invoking renderer.submit so re-entrant submissions cannot clobber an in-flight value.
    private static final Quaternionf SCRATCH_QUAT = new Quaternionf();

    private Mc264BlockEntityPose() {}

    /** Installs the immediate {@link RenderpearlWorldBridge#RES_BLOCK_ENTITY_POSE} packet sink without a live client. */
    public static void installSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setBlockEntityPoseSink(Mc264BlockEntityPose::applyResourcePacket);
        }
    }

    /**
     * Installs the immediate {@link RenderpearlWorldBridge#RES_BLOCK_ENTITY_POSE} packet sink,
     * checking each entry against the live client level's active dimension and loaded chunks.
     */
    public static void installSink(RenderpearlWorldBridge bridge, Supplier<Minecraft> clientSupplier) {
        if (bridge != null) {
            if (clientSupplier == null) {
                bridge.setBlockEntityPoseSink(Mc264BlockEntityPose::applyResourcePacket);
            } else {
                bridge.setBlockEntityPoseSink(bb -> applyResourcePacket(bb, clientSupplier.get(), true));
            }
        }
    }

    /** Detaches the {@link RenderpearlWorldBridge#RES_BLOCK_ENTITY_POSE} packet sink. */
    public static void detachSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setBlockEntityPoseSink(null);
        }
    }

    /** Sets the active client dimension ID used when matching {@code BlockEntityRenderState.blockPos}. */
    public static void setActiveDim(int dim) {
        activeDim = dim;
    }

    /** Returns the active client dimension ID. */
    public static int activeDim() {
        return activeDim;
    }

    /** Returns the number of distinct block entities actively posed in the current frame. */
    public static int activeCount() {
        return activeCount;
    }

    /** Fast single-volatile check for {@link EntityCullBridge#extractVisibleBlockEntities}. */
    public static boolean hasCullEntries() {
        return hasCullEntries;
    }

    /**
     * Returns the extra conservative frustum-cull margin in blocks for a block entity at
     * {@code (dim, x, y, z)}, or {@code 0.0} when unposed. Checks the current frame's active table
     * first, then the immediately preceding frame's table to bridge {@code GameRenderer.extract}
     * running before {@code GameRenderer.render} ({@code on_frame_begin}).
     */
    public static double cullMargin(int dim, int x, int y, int z) {
        if (!hasCullEntries) {
            return 0.0;
        }
        if (activeCount > 0) {
            int slot = findSlot(hashSlots, slotDim, slotX, slotY, slotZ, dim, x, y, z);
            if (slot >= 0) {
                return slotCullPad[slot];
            }
        }
        if (prevCullCount > 0) {
            int prev = findSlot(prevHashSlots, prevSlotDim, prevSlotX, prevSlotY, prevSlotZ, dim, x, y, z);
            if (prev >= 0) {
                return prevSlotPad[prev];
            }
        }
        return 0.0;
    }

    /**
     * Redirect target for {@code BlockEntityRenderer.submit} inside
     * {@code BlockEntityRenderDispatcher.submit}. Runs inside vanilla's existing
     * {@code try/catch (Throwable)} crash-report block and guarantees {@link PoseStack#popPose()}
     * in {@code finally} whenever a pose is pushed.
     */
    public static <S extends BlockEntityRenderState> void submitWithPose(
        BlockEntityRenderer<?, S> renderer,
        S state,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        CameraRenderState camera
    ) {
        if (activeCount == 0 || state == null || poseStack == null) {
            renderer.submit(state, poseStack, collector, camera);
            return;
        }
        BlockPos pos = state.blockPos;
        if (pos == null) {
            renderer.submit(state, poseStack, collector, camera);
            return;
        }
        int slot = findSlot(hashSlots, slotDim, slotX, slotY, slotZ,
            activeDim, pos.getX(), pos.getY(), pos.getZ());
        if (slot < 0) {
            renderer.submit(state, poseStack, collector, camera);
            return;
        }
        int base = slot * FLOATS_PER_SLOT;
        float px = slotVals[base];
        float py = slotVals[base + 1];
        float pz = slotVals[base + 2];
        float qx = slotVals[base + 3];
        float qy = slotVals[base + 4];
        float qz = slotVals[base + 5];
        float qw = slotVals[base + 6];
        float ox = slotVals[base + 7];
        float oy = slotVals[base + 8];
        float oz = slotVals[base + 9];
        poseStack.pushPose();
        try {
            poseStack.translate(ox + px, oy + py, oz + pz);
            SCRATCH_QUAT.set(qx, qy, qz, qw);
            poseStack.rotate(SCRATCH_QUAT);
            poseStack.translate(-px, -py, -pz);
            renderer.submit(state, poseStack, collector, camera);
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * Validates and applies one {@link LodBridgeCodec#MRHI_RES_BLOCK_ENTITY_POSE} packet on the
     * render thread without a live {@link Minecraft} level filter.
     */
    public static boolean applyResourcePacket(ByteBuffer bb) {
        return applyResourcePacket(bb, null, false);
    }

    /**
     * Validates and applies one {@link LodBridgeCodec#MRHI_RES_BLOCK_ENTITY_POSE} packet on the
     * render thread. Every entry is validated before any state is mutated (including
     * {@link LodBridgeCodec#BE_POSE_FLAG_CLEAR}). When {@code requireLevel} is {@code true} or
     * {@code mc} is non-null, entries outside the active client level's dimension or in unloaded
     * chunks are skipped.
     */
    public static boolean applyResourcePacket(ByteBuffer bb, Minecraft mc, boolean requireLevel) {
        if (bb == null) {
            return false;
        }
        int base = bb.position();
        int rem = bb.remaining();
        if (rem < LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES) {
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
            if (!LodBridgeCodec.isValidBlockEntityPoseHeader(subop, flags, count, reserved, rem)) {
                return false;
            }
            // Validate every entry before mutating state (including FLAG_CLEAR).
            for (int i = 0; i < count; i++) {
                int p = base + LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES
                    + i * LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES;
                float px = Float.intBitsToFloat(bb.getInt(p + 16));
                float py = Float.intBitsToFloat(bb.getInt(p + 20));
                float pz = Float.intBitsToFloat(bb.getInt(p + 24));
                float qx = Float.intBitsToFloat(bb.getInt(p + 28));
                float qy = Float.intBitsToFloat(bb.getInt(p + 32));
                float qz = Float.intBitsToFloat(bb.getInt(p + 36));
                float qw = Float.intBitsToFloat(bb.getInt(p + 40));
                float ox = Float.intBitsToFloat(bb.getInt(p + 44));
                float oy = Float.intBitsToFloat(bb.getInt(p + 48));
                float oz = Float.intBitsToFloat(bb.getInt(p + 52));
                if (!LodBridgeCodec.isValidBlockEntityPoseArgs(px, py, pz, qx, qy, qz, qw, ox, oy, oz)) {
                    return false;
                }
            }
            if ((flags & LodBridgeCodec.BE_POSE_FLAG_CLEAR) != 0) {
                clearAll();
            }
            if (count == 0) {
                return true;
            }
            boolean filterLevel = requireLevel || mc != null;
            Level level = mc != null ? mc.level : null;
            int curDim = 0;
            if (filterLevel) {
                if (level == null) {
                    return true;
                }
                curDim = Mc264Adapter.dimensionId(level);
                activeDim = curDim;
            }
            for (int i = 0; i < count; i++) {
                int p = base + LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES
                    + i * LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES;
                int dim = bb.getInt(p);
                int x = bb.getInt(p + 4);
                int y = bb.getInt(p + 8);
                int z = bb.getInt(p + 12);
                if (filterLevel && (dim != curDim || !level.hasChunk(x >> 4, z >> 4))) {
                    continue;
                }
                float px = Float.intBitsToFloat(bb.getInt(p + 16));
                float py = Float.intBitsToFloat(bb.getInt(p + 20));
                float pz = Float.intBitsToFloat(bb.getInt(p + 24));
                float qx = Float.intBitsToFloat(bb.getInt(p + 28));
                float qy = Float.intBitsToFloat(bb.getInt(p + 32));
                float qz = Float.intBitsToFloat(bb.getInt(p + 36));
                float qw = Float.intBitsToFloat(bb.getInt(p + 40));
                float ox = Float.intBitsToFloat(bb.getInt(p + 44));
                float oy = Float.intBitsToFloat(bb.getInt(p + 48));
                float oz = Float.intBitsToFloat(bb.getInt(p + 52));
                ensureAllocated();
                setPoseValidated(dim, x, y, z, px, py, pz, qx, qy, qz, qw, ox, oy, oz);
            }
            return true;
        } finally {
            if (restoreOrder) {
                bb.order(prevOrder);
            }
        }
    }

    /**
     * Inserts or overwrites the pose offset for {@code (dim, x, y, z)} in the current frame,
     * normalizing {@code (qx, qy, qz, qw)}. Later writes win on the same {@code (dim, x, y, z)},
     * including when the table already holds {@link #MAX_POSES} entries.
     */
    public static boolean setPose(
        int dim, int x, int y, int z,
        float px, float py, float pz,
        float qx, float qy, float qz, float qw,
        float ox, float oy, float oz
    ) {
        if (!LodBridgeCodec.isValidBlockEntityPoseArgs(px, py, pz, qx, qy, qz, qw, ox, oy, oz)) {
            return false;
        }
        ensureAllocated();
        return setPoseValidated(dim, x, y, z, px, py, pz, qx, qy, qz, qw, ox, oy, oz);
    }

    /**
     * Copies the active 10-float pose {@code [px, py, pz, qx, qy, qz, qw, ox, oy, oz]} for
     * {@code (dim, x, y, z)} into {@code out10}, or returns {@code false}.
     */
    public static boolean readPose(int dim, int x, int y, int z, float[] out10) {
        if (activeCount == 0 || out10 == null || out10.length < FLOATS_PER_SLOT) {
            return false;
        }
        int slot = findSlot(hashSlots, slotDim, slotX, slotY, slotZ, dim, x, y, z);
        if (slot < 0) {
            return false;
        }
        System.arraycopy(slotVals, slot * FLOATS_PER_SLOT, out10, 0, FLOATS_PER_SLOT);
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
                int dim = slotDim[i];
                int x = slotX[i];
                int y = slotY[i];
                int z = slotZ[i];
                int h = findEmptyBucket(prevHashSlots, dim, x, y, z);
                prevHashSlots[h] = i;
                prevSlotHashIdx[i] = h;
                prevSlotDim[i] = dim;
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

    /** Clears all active and previous-frame pose state and resets {@code activeDim} to {@code 0}. */
    public static void reset() {
        clearAll();
        activeDim = 0;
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

    private static boolean setPoseValidated(
        int dim, int x, int y, int z,
        float px, float py, float pz,
        float qx, float qy, float qz, float qw,
        float ox, float oy, float oz
    ) {
        double lenSq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        double inv = 1.0 / Math.sqrt(lenSq);
        float nqx = (float) (qx * inv);
        float nqy = (float) (qy * inv);
        float nqz = (float) (qz * inv);
        float nqw = (float) (qw * inv);

        int[] table = hashSlots;
        int idx = mixHash(dim, x, y, z);
        int slot;
        boolean isNew = false;
        while (true) {
            int s = table[idx];
            if (s < 0) {
                int n = activeCount;
                if (n >= MAX_POSES) {
                    return false;
                }
                slot = n;
                isNew = true;
                break;
            }
            if (slotDim[s] == dim && slotX[s] == x && slotY[s] == y && slotZ[s] == z) {
                slot = s;
                break;
            }
            idx = (idx + 1) & HASH_MASK;
        }

        int base = slot * FLOATS_PER_SLOT;
        slotVals[base] = px;
        slotVals[base + 1] = py;
        slotVals[base + 2] = pz;
        slotVals[base + 3] = nqx;
        slotVals[base + 4] = nqy;
        slotVals[base + 5] = nqz;
        slotVals[base + 6] = nqw;
        slotVals[base + 7] = ox;
        slotVals[base + 8] = oy;
        slotVals[base + 9] = oz;
        slotCullPad[slot] = computeCullPad(px, py, pz, nqx, nqy, nqz, ox, oy, oz);
        if (isNew) {
            slotHashIdx[slot] = idx;
            slotDim[slot] = dim;
            slotX[slot] = x;
            slotY[slot] = y;
            slotZ[slot] = z;
            table[idx] = slot;
            activeCount = slot + 1;
        }
        hasCullEntries = true;
        return true;
    }

    /**
     * Computes a conservative per-axis frustum-cull expansion for
     * {@code v' = pos_off + pivot + R(q) * (v - pivot)} over the base local box
     * {@code [-1, 2] x [-1, 2.5] x [-1, 2]}. For a unit quaternion,
     * {@code |(R - I) * d| <= 2 * sin(theta / 2) * |d| = 2 * |(qx, qy, qz)| * |d|}.
     */
    static float computeCullPad(
        float px, float py, float pz,
        float qx, float qy, float qz,
        float ox, float oy, float oz
    ) {
        double offPad = Math.max(Math.abs((double) ox), Math.max(Math.abs((double) oy), Math.abs((double) oz)));
        double sinHalfSq = (double) qx * qx + (double) qy * qy + (double) qz * qz;
        double rotPad = 0.0;
        if (sinHalfSq > 0.0) {
            double sinHalf = Math.min(1.0, Math.sqrt(sinHalfSq));
            double dx = Math.max(Math.abs(CULL_MIN_X - px), Math.abs(CULL_MAX_X - px));
            double dy = Math.max(Math.abs(CULL_MIN_Y - py), Math.abs(CULL_MAX_Y - py));
            double dz = Math.max(Math.abs(CULL_MIN_Z - pz), Math.abs(CULL_MAX_Z - pz));
            double maxDist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            rotPad = 2.0 * sinHalf * maxDist;
        }
        double total = offPad + rotPad;
        if (total <= 0.0) {
            return 0.0f;
        }
        float f = (float) total;
        return f < total ? Math.nextUp(f) : f;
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
        slotHashIdx = new int[MAX_POSES];
        slotDim = new int[MAX_POSES];
        slotX = new int[MAX_POSES];
        slotY = new int[MAX_POSES];
        slotZ = new int[MAX_POSES];
        slotVals = new float[MAX_POSES * FLOATS_PER_SLOT];
        slotCullPad = new float[MAX_POSES];
        prevHashSlots = phs;
        prevSlotHashIdx = new int[MAX_POSES];
        prevSlotDim = new int[MAX_POSES];
        prevSlotX = new int[MAX_POSES];
        prevSlotY = new int[MAX_POSES];
        prevSlotZ = new int[MAX_POSES];
        prevSlotPad = new float[MAX_POSES];
    }

    private static int mixHash(int dim, int x, int y, int z) {
        int h = x * 0x9E3779B1 ^ y * 0x85EBCA77 ^ z * 0xC2B2AE3D ^ dim * 0x27D4EB2F;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        return h & HASH_MASK;
    }

    private static int findSlot(
        int[] table, int[] dims, int[] xs, int[] ys, int[] zs,
        int dim, int x, int y, int z
    ) {
        if (table == null) {
            return -1;
        }
        int idx = mixHash(dim, x, y, z);
        while (true) {
            int s = table[idx];
            if (s < 0) {
                return -1;
            }
            if (dims[s] == dim && xs[s] == x && ys[s] == y && zs[s] == z) {
                return s;
            }
            idx = (idx + 1) & HASH_MASK;
        }
    }

    private static int findEmptyBucket(int[] table, int dim, int x, int y, int z) {
        int idx = mixHash(dim, x, y, z);
        while (table[idx] >= 0) {
            idx = (idx + 1) & HASH_MASK;
        }
        return idx;
    }
}
