package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.FogOverrideSpec;
import com.marrow.mc264.bloodstream.BloodstreamEngine;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * Client-only controller for {@code Gpu.set_far_plane}, {@code Gpu.atmosphere_info},
 * {@code Gpu.set_fog_override}, and {@code Gpu.set_cloud_range} on Minecraft {@code 26.4.1}.
 *
 * <p>Receives composed overrides from Blood via {@code CMD_MRHI_RESOURCE} sub-ops {@code 22..24},
 * applies them with zero overhead when unset, and publishes deduplicated unmodified
 * {@code MGM1_OP_ATMOSPHERE_INFO} ({@code 108} B) snapshots onto {@code marrow.gpu_meta_ring}.
 * External {@code BSZP} {@code .zip} shaderpacks are left on vanilla far-plane, fog, and cloud range
 * until {@code dh_terrain}/{@code dh_water} lowering lands.
 */
public final class Mc264Atmosphere {
    private volatile float activeFarPlane;
    private volatile FogOverrideSpec activeFog = FogOverrideSpec.EMPTY;
    private volatile int activeCloudRange;

    // Render-thread snapshot state.
    private float lastVanillaDepthFar;
    private float lastActiveDepthFar;
    private boolean hasCapturedDepthFar;
    private int lastAppliedCloudRange = -1;
    private boolean wasCloudOverridden;

    private final byte[] atmoBuf = new byte[LodBridgeCodec.MGM1_ATMOSPHERE_INFO_BYTES];
    private final byte[] lastPublishedAtmo = new byte[LodBridgeCodec.MGM1_ATMOSPHERE_INFO_BYTES];
    private boolean hasPublishedAtmo;

    // Latest unmodified vanilla atmosphere snapshot copied into RenderpearlWorldBridge's FrameUbo (render thread only).
    private boolean hasSnapshot;
    private float snapFogR, snapFogG, snapFogB, snapFogA;
    private float snapSkyR, snapSkyG, snapSkyB, snapSunAngle;
    private float snapSrR, snapSrG, snapSrB, snapSrA;
    private float snapEnvStart, snapEnvEnd, snapRdStart, snapRdEnd;
    private float snapSkyEnd, snapCloudEnd, snapCloudHeight, snapRainBrightness;
    private float snapVanillaFar, snapActiveFar, snapDayTime01, snapStarBrightness, snapMoonAngle;
    private int snapCloudColorArgb, snapRenderDist, snapCloudRange, snapFogType, snapFlags;

    /** Returns {@code true} when any override is active or a prior cloud-range override must be reverted. */
    public boolean hasAnyOverrideOrAppliedCloud() {
        return activeFarPlane > 0.0f
            || activeFog.mask() != 0
            || activeCloudRange > 0
            || wasCloudOverridden;
    }

    /** Returns the currently active composed far-plane override in blocks ({@code 0.0f} when unset). */
    public float activeFarPlane() {
        return activeFarPlane;
    }

    /** Returns the currently active composed fog override. */
    public FogOverrideSpec activeFog() {
        return activeFog;
    }

    /** Returns the currently active composed cloud-range override in chunks ({@code 0} when unset). */
    public int activeCloudRange() {
        return activeCloudRange;
    }

    /** Applies an inline {@code CMD_MRHI_RESOURCE} sub-op {@code 22}, {@code 23}, or {@code 24} packet. */
    public boolean applyResourcePacket(ByteBuffer raw) {
        if (raw == null || raw.remaining() < LodBridgeCodec.MRHI_RES_ATMO_SCALAR_BYTES) {
            return false;
        }
        ByteBuffer bb = raw.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        int sub = bb.getInt(base);
        if (sub == LodBridgeCodec.MRHI_RES_FAR_PLANE) {
            float far = bb.getFloat(base + 8);
            if (!LodBridgeCodec.isValidFarPlane(far)) {
                return false;
            }
            this.activeFarPlane = far == 0.0f ? 0.0f : far;
            return true;
        }
        if (sub == LodBridgeCodec.MRHI_RES_FOG_OVERRIDE) {
            FogOverrideSpec ov = LodBridgeCodec.decodeMrhiFogOverride(bb);
            if (ov == null) {
                return false;
            }
            this.activeFog = ov.mask() == 0 ? FogOverrideSpec.EMPTY : ov;
            return true;
        }
        if (sub == LodBridgeCodec.MRHI_RES_CLOUD_RANGE) {
            int chunks = bb.getInt(base + 8);
            this.activeCloudRange = LodBridgeCodec.clampCloudRange(chunks);
            return true;
        }
        return false;
    }

    /**
     * Redirect target for {@code Camera.update}'s {@code Math.max(rd * 64, cloudRange * 16)}.
     * Leaves {@code vanilla} bit-identical when no override is active or a {@code BSZP} pack is active.
     */
    public float applyDepthFar(float vanilla, boolean bszpActive) {
        this.lastVanillaDepthFar = vanilla;
        this.hasCapturedDepthFar = true;
        float result = computeEffectiveDepthFar(vanilla, this.activeFarPlane, this.activeCloudRange, bszpActive);
        this.lastActiveDepthFar = result;
        return result;
    }

    /** Pure helper computing the effective camera far clip in blocks. */
    public static float computeEffectiveDepthFar(
        float vanilla, float farOverride, int cloudRangeOverride, boolean bszpActive
    ) {
        if (bszpActive) {
            return vanilla;
        }
        float out = vanilla;
        if (farOverride > 0.0f && Float.isFinite(farOverride)) {
            out = Math.max(out, Math.min(farOverride, LodBridgeCodec.FAR_PLANE_MAX_BLOCKS));
        }
        if (cloudRangeOverride > 0) {
            int clamped = LodBridgeCodec.clampCloudRange(cloudRangeOverride);
            out = Math.max(out, clamped * 16.0f);
        }
        return out;
    }

    /** Maps Minecraft {@link FogType} to stable SDK {@code FOG_TYPE_*} codes ({@code 0 = NONE}). */
    public static int mapFogType(FogType fogType) {
        if (fogType == null) {
            return LodBridgeCodec.FOG_TYPE_NONE;
        }
        return switch (fogType) {
            case NONE -> LodBridgeCodec.FOG_TYPE_NONE;
            case WATER -> LodBridgeCodec.FOG_TYPE_WATER;
            case LAVA -> LodBridgeCodec.FOG_TYPE_LAVA;
            case POWDER_SNOW -> LodBridgeCodec.FOG_TYPE_POWDER_SNOW;
            case ATMOSPHERIC -> LodBridgeCodec.FOG_TYPE_ATMOSPHERIC;
        };
    }

    /**
     * Applies {@code ov} to {@code fogData} in-place. Preserves water, lava, powder-snow, and
     * blindness/darkness fog unless the field's {@code FOG_FLAG_INCLUDE_FLUID} bit is set.
     *
     * @return {@code true} if at least one field of {@code fogData} was modified.
     */
    public static boolean applyFogOverride(
        FogData fogData, FogOverrideSpec ov, FogType fogType, boolean mobEffectFog, boolean bszpActive
    ) {
        if (fogData == null || ov == null || ov.mask() == 0 || bszpActive) {
            return false;
        }
        boolean clearAir = (fogType == null || fogType == FogType.NONE) && !mobEffectFog;
        int effMask = clearAir ? (ov.mask() & LodBridgeCodec.FOG_FLAG_FIELDS_MASK) : (ov.fluidMask() & ov.mask());
        if (effMask == 0) {
            return false;
        }
        if ((effMask & LodBridgeCodec.FOG_FLAG_RD_RANGE) != 0) {
            fogData.renderDistanceStart = ov.rdStart();
            fogData.renderDistanceEnd = ov.rdEnd();
        }
        if ((effMask & LodBridgeCodec.FOG_FLAG_ENV_RANGE) != 0) {
            fogData.environmentalStart = ov.envStart();
            fogData.environmentalEnd = ov.envEnd();
        }
        if ((effMask & LodBridgeCodec.FOG_FLAG_SKY_END) != 0) {
            fogData.skyEnd = ov.skyEnd();
        }
        if ((effMask & LodBridgeCodec.FOG_FLAG_CLOUD_END) != 0) {
            fogData.cloudEnd = ov.cloudEnd();
        }
        if ((effMask & LodBridgeCodec.FOG_FLAG_COLOR) != 0 && fogData.color != null) {
            float t = Math.max(0.0f, Math.min(1.0f, ov.colorBlend()));
            if (t > 0.0f) {
                Vector4f c = fogData.color;
                c.x = c.x + (ov.colorR() - c.x) * t;
                c.y = c.y + (ov.colorG() - c.y) * t;
                c.z = c.z + (ov.colorB() - c.z) * t;
                c.w = c.w + (ov.colorA() - c.w) * t;
            }
        }
        return true;
    }

    /**
     * Head hook on {@code FogRenderer.updateBuffer(FogData)}: snapshots unmodified vanilla
     * atmosphere state onto {@code MGM1} op {@code 2}, applies {@link FogOverrideSpec}, and applies
     * any {@code set_cloud_range} override to {@link OptionsRenderState#cloudRange} before
     * {@code LevelRenderer.render} runs.
     */
    public void onFogUpdateBuffer(
        Minecraft mc, HostCoreRuntime runtime, BloodstreamEngine bs, FogData fogData
    ) {
        if (mc == null || mc.gameRenderer == null || runtime == null || fogData == null) {
            return;
        }
        GameRenderState grs = mc.gameRenderer.gameRenderState();
        if (grs == null) {
            return;
        }
        LevelRenderState lrs = grs.levelRenderState;
        OptionsRenderState opts = grs.optionsRenderState;
        CameraRenderState cam = lrs != null ? lrs.cameraRenderState : null;
        SkyRenderState sky = lrs != null ? lrs.skyRenderState : null;

        boolean bsNative = bs != null && bs.isNativeActive();
        boolean bsZip = bs != null && bs.isZipActive();
        boolean bsAny = bsNative || bsZip;
        int rd = opts != null ? opts.renderDistance : 0;
        int vanillaCloudRange = opts != null ? opts.cloudRange : 0;
        float vanillaFar = hasCapturedDepthFar
            ? lastVanillaDepthFar
            : Math.max(rd * 16.0f * 4.0f, vanillaCloudRange * 16.0f);
        float activeFar = cam != null ? cam.depthFar : (hasCapturedDepthFar ? lastActiveDepthFar : vanillaFar);
        FogType fogType = cam != null ? cam.fogType : FogType.NONE;

        if (runtime.isRenderCapActive()) {
            int flags = 0;
            if (opts != null && opts.improvedFog) {
                flags |= LodBridgeCodec.ATMO_FLAG_IMPROVED_FOG;
            }
            if (opts != null && opts.improvedTransparency && !bsAny) {
                flags |= LodBridgeCodec.ATMO_FLAG_OIT;
            }
            if (bsNative) {
                flags |= LodBridgeCodec.ATMO_FLAG_BLOODSTREAM_V2;
            }
            if (bsZip) {
                flags |= LodBridgeCodec.ATMO_FLAG_BSZP_ZIP;
            }
            Vector4f fc = fogData.color;
            Vector3fc sc = sky != null ? sky.skyColor : null;
            Vector4fc sr = sky != null ? sky.sunriseAndSunsetColor : null;
            int mappedFogType = mapFogType(fogType);
            float fogR = fc != null ? fc.x : 0f;
            float fogG = fc != null ? fc.y : 0f;
            float fogB = fc != null ? fc.z : 0f;
            float fogA = fc != null ? fc.w : 0f;
            float skyR = sc != null ? sc.x() : 0f;
            float skyG = sc != null ? sc.y() : 0f;
            float skyB = sc != null ? sc.z() : 0f;
            float sunAngle = sky != null ? sky.sunAngle : 0f;
            float srR = sr != null ? sr.x() : 0f;
            float srG = sr != null ? sr.y() : 0f;
            float srB = sr != null ? sr.z() : 0f;
            float srA = sr != null ? sr.w() : 0f;
            float cloudH = lrs != null ? lrs.cloudHeight : 0f;
            float rainBr = sky != null ? sky.rainBrightness : 0f;
            int cloudCol = lrs != null ? lrs.cloudColor : 0;
            float dayTime01 = 0f;
            if (mc.level != null) {
                long ticks = Math.floorMod(Mc264WeatherControl.effectiveDayTime(mc.level), 24000L);
                float wpt = (!Mc264WeatherControl.hasSkyDayTimeOverride()
                    && lrs != null && Float.isFinite(lrs.worldPartialTicks)) ? lrs.worldPartialTicks : 0f;
                dayTime01 = ((ticks + wpt) % 24000.0f) / 24000.0f;
                if (dayTime01 < 0f) dayTime01 += 1f;
            }
            this.snapFogR = fogR; this.snapFogG = fogG; this.snapFogB = fogB; this.snapFogA = fogA;
            this.snapSkyR = skyR; this.snapSkyG = skyG; this.snapSkyB = skyB; this.snapSunAngle = sunAngle;
            this.snapSrR = srR; this.snapSrG = srG; this.snapSrB = srB; this.snapSrA = srA;
            this.snapEnvStart = fogData.environmentalStart; this.snapEnvEnd = fogData.environmentalEnd;
            this.snapRdStart = fogData.renderDistanceStart; this.snapRdEnd = fogData.renderDistanceEnd;
            this.snapSkyEnd = fogData.skyEnd; this.snapCloudEnd = fogData.cloudEnd;
            this.snapCloudHeight = cloudH; this.snapRainBrightness = rainBr;
            this.snapVanillaFar = vanillaFar; this.snapActiveFar = activeFar;
            this.snapDayTime01 = dayTime01;
            this.snapStarBrightness = sky != null ? sky.starBrightness : 0f;
            this.snapMoonAngle = sky != null ? sky.moonAngle : 0f;
            this.snapCloudColorArgb = cloudCol;
            this.snapRenderDist = rd;
            this.snapCloudRange = vanillaCloudRange;
            this.snapFogType = mappedFogType;
            this.snapFlags = flags;
            this.hasSnapshot = true;
            int len = LodBridgeCodec.encodeAtmosphereInfo(
                atmoBuf, 0,
                fogR, fogG, fogB, fogA,
                skyR, skyG, skyB, sunAngle,
                srR, srG, srB, srA,
                fogData.environmentalStart, fogData.environmentalEnd,
                fogData.renderDistanceStart, fogData.renderDistanceEnd,
                fogData.skyEnd, fogData.cloudEnd,
                cloudH, rainBr,
                vanillaFar, activeFar,
                cloudCol, rd, vanillaCloudRange,
                mappedFogType, flags
            );
            if (len == LodBridgeCodec.MGM1_ATMOSPHERE_INFO_BYTES
                && (!hasPublishedAtmo || !Arrays.equals(atmoBuf, lastPublishedAtmo))) {
                runtime.gpuMetaRing();
                if (runtime.publishGpuMetaRecord(atmoBuf, 0, len)) {
                    System.arraycopy(atmoBuf, 0, lastPublishedAtmo, 0, len);
                    hasPublishedAtmo = true;
                }
            }
        }

        // Apply FogOverride (preserving fluid + blindness/darkness fog by default).
        FogOverrideSpec ov = this.activeFog;
        if (ov.mask() != 0 && !bsZip) {
            boolean mobFog = hasMobEffectFog(mc, cam);
            applyFogOverride(fogData, ov, fogType, mobFog, false);
        }

        // Apply cloud-range override to OptionsRenderState and mark CloudRenderer dirty only on change.
        if (opts != null) {
            int cr = bsZip ? 0 : this.activeCloudRange;
            if (cr > 0) {
                int clamped = LodBridgeCodec.clampCloudRange(cr);
                opts.cloudRange = clamped;
                if (!wasCloudOverridden || lastAppliedCloudRange != clamped) {
                    markCloudsDirty(mc);
                    lastAppliedCloudRange = clamped;
                    wasCloudOverridden = true;
                }
            } else if (wasCloudOverridden) {
                wasCloudOverridden = false;
                lastAppliedCloudRange = -1;
                markCloudsDirty(mc);
            }
        }
    }

    private static boolean hasMobEffectFog(Minecraft mc, CameraRenderState cam) {
        if (cam != null && cam.entityRenderState != null && cam.entityRenderState.doesMobEffectBlockSky) {
            return true;
        }
        Entity camEnt = mc.getCameraEntity();
        if (camEnt instanceof LivingEntity living) {
            return living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS);
        }
        return false;
    }

    private static void markCloudsDirty(Minecraft mc) {
        if (mc.levelRenderer != null) {
            CloudRenderer cr = mc.levelRenderer.cloudRenderer();
            if (cr != null) {
                cr.markForRebuild();
            }
        }
    }

    /** Copies the latest unmodified vanilla atmosphere snapshot into {@code bridge}'s {@code FrameUbo} (zero alloc). */
    public void copySnapshotTo(RenderpearlWorldBridge bridge) {
        if (bridge == null) {
            return;
        }
        if (!hasSnapshot) {
            bridge.clearAtmosphereSnapshot();
            return;
        }
        bridge.setAtmosphereSnapshot(
            snapFogR, snapFogG, snapFogB, snapFogA,
            snapSkyR, snapSkyG, snapSkyB, snapSunAngle,
            snapSrR, snapSrG, snapSrB, snapSrA,
            snapEnvStart, snapEnvEnd, snapRdStart, snapRdEnd,
            snapSkyEnd, snapCloudEnd, snapCloudHeight, snapRainBrightness,
            snapVanillaFar, snapActiveFar, snapDayTime01, snapStarBrightness, snapMoonAngle,
            snapCloudColorArgb, snapRenderDist, snapCloudRange, snapFogType, snapFlags
        );
    }

    /** Clears all active overrides and cached snapshot state on world leave, disconnect, or shutdown. */
    public void reset(Minecraft mc) {
        boolean needCloudRebuild = wasCloudOverridden;
        this.activeFarPlane = 0.0f;
        this.activeFog = FogOverrideSpec.EMPTY;
        this.activeCloudRange = 0;
        this.lastVanillaDepthFar = 0.0f;
        this.lastActiveDepthFar = 0.0f;
        this.hasCapturedDepthFar = false;
        this.lastAppliedCloudRange = -1;
        this.wasCloudOverridden = false;
        this.hasPublishedAtmo = false;
        this.hasSnapshot = false;
        if (needCloudRebuild && mc != null) {
            markCloudsDirty(mc);
        }
    }
}
