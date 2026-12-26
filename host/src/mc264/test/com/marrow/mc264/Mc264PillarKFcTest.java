package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.InputDpiNormalizer;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraExtSpec;
import com.marrow.hostcore.LodBridgeCodec.CameraStateSnapshot;
import com.marrow.hostcore.LodBridgeCodec.DetachedCameraSpec;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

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
        check(n == 84, "encodeDetachedCamera 84 B");
        DetachedCameraSpec dec = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84);
        check(dec != null && dec.flags() == fl && dec.pitch() == 90.0f && dec.x() == 2.0 && dec.roll() == 0.0f,
            "decodeDetachedCamera clamps pitch and defaults roll to 0");
        check(LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, fl, 1.0, 64.0, -2.0, 2.0, 65.0, -1.0, 180.0f, 10.0f, 0.1f, 0.2f, 0.3f, 0.4f, -35.5f) == 84,
            "encodeDetachedCamera with roll 84 B");
        DetachedCameraSpec decRoll = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84);
        check(decRoll != null && decRoll.roll() == -35.5f, "decodeDetachedCamera preserves roll");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 80) == null, "decode rejects 80 B MRHI packet");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 83) == null, "decode rejects 83 B MRHI packet");
        byte[] over = new byte[85];
        System.arraycopy(dbuf, 0, over, 0, 84);
        check(LodBridgeCodec.decodeDetachedCamera(over, 0, 85) == null, "decode rejects 85 B MRHI packet");
        for (float badRoll : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            check(LodBridgeCodec.encodeDetachedCamera(
                dbuf, 0, LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, badRoll) == -1,
                "encode rejects non-finite roll " + badRoll);
            ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putFloat(80, badRoll);
            check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84) == null,
                "decode rejects non-finite roll " + badRoll);
        }
        check(LodBridgeCodec.encodeDetachedCamera(
            dbuf, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, Float.NaN) == 84,
            "inactive encode ignores stale non-finite roll");
        DetachedCameraSpec decOff = LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84);
        check(decOff != null && decOff.flags() == 0 && decOff.roll() == 0.0f, "inactive decode zeroes roll");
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
            0, 0, 0, 0, 0, 0) == 84, "exact +/-CAMERA_COORD_MAX accepted");
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84) != null, "decode exact +/-CAMERA_COORD_MAX");
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putDouble(32, 1.0e20);
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84) == null, "decode rejects x > CAMERA_COORD_MAX");
        ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN).putDouble(32, 0.0).putDouble(24, -(LodBridgeCodec.CAMERA_COORD_MAX + 1.0));
        check(LodBridgeCodec.decodeDetachedCamera(dbuf, 0, 84) == null, "decode rejects prevZ < -CAMERA_COORD_MAX");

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
        byte[] dbuf = new byte[LodBridgeCodec.MRHI_RES_DETACHED_CAMERA_BYTES];
        int fl = LodBridgeCodec.CAM_DETACH_ACTIVE
            | LodBridgeCodec.CAM_DETACH_LOCK_FIRST_PERSON
            | LodBridgeCodec.CAM_DETACH_HIDE_SUBMERSION_FOG
            | LodBridgeCodec.CAM_DETACH_HIDE_IN_BLOCK_OVERLAY
            | LodBridgeCodec.CAM_DETACH_SNAP_ROTATION;
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, fl, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0, 20f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply detached via ops");
        check(Mc264DetachedCamera.isActive(), "active");
        check(Mc264DetachedCamera.liveRoll() == 20.0f, "liveRoll applied");
        check(Mc264DetachedCamera.shouldVetoSetCameraType(), "cameraType locked");
        check(Mc264DetachedCamera.overrideFogType() == FogType.NONE, "fog override NONE");
        check(Mc264DetachedCamera.shouldHideInBlockOverlay(), "in-block overlay hidden");
        check(Mc264DetachedCamera.shouldHideHand(), "hand hidden while it does not follow the camera");
        int flNoSnap = (fl & ~LodBridgeCodec.CAM_DETACH_SNAP_ROTATION) | LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA;
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, flNoSnap, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0, -15.5f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "apply hand follow + roll without snap");
        check(!Mc264DetachedCamera.shouldHideHand(), "hand drawn when it follows the camera");
        check(Mc264DetachedCamera.liveRoll() == -15.5f, "liveRoll updated without SNAP_ROTATION");
        // Direct applyDetachedSpec ignores non-finite roll without clobbering active state.
        Mc264DetachedCamera.applyDetachedSpec(
            new DetachedCameraSpec(flNoSnap, 0, 65, 0, 0, 65, 4, 0f, 0f, 0, 0, 0, 0, Float.NaN), null);
        check(Mc264DetachedCamera.liveRoll() == -15.5f && Mc264DetachedCamera.liveYaw() == 180.0f,
            "non-finite roll ignored by applyDetachedSpec");
        // Inactive packet clears liveRoll.
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "clear detached via ops");
        check(!Mc264DetachedCamera.isActive() && Mc264DetachedCamera.liveRoll() == 0.0f, "inactive packet clears liveRoll");
        // Re-activate with roll = 20 for remaining assertions.
        LodBridgeCodec.encodeDetachedCamera(dbuf, 0, fl | LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA, 0, 65, 0, 0, 65, 4, 180f, 10f, 0, 0, 0, 0, 20f);
        check(ops.applyResourcePacket(ByteBuffer.wrap(dbuf).order(ByteOrder.LITTLE_ENDIAN), null, null), "re-apply detached with roll");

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
        check(Mc264DetachedCamera.liveRoll() == 20.0f, "liveRoll preserved across mouse look");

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
        check(Mc264DetachedCamera.liveRoll() == 0.0f, "reset clears liveRoll");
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

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void testIssue1040LiveKeyMappings() throws Exception {
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Options opts = (Options) unsafeCls.getMethod("allocateInstance", Class.class).invoke(unsafe, Options.class);

        // Populate all 21 canonical ACTION_* mappings (0..20) with distinct defaults.
        KeyMapping keyUp = new KeyMapping("key.marrow.t1040.up", InputConstants.KEY_W, null);
        KeyMapping keyDown = new KeyMapping("key.marrow.t1040.down", 22, null);
        KeyMapping keyLeft = new KeyMapping("key.marrow.t1040.left", 4, null); // SDL scancode 4 == KEY_A
        KeyMapping keyRight = new KeyMapping("key.marrow.t1040.right", 7, null);
        KeyMapping keyJump = new KeyMapping("key.marrow.t1040.jump", InputConstants.KEY_SPACE, null);
        KeyMapping keyShift = new KeyMapping("key.marrow.t1040.shift", 225, null);
        KeyMapping keySprint = new KeyMapping("key.marrow.t1040.sprint", 224, null);
        KeyMapping keyAttack = new KeyMapping("key.marrow.t1040.attack",
            InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_LEFT, null);
        KeyMapping keyUse = new KeyMapping("key.marrow.t1040.use",
            InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_RIGHT, null);
        KeyMapping[] hotbar = new KeyMapping[9];
        for (int i = 0; i < 9; i++) {
            hotbar[i] = new KeyMapping("key.marrow.t1040.hotbar." + (i + 1), 30 + i, null);
        }
        KeyMapping keyDrop = new KeyMapping("key.marrow.t1040.drop", 20, null);
        KeyMapping keySwap = new KeyMapping("key.marrow.t1040.swap", 9, null);
        KeyMapping keyInv = new KeyMapping("key.marrow.t1040.inv", 8, null);

        setField(opts, "keyUp", keyUp);
        setField(opts, "keyDown", keyDown);
        setField(opts, "keyLeft", keyLeft);
        setField(opts, "keyRight", keyRight);
        setField(opts, "keyJump", keyJump);
        setField(opts, "keyShift", keyShift);
        setField(opts, "keySprint", keySprint);
        setField(opts, "keyAttack", keyAttack);
        setField(opts, "keyUse", keyUse);
        setField(opts, "keyHotbarSlots", hotbar);
        setField(opts, "keyDrop", keyDrop);
        setField(opts, "keySwapOffhand", keySwap);
        setField(opts, "keyInventory", keyInv);

        // Default mouse buttons (SDL3: 1 left, 2 middle, 3 right).
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)) == (1 << 7),
            "i1040: left click matches ACTION_ATTACK");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_RIGHT, 0)) == (1 << 8),
            "i1040: right click (SDL 3) matches ACTION_USE");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_MIDDLE, 0)) == 0,
            "i1040: middle click (SDL 2) unbound");
        // Null event guards with non-null Options.
        check(Mc264Adapter.actionMaskForKey(opts, null) == 0, "i1040: null KeyEvent -> 0");
        check(Mc264Adapter.actionMaskForMouse(opts, null) == 0, "i1040: null MouseButtonInfo -> 0");

        // All 9 hotbar slots map to bits 9..17; forward=0, inventory=20.
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_W, 0, 0, false)) == (1 << 0),
            "i1040: KEY_W matches ACTION_FORWARD");
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(8, 0, 0, false)) == (1 << 20),
            "i1040: E matches ACTION_INVENTORY");
        for (int i = 0; i < 9; i++) {
            check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(30 + i, 0, 0, false)) == (1 << (9 + i)),
                "i1040: hotbar slot " + (i + 1));
        }

        // Rebind ACTION_ATTACK to R (SDL scancode 21).
        keyAttack.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_R, 114, 0, false)) == (1 << 7),
            "i1040: rebound R matches ACTION_ATTACK");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)) == 0,
            "i1040: left click no longer matches ACTION_ATTACK after rebind");

        // Multiple actions bound to the same key OR together.
        keyUse.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
        keyInv.setKey(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_R));
        int wantMulti = (1 << 7) | (1 << 8) | (1 << 20);
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_R, 114, 0, true)) == wantMulti,
            "i1040: multiple actions on R OR together");

        // Unmapped SDL3 scancode (sdlKey(257) == -1) still matches via KeyEvent.key().
        check(InputDpiNormalizer.sdlKey(257) == -1, "i1040: scancode 257 is unmapped in GLFW");
        keyDrop.setKey(InputConstants.Type.KEYBOARD.getOrCreate(257));
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(257, 0, 0, false)) == (1 << 18),
            "i1040: unmapped SDL3 scancode 257 matches ACTION_DROP");

        // Unbound mapping (InputConstants.UNKNOWN = KEYBOARD 0) never matches scancode 0.
        keySwap.setKey(InputConstants.UNKNOWN);
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(0, 0, 0, false)) == 0,
            "i1040: unbound mapping does not match scancode 0");

        // Extra mouse buttons (4 and 32), multi-bind on mouse, and no cross-match with KEYBOARD 4 (KEY_A).
        keyAttack.setKey(InputConstants.Type.MOUSE.getOrCreate(4));
        keySwap.setKey(InputConstants.Type.MOUSE.getOrCreate(4));
        keyDrop.setKey(InputConstants.Type.MOUSE.getOrCreate(32));
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(4, 0)) == ((1 << 7) | (1 << 19)),
            "i1040: mouse 4 ORs ACTION_ATTACK and ACTION_SWAP_HANDS without matching KEY_A");
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(4, 0, 0, false)) == (1 << 2),
            "i1040: KEY_A (scancode 4) matches only ACTION_LEFT, not mouse 4");
        check(Mc264Adapter.actionMaskForMouse(opts, new MouseButtonInfo(32, 0)) == (1 << 18),
            "i1040: mouse 32 matches ACTION_DROP");

        // All 21 actions bound to the same key yield ACTION_VALID_MASK.
        InputConstants.Key shared = InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_SPACE);
        for (KeyMapping km : new KeyMapping[] {
            keyUp, keyDown, keyLeft, keyRight, keyJump, keyShift, keySprint,
            keyAttack, keyUse, keyDrop, keySwap, keyInv
        }) {
            km.setKey(shared);
        }
        for (KeyMapping km : hotbar) {
            km.setKey(shared);
        }
        check(Mc264Adapter.actionMaskForKey(opts, new KeyEvent(InputConstants.KEY_SPACE, 0, 0, false))
                == HostAbi.ACTION_VALID_MASK,
            "i1040: all 21 actions bound to one key equal ACTION_VALID_MASK");
    }

    private static void testIssue1040RawInputActionMask() throws Exception {
        // Pure null-safety checks (no InputConstants.<clinit> / LogUtils needed).
        check(Mc264Adapter.actionMaskForKey(null, null) == 0, "i1040: null opts/key -> 0");
        check(Mc264Adapter.actionMaskForKey(null, new KeyEvent(21, 114, 0, false)) == 0, "i1040: null opts key -> 0");
        check(Mc264Adapter.actionMaskForMouse(null, null) == 0, "i1040: null opts/mouse -> 0");
        check(Mc264Adapter.actionMaskForMouse(null, new MouseButtonInfo(1, 0)) == 0, "i1040: null opts mouse -> 0");

        // Bytecode contract on Mc264Adapter (always runs on compile-only CI classpath).
        byte[] bytes;
        try (InputStream in = Mc264Adapter.class.getResourceAsStream("Mc264Adapter.class")) {
            check(in != null, "i1040: Mc264Adapter.class readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        boolean sawKeyHelper = false;
        boolean sawMouseHelper = false;
        boolean sawOnKey = false;
        boolean sawOnMouse = false;
        boolean sawOnChar = false;
        boolean sawOnScroll = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            if ("actionMaskForKey".equals(mn)) {
                sawKeyHelper = true;
                boolean callsMatches = false;
                boolean usesReflect = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/")) usesReflect = true;
                        if ("net/minecraft/client/KeyMapping".equals(owner)
                            && "matches".equals(inv.name().stringValue())
                            && "(Lnet/minecraft/client/input/KeyEvent;)Z".equals(inv.typeSymbol().descriptorString())) {
                            callsMatches = true;
                        }
                    }
                }
                check(callsMatches && !usesReflect, "i1040: actionMaskForKey uses KeyMapping.matches(KeyEvent) without reflection");
            } else if ("actionMaskForMouse".equals(mn)) {
                sawMouseHelper = true;
                boolean callsMatchesMouse = false;
                boolean usesReflect = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/")) usesReflect = true;
                        if ("net/minecraft/client/KeyMapping".equals(owner)
                            && "matchesMouse".equals(inv.name().stringValue())
                            && "(Lnet/minecraft/client/input/MouseButtonEvent;)Z".equals(inv.typeSymbol().descriptorString())) {
                            callsMatchesMouse = true;
                        }
                    }
                }
                check(callsMatchesMouse && !usesReflect, "i1040: actionMaskForMouse uses KeyMapping.matchesMouse without reflection");
            } else if ("onKeyPress".equals(mn)) {
                sawOnKey = true;
                int idxMask = -1;
                int idxPack = -1;
                int idxDispatch = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("actionMaskForKey".equals(n) && idxMask < 0) idxMask = pos;
                        if ("packInputEventAction".equals(n) && idxPack < 0) idxPack = pos;
                        if ("dispatchInput".equals(n) && idxDispatch < 0) idxDispatch = pos;
                        pos++;
                    }
                }
                check(idxMask >= 0 && idxPack > idxMask && idxDispatch > idxPack,
                    "i1040: onKeyPress computes and packs actionMask before dispatchInput");
            } else if ("onMouseButton".equals(mn)) {
                sawOnMouse = true;
                int idxMask = -1;
                int idxPack = -1;
                int idxDispatch = -1;
                int lastPhysPut = -1;
                int pos = 0;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof FieldInstruction fi
                        && fi.opcode() == Opcode.PUTFIELD
                        && "physicalMouseButtons".equals(fi.name().stringValue())) {
                        lastPhysPut = pos;
                        pos++;
                    } else if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("actionMaskForMouse".equals(n) && idxMask < 0) idxMask = pos;
                        if ("packInputEventAction".equals(n) && idxPack < 0) idxPack = pos;
                        if ("dispatchInput".equals(n) && idxDispatch < 0) idxDispatch = pos;
                        pos++;
                    }
                }
                check(idxMask >= 0 && idxPack > idxMask && idxDispatch > idxPack,
                    "i1040: onMouseButton computes and packs actionMask before dispatchInput");
                check(lastPhysPut >= 0 && lastPhysPut < idxDispatch,
                    "i1040: onMouseButton updates physicalMouseButtons before dispatchInput and keeps it on cancel");
            } else if ("onCharTyped".equals(mn) || "onMouseScroll".equals(mn)) {
                if ("onCharTyped".equals(mn)) sawOnChar = true;
                else sawOnScroll = true;
                boolean callsMask = false;
                for (CodeElement el : mm.code().get()) {
                    if (el instanceof InvokeInstruction inv) {
                        String n = inv.name().stringValue();
                        if ("actionMaskForKey".equals(n) || "actionMaskForMouse".equals(n)
                            || "packInputEventAction".equals(n)) {
                            callsMask = true;
                        }
                    }
                }
                check(!callsMask, "i1040: " + mn + " does not attach an actionMask");
            }
        }
        check(sawKeyHelper && sawMouseHelper && sawOnKey && sawOnMouse && sawOnChar && sawOnScroll,
            "i1040: Mc264Adapter exposes expected action-mask and input methods");

        ClassLoader cl = Mc264PillarKFcTest.class.getClassLoader();
        boolean hasRuntimeDeps = cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("org/apache/logging/log4j/LogManager.class") != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null
            && cl.getResource("io/netty/handler/codec/DecoderException.class") != null;
        if (hasRuntimeDeps) {
            testIssue1040LiveKeyMappings();
        } else {
            System.out.println("[Mc264PillarKFcTest] SKIP i1040 live KeyMapping checks (runtime logging/commons-lang3/authlib/netty-codec not on compile-only CP)");
        }
    }

    private static void checkNear(float got, float want, float eps, String msg) {
        check(Float.isFinite(got) && Math.abs(got - want) <= eps, msg + " (got " + got + ", want " + want + ")");
    }

    private static Quaternionf vanillaCamRotation(float yawDeg, float pitchDeg) {
        float degToRad = (float) (Math.PI / 180.0);
        return new Quaternionf().rotationYXZ((float) Math.PI - yawDeg * degToRad, -pitchDeg * degToRad, 0.0f);
    }

    private static void testIssue1037CameraRoll() throws Exception {
        check(Mc264DetachedCamera.hasCameraRollHandles(), "i1037: Camera basis and dirty-flag VarHandles resolved");

        // Facing North (yaw=180, pitch=0): forwards=(0,0,-1), up=(0,1,0), left=(-1,0,0), right=(+1,0,0).
        // Positive roll (+20 deg) tilts camera to the right: up tilts toward +X, left rises toward +Y.
        Quaternionf rot = vanillaCamRotation(180.0f, 0.0f);
        Vector3f fwd = new Vector3f(0f, 0f, -1f).rotate(rot);
        Vector3f up = new Vector3f(0f, 1f, 0f).rotate(rot);
        Vector3f left = new Vector3f(-1f, 0f, 0f).rotate(rot);
        float s20 = (float) Math.sin(Math.toRadians(20.0));
        float c20 = (float) Math.cos(Math.toRadians(20.0));
        check(Mc264DetachedCamera.applyRollToBasis(rot, fwd, up, left, 20.0f), "i1037: +20 deg applied");
        checkNear(fwd.x, 0f, 1e-5f, "i1037: north fwd.x");
        checkNear(fwd.y, 0f, 1e-5f, "i1037: north fwd.y");
        checkNear(fwd.z, -1f, 1e-5f, "i1037: north fwd.z");
        checkNear(up.x, s20, 1e-5f, "i1037: north +20 up tilts right (+X)");
        checkNear(up.y, c20, 1e-5f, "i1037: north +20 up.y");
        checkNear(left.x, -c20, 1e-5f, "i1037: north +20 left.x");
        checkNear(left.y, s20, 1e-5f, "i1037: north +20 left rises (+Y)");

        // View space matches GameRenderer.bobHurt positive Axis.ZP death tilt: world right rises, world up leans left.
        Matrix4f view = new Matrix4f().rotation(new Quaternionf(rot).conjugate());
        Matrix4f expectedView = new Matrix4f().rotateZ((float) Math.toRadians(20.0));
        check(view.equals(expectedView, 1e-5f), "i1037: viewRotationMatrix equals R_z(+20 deg)");
        Vector3f worldRightInView = view.transformDirection(new Vector3f(1f, 0f, 0f));
        Vector3f worldUpInView = view.transformDirection(new Vector3f(0f, 1f, 0f));
        checkNear(worldRightInView.y, s20, 1e-5f, "i1037: horizon right rises in view space");
        checkNear(worldUpInView.x, -s20, 1e-5f, "i1037: world up leans left in view space");

        // Hand-follow math (GameRenderer.renderItemInHand): PoseStack = V^-1, ModelView = V.
        // World-space hand up matches rolled camera up; view-space V * V^-1 stays identity (anchored to camera).
        Matrix4f invView = view.invert(new Matrix4f());
        Vector3f handWorldUp = invView.transformDirection(new Vector3f(0f, 1f, 0f));
        checkNear(handWorldUp.x, up.x, 1e-5f, "i1037: hand world up.x rolls with camera");
        checkNear(handWorldUp.y, up.y, 1e-5f, "i1037: hand world up.y rolls with camera");
        check(new Matrix4f(view).mul(invView).equals(new Matrix4f(), 1e-5f), "i1037: hand stays anchored in view space");

        // Facing South (yaw=0): right is -X. Facing West (yaw=90): right is -Z.
        Quaternionf south = vanillaCamRotation(0.0f, 0.0f);
        Vector3f sUp = new Vector3f();
        check(Mc264DetachedCamera.applyRollToBasis(south, null, sUp, null, 90.0f), "i1037: south +90 applied");
        checkNear(sUp.x, -1f, 1e-5f, "i1037: south +90 up points -X (right)");
        checkNear(sUp.y, 0f, 1e-5f, "i1037: south +90 up.y");

        Quaternionf west = vanillaCamRotation(90.0f, 0.0f);
        Vector3f wUp = new Vector3f();
        check(Mc264DetachedCamera.applyRollToBasis(west, null, wUp, null, 90.0f), "i1037: west +90 applied");
        checkNear(wUp.z, -1f, 1e-5f, "i1037: west +90 up points -Z (right)");

        // Negative roll, 180, 380 (wraps to +20), and pitched camera preserve forward vector.
        Quaternionf pitched = vanillaCamRotation(35.0f, -25.0f);
        Vector3f pFwdBefore = new Vector3f(0f, 0f, -1f).rotate(pitched);
        Vector3f pFwdAfter = new Vector3f();
        Vector3f pUp = new Vector3f();
        Vector3f pLeft = new Vector3f();
        check(Mc264DetachedCamera.applyRollToBasis(pitched, pFwdAfter, pUp, pLeft, -20.0f), "i1037: pitched -20 applied");
        check(pFwdBefore.distance(pFwdAfter) < 1e-5f, "i1037: roll preserves pitched forward vector");
        checkNear(pUp.dot(pLeft), 0f, 1e-5f, "i1037: up orthogonal to left");
        checkNear(pUp.dot(pFwdAfter), 0f, 1e-5f, "i1037: up orthogonal to fwd");

        Quaternionf wrap = vanillaCamRotation(180.0f, 0.0f);
        check(Mc264DetachedCamera.applyRollToBasis(wrap, null, null, null, 380.0f), "i1037: 380 deg applied");
        check(new Matrix4f().rotation(new Quaternionf(wrap).conjugate()).equals(expectedView, 1e-5f),
            "i1037: 380 deg matches 20 deg");

        // Zero, -0, multiples of 360, null, and non-finite rolls are no-ops; Float.MAX_VALUE stays finite.
        Quaternionf id = new Quaternionf();
        for (float noop : new float[] { 0.0f, -0.0f, 360.0f, -720.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            check(!Mc264DetachedCamera.applyRollToBasis(id, null, null, null, noop), "i1037: noop roll " + noop);
            check(id.equals(new Quaternionf(), 0f), "i1037: noop leaves quaternion unchanged");
        }
        check(!Mc264DetachedCamera.applyRollToBasis(null, null, null, null, 20.0f), "i1037: null quaternion ignored");
        Quaternionf huge = new Quaternionf();
        Mc264DetachedCamera.applyRollToBasis(huge, null, null, null, Float.MAX_VALUE);
        check(huge.isFinite(), "i1037: Float.MAX_VALUE roll remains finite");

        // Bytecode contracts on 26.4.1 Camera.update (alignWithEntity before prepareCullFrustum)
        // and GameRenderer.renderItemInHand (PoseStack gets viewRotationMatrix.invert, ModelView gets viewRotationMatrix).
        try (InputStream in = Camera.class.getResourceAsStream("Camera.class")) {
            check(in != null, "i1037: Camera.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            int idxAlign = -1;
            int idxFrustum = -1;
            for (MethodModel mm : cm.methods()) {
                if ("update".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                    int pos = 0;
                    for (CodeElement el : mm.code().get()) {
                        if (el instanceof InvokeInstruction inv) {
                            if ("alignWithEntity".equals(inv.name().stringValue()) && idxAlign < 0) idxAlign = pos;
                            if ("prepareCullFrustum".equals(inv.name().stringValue()) && idxFrustum < 0) idxFrustum = pos;
                            pos++;
                        }
                    }
                }
            }
            check(idxAlign >= 0 && idxFrustum > idxAlign,
                "i1037: Camera.update runs alignWithEntity before prepareCullFrustum");
        }
        try (InputStream in = Camera.class.getResourceAsStream("/net/minecraft/client/renderer/GameRenderer.class")) {
            check(in != null, "i1037: GameRenderer.class readable");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            int viewReads = 0;
            boolean sawInvert = false;
            boolean sawMulPose = false;
            boolean sawMvMul = false;
            for (MethodModel mm : cm.methods()) {
                if ("renderItemInHand".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                    for (CodeElement el : mm.code().get()) {
                        if (el instanceof FieldInstruction fi && "viewRotationMatrix".equals(fi.name().stringValue())) {
                            viewReads++;
                        } else if (el instanceof InvokeInstruction inv) {
                            String n = inv.name().stringValue();
                            String owner = inv.owner().asInternalName();
                            if ("invert".equals(n) && "org/joml/Matrix4f".equals(owner)) sawInvert = true;
                            if ("mulPose".equals(n) && "com/mojang/blaze3d/vertex/PoseStack".equals(owner)) sawMulPose = true;
                            if ("mul".equals(n) && "org/joml/Matrix4fStack".equals(owner)) sawMvMul = true;
                        }
                    }
                }
            }
            check(viewReads >= 2 && sawInvert && sawMulPose && sawMvMul,
                "i1037: GameRenderer.renderItemInHand wraps hand with viewRotationMatrix^-1 and viewRotationMatrix");
        }

        // Live Camera + CameraRenderState checks (isolated for compile-only 18-JAR MARROW_MC264_CP).
        try {
            LiveCameraRuntimeChecks.run();
        } catch (NoClassDefFoundError | ExceptionInInitializerError e) {
            System.out.println("[Mc264PillarKFcTest] NOTE: skipped LiveCameraRuntimeChecks (compile-only MARROW_MC264_CP): " + e);
        }
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never fails on {@code Minecraft}/{@code BlockPos} clinit. */
    private static final class LiveCameraRuntimeChecks {
        static void run() {
            Mc264DetachedCamera.reset(null);
            try {
                int fl = LodBridgeCodec.CAM_DETACH_ACTIVE | LodBridgeCodec.CAM_DETACH_SNAP_ROTATION;
                Camera cam = new Camera();
                Matrix4f view = new Matrix4f();

                Mc264DetachedCamera.applyDetachedSpec(
                    new DetachedCameraSpec(fl, 0, 64, 0, 0, 64, 0, 180f, 0f, 0, 0, 0, 0, 20f), null);
                check(Mc264DetachedCamera.onCameraAlignWithEntity(cam, 0.5f), "i1037 live: alignWithEntity +20");
                float s20 = (float) Math.sin(Math.toRadians(20.0));
                float c20 = (float) Math.cos(Math.toRadians(20.0));
                checkNear(cam.upVector().x(), s20, 1e-5f, "i1037 live: cam.upVector.x +20");
                checkNear(cam.upVector().y(), c20, 1e-5f, "i1037 live: cam.upVector.y +20");
                checkNear(cam.leftVector().y(), s20, 1e-5f, "i1037 live: cam.leftVector.y +20");
                checkNear(cam.forwardVector().z(), -1f, 1e-5f, "i1037 live: cam.forwardVector.z");
                cam.getViewRotationMatrix(view);
                check(view.equals(new Matrix4f().rotateZ((float) Math.toRadians(20.0)), 1e-5f),
                    "i1037 live: cam.getViewRotationMatrix +20");

                // Compose with RenderpearlWorldBridge.applyCameraOffset once (no double-application).
                CameraRenderState crs = new CameraRenderState();
                crs.orientation.set(cam.rotation());
                cam.getViewRotationMatrix(crs.viewRotationMatrix);
                try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
                    bridge.setCameraOffset(new RenderpearlWorldBridge.CameraOffset(
                        true, false, 3f, -2f, 5f, 1f, 0f, 0f, 0f));
                    bridge.applyCameraOffset(crs);
                }
                Quaternionf wantQ = new Quaternionf(cam.rotation()).rotateYXZ(
                    (float) Math.toRadians(-3.0), (float) Math.toRadians(2.0), (float) Math.toRadians(5.0));
                Matrix4f wantView = new Matrix4f().rotation(new Quaternionf(wantQ).conjugate());
                check(crs.viewRotationMatrix.equals(wantView, 1e-5f),
                    "i1037 live: applyCameraOffset composes once on top of detached roll");

                // Updating roll to -45 and back to 0 invalidates cachedViewRotMatrix cleanly.
                Mc264DetachedCamera.applyDetachedSpec(
                    new DetachedCameraSpec(LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 64, 0, 0, 64, 0, 180f, 0f, 0, 0, 0, 0, -45f), null);
                check(Mc264DetachedCamera.onCameraAlignWithEntity(cam, 0.5f), "i1037 live: alignWithEntity -45");
                cam.getViewRotationMatrix(view);
                check(view.equals(new Matrix4f().rotateZ((float) Math.toRadians(-45.0)), 1e-5f),
                    "i1037 live: cachedViewRotMatrix invalidated for -45");

                Mc264DetachedCamera.applyDetachedSpec(
                    new DetachedCameraSpec(LodBridgeCodec.CAM_DETACH_ACTIVE, 0, 64, 0, 0, 64, 0, 180f, 0f, 0, 0, 0, 0, 0f), null);
                check(Mc264DetachedCamera.onCameraAlignWithEntity(cam, 0.5f), "i1037 live: alignWithEntity 0");
                cam.getViewRotationMatrix(view);
                check(view.equals(new Matrix4f(), 1e-5f), "i1037 live: roll 0 restores identity view");
                checkNear(cam.upVector().x(), 0f, 1e-5f, "i1037 live: roll 0 restores up.x");
                checkNear(cam.upVector().y(), 1f, 1e-5f, "i1037 live: roll 0 restores up.y");
            } finally {
                Mc264DetachedCamera.reset(null);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        testCodecs();
        testControllerStateAndReset();
        testIssue981WindowFocusResolution();
        testIssue1040RawInputActionMask();
        testIssue1037CameraRoll();
        System.out.println("[Mc264PillarKFcTest] PASS (" + checks + " checks)");
    }
}