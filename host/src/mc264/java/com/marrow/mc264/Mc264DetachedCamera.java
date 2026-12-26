package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraExtSpec;
import com.marrow.hostcore.LodBridgeCodec.DetachedCameraSpec;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-only Minecraft {@code 26.4.1} controller for detached camera overrides
 * ({@code Gpu.set_detached_camera} / {@code Gpu.set_camera}), lightmap brightness
 * ({@code Gpu.set_lightmap_brightness}), player input/look/freeze/interaction capture
 * ({@code InputWrite.set_player_input_capture}), and {@code Input.take_captured_look}.
 *
 * <p>Keeps {@code mc.getCameraEntity() == mc.player} (no fake {@code AbstractClientPlayer})
 * and never spoofs server-side player position/rotation or bypasses server reach validation.
 * Never reference this class from dedicated-server execution paths.
 */
public final class Mc264DetachedCamera {
    /** Matches {@code Camera.DIRTY_VIEW_ROT | Camera.DIRTY_VIEW_ROT_PROJ} set by {@code Camera.setRotation}. */
    private static final int CAM_DIRTY_VIEW_ROT_ALL = 3;

    private static final MethodHandle MH_CAM_SET_POS;
    private static final MethodHandle MH_CAM_SET_ROT;
    private static final VarHandle VH_CAM_DETACHED;
    private static final VarHandle VH_CAM_EYE_HEIGHT;
    private static final VarHandle VH_CAM_EYE_HEIGHT_OLD;
    private static final VarHandle VH_CAM_FORWARDS;
    private static final VarHandle VH_CAM_UP;
    private static final VarHandle VH_CAM_LEFT;
    private static final VarHandle VH_CAM_MATRIX_DIRTY;

    static {
        MethodHandle setPos = null;
        MethodHandle setRot = null;
        VarHandle det = null;
        VarHandle eh = null;
        VarHandle ehOld = null;
        VarHandle fwd = null;
        VarHandle up = null;
        VarHandle left = null;
        VarHandle dirty = null;
        try {
            MethodHandles.Lookup lk = MethodHandles.privateLookupIn(Camera.class, MethodHandles.lookup());
            setPos = lk.findVirtual(Camera.class, "setPosition",
                MethodType.methodType(void.class, double.class, double.class, double.class));
            setRot = lk.findVirtual(Camera.class, "setRotation",
                MethodType.methodType(void.class, float.class, float.class));
            det = lk.findVarHandle(Camera.class, "detached", boolean.class);
            eh = lk.findVarHandle(Camera.class, "eyeHeight", float.class);
            ehOld = lk.findVarHandle(Camera.class, "eyeHeightOld", float.class);
            fwd = lk.findVarHandle(Camera.class, "forwards", Vector3f.class);
            up = lk.findVarHandle(Camera.class, "up", Vector3f.class);
            left = lk.findVarHandle(Camera.class, "left", Vector3f.class);
            dirty = lk.findVarHandle(Camera.class, "matrixPropertiesDirty", int.class);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Left null; onCameraAlignWithEntity fails closed to vanilla.
        }
        MH_CAM_SET_POS = setPos;
        MH_CAM_SET_ROT = setRot;
        VH_CAM_DETACHED = det;
        VH_CAM_EYE_HEIGHT = eh;
        VH_CAM_EYE_HEIGHT_OLD = ehOld;
        VH_CAM_FORWARDS = fwd;
        VH_CAM_UP = up;
        VH_CAM_LEFT = left;
        VH_CAM_MATRIX_DIRTY = dirty;
    }

    // Fast-path flags (render/client thread written, volatile for safe visibility).
    private static volatile int detachFlags;
    private static volatile int inputCapFlags;
    private static volatile float lightmapBrightness = LodBridgeCodec.LIGHTMAP_BRIGHTNESS_INHERIT;

    // Detached camera pose (render thread only).
    private static double prevX, prevY, prevZ;
    private static double curX, curY, curZ;
    private static float liveYaw, livePitch, liveRoll;
    private static float xBobO, yBobO, xBob, yBob;
    private static double lastInterpX, lastInterpY, lastInterpZ;
    private static boolean snapEyeHeightPending;

    // Save/restore ownership for Options.cameraType and Minecraft.smartCull.
    private static boolean cameraTypeOwned;
    private static CameraType savedCameraType = CameraType.FIRST_PERSON;
    private static boolean applyingCameraType;
    private static boolean smartCullOwned;
    private static boolean savedSmartCull = true;

    // Save/restore ownership for LocalPlayer.input (INPUT_CAP_MOVEMENT).
    private static LocalPlayer inputOwnerPlayer;
    private static ClientInput savedPlayerInput;
    private static ClientInput dummyPlayerInput;

    // Lightmap change tracking (idempotent across RenderpearlFrameAccel + Mc264Hooks).
    private static int lastAppliedLightmapBits = Float.floatToRawIntBits(LodBridgeCodec.LIGHTMAP_BRIGHTNESS_INHERIT);

    // First-person hand lightCoords save/restore around submitHandsWithItems.
    private static boolean handLightSaved;
    private static int savedHandLightCoords;

    // Intercepted mouse-look deltas (degrees) awaiting flush to MGM1_OP_CAPTURED_LOOK.
    private static float pendingLookYaw;
    private static float pendingLookPitch;
    private static final byte[] LOOK_BUF = new byte[LodBridgeCodec.MGM1_CAPTURED_LOOK_BYTES];

    // Re-entrancy/bypass guard for server-authoritative ClientPacketListener.handleMovePlayer.
    private static volatile Thread clientThread;
    private static int serverMoveDepth;

    private Mc264DetachedCamera() {}

    /** Returns {@code true} while a detached camera override is active. */
    public static boolean isActive() {
        return (detachFlags & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0;
    }

    /** Returns the active {@code CAM_DETACH_*} bitmask. */
    public static int activeDetachFlags() {
        return detachFlags;
    }

    /** Returns the active {@code INPUT_CAP_*} bitmask. */
    public static int activeInputCapFlags() {
        return inputCapFlags;
    }

    /** Returns the active lightmap brightness override, or {@code -1.0f} when inheriting vanilla. */
    public static float activeLightmapBrightness() {
        return lightmapBrightness;
    }

    /** Returns the live detached camera yaw (including un-flushed captured mouse look). */
    static float liveYaw() {
        return liveYaw;
    }

    /** Returns the live detached camera pitch (clamped to {@code [-90, 90]}). */
    static float livePitch() {
        return livePitch;
    }

    /** Returns the live detached camera roll in degrees (positive to the right). */
    static float liveRoll() {
        return liveRoll;
    }

    /** Returns {@code true} when all {@link Camera} basis and dirty-flag handles resolved. */
    static boolean hasCameraRollHandles() {
        return VH_CAM_FORWARDS != null && VH_CAM_UP != null && VH_CAM_LEFT != null && VH_CAM_MATRIX_DIRTY != null;
    }

    /** Applies a decoded {@link LodBridgeCodec#MRHI_RES_DETACHED_CAMERA} packet on the client thread. */
    static void applyDetachedSpec(DetachedCameraSpec spec, Minecraft mc) {
        if (spec == null) {
            return;
        }
        boolean wasActive = isActive();
        int flags = spec.flags();
        boolean nowActive = (flags & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0;
        if (!nowActive) {
            detachFlags = 0;
            liveRoll = 0.0f;
            if (wasActive) {
                snapEyeHeightPending = true;
                restoreCameraType(mc);
                restoreSmartCull(mc);
                if (mc != null && mc.gameRenderer != null) {
                    snapEyeHeight(mc.gameRenderer.mainCamera());
                }
            }
            return;
        }
        if (!Float.isFinite(spec.roll())) {
            return;
        }
        boolean snap = !wasActive || (flags & LodBridgeCodec.CAM_DETACH_SNAP_ROTATION) != 0;
        prevX = spec.prevX();
        prevY = spec.prevY();
        prevZ = spec.prevZ();
        curX = spec.x();
        curY = spec.y();
        curZ = spec.z();
        lastInterpX = curX;
        lastInterpY = curY;
        lastInterpZ = curZ;
        if (snap) {
            liveYaw = spec.yaw();
            livePitch = Math.clamp(spec.pitch(), -90.0f, 90.0f);
            pendingLookYaw = 0.0f;
            pendingLookPitch = 0.0f;
        } else {
            liveYaw = spec.yaw() + pendingLookYaw;
            livePitch = Math.clamp(spec.pitch() + pendingLookPitch, -90.0f, 90.0f);
        }
        liveRoll = spec.roll();
        xBobO = spec.xBobO();
        yBobO = spec.yBobO();
        xBob = spec.xBob();
        yBob = spec.yBob();
        detachFlags = flags & ~LodBridgeCodec.CAM_DETACH_SNAP_ROTATION;
        if (!wasActive) {
            snapEyeHeightPending = true;
        }
        syncCameraTypeAndSmartCull(mc);
    }

    /** Applies a decoded {@link LodBridgeCodec#MRHI_RES_CAMERA_EXT} packet on the client thread. */
    static void applyExtSpec(CameraExtSpec spec, Minecraft mc) {
        if (spec == null) {
            return;
        }
        int prevCap = inputCapFlags;
        int nextCap = spec.inputCapFlags() & LodBridgeCodec.INPUT_CAP_FLAG_MASK;
        inputCapFlags = nextCap;
        if ((nextCap & LodBridgeCodec.INPUT_CAP_LOOK) == 0 && (prevCap & LodBridgeCodec.INPUT_CAP_LOOK) != 0) {
            pendingLookYaw = 0.0f;
            pendingLookPitch = 0.0f;
        }
        lightmapBrightness = spec.lightmapBrightness() < 0.0f
            ? LodBridgeCodec.LIGHTMAP_BRIGHTNESS_INHERIT
            : spec.lightmapBrightness();
        syncPlayerInputCapture(mc);
    }

    /** Clears and restores all detached-camera, lightmap, and input-capture overrides. */
    public static void reset(Minecraft mc) {
        boolean wasActive = isActive();
        detachFlags = 0;
        liveRoll = 0.0f;
        inputCapFlags = 0;
        lightmapBrightness = LodBridgeCodec.LIGHTMAP_BRIGHTNESS_INHERIT;
        pendingLookYaw = 0.0f;
        pendingLookPitch = 0.0f;
        handLightSaved = false;
        serverMoveDepth = 0;
        restoreCameraType(mc);
        restoreSmartCull(mc);
        restorePlayerInput();
        if (wasActive && mc != null && mc.gameRenderer != null) {
            snapEyeHeight(mc.gameRenderer.mainCamera());
        }
        snapEyeHeightPending = false;
    }

    /** Flushes any accumulated captured mouse-look delta onto {@code marrow.gpu_meta_ring}. */
    static void flushCapturedLook(HostCoreRuntime runtime) {
        float dy = pendingLookYaw;
        float dp = pendingLookPitch;
        if ((dy == 0.0f && dp == 0.0f) || runtime == null || runtime.isDedicatedServer() || !runtime.isInitialized()) {
            return;
        }
        int len = LodBridgeCodec.encodeCapturedLook(LOOK_BUF, 0, dy, dp);
        if (len == LodBridgeCodec.MGM1_CAPTURED_LOOK_BYTES && runtime.publishGpuMetaRecord(LOOK_BUF, 0, len)) {
            pendingLookYaw = 0.0f;
            pendingLookPitch = 0.0f;
        }
    }

    private static void syncCameraTypeAndSmartCull(Minecraft mc) {
        if (mc == null) {
            return;
        }
        int fl = detachFlags;
        boolean wantLockFp = (fl & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0
            && (fl & LodBridgeCodec.CAM_DETACH_LOCK_FIRST_PERSON) != 0;
        if (wantLockFp) {
            if (mc.options != null) {
                if (!cameraTypeOwned) {
                    CameraType cur = mc.options.getCameraType();
                    savedCameraType = cur != null ? cur : CameraType.FIRST_PERSON;
                    cameraTypeOwned = true;
                }
                if (mc.options.getCameraType() != CameraType.FIRST_PERSON) {
                    setCameraTypeInternal(mc, CameraType.FIRST_PERSON);
                }
            }
        } else {
            restoreCameraType(mc);
        }

        boolean wantNoSmartCull = (fl & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0
            && (fl & LodBridgeCodec.CAM_DETACH_DISABLE_SMART_CULL) != 0;
        if (wantNoSmartCull) {
            if (!smartCullOwned) {
                savedSmartCull = mc.smartCull;
                smartCullOwned = true;
            }
            mc.smartCull = false;
        } else {
            restoreSmartCull(mc);
        }
    }

    private static void setCameraTypeInternal(Minecraft mc, CameraType type) {
        applyingCameraType = true;
        try {
            mc.options.setCameraType(type);
        } finally {
            applyingCameraType = false;
        }
    }

    private static void restoreCameraType(Minecraft mc) {
        if (!cameraTypeOwned) {
            return;
        }
        CameraType prev = savedCameraType != null ? savedCameraType : CameraType.FIRST_PERSON;
        cameraTypeOwned = false;
        savedCameraType = CameraType.FIRST_PERSON;
        if (mc != null && mc.options != null) {
            setCameraTypeInternal(mc, prev);
        }
    }

    private static void restoreSmartCull(Minecraft mc) {
        if (!smartCullOwned) {
            return;
        }
        boolean prev = savedSmartCull;
        smartCullOwned = false;
        savedSmartCull = true;
        if (mc != null) {
            mc.smartCull = prev;
        }
    }

    private static void syncPlayerInputCapture(Minecraft mc) {
        int cap = inputCapFlags;
        boolean wantMove = (cap & LodBridgeCodec.INPUT_CAP_MOVEMENT) != 0;
        LocalPlayer player = mc != null ? mc.player : null;
        if (!wantMove || player == null) {
            restorePlayerInput();
            return;
        }
        if (inputOwnerPlayer != null && inputOwnerPlayer != player) {
            restorePlayerInput();
        }
        if (inputOwnerPlayer == null || player.input != dummyPlayerInput) {
            ClientInput orig = player.input;
            if (orig != dummyPlayerInput) {
                savedPlayerInput = orig;
            }
            boolean keepSneak = (cap & LodBridgeCodec.INPUT_CAP_KEEP_SNEAK) != 0
                && orig != null && orig.keyPresses != null && orig.keyPresses.shift();
            ClientInput dummy = new ClientInput();
            dummy.keyPresses = keepSneak
                ? new Input(false, false, false, false, false, true, false)
                : Input.EMPTY;
            dummyPlayerInput = dummy;
            inputOwnerPlayer = player;
            player.input = dummy;
        }
    }

    private static void restorePlayerInput() {
        LocalPlayer owner = inputOwnerPlayer;
        ClientInput saved = savedPlayerInput;
        ClientInput dummy = dummyPlayerInput;
        inputOwnerPlayer = null;
        savedPlayerInput = null;
        dummyPlayerInput = null;
        if (owner != null && saved != null && owner.input == dummy) {
            owner.input = saved;
        }
    }

    private static void snapEyeHeight(Camera cam) {
        if (cam == null || VH_CAM_EYE_HEIGHT == null || VH_CAM_EYE_HEIGHT_OLD == null) {
            return;
        }
        float eh = (float) VH_CAM_EYE_HEIGHT.get(cam);
        VH_CAM_EYE_HEIGHT_OLD.set(cam, eh);
    }

    // ---- Bytecode hook entry points (all client-only) ----

    /** {@code HEAD} on {@code Minecraft.tick()}. */
    public static void onClientTickHead(Minecraft mc) {
        clientThread = Thread.currentThread();
        if (mc == null) {
            return;
        }
        if (detachFlags != 0 || cameraTypeOwned || smartCullOwned) {
            syncCameraTypeAndSmartCull(mc);
        }
        int cap = inputCapFlags;
        if (cap != 0 || inputOwnerPlayer != null) {
            syncPlayerInputCapture(mc);
            if ((cap & LodBridgeCodec.INPUT_CAP_FREEZE_LOCAL_PLAYER) != 0 && mc.player != null && serverMoveDepth == 0) {
                mc.player.setDeltaMovement(Vec3.ZERO);
            }
        }
    }

    /** {@code HEAD_VETO} on {@code Options.setCameraType(CameraType)}. */
    public static boolean shouldVetoSetCameraType() {
        if (applyingCameraType) {
            return false;
        }
        int fl = detachFlags;
        return (fl & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0
            && (fl & LodBridgeCodec.CAM_DETACH_LOCK_FIRST_PERSON) != 0;
    }

    /** {@code HEAD_VETO} on {@code Camera.alignWithEntity(float)}. */
    public static boolean onCameraAlignWithEntity(Camera cam, float partialTick) {
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0) {
            if (snapEyeHeightPending) {
                snapEyeHeightPending = false;
                snapEyeHeight(cam);
            }
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (cam == null || MH_CAM_SET_POS == null || MH_CAM_SET_ROT == null || VH_CAM_DETACHED == null
            || mc != null && mc.gui != null && mc.gui.screen() instanceof LevelLoadingScreen) {
            return false;
        }
        if (snapEyeHeightPending) {
            snapEyeHeightPending = false;
            snapEyeHeight(cam);
        }
        double pt = Float.isFinite(partialTick) ? Math.clamp(partialTick, 0.0f, 1.0f) : 1.0;
        double ix = Mth.lerp(pt, prevX, curX);
        double iy = Mth.lerp(pt, prevY, curY);
        double iz = Mth.lerp(pt, prevZ, curZ);
        lastInterpX = ix;
        lastInterpY = iy;
        lastInterpZ = iz;
        boolean showPlayer = (fl & LodBridgeCodec.CAM_DETACH_SHOW_LOCAL_PLAYER) != 0 && !insidePlayer();
        try {
            VH_CAM_DETACHED.set(cam, showPlayer);
            MH_CAM_SET_ROT.invokeExact(cam, liveYaw, livePitch);
            applyCameraRoll(cam, liveRoll);
            MH_CAM_SET_POS.invokeExact(cam, ix, iy, iz);
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * Applies a finite roll (degrees, positive to the right / clockwise looking forward) to
     * {@code cam} right after {@code Camera.setRotation}, before {@code Camera.prepareCullFrustum}
     * and {@code Camera.extractRenderState}. This keeps the cull frustum, 3D audio listener basis,
     * {@code CameraRenderState.orientation}, {@code viewRotationMatrix}, {@code Gpu.camera_matrices},
     * and {@link RenderpearlWorldBridge} aligned while letting {@code CameraOffset} compose on top once.
     */
    private static void applyCameraRoll(Camera cam, float rollDeg) {
        if (!hasCameraRollHandles()) {
            return;
        }
        if (applyRollToBasis(
            cam.rotation(),
            (Vector3f) VH_CAM_FORWARDS.get(cam),
            (Vector3f) VH_CAM_UP.get(cam),
            (Vector3f) VH_CAM_LEFT.get(cam),
            rollDeg
        )) {
            int dirty = (int) VH_CAM_MATRIX_DIRTY.get(cam);
            VH_CAM_MATRIX_DIRTY.set(cam, dirty | CAM_DIRTY_VIEW_ROT_ALL);
        }
    }

    /**
     * Rotates a camera's yaw/pitch {@code rotation} and basis vectors by {@code rollDeg} (degrees,
     * positive to the right / clockwise looking forward) without allocating. Returns {@code true}
     * when a non-zero finite roll was applied.
     */
    static boolean applyRollToBasis(
        Quaternionf rotation, Vector3f forwards, Vector3f up, Vector3f left, float rollDeg
    ) {
        if (rotation == null || !Float.isFinite(rollDeg) || rollDeg == 0.0f) {
            return false;
        }
        double wrappedDeg = ((double) rollDeg) % 360.0;
        if (wrappedDeg == 0.0) {
            return false;
        }
        // Camera looks along local -Z with +Y up and -X left (+X right). Rotating by -roll around
        // +Z tilts camera up toward +X (right), matching Camera.setRotation's negated yaw/pitch and
        // GameRenderer.bobHurt's positive Axis.ZP death tilt (viewRotationMatrix = conjugate(rotation)).
        rotation.rotateZ((float) Math.toRadians(-wrappedDeg));
        if (forwards != null) {
            forwards.set(0.0f, 0.0f, -1.0f).rotate(rotation);
        }
        if (up != null) {
            up.set(0.0f, 1.0f, 0.0f).rotate(rotation);
        }
        if (left != null) {
            left.set(-1.0f, 0.0f, 0.0f).rotate(rotation);
        }
        return true;
    }

    /** Returns {@code true} while the camera is detached and the hand does not follow it. */
    public static boolean shouldHideHand() {
        int fl = detachFlags;
        return (fl & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0
            && (fl & LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA) == 0;
    }

    private static boolean insidePlayer() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer me = mc != null ? mc.player : null;
        return me != null && me.getBoundingBox().inflate(0.4 * me.getScale()).contains(lastInterpX, lastInterpY, lastInterpZ);
    }

    /** {@code HEAD_OVERRIDE_REF} on {@code Camera.calculateFogType()} and {@code Camera.getFogType()}. */
    public static FogType overrideFogType() {
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0
            && (fl & LodBridgeCodec.CAM_DETACH_HIDE_SUBMERSION_FOG) != 0) {
            return FogType.NONE;
        }
        return null;
    }

    /** {@code HEAD_VETO} on {@code LevelExtractor.getViewBlockingState} (returns {@code null}). */
    public static boolean shouldHideInBlockOverlay() {
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) != 0
            && (fl & LodBridgeCodec.CAM_DETACH_HIDE_IN_BLOCK_OVERLAY) != 0) {
            return true;
        }
        return Mc264EntityTraitsClient.isLocalPlayerPhasing();
    }

    /** {@code HEAD_VETO} (return {@code false}) on {@code EntityRenderDispatcher.shouldRender}. */
    public static boolean shouldVetoEntityRender(Entity entity) {
        if (Mc264EntityGlow.shouldHide(entity)) {
            return true;
        }
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0
            || (fl & LodBridgeCodec.CAM_DETACH_SHOW_LOCAL_PLAYER) != 0
            || (fl & LodBridgeCodec.CAM_DETACH_OUTLINE_LOCAL_PLAYER) != 0
            || entity == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        return mc != null && entity == mc.player;
    }

    /** {@code HEAD_VETO} (return {@code true}) on {@code Minecraft.shouldEntityAppearGlowing(Entity)}. */
    public static boolean shouldForceEntityGlowing(Minecraft mc, Entity entity) {
        if (Mc264EntityGlow.shouldGlow(entity)) {
            return true;
        }
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0
            || (fl & LodBridgeCodec.CAM_DETACH_OUTLINE_LOCAL_PLAYER) == 0
            || mc == null || entity == null) {
            return false;
        }
        return entity == mc.player;
    }

    /** {@code TAIL} on {@code LevelExtractor.extractVisibleEntities}. */
    public static void onExtractVisibleEntitiesTail(DeltaTracker deltaTracker, LevelRenderState lrs) {
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0
            || (fl & LodBridgeCodec.CAM_DETACH_OUTLINE_LOCAL_PLAYER) == 0
            || lrs == null || insidePlayer()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc != null ? mc.player : null;
        if (player == null) {
            return;
        }
        int pid = player.getId();
        int outline = ARGB.opaque(player.getTeamColor());
        boolean found = false;
        for (int i = 0, n = lrs.entityRenderStates.size(); i < n; i++) {
            EntityRenderState st = lrs.entityRenderStates.get(i);
            if (st instanceof AvatarRenderState ars && ars.id == pid) {
                ars.outlineColor = outline;
                found = true;
                break;
            }
        }
        if (!found && mc.getEntityRenderDispatcher() != null) {
            float pt = deltaTracker != null ? deltaTracker.getGameTimeDeltaPartialTick(false) : 1.0f;
            EntityRenderState extracted = mc.getEntityRenderDispatcher().extractEntity(player, pt);
            if (extracted != null) {
                extracted.outlineColor = outline;
                lrs.entityRenderStates.add(extracted);
                lrs.lastEntityRenderStateCount = lrs.entityRenderStates.size();
            }
        }
        lrs.shouldShowEntityOutlines = true;
    }

    /** {@code HEAD_VETO} on {@code AvatarRenderer.submitNameDisplay} (suppresses inventory nametag while detached). */
    public static boolean shouldHideAvatarNameDisplay(AvatarRenderState state) {
        if ((detachFlags & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0 || state == null) {
            return false;
        }
        if (!state.shadowPieces.isEmpty()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.player != null && state.id == mc.player.getId();
    }

    /**
     * {@code TAIL} on {@code FirstPersonHandsAndItems.extractRenderState}.
     *
     * <p>Roll needs no extra {@code PoseStack} rotation here: {@code GameRenderer.renderItemInHand}
     * multiplies {@code PoseStack} by {@code viewRotationMatrix.invert()} and {@code ModelViewStack}
     * by {@code viewRotationMatrix}, so the hand already rolls with the camera in world space
     * (including rolled world-space lighting) while staying anchored to the camera frame on screen.
     */
    public static void onFirstPersonHandsExtract(float partialTick, FirstPersonHandsAndItemsRenderState state) {
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0
            || (fl & LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA) == 0
            || state == null) {
            return;
        }
        float pt = Float.isFinite(partialTick) ? Math.clamp(partialTick, 0.0f, 1.0f) : 1.0f;
        state.viewXRot = livePitch;
        state.viewYRot = liveYaw;
        state.xBob = Mth.lerp(pt, xBobO, xBob);
        state.yBob = Mth.lerp(pt, yBobO, yBob);
    }

    /** {@code HEAD} on {@code FirstPersonHandsAndItemsRenderer.submitHandsWithItems}. */
    public static void onSubmitHandsHead(PlayerRenderState prs) {
        handLightSaved = false;
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0
            || (fl & LodBridgeCodec.CAM_DETACH_HAND_FOLLOW_CAMERA) == 0
            || prs == null || prs.avatarRenderState == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        BlockPos bp = BlockPos.containing(lastInterpX, lastInterpY, lastInterpZ);
        int blockLight = mc.level.getBrightness(LightLayer.BLOCK, bp);
        int skyLight = mc.level.getBrightness(LightLayer.SKY, bp);
        savedHandLightCoords = prs.avatarRenderState.lightCoords;
        handLightSaved = true;
        prs.avatarRenderState.lightCoords = LightCoordsUtil.pack(blockLight, skyLight);
    }

    /** {@code EXIT} on {@code FirstPersonHandsAndItemsRenderer.submitHandsWithItems}. */
    public static void onSubmitHandsExit(PlayerRenderState prs) {
        if (handLightSaved) {
            handLightSaved = false;
            if (prs != null && prs.avatarRenderState != null) {
                prs.avatarRenderState.lightCoords = savedHandLightCoords;
            }
        }
    }

    /**
     * {@code HEAD} on {@code Lightmap.render(LightmapRenderState)}, also called first in
     * {@link RenderpearlFrameAccel#shouldSkipLightmapRender} so dedup hashes the overridden value.
     */
    public static void onLightmapRender(LightmapRenderState state) {
        if (state == null) {
            return;
        }
        float ov = lightmapBrightness;
        int bits = Float.floatToRawIntBits(ov);
        if (bits != lastAppliedLightmapBits) {
            lastAppliedLightmapBits = bits;
            state.needsUpdate = true;
        }
        if (ov >= 0.0f) {
            state.brightness = ov;
        }
    }

    /** Redirects {@code LocalPlayer.turn(double, double)} inside {@code MouseHandler.turnPlayer(double)}. */
    public static void onMouseTurnPlayer(LocalPlayer player, double yawDelta, double pitchDelta) {
        if ((inputCapFlags & LodBridgeCodec.INPUT_CAP_LOOK) == 0) {
            if (player != null) {
                float scale = Mc264FrameReadback.lookSensitivityScale();
                if (scale != 1.0f && Double.isFinite(yawDelta) && Double.isFinite(pitchDelta)) {
                    player.turn(yawDelta * scale, pitchDelta * scale);
                } else {
                    player.turn(yawDelta, pitchDelta);
                }
            }
            return;
        }
        if (!Double.isFinite(yawDelta) || !Double.isFinite(pitchDelta)) {
            return;
        }
        float dy = (float) (yawDelta * 0.15);
        float dp = (float) (pitchDelta * 0.15);
        if (!Float.isFinite(dy) || !Float.isFinite(dp)) {
            return;
        }
        pendingLookYaw += dy;
        pendingLookPitch += dp;
        if (isActive()) {
            liveYaw += dy;
            livePitch = Math.clamp(livePitch + dp, -90.0f, 90.0f);
        }
    }

    /** {@code HEAD_VETO} on {@code KeyMapping.setDown(boolean)} and {@code ToggleKeyMapping.setDown(boolean)}. */
    public static boolean shouldVetoKeySetDown(KeyMapping mapping) {
        if ((inputCapFlags & LodBridgeCodec.INPUT_CAP_FREEZE_SNEAK_TOGGLE) == 0 || mapping == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.options != null && mapping == mc.options.keyShift && mc.options.toggleCrouch().get();
    }

    /** {@code HEAD} on {@code ClientPacketListener.handleMovePlayer}. */
    public static void onServerMoveHead() {
        if (Thread.currentThread() == clientThread) {
            serverMoveDepth++;
        }
    }

    /** {@code EXIT} on {@code ClientPacketListener.handleMovePlayer}. */
    public static void onServerMoveExit() {
        if (Thread.currentThread() == clientThread && serverMoveDepth > 0) {
            serverMoveDepth--;
        }
    }

    /** {@code HEAD_VETO} on {@code LocalPlayer.move(MoverType, Vec3)}. */
    public static boolean shouldVetoLocalPlayerMove(LocalPlayer self) {
        if ((inputCapFlags & LodBridgeCodec.INPUT_CAP_FREEZE_LOCAL_PLAYER) == 0
            || serverMoveDepth > 0 || self == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && self == mc.player) {
            self.setDeltaMovement(Vec3.ZERO);
            return true;
        }
        return false;
    }

    /** {@code HEAD_VETO} on {@code Minecraft.startAttack}, {@code continueAttack}, and {@code pickBlockOrEntity}. */
    public static boolean shouldBlockInteract() {
        return (inputCapFlags & LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT) != 0;
    }

    /** {@code HEAD_OVERRIDE_REF} on {@code MultiPlayerGameMode.useItem} and {@code useItemOn}. */
    public static InteractionResult overrideUseItemOn() {
        return (inputCapFlags & LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT) != 0
            ? InteractionResult.PASS : null;
    }

    /** {@code HEAD_OVERRIDE_REF} on {@code MultiPlayerGameMode.interact}. */
    public static InteractionResult overrideInteractEntity(Player actor, Entity target) {
        int cap = inputCapFlags;
        if ((cap & LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT) != 0) {
            return InteractionResult.PASS;
        }
        if ((cap & LodBridgeCodec.INPUT_CAP_BLOCK_SELF_TARGET) != 0 && isSelfTarget(actor, target)) {
            return InteractionResult.PASS;
        }
        return null;
    }

    /** {@code HEAD_VETO} on {@code MultiPlayerGameMode.attack}. */
    public static boolean shouldVetoAttackEntity(Player actor, Entity target) {
        int cap = inputCapFlags;
        if ((cap & LodBridgeCodec.INPUT_CAP_BLOCK_INTERACT) != 0) {
            return true;
        }
        return (cap & LodBridgeCodec.INPUT_CAP_BLOCK_SELF_TARGET) != 0 && isSelfTarget(actor, target);
    }

    private static boolean isSelfTarget(Player actor, Entity target) {
        if (target == null) {
            return false;
        }
        if (actor != null && target == actor) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        return mc != null && target == mc.player;
    }

    /**
     * Redirects {@code LocalPlayer.raycastHitResult(float, Entity)} inside {@code Minecraft.pick(float)}.
     * Uses vanilla player interaction ranges (never extends reach or spoofs server position).
     */
    public static HitResult onPickRaycast(LocalPlayer player, float partialTick, Entity cameraEntity) {
        int fl = detachFlags;
        if ((fl & LodBridgeCodec.CAM_DETACH_ACTIVE) == 0
            || (fl & LodBridgeCodec.CAM_DETACH_PICK_FROM_CAMERA) == 0
            || player == null || player.level() == null) {
            return player != null ? player.raycastHitResult(partialTick, cameraEntity) : null;
        }
        double pt = Float.isFinite(partialTick) ? Math.clamp(partialTick, 0.0f, 1.0f) : 1.0;
        Vec3 eye = new Vec3(
            Mth.lerp(pt, prevX, curX),
            Mth.lerp(pt, prevY, curY),
            Mth.lerp(pt, prevZ, curZ));
        Vec3 dir = Vec3.directionFromRotation(livePitch, liveYaw);
        double blockRange = player.blockInteractionRange();
        double entityRange = player.entityInteractionRange();
        ItemStack active = player.getActiveItem();
        if (active != null && !active.isEmpty()) {
            AttackRange ar = active.get(DataComponents.ATTACK_RANGE);
            if (ar != null) {
                entityRange = Math.max(entityRange, ar.effectiveMaxRange(player));
            }
        }
        double maxRange = Math.max(blockRange, entityRange);
        Vec3 end = eye.add(dir.scale(maxRange));
        BlockHitResult blockHit = player.level().clip(
            new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        double maxDistSq = maxRange * maxRange;
        double blockDistSq = blockHit.getLocation().distanceToSqr(eye);
        if (blockHit.getType() != HitResult.Type.MISS) {
            maxDistSq = blockDistSq;
            end = eye.add(dir.scale(Math.sqrt(blockDistSq)));
        }
        AABB searchBox = new AABB(eye, end).inflate(1.0);
        boolean blockSelf = (inputCapFlags & LodBridgeCodec.INPUT_CAP_BLOCK_SELF_TARGET) != 0;
        EntityHitResult entHit = ProjectileUtil.getEntityHitResult(
            player, eye, end, searchBox,
            e -> EntitySelector.CAN_BE_PICKED.test(e) && (!blockSelf || e != player),
            maxDistSq);
        if (entHit != null && entHit.getLocation().distanceToSqr(eye) < maxDistSq) {
            return filterHit(entHit, eye, entityRange);
        }
        return filterHit(blockHit, eye, blockRange);
    }

    private static HitResult filterHit(HitResult hit, Vec3 eye, double range) {
        Vec3 loc = hit.getLocation();
        if (!loc.closerThan(eye, range)) {
            Direction dir = Direction.getApproximateNearest(loc.x - eye.x, loc.y - eye.y, loc.z - eye.z);
            return BlockHitResult.miss(loc, dir, BlockPos.containing(loc));
        }
        return hit;
    }
}