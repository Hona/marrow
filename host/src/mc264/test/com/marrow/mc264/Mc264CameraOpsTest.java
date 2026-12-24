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

    public static void main(String[] args) {
        testCodecs();
        testProjectionAndCullFov();
        testSmoothCameraSaveRestoreAndSink();
        System.out.println("[Mc264CameraOpsTest] PASS (" + checks + " checks)");
    }
}
