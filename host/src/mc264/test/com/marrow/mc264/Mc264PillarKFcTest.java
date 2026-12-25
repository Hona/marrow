package com.marrow.mc264;

import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraExtSpec;
import com.marrow.hostcore.LodBridgeCodec.CameraStateSnapshot;
import com.marrow.hostcore.LodBridgeCodec.DetachedCameraSpec;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.material.FogType;

/** Unit tests for Pillar K PR 2 (detached camera, lightmap, input capture, HUD texture overlay, respawn_seq). */
public final class Mc264PillarKFcTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarKFcTest] FAIL: " + msg);
        }
    }

    private static void testCodecs() {
        byte[] dbuf = new byte[LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES];
        int fl = LodBridgeCodec.CAM_DETACH_FLAG_MASK;
        int n = LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, fl, 1.0, 64.0, -2.0, 2.0, 65.0, -1.0, 180.0f, 120.0f, 0.1f, 0.2f, 0.3f, 0.4f);
        check(n == 80, "encodeDetachedCamera 80 B");
        DetachedCameraSpec dec = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 80);
        check(dec != null && dec.flags() == fl && dec.pitch() == 90.0f && dec.x() == 2.0, "decodeDetachedCamera clamps pitch");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, 1 << 12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "bad flag rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_SHOW_LOCAL_PLAYER, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "flags without ACTIVE rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, Double.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "NaN rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, Double.POSITIVE_INFINITY, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "+Inf rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, Double.NEGATIVE_INFINITY, 0, 0, 0, 0, 0, 0, 0) == -1, "-Inf rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 1.0e20, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "coord > CAMERA_COORD_MAX rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, -(LodBridgeCodec.CAMERA_COORD_MAX + 1.0), 0, 0, 0, 0, 0, 0, 0, 0, 0) == -1, "prevZ < -CAMERA_COORD_MAX rejected");
        check(LodBridgeCodec.encodeDetachedCamera(dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE,
            LodBridgeCodec.CAMERA_COORD_MAX, -LodBridgeCodec.CAMERA_COORD_MAX, 0,
            -LodBridgeCodec.CAMERA_COORD_MAX, LodBridgeCodec.CAMERA_COORD_MAX, 0,
            0, 0, 0, 0, 0, 0) == 80, "exact +/-CAMERA_COORD_MAX accepted");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 80) != null, "decode exact +/-CAMERA_COORD_MAX");
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putDouble(32, 1.0e20);
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 80) == null, "decode rejects x > CAMERA_COORD_MAX");
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putDouble(32, 0.0).putDouble(24, -(LodBridgeCodec.CAMERA_COORD_MAX + 1.0));
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 80) == null, "decode rejects prevZ < -CAMERA_COORD_MAX");

        byte[] ebuf = new byte[LodBridgeCodec.MRHI_RES_CAMERA_EXT_BYTES];
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, LodBridgeCodec.INPUT_CAP_FLAG_MASK, 16.0f) == 16, "encodeCameraExt 16 B");
        CameraExtSpec ext = LodBridgeCodec.decodeCameraExt(ebuf, 0, 16);
        check(ext != null && ext.inputCapFlags() == LodBridgeCodec.INPUT_CAP_FLAG_MASK && ext.lightmapBrightness() == 16.0f, "decodeCameraExt");
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, 0, 16.5f) == -1, "brightness > 16 rejected");
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, 0, Float.NaN) == -1, "brightness NaN rejected");
        check(LodBridgeCodec.encodeCameraExt(ebuf, 0, 1 << 9, -1.0f) == -1, "bad input cap rejected");

        byte[] lbuf = new byte[LodBridgeCodec.MGM1_CAPTURED_LOOK_BYTES];
        check(LodBridgeCodec.encodeCapturedLook(lbuf, 0, 12.5f, -3.25f) == 16, "encodeCapturedLook 16 B");
        check(LodBridgeCodec.encodeCapturedLook(lbuf, 0, Float.NaN, 0.0f) == -1, "captured look NaN rejected");

        byte[] sbuf = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
        check(LodBridgeCodec.encodeCameraState(sbuf, 0, 70f, 70f, 70f, 0, LodBridgeCodec.CAMERA_FLAG_IN_WORLD, 0xABCD) == 24, "encodeCameraState respawnSeq");
        CameraStateSnapshot snap = LodBridgeCodec.decodeCameraState(sbuf, 0, 24);
        check(snap != null && snap.respawnSeq() == 0xABCD, "decodeCameraState preserves respawnSeq");
        check((HudPhaseCodec.SUPPRESS_VALID_MASK & HudPhaseCodec.SUPPRESS_TEXTURE_OVERLAY) != 0, "SUPPRESS_TEXTURE_OVERLAY in mask");
    }

    private static void testControllerStateAndReset() {
        Mc264DetachedCamera.reset(null);
        check(!Mc264DetachedCamera.isActive(), "starts inactive");
        check(Mc264DetachedCamera.overrideFogType() == null, "no fog override when inactive");
        check(!Mc264DetachedCamera.shouldHideInBlockOverlay(), "no in-block override when inactive");
        check(!Mc264DetachedCamera.shouldVetoSetCameraType(), "no cameraType veto when inactive");
        check(!Mc264DetachedCamera.shouldHideHand(), "hand drawn when inactive");

        Mc264CameraOps ops = new Mc264CameraOps();
        byte[] dbuf = new byte[80];
        int fl = LodBridgeCodec.CAM_DETACH_ACTIVE
            | LodBridgeCodec.CAM_DETACH_LOCK_FIRST_PERSON
            | LodBridgeCodec.CAM_DETACH_HIDE_SUBMERSION_FOG
            | LodBridgeCodec.CAM_DETACH_HIDE_IN_BLOCK_OVERLAY
            | LodBridgeCodec.CAM_DETACH_SNAP_ROTATION;
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, fl, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply detached via ops");
        check(Mc264DetachedCamera.isActive(), "active");
        check(Mc264DetachedCamera.shouldVetoSetCameraType(), "cameraType locked");
        check(Mc264DetachedCamera.overrideFogType() == FogType.NONE, "fog override NONE");
        check(Mc264DetachedCamera.shouldHideInBlockOverlay(), "in-block overlay hidden");
        check(Mc264DetachedCamera.shouldHideHand(), "hand hidden while it does not follow the camera");
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, fl | LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply hand follow");
        check(!Mc264DetachedCamera.shouldHideHand(), "hand drawn when it follows the camera");

        byte[] ebuf = new byte[16];
        LodBridgeCodec.encodeCameraExt(ebuf, 0,
            LodBridgeCodec.INPUT_CAP_LOOK | LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT, 16.0f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(ebuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply ext via ops");
        check(Mc264DetachedCamera.shouldBlockInteract(), "block interact");
        check(Mc264DetachedCamera.overrideUseItemOn() == InteractionResult.PASS, "useItemOn PASS");
        check(Mc264DetachedCamera.overrideInteractEntity(null, null) == InteractionResult.PASS, "interact PASS");
        check(Mc264DetachedCamera.shouldVetoAttackEntity(null, null), "attack vetoed");

        // Zero-lag live mouse look accumulation (100 * 0.15 = 15 deg yaw, 1000 * 0.15 clamped to 90 pitch).
        Mc264DetachedCamera.onMouseTurnPlayer(null, 100.0, 1000.0);
        check(Math.abs(Mc264DetachedCamera.liveYaw() - 195.0f) < 1.0e-4f, "liveYaw updated");
        check(Mc264DetachedCamera.livePitch() == 90.0f, "livePitch clamped");

        // Lightmap override forces needsUpdate once on change, then stays idempotent.
        LightmapRenderState lms = new LightmapRenderState();
        lms.needsUpdate = false;
        lms.brightness = 0.5f;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.brightness == 16.0f, "lightmap forced update + 16.0");
        lms.needsUpdate = false;
        lms.brightness = 0.5f;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(!lms.needsUpdate && lms.brightness == 16.0f, "lightmap idempotent when unchanged");

        // Reset restores everything and forces one lightmap refresh back to vanilla.
        ops.reset(null, null);
        check(!Mc264DetachedCamera.isActive(), "reset clears active");
        check(Mc264DetachedCamera.activeInputCapFlags() == 0, "reset clears input cap");
        check(Mc264DetachedCamera.activeLightmapBrightness() < 0.0f, "reset clears lightmap");
        lms.needsUpdate = false;
        lms.brightness = 0.5f;
        Mc264DetachedCamera.onLightmapRender(lms);
        check(lms.needsUpdate && lms.brightness == 0.5f, "lightmap refresh after reset");
    }

    private static void testIssue981WindowFocusResolution() throws Exception {
        long h1 = 0x1000_2000L;
        long h2 = 0x3000_4000L;
        // Dedicated server always reports unfocused.
        check(!Mc264Adapter.computeWindowFocused(true, false, true, true, h1, h1), "i981: dedicated server false");
        check(!Mc264Adapter.computeWindowFocused(true, true, true, true, h1, h1), "i981: dedicated headless false");
        // Headless mode follows simulated agent focus only (never stale Window.focused=true).
        check(Mc264Adapter.computeWindowFocused(false, true, true, false, 0L, 0L), "i981: headless simFocused true");
        check(!Mc264Adapter.computeWindowFocused(false, true, false, true, h1, h1), "i981: headless !simFocused false");
        // Non-headless requires Window.isFocused(), non-zero handle, and matching SDL_GetKeyboardFocus().
        check(Mc264Adapter.computeWindowFocused(false, false, false, true, h1, h1), "i981: focused window true");
        // SDL3 queues SDL_EVENT_KEY_UP before SDL_EVENT_WINDOW_FOCUS_LOST while clearing SDL_GetKeyboardFocus().
        check(!Mc264Adapter.computeWindowFocused(false, false, false, true, h1, 0L), "i981: key-up before focus-lost false");
        check(!Mc264Adapter.computeWindowFocused(false, false, false, true, h1, h2), "i981: other SDL window focused false");
        // Focus-lost already applied on Window (even if SDL keyboard focus moved back in same pump).
        check(!Mc264Adapter.computeWindowFocused(false, false, false, false, h1, h1), "i981: Window.isFocused false");
        check(!Mc264Adapter.computeWindowFocused(false, false, false, true, 0L, 0L), "i981: zero handle false");

        // Bytecode ordering contract: dispatchInput syncs focus on both branches before pushClientEvent/dispatchIfActive,
        // and onMouseButton/onMouseScroll sync focus before screen-mouse hooks.
        byte[] bytes;
        try (InputStream in = Mc264Adapter.class.getResourceAsStream("Mc264Adapter.class")) {
            check(in != null, "i981: Mc264Adapter.class readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        boolean sawDispatch = false;
        boolean sawOnMouseBtn = false;
        boolean sawSample = false;
        boolean sawOnWindowFocus = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            if ("dispatchInput".equals(mn)) {
                sawDispatch = true;
                int idxScreen = -1;
                int idxFocus = -1;
                int idxPush = -1;
                int idxHook = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("syncScreenOpenFlag".equals(n) && idxScreen < 0) idxScreen = pos;
                        if ("syncWindowFocus".equals(n) && idxFocus < 0) idxFocus = pos;
                        if ("pushClientEvent".equals(n) && idxPush < 0) idxPush = pos;
                        if ("dispatchIfActive".equals(n) && idxHook < 0) idxHook = pos;
                        pos++;
                    }
                }
                check(idxScreen >= 0 && idxFocus >= 0 && idxPush >= 0 && idxHook >= 0,
                    "i981: dispatchInput calls syncScreenOpenFlag, syncWindowFocus, pushClientEvent, dispatchIfActive");
                check(idxScreen < idxPush && idxFocus < idxPush && idxPush < idxHook,
                    "i981: dispatchInput syncs focus before pushClientEvent and dispatchIfActive");
            } else if ("onMouseButton".equals(mn)) {
                sawOnMouseBtn = true;
                int idxFocus = -1;
                int idxSm = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("syncWindowFocus".equals(n) && idxFocus < 0) idxFocus = pos;
                        if ("onMarrowScreenButton".equals(n) && idxSm < 0) idxSm = pos;
                        pos++;
                    }
                }
                check(idxFocus >= 0 && idxSm >= 0 && idxFocus < idxSm,
                    "i981: onMouseButton syncs focus before onMarrowScreenButton");
            } else if ("sampleWindowFocused".equals(mn)) {
                sawSample = true;
                boolean callsSdlFocus = false;
                boolean callsWinFocused = false;
                boolean usesReflect = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String n = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/")) usesReflect = true;
                        if ("org/lwjgl/sdl/SDLKeyboard".equals(owner) && "SDL_GetKeyboardFocus".equals(n)) callsSdlFocus = true;
                        if ("com/mojang/blaze3d/platform/Window".equals(owner) && "isFocused".equals(n)) callsWinFocused = true;
                    }
                }
                check(callsSdlFocus && callsWinFocused && !usesReflect,
                    "i981: sampleWindowFocused calls Window.isFocused and SDL_GetKeyboardFocus with zero reflection");
            } else if ("onWindowFocus".equals(mn) && "(Z)V".equals(mm.methodType().stringValue())) {
                sawOnWindowFocus = true;
            }
        }
        check(sawDispatch && sawOnMouseBtn && sawSample && sawOnWindowFocus,
            "i981: Mc264Adapter exposes expected window-focus methods");
    }

    public static void main(String[] args) throws Exception {
        testCodecs();
        testControllerStateAndReset();
        testIssue981WindowFocusResolution();
        System.out.println("[Mc264PillarKFcTest] PASS (" + checks + " checks)");
    }
}