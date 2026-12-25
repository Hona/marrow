package com.marrow.mc264;

import com.marrow.hostcore.EntityRenderStateAccess;
import com.marrow.hostcore.LodBridgeCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartNames;
import net.minecraft.client.model.object.equipment.ElytraModel;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.entity.LivingEntity;

/**
 * Client-only, per-frame additive body-part pose table backing {@code Gpu.entity_pose_offset}
 * on Minecraft {@code 26.4.1}.
 *
 * <p>All hooks are zero-reflection and take a single {@code activeCount == 0} branch when no mod
 * requested a pose offset this frame. Backing arrays are allocated lazily on the first non-zero
 * offset and reused with zero per-frame allocation thereafter.
 */
public final class Mc264EntityPose {

    /** Maximum distinct entities tracked in one frame. */
    public static final int MAX_ENTITIES = LodBridgeCodec.POSE_MAX_ENTITIES;
    /** Model-space pixels per block in {@code ModelPart.translateAndRotate}. */
    public static final float PIXELS_PER_BLOCK = 16.0f;

    private static final int HASH_CAP = 512; // power of two, load factor <= 0.5
    private static final int HASH_MASK = HASH_CAP - 1;
    private static final int PART_COUNT = LodBridgeCodec.POSE_PART_COUNT;
    private static final int FLOATS_PER_PART = 6;
    private static final int FLOATS_PER_ENTITY = PART_COUNT * FLOATS_PER_PART;

    private static volatile int activeCount;
    private static int[] hashKeys;
    private static int[] hashSlots;
    private static int[] slotHashIdx;
    private static int[] slotPartMasks;
    private static float[] slotValues;

    private Mc264EntityPose() {}

    /** Installs the immediate {@link RenderpearlWorldBridge#RES_ENTITY_POSE} packet sink. */
    public static void installSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setEntityPoseSink(Mc264EntityPose::applyResourcePacket);
        }
    }

    /** Detaches the {@link RenderpearlWorldBridge#RES_ENTITY_POSE} packet sink. */
    public static void detachSink(RenderpearlWorldBridge bridge) {
        if (bridge != null) {
            bridge.setEntityPoseSink(null);
        }
    }

    /** Returns the number of distinct entities with active pose offsets in the current frame. */
    public static int activeCount() {
        return activeCount;
    }

    /**
     * Tail hook on {@code LivingEntityRenderer.extractRenderState}: tags {@code state} with
     * {@code entity.getId()} so {@code GameRenderer.render} can resolve poses submitted later in
     * {@code on_frame_begin} with zero 1-frame lag and zero allocation.
     */
    public static void onExtractRenderState(LivingEntity entity, LivingEntityRenderState state) {
        if (state instanceof EntityRenderStateAccess acc) {
            acc.marrow$setEntityId(entity != null ? entity.getId() : 0);
        }
    }

    /**
     * Hook right after {@code EntityModel.setupAnim} in {@code LivingEntityRenderer.submit} so
     * attached render layers (held items, custom heads) read the posed limbs.
     */
    public static void onAfterSetupAnim(Model<?> model, Object state) {
        if (activeCount == 0) {
            return;
        }
        applyToModel(model, state);
    }

    /**
     * Hook right after {@code Model.setupAnim} in {@code ModelFeatureRenderer.prepareModel} so
     * the submitted entity model and matching armor/outer-layer models render with the posed limbs.
     */
    public static void onAfterPrepareModel(ModelFeatureRenderer.Submit<?> submit) {
        if (activeCount == 0 || submit == null) {
            return;
        }
        applyToModel(submit.model(), submit.state());
    }

    /**
     * Validates and applies one {@link LodBridgeCodec#MRHI_RES_ENTITY_POSE} packet on the render
     * thread with zero heap allocation once initialized. Malformed packets fail closed without
     * mutating the current frame's table.
     */
    public static boolean applyResourcePacket(ByteBuffer bb) {
        if (bb == null) {
            return false;
        }
        int base = bb.position();
        int rem = bb.remaining();
        if (rem < LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES) {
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
            if (!LodBridgeCodec.isValidEntityPoseHeader(subop, flags, count, reserved, rem)) {
                return false;
            }
            // Validate every entry before mutating state (including FLAG_CLEAR).
            for (int i = 0; i < count; i++) {
                int p = base + LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES
                    + i * LodBridgeCodec.MRHI_RES_ENTITY_POSE_ENTRY_BYTES;
                int entityId = bb.getInt(p);
                int part = bb.getInt(p + 4);
                if (entityId == 0 || part < 0 || part >= PART_COUNT) {
                    return false;
                }
                for (int f = 0; f < FLOATS_PER_PART; f++) {
                    if (!Float.isFinite(Float.intBitsToFloat(bb.getInt(p + 8 + f * 4)))) {
                        return false;
                    }
                }
            }
            if ((flags & LodBridgeCodec.ENTITY_POSE_FLAG_CLEAR) != 0) {
                clearFrame();
            }
            for (int i = 0; i < count; i++) {
                int p = base + LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES
                    + i * LodBridgeCodec.MRHI_RES_ENTITY_POSE_ENTRY_BYTES;
                int entityId = bb.getInt(p);
                int part = bb.getInt(p + 4);
                float rx = Float.intBitsToFloat(bb.getInt(p + 8));
                float ry = Float.intBitsToFloat(bb.getInt(p + 12));
                float rz = Float.intBitsToFloat(bb.getInt(p + 16));
                float px = Float.intBitsToFloat(bb.getInt(p + 20));
                float py = Float.intBitsToFloat(bb.getInt(p + 24));
                float pz = Float.intBitsToFloat(bb.getInt(p + 28));
                addOffset(entityId, part, rx, ry, rz, px, py, pz);
            }
            return true;
        } finally {
            if (restoreOrder) {
                bb.order(prevOrder);
            }
        }
    }

    /**
     * Additively accumulates a clamped offset for {@code (entityId, part)} in the current frame.
     * All-zero valid offsets return {@code true} without allocating or consuming a slot.
     */
    public static boolean addOffset(
        int entityId,
        int part,
        float rx,
        float ry,
        float rz,
        float px,
        float py,
        float pz
    ) {
        if (entityId == 0 || part < 0 || part >= PART_COUNT
            || !Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz)
            || !Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)) {
            return false;
        }
        if (rx == 0.0f && ry == 0.0f && rz == 0.0f && px == 0.0f && py == 0.0f && pz == 0.0f) {
            return true;
        }
        int slot = findOrInsertSlot(entityId);
        if (slot < 0) {
            return false;
        }
        float crx = LodBridgeCodec.clampPoseRot(rx);
        float cry = LodBridgeCodec.clampPoseRot(ry);
        float crz = LodBridgeCodec.clampPoseRot(rz);
        float cpx = LodBridgeCodec.clampPosePos(px);
        float cpy = LodBridgeCodec.clampPosePos(py);
        float cpz = LodBridgeCodec.clampPosePos(pz);
        int bit = 1 << part;
        int off = slot * FLOATS_PER_ENTITY + part * FLOATS_PER_PART;
        int mask = slotPartMasks[slot];
        if ((mask & bit) == 0) {
            slotValues[off] = crx;
            slotValues[off + 1] = cry;
            slotValues[off + 2] = crz;
            slotValues[off + 3] = cpx;
            slotValues[off + 4] = cpy;
            slotValues[off + 5] = cpz;
            slotPartMasks[slot] = mask | bit;
        } else {
            slotValues[off] = LodBridgeCodec.clampPoseRot(slotValues[off] + crx);
            slotValues[off + 1] = LodBridgeCodec.clampPoseRot(slotValues[off + 1] + cry);
            slotValues[off + 2] = LodBridgeCodec.clampPoseRot(slotValues[off + 2] + crz);
            slotValues[off + 3] = LodBridgeCodec.clampPosePos(slotValues[off + 3] + cpx);
            slotValues[off + 4] = LodBridgeCodec.clampPosePos(slotValues[off + 4] + cpy);
            slotValues[off + 5] = LodBridgeCodec.clampPosePos(slotValues[off + 5] + cpz);
        }
        return true;
    }

    /** Copies the active {@code [rx, ry, rz, px, py, pz]} offset into {@code out6}, or returns {@code false}. */
    static boolean readOffset(int entityId, int part, float[] out6) {
        if (activeCount == 0 || entityId == 0 || part < 0 || part >= PART_COUNT || out6 == null || out6.length < 6) {
            return false;
        }
        int slot = findSlot(entityId);
        if (slot < 0 || (slotPartMasks[slot] & (1 << part)) == 0) {
            return false;
        }
        int off = slot * FLOATS_PER_ENTITY + part * FLOATS_PER_PART;
        System.arraycopy(slotValues, off, out6, 0, FLOATS_PER_PART);
        return true;
    }

    /** Clears all pose offsets at the end of a rendered frame in {@code O(activeCount)} time. */
    public static void clearFrame() {
        int n = activeCount;
        if (n == 0) {
            return;
        }
        int[] keys = hashKeys;
        int[] idxs = slotHashIdx;
        int[] masks = slotPartMasks;
        for (int s = 0; s < n; s++) {
            keys[idxs[s]] = 0;
            masks[s] = 0;
        }
        activeCount = 0;
    }

    /** Clears all pose offsets on disconnect, world change, client close, or adapter uninstall. */
    public static void reset() {
        clearFrame();
    }

    /** Applies the current frame's pose offsets for {@code state} onto {@code model}, if any. */
    public static void applyToModel(Model<?> model, Object state) {
        if (activeCount == 0 || model == null || !(state instanceof EntityRenderStateAccess acc)) {
            return;
        }
        int entityId = acc.marrow$entityId();
        if (entityId == 0) {
            return;
        }
        applyToModelForEntity(model, entityId, state instanceof HumanoidRenderState);
    }

    /** Applies the current frame's pose offsets for {@code entityId} onto {@code model}, if any. */
    static void applyToModelForEntity(Model<?> model, int entityId, boolean isHumanoidState) {
        if (activeCount == 0 || model == null || entityId == 0 || model instanceof ElytraModel) {
            return;
        }
        int slot = findSlot(entityId);
        if (slot < 0) {
            return;
        }
        int mask = slotPartMasks[slot];
        if (mask == 0) {
            return;
        }
        int base = slot * FLOATS_PER_ENTITY;
        ModelPart modelRoot = model.root();
        int rootBit = 1 << LodBridgeCodec.POSE_PART_ROOT;
        if ((mask & rootBit) != 0) {
            // Apply directly to Model.root() (included in ModelPart.getAllParts(), so Model.resetPose()
            // resets it on every EntityModel.setupAnim call with no leak or double-application).
            applyPart(modelRoot, base + LodBridgeCodec.POSE_PART_ROOT * FLOATS_PER_PART);
            if (mask == rootBit) {
                return;
            }
        }
        if (model instanceof HumanoidModel<?> hm) {
            // In 26.4.1, hat is a child of head, and PlayerModel sleeves/pants/jacket are children
            // of their matching limbs/body, so offsetting these 6 parts moves outer layers once.
            if ((mask & (1 << LodBridgeCodec.POSE_PART_HEAD)) != 0) {
                applyPart(hm.head, base + LodBridgeCodec.POSE_PART_HEAD * FLOATS_PER_PART);
            }
            if ((mask & (1 << LodBridgeCodec.POSE_PART_BODY)) != 0) {
                applyPart(hm.body, base + LodBridgeCodec.POSE_PART_BODY * FLOATS_PER_PART);
            }
            if ((mask & (1 << LodBridgeCodec.POSE_PART_RIGHT_ARM)) != 0) {
                applyPart(hm.rightArm, base + LodBridgeCodec.POSE_PART_RIGHT_ARM * FLOATS_PER_PART);
            }
            if ((mask & (1 << LodBridgeCodec.POSE_PART_LEFT_ARM)) != 0) {
                applyPart(hm.leftArm, base + LodBridgeCodec.POSE_PART_LEFT_ARM * FLOATS_PER_PART);
            }
            if ((mask & (1 << LodBridgeCodec.POSE_PART_RIGHT_LEG)) != 0) {
                applyPart(hm.rightLeg, base + LodBridgeCodec.POSE_PART_RIGHT_LEG * FLOATS_PER_PART);
            }
            if ((mask & (1 << LodBridgeCodec.POSE_PART_LEFT_LEG)) != 0) {
                applyPart(hm.leftLeg, base + LodBridgeCodec.POSE_PART_LEFT_LEG * FLOATS_PER_PART);
            }
            return;
        }
        if (modelRoot == null) {
            return;
        }
        ModelPart root = modelRoot;
        if (!root.hasChild(PartNames.HEAD) && !root.hasChild(PartNames.BODY) && root.hasChild(PartNames.ROOT)) {
            root = root.getChild(PartNames.ROOT);
        }
        ModelPart body = childOrNull(root, PartNames.BODY);
        if ((mask & (1 << LodBridgeCodec.POSE_PART_HEAD)) != 0) {
            ModelPart head = model instanceof HeadedModel headed ? headed.getHead() : null;
            if (head == null) {
                head = firstChild(root, body, PartNames.HEAD);
            }
            applyPart(head, base + LodBridgeCodec.POSE_PART_HEAD * FLOATS_PER_PART);
        }
        if ((mask & (1 << LodBridgeCodec.POSE_PART_BODY)) != 0) {
            applyPart(body, base + LodBridgeCodec.POSE_PART_BODY * FLOATS_PER_PART);
        }
        if ((mask & (1 << LodBridgeCodec.POSE_PART_RIGHT_ARM)) != 0) {
            applyPart(
                resolveArmPart(root, body, isHumanoidState, PartNames.RIGHT_ARM, PartNames.RIGHT_FRONT_LEG, PartNames.RIGHT_WING),
                base + LodBridgeCodec.POSE_PART_RIGHT_ARM * FLOATS_PER_PART
            );
        }
        if ((mask & (1 << LodBridgeCodec.POSE_PART_LEFT_ARM)) != 0) {
            applyPart(
                resolveArmPart(root, body, isHumanoidState, PartNames.LEFT_ARM, PartNames.LEFT_FRONT_LEG, PartNames.LEFT_WING),
                base + LodBridgeCodec.POSE_PART_LEFT_ARM * FLOATS_PER_PART
            );
        }
        if ((mask & (1 << LodBridgeCodec.POSE_PART_RIGHT_LEG)) != 0) {
            ModelPart leg = childOrNull(root, PartNames.RIGHT_LEG);
            if (leg == null) {
                leg = childOrNull(root, PartNames.RIGHT_HIND_LEG);
            }
            applyPart(leg, base + LodBridgeCodec.POSE_PART_RIGHT_LEG * FLOATS_PER_PART);
        }
        if ((mask & (1 << LodBridgeCodec.POSE_PART_LEFT_LEG)) != 0) {
            ModelPart leg = childOrNull(root, PartNames.LEFT_LEG);
            if (leg == null) {
                leg = childOrNull(root, PartNames.LEFT_HIND_LEG);
            }
            applyPart(leg, base + LodBridgeCodec.POSE_PART_LEFT_LEG * FLOATS_PER_PART);
        }
    }

    private static ModelPart resolveArmPart(
        ModelPart root,
        ModelPart body,
        boolean isHumanoidState,
        String armName,
        String frontLegName,
        String wingName
    ) {
        ModelPart p = firstChild(root, body, armName);
        if (p != null) {
            return p;
        }
        p = childOrNull(root, frontLegName);
        if (p != null) {
            return p;
        }
        if (!isHumanoidState) {
            return firstChild(root, body, wingName);
        }
        return null;
    }

    private static ModelPart firstChild(ModelPart root, ModelPart body, String name) {
        if (root.hasChild(name)) {
            return root.getChild(name);
        }
        if (body != null && body.hasChild(name)) {
            return body.getChild(name);
        }
        return null;
    }

    private static ModelPart childOrNull(ModelPart parent, String name) {
        return parent.hasChild(name) ? parent.getChild(name) : null;
    }

    private static void applyPart(ModelPart part, int off) {
        if (part == null) {
            return;
        }
        float[] vals = slotValues;
        part.xRot += vals[off];
        part.yRot += vals[off + 1];
        part.zRot += vals[off + 2];
        part.x += vals[off + 3] * PIXELS_PER_BLOCK;
        part.y += vals[off + 4] * PIXELS_PER_BLOCK;
        part.z += vals[off + 5] * PIXELS_PER_BLOCK;
    }

    private static int mixHash(int key) {
        int h = key * 0x9E3779B9;
        return (h ^ (h >>> 16)) & HASH_MASK;
    }

    private static void ensureAllocated() {
        if (hashKeys != null) {
            return;
        }
        hashKeys = new int[HASH_CAP];
        hashSlots = new int[HASH_CAP];
        slotHashIdx = new int[MAX_ENTITIES];
        slotPartMasks = new int[MAX_ENTITIES];
        slotValues = new float[MAX_ENTITIES * FLOATS_PER_ENTITY];
    }

    private static int findSlot(int entityId) {
        int[] keys = hashKeys;
        if (keys == null) {
            return -1;
        }
        int idx = mixHash(entityId);
        while (true) {
            int k = keys[idx];
            if (k == entityId) {
                return hashSlots[idx];
            }
            if (k == 0) {
                return -1;
            }
            idx = (idx + 1) & HASH_MASK;
        }
    }

    private static int findOrInsertSlot(int entityId) {
        ensureAllocated();
        int[] keys = hashKeys;
        int idx = mixHash(entityId);
        while (true) {
            int k = keys[idx];
            if (k == entityId) {
                return hashSlots[idx];
            }
            if (k == 0) {
                int n = activeCount;
                if (n >= MAX_ENTITIES) {
                    return -1;
                }
                keys[idx] = entityId;
                hashSlots[idx] = n;
                slotHashIdx[n] = idx;
                slotPartMasks[n] = 0;
                activeCount = n + 1;
                return n;
            }
            idx = (idx + 1) & HASH_MASK;
        }
    }
}
