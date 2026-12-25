package com.marrow.mc264;

import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraCtrlSpec;
import com.marrow.hostcore.LodBridgeCodec.CameraStateSnapshot;
import com.marrow.hostcore.RenderFrameSync;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;
import org.joml.Matrix4f;

/** Unit tests for {@link Mc264CameraOps} and {@link LodBridgeCodec} camera records. */
public final class Mc264CameraOpsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkNear(float got, float want, float eps, String msg) {
        checks++;
        if (!Float.isFinite(got) || Math.abs(got - want) > eps) {
            throw new AssertionError("FAIL: " + msg + " (got " + got + ", want " + want + ")");
        }
    }

    private static void testCodecs() {
        byte[] buf = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
        int flags = LodBridgeCodec.CAMERA_FLAG_SMOOTH
            | LodBridgeCodec.CAMERA_FLAG_USER_SMOOTH
            | LodBridgeCodec.CAMERA_FLAG_INITIALIZED
            | LodBridgeCodec.CAMERA_FLAG_IN_WORLD;
        int n = LodBridgeCodec.encodeCameraState(
            buf, 0, 82.5f, 70.0f, 68.0f, LodBridgeCodec.CAMERA_TYPE_THIRD_PERSON_BACK, flags | 0x80);
        check(n == 24, "encodeCameraState returns 24");
        CameraStateSnapshot snap = LodBridgeCodec.decodeCameraState(buf, 0, 24);
        check(snap != null, "decodeCameraState succeeds");
        checkNear(snap.fovDeg(), 82.5f, 1.0e-6f, "fovDeg");
        checkNear(snap.optionFovDeg(), 70.0f, 1.0e-6f, "optionFovDeg");
        checkNear(snap.hudFovDeg(), 68.0f, 1.0e-6f, "hudFovDeg");
        check(snap.cameraType() == LodBridgeCodec.CAMERA_TYPE_THIRD_PERSON_BACK, "cameraType");
        check(snap.flags() == flags, "unknown camera flags masked");

        // Reject short, bad cameraType, and NaN FOV.
        check(LodBridgeCodec.decodeCameraState(buf, 0, 23) == null, "reject short camera state");
        buf[20] = 3;
        check(LodBridgeCodec.decodeCameraState(buf, 0, 24) == null, "reject cameraType=3");
        buf[20] = 0;
        LodBridgeCodec.putIntLE(buf, 8, Float.floatToRawIntBits(Float.NaN));
        check(LodBridgeCodec.decodeCameraState(buf, 0, 24) == null, "reject NaN fovDeg");

        byte[] ctrl = new byte[LodBridgeCodec.MRHI_RES_CAMERA_CTRL_BYTES];
        int cn = LodBridgeCodec.encodeCameraCtrl(
            ctrl, 0, LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON, true, true, true, 0.25f);
        check(cn == 16, "encodeCameraCtrl returns 16");
        CameraCtrlSpec spec = LodBridgeCodec.decodeCameraCtrl(ctrl, 0, 16);
        check(spec != null, "decodeCameraCtrl succeeds");
        check(spec.smoothMode() == LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON, "smoothMode");
        check(spec.handHidden() && spec.blockOutlineHidden() && spec.applyFov(), "ctrl flags");
        checkNear(spec.fovScale(), 0.25f, 1.0e-6f, "ctrl fovScale");

        check(LodBridgeCodec.encodeCameraCtrl(ctrl, 0, 3, false, false, false, 1.0f) == -1, "reject mode 3");
        check(LodBridgeCodec.encodeCameraCtrl(ctrl, 0, 0, false, false, true, Float.NaN) == -1, "reject NaN fov");
        check(LodBridgeCodec.encodeCameraCtrl(ctrl, 0, 0, false, false, true, 0.0f) == -1, "reject zero fov");
        LodBridgeCodec.putIntLE(ctrl, 4, 0x80);
        check(LodBridgeCodec.decodeCameraCtrl(ctrl, 0, 16) == null, "reject unknown ctrl flag");
        LodBridgeCodec.putIntLE(ctrl, 4, LodBridgeCodec.CAM_CTRL_FLAG_APPLY_FOV);
        LodBridgeCodec.putIntLE(ctrl, 12, Float.floatToRawIntBits(-1.0f));
        check(LodBridgeCodec.decodeCameraCtrl(ctrl, 0, 16) == null, "reject negative ctrl fov");
    }

    private static void testProjectionAndCullFov() {
        checkNear(Mc264CameraOps.computeProjScale(70.0f, 1.0f), 1.0f, 1.0e-6f, "neutral scale");
        checkNear(Mc264CameraOps.computeProjScale(70.0f, Float.NaN), 1.0f, 1.0e-6f, "NaN scale");
        checkNear(Mc264CameraOps.computeProjScale(70.0f, 0.0f), 1.0f, 1.0e-6f, "zero scale");
        checkNear(Mc264CameraOps.computeProjScale(70.0f, -0.5f), 1.0f, 1.0e-6f, "neg scale");

        // Optical 1/0.23 zoom at 70 deg -> effFov = 2 * atan(tan(35 deg) * 0.23) = 18.2976 deg.
        float eff70 = (float) Math.toDegrees(2.0 * Math.atan(Math.tan(Math.toRadians(35.0)) * 0.23));
        float linScale = eff70 / 70.0f;
        checkNear(Mc264CameraOps.computeProjScale(70.0f, linScale), 1.0f / 0.23f, 1.0e-3f, "optical 0.23 zoom at 70");

        // Verify scaleLocal commutes with centered perspective matrix + bobbing rotation.
        Matrix4f p = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 256.0f);
        Matrix4f bob = new Matrix4f().rotateZ(0.05f).translate(0.02f, -0.01f, 0.0f);
        Matrix4f expected = new Matrix4f(p).scale(1.0f / 0.23f, 1.0f / 0.23f, 1.0f).mul(bob);
        Matrix4f actual = new Matrix4f(p).mul(bob);
        RenderFrameSync rfs = new RenderFrameSync();
        rfs.setFovDeg(70.0f);
        check(rfs.applyFovScale(linScale), "applyFovScale");
        Mc264CameraOps ops = new Mc264CameraOps();
        float ps = ops.applyProjectionScale(rfs, actual);
        checkNear(ps, 1.0f / 0.23f, 1.0e-3f, "applyProjectionScale return");
        checkNear(actual.m00(), expected.m00(), 1.0e-3f, "proj m00");
        checkNear(actual.m11(), expected.m11(), 1.0e-3f, "proj m11");
        checkNear(actual.m30(), expected.m30(), 1.0e-3f, "proj m30");
        checkNear(actual.m22(), expected.m22(), 1.0e-5f, "proj m22 unchanged");

        // Cull FOV widens on zoom-out only.
        checkNear(Mc264CameraOps.computeCullFov(70.0f, 70.0f, 0.25f), 70.0f, 1.0e-6f, "zoom-in keeps vanilla cull FOV");
        checkNear(Mc264CameraOps.computeCullFov(70.0f, 70.0f, 1.5f), 105.0f, 1.0e-5f, "zoom-out widens cull FOV");
        checkNear(Mc264CameraOps.computeCullFov(90.0f, 70.0f, 3.0f), 179.0f, 1.0e-5f, "zoom-out clamps at 179");
    }

    private static void testSmoothCameraSaveRestoreAndSink() {
        Mc264CameraOps ops = new Mc264CameraOps();
        byte[] pkt = new byte[16];

        // false -> FORCE_ON (true) -> INHERIT (false)
        boolean opt = false;
        LodBridgeCodec.encodeCameraCtrl(pkt, 0, LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON, true, true, false, 1.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply force on");
        check(ops.isHandHidden() && ops.isBlockOutlineHidden(), "hand and outline hidden");
        opt = ops.stepSmoothCamera(opt);
        check(opt && ops.isSmoothCameraOwned() && !ops.userSmoothCamera(opt), "false -> true saved false");
        LodBridgeCodec.encodeCameraCtrl(pkt, 0, LodBridgeCodec.SMOOTH_CAMERA_INHERIT, false, false, false, 1.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply inherit");
        opt = ops.stepSmoothCamera(opt);
        check(!opt && !ops.isSmoothCameraOwned(), "restored false");
        check(!ops.isHandHidden() && !ops.isBlockOutlineHidden(), "hand and outline restored");

        // true -> FORCE_ON (true) -> FORCE_OFF (false) -> INHERIT (true)
        opt = true;
        LodBridgeCodec.encodeCameraCtrl(pkt, 0, LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON, false, false, false, 1.0f);
        ops.applyResourcePacket(ByteBuffer.wrap(pkt), null, null);
        opt = ops.stepSmoothCamera(opt);
        check(opt && ops.userSmoothCamera(opt), "true -> true saved true");
        LodBridgeCodec.encodeCameraCtrl(pkt, 0, LodBridgeCodec.SMOOTH_CAMERA_FORCE_OFF, false, false, false, 1.0f);
        ops.applyResourcePacket(ByteBuffer.wrap(pkt), null, null);
        opt = ops.stepSmoothCamera(opt);
        check(!opt && ops.userSmoothCamera(opt), "force off keeps saved true");
        LodBridgeCodec.encodeCameraCtrl(pkt, 0, LodBridgeCodec.SMOOTH_CAMERA_INHERIT, false, false, false, 1.0f);
        ops.applyResourcePacket(ByteBuffer.wrap(pkt), null, null);
        opt = ops.stepSmoothCamera(opt);
        check(opt && !ops.isSmoothCameraOwned(), "restored true");

        // Immediate dispatch via RenderpearlWorldBridge.setCameraSink.
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            AtomicInteger hits = new AtomicInteger();
            bridge.setCameraSink(bb -> {
                if (ops.applyResourcePacket(bb, null, null)) {
                    hits.incrementAndGet();
                }
            });
            LodBridgeCodec.encodeCameraCtrl(pkt, 0, LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON, true, false, false, 1.0f);
            bridge.enqueueResourceCommand(pkt);
            check(hits.get() == 1 && ops.isHandHidden() && !ops.isBlockOutlineHidden(), "cameraSink dispatched immediately");
        }

        // Reset clears all state.
        ops.reset(null, null);
        check(!ops.isHandHidden() && !ops.isBlockOutlineHidden() && ops.smoothMode() == 0 && !ops.isSmoothCameraOwned(), "reset clears");
        checkNear(ops.lastProjScale(), 1.0f, 1.0e-6f, "reset projScale");
    }

    private static net.minecraft.client.model.geom.ModelPart emptyPart(
        java.util.Map<String, net.minecraft.client.model.geom.ModelPart> children
    ) {
        return new net.minecraft.client.model.geom.ModelPart(java.util.List.of(), children);
    }

    private static final class TaggedState implements com.marrow.hostcore.EntityRenderStateAccess {
        private int entityId;

        @Override
        public int marrow$entityId() {
            return entityId;
        }

        @Override
        public void marrow$setEntityId(int entityId) {
            this.entityId = entityId;
        }
    }

    private static final class TaggedLivingState
        extends net.minecraft.client.renderer.entity.state.LivingEntityRenderState
        implements com.marrow.hostcore.EntityRenderStateAccess {
        private int entityId;

        @Override
        public int marrow$entityId() {
            return entityId;
        }

        @Override
        public void marrow$setEntityId(int entityId) {
            this.entityId = entityId;
        }
    }

    private static final class TaggedHumanoidState
        extends net.minecraft.client.renderer.entity.state.HumanoidRenderState
        implements com.marrow.hostcore.EntityRenderStateAccess {
        private int entityId;

        @Override
        public int marrow$entityId() {
            return entityId;
        }

        @Override
        public void marrow$setEntityId(int entityId) {
            this.entityId = entityId;
        }
    }

    private static final class TaggedBeeState
        extends net.minecraft.client.renderer.entity.state.BeeRenderState
        implements com.marrow.hostcore.EntityRenderStateAccess {
        private int entityId;

        @Override
        public int marrow$entityId() {
            return entityId;
        }

        @Override
        public void marrow$setEntityId(int entityId) {
            this.entityId = entityId;
        }
    }

    private static final class DummyQuadrupedModel
        extends net.minecraft.client.model.QuadrupedModel<net.minecraft.client.renderer.entity.state.LivingEntityRenderState> {
        DummyQuadrupedModel(net.minecraft.client.model.geom.ModelPart root) {
            super(root, id -> null);
        }
    }

    private static boolean hasModelRuntimeDeps() {
        ClassLoader cl = Mc264CameraOpsTest.class.getClassLoader();
        for (String res : new String[] {
            "org/apache/commons/lang3/StringEscapeUtils.class",
            "org/slf4j/LoggerFactory.class",
            "com/mojang/logging/LogUtils.class",
            "org/apache/logging/log4j/LogManager.class",
            "com/mojang/authlib/GameProfile.class",
            "io/netty/handler/codec/DecoderException.class"
        }) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static void testRealVanillaModels() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();

        // Real 26.4.1 HumanoidModel (hat is a child of head, must NOT be double-offset).
        net.minecraft.client.model.geom.ModelPart hmRoot =
            net.minecraft.client.model.HumanoidModel.createMesh(
                net.minecraft.client.model.geom.builders.CubeDeformation.NONE, 0.0f)
            .getRoot().bake(64, 64);
        net.minecraft.client.model.HumanoidModel<net.minecraft.client.renderer.entity.state.HumanoidRenderState> hm =
            new net.minecraft.client.model.HumanoidModel<>(hmRoot, id -> null);
        TaggedHumanoidState hs = new TaggedHumanoidState();
        hs.marrow$setEntityId(7);
        float baseHeadX = hm.head.x;
        float baseHatRotX = hm.hat.xRot;
        float baseArmRotX = hm.rightArm.xRot;
        float baseArmZ = hm.rightArm.z;
        Mc264EntityPose.onAfterSetupAnim(hm, hs);
        checkNear(hm.head.xRot, 0.75f, 1.0e-6f, "HumanoidModel head.xRot");
        checkNear(hm.head.x, baseHeadX + 0.125f * 16.0f, 1.0e-5f, "HumanoidModel head.x in model pixels");
        checkNear(hm.hat.xRot, baseHatRotX, 1.0e-6f, "HumanoidModel hat child not double-offset");
        checkNear(hm.rightArm.xRot, baseArmRotX - 1.0f, 1.0e-6f, "HumanoidModel rightArm.xRot");
        checkNear(hm.rightArm.z, baseArmZ + 0.25f * 16.0f, 1.0e-5f, "HumanoidModel rightArm.z in model pixels");

        // Real 26.4.1 QuadrupedModel mesh.
        net.minecraft.client.model.geom.ModelPart qRoot =
            net.minecraft.client.model.QuadrupedModel.createBodyMesh(
                6, false, false, net.minecraft.client.model.geom.builders.CubeDeformation.NONE)
            .getRoot().bake(64, 32);
        DummyQuadrupedModel qm = new DummyQuadrupedModel(qRoot);
        TaggedLivingState ls = new TaggedLivingState();
        ls.marrow$setEntityId(11);
        float baseQFrontZ = qRoot.getChild("right_front_leg").zRot;
        float baseQHindX = qRoot.getChild("left_hind_leg").xRot;
        Mc264EntityPose.onAfterSetupAnim(qm, ls);
        checkNear(qRoot.getChild("right_front_leg").zRot, baseQFrontZ - 0.4f, 1.0e-6f, "real QuadrupedModel right_front_leg");
        checkNear(qRoot.getChild("left_hind_leg").xRot, baseQHindX + 0.1f, 1.0e-6f, "real QuadrupedModel left_hind_leg");

        // Real 26.4.1 ParrotModel mesh (head, body, right_wing, left_leg).
        net.minecraft.client.model.geom.ModelPart prRoot =
            net.minecraft.client.model.animal.parrot.ParrotModel.createBodyLayer().bakeRoot();
        DummyEntityModel pm = new DummyEntityModel(prRoot);
        float basePHeadX = prRoot.getChild("head").xRot;
        float basePWingZ = prRoot.getChild("right_wing").zRot;
        Mc264EntityPose.onAfterSetupAnim(pm, ls);
        checkNear(prRoot.getChild("head").xRot, basePHeadX + 0.2f, 1.0e-6f, "real ParrotModel head.xRot");
        checkNear(prRoot.getChild("right_wing").zRot, basePWingZ - 0.4f, 1.0e-6f, "real ParrotModel right_wing.zRot");

        // Real 26.4.1 HumanoidModel POSE_PART_ROOT applies to hm.root() and resets on setupAnim.
        check(Mc264EntityPose.addOffset(23, LodBridgeCodec.POSE_PART_ROOT, 0.0f, 1.25f, -0.1f, 0.25f, -0.5f, 0.0f),
            "add root offset for entity 23");
        TaggedHumanoidState hsRoot = new TaggedHumanoidState();
        hsRoot.marrow$setEntityId(23);
        hm.setupAnim(hsRoot);
        float hmBaseHeadY = hm.head.yRot;
        Mc264EntityPose.onAfterSetupAnim(hm, hsRoot);
        checkNear(hm.root().yRot, 1.25f, 1.0e-6f, "HumanoidModel root.yRot");
        checkNear(hm.root().zRot, -0.1f, 1.0e-6f, "HumanoidModel root.zRot");
        checkNear(hm.root().x, 4.0f, 1.0e-5f, "HumanoidModel root.x in model pixels");
        checkNear(hm.root().y, -8.0f, 1.0e-5f, "HumanoidModel root.y in model pixels");
        checkNear(hm.head.yRot, hmBaseHeadY, 1.0e-6f, "HumanoidModel head not double-offset by ROOT");
        TaggedHumanoidState hsPlain = new TaggedHumanoidState();
        hsPlain.marrow$setEntityId(24);
        hm.setupAnim(hsPlain);
        Mc264EntityPose.onAfterSetupAnim(hm, hsPlain);
        checkNear(hm.root().yRot, 0.0f, 1.0e-6f, "HumanoidModel root.yRot reset for next entity");
        checkNear(hm.root().y, 0.0f, 1.0e-6f, "HumanoidModel root.y reset for next entity");

        // Real 26.4.1 AdultBeeModel and BabyBeeModel (root -> bone -> body) with POSE_PART_ROOT.
        check(Mc264EntityPose.addOffset(31, LodBridgeCodec.POSE_PART_ROOT, 0.0f, 99.0f, 0.0f, 0.0f, -9.0f, 0.125f),
            "add clamped root offset for bee 31");
        net.minecraft.client.model.animal.bee.AdultBeeModel adultBee =
            new net.minecraft.client.model.animal.bee.AdultBeeModel(
                net.minecraft.client.model.animal.bee.AdultBeeModel.createBodyLayer().bakeRoot());
        net.minecraft.client.model.geom.ModelPart beeBone = adultBee.root().getChild("bone");
        net.minecraft.client.model.geom.ModelPart beeBody = beeBone.getChild("body");
        TaggedBeeState beePosed = new TaggedBeeState();
        beePosed.marrow$setEntityId(31);
        beePosed.ageInTicks = 5.0f;
        adultBee.setupAnim(beePosed);
        float boneBaseY = beeBone.y;
        float boneBaseYRot = beeBone.yRot;
        float bodyBaseY = beeBody.y;
        // Simulate LivingEntityRenderer.submit -> onAfterSetupAnim.
        Mc264EntityPose.onAfterSetupAnim(adultBee, beePosed);
        checkNear(adultBee.root().yRot, LodBridgeCodec.POSE_ROT_MAX_RAD, 1.0e-6f, "AdultBeeModel root.yRot clamped");
        checkNear(adultBee.root().y, -LodBridgeCodec.POSE_POS_MAX_BLOCKS * 16.0f, 1.0e-5f, "AdultBeeModel root.y clamped");
        checkNear(adultBee.root().z, 0.125f * 16.0f, 1.0e-5f, "AdultBeeModel root.z in model pixels");
        checkNear(beeBone.y, boneBaseY, 1.0e-6f, "AdultBeeModel bone.y local unchanged");
        checkNear(beeBone.yRot, boneBaseYRot, 1.0e-6f, "AdultBeeModel bone.yRot local unchanged");
        checkNear(beeBody.y, bodyBaseY, 1.0e-6f, "AdultBeeModel body.y local unchanged");
        // Verify root transform propagates into bone -> body via PoseStack.
        com.mojang.blaze3d.vertex.PoseStack beePs = new com.mojang.blaze3d.vertex.PoseStack();
        adultBee.root().translateAndRotate(beePs);
        beeBone.translateAndRotate(beePs);
        beeBody.translateAndRotate(beePs);
        checkNear(beePs.last().pose().m31(),
            -LodBridgeCodec.POSE_POS_MAX_BLOCKS + (boneBaseY + bodyBaseY) / 16.0f,
            1.0e-4f, "AdultBeeModel root translation propagates to body");
        // Simulate ModelFeatureRenderer.prepareModel calling setupAnim again: must NOT double-apply.
        adultBee.setupAnim(beePosed);
        Mc264EntityPose.onAfterSetupAnim(adultBee, beePosed);
        checkNear(adultBee.root().y, -LodBridgeCodec.POSE_POS_MAX_BLOCKS * 16.0f, 1.0e-5f, "AdultBeeModel root not double-applied");
        // Next unposed bee sharing the same AdultBeeModel instance must NOT leak root offset.
        TaggedBeeState beePlain = new TaggedBeeState();
        beePlain.marrow$setEntityId(32);
        adultBee.setupAnim(beePlain);
        Mc264EntityPose.onAfterSetupAnim(adultBee, beePlain);
        checkNear(adultBee.root().yRot, 0.0f, 1.0e-6f, "AdultBeeModel root.yRot reset for next bee");
        checkNear(adultBee.root().y, 0.0f, 1.0e-6f, "AdultBeeModel root.y reset for next bee");
        checkNear(adultBee.root().z, 0.0f, 1.0e-6f, "AdultBeeModel root.z reset for next bee");

        net.minecraft.client.model.animal.bee.BabyBeeModel babyBee =
            new net.minecraft.client.model.animal.bee.BabyBeeModel(
                net.minecraft.client.model.animal.bee.BabyBeeModel.createBodyLayer().bakeRoot());
        babyBee.setupAnim(beePosed);
        Mc264EntityPose.onAfterSetupAnim(babyBee, beePosed);
        checkNear(babyBee.root().yRot, LodBridgeCodec.POSE_ROT_MAX_RAD, 1.0e-6f, "BabyBeeModel root.yRot");
        babyBee.setupAnim(beePlain);
        checkNear(babyBee.root().yRot, 0.0f, 1.0e-6f, "BabyBeeModel root.yRot reset");

        // onExtractRenderState with null entity resets tag to 0.
        Mc264EntityPose.onExtractRenderState(null, ls);
        check(ls.marrow$entityId() == 0, "null entity clears render-state entityId");
    }

    private static final class DummyEntityModel
        extends net.minecraft.client.model.EntityModel<net.minecraft.client.renderer.entity.state.LivingEntityRenderState> {
        DummyEntityModel(net.minecraft.client.model.geom.ModelPart root) {
            super(root, id -> null);
        }
    }

    private static void testEntityPoseCodecTableAndModels() {
        Mc264EntityPose.reset();
        try {
            // Codec validation and clamping.
            byte[] pkt = new byte[LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES
                + 2 * LodBridgeCodec.MRHI_RES_ENTITY_POSE_ENTRY_BYTES];
            check(LodBridgeCodec.encodeEntityPoseHeader(pkt, 0, 0, 2) == 16, "pose hdr encodes 16");
            check(LodBridgeCodec.encodeEntityPoseHeader(pkt, 0, 0x80, 0) == -1, "reject unknown pose flag");
            check(LodBridgeCodec.encodeEntityPoseHeader(pkt, 0, 0, 65) == -1, "reject batch > 64");
            check(LodBridgeCodec.encodeEntityPoseEntry(pkt, 16, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f) == -1, "reject entityId 0");
            check(LodBridgeCodec.POSE_PART_ROOT == 6 && LodBridgeCodec.POSE_PART_COUNT == 7, "POSE_PART_ROOT/COUNT");
            check(LodBridgeCodec.encodeEntityPoseEntry(pkt, 16, 7, LodBridgeCodec.POSE_PART_ROOT, 0f, 1.5f, 0f, 0f, -0.25f, 0f) == 32, "accept part 6 (ROOT)");
            check(LodBridgeCodec.encodeEntityPoseEntry(pkt, 16, 7, 7, 0f, 0f, 0f, 0f, 0f, 0f) == -1, "reject part 7");
            check(LodBridgeCodec.encodeEntityPoseEntry(pkt, 16, 7, 0, Float.NaN, 0f, 0f, 0f, 0f, 0f) == -1, "reject NaN rot");
            check(LodBridgeCodec.encodeEntityPoseEntry(
                pkt, 16, 7, LodBridgeCodec.POSE_PART_HEAD, 0.25f, 99.0f, -0.5f, 0.125f, -9.0f, 0.0f) == 32,
                "encode pose entry 0");
            check(LodBridgeCodec.encodeEntityPoseEntry(
                pkt, 48, 7, LodBridgeCodec.POSE_PART_RIGHT_ARM, -1.0f, 0.0f, 0.2f, 0.0f, 0.0f, 0.25f) == 32,
                "encode pose entry 1");
            LodBridgeCodec.EntityPoseEntry dec = LodBridgeCodec.decodeEntityPoseEntry(pkt, 16);
            check(dec != null && dec.entityId() == 7 && dec.part() == LodBridgeCodec.POSE_PART_HEAD, "decode entry 0");
            checkNear(dec.rotY(), LodBridgeCodec.POSE_ROT_MAX_RAD, 1.0e-6f, "decode clamped rotY");
            checkNear(dec.posY(), -LodBridgeCodec.POSE_POS_MAX_BLOCKS, 1.0e-6f, "decode clamped posY");

            // Immediate sink dispatch via RenderpearlWorldBridge.
            try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
                Mc264EntityPose.installSink(bridge);
                bridge.enqueueResourceCommand(pkt);
                check(Mc264EntityPose.activeCount() == 1, "entityPoseSink applied 1 entity");
                Mc264EntityPose.detachSink(bridge);
            }

            // Malformed packet with FLAG_CLEAR must fail closed and leave existing pose intact.
            byte[] bad = pkt.clone();
            LodBridgeCodec.putIntLE(bad, 4, LodBridgeCodec.ENTITY_POSE_FLAG_CLEAR);
            LodBridgeCodec.putIntLE(bad, 48 + 8, Float.floatToRawIntBits(Float.POSITIVE_INFINITY));
            check(!Mc264EntityPose.applyResourcePacket(ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN)),
                "reject packet with Inf entry");
            check(Mc264EntityPose.activeCount() == 1, "rejected FLAG_CLEAR packet did not wipe table");
            bad = pkt.clone();
            LodBridgeCodec.putIntLE(bad, 12, 1); // non-zero reserved
            check(!Mc264EntityPose.applyResourcePacket(ByteBuffer.wrap(bad)), "reject non-zero reserved");
            check(!Mc264EntityPose.applyResourcePacket(ByteBuffer.wrap(pkt, 0, pkt.length - 1)), "reject truncated packet");

            // Additive accumulation and clamping across calls, plus all-zero no-op.
            check(Mc264EntityPose.addOffset(7, LodBridgeCodec.POSE_PART_HEAD, 0.5f, 1.0f, 0.0f, 0.0f, -1.0f, 0.5f),
                "additive head offset");
            check(Mc264EntityPose.addOffset(999, LodBridgeCodec.POSE_PART_HEAD, 0f, 0f, 0f, 0f, 0f, 0f),
                "all-zero offset is valid no-op");
            check(Mc264EntityPose.activeCount() == 1, "all-zero offset uses no slot");
            float[] out6 = new float[6];
            check(Mc264EntityPose.readOffset(7, LodBridgeCodec.POSE_PART_HEAD, out6), "read head offset");
            checkNear(out6[0], 0.75f, 1.0e-6f, "summed rotX");
            checkNear(out6[1], LodBridgeCodec.POSE_ROT_MAX_RAD, 1.0e-6f, "clamped summed rotY");
            checkNear(out6[2], -0.5f, 1.0e-6f, "summed rotZ");
            checkNear(out6[3], 0.125f, 1.0e-6f, "summed posX");
            checkNear(out6[4], -LodBridgeCodec.POSE_POS_MAX_BLOCKS, 1.0e-6f, "clamped summed posY");
            checkNear(out6[5], 0.5f, 1.0e-6f, "summed posZ");

            // Compile-only CP model checks (no Bootstrap/commons-lang3 required).
            net.minecraft.client.model.geom.ModelPart hHat = emptyPart(java.util.Map.of());
            net.minecraft.client.model.geom.ModelPart hHead = emptyPart(java.util.Map.of("hat", hHat));
            net.minecraft.client.model.geom.ModelPart hArm = emptyPart(java.util.Map.of());
            DummyEntityModel allayLike = new DummyEntityModel(emptyPart(java.util.Map.of(
                "root", emptyPart(java.util.Map.of(
                    "head", hHead,
                    "body", emptyPart(java.util.Map.of("right_arm", hArm)))))));
            Mc264EntityPose.applyToModelForEntity(allayLike, 7, false);
            checkNear(hHead.xRot, 0.75f, 1.0e-6f, "nested root head.xRot");
            checkNear(hHead.x, 0.125f * 16.0f, 1.0e-5f, "nested root head.x in model pixels");
            checkNear(hHat.xRot, 0.0f, 1.0e-6f, "hat child not double-offset");
            checkNear(hArm.xRot, -1.0f, 1.0e-6f, "body/right_arm.xRot");
            checkNear(hArm.z, 0.25f * 16.0f, 1.0e-5f, "body/right_arm.z in model pixels");

            // Winged model on a HumanoidRenderState (e.g. elytra layer) must NOT flap when waving an arm.
            net.minecraft.client.model.geom.ModelPart elytraWing = emptyPart(java.util.Map.of());
            DummyEntityModel wingOnHumanoid = new DummyEntityModel(emptyPart(java.util.Map.of("right_wing", elytraWing)));
            Mc264EntityPose.applyToModelForEntity(wingOnHumanoid, 7, true);
            checkNear(elytraWing.xRot, 0.0f, 1.0e-6f, "humanoid wing layer ignores RIGHT_ARM");

            // Parrot-like model (head, body, right_wing, left_leg) via EntityRenderStateAccess.
            net.minecraft.client.model.geom.ModelPart pHead = emptyPart(java.util.Map.of());
            net.minecraft.client.model.geom.ModelPart pWing = emptyPart(java.util.Map.of());
            net.minecraft.client.model.geom.ModelPart pLeg = emptyPart(java.util.Map.of());
            DummyEntityModel parrotLike = new DummyEntityModel(emptyPart(java.util.Map.of(
                "head", pHead,
                "body", emptyPart(java.util.Map.of()),
                "right_wing", pWing,
                "left_leg", pLeg)));
            check(Mc264EntityPose.addOffset(11, LodBridgeCodec.POSE_PART_HEAD, 0.2f, 0f, 0.3f, 0f, 0f, 0f), "parrot head");
            check(Mc264EntityPose.addOffset(11, LodBridgeCodec.POSE_PART_RIGHT_ARM, 0f, 0f, -0.4f, 0f, 0f, 0f), "parrot wing");
            check(Mc264EntityPose.addOffset(11, LodBridgeCodec.POSE_PART_LEFT_LEG, 0.1f, 0f, 0f, 0f, 0f, 0f), "parrot leg");
            TaggedState ps = new TaggedState();
            ps.marrow$setEntityId(11);
            Mc264EntityPose.onAfterSetupAnim(parrotLike, ps);
            checkNear(pHead.xRot, 0.2f, 1.0e-6f, "parrot head.xRot");
            checkNear(pHead.zRot, 0.3f, 1.0e-6f, "parrot head.zRot");
            checkNear(pWing.zRot, -0.4f, 1.0e-6f, "parrot right_wing.zRot");
            checkNear(pLeg.xRot, 0.1f, 1.0e-6f, "parrot left_leg.xRot");

            // Quadruped-like model (right_front_leg, left_hind_leg) via Model.root().
            net.minecraft.client.model.geom.ModelPart qFront = emptyPart(java.util.Map.of());
            net.minecraft.client.model.geom.ModelPart qHind = emptyPart(java.util.Map.of());
            DummyEntityModel quadLike = new DummyEntityModel(emptyPart(java.util.Map.of(
                "head", emptyPart(java.util.Map.of()),
                "body", emptyPart(java.util.Map.of()),
                "right_front_leg", qFront,
                "left_hind_leg", qHind)));
            Mc264EntityPose.onAfterSetupAnim(quadLike, ps);
            checkNear(qFront.zRot, -0.4f, 1.0e-6f, "quadruped right_front_leg mapped from RIGHT_ARM");
            checkNear(qHind.xRot, 0.1f, 1.0e-6f, "quadruped left_hind_leg mapped from LEFT_LEG");

            // Compile-only CP POSE_PART_ROOT check on nested "root" and bee-like (root -> bone -> body) hierarchies.
            check(Mc264EntityPose.addOffset(19, LodBridgeCodec.POSE_PART_ROOT, 0.1f, 1.5f, -0.2f, 0.0f, -0.25f, 0.5f),
                "add root offset 19");
            check(!Mc264EntityPose.addOffset(19, LodBridgeCodec.POSE_PART_COUNT, 0.1f, 0f, 0f, 0f, 0f, 0f),
                "reject addOffset part == POSE_PART_COUNT");
            net.minecraft.client.model.geom.ModelPart innerRoot = emptyPart(java.util.Map.of(
                "head", emptyPart(java.util.Map.of())));
            DummyEntityModel nestedRootModel = new DummyEntityModel(emptyPart(java.util.Map.of("root", innerRoot)));
            Mc264EntityPose.applyToModelForEntity(nestedRootModel, 19, false);
            checkNear(nestedRootModel.root().yRot, 1.5f, 1.0e-6f, "nested model.root().yRot");
            checkNear(nestedRootModel.root().y, -4.0f, 1.0e-5f, "nested model.root().y in model pixels");
            checkNear(innerRoot.yRot, 0.0f, 1.0e-6f, "nested child root not double-offset");
            nestedRootModel.resetPose();
            checkNear(nestedRootModel.root().yRot, 0.0f, 1.0e-6f, "resetPose clears model.root().yRot");
            checkNear(nestedRootModel.root().y, 0.0f, 1.0e-6f, "resetPose clears model.root().y");

            net.minecraft.client.model.geom.ModelPart bBody = emptyPart(java.util.Map.of());
            net.minecraft.client.model.geom.ModelPart bBone = emptyPart(java.util.Map.of("body", bBody));
            DummyEntityModel beeLike = new DummyEntityModel(emptyPart(java.util.Map.of("bone", bBone)));
            Mc264EntityPose.applyToModelForEntity(beeLike, 19, false);
            checkNear(beeLike.root().xRot, 0.1f, 1.0e-6f, "bee-like root.xRot");
            checkNear(beeLike.root().zRot, -0.2f, 1.0e-6f, "bee-like root.zRot");
            checkNear(beeLike.root().z, 8.0f, 1.0e-5f, "bee-like root.z in model pixels");
            checkNear(bBone.yRot, 0.0f, 1.0e-6f, "bee-like bone local unchanged");
            checkNear(bBody.yRot, 0.0f, 1.0e-6f, "bee-like body local unchanged");
            beeLike.resetPose();
            checkNear(beeLike.root().z, 0.0f, 1.0e-6f, "bee-like resetPose clears root.z");

            // Packet with part 7 and FLAG_CLEAR fails closed without wiping table.
            byte[] badPart = new byte[LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES
                + LodBridgeCodec.MRHI_RES_ENTITY_POSE_ENTRY_BYTES];
            LodBridgeCodec.encodeEntityPoseHeader(badPart, 0, LodBridgeCodec.ENTITY_POSE_FLAG_CLEAR, 1);
            LodBridgeCodec.putIntLE(badPart, 16, 19);
            LodBridgeCodec.putIntLE(badPart, 20, LodBridgeCodec.POSE_PART_COUNT);
            int beforeBadPart = Mc264EntityPose.activeCount();
            check(!Mc264EntityPose.applyResourcePacket(ByteBuffer.wrap(badPart)), "reject packet with part 7");
            check(Mc264EntityPose.activeCount() == beforeBadPart, "rejected part 7 packet kept table");

            if (hasModelRuntimeDeps()) {
                testRealVanillaModels();
            } else {
                System.out.println("[Mc264CameraOpsTest] SKIP real HumanoidModel/QuadrupedModel/ParrotModel/BeeModel (compile-only MARROW_MC264_CP)");
            }

            // FLAG_CLEAR packet wipes table.
            byte[] clr = new byte[LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES];
            LodBridgeCodec.encodeEntityPoseHeader(clr, 0, LodBridgeCodec.ENTITY_POSE_FLAG_CLEAR, 0);
            check(Mc264EntityPose.applyResourcePacket(ByteBuffer.wrap(clr)), "apply FLAG_CLEAR");
            check(Mc264EntityPose.activeCount() == 0, "FLAG_CLEAR empties table");

            // 256-entity cap (including negative entity IDs) and O(activeCount) clearFrame().
            for (int i = 1; i <= Mc264EntityPose.MAX_ENTITIES; i++) {
                int id = (i == 1) ? -42 : i;
                check(Mc264EntityPose.addOffset(id, LodBridgeCodec.POSE_PART_BODY, 0.05f, 0f, 0f, 0f, 0f, 0f),
                    "insert entity " + i);
            }
            check(Mc264EntityPose.activeCount() == Mc264EntityPose.MAX_ENTITIES, "activeCount == 256");
            check(!Mc264EntityPose.addOffset(99999, LodBridgeCodec.POSE_PART_BODY, 0.05f, 0f, 0f, 0f, 0f, 0f),
                "reject 257th entity");
            check(Mc264EntityPose.addOffset(-42, LodBridgeCodec.POSE_PART_HEAD, 0.1f, 0f, 0f, 0f, 0f, 0f),
                "existing entity still accepts updates when full");
            Mc264EntityPose.clearFrame();
            check(Mc264EntityPose.activeCount() == 0, "clearFrame empties table");
            check(!Mc264EntityPose.readOffset(-42, LodBridgeCodec.POSE_PART_HEAD, out6), "cleared slot not found");
            check(Mc264EntityPose.addOffset(99999, LodBridgeCodec.POSE_PART_BODY, 0.05f, 0f, 0f, 0f, 0f, 0f),
                "insert succeeds after clearFrame");
        } finally {
            Mc264EntityPose.reset();
        }
    }

    public static void main(String[] args) {
        testCodecs();
        testProjectionAndCullFov();
        testSmoothCameraSaveRestoreAndSink();
        testEntityPoseCodecTableAndModels();
        System.out.println("[Mc264CameraOpsTest] PASS (" + checks + " checks)");
    }
}
