package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

/**
 * Reusable per-frame OpenGL render state holder populated from Minecraft's
 * renderer, together with an immutable {@link Snapshot} view and fail-closed
 * {@link CameraOverride} application for {@code OUT_CAMERA_OVERRIDE}.
 *
 * <p>Populates {@code HF_TERRAIN_ATLAS_TEX}, {@code HF_LIGHTMAP_TEX_ID},
 * {@code HF_EYE_IN_WATER}, true {@code HF_DEPTH_FAR}, {@code HF_RENDER_DISTANCE},
 * camera transforms, and {@code BloodUbo} clip/camera fields. Pure Java 8 with zero external
 * dependencies; wire offsets match {@code packages/core/wire/abi_schema.blood}.
 */
public final class RenderFrameSync {

    // HostFrame offsets (packages/core/wire/abi_schema.blood).
    public static final int HF_OUT_FLAGS = 0x018;
    public static final int HF_PARTIAL_TICK = 0x03C;
    public static final int HF_FOV_DEG = 0x054;
    public static final int HF_MAIN_FBO_ID = 0x058;
    public static final int HF_LIGHTMAP_TEX_ID = 0x0B0;
    public static final int HF_TERRAIN_ATLAS_TEX = 0x0B4;
    public static final int HF_CAM_POS = 0x100;
    public static final int HF_PREV_CAM_POS = 0x118;
    public static final int HF_CAM_YAW = 0x130;
    public static final int HF_CAM_PITCH = 0x134;
    public static final int HF_EYE_IN_WATER = 0x154;
    public static final int HF_DEPTH_FAR = 0x1F4;
    public static final int HF_RENDER_DISTANCE = 0x1F8;
    public static final int HF_GBUFFER_MV = 0x200;
    public static final int HF_GBUFFER_PROJ = 0x240;
    public static final int HF_OUT_FOV_SCALE = 0x360;
    public static final int HF_OUT_FREECAM_ACTIVE = 0x364;
    public static final int HF_OUT_FREECAM_POS = 0x368;
    public static final int HF_OUT_FREECAM_YAW_PITCH = 0x380;
    public static final int HF_BLOOD_UBO = 0x600;
    public static final int UBO_CAM_POS = HF_BLOOD_UBO + 512;
    public static final int UBO_NEAR_PLANE = HF_BLOOD_UBO + 560;
    public static final int UBO_FAR_PLANE = HF_BLOOD_UBO + 564;
    public static final int MIN_HOST_FRAME_READ_BYTES = HF_OUT_FREECAM_YAW_PITCH + 8;
    public static final int MIN_HOST_FRAME_WRITE_BYTES = UBO_FAR_PLANE + 4;

    // Out-flag bit controlling camera override application.
    public static final int OUT_CAMERA_OVERRIDE = 1 << 6;
    public static final int OUT_SET_ANGLES = 1 << 10;

    // Eye submersion flags written to HF_EYE_IN_WATER.
    public static final int EYE_IN_AIR = 0;
    public static final int EYE_IN_WATER = 1;
    public static final int EYE_IN_LAVA = 2;
    public static final int EYE_IN_POWDER_SNOW = 3;

    // Matrix dimensions and safe camera defaults/clamps.
    public static final int MATRIX_FLOATS = 16;
    public static final float DEFAULT_DEPTH_NEAR = 0.05f;
    public static final float DEFAULT_DEPTH_FAR = 256.0f;
    public static final float DEFAULT_FOV_DEG = 70.0f;
    public static final float DEFAULT_FOV_SCALE = 1.0f;
    public static final float MIN_FOV_DEG = 1.0f;
    public static final float MAX_FOV_DEG = 179.0f;
    public static final float MIN_FOV_SCALE = 0.01f;
    public static final float MAX_FOV_SCALE = 4.0f;
    public static final float MIN_PITCH_DEG = -90.0f;
    public static final float MAX_PITCH_DEG = 90.0f;

    /**
     * Immutable camera override payload representing {@code OUT_CAMERA_OVERRIDE}
     * ({@code Gpu.set_camera} and {@code Gpu.set_fov}).
     */
    public static final class CameraOverride {
        /** Inactive default override. */
        public static final CameraOverride INACTIVE =
                new CameraOverride(false, 0.0, 0.0, 0.0, 0.0f, 0.0f, DEFAULT_FOV_SCALE);

        /** True when freecam position and orientation should override the camera. */
        public final boolean active;
        /** World-space camera X coordinate. */
        public final double x;
        /** World-space camera Y coordinate. */
        public final double y;
        /** World-space camera Z coordinate. */
        public final double z;
        /** Camera yaw in degrees. */
        public final float yaw;
        /** Camera pitch in degrees. */
        public final float pitch;
        /** Multiplicative FOV scale (default {@code 1.0f}, matching {@code HF_OUT_FOV_SCALE}). */
        public final float fov;

        /** Creates a camera override record. */
        public CameraOverride(
                boolean active,
                double x,
                double y,
                double z,
                float yaw,
                float pitch,
                float fov) {
            this.active = active;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.fov = fov;
        }

        /**
         * Returns {@code true} when all numeric fields are finite and
         * {@link #fov} is strictly positive.
         */
        public boolean isValid() {
            return Double.isFinite(x)
                    && Double.isFinite(y)
                    && Double.isFinite(z)
                    && Float.isFinite(yaw)
                    && Float.isFinite(pitch)
                    && Float.isFinite(fov)
                    && fov > 0.0f;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof CameraOverride)) {
                return false;
            }
            CameraOverride other = (CameraOverride) obj;
            return active == other.active
                    && Double.doubleToLongBits(x) == Double.doubleToLongBits(other.x)
                    && Double.doubleToLongBits(y) == Double.doubleToLongBits(other.y)
                    && Double.doubleToLongBits(z) == Double.doubleToLongBits(other.z)
                    && Float.floatToIntBits(yaw) == Float.floatToIntBits(other.yaw)
                    && Float.floatToIntBits(pitch) == Float.floatToIntBits(other.pitch)
                    && Float.floatToIntBits(fov) == Float.floatToIntBits(other.fov);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Boolean.valueOf(active),
                    Double.valueOf(x),
                    Double.valueOf(y),
                    Double.valueOf(z),
                    Float.valueOf(yaw),
                    Float.valueOf(pitch),
                    Float.valueOf(fov));
        }

        @Override
        public String toString() {
            return "CameraOverride{active=" + active
                    + ", pos=(" + x + ", " + y + ", " + z + ")"
                    + ", yaw=" + yaw
                    + ", pitch=" + pitch
                    + ", fov=" + fov + "}";
        }
    }

    /** Immutable point-in-time copy of all {@link RenderFrameSync} fields. */
    public static final class Snapshot {
        public final int mainFboId;
        public final int terrainAtlasTexId;
        public final int lightmapTexId;
        public final float depthNear;
        public final float depthFar;
        public final float renderDistanceBlocks;
        public final int eyeInWater;
        public final double camX;
        public final double camY;
        public final double camZ;
        public final double prevCamX;
        public final double prevCamY;
        public final double prevCamZ;
        public final float yaw;
        public final float pitch;
        public final float fovDeg;
        public final float fovScale;
        public final float partialTick;
        public final boolean cameraOverrideActive;
        private final float[] viewProj;
        private final float[] modelView;
        private final float[] projection;

        private Snapshot(RenderFrameSync src) {
            this.mainFboId = src.mainFboId;
            this.terrainAtlasTexId = src.terrainAtlasTexId;
            this.lightmapTexId = src.lightmapTexId;
            this.depthNear = src.depthNear;
            this.depthFar = src.depthFar;
            this.renderDistanceBlocks = src.renderDistanceBlocks;
            this.eyeInWater = src.eyeInWater;
            this.camX = src.camX;
            this.camY = src.camY;
            this.camZ = src.camZ;
            this.prevCamX = src.prevCamX;
            this.prevCamY = src.prevCamY;
            this.prevCamZ = src.prevCamZ;
            this.yaw = src.yaw;
            this.pitch = src.pitch;
            this.fovDeg = src.fovDeg;
            this.fovScale = src.fovScale;
            this.partialTick = src.partialTick;
            this.cameraOverrideActive = src.cameraOverrideActive;
            this.viewProj = Arrays.copyOf(src.viewProj, MATRIX_FLOATS);
            this.modelView = Arrays.copyOf(src.modelView, MATRIX_FLOATS);
            this.projection = Arrays.copyOf(src.projection, MATRIX_FLOATS);
        }

        /** Returns a defensive copy of the 4x4 column-major view-projection matrix. */
        public float[] getViewProjCopy() {
            return Arrays.copyOf(viewProj, MATRIX_FLOATS);
        }

        /** Returns a defensive copy of the 4x4 column-major model-view matrix. */
        public float[] getModelViewCopy() {
            return Arrays.copyOf(modelView, MATRIX_FLOATS);
        }

        /** Returns a defensive copy of the 4x4 column-major projection matrix. */
        public float[] getProjectionCopy() {
            return Arrays.copyOf(projection, MATRIX_FLOATS);
        }
    }

    private int mainFboId;
    private int terrainAtlasTexId;
    private int lightmapTexId;
    private float depthNear = DEFAULT_DEPTH_NEAR;
    private float depthFar = DEFAULT_DEPTH_FAR;
    private float renderDistanceBlocks;
    private int eyeInWater = EYE_IN_AIR;
    private final float[] viewProj = new float[MATRIX_FLOATS];
    private final float[] modelView = new float[MATRIX_FLOATS];
    private final float[] projection = new float[MATRIX_FLOATS];
    private double camX;
    private double camY;
    private double camZ;
    private double prevCamX;
    private double prevCamY;
    private double prevCamZ;
    private boolean hasPrevCam;
    private float yaw;
    private float pitch;
    private float fovDeg = DEFAULT_FOV_DEG;
    private float fovScale = DEFAULT_FOV_SCALE;
    private float partialTick;
    private boolean cameraOverrideActive;
    private CameraOverride activeOverride = CameraOverride.INACTIVE;

    /** Creates a render frame state holder initialized to identity matrices and defaults. */
    public RenderFrameSync() {
        setIdentity(viewProj);
        setIdentity(modelView);
        setIdentity(projection);
    }

    /** Resets all state to defaults and identity matrices. */
    public void reset() {
        mainFboId = 0;
        terrainAtlasTexId = 0;
        lightmapTexId = 0;
        depthNear = DEFAULT_DEPTH_NEAR;
        depthFar = DEFAULT_DEPTH_FAR;
        renderDistanceBlocks = 0.0f;
        eyeInWater = EYE_IN_AIR;
        setIdentity(viewProj);
        setIdentity(modelView);
        setIdentity(projection);
        camX = 0.0;
        camY = 0.0;
        camZ = 0.0;
        prevCamX = 0.0;
        prevCamY = 0.0;
        prevCamZ = 0.0;
        hasPrevCam = false;
        yaw = 0.0f;
        pitch = 0.0f;
        fovDeg = DEFAULT_FOV_DEG;
        fovScale = DEFAULT_FOV_SCALE;
        partialTick = 0.0f;
        cameraOverrideActive = false;
        activeOverride = CameraOverride.INACTIVE;
    }

    /** Clears world-space camera pose, history, submersion, and active camera override. */
    public void clearCamera() {
        camX = 0.0;
        camY = 0.0;
        camZ = 0.0;
        prevCamX = 0.0;
        prevCamY = 0.0;
        prevCamZ = 0.0;
        hasPrevCam = false;
        yaw = 0.0f;
        pitch = 0.0f;
        eyeInWater = EYE_IN_AIR;
        cameraOverrideActive = false;
        activeOverride = CameraOverride.INACTIVE;
    }

    /** Sets OpenGL framebuffer and texture IDs, clamping negative handles to {@code 0}. */
    public void setTargets(int mainFboId, int terrainAtlasTexId, int lightmapTexId) {
        this.mainFboId = Math.max(0, mainFboId);
        this.terrainAtlasTexId = Math.max(0, terrainAtlasTexId);
        this.lightmapTexId = Math.max(0, lightmapTexId);
    }

    /** Sets the main scene OpenGL framebuffer ID (clamped {@code >= 0}). */
    public void setMainFboId(int mainFboId) {
        this.mainFboId = Math.max(0, mainFboId);
    }

    /** Sets the stitched terrain atlas OpenGL texture ID (clamped {@code >= 0}). */
    public void setTerrainAtlasTexId(int terrainAtlasTexId) {
        this.terrainAtlasTexId = Math.max(0, terrainAtlasTexId);
    }

    /** Sets the lightmap OpenGL texture ID (clamped {@code >= 0}). */
    public void setLightmapTexId(int lightmapTexId) {
        this.lightmapTexId = Math.max(0, lightmapTexId);
    }

    /** Returns {@code true} when both terrain atlas and lightmap handles are non-zero. */
    public boolean hasValidTextures() {
        return terrainAtlasTexId > 0 && lightmapTexId > 0;
    }

    /**
     * Updates near and far clip distances. Fails closed and returns
     * {@code false} if either value is non-finite, {@code depthNear <= 0}, or
     * {@code depthFar <= depthNear}.
     */
    public boolean setDepthRange(float depthNear, float depthFar) {
        if (!Float.isFinite(depthNear)
                || !Float.isFinite(depthFar)
                || depthNear <= 0.0f
                || depthFar <= depthNear) {
            return false;
        }
        this.depthNear = depthNear;
        this.depthFar = depthFar;
        return true;
    }

    /**
     * Computes Minecraft's true far clip distance from render distance in chunks
     * ({@code max(1, chunks) * 16.0f * 4.0f}), avoiding a hardcoded {@code 256.0f}.
     */
    public static float computeDepthFarFromRenderDistance(int renderDistanceChunks) {
        int chunks = Math.max(1, renderDistanceChunks);
        return (float) chunks * 16.0f * 4.0f;
    }

    /**
     * Sets the chunk render distance in blocks ({@code chunks * 16.0f}) written to
     * {@link #HF_RENDER_DISTANCE}. Non-finite ({@code NaN} or infinite) or non-positive
     * values are sanitized to {@code 0.0f}.
     */
    public void setRenderDistanceBlocks(float renderDistanceBlocks) {
        this.renderDistanceBlocks =
                (Float.isFinite(renderDistanceBlocks) && renderDistanceBlocks > 0.0f)
                        ? renderDistanceBlocks
                        : 0.0f;
    }

    /** Sets the eye fluid submersion code ({@code 0 = air}, clamped {@code >= 0}). */
    public void setEyeInWater(int eyeInWater) {
        this.eyeInWater = Math.max(0, eyeInWater);
    }

    /** Returns {@code true} when the camera eye is submerged in any fluid. */
    public boolean isEyeInWater() {
        return eyeInWater != EYE_IN_AIR;
    }

    /**
     * Updates camera world position and orientation if all values are finite,
     * advancing {@code prevCam} from the previous position and clamping pitch
     * to {@code [-90, 90]}. Returns {@code false} without mutating on non-finite input.
     */
    public boolean setCamera(double camX, double camY, double camZ, float yaw, float pitch) {
        if (!Double.isFinite(camX)
                || !Double.isFinite(camY)
                || !Double.isFinite(camZ)
                || !Float.isFinite(yaw)
                || !Float.isFinite(pitch)) {
            return false;
        }
        if (hasPrevCam) {
            this.prevCamX = this.camX;
            this.prevCamY = this.camY;
            this.prevCamZ = this.camZ;
        } else {
            this.prevCamX = camX;
            this.prevCamY = camY;
            this.prevCamZ = camZ;
            this.hasPrevCam = true;
        }
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.yaw = yaw;
        this.pitch = clampPitch(pitch);
        return true;
    }

    /** Updates base vertical FOV in degrees, clamped to {@code [1, 179]}. */
    public boolean setFovDeg(float fovDeg) {
        if (!Float.isFinite(fovDeg) || fovDeg <= 0.0f) {
            return false;
        }
        this.fovDeg = clamp(fovDeg, MIN_FOV_DEG, MAX_FOV_DEG);
        return true;
    }

    /** Updates sub-tick interpolation factor, clamped to {@code [0, 1]}. */
    public boolean setPartialTick(float partialTick) {
        if (!Float.isFinite(partialTick)) {
            return false;
        }
        this.partialTick = clamp(partialTick, 0.0f, 1.0f);
        return true;
    }

    /** Copies a 16-float column-major view-projection matrix if all entries are finite. */
    public boolean setViewProj(float[] src) {
        return setViewProj(src, 0);
    }

    /** Copies a 16-float column-major view-projection matrix if all entries are finite. */
    public boolean setViewProj(float[] src, int offset) {
        return copyFiniteMatrix(src, offset, viewProj);
    }

    /** Copies a 16-float column-major model-view matrix if all entries are finite. */
    public boolean setModelView(float[] src) {
        return setModelView(src, 0);
    }

    /** Copies a 16-float column-major model-view matrix if all entries are finite. */
    public boolean setModelView(float[] src, int offset) {
        return copyFiniteMatrix(src, offset, modelView);
    }

    /** Copies a 16-float column-major projection matrix if all entries are finite. */
    public boolean setProjection(float[] src) {
        return setProjection(src, 0);
    }

    /** Copies a 16-float column-major projection matrix if all entries are finite. */
    public boolean setProjection(float[] src, int offset) {
        return copyFiniteMatrix(src, offset, projection);
    }

    /**
     * Applies a multiplicative FOV override scale ({@code Gpu.set_fov}).
     * Fails closed and returns {@code false} on non-finite or non-positive values.
     */
    public boolean applyFovScale(float scale) {
        if (!Float.isFinite(scale) || scale <= 0.0f) {
            return false;
        }
        this.fovScale = clampFovScale(scale);
        return true;
    }

    /**
     * Applies a {@link CameraOverride} atomically. Returns {@code false} without
     * modifying camera state if {@code override} is {@code null}, inactive, or
     * contains any {@code NaN}, infinite, or non-positive {@code fov} value.
     */
    public boolean applyCameraOverride(CameraOverride override) {
        if (override == null || !override.active) {
            cameraOverrideActive = false;
            activeOverride = CameraOverride.INACTIVE;
            return false;
        }
        if (!override.isValid()) {
            return false;
        }
        float clampedPitch = clampPitch(override.pitch);
        float clampedFovScale = clampFovScale(override.fov);
        this.camX = override.x;
        this.camY = override.y;
        this.camZ = override.z;
        this.yaw = override.yaw;
        this.pitch = clampedPitch;
        this.fovScale = clampedFovScale;
        this.cameraOverrideActive = true;
        if (Float.floatToIntBits(override.pitch) == Float.floatToIntBits(clampedPitch)
                && Float.floatToIntBits(override.fov) == Float.floatToIntBits(clampedFovScale)) {
            this.activeOverride = override;
        } else {
            this.activeOverride = reuseOrCreateOverride(
                    this.camX, this.camY, this.camZ, this.yaw, clampedPitch, clampedFovScale);
        }
        return true;
    }

    /**
     * Reads {@code HF_OUT_FLAGS}, {@code HF_OUT_FOV_SCALE}, and
     * {@code HF_OUT_FREECAM_*} from a little-endian {@code HostFrame} buffer
     * and applies FOV scale plus any active {@code OUT_CAMERA_OVERRIDE}.
     * For active camera-override frames, validates the full payload before
     * updating {@code fovScale} and clears both override fields on rejection so
     * a stale pose cannot remain active.
     *
     * @return {@code true} if an active, valid freecam camera override was applied
     */
    public boolean applyOverridesFromHostFrame(ByteBuffer frame, int baseOffset) {
        checkReadBuffer(frame, baseOffset);
        float rawFovScale = getFloatLe(frame, baseOffset + HF_OUT_FOV_SCALE);
        int outFlags = getIntLe(frame, baseOffset + HF_OUT_FLAGS);
        int freecamFlag = getIntLe(frame, baseOffset + HF_OUT_FREECAM_ACTIVE);
        if (((outFlags & OUT_CAMERA_OVERRIDE) == 0) || (freecamFlag == 0)) {
            applyFovScale(rawFovScale);
            cameraOverrideActive = false;
            activeOverride = CameraOverride.INACTIVE;
            return false;
        }
        double x = getDoubleLe(frame, baseOffset + HF_OUT_FREECAM_POS);
        double y = getDoubleLe(frame, baseOffset + HF_OUT_FREECAM_POS + 8);
        double z = getDoubleLe(frame, baseOffset + HF_OUT_FREECAM_POS + 16);
        float yawVal = getFloatLe(frame, baseOffset + HF_OUT_FREECAM_YAW_PITCH);
        float pitchVal = getFloatLe(frame, baseOffset + HF_OUT_FREECAM_YAW_PITCH + 4);
        if (!Double.isFinite(x)
                || !Double.isFinite(y)
                || !Double.isFinite(z)
                || !Float.isFinite(yawVal)
                || !Float.isFinite(pitchVal)
                || !Float.isFinite(rawFovScale)
                || rawFovScale <= 0.0f) {
            cameraOverrideActive = false;
            activeOverride = CameraOverride.INACTIVE;
            return false;
        }
        float clampedPitch = clampPitch(pitchVal);
        float clampedFovScale = clampFovScale(rawFovScale);
        this.camX = x;
        this.camY = y;
        this.camZ = z;
        this.yaw = yawVal;
        this.pitch = clampedPitch;
        this.fovScale = clampedFovScale;
        this.cameraOverrideActive = true;
        this.activeOverride = reuseOrCreateOverride(x, y, z, yawVal, clampedPitch, clampedFovScale);
        return true;
    }

    private CameraOverride reuseOrCreateOverride(
            double x, double y, double z, float yawVal, float clampedPitch, float clampedFovScale) {
        CameraOverride cur = this.activeOverride;
        if (cur != null
                && cur.active
                && Double.doubleToLongBits(cur.x) == Double.doubleToLongBits(x)
                && Double.doubleToLongBits(cur.y) == Double.doubleToLongBits(y)
                && Double.doubleToLongBits(cur.z) == Double.doubleToLongBits(z)
                && Float.floatToIntBits(cur.yaw) == Float.floatToIntBits(yawVal)
                && Float.floatToIntBits(cur.pitch) == Float.floatToIntBits(clampedPitch)
                && Float.floatToIntBits(cur.fov) == Float.floatToIntBits(clampedFovScale)) {
            return cur;
        }
        return new CameraOverride(true, x, y, z, yawVal, clampedPitch, clampedFovScale);
    }

    /** Reads a {@link CameraOverride} snapshot from a {@code HostFrame} buffer. */
    public static CameraOverride readCameraOverride(ByteBuffer frame, int baseOffset) {
        checkReadBuffer(frame, baseOffset);
        int outFlags = getIntLe(frame, baseOffset + HF_OUT_FLAGS);
        int freecamFlag = getIntLe(frame, baseOffset + HF_OUT_FREECAM_ACTIVE);
        boolean active = ((outFlags & OUT_CAMERA_OVERRIDE) != 0) && (freecamFlag != 0);
        float rawFovScale = getFloatLe(frame, baseOffset + HF_OUT_FOV_SCALE);
        double x = getDoubleLe(frame, baseOffset + HF_OUT_FREECAM_POS);
        double y = getDoubleLe(frame, baseOffset + HF_OUT_FREECAM_POS + 8);
        double z = getDoubleLe(frame, baseOffset + HF_OUT_FREECAM_POS + 16);
        float yaw = getFloatLe(frame, baseOffset + HF_OUT_FREECAM_YAW_PITCH);
        float pitch = getFloatLe(frame, baseOffset + HF_OUT_FREECAM_YAW_PITCH + 4);
        return new CameraOverride(active, x, y, z, yaw, pitch, rawFovScale);
    }

    /**
     * Writes the current render state into a {@code HostFrame} buffer (and its
     * embedded {@code BloodUbo} camera/clip slots) in little-endian byte order
     * without changing buffer position, limit, or byte order.
     */
    public void writeToHostFrame(ByteBuffer frame, int baseOffset) {
        if (frame == null) {
            throw new IllegalArgumentException("frame must not be null");
        }
        if (baseOffset < 0 || baseOffset > frame.limit() - MIN_HOST_FRAME_WRITE_BYTES) {
            throw new IllegalArgumentException("frame buffer too small for HostFrame render fields");
        }
        putFloatLe(frame, baseOffset + HF_PARTIAL_TICK, partialTick);
        putFloatLe(frame, baseOffset + HF_FOV_DEG, fovDeg);
        putIntLe(frame, baseOffset + HF_MAIN_FBO_ID, mainFboId);
        putIntLe(frame, baseOffset + HF_LIGHTMAP_TEX_ID, lightmapTexId);
        putIntLe(frame, baseOffset + HF_TERRAIN_ATLAS_TEX, terrainAtlasTexId);
        putDoubleLe(frame, baseOffset + HF_CAM_POS, camX);
        putDoubleLe(frame, baseOffset + HF_CAM_POS + 8, camY);
        putDoubleLe(frame, baseOffset + HF_CAM_POS + 16, camZ);
        putDoubleLe(frame, baseOffset + HF_PREV_CAM_POS, prevCamX);
        putDoubleLe(frame, baseOffset + HF_PREV_CAM_POS + 8, prevCamY);
        putDoubleLe(frame, baseOffset + HF_PREV_CAM_POS + 16, prevCamZ);
        putFloatLe(frame, baseOffset + HF_CAM_YAW, yaw);
        putFloatLe(frame, baseOffset + HF_CAM_PITCH, pitch);
        putIntLe(frame, baseOffset + HF_EYE_IN_WATER, eyeInWater);
        putFloatLe(frame, baseOffset + HF_DEPTH_FAR, depthFar);
        putFloatLe(frame, baseOffset + HF_RENDER_DISTANCE, renderDistanceBlocks);
        writeMatrixLe(frame, baseOffset + HF_GBUFFER_MV, modelView);
        writeMatrixLe(frame, baseOffset + HF_GBUFFER_PROJ, projection);
        putFloatLe(frame, baseOffset + UBO_CAM_POS, (float) camX);
        putFloatLe(frame, baseOffset + UBO_CAM_POS + 4, (float) camY);
        putFloatLe(frame, baseOffset + UBO_CAM_POS + 8, (float) camZ);
        putFloatLe(frame, baseOffset + UBO_NEAR_PLANE, depthNear);
        putFloatLe(frame, baseOffset + UBO_FAR_PLANE, depthFar);
    }

    /** Returns an immutable snapshot of all current fields and matrices. */
    public Snapshot toImmutableSnapshot() {
        return new Snapshot(this);
    }

    /** Returns effective vertical FOV in degrees after applying {@code fovScale}. */
    public float getEffectiveFovDeg() {
        return computeEffectiveFovDeg(fovDeg, fovScale);
    }

    /** Multiplies {@code baseFovDeg} by {@code fovScale}, clamped to {@code [1, 179]}. */
    public static float computeEffectiveFovDeg(float baseFovDeg, float fovScale) {
        if (!Float.isFinite(baseFovDeg) || baseFovDeg <= 0.0f) {
            return DEFAULT_FOV_DEG;
        }
        float safeBase = clamp(baseFovDeg, MIN_FOV_DEG, MAX_FOV_DEG);
        if (!Float.isFinite(fovScale) || fovScale <= 0.0f) {
            return safeBase;
        }
        return clamp(safeBase * clampFovScale(fovScale), MIN_FOV_DEG, MAX_FOV_DEG);
    }

    /** Returns the main scene framebuffer object handle. */
    public int getMainFboId() {
        return mainFboId;
    }

    /** Returns the stitched terrain atlas OpenGL texture handle. */
    public int getTerrainAtlasTexId() {
        return terrainAtlasTexId;
    }

    /** Returns the lightmap OpenGL texture handle. */
    public int getLightmapTexId() {
        return lightmapTexId;
    }

    /** Returns the near clip plane distance. */
    public float getDepthNear() {
        return depthNear;
    }

    /** Returns the far clip plane distance. */
    public float getDepthFar() {
        return depthFar;
    }

    /** Returns the chunk render distance in blocks ({@code 0.0f} when unset or invalid). */
    public float getRenderDistanceBlocks() {
        return renderDistanceBlocks;
    }

    /** Returns the eye fluid submersion code ({@code 0 = air}). */
    public int getEyeInWater() {
        return eyeInWater;
    }

    /** Returns the camera world-space X coordinate. */
    public double getCamX() {
        return camX;
    }

    /** Returns the camera world-space Y coordinate. */
    public double getCamY() {
        return camY;
    }

    /** Returns the camera world-space Z coordinate. */
    public double getCamZ() {
        return camZ;
    }

    /** Returns the previous camera world-space X coordinate. */
    public double getPrevCamX() {
        return prevCamX;
    }

    /** Returns the previous camera world-space Y coordinate. */
    public double getPrevCamY() {
        return prevCamY;
    }

    /** Returns the previous camera world-space Z coordinate. */
    public double getPrevCamZ() {
        return prevCamZ;
    }

    /** Returns the camera yaw in degrees. */
    public float getYaw() {
        return yaw;
    }

    /** Returns the camera pitch in degrees in {@code [-90, 90]}. */
    public float getPitch() {
        return pitch;
    }

    /** Returns the base vertical FOV in degrees. */
    public float getFovDeg() {
        return fovDeg;
    }

    /** Returns the active multiplicative FOV scale. */
    public float getFovScale() {
        return fovScale;
    }

    /** Returns the sub-tick interpolation factor in {@code [0, 1]}. */
    public float getPartialTick() {
        return partialTick;
    }

    /** Returns {@code true} when a freecam {@link CameraOverride} is active. */
    public boolean isCameraOverrideActive() {
        return cameraOverrideActive;
    }

    /** Returns the active {@link CameraOverride}, or {@link CameraOverride#INACTIVE}. */
    public CameraOverride getActiveOverride() {
        return activeOverride;
    }

    /** Returns a defensive copy of the 4x4 column-major view-projection matrix. */
    public float[] getViewProjCopy() {
        return Arrays.copyOf(viewProj, MATRIX_FLOATS);
    }

    /** Copies the 4x4 column-major view-projection matrix into {@code dst}. */
    public void copyViewProj(float[] dst, int offset) {
        checkMatrixArray(dst, offset, "dst");
        System.arraycopy(viewProj, 0, dst, offset, MATRIX_FLOATS);
    }

    /** Returns a defensive copy of the 4x4 column-major model-view matrix. */
    public float[] getModelViewCopy() {
        return Arrays.copyOf(modelView, MATRIX_FLOATS);
    }

    /** Copies the 4x4 column-major model-view matrix into {@code dst}. */
    public void copyModelView(float[] dst, int offset) {
        checkMatrixArray(dst, offset, "dst");
        System.arraycopy(modelView, 0, dst, offset, MATRIX_FLOATS);
    }

    /** Returns a defensive copy of the 4x4 column-major projection matrix. */
    public float[] getProjectionCopy() {
        return Arrays.copyOf(projection, MATRIX_FLOATS);
    }

    /** Copies the 4x4 column-major projection matrix into {@code dst}. */
    public void copyProjection(float[] dst, int offset) {
        checkMatrixArray(dst, offset, "dst");
        System.arraycopy(projection, 0, dst, offset, MATRIX_FLOATS);
    }

    private static boolean copyFiniteMatrix(float[] src, int offset, float[] dst) {
        checkMatrixArray(src, offset, "src");
        for (int i = 0; i < MATRIX_FLOATS; i++) {
            if (!Float.isFinite(src[offset + i])) {
                return false;
            }
        }
        System.arraycopy(src, offset, dst, 0, MATRIX_FLOATS);
        return true;
    }

    private static void checkMatrixArray(float[] arr, int offset, String name) {
        if (arr == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
        if (offset < 0 || offset > arr.length - MATRIX_FLOATS) {
            throw new IllegalArgumentException(name + " must hold at least 16 floats at offset");
        }
    }

    private static void checkReadBuffer(ByteBuffer frame, int baseOffset) {
        if (frame == null) {
            throw new IllegalArgumentException("frame must not be null");
        }
        if (baseOffset < 0 || baseOffset > frame.limit() - MIN_HOST_FRAME_READ_BYTES) {
            throw new IllegalArgumentException("frame buffer too small for HostFrame override fields");
        }
    }

    private static void setIdentity(float[] m) {
        Arrays.fill(m, 0.0f);
        m[0] = 1.0f;
        m[5] = 1.0f;
        m[10] = 1.0f;
        m[15] = 1.0f;
    }

    private static float clampPitch(float pitch) {
        return clamp(pitch, MIN_PITCH_DEG, MAX_PITCH_DEG);
    }

    private static float clampFovScale(float scale) {
        return clamp(scale, MIN_FOV_SCALE, MAX_FOV_SCALE);
    }

    private static float clamp(float value, float min, float max) {
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    private static void writeMatrixLe(ByteBuffer buf, int offset, float[] m) {
        for (int i = 0; i < MATRIX_FLOATS; i++) {
            putFloatLe(buf, offset + i * 4, m[i]);
        }
    }

    private static void putIntLe(ByteBuffer buf, int offset, int value) {
        buf.putInt(offset, buf.order() == ByteOrder.LITTLE_ENDIAN ? value : Integer.reverseBytes(value));
    }

    private static void putFloatLe(ByteBuffer buf, int offset, float value) {
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            buf.putFloat(offset, value);
        } else {
            buf.putInt(offset, Integer.reverseBytes(Float.floatToIntBits(value)));
        }
    }

    private static void putDoubleLe(ByteBuffer buf, int offset, double value) {
        long bits = Double.doubleToLongBits(value);
        buf.putLong(offset, buf.order() == ByteOrder.LITTLE_ENDIAN ? bits : Long.reverseBytes(bits));
    }

    private static int getIntLe(ByteBuffer buf, int offset) {
        int raw = buf.getInt(offset);
        return buf.order() == ByteOrder.LITTLE_ENDIAN ? raw : Integer.reverseBytes(raw);
    }

    private static float getFloatLe(ByteBuffer buf, int offset) {
        return Float.intBitsToFloat(getIntLe(buf, offset));
    }

    private static double getDoubleLe(ByteBuffer buf, int offset) {
        long raw = buf.getLong(offset);
        return Double.longBitsToDouble(buf.order() == ByteOrder.LITTLE_ENDIAN ? raw : Long.reverseBytes(raw));
    }
}
