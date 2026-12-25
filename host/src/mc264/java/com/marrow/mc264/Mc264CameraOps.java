package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraCtrlSpec;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.RenderFrameSync;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;

/**
 * Client-only controller for {@code Gpu.set_fov}, {@code Gpu.camera_state},
 * {@code Gpu.set_smooth_camera_override}, {@code Gpu.set_hand_hidden}, and
 * {@code Gpu.set_block_outline_hidden} on Minecraft {@code 26.4.1}.
 *
 * <p>Receives composed per-slot overrides from Blood via {@code CMD_MRHI_RESOURCE} sub-op
 * {@link LodBridgeCodec#MRHI_RES_CAMERA_CTRL} ({@code 25}) and {@code HF_OUT_FOV_SCALE},
 * and publishes deduplicated {@link LodBridgeCodec#MGM1_OP_CAMERA_STATE} ({@code 24} B)
 * snapshots onto {@code marrow.gpu_meta_ring}.
 */
public final class Mc264CameraOps {
    private volatile int smoothMode = LodBridgeCodec.SMOOTH_CAMERA_INHERIT;
    private volatile boolean handHidden;
    private volatile boolean blockOutlineHidden;
    private volatile float lastProjScale = 1.0f;
    private volatile float lastHudFovDeg = 70.0f;

    // Render-thread save/restore state for Options.smoothCamera.
    private boolean smoothCameraOwned;
    private boolean savedSmoothCamera;

    // Deduplicated MGM1_OP_CAMERA_STATE publish buffer (render thread only).
    private final byte[] stateBuf = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
    private final byte[] lastPublishedState = new byte[LodBridgeCodec.MGM1_CAMERA_STATE_BYTES];
    private final byte[] pktScratch = new byte[LodBridgeCodec.MRHI_RES_CAMERA_CTRL_BYTES];
    private boolean hasPublishedState;

    /** Returns {@code true} when first-person hands and held items should be suppressed. */
    public boolean isHandHidden() {
        return handHidden;
    }

    /** Returns {@code true} when the vanilla single-block target outline should be suppressed. */
    public boolean isBlockOutlineHidden() {
        return blockOutlineHidden;
    }

    /** Returns the active composed {@code SMOOTH_CAMERA_*} mode ({@code 0..2}). */
    public int smoothMode() {
        return smoothMode;
    }

    /** Returns {@code true} while Marrow owns a saved {@code Options.smoothCamera} value. */
    public boolean isSmoothCameraOwned() {
        return smoothCameraOwned;
    }

    /** Returns the user's saved {@code Options.smoothCamera} value while owned, else {@code current}. */
    public boolean userSmoothCamera(boolean current) {
        return smoothCameraOwned ? savedSmoothCamera : current;
    }

    /** Returns the XY projection-matrix scale factor applied during the current frame. */
    public float lastProjScale() {
        return lastProjScale;
    }

    /** Records {@code CameraRenderState.hudFov} during {@code Camera.extractRenderState}. */
    public void onCameraExtract(CameraRenderState state) {
        if (state != null && Float.isFinite(state.hudFov) && state.hudFov >= 0.0f) {
            this.lastHudFovDeg = state.hudFov;
        }
    }

    /**
     * Converts a linear-degree {@code fovScale} into the exact XY perspective-matrix multiplier
     * {@code tan(baseFov / 2) / tan(effFov / 2)} where {@code effFov = clamp(baseFov * fovScale, 1, 179)}.
     * Returns {@code 1.0f} when {@code fovScale == 1.0f} or either input is invalid.
     */
    public static float computeProjScale(float baseFovDeg, float fovScale) {
        if (!Float.isFinite(baseFovDeg) || baseFovDeg <= 0.0f
            || !Float.isFinite(fovScale) || fovScale <= 0.0f
            || Float.floatToIntBits(fovScale) == Float.floatToIntBits(1.0f)) {
            return 1.0f;
        }
        float safeBase = Math.max(RenderFrameSync.MIN_FOV_DEG, Math.min(RenderFrameSync.MAX_FOV_DEG, baseFovDeg));
        float eff = RenderFrameSync.computeEffectiveFovDeg(safeBase, fovScale);
        if (Float.floatToIntBits(eff) == Float.floatToIntBits(safeBase)) {
            return 1.0f;
        }
        double tanBase = Math.tan(Math.toRadians(safeBase * 0.5));
        double tanEff = Math.tan(Math.toRadians(eff * 0.5));
        if (!(tanEff > 1.0e-6) || !Double.isFinite(tanBase) || !Double.isFinite(tanEff)) {
            return 1.0f;
        }
        double ratio = tanBase / tanEff;
        if (!Double.isFinite(ratio) || ratio <= 0.0) {
            return 1.0f;
        }
        return (float) ratio;
    }

    /**
     * Widens {@code Camera.createCullFrustum}'s FOV when {@code fovScale > 1.0f} (zoom-out) so
     * edge chunks and entities are not over-culled. Leaves {@code Camera.getFov()} unscaled.
     */
    public static float computeCullFov(float camFovDeg, float optionFovDeg, float fovScale) {
        float vanilla = Math.max(camFovDeg, optionFovDeg);
        if (!Float.isFinite(fovScale) || fovScale <= 1.0f) {
            return vanilla;
        }
        float eff = RenderFrameSync.computeEffectiveFovDeg(camFovDeg, fovScale);
        return Math.max(vanilla, eff);
    }

    /**
     * Applies the active {@link RenderFrameSync} FOV scale to {@code proj} inside
     * {@code GameRenderer.renderLevel} with zero 1-frame lag and without touching {@code hudFov}.
     *
     * <p>Because {@code diag(s, s, 1, 1)} commutes with a centered perspective matrix {@code P},
     * {@code proj.scaleLocal(s, s, 1)} equals {@code (P * S) * B} after {@code bobHurt}/{@code bobView}.
     */
    public float applyProjectionScale(RenderFrameSync rfs, Matrix4f proj) {
        if (rfs == null || proj == null) {
            this.lastProjScale = 1.0f;
            return 1.0f;
        }
        float ps = computeProjScale(rfs.getFovDeg(), rfs.getFovScale());
        this.lastProjScale = ps;
        if (Float.floatToIntBits(ps) != Float.floatToIntBits(1.0f)) {
            proj.scaleLocal(ps, ps, 1.0f);
        }
        return ps;
    }

    /**
     * Pure state transition for {@code Options.smoothCamera} save/restore (exposed for unit tests).
     * Returns the new value to assign to {@code Options.smoothCamera}.
     */
    public boolean stepSmoothCamera(boolean currentOption) {
        int mode = this.smoothMode;
        if (mode == LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON || mode == LodBridgeCodec.SMOOTH_CAMERA_FORCE_OFF) {
            if (!this.smoothCameraOwned) {
                this.savedSmoothCamera = currentOption;
                this.smoothCameraOwned = true;
            }
            return mode == LodBridgeCodec.SMOOTH_CAMERA_FORCE_ON;
        }
        if (this.smoothCameraOwned) {
            boolean restored = this.savedSmoothCamera;
            this.smoothCameraOwned = false;
            this.savedSmoothCamera = false;
            return restored;
        }
        return currentOption;
    }

    /** Applies the current {@code smoothMode} to {@code mc.options.smoothCamera} on the render thread. */
    public void applySmoothCamera(Minecraft mc) {
        if (mc == null || mc.options == null) {
            return;
        }
        if (this.smoothMode == LodBridgeCodec.SMOOTH_CAMERA_INHERIT && !this.smoothCameraOwned) {
            return;
        }
        mc.options.smoothCamera = stepSmoothCamera(mc.options.smoothCamera);
    }

    /** Applies a decoded {@link LodBridgeCodec#MRHI_RES_CAMERA_CTRL} packet on the client/render thread. */
    public boolean applyResourcePacket(ByteBuffer bb, Minecraft mc, HostCoreRuntime runtime) {
        if (bb == null || bb.remaining() < LodBridgeCodec.MRHI_RES_CAMERA_CTRL_BYTES) {
            return false;
        }
        ByteBuffer dup = bb.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int len = dup.remaining();
        if (len != LodBridgeCodec.MRHI_RES_CAMERA_CTRL_BYTES) {
            return false;
        }
        dup.get(pktScratch, 0, len);
        CameraCtrlSpec spec = LodBridgeCodec.decodeCameraCtrl(pktScratch, 0, len);
        if (spec == null) {
            return false;
        }
        this.smoothMode = spec.smoothMode();
        this.handHidden = spec.handHidden();
        this.blockOutlineHidden = spec.blockOutlineHidden();
        if (spec.applyFov() && runtime != null) {
            runtime.renderFrameSync().applyFovScale(spec.fovScale());
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, runtime.renderFrameSync().getFovScale());
            }
        }
        applySmoothCamera(mc);
        return true;
    }

    /** Publishes a deduplicated {@link LodBridgeCodec#MGM1_OP_CAMERA_STATE} record before frame hooks. */
    public void syncBeforeHooks(Minecraft mc, HostCoreRuntime runtime) {
        if (mc == null || runtime == null || runtime.isDedicatedServer() || !runtime.isInitialized()) {
            return;
        }
        if (!runtime.isRenderCapActive() && !hasPublishedState) {
            return;
        }
        Camera cam = mc.gameRenderer != null ? mc.gameRenderer.mainCamera() : null;
        Options opts = mc.options;
        boolean init = cam != null && cam.isInitialized();
        float fovDeg = init ? cam.getFov() : 0.0f;
        float optFov = (opts != null && opts.fov() != null) ? opts.fov().get().floatValue() : 70.0f;
        float hudFov = init ? this.lastHudFovDeg : 0.0f;
        int camType = LodBridgeCodec.CAMERA_TYPE_FIRST_PERSON;
        if (opts != null) {
            CameraType ct = opts.getCameraType();
            if (ct == CameraType.THIRD_PERSON_BACK) {
                camType = LodBridgeCodec.CAMERA_TYPE_THIRD_PERSON_BACK;
            } else if (ct == CameraType.THIRD_PERSON_FRONT) {
                camType = LodBridgeCodec.CAMERA_TYPE_THIRD_PERSON_FRONT;
            }
        }
        boolean curSmooth = opts != null && opts.smoothCamera;
        boolean userSmooth = userSmoothCamera(curSmooth);
        int flags = 0;
        if (curSmooth) flags |= LodBridgeCodec.CAMERA_FLAG_SMOOTH;
        if (userSmooth) flags |= LodBridgeCodec.CAMERA_FLAG_USER_SMOOTH;
        if (init) flags |= LodBridgeCodec.CAMERA_FLAG_INITIALIZED;
        if (cam != null && cam.isPanoramicMode()) flags |= LodBridgeCodec.CAMERA_FLAG_PANORAMIC;
        if (cam != null && cam.isDetached()) flags |= LodBridgeCodec.CAMERA_FLAG_DETACHED;
        if (mc.level != null && mc.player != null) flags |= LodBridgeCodec.CAMERA_FLAG_IN_WORLD;
        if (mc.isPaused()) flags |= LodBridgeCodec.CAMERA_FLAG_PAUSED;

        int len = LodBridgeCodec.encodeCameraState(stateBuf, 0, fovDeg, optFov, hudFov, camType, flags);
        if (len == LodBridgeCodec.MGM1_CAMERA_STATE_BYTES) {
            if (!hasPublishedState || !Arrays.equals(stateBuf, lastPublishedState)) {
                if (runtime.publishGpuMetaRecord(stateBuf, 0, len)) {
                    System.arraycopy(stateBuf, 0, lastPublishedState, 0, len);
                    hasPublishedState = true;
                }
            }
        }
    }

    /**
     * Clears all active camera overrides, restores any saved {@code Options.smoothCamera}, and
     * resets {@code RenderFrameSync} and {@code HF_OUT_FOV_SCALE} to {@code 1.0f}.
     */
    public void reset(Minecraft mc, HostCoreRuntime runtime) {
        this.smoothMode = LodBridgeCodec.SMOOTH_CAMERA_INHERIT;
        this.handHidden = false;
        this.blockOutlineHidden = false;
        this.lastProjScale = 1.0f;
        this.lastHudFovDeg = 70.0f;
        this.hasPublishedState = false;
        if (this.smoothCameraOwned) {
            if (mc != null && mc.options != null) {
                mc.options.smoothCamera = this.savedSmoothCamera;
            }
            this.smoothCameraOwned = false;
            this.savedSmoothCamera = false;
        }
        if (runtime != null) {
            runtime.renderFrameSync().applyFovScale(1.0f);
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, 1.0f);
            }
        }
    }
}
