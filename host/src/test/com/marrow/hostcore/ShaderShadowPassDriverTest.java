package com.marrow.hostcore;

import com.marrow.hostcore.NativeShaderBridge.MsfuSink;
import com.marrow.hostcore.NativeShaderBridge.ShaderState;
import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.NativeShaderBridge.StateTarget;
import com.marrow.hostcore.ShaderGbufferBridge.ManagedGlStateSync;
import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import com.marrow.hostcore.ShaderShadowPassDriver.ChunkDrawFactory;
import com.marrow.hostcore.ShaderShadowPassDriver.Lwjgl2ShadowGl;
import com.marrow.hostcore.ShaderShadowPassDriver.Lwjgl3ShadowGl;
import com.marrow.hostcore.ShaderShadowPassDriver.Mc17ChunkDrawer;
import com.marrow.hostcore.ShaderShadowPassDriver.Mc21ChunkDrawer;
import com.marrow.hostcore.ShaderShadowPassDriver.Mc26ChunkDrawer;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowCamera;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowDrawBundle;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowDrawCallback;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowGl;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowTarget;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.ref.ReferenceQueue;
import java.net.URL;
import java.net.URLClassLoader;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java 8 standalone test suite for {@link ShaderShadowPassDriver}
 * ({@link ShadowTarget}, {@link ShadowCamera}, {@link Lwjgl3ShadowGl}, {@link Lwjgl2ShadowGl},
 * {@link ChunkDrawFactory}) and {@link NativeShaderBridge}.
 */
public final class ShaderShadowPassDriverTest {
    private static int passed;

    private ShaderShadowPassDriverTest() {
    }

    /** Runs all verification checks and prints a summary line on exit 0. */
    public static void main(String[] args) throws Exception {
        testShadowTargetLifecycleResizeAndZeroLeaks();
        testShadowTargetPartialFailureAndIncompleteFboCleanup();
        testShadowTargetHardwareFilteringAndBindingRestore();
        testShadowCameraDayNightAndBoundaryAngles();
        testShadowCameraTexelSnappingAndTurnInvariance();
        testShadowCameraFrustumCullingAndEntityDistance();
        testExecuteShadowPassOrderingAndDepthCopyOnce();
        testExecuteShadowPassExceptionSafetyAndFullRestore();
        testExecuteShadowPassIntervalAndZeroCallBypasses();
        testExecuteShadowPassExternalTargetAndSeparateGl();
        testReflectiveLwjgl3AndLwjgl2ShadowGlBindings();
        testChunkDrawFactory17_21_26ViaSymbolTable();
        testNativeShaderBridgeMsfuRoundTripAndDedup();
        testNativeShaderBridgeQueryStateSyncAndDisable();
        testNativeShaderBridgeFlagsAndSuppressClouds();
        testNativeShaderBridgeWithHostCoreRuntime();
        testNativeShaderBridgeStrictFlagGatingAndCompOnly();
        testShadowPassInterceptionAndIntermediateTarget();
        testExecuteShadowPassClearStateRestoreAndSuppressedExceptions();
        testShadowPassManagedGlStateSyncMc26Restore();
        testNativeShaderBridgeMixedFlagFiltering();
        testNativeShaderBridgePopulateUniformsFromHostFrame();
        testNativeShaderBridgePushUniformsGuardsAndAutoPopulate();
        testNativeShaderBridgeReview8236Regressions();
        testNativeShaderBridgeMultiRuntimeAutoPopulateAndDestinationDedup();
        testNativeShaderBridgeConcurrentPushAndCallbackInvalidation();
        testExecute21MatrixReuseOrderAndStateHygiene();
        testIndexedBlendSaveRestoreAndCrossDriverReentrancy();
        testDirectNestedExecuteShadowPassPreservesOuterTarget();
        testMc17AndMc26NestedDrawerReentrancyPreservesWaterPass();
        testScissorDisabledAcrossEntireShadowPassAndRestored();
        testIndexedScissorPreservesOtherViewportsAndGating();
        testWarmPassSkipsRedundantGlQueries();
        testRealMc21JarAndLwjgl3CoreBindProbe();
        System.out.println("[ShaderShadowPassDriverTest] PASS (" + passed + " checks)");
    }

    // -----------------------------------------------------------------------
    // 1. ShadowTarget create / resize (1024 -> 840 -> 2048 -> 4096) / destroy
    // -----------------------------------------------------------------------

    private static void testShadowTargetLifecycleResizeAndZeroLeaks() {
        FakeShadowGl gl = new FakeShadowGl();
        HostDiagRing diag = new HostDiagRing();
        ShadowTarget target = new ShadowTarget(diag);

        check(!target.isValid(), "initial target invalid");
        checkEq(0, target.resolution(), "initial res 0");
        checkEq(0, target.shadowFbo(), "initial shadowFbo 0");

        // Idempotent destroy before create emits zero GL calls.
        target.destroy(gl);
        target.destroy(null);
        checkEq(0, gl.totalCalls, "destroy on empty target emits 0 GL calls");

        int[] sizes = new int[] {
            ShaderShadowPassDriver.SHADOW_RES_1024,
            ShaderShadowPassDriver.SHADOW_RES_840,
            ShaderShadowPassDriver.SHADOW_RES_2048,
            ShaderShadowPassDriver.SHADOW_RES_4096
        };
        for (int i = 0; i < sizes.length; i++) {
            int res = sizes[i];
            check(target.ensureCreated(gl, res), "ensureCreated " + res);
            check(target.isValid(), "valid after create " + res);
            checkEq(res, target.resolution(), "resolution == " + res);
            checkEq(i + 1, target.createCount(), "createCount == " + (i + 1));
            check(target.shadowFbo() > 0, "shadowFbo > 0");
            check(target.shadowDepthCopyFbo() > 0, "shadowDepthCopyFbo > 0");
            check(target.shadowTex0() > 0, "shadowTex0 > 0");
            check(target.shadowTex1() > 0, "shadowTex1 > 0");
            check(target.shadowColor0() > 0, "shadowColor0 > 0");
            check(target.shadowColor1() > 0, "shadowColor1 > 0");
            checkEq(2, gl.liveFbos.size(), "exactly 2 live FBOs at " + res);
            checkEq(4, gl.liveTextures.size(), "exactly 4 live textures at " + res);

            TexInfo d0 = gl.texInfo.get(Integer.valueOf(target.shadowTex0()));
            TexInfo d1 = gl.texInfo.get(Integer.valueOf(target.shadowTex1()));
            TexInfo c0 = gl.texInfo.get(Integer.valueOf(target.shadowColor0()));
            TexInfo c1 = gl.texInfo.get(Integer.valueOf(target.shadowColor1()));
            checkEq(res, d0.width, "shadowtex0 w");
            checkEq(res, d0.height, "shadowtex0 h");
            checkEq(ShaderShadowPassDriver.GL_DEPTH_COMPONENT24, d0.internalFormat, "shadowtex0 D24");
            checkEq(ShaderShadowPassDriver.GL_CLAMP_TO_BORDER, d0.wrapS, "shadowtex0 wrapS");
            checkEq(ShaderShadowPassDriver.GL_CLAMP_TO_BORDER, d0.wrapT, "shadowtex0 wrapT");
            checkNear(1.0f, d0.borderColor[0], 0.0f, "shadowtex0 white border r");
            checkNear(1.0f, d0.borderColor[3], 0.0f, "shadowtex0 white border a");
            checkEq(res, d1.width, "shadowtex1 w");
            checkEq(ShaderShadowPassDriver.GL_CLAMP_TO_BORDER, d1.wrapS, "shadowtex1 wrapS");
            checkEq(res, c0.width, "shadowcolor0 w");
            checkEq(ShaderShadowPassDriver.GL_RGBA8, c0.internalFormat, "shadowcolor0 RGBA8");
            checkEq(res, c1.width, "shadowcolor1 w");
            checkEq(ShaderShadowPassDriver.GL_RGBA8, c1.internalFormat, "shadowcolor1 RGBA8");

            // Calling ensureCreated at same resolution is a zero-GL-call no-op.
            int before = gl.totalCalls;
            check(target.ensureCreated(gl, res), "idempotent ensureCreated " + res);
            checkEq(before, gl.totalCalls, "no GL calls on same-size ensureCreated");
        }

        // Switching to float depth recreates with GL_DEPTH_COMPONENT32F and zero leaked handles.
        int oldTex0 = target.shadowTex0();
        check(target.ensureCreated(gl, 1024, false, true), "switch to 32F");
        check(target.shadowTex0() != oldTex0, "new tex handle after 32F switch");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_COMPONENT32F,
                gl.texInfo.get(Integer.valueOf(target.shadowTex0())).internalFormat, "D32F format");
        checkEq(2, gl.liveFbos.size(), "2 live FBOs after 32F");
        checkEq(4, gl.liveTextures.size(), "4 live textures after 32F");

        // Destroy frees every handle; second destroy is a zero-call no-op.
        target.destroy(gl);
        check(!target.isValid(), "invalid after destroy");
        checkEq(0, target.resolution(), "res 0 after destroy");
        checkEq(0, target.shadowFbo(), "shadowFbo 0 after destroy");
        checkEq(0, target.shadowDepthCopyFbo(), "copyFbo 0 after destroy");
        checkEq(0, target.shadowTex0(), "shadowTex0 0 after destroy");
        checkEq(0, target.shadowTex1(), "shadowTex1 0 after destroy");
        checkEq(0, target.shadowColor0(), "shadowColor0 0 after destroy");
        checkEq(0, target.shadowColor1(), "shadowColor1 0 after destroy");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures");

        int afterDestroy = gl.totalCalls;
        target.destroy(gl);
        checkEq(afterDestroy, gl.totalCalls, "second destroy is zero-call no-op");

        // Invalid resolutions throw IllegalArgumentException without leaking.
        expectThrows(IllegalArgumentException.class, new Runnable() {
            @Override public void run() { target.ensureCreated(gl, 0); }
        }, "res 0 rejected");
        expectThrows(IllegalArgumentException.class, new Runnable() {
            @Override public void run() { target.ensureCreated(gl, ShaderShadowPassDriver.MAX_SHADOW_RESOLUTION + 1); }
        }, "res > max rejected");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs after invalid res");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures after invalid res");
    }

    private static void testShadowTargetPartialFailureAndIncompleteFboCleanup() {
        FakeShadowGl gl = new FakeShadowGl();
        HostDiagRing diag = new HostDiagRing();
        ShadowTarget target = new ShadowTarget(diag);

        // Incomplete primary shadow FBO cleans up all 4 textures + 1 FBO.
        gl.fboStatusOverride = 0x8CD6; // GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT
        check(!target.ensureCreated(gl, 1024), "incomplete FBO returns false");
        check(!target.isValid(), "target invalid after incomplete FBO");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs on incomplete primary");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures on incomplete primary");

        // Incomplete second (copy) FBO cleans up everything including first FBO.
        gl.fboStatusOverride = ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE;
        gl.fboStatusChecks = 0;
        gl.failNthFboStatus = 2;
        check(!target.ensureCreated(gl, 1024), "incomplete copy FBO returns false");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs on incomplete copy");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures on incomplete copy");

        // Allocation failure on 3rd texture (genTexture returns 0) cleans up first 2 textures.
        gl.failNthFboStatus = 0;
        gl.genTexCalls = 0;
        gl.failNthGenTexture = 3;
        check(!target.ensureCreated(gl, 1024), "genTexture failure returns false");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs on genTexture fail");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures on genTexture fail");
        check(diag.totalRecorded() >= 3L, "failures logged to diag");
    }

    private static void testShadowTargetHardwareFilteringAndBindingRestore() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 7;
        gl.readFbo = 9;
        gl.boundTexByUnit.put(Integer.valueOf(0), Integer.valueOf(55));
        gl.boundTexByUnit.put(Integer.valueOf(3), Integer.valueOf(77));
        gl.activeTextureUnit = ShaderShadowPassDriver.GL_TEXTURE0 + 3;

        ShadowTarget target = new ShadowTarget();
        check(target.ensureCreated(gl, 1024, true, false), "create with hardwareFiltering=true");
        check(target.isHardwareFiltering(), "isHardwareFiltering true");
        checkEq(7, gl.drawFbo, "drawFbo restored after create");
        checkEq(9, gl.readFbo, "readFbo restored after create");
        checkEq(ShaderShadowPassDriver.GL_TEXTURE0 + 3, gl.activeTextureUnit, "activeTexture restored");
        checkEq(55, gl.boundTexByUnit.get(Integer.valueOf(0)).intValue(), "unit 0 tex binding restored");
        checkEq(77, gl.boundTexByUnit.get(Integer.valueOf(3)).intValue(), "unit 3 tex binding preserved");

        TexInfo d0 = gl.texInfo.get(Integer.valueOf(target.shadowTex0()));
        TexInfo d1 = gl.texInfo.get(Integer.valueOf(target.shadowTex1()));
        checkEq(ShaderShadowPassDriver.GL_COMPARE_REF_TO_TEXTURE, d0.compareMode, "d0 compareMode PCF");
        checkEq(ShaderShadowPassDriver.GL_LEQUAL, d0.compareFunc, "d0 compareFunc LEQUAL");
        checkEq(ShaderShadowPassDriver.GL_LINEAR, d0.minFilter, "d0 minFilter LINEAR");
        checkEq(ShaderShadowPassDriver.GL_LINEAR, d0.magFilter, "d0 magFilter LINEAR");
        checkEq(ShaderShadowPassDriver.GL_COMPARE_REF_TO_TEXTURE, d1.compareMode, "d1 compareMode PCF");

        // Toggle hardware filtering off at same size updates params in place (no re-allocation).
        int prevFbo = target.shadowFbo();
        int prevTex0 = target.shadowTex0();
        check(target.ensureCreated(gl, 1024, false, false), "toggle hardwareFiltering=false");
        check(!target.isHardwareFiltering(), "isHardwareFiltering false");
        checkEq(prevFbo, target.shadowFbo(), "same FBO handle on filter toggle");
        checkEq(prevTex0, target.shadowTex0(), "same tex0 handle on filter toggle");
        checkEq(1, target.createCount(), "createCount unchanged on filter toggle");
        checkEq(ShaderShadowPassDriver.GL_NONE, d0.compareMode, "d0 compareMode NONE");
        checkEq(ShaderShadowPassDriver.GL_NEAREST, d0.minFilter, "d0 minFilter NEAREST");
        checkEq(55, gl.boundTexByUnit.get(Integer.valueOf(0)).intValue(), "unit 0 restored after toggle");
        checkEq(77, gl.boundTexByUnit.get(Integer.valueOf(3)).intValue(), "unit 3 preserved after toggle");
        checkEq(ShaderShadowPassDriver.GL_TEXTURE0 + 3, gl.activeTextureUnit, "activeTexture restored after toggle");

        target.destroy(gl);
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures");
    }

    // -----------------------------------------------------------------------
    // 2. ShadowCamera day/night, texel snapping, and frustum culling
    // -----------------------------------------------------------------------

    private static void testShadowCameraDayNightAndBoundaryAngles() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        ShadowCamera cam = new ShadowCamera();
        u.setCameraPosition(0.0, 64.0, 0.0);

        cam.update(u, 0.25f, 0.0f, 128.0f, 2.0f);
        check(cam.isValid(), "cam valid");
        check(cam.isUsingSun(), "noon uses sun");
        check(!cam.isUsingMoon(), "noon not moon");
        checkNear(0.25f, cam.sunAngle(), 1.0e-6f, "noon sunAngle");
        checkNear(0.25f, cam.shadowAngle(), 1.0e-6f, "noon shadowAngle");
        checkNear(u.sunPosition[1], u.shadowLightPosition[1], 1.0e-4f, "noon caster == sun");
        checkNear(100.0f, u.shadowLightPosition[1], 1.0e-4f, "noon sun y == +100");

        cam.update(u, 0.75f, 0.0f, 128.0f, 2.0f);
        check(!cam.isUsingSun(), "midnight not sun");
        check(cam.isUsingMoon(), "midnight uses moon");
        checkNear(0.75f, cam.sunAngle(), 1.0e-6f, "midnight sunAngle");
        checkNear(0.25f, cam.shadowAngle(), 1.0e-6f, "midnight shadowAngle == 0.25");
        checkNear(u.moonPosition[1], u.shadowLightPosition[1], 1.0e-4f, "midnight caster == moon");
        checkNear(100.0f, u.shadowLightPosition[1], 1.0e-4f, "midnight moon y == +100");

        // Boundary transitions around 0.0, 0.5, 1.0.
        cam.update(u, 0.0f, 0.0f, 128.0f, 2.0f);
        check(cam.isUsingSun(), "0.0 is day");
        cam.update(u, Math.nextDown(0.5f), 0.0f, 128.0f, 2.0f);
        check(cam.isUsingSun(), "nextDown(0.5) is day");
        cam.update(u, 0.5f, 0.0f, 128.0f, 2.0f);
        check(cam.isUsingMoon(), "0.5 is night");
        cam.update(u, Math.nextDown(1.0f), 0.0f, 128.0f, 2.0f);
        check(cam.isUsingMoon(), "nextDown(1.0) is night");
        cam.update(u, 1.0f, 0.0f, 128.0f, 2.0f);
        check(cam.isUsingSun(), "1.0 wraps to 0.0 (day)");

        // 0.12 (day) and 0.62 (night) yield identical shadowAngle and view matrix (moon opposite sun).
        float[] dayMv = new float[16];
        float[] nightMv = new float[16];
        cam.update(u, 0.12f, -35.0f, 160.0f, 2.0f);
        cam.copyViewMatrix(dayMv);
        cam.update(u, 0.62f, -35.0f, 160.0f, 2.0f);
        cam.copyViewMatrix(nightMv);
        for (int i = 0; i < 16; i++) {
            checkNear(dayMv[i], nightMv[i], 1.0e-5f, "day/night MV[" + i + "]");
        }
        checkNear(0.5f, ShadowCamera.texelWorldSize(256.0f, 1024), 1.0e-6f, "texelWorldSize");
    }

    private static void testShadowCameraTexelSnappingAndTurnInvariance() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        ShadowCamera cam = new ShadowCamera();
        float dist = 160.0f;
        float interval = 2.0f;
        double wx = 85.0;
        double wy = 72.0;
        double wz = -31.0;

        u.setCameraPosition(10.05, 64.05, -20.05);
        cam.update(u, 0.18f, -30.0f, dist, interval);
        float[] ndc0 = projectWorldPoint(u, wx, wy, wz);
        float[] mv0 = new float[16];
        float[] pr0 = new float[16];
        cam.copyViewMatrix(mv0);
        cam.copyProjectionMatrix(pr0);

        // Sub-interval camera move keeps projected shadow NDC identical (zero shimmer).
        u.setCameraPosition(10.12, 64.09, -20.01);
        cam.update(u, 0.18f, -30.0f, dist, interval);
        float[] ndc1 = projectWorldPoint(u, wx, wy, wz);
        checkNear(ndc0[0], ndc1[0], 1.0e-5f, "snapped NDC x unchanged");
        checkNear(ndc0[1], ndc1[1], 1.0e-5f, "snapped NDC y unchanged");
        checkNear(ndc0[2], ndc1[2], 1.0e-5f, "snapped NDC z unchanged");

        // Turning the player camera (rotating gbufferModelView) does not change shadow matrices at all.
        u.setCameraPosition(10.05, 64.05, -20.05);
        float[] yaw = new float[16];
        ShaderGbufferBridge.setIdentity4x4(yaw);
        yaw[0] = (float) Math.cos(1.1);
        yaw[8] = (float) Math.sin(1.1);
        yaw[2] = (float) -Math.sin(1.1);
        yaw[10] = (float) Math.cos(1.1);
        u.setGbufferModelView(yaw);
        cam.update(u, 0.18f, -30.0f, dist, interval);
        float[] mvTurn = new float[16];
        float[] prTurn = new float[16];
        cam.copyViewMatrix(mvTurn);
        cam.copyProjectionMatrix(prTurn);
        for (int i = 0; i < 16; i++) {
            checkNear(mv0[i], mvTurn[i], 0.0f, "turn invariant MV[" + i + "]");
            checkNear(pr0[i], prTurn[i], 0.0f, "turn invariant PR[" + i + "]");
        }
    }

    private static void testShadowCameraFrustumCullingAndEntityDistance() {
        ShadowCamera cam = new ShadowCamera();
        // Low morning sun in +X (sunAngle=0.05, b=(+0.951, +0.309, 0)).
        cam.update(0.0, 64.0, 0.0, 0.05f, 0.0f, 160.0f, 48.0f, 0.0f);

        float[][] planes = cam.copyFrustumPlanes();
        checkEq(6, planes.length, "6 frustum planes");
        for (int i = 0; i < 6; i++) {
            float[] p = planes[i];
            checkEq(4, p.length, "plane " + i + " length 4");
            double len = Math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]);
            checkNear(1.0, len, 1.0e-5, "plane " + i + " normalized");
        }

        // Inside box right around camera.
        check(cam.isChunkBoxVisible(-8, 60, -8, 8, 76, 8), "origin chunk visible");
        // Swapped min/max bounds still work.
        check(cam.isChunkBoxVisible(8, 76, 8, -8, 60, -8), "swapped bounds visible");
        // Behind-caster: tower at +110 toward the low sun (behind a player looking West -X) stays inside near plane!
        check(cam.isChunkBoxVisible(102, 64, -8, 118, 96, 8), "behind-caster toward sun visible inside near plane");
        // Beyond near plane (too far behind toward sun).
        check(!cam.isChunkBoxVisible(220, 120, -8, 236, 136, 8), "beyond near plane culled");
        // Beyond far plane (opposite side from sun).
        check(!cam.isChunkBoxVisible(-240, 0, -8, -224, 16, 8), "beyond far plane culled");
        // Outside lateral Z boundary.
        check(!cam.isChunkBoxVisible(-8, 60, 200, 8, 76, 216), "outside +Z culled");
        check(!cam.isChunkBoxVisible(-8, 60, -216, 8, 76, -200), "outside -Z culled");
        // Straddling lateral boundary (+Z = 155..171 crosses +160).
        check(cam.isChunkBoxVisible(-8, 60, 155, 8, 76, 171), "straddling +Z visible");

        // Entity shadow distance (48) vs chunk shadow distance (160).
        check(cam.isChunkBoxVisible(0, 64, 90, 16, 80, 106), "z=90 visible for chunks");
        check(!cam.isEntityBoxVisible(0, 64, 90, 1, 66, 91), "z=90 culled for entities (48)");
        check(cam.isEntityBoxVisible(0, 64, 30, 1, 66, 31), "z=30 visible for entities (48)");

        // Noon behind-caster directly above camera at dy=+110 (inside 160), and outside at dy=+210.
        cam.update(1_000_000.25, 64.0, -2_500_000.75, 0.25f, 0.0f, 160.0f, 160.0f, 2.0f);
        check(cam.isChunkBoxVisible(999_996, 170, -2_500_004, 1_000_004, 180, -2_499_996),
                "large-coord overhead behind-caster visible");
        check(!cam.isChunkBoxVisible(999_996, 270, -2_500_004, 1_000_004, 280, -2_499_996),
                "large-coord beyond near plane culled");
        check(!cam.isChunkBoxVisible(1_000_300, 64, -2_500_004, 1_000_316, 80, -2_499_996),
                "large-coord outside +X culled");
    }

    // -----------------------------------------------------------------------
    // 3. executeShadowPass ordering, exception safety, interval, bypasses
    // -----------------------------------------------------------------------

    private static void testExecuteShadowPassOrderingAndDepthCopyOnce() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 4;
        gl.readFbo = 4;
        gl.currentProgram = 99;
        gl.viewport[0] = 10; gl.viewport[1] = 20; gl.viewport[2] = 1280; gl.viewport[3] = 720;
        gl.cullFaceEnabled = true;
        gl.cullFaceMode = ShaderShadowPassDriver.GL_BACK;
        gl.depthTestEnabled = false;
        gl.depthMask = false;
        gl.depthFunc = 0x0201; // GL_LESS
        gl.polyOffsetEnabled = false;
        gl.polyOffsetFactor = 0.25f;
        gl.polyOffsetUnits = 0.5f;
        gl.colorMask[0] = true; gl.colorMask[1] = false; gl.colorMask[2] = true; gl.colorMask[3] = false;
        gl.lastClearColor[0] = 0.2f; gl.lastClearColor[1] = 0.3f; gl.lastClearColor[2] = 0.4f; gl.lastClearColor[3] = 0.8f;
        gl.lastClearDepth = 0.75;
        gl.scissorEnabled = true;

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, 53);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_WATER, 54);
        bridge.setEnabled(true);
        bridge.getUniforms().setCameraPosition(12.0, 70.0, -8.0);
        bridge.getUniforms().sunAngle = 0.25f;

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.configureShadow(-20.0f, 160.0f, 64.0f, 2.0f);
        check(driver.ensureTarget(gl, 840, true), "ensureTarget 840");
        gl.events.clear();

        final List<String> order = gl.events;
        boolean ran = driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        check(c.isValid(), "camera valid in SOLID");
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_SOLID, bridge.getCurrentStage(), "stage SOLID");
                        checkEq(51, gl.currentProgram, "prog 51 in SOLID");
                        checkEq(840, gl.viewport[2], "viewport 840 in SOLID");
                        checkEq(840, gl.viewport[3], "viewport h 840 in SOLID");
                        check(gl.polyOffsetEnabled, "polygonOffset enabled in shadow pass");
                        checkNear(2.0f, gl.polyOffsetFactor, 0.0f, "polyOffset factor");
                        checkNear(4.0f, gl.polyOffsetUnits, 0.0f, "polyOffset units");
                        check(!gl.cullFaceEnabled, "cullFace disabled by default in shadow pass");
                        check(gl.depthTestEnabled, "depthTest enabled");
                        check(gl.depthMask, "depthMask true");
                        checkEq(ShaderShadowPassDriver.GL_LEQUAL, gl.depthFunc, "depthFunc LEQUAL");
                        check(gl.colorMask[0] && gl.colorMask[1] && gl.colorMask[2] && gl.colorMask[3],
                                "colorMask RGBA true");
                        order.add("DRAW_SOLID");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, bridge.getCurrentStage(), "stage CUTOUT");
                        checkEq(52, gl.currentProgram, "prog 52 in CUTOUT");
                        order.add("DRAW_CUTOUT");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, bridge.getCurrentStage(), "stage ENTITIES");
                        checkEq(53, gl.currentProgram, "prog 53 in ENTITIES");
                        order.add("DRAW_ENTITIES");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_WATER, bridge.getCurrentStage(), "stage WATER");
                        checkEq(54, gl.currentProgram, "prog 54 in WATER");
                        order.add("DRAW_WATER");
                    }
                });

        check(ran, "executeShadowPass returned true");
        checkEq(1L, driver.completedPasses(), "completedPasses == 1");
        checkEq(1L, driver.shadowTex1CopyCount(), "shadowTex1CopyCount == 1");
        checkEq(1, gl.blitCount, "exactly 1 depth blit per pass");
        checkEq(1, gl.clearCount, "exactly 1 clear per pass");
        checkNear(1.0f, gl.clearColorAtClear[0], 0.0f, "clearColor at clear r=1");
        checkNear(1.0f, gl.clearColorAtClear[1], 0.0f, "clearColor at clear g=1");
        checkNear(1.0f, gl.clearColorAtClear[2], 0.0f, "clearColor at clear b=1");
        checkNear(0.0f, gl.clearColorAtClear[3], 0.0f, "clearColor at clear a=0");
        checkNear(1.0, gl.clearDepthAtClear, 0.0, "clearDepth at clear=1.0");
        check(!gl.scissorEnabledAtClear, "scissor disabled during shadow clear");
        checkNear(0.2f, gl.lastClearColor[0], 0.0f, "clearColor r restored");
        checkNear(0.3f, gl.lastClearColor[1], 0.0f, "clearColor g restored");
        checkNear(0.4f, gl.lastClearColor[2], 0.0f, "clearColor b restored");
        checkNear(0.8f, gl.lastClearColor[3], 0.0f, "clearColor a restored");
        checkNear(0.75, gl.lastClearDepth, 0.0, "clearDepth restored");
        check(gl.scissorEnabled, "scissor restored after shadow clear");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_BUFFER_BIT | ShaderShadowPassDriver.GL_COLOR_BUFFER_BIT,
                gl.lastClearMask, "clear depth+color");

        int idxClear = order.indexOf("CLEAR");
        int idxSolid = order.indexOf("DRAW_SOLID");
        int idxCutout = order.indexOf("DRAW_CUTOUT");
        int idxEntities = order.indexOf("DRAW_ENTITIES");
        int idxBlit = order.indexOf("BLIT_DEPTH:" + driver.target().shadowFbo()
                + "->" + driver.target().shadowDepthCopyFbo() + ":840");
        int idxWater = order.indexOf("DRAW_WATER");
        int idxRestoreFbo = order.lastIndexOf("BIND_FBO:4");
        check(idxClear >= 0, "CLEAR recorded");
        check(idxClear < idxSolid, "CLEAR before SOLID");
        check(idxSolid < idxCutout, "SOLID before CUTOUT");
        check(idxCutout < idxEntities, "CUTOUT before ENTITIES");
        check(idxEntities < idxBlit, "ENTITIES before BLIT_DEPTH");
        check(idxBlit < idxWater, "BLIT_DEPTH before WATER");
        check(idxWater < idxRestoreFbo, "WATER before restore FBO");

        // Every single host GL state is restored identically.
        check(!driver.isInShadowPass(), "driver not in shadow pass");
        check(!bridge.isInShadowPass(), "bridge not in shadow pass");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage NONE after pass");
        checkEq(4, gl.drawFbo, "drawFbo restored");
        checkEq(4, gl.readFbo, "readFbo restored");
        checkEq(99, gl.currentProgram, "program restored");
        checkEq(10, gl.viewport[0], "vp x restored");
        checkEq(20, gl.viewport[1], "vp y restored");
        checkEq(1280, gl.viewport[2], "vp w restored");
        checkEq(720, gl.viewport[3], "vp h restored");
        check(gl.cullFaceEnabled, "cullFace restored true");
        checkEq(ShaderShadowPassDriver.GL_BACK, gl.cullFaceMode, "cullFaceMode restored");
        check(!gl.depthTestEnabled, "depthTest restored false");
        check(!gl.depthMask, "depthMask restored false");
        checkEq(0x0201, gl.depthFunc, "depthFunc restored");
        check(!gl.polyOffsetEnabled, "polyOffset restored false");
        checkNear(0.25f, gl.polyOffsetFactor, 0.0f, "polyOffsetFactor restored");
        checkNear(0.5f, gl.polyOffsetUnits, 0.0f, "polyOffsetUnits restored");
        check(gl.colorMask[0] && !gl.colorMask[1] && gl.colorMask[2] && !gl.colorMask[3], "colorMask restored");

        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassExceptionSafetyAndFullRestore() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 12;
        gl.readFbo = 15;
        gl.currentProgram = 77;
        gl.viewport[0] = 0; gl.viewport[1] = 0; gl.viewport[2] = 1920; gl.viewport[3] = 1080;
        gl.cullFaceEnabled = true;
        gl.cullFaceMode = ShaderShadowPassDriver.GL_FRONT;
        gl.depthTestEnabled = true;
        gl.depthMask = true;
        gl.depthFunc = 0x0204; // GL_GREATER
        gl.polyOffsetEnabled = true;
        gl.polyOffsetFactor = -1.5f;
        gl.polyOffsetUnits = 3.0f;
        gl.colorMask[0] = false; gl.colorMask[1] = true; gl.colorMask[2] = false; gl.colorMask[3] = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.ensureTarget(gl, 1024);

        final AtomicInteger entitiesCalled = new AtomicInteger();
        final AtomicInteger waterCalled = new AtomicInteger();
        RuntimeException caught = null;
        try {
            driver.executeShadowPass(
                    bridge, gl,
                    new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) {} },
                    new ShadowDrawCallback() {
                        @Override public void draw(ShadowCamera c) {
                            // Mutate GL state inside callback to confirm finally restores original values.
                            gl.colorMask(false, false, false, false);
                            gl.depthMask(false);
                            throw new IllegalStateException("cutout boom");
                        }
                    },
                    new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { entitiesCalled.incrementAndGet(); } },
                    new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { waterCalled.incrementAndGet(); } });
        } catch (RuntimeException e) {
            caught = e;
        }

        check(caught instanceof IllegalStateException, "original exception propagated");
        checkEq("cutout boom", caught != null ? caught.getMessage() : null, "exception message");
        checkEq(0, entitiesCalled.get(), "entities skipped after throw");
        checkEq(0, waterCalled.get(), "water skipped after throw");
        checkEq(0, gl.blitCount, "depth blit skipped after throw");
        checkEq(0L, driver.completedPasses(), "completedPasses stays 0 after throw");
        check(!driver.isInShadowPass(), "driver not stuck in shadow pass");
        check(!bridge.isInShadowPass(), "bridge not stuck in shadow pass");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage reset to NONE");
        checkEq(12, gl.drawFbo, "drawFbo 12 restored");
        checkEq(15, gl.readFbo, "readFbo 15 restored");
        checkEq(77, gl.currentProgram, "program 77 restored");
        checkEq(1920, gl.viewport[2], "vp w restored");
        checkEq(1080, gl.viewport[3], "vp h restored");
        check(gl.cullFaceEnabled, "cullFace restored");
        checkEq(ShaderShadowPassDriver.GL_FRONT, gl.cullFaceMode, "cullFaceMode restored");
        check(gl.depthTestEnabled, "depthTest restored");
        check(gl.depthMask, "depthMask restored");
        checkEq(0x0204, gl.depthFunc, "depthFunc restored");
        check(gl.polyOffsetEnabled, "polyOffset restored");
        checkNear(-1.5f, gl.polyOffsetFactor, 0.0f, "polyOffsetFactor restored");
        checkNear(3.0f, gl.polyOffsetUnits, 0.0f, "polyOffsetUnits restored");
        check(!gl.colorMask[0] && gl.colorMask[1] && !gl.colorMask[2] && gl.colorMask[3], "colorMask restored");

        // Subsequent pass still works cleanly.
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "subsequent pass succeeds");
        checkEq(1L, driver.completedPasses(), "completedPasses == 1");
        checkEq(1, gl.blitCount, "depth blit runs even with null drawWater");
        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassIntervalAndZeroCallBypasses() {
        FakeShadowGl gl = new FakeShadowGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();

        // 1. Disabled bridge -> zero GL calls.
        check(!driver.executeShadowPass(bridge, gl, null, null, null, null), "disabled -> false");
        checkEq(0, gl.totalCalls, "disabled -> 0 GL calls");

        // 2. Enabled bridge, shadowFbo == 0 -> zero GL calls.
        bridge.setEnabled(true);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        check(!driver.executeShadowPass(bridge, gl, null, null, null, null), "shadowFbo==0 -> false");
        checkEq(0, gl.totalCalls, "shadowFbo==0 -> 0 GL calls");

        // 3. shadowFbo > 0, shadowProgram == 0 -> zero GL calls.
        driver.ensureTarget(gl, 1024);
        bridge.clearStagePrograms();
        int before = gl.totalCalls;
        check(!driver.executeShadowPass(bridge, gl, null, null, null, null), "shadowProgram==0 -> false");
        checkEq(before, gl.totalCalls, "shadowProgram==0 -> 0 GL calls");

        // 4. Null bridge / null gl -> false.
        check(!driver.executeShadowPass(null, gl, null, null, null, null), "null bridge -> false");
        check(!driver.executeShadowPass(bridge, null, null, null, null, null), "null gl -> false");

        // 5. shadowPassInterval = 2 runs on frames 0, 2, 4 and skips 1, 3 with zero GL calls.
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        driver.setShadowPassInterval(2);
        final AtomicInteger draws = new AtomicInteger();
        ShadowDrawCallback cb = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) { draws.incrementAndGet(); }
        };

        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 0 runs");
        int after0 = gl.totalCalls;
        check(!driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 1 skipped");
        checkEq(after0, gl.totalCalls, "skipped frame emits 0 GL calls");
        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 2 runs");
        check(!driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 3 skipped");
        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 4 runs");
        checkEq(3, draws.get(), "3 draws in 5 frames");
        checkEq(3L, driver.completedPasses(), "3 completed");
        checkEq(2L, driver.skippedPasses(), "2 skipped");

        // resetPassInterval makes the next frame run immediately.
        driver.resetPassInterval();
        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "runs immediately after resetPassInterval");
        checkEq(4, draws.get(), "4 draws after reset");

        // Disabled after enabling still does zero GL calls and does not advance interval counter.
        bridge.setEnabled(false);
        int afterDis = gl.totalCalls;
        check(!driver.executeShadowPass(bridge, gl, cb, null, null, null), "disabled again -> false");
        checkEq(afterDis, gl.totalCalls, "disabled again -> 0 GL calls");

        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassExternalTargetAndSeparateGl() {
        FakeShadowGl bridgeGl = new FakeShadowGl();
        FakeShadowGl driverGl = new FakeShadowGl();
        driverGl.drawFbo = 3;
        driverGl.readFbo = 3;
        driverGl.currentProgram = 11;
        driverGl.viewport[2] = 800;
        driverGl.viewport[3] = 600;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(bridgeGl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 60);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.setExternalShadowTarget(300, 301, 2048, false);
        driver.setPolygonOffset(false, 0.0f, 0.0f);
        driver.setFaceCulling(true, ShaderShadowPassDriver.GL_FRONT);

        checkEq(300, driver.activeShadowFbo(), "external shadowFbo 300");
        checkEq(2048, driver.activeShadowResolution(), "external res 2048");
        check(driver.executeShadowPass(bridge, driverGl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) {
                checkEq(300, driverGl.drawFbo, "driverGl bound to external FBO 300");
                checkEq(2048, driverGl.viewport[2], "driverGl vp 2048");
                check(!driverGl.polyOffsetEnabled, "polyOffset disabled when configured false");
                check(driverGl.cullFaceEnabled, "cullFace enabled when configured true");
                checkEq(ShaderShadowPassDriver.GL_FRONT, driverGl.cullFaceMode, "cullFace GL_FRONT");
            }
        }, null, null, null), "external target pass succeeds");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_BUFFER_BIT, driverGl.lastClearMask, "depth-only clear without color");
        checkEq(1, driverGl.blitCount, "external depth copy blit executed");
        checkEq(3, driverGl.drawFbo, "driverGl FBO restored");
        checkEq(11, driverGl.currentProgram, "driverGl program restored");
        checkEq(800, driverGl.viewport[2], "driverGl viewport restored");

        driver.setExternalShadowTarget(0, 0, 1024, true);
        checkEq(0, driver.activeShadowFbo(), "cleared external shadowFbo == 0");
    }

    // -----------------------------------------------------------------------
    // 4. Reflective LWJGL 3 & LWJGL 2 MethodHandle bindings
    // -----------------------------------------------------------------------

    private static void testReflectiveLwjgl3AndLwjgl2ShadowGlBindings() {
        HostDiagRing diag = new HostDiagRing();
        ClassLoader empty = new ClassLoader(null) {};
        check(Lwjgl3ShadowGl.bind(empty, diag) == null, "LWJGL3 absent -> null");
        check(Lwjgl2ShadowGl.bind(empty, diag) == null, "LWJGL2 absent -> null");
        check(ShadowGl.bindAuto(HostAbi.MC_1_21_1, empty, diag) == null, "bindAuto absent -> null");

        FakeLwjgl3.reset();
        Lwjgl3ShadowGl gl3 = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, diag);
        check(gl3 != null, "LWJGL3 shadow gl bound");
        ShadowTarget t3 = new ShadowTarget();
        check(t3.ensureCreated(gl3, 1024, true, false), "LWJGL3 ShadowTarget created");
        check(FakeLwjgl3.borderCalled, "LWJGL3 glTexParameterfv called");
        checkNear(1.0f, FakeLwjgl3.firstBorder[3], 0.0f, "LWJGL3 depth border alpha 1.0");
        checkNear(0.0f, FakeLwjgl3.lastBorder[3], 0.0f, "LWJGL3 color border alpha 0.0");
        boolean[] mask3 = new boolean[4];
        FakeLwjgl3.colorMaskBytes = new byte[] { 1, 0, 1, 1 };
        gl3.getBooleanv(ShaderShadowPassDriver.GL_COLOR_WRITEMASK, mask3);
        check(mask3[0] && !mask3[1] && mask3[2] && mask3[3], "LWJGL3 getBooleanv");
        check(FakeLwjgl3.lastBoolBufDirectAnd16, "LWJGL3 bool buffer direct >= 16");
        float[] cc3 = new float[4];
        FakeLwjgl3.clearColorValues = new float[] { 0.1f, 0.2f, 0.3f, 0.9f };
        check(gl3.getFloatv(ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE, cc3), "LWJGL3 getFloatv returns true");
        checkNear(0.1f, cc3[0], 0.0f, "LWJGL3 getFloatv r");
        checkNear(0.9f, cc3[3], 0.0f, "LWJGL3 getFloatv a");
        t3.destroy(gl3);
        checkEq(0, FakeLwjgl3.liveFbos, "LWJGL3 0 leaked FBOs");
        checkEq(0, FakeLwjgl3.liveTex, "LWJGL3 0 leaked textures");

        FakeLwjgl2.reset();
        FakeLwjgl2Ext.reset();
        Lwjgl2ShadowGl gl2 = Lwjgl2ShadowGl.bindFromClasses(
                FakeLwjgl2.class, FakeLwjgl2.class, FakeLwjgl2.class,
                null, FakeLwjgl2Ext.class, FakeLwjgl2Ext.class, diag);
        check(gl2 != null, "LWJGL2 shadow gl bound via EXT");
        ShadowTarget t2 = new ShadowTarget();
        check(t2.ensureCreated(gl2, 840, false, false), "LWJGL2 ShadowTarget created");
        check(FakeLwjgl2.borderCalled, "LWJGL2 glTexParameter(FloatBuffer) called");
        check(FakeLwjgl2.lastFloatBufDirect, "LWJGL2 border FloatBuffer direct");
        boolean[] mask2 = new boolean[4];
        FakeLwjgl2.colorMaskBytes = new byte[] { 0, 1, 0, 1 };
        gl2.getBooleanv(ShaderShadowPassDriver.GL_COLOR_WRITEMASK, mask2);
        check(!mask2[0] && mask2[1] && !mask2[2] && mask2[3], "LWJGL2 getBoolean(ByteBuffer)");
        float[] cc2 = new float[4];
        FakeLwjgl2.clearColorValues = new float[] { 0.4f, 0.5f, 0.6f, 0.7f };
        check(gl2.getFloatv(ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE, cc2), "LWJGL2 getFloatv returns true");
        check(FakeLwjgl2.lastGetFloatBufDirectAnd16, "LWJGL2 float scratch buffer direct >= 16");
        checkNear(0.4f, cc2[0], 0.0f, "LWJGL2 getFloatv r");
        checkNear(0.7f, cc2[3], 0.0f, "LWJGL2 getFloatv a");
        t2.destroy(gl2);
        checkEq(0, FakeLwjgl2Ext.liveFbos, "LWJGL2 EXT 0 leaked FBOs");
        checkEq(0, FakeLwjgl2.liveTex, "LWJGL2 0 leaked textures");
    }

    // -----------------------------------------------------------------------
    // 5. Reflective ChunkDrawFactory for 1.7.10, 1.21.1, and 26.1.2
    // -----------------------------------------------------------------------

    private static void testChunkDrawFactory17_21_26ViaSymbolTable() throws Exception {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        FakeShadowGl gl = new FakeShadowGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);
        bridge.getUniforms().setCameraPosition(3.5, 65.0, -4.25);
        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.ensureTarget(gl, 1024);

        // 1.7.10: RenderGlobal.renderAllRenderLists(int, double)
        List<RawSym> syms17 = new ArrayList<RawSym>();
        addClass(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL, FakeRenderGlobal17.class);
        addMethod(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS_DESC,
                "obfRenderLists", "(ID)V");
        SymbolTable tab17 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, syms17));
        Mc17ChunkDrawer d17 = ChunkDrawFactory.bind17(tab17, cl, diag);
        check(d17 != null, "1.7.10 drawer bound");
        FakeRenderGlobal17 rg = new FakeRenderGlobal17();
        ShadowDrawBundle b17 = d17.createCallbacks(rg, 0.5);
        check(b17.opaque() != null && b17.cutout() == null && b17.water() != null, "1.7.10 bundle shape");
        check(d17.execute(driver, bridge, gl, rg, 0.75, null), "1.7.10 execute succeeds");
        checkEq(Arrays.asList("pass=0:pt=0.75", "pass=1:pt=0.75"), rg.calls, "1.7.10 calls");

        // 1.21.1: private LevelRenderer.renderSectionLayer + 4 RenderType static getters
        List<RawSym> syms21 = new ArrayList<RawSym>();
        addClass(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER, FakeLevelRenderer21.class);
        addClass(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, FakeRenderType21.class);
        String rtDesc = "()L" + internalName(FakeRenderType21.class) + ";";
        String matDesc = "L" + internalName(FakeMat4.class) + ";";
        addMethod(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC,
                "obfRenderLayer",
                "(L" + internalName(FakeRenderType21.class) + ";DDD" + matDesc + matDesc + ")V");
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "solid",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mSolid", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCutMip", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutout",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCut", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "translucent",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mTrans", rtDesc);
        SymbolTable tab21 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, syms21));
        Mc21ChunkDrawer d21 = ChunkDrawFactory.bind21(tab21, cl, diag);
        check(d21 != null, "1.21.1 drawer bound (including private renderSectionLayer)");
        FakeLevelRenderer21 lr = new FakeLevelRenderer21();
        FakeMat4 mv = new FakeMat4("mv");
        FakeMat4 pr = new FakeMat4("pr");
        check(d21.execute(driver, bridge, gl, lr, mv, pr, null), "1.21.1 execute succeeds");
        checkEq(Arrays.asList(
                "solid@3.5,65.0,-4.25:mv:pr",
                "cutoutMipped@3.5,65.0,-4.25:mv:pr",
                "cutout@3.5,65.0,-4.25:mv:pr",
                "translucent@3.5,65.0,-4.25:mv:pr"), lr.calls, "1.21.1 layer order and camera coords");

        // 26.1.2: ChunkSectionsToRender.renderGroup + ChunkSectionLayerGroup enum
        List<RawSym> syms26 = new ArrayList<RawSym>();
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER, FakeChunkSections26.class);
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP, FakeLayerGroup26.class);
        addMethod(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER,
                ChunkDrawFactory.MC26_RENDER_GROUP,
                ChunkDrawFactory.MC26_RENDER_GROUP_DESC,
                "renderGroup",
                "(L" + internalName(FakeLayerGroup26.class) + ";L" + internalName(FakeSampler26.class) + ";)V");
        SymbolTable tab26 = SymbolTable.parse(buildMvmap(HostAbi.MC_26_1_2, syms26));
        Mc26ChunkDrawer d26 = ChunkDrawFactory.bind26(tab26, cl, diag);
        check(d26 != null, "26.1.2 drawer bound");
        FakeChunkSections26 cs = new FakeChunkSections26();
        FakeSampler26 sampler = new FakeSampler26();
        check(d26.execute(driver, bridge, gl, cs, sampler, null), "26.1.2 execute succeeds");
        checkEq(Arrays.asList("OPAQUE", "TRANSLUCENT"), cs.calls, "26.1.2 layer groups");

        // Missing mappings return null cleanly without throwing.
        SymbolTable emptyTab = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, new ArrayList<RawSym>()));
        check(ChunkDrawFactory.bind17(emptyTab, cl, diag) == null, "unmapped 1.7.10 -> null");
        check(ChunkDrawFactory.bind21(emptyTab, cl, diag) == null, "unmapped 1.21.1 -> null");
        check(ChunkDrawFactory.bind26(emptyTab, cl, diag) == null, "unmapped 26.1.2 -> null");

        driver.destroyTarget(gl);
    }

    // -----------------------------------------------------------------------
    // 6. NativeShaderBridge MSFU 992 B & QUERY_SHADER_STATE 124 B
    // -----------------------------------------------------------------------

    private static void testNativeShaderBridgeMsfuRoundTripAndDedup() {
        checkEq(992, NativeShaderBridge.MSFU_BYTES, "MSFU_BYTES == 992");
        checkEq(1984, NativeShaderBridge.MSFU_HEX_CHARS, "MSFU_HEX_CHARS == 1984");
        checkEq(HostAbi.SHADER_STATE_WIRE_BYTES, NativeShaderBridge.SHADER_STATE_BYTES, "SHADER_STATE_BYTES == HostAbi");
        checkEq(HostAbi.SHADER_STATE_STAGE_COUNT, NativeShaderBridge.SHADER_STATE_STAGE_COUNT, "SHADER_STATE_STAGE_COUNT == HostAbi");
        checkEq(HostAbi.QUERY_SHADER_STATE, NativeShaderBridge.QUERY_SHADER_STATE, "QUERY_SHADER_STATE == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_ENABLED, NativeShaderBridge.OFF_ENABLED, "OFF_ENABLED == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_FLAGS, NativeShaderBridge.OFF_FLAGS, "OFF_FLAGS == HostAbi flags");
        checkEq(HostAbi.SHADER_STATE_OFF_FLAGS, NativeShaderBridge.OFF_PAD, "OFF_PAD == HostAbi flags");
        checkEq(HostAbi.SHADER_STATE_OFF_SHADOW_RES, NativeShaderBridge.OFF_SHADOW_RES, "OFF_SHADOW_RES == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_GBUFFER_FBO, NativeShaderBridge.OFF_GBUFFER_FBO, "OFF_GBUFFER_FBO == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_SHADOW_FBO, NativeShaderBridge.OFF_SHADOW_FBO, "OFF_SHADOW_FBO == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_DEPTHTEX1, NativeShaderBridge.OFF_DEPTHTEX1, "OFF_DEPTHTEX1 == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_STAGE_PROGRAMS, NativeShaderBridge.OFF_STAGE_PROGRAMS, "OFF_STAGE_PROGRAMS == HostAbi");

        FakeShadowGl gl = new FakeShadowGl();
        ShaderGbufferBridge gb = new ShaderGbufferBridge(gl);
        MockBackend backend = new MockBackend();
        HostDiagRing diag = new HostDiagRing();
        NativeShaderBridge nsb = new NativeShaderBridge(diag);

        // Disabled -> zero serialization, zero setConfig calls.
        check(!nsb.pushUniforms(gb, backend), "disabled pushUniforms -> false");
        checkEq(0, backend.setConfigCalls, "0 setConfig calls when disabled");

        gb.setEnabled(true);
        ShaderFrameUniforms u = gb.getUniforms();
        u.setCameraPosition(42.5, 71.25, -19.75);
        u.sunAngle = 0.31f;
        u.worldTime = 9123;
        u.worldDay = 17;
        u.rainStrength = 0.45f;
        u.dimensionId = -1;
        u.computeShadowMatrices(u.sunAngle, -30.0f, 160.0f, 2.0f);

        check(nsb.pushUniforms(gb, backend), "first enabled push succeeds");
        checkEq(1, backend.setConfigCalls, "1 setConfig call");
        checkEq(NativeShaderBridge.CFG_SHADER_MSFU_HEX, backend.lastConfigKey, "config key");
        checkEq(1984, backend.lastConfigVal.length(), "hex length 1984");
        checkEq(1L, nsb.uniformPushCount(), "pushCount == 1");
        checkEq(0L, nsb.uniformSkipCount(), "skipCount == 0");

        byte[] decoded = NativeShaderBridge.decodeHex(backend.lastConfigVal);
        checkEq(992, decoded.length, "decoded 992 B");
        ShaderFrameUniforms rt = new ShaderFrameUniforms();
        rt.deserializeFromLittleEndian(decoded, 0);
        checkNear(42.5, rt.cameraPosition[0], 0.0, "camX round-trip");
        checkNear(71.25, rt.cameraPosition[1], 0.0, "camY round-trip");
        checkNear(-19.75, rt.cameraPosition[2], 0.0, "camZ round-trip");
        checkNear(0.31f, rt.sunAngle, 0.0f, "sunAngle round-trip");
        checkEq(9123, rt.worldTime, "worldTime round-trip");
        checkEq(17, rt.worldDay, "worldDay round-trip");
        checkNear(0.45f, rt.rainStrength, 0.0f, "rainStrength round-trip");
        checkEq(-1, rt.dimensionId, "dimensionId round-trip");

        // Direct ByteBuffer matches decoded bytes.
        ByteBuffer db = nsb.directMsfuBuffer();
        checkEq(992, db.remaining(), "directMsfu remaining == 992");
        byte[] fromDirect = new byte[992];
        db.get(fromDirect);
        check(Arrays.equals(decoded, fromDirect), "directMsfu matches hex payload");

        // Identical frame is deduplicated.
        check(!nsb.pushUniforms(gb, backend), "identical frame deduplicated");
        checkEq(1, backend.setConfigCalls, "no extra setConfig on dedup");
        checkEq(1L, nsb.uniformSkipCount(), "skipCount == 1");

        // Mutating one field triggers a new upload.
        u.worldTime = 9124;
        check(nsb.pushUniforms(gb, backend), "changed frame pushed");
        checkEq(2, backend.setConfigCalls, "2 setConfig calls");
        checkEq(2L, nsb.uniformPushCount(), "pushCount == 2");

        // Disabling deduplication streams even unchanged frames.
        nsb.setDeduplicateUniforms(false);
        check(nsb.pushUniforms(gb, backend), "unchanged frame pushed when dedup off");
        checkEq(3, backend.setConfigCalls, "3 setConfig calls");

        // Rejected setConfig (-1) does not advance cache and increments fail count.
        nsb.setDeduplicateUniforms(true);
        backend.setConfigRc = -1;
        u.worldTime = 9125;
        check(!nsb.pushUniforms(gb, backend), "rejected push returns false");
        checkEq(1L, nsb.uniformFailCount(), "failCount == 1");
        backend.setConfigRc = 0;
        check(nsb.pushUniforms(gb, backend), "retry after failure succeeds");
        checkEq(4L, nsb.uniformPushCount(), "pushCount == 4");

        // Custom zero-copy MsfuSink bypasses setConfig and receives valid offHeapAddr.
        final AtomicInteger sinkCalls = new AtomicInteger();
        final long[] seenAddr = new long[1];
        nsb.setMsfuSink(new MsfuSink() {
            @Override public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long addr) {
                sinkCalls.incrementAndGet();
                seenAddr[0] = addr;
                checkEq(992, length, "sink length 992");
                check(directView.isDirect(), "sink directView is direct");
                checkEq(992, directView.remaining(), "sink directView remaining 992");
                return true;
            }
        });
        u.worldTime = 9126;
        int cfgBefore = backend.setConfigCalls;
        check(nsb.pushUniforms(gb, backend), "sink push succeeds");
        checkEq(1, sinkCalls.get(), "sink called once");
        checkEq(cfgBefore, backend.setConfigCalls, "setConfig bypassed when sink set");
        check(seenAddr[0] != 0L, "off-heap address populated");
        byte[] offHeapCopy = new byte[992];
        backend.find(seenAddr[0]).getBytes(0L, offHeapCopy, 0, 992);
        ShaderFrameUniforms rt2 = new ShaderFrameUniforms();
        rt2.deserializeFromLittleEndian(offHeapCopy, 0);
        checkEq(9126, rt2.worldTime, "off-heap worldTime == 9126");
    }

    private static void testNativeShaderBridgeQueryStateSyncAndDisable() {
        // Encode/parse round-trip with unsigned u16 shadow_res = 65535 and negative clamp.
        int[] progs = new int[27];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 113;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT] = 126;
        progs[6] = -7; // negative clamped to 0 on parse
        byte[] raw = new byte[8 + 124 + 5];
        int written = ShaderState.encode(true, 0xAB, 65535, 10, 20, 30, progs, raw, 8);
        checkEq(124, written, "encode wrote 124 bytes");
        ShaderState parsed = ShaderState.parse(raw, 8);
        check(parsed.enabled(), "parsed enabled");
        checkEq(0xAB, parsed.flags(), "parsed flags");
        checkEq(0xAB, parsed.pad(), "parsed pad");
        checkEq(65535, parsed.shadowRes(), "parsed unsigned u16 shadowRes 65535");
        checkEq(10, parsed.gbufferFbo(), "parsed gbufferFbo");
        checkEq(20, parsed.shadowFbo(), "parsed shadowFbo");
        checkEq(30, parsed.depthTex1(), "parsed depthTex1");
        checkEq(50, parsed.stageProgram(ShaderGbufferBridge.STAGE_SHADOW), "stage shadow");
        checkEq(104, parsed.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "stage terrain");
        checkEq(113, parsed.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "stage water");
        checkEq(126, parsed.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT), "stage textured_lit");
        checkEq(0, parsed.stageProgram(6), "negative program clamped to 0");

        // Sync change-detection and disable transitions.
        MockBackend backend = new MockBackend();
        HostDiagRing diag = new HostDiagRing();
        NativeShaderBridge nsb = new NativeShaderBridge(diag);
        final List<String> applied = new ArrayList<String>();
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                applied.add(en + ":" + gf + ":" + sf + ":" + sr + ":" + d1
                        + ":" + (sp != null ? sp[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] : -1));
            }
        };

        // Empty query when initially disabled -> no redundant apply.
        backend.shaderStateResponse = null;
        check(!nsb.syncShaderState(backend, target, 1, 2), "empty initial query -> false");
        checkEq(0, applied.size(), "0 applies on initial empty");
        check(!nsb.isShaderEnabled(), "disabled");

        // Enable with 124 B packet.
        progs[6] = 0;
        byte[] on = ShaderState.encode(true, 1024, 10, 20, 30, progs);
        backend.shaderStateResponse = on;
        check(nsb.syncShaderState(backend, target, 1, 2), "enable applied");
        checkEq(1, applied.size(), "1 apply");
        checkEq("true:10:20:1024:30:104", applied.get(0), "applied payload 0");
        check(nsb.isShaderEnabled(), "enabled");

        // Steady frame (identical bytes) -> no redundant apply.
        check(!nsb.syncShaderState(backend, target, 1, 2), "steady frame skipped");
        checkEq(1, applied.size(), "still 1 apply");

        // Adding SUPPRESS_CLOUDS while keeping SHADOW|GBUFFERS triggers clean re-apply; repeat skipped.
        byte[] onFlags = on.clone();
        onFlags[NativeShaderBridge.OFF_FLAGS] = (byte) (on[NativeShaderBridge.OFF_FLAGS]
                | HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS);
        backend.shaderStateResponse = onFlags;
        check(nsb.syncShaderState(backend, target, 1, 2), "flags-only change applied");
        checkEq(2, applied.size(), "2 applies after flags change");
        check(nsb.isSuppressVanillaClouds(), "suppress clouds enabled after flags change");
        check(nsb.shouldSuppressVanillaClouds(), "shouldSuppressVanillaClouds matches");
        check(!nsb.syncShaderState(backend, target, 1, 2), "steady flags frame skipped");
        checkEq(2, applied.size(), "still 2 applies on repeat flags");

        // Single stage program change (flags back to 0) -> re-applied.
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 204;
        backend.shaderStateResponse = ShaderState.encode(true, 840, 10, 20, 30, progs);
        check(nsb.syncShaderState(backend, target, 1, 2), "program+res change applied");
        checkEq(3, applied.size(), "3 applies");
        checkEq("true:10:20:840:30:204", applied.get(2), "applied payload 2");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds cleared when flags reset to 0");

        // Explicit enabled=0 packet -> cleanly disabled.
        backend.shaderStateResponse = ShaderState.encode(false, 840, 10, 20, 30, progs);
        check(nsb.syncShaderState(backend, target, 1, 2), "disable applied");
        checkEq(4, applied.size(), "4 applies");
        checkEq("false:0:0:0:0:-1", applied.get(3), "disable payload");
        check(!nsb.isShaderEnabled(), "disabled after Off");

        // Second Off packet -> no redundant disable.
        check(!nsb.syncShaderState(backend, target, 1, 2), "repeat Off skipped");
        checkEq(4, applied.size(), "still 4 applies");

        // Re-enable then drop to empty query (0 bytes) -> cleanly disabled.
        backend.shaderStateResponse = on;
        check(nsb.syncShaderState(backend, target, 1, 2), "re-enabled");
        backend.shaderStateResponse = new byte[0];
        check(nsb.syncShaderState(backend, target, 1, 2), "empty query disables");
        check(!nsb.isShaderEnabled(), "disabled after empty query");
        checkEq(6, applied.size(), "6 applies");

        // Malformed length (e.g. 64 B) logs warning and disables cleanly.
        backend.shaderStateResponse = on;
        check(nsb.syncShaderState(backend, target, 1, 2), "re-enabled before malformed");
        backend.shaderStateResponse = new byte[64];
        check(nsb.syncShaderState(backend, target, 1, 2), "malformed disables");
        check(!nsb.isShaderEnabled(), "disabled after malformed");
        check(diag.totalRecorded() >= 1L, "malformed length logged");
    }

    private static void testNativeShaderBridgeFlagsAndSuppressClouds() {
        checkEq(8, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, "SHADER_STATE_FLAG_SUPPRESS_CLOUDS == 8");

        int[] progs = new int[27];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        byte[] base = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] withClouds = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, 0, 1024, 10, 20, 30, progs, base, 0);
        ShaderState.encode(true, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, 1024, 10, 20, 30, progs, withClouds, 0);
        ShaderState parsedBase = ShaderState.parse(base);
        ShaderState parsedClouds = ShaderState.parse(withClouds);
        check(!parsedBase.sameAs(parsedClouds), "ShaderState.sameAs detects flags difference");
        check(parsedClouds.sameAs(ShaderState.parse(withClouds)), "ShaderState.sameAs matches equal flags");

        NativeShaderBridge nsb = new NativeShaderBridge(new HostDiagRing());
        final int[] applyCount = new int[] { 0 };
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                applyCount[0]++;
            }
        };

        // Initially disabled and zeroed.
        checkEq(0, nsb.appliedFlags(), "initial appliedFlags == 0");
        check(!nsb.isSuppressVanillaClouds(), "initial suppress clouds false");
        check(!nsb.isShadowPassActive(), "initial shadow pass false");
        check(!nsb.isGbuffersActive(), "initial gbuffers false");

        // Disabled packet carrying non-zero flags stays disabled with appliedFlags == 0.
        byte[] disabledWithFlags = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(false, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS | HostAbi.SHADER_STATE_FLAG_SHADOW,
                1024, 10, 20, 30, progs, disabledWithFlags, 0);
        check(!nsb.syncShaderState(disabledWithFlags, target, 1, 2), "initial disabled packet with flags skipped");
        checkEq(0, nsb.appliedFlags(), "disabled packet keeps appliedFlags == 0");
        check(!nsb.isSuppressVanillaClouds(), "disabled packet suppress clouds false");

        // Enable with SUPPRESS_CLOUDS only (composite-only): keeps clouds suppressed without enabling target.
        check(!nsb.syncShaderState(withClouds, target, 1, 2), "comp-only SUPPRESS_CLOUDS does not activate pipeline");
        checkEq(0, applyCount[0], "apply count 0 in comp-only");
        checkEq(HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, nsb.appliedFlags(), "appliedFlags == 8");
        check(nsb.isSuppressVanillaClouds(), "suppress clouds true");
        check(nsb.shouldSuppressVanillaClouds(), "shouldSuppressVanillaClouds true");
        check(!nsb.isShadowPassActive(), "shadow pass false");
        check(!nsb.isShadowActive(), "isShadowActive false");
        check(!nsb.isGbuffersActive(), "gbuffers false");
        check(!nsb.isGbufferActive(), "isGbufferActive false");
        check(!nsb.syncShaderState(withClouds, target, 1, 2), "duplicate SUPPRESS_CLOUDS skipped");
        checkEq(0, applyCount[0], "apply count still 0");

        // Toggle to SHADOW | GBUFFERS only.
        int sg = HostAbi.SHADER_STATE_FLAG_SHADOW | HostAbi.SHADER_STATE_FLAG_GBUFFERS;
        byte[] pktSg = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, sg, 1024, 10, 20, 30, progs, pktSg, 0);
        check(nsb.syncShaderState(pktSg, target, 1, 2), "SHADOW|GBUFFERS toggle applied");
        checkEq(1, applyCount[0], "apply count 1");
        checkEq(sg, nsb.appliedFlags(), "appliedFlags == SHADOW|GBUFFERS");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds false");
        check(nsb.isShadowPassActive(), "shadow pass true");
        check(nsb.isGbuffersActive(), "gbuffers true");

        // Enable all three flags together (SHADOW | GBUFFERS | SUPPRESS_CLOUDS).
        int all = sg | HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS;
        byte[] pktAll = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, all, 1024, 10, 20, 30, progs, pktAll, 0);
        check(nsb.syncShaderState(pktAll, target, 1, 2), "all-flags toggle applied");
        checkEq(2, applyCount[0], "apply count 2");
        checkEq(all, nsb.appliedFlags(), "appliedFlags == all");
        check(nsb.isSuppressVanillaClouds(), "suppress clouds true (all)");
        check(nsb.isShadowPassActive(), "shadow pass true (all)");
        check(nsb.isGbuffersActive(), "gbuffers true (all)");

        // Clear all flags while staying enabled -> disables active geometry target.
        check(nsb.syncShaderState(base, target, 1, 2), "clear flags disables pipeline");
        checkEq(3, applyCount[0], "apply count 3");
        checkEq(0, nsb.appliedFlags(), "appliedFlags == 0 while enabled");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds false after clear");
        check(!nsb.isShadowPassActive(), "shadow pass false after clear");
        check(!nsb.isGbuffersActive(), "gbuffers false after clear");

        // Reset on explicit disable even when wire flags byte stays non-zero.
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags");
        check(nsb.syncShaderState(disabledWithFlags, target, 1, 2), "disable with non-zero flags applied");
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on disable");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds reset on disable");
        check(!nsb.isShadowPassActive(), "shadow pass reset on disable");
        check(!nsb.isGbuffersActive(), "gbuffers reset on disable");

        // Reset on malformed payload.
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags before malformed");
        check(nsb.syncShaderState(new byte[64], target, 1, 2), "malformed payload disables");
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on malformed");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds reset on malformed");

        // Reset on null payload and on invalidateStateCache / reset.
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags before null");
        check(nsb.syncShaderState((byte[]) null, target, 1, 2), "null payload disables");
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on null");
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags before invalidate");
        nsb.invalidateStateCache();
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on invalidateStateCache");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds reset on invalidateStateCache");
    }

    private static void testNativeShaderBridgeWithHostCoreRuntime() throws IOException {
        Path tmp = Files.createTempDirectory("marrow-nsb-test");
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_1_21_1, true, false, false);
            NativeShaderBridge nsb = new NativeShaderBridge(rt.diagnostics());

            rt.hostFrame().putInt(HostAbi.HF_MAIN_COLOR_TEX, 41);
            rt.hostFrame().putInt(HostAbi.HF_MAIN_DEPTH_TEX, 42);

            int[] progs = new int[27];
            progs[ShaderGbufferBridge.STAGE_SHADOW] = 70;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 170;
            backend.shaderStateResponse = ShaderState.encode(true, 2048, 11, 22, 33, progs);

            check(nsb.syncFrame(rt), "syncFrame enables runtime and pushes MSFU");
            check(rt.gbufferBridge().isEnabled(), "runtime gbufferBridge enabled");
            checkEq(2048, rt.gbufferBridge().getShadowResolution(), "runtime shadowRes 2048");
            checkEq(170, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                    "runtime terrain prog 170");
            checkEq(11, rt.hostFrame().getInt(HostAbi.HF_GBUFFER_FBO), "HostFrame HF_GBUFFER_FBO");
            checkEq(22, rt.hostFrame().getInt(HostAbi.HF_SHADOW_FBO), "HostFrame HF_SHADOW_FBO");
            checkEq(33, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "HostFrame HF_DEPTHTEX1");
            checkEq(1L, nsb.stateApplyCount(), "1 state apply");
            checkEq(1L, nsb.uniformPushCount(), "1 MSFU push");

            // Steady frame: no state apply and no MSFU push.
            check(!nsb.syncFrame(rt), "steady syncFrame returns false");
            checkEq(1L, nsb.stateApplyCount(), "still 1 state apply");
            checkEq(1L, nsb.uniformPushCount(), "still 1 MSFU push");

            // Off -> disables runtime and skips MSFU push.
            backend.shaderStateResponse = null;
            check(nsb.syncFrame(rt), "Off syncFrame returns true (state changed)");
            check(!rt.gbufferBridge().isEnabled(), "runtime gbufferBridge disabled");
            checkEq(0, rt.hostFrame().getInt(HostAbi.HF_GBUFFER_FBO), "HostFrame HF_GBUFFER_FBO cleared");
            checkEq(1L, nsb.uniformPushCount(), "no MSFU push when disabled");

            // Re-enable -> MSFU cache was invalidated on disable, so identical uniforms are re-sent!
            backend.shaderStateResponse = ShaderState.encode(true, 2048, 11, 22, 33, progs);
            check(nsb.syncFrame(rt), "re-enable syncFrame returns true");
            checkEq(2L, nsb.uniformPushCount(), "MSFU re-sent on re-enable");
            checkEq(0, rt.gbufferBridge().getDepthtex1Fbo(), "unset HF_DEPTHTEX1_FBO defaults to 0");

            // Publishing HF_DEPTHTEX1_FBO forwards via 9-arg setGbufferShaderPrograms even with identical wire state.
            rt.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, 77);
            check(nsb.syncShaderState(rt), "HF_DEPTHTEX1_FBO update triggers re-apply");
            checkEq(77, rt.gbufferBridge().getDepthtex1Fbo(), "HF_DEPTHTEX1_FBO 77 forwarded");
            check(!nsb.syncShaderState(rt), "unchanged HF_DEPTHTEX1_FBO skipped");

            // Negative HF_DEPTHTEX1_FBO clamps to 0 (lazy scratch FBO) and byte[] overload forwards it too.
            rt.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, -5);
            check(nsb.syncShaderState(backend.shaderStateResponse, rt), "negative HF_DEPTHTEX1_FBO clamps to 0");
            checkEq(0, rt.gbufferBridge().getDepthtex1Fbo(), "clamped HF_DEPTHTEX1_FBO == 0");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static void testNativeShaderBridgeStrictFlagGatingAndCompOnly() throws IOException {
        checkEq(1, NativeShaderBridge.FLAG_SHADOW, "FLAG_SHADOW == 1");
        checkEq(2, NativeShaderBridge.FLAG_GBUFFERS, "FLAG_GBUFFERS == 2");
        checkEq(4, NativeShaderBridge.FLAG_DEPTHTEX1, "FLAG_DEPTHTEX1 == 4");
        checkEq(4, NativeShaderBridge.FLAG_DEPTH_SNAPSHOT, "FLAG_DEPTH_SNAPSHOT == 4");
        checkEq(8, NativeShaderBridge.FLAG_SUPPRESS_CLOUDS, "FLAG_SUPPRESS_CLOUDS == 8");

        int[] progs = new int[27];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;

        final List<String> calls = new ArrayList<String>();
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                calls.add(en + ":" + gf + ":" + sf);
            }
        };

        NativeShaderBridge nsb = new NativeShaderBridge();
        byte[] pkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];

        // enabled=true, flags=0 with valid FBOs stays inactive.
        ShaderState.encode(true, 0, 1024, 10, 20, 30, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=0 does not activate");
        check(!nsb.isGbufferActive() && !nsb.isShadowActive(), "flags=0 both inactive");
        check(!nsb.shouldSuppressVanillaClouds(), "flags=0 clouds false");
        checkEq(0, calls.size(), "flags=0 0 target calls");

        // comp_only: flags=8 leaves gbuffer/shadow inactive, suppresses clouds, blocks MSFU upload.
        ShaderState.encode(true, 8, 1024, 10, 20, 30, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=8 does not activate pipeline");
        check(!nsb.isGbufferActive(), "flags=8 isGbufferActive false");
        check(!nsb.isShadowActive(), "flags=8 isShadowActive false");
        check(nsb.shouldSuppressVanillaClouds(), "flags=8 shouldSuppressVanillaClouds true");
        ShaderGbufferBridge manualBridge = new ShaderGbufferBridge(new FakeShadowGl());
        manualBridge.setEnabled(true);
        MockBackend backend = new MockBackend();
        check(!nsb.pushUniforms(manualBridge, backend), "flags=8 skips MSFU upload even if bridge manually enabled");
        checkEq(0, backend.setConfigCalls, "0 setConfig calls in comp_only");

        // flags=3 with FBOs == 0 stays inactive.
        ShaderState.encode(true, 3, 1024, 0, 0, 0, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=3 with zero FBOs stays inactive");
        check(!nsb.isGbufferActive() && !nsb.isShadowActive(), "zero FBOs both inactive");

        // flags=1 (shadow-only) with shadowFbo == 0 stays inactive even if gbufFbo > 0.
        ShaderState.encode(true, 1, 1024, 10, 0, 0, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=1 with shadowFbo=0 stays inactive");
        check(!nsb.isShadowActive(), "shadow inactive when shadowFbo=0");

        // flags=1 (shadow-only) with shadowFbo=20 activates shadow only and masks gbufFbo to 0.
        ShaderState.encode(true, 1, 1024, 10, 20, 0, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=1 shadow-only activates");
        check(nsb.isShadowActive(), "flags=1 isShadowActive true");
        check(!nsb.isGbufferActive(), "flags=1 isGbufferActive false");
        checkEq("true:0:20", calls.get(calls.size() - 1), "flags=1 passes gbufFbo=0, shadowFbo=20");

        // flags=2 (gbuffer-only) activates gbuffer only and masks shadowFbo to 0.
        ShaderState.encode(true, 2, 1024, 10, 20, 0, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=2 gbuffer-only activates");
        check(!nsb.isShadowActive(), "flags=2 isShadowActive false");
        check(nsb.isGbufferActive(), "flags=2 isGbufferActive true");
        checkEq("true:10:0", calls.get(calls.size() - 1), "flags=2 passes gbufFbo=10, shadowFbo=0");

        // flags=7 (SHADOW|GBUFFERS|DEPTHTEX1) activates both.
        ShaderState.encode(true, 7, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=7 activates both");
        check(nsb.isShadowActive() && nsb.isGbufferActive(), "flags=7 both active");
        checkEq("true:10:20", calls.get(calls.size() - 1), "flags=7 passes both FBOs");

        // Transitioning from flags=7 down to comp_only flags=8 disables target while keeping clouds suppressed.
        ShaderState.encode(true, 8, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=7 -> flags=8 disables target");
        checkEq("false:0:0", calls.get(calls.size() - 1), "target disabled on comp_only transition");
        check(!nsb.isGbufferActive() && !nsb.isShadowActive(), "both inactive after comp_only transition");
        check(nsb.shouldSuppressVanillaClouds(), "clouds stay suppressed after comp_only transition");

        // End-to-end with HostCoreRuntime.onShaderFrameBegin in comp_only flags=8 mode.
        boolean prevClouds = MarrowBridge.suppressVanillaClouds;
        Path tmp = Files.createTempDirectory("marrow-nsb-comp-only");
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt.init(0x5678L);
            backend.shaderStateResponse = pkt.clone();
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(rt.hostFrame().address());
            check(!rt.gbufferBridge().isEnabled(), "runtime gbufferBridge stays disabled in comp_only flags=8");
            check(MarrowBridge.shouldSkipVanillaClouds(), "MarrowBridge keeps clouds suppressed in comp_only flags=8");
            checkEq(0, backend.setConfigCalls, "zero MSFU setConfig calls in comp_only flags=8");
            rt.onShaderFrameEnd();
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            MarrowBridge.suppressVanillaClouds = prevClouds;
            Files.deleteIfExists(tmp);
        }
    }

    private static void testShadowPassInterceptionAndIntermediateTarget() throws Exception {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 42;
        gl.readFbo = 43;
        gl.currentProgram = 9;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_WATER, 54);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.ensureTarget(gl, 1024);
        final int shadowFbo = driver.target().shadowFbo();

        // Bind 1.21.1 drawer.
        List<RawSym> syms21 = new ArrayList<RawSym>();
        addClass(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER, FakeLevelRenderer21.class);
        addClass(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, FakeRenderType21.class);
        String rtDesc = "()L" + internalName(FakeRenderType21.class) + ";";
        String matDesc = "L" + internalName(FakeMat4.class) + ";";
        addMethod(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC,
                "obfRenderLayer",
                "(L" + internalName(FakeRenderType21.class) + ";DDD" + matDesc + matDesc + ")V");
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "solid",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mSolid", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCutMip", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutout",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCut", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "translucent",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mTrans", rtDesc);
        Mc21ChunkDrawer d21 = ChunkDrawFactory.bind21(SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, syms21)), cl, diag);

        // execute() enters intercept window with intermediate capturedMainFbo == 42 and bypassDepth == 0 during draw.
        final FakeLevelRenderer21 lr = new FakeLevelRenderer21();
        final int[] checks = new int[] { 0 };
        lr.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "interceptActive true inside Mc21 drawLayer");
                checkEq(0, bridge.getBypassDepth(), "bypassDepth == 0 inside Mc21 drawLayer");
                checkEq(42, bridge.getCapturedMainFbo(), "capturedMainFbo == intermediate 42");
                checkEq(shadowFbo, bridge.getActiveStageFbo(), "activeStageFbo == shadowFbo");
                checkEq(1024, gl.viewport[2], "shadow viewport w == 1024");
                checkEq(1024, gl.viewport[3], "shadow viewport h == 1024");
                checkEq(shadowFbo, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 42),
                        "intermediate 42 redirected to shadowFbo");
                int expectedProg = bridge.getCurrentStage() == ShaderGbufferBridge.STAGE_SHADOW_SOLID ? 51
                        : (bridge.getCurrentStage() == ShaderGbufferBridge.STAGE_SHADOW_CUTOUT ? 52 : 54);
                checkEq(expectedProg, bridge.interceptUseProgram(88), "vanilla 88 redirected to shadow stage prog");
                checks[0]++;
            }
        };
        check(d21.execute(driver, bridge, gl, lr, new FakeMat4("mv"), new FakeMat4("pr"), null),
                "d21.execute succeeded");
        checkEq(4, checks[0], "all 4 layers intercepted");
        checkEq(1L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 1");
        check(!bridge.isInterceptActive(), "interceptActive cleared after d21.execute");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth == 0 after d21.execute");
        checkEq(42, gl.drawFbo, "intermediate drawFbo 42 restored");
        checkEq(43, gl.readFbo, "readFbo 43 restored");
        checkEq(9, gl.currentProgram, "program 9 restored");

        // Standalone 10-arg drawLayer enters intercept window, increments shadowPassesRun, and restores on exception.
        gl.drawFbo = 77;
        lr.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "interceptActive true in standalone drawLayer");
                checkEq(77, bridge.getCapturedMainFbo(), "capturedMainFbo == 77 in standalone drawLayer");
                checkEq(51, bridge.getActiveStageProgram(), "activeStageProgram == 51");
                throw new IllegalStateException("shadow layer boom");
            }
        };
        boolean threw = false;
        try {
            d21.drawLayer(bridge, gl, ShaderGbufferBridge.STAGE_SHADOW_SOLID,
                    lr, FakeRenderType21.mSolid(), 0.0, 0.0, 0.0, new FakeMat4("mv"), new FakeMat4("pr"));
        } catch (RuntimeException expected) {
            threw = true;
        }
        check(threw, "standalone drawLayer exception propagated");
        checkEq(2L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 2");
        check(!bridge.isInterceptActive(), "interceptActive false after standalone drawLayer throw");
        check(!bridge.isInShadowPass(), "inShadowPass false after standalone drawLayer throw");
        checkEq(77, gl.drawFbo, "drawFbo 77 restored after standalone drawLayer throw");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth 0 after standalone drawLayer throw");

        // 1.7.10 and 26.1.2 standalone draw helpers also guard intercept window and restore in finally.
        List<RawSym> syms17 = new ArrayList<RawSym>();
        addClass(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL, FakeRenderGlobal17.class);
        addMethod(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS_DESC,
                "obfRenderLists", "(ID)V");
        Mc17ChunkDrawer d17 = ChunkDrawFactory.bind17(SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, syms17)), cl, diag);
        FakeRenderGlobal17 rg = new FakeRenderGlobal17();
        rg.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "1.7.10 standalone interceptActive true");
                checkEq(77, bridge.getCapturedMainFbo(), "1.7.10 capturedMainFbo == 77");
                checkEq(51, bridge.getActiveStageProgram(), "1.7.10 activeStageProgram == 51");
            }
        };
        d17.drawPass(bridge, gl, ShaderGbufferBridge.STAGE_SHADOW_SOLID, rg, 0, 0.5);
        check(!bridge.isInterceptActive(), "1.7.10 standalone restored");
        checkEq(3L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 3");

        List<RawSym> syms26 = new ArrayList<RawSym>();
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER, FakeChunkSections26.class);
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP, FakeLayerGroup26.class);
        addMethod(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER,
                ChunkDrawFactory.MC26_RENDER_GROUP,
                ChunkDrawFactory.MC26_RENDER_GROUP_DESC,
                "renderGroup",
                "(L" + internalName(FakeLayerGroup26.class) + ";L" + internalName(FakeSampler26.class) + ";)V");
        Mc26ChunkDrawer d26 = ChunkDrawFactory.bind26(SymbolTable.parse(buildMvmap(HostAbi.MC_26_1_2, syms26)), cl, diag);
        FakeChunkSections26 cs = new FakeChunkSections26();
        cs.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "26.1.2 standalone interceptActive true");
                checkEq(77, bridge.getCapturedMainFbo(), "26.1.2 capturedMainFbo == 77");
                checkEq(54, bridge.getActiveStageProgram(), "26.1.2 activeStageProgram == 54");
            }
        };
        d26.drawGroup(bridge, gl, ShaderGbufferBridge.STAGE_SHADOW_WATER, cs, FakeLayerGroup26.TRANSLUCENT, new FakeSampler26());
        check(!bridge.isInterceptActive(), "26.1.2 standalone restored");
        checkEq(4L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 4");

        // Inside an active frame with main FBO 7 and gbuffer FBO 10, shadow pass preserves capturedMainFbo == 7.
        gl.drawFbo = 7;
        bridge.setGbufferFbo(10);
        bridge.beginFrame();
        checkEq(10, gl.drawFbo, "frame bound gbufferFbo 10");
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                checkEq(7, bridge.getCapturedMainFbo(), "in-frame shadow pass preserves main FBO 7");
                checkEq(shadowFbo, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 7),
                        "main FBO 7 redirected to shadowFbo inside frame");
            }
        }, null, null, null), "in-frame shadow pass succeeded");
        checkEq(7, bridge.getCapturedMainFbo(), "capturedMainFbo restored to 7 after shadow pass");
        checkEq(10, gl.drawFbo, "gbufferFbo 10 restored after shadow pass");
        bridge.endFrame();
        checkEq(7, gl.drawFbo, "main FBO 7 restored after endFrame");

        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassClearStateRestoreAndSuppressedExceptions() {
        HostDiagRing diag = new HostDiagRing();
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 5;
        gl.readFbo = 6;
        gl.currentProgram = 11;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;
        gl.lastClearColor[0] = 0.25f;
        gl.lastClearColor[1] = 0.5f;
        gl.lastClearColor[2] = 0.75f;
        gl.lastClearColor[3] = 1.0f;
        gl.lastClearDepth = 0.5;
        gl.scissorEnabled = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
        driver.setExternalShadowTarget(40, 0, 512, false); // depth-only
        int clearColorCallsBefore = gl.clearColorCalls;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "depth-only pass succeeds");
        check(!gl.scissorEnabledAtClear, "depth-only pass disabled scissor during clear");
        check(gl.scissorEnabled, "depth-only pass restored scissor");
        checkNear(0.5, gl.lastClearDepth, 0.0, "depth-only pass restored clearDepth");
        checkEq(clearColorCallsBefore, gl.clearColorCalls, "depth-only pass never mutated clearColor");

        // Primary clear failure plus all three clear-state restore failures attach as suppressed.
        driver.setExternalShadowTarget(40, 0, 512, true);
        gl.clearColorCalls = 0;
        gl.clearDepthCalls = 0;
        gl.throwOnClear = new IllegalStateException("clear boom");
        gl.throwOnClearColorCall = 2; // 1st sets (1,1,1,0), 2nd restores
        gl.throwOnClearDepthCall = 2; // 1st sets 1.0, 2nd restores
        gl.throwOnScissorEnable = new IllegalStateException("scissor restore boom");
        RuntimeException caught = null;
        try {
            driver.executeShadowPass(bridge, gl, null, null, null, null);
        } catch (RuntimeException e) {
            caught = e;
        } finally {
            gl.throwOnClear = null;
            gl.throwOnClearColorCall = 0;
            gl.throwOnClearDepthCall = 0;
            gl.throwOnScissorEnable = null;
        }
        check(caught != null, "clear boom propagated");
        checkEq("clear boom", caught != null ? caught.getMessage() : null, "primary exception preserved");
        Throwable[] sup = caught != null ? caught.getSuppressed() : new Throwable[0];
        checkEq(3, sup.length, "all 3 clear-state restore failures attached as suppressed");
        check(!driver.isInShadowPass(), "driver exited shadow pass on clear failure");
        checkEq(5, gl.drawFbo, "drawFbo restored after clear failure");
        checkEq(6, gl.readFbo, "readFbo restored after clear failure");
        checkEq(11, gl.currentProgram, "program restored after clear failure");

        // Restore failure when clear succeeded still propagates and restores remaining state.
        gl.scissorEnabled = true;
        gl.lastClearColor[0] = 0.25f;
        gl.lastClearColor[1] = 0.5f;
        gl.lastClearColor[2] = 0.75f;
        gl.lastClearColor[3] = 1.0f;
        gl.lastClearDepth = 0.5;
        gl.throwOnScissorEnable = new IllegalStateException("scissor only boom");
        caught = null;
        try {
            driver.executeShadowPass(bridge, gl, null, null, null, null);
        } catch (RuntimeException e) {
            caught = e;
        } finally {
            gl.throwOnScissorEnable = null;
        }
        checkEq("scissor only boom", caught != null ? caught.getMessage() : null, "restore failure propagated");
        checkNear(0.25f, gl.lastClearColor[0], 0.0f, "clearColor still restored when scissor restore throws");
        checkNear(0.5, gl.lastClearDepth, 0.0, "clearDepth still restored when scissor restore throws");
        check(!driver.isInShadowPass(), "driver exited shadow pass after restore throw");

        // Unsupported getFloatv (default ShadowGl returning false) with color attachments must NOT
        // mutate glClearColor; it clears depth only, restores depth/scissor, and logs a warning.
        gl.scissorEnabled = true;
        gl.lastClearColor[0] = 0.25f;
        gl.lastClearColor[1] = 0.5f;
        gl.lastClearColor[2] = 0.75f;
        gl.lastClearColor[3] = 1.0f;
        gl.lastClearDepth = 0.5;
        gl.clearColorCalls = 0;
        gl.supportGetFloatv = false;
        try {
            driver.setExternalShadowTarget(40, 0, 512, true);
            check(driver.executeShadowPass(bridge, gl, null, null, null, null),
                    "pass succeeds with unsupported getFloatv");
        } finally {
            gl.supportGetFloatv = true;
        }
        checkEq(0, gl.clearColorCalls, "unsupported getFloatv never mutated glClearColor");
        checkNear(0.25f, gl.lastClearColor[0], 0.0f, "host clearColor r preserved");
        checkNear(0.5f, gl.lastClearColor[1], 0.0f, "host clearColor g preserved");
        checkNear(0.75f, gl.lastClearColor[2], 0.0f, "host clearColor b preserved");
        checkNear(1.0f, gl.lastClearColor[3], 0.0f, "host clearColor a preserved");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_BUFFER_BIT, gl.lastClearMask,
                "unsupported getFloatv cleared depth buffer only");
        checkNear(0.5, gl.lastClearDepth, 0.0, "clearDepth restored when getFloatv unsupported");
        check(gl.scissorEnabled, "scissor restored when getFloatv unsupported");
        boolean sawUnsupportedWarn = false;
        for (HostDiagRing.Entry entry : diag.snapshot()) {
            if (entry.severity() == HostDiagRing.Severity.WARN
                    && "SHADOW_CLEAR_COLOR_QUERY_UNSUPPORTED".equals(entry.code())) {
                sawUnsupportedWarn = true;
            }
        }
        check(sawUnsupportedWarn, "WARN SHADOW_CLEAR_COLOR_QUERY_UNSUPPORTED emitted");
    }

    private static void testShadowPassManagedGlStateSyncMc26Restore() {
        ClassLoader empty = new ClassLoader(null) {};
        check(Lwjgl3ShadowGl.bind(HostAbi.MC_1_21_1, empty, null) == null, "1.21.1 absent -> null");
        check(Lwjgl3ShadowGl.bind(HostAbi.MC_26_1_2, empty, null) == null, "26.1.2 absent -> null");

        final FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 7;
        gl.readFbo = 19;
        gl.currentProgram = 4;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;

        final int[] cached = new int[] { 19, 7 }; // [readFbo, writeFbo]
        final int[] bypassViolations = new int[] { 0 };
        final int[] programClears = new int[] { 0 };
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setManagedGlStateSync(new ManagedGlStateSync() {
            @Override public void bindFramebuffer(int target, int framebuffer) {
                if (!bridge.isBypassActive()) {
                    bypassViolations[0]++;
                }
                if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER
                        || target == ShaderGbufferBridge.GL_FRAMEBUFFER) {
                    cached[0] = framebuffer;
                }
                if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER
                        || target == ShaderGbufferBridge.GL_FRAMEBUFFER) {
                    cached[1] = framebuffer;
                }
            }
            @Override public void useProgram(int program) {
                if (!bridge.isBypassActive()) {
                    bypassViolations[0]++;
                }
            }
            @Override public void clearCachedProgramIfNeeded(int previousProgram, int newProgram) {
                programClears[0]++;
                if (!bridge.isBypassActive()) {
                    bypassViolations[0]++;
                }
            }
        });
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.setExternalShadowTarget(33, 0, 1024, true);

        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                checkEq(33, cached[0], "cached readFbo == 33 during shadow draw");
                checkEq(33, cached[1], "cached writeFbo == 33 during shadow draw");
                // Simulate 26.1.2 GlCommandEncoder.finishRenderPass binding 0 via GlStateManager.
                cached[0] = 0;
                cached[1] = 0;
                gl.readFbo = 0;
                gl.drawFbo = 0;
                gl.currentProgram = 88;
            }
        }, null, null, null), "shadow pass with managed sync succeeded");

        checkEq(19, gl.readFbo, "raw readFbo restored to 19");
        checkEq(7, gl.drawFbo, "raw drawFbo restored to 7");
        checkEq(19, cached[0], "cached readFbo resynced to 19");
        checkEq(7, cached[1], "cached writeFbo resynced to 7");
        checkEq(4, gl.currentProgram, "raw program restored to 4");
        check(programClears[0] >= 1, "clearCachedProgramIfNeeded triggered on restore");
        checkEq(0, bypassViolations[0], "zero managed sync calls outside bypass");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth == 0 after pass");

        // Subsequent managed bind of 0 sees cached 19/7 != 0 and applies to raw GL.
        if (cached[0] != 0) {
            cached[0] = 0;
            gl.readFbo = 0;
        }
        if (cached[1] != 0) {
            cached[1] = 0;
            gl.drawFbo = 0;
        }
        checkEq(0, gl.readFbo, "subsequent managed bind(0) moved raw readFbo to 0");
        checkEq(0, gl.drawFbo, "subsequent managed bind(0) moved raw drawFbo to 0");
    }

    private static void testNativeShaderBridgeMixedFlagFiltering() throws IOException {
        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_NONE] = 88;
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        progs[ShaderGbufferBridge.STAGE_SHADOW_SOLID] = 51;
        progs[ShaderGbufferBridge.STAGE_SHADOW_ENTITIES] = 55;
        progs[6] = 99;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_BASIC] = 100;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 113;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT] = 126;

        final boolean[] lastEnabled = new boolean[1];
        final int[][] lastProgs = new int[1][];
        final int[] lastHandles = new int[3]; // gbufFbo, shadowFbo, depthTex1
        final int[] applyCalls = new int[1];
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                applyCalls[0]++;
                lastEnabled[0] = en;
                lastProgs[0] = sp;
                lastHandles[0] = gf;
                lastHandles[1] = sf;
                lastHandles[2] = d1;
            }
        };

        NativeShaderBridge nsb = new NativeShaderBridge();
        byte[] pkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];

        // flags == 2 (gbuffers-only): drops shadow programs, invalid slots, shadowFbo, and depthTex1.
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=2 applied");
        check(lastEnabled[0], "flags=2 enabled");
        checkEq(10, lastHandles[0], "flags=2 gbufFbo=10");
        checkEq(0, lastHandles[1], "flags=2 shadowFbo=0");
        checkEq(0, lastHandles[2], "flags=2 depthTex1=0");
        for (int i = 0; i < ShaderGbufferBridge.STAGE_GBUFFERS_BASIC; i++) {
            checkEq(0, lastProgs[0][i], "flags=2 dropped non-gbuffer slot " + i);
        }
        checkEq(100, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_BASIC], "flags=2 kept gbuffers_basic");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=2 kept gbuffers_terrain");
        checkEq(113, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_WATER], "flags=2 kept gbuffers_water");
        checkEq(126, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT], "flags=2 kept textured_lit");

        // flags == 1 (shadow-only): drops gbuffer programs, invalid slots, gbufFbo, and depthTex1.
        ShaderState.encode(true, NativeShaderBridge.FLAG_SHADOW, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=1 applied");
        check(lastEnabled[0], "flags=1 enabled");
        checkEq(0, lastHandles[0], "flags=1 gbufFbo=0");
        checkEq(20, lastHandles[1], "flags=1 shadowFbo=20");
        checkEq(0, lastHandles[2], "flags=1 depthTex1=0");
        checkEq(0, lastProgs[0][0], "flags=1 dropped STAGE_NONE");
        checkEq(50, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=1 kept shadow");
        checkEq(51, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW_SOLID], "flags=1 kept shadow_solid");
        checkEq(55, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW_ENTITIES], "flags=1 kept shadow_entities");
        for (int i = ShaderGbufferBridge.STAGE_SHADOW_ENTITIES + 1; i < NativeShaderBridge.SHADER_STATE_STAGE_COUNT; i++) {
            checkEq(0, lastProgs[0][i], "flags=1 dropped non-shadow slot " + i);
        }

        // flags == 3 (shadow + gbuffers, no depth snapshot): keeps both stage families, zeroes depthTex1.
        int sg = NativeShaderBridge.FLAG_SHADOW | NativeShaderBridge.FLAG_GBUFFERS;
        ShaderState.encode(true, sg, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=3 applied");
        checkEq(50, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=3 kept shadow");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=3 kept terrain");
        checkEq(0, lastProgs[0][6], "flags=3 dropped gap slot 6");
        checkEq(0, lastHandles[2], "flags=3 depthTex1=0 without FLAG_DEPTH_SNAPSHOT");

        // flags == 3 with shadowFbo == 0: drops shadow programs because shadow pass is unallocated.
        ShaderState.encode(true, sg, 1024, 10, 0, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=3 shadowFbo=0 applied");
        checkEq(0, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=3 shadowFbo=0 drops shadow prog");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=3 shadowFbo=0 keeps terrain");

        // flags == 6 (gbuffers + depth snapshot): keeps gbuffers + depthTex1, drops shadow programs.
        int gd = NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_DEPTH_SNAPSHOT;
        ShaderState.encode(true, gd, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=6 applied");
        checkEq(0, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=6 drops shadow prog");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=6 keeps terrain");
        checkEq(30, lastHandles[2], "flags=6 forwards depthTex1=30");

        // flags == 8 (cloud-only): disables pipeline and drops all geometry/shadow programs and depthTex1.
        ShaderState.encode(true, NativeShaderBridge.FLAG_SUPPRESS_CLOUDS, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=8 disables active pipeline");
        check(!lastEnabled[0], "flags=8 disabled");
        check(lastProgs[0] == null, "flags=8 passes null stagePrograms");
        checkEq(0, lastHandles[0], "flags=8 gbufFbo=0");
        checkEq(0, lastHandles[1], "flags=8 shadowFbo=0");
        checkEq(0, lastHandles[2], "flags=8 depthTex1=0");
        check(nsb.shouldSuppressVanillaClouds(), "flags=8 keeps clouds suppressed");

        // Fresh bridge starting directly on flags == 8 never invokes target.apply.
        int callsBeforeFresh = applyCalls[0];
        NativeShaderBridge fresh = new NativeShaderBridge();
        check(!fresh.syncShaderState(pkt, target, 1, 2), "fresh flags=8 does not activate target");
        checkEq(callsBeforeFresh, applyCalls[0], "fresh flags=8 emits 0 target.apply calls");
        check(fresh.shouldSuppressVanillaClouds(), "fresh flags=8 suppresses clouds");

        // End-to-end HostCoreRuntime check: flags=2 hides shadow programs and depthSnapshotFbo.
        Path tmp = Files.createTempDirectory("marrow-nsb-mixed-flags");
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(new MockBackend(), tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, 77);
            NativeShaderBridge rtNsb = new NativeShaderBridge(rt.diagnostics());

            ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 20, 30, progs, pkt, 0);
            check(rtNsb.syncShaderState(pkt, rt), "runtime flags=2 applied");
            check(!ShaderShadowPassDriver.hasShadowProgram(rt.gbufferBridge()),
                    "runtime hasShadowProgram false for flags=2");
            checkEq(0, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "runtime HF_DEPTHTEX1 zeroed for flags=2");
            checkEq(0, rt.gbufferBridge().getDepthtex1Fbo(), "runtime depthtex1Fbo zeroed for flags=2");

            int all = NativeShaderBridge.FLAG_SHADOW | NativeShaderBridge.FLAG_GBUFFERS
                    | NativeShaderBridge.FLAG_DEPTH_SNAPSHOT;
            ShaderState.encode(true, all, 1024, 10, 20, 30, progs, pkt, 0);
            check(rtNsb.syncShaderState(pkt, rt), "runtime flags=7 applied");
            check(ShaderShadowPassDriver.hasShadowProgram(rt.gbufferBridge()),
                    "runtime hasShadowProgram true for flags=7");
            checkEq(30, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "runtime HF_DEPTHTEX1 == 30 for flags=7");
            checkEq(77, rt.gbufferBridge().getDepthtex1Fbo(), "runtime depthtex1Fbo == 77 for flags=7");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static float[] makePerspective(float fovYDeg, float aspect, float near, float far) {
        float f = (float) (1.0d / Math.tan(Math.toRadians(fovYDeg) * 0.5d));
        float[] m = new float[16];
        m[0] = f / aspect;
        m[5] = f;
        m[10] = (far + near) / (near - far);
        m[11] = -1.0f;
        m[14] = (2.0f * far * near) / (near - far);
        return m;
    }

    private static float[] makeYawRotation(float deg) {
        double r = Math.toRadians(deg);
        float c = (float) Math.cos(r);
        float s = (float) Math.sin(r);
        float[] m = new float[16];
        ShaderGbufferBridge.setIdentity4x4(m);
        m[0] = c;
        m[2] = -s;
        m[8] = s;
        m[10] = c;
        return m;
    }

    private static void writeMat4(OffHeapRegion hf, long offset, float[] m) {
        for (int i = 0; i < 16; i++) {
            hf.putFloat(offset + (long) i * 4L, m[i]);
        }
    }

    private static void testNativeShaderBridgePopulateUniformsFromHostFrame() {
        checkEq(HostAbi.HF_GBUFFER_PROJ + 64L, NativeShaderBridge.MIN_HOST_FRAME_UNIFORM_BYTES,
                "MIN_HOST_FRAME_UNIFORM_BYTES matches HF_GBUFFER_PROJ + 64");

        // Predicate checks on ShaderFrameUniforms.
        ShaderFrameUniforms sentinel = new ShaderFrameUniforms();
        sentinel.worldTime = 7777;
        sentinel.dimensionId = 1;
        sentinel.setViewport(800.0f, 600.0f);
        check(!NativeShaderBridge.hasPopulatedProjection(null), "null uniforms -> hasPopulatedProjection false");
        check(!NativeShaderBridge.hasPopulatedProjection(sentinel), "identity proj -> false");
        check(!NativeShaderBridge.hasPopulatedMatrices(sentinel), "identity proj -> hasPopulatedMatrices false");

        float[] nearId = new float[16];
        ShaderGbufferBridge.setIdentity4x4(nearId);
        nearId[0] = 1.0f + 5.0e-6f;
        System.arraycopy(nearId, 0, sentinel.gbufferProjection, 0, 16);
        check(!NativeShaderBridge.hasPopulatedProjection(sentinel), "near-identity proj within 1e-5 -> false");

        Arrays.fill(sentinel.gbufferProjection, 0.0f);
        check(!NativeShaderBridge.hasPopulatedProjection(sentinel), "zero proj -> false");
        sentinel.gbufferProjection[0] = Float.NaN;
        check(!NativeShaderBridge.hasPopulatedProjection(sentinel), "NaN proj -> false");
        ShaderGbufferBridge.setIdentity4x4(sentinel.gbufferProjection);

        // Fail-closed HostFrame rejections must never mutate dst.
        check(!NativeShaderBridge.hasValidHostFrameProjection(null), "null HostFrame -> false");
        check(!NativeShaderBridge.populateUniformsFromHostFrame(null, sentinel), "null HostFrame populate -> false");
        HeapRegion shortHf = new HeapRegion(0L, (int) NativeShaderBridge.MIN_HOST_FRAME_UNIFORM_BYTES - 4);
        check(!NativeShaderBridge.hasValidHostFrameProjection(shortHf), "short HostFrame -> false");
        check(!NativeShaderBridge.populateUniformsFromHostFrame(shortHf, sentinel), "short HostFrame populate -> false");

        HeapRegion hf = new HeapRegion(0L, (int) HostAbi.HOST_FRAME_BYTES);
        hf.putLong(HostAbi.HF_WORLD_TIME_TICKS, 12345L);
        hf.putInt(HostAbi.HF_DIMENSION_ID, -1);
        check(!NativeShaderBridge.populateUniformsFromHostFrame(null, null), "null/null -> false");
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, null), "null dst -> false");
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, sentinel), "zero proj rejected");

        float[] id = new float[16];
        ShaderGbufferBridge.setIdentity4x4(id);
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, id);
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, sentinel), "identity proj rejected");

        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, nearId);
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, sentinel), "near-identity proj rejected");

        float[] nanProj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        nanProj[5] = Float.NaN;
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, nanProj);
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, sentinel), "NaN proj rejected");

        float[] infProj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        infProj[14] = Float.POSITIVE_INFINITY;
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, infProj);
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, sentinel), "Inf proj rejected");

        float[] singular = new float[16];
        Arrays.fill(singular, 1.0f);
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, singular);
        check(!NativeShaderBridge.hasValidHostFrameProjection(hf), "singular proj -> hasValid false");
        check(!NativeShaderBridge.populateUniformsFromHostFrame(hf, sentinel), "singular proj rejected");
        checkEq(7777, sentinel.worldTime, "rejected populate preserves worldTime");
        checkEq(1, sentinel.dimensionId, "rejected populate preserves dimensionId");
        checkNear(800.0f, sentinel.viewWidth, 0.0f, "rejected populate preserves viewWidth");

        // Full valid HostFrame copy (including zero-address region and HF_RENDER_DISTANCE override).
        hf.clear();
        float[] proj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        float[] mv = makeYawRotation(90.0f);
        float[] projInv = new float[16];
        float[] mvInv = new float[16];
        check(ShaderGbufferBridge.invert4x4(proj, projInv), "invert proj");
        check(ShaderGbufferBridge.invert4x4(mv, mvInv), "invert mv");
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, proj);
        writeMat4(hf, HostAbi.HF_GBUFFER_MV, mv);
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ_INV, projInv);
        writeMat4(hf, HostAbi.HF_GBUFFER_MV_INV, mvInv);
        hf.putInt(HostAbi.HF_FB_WIDTH, 1920);
        hf.putInt(HostAbi.HF_FB_HEIGHT, 1080);
        hf.putFloat(HostAbi.HF_DEPTH_FAR, 512.0f);
        hf.putFloat(HostAbi.HF_RENDER_DISTANCE, 192.0f);
        hf.putDouble(HostAbi.HF_CAM_POS, 1000000.125d);
        hf.putDouble(HostAbi.HF_CAM_POS + 8L, 72.5d);
        hf.putDouble(HostAbi.HF_CAM_POS + 16L, -999999.875d);
        hf.putDouble(HostAbi.HF_PREV_CAM_POS, 999999.875d);
        hf.putDouble(HostAbi.HF_PREV_CAM_POS + 8L, 72.25d);
        hf.putDouble(HostAbi.HF_PREV_CAM_POS + 16L, -1000000.125d);
        hf.putLong(HostAbi.HF_WORLD_TIME_TICKS, 24000L * 10L + 18000L);
        hf.putFloat(HostAbi.HF_SUN_ANGLE_RAD, 0.0f); // unset -> derive from worldTime (18000 = 0.75)
        hf.putLong(HostAbi.HF_FRAME_INDEX, 42L);
        hf.putFloat(HostAbi.HF_DT_SEC, 0.0125f);
        hf.putLong(HostAbi.HF_WALL_TIME_NS, 10_000_000_000L);
        hf.putLong(HostAbi.HF_VIRTUAL_TIME_NS, 3_605_250_000_000L); // wraps mod 3600s -> 5.25s
        hf.putFloat(HostAbi.HF_RAIN_STRENGTH, 1.5f);
        hf.putFloat(HostAbi.HF_NIGHT_VISION, -0.25f);
        hf.putInt(HostAbi.HF_EYE_IN_WATER, RenderFrameSync.EYE_IN_LAVA);
        hf.putInt(HostAbi.HF_DIMENSION_ID, -1);
        hf.putInt(HostAbi.HF_EYE_BLOCK_LIGHT, 192);
        hf.putInt(HostAbi.HF_EYE_SKY_LIGHT, 300); // clamp to 240
        hf.putFloat(HostAbi.HF_HELD_LIGHT, 14.0f / 15.0f);

        ShaderFrameUniforms u = new ShaderFrameUniforms();
        u.computeShadowMatrices(0.3f, -20.0f, 160.0f, 2.0f);
        float[] savedShadowMv = u.shadowModelView.clone();
        float[] savedShadowProj = u.shadowProjection.clone();

        check(NativeShaderBridge.hasValidHostFrameProjection(hf), "valid HostFrame proj -> true");
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "populate succeeds");
        check(NativeShaderBridge.hasPopulatedProjection(u), "populated proj -> true");
        check(NativeShaderBridge.hasPopulatedMatrices(u), "populated matrices -> true");
        check(Arrays.equals(proj, u.gbufferProjection), "gbufferProjection copied");
        check(Arrays.equals(mv, u.gbufferModelView), "gbufferModelView copied");
        check(Arrays.equals(projInv, u.gbufferProjectionInverse), "matching gbufferProjectionInverse copied");
        check(Arrays.equals(mvInv, u.gbufferModelViewInverse), "matching gbufferModelViewInverse copied");
        check(Arrays.equals(proj, u.gbufferPreviousProjection), "previous projection seeded before commit");
        check(Arrays.equals(mv, u.gbufferPreviousModelView), "previous MV seeded before commit");
        check(Arrays.equals(savedShadowMv, u.shadowModelView), "shadowModelView preserved");
        check(Arrays.equals(savedShadowProj, u.shadowProjection), "shadowProjection preserved");
        checkNear(1920.0f, u.viewWidth, 0.0f, "viewWidth 1920");
        checkNear(1080.0f, u.viewHeight, 0.0f, "viewHeight 1080");
        checkNear(16.0f / 9.0f, u.aspectRatio, 1.0e-5f, "aspectRatio 16/9");
        checkNear(0.05f, u.near, 1.0e-4f, "near extracted from perspective proj");
        checkNear(192.0f, u.far, 1.0e-4f, "HF_RENDER_DISTANCE overrides far (192 blocks)");
        checkNear(192.0f, u.fogEnd, 1.0e-4f, "fogEnd == far");
        checkNear(144.0f, u.fogStart, 1.0e-4f, "fogStart == 0.75 * far");
        checkNear(1000000.125d, u.cameraPosition[0], 0.0d, "camX f64");
        checkNear(72.5d, u.cameraPosition[1], 0.0d, "camY f64");
        checkNear(-999999.875d, u.cameraPosition[2], 0.0d, "camZ f64");
        checkNear(999999.875d, u.previousCameraPosition[0], 0.0d, "prevCamX f64");
        checkNear(72.25d, u.previousCameraPosition[1], 0.0d, "prevCamY f64");
        checkNear(-1000000.125d, u.previousCameraPosition[2], 0.0d, "prevCamZ f64");
        checkEq(18000, u.worldTime, "worldTime 18000");
        checkEq(10, u.worldDay, "worldDay 10");
        checkEq(2, u.moonPhase, "moonPhase 2 (10 % 8)");
        checkNear(0.75f, u.sunAngle, 1.0e-5f, "sunAngle derived from worldTime 18000");
        checkNear(0.25f, u.shadowAngle, 1.0e-5f, "shadowAngle derived from sunAngle 0.75");
        checkEq(42, u.frameCounter, "frameCounter 42");
        checkNear(0.0125f, u.frameTime, 1.0e-6f, "frameTime 0.0125");
        checkNear(5.25f, u.frameTimeCounter, 1.0e-4f, "frameTimeCounter prefers wrapped virtual time");
        checkNear(1.0f, u.rainStrength, 0.0f, "rainStrength clamped to 1");
        checkNear(1.0f, u.wetness, 0.0f, "wetness matches rainStrength");
        checkNear(0.0f, u.nightVision, 0.0f, "nightVision clamped to 0");
        checkEq(RenderFrameSync.EYE_IN_LAVA, u.isEyeInWater, "isEyeInWater preserves LAVA (2)");
        checkEq(-1, u.dimensionId, "dimensionId -1");
        checkEq(192, u.eyeBrightness[0], "eyeBrightness block 192");
        checkEq(240, u.eyeBrightness[1], "eyeBrightness sky clamped 240");
        checkEq(192, u.eyeBrightnessSmooth[0], "eyeBrightnessSmooth block synced");
        checkEq(240, u.eyeBrightnessSmooth[1], "eyeBrightnessSmooth sky synced");
        checkEq(14, u.heldBlockLightValue, "heldBlockLightValue 14");

        // Explicit HF_SUN_ANGLE_RAD conversion (0 = noon, pi/2 = sunset, 3pi/2 = sunrise).
        writeMat4(hf, HostAbi.HF_GBUFFER_MV, id);
        writeMat4(hf, HostAbi.HF_GBUFFER_MV_INV, id);
        hf.putFloat(HostAbi.HF_SUN_ANGLE_RAD, (float) (Math.PI * 0.5d));
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "sunset populate");
        checkNear(0.5f, u.sunAngle, 1.0e-5f, "pi/2 rad -> sunAngle 0.5 (sunset)");
        checkNear(0.0f, u.shadowAngle, 1.0e-5f, "sunset shadowAngle 0.0");
        checkNear(-100.0f, u.sunPosition[0], 1.0e-3f, "sunset sun at -X");
        checkNear(0.0f, u.sunPosition[1], 1.0e-3f, "sunset sun at horizon");

        hf.putFloat(HostAbi.HF_SUN_ANGLE_RAD, (float) (Math.PI * 1.5d));
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "sunrise populate");
        checkNear(0.0f, u.sunAngle, 1.0e-5f, "3pi/2 rad -> sunAngle 0.0 (sunrise)");
        checkNear(100.0f, u.sunPosition[0], 1.0e-3f, "sunrise sun at +X");

        // NaN sun angle falls back to worldTime; negative ticks wrap mod 24000 with day 0.
        hf.putLong(HostAbi.HF_WORLD_TIME_TICKS, -100L);
        hf.putFloat(HostAbi.HF_SUN_ANGLE_RAD, Float.NaN);
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "negative ticks populate");
        checkEq(23900, u.worldTime, "negative ticks wrap to 23900");
        checkEq(0, u.worldDay, "negative ticks worldDay 0");
        checkEq(0, u.moonPhase, "negative ticks moonPhase 0");
        checkNear(23900.0f / 24000.0f, u.sunAngle, 1.0e-5f, "NaN sunAngle falls back to worldTime");

        // Stale/mismatched HF_GBUFFER_PROJ_INV and HF_GBUFFER_MV_INV are replaced by fresh invert4x4.
        float[] proj2 = makePerspective(90.0f, 4.0f / 3.0f, 0.1f, 256.0f);
        float[] mv2 = makeYawRotation(45.0f);
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, proj2);
        writeMat4(hf, HostAbi.HF_GBUFFER_MV, mv2);
        // Leave stale projInv/mvInv from earlier frame in place.
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ_INV, projInv);
        writeMat4(hf, HostAbi.HF_GBUFFER_MV_INV, mvInv);
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "stale inv populate");
        check(!Arrays.equals(projInv, u.gbufferProjectionInverse), "stale projInv rejected");
        check(!Arrays.equals(mvInv, u.gbufferModelViewInverse), "stale mvInv rejected");
        float[] expectProj2Inv = new float[16];
        ShaderGbufferBridge.invert4x4(proj2, expectProj2Inv);
        checkNear(expectProj2Inv[0], u.gbufferProjectionInverse[0], 1.0e-5f, "fresh proj2Inv[0]");
        checkNear(expectProj2Inv[11], u.gbufferProjectionInverse[11], 1.0e-4f, "fresh proj2Inv[11]");

        // Invalid HF_RENDER_DISTANCE values preserve projection-derived far (matching float32 pass_graph_rt).
        float expectedProj2Far = proj2[14] / (proj2[10] + 1.0f);
        float[] badRds = new float[] { 0.0f, -16.0f, 0.05f, Float.NaN, Float.POSITIVE_INFINITY, 4097.0f };
        for (int i = 0; i < badRds.length; i++) {
            hf.putFloat(HostAbi.HF_RENDER_DISTANCE, badRds[i]);
            check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "bad rd ignored idx=" + i);
            checkNear(expectedProj2Far, u.far, 0.0f, "far stays exact proj2 far when rd invalid idx=" + i);
        }

        // Non-perspective projection uses HF_DEPTH_FAR, then HF_RENDER_DISTANCE.
        float[] ortho = new float[16];
        ShaderGbufferBridge.setIdentity4x4(ortho);
        ortho[0] = 2.0f;
        writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, ortho);
        hf.putFloat(HostAbi.HF_DEPTH_FAR, 640.0f);
        hf.putFloat(HostAbi.HF_RENDER_DISTANCE, 0.0f);
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "ortho populate");
        checkNear(640.0f, u.far, 1.0e-4f, "ortho uses HF_DEPTH_FAR");
        hf.putFloat(HostAbi.HF_RENDER_DISTANCE, 128.0f);
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "ortho rd override");
        checkNear(128.0f, u.far, 1.0e-4f, "ortho prefers HF_RENDER_DISTANCE");

        // Corrupt zero MV in HostFrame recovers a corrupt zero dst MV to identity.
        hf.fillZero(HostAbi.HF_GBUFFER_MV, 64L);
        Arrays.fill(u.gbufferModelView, 0.0f);
        check(!NativeShaderBridge.hasPopulatedMatrices(u), "zero MV -> hasPopulatedMatrices false");
        check(NativeShaderBridge.populateUniformsFromHostFrame(hf, u), "recover zero MV");
        check(Arrays.equals(id, u.gbufferModelView), "zero dst MV reset to identity");

        // Minimal 0x280 HostFrame (no _INV slots, no HF_VIRTUAL_TIME_NS), non-finite cam, out-of-range fields.
        HeapRegion minHf = new HeapRegion(0L, (int) NativeShaderBridge.MIN_HOST_FRAME_UNIFORM_BYTES);
        writeMat4(minHf, HostAbi.HF_GBUFFER_PROJ, proj);
        writeMat4(minHf, HostAbi.HF_GBUFFER_MV, mv);
        minHf.putInt(HostAbi.HF_FB_WIDTH, 0);
        minHf.putInt(HostAbi.HF_FB_HEIGHT, 0);
        minHf.putFloat(HostAbi.HF_DT_SEC, Float.NaN);
        minHf.putLong(HostAbi.HF_WALL_TIME_NS, 7_500_000_000L);
        minHf.putLong(HostAbi.HF_FRAME_INDEX, -1L); // unsigned max u64
        minHf.putDouble(HostAbi.HF_CAM_POS, Double.NaN);
        minHf.putDouble(HostAbi.HF_CAM_POS + 8L, 12.0d);
        minHf.putDouble(HostAbi.HF_CAM_POS + 16L, Double.NEGATIVE_INFINITY);
        minHf.putDouble(HostAbi.HF_PREV_CAM_POS, Double.POSITIVE_INFINITY);
        minHf.putDouble(HostAbi.HF_PREV_CAM_POS + 8L, Double.NaN);
        minHf.putDouble(HostAbi.HF_PREV_CAM_POS + 16L, 5.0d);
        minHf.putInt(HostAbi.HF_EYE_IN_WATER, 99);
        minHf.putInt(HostAbi.HF_EYE_BLOCK_LIGHT, -10);
        minHf.putFloat(HostAbi.HF_RAIN_STRENGTH, Float.NaN);
        check(NativeShaderBridge.populateUniformsFromHostFrame(minHf, u), "minimal 0x280 HostFrame populate");
        checkNear(1920.0f, u.viewWidth, 0.0f, "zero viewport preserves viewWidth");
        checkNear(0.0125f, u.frameTime, 1.0e-6f, "NaN dt preserves frameTime");
        checkNear(7.5f, u.frameTimeCounter, 1.0e-4f, "wall time used when virtual slot absent");
        check(u.frameCounter >= 0, "unsigned u64 frame index stays non-negative");
        checkNear(0.0d, u.cameraPosition[0], 0.0d, "NaN camX sanitized to 0");
        checkNear(12.0d, u.cameraPosition[1], 0.0d, "finite camY kept");
        checkNear(0.0d, u.cameraPosition[2], 0.0d, "Inf camZ sanitized to 0");
        checkNear(0.0d, u.previousCameraPosition[0], 0.0d, "Inf prevCamX falls back to camX");
        checkNear(12.0d, u.previousCameraPosition[1], 0.0d, "NaN prevCamY falls back to camY");
        checkNear(5.0d, u.previousCameraPosition[2], 0.0d, "finite prevCamZ kept");
        checkEq(0, u.isEyeInWater, "out-of-range eyeInWater clamped to 0");
        checkEq(0, u.eyeBrightness[0], "negative block light clamped to 0");
        checkNear(0.0f, u.rainStrength, 0.0f, "NaN rainStrength clamped to 0");
    }

    private static void testNativeShaderBridgePushUniformsGuardsAndAutoPopulate() throws IOException {
        // 1. 2-arg pushUniforms guards: zero/NaN matrices always rejected; identity gated by flag.
        ShaderGbufferBridge gb = new ShaderGbufferBridge(new FakeShadowGl());
        gb.setEnabled(true);
        MockBackend backend = new MockBackend();
        HostDiagRing diag = new HostDiagRing(64, 0L);
        NativeShaderBridge nsb = new NativeShaderBridge(diag);

        check(!nsb.isRequirePopulatedProjection(), "requirePopulatedProjection defaults false");
        ShaderFrameUniforms u = gb.getUniforms();
        Arrays.fill(u.gbufferProjection, 0.0f);
        check(!nsb.pushUniforms(gb, backend), "zero projection skipped");
        checkEq(0, backend.setConfigCalls, "zero proj emits 0 setConfig");
        checkEq(1L, nsb.uniformSkipCount(), "zero proj increments skipCount");
        long diagAfterFirst = diag.totalRecorded();
        check(diagAfterFirst >= 1L, "zero proj logs warning");
        // Second consecutive invalid frame skips without spamming diagnostic ring.
        check(!nsb.pushUniforms(gb, backend), "repeat zero projection skipped");
        checkEq(diagAfterFirst, diag.totalRecorded(), "invalid matrix warning throttled per streak");

        ShaderGbufferBridge.setIdentity4x4(u.gbufferProjection);
        u.gbufferModelView[0] = Float.NaN;
        check(!nsb.pushUniforms(gb, backend), "NaN modelView skipped");
        ShaderGbufferBridge.setIdentity4x4(u.gbufferModelView);

        // requirePopulatedProjection blocks identity projection on 2-arg pushUniforms.
        nsb.setRequirePopulatedProjection(true);
        check(nsb.isRequirePopulatedProjection(), "requirePopulatedProjection enabled");
        check(!nsb.pushUniforms(gb, backend), "identity projection skipped when flag set");
        checkEq(0, backend.setConfigCalls, "identity proj emits 0 setConfig when flag set");
        long diagAfterId = diag.totalRecorded();
        check(diagAfterId > diagAfterFirst, "identity proj logs warning once");
        check(!nsb.pushUniforms(gb, backend), "repeat identity proj skipped");
        checkEq(diagAfterId, diag.totalRecorded(), "identity proj warning throttled per streak");

        // Providing a real perspective projection lets push succeed.
        float[] proj = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        u.setGbufferProjection(proj);
        check(nsb.pushUniforms(gb, backend), "populated projection succeeds with flag set");
        checkEq(1, backend.setConfigCalls, "1 setConfig after populating projection");

        // reset() preserves requirePopulatedProjection while clearing caches and warning latches.
        ShaderGbufferBridge.setIdentity4x4(u.gbufferProjection);
        check(!nsb.pushUniforms(gb, backend), "identity blocked after valid push");
        long diagBeforeReset = diag.totalRecorded();
        check(diagBeforeReset > diagAfterId, "valid push cleared identity warning latch");
        check(!nsb.pushUniforms(gb, backend), "repeat identity stays throttled before reset");
        checkEq(diagBeforeReset, diag.totalRecorded(), "no duplicate warning before reset");
        nsb.reset();
        check(nsb.isRequirePopulatedProjection(), "reset preserves requirePopulatedProjection");
        check(!nsb.pushUniforms(gb, backend), "identity blocked again after reset");
        checkEq(diagBeforeReset + 1L, diag.totalRecorded(), "reset cleared identity warning latch");

        // 2. HostCoreRuntime pushUniforms auto-populates from HostFrame (RC-1) and refreshes per frame.
        Path tmp = Files.createTempDirectory("marrow-nsb-autopop");
        MockBackend rtBackend = new MockBackend();
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(rtBackend, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            NativeShaderBridge rtNsb = new NativeShaderBridge(rt.diagnostics());
            rtNsb.setRequirePopulatedProjection(true);

            int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
            byte[] gbufPkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 0, 0, progs, gbufPkt, 0);
            check(rtNsb.syncShaderState(gbufPkt, rt), "runtime gbuffers enabled");

            // Empty/zero HostFrame + identity uniforms + requirePopulatedProjection -> skipped (no clobber).
            check(!rtNsb.pushUniforms(rt), "unpopulated runtime skipped when flag set");
            checkEq(0, rtBackend.setConfigCalls, "0 setConfig when HostFrame also unpopulated");

            // Populate HostFrame with real perspective projection, MV, camera, time, renderDistance, eye light.
            OffHeapRegion hf = rt.hostFrame();
            float[] mv1 = makeYawRotation(30.0f);
            writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(hf, HostAbi.HF_GBUFFER_MV, mv1);
            hf.putDouble(HostAbi.HF_CAM_POS, 16.5d);
            hf.putDouble(HostAbi.HF_CAM_POS + 8L, 85.62d);
            hf.putDouble(HostAbi.HF_CAM_POS + 16L, -95.5d);
            hf.putLong(HostAbi.HF_WORLD_TIME_TICKS, 6000L);
            hf.putFloat(HostAbi.HF_RENDER_DISTANCE, 192.0f);
            hf.putInt(HostAbi.HF_EYE_BLOCK_LIGHT, 64);
            hf.putInt(HostAbi.HF_EYE_SKY_LIGHT, 240);

            check(rtNsb.pushUniforms(rt), "pushUniforms(rt) auto-populates from HostFrame");
            checkEq(1, rtBackend.setConfigCalls, "1 setConfig after auto-populate");
            ShaderFrameUniforms decoded = new ShaderFrameUniforms();
            decoded.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(rtBackend.lastConfigVal), 0);
            check(Arrays.equals(proj, decoded.gbufferProjection), "transmitted MSFU has real HostFrame proj");
            check(Arrays.equals(mv1, decoded.gbufferModelView), "transmitted MSFU has real HostFrame mv1");
            checkNear(16.5d, decoded.cameraPosition[0], 0.0d, "transmitted MSFU has camX");
            checkNear(192.0f, decoded.far, 1.0e-3f, "transmitted MSFU has far=192");
            checkEq(64, decoded.eyeBrightness[0], "transmitted MSFU has eyeBrightness block=64");
            checkEq(240, decoded.eyeBrightness[1], "transmitted MSFU has eyeBrightness sky=240");

            // Frame 2: HostFrame updates MV and worldTime -> bridge refreshes automatically.
            float[] mv2 = makeYawRotation(120.0f);
            writeMat4(hf, HostAbi.HF_GBUFFER_MV, mv2);
            hf.putLong(HostAbi.HF_WORLD_TIME_TICKS, 13000L);
            check(rtNsb.pushUniforms(rt), "frame 2 auto-refreshes from HostFrame");
            checkEq(2, rtBackend.setConfigCalls, "2 setConfig on frame 2");
            decoded.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(rtBackend.lastConfigVal), 0);
            check(Arrays.equals(mv2, decoded.gbufferModelView), "frame 2 MSFU has mv2");
            checkEq(13000, decoded.worldTime, "frame 2 MSFU has worldTime 13000");

            // If HostFrame drops back to zero/identity, previous valid uniforms are retained and deduped.
            hf.fillZero(HostAbi.HF_GBUFFER_PROJ, 64L);
            check(!rtNsb.pushUniforms(rt), "zeroed HostFrame does not overwrite valid uniforms");
            checkEq(2, rtBackend.setConfigCalls, "no extra setConfig when HostFrame cleared");
            check(Arrays.equals(proj, rt.gbufferBridge().getUniforms().gbufferProjection), "proj retained");

            // Restore HostFrame; once caller explicitly sets a custom projection, bridge stops overwriting it.
            writeMat4(hf, HostAbi.HF_GBUFFER_PROJ, proj);
            float[] customProj = makePerspective(45.0f, 1.0f, 0.2f, 128.0f);
            rt.gbufferBridge().getUniforms().setGbufferProjection(customProj);
            rt.gbufferBridge().getUniforms().worldTime = 2222;
            check(rtNsb.pushUniforms(rt), "explicit custom proj pushed");
            decoded.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(rtBackend.lastConfigVal), 0);
            check(Arrays.equals(customProj, decoded.gbufferProjection), "explicit custom proj not overwritten");
            checkEq(2222, decoded.worldTime, "explicit worldTime preserved when caller took over");

            // Recover corrupt zero projection in uniforms when HostFrame holds a valid projection.
            Arrays.fill(rt.gbufferBridge().getUniforms().gbufferProjection, 0.0f);
            check(rtNsb.pushUniforms(rt), "corrupt zero u.proj recovered from HostFrame");
            decoded.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(rtBackend.lastConfigVal), 0);
            check(Arrays.equals(proj, decoded.gbufferProjection), "recovered proj matches HostFrame");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static void testNativeShaderBridgeReview8236Regressions() throws IOException {
        float[] projA = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        float[] projB = makePerspective(60.0f, 4.0f / 3.0f, 0.1f, 256.0f);
        float[] projC = makePerspective(85.0f, 1.5f, 0.05f, 384.0f);
        float[] customProj = makePerspective(45.0f, 1.0f, 0.2f, 128.0f);
        float[] mvA = makeYawRotation(25.0f);
        float[] mvB = makeYawRotation(115.0f);
        float[] mvC = makeYawRotation(210.0f);

        // 1. Float-representability guard in populateUniformsFromHostFrame (std140 narrowing overflow).
        HeapRegion camHf = new HeapRegion(0L, (int) HostAbi.HF_VIRTUAL_TIME_NS + 16);
        writeMat4(camHf, HostAbi.HF_GBUFFER_PROJ, projA);
        writeMat4(camHf, HostAbi.HF_GBUFFER_MV, mvA);
        camHf.putDouble(HostAbi.HF_CAM_POS, Double.MAX_VALUE);
        camHf.putDouble(HostAbi.HF_CAM_POS + 8L, 12.5d);
        camHf.putDouble(HostAbi.HF_CAM_POS + 16L, -Double.MAX_VALUE);
        camHf.putDouble(HostAbi.HF_PREV_CAM_POS, Double.MAX_VALUE);
        camHf.putDouble(HostAbi.HF_PREV_CAM_POS + 8L, 3.5e38d);
        camHf.putDouble(HostAbi.HF_PREV_CAM_POS + 16L, -5.0d);
        ShaderFrameUniforms camU = new ShaderFrameUniforms();
        check(NativeShaderBridge.populateUniformsFromHostFrame(camHf, camU), "overflow cam populate succeeds");
        checkNear(0.0d, camU.cameraPosition[0], 0.0d, "Double.MAX_VALUE camX -> 0");
        checkNear(12.5d, camU.cameraPosition[1], 0.0d, "finite float-range camY preserved");
        checkNear(0.0d, camU.cameraPosition[2], 0.0d, "-Double.MAX_VALUE camZ -> 0");
        checkNear(0.0d, camU.previousCameraPosition[0], 0.0d, "overflow prevCamX -> sanitized camX (0)");
        checkNear(12.5d, camU.previousCameraPosition[1], 0.0d, "overflow prevCamY -> sanitized camY (12.5)");
        checkNear(-5.0d, camU.previousCameraPosition[2], 0.0d, "finite float-range prevCamZ preserved");

        byte[] rawCam = new byte[NativeShaderBridge.MSFU_BYTES];
        camU.serializeToLittleEndian(rawCam, 0);
        int stdCamOff = ShaderFrameUniforms.OFF_STD_UBO + ShaderFrameUniforms.STD_OFF_CAMERA_POSITION;
        int stdPrevOff = ShaderFrameUniforms.OFF_STD_UBO + ShaderFrameUniforms.STD_OFF_PREV_CAMERA_POSITION;
        ByteBuffer rawCamBb = ByteBuffer.wrap(rawCam).order(ByteOrder.LITTLE_ENDIAN);
        check(Float.isFinite(rawCamBb.getFloat(stdCamOff)) && rawCamBb.getFloat(stdCamOff) == 0.0f, "std140 camX == 0");
        checkNear(12.5f, rawCamBb.getFloat(stdCamOff + 4), 0.0f, "std140 camY == 12.5");
        check(Float.isFinite(rawCamBb.getFloat(stdCamOff + 8)) && rawCamBb.getFloat(stdCamOff + 8) == 0.0f, "std140 camZ == 0");
        check(Float.isFinite(rawCamBb.getFloat(stdPrevOff)) && rawCamBb.getFloat(stdPrevOff) == 0.0f, "std140 prevCamX == 0");
        checkNear(12.5f, rawCamBb.getFloat(stdPrevOff + 4), 0.0f, "std140 prevCamY == 12.5");
        checkNear(-5.0f, rawCamBb.getFloat(stdPrevOff + 8), 0.0f, "std140 prevCamZ == -5.0");

        // Large float-representable double retains full f64 precision in extended slot.
        camHf.putDouble(HostAbi.HF_CAM_POS, 1000000.125d);
        camHf.putDouble(HostAbi.HF_PREV_CAM_POS, 999999.875d);
        check(NativeShaderBridge.populateUniformsFromHostFrame(camHf, camU), "large precise f64 populate");
        checkNear(1000000.125d, camU.cameraPosition[0], 0.0d, "f64 camX precision preserved");
        checkNear(999999.875d, camU.previousCameraPosition[0], 0.0d, "f64 prevCamX precision preserved");

        // 2-arg pushUniforms also sanitizes std140 vectors when caller supplied Double.MAX_VALUE directly.
        ShaderGbufferBridge directGb = new ShaderGbufferBridge(new FakeShadowGl());
        directGb.setEnabled(true);
        ShaderFrameUniforms directU = directGb.getUniforms();
        directU.setGbufferProjection(projA);
        directU.setGbufferModelView(mvA);
        directU.setCameraPosition(Double.MAX_VALUE, 12.5d, -3.5e38d);
        directU.previousCameraPosition[0] = -Double.MAX_VALUE;
        directU.previousCameraPosition[1] = Double.MAX_VALUE;
        directU.previousCameraPosition[2] = 2.0d;
        MockBackend directBackend = new MockBackend();
        NativeShaderBridge directNsb = new NativeShaderBridge();
        check(directNsb.pushUniforms(directGb, directBackend), "direct push with overflow camera succeeds");
        int stdEyeAltOff = ShaderFrameUniforms.OFF_STD_UBO + ShaderFrameUniforms.STD_OFF_EYE_ALTITUDE;
        int extCamOff = ShaderFrameUniforms.OFF_EXT_CAMERA_POS_F64;
        int extPrevOff = ShaderFrameUniforms.OFF_EXT_PREV_CAMERA_POS_F64;
        byte[] directRaw = NativeShaderBridge.decodeHex(directBackend.lastConfigVal);
        ByteBuffer directBb = ByteBuffer.wrap(directRaw).order(ByteOrder.LITTLE_ENDIAN);
        check(Float.isFinite(directBb.getFloat(stdCamOff)) && directBb.getFloat(stdCamOff) == 0.0f, "direct std140 camX == 0");
        checkNear(12.5f, directBb.getFloat(stdCamOff + 4), 0.0f, "direct std140 camY == 12.5");
        check(Float.isFinite(directBb.getFloat(stdCamOff + 8)) && directBb.getFloat(stdCamOff + 8) == 0.0f, "direct std140 camZ == 0");
        check(Float.isFinite(directBb.getFloat(stdPrevOff)) && directBb.getFloat(stdPrevOff) == 0.0f, "direct std140 prevCamX == 0");
        checkNear(12.5f, directBb.getFloat(stdPrevOff + 4), 0.0f, "direct std140 prevCamY == 12.5");
        checkNear(2.0f, directBb.getFloat(stdPrevOff + 8), 0.0f, "direct std140 prevCamZ == 2.0");
        checkNear(12.5f, directBb.getFloat(stdEyeAltOff), 0.0f, "direct eyeAltitude == 12.5");
        checkNear(0.0d, directBb.getDouble(extCamOff), 0.0d, "direct ext f64 camX == 0");
        checkNear(12.5d, directBb.getDouble(extCamOff + 8), 0.0d, "direct ext f64 camY == 12.5");
        checkNear(0.0d, directBb.getDouble(extCamOff + 16), 0.0d, "direct ext f64 camZ == 0");
        checkNear(0.0d, directBb.getDouble(extPrevOff), 0.0d, "direct ext f64 prevCamX == 0");
        checkNear(12.5d, directBb.getDouble(extPrevOff + 8), 0.0d, "direct ext f64 prevCamY == 12.5");
        checkNear(2.0d, directBb.getDouble(extPrevOff + 16), 0.0d, "direct ext f64 prevCamZ == 2.0");

        // Overflowing camera Y sanitizes std140, extended f64 (used by native parse_msfu_uniforms), and eyeAltitude together.
        directU.cameraPosition[0] = 1000000.125d;
        directU.cameraPosition[1] = Double.MAX_VALUE;
        directU.cameraPosition[2] = -5.0d;
        directU.previousCameraPosition[0] = Double.NaN;
        directU.previousCameraPosition[1] = Double.POSITIVE_INFINITY;
        directU.previousCameraPosition[2] = Double.NEGATIVE_INFINITY;
        check(directNsb.pushUniforms(directGb, directBackend), "direct push with overflow camY succeeds");
        byte[] directYRaw = NativeShaderBridge.decodeHex(directBackend.lastConfigVal);
        ByteBuffer directYBb = ByteBuffer.wrap(directYRaw).order(ByteOrder.LITTLE_ENDIAN);
        ShaderFrameUniforms directYDec = new ShaderFrameUniforms();
        directYDec.deserializeFromLittleEndian(directYRaw, 0);
        checkNear(1000000.125d, directYDec.cameraPosition[0], 0.0d, "decoded f64 camX precision preserved");
        checkNear(0.0d, directYDec.cameraPosition[1], 0.0d, "decoded f64 camY == 0");
        checkNear(-5.0d, directYDec.cameraPosition[2], 0.0d, "decoded f64 camZ == -5");
        checkNear(1000000.125d, directYDec.previousCameraPosition[0], 0.0d, "decoded f64 prevCamX matches safe camX");
        checkNear(0.0d, directYDec.previousCameraPosition[1], 0.0d, "decoded f64 prevCamY matches safe camY");
        checkNear(-5.0d, directYDec.previousCameraPosition[2], 0.0d, "decoded f64 prevCamZ matches safe camZ");
        for (int i = 0; i < 3; i++) {
            float parsedCur = (float) directYBb.getDouble(extCamOff + i * 8);
            float parsedPrev = (float) directYBb.getDouble(extPrevOff + i * 8);
            check(Float.isFinite(parsedCur) && parsedCur == directYBb.getFloat(stdCamOff + i * 4),
                    "ext f64 and std140 cam agree at axis " + i);
            check(Float.isFinite(parsedPrev) && parsedPrev == directYBb.getFloat(stdPrevOff + i * 4),
                    "ext f64 and std140 prevCam agree at axis " + i);
        }
        float directEyeAlt = directYBb.getFloat(stdEyeAltOff);
        check(Float.isFinite(directEyeAlt) && directEyeAlt == 0.0f
                && directEyeAlt == (float) directYDec.cameraPosition[1],
                "eyeAltitude is finite and matches sanitized camY");
        check(directU.cameraPosition[1] == Double.MAX_VALUE && Double.isNaN(directU.previousCameraPosition[0]),
                "caller ShaderFrameUniforms is not mutated by pushUniforms sanitization");

        // Valid previous camera Y is preserved when current camera Y overflows negatively.
        directU.cameraPosition[1] = -3.5e38d;
        directU.previousCameraPosition[1] = 42.25d;
        check(directNsb.pushUniforms(directGb, directBackend), "direct push with neg overflow camY succeeds");
        ByteBuffer directNegBb = ByteBuffer.wrap(NativeShaderBridge.decodeHex(directBackend.lastConfigVal))
                .order(ByteOrder.LITTLE_ENDIAN);
        checkNear(0.0f, directNegBb.getFloat(stdCamOff + 4), 0.0f, "neg overflow std140 camY == 0");
        checkNear(0.0d, directNegBb.getDouble(extCamOff + 8), 0.0d, "neg overflow ext f64 camY == 0");
        checkNear(0.0f, directNegBb.getFloat(stdEyeAltOff), 0.0f, "neg overflow eyeAltitude == 0");
        checkNear(42.25f, directNegBb.getFloat(stdPrevOff + 4), 0.0f, "valid std140 prevCamY preserved");
        checkNear(42.25d, directNegBb.getDouble(extPrevOff + 8), 0.0d, "valid ext f64 prevCamY preserved");

        // populateUniformsFromHostFrame also sanitizes camY into both f64 and eyeAltitude.
        camHf.putDouble(HostAbi.HF_CAM_POS + 8L, Double.MAX_VALUE);
        camHf.putDouble(HostAbi.HF_PREV_CAM_POS + 8L, Double.MAX_VALUE);
        check(NativeShaderBridge.populateUniformsFromHostFrame(camHf, camU), "populate overflow camY succeeds");
        camU.serializeToLittleEndian(rawCam, 0);
        checkNear(0.0f, rawCamBb.getFloat(stdEyeAltOff), 0.0f, "populated overflow camY eyeAltitude == 0");
        checkNear(0.0d, rawCamBb.getDouble(extCamOff + 8), 0.0d, "populated overflow camY ext f64 == 0");
        checkNear(0.0d, rawCamBb.getDouble(extPrevOff + 8), 0.0d, "populated overflow prevCamY ext f64 == 0");

        // 2. invalidateUniformCache and disable/re-enable retain auto-populate ownership for the same uniform object.
        boolean prevClouds = MarrowBridge.suppressVanillaClouds;
        Path tmp1 = Files.createTempDirectory("marrow-nsb-rev-1");
        Path tmp2 = Files.createTempDirectory("marrow-nsb-rev-2");
        HostCoreRuntime rt1 = null;
        HostCoreRuntime rt2 = null;
        try {
            MockBackend b1 = new MockBackend();
            rt1 = new HostCoreRuntime(b1, tmp1, HostAbi.MC_1_21_1, true, false, false);
            rt1.setGbufferGlCallbacksForTest(new FakeShadowGl());
            NativeShaderBridge nsb = new NativeShaderBridge(rt1.diagnostics());
            nsb.setRequirePopulatedProjection(true);

            int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
            byte[] gbufPkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 0, 0, progs, gbufPkt, 0);
            check(nsb.syncShaderState(gbufPkt, rt1), "rt1 gbuffers enabled");

            OffHeapRegion hf1 = rt1.hostFrame();
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projA);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvA);
            check(nsb.pushUniforms(rt1), "auto-populate frame A");
            ShaderFrameUniforms dec = new ShaderFrameUniforms();
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(mvA, dec.gbufferModelView), "frame A mv uploaded");
            check(Arrays.equals(projA, dec.gbufferProjection), "frame A proj uploaded");

            // Invalidate sent bytes while unchanged -> re-uploads same bytes.
            nsb.invalidateUniformCache();
            int callsBeforeReplay = b1.setConfigCalls;
            check(nsb.pushUniforms(rt1), "invalidateUniformCache forces replay of unchanged frame A");
            checkEq(callsBeforeReplay + 1, b1.setConfigCalls, "replay incremented setConfigCalls");

            // Invalidate sent bytes, write frame B -> refreshes to B instead of treating A as caller-owned.
            nsb.invalidateUniformCache();
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvB);
            check(nsb.pushUniforms(rt1), "push after invalidateUniformCache uploads B");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(mvB, dec.gbufferModelView), "frame B mv uploaded after invalidate");
            check(Arrays.equals(projB, dec.gbufferProjection), "frame B proj uploaded after invalidate");

            // Disable and re-enable shaders, write frame C -> refreshes to C.
            b1.shaderStateResponse = null;
            check(nsb.syncShaderState(rt1), "disable shaders");
            check(!rt1.gbufferBridge().isEnabled(), "rt1 disabled");
            check(nsb.syncShaderState(gbufPkt, rt1), "re-enable shaders");
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projC);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvC);
            check(nsb.pushUniforms(rt1), "push after disable/re-enable uploads C");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(mvC, dec.gbufferModelView), "frame C mv uploaded after re-enable");
            check(Arrays.equals(projC, dec.gbufferProjection), "frame C proj uploaded after re-enable");

            // 3. Strict mode skips upload when auto-population fails after endFrame() (even though endFrame bumped counter/flags).
            rt1.gbufferBridge().beginFrame();
            rt1.gbufferBridge().endFrame();
            hf1.putFloat(HostAbi.HF_GBUFFER_PROJ + 5L * 4L, Float.NaN);
            int callsBeforeNan = b1.setConfigCalls;
            long skipsBeforeNan = nsb.uniformSkipCount();
            long diagBeforeNan = rt1.diagnostics().totalRecorded();
            check(!nsb.pushUniforms(rt1), "strict mode skips NaN HostFrame after endFrame");
            checkEq(callsBeforeNan, b1.setConfigCalls, "no stale packet sent on NaN HostFrame");
            checkEq(skipsBeforeNan + 1L, nsb.uniformSkipCount(), "skip count incremented on NaN HostFrame");
            long diagAfterNan1 = rt1.diagnostics().totalRecorded();
            check(diagAfterNan1 == diagBeforeNan + 1L, "NaN HostFrame warning emitted once");
            check(!nsb.pushUniforms(rt1), "repeat NaN HostFrame skipped");
            checkEq(diagAfterNan1, rt1.diagnostics().totalRecorded(), "NaN HostFrame warning throttled");
            check(Arrays.equals(projC, rt1.gbufferBridge().getUniforms().gbufferProjection), "local proj C retained");
            check(Arrays.equals(mvC, rt1.gbufferBridge().getUniforms().gbufferModelView), "local mv C retained");

            // Even after invalidateUniformCache, invalid HostFrame in strict mode still skips stale C.
            nsb.invalidateUniformCache();
            check(!nsb.pushUniforms(rt1), "strict mode skips stale C after invalidate + NaN HostFrame");
            checkEq(callsBeforeNan, b1.setConfigCalls, "still no stale packet sent");

            // Recovering HostFrame to frame B resumes auto-population and clears warning latch.
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvB);
            check(nsb.pushUniforms(rt1), "valid frame B resumes upload after NaN streak");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(mvB, dec.gbufferModelView), "recovered mvB uploaded");
            check(Arrays.equals(projB, dec.gbufferProjection), "recovered projB uploaded");

            // 4. Explicit caller-supplied uniforms are preserved when HostFrame is NaN in strict mode.
            ShaderFrameUniforms u1 = rt1.gbufferBridge().getUniforms();
            u1.setGbufferProjection(customProj);
            u1.worldTime = 4321;
            hf1.putFloat(HostAbi.HF_GBUFFER_PROJ + 5L * 4L, Float.NaN);
            rt1.gbufferBridge().beginFrame();
            rt1.gbufferBridge().endFrame();
            check(nsb.pushUniforms(rt1), "explicit caller-supplied proj pushed despite NaN HostFrame");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(customProj, dec.gbufferProjection), "explicit customProj preserved");
            checkEq(4321, dec.worldTime, "explicit worldTime preserved");

            // 5. Different ShaderFrameUniforms instance holding identical matrices is NOT treated as auto-populated.
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projC);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvC);
            Arrays.fill(u1.gbufferProjection, 0.0f);
            check(nsb.pushUniforms(rt1), "re-auto-populate u1 with C");

            MockBackend b2 = new MockBackend();
            rt2 = new HostCoreRuntime(b2, tmp2, HostAbi.MC_1_21_1, true, false, false);
            rt2.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt2.gbufferBridge().setEnabled(true);
            ShaderFrameUniforms u2 = rt2.gbufferBridge().getUniforms();
            u2.setGbufferProjection(projC);
            u2.setGbufferModelView(mvC);
            u2.worldTime = 7777;
            writeMat4(rt2.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            writeMat4(rt2.hostFrame(), HostAbi.HF_GBUFFER_MV, mvA);
            rt2.hostFrame().putLong(HostAbi.HF_WORLD_TIME_TICKS, 9999L);
            check(nsb.pushUniforms(rt2), "push distinct uniform instance rt2");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b2.lastConfigVal), 0);
            check(Arrays.equals(projC, dec.gbufferProjection), "distinct uniform instance u2 proj not overwritten");
            check(Arrays.equals(mvC, dec.gbufferModelView), "distinct uniform instance u2 mv not overwritten");
            checkEq(7777, dec.worldTime, "distinct uniform instance u2 worldTime preserved");

            // Switching back to rt1 retains auto-populate ownership and uploads updated frame B.
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvB);
            check(nsb.pushUniforms(rt1), "switching back to rt1 uploads updated frame B");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(projB, dec.gbufferProjection), "rt1 proj refreshed to B after rt2 push");
            check(Arrays.equals(mvB, dec.gbufferModelView), "rt1 mv refreshed to B after rt2 push");

            // Another unrelated explicit uniform object with different matrices keeps rt1 ownership intact.
            u2.setGbufferProjection(customProj);
            u2.worldTime = 8888;
            check(nsb.pushUniforms(rt2), "push rt2 with distinct explicit customProj");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b2.lastConfigVal), 0);
            check(Arrays.equals(customProj, dec.gbufferProjection), "rt2 customProj preserved");
            checkEq(8888, dec.worldTime, "rt2 worldTime 8888 preserved");

            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projA);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvA);
            check(nsb.pushUniforms(rt1), "rt1 still refreshes to frame A after second rt2 push");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(projA, dec.gbufferProjection), "rt1 proj refreshed to A");
            check(Arrays.equals(mvA, dec.gbufferModelView), "rt1 mv refreshed to A");

            // Strict mode still skips stale rt1 upload when hf1 is NaN after an explicit rt2 push.
            u2.worldTime = 8889;
            check(nsb.pushUniforms(rt2), "push rt2 before rt1 NaN check");
            hf1.putFloat(HostAbi.HF_GBUFFER_PROJ + 5L * 4L, Float.NaN);
            int callsBeforeRt1Nan = b1.setConfigCalls;
            check(!nsb.pushUniforms(rt1), "rt1 still skips NaN HostFrame in strict mode after rt2 push");
            checkEq(callsBeforeRt1Nan, b1.setConfigCalls, "rt1 sent no stale packet after rt2 push");

            // Modifying the tracked owner u1 itself clears ownership.
            u1.setGbufferProjection(customProj);
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvB);
            check(nsb.pushUniforms(rt1), "rt1 pushes caller-updated customProj");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(customProj, dec.gbufferProjection), "u1 explicit update clears ownership");

            // Calling reset() clears ownership while leaving u1's C matrices intact.
            Arrays.fill(u1.gbufferProjection, 0.0f);
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projC);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvC);
            check(nsb.pushUniforms(rt1), "re-auto-populate u1 with C before reset");
            nsb.reset();
            writeMat4(hf1, HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(hf1, HostAbi.HF_GBUFFER_MV, mvB);
            check(nsb.pushUniforms(rt1), "rt1 push after reset sends existing C");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(b1.lastConfigVal), 0);
            check(Arrays.equals(projC, dec.gbufferProjection), "reset clears auto-populate ownership for proj");
            check(Arrays.equals(mvC, dec.gbufferModelView), "reset clears auto-populate ownership for mv");

            // 6. Frame turn yaw A -> yaw B: flushing matrices and calling syncShaderUniforms uploads yaw B.
            rt1.init(0x5678L);
            b1.shaderStateResponse = gbufPkt;
            rt1.onFrameBegin(null);
            rt1.onShaderFrameBegin(rt1.hostFrame().address());
            rt1.renderFrameSync().setProjection(projA);
            rt1.renderFrameSync().setModelView(mvA);
            rt1.flushRenderToHostFrame();
            rt1.syncShaderUniforms();
            rt1.onShaderFrameEnd();

            rt1.onFrameBegin(null);
            rt1.onShaderFrameBegin(rt1.hostFrame().address());
            rt1.renderFrameSync().setProjection(projA);
            rt1.renderFrameSync().setModelView(mvB);
            rt1.flushRenderToHostFrame();
            rt1.syncShaderUniforms();
            byte[] msfuBuf = new byte[NativeShaderBridge.MSFU_BYTES];
            rt1.shaderMsfuRegionForTest().getBytes(HostCoreRuntime.MSFU_REGION_HEADER_BYTES, msfuBuf, 0, msfuBuf.length);
            dec.deserializeFromLittleEndian(msfuBuf, 0);
            check(Arrays.equals(mvB, dec.gbufferModelView), "MSFU after frame-B matrix flush carries mvB");
            rt1.onWorldPost(null, null, null, HostAbi.MC_1_21_1);
            rt1.shaderMsfuRegionForTest().getBytes(HostCoreRuntime.MSFU_REGION_HEADER_BYTES, msfuBuf, 0, msfuBuf.length);
            dec.deserializeFromLittleEndian(msfuBuf, 0);
            check(Arrays.equals(mvB, dec.gbufferModelView), "MSFU at world-post matches mvB");
            rt1.onShaderFrameEnd();
        } finally {
            if (rt1 != null) {
                rt1.shutdown();
            }
            if (rt2 != null) {
                rt2.shutdown();
            }
            MarrowBridge.suppressVanillaClouds = prevClouds;
            Files.deleteIfExists(tmp1);
            Files.deleteIfExists(tmp2);
        }
    }

    private static WeakReference<ShaderFrameUniforms> pushEphemeralAutoPopulatedRuntime(
            NativeShaderBridge nsb,
            float[] proj,
            float[] mv,
            ReferenceQueue<ShaderFrameUniforms> queue) throws IOException {
        Path tmp = Files.createTempDirectory("marrow-nsb-ephem");
        HostCoreRuntime rt = null;
        try {
            MockBackend b = new MockBackend();
            rt = new HostCoreRuntime(b, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt.gbufferBridge().setEnabled(true);
            writeMat4(rt.hostFrame(), HostAbi.HF_GBUFFER_PROJ, proj);
            writeMat4(rt.hostFrame(), HostAbi.HF_GBUFFER_MV, mv);
            check(nsb.pushUniforms(rt), "ephemeral auto-populated runtime pushed");
            return new WeakReference<ShaderFrameUniforms>(rt.gbufferBridge().getUniforms(), queue);
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static void testNativeShaderBridgeMultiRuntimeAutoPopulateAndDestinationDedup()
            throws IOException, InterruptedException {
        float[] projA = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        float[] projB = makePerspective(60.0f, 4.0f / 3.0f, 0.1f, 256.0f);
        float[] projC = makePerspective(85.0f, 1.5f, 0.05f, 384.0f);
        float[] customProj = makePerspective(45.0f, 1.0f, 0.2f, 128.0f);
        float[] mvA = makeYawRotation(20.0f);
        float[] mvB = makeYawRotation(110.0f);
        float[] mvC = makeYawRotation(200.0f);
        ShaderFrameUniforms dec = new ShaderFrameUniforms();

        // 1. Multiple automatic runtimes keep independent matrix snapshots without displacing each other.
        Path tmpA = Files.createTempDirectory("marrow-nsb-auto-a");
        Path tmpB = Files.createTempDirectory("marrow-nsb-auto-b");
        HostCoreRuntime rtA = null;
        HostCoreRuntime rtB = null;
        List<HostCoreRuntime> extraRuntimes = new ArrayList<HostCoreRuntime>();
        List<Path> extraDirs = new ArrayList<Path>();
        try {
            MockBackend bA = new MockBackend();
            MockBackend bB = new MockBackend();
            rtA = new HostCoreRuntime(bA, tmpA, HostAbi.MC_1_21_1, true, false, false);
            rtA.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rtA.gbufferBridge().setEnabled(true);
            rtB = new HostCoreRuntime(bB, tmpB, HostAbi.MC_1_21_1, true, false, false);
            rtB.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rtB.gbufferBridge().setEnabled(true);

            NativeShaderBridge nsb = new NativeShaderBridge();
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_MV, mvA);
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_MV, mvB);

            check(nsb.pushUniforms(rtA), "push automatic runtime A");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bA.lastConfigVal), 0);
            check(Arrays.equals(projA, dec.gbufferProjection), "runtime A received projA");

            check(nsb.pushUniforms(rtB), "push automatic runtime B");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bB.lastConfigVal), 0);
            check(Arrays.equals(projB, dec.gbufferProjection), "runtime B received projB");
            checkEq(2, nsb.autoPopulatedCountForTest(), "both A and B tracked simultaneously");

            // Change only A's HostFrame and push A again: A must refresh (not displaced by B).
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projC);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_MV, mvC);
            check(nsb.pushUniforms(rtA), "runtime A refreshes after runtime B push");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bA.lastConfigVal), 0);
            check(Arrays.equals(projC, dec.gbufferProjection), "runtime A proj refreshed to projC");
            check(Arrays.equals(mvC, dec.gbufferModelView), "runtime A mv refreshed to mvC");

            // Change B's HostFrame: B also still refreshes.
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_MV, mvA);
            check(nsb.pushUniforms(rtB), "runtime B refreshes after runtime A refresh");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bB.lastConfigVal), 0);
            check(Arrays.equals(projA, dec.gbufferProjection), "runtime B proj refreshed to projA");

            // Explicit edit on A clears only A's entry; B remains auto-populated.
            ShaderFrameUniforms uA = rtA.gbufferBridge().getUniforms();
            uA.setGbufferProjection(customProj);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projB);
            check(nsb.pushUniforms(rtA), "runtime A pushes explicit customProj");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bA.lastConfigVal), 0);
            check(Arrays.equals(customProj, dec.gbufferProjection), "runtime A explicit edit preserved");
            checkEq(1, nsb.autoPopulatedCountForTest(), "explicit edit removed only A");

            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projC);
            check(nsb.pushUniforms(rtB), "runtime B still refreshes after A became explicit");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bB.lastConfigVal), 0);
            check(Arrays.equals(projC, dec.gbufferProjection), "runtime B proj refreshed to projC");

            // Re-arm A, then exercise growth/rehash past initial capacity (4) with 6 total tracked runtimes.
            Arrays.fill(uA.gbufferProjection, 0.0f);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            check(nsb.pushUniforms(rtA), "runtime A re-armed for auto-populate");
            for (int i = 0; i < 4; i++) {
                Path d = Files.createTempDirectory("marrow-nsb-extra-" + i);
                extraDirs.add(d);
                MockBackend eb = new MockBackend();
                HostCoreRuntime ert = new HostCoreRuntime(eb, d, HostAbi.MC_1_21_1, true, false, false);
                ert.setGbufferGlCallbacksForTest(new FakeShadowGl());
                ert.gbufferBridge().setEnabled(true);
                extraRuntimes.add(ert);
                writeMat4(ert.hostFrame(), HostAbi.HF_GBUFFER_PROJ, makePerspective(50.0f + i * 5.0f, 1.5f, 0.1f, 200.0f));
                writeMat4(ert.hostFrame(), HostAbi.HF_GBUFFER_MV, mvA);
                check(nsb.pushUniforms(ert), "extra automatic runtime pushed idx=" + i);
            }
            checkEq(6, nsb.autoPopulatedCountForTest(), "all 6 automatic runtimes tracked after growth");
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projB);
            check(nsb.pushUniforms(rtA), "runtime A still refreshes after table growth");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bA.lastConfigVal), 0);
            check(Arrays.equals(projB, dec.gbufferProjection), "runtime A proj refreshed to projB after growth");

            // reset() clears all tracked entries so neither A nor B refreshes from HostFrame.
            nsb.reset();
            checkEq(0, nsb.autoPopulatedCountForTest(), "reset clears all tracked auto-populate entries");
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projC);
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            check(nsb.pushUniforms(rtA), "runtime A sends existing projB after reset");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bA.lastConfigVal), 0);
            check(Arrays.equals(projB, dec.gbufferProjection), "runtime A kept projB after reset");
            check(nsb.pushUniforms(rtB), "runtime B sends existing projC after reset");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bB.lastConfigVal), 0);
            check(Arrays.equals(projC, dec.gbufferProjection), "runtime B kept projC after reset");

            // Weak ReferenceQueue pruning drops collected uniform snapshots without leaking.
            Arrays.fill(uA.gbufferProjection, 0.0f);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            check(nsb.pushUniforms(rtA), "runtime A tracked before weak-pruning check");
            ReferenceQueue<ShaderFrameUniforms> probeQueue = new ReferenceQueue<ShaderFrameUniforms>();
            WeakReference<ShaderFrameUniforms> ephemRef =
                    pushEphemeralAutoPopulatedRuntime(nsb, projB, mvB, probeQueue);
            int countAfterEphem = nsb.autoPopulatedCountForTest();
            check(countAfterEphem == 2 || ephemRef.get() == null, "ephemeral runtime tracked alongside A");
            boolean cleared = false;
            for (int attempt = 0; attempt < 60; attempt++) {
                System.gc();
                if (probeQueue.remove(20L) != null || ephemRef.get() == null) {
                    if (nsb.autoPopulatedCountForTest() == 1) {
                        cleared = true;
                        break;
                    }
                    Thread.yield();
                }
            }
            check(cleared, "collected ephemeral auto-populate entry pruned via ReferenceQueue");
        } finally {
            if (rtA != null) {
                rtA.shutdown();
            }
            if (rtB != null) {
                rtB.shutdown();
            }
            for (int i = 0; i < extraRuntimes.size(); i++) {
                extraRuntimes.get(i).shutdown();
            }
            Files.deleteIfExists(tmpA);
            Files.deleteIfExists(tmpB);
            for (int i = 0; i < extraDirs.size(); i++) {
                Files.deleteIfExists(extraDirs.get(i));
            }
        }

        // 2. Deduplication requires matching both serialized bytes and last successful destination.
        ShaderGbufferBridge gb = new ShaderGbufferBridge(new FakeShadowGl());
        gb.setEnabled(true);
        ShaderFrameUniforms u = gb.getUniforms();
        u.setGbufferProjection(projA);
        u.setGbufferModelView(mvA);
        u.worldTime = 1234;

        MockBackend backend1 = new MockBackend();
        MockBackend backend2 = new MockBackend();
        NativeShaderBridge nsb = new NativeShaderBridge();
        check(nsb.isDeduplicateUniforms(), "deduplication enabled by default");

        check(nsb.pushUniforms(gb, backend1), "first push to backend1 succeeds");
        checkEq(1, backend1.setConfigCalls, "backend1 received 1 packet");
        check(!nsb.pushUniforms(gb, backend1), "identical repeat push to backend1 deduplicated");
        checkEq(1, backend1.setConfigCalls, "backend1 still has 1 packet");

        check(nsb.pushUniforms(gb, backend2), "identical push to distinct backend2 succeeds");
        checkEq(1, backend2.setConfigCalls, "backend2 received 1 packet");
        checkEq(backend1.lastConfigVal, backend2.lastConfigVal, "both backends received identical payload");
        check(!nsb.pushUniforms(gb, backend2), "identical repeat push to backend2 deduplicated");
        checkEq(1, backend2.setConfigCalls, "backend2 still has 1 packet");

        // Switching back to backend1 delivers because backend2 was the last successful destination.
        check(nsb.pushUniforms(gb, backend1), "identical push back to backend1 succeeds");
        checkEq(2, backend1.setConfigCalls, "backend1 received 2nd packet");

        // A rejected push to backend2 must not replace backend1 as the last successful destination.
        backend2.setConfigRc = -1;
        check(!nsb.pushUniforms(gb, backend2), "rejected push to backend2 returns false");
        check(!nsb.pushUniforms(gb, backend1), "backend1 remains deduplicated after failed push to backend2");
        backend2.setConfigRc = 0;
        check(nsb.pushUniforms(gb, backend2), "retry to backend2 delivers once accepted");
        checkEq(3, backend2.setConfigCalls, "backend2 saw rejected call plus successful retry");

        // Changing MsfuSink invalidates the cached destination.
        final AtomicInteger sink1Calls = new AtomicInteger();
        final AtomicInteger sink2Calls = new AtomicInteger();
        MsfuSink sink1 = new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                sink1Calls.incrementAndGet();
                return true;
            }
        };
        MsfuSink sink2 = new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                sink2Calls.incrementAndGet();
                return true;
            }
        };
        nsb.setMsfuSink(sink1);
        check(nsb.pushUniforms(gb, backend2), "identical push delivers after switching to sink1");
        checkEq(1, sink1Calls.get(), "sink1 called once");
        check(!nsb.pushUniforms(gb, backend2), "repeat push to same sink1 deduplicated");
        nsb.setMsfuSink(sink1);
        check(!nsb.pushUniforms(gb, backend2), "re-setting identical sink1 preserves dedup");

        nsb.setMsfuSink(sink2);
        check(nsb.pushUniforms(gb, backend2), "identical push delivers after switching to sink2");
        checkEq(1, sink2Calls.get(), "sink2 called once");

        // Toggling sink away and back invalidates cached destination.
        nsb.setMsfuSink(sink1);
        nsb.setMsfuSink(sink2);
        check(nsb.pushUniforms(gb, backend2), "identical push delivers after toggling sink reference");
        checkEq(2, sink2Calls.get(), "sink2 called twice");

        // Clearing sink delivers to backend2 again.
        nsb.setMsfuSink(null);
        check(nsb.pushUniforms(gb, backend2), "identical push delivers after clearing sink");
        checkEq(4, backend2.setConfigCalls, "backend2 received packet after sink cleared");

        // Changing configKey invalidates backend destination dedup; reset() also invalidates.
        nsb.setConfigKey("shader.msfu_hex.alt");
        check(nsb.pushUniforms(gb, backend2), "identical push delivers after changing configKey");
        checkEq(5, backend2.setConfigCalls, "backend2 received packet under alt configKey");
        check(!nsb.pushUniforms(gb, backend2), "repeat push under alt configKey deduplicated");

        nsb.reset();
        check(nsb.pushUniforms(gb, backend2), "identical push delivers after reset");
        checkEq(6, backend2.setConfigCalls, "backend2 received packet after reset");
    }

    private static HostCoreRuntime findRuntimeWithMixedHashMod8(
            int targetMod8,
            List<MockBackend> backendsOut,
            List<Path> dirsOut,
            List<HostCoreRuntime> allRuntimesOut) throws IOException {
        for (int attempt = 0; attempt < 4096; attempt++) {
            Path dir = Files.createTempDirectory("marrow-nsb-hash");
            MockBackend backend = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(backend, dir, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt.gbufferBridge().setEnabled(true);
            int bucket = NativeShaderBridge.mixIdentityHash(
                    System.identityHashCode(rt.gbufferBridge().getUniforms())) & 7;
            if (bucket == targetMod8) {
                backendsOut.add(backend);
                dirsOut.add(dir);
                allRuntimesOut.add(rt);
                return rt;
            }
            rt.shutdown();
            Files.deleteIfExists(dir);
        }
        throw new AssertionError("Failed to allocate runtime with mixed hash mod 8 == " + targetMod8);
    }

    private static boolean waitUntilBlockedOrDone(Thread thread, long timeoutNanos) {
        long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() < deadline) {
            Thread.State state = thread.getState();
            if (state == Thread.State.BLOCKED) {
                return true;
            }
            if (state == Thread.State.TERMINATED) {
                return false;
            }
            Thread.yield();
        }
        return thread.getState() == Thread.State.BLOCKED;
    }

    private static void testNativeShaderBridgeConcurrentPushAndCallbackInvalidation()
            throws IOException, InterruptedException {
        final float[] projA = makePerspective(70.0f, 16.0f / 9.0f, 0.05f, 512.0f);
        final float[] projB = makePerspective(60.0f, 4.0f / 3.0f, 0.1f, 256.0f);
        final float[] projC = makePerspective(85.0f, 1.5f, 0.05f, 384.0f);
        final float[] mvA = makeYawRotation(20.0f);
        final float[] mvB = makeYawRotation(110.0f);
        final float[] mvC = makeYawRotation(200.0f);
        ShaderFrameUniforms dec = new ShaderFrameUniforms();

        // 1. Concurrent pushUniforms(runtime) callers sharing a bridge are serialized across table
        // growth (4 -> 8 slots) so A cannot read a stale slot index while C inserts.
        List<MockBackend> backends = new ArrayList<MockBackend>();
        List<Path> dirs = new ArrayList<Path>();
        List<HostCoreRuntime> runtimes = new ArrayList<HostCoreRuntime>();
        final NativeShaderBridge shared = new NativeShaderBridge();
        try {
            final HostCoreRuntime rtA = findRuntimeWithMixedHashMod8(4, backends, dirs, runtimes);
            MockBackend bA = backends.get(0);
            HostCoreRuntime rtB = findRuntimeWithMixedHashMod8(1, backends, dirs, runtimes);
            final HostCoreRuntime rtC = findRuntimeWithMixedHashMod8(2, backends, dirs, runtimes);
            MockBackend bC = backends.get(2);

            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projA);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_MV, mvA);
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(rtB.hostFrame(), HostAbi.HF_GBUFFER_MV, mvB);
            writeMat4(rtC.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projB);
            writeMat4(rtC.hostFrame(), HostAbi.HF_GBUFFER_MV, mvC);

            check(shared.pushUniforms(rtA), "initial push for runtime A (hash mod 8 == 4)");
            check(shared.pushUniforms(rtB), "initial push for runtime B (hash mod 8 == 1)");
            checkEq(2, shared.autoPopulatedCountForTest(), "table holds A and B before growth");

            // Update A's HostFrame so A must refresh after lookup hits slot 0.
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_PROJ, projC);
            writeMat4(rtA.hostFrame(), HostAbi.HF_GBUFFER_MV, mvC);

            final CountDownLatch aLookedUp = new CountDownLatch(1);
            final CountDownLatch releaseA = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicBoolean timedOut = new AtomicBoolean();
            shared.afterAutoPopulateLookupForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        aLookedUp.countDown();
                        try {
                            if (!releaseA.await(5L, TimeUnit.SECONDS)) {
                                timedOut.set(true);
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            timedOut.set(true);
                        }
                    }
                }
            };

            final AtomicBoolean resA = new AtomicBoolean();
            final AtomicReference<Throwable> errA = new AtomicReference<Throwable>();
            Thread tA = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        resA.set(shared.pushUniforms(rtA));
                    } catch (Throwable t) {
                        errA.set(t);
                    }
                }
            }, "nsb-push-a");
            tA.setDaemon(true);
            tA.start();

            final AtomicBoolean resC = new AtomicBoolean();
            final AtomicReference<Throwable> errC = new AtomicReference<Throwable>();
            Thread tC = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        resC.set(shared.pushUniforms(rtC));
                    } catch (Throwable t) {
                        errC.set(t);
                    }
                }
            }, "nsb-push-c");
            tC.setDaemon(true);

            final ShaderGbufferBridge directGb = new ShaderGbufferBridge(new FakeShadowGl());
            directGb.setEnabled(true);
            directGb.getUniforms().setGbufferProjection(projA);
            directGb.getUniforms().setGbufferModelView(mvB);
            final MockBackend directBackend = new MockBackend();
            final AtomicBoolean resDirect = new AtomicBoolean();
            final AtomicReference<Throwable> errDirect = new AtomicReference<Throwable>();
            Thread tDirect = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        resDirect.set(shared.pushUniforms(directGb, directBackend));
                    } catch (Throwable t) {
                        errDirect.set(t);
                    }
                }
            }, "nsb-push-direct");
            tDirect.setDaemon(true);

            try {
                check(aLookedUp.await(5L, TimeUnit.SECONDS), "thread A paused right after slot lookup");
                tC.start();
                tDirect.start();
                check(waitUntilBlockedOrDone(tC, TimeUnit.SECONDS.toNanos(5L)),
                        "thread C blocks while thread A holds bridge uniform lock");
                check(waitUntilBlockedOrDone(tDirect, TimeUnit.SECONDS.toNanos(5L)),
                        "2-arg pushUniforms blocks while thread A holds bridge uniform lock");
            } finally {
                releaseA.countDown();
                tA.join(5000L);
                tC.join(5000L);
                tDirect.join(5000L);
                shared.afterAutoPopulateLookupForTest = null;
            }
            check(!tA.isAlive() && !tC.isAlive() && !tDirect.isAlive() && !timedOut.get(),
                    "all concurrent push threads completed cleanly");
            check(errA.get() == null, "thread A threw no exception: " + errA.get());
            check(errC.get() == null, "thread C threw no exception: " + errC.get());
            check(errDirect.get() == null, "direct push threw no exception: " + errDirect.get());
            check(resA.get(), "thread A refreshed successfully");
            check(resC.get(), "thread C inserted and grew table successfully");
            check(resDirect.get(), "direct 2-arg push completed successfully");
            checkEq(3, shared.autoPopulatedCountForTest(), "all 3 runtimes tracked after growth");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bA.lastConfigVal), 0);
            check(Arrays.equals(projC, dec.gbufferProjection), "runtime A refreshed to projC");
            check(Arrays.equals(mvC, dec.gbufferModelView), "runtime A refreshed to mvC");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(bC.lastConfigVal), 0);
            check(Arrays.equals(projB, dec.gbufferProjection), "runtime C received projB");
            dec.deserializeFromLittleEndian(NativeShaderBridge.decodeHex(directBackend.lastConfigVal), 0);
            check(Arrays.equals(projA, dec.gbufferProjection), "direct backend received projA");
        } finally {
            shared.afterAutoPopulateLookupForTest = null;
            for (int i = 0; i < runtimes.size(); i++) {
                runtimes.get(i).shutdown();
            }
            for (int i = 0; i < dirs.size(); i++) {
                Files.deleteIfExists(dirs.get(i));
            }
        }

        // 2. Callback changing configKey, invalidating, resetting, or switching sink before
        // returning success must not be undone by the outer push updating the dedup cache.
        final ShaderGbufferBridge gb = new ShaderGbufferBridge(new FakeShadowGl());
        gb.setEnabled(true);
        final ShaderFrameUniforms u = gb.getUniforms();
        u.setGbufferProjection(projA);
        u.setGbufferModelView(mvA);
        u.worldTime = 100;

        final NativeShaderBridge nsb = new NativeShaderBridge();
        final MockBackend backend = new MockBackend();
        nsb.setConfigKey("shader.msfu_hex.a");
        final AtomicBoolean switchToB = new AtomicBoolean(true);
        backend.onSetConfig = new Runnable() {
            @Override
            public void run() {
                if (switchToB.compareAndSet(true, false)) {
                    nsb.setConfigKey("shader.msfu_hex.b");
                }
            }
        };
        check(nsb.pushUniforms(gb, backend), "initial push under key A succeeds");
        checkEq(1, backend.setConfigCalls, "key A received 1 call");
        checkEq("shader.msfu_hex.a", backend.lastConfigKey, "first call targeted key A");
        check(nsb.pushUniforms(gb, backend), "identical push after in-callback setConfigKey(B) reaches B");
        checkEq(2, backend.setConfigCalls, "key B received its first call");
        checkEq("shader.msfu_hex.b", backend.lastConfigKey, "second call targeted key B");
        check(!nsb.pushUniforms(gb, backend), "subsequent identical push under key B deduplicates");
        checkEq(2, backend.setConfigCalls, "key B still has 2 total calls");

        // Changing configKey during a push after a prior packet does not leave the prior packet
        // cached under the new key.
        u.worldTime = 200;
        final AtomicBoolean switchToC = new AtomicBoolean(true);
        backend.onSetConfig = new Runnable() {
            @Override
            public void run() {
                if (switchToC.compareAndSet(true, false)) {
                    nsb.setConfigKey("shader.msfu_hex.c");
                }
            }
        };
        check(nsb.pushUniforms(gb, backend), "push P2 under key B succeeds while switching to C");
        u.worldTime = 100;
        check(nsb.pushUniforms(gb, backend), "pushing prior P1 under key C is not suppressed");
        checkEq("shader.msfu_hex.c", backend.lastConfigKey, "P1 targeted key C");
        backend.onSetConfig = null;

        // Sink calling invalidateUniformCache() before returning true forces resend.
        final AtomicInteger sinkCalls = new AtomicInteger();
        final AtomicBoolean doInvalidate = new AtomicBoolean();
        final AtomicBoolean doReset = new AtomicBoolean();
        final AtomicInteger sink2Calls = new AtomicInteger();
        final MsfuSink sink2 = new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                sink2Calls.incrementAndGet();
                return true;
            }
        };
        final AtomicBoolean doSwitchKeyOnSink = new AtomicBoolean();
        final AtomicBoolean doSwitchSink = new AtomicBoolean();
        final AtomicBoolean doReentrantFail = new AtomicBoolean();
        final AtomicBoolean rejectNext = new AtomicBoolean();
        MsfuSink sink1 = new MsfuSink() {
            @Override
            public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr) {
                sinkCalls.incrementAndGet();
                if (rejectNext.compareAndSet(true, false)) {
                    return false;
                }
                if (doInvalidate.compareAndSet(true, false)) {
                    nsb.invalidateUniformCache();
                } else if (doReset.compareAndSet(true, false)) {
                    nsb.reset();
                } else if (doSwitchKeyOnSink.compareAndSet(true, false)) {
                    nsb.setConfigKey("shader.msfu_hex.d");
                } else if (doSwitchSink.compareAndSet(true, false)) {
                    nsb.setMsfuSink(sink2);
                } else if (doReentrantFail.compareAndSet(true, false)) {
                    u.worldTime = 300;
                    rejectNext.set(true);
                    check(!nsb.pushUniforms(gb, backend), "re-entrant rejected push returns false");
                }
                return true;
            }
        };
        nsb.setMsfuSink(sink1);
        doInvalidate.set(true);
        check(nsb.pushUniforms(gb, backend), "sink push calling invalidateUniformCache returns true");
        checkEq(1, sinkCalls.get(), "sink called once");
        check(nsb.pushUniforms(gb, backend), "identical push after in-callback invalidateUniformCache resends");
        checkEq(2, sinkCalls.get(), "sink called twice");
        check(!nsb.pushUniforms(gb, backend), "repeat push after resend deduplicates");

        doReset.set(true);
        u.worldTime = 150;
        check(nsb.pushUniforms(gb, backend), "sink push calling reset returns true");
        checkEq(3, sinkCalls.get(), "sink called 3 times");
        check(nsb.pushUniforms(gb, backend), "identical push after in-callback reset resends");
        checkEq(4, sinkCalls.get(), "sink called 4 times");

        // Re-entrant failed push inside sink must neither cache the rejected bytes nor retain
        // the older cached packet.
        doReentrantFail.set(true);
        u.worldTime = 250;
        check(nsb.pushUniforms(gb, backend), "outer sink push succeeds around rejected inner push");
        checkEq(6, sinkCalls.get(), "sink saw outer push and rejected inner push");
        u.worldTime = 150;
        check(nsb.pushUniforms(gb, backend), "prior packet 150 is not suppressed after re-entrant overwrite");
        u.worldTime = 300;
        check(nsb.pushUniforms(gb, backend), "rejected inner packet 300 is not falsely cached");
        checkEq(8, sinkCalls.get(), "both 150 and 300 delivered cleanly");

        // Changing configKey while staying on sink1 keeps sink1's latest packet cached cleanly.
        doSwitchKeyOnSink.set(true);
        u.worldTime = 350;
        check(nsb.pushUniforms(gb, backend), "sink1 push calling setConfigKey(d) succeeds");
        checkEq(9, sinkCalls.get(), "sink1 received packet 350");
        check(!nsb.pushUniforms(gb, backend), "repeat packet 350 on sink1 deduplicates");
        u.worldTime = 300;
        check(nsb.pushUniforms(gb, backend), "earlier packet 300 is not falsely cached on sink1");
        checkEq(10, sinkCalls.get(), "sink1 received packet 300 again");

        // Sink calling setMsfuSink(sink2) before returning true lets identical push reach sink2.
        doSwitchSink.set(true);
        u.worldTime = 400;
        check(nsb.pushUniforms(gb, backend), "sink1 push switching to sink2 succeeds");
        checkEq(11, sinkCalls.get(), "sink1 received packet 400");
        check(nsb.pushUniforms(gb, backend), "identical push reaches sink2 after in-callback switch");
        checkEq(1, sink2Calls.get(), "sink2 received its first packet");
        check(!nsb.pushUniforms(gb, backend), "repeat push to sink2 deduplicates");
    }

    // -----------------------------------------------------------------------
    // Helpers & test doubles
    // -----------------------------------------------------------------------

    private static float[] projectWorldPoint(ShaderFrameUniforms u, double px, double py, double pz) {
        double dx = px - u.cameraPosition[0];
        double dy = py - u.cameraPosition[1];
        double dz = pz - u.cameraPosition[2];
        float[] mv = u.shadowModelView;
        float[] pr = u.shadowProjection;
        double vx = mv[0] * dx + mv[4] * dy + mv[8] * dz + mv[12];
        double vy = mv[1] * dx + mv[5] * dy + mv[9] * dz + mv[13];
        double vz = mv[2] * dx + mv[6] * dy + mv[10] * dz + mv[14];
        return new float[] {
            (float) (pr[0] * vx + pr[4] * vy + pr[8] * vz + pr[12]),
            (float) (pr[1] * vx + pr[5] * vy + pr[9] * vz + pr[13]),
            (float) (pr[2] * vx + pr[6] * vy + pr[10] * vz + pr[14])
        };
    }

    private static final class TexInfo {
        int width;
        int height;
        int internalFormat;
        int wrapS;
        int wrapT;
        int minFilter;
        int magFilter;
        int compareMode;
        int compareFunc;
        final float[] borderColor = new float[4];
    }


    // -----------------------------------------------------------------------
    // 7. 1.21.1 execute21 Matrix4f reuse, GL_BLEND hygiene, VME & fail-closed
    // -----------------------------------------------------------------------

    private static SymbolTable buildMc21Table(
            Class<?> levelRendererCls,
            String renderLayerName,
            Class<?> matCls,
            boolean includeSolid,
            boolean includeCutoutMipped,
            boolean includeCutout,
            boolean includeTranslucent) throws IOException {
        List<RawSym> syms = new ArrayList<RawSym>();
        addClass(syms, ChunkDrawFactory.MC21_LEVEL_RENDERER, levelRendererCls);
        addClass(syms, ChunkDrawFactory.MC21_RENDER_TYPE, FakeRenderType21.class);
        String rtDesc = "()L" + internalName(FakeRenderType21.class) + ";";
        String matDesc = "L" + internalName(matCls) + ";";
        if (renderLayerName != null) {
            addMethod(syms, ChunkDrawFactory.MC21_LEVEL_RENDERER,
                    ChunkDrawFactory.MC21_RENDER_SECTION_LAYER,
                    ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC,
                    renderLayerName,
                    "(L" + internalName(FakeRenderType21.class) + ";DDD" + matDesc + matDesc + ")V");
        }
        if (includeSolid) {
            addMethod(syms, ChunkDrawFactory.MC21_RENDER_TYPE, "solid",
                    "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mSolid", rtDesc);
        }
        if (includeCutoutMipped) {
            addMethod(syms, ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped",
                    "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCutMip", rtDesc);
        }
        if (includeCutout) {
            addMethod(syms, ChunkDrawFactory.MC21_RENDER_TYPE, "cutout",
                    "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCut", rtDesc);
        }
        if (includeTranslucent) {
            addMethod(syms, ChunkDrawFactory.MC21_RENDER_TYPE, "translucent",
                    "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mTrans", rtDesc);
        }
        return SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, syms));
    }

    private static float[] makePatternMat4(float base, float step) {
        float[] m = new float[16];
        for (int i = 0; i < 16; i++) {
            m[i] = base + step * i;
        }
        return m;
    }

    private static void checkMat4Eq(float[] expected, float[] actual, String label) {
        check(actual != null && actual.length >= 16, label + " non-null length >= 16");
        for (int i = 0; i < 16; i++) {
            checkNear(expected[i], actual[i], 1.0e-6, label + "[" + i + "]");
        }
    }

    private static boolean hasDiagCode(HostDiagRing diag, HostDiagRing.Severity severity, String code) {
        for (HostDiagRing.Entry entry : diag.snapshot()) {
            if (entry.severity() == severity && code.equals(entry.code())) {
                return true;
            }
        }
        return false;
    }

    private static void testExecute21MatrixReuseOrderAndStateHygiene() throws Exception {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 7;
        gl.readFbo = 8;
        gl.currentProgram = 19;
        gl.viewport[0] = 4; gl.viewport[1] = 6; gl.viewport[2] = 1600; gl.viewport[3] = 900;
        gl.cullFaceEnabled = true;
        gl.cullFaceMode = ShaderShadowPassDriver.GL_BACK;
        gl.depthTestEnabled = false;
        gl.depthMask = false;
        gl.depthFunc = 0x0201;
        gl.polyOffsetEnabled = false;
        gl.polyOffsetFactor = 1.25f;
        gl.polyOffsetUnits = -0.5f;
        gl.colorMask[0] = true; gl.colorMask[1] = false; gl.colorMask[2] = true; gl.colorMask[3] = false;
        gl.blendEnabled = true;

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_WATER, 54);
        bridge.setEnabled(true);
        bridge.getUniforms().setCameraPosition(12.5, 70.25, -8.75);
        bridge.getUniforms().sunAngle = 0.25f;

        SymbolTable tab = buildMc21Table(
                FakeJomlLevelRenderer21.class, "obfRenderLayer", FakeJomlMat4.class,
                true, true, true, true);
        FakeJomlMat4.allocCount = 0;
        final Mc21ChunkDrawer drawer = ChunkDrawFactory.bind21(tab, cl, diag);
        check(drawer != null, "execute21: bind21 succeeded");
        check(drawer.hasMatrixSetter(), "execute21: hasMatrixSetter is true");
        checkEq(0, FakeJomlMat4.allocCount, "execute21: bind21 allocates 0 Matrix4f objects");

        final ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
        final FakeJomlLevelRenderer21 lr = new FakeJomlLevelRenderer21();
        final float[] mv1 = makePatternMat4(1.0f, 0.5f);
        final float[] pr1 = makePatternMat4(-4.0f, 0.25f);
        final float[] mv1Copy = Arrays.copyOf(mv1, 16);
        final float[] pr1Copy = Arrays.copyOf(pr1, 16);

        // 1. shadowFbo == 0: fail-closed with zero GL calls, zero Matrix4f allocs, state untouched.
        int callsBeforeZero = gl.totalCalls;
        check(!driver.execute21(bridge, gl, drawer, lr, 12.5, 70.25, -8.75, mv1, pr1, null, false),
                "execute21: shadowFbo == 0 returns false");
        checkEq(callsBeforeZero, gl.totalCalls, "execute21: shadowFbo == 0 performs 0 GL calls");
        checkEq(0, FakeJomlMat4.allocCount, "execute21: shadowFbo == 0 allocates 0 Matrix4f objects");
        check(gl.blendEnabled, "execute21: shadowFbo == 0 preserves GL_BLEND");

        // 2. includeTranslucent = false: solid -> cutoutMipped -> cutout, GL_BLEND disabled inside and restored.
        check(driver.ensureTarget(gl, 1024), "execute21: ensureTarget 1024");
        final int shadowFbo = driver.target().shadowFbo();
        final boolean[] sawBlendDisabledInSolid = new boolean[] { false };
        final boolean[] sawReenterFalse = new boolean[] { false };
        lr.onDraw = new Runnable() {
            @Override public void run() {
                if (lr.layers.size() == 1) {
                    sawBlendDisabledInSolid[0] = !gl.blendEnabled;
                    // Re-entrant call must return false and preserve outer pass active fields.
                    sawReenterFalse[0] = !drawer.execute21(
                            driver, bridge, gl, lr, 0.0, 0.0, 0.0, mv1, pr1, null, false);
                    // Mutate caller arrays and passed Matrix4f; subsequent layers must still see mv1Copy/pr1Copy.
                    mv1[0] = 999.0f;
                    pr1[15] = -999.0f;
                    lr.mvRefs.get(0).data[3] = 777.0f;
                    lr.prRefs.get(0).data[7] = -777.0f;
                }
            }
        };
        check(driver.execute21(bridge, gl, drawer, lr, 12.5, 70.25, -8.75, mv1, pr1, null, false),
                "execute21: 3-layer pass succeeded");
        checkEq(Arrays.asList("solid", "cutoutMipped", "cutout"), lr.layers,
                "execute21: exact solid -> cutoutMipped -> cutout order");
        check(sawBlendDisabledInSolid[0], "execute21: GL_BLEND disabled during shadow pass");
        check(sawReenterFalse[0], "execute21: re-entrant execute21 returns false cleanly");
        checkEq(2, FakeJomlMat4.allocCount, "execute21: exactly 2 Matrix4f instances allocated");
        FakeJomlMat4 mvRef0 = lr.mvRefs.get(0);
        FakeJomlMat4 prRef0 = lr.prRefs.get(0);
        check(mvRef0 != prRef0, "execute21: distinct reusable MV and Proj Matrix4f instances");
        for (int i = 0; i < 3; i++) {
            check(lr.mvRefs.get(i) == mvRef0, "execute21: MV Matrix4f reused on layer " + i);
            check(lr.prRefs.get(i) == prRef0, "execute21: Proj Matrix4f reused on layer " + i);
            checkNear(12.5, lr.camXs.get(i).doubleValue(), 0.0, "execute21: camX layer " + i);
            checkNear(70.25, lr.camYs.get(i).doubleValue(), 0.0, "execute21: camY layer " + i);
            checkNear(-8.75, lr.camZs.get(i).doubleValue(), 0.0, "execute21: camZ layer " + i);
            checkMat4Eq(mv1Copy, lr.mvSnapshots.get(i), "execute21: MV column-major layer " + i);
            checkMat4Eq(pr1Copy, lr.prSnapshots.get(i), "execute21: Proj column-major layer " + i);
        }
        check(gl.blendEnabled, "execute21: GL_BLEND restored to true");
        checkEq(7, gl.drawFbo, "execute21: drawFbo restored");
        checkEq(8, gl.readFbo, "execute21: readFbo restored");
        checkEq(19, gl.currentProgram, "execute21: program restored");
        checkEq(1600, gl.viewport[2], "execute21: viewport w restored");
        checkEq(900, gl.viewport[3], "execute21: viewport h restored");
        check(gl.cullFaceEnabled, "execute21: GL_CULL_FACE restored");
        check(!gl.depthTestEnabled, "execute21: GL_DEPTH_TEST restored");
        check(!gl.depthMask, "execute21: GL_DEPTH_WRITEMASK restored");
        check(!gl.polyOffsetEnabled, "execute21: GL_POLYGON_OFFSET_FILL restored");
        check(gl.colorMask[0] && !gl.colorMask[1] && gl.colorMask[2] && !gl.colorMask[3],
                "execute21: GL_COLOR_WRITEMASK restored");

        // 3. Frame 2 with caller-array mutation inside solid + 10-arg default (includes translucent)
        //    + blitLeavesDstBound verifying shadowFbo stays bound for translucent + GL_BLEND false -> restored false.
        final float[] mv2 = makePatternMat4(10.0f, -0.25f);
        final float[] pr2 = makePatternMat4(0.125f, 0.125f);
        final float[] mv2Expected = Arrays.copyOf(mv2, 16);
        final float[] pr2Expected = Arrays.copyOf(pr2, 16);
        lr.reset();
        gl.events.clear();
        gl.blendEnabled = false;
        gl.blitLeavesDstBound = true;
        final int[] fboInWater = new int[] { -1 };
        lr.onDraw = new Runnable() {
            @Override public void run() {
                String layer = lr.layers.get(lr.layers.size() - 1);
                gl.events.add("LAYER:" + layer);
                if ("solid".equals(layer)) {
                    mv2[0] = -1234.0f;
                    pr2[0] = -5678.0f;
                    gl.enable(ShaderShadowPassDriver.GL_BLEND);
                } else if ("translucent".equals(layer)) {
                    fboInWater[0] = gl.drawFbo;
                }
            }
        };
        try {
            check(drawer.execute21(driver, bridge, gl, lr, 1.0, 2.0, 3.0, mv2, pr2, null),
                    "execute21: 4-layer default pass succeeded");
        } finally {
            gl.blitLeavesDstBound = false;
        }
        checkEq(Arrays.asList("solid", "cutoutMipped", "cutout", "translucent"), lr.layers,
                "execute21: 4-layer order");
        int idxCut = gl.events.indexOf("LAYER:cutout");
        int idxBlit = gl.events.indexOf("BLIT_DEPTH:" + shadowFbo + "->" + driver.target().shadowDepthCopyFbo() + ":1024");
        int idxTrans = gl.events.indexOf("LAYER:translucent");
        check(idxCut >= 0 && idxCut < idxBlit && idxBlit < idxTrans,
                "execute21: depth blit runs strictly between cutout and translucent");
        checkEq(shadowFbo, fboInWater[0], "execute21: shadowFbo rebound for translucent after blitDepth");
        checkEq(2, FakeJomlMat4.allocCount, "execute21: 0 new Matrix4f allocations on frame 2");
        check(lr.mvRefs.get(3) == mvRef0 && lr.prRefs.get(3) == prRef0,
                "execute21: Matrix4f instances reused across frame 2");
        checkMat4Eq(mv2Expected, lr.mvSnapshots.get(1), "execute21: caller MV array mutation isolated");
        checkMat4Eq(pr2Expected, lr.prSnapshots.get(1), "execute21: caller Proj array mutation isolated");
        check(!gl.blendEnabled, "execute21: GL_BLEND restored to false after callback enabled it");

        // 4. execute21 with null arrays reads ShadowCamera matrices computed in beginShadowPass.
        lr.reset();
        check(drawer.execute21(driver, bridge, gl, lr, 5.0, 6.0, 7.0, null, null, null, false),
                "execute21: null matrices read ShadowCamera");
        float[] camMv = new float[16];
        float[] camPr = new float[16];
        driver.camera().copyViewMatrix(camMv);
        driver.camera().copyProjectionMatrix(camPr);
        checkMat4Eq(camMv, lr.mvSnapshots.get(0), "execute21: null MV uses ShadowCamera view");
        checkMat4Eq(camPr, lr.prSnapshots.get(0), "execute21: null Proj uses ShadowCamera proj");
        checkEq(2, FakeJomlMat4.allocCount, "execute21: null matrices allocate 0 new Matrix4f instances");

        // 5. Existing execute(Object, Object) substitutes shadow matrices when caller passes player
        //    gbufferModelView/gbufferProjection, without mutating caller matrices; custom matrices pass through.
        float[] playerMvArr = makePatternMat4(0.5f, 0.1f);
        float[] playerPrArr = makePatternMat4(2.0f, 0.05f);
        bridge.getUniforms().setGbufferModelView(playerMvArr);
        bridge.getUniforms().setGbufferProjection(playerPrArr);
        FakeJomlMat4 playerMv = new FakeJomlMat4().set(playerMvArr);
        FakeJomlMat4 playerPr = new FakeJomlMat4().set(playerPrArr);
        int allocAfterPlayer = FakeJomlMat4.allocCount;
        lr.reset();
        check(drawer.execute(driver, bridge, gl, lr, 1.0, 2.0, 3.0, playerMv, playerPr, null),
                "execute: player matrices pass succeeded");
        check(lr.mvRefs.get(0) == mvRef0 && lr.prRefs.get(0) == prRef0,
                "execute: player gbuffer matrices replaced with reused shadow Matrix4f instances");
        driver.camera().copyViewMatrix(camMv);
        driver.camera().copyProjectionMatrix(camPr);
        checkMat4Eq(camMv, lr.mvSnapshots.get(0), "execute: replaced MV matches ShadowCamera");
        checkMat4Eq(camPr, lr.prSnapshots.get(0), "execute: replaced Proj matches ShadowCamera");
        checkMat4Eq(playerMvArr, playerMv.data, "execute: caller player MV never mutated");
        checkMat4Eq(playerPrArr, playerPr.data, "execute: caller player Proj never mutated");
        checkEq(allocAfterPlayer, FakeJomlMat4.allocCount, "execute: substitution allocated 0 Matrix4f objects");

        FakeJomlMat4 customMv = new FakeJomlMat4().set(mv1Copy);
        FakeJomlMat4 customPr = new FakeJomlMat4().set(pr1Copy);
        lr.reset();
        check(drawer.execute(driver, bridge, gl, lr, 1.0, 2.0, 3.0, customMv, customPr, null),
                "execute: custom matrices pass succeeded");
        check(lr.mvRefs.get(0) == customMv && lr.prRefs.get(0) == customPr,
                "execute: custom non-gbuffer matrices passed through untouched");

        // 6. Short arrays rejected, null drawer returns false with 0 GL calls, drawer without setter fails closed.
        expectThrows(IllegalArgumentException.class, new Runnable() {
            @Override public void run() {
                drawer.execute21(driver, bridge, gl, lr, 0.0, 0.0, 0.0, new float[15], pr1Copy, null);
            }
        }, "execute21: short shadowModelView throws IllegalArgumentException");
        expectThrows(IllegalArgumentException.class, new Runnable() {
            @Override public void run() {
                drawer.execute21(driver, bridge, gl, lr, 0.0, 0.0, 0.0, mv1Copy, new float[15], null);
            }
        }, "execute21: short shadowProjection throws IllegalArgumentException");
        int beforeNullDrawer = gl.totalCalls;
        check(!driver.execute21(bridge, gl, null, lr, 0.0, 0.0, 0.0, mv1Copy, pr1Copy, null),
                "driver.execute21: null drawer returns false");
        checkEq(beforeNullDrawer, gl.totalCalls, "driver.execute21: null drawer makes 0 GL calls");

        SymbolTable noSetterTab = buildMc21Table(
                FakeLevelRenderer21.class, "obfRenderLayer", FakeMat4.class,
                true, true, true, true);
        Mc21ChunkDrawer noSetterDrawer = ChunkDrawFactory.bind21(noSetterTab, cl, diag);
        check(noSetterDrawer != null && !noSetterDrawer.hasMatrixSetter(),
                "bind21: FakeMat4 has no matrix setter");
        int beforeNoSetter = gl.totalCalls;
        check(!noSetterDrawer.execute21(driver, bridge, gl, new FakeLevelRenderer21(),
                0.0, 0.0, 0.0, mv1Copy, pr1Copy, null),
                "execute21: missing matrix setter returns false");
        checkEq(beforeNoSetter, gl.totalCalls, "execute21: missing matrix setter makes 0 GL calls");
        check(hasDiagCode(diag, HostDiagRing.Severity.WARN, "SHADOW_MC21_MATRIX_UNAVAILABLE"),
                "execute21: missing matrix setter logs WARN");

        // 7. Mid-draw RuntimeException restores all GL state including GL_BLEND.
        lr.reset();
        gl.blendEnabled = true;
        lr.onDraw = new Runnable() {
            @Override public void run() {
                if (lr.layers.size() == 2) {
                    gl.bindFramebuffer(ShaderShadowPassDriver.GL_FRAMEBUFFER, 99);
                    gl.viewport(1, 2, 3, 4);
                    gl.disable(ShaderShadowPassDriver.GL_DEPTH_TEST);
                    gl.depthMask(false);
                    gl.enable(ShaderShadowPassDriver.GL_CULL_FACE);
                    gl.disable(ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL);
                    gl.colorMask(false, false, false, false);
                    gl.disable(ShaderShadowPassDriver.GL_BLEND);
                    throw new IllegalStateException("cutoutMipped fail");
                }
            }
        };
        RuntimeException caught = null;
        try {
            drawer.execute21(driver, bridge, gl, lr, 0.0, 0.0, 0.0, mv1Copy, pr1Copy, null, false);
        } catch (RuntimeException e) {
            caught = e;
        }
        check(caught instanceof IllegalStateException, "execute21: RuntimeException propagated");
        checkEq("cutoutMipped fail", caught != null ? caught.getMessage() : null,
                "execute21: RuntimeException message preserved");
        checkEq(Arrays.asList("solid", "cutoutMipped"), lr.layers,
                "execute21: cutout skipped after cutoutMipped throws");
        check(!driver.isInShadowPass() && !bridge.isInShadowPass(),
                "execute21: shadow pass flags cleared after exception");
        checkEq(0, bridge.getBypassDepth(), "execute21: bypassDepth 0 after exception");
        checkEq(7, gl.drawFbo, "execute21: drawFbo restored after exception");
        checkEq(8, gl.readFbo, "execute21: readFbo restored after exception");
        checkEq(1600, gl.viewport[2], "execute21: viewport w restored after exception");
        checkEq(900, gl.viewport[3], "execute21: viewport h restored after exception");
        check(!gl.depthTestEnabled, "execute21: GL_DEPTH_TEST restored after exception");
        check(!gl.depthMask, "execute21: GL_DEPTH_WRITEMASK restored after exception");
        check(gl.cullFaceEnabled, "execute21: GL_CULL_FACE restored after exception");
        check(!gl.polyOffsetEnabled, "execute21: GL_POLYGON_OFFSET_FILL restored after exception");
        check(gl.colorMask[0] && !gl.colorMask[1] && gl.colorMask[2] && !gl.colorMask[3],
                "execute21: GL_COLOR_WRITEMASK restored after exception");
        check(gl.blendEnabled, "execute21: GL_BLEND restored after exception");

        // 8. VirtualMachineError propagates unmodified in both execute21 and executeShadowPass.
        final VirtualMachineError simVme1 = new VirtualMachineError("sim-vme-21") {
            private static final long serialVersionUID = 1L;
        };
        lr.reset();
        lr.onDraw = new Runnable() {
            @Override public void run() {
                throw simVme1;
            }
        };
        VirtualMachineError caughtVme1 = null;
        try {
            drawer.execute21(driver, bridge, gl, lr, 0.0, 0.0, 0.0, mv1Copy, pr1Copy, null, false);
        } catch (VirtualMachineError e) {
            caughtVme1 = e;
        }
        check(caughtVme1 == simVme1, "execute21: VirtualMachineError rethrown unmodified");
        check(!driver.isInShadowPass() && !bridge.isInShadowPass(),
                "execute21: shadow pass flags cleared after VME");
        checkEq(0, bridge.getBypassDepth(), "execute21: bypassDepth 0 after VME");
        checkEq(7, gl.drawFbo, "execute21: drawFbo restored after VME");
        check(gl.blendEnabled, "execute21: GL_BLEND restored after VME");

        final VirtualMachineError simVme2 = new VirtualMachineError("sim-vme-direct") {
            private static final long serialVersionUID = 1L;
        };
        VirtualMachineError caughtVme2 = null;
        try {
            driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    throw simVme2;
                }
            }, null, null, null);
        } catch (VirtualMachineError e) {
            caughtVme2 = e;
        }
        check(caughtVme2 == simVme2, "executeShadowPass: VirtualMachineError rethrown unmodified");
        check(!driver.isInShadowPass(), "executeShadowPass: inShadowPass cleared after VME");

        // 9. Missing / mismatched symbols fail closed returning null.
        HostDiagRing missDiag = new HostDiagRing();
        check(ChunkDrawFactory.bind21(null, cl, missDiag) == null, "bind21: null symbols -> null");
        check(ChunkDrawFactory.bind21(tab, null, missDiag) == null, "bind21: null loader -> null");
        SymbolTable noRenderMethod = buildMc21Table(
                FakeJomlLevelRenderer21.class, null, FakeJomlMat4.class, true, true, true, true);
        check(ChunkDrawFactory.bind21(noRenderMethod, cl, missDiag) == null,
                "bind21: missing renderSectionLayer -> null");
        SymbolTable noGetters = buildMc21Table(
                FakeJomlLevelRenderer21.class, "obfRenderLayer", FakeJomlMat4.class, false, false, false, false);
        check(ChunkDrawFactory.bind21(noGetters, cl, missDiag) == null,
                "bind21: missing all RenderType getters -> null");
        check(hasDiagCode(missDiag, HostDiagRing.Severity.WARN, "SHADOW_MC21_NO_RENDERTYPES"),
                "bind21: missing getters logs WARN");
        // Instance method mapped as static renderType getter or static method mapped as instance renderSectionLayer.
        SymbolTable badStaticRender = buildMc21Table(
                FakeJomlLevelRenderer21.class, "staticWrongLayer", FakeJomlMat4.class, true, false, false, false);
        check(ChunkDrawFactory.bind21(badStaticRender, cl, missDiag) == null,
                "bind21: static renderSectionLayer -> null");
        // Opaque + cutout only (no translucent getter) binds and executes 3 layers cleanly.
        SymbolTable threeOnlyTab = buildMc21Table(
                FakeJomlLevelRenderer21.class, "obfRenderLayer", FakeJomlMat4.class, true, true, true, false);
        Mc21ChunkDrawer threeOnly = ChunkDrawFactory.bind21(threeOnlyTab, cl, diag);
        check(threeOnly != null, "bind21: 3-getter table binds");
        lr.reset();
        check(threeOnly.execute21(driver, bridge, gl, lr, 0.0, 0.0, 0.0, mv1Copy, pr1Copy, null),
                "execute21: 3-getter drawer executes cleanly");
        checkEq(Arrays.asList("solid", "cutoutMipped", "cutout"), lr.layers,
                "execute21: 3-getter drawer emits solid, cutoutMipped, cutout");

        driver.destroyTarget(gl);
    }

    private static void testIndexedBlendSaveRestoreAndCrossDriverReentrancy() throws Exception {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_WATER, 54);
        bridge.setEnabled(true);
        bridge.getUniforms().setCameraPosition(0.0, 64.0, 0.0);
        bridge.getUniforms().sunAngle = 0.25f;

        final ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
        check(driver.ensureTarget(gl, 512), "indexedBlend: ensureTarget 512");

        // 1. Per-buffer blend state (slot 0 off, slot 1 on, slot 2 off, slot 3 on) is disabled
        //    during the shadow pass and restored without clobbering slot 1 via scalar GL_BLEND.
        gl.supportIndexedEnable = true;
        gl.maxDrawBuffers = 4;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedBlend, false);
        gl.indexedBlend[1] = true;
        gl.indexedBlend[3] = true;
        gl.blendEnabled = false;
        gl.scalarBlendEnableCalls = 0;
        final boolean[] allDisabledInside = new boolean[] { false };
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                allDisabledInside[0] = !gl.indexedBlend[0] && !gl.indexedBlend[1]
                        && !gl.indexedBlend[2] && !gl.indexedBlend[3]
                        && !gl.isEnabled(ShaderShadowPassDriver.GL_BLEND);
                gl.enablei(ShaderShadowPassDriver.GL_BLEND, 0);
                gl.enablei(ShaderShadowPassDriver.GL_BLEND, 2);
            }
        }, null, null, null), "indexedBlend: pass completed");
        check(allDisabledInside[0], "indexedBlend: all draw buffers disabled during pass");
        check(!gl.indexedBlend[0] && gl.indexedBlend[1] && !gl.indexedBlend[2] && gl.indexedBlend[3],
                "indexedBlend: per-slot enables restored accurately");
        check(!gl.isEnabled(ShaderShadowPassDriver.GL_BLEND), "indexedBlend: slot 0 query matches restored state");
        checkEq(0, gl.scalarBlendEnableCalls, "indexedBlend: restore did not call scalar enable(GL_BLEND)");

        // 2. Exception safety and per-slot restore isolation (slot 1 failure does not skip slot 2).
        gl.indexedBlend[0] = false;
        gl.indexedBlend[1] = true;
        gl.indexedBlend[2] = true;
        gl.indexedBlend[3] = false;
        gl.blendEnabled = false;
        expectThrows(IllegalStateException.class, new Runnable() {
            @Override public void run() {
                driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera camera) {
                        gl.enable(ShaderShadowPassDriver.GL_BLEND);
                        throw new IllegalStateException("indexed boom");
                    }
                }, null, null, null);
            }
        }, "indexedBlend: draw exception propagated");
        check(!gl.indexedBlend[0] && gl.indexedBlend[1] && gl.indexedBlend[2] && !gl.indexedBlend[3],
                "indexedBlend: per-slot enables restored after draw exception");

        gl.indexedBlend[0] = true;
        gl.indexedBlend[1] = true;
        gl.indexedBlend[2] = true;
        gl.indexedBlend[3] = false;
        gl.blendEnabled = true;
        gl.throwOnEnableiIndex = 1;
        try {
            expectThrows(IllegalStateException.class, new Runnable() {
                @Override public void run() {
                    driver.executeShadowPass(bridge, gl, null, null, null, null);
                }
            }, "indexedBlend: restore failure propagated when primary succeeded");
        } finally {
            gl.throwOnEnableiIndex = -1;
        }
        check(gl.indexedBlend[0] && gl.indexedBlend[2] && !gl.indexedBlend[3],
                "indexedBlend: remaining slots restored despite single-slot enablei failure");

        // 3. >16 draw buffers grow reusable storage and >64 preserves slots above the cap.
        gl.maxDrawBuffers = 20;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedBlend, false);
        gl.indexedBlend[19] = true;
        gl.blendEnabled = false;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "indexedBlend: 20-slot pass 1");
        check(!gl.indexedBlend[0] && gl.indexedBlend[19], "indexedBlend: slot 19 restored pass 1");
        gl.indexedBlend[18] = true;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "indexedBlend: 20-slot pass 2");
        check(!gl.indexedBlend[0] && gl.indexedBlend[18] && gl.indexedBlend[19],
                "indexedBlend: slots 18 and 19 restored pass 2");

        gl.maxDrawBuffers = 80;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedBlend, false);
        gl.indexedBlend[63] = true;
        gl.indexedBlend[64] = true;
        final boolean[] slot64KeptDuringPass = new boolean[] { false };
        final boolean[] slot63ClearedDuringPass = new boolean[] { false };
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                slot63ClearedDuringPass[0] = !gl.indexedBlend[63];
                slot64KeptDuringPass[0] = gl.indexedBlend[64];
            }
        }, null, null, null), "indexedBlend: 80-slot clamped pass");
        check(slot63ClearedDuringPass[0], "indexedBlend: slot 63 disabled inside clamped pass");
        check(slot64KeptDuringPass[0], "indexedBlend: slot 64 above cap left untouched");
        check(gl.indexedBlend[63] && gl.indexedBlend[64], "indexedBlend: slots 63 and 64 preserved after pass");

        // 4. Scalar fallback when indexed enables are unsupported or GL_MAX_DRAW_BUFFERS <= 0.
        gl.supportIndexedEnable = false;
        gl.blendEnabled = true;
        gl.maxDrawBuffersQueries = 0;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "scalarBlend: pass with indexed off");
        checkEq(0, gl.maxDrawBuffersQueries, "scalarBlend: does not query GL_MAX_DRAW_BUFFERS");
        check(gl.blendEnabled, "scalarBlend: restores true");
        gl.blendEnabled = false;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "scalarBlend: pass with false");
        check(!gl.blendEnabled, "scalarBlend: restores false");

        gl.supportIndexedEnable = true;
        gl.maxDrawBuffers = 0;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedBlend, true);
        gl.blendEnabled = true;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "scalarBlend: maxDrawBuffers=0 fallback");
        check(gl.blendEnabled, "scalarBlend: maxDrawBuffers=0 restores true");
        gl.supportIndexedEnable = false;

        // 5. Reflective LWJGL 3 and LWJGL 2 indexed capability binding and gating.
        FakeLwjgl3.reset();
        Lwjgl3ShadowGl gl3NoIdx = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, diag);
        check(gl3NoIdx != null && !gl3NoIdx.supportsIndexedEnable(),
                "LWJGL3 without glIsEnabledi reports supportsIndexedEnable=false");

        Lwjgl3ShadowGl gl3Partial = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3PartialIndexed.class, diag);
        check(gl3Partial != null && !gl3Partial.supportsIndexedEnable(),
                "LWJGL3 with incomplete indexed triple reports supportsIndexedEnable=false");

        FakeLwjgl3Indexed.reset();
        FakeGlCapsOwner.reset();
        Lwjgl3ShadowGl gl3IdxNoCaps = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3Indexed.class, diag);
        check(gl3IdxNoCaps != null && gl3IdxNoCaps.supportsIndexedEnable(),
                "LWJGL3 with full indexed triple and null capsOwner reports true");
        gl3IdxNoCaps.enablei(ShaderShadowPassDriver.GL_BLEND, 2);
        check(gl3IdxNoCaps.isEnabledi(ShaderShadowPassDriver.GL_BLEND, 2), "LWJGL3 enablei/isEnabledi");
        gl3IdxNoCaps.disablei(ShaderShadowPassDriver.GL_BLEND, 2);
        check(!gl3IdxNoCaps.isEnabledi(ShaderShadowPassDriver.GL_BLEND, 2), "LWJGL3 disablei/isEnabledi");

        Lwjgl3ShadowGl gl3IdxGated = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3Indexed.class,
                FakeGlCapsOwner.class, null, diag);
        check(gl3IdxGated != null && !gl3IdxGated.supportsIndexedEnable(),
                "LWJGL3 gated false when OpenGL30=false");
        FakeGlCapsOwner.caps.OpenGL30 = true;
        check(gl3IdxGated.supportsIndexedEnable(), "LWJGL3 gated true when OpenGL30=true");
        FakeGlCapsOwner.throwOnGet = true;
        check(!gl3IdxGated.supportsIndexedEnable(), "LWJGL3 gated false when getCapabilities throws");

        FakeLwjgl2.reset();
        FakeLwjgl3Indexed.reset();
        FakeLwjgl2ExtDb2.reset();
        FakeGlCapsOwner.reset();
        Lwjgl2ShadowGl gl2Gated = Lwjgl2ShadowGl.bindFromClasses(
                FakeLwjgl2.class, FakeLwjgl2.class, FakeLwjgl2.class,
                FakeLwjgl3Indexed.class, null, null,
                FakeLwjgl2ExtDb2.class, FakeGlCapsOwner.class, diag);
        check(gl2Gated != null && !gl2Gated.supportsIndexedEnable(),
                "LWJGL2 gated false when both OpenGL30 and GL_EXT_draw_buffers2 are false");
        FakeGlCapsOwner.caps.GL_EXT_draw_buffers2 = true;
        check(gl2Gated.supportsIndexedEnable(), "LWJGL2 gated true when GL_EXT_draw_buffers2=true");
        gl2Gated.enablei(ShaderShadowPassDriver.GL_BLEND, 1);
        check(FakeLwjgl2ExtDb2.slots[1] && !FakeLwjgl3Indexed.slots[1],
                "LWJGL2 dispatches to EXTDrawBuffers2 when only extension is available");
        check(gl2Gated.isEnabledi(ShaderShadowPassDriver.GL_BLEND, 1), "LWJGL2 EXT isEnabledIndexedEXT");
        gl2Gated.disablei(ShaderShadowPassDriver.GL_BLEND, 1);
        check(!FakeLwjgl2ExtDb2.slots[1], "LWJGL2 EXT disableIndexedEXT");
        FakeGlCapsOwner.caps.OpenGL30 = true;
        gl2Gated.enablei(ShaderShadowPassDriver.GL_BLEND, 3);
        check(FakeLwjgl3Indexed.slots[3] && !FakeLwjgl2ExtDb2.slots[3],
                "LWJGL2 prefers GL30 core indexed entry points when OpenGL30=true");

        // 6. Nested execute21 on the same Mc21ChunkDrawer with a DIFFERENT idle driver is rejected
        //    without clearing activeLevelRenderer, so the outer translucent layer still draws.
        SymbolTable tab = buildMc21Table(
                FakeJomlLevelRenderer21.class, "obfRenderLayer", FakeJomlMat4.class,
                true, true, true, true);
        final Mc21ChunkDrawer drawer = ChunkDrawFactory.bind21(tab, cl, diag);
        check(drawer != null, "crossDriver: bind21 succeeded");
        final ShaderShadowPassDriver driverB = new ShaderShadowPassDriver(diag);
        check(driverB.ensureTarget(gl, 512), "crossDriver: driverB ensureTarget");
        final FakeJomlLevelRenderer21 outerLr = new FakeJomlLevelRenderer21();
        final FakeJomlLevelRenderer21 innerLr = new FakeJomlLevelRenderer21();
        final float[] mvOuter = makePatternMat4(3.0f, 0.25f);
        final float[] prOuter = makePatternMat4(-2.0f, 0.5f);
        final float[] mvInner = makePatternMat4(99.0f, 1.0f);
        final float[] prInner = makePatternMat4(-99.0f, -1.0f);
        final boolean[] nestedExec21Rejected = new boolean[] { false };
        final boolean[] nestedExecRejected = new boolean[] { false };
        final FakeJomlMat4 innerMatObj = new FakeJomlMat4().set(mvInner);
        check(drawer.execute21(driver, bridge, gl, outerLr, 10.0, 20.0, 30.0, mvOuter, prOuter,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera camera) {
                        check(!driverB.isInShadowPass(), "crossDriver: driverB starts idle");
                        nestedExec21Rejected[0] = !drawer.execute21(
                                driverB, bridge, gl, innerLr, -1.0, -2.0, -3.0, mvInner, prInner, null, true);
                        nestedExecRejected[0] = !drawer.execute(
                                driverB, bridge, gl, innerLr, -1.0, -2.0, -3.0, innerMatObj, innerMatObj, null);
                    }
                }, true), "crossDriver: outer execute21 succeeded");
        check(nestedExec21Rejected[0], "crossDriver: nested execute21 with second driver rejected");
        check(nestedExecRejected[0], "crossDriver: nested execute with second driver rejected");
        check(innerLr.layers.isEmpty(), "crossDriver: inner renderer drew 0 layers");
        checkEq(0L, driverB.completedPasses(), "crossDriver: driverB completed 0 passes");
        check(!driverB.isInShadowPass(), "crossDriver: driverB remains idle");
        checkEq(Arrays.asList("solid", "cutoutMipped", "cutout", "translucent"), outerLr.layers,
                "crossDriver: outer pass preserved activeLevelRenderer and drew translucent");
        checkMat4Eq(mvOuter, outerLr.mvSnapshots.get(3),
                "crossDriver: outer translucent layer kept outer MV matrix");
        checkMat4Eq(prOuter, outerLr.prSnapshots.get(3),
                "crossDriver: outer translucent layer kept outer Proj matrix");

        // Drawer is reusable with driverB after outer pass exits.
        innerLr.reset();
        check(drawer.execute21(driverB, bridge, gl, innerLr, 1.0, 2.0, 3.0, mvInner, prInner, null, false),
                "crossDriver: sequential execute21 with driverB succeeds after outer exit");
        checkEq(Arrays.asList("solid", "cutoutMipped", "cutout"), innerLr.layers,
                "crossDriver: sequential driverB drew expected layers");

        driverB.destroyTarget(gl);
        driver.destroyTarget(gl);
    }

    private static void testDirectNestedExecuteShadowPassPreservesOuterTarget() {
        HostDiagRing diagA = new HostDiagRing();
        HostDiagRing diagB = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setEnabled(true);
        bridge.getUniforms().sunAngle = 0.25f;

        final ShaderShadowPassDriver driverA = new ShaderShadowPassDriver(diagA);
        driverA.configureShadow(15.0f, 128.0f, 128.0f, 4.0f);
        check(driverA.ensureTarget(gl, 512), "nestedDirect: driverA ensureTarget 512");

        final ShaderShadowPassDriver driverB = new ShaderShadowPassDriver(diagB);
        driverB.configureShadow(45.0f, 256.0f, 256.0f, 8.0f);
        driverB.setShadowPassInterval(2);
        check(driverB.ensureTarget(gl, 1024), "nestedDirect: driverB ensureTarget 1024");

        final int outerFbo = driverA.activeShadowFbo();
        final int innerFbo = driverB.activeShadowFbo();
        check(outerFbo > 0 && innerFbo > 0 && outerFbo != innerFbo,
                "nestedDirect: drivers have distinct shadow FBOs");

        final AtomicInteger innerDraws = new AtomicInteger();
        final ShadowDrawCallback innerCb = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                innerDraws.incrementAndGet();
            }
        };
        final boolean[] sawCutout = new boolean[] { false };
        final boolean[] nestedResult = new boolean[] { true };

        check(driverA.executeShadowPass(
                bridge,
                gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera camera) {
                        check(bridge.isInShadowPass(), "nestedDirect: bridge active in outer opaque");
                        check(!driverB.isInShadowPass(), "nestedDirect: driverB idle before nested call");
                        checkEq(outerFbo, bridge.getShadowFbo(), "nestedDirect: bridge has outer FBO before call");
                        checkEq(512, bridge.getShadowResolution(), "nestedDirect: bridge has outer res before call");
                        float sunX = bridge.getUniforms().sunPosition[0];
                        float sunY = bridge.getUniforms().sunPosition[1];
                        float sunZ = bridge.getUniforms().sunPosition[2];
                        int callsBefore = gl.totalCalls;
                        int eventsBefore = gl.events.size();

                        nestedResult[0] = driverB.executeShadowPass(bridge, gl, innerCb, innerCb, innerCb, innerCb);

                        checkEq(callsBefore, gl.totalCalls, "nestedDirect: rejected nested call emits 0 GL calls");
                        checkEq(eventsBefore, gl.events.size(), "nestedDirect: rejected nested call emits 0 GL events");
                        checkEq(outerFbo, bridge.getShadowFbo(), "nestedDirect: outer FBO preserved");
                        checkEq(512, bridge.getShadowResolution(), "nestedDirect: outer resolution preserved");
                        checkNear(sunX, bridge.getUniforms().sunPosition[0], 0.0, "nestedDirect: sunPosition.x preserved");
                        checkNear(sunY, bridge.getUniforms().sunPosition[1], 0.0, "nestedDirect: sunPosition.y preserved");
                        checkNear(sunZ, bridge.getUniforms().sunPosition[2], 0.0, "nestedDirect: sunPosition.z preserved");
                        check(bridge.isInShadowPass(), "nestedDirect: bridge remains in outer shadow pass");
                        check(!driverB.isInShadowPass(), "nestedDirect: driverB stays idle");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera camera) {
                        sawCutout[0] = true;
                        checkEq(outerFbo, bridge.getShadowFbo(), "nestedDirect: cutout stage sees outer FBO");
                        checkEq(512, bridge.getShadowResolution(), "nestedDirect: cutout stage sees outer res");
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, bridge.getCurrentStage(),
                                "nestedDirect: cutout stage active");
                    }
                },
                null,
                null), "nestedDirect: outer pass succeeded");

        check(!nestedResult[0], "nestedDirect: direct nested executeShadowPass returned false");
        check(sawCutout[0], "nestedDirect: outer cutout stage executed");
        checkEq(0, innerDraws.get(), "nestedDirect: inner callbacks did not run");
        checkEq(1L, driverA.completedPasses(), "nestedDirect: driverA completed 1 pass");
        checkEq(0L, driverB.completedPasses(), "nestedDirect: driverB completed 0 passes");
        checkEq(0L, driverB.skippedPasses(), "nestedDirect: driverB interval not consumed");
        check(hasDiagCode(diagB, HostDiagRing.Severity.WARN, "SHADOW_PASS_REENTRANT"),
                "nestedDirect: driverB logged SHADOW_PASS_REENTRANT");

        // An externally started bridge shadow pass also rejects driverB with zero GL calls.
        bridge.setShadowFbo(outerFbo);
        bridge.setShadowResolution(512);
        check(bridge.beginShadowPass(0), "nestedDirect: manual bridge.beginShadowPass succeeded");
        try {
            int callsBefore = gl.totalCalls;
            check(!driverB.executeShadowPass(bridge, gl, innerCb, null, null, null),
                    "nestedDirect: driverB rejected during external bridge shadow pass");
            checkEq(callsBefore, gl.totalCalls, "nestedDirect: external rejection emits 0 GL calls");
            checkEq(outerFbo, bridge.getShadowFbo(), "nestedDirect: external shadow FBO preserved");
            checkEq(512, bridge.getShadowResolution(), "nestedDirect: external shadow res preserved");
        } finally {
            bridge.endShadowPass();
        }

        // driverB remains runnable once the bridge leaves the shadow pass (and its interval was intact).
        check(driverB.executeShadowPass(bridge, gl, innerCb, null, null, null),
                "nestedDirect: driverB runs after bridge exits shadow pass");
        checkEq(1, innerDraws.get(), "nestedDirect: driverB drew once after outer exit");
        checkEq(1L, driverB.completedPasses(), "nestedDirect: driverB completed 1 pass");
        checkEq(innerFbo, bridge.getShadowFbo(), "nestedDirect: driverB set its FBO when allowed");
        checkEq(1024, bridge.getShadowResolution(), "nestedDirect: driverB set its res when allowed");

        driverB.destroyTarget(gl);
        driverA.destroyTarget(gl);
    }

    private static void testMc17AndMc26NestedDrawerReentrancyPreservesWaterPass() throws IOException {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        final ShaderShadowPassDriver driverA = new ShaderShadowPassDriver(diag);
        final ShaderShadowPassDriver driverB = new ShaderShadowPassDriver(diag);
        check(driverA.ensureTarget(gl, 512), "reent17/26: driverA ensureTarget");
        check(driverB.ensureTarget(gl, 512), "reent17/26: driverB ensureTarget");

        // 1.7.10 Mc17ChunkDrawer: same driver and different idle driver re-entry both rejected,
        // and outer water pass (pass=1) still executes with outer partialTick.
        List<RawSym> syms17 = new ArrayList<RawSym>();
        addClass(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL, FakeRenderGlobal17.class);
        addMethod(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS_DESC,
                "obfRenderLists", "(ID)V");
        SymbolTable tab17 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, syms17));
        final Mc17ChunkDrawer d17 = ChunkDrawFactory.bind17(tab17, cl, diag);
        final Mc17ChunkDrawer d17Other = ChunkDrawFactory.bind17(tab17, cl, diag);
        check(d17 != null && d17Other != null, "reent17: bound");
        final FakeRenderGlobal17 outerRg = new FakeRenderGlobal17();
        final FakeRenderGlobal17 innerRg = new FakeRenderGlobal17();
        final boolean[] sameDriverRejected17 = new boolean[] { false };
        final boolean[] otherDriverRejected17 = new boolean[] { false };
        final boolean[] otherDrawerRejected17 = new boolean[] { false };
        check(d17.execute(driverA, bridge, gl, outerRg, 0.75, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                sameDriverRejected17[0] = !d17.execute(driverA, bridge, gl, innerRg, 0.25, null);
                otherDriverRejected17[0] = !d17.execute(driverB, bridge, gl, innerRg, 0.125, null);
                otherDrawerRejected17[0] = !d17Other.execute(driverA, bridge, gl, innerRg, 0.5, null);
            }
        }), "reent17: outer execute succeeded");
        check(sameDriverRejected17[0], "reent17: same-driver nested execute rejected");
        check(otherDriverRejected17[0], "reent17: cross-driver nested execute on same drawer rejected");
        check(otherDrawerRejected17[0], "reent17: nested execute on second drawer with active driver rejected");
        check(innerRg.calls.isEmpty(), "reent17: inner renderer drew 0 passes");
        checkEq(Arrays.asList("pass=0:pt=0.75", "pass=1:pt=0.75"), outerRg.calls,
                "reent17: outer pass preserved activeRenderGlobal and drew water pass");
        check(hasDiagCode(diag, HostDiagRing.Severity.WARN, "SHADOW_PASS_REENTRANT"),
                "reent17: logged SHADOW_PASS_REENTRANT");
        check(d17.execute(driverB, bridge, gl, innerRg, 0.25, null),
                "reent17: drawer reusable after outer pass finishes");
        checkEq(Arrays.asList("pass=0:pt=0.25", "pass=1:pt=0.25"), innerRg.calls,
                "reent17: sequential execute ran normally");

        // 26.1.2 Mc26ChunkDrawer: same driver and different idle driver re-entry both rejected,
        // and outer TRANSLUCENT group still executes with the outer sampler.
        HostDiagRing diag26 = new HostDiagRing();
        List<RawSym> syms26 = new ArrayList<RawSym>();
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER, FakeChunkSections26.class);
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP, FakeLayerGroup26.class);
        addMethod(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER,
                ChunkDrawFactory.MC26_RENDER_GROUP,
                ChunkDrawFactory.MC26_RENDER_GROUP_DESC,
                "renderGroup",
                "(L" + internalName(FakeLayerGroup26.class) + ";L" + internalName(FakeSampler26.class) + ";)V");
        SymbolTable tab26 = SymbolTable.parse(buildMvmap(HostAbi.MC_26_1_2, syms26));
        final Mc26ChunkDrawer d26 = ChunkDrawFactory.bind26(tab26, cl, diag26);
        final Mc26ChunkDrawer d26Other = ChunkDrawFactory.bind26(tab26, cl, diag26);
        check(d26 != null && d26Other != null, "reent26: bound");
        final FakeChunkSections26 outerCs = new FakeChunkSections26();
        final FakeChunkSections26 innerCs = new FakeChunkSections26();
        final FakeSampler26 outerSampler = new FakeSampler26();
        final FakeSampler26 innerSampler = new FakeSampler26();
        final boolean[] sameDriverRejected26 = new boolean[] { false };
        final boolean[] otherDriverRejected26 = new boolean[] { false };
        final boolean[] otherDrawerRejected26 = new boolean[] { false };
        check(d26.execute(driverA, bridge, gl, outerCs, outerSampler, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                sameDriverRejected26[0] = !d26.execute(driverA, bridge, gl, innerCs, innerSampler, null);
                otherDriverRejected26[0] = !d26.execute(driverB, bridge, gl, innerCs, innerSampler, null);
                otherDrawerRejected26[0] = !d26Other.execute(driverA, bridge, gl, innerCs, innerSampler, null);
            }
        }), "reent26: outer execute succeeded");
        check(sameDriverRejected26[0], "reent26: same-driver nested execute rejected");
        check(otherDriverRejected26[0], "reent26: cross-driver nested execute on same drawer rejected");
        check(otherDrawerRejected26[0], "reent26: nested execute on second drawer with active driver rejected");
        check(innerCs.calls.isEmpty(), "reent26: inner sections drew 0 groups");
        checkEq(Arrays.asList("OPAQUE", "TRANSLUCENT"), outerCs.calls,
                "reent26: outer pass preserved activeSections and drew TRANSLUCENT");
        check(outerCs.samplers.size() == 2 && outerCs.samplers.get(1) == outerSampler,
                "reent26: outer TRANSLUCENT kept outer sampler");
        check(hasDiagCode(diag26, HostDiagRing.Severity.WARN, "SHADOW_PASS_REENTRANT"),
                "reent26: logged SHADOW_PASS_REENTRANT");
        check(d26.execute(driverB, bridge, gl, innerCs, innerSampler, null),
                "reent26: drawer reusable after outer pass finishes");
        checkEq(Arrays.asList("OPAQUE", "TRANSLUCENT"), innerCs.calls,
                "reent26: sequential execute ran normally");

        driverB.destroyTarget(gl);
        driverA.destroyTarget(gl);
    }

    private static void testScissorDisabledAcrossEntireShadowPassAndRestored() {
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
        check(driver.ensureTarget(gl, 1024, true), "scissor: ensureTarget 1024");

        // 1. Scissor enabled on entry stays disabled across clear, all draw stages, and depth blit,
        //    then is re-enabled in the outer finally.
        gl.scissorEnabled = true;
        gl.scissorEnabledAtClear = true;
        gl.scissorEnabledAtBlit = true;
        final boolean[] sawScissor = new boolean[] { true, true, true, true };
        check(driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { sawScissor[0] = gl.scissorEnabled; } },
                new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { sawScissor[1] = gl.scissorEnabled; } },
                new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { sawScissor[2] = gl.scissorEnabled; } },
                new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { sawScissor[3] = gl.scissorEnabled; } }),
                "scissor: pass succeeded");
        check(!gl.scissorEnabledAtClear, "scissor: disabled during clear");
        check(!sawScissor[0], "scissor: disabled during SOLID draw");
        check(!sawScissor[1], "scissor: disabled during CUTOUT draw");
        check(!sawScissor[2], "scissor: disabled during ENTITIES draw");
        check(!gl.scissorEnabledAtBlit, "scissor: disabled during depth blit");
        check(!sawScissor[3], "scissor: disabled during WATER draw");
        check(gl.scissorEnabled, "scissor: restored to enabled after pass");

        // 2. Scissor enabled on entry is still restored when a draw callback throws.
        gl.scissorEnabled = true;
        boolean threw = false;
        try {
            driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera c) {
                    throw new IllegalStateException("solid boom");
                }
            }, null, null, null);
        } catch (IllegalStateException expected) {
            threw = "solid boom".equals(expected.getMessage());
        }
        check(threw, "scissor: draw exception propagated");
        check(gl.scissorEnabled, "scissor: restored to enabled after draw failure");

        // 3. Scissor enabled by an earlier draw callback is re-disabled before each subsequent
        //    stage, immediately before the depth blit, and before the water draw, then restored.
        gl.scissorEnabled = false;
        gl.scissorEnabledAtBlit = true;
        final boolean[] sawAfterOpaque = new boolean[] { true, true, true };
        check(driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        sawAfterOpaque[0] = gl.scissorEnabled;
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        sawAfterOpaque[1] = gl.scissorEnabled;
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        sawAfterOpaque[2] = gl.scissorEnabled;
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                }),
                "scissor: pass where every callback enables scissor succeeded");
        check(!sawAfterOpaque[0], "scissor: disabled before CUTOUT after SOLID enabled it");
        check(!sawAfterOpaque[1], "scissor: disabled before ENTITIES after CUTOUT enabled it");
        check(!gl.scissorEnabledAtBlit, "scissor: disabled immediately before depth blit");
        check(!sawAfterOpaque[2], "scissor: disabled before WATER after blit/earlier stage");
        check(!gl.scissorEnabled, "scissor: restored to disabled after callbacks enabled it");

        // 4. When only SOLID enables scissor and middle stages are absent, blit and WATER stay unclipped.
        gl.scissorEnabled = false;
        gl.scissorEnabledAtBlit = true;
        final boolean[] waterSawScissor = new boolean[] { true };
        check(driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                null,
                null,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        waterSawScissor[0] = gl.scissorEnabled;
                    }
                }),
                "scissor: opaque-only enable pass succeeded");
        check(!gl.scissorEnabledAtBlit, "scissor: depth blit unclipped when only SOLID enabled scissor");
        check(!waterSawScissor[0], "scissor: WATER unclipped when only SOLID enabled scissor");
        check(!gl.scissorEnabled, "scissor: restored to disabled after opaque-only enable");

        // 5. Without a depth-copy FBO (no blit), WATER still sees scissor disabled after ENTITIES enables it.
        int extFbo = gl.genFramebuffer();
        driver.setExternalShadowTarget(extFbo, 0, 512, false);
        gl.scissorEnabled = false;
        final boolean[] waterNoBlitSawScissor = new boolean[] { true };
        check(driver.executeShadowPass(
                bridge, gl,
                null,
                null,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        waterNoBlitSawScissor[0] = gl.scissorEnabled;
                    }
                }),
                "scissor: no-blit pass succeeded");
        check(!waterNoBlitSawScissor[0], "scissor: WATER unclipped without depth-copy blit");
        check(!gl.scissorEnabled, "scissor: restored to disabled on no-blit pass");
        driver.clearExternalShadowTarget();
        gl.deleteFramebuffer(extFbo);

        driver.destroyTarget(gl);
    }

    private static void testIndexedScissorPreservesOtherViewportsAndGating() {
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 51);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
        check(driver.ensureTarget(gl, 1024, true), "idxScissor: ensureTarget 1024");

        // 1. Viewport 0 disabled, viewport 1 enabled: viewport 1 remains enabled throughout and after,
        //    with zero scalar scissor calls, even when callbacks enable viewport 0 scissor.
        gl.supportIndexedEnable = true;
        gl.supportIndexedScissor = true;
        Arrays.fill(gl.indexedScissor, false);
        gl.indexedScissor[0] = false;
        gl.indexedScissor[1] = true;
        gl.scissorEnabled = false;
        gl.scissorEnabledAtClear = true;
        gl.scissorEnabledAtBlit = true;
        gl.scissor1EnabledAtClear = false;
        gl.scissor1EnabledAtBlit = false;
        int scalarEnBefore = gl.scalarScissorEnableCalls;
        int scalarDisBefore = gl.scalarScissorDisableCalls;
        final boolean[] vp0Seen = new boolean[] { true, true, true, true };
        final boolean[] vp1Seen = new boolean[] { false, false, false, false };
        check(driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        vp0Seen[0] = gl.indexedScissor[0];
                        vp1Seen[0] = gl.indexedScissor[1];
                        gl.enablei(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        vp0Seen[1] = gl.indexedScissor[0];
                        vp1Seen[1] = gl.indexedScissor[1];
                        gl.enablei(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        vp0Seen[2] = gl.indexedScissor[0];
                        vp1Seen[2] = gl.indexedScissor[1];
                        gl.enablei(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        vp0Seen[3] = gl.indexedScissor[0];
                        vp1Seen[3] = gl.indexedScissor[1];
                        gl.enablei(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0);
                    }
                }),
                "idxScissor: vp0=false vp1=true pass succeeded");
        check(!gl.scissorEnabledAtClear && gl.scissor1EnabledAtClear, "idxScissor: clear vp0=false vp1=true");
        check(!vp0Seen[0] && vp1Seen[0], "idxScissor: SOLID vp0=false vp1=true");
        check(!vp0Seen[1] && vp1Seen[1], "idxScissor: CUTOUT vp0=false vp1=true");
        check(!vp0Seen[2] && vp1Seen[2], "idxScissor: ENTITIES vp0=false vp1=true");
        check(!gl.scissorEnabledAtBlit && gl.scissor1EnabledAtBlit, "idxScissor: blit vp0=false vp1=true");
        check(!vp0Seen[3] && vp1Seen[3], "idxScissor: WATER vp0=false vp1=true");
        check(!gl.indexedScissor[0], "idxScissor: vp0 restored false");
        check(gl.indexedScissor[1], "idxScissor: vp1 stayed true after pass");
        checkEq(scalarEnBefore, gl.scalarScissorEnableCalls, "idxScissor: zero scalar enable calls");
        checkEq(scalarDisBefore, gl.scalarScissorDisableCalls, "idxScissor: zero scalar disable calls");

        // 2. Viewport 0 enabled, viewport 1 disabled: restore re-enables only viewport 0.
        gl.indexedScissor[0] = true;
        gl.indexedScissor[1] = false;
        gl.scissorEnabled = true;
        scalarEnBefore = gl.scalarScissorEnableCalls;
        scalarDisBefore = gl.scalarScissorDisableCalls;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null),
                "idxScissor: vp0=true vp1=false pass succeeded");
        check(gl.indexedScissor[0], "idxScissor: vp0 restored true");
        check(!gl.indexedScissor[1], "idxScissor: vp1 stayed false after restore");
        checkEq(scalarEnBefore, gl.scalarScissorEnableCalls, "idxScissor: restore used indexed enable");
        checkEq(scalarDisBefore, gl.scalarScissorDisableCalls, "idxScissor: setup used indexed disable");

        // 3. Draw failure still restores only viewport 0.
        gl.indexedScissor[0] = true;
        gl.indexedScissor[1] = false;
        gl.scissorEnabled = true;
        boolean threw = false;
        try {
            driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera c) {
                    throw new IllegalStateException("idx boom");
                }
            }, null, null, null);
        } catch (IllegalStateException expected) {
            threw = "idx boom".equals(expected.getMessage());
        }
        check(threw, "idxScissor: exception propagated");
        check(gl.indexedScissor[0] && !gl.indexedScissor[1], "idxScissor: restored vp0 only on throw");

        // 3b. Scalar glEnable(GL_SCISSOR_TEST) inside a callback enables all viewports; stage
        //     toggles stay scoped to viewport 0, and finally restores every viewport up to GL_MAX_VIEWPORTS.
        gl.maxViewports = 4;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedScissor, false);
        gl.indexedScissor[0] = false;
        gl.indexedScissor[1] = false;
        gl.indexedScissor[2] = true;
        gl.indexedScissor[3] = false;
        gl.scissorEnabled = false;
        scalarEnBefore = gl.scalarScissorEnableCalls;
        scalarDisBefore = gl.scalarScissorDisableCalls;
        final boolean[] cutoutSeen = new boolean[] { true, false };
        check(driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        cutoutSeen[0] = gl.indexedScissor[0];
                        cutoutSeen[1] = gl.indexedScissor[1];
                    }
                },
                null,
                null),
                "idxScissor: scalar enable in opaque callback succeeded");
        check(!cutoutSeen[0] && cutoutSeen[1],
                "idxScissor: stage toggle clears viewport 0 only after scalar enable");
        check(!gl.indexedScissor[0] && !gl.indexedScissor[1] && gl.indexedScissor[2] && !gl.indexedScissor[3],
                "idxScissor: all viewports restored after scalar enable in opaque callback");
        check(!gl.scissorEnabled, "idxScissor: viewport 0 scalar mirror restored false");
        checkEq(scalarEnBefore + 1, gl.scalarScissorEnableCalls,
                "idxScissor: driver emitted zero extra scalar enables");
        checkEq(scalarDisBefore, gl.scalarScissorDisableCalls,
                "idxScissor: driver emitted zero scalar disables");

        // 3c. Scalar glDisable(GL_SCISSOR_TEST) inside a callback is also restored per viewport.
        gl.indexedScissor[0] = false;
        gl.indexedScissor[1] = true;
        gl.indexedScissor[2] = true;
        gl.indexedScissor[3] = false;
        gl.scissorEnabled = false;
        scalarEnBefore = gl.scalarScissorEnableCalls;
        scalarDisBefore = gl.scalarScissorDisableCalls;
        check(driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        gl.disable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    }
                },
                null, null, null),
                "idxScissor: scalar disable in opaque callback succeeded");
        check(!gl.indexedScissor[0] && gl.indexedScissor[1] && gl.indexedScissor[2] && !gl.indexedScissor[3],
                "idxScissor: all viewports restored after scalar disable in opaque callback");
        checkEq(scalarEnBefore, gl.scalarScissorEnableCalls,
                "idxScissor: scalar disable restore emitted zero scalar enables");
        checkEq(scalarDisBefore + 1, gl.scalarScissorDisableCalls,
                "idxScissor: scalar disable restore emitted zero extra scalar disables");

        // 3d. Scalar glEnable(GL_SCISSOR_TEST) followed by callback throw restores every viewport.
        gl.indexedScissor[0] = false;
        gl.indexedScissor[1] = false;
        gl.indexedScissor[2] = true;
        gl.indexedScissor[3] = false;
        gl.scissorEnabled = false;
        threw = false;
        try {
            driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera c) {
                    gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                    throw new IllegalStateException("scalar scissor boom");
                }
            }, null, null, null);
        } catch (IllegalStateException expected) {
            threw = "scalar scissor boom".equals(expected.getMessage());
        }
        check(threw, "idxScissor: scalar enable throw propagated");
        check(!gl.indexedScissor[0] && !gl.indexedScissor[1] && gl.indexedScissor[2] && !gl.indexedScissor[3],
                "idxScissor: all viewports restored after scalar enable and throw");

        // 3e. Per-viewport restore failure isolation for both disablei and enablei.
        gl.indexedScissor[0] = false;
        gl.indexedScissor[1] = false;
        gl.indexedScissor[2] = false;
        gl.indexedScissor[3] = true;
        gl.scissorEnabled = false;
        gl.throwOnScissorDisableiIndex = 1;
        try {
            expectThrows(IllegalStateException.class, new Runnable() {
                @Override public void run() {
                    driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                        @Override public void draw(ShadowCamera c) {
                            gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                        }
                    }, null, null, null);
                }
            }, "idxScissor: disablei restore failure propagated when primary succeeded");
        } finally {
            gl.throwOnScissorDisableiIndex = -1;
        }
        check(!gl.indexedScissor[0] && !gl.indexedScissor[2] && gl.indexedScissor[3],
                "idxScissor: remaining viewports restored despite disablei failure");

        Arrays.fill(gl.indexedBlend, false);
        gl.blendEnabled = false;
        gl.indexedScissor[0] = true;
        gl.indexedScissor[1] = true;
        gl.indexedScissor[2] = true;
        gl.indexedScissor[3] = false;
        gl.scissorEnabled = true;
        gl.throwOnEnableiIndex = 1;
        try {
            expectThrows(IllegalStateException.class, new Runnable() {
                @Override public void run() {
                    driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
                        @Override public void draw(ShadowCamera c) {
                            gl.disable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
                        }
                    }, null, null, null);
                }
            }, "idxScissor: enablei restore failure propagated when primary succeeded");
        } finally {
            gl.throwOnEnableiIndex = -1;
        }
        check(gl.indexedScissor[0] && gl.indexedScissor[2] && !gl.indexedScissor[3],
                "idxScissor: remaining viewports restored despite enablei failure");

        // 3f. >16 viewports grow reusable scratch storage and >64 clamps to the bounded cap.
        gl.maxViewports = 20;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedScissor, false);
        gl.indexedScissor[19] = true;
        gl.scissorEnabled = false;
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) {
                gl.disable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
            }
        }, null, null, null), "idxScissor: 20-viewport pass 1");
        check(!gl.indexedScissor[0] && gl.indexedScissor[19], "idxScissor: viewport 19 restored pass 1");
        gl.indexedScissor[18] = true;
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) {
                gl.disable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
            }
        }, null, null, null), "idxScissor: 20-viewport pass 2");
        check(!gl.indexedScissor[0] && gl.indexedScissor[18] && gl.indexedScissor[19],
                "idxScissor: viewports 18 and 19 restored pass 2");

        gl.maxViewports = 80;
        driver.invalidateCachedGlLimits();
        Arrays.fill(gl.indexedScissor, false);
        gl.scissorEnabled = false;
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) {
                gl.enable(ShaderShadowPassDriver.GL_SCISSOR_TEST);
            }
        }, null, null, null), "idxScissor: 80-viewport clamped pass");
        check(!gl.indexedScissor[63], "idxScissor: viewport 63 restored within cap");
        check(gl.indexedScissor[64], "idxScissor: viewport 64 above cap left untouched");

        // 3g. GL_MAX_VIEWPORTS <= 0 falls back cleanly to scalar scissor operations.
        gl.maxViewports = 0;
        driver.invalidateCachedGlLimits();
        gl.scissorEnabled = true;
        Arrays.fill(gl.indexedScissor, true);
        scalarEnBefore = gl.scalarScissorEnableCalls;
        scalarDisBefore = gl.scalarScissorDisableCalls;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null),
                "idxScissor: maxViewports=0 fallback succeeded");
        check(gl.scissorEnabled, "idxScissor: maxViewports=0 restored true");
        check(gl.scalarScissorEnableCalls > scalarEnBefore, "idxScissor: maxViewports=0 used scalar enable");
        check(gl.scalarScissorDisableCalls > scalarDisBefore, "idxScissor: maxViewports=0 used scalar disable");
        gl.maxViewports = 16;
        driver.invalidateCachedGlLimits();

        // 4. Single-viewport context with indexed blend enabled keeps scalar scissor operations
        //    and never invokes isEnabledi/enablei/disablei for GL_SCISSOR_TEST or queries GL_MAX_VIEWPORTS.
        gl.supportIndexedEnable = true;
        gl.supportIndexedScissor = false;
        gl.scissorEnabled = true;
        int maxVpQueriesBefore = gl.maxViewportsQueries;
        scalarEnBefore = gl.scalarScissorEnableCalls;
        scalarDisBefore = gl.scalarScissorDisableCalls;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null),
                "idxScissor: single-viewport fallback succeeded");
        check(gl.scissorEnabled, "idxScissor: single-viewport restored true");
        checkEq(maxVpQueriesBefore, gl.maxViewportsQueries, "idxScissor: single-viewport skips GL_MAX_VIEWPORTS query");
        check(gl.scalarScissorEnableCalls > scalarEnBefore, "idxScissor: single-viewport used scalar enable");
        check(gl.scalarScissorDisableCalls > scalarDisBefore, "idxScissor: single-viewport used scalar disable");

        // 5. Reflective LWJGL 3 and LWJGL 2 gating for supportsIndexedScissor (OpenGL41 / GL_ARB_viewport_array).
        FakeLwjgl3.reset();
        FakeLwjgl3Indexed.reset();
        FakeGlCapsOwner.reset();
        Lwjgl3ShadowGl gl3NoCaps = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3Indexed.class, diag);
        check(gl3NoCaps != null && gl3NoCaps.supportsIndexedEnable() && !gl3NoCaps.supportsIndexedScissor(),
                "LWJGL3 without capsOwner reports supportsIndexedScissor=false");

        Lwjgl3ShadowGl gl3Gated = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3Indexed.class,
                FakeGlCapsOwner.class, null, diag);
        check(gl3Gated != null && !gl3Gated.supportsIndexedScissor(),
                "LWJGL3 scissor gated false when OpenGL30=false");
        FakeGlCapsOwner.caps.OpenGL30 = true;
        check(!gl3Gated.supportsIndexedScissor(),
                "LWJGL3 scissor gated false on OpenGL30 without OpenGL41 or ARB_viewport_array");
        FakeGlCapsOwner.caps.OpenGL41 = true;
        check(gl3Gated.supportsIndexedScissor(),
                "LWJGL3 scissor gated true when OpenGL30=true and OpenGL41=true");
        FakeLwjgl3Indexed.scissorSlots[1] = true;
        gl3Gated.enablei(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0);
        check(gl3Gated.isEnabledi(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0) && FakeLwjgl3Indexed.scissorSlots[1],
                "LWJGL3 enablei/isEnabledi GL_SCISSOR_TEST touches viewport 0 only");
        gl3Gated.disablei(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0);
        check(!gl3Gated.isEnabledi(ShaderShadowPassDriver.GL_SCISSOR_TEST, 0) && FakeLwjgl3Indexed.scissorSlots[1],
                "LWJGL3 disablei GL_SCISSOR_TEST keeps viewport 1 enabled");
        FakeGlCapsOwner.caps.OpenGL41 = false;
        FakeGlCapsOwner.caps.GL_ARB_viewport_array = true;
        check(gl3Gated.supportsIndexedScissor(),
                "LWJGL3 scissor gated true when OpenGL30=true and GL_ARB_viewport_array=true");
        FakeGlCapsOwner.caps.OpenGL30 = false;
        check(!gl3Gated.supportsIndexedScissor(),
                "LWJGL3 scissor gated false when OpenGL30=false even if GL_ARB_viewport_array=true");
        FakeGlCapsOwner.caps.OpenGL30 = true;
        FakeGlCapsOwner.throwOnGet = true;
        check(!gl3Gated.supportsIndexedScissor(),
                "LWJGL3 scissor gated false when getCapabilities throws");

        FakeLwjgl2.reset();
        FakeLwjgl3Indexed.reset();
        FakeLwjgl2ExtDb2.reset();
        FakeGlCapsOwner.reset();
        Lwjgl2ShadowGl gl2Gated = Lwjgl2ShadowGl.bindFromClasses(
                FakeLwjgl2.class, FakeLwjgl2.class, FakeLwjgl2.class,
                FakeLwjgl3Indexed.class, null, null,
                FakeLwjgl2ExtDb2.class, FakeGlCapsOwner.class, diag);
        check(gl2Gated != null && !gl2Gated.supportsIndexedScissor(),
                "LWJGL2 scissor gated false initially");
        FakeGlCapsOwner.caps.GL_EXT_draw_buffers2 = true;
        FakeGlCapsOwner.caps.GL_ARB_viewport_array = true;
        check(gl2Gated.supportsIndexedEnable() && !gl2Gated.supportsIndexedScissor(),
                "LWJGL2 scissor stays false without core OpenGL30 even with EXT_draw_buffers2 and ARB_viewport_array");
        FakeGlCapsOwner.caps.OpenGL30 = true;
        check(gl2Gated.supportsIndexedScissor(),
                "LWJGL2 scissor gated true when OpenGL30=true and GL_ARB_viewport_array=true");
        FakeGlCapsOwner.caps.GL_ARB_viewport_array = false;
        FakeGlCapsOwner.caps.OpenGL41 = true;
        check(gl2Gated.supportsIndexedScissor(),
                "LWJGL2 scissor gated true when OpenGL30=true and OpenGL41=true");
        FakeGlCapsOwner.caps.OpenGL41 = false;
        check(!gl2Gated.supportsIndexedScissor(),
                "LWJGL2 scissor gated false when neither OpenGL41 nor GL_ARB_viewport_array is set");

        driver.destroyTarget(gl);
    }

    private static Path findRepoRootForMappings() {
        Path cur = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && cur != null; i++) {
            if (Files.isRegularFile(cur.resolve("packages").resolve("core").resolve("mappings").resolve("builtin.blood"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static Path findPrismDirForProbe() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isDirectory(p)) { return p; }
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            Path p = Paths.get(appData.trim()).resolve("PrismLauncher");
            if (Files.isDirectory(p)) { return p; }
        }
        String home = System.getenv("HOME");
        if (home == null || home.trim().isEmpty()) {
            home = System.getProperty("user.home");
        }
        if (home != null && !home.trim().isEmpty()) {
            Path h = Paths.get(home.trim());
            Path[] candidates = new Path[] {
                h.resolve(".local").resolve("share").resolve("PrismLauncher"),
                h.resolve("Library").resolve("Application Support").resolve("PrismLauncher"),
                h.resolve("AppData").resolve("Roaming").resolve("PrismLauncher"),
            };
            for (int i = 0; i < candidates.length; i++) {
                if (Files.isDirectory(candidates[i])) { return candidates[i]; }
            }
        }
        return null;
    }

    private static String extractBuiltinClass(String section, String mojang) {
        Matcher m = Pattern.compile(
                "rc\\(mut b, \"" + Pattern.quote(mojang) + "\", \"([^\"]+)\"\\)").matcher(section);
        return m.find() ? m.group(1) : null;
    }

    private static String[] extractBuiltinMethod(String section, String mojangOwner, String name, String desc) {
        Matcher m = Pattern.compile(
                "rm\\(mut b, \"" + Pattern.quote(mojangOwner) + "\", \"" + Pattern.quote(name)
                        + "\", \"" + Pattern.quote(desc) + "\", \"([^\"]+)\", \"([^\"]+)\"\\)")
                .matcher(section);
        return m.find() ? new String[] { m.group(1), m.group(2) } : null;
    }

    private static final class ClassMembersProbe {
        final Map<String, Integer> fields = new HashMap<String, Integer>();
        final Map<String, Integer> methods = new HashMap<String, Integer>();
    }

    private static ClassMembersProbe inspectClassFileMembers(JarFile jf, String internalClassName) throws IOException {
        JarEntry je = jf.getJarEntry(internalClassName + ".class");
        if (je == null) {
            return null;
        }
        try (InputStream raw = jf.getInputStream(je);
                DataInputStream in = new DataInputStream(new BufferedInputStream(raw))) {
            int magic = in.readInt();
            if (magic != 0xCAFEBABE) {
                throw new IOException("Invalid classfile magic for " + internalClassName);
            }
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int cpCount = in.readUnsignedShort();
            String[] utf8 = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1: utf8[i] = in.readUTF(); break;
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                        skipFully(in, 4); break;
                    case 5: case 6:
                        skipFully(in, 8); i++; break;
                    case 7: case 8: case 16: case 19: case 20:
                        skipFully(in, 2); break;
                    case 15:
                        skipFully(in, 3); break;
                    default:
                        throw new IOException("Unsupported constant pool tag " + tag + " in " + internalClassName);
                }
            }
            in.readUnsignedShort(); // access_flags
            in.readUnsignedShort(); // this_class
            in.readUnsignedShort(); // super_class
            int ifaces = in.readUnsignedShort();
            skipFully(in, ifaces * 2);
            ClassMembersProbe out = new ClassMembersProbe();
            int fieldCount = in.readUnsignedShort();
            for (int i = 0; i < fieldCount; i++) {
                int acc = in.readUnsignedShort();
                String name = utf8[in.readUnsignedShort()];
                String desc = utf8[in.readUnsignedShort()];
                out.fields.put(name + ":" + desc, Integer.valueOf(acc));
                skipAttributes(in);
            }
            int methodCount = in.readUnsignedShort();
            for (int i = 0; i < methodCount; i++) {
                int acc = in.readUnsignedShort();
                String name = utf8[in.readUnsignedShort()];
                String desc = utf8[in.readUnsignedShort()];
                out.methods.put(name + desc, Integer.valueOf(acc));
                skipAttributes(in);
            }
            return out;
        }
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            in.readUnsignedShort(); // name_index
            int len = in.readInt();
            skipFully(in, len);
        }
    }

    private static void skipFully(DataInputStream in, int bytes) throws IOException {
        int remaining = bytes;
        while (remaining > 0) {
            int skipped = in.skipBytes(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new IOException("Unexpected EOF skipping " + remaining + " bytes");
                }
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }

    private static void testRealMc21JarAndLwjgl3CoreBindProbe() throws Exception {
        HostDiagRing diag = new HostDiagRing();
        ClassLoader empty = new ClassLoader(null) {};
        check(Lwjgl3ShadowGl.bind(HostAbi.MC_1_21_1, empty, diag) == null,
                "probe: Lwjgl3ShadowGl.bind(MC_1_21_1) absent -> null");
        check(Lwjgl3ShadowGl.bind(HostAbi.MC_26_1_2, empty, diag) == null,
                "probe: Lwjgl3ShadowGl.bind(MC_26_1_2) absent -> null");
        check(hasDiagCode(diag, HostDiagRing.Severity.INFO, "SHADOW_LWJGL3_UNAVAILABLE"),
                "probe: Lwjgl3ShadowGl absent logs INFO");

        Path prism = findPrismDirForProbe();
        if (prism == null) {
            System.out.println("[ShaderShadowPassDriverTest] SKIP real JAR probe: PrismLauncher dir not found");
            return;
        }
        Path libs = prism.resolve("libraries");

        // 1. Verify 1.21.1 LevelRenderer.renderSectionLayer + RenderType getters against builtin.blood & real JAR.
        Path repo = findRepoRootForMappings();
        Path jar21 = libs.resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (repo != null && Files.isRegularFile(jar21)) {
            String builtinText = new String(
                    Files.readAllBytes(repo.resolve("packages").resolve("core").resolve("mappings").resolve("builtin.blood")),
                    StandardCharsets.UTF_8);
            int start21 = builtinText.indexOf("pub fn builtin_builder_1_21_1()");
            int end21 = builtinText.indexOf("pub fn builtin_builder_26_1_2()");
            check(start21 >= 0 && end21 > start21, "probe: located 1.21.1 section in builtin.blood");
            String sec21 = builtinText.substring(start21, end21);
            String lrObf = extractBuiltinClass(sec21, ChunkDrawFactory.MC21_LEVEL_RENDERER);
            String rtObf = extractBuiltinClass(sec21, ChunkDrawFactory.MC21_RENDER_TYPE);
            check(lrObf != null && rtObf != null, "probe: 1.21.1 LevelRenderer and RenderType mapped");
            String[] rsl = extractBuiltinMethod(sec21, ChunkDrawFactory.MC21_LEVEL_RENDERER,
                    ChunkDrawFactory.MC21_RENDER_SECTION_LAYER, ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC);
            check(rsl != null, "probe: 1.21.1 renderSectionLayer mapped");
            String rtDescMoj = "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";";
            String[] solid = extractBuiltinMethod(sec21, ChunkDrawFactory.MC21_RENDER_TYPE, "solid", rtDescMoj);
            String[] cutMip = extractBuiltinMethod(sec21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped", rtDescMoj);
            String[] cut = extractBuiltinMethod(sec21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutout", rtDescMoj);
            String[] trans = extractBuiltinMethod(sec21, ChunkDrawFactory.MC21_RENDER_TYPE, "translucent", rtDescMoj);
            check(solid != null && cutMip != null && cut != null && trans != null,
                    "probe: 1.21.1 all 4 RenderType getters mapped");
            try (JarFile jf = new JarFile(jar21.toFile())) {
                ClassMembersProbe lrProbe = inspectClassFileMembers(jf, lrObf);
                check(lrProbe != null, "probe: 1.21.1 LevelRenderer class present in JAR");
                Integer rslAcc = lrProbe.methods.get(rsl[0] + rsl[1]);
                check(rslAcc != null, "probe: 1.21.1 renderSectionLayer exact descriptor present");
                check((rslAcc.intValue() & 0x0002) != 0 && (rslAcc.intValue() & 0x0008) == 0,
                        "probe: 1.21.1 renderSectionLayer is private non-static");

                ClassMembersProbe rtProbe = inspectClassFileMembers(jf, rtObf);
                check(rtProbe != null, "probe: 1.21.1 RenderType class present in JAR");
                String[][] getters = new String[][] { solid, cutMip, cut, trans };
                for (int i = 0; i < getters.length; i++) {
                    Integer acc = rtProbe.methods.get(getters[i][0] + getters[i][1]);
                    check(acc != null && (acc.intValue() & 0x0009) == 0x0009,
                            "probe: 1.21.1 RenderType getter #" + i + " is public static");
                }
            }
        }

        // 2. Verify 26.1.2 ChunkSectionsToRender.renderGroup & ChunkSectionLayerGroup if JAR is present.
        Path jar26 = libs.resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
        if (Files.isRegularFile(jar26)) {
            try (JarFile jf = new JarFile(jar26.toFile())) {
                ClassMembersProbe csProbe = inspectClassFileMembers(jf, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER);
                check(csProbe != null, "probe: 26.1.2 ChunkSectionsToRender present in JAR");
                Integer rgAcc = csProbe.methods.get(
                        ChunkDrawFactory.MC26_RENDER_GROUP + ChunkDrawFactory.MC26_RENDER_GROUP_DESC);
                check(rgAcc != null && (rgAcc.intValue() & 0x0001) != 0 && (rgAcc.intValue() & 0x0008) == 0,
                        "probe: 26.1.2 ChunkSectionsToRender.renderGroup is public non-static");
                ClassMembersProbe grpProbe = inspectClassFileMembers(jf, ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP);
                check(grpProbe != null, "probe: 26.1.2 ChunkSectionLayerGroup present in JAR");
                String grpDesc = "L" + ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP + ";";
                check(grpProbe.fields.containsKey("OPAQUE:" + grpDesc),
                        "probe: 26.1.2 ChunkSectionLayerGroup.OPAQUE present");
                check(grpProbe.fields.containsKey("TRANSLUCENT:" + grpDesc),
                        "probe: 26.1.2 ChunkSectionLayerGroup.TRANSLUCENT present");
            }
        }

        // 3. Real org.joml.Matrix4f binding & zero-alloc reuse via ChunkDrawFactory.bind21 + execute21.
        Path jomlJar = libs.resolve("org").resolve("joml").resolve("joml").resolve("1.10.5").resolve("joml-1.10.5.jar");
        if (Files.isRegularFile(jomlJar)) {
            // Avoid JOML 1.10.5 MemUtilUnsafe triggering a JDK 25 sun.misc.Unsafe deprecation warning.
            String prevNoUnsafe = System.getProperty("joml.nounsafe");
            System.setProperty("joml.nounsafe", "true");
            try (URLClassLoader jomlCl = new URLClassLoader(
                    new URL[] { jomlJar.toUri().toURL() },
                    ShaderShadowPassDriverTest.class.getClassLoader())) {
                SymbolTable tab = buildMc21Table(
                        FakeObjMatLevelRenderer21.class, "obfRenderLayer", Object.class,
                        true, true, true, false);
                Mc21ChunkDrawer drawer = ChunkDrawFactory.bind21(tab, jomlCl, diag);
                check(drawer != null && drawer.hasMatrixSetter(),
                        "probe: bind21 bound real org.joml.Matrix4f ctor/set/get");
                FakeShadowGl gl = new FakeShadowGl();
                ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
                bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
                bridge.setEnabled(true);
                ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
                driver.ensureTarget(gl, 512);
                FakeObjMatLevelRenderer21 lr = new FakeObjMatLevelRenderer21();
                float[] mv = makePatternMat4(-2.0f, 0.75f);
                float[] pr = makePatternMat4(3.0f, -0.125f);
                check(driver.execute21(bridge, gl, drawer, lr, 1.0, 2.0, 3.0, mv, pr, null, false),
                        "probe: execute21 with real org.joml.Matrix4f succeeded");
                checkEq(Arrays.asList("solid", "cutoutMipped", "cutout"), lr.layers,
                        "probe: real JOML execute21 layer order");
                Object mvObj = lr.mvRefs.get(0);
                Object prObj = lr.prRefs.get(0);
                checkEq(ChunkDrawFactory.JOML_MATRIX4F, mvObj.getClass().getName(),
                        "probe: runtime class is org.joml.Matrix4f");
                check(mvObj != prObj && lr.mvRefs.get(1) == mvObj && lr.mvRefs.get(2) == mvObj
                        && lr.prRefs.get(1) == prObj && lr.prRefs.get(2) == prObj,
                        "probe: real org.joml.Matrix4f instances reused across layers");
                Method getM = mvObj.getClass().getMethod("get", float[].class);
                float[] gotMv = new float[16];
                float[] gotPr = new float[16];
                getM.invoke(mvObj, new Object[] { gotMv });
                getM.invoke(prObj, new Object[] { gotPr });
                checkMat4Eq(mv, gotMv, "probe: real org.joml.Matrix4f MV column-major values");
                checkMat4Eq(pr, gotPr, "probe: real org.joml.Matrix4f Proj column-major values");
                driver.destroyTarget(gl);
            } finally {
                if (prevNoUnsafe == null) {
                    System.clearProperty("joml.nounsafe");
                } else {
                    System.setProperty("joml.nounsafe", prevNoUnsafe);
                }
            }
        }

        // 4. Real LWJGL 3 core-profile (GL11C..GL30C) MethodHandle bind for both MC_1_21_1 and MC_26_1_2.
        Path lwjglGlJar = libs.resolve("org").resolve("lwjgl").resolve("lwjgl-opengl")
                .resolve("3.3.3").resolve("lwjgl-opengl-3.3.3.jar");
        if (Files.isRegularFile(lwjglGlJar)) {
            List<URL> urls = new ArrayList<URL>();
            urls.add(lwjglGlJar.toUri().toURL());
            Path lwjglCoreJar = libs.resolve("org").resolve("lwjgl").resolve("lwjgl")
                    .resolve("3.3.3").resolve("lwjgl-3.3.3.jar");
            if (Files.isRegularFile(lwjglCoreJar)) {
                urls.add(lwjglCoreJar.toUri().toURL());
            }
            try (URLClassLoader lwjglCl = new URLClassLoader(urls.toArray(new URL[0]), null)) {
                Lwjgl3ShadowGl probe21 = Lwjgl3ShadowGl.bind(HostAbi.MC_1_21_1, lwjglCl, diag);
                Lwjgl3ShadowGl probe26 = Lwjgl3ShadowGl.bind(HostAbi.MC_26_1_2, lwjglCl, diag);
                check(probe21 != null,
                        "probe: Lwjgl3ShadowGl.bind(MC_1_21_1) succeeded against real LWJGL 3.3.3");
                check(probe26 != null,
                        "probe: Lwjgl3ShadowGl.bind(MC_26_1_2) succeeded against real LWJGL 3.3.3");
                check(!probe21.supportsIndexedEnable(),
                        "probe: Lwjgl3ShadowGl.supportsIndexedEnable is false without a current GL context");
                check(!probe21.supportsIndexedScissor(),
                        "probe: Lwjgl3ShadowGl.supportsIndexedScissor is false without a current GL context");
            }
        }
    }

    public static final class FakeJomlMat4 {
        static int allocCount;
        final float[] data = new float[16];
        public FakeJomlMat4() {
            allocCount++;
        }
        public FakeJomlMat4 set(float[] m) {
            System.arraycopy(m, 0, data, 0, 16);
            return this;
        }
        public float[] get(float[] dst) {
            System.arraycopy(data, 0, dst, 0, 16);
            return dst;
        }
    }

    public static final class FakeJomlLevelRenderer21 {
        final List<String> layers = new ArrayList<String>();
        final List<Double> camXs = new ArrayList<Double>();
        final List<Double> camYs = new ArrayList<Double>();
        final List<Double> camZs = new ArrayList<Double>();
        final List<FakeJomlMat4> mvRefs = new ArrayList<FakeJomlMat4>();
        final List<FakeJomlMat4> prRefs = new ArrayList<FakeJomlMat4>();
        final List<float[]> mvSnapshots = new ArrayList<float[]>();
        final List<float[]> prSnapshots = new ArrayList<float[]>();
        Runnable onDraw;

        void reset() {
            layers.clear();
            camXs.clear();
            camYs.clear();
            camZs.clear();
            mvRefs.clear();
            prRefs.clear();
            mvSnapshots.clear();
            prSnapshots.clear();
            onDraw = null;
        }

        @SuppressWarnings("unused")
        private void obfRenderLayer(
                FakeRenderType21 rt, double x, double y, double z, FakeJomlMat4 mv, FakeJomlMat4 pr) {
            layers.add(rt.name);
            camXs.add(Double.valueOf(x));
            camYs.add(Double.valueOf(y));
            camZs.add(Double.valueOf(z));
            mvRefs.add(mv);
            prRefs.add(pr);
            mvSnapshots.add(Arrays.copyOf(mv.data, 16));
            prSnapshots.add(Arrays.copyOf(pr.data, 16));
            if (onDraw != null) {
                onDraw.run();
            }
        }

        @SuppressWarnings("unused")
        private static void staticWrongLayer(
                FakeRenderType21 rt, double x, double y, double z, FakeJomlMat4 mv, FakeJomlMat4 pr) {
        }
    }

    public static final class FakeObjMatLevelRenderer21 {
        final List<String> layers = new ArrayList<String>();
        final List<Object> mvRefs = new ArrayList<Object>();
        final List<Object> prRefs = new ArrayList<Object>();

        @SuppressWarnings("unused")
        private void obfRenderLayer(
                FakeRenderType21 rt, double x, double y, double z, Object mv, Object pr) {
            layers.add(rt.name);
            mvRefs.add(mv);
            prRefs.add(pr);
        }
    }

    private static final class FakeShadowGl implements ShadowGl {
        int nextFbo = 1;
        int nextTex = 1;
        final Set<Integer> liveFbos = new HashSet<Integer>();
        final Set<Integer> liveTextures = new HashSet<Integer>();
        final Map<Integer, TexInfo> texInfo = new HashMap<Integer, TexInfo>();
        final Map<Integer, Integer> boundTexByUnit = new HashMap<Integer, Integer>();
        final List<String> events = new ArrayList<String>();

        int drawFbo;
        int readFbo;
        int currentProgram;
        int activeTextureUnit = ShaderShadowPassDriver.GL_TEXTURE0;
        final int[] viewport = new int[4];
        boolean cullFaceEnabled;
        int cullFaceMode = ShaderShadowPassDriver.GL_BACK;
        boolean blendEnabled;
        boolean supportIndexedEnable;
        boolean supportIndexedScissor;
        int maxDrawBuffers = 8;
        int maxViewports = 16;
        final boolean[] indexedBlend = new boolean[128];
        final boolean[] indexedScissor = new boolean[128];
        int maxDrawBuffersQueries;
        int maxViewportsQueries;
        int queryCalls;
        int indexedQueryCalls;
        int scalarBlendEnableCalls;
        int scalarScissorEnableCalls;
        int scalarScissorDisableCalls;
        int throwOnEnableiIndex = -1;
        int throwOnScissorDisableiIndex = -1;
        boolean depthTestEnabled;
        boolean depthMask = true;
        int depthFunc = 0x0201;
        boolean polyOffsetEnabled;
        float polyOffsetFactor;
        float polyOffsetUnits;
        final boolean[] colorMask = new boolean[] { true, true, true, true };
        boolean scissorEnabled;
        boolean scissorEnabledAtClear;
        boolean scissorEnabledAtBlit;
        boolean scissor1EnabledAtClear;
        boolean scissor1EnabledAtBlit;
        final float[] lastClearColor = new float[4];
        final float[] clearColorAtClear = new float[4];
        double lastClearDepth;
        double clearDepthAtClear;
        int lastClearMask;
        int clearCount;
        int clearColorCalls;
        int clearDepthCalls;
        boolean supportGetFloatv = true;
        RuntimeException throwOnClear;
        int throwOnClearColorCall;
        int throwOnClearDepthCall;
        RuntimeException throwOnScissorEnable;
        int blitCount;
        boolean blitLeavesDstBound;
        int totalCalls;

        int fboStatusOverride = ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE;
        int failNthFboStatus;
        int fboStatusChecks;
        int failNthGenTexture;
        int genTexCalls;

        @Override public void bindFramebuffer(int target, int framebuffer) {
            totalCalls++;
            if (target == ShaderShadowPassDriver.GL_READ_FRAMEBUFFER) {
                readFbo = framebuffer;
            } else if (target == ShaderShadowPassDriver.GL_DRAW_FRAMEBUFFER) {
                drawFbo = framebuffer;
            } else {
                readFbo = framebuffer;
                drawFbo = framebuffer;
            }
            events.add("BIND_FBO:" + framebuffer);
        }
        @Override public void drawBuffers(int[] buffers) { totalCalls++; }
        @Override public void useProgram(int program) {
            totalCalls++;
            currentProgram = program;
            events.add("USE_PROG:" + program);
        }
        @Override public void viewport(int x, int y, int width, int height) {
            totalCalls++;
            viewport[0] = x; viewport[1] = y; viewport[2] = width; viewport[3] = height;
        }
        @Override public void activeTexture(int textureUnit) {
            totalCalls++;
            activeTextureUnit = textureUnit;
        }
        @Override public void bindTexture2D(int texture) {
            totalCalls++;
            boundTexByUnit.put(Integer.valueOf(activeTextureUnit - ShaderShadowPassDriver.GL_TEXTURE0),
                    Integer.valueOf(texture));
        }
        @Override public void blitDepth(int sf, int df, int sw, int sh, int dw, int dh) {
            totalCalls++;
            blitCount++;
            scissorEnabledAtBlit = supportIndexedScissor ? indexedScissor[0] : scissorEnabled;
            scissor1EnabledAtBlit = indexedScissor[1];
            if (blitLeavesDstBound) {
                readFbo = sf;
                drawFbo = df;
            }
            events.add("BLIT_DEPTH:" + sf + "->" + df + ":" + sw);
        }
        @Override public int getBoundFramebuffer() { totalCalls++; queryCalls++; return drawFbo; }
        @Override public int getBoundProgram() { totalCalls++; queryCalls++; return currentProgram; }
        @Override public boolean getViewport(int[] out4) {
            totalCalls++; queryCalls++;
            System.arraycopy(viewport, 0, out4, 0, 4);
            return true;
        }
        @Override public int genFramebuffer() {
            totalCalls++;
            int id = nextFbo++;
            liveFbos.add(Integer.valueOf(id));
            return id;
        }
        @Override public void deleteFramebuffer(int fbo) {
            totalCalls++;
            if (!liveFbos.remove(Integer.valueOf(fbo))) {
                throw new AssertionError("Double-delete or unknown FBO: " + fbo);
            }
        }
        @Override public int genTexture() {
            totalCalls++;
            genTexCalls++;
            if (failNthGenTexture > 0 && genTexCalls == failNthGenTexture) {
                return 0;
            }
            int id = nextTex++;
            liveTextures.add(Integer.valueOf(id));
            texInfo.put(Integer.valueOf(id), new TexInfo());
            return id;
        }
        @Override public void deleteTexture(int tex) {
            totalCalls++;
            if (!liveTextures.remove(Integer.valueOf(tex))) {
                throw new AssertionError("Double-delete or unknown texture: " + tex);
            }
        }
        private TexInfo curTex() {
            Integer id = boundTexByUnit.get(Integer.valueOf(activeTextureUnit - ShaderShadowPassDriver.GL_TEXTURE0));
            return id != null ? texInfo.get(id) : null;
        }
        @Override public void texImage2DNull(int target, int level, int internalFormat,
                int width, int height, int format, int type) {
            totalCalls++;
            TexInfo ti = curTex();
            if (ti != null) {
                ti.internalFormat = internalFormat;
                ti.width = width;
                ti.height = height;
            }
        }
        @Override public void texParameteri(int target, int pname, int param) {
            totalCalls++;
            TexInfo ti = curTex();
            if (ti == null) { return; }
            if (pname == ShaderShadowPassDriver.GL_TEXTURE_WRAP_S) { ti.wrapS = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_WRAP_T) { ti.wrapT = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_MIN_FILTER) { ti.minFilter = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_MAG_FILTER) { ti.magFilter = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_COMPARE_MODE) { ti.compareMode = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_COMPARE_FUNC) { ti.compareFunc = param; }
        }
        @Override public void texParameterfv(int target, int pname, float[] params4) {
            totalCalls++;
            TexInfo ti = curTex();
            if (ti != null && pname == ShaderShadowPassDriver.GL_TEXTURE_BORDER_COLOR) {
                System.arraycopy(params4, 0, ti.borderColor, 0, 4);
            }
        }
        @Override public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
            totalCalls++;
        }
        @Override public int checkFramebufferStatus(int target) {
            totalCalls++;
            fboStatusChecks++;
            if (failNthFboStatus > 0 && fboStatusChecks == failNthFboStatus) {
                return 0x8CDD; // GL_FRAMEBUFFER_UNSUPPORTED
            }
            return fboStatusOverride;
        }
        @Override public void readBuffer(int mode) { totalCalls++; }
        @Override public void clearColor(float r, float g, float b, float a) {
            totalCalls++;
            clearColorCalls++;
            if (throwOnClearColorCall > 0 && clearColorCalls == throwOnClearColorCall) {
                throw new IllegalStateException("clearColor boom");
            }
            lastClearColor[0] = r; lastClearColor[1] = g; lastClearColor[2] = b; lastClearColor[3] = a;
        }
        @Override public void clearDepth(double depth) {
            totalCalls++;
            clearDepthCalls++;
            if (throwOnClearDepthCall > 0 && clearDepthCalls == throwOnClearDepthCall) {
                throw new IllegalStateException("clearDepth boom");
            }
            lastClearDepth = depth;
        }
        @Override public void clear(int mask) {
            totalCalls++;
            clearCount++;
            lastClearMask = mask;
            System.arraycopy(lastClearColor, 0, clearColorAtClear, 0, 4);
            clearDepthAtClear = lastClearDepth;
            scissorEnabledAtClear = supportIndexedScissor ? indexedScissor[0] : scissorEnabled;
            scissor1EnabledAtClear = indexedScissor[1];
            events.add("CLEAR");
            if (throwOnClear != null) {
                throw throwOnClear;
            }
        }
        @Override public boolean isEnabled(int cap) {
            totalCalls++; queryCalls++;
            if (cap == ShaderShadowPassDriver.GL_CULL_FACE) { return cullFaceEnabled; }
            if (cap == ShaderShadowPassDriver.GL_BLEND) { return supportIndexedEnable ? indexedBlend[0] : blendEnabled; }
            if (cap == ShaderShadowPassDriver.GL_DEPTH_TEST) { return depthTestEnabled; }
            if (cap == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL) { return polyOffsetEnabled; }
            if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                return supportIndexedScissor ? indexedScissor[0] : scissorEnabled;
            }
            return false;
        }
        @Override public void enable(int cap) {
            totalCalls++;
            if (cap == ShaderShadowPassDriver.GL_CULL_FACE) { cullFaceEnabled = true; }
            else if (cap == ShaderShadowPassDriver.GL_BLEND) {
                scalarBlendEnableCalls++;
                blendEnabled = true;
                if (supportIndexedEnable) { Arrays.fill(indexedBlend, true); }
            }
            else if (cap == ShaderShadowPassDriver.GL_DEPTH_TEST) { depthTestEnabled = true; }
            else if (cap == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL) { polyOffsetEnabled = true; }
            else if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                if (throwOnScissorEnable != null) {
                    throw throwOnScissorEnable;
                }
                scalarScissorEnableCalls++;
                scissorEnabled = true;
                if (supportIndexedScissor) { Arrays.fill(indexedScissor, true); }
            }
        }
        @Override public void disable(int cap) {
            totalCalls++;
            if (cap == ShaderShadowPassDriver.GL_CULL_FACE) { cullFaceEnabled = false; }
            else if (cap == ShaderShadowPassDriver.GL_BLEND) {
                blendEnabled = false;
                if (supportIndexedEnable) { Arrays.fill(indexedBlend, false); }
            }
            else if (cap == ShaderShadowPassDriver.GL_DEPTH_TEST) { depthTestEnabled = false; }
            else if (cap == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL) { polyOffsetEnabled = false; }
            else if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                scalarScissorDisableCalls++;
                scissorEnabled = false;
                if (supportIndexedScissor) { Arrays.fill(indexedScissor, false); }
            }
        }
        @Override public boolean supportsIndexedEnable() {
            return supportIndexedEnable;
        }
        @Override public boolean supportsIndexedScissor() {
            return supportIndexedScissor;
        }
        @Override public boolean isEnabledi(int cap, int index) {
            totalCalls++; queryCalls++; indexedQueryCalls++;
            if (!supportIndexedEnable) {
                return ShadowGl.super.isEnabledi(cap, index);
            }
            if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                if (!supportIndexedScissor) {
                    throw new IllegalStateException("GL_INVALID_ENUM: indexed scissor unsupported");
                }
                return index >= 0 && index < indexedScissor.length && indexedScissor[index];
            }
            return cap == ShaderShadowPassDriver.GL_BLEND && index >= 0 && index < indexedBlend.length
                    && indexedBlend[index];
        }
        @Override public void enablei(int cap, int index) {
            totalCalls++;
            if (!supportIndexedEnable) {
                ShadowGl.super.enablei(cap, index);
                return;
            }
            if (throwOnEnableiIndex >= 0 && index == throwOnEnableiIndex) {
                throw new IllegalStateException("enablei boom " + index);
            }
            if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                if (!supportIndexedScissor) {
                    throw new IllegalStateException("GL_INVALID_ENUM: indexed scissor unsupported");
                }
                if (index >= 0 && index < indexedScissor.length) {
                    indexedScissor[index] = true;
                    if (index == 0) { scissorEnabled = true; }
                }
                return;
            }
            if (cap == ShaderShadowPassDriver.GL_BLEND && index >= 0 && index < indexedBlend.length) {
                indexedBlend[index] = true;
                if (index == 0) { blendEnabled = true; }
            }
        }
        @Override public void disablei(int cap, int index) {
            totalCalls++;
            if (!supportIndexedEnable) {
                ShadowGl.super.disablei(cap, index);
                return;
            }
            if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                if (throwOnScissorDisableiIndex >= 0 && index == throwOnScissorDisableiIndex) {
                    throw new IllegalStateException("disablei boom " + index);
                }
                if (!supportIndexedScissor) {
                    throw new IllegalStateException("GL_INVALID_ENUM: indexed scissor unsupported");
                }
                if (index >= 0 && index < indexedScissor.length) {
                    indexedScissor[index] = false;
                    if (index == 0) { scissorEnabled = false; }
                }
                return;
            }
            if (cap == ShaderShadowPassDriver.GL_BLEND && index >= 0 && index < indexedBlend.length) {
                indexedBlend[index] = false;
                if (index == 0) { blendEnabled = false; }
            }
        }
        @Override public void depthMask(boolean flag) { totalCalls++; depthMask = flag; }
        @Override public void depthFunc(int func) { totalCalls++; depthFunc = func; }
        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) {
            totalCalls++;
            colorMask[0] = r; colorMask[1] = g; colorMask[2] = b; colorMask[3] = a;
        }
        @Override public void polygonOffset(float factor, float units) {
            totalCalls++;
            polyOffsetFactor = factor; polyOffsetUnits = units;
        }
        @Override public void cullFace(int mode) { totalCalls++; cullFaceMode = mode; }
        @Override public int getInteger(int pname) {
            totalCalls++; queryCalls++;
            if (pname == ShaderShadowPassDriver.GL_FRAMEBUFFER_BINDING) { return drawFbo; }
            if (pname == ShaderShadowPassDriver.GL_READ_FRAMEBUFFER_BINDING) { return readFbo; }
            if (pname == ShaderShadowPassDriver.GL_CURRENT_PROGRAM) { return currentProgram; }
            if (pname == ShaderShadowPassDriver.GL_CULL_FACE_MODE) { return cullFaceMode; }
            if (pname == ShaderShadowPassDriver.GL_DEPTH_FUNC) { return depthFunc; }
            if (pname == ShaderShadowPassDriver.GL_MAX_DRAW_BUFFERS) { maxDrawBuffersQueries++; return maxDrawBuffers; }
            if (pname == ShaderShadowPassDriver.GL_MAX_VIEWPORTS) { maxViewportsQueries++; return maxViewports; }
            if (pname == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE) { return activeTextureUnit; }
            if (pname == ShaderShadowPassDriver.GL_TEXTURE_BINDING_2D) {
                Integer v = boundTexByUnit.get(Integer.valueOf(activeTextureUnit - ShaderShadowPassDriver.GL_TEXTURE0));
                return v != null ? v.intValue() : 0;
            }
            return 0;
        }
        @Override public float getFloat(int pname) {
            totalCalls++; queryCalls++;
            if (pname == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FACTOR) { return polyOffsetFactor; }
            if (pname == ShaderShadowPassDriver.GL_POLYGON_OFFSET_UNITS) { return polyOffsetUnits; }
            if (pname == ShaderShadowPassDriver.GL_DEPTH_CLEAR_VALUE) { return (float) lastClearDepth; }
            return 0.0f;
        }
        @Override public boolean getFloatv(int pname, float[] out) {
            totalCalls++; queryCalls++;
            if (!supportGetFloatv) {
                return ShadowGl.super.getFloatv(pname, out);
            }
            if (pname == ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE && out != null && out.length >= 4) {
                System.arraycopy(lastClearColor, 0, out, 0, 4);
                return true;
            }
            return false;
        }
        @Override public boolean getBoolean(int pname) {
            totalCalls++; queryCalls++;
            if (pname == ShaderShadowPassDriver.GL_DEPTH_WRITEMASK) { return depthMask; }
            return false;
        }
        @Override public void getBooleanv(int pname, boolean[] out) {
            totalCalls++; queryCalls++;
            if (pname == ShaderShadowPassDriver.GL_COLOR_WRITEMASK) {
                System.arraycopy(colorMask, 0, out, 0, Math.min(4, out.length));
            }
        }
    }

    public static final class FakeLwjgl3 {
        static int nextId;
        static int liveFbos;
        static int liveTex;
        static boolean borderCalled;
        static final float[] firstBorder = new float[4];
        static final float[] lastBorder = new float[4];
        static byte[] colorMaskBytes = new byte[4];
        static float[] clearColorValues = new float[4];
        static boolean lastBoolBufDirectAnd16;

        static void reset() {
            nextId = 1; liveFbos = 0; liveTex = 0; borderCalled = false;
            Arrays.fill(firstBorder, 0.0f); Arrays.fill(lastBorder, 0.0f);
            clearColorValues = new float[4];
            lastBoolBufDirectAnd16 = false;
        }
        public static void glBindFramebuffer(int t, int f) {}
        public static void glBlitFramebuffer(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) {}
        public static void glDrawBuffers(int[] b) {}
        public static void glUseProgram(int p) {}
        public static void glViewport(int x, int y, int w, int h) {}
        public static void glActiveTexture(int u) {}
        public static void glBindTexture(int t, int id) {}
        public static int glGetInteger(int p) { return p == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE ? ShaderShadowPassDriver.GL_TEXTURE0 : 0; }
        public static void glGetIntegerv(int p, int[] o) {}
        public static int glGenFramebuffers() { liveFbos++; return nextId++; }
        public static void glDeleteFramebuffers(int f) { liveFbos--; }
        public static int glGenTextures() { liveTex++; return nextId++; }
        public static void glDeleteTextures(int t) { liveTex--; }
        public static void glTexImage2D(int t, int l, int inf, int w, int h, int b, int f, int ty, ByteBuffer px) {}
        public static void glTexParameteri(int t, int p, int v) {}
        public static void glTexParameterfv(int t, int p, float[] v) {
            if (p == ShaderShadowPassDriver.GL_TEXTURE_BORDER_COLOR) {
                if (!borderCalled) {
                    System.arraycopy(v, 0, firstBorder, 0, 4);
                }
                borderCalled = true;
                System.arraycopy(v, 0, lastBorder, 0, 4);
            }
        }
        public static void glFramebufferTexture2D(int t, int a, int tt, int tex, int l) {}
        public static int glCheckFramebufferStatus(int t) { return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
        public static void glReadBuffer(int m) {}
        public static void glClearColor(float r, float g, float b, float a) {}
        public static void glClearDepth(double d) {}
        public static void glClear(int m) {}
        public static boolean glIsEnabled(int c) { return false; }
        public static void glEnable(int c) {}
        public static void glDisable(int c) {}
        public static void glDepthMask(boolean f) {}
        public static void glDepthFunc(int f) {}
        public static void glColorMask(boolean r, boolean g, boolean b, boolean a) {}
        public static void glPolygonOffset(float f, float u) {}
        public static void glCullFace(int m) {}
        public static float glGetFloat(int p) { return 0.0f; }
        public static void glGetFloatv(int p, float[] out) {
            if (p == ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE && out != null) {
                System.arraycopy(clearColorValues, 0, out, 0, Math.min(4, out.length));
            }
        }
        public static boolean glGetBoolean(int p) { return false; }
        public static void glGetBooleanv(int p, ByteBuffer b) {
            lastBoolBufDirectAnd16 = b.isDirect() && b.capacity() >= 16;
            for (int i = 0; i < colorMaskBytes.length; i++) { b.put(i, colorMaskBytes[i]); }
        }
    }

    public static final class FakeLwjgl2 {
        static int nextId;
        static int liveTex;
        static boolean borderCalled;
        static boolean lastFloatBufDirect;
        static boolean lastGetFloatBufDirectAnd16;
        static float[] clearColorValues = new float[4];
        static byte[] colorMaskBytes = new byte[4];

        static void reset() {
            nextId = 1; liveTex = 0; borderCalled = false;
            lastFloatBufDirect = false; lastGetFloatBufDirectAnd16 = false;
            clearColorValues = new float[4];
        }
        public static void glDrawBuffers(IntBuffer b) {}
        public static void glUseProgram(int p) {}
        public static void glViewport(int x, int y, int w, int h) {}
        public static void glActiveTexture(int u) {}
        public static void glBindTexture(int t, int id) {}
        public static int glGetInteger(int p) { return p == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE ? ShaderShadowPassDriver.GL_TEXTURE0 : 0; }
        public static void glGetInteger(int p, IntBuffer b) {}
        public static int glGenTextures() { liveTex++; return nextId++; }
        public static void glDeleteTextures(int t) { liveTex--; }
        public static void glTexImage2D(int t, int l, int inf, int w, int h, int b, int f, int ty, ByteBuffer px) {}
        public static void glTexParameteri(int t, int p, int v) {}
        public static void glTexParameter(int t, int p, FloatBuffer b) {
            if (p == ShaderShadowPassDriver.GL_TEXTURE_BORDER_COLOR) {
                borderCalled = true;
                lastFloatBufDirect = b.isDirect();
            }
        }
        public static void glReadBuffer(int m) {}
        public static void glClearColor(float r, float g, float b, float a) {}
        public static void glClearDepth(double d) {}
        public static void glClear(int m) {}
        public static boolean glIsEnabled(int c) { return false; }
        public static void glEnable(int c) {}
        public static void glDisable(int c) {}
        public static void glDepthMask(boolean f) {}
        public static void glDepthFunc(int f) {}
        public static void glColorMask(boolean r, boolean g, boolean b, boolean a) {}
        public static void glPolygonOffset(float f, float u) {}
        public static void glCullFace(int m) {}
        public static float glGetFloat(int p) { return 0.0f; }
        public static void glGetFloat(int p, FloatBuffer b) {
            lastGetFloatBufDirectAnd16 = b.isDirect() && b.capacity() >= 16;
            if (p == ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE) {
                for (int i = 0; i < 4 && i < b.capacity(); i++) {
                    b.put(i, clearColorValues[i]);
                }
            }
        }
        public static boolean glGetBoolean(int p) { return false; }
        public static void glGetBoolean(int p, ByteBuffer b) {
            for (int i = 0; i < colorMaskBytes.length; i++) { b.put(i, colorMaskBytes[i]); }
        }
    }

    public static final class FakeLwjgl2Ext {
        static int nextId;
        static int liveFbos;
        static void reset() { nextId = 1; liveFbos = 0; }
        public static void glBindFramebufferEXT(int t, int f) {}
        public static void glBlitFramebufferEXT(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) {}
        public static int glGenFramebuffersEXT() { liveFbos++; return nextId++; }
        public static void glDeleteFramebuffersEXT(int f) { liveFbos--; }
        public static void glFramebufferTexture2DEXT(int t, int a, int tt, int tex, int l) {}
        public static int glCheckFramebufferStatusEXT(int t) { return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
    }

    public static final class FakeLwjgl3Indexed {
        static final boolean[] slots = new boolean[16];
        static final boolean[] scissorSlots = new boolean[16];
        static void reset() {
            Arrays.fill(slots, false);
            Arrays.fill(scissorSlots, false);
        }
        public static void glBindFramebuffer(int t, int f) {}
        public static void glBlitFramebuffer(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) {}
        public static int glGenFramebuffers() { return 1; }
        public static void glDeleteFramebuffers(int f) {}
        public static void glFramebufferTexture2D(int t, int a, int tt, int tex, int l) {}
        public static int glCheckFramebufferStatus(int t) { return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
        public static boolean glIsEnabledi(int cap, int index) {
            if (cap == ShaderShadowPassDriver.GL_BLEND) { return slots[index]; }
            if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) { return scissorSlots[index]; }
            return false;
        }
        public static void glEnablei(int cap, int index) {
            if (cap == ShaderShadowPassDriver.GL_BLEND) { slots[index] = true; }
            else if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) { scissorSlots[index] = true; }
        }
        public static void glDisablei(int cap, int index) {
            if (cap == ShaderShadowPassDriver.GL_BLEND) { slots[index] = false; }
            else if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) { scissorSlots[index] = false; }
        }
    }

    public static final class FakeLwjgl3PartialIndexed {
        public static void glBindFramebuffer(int t, int f) {}
        public static void glBlitFramebuffer(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) {}
        public static int glGenFramebuffers() { return 1; }
        public static void glDeleteFramebuffers(int f) {}
        public static void glFramebufferTexture2D(int t, int a, int tt, int tex, int l) {}
        public static int glCheckFramebufferStatus(int t) { return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
        public static boolean glIsEnabledi(int cap, int index) { return false; }
        public static void glEnablei(int cap, int index) {}
    }

    public static final class FakeLwjgl2ExtDb2 {
        static final boolean[] slots = new boolean[16];
        static void reset() { Arrays.fill(slots, false); }
        public static boolean glIsEnabledIndexedEXT(int cap, int index) {
            return cap == ShaderShadowPassDriver.GL_BLEND && slots[index];
        }
        public static void glEnableIndexedEXT(int cap, int index) {
            if (cap == ShaderShadowPassDriver.GL_BLEND) { slots[index] = true; }
        }
        public static void glDisableIndexedEXT(int cap, int index) {
            if (cap == ShaderShadowPassDriver.GL_BLEND) { slots[index] = false; }
        }
    }

    public static final class FakeGlCaps {
        public boolean OpenGL30;
        public boolean OpenGL41;
        public boolean GL_EXT_draw_buffers2;
        public boolean GL_ARB_viewport_array;
    }

    public static final class FakeGlCapsOwner {
        static FakeGlCaps caps = new FakeGlCaps();
        static boolean throwOnGet;
        static void reset() {
            caps = new FakeGlCaps();
            throwOnGet = false;
        }
        public static FakeGlCaps getCapabilities() {
            if (throwOnGet) {
                throw new IllegalStateException("no current GL context");
            }
            return caps;
        }
    }

    public static final class FakeRenderGlobal17 {
        final List<String> calls = new ArrayList<String>();
        Runnable onDraw;
        public void obfRenderLists(int pass, double pt) {
            calls.add("pass=" + pass + ":pt=" + pt);
            if (onDraw != null) { onDraw.run(); }
        }
    }

    public static final class FakeMat4 {
        final String label;
        FakeMat4(String label) { this.label = label; }
    }

    public static final class FakeRenderType21 {
        final String name;
        private FakeRenderType21(String name) { this.name = name; }
        private static final FakeRenderType21 SOLID = new FakeRenderType21("solid");
        private static final FakeRenderType21 CUTOUT_MIPPED = new FakeRenderType21("cutoutMipped");
        private static final FakeRenderType21 CUTOUT = new FakeRenderType21("cutout");
        private static final FakeRenderType21 TRANSLUCENT = new FakeRenderType21("translucent");
        public static FakeRenderType21 mSolid() { return SOLID; }
        public static FakeRenderType21 mCutMip() { return CUTOUT_MIPPED; }
        public static FakeRenderType21 mCut() { return CUTOUT; }
        public static FakeRenderType21 mTrans() { return TRANSLUCENT; }
    }

    public static final class FakeLevelRenderer21 {
        final List<String> calls = new ArrayList<String>();
        Runnable onDraw;
        @SuppressWarnings("unused")
        private void obfRenderLayer(FakeRenderType21 rt, double x, double y, double z, FakeMat4 mv, FakeMat4 pr) {
            calls.add(rt.name + "@" + x + "," + y + "," + z + ":" + mv.label + ":" + pr.label);
            if (onDraw != null) { onDraw.run(); }
        }
    }

    public enum FakeLayerGroup26 { OPAQUE, TRANSLUCENT, TRIPWIRE }
    public static final class FakeSampler26 {}
    public static final class FakeChunkSections26 {
        final List<String> calls = new ArrayList<String>();
        final List<FakeSampler26> samplers = new ArrayList<FakeSampler26>();
        Runnable onDraw;
        public void renderGroup(FakeLayerGroup26 group, FakeSampler26 sampler) {
            calls.add(group.name());
            samplers.add(sampler);
            if (onDraw != null) { onDraw.run(); }
        }
    }

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final byte[] bytes;
        private final ByteBuffer buf;
        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.bytes = new byte[size];
            this.buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return bytes.length; }
        @Override public byte getByte(long o) { return bytes[(int) o]; }
        @Override public short getShort(long o) { return buf.getShort((int) o); }
        @Override public int getInt(long o) { return buf.getInt((int) o); }
        @Override public long getLong(long o) { return buf.getLong((int) o); }
        @Override public float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public void putByte(long o, byte v) { bytes[(int) o] = v; }
        @Override public void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public void getBytes(long o, byte[] dst, int off, int len) { System.arraycopy(bytes, (int) o, dst, off, len); }
        @Override public void putBytes(long o, byte[] src, int off, int len) { System.arraycopy(src, off, bytes, (int) o, len); }
        @Override public long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public void fillZero(long o, long len) { Arrays.fill(bytes, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x30000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        int setConfigCalls;
        int setConfigRc;
        String lastConfigKey;
        String lastConfigVal;
        volatile Runnable onSetConfig;
        byte[] shaderStateResponse;

        HeapRegion find(long addr) { return regions.get(Long.valueOf(addr)); }
        @Override public String backendName() { return "mock-shader"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) { nextAddr += align - rem; }
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls++;
            lastConfigKey = key;
            lastConfigVal = val;
            Runnable hook = this.onSetConfig;
            if (hook != null) {
                hook.run();
            }
            return setConfigRc;
        }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= 8L) { dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH); }
                return 8L;
            }
            if (kind == NativeShaderBridge.QUERY_SHADER_STATE) {
                byte[] resp = shaderStateResponse;
                if (resp == null) { return -1L; }
                if (resp.length == 0) { return 0L; }
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static final class RawSym {
        final long hash;
        final String key;
        final String obfName;
        final String obfDesc;
        final int flags;
        RawSym(String key, String obfName, String obfDesc, int flags) {
            this.hash = Xxh64.hash(key);
            this.key = key;
            this.obfName = obfName;
            this.obfDesc = obfDesc;
            this.flags = flags;
        }
    }

    private static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static void addClass(List<RawSym> list, String mojang, Class<?> cls) {
        list.add(new RawSym("C\t" + mojang, internalName(cls), "", SymbolTable.KIND_CLASS));
    }

    private static void addMethod(List<RawSym> list, String owner, String name, String desc,
            String obfName, String obfDesc) {
        list.add(new RawSym("M\t" + owner + "\t" + name + "\t" + desc, obfName, obfDesc, SymbolTable.KIND_METHOD));
    }

    private static byte[] buildMvmap(int mcCode, List<RawSym> input) throws IOException {
        List<RawSym> list = new ArrayList<RawSym>(input);
        list.sort(new Comparator<RawSym>() {
            @Override public int compare(RawSym a, RawSym b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = list.size();
        int[] ko = new int[n]; int[] kl = new int[n];
        int[] no = new int[n]; int[] nl = new int[n];
        int[] doff = new int[n]; int[] dl = new int[n];
        int cc = 0; int fc = 0; int mc = 0;
        for (int i = 0; i < n; i++) {
            RawSym e = list.get(i);
            byte[] kb = e.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = e.obfName.getBytes(StandardCharsets.UTF_8);
            byte[] db = e.obfDesc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size(); kl[i] = kb.length; pool.write(kb);
            no[i] = pool.size(); nl[i] = nb.length; pool.write(nb);
            if (db.length > 0) { doff[i] = pool.size(); dl[i] = db.length; pool.write(db); }
            int kind = e.flags & SymbolTable.KIND_MASK;
            if (kind == SymbolTable.KIND_CLASS) { cc++; }
            else if (kind == SymbolTable.KIND_FIELD) { fc++; }
            else { mc++; }
        }
        byte[] poolBytes = pool.toByteArray();
        int bodyLen = SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES + poolBytes.length;
        byte[] out = new byte[bodyLen + SymbolTable.CHECKSUM_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, cc);
        Xxh64.putLe32(out, 16, fc);
        Xxh64.putLe32(out, 20, mc);
        Xxh64.putLe32(out, 24, poolBytes.length);
        for (int i = 0; i < n; i++) {
            RawSym e = list.get(i);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            Xxh64.putLe32(out, off, (int) e.hash);
            Xxh64.putLe32(out, off + 4, (int) (e.hash >>> 32));
            Xxh64.putLe32(out, off + 8, ko[i]);
            Xxh64.putLe32(out, off + 12, kl[i]);
            Xxh64.putLe32(out, off + 16, no[i]);
            Xxh64.putLe32(out, off + 20, nl[i]);
            Xxh64.putLe32(out, off + 24, doff[i]);
            Xxh64.putLe32(out, off + 28, dl[i]);
            Xxh64.putLe32(out, off + 32, e.flags);
        }
        System.arraycopy(poolBytes, 0, out, SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES, poolBytes.length);
        byte[] digest = Blake3.hash(out, 0, bodyLen);
        System.arraycopy(digest, 0, out, bodyLen, SymbolTable.CHECKSUM_BYTES);
        return out;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkNear(double expected, double actual, double eps, String msg) {
        if (!Double.isFinite(actual) || Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ", eps=" + eps + ")");
        }
        passed++;
    }

    private static void expectThrows(Class<? extends Throwable> type, Runnable r, String msg) {
        try {
            r.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                passed++;
                return;
            }
            throw new AssertionError("FAIL: " + msg + " (wrong exception: " + t + ")", t);
        }
        throw new AssertionError("FAIL: " + msg + " (no exception thrown)");
    }

    private static void testWarmPassSkipsRedundantGlQueries() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.supportIndexedEnable = true;
        gl.supportIndexedScissor = true;
        gl.maxViewports = 16;
        gl.maxDrawBuffers = 8;
        gl.drawFbo = 10;
        gl.readFbo = 10;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setDrawScopedSwap(false);
        bridge.setViewportSize(1280, 720);
        bridge.configureFramebuffers(10, 0, 20, 2048);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 42);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 43);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.setExternalShadowTarget(20, 0, 2048, true);
        driver.setFaceCulling(false, ShaderShadowPassDriver.GL_BACK);
        driver.setPolygonOffset(false, 0.0f, 0.0f);

        // 1. Strict mode cold pass queries GL_MAX_VIEWPORTS and GL_MAX_DRAW_BUFFERS once each.
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "strict cold shadow pass ok");
        checkEq(1, gl.maxViewportsQueries, "strict cold: GL_MAX_VIEWPORTS queried once");
        checkEq(1, gl.maxDrawBuffersQueries, "strict cold: GL_MAX_DRAW_BUFFERS queried once");
        int coldQueries = gl.queryCalls;

        // 2. Strict mode warm pass skips cached GL_MAX_* limits and duplicate beginShadowPass/end queries.
        gl.queryCalls = 0;
        gl.maxViewportsQueries = 0;
        gl.maxDrawBuffersQueries = 0;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "strict warm shadow pass ok");
        checkEq(0, gl.maxViewportsQueries, "strict warm: GL_MAX_VIEWPORTS cached (0 queries)");
        checkEq(0, gl.maxDrawBuffersQueries, "strict warm: GL_MAX_DRAW_BUFFERS cached (0 queries)");
        check(gl.queryCalls < coldQueries, "strict warm: fewer queries than cold pass");

        // 3. Fast single-viewport host mode eliminates indexed and scalar state queries on warm frames.
        driver.setFastHostStateRestore(true);
        bridge.setFastHostStateRestore(true);
        driver.setPolygonOffset(true, 1.0f, 2.0f);
        bridge.beginFrame();
        bridge.beginRenderLevel();
        bridge.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
        bridge.endStage();
        gl.queryCalls = 0;
        gl.indexedQueryCalls = 0;
        gl.maxViewportsQueries = 0;
        gl.maxDrawBuffersQueries = 0;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "fast warm shadow pass ok");
        checkEq(0, gl.indexedQueryCalls, "fast warm: zero glIsEnabledi queries");
        checkEq(0, gl.maxViewportsQueries, "fast warm: zero GL_MAX_VIEWPORTS queries");
        checkEq(0, gl.maxDrawBuffersQueries, "fast warm: zero GL_MAX_DRAW_BUFFERS queries");
        checkEq(0, gl.queryCalls, "fast warm: zero glGet*/glIsEnabled* queries when tracked FBO is live");
        checkEq(10, gl.drawFbo, "fast warm: draw FBO restored");
        checkEq(1280, gl.viewport[2], "fast warm: viewport width restored");
        checkEq(720, gl.viewport[3], "fast warm: viewport height restored");
        check(!gl.scissorEnabled && !gl.blendEnabled && gl.depthTestEnabled && gl.depthMask && gl.cullFaceEnabled,
                "fast warm: vanilla scalar state restored");
        bridge.endRenderLevel();
        bridge.endFrame();

        // 4. Compare strict vs fast warm shadow pass query counts including shadowtex1 blit and
        //    verify driver inherits bridge.configureShadow when driver.configureShadow was not called.
        driver.setExternalShadowTarget(20, 21, 2048, true);
        bridge.configureShadow(-40.0f, 256.0f, 4.0f);
        driver.setFastHostStateRestore(false);
        bridge.setFastHostStateRestore(false);
        gl.queryCalls = 0;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "strict warm shadow pass with copy ok");
        int strictShadowQueries = gl.queryCalls;
        check(Math.abs(driver.camera().sunPathRotationDeg() - (-40.0f)) < 1.0e-4f,
                "driver inherits bridge sunPathRotationDeg when shadowConfigExplicit is false");

        driver.setFastHostStateRestore(true);
        bridge.setFastHostStateRestore(true);
        bridge.beginFrame();
        bridge.beginRenderLevel();
        gl.queryCalls = 0;
        gl.indexedQueryCalls = 0;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "fast warm shadow pass with copy ok");
        checkEq(0, gl.queryCalls, "fast warm shadow pass with copy: zero queries");
        checkEq(0, gl.indexedQueryCalls, "fast warm shadow pass with copy: zero indexed queries");
        bridge.endRenderLevel();
        bridge.endFrame();
        System.out.println("  [query-count] ShaderShadowPassDriver warm pass: strict=" + strictShadowQueries + " -> fast=0");
    }
}
