package com.marrow.hostcore;

import com.marrow.hostcore.InputDpiNormalizer.MousePos;
import com.marrow.hostcore.InputDpiNormalizer.Viewport;
import com.marrow.hostcore.RenderFrameSync.CameraOverride;
import com.marrow.hostcore.RenderFrameSync.Snapshot;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.invoke.MethodHandles;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 standalone test suite for {@link InputDpiNormalizer},
 * {@link RenderFrameSync}, and {@link SoundCommandQueue}.
 */
public final class InputDpiSyncTest {
    private static int passed;

    private InputDpiSyncTest() {
    }

    /** Runs all verification checks and exits with status 0 on success. */
    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("mock boom", "AL error 0xa003 playing asset=0x64", "injected sourcef failure",
            "injected stop failure", "transient stop failure", "stop failed after nested replacement", "stopAll failure #");
        testRetinaViewportAndMouse();
        testLwjgl2ViewportAndNoDoubleDivision();
        testAutoAndExplicitGuiScale();
        testLwjgl2WheelAndScrollEncoding();
        testCharAndKeyEventEncoding();
        testSdlInput();
        testEscapeSinglePressConsume();
        testInputHostFrameWrite();
        testLogicalActionAndInputWriteAbi();
        testRenderFrameSyncStateAndHostFrame();
        testCameraOverrideAndFiniteGuards();
        testRejectedHostFrameClearsStaleCameraOverride();
        testCreativeStateJsonAndDriverWiring();
        System.out.println("[InputDpiSyncTest] ALL " + passed + " CHECKS PASSED");
    }

    private static void testSdlInput() {
        for (int i = 0; i < 26; i++) {
            eq(InputDpiNormalizer.sdlKey(4 + i), 'A' + i, "SDL letter " + i);
        }
        eq(InputDpiNormalizer.sdlKey(39), '0', "SDL zero");
        eq(InputDpiNormalizer.sdlKey(40), 257, "SDL Return");
        eq(InputDpiNormalizer.sdlKey(41), InputDpiNormalizer.KEY_ESCAPE, "SDL Escape");
        eq(InputDpiNormalizer.sdlKey(43), 258, "SDL Tab");
        eq(InputDpiNormalizer.sdlKey(63), 295, "SDL F6");
        eq(InputDpiNormalizer.sdlKey(66), 298, "SDL F9");
        eq(InputDpiNormalizer.sdlKey(79), 262, "SDL right arrow");
        eq(InputDpiNormalizer.sdlKey(224), 341, "SDL left control");
        eq(InputDpiNormalizer.sdlKey(500), -1, "unknown scan must not alias a shortcut");
        eq(InputDpiNormalizer.sdlMods(0x82), InputDpiNormalizer.MOD_CTRL | InputDpiNormalizer.MOD_SHIFT, "right modifiers");
        eq(InputDpiNormalizer.sdlMods(0x3000), 0, "lock flags are not modifiers");
        eq(InputDpiNormalizer.sdlButton(1), 0, "SDL left button");
        eq(InputDpiNormalizer.sdlButton(2), 2, "SDL middle button");
        eq(InputDpiNormalizer.sdlButton(3), 1, "SDL right button");
        eq(InputDpiNormalizer.sdlButton(0), -1, "invalid SDL button");

        // Exact GLFW <-> SDL3 round-trip across every mapped scancode, modifier bitmask, and button.
        int mappedScans = 0;
        for (int scan = 0; scan < 512; scan++) {
            int glfw = InputDpiNormalizer.sdlKey(scan);
            if (glfw != -1) {
                mappedScans++;
                eq(InputDpiNormalizer.glfwToSdlScancode(glfw), scan, "round-trip scan " + scan + " -> glfw " + glfw);
            }
        }
        int mappedGlfw = 0;
        for (int glfw = 0; glfw < 512; glfw++) {
            int scan = InputDpiNormalizer.glfwToSdlScancode(glfw);
            if (scan != -1) {
                mappedGlfw++;
                eq(InputDpiNormalizer.sdlKey(scan), glfw, "round-trip glfw " + glfw + " -> scan " + scan);
            }
        }
        eq(mappedGlfw, mappedScans, "sdlKey and glfwToSdlScancode are a strict bijection");
        eq(InputDpiNormalizer.glfwToSdlScancode(-1), -1, "negative GLFW key");
        eq(InputDpiNormalizer.glfwToSdlScancode(999), -1, "unknown GLFW key");

        eq(InputDpiNormalizer.glfwToSdlMods(InputDpiNormalizer.MOD_SHIFT), 0x0001, "GLFW shift -> SDL LSHIFT");
        eq(InputDpiNormalizer.glfwToSdlMods(InputDpiNormalizer.MOD_CTRL), 0x0040, "GLFW ctrl -> SDL LCTRL");
        eq(InputDpiNormalizer.glfwToSdlMods(InputDpiNormalizer.MOD_ALT), 0x0100, "GLFW alt -> SDL LALT");
        eq(InputDpiNormalizer.glfwToSdlMods(InputDpiNormalizer.MOD_SUPER), 0x0400, "GLFW super -> SDL LGUI");
        for (int m = 0; m <= InputDpiNormalizer.MOD_MASK; m++) {
            int sdlM = InputDpiNormalizer.glfwToSdlMods(m);
            eq(InputDpiNormalizer.sdlMods(sdlM), m, "round-trip mods " + m);
        }

        eq(InputDpiNormalizer.glfwToSdlButton(0), 1, "GLFW left -> SDL 1");
        eq(InputDpiNormalizer.glfwToSdlButton(1), 3, "GLFW right -> SDL 3");
        eq(InputDpiNormalizer.glfwToSdlButton(2), 2, "GLFW middle -> SDL 2");
        for (int b = 0; b < 32; b++) {
            int sdlB = InputDpiNormalizer.glfwToSdlButton(b);
            eq(InputDpiNormalizer.sdlButton(sdlB), b, "round-trip GLFW button " + b);
        }
        for (int sb = 1; sb <= 32; sb++) {
            int b = InputDpiNormalizer.sdlButton(sb);
            eq(InputDpiNormalizer.glfwToSdlButton(b), sb, "round-trip SDL button " + sb);
        }
        eq(InputDpiNormalizer.glfwToSdlButton(-1), -1, "negative GLFW button");
        eq(InputDpiNormalizer.glfwToSdlButton(32), -1, "out-of-range GLFW button");
    }

    private static void testRetinaViewportAndMouse() {
        Viewport vp4 = InputDpiNormalizer.normalizeGlfwViewport(2560, 1600, 1280, 800, 4);
        eq(vp4.fbWidth, 2560, "Retina fbWidth");
        eq(vp4.fbHeight, 1600, "Retina fbHeight");
        eq(vp4.winWidth, 2560, "Retina winWidth must equal physical fbWidth");
        eq(vp4.winHeight, 1600, "Retina winHeight must equal physical fbHeight");
        eq(vp4.rawWindowWidth, 1280, "Retina rawWindowWidth");
        eq(vp4.rawWindowHeight, 800, "Retina rawWindowHeight");
        eq(vp4.intGuiScale, 4, "Retina explicit scale 4");
        eqf(vp4.guiScale, 4.0f, "Retina guiScale float");
        eq(vp4.logicalWidth, 640, "Retina logicalWidth 2560/4");
        eq(vp4.logicalHeight, 400, "Retina logicalHeight 1600/4");
        eqf(vp4.dpiScaleX, 2.0f, "Retina dpiScaleX");
        eqf(vp4.dpiScaleY, 2.0f, "Retina dpiScaleY");

        Viewport vpAuto = InputDpiNormalizer.normalizeGlfwViewport(2560, 1600, 1280, 800, 0);
        eq(vpAuto.intGuiScale, 6, "Retina Auto scale 6 (2560/6=426, 1600/6=266)");
        eq(vpAuto.logicalWidth, 427, "Retina Auto logicalWidth ceil(2560/6)");
        eq(vpAuto.logicalHeight, 267, "Retina Auto logicalHeight ceil(1600/6)");

        MousePos center = InputDpiNormalizer.normalizeGlfwMouse(640.0, 400.0, vp4);
        eqf(center.x, 1280.0f, "Retina mouse center X scaled 2x");
        eqf(center.y, 800.0f, "Retina mouse center Y scaled 2x");

        MousePos logicalCenter = center.toLogical(vp4.intGuiScale);
        eqf(logicalCenter.x, 320.0f, "Retina logical center X = 1280/4");
        eqf(logicalCenter.y, 200.0f, "Retina logical center Y = 800/4");

        MousePos edge = InputDpiNormalizer.normalizeGlfwMouse(1280.0, 800.0, 2560, 1600, 1280, 800);
        eqf(edge.x, 2559.0f, "Retina mouse X clamped to fbW - 1");
        eqf(edge.y, 1599.0f, "Retina mouse Y clamped to fbH - 1");

        MousePos neg = InputDpiNormalizer.normalizeGlfwMouse(-12.5, -0.1, vp4);
        eqf(neg.x, 0.0f, "Retina mouse negative X clamped to 0");
        eqf(neg.y, 0.0f, "Retina mouse negative Y clamped to 0");

        MousePos bad = InputDpiNormalizer.normalizeGlfwMouse(Double.NaN, Double.POSITIVE_INFINITY, vp4);
        eqf(bad.x, 0.0f, "NaN mouse X fails closed to 0");
        eqf(bad.y, 0.0f, "Inf mouse Y fails closed to 0");

        MousePos tiny = InputDpiNormalizer.normalizeGlfwMouse(5.0, 5.0, 1, 1, 1, 1);
        eqf(tiny.x, 0.0f, "1x1 fb mouse X clamped to 0");
        eqf(tiny.y, 0.0f, "1x1 fb mouse Y clamped to 0");
    }

    private static void testLwjgl2ViewportAndNoDoubleDivision() {
        Viewport vp = InputDpiNormalizer.normalizeLwjgl2Viewport(1920, 1080, 1.0f, 4);
        eq(vp.fbWidth, 1920, "1.7.10 physical fbWidth");
        eq(vp.fbHeight, 1080, "1.7.10 physical fbHeight");
        eq(vp.winWidth, 1920, "1.7.10 winWidth must remain physical 1920");
        eq(vp.winHeight, 1080, "1.7.10 winHeight must remain physical 1080");
        eq(vp.intGuiScale, 4, "1.7.10 intGuiScale");
        eq(vp.logicalWidth, 480, "1.7.10 logicalWidth must be 480 (never 120)");
        eq(vp.logicalHeight, 270, "1.7.10 logicalHeight must be 270");
        check(vp.logicalWidth != 120, "1.7.10 logicalWidth must never be double-divided to 120");

        // Simulate runtime dividing HF_WIN_WIDTH once by HF_GUI_SCALE.
        int runtimeLogicalW = (int) (vp.winWidth / vp.guiScale);
        int runtimeLogicalH = (int) (vp.winHeight / vp.guiScale);
        eq(runtimeLogicalW, 480, "Runtime single division of HF_WIN_WIDTH gives 480");
        eq(runtimeLogicalH, 270, "Runtime single division of HF_WIN_HEIGHT gives 270");

        // LWJGL 2 bottom-up Y inversion with exact [0, fbH - 1] bounds.
        MousePos bottomLeft = InputDpiNormalizer.normalizeLwjgl2Mouse(0, 0, 1920, 1080);
        eqf(bottomLeft.x, 0.0f, "LWJGL2 bottom-left X");
        eqf(bottomLeft.y, 1079.0f, "LWJGL2 bottom-left Y flips to fbH - 1");

        MousePos topRight = InputDpiNormalizer.normalizeLwjgl2Mouse(1919, 1079, 1920, 1080);
        eqf(topRight.x, 1919.0f, "LWJGL2 top-right X");
        eqf(topRight.y, 0.0f, "LWJGL2 top-right Y flips to 0");

        // Scaled LWJGL 2 display (e.g. macOS pixelScale = 2.0f).
        Viewport retina17 = InputDpiNormalizer.normalizeLwjgl2Viewport(1280, 800, 2.0f, 4);
        eq(retina17.fbWidth, 2560, "LWJGL2 pixelScale 2x fbWidth");
        eq(retina17.fbHeight, 1600, "LWJGL2 pixelScale 2x fbHeight");
        MousePos topLeft17 = InputDpiNormalizer.normalizeLwjgl2Mouse(0, 799, retina17);
        eqf(topLeft17.x, 0.0f, "LWJGL2 2x top-left X");
        eqf(topLeft17.y, 0.0f, "LWJGL2 2x top-left Y");

        // Invalid pixelScale falls back safely to 1.0f.
        Viewport badScale = InputDpiNormalizer.normalizeLwjgl2Viewport(1920, 1080, Float.NaN, 2);
        eq(badScale.fbWidth, 1920, "LWJGL2 NaN pixelScale falls back to 1.0f");
        Viewport zeroScale = InputDpiNormalizer.normalizeLwjgl2Viewport(1920, 1080, 0.0f, 2);
        eq(zeroScale.fbHeight, 1080, "LWJGL2 zero pixelScale falls back to 1.0f");
    }

    private static void testAutoAndExplicitGuiScale() {
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 0), 4, "Auto 1920x1080 -> 4");
        eq(InputDpiNormalizer.computeIntGuiScale(1280, 720, 0), 3, "Auto 1280x720 -> 3");
        eq(InputDpiNormalizer.computeIntGuiScale(854, 480, 0), 2, "Auto 854x480 -> 2");
        eq(InputDpiNormalizer.computeIntGuiScale(640, 480, 0), 2, "Auto 640x480 -> 2");
        eq(InputDpiNormalizer.computeIntGuiScale(320, 240, 0), 1, "Auto 320x240 -> 1");
        eq(InputDpiNormalizer.computeIntGuiScale(160, 120, 0), 1, "Auto 160x120 -> 1");
        eq(InputDpiNormalizer.computeIntGuiScale(0, -10, 0), 1, "Auto degenerate -> 1");
        eq(InputDpiNormalizer.computeIntGuiScale(2560, 1600, 0), 6, "Auto 2560x1600 -> 6");
        eq(InputDpiNormalizer.computeIntGuiScale(3840, 2160, 0), 6, "Auto 3840x2160 capped at 6");
        eq(InputDpiNormalizer.computeIntGuiScale(1280, 720, 0, true), 2, "Auto 720p forceUnicode even -> 2");
        eq(InputDpiNormalizer.computeIntGuiScale(320, 240, 0, true), 1, "Auto 320x240 forceUnicode stays 1");
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 1), 1, "Explicit scale 1");
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 2), 2, "Explicit scale 2");
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 3), 3, "Explicit scale 3");
        eq(InputDpiNormalizer.computeIntGuiScale(640, 480, 6), 2, "Explicit scale 6 clamped to fit 640x480");
        eq(InputDpiNormalizer.computeIntGuiScale(3840, 2160, 99), 6, "Explicit scale 99 clamped to MAX_GUI_SCALE 6");
    }

    private static void testLwjgl2WheelAndScrollEncoding() {
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(120), 1.0f, "LWJGL2 dwheel 120 -> +1.0f");
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(-240), -2.0f, "LWJGL2 dwheel -240 -> -2.0f");
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(60), 0.5f, "LWJGL2 dwheel 60 -> +0.5f");
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(0), 0.0f, "LWJGL2 dwheel 0 -> 0.0f");

        InputDpiNormalizer norm = new InputDpiNormalizer();
        AtomicInteger calls = new AtomicInteger();
        norm.beginFrame();
        float first = norm.sampleLwjgl2WheelOnce(() -> {
            calls.incrementAndGet();
            return 120;
        });
        float second = norm.sampleLwjgl2WheelOnce(() -> {
            calls.incrementAndGet();
            return 120;
        });
        eqf(first, 1.0f, "First wheel sample in frame returns +1.0f");
        eqf(second, 0.0f, "Second wheel sample in same frame returns 0.0f");
        eq(calls.get(), 1, "Mouse.getDWheel supplier called strictly once per frame");
        check(norm.isWheelSampledThisFrame(), "wheelSampledThisFrame latched");

        norm.beginFrame();
        float nextFrame = norm.sampleLwjgl2WheelOnce(() -> {
            calls.incrementAndGet();
            return -240;
        });
        eqf(nextFrame, -2.0f, "Next frame sample returns -2.0f");
        eq(calls.get(), 2, "Supplier called again after beginFrame()");

        int mods = InputDpiNormalizer.MOD_SHIFT | InputDpiNormalizer.MOD_CTRL | 0x80;
        byte[] ev = InputDpiNormalizer.encodeScrollEvent(0.25f, first, mods);
        check(ev != null && ev.length == 16, "EV_SCROLL payload is 16 bytes");
        eq(readU16Le(ev, 0), InputDpiNormalizer.EV_SCROLL, "EV_SCROLL kind");
        eq(readU16Le(ev, 2), InputDpiNormalizer.MOD_SHIFT | InputDpiNormalizer.MOD_CTRL, "EV_SCROLL mods masked");
        eqf(Float.intBitsToFloat(readI32Le(ev, 4)), 0.25f, "EV_SCROLL dx_f32 bits");
        eqf(Float.intBitsToFloat(readI32Le(ev, 8)), 1.0f, "EV_SCROLL dy_f32 bits (never +121)");
        eq(readI32Le(ev, 12), 0, "EV_SCROLL c == 0");

        check(InputDpiNormalizer.encodeScrollEvent(0.0f, 0.0f, 0) == null, "Zero scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(-0.0f, -0.0f, 0) == null, "Negative zero scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(Float.NaN, 1.0f, 0) == null, "NaN dx scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(0.0f, Float.POSITIVE_INFINITY, 0) == null, "Inf dy scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(0.0f, Float.NEGATIVE_INFINITY, 0) == null, "-Inf dy scroll rejected");

        byte[] canonNegZero = InputDpiNormalizer.encodeScrollEvent(-0.0f, 1.0f, 0);
        check(canonNegZero != null, "Non-zero dy with -0.0f dx accepted");
        eq(readI32Le(canonNegZero, 4), 0, "-0.0f dx canonicalized to +0.0f bits");
    }

    private static void testCharAndKeyEventEncoding() {
        int[] valid = { 0x20, 'A', 'z', 0x7E, 0x00E9, 0x4E2D, 0x1F600, 0x10FFFF };
        int allMods = InputDpiNormalizer.packKeyMods(true, true, true, true);
        eq(allMods, 0x0F, "All 4 modifier bits packed");
        for (int cp : valid) {
            check(InputDpiNormalizer.isValidCharCodepoint(cp), "Valid codepoint 0x" + Integer.toHexString(cp));
            byte[] ev = InputDpiNormalizer.encodeCharEvent(cp, allMods | 0xF0);
            check(ev != null && ev.length == 16, "EV_CHAR encoded to 16 bytes");
            eq(readU16Le(ev, 0), InputDpiNormalizer.EV_CHAR, "EV_CHAR kind");
            eq(readU16Le(ev, 2), 0x0F, "EV_CHAR mods masked to 0x0F");
            eq(readI32Le(ev, 4), cp, "EV_CHAR codepoint");
            eq(readI32Le(ev, 8), 0, "EV_CHAR b == 0");
            eq(readI32Le(ev, 12), 0, "EV_CHAR c == 0");
        }

        int[] invalid = {
            Integer.MIN_VALUE, -1, 0x00, 0x09, 0x0A, 0x0D, 0x1B, 0x1F,
            0x7F, 0xD800, 0xDBFF, 0xDC00, 0xDFFF, 0x110000, Integer.MAX_VALUE
        };
        byte[] sentinel = new byte[16];
        Arrays.fill(sentinel, (byte) 0x5A);
        for (int cp : invalid) {
            check(!InputDpiNormalizer.isValidCharCodepoint(cp), "Invalid codepoint 0x" + Integer.toHexString(cp));
            byte[] buf = Arrays.copyOf(sentinel, sentinel.length);
            check(!InputDpiNormalizer.encodeCharEvent(cp, 0, buf, 0), "Rejected EV_CHAR returns false");
            check(Arrays.equals(buf, sentinel), "Rejected EV_CHAR leaves buffer untouched");
        }

        byte[] keyBuf = new byte[16];
        check(InputDpiNormalizer.encodeKeyEvent(
                InputDpiNormalizer.KEY_ESCAPE,
                InputDpiNormalizer.KEY_ACTION_PRESS,
                1,
                InputDpiNormalizer.MOD_ALT,
                keyBuf,
                0), "EV_KEY press encoded");
        eq(readU16Le(keyBuf, 0), InputDpiNormalizer.EV_KEY, "EV_KEY kind");
        eq(readU16Le(keyBuf, 2), InputDpiNormalizer.MOD_ALT, "EV_KEY mods");
        eq(readI32Le(keyBuf, 4), 256, "EV_KEY KEY_ESCAPE");
        eq(readI32Le(keyBuf, 8), 1, "EV_KEY action press");
        eq(readI32Le(keyBuf, 12), 1, "EV_KEY scancode");
        check(!InputDpiNormalizer.encodeKeyEvent(65, 3, 0, 0, keyBuf, 0), "EV_KEY rejects action 3");

        byte[] btnBuf = new byte[16];
        check(InputDpiNormalizer.encodeMouseButtonEvent(0, 1, InputDpiNormalizer.MOD_SUPER, btnBuf, 0), "EV_MOUSE_BTN encoded");
        eq(readU16Le(btnBuf, 0), InputDpiNormalizer.EV_MOUSE_BTN, "EV_MOUSE_BTN kind");
        eq(readU16Le(btnBuf, 2), InputDpiNormalizer.MOD_SUPER, "EV_MOUSE_BTN mods");
        check(!InputDpiNormalizer.encodeMouseButtonEvent(-1, 1, 0, btnBuf, 0), "EV_MOUSE_BTN rejects negative button");

        // Packed bound ACTION_* bitmask in EventRecord.b bits 2..31 (#1040).
        int multiMask = (1 << 0) | (1 << 7) | (1 << 20);
        eq(InputDpiNormalizer.packInputEventAction(0, 0), 0, "pack (0, 0) stays 0");
        eq(InputDpiNormalizer.packInputEventAction(1, 0), 1, "pack (1, 0) stays 1");
        eq(InputDpiNormalizer.packInputEventAction(2, 0), 2, "pack (2, 0) stays 2");
        for (int act = 0; act <= 2; act++) {
            int packed = InputDpiNormalizer.packInputEventAction(act, multiMask | ~HostAbi.ACTION_VALID_MASK);
            eq(InputDpiNormalizer.unpackInputEventAction(packed), act, "unpack action " + act);
            eq(InputDpiNormalizer.unpackInputEventActionMask(packed), multiMask, "unpack masked actionMask " + act);
        }
        eq(InputDpiNormalizer.unpackInputEventAction(-4), 0, "unpack negative b action");
        eq(InputDpiNormalizer.unpackInputEventActionMask(-4), HostAbi.ACTION_VALID_MASK, "unpack negative b mask");
        check(InputDpiNormalizer.encodeKeyEvent(82, InputDpiNormalizer.KEY_ACTION_PRESS, 21, 0,
                multiMask | 0x8000_0000, keyBuf, 0), "EV_KEY with actionMask encoded");
        eq(InputDpiNormalizer.unpackInputEventAction(readI32Le(keyBuf, 8)),
                InputDpiNormalizer.KEY_ACTION_PRESS, "EV_KEY packed action");
        eq(InputDpiNormalizer.unpackInputEventActionMask(readI32Le(keyBuf, 8)),
                multiMask, "EV_KEY packed actionMask");
        check(!InputDpiNormalizer.encodeKeyEvent(82, 3, 21, 0, multiMask, keyBuf, 0),
                "EV_KEY with actionMask rejects action 3");
        check(InputDpiNormalizer.encodeMouseButtonEvent(0, InputDpiNormalizer.KEY_ACTION_RELEASE, 0,
                HostAbi.ACTION_VALID_MASK, btnBuf, 0), "EV_MOUSE_BTN release with actionMask encoded");
        eq(InputDpiNormalizer.unpackInputEventAction(readI32Le(btnBuf, 8)),
                InputDpiNormalizer.KEY_ACTION_RELEASE, "EV_MOUSE_BTN packed release");
        eq(InputDpiNormalizer.unpackInputEventActionMask(readI32Le(btnBuf, 8)),
                HostAbi.ACTION_VALID_MASK, "EV_MOUSE_BTN packed full actionMask");
        check(!InputDpiNormalizer.encodeMouseButtonEvent(0, 2, 0, multiMask, btnBuf, 0),
                "EV_MOUSE_BTN with actionMask rejects action 2");
    }

    private static void testEscapeSinglePressConsume() {
        InputDpiNormalizer norm = new InputDpiNormalizer();
        check(!norm.isEscapeConsumedThisPress(), "ESC initially not consumed");
        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_REPEAT), "Stray ESC repeat ignored");
        check(!norm.isEscapeConsumedThisPress(), "Stray ESC repeat does not set latch");

        check(norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_PRESS), "First ESC press consumed");
        check(norm.isEscapeConsumedThisPress(), "ESC latch set after first press");
        check(norm.shouldSuppressVanillaEscape(InputDpiNormalizer.KEY_ACTION_PRESS), "Suppress vanilla press");
        check(norm.shouldSuppressVanillaEscape(InputDpiNormalizer.KEY_ACTION_REPEAT), "Suppress vanilla repeat");
        check(!norm.shouldSuppressVanillaEscape(InputDpiNormalizer.KEY_ACTION_RELEASE), "Do not suppress release");

        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_PRESS), "Duplicate ESC press rejected");
        check(!norm.tryConsumeEscapePress(), "Direct duplicate consume rejected");
        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_REPEAT), "ESC repeat while held rejected");

        // beginFrame must not clear ESC latch before release.
        norm.beginFrame();
        check(norm.isEscapeConsumedThisPress(), "beginFrame preserves ESC latch");

        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_RELEASE), "ESC release does not trigger close");
        check(!norm.isEscapeConsumedThisPress(), "ESC release clears latch");

        check(norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_PRESS), "Second ESC press after release consumed");
        norm.resetEscapeState();
        check(!norm.isEscapeConsumedThisPress(), "resetEscapeState clears latch");
    }

    private static void testInputHostFrameWrite() {
        InputDpiNormalizer norm = new InputDpiNormalizer();
        norm.updateGlfwViewport(2560, 1600, 1280, 800, 4);
        norm.updateGlfwMouse(100.0, 200.0);
        norm.setKeyMods(true, false, true, false);
        norm.updateModifierKey(InputDpiNormalizer.MOD_SUPER, true);
        norm.updateModifierKey(InputDpiNormalizer.MOD_SHIFT, false);
        eq(norm.getKeyModsMask(), InputDpiNormalizer.MOD_ALT | InputDpiNormalizer.MOD_SUPER, "Modifier update");

        // Use BIG_ENDIAN with non-zero position to ensure explicit LE writes never mutate buffer state.
        ByteBuffer buf = ByteBuffer.allocate(4096).order(ByteOrder.BIG_ENDIAN);
        buf.position(7);
        buf.limit(1024);
        // Pre-fill stale scroll deltas to prove writeToHostFrame clears them to 0.
        buf.putFloat(InputDpiNormalizer.HF_SCROLL_DY, 120.0f);
        norm.writeToHostFrame(buf, 0);
        eq(buf.position(), 7, "Buffer position preserved");
        eq(buf.limit(), 1024, "Buffer limit preserved");
        check(buf.order() == ByteOrder.BIG_ENDIAN, "Buffer order preserved");

        ByteBuffer tooSmall = ByteBuffer.allocate(4096);
        tooSmall.limit(100);
        boolean smallThrew = false;
        try {
            norm.writeToHostFrame(tooSmall, 0);
        } catch (IllegalArgumentException expected) {
            smallThrew = true;
        }
        check(smallThrew, "Buffer limit below MIN_HOST_FRAME_BYTES throws IllegalArgumentException");

        ByteBuffer le = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        le.clear();
        eq(le.getInt(InputDpiNormalizer.HF_FB_WIDTH), 2560, "HF_FB_WIDTH");
        eq(le.getInt(InputDpiNormalizer.HF_FB_HEIGHT), 1600, "HF_FB_HEIGHT");
        eq(le.getInt(InputDpiNormalizer.HF_WIN_WIDTH), 2560, "HF_WIN_WIDTH");
        eq(le.getInt(InputDpiNormalizer.HF_WIN_HEIGHT), 1600, "HF_WIN_HEIGHT");
        eqf(le.getFloat(InputDpiNormalizer.HF_GUI_SCALE), 4.0f, "HF_GUI_SCALE");
        eqf(le.getFloat(InputDpiNormalizer.HF_MOUSE_X), 200.0f, "HF_MOUSE_X");
        eqf(le.getFloat(InputDpiNormalizer.HF_MOUSE_Y), 400.0f, "HF_MOUSE_Y");
        eqf(le.getFloat(InputDpiNormalizer.HF_SCROLL_DX), 0.0f, "HF_SCROLL_DX cleared");
        eqf(le.getFloat(InputDpiNormalizer.HF_SCROLL_DY), 0.0f, "HF_SCROLL_DY cleared");
        eq(le.get(InputDpiNormalizer.HF_KEY_MODS_MASK) & 0xFF, 0x0C, "HF_KEY_MODS_MASK");
    }

    private static void testRenderFrameSyncStateAndHostFrame() {
        RenderFrameSync sync = new RenderFrameSync();
        check(!sync.hasValidTextures(), "Initially textures are 0");
        sync.setTargets(3, 17, 29);
        check(sync.hasValidTextures(), "Valid texture handles detected");
        eq(sync.getMainFboId(), 3, "mainFboId");
        eq(sync.getTerrainAtlasTexId(), 17, "terrainAtlasTexId");
        eq(sync.getLightmapTexId(), 29, "lightmapTexId");

        eqf(RenderFrameSync.computeDepthFarFromRenderDistance(12), 768.0f, "depthFar 12 chunks = 768");
        eqf(RenderFrameSync.computeDepthFarFromRenderDistance(0), 64.0f, "depthFar min 1 chunk = 64");
        check(sync.setDepthRange(0.05f, 768.0f), "Valid depth range");
        check(!sync.setDepthRange(0.0f, 100.0f), "Reject zero depthNear");
        check(!sync.setDepthRange(10.0f, 10.0f), "Reject depthFar == depthNear");
        check(!sync.setDepthRange(0.05f, Float.NaN), "Reject NaN depthFar");
        eqf(sync.getDepthFar(), 768.0f, "depthFar unchanged after invalid call");

        eq(RenderFrameSync.HF_RENDER_DISTANCE, 0x1F8, "HF_RENDER_DISTANCE offset == 0x1F8");
        eq(RenderFrameSync.HF_RENDER_DISTANCE, (int) HostAbi.HF_RENDER_DISTANCE,
                "HF_RENDER_DISTANCE matches HostAbi");
        eqf(sync.getRenderDistanceBlocks(), 0.0f, "renderDistanceBlocks default == 0");
        sync.setRenderDistanceBlocks(192.0f);
        eqf(sync.getRenderDistanceBlocks(), 192.0f, "renderDistanceBlocks positive value");
        float[] badRenderDistances = new float[] {
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.0f, -0.0f, -16.0f
        };
        for (int i = 0; i < badRenderDistances.length; i++) {
            sync.setRenderDistanceBlocks(192.0f);
            sync.setRenderDistanceBlocks(badRenderDistances[i]);
            eq(Float.floatToRawIntBits(sync.getRenderDistanceBlocks()), 0,
                    "renderDistanceBlocks sanitized to +0.0f for index " + i);
        }
        sync.setRenderDistanceBlocks(192.0f);

        sync.setEyeInWater(RenderFrameSync.EYE_IN_WATER);
        check(sync.isEyeInWater(), "eyeInWater nonzero");
        eq(sync.getEyeInWater(), 1, "eyeInWater == 1");
        sync.setEyeInWater(-5);
        eq(sync.getEyeInWater(), 0, "negative eyeInWater clamped to 0");
        sync.setEyeInWater(RenderFrameSync.EYE_IN_LAVA);

        check(sync.setCamera(10.5, 64.0, -20.25, 90.0f, -15.0f), "Initial camera");
        eqd(sync.getPrevCamX(), 10.5, "Initial prevCam equals initial cam");
        check(sync.setCamera(11.5, 65.0, -21.25, 95.0f, 120.0f), "Second camera");
        eqd(sync.getPrevCamX(), 10.5, "prevCam tracks prior frame cam");
        eqf(sync.getPitch(), 90.0f, "Pitch clamped to +90");
        check(!sync.setCamera(Double.NaN, 0.0, 0.0, 0.0f, 0.0f), "NaN camX rejected");
        eqd(sync.getCamX(), 11.5, "camX preserved after NaN reject");

        check(sync.setFovDeg(80.0f), "Base FOV 80");
        check(sync.setPartialTick(1.5f), "partialTick clamped");
        eqf(sync.getPartialTick(), 1.0f, "partialTick <= 1.0");
        check(!sync.setPartialTick(Float.NaN), "NaN partialTick rejected");

        float[] mv = new float[16];
        float[] proj = new float[16];
        float[] vp = new float[16];
        for (int i = 0; i < 16; i++) {
            mv[i] = i + 1.0f;
            proj[i] = (i + 1) * 2.0f;
            vp[i] = (i + 1) * 3.0f;
        }
        check(sync.setModelView(mv), "Valid modelView");
        check(sync.setProjection(proj), "Valid projection");
        check(sync.setViewProj(vp), "Valid viewProj");
        mv[0] = 999.0f;
        eqf(sync.getModelViewCopy()[0], 1.0f, "Defensive copy on setModelView");

        float[] badMat = Arrays.copyOf(proj, 16);
        badMat[15] = Float.POSITIVE_INFINITY;
        check(!sync.setProjection(badMat), "Non-finite matrix rejected");
        eqf(sync.getProjectionCopy()[15], 32.0f, "Projection unchanged after rejection");

        Snapshot snap = sync.toImmutableSnapshot();
        sync.setTargets(99, 99, 99);
        eq(snap.terrainAtlasTexId, 17, "Snapshot is immutable");
        eqf(snap.renderDistanceBlocks, 192.0f, "Snapshot preserves renderDistanceBlocks");
        eqf(snap.getViewProjCopy()[15], 48.0f, "Snapshot preserves viewProj");

        sync.setTargets(3, 17, 29);
        ByteBuffer frame = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        sync.writeToHostFrame(frame, 0);
        eqf(frame.getFloat(RenderFrameSync.HF_PARTIAL_TICK), 1.0f, "HF_PARTIAL_TICK");
        eqf(frame.getFloat(RenderFrameSync.HF_FOV_DEG), 80.0f, "HF_FOV_DEG");
        eq(frame.getInt(RenderFrameSync.HF_MAIN_FBO_ID), 3, "HF_MAIN_FBO_ID");
        eq(frame.getInt(RenderFrameSync.HF_LIGHTMAP_TEX_ID), 29, "HF_LIGHTMAP_TEX_ID");
        eq(frame.getInt(RenderFrameSync.HF_TERRAIN_ATLAS_TEX), 17, "HF_TERRAIN_ATLAS_TEX");
        eqd(frame.getDouble(RenderFrameSync.HF_CAM_POS), 11.5, "HF_CAM_POS.x");
        eqd(frame.getDouble(RenderFrameSync.HF_PREV_CAM_POS), 10.5, "HF_PREV_CAM_POS.x");
        eqf(frame.getFloat(RenderFrameSync.HF_CAM_YAW), 95.0f, "HF_CAM_YAW");
        eqf(frame.getFloat(RenderFrameSync.HF_CAM_PITCH), 90.0f, "HF_CAM_PITCH");
        eq(frame.getInt(RenderFrameSync.HF_EYE_IN_WATER), RenderFrameSync.EYE_IN_LAVA, "HF_EYE_IN_WATER");
        eqf(frame.getFloat(RenderFrameSync.HF_DEPTH_FAR), 768.0f, "HF_DEPTH_FAR");
        eqf(frame.getFloat(RenderFrameSync.HF_RENDER_DISTANCE), 192.0f, "HF_RENDER_DISTANCE");
        eqf(frame.getFloat(RenderFrameSync.HF_GBUFFER_MV), 1.0f, "HF_GBUFFER_MV[0]");
        eqf(frame.getFloat(RenderFrameSync.HF_GBUFFER_PROJ + 60), 32.0f, "HF_GBUFFER_PROJ[15]");
        eqf(frame.getFloat(RenderFrameSync.UBO_CAM_POS), 11.5f, "UBO_CAM_POS.x");
        eqf(frame.getFloat(RenderFrameSync.UBO_NEAR_PLANE), 0.05f, "UBO_NEAR_PLANE");
        eqf(frame.getFloat(RenderFrameSync.UBO_FAR_PLANE), 768.0f, "UBO_FAR_PLANE");

        sync.setRenderDistanceBlocks(Float.NaN);
        sync.writeToHostFrame(frame, 0);
        eq(frame.getInt(RenderFrameSync.HF_RENDER_DISTANCE), 0, "HF_RENDER_DISTANCE sanitized NaN -> +0.0f");
        sync.setRenderDistanceBlocks(256.0f);
        sync.reset();
        eqf(sync.getRenderDistanceBlocks(), 0.0f, "reset clears renderDistanceBlocks");
        eq(sync.getTerrainAtlasTexId(), 0, "reset clears terrainAtlasTexId");
        eqf(sync.getModelViewCopy()[0], 1.0f, "reset restores identity");
    }

    private static void testCameraOverrideAndFiniteGuards() {
        RenderFrameSync sync = new RenderFrameSync();
        sync.setCamera(1.0, 2.0, 3.0, 10.0f, 20.0f);
        sync.setFovDeg(80.0f);

        // Inactive override leaves camera untouched.
        check(!sync.applyCameraOverride(new CameraOverride(false, 50.0, 60.0, 70.0, 0.0f, 0.0f, 0.5f)),
                "Inactive override not applied");
        eqd(sync.getCamX(), 1.0, "camX unchanged for inactive override");

        // Every NaN/Inf/non-positive FOV field must fail closed without touching state.
        CameraOverride[] invalid = {
            new CameraOverride(true, Double.NaN, 2.0, 3.0, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, Double.POSITIVE_INFINITY, 2.0, 3.0, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, Double.NEGATIVE_INFINITY, 3.0, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, Double.NaN, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, Float.NaN, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, Float.POSITIVE_INFINITY, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, Float.NEGATIVE_INFINITY, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, Float.NaN),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, Float.POSITIVE_INFINITY),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, 0.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, -1.0f)
        };
        for (int i = 0; i < invalid.length; i++) {
            check(!invalid[i].isValid(), "Invalid override #" + i);
            check(!sync.applyCameraOverride(invalid[i]), "Override #" + i + " rejected");
            eqd(sync.getCamX(), 1.0, "camX untouched after invalid #" + i);
            eqd(sync.getCamY(), 2.0, "camY untouched after invalid #" + i);
            eqd(sync.getCamZ(), 3.0, "camZ untouched after invalid #" + i);
            eqf(sync.getYaw(), 10.0f, "yaw untouched after invalid #" + i);
            eqf(sync.getPitch(), 20.0f, "pitch untouched after invalid #" + i);
            eqf(sync.getFovScale(), 1.0f, "fovScale untouched after invalid #" + i);
            check(!sync.isCameraOverrideActive(), "override remains inactive after invalid #" + i);
        }

        // Valid override updates camera and clamps pitch and FOV scale.
        CameraOverride valid = new CameraOverride(true, 100.0, 75.5, -42.0, 180.0f, -140.0f, 0.25f);
        check(sync.applyCameraOverride(valid), "Valid override applied");
        check(sync.isCameraOverrideActive(), "override active");
        eqd(sync.getCamX(), 100.0, "override camX");
        eqd(sync.getCamY(), 75.5, "override camY");
        eqd(sync.getCamZ(), -42.0, "override camZ");
        eqf(sync.getYaw(), 180.0f, "override yaw");
        eqf(sync.getPitch(), -90.0f, "override pitch clamped to -90");
        eqf(sync.getFovScale(), 0.25f, "override fovScale");
        eqf(sync.getEffectiveFovDeg(), 20.0f, "effective FOV = 80 * 0.25 = 20");

        // HostFrame override read/apply (both FOV-only and full OUT_CAMERA_OVERRIDE).
        ByteBuffer frame = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, 0);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.5f);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 0);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "FOV-only frame leaves freecam inactive");
        eqf(sync.getFovScale(), 0.5f, "FOV-only scale applied");
        eqf(sync.getEffectiveFovDeg(), 40.0f, "effective FOV = 80 * 0.5");

        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, RenderFrameSync.OUT_CAMERA_OVERRIDE);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 1);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, 7.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 8, 8.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 16, 9.0);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, -45.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH + 4, 30.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 10.0f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "HostFrame OUT_CAMERA_OVERRIDE applied");
        eqd(sync.getCamX(), 7.0, "HostFrame freecam X");
        eqf(sync.getYaw(), -45.0f, "HostFrame freecam yaw");
        eqf(sync.getPitch(), 30.0f, "HostFrame freecam pitch");
        eqf(sync.getFovScale(), 4.0f, "HostFrame fovScale clamped to MAX_FOV_SCALE 4.0");
        eqf(sync.getEffectiveFovDeg(), 179.0f, "effective FOV clamped to 179");

        // Unchanged active HostFrame override reuses the existing immutable CameraOverride instance.
        CameraOverride beforeReuse = sync.getActiveOverride();
        check(sync.applyOverridesFromHostFrame(frame, 0), "repeated HostFrame override succeeds");
        check(sync.getActiveOverride() == beforeReuse, "unchanged HostFrame override reuses instance");

        // Already-clamped CameraOverride instance is reused directly by applyCameraOverride.
        CameraOverride clamped = new CameraOverride(true, 1.0, 2.0, 3.0, 4.0f, 5.0f, 1.5f);
        check(sync.applyCameraOverride(clamped), "clamped override applied");
        check(sync.getActiveOverride() == clamped, "already-clamped override reused directly");

        // Deactivating clears override back to CameraOverride.INACTIVE.
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 0);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "inactive HostFrame override returns false");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "inactive override returns INACTIVE singleton");
        check(!sync.isCameraOverrideActive(), "cameraOverrideActive cleared");

        // Overflow-safe bounds checks on HostFrame read/write.
        ByteBuffer tinyRead = ByteBuffer.allocate(RenderFrameSync.MIN_HOST_FRAME_READ_BYTES - 1);
        ByteBuffer tinyWrite = ByteBuffer.allocate(RenderFrameSync.MIN_HOST_FRAME_WRITE_BYTES - 1);
        boolean threw = false;
        try { sync.applyOverridesFromHostFrame(tinyRead, 0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "tiny read buffer rejected");
        threw = false;
        try { sync.applyOverridesFromHostFrame(frame, -1); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "negative read offset rejected");
        threw = false;
        try { sync.applyOverridesFromHostFrame(frame, Integer.MAX_VALUE); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "Integer.MAX_VALUE read offset rejected");
        threw = false;
        try { sync.writeToHostFrame(tinyWrite, 0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "tiny write buffer rejected");
        threw = false;
        try { sync.writeToHostFrame(frame, Integer.MAX_VALUE); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "Integer.MAX_VALUE write offset rejected");
    }

    private static void testRejectedHostFrameClearsStaleCameraOverride() {
        RenderFrameSync sync = new RenderFrameSync();
        sync.setFovDeg(80.0f);
        ByteBuffer frame = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);

        // Apply a valid active freecam frame.
        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, RenderFrameSync.OUT_CAMERA_OVERRIDE);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 1);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, 10.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 8, 20.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 16, 30.0);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, 15.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH + 4, -10.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.5f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "valid active freecam frame applied");
        check(sync.isCameraOverrideActive(), "override active after valid frame");
        eqf(sync.getFovScale(), 0.5f, "fovScale set to 0.5");

        // Active frame with NaN yaw and a different valid FOV scale is rejected, keeps prior FOV scale, and clears override.
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, Float.NaN);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 2.0f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "NaN yaw active frame rejected");
        eqf(sync.getFovScale(), 0.5f, "rejected active frame leaves fovScale unchanged");
        eqd(sync.getCamX(), 10.0, "rejected active frame leaves camX unchanged");
        eqf(sync.getYaw(), 15.0f, "rejected active frame leaves yaw unchanged");
        eqf(sync.getPitch(), -10.0f, "rejected active frame leaves pitch unchanged");
        check(!sync.isCameraOverrideActive(), "rejected active frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "rejected active frame clears activeOverride");

        // Re-activate, then reject on invalid position with a different valid FOV scale.
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, 25.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.75f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "re-activated valid freecam frame");
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, Double.POSITIVE_INFINITY);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 1.5f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "infinite X active frame rejected");
        eqf(sync.getFovScale(), 0.75f, "infinite X active frame leaves fovScale unchanged");
        check(!sync.isCameraOverrideActive(), "infinite X active frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "infinite X active frame clears activeOverride");

        // Re-activate, then reject on non-positive FOV scale with valid pose.
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, 12.0);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.8f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "re-activated valid freecam frame before bad FOV");
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.0f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "zero FOV active frame rejected");
        eqf(sync.getFovScale(), 0.8f, "zero FOV active frame leaves fovScale unchanged");
        check(!sync.isCameraOverrideActive(), "zero FOV active frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "zero FOV active frame clears activeOverride");

        // FOV-only frame still applies valid scale even if unused freecam pose holds NaN, and clears active override.
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.9f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "re-activated before FOV-only frame");
        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, 0);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 0);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, Float.NaN);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 1.25f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "FOV-only frame returns false");
        eqf(sync.getFovScale(), 1.25f, "FOV-only frame updates fovScale despite NaN unused pose");
        check(!sync.isCameraOverrideActive(), "FOV-only frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "FOV-only frame clears activeOverride");

        // FOV-only frame with invalid scale leaves prior scale unchanged and keeps override cleared.
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, -0.5f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "invalid FOV-only frame returns false");
        eqf(sync.getFovScale(), 1.25f, "invalid FOV-only frame leaves fovScale unchanged");
        check(!sync.isCameraOverrideActive(), "invalid FOV-only frame leaves cameraOverrideActive false");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "invalid FOV-only frame leaves activeOverride INACTIVE");
    }

    private static boolean hasDiagCode(HostDiagRing diag, String code) {
        List<HostDiagRing.Entry> entries = diag.snapshot();
        for (int i = 0; i < entries.size(); i++) {
            if (code.equals(entries.get(i).code())) {
                return true;
            }
        }
        return false;
    }

    /** Public stub classes used to test SymbolTable MethodHandle binding for 1.21.1 and 26.1.2. */
    public static final class FakeMc21 {
        static final List<FakeSoundInst> played =
                Collections.synchronizedList(new ArrayList<FakeSoundInst>());
        static final List<FakeSoundInst> stopped =
                Collections.synchronizedList(new ArrayList<FakeSoundInst>());
        static volatile boolean stopAllCalled;
        final FakeSoundManager21 sm21 = new FakeSoundManager21();
        final FakeSoundManager26 sm26 = new FakeSoundManager26();

        static volatile boolean throwOnStop;
        static volatile Runnable onStop;
        static volatile Runnable onStopAll;

        static void reset() {
            played.clear();
            stopped.clear();
            stopAllCalled = false;
            throwOnStop = false;
            onStop = null;
            onStopAll = null;
        }

        public FakeSoundManager21 getSm21() {
            return sm21;
        }

        public FakeSoundManager26 getSm26() {
            return sm26;
        }

        public static final class FakeId {
            final String value;

            FakeId(String value) {
                this.value = value;
            }

            public static FakeId tryParse(String s) {
                return s == null || s.isEmpty() ? null : new FakeId(s);
            }

            @Override
            public String toString() {
                return value;
            }
        }

        public static final class FakeSoundEvent {
            final FakeId id;

            FakeSoundEvent(FakeId id) {
                this.id = id;
            }

            public static FakeSoundEvent createVariableRangeEvent(FakeId id) {
                return new FakeSoundEvent(id);
            }
        }

        public enum FakeSoundSource {
            MASTER, MUSIC, RECORDS, WEATHER, BLOCKS, HOSTILE, NEUTRAL, PLAYERS, AMBIENT, VOICE
        }

        public enum FakeAttenuation {
            NONE, LINEAR
        }

        public static final class FakeRandom {
            public static FakeRandom create() {
                return new FakeRandom();
            }
        }

        public enum FakePlayResult {
            STARTED, STARTED_SILENTLY, NOT_STARTED
        }

        public interface FakeSoundIfc {
        }

        public static final class FakeSoundInst implements FakeSoundIfc {
            final String mode;
            final String id;
            final FakeSoundSource source;
            final float volume;
            final float pitch;
            final boolean looping;
            final FakeAttenuation attenuation;
            final double x;
            final double y;
            final double z;
            final boolean relative;

            public FakeSoundInst(
                    FakeSoundEvent ev, FakeSoundSource src, float vol, float pitch,
                    FakeRandom rng, double x, double y, double z) {
                this.mode = "pos";
                this.id = ev.id.value;
                this.source = src;
                this.volume = vol;
                this.pitch = pitch;
                this.looping = false;
                this.attenuation = FakeAttenuation.LINEAR;
                this.x = x;
                this.y = y;
                this.z = z;
                this.relative = false;
            }

            public FakeSoundInst(
                    FakeId id, FakeSoundSource src, float vol, float pitch,
                    FakeRandom rng, boolean looping, int delay, FakeAttenuation att,
                    double x, double y, double z, boolean relative) {
                this.mode = "full";
                this.id = id.value;
                this.source = src;
                this.volume = vol;
                this.pitch = pitch;
                this.looping = looping;
                this.attenuation = att;
                this.x = x;
                this.y = y;
                this.z = z;
                this.relative = relative;
            }

            private FakeSoundInst(FakeSoundEvent ev, float pitch, float vol) {
                this.mode = "forUI";
                this.id = ev.id.value;
                this.source = FakeSoundSource.MASTER;
                this.volume = vol;
                this.pitch = pitch;
                this.looping = false;
                this.attenuation = FakeAttenuation.NONE;
                this.x = 0.0;
                this.y = 0.0;
                this.z = 0.0;
                this.relative = true;
            }

            public static FakeSoundInst forUI(FakeSoundEvent ev, float pitch, float vol) {
                return new FakeSoundInst(ev, pitch, vol);
            }
        }

        public static final class FakeSoundManager21 {
            public void play(FakeSoundIfc inst) {
                played.add((FakeSoundInst) inst);
            }

            public void stop(FakeSoundIfc inst) {
                if (throwOnStop) {
                    throw new IllegalStateException("injected stop failure");
                }
                Runnable hook = onStop;
                if (hook != null) {
                    hook.run();
                }
                stopped.add((FakeSoundInst) inst);
            }

            public void stop() {
                stopAllCalled = true;
                Runnable hook = onStopAll;
                if (hook != null) {
                    hook.run();
                }
            }

            public Collection<FakeId> getAvailableSounds() {
                return Collections.singletonList(new FakeId("minecraft:block.anvil.land"));
            }
        }

        public static final class FakeSoundManager26 {
            public FakePlayResult play(FakeSoundIfc inst) {
                played.add((FakeSoundInst) inst);
                return FakePlayResult.STARTED;
            }

            public void stop(FakeSoundIfc inst) {
                stopped.add((FakeSoundInst) inst);
            }

            public void stop() {
                stopAllCalled = true;
            }
        }
    }

    /** Public stub classes used to test SymbolTable MethodHandle binding for 1.7.10. */
    public static final class FakeMc17 {
        static final FakeMc17 INSTANCE = new FakeMc17();
        static final List<FakePsr> played = new ArrayList<FakePsr>();
        static final List<FakePsr> stopped = new ArrayList<FakePsr>();
        final FakeSoundHandler handler = new FakeSoundHandler();

        static void reset() {
            played.clear();
            stopped.clear();
        }

        public static FakeMc17 getMinecraft() {
            return INSTANCE;
        }

        public FakeSoundHandler getSoundHandler() {
            return handler;
        }

        public static final class FakeRl {
            final String id;

            public FakeRl(String id) {
                this.id = id;
            }
        }

        public interface FakeISound {
        }

        public static final class FakePsr implements FakeISound {
            final String id;
            final boolean ui;
            final float volume;
            final float pitch;
            final float x;
            final float y;
            final float z;

            public FakePsr(FakeRl rl, float vol, float pitch, float x, float y, float z) {
                this.id = rl.id;
                this.ui = false;
                this.volume = vol;
                this.pitch = pitch;
                this.x = x;
                this.y = y;
                this.z = z;
            }

            private FakePsr(FakeRl rl, float pitch) {
                this.id = rl.id;
                this.ui = true;
                this.volume = 0.25f;
                this.pitch = pitch;
                this.x = 0f;
                this.y = 0f;
                this.z = 0f;
            }

            public static FakePsr func_147674_a(FakeRl rl, float pitch) {
                return new FakePsr(rl, pitch);
            }
        }

        public static final class FakeSoundHandler {
            public void playSound(FakeISound s) {
                played.add((FakePsr) s);
            }

            public void stopSound(FakeISound s) {
                stopped.add((FakePsr) s);
            }

            public void stopSounds() {
                stopped.clear();
            }
        }
    }

    private static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static void mountVfs(VirtualPackV2 vp, int slot, String[] paths, byte[][] payloads) {
        int n = paths.length;
        Integer[] order = new Integer[n];
        final long[] hashes = new long[n];
        byte[][] pathBytes = new byte[n][];
        for (int i = 0; i < n; i++) {
            order[i] = Integer.valueOf(i);
            pathBytes[i] = paths[i].getBytes(StandardCharsets.UTF_8);
            hashes[i] = Xxh64.hash(pathBytes[i], 0, pathBytes[i].length, 0L);
        }
        Arrays.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
            }
        });
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        int[] pOff = new int[n];
        long[] dOff = new long[n];
        for (int i = 0; i < n; i++) {
            int idx = order[i].intValue();
            pOff[i] = arenaOut.size();
            arenaOut.write(pathBytes[idx], 0, pathBytes[idx].length);
            dOff[i] = arenaOut.size();
            arenaOut.write(payloads[idx], 0, payloads[idx].length);
        }
        while ((arenaOut.size() & 63) != 0) {
            arenaOut.write(0);
        }
        byte[] arena = arenaOut.toByteArray();
        byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
        for (int i = 0; i < n; i++) {
            int idx = order[i].intValue();
            HostCoreRuntime.putLe64(vfs, i * 8, hashes[idx]);
            Xxh64.putLe32(vfs, 8 * n + i * 4, pOff[i]);
            Xxh64.putLe32(vfs, 12 * n + i * 4, pathBytes[idx].length);
            HostCoreRuntime.putLe64(vfs, 16 * n + i * 8, dOff[i]);
            Xxh64.putLe32(vfs, 24 * n + i * 4, payloads[idx].length);
            Xxh64.putLe32(vfs, 28 * n + i * 4, 0);
        }
        vp.mountSlot(slot, vfs, arena);
    }

    private static int readU16Le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int readI32Le(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void testLogicalActionAndInputWriteAbi() {
        eq(HostAbi.CAP_INPUT_WRITE, 1L << 10, "CAP_INPUT_WRITE bit");
        eq(HostAbi.CAP_SAVE, 1L << 12, "CAP_SAVE bit");
        eq(HostAbi.CAP_AUDIO, 1L << 13, "CAP_AUDIO bit");
        eq(HostAbi.CAP_MIC, 1L << 14, "CAP_MIC bit");
        eq(HostAbi.CAP_FILES, 1L << 15, "CAP_FILES bit");
        eq(HostAbi.CAP_CACHE, 1L << 19, "CAP_CACHE bit");
        eq(HostAbi.CAP_CACHE & HostAbi.CAP_HOST_MASK, 0L, "CAP_CACHE is not a host cap");
        eq(HostAbi.CAP_ENGINE_MASK, 0x0008_FFFFL, "CAP_ENGINE_MASK includes bits 0..15 and 19");
        eq(HostAbi.CAP_VALID_MASK, 0x000F_FFFFL, "CAP_VALID_MASK includes bits 0..15, 16..18, and 19");
        eq(HostAbi.ACTION_COUNT, 21, "ACTION_COUNT");
        eq(HostAbi.ACTION_VALID_MASK, 0x1FFFFF, "ACTION_VALID_MASK");
        eq(HostAbi.EV_INPUT_ACTION_CODE_MASK, 3, "EV_INPUT_ACTION_CODE_MASK");
        eq(HostAbi.EV_INPUT_ACTION_MASK_SHIFT, 2, "EV_INPUT_ACTION_MASK_SHIFT");
        check(HostAbi.ACTION_COUNT <= 32 - HostAbi.EV_INPUT_ACTION_MASK_SHIFT,
                "ACTION_COUNT fits in EventRecord.b bits 2..31");
        eq(HostAbi.EV_ACTION_STATE, 24, "EV_ACTION_STATE opcode");
        eq(HostAbi.CMD_INPUT_WRITE, 40, "CMD_INPUT_WRITE opcode");
        eq(HostAbi.CMD_INPUT_WRITE_BYTES, 16, "CMD_INPUT_WRITE_BYTES");
        eq(HostAbi.CMD_INPUT_WRITE_OFF_HOLD_MASK, 0, "CMD_INPUT_WRITE_OFF_HOLD_MASK");
        eq(HostAbi.CMD_INPUT_WRITE_OFF_CLICK_MASK, 4, "CMD_INPUT_WRITE_OFF_CLICK_MASK");
        eq(HostAbi.CMD_INPUT_WRITE_OFF_DELTA_YAW, 8, "CMD_INPUT_WRITE_OFF_DELTA_YAW");
        eq(HostAbi.CMD_INPUT_WRITE_OFF_DELTA_PITCH, 12, "CMD_INPUT_WRITE_OFF_DELTA_PITCH");
        eq(HostAbi.cmdMinPayloadBytes(HostAbi.CMD_INPUT_WRITE), 16, "cmdMinPayloadBytes(CMD_INPUT_WRITE)");
        eq(HostAbi.ABI_SCHEMA_HASH, 0x85489C13272F9C82L, "ABI_SCHEMA_HASH preserved");
    }

    private static void testCreativeStateJsonAndDriverWiring() throws IOException {
        // Exact 1280x720 @ gui_scale=2 (640x360 GUI) CreativeModeInventoryScreen (195x136) layout.
        int leftPos = (640 - 195) / 2;
        int topPos = (360 - 136) / 2;
        int btnY = CreativeTabPageLayout.buttonY(topPos);
        int size = CreativeTabPageLayout.BUTTON_SIZE;
        int[] prev = new int[] { CreativeTabPageLayout.prevButtonX(leftPos), btnY, size, size };
        int[] next = new int[] { CreativeTabPageLayout.nextButtonX(leftPos, 195), btnY, size, size };
        eq(prev[0], 222, "640x360 prevButtonX");
        eq(next[0], 397, "640x360 nextButtonX");
        eq(btnY, 62, "640x360 buttonY");
        eq(CreativeTabPageLayout.containsPoint(prev[0], prev[1], prev[2], prev[3], 232.0, 72.0) ? 1 : 0, 1,
            "prev button center (232, 72) inside bounds");
        eq(CreativeTabPageLayout.containsPoint(next[0], next[1], next[2], next[3], 407.0, 72.0) ? 1 : 0, 1,
            "next button center (407, 72) inside bounds");

        StringBuilder sb = new StringBuilder();
        CreativeTabPageLayout.appendCreativeJson(sb, 18, "minecraft:building_blocks", 42, 0, 2, prev, next);
        eqStr(
            sb.toString(),
            "{\"tab_count\":18,\"selected_tab\":\"minecraft:building_blocks\",\"selected_tab_items\":42,"
                + "\"page\":0,\"page_count\":2,\"prev_button\":[222,62,20,20],\"next_button\":[397,62,20,20]}",
            "multi-page creative JSON"
        );

        sb.setLength(0);
        CreativeTabPageLayout.appendCreativeJson(sb, 14, "", -1, 0, 1, null, null);
        eqStr(
            sb.toString(),
            "{\"tab_count\":14,\"selected_tab\":null,\"selected_tab_items\":null,"
                + "\"page\":0,\"page_count\":1,\"prev_button\":null,\"next_button\":null}",
            "single-page empty selected_tab and no items"
        );

        sb.setLength(0);
        CreativeTabPageLayout.appendCreativeJson(sb, 14, null, 0, 0, 1, new int[] { 1, 2, 3 }, new int[] { 1, 2, 3, 4, 5 });
        eqStr(
            sb.toString(),
            "{\"tab_count\":14,\"selected_tab\":null,\"selected_tab_items\":0,"
                + "\"page\":0,\"page_count\":1,\"prev_button\":null,\"next_button\":null}",
            "null selected_tab, zero items, and malformed bounds lengths"
        );

        sb.setLength(0);
        CreativeTabPageLayout.appendCreativeJson(sb, -2, "mod:a\"b\\c\n\u0001", -5, 9, 0, null, null);
        eqStr(
            sb.toString(),
            "{\"tab_count\":0,\"selected_tab\":\"mod:a\\\"b\\\\c\\n\\u0001\",\"selected_tab_items\":null,"
                + "\"page\":0,\"page_count\":1,\"prev_button\":null,\"next_button\":null}",
            "escaped selected_tab and clamped counts/page"
        );

        sb.setLength(0);
        CreativeTabPageLayout.appendCreativeJson(sb, 25, "enderio:blocks", 12, -1, 3, prev, next);
        eqStr(
            sb.toString(),
            "{\"tab_count\":25,\"selected_tab\":\"enderio:blocks\",\"selected_tab_items\":12,"
                + "\"page\":0,\"page_count\":3,\"prev_button\":[222,62,20,20],\"next_button\":[397,62,20,20]}",
            "negative page clamps to 0"
        );

        sb.setLength(0);
        CreativeTabPageLayout.appendCreativeJson(sb, 25, "enderio:blocks", 12, 7, 3, prev, next);
        eqStr(
            sb.toString(),
            "{\"tab_count\":25,\"selected_tab\":\"enderio:blocks\",\"selected_tab_items\":12,"
                + "\"page\":2,\"page_count\":3,\"prev_button\":[222,62,20,20],\"next_button\":[397,62,20,20]}",
            "high page clamps to page_count - 1"
        );

        boolean threwNpe = false;
        try {
            CreativeTabPageLayout.appendCreativeJson(null, 1, null, -1, 0, 1, null, null);
        } catch (NullPointerException expected) {
            threwNpe = true;
        }
        eq(threwNpe ? 1 : 0, 1, "null StringBuilder throws NPE");

        // Verify compiled mc264 wiring and zero reflection when MARROW_MC264_CP was supplied.
        Path mc264Dir = Path.of("host", "build", "core-classes-agent", "com", "marrow", "mc264");
        Path driverClass = mc264Dir.resolve("Mc264AgentDriver.class");
        Path pagesClass = mc264Dir.resolve("CreativeTabPages.class");
        if (!Files.isRegularFile(driverClass) || !Files.isRegularFile(pagesClass)) {
            return;
        }
        Set<String> driverCalls = new HashSet<>();
        boolean driverUsesReflect = false;
        ClassModel driverModel = ClassFile.of().parse(Files.readAllBytes(driverClass));
        for (MethodModel method : driverModel.methods()) {
            if (method.code().isPresent()) {
                for (CodeElement el : method.code().get()) {
                    if (el instanceof InvokeInstruction call) {
                        String owner = call.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/")) {
                            driverUsesReflect = true;
                        }
                        driverCalls.add(owner + "." + call.name().stringValue());
                    }
                }
            }
        }
        eq(driverUsesReflect ? 1 : 0, 0, "Mc264AgentDriver uses zero reflection");
        for (String needed : List.of(
            "com/marrow/hostcore/CreativeTabPageLayout.appendCreativeJson",
            "com/marrow/mc264/CreativeTabPages.selectedTabId",
            "com/marrow/mc264/CreativeTabPages.selectedTabItemCount",
            "com/marrow/mc264/CreativeTabPages.currentPage",
            "com/marrow/mc264/CreativeTabPages.pageCount",
            "com/marrow/mc264/CreativeTabPages.prevButtonBounds",
            "com/marrow/mc264/CreativeTabPages.nextButtonBounds",
            "net/minecraft/client/multiplayer/ClientPacketListener.hasClientLoaded",
            "com/marrow/mc264/Mc264ServerState.isPrimaryPlayerReadyForInput"
        )) {
            eq(driverCalls.contains(needed) ? 1 : 0, 1, "Mc264AgentDriver calls " + needed);
        }
        Path srvStateClass = mc264Dir.resolve("Mc264ServerState.class");
        if (Files.isRegularFile(srvStateClass)) {
            Set<String> srvCalls = new HashSet<>();
            boolean srvUsesReflect = false;
            ClassModel srvModel = ClassFile.of().parse(Files.readAllBytes(srvStateClass));
            for (MethodModel method : srvModel.methods()) {
                if (method.code().isPresent()) {
                    for (CodeElement el : method.code().get()) {
                        if (el instanceof InvokeInstruction call) {
                            String owner = call.owner().asInternalName();
                            if (owner.startsWith("java/lang/reflect/")) {
                                srvUsesReflect = true;
                            }
                            srvCalls.add(owner + "." + call.name().stringValue());
                        }
                    }
                }
            }
            eq(srvUsesReflect ? 1 : 0, 0, "Mc264ServerState uses zero reflection");
            eq(srvCalls.contains("net/minecraft/server/network/ServerGamePacketListenerImpl.hasClientLoaded") ? 1 : 0, 1,
                "Mc264ServerState calls ServerGamePacketListenerImpl.hasClientLoaded");
            eq(srvCalls.contains("com/marrow/mc264/ServerGameNetAccess.marrow$getAwaitingPositionFromClient") ? 1 : 0, 1,
                "Mc264ServerState calls ServerGameNetAccess.marrow$getAwaitingPositionFromClient");
        }

        Set<String> volatileFields = new HashSet<>();
        boolean pagesUsesReflect = false;
        ClassModel pagesModel = ClassFile.of().parse(Files.readAllBytes(pagesClass));
        for (FieldModel field : pagesModel.fields()) {
            if ((field.flags().flagsMask() & ClassFile.ACC_VOLATILE) != 0) {
                volatileFields.add(field.fieldName().stringValue());
            }
        }
        for (MethodModel method : pagesModel.methods()) {
            if (method.code().isPresent()) {
                for (CodeElement el : method.code().get()) {
                    if (el instanceof InvokeInstruction call
                        && call.owner().asInternalName().startsWith("java/lang/reflect/")) {
                        pagesUsesReflect = true;
                    }
                }
            }
        }
        eq(pagesUsesReflect ? 1 : 0, 0, "CreativeTabPages uses zero reflection");
        for (String fieldName : List.of(
            "currentPage", "pageCount", "selectedTabId", "lastSelectedTab", "activeScreen", "prevButton", "nextButton"
        )) {
            eq(volatileFields.contains(fieldName) ? 1 : 0, 1, "CreativeTabPages." + fieldName + " is volatile");
        }
    }

    private static void eqStr(String actual, String expected, String msg) {
        if (!expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void eq(long actual, long expected, String msg) {
        if (actual != expected) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void eqf(float actual, float expected, String msg) {
        if (Float.floatToIntBits(actual) != Float.floatToIntBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static int countDistinctIdentities(List<?> items) {
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>(items.size() * 2 + 1);
        synchronized (items) {
            for (int i = 0; i < items.size(); i++) {
                seen.put(items.get(i), Boolean.TRUE);
            }
        }
        return seen.size();
    }

    private static void awaitLatch(CountDownLatch latch, AtomicReference<Throwable> err, String label) {
        try {
            if (!latch.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                err.compareAndSet(null, new AssertionError(label + " timed out"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.compareAndSet(null, e);
        }
    }

    private static void eqd(double actual, double expected, String msg) {
        if (Double.doubleToLongBits(actual) != Double.doubleToLongBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }
}
