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

    private static final class RecordingVertexConsumer implements com.mojang.blaze3d.vertex.VertexConsumer {
        final java.util.ArrayList<float[]> verts = new java.util.ArrayList<>();

        @Override
        public void addVertex(
            float x, float y, float z, int color, float u, float v,
            int overlay, int light, float nx, float ny, float nz
        ) {
            verts.add(new float[] { x, y, z, u, v, nx, ny, nz });
        }

        @Override public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x, float y, float z) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int argb) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv3(float u, float v) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float w) { return this; }
    }

    private static boolean hasMatchingVertex(java.util.List<float[]> list, float[] want, float eps) {
        for (float[] g : list) {
            boolean ok = true;
            for (int i = 0; i < 8; i++) {
                if (Math.abs(g[i] - want[i]) > eps) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return true;
            }
        }
        return false;
    }

    private static void testBannerClothCodecTableAndGeometry() {
        Mc264BannerCloth.reset();
        try {
            check(Mc264BannerCloth.activeCount() == 0 && !Mc264BannerCloth.hasCullEntries(), "banner cloth starts idle");
            check(Mc264BannerCloth.cullMargin(0, 0, 0) == 0.0, "idle cullMargin is 0");

            float[] r0 = new float[Mc264BannerCloth.ROW_FLOATS];
            r0[0] = -4.0f;
            r0[1] = 4.0f;
            r0[2] = 1.5f;
            r0[3] = -0.25f;
            r0[4] = 0.5f;
            r0[39] = 0.125f;
            float[] rZero = new float[Mc264BannerCloth.ROW_FLOATS];

            byte[] pkt = new byte[LodBridgeCodec.MRHI_RES_BANNER_CLOTH_HDR_BYTES
                + 2 * LodBridgeCodec.MRHI_RES_BANNER_CLOTH_ENTRY_BYTES];
            check(LodBridgeCodec.encodeBannerClothHeader(pkt, 0, 0, 2) == 16, "banner hdr encodes 16");
            check(LodBridgeCodec.encodeBannerClothHeader(pkt, 0, 2, 0) == -1, "reject bad banner flag");
            check(LodBridgeCodec.encodeBannerClothHeader(pkt, 0, 0, 13) == -1, "reject banner batch > 12");
            check(LodBridgeCodec.encodeBannerClothEntry(pkt, 16, 0, 0, 0, r0) == 172, "encode (0,0,0)");
            check(LodBridgeCodec.encodeBannerClothEntry(pkt, 188, Integer.MIN_VALUE, -64, Integer.MAX_VALUE, rZero) == 172,
                "encode extreme i32 coords");

            float[] badRows = rZero.clone();
            badRows[7] = 4.0001f;
            check(LodBridgeCodec.encodeBannerClothEntry(pkt, 16, 1, 2, 3, badRows) == -1, "reject > 4.0");
            badRows[7] = Float.NaN;
            check(LodBridgeCodec.encodeBannerClothEntry(pkt, 16, 1, 2, 3, badRows) == -1, "reject NaN");
            badRows[7] = Float.NEGATIVE_INFINITY;
            check(LodBridgeCodec.encodeBannerClothEntry(pkt, 16, 1, 2, 3, badRows) == -1, "reject -Inf");

            // Immediate sink dispatch via RenderpearlWorldBridge.
            try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
                Mc264BannerCloth.installSink(bridge);
                bridge.enqueueResourceCommand(pkt);
                check(Mc264BannerCloth.activeCount() == 2, "bannerClothSink applied 2 banners");
                Mc264BannerCloth.detachSink(bridge);
            }

            float[] out40 = new float[40];
            check(Mc264BannerCloth.readCloth(0, 0, 0, out40), "read (0,0,0)");
            checkNear(out40[0], -4.0f, 1.0e-6f, "read (0,0,0) right");
            checkNear(out40[39], 0.125f, 1.0e-6f, "read (0,0,0) last");
            check(Mc264BannerCloth.readCloth(Integer.MIN_VALUE, -64, Integer.MAX_VALUE, out40),
                "read extreme i32 coords");

            // Malformed packet with FLAG_CLEAR must fail closed without clearing active entries.
            byte[] badPkt = pkt.clone();
            LodBridgeCodec.encodeBannerClothHeader(badPkt, 0, LodBridgeCodec.BANNER_CLOTH_FLAG_CLEAR, 2);
            ByteBuffer.wrap(badPkt).order(ByteOrder.LITTLE_ENDIAN).putFloat(188 + 12 + 39 * 4, -4.5f);
            check(!Mc264BannerCloth.applyResourcePacket(ByteBuffer.wrap(badPkt)), "reject out-of-range FLAG_CLEAR");
            check(Mc264BannerCloth.activeCount() == 2, "rejected FLAG_CLEAR kept table");
            ByteBuffer.wrap(badPkt).order(ByteOrder.LITTLE_ENDIAN).putInt(12, 1);
            check(!Mc264BannerCloth.applyResourcePacket(ByteBuffer.wrap(badPkt)), "reject non-zero reserved");
            check(!Mc264BannerCloth.applyResourcePacket(ByteBuffer.wrap(pkt, 0, pkt.length - 1)), "reject truncated");

            // Overwrite with all-zero wins on the same (x, y, z).
            check(Mc264BannerCloth.setCloth(0, 0, 0, rZero), "overwrite (0,0,0) with zero");
            check(Mc264BannerCloth.activeCount() == 2, "overwrite keeps count 2");
            check(Mc264BannerCloth.readCloth(0, 0, 0, out40) && out40[0] == 0.0f, "overwrite took effect");

            // 1-frame prevCull window bridges GameRenderer.extract -> GameRenderer.render.
            float[] rWind = new float[40];
            rWind[35 + 2] = 2.5f; // row 7 out = 2.5 blocks
            check(Mc264BannerCloth.setCloth(10, 64, 10, rWind), "set windy banner");
            checkNear((float) Mc264BannerCloth.cullMargin(10, 64, 10), 2.5f, 1.0e-5f, "active cullMargin == 2.5");
            Mc264BannerCloth.clearFrame();
            check(Mc264BannerCloth.activeCount() == 0, "clearFrame clears activeCount");
            check(Mc264BannerCloth.hasCullEntries(), "prevCull retained for next extract");
            checkNear((float) Mc264BannerCloth.cullMargin(10, 64, 10), 2.5f, 1.0e-5f, "prevCull margin == 2.5");
            Mc264BannerCloth.clearFrame();
            check(!Mc264BannerCloth.hasCullEntries(), "second idle clearFrame drops prevCull");
            check(Mc264BannerCloth.cullMargin(10, 64, 10) == 0.0, "cullMargin returns to 0");

            // FLAG_CLEAR wipes both active and prevCull immediately.
            check(Mc264BannerCloth.setCloth(10, 64, 10, rWind), "set windy again");
            Mc264BannerCloth.clearFrame();
            check(Mc264BannerCloth.setCloth(11, 64, 10, rWind), "set second windy");
            byte[] clr = new byte[16];
            LodBridgeCodec.encodeBannerClothHeader(clr, 0, LodBridgeCodec.BANNER_CLOTH_FLAG_CLEAR, 0);
            check(Mc264BannerCloth.applyResourcePacket(ByteBuffer.wrap(clr)), "apply FLAG_CLEAR");
            check(Mc264BannerCloth.activeCount() == 0 && !Mc264BannerCloth.hasCullEntries(),
                "FLAG_CLEAR clears active and prevCull");

            // 256 cap; 257th distinct rejected, overwrite of existing still succeeds.
            for (int i = 0; i < Mc264BannerCloth.MAX_BANNERS; i++) {
                check(Mc264BannerCloth.setCloth(i, 64, 0, rZero), "insert banner " + i);
            }
            check(Mc264BannerCloth.activeCount() == 256, "activeCount == 256");
            check(!Mc264BannerCloth.setCloth(9999, 64, 0, rZero), "reject 257th distinct banner");
            check(Mc264BannerCloth.setCloth(0, 64, 0, rWind), "overwrite existing when full");
            Mc264BannerCloth.reset();
            check(Mc264BannerCloth.activeCount() == 0 && !Mc264BannerCloth.hasCullEntries(), "reset clears all");

            if (!hasModelRuntimeDeps()) {
                System.out.println("[Mc264CameraOpsTest] SKIP real ModelPart.Cube/BannerFlagModel geometry (compile-only MARROW_MC264_CP)");
                return;
            }

            // Geometry parity: all-zero ShapedClothCube matches every corner vertex/UV/normal of vanilla 20x40x1 Cube.
            check(Mc264BannerCloth.setCloth(1, 64, 1, rZero), "set zero geometry banner");
            Mc264BannerCloth.ShapedClothCube zeroCube = Mc264BannerCloth.cubeForPos(1, 64, 1);
            check(zeroCube != null, "zeroCube exists");
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
            RecordingVertexConsumer gotZero = new RecordingVertexConsumer();
            zeroCube.compile(ps.last(), gotZero, 0xF000F0, 0, -1);
            check(gotZero.verts.size() == Mc264BannerCloth.QUADS_PER_BANNER * 4, "88 quads = 352 vertices");

            net.minecraft.client.model.geom.ModelPart.Cube vanillaCube =
                new net.minecraft.client.model.geom.ModelPart.Cube(
                    0, 0, -10.0f, 0.0f, -2.0f, 20.0f, 40.0f, 1.0f,
                    0.0f, 0.0f, 0.0f, false, 64.0f, 64.0f,
                    java.util.EnumSet.allOf(net.minecraft.core.Direction.class));
            RecordingVertexConsumer wantVanilla = new RecordingVertexConsumer();
            vanillaCube.compile(ps.last(), wantVanilla, 0xF000F0, 0, -1);
            check(wantVanilla.verts.size() == 24, "vanilla cube has 24 vertices");
            for (int i = 0; i < wantVanilla.verts.size(); i++) {
                float[] w = wantVanilla.verts.get(i);
                check(hasMatchingVertex(gotZero.verts, w, 1.0e-5f),
                    "all-zero cloth matches vanilla corner #" + i + " " + java.util.Arrays.toString(w));
            }
            // Verify every quad of all-zero cloth has CCW outward winding matching its emitted normal.
            for (int q = 0; q < gotZero.verts.size(); q += 4) {
                float[] p0 = gotZero.verts.get(q);
                float[] p1 = gotZero.verts.get(q + 1);
                float[] p2 = gotZero.verts.get(q + 2);
                float[] p3 = gotZero.verts.get(q + 3);
                float d0x = p2[0] - p0[0], d0y = p2[1] - p0[1], d0z = p2[2] - p0[2];
                float d1x = p3[0] - p1[0], d1y = p3[1] - p1[1], d1z = p3[2] - p1[2];
                float cx = d0y * d1z - d0z * d1y;
                float cy = d0z * d1x - d0x * d1z;
                float cz = d0x * d1y - d0y * d1x;
                float dot = cx * p0[5] + cy * p0[6] + cz * p0[7];
                check(dot > 0.0f, "quad " + (q / 4) + " winding matches outward normal");
            }

            // World-space axis signs under BannerRenderer's SOUTH-facing transform:
            // translate(0.5, 0, 0.5), scale(2/3, -2/3, -2/3), standing flag offset (0, -44/16, 0).
            float[] rShift = new float[40];
            for (int r = 0; r < 8; r++) {
                rShift[r * 5] = 1.0f;     // right = +1 block -> +X
                rShift[r * 5 + 1] = 0.5f; // up = +0.5 block -> +Y
                rShift[r * 5 + 2] = 1.25f; // out = +1.25 block -> +Z
            }
            float[] rCurl = new float[40];
            for (int r = 0; r < 8; r++) {
                rCurl[r * 5 + 4] = 0.5f; // curl = +0.5 block forward at both ends
            }
            check(Mc264BannerCloth.setCloth(2, 64, 1, rShift), "set shifted banner A");
            check(Mc264BannerCloth.setCloth(3, 64, 1, rCurl), "set curled banner B");

            // Deferred SubmitNodeCollector isolation: acquire both cubes before compiling in reverse order.
            Mc264BannerCloth.ShapedClothCube cubeA = Mc264BannerCloth.cubeForPos(2, 64, 1);
            Mc264BannerCloth.ShapedClothCube cubeB = Mc264BannerCloth.cubeForPos(3, 64, 1);
            check(cubeA != cubeB, "distinct banners get distinct pooled cubes");

            com.mojang.blaze3d.vertex.PoseStack worldPs = new com.mojang.blaze3d.vertex.PoseStack();
            worldPs.translate(0.5f, 0.0f, 0.5f);
            worldPs.scale(0.6666667f, -0.6666667f, -0.6666667f);
            worldPs.translate(0.0f, -44.0f / 16.0f, 0.0f);

            RecordingVertexConsumer gotB = new RecordingVertexConsumer();
            cubeB.compile(worldPs.last(), gotB, 0xF000F0, 0, -1);
            RecordingVertexConsumer gotA = new RecordingVertexConsumer();
            cubeA.compile(worldPs.last(), gotA, 0xF000F0, 0, -1);

            // Check bottom-center front vertex (u = 11/64, v = 41/64) of banner A:
            // rest is (0.5, 4/24, 0.5 + 2/24); shifted by (+1.0, +0.5, +1.25).
            float[] aBotMid = null;
            for (float[] v : gotA.verts) {
                if (Math.abs(v[3] - 11.0f / 64.0f) < 1.0e-5f && Math.abs(v[4] - 41.0f / 64.0f) < 1.0e-5f) {
                    aBotMid = v;
                    break;
                }
            }
            check(aBotMid != null, "found banner A bottom-center front vertex");
            checkNear(aBotMid[0], 1.5f, 1.0e-4f, "right=+1 moves +1 in world X");
            checkNear(aBotMid[1], 4.0f / 24.0f + 0.5f, 1.0e-4f, "up=+0.5 moves +0.5 in world Y");
            checkNear(aBotMid[2], 0.5f + 2.0f / 24.0f + 1.25f, 1.0e-4f, "out=+1.25 moves +1.25 in world Z");

            // Check banner B curl: bottom-left (u=1/64) and bottom-right (u=21/64) are ~0.5 forward of middle (u=11/64).
            float bMidZ = Float.NaN, bLeftZ = Float.NaN, bRightZ = Float.NaN;
            for (float[] v : gotB.verts) {
                if (Math.abs(v[4] - 41.0f / 64.0f) < 1.0e-5f) {
                    if (Math.abs(v[3] - 11.0f / 64.0f) < 1.0e-5f) bMidZ = v[2];
                    if (Math.abs(v[3] - 1.0f / 64.0f) < 1.0e-5f && v[7] > 0.0f) bLeftZ = v[2];
                    if (Math.abs(v[3] - 21.0f / 64.0f) < 1.0e-5f && v[7] > 0.0f) bRightZ = v[2];
                }
            }
            checkNear(bMidZ, 0.5f + 2.0f / 24.0f, 1.0e-4f, "curl leaves middle at rest Z");
            check(bLeftZ > bMidZ + 0.45f && bRightZ > bMidZ + 0.45f,
                "curl=+0.5 bends both ends forward: left=" + bLeftZ + " right=" + bRightZ + " mid=" + bMidZ);

            // Extreme deformation stays strictly inside the widened EntityCullBridge AABB.
            float[] rExt = new float[40];
            for (int r = 0; r < 8; r++) {
                rExt[r * 5] = 4.0f;
                rExt[r * 5 + 1] = -4.0f;
                rExt[r * 5 + 2] = 4.0f;
                rExt[r * 5 + 3] = 1.2f;
                rExt[r * 5 + 4] = 4.0f;
            }
            check(Mc264BannerCloth.setCloth(4, 64, 1, rExt), "set extreme banner");
            double pad = Mc264BannerCloth.cullMargin(4, 64, 1);
            RecordingVertexConsumer gotExt = new RecordingVertexConsumer();
            com.mojang.blaze3d.vertex.PoseStack wallPs = new com.mojang.blaze3d.vertex.PoseStack();
            wallPs.translate(0.5f, 0.0f, 0.5f);
            wallPs.scale(0.6666667f, -0.6666667f, -0.6666667f);
            wallPs.translate(0.0f, -20.5f / 16.0f, 10.5f / 16.0f);
            Mc264BannerCloth.cubeForPos(4, 64, 1).compile(wallPs.last(), gotExt, 0xF000F0, 0, -1);
            for (float[] v : gotExt.verts) {
                check(v[0] >= -1.0 - pad && v[0] <= 2.0 + pad
                        && v[1] >= -1.0 - pad && v[1] <= 2.5 + pad
                        && v[2] >= -1.0 - pad && v[2] <= 2.0 + pad,
                    "extreme wall vertex inside widened cull box: " + java.util.Arrays.toString(v) + " pad=" + pad);
            }

            // Real BannerFlagModel / BannerRenderState selection (standing + wall, xRot suppressed).
            try {
                net.minecraft.client.model.object.banner.BannerFlagModel vanillaStanding =
                    new net.minecraft.client.model.object.banner.BannerFlagModel(
                        net.minecraft.client.model.object.banner.BannerFlagModel.createFlagLayer(true).bakeRoot());
                net.minecraft.client.renderer.blockentity.state.BannerRenderState st =
                    new net.minecraft.client.renderer.blockentity.state.BannerRenderState();
                st.blockPos = new net.minecraft.core.BlockPos(999, 64, 999);
                check(Mc264BannerCloth.selectFlagModel(vanillaStanding, st) == vanillaStanding,
                    "unshaped banner returns vanilla flag model");
                st.blockPos = new net.minecraft.core.BlockPos(2, 64, 1);
                st.attachmentType = net.minecraft.world.level.block.BannerBlock.AttachmentType.GROUND;
                net.minecraft.client.model.object.banner.BannerFlagModel selStand =
                    Mc264BannerCloth.selectFlagModel(vanillaStanding, st);
                check(selStand != vanillaStanding, "shaped standing banner returns pooled model");
                selStand.setupAnim(0.5f);
                net.minecraft.client.model.geom.ModelPart sf = selStand.root().getChild("flag");
                checkNear(sf.xRot, 0.0f, 1.0e-6f, "shaped standing setupAnim keeps xRot=0");
                checkNear(sf.y, -44.0f, 1.0e-6f, "shaped standing y=-44");
                checkNear(sf.z, 0.0f, 1.0e-6f, "shaped standing z=0");

                st.attachmentType = net.minecraft.world.level.block.BannerBlock.AttachmentType.WALL;
                net.minecraft.client.model.object.banner.BannerFlagModel selWall =
                    Mc264BannerCloth.selectFlagModel(vanillaStanding, st);
                selWall.setupAnim(0.5f);
                net.minecraft.client.model.geom.ModelPart wf = selWall.root().getChild("flag");
                checkNear(wf.xRot, 0.0f, 1.0e-6f, "shaped wall setupAnim keeps xRot=0");
                checkNear(wf.y, -20.5f, 1.0e-6f, "shaped wall y=-20.5");
                checkNear(wf.z, 10.5f, 1.0e-6f, "shaped wall z=10.5");
            } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
                System.out.println("[Mc264CameraOpsTest] SKIP real BannerFlagModel (compile-only MARROW_MC264_CP): " + e);
            }
        } finally {
            Mc264BannerCloth.reset();
        }
    }

    private static void testBlockEntityPoseCodecTableAndSubmit() {
        Mc264BlockEntityPose.reset();
        try {
            check(Mc264BlockEntityPose.activeCount() == 0 && !Mc264BlockEntityPose.hasCullEntries(),
                "be pose starts idle");
            check(Mc264BlockEntityPose.cullMargin(0, 0, 0, 0) == 0.0, "idle be pose cullMargin is 0");

            // 2-entry packet: (0, 0, 0, 0) with slightly unnormalized 90-deg +Z quat, and extreme coords in dim -1.
            float s = (float) Math.sqrt(0.5);
            byte[] pkt = new byte[16 + 2 * 56];
            check(LodBridgeCodec.encodeBlockEntityPoseHeader(pkt, 0, 0, 2) == 16, "be pose hdr encodes 16");
            check(LodBridgeCodec.encodeBlockEntityPoseHeader(pkt, 0, 2, 0) == -1, "reject bad be pose flag");
            check(LodBridgeCodec.encodeBlockEntityPoseHeader(pkt, 0, 0, 33) == -1, "reject be pose batch > 32");
            check(LodBridgeCodec.encodeBlockEntityPoseEntry(
                pkt, 16, 0, 0, 0, 0, 0.5f, 1.0f, 0.5f, 0.0f, 0.0f, s * 1.0002f, s * 1.0002f, 2.0f, -1.0f, 0.5f) == 56,
                "encode (0,0,0,0)");
            check(LodBridgeCodec.encodeBlockEntityPoseEntry(
                pkt, 72, -1, Integer.MIN_VALUE, -64, Integer.MAX_VALUE,
                -16.0f, 16.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f, 16.0f, -16.0f, 0.0f) == 56,
                "encode extreme i32 coords");

            // Immediate sink dispatch via RenderpearlWorldBridge.
            try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
                Mc264BlockEntityPose.installSink(bridge);
                bridge.enqueueResourceCommand(pkt);
                check(Mc264BlockEntityPose.activeCount() == 2, "blockEntityPoseSink applied 2 entries");
                Mc264BlockEntityPose.detachSink(bridge);
            }

            float[] out10 = new float[10];
            check(Mc264BlockEntityPose.readPose(0, 0, 0, 0, out10), "read (0,0,0,0)");
            double qLenSq = (double) out10[3] * out10[3] + (double) out10[4] * out10[4]
                + (double) out10[5] * out10[5] + (double) out10[6] * out10[6];
            checkNear((float) qLenSq, 1.0f, 1.0e-6f, "stored quat is normalized");
            check(Mc264BlockEntityPose.readPose(-1, Integer.MIN_VALUE, -64, Integer.MAX_VALUE, out10),
                "read extreme i32 coords");
            check(!Mc264BlockEntityPose.readPose(0, Integer.MIN_VALUE, -64, Integer.MAX_VALUE, out10),
                "dim mismatch does not match");

            // Malformed packet with FLAG_CLEAR must fail closed without wiping active entries.
            byte[] badPkt = pkt.clone();
            LodBridgeCodec.encodeBlockEntityPoseHeader(badPkt, 0, LodBridgeCodec.BE_POSE_FLAG_CLEAR, 2);
            ByteBuffer.wrap(badPkt).order(ByteOrder.LITTLE_ENDIAN).putFloat(72 + 40, 2.0f);
            check(!Mc264BlockEntityPose.applyResourcePacket(ByteBuffer.wrap(badPkt)), "reject non-unit FLAG_CLEAR");
            check(Mc264BlockEntityPose.activeCount() == 2, "rejected FLAG_CLEAR kept table");

            // requireLevel=true with null Minecraft honors FLAG_CLEAR and skips inserting entries.
            byte[] clrPkt = pkt.clone();
            LodBridgeCodec.encodeBlockEntityPoseHeader(clrPkt, 0, LodBridgeCodec.BE_POSE_FLAG_CLEAR, 2);
            check(Mc264BlockEntityPose.applyResourcePacket(ByteBuffer.wrap(clrPkt), null, true),
                "requireLevel null mc accepts valid packet");
            check(Mc264BlockEntityPose.activeCount() == 0, "requireLevel null mc cleared and skipped inserts");

            // Cull margin checks: identity = 0 even with large pivot, pure offset = max axis, 180-deg flip covers box.
            checkNear(Mc264BlockEntityPose.computeCullPad(0.5f, 16.0f, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f),
                0.0f, 0.0f, "identity cull pad is 0");
            checkNear(Mc264BlockEntityPose.computeCullPad(0.5f, 1.0f, 0.5f, 0f, 0f, 0f, -5.0f, 2.0f, 3.0f),
                5.0f, 1.0e-6f, "translation cull pad matches max axis");
            float flipPad = Mc264BlockEntityPose.computeCullPad(0.5f, 16.0f, 0.5f, 0f, 0f, 1f, 0f, 0f, 0f);
            check(flipPad >= 34.0f, "180-deg flip around y=16 covers displaced box: " + flipPad);

            // 1-frame prevCull window across clearFrame(), cleared on second clearFrame() or reset().
            check(Mc264BlockEntityPose.setPose(0, 4, 64, -8, 0.5f, 1.0f, 0.5f, 0f, 0f, 0f, 1f, 3.0f, 0f, 0f),
                "setPose for cull test");
            checkNear((float) Mc264BlockEntityPose.cullMargin(0, 4, 64, -8), 3.0f, 1.0e-6f, "active cullMargin");
            check(Mc264BlockEntityPose.cullMargin(1, 4, 64, -8) == 0.0, "other dim cullMargin is 0");
            Mc264BlockEntityPose.clearFrame();
            check(Mc264BlockEntityPose.activeCount() == 0, "clearFrame clears activeCount");
            check(Mc264BlockEntityPose.hasCullEntries(), "clearFrame retains 1-frame prevCull");
            checkNear((float) Mc264BlockEntityPose.cullMargin(0, 4, 64, -8), 3.0f, 1.0e-6f, "prevCull margin");
            Mc264BlockEntityPose.clearFrame();
            check(!Mc264BlockEntityPose.hasCullEntries(), "second clearFrame drops prevCull");
            check(Mc264BlockEntityPose.cullMargin(0, 4, 64, -8) == 0.0, "prevCull cleared");

            // 256 cap + later-write-wins overwrite when full.
            for (int i = 0; i < Mc264BlockEntityPose.MAX_POSES; i++) {
                check(Mc264BlockEntityPose.setPose(0, i, 64, 0, 0.5f, 0.5f, 0.5f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
                    "fill slot " + i);
            }
            check(!Mc264BlockEntityPose.setPose(0, 256, 64, 0, 0.5f, 0.5f, 0.5f, 0f, 0f, 0f, 1f, 0f, 0f, 0f),
                "reject 257th distinct be pose");
            check(Mc264BlockEntityPose.setPose(0, 0, 64, 0, 0.5f, 1.0f, 0.5f, 0f, 0f, s, s, 2.0f, -1.0f, 0.5f),
                "overwrite existing slot at cap");
            check(Mc264BlockEntityPose.readPose(0, 0, 0, 0, out10) == false, "no phantom (0,0,0,0)");
            check(Mc264BlockEntityPose.readPose(0, 0, 64, 0, out10) && out10[7] == 2.0f, "overwrite persisted");

            // Real PoseStack + BlockEntityRenderState transform and try/finally popPose check.
            try {
                Mc264BlockEntityPose.reset();
                Mc264BlockEntityPose.setActiveDim(0);
                // 90 deg around +Z about pivot (0.5, 1.0, 0.5) plus pos_off (2.0, -1.0, 0.5).
                // For local v = (0.5, 0.0, 0.5): v - pivot = (0, -1, 0); R_z(90)*(0,-1,0) = (1, 0, 0);
                // v' = (2, -1, 0.5) + (0.5, 1, 0.5) + (1, 0, 0) = (3.5, 0.0, 1.0).
                check(Mc264BlockEntityPose.setPose(
                    0, 10, 64, -3, 0.5f, 1.0f, 0.5f, 0f, 0f, s * 1.0002f, s * 1.0002f, 2.0f, -1.0f, 0.5f),
                    "setPose for submitWithPose");
                net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState st =
                    new net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState();
                st.blockPos = new net.minecraft.core.BlockPos(10, 64, -3);
                com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
                ps.translate(10.0f, 20.0f, 30.0f);
                org.joml.Matrix4f before = new org.joml.Matrix4f(ps.last().pose());
                org.joml.Vector3f captured = new org.joml.Vector3f();
                boolean[] shouldThrow = { false };
                net.minecraft.client.renderer.blockentity.BlockEntityRenderer<
                    net.minecraft.world.level.block.entity.BlockEntity,
                    net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState> fake =
                    new net.minecraft.client.renderer.blockentity.BlockEntityRenderer<>() {
                        @Override
                        public net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState createRenderState() {
                            return new net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState();
                        }

                        @Override
                        public void submit(
                            net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState state,
                            com.mojang.blaze3d.vertex.PoseStack stack,
                            net.minecraft.client.renderer.SubmitNodeCollector collector,
                            net.minecraft.client.renderer.state.level.CameraRenderState cam
                        ) {
                            stack.last().pose().transformPosition(0.5f, 0.0f, 0.5f, captured);
                            if (shouldThrow[0]) {
                                throw new IllegalStateException("boom");
                            }
                        }
                    };

                Mc264BlockEntityPose.submitWithPose(fake, st, ps, null, null);
                checkNear(captured.x, 13.5f, 1.0e-4f, "submitWithPose x");
                checkNear(captured.y, 20.0f, 1.0e-4f, "submitWithPose y");
                checkNear(captured.z, 31.0f, 1.0e-4f, "submitWithPose z");
                check(ps.isEmpty() && ps.last().pose().equals(before, 1.0e-6f),
                    "PoseStack restored after normal submit");

                // Exception inside renderer.submit still pops PoseStack and propagates.
                shouldThrow[0] = true;
                boolean caught = false;
                try {
                    Mc264BlockEntityPose.submitWithPose(fake, st, ps, null, null);
                } catch (IllegalStateException expected) {
                    caught = "boom".equals(expected.getMessage());
                }
                check(caught, "submitWithPose propagates exception");
                check(ps.isEmpty() && ps.last().pose().equals(before, 1.0e-6f),
                    "PoseStack restored after throwing submit");

                // Wrong activeDim leaves PoseStack untouched.
                shouldThrow[0] = false;
                Mc264BlockEntityPose.setActiveDim(-1);
                Mc264BlockEntityPose.submitWithPose(fake, st, ps, null, null);
                checkNear(captured.x, 10.5f, 1.0e-6f, "wrong dim untouched x");
                checkNear(captured.y, 20.0f, 1.0e-6f, "wrong dim untouched y");
                checkNear(captured.z, 30.5f, 1.0e-6f, "wrong dim untouched z");
            } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
                System.out.println("[Mc264CameraOpsTest] SKIP real BlockEntityRenderState (compile-only MARROW_MC264_CP): " + e);
            }
        } finally {
            Mc264BlockEntityPose.reset();
        }
    }
    public static void main(String[] args) {
        testCodecs();
        testProjectionAndCullFov();
        testSmoothCameraSaveRestoreAndSink();
        testEntityPoseCodecTableAndModels();
        testBannerClothCodecTableAndGeometry();
        testBlockEntityPoseCodecTableAndSubmit();
        System.out.println("[Mc264CameraOpsTest] PASS (" + checks + " checks)");
    }
}
