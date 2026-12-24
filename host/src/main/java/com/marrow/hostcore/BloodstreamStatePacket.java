package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Parser, validator, and zero-allocation holder for the 512-byte little-endian {@code BSV2}
 * Bloodstream v2 state packet carried over {@code CMD_MRHI_RESOURCE} ({@code subop = 20}).
 *
 * <p>Lives in {@code com.marrow.hostcore} (pure {@code java.base}) so it is unit-tested on CI
 * even when {@code MARROW_MC264_CP} is unset.
 */
public final class BloodstreamStatePacket {
    /** {@code CMD_MRHI_RESOURCE} sub-op for {@code BSV2}. */
    public static final int SUBOP = 20;
    /** Reserved {@code MRHI} handle for {@code BSV2}. */
    public static final int HANDLE = 0x4000_0100;
    /** Little-endian ASCII {@code "BSV2"}. */
    public static final int MAGIC = 0x3256_5342;
    /** Supported {@code BSV2} wire version. */
    public static final int VERSION = 2;
    /** Exact minimum packet size in bytes (128 x 4-byte words). */
    public static final int PACKET_BYTES = 512;
    /** Base numeric pack ID for external {@code .zip} shaderpacks ({@code 1000+}). */
    public static final int ZIP_PACK_ID_BASE = 1000;

    /** Byte offset of {@code pp[0..6]} (7 vec4s = 112 B) inside the packet. */
    public static final int PP_OFFSET = 64;
    /** Byte size of {@code pp[0..6]}. */
    public static final int PP_BYTES = 112;
    /** Byte offset of {@code sp[0..15]} (16 vec4s = 256 B) inside the packet. */
    public static final int SP_OFFSET = 176;
    /** Byte size of {@code sp[0..15]}. */
    public static final int SP_BYTES = 256;
    /** Combined byte size of {@code pp[7] + sp[16]} copied straight into {@code BsFrameUbo} at offset 1200. */
    public static final int PARAMS_BYTES = PP_BYTES + SP_BYTES;
    /** Number of 32-bit floats in {@code pp[7] + sp[16]}. */
    public static final int PARAMS_FLOATS = PARAMS_BYTES / 4;
    /** Byte offset of {@code pp[0]} inside {@code BsFrameUbo}. */
    public static final int UBO_PARAMS_OFFSET = 1200;

    // Header flag bits (0..23).
    public static final int FLAG_ACTIVE = 1 << 0;
    public static final int FLAG_PEEK_VANILLA = 1 << 1;
    public static final int FLAG_SPLIT_ENABLED = 1 << 2;
    public static final int FLAG_DRAWER_OPEN = 1 << 3;
    public static final int FLAG_TRANS_ACTIVE = 1 << 4;
    public static final int FLAG_IS_ZIP_PACK = 1 << 5;
    public static final int FLAG_FX_BLOOM = 1 << 6;
    public static final int FLAG_FX_CLOUDS = 1 << 7;
    public static final int FLAG_FX_GODRAYS = 1 << 8;
    public static final int FLAG_FX_VIGNETTE = 1 << 9;
    public static final int FLAG_FX_SHADOWS = 1 << 10;
    public static final int FLAG_FX_GI = 1 << 11;
    public static final int FLAG_FX_SSR = 1 << 12;
    public static final int FLAG_FX_TAA = 1 << 13;
    public static final int FLAG_FX_WAVING = 1 << 14;
    public static final int FLAG_FX_COLORED_LIGHT = 1 << 15;
    public static final int FLAG_FX_PBR = 1 << 16;
    public static final int FLAG_FX_AUTO_EXPOSURE = 1 << 17;
    public static final int FLAG_FX_PUDDLES = 1 << 18;
    public static final int FLAG_FX_LENS_FLARE = 1 << 19;
    public static final int FLAG_FX_SHADOW_CACHE = 1 << 20;
    public static final int FLAG_FX_DOF = 1 << 21;
    public static final int FLAG_FX_MOTION_BLUR = 1 << 22;
    public static final int FLAG_FX_PROFILER_HUD = 1 << 23;

    // Quality profile IDs.
    public static final int PROFILE_FLASH = 0;
    public static final int PROFILE_PULSE = 1;
    public static final int PROFILE_ARTERY = 2;
    public static final int PROFILE_CRIMSON = 3;
    public static final int PROFILE_OVERDRIVE = 4;

    // Key float indices inside params (0..91, where 0..27 = pp[0..6], 28..91 = sp[0..15]).
    private static final int IDX_PP0_BLOOM_STRENGTH = 1;
    private static final int IDX_PP0_BLOOM_THRESHOLD = 2;
    private static final int IDX_SP0_STYLE_MODE = 28;
    private static final int IDX_SP0_CLOUD_MODE = 29;
    private static final int IDX_SP2_WETNESS_OVERRIDE = 28 + 2 * 4 + 1;
    private static final int IDX_SP3_KUWAHARA_RADIUS = 28 + 3 * 4 + 3;
    private static final int IDX_SP6_ANAMORPHIC_BLOOM = 28 + 6 * 4 + 2;
    private static final int IDX_SP7_DOF_TILT_SHIFT = 28 + 7 * 4 + 1;
    private static final int IDX_SP7_DOF_APERTURE = 28 + 7 * 4 + 3;
    private static final int IDX_SP8_HEAT_HAZE = 28 + 8 * 4;

    private boolean valid;
    private int flags;
    private int seq;
    private int activePack;
    private int prevPack;
    private int profile = PROFILE_ARTERY;
    private int transMode;
    private float transProgress = 1.0f;
    private float splitPos = -1.0f;
    private float timeOverride = -1.0f;
    private float weatherOverride = -1.0f;
    private int packChangeSeq;
    private int reserved0;

    // Sanitized little-endian raw bytes for pp[0..6] (112 B) + sp[0..15] (256 B).
    private final byte[] paramsBytes = new byte[PARAMS_BYTES];
    private final float[] paramsFloats = new float[PARAMS_FLOATS];

    /** Creates an empty, inactive packet holder. */
    public BloodstreamStatePacket() {}

    /**
     * Validates and decodes a 512-byte {@code BSV2} packet starting at {@code src.position()}
     * without mutating {@code src}'s position, limit, or byte order.
     *
     * <p>On rejection, this instance retains its previous state and {@code false} is returned.
     */
    public boolean parse(ByteBuffer src) {
        if (src == null) {
            return false;
        }
        return parse(src, src.position(), src.remaining());
    }

    /**
     * Validates and decodes a 512-byte {@code BSV2} packet at {@code [offset, offset + length)}
     * inside {@code src} without mutating {@code src}'s position, limit, or byte order.
     */
    public boolean parse(ByteBuffer src, int offset, int length) {
        if (src == null || offset < 0 || length < PACKET_BYTES || offset > src.limit() - length) {
            return false;
        }
        int subop = getIntLe(src, offset);
        if (subop != SUBOP) {
            return false;
        }
        int handle = getIntLe(src, offset + 4);
        if (handle != HANDLE) {
            return false;
        }
        int magic = getIntLe(src, offset + 8);
        if (magic != MAGIC) {
            return false;
        }
        int version = getIntLe(src, offset + 12);
        if (version != VERSION) {
            return false;
        }

        int rawFlags = getIntLe(src, offset + 16);
        int rawSeq = getIntLe(src, offset + 20);
        int rawActivePack = getIntLe(src, offset + 24);
        int rawPrevPack = getIntLe(src, offset + 28);
        int rawProfile = getIntLe(src, offset + 32);
        int rawTransMode = getIntLe(src, offset + 36);
        float rawTransProgress = sanitizeFinite(Float.intBitsToFloat(getIntLe(src, offset + 40)));
        float rawSplitPos = sanitizeFinite(Float.intBitsToFloat(getIntLe(src, offset + 44)));
        float rawTimeOverride = sanitizeFinite(Float.intBitsToFloat(getIntLe(src, offset + 48)));
        float rawWeatherOverride = sanitizeFinite(Float.intBitsToFloat(getIntLe(src, offset + 52)));
        int rawPackChangeSeq = getIntLe(src, offset + 56);
        int rawReserved0 = getIntLe(src, offset + 60);

        this.flags = rawFlags;
        this.seq = rawSeq;
        this.activePack = rawActivePack;
        this.prevPack = rawPrevPack;
        this.profile = clampInt(rawProfile, PROFILE_FLASH, PROFILE_OVERDRIVE);
        this.transMode = clampInt(rawTransMode, 0, 5);
        this.transProgress = clampFloat(rawTransProgress, 0.0f, 1.0f);
        this.splitPos = (rawFlags & FLAG_SPLIT_ENABLED) != 0 ? clampFloat(rawSplitPos, 0.05f, 0.95f) : -1.0f;
        this.timeOverride = rawTimeOverride < 0.0f ? -1.0f : clampFloat(rawTimeOverride, 0.0f, 24000.0f);
        this.weatherOverride = rawWeatherOverride < 0.0f ? -1.0f : clampFloat(rawWeatherOverride, 0.0f, 1.0f);
        this.packChangeSeq = rawPackChangeSeq;
        this.reserved0 = rawReserved0;

        int base = offset + PP_OFFSET;
        for (int i = 0; i < PARAMS_FLOATS; i++) {
            int p = i << 2;
            int bits = getIntLe(src, base + p);
            float f = Float.intBitsToFloat(bits);
            if (!Float.isFinite(f)) {
                f = 0.0f;
                bits = 0;
            }
            paramsFloats[i] = f;
            paramsBytes[p] = (byte) bits;
            paramsBytes[p + 1] = (byte) (bits >>> 8);
            paramsBytes[p + 2] = (byte) (bits >>> 16);
            paramsBytes[p + 3] = (byte) (bits >>> 24);
        }
        this.valid = true;
        return true;
    }

    /** Copies all decoded fields from {@code other} into this instance with zero allocations. */
    public void copyFrom(BloodstreamStatePacket other) {
        this.valid = other.valid;
        this.flags = other.flags;
        this.seq = other.seq;
        this.activePack = other.activePack;
        this.prevPack = other.prevPack;
        this.profile = other.profile;
        this.transMode = other.transMode;
        this.transProgress = other.transProgress;
        this.splitPos = other.splitPos;
        this.timeOverride = other.timeOverride;
        this.weatherOverride = other.weatherOverride;
        this.packChangeSeq = other.packChangeSeq;
        this.reserved0 = other.reserved0;
        System.arraycopy(other.paramsBytes, 0, this.paramsBytes, 0, PARAMS_BYTES);
        System.arraycopy(other.paramsFloats, 0, this.paramsFloats, 0, PARAMS_FLOATS);
    }

    /** Resets this packet to its initial inactive state. */
    public void reset() {
        this.valid = false;
        this.flags = 0;
        this.seq = 0;
        this.activePack = 0;
        this.prevPack = 0;
        this.profile = PROFILE_ARTERY;
        this.transMode = 0;
        this.transProgress = 1.0f;
        this.splitPos = -1.0f;
        this.timeOverride = -1.0f;
        this.weatherOverride = -1.0f;
        this.packChangeSeq = 0;
        this.reserved0 = 0;
        Arrays.fill(paramsBytes, (byte) 0);
        Arrays.fill(paramsFloats, 0.0f);
    }

    /**
     * Copies the 368 sanitized little-endian bytes ({@code pp[7]} + {@code sp[16]}) into
     * {@code dst} at absolute offset {@code dstOffset} without allocating or changing {@code dst}'s position.
     */
    public void copyParamsInto(ByteBuffer dst, int dstOffset) {
        if (dst == null) {
            throw new NullPointerException("dst");
        }
        if (dstOffset < 0 || dstOffset > dst.limit() - PARAMS_BYTES) {
            throw new IndexOutOfBoundsException(
                "Need " + PARAMS_BYTES + " bytes at offset " + dstOffset + " (limit " + dst.limit() + ")");
        }
        dst.put(dstOffset, paramsBytes, 0, PARAMS_BYTES);
    }

    /** Returns {@code true} if at least one valid {@code BSV2} packet has been parsed. */
    public boolean isValid() { return valid; }

    /** Returns the raw 32-bit header {@code flags} bitmask. */
    public int flags() { return flags; }

    /** Returns {@code true} when {@code (flags & mask) != 0}. */
    public boolean hasFlag(int mask) { return (flags & mask) != 0; }

    /** Returns {@code true} when native Bloodstream v2 should render (active, not peeking vanilla, not a zip pack). */
    public boolean shouldRender() {
        return valid && active() && !peekVanilla() && !wantsZipPack();
    }

    /** Returns {@code true} when the selected pack is an external {@code .zip} shaderpack ({@code 1000+}). */
    public boolean wantsZipPack() {
        return valid && (isZipPack() || activePack >= ZIP_PACK_ID_BASE);
    }

    /** Returns {@code true} when an external {@code .zip} shaderpack should render (active and not peeking vanilla). */
    public boolean shouldRenderZip() {
        return valid && active() && !peekVanilla() && wantsZipPack();
    }

    public boolean active() { return (flags & FLAG_ACTIVE) != 0; }
    public boolean peekVanilla() { return (flags & FLAG_PEEK_VANILLA) != 0; }
    public boolean splitEnabled() { return (flags & FLAG_SPLIT_ENABLED) != 0; }
    public boolean drawerOpen() { return (flags & FLAG_DRAWER_OPEN) != 0; }
    public boolean transActive() { return (flags & FLAG_TRANS_ACTIVE) != 0; }
    public boolean isZipPack() { return (flags & FLAG_IS_ZIP_PACK) != 0; }
    public boolean fxBloom() { return (flags & FLAG_FX_BLOOM) != 0; }
    public boolean fxClouds() { return (flags & FLAG_FX_CLOUDS) != 0; }
    public boolean fxGodrays() { return (flags & FLAG_FX_GODRAYS) != 0; }
    public boolean fxVignette() { return (flags & FLAG_FX_VIGNETTE) != 0; }
    public boolean fxShadows() { return (flags & FLAG_FX_SHADOWS) != 0; }
    public boolean fxGi() { return (flags & FLAG_FX_GI) != 0; }
    public boolean fxSsr() { return (flags & FLAG_FX_SSR) != 0; }
    public boolean fxTaa() { return (flags & FLAG_FX_TAA) != 0; }
    public boolean fxWaving() { return (flags & FLAG_FX_WAVING) != 0; }
    public boolean fxColoredLight() { return (flags & FLAG_FX_COLORED_LIGHT) != 0; }
    public boolean fxPbr() { return (flags & FLAG_FX_PBR) != 0; }
    public boolean fxAutoExposure() { return (flags & FLAG_FX_AUTO_EXPOSURE) != 0; }
    public boolean fxPuddles() { return (flags & FLAG_FX_PUDDLES) != 0; }
    public boolean fxLensFlare() { return (flags & FLAG_FX_LENS_FLARE) != 0; }
    public boolean fxShadowCache() { return (flags & FLAG_FX_SHADOW_CACHE) != 0; }
    public boolean fxDof() { return (flags & FLAG_FX_DOF) != 0; }
    public boolean fxMotionBlur() { return (flags & FLAG_FX_MOTION_BLUR) != 0; }
    public boolean fxProfilerHud() { return (flags & FLAG_FX_PROFILER_HUD) != 0; }

    public int seq() { return seq; }
    public int activePack() { return activePack; }
    public int prevPack() { return prevPack; }
    public int profile() { return profile; }
    public int transMode() { return transMode; }
    public float transProgress() { return transProgress; }
    public float splitPos() { return splitPos; }
    public float timeOverride() { return timeOverride; }
    public float weatherOverride() { return weatherOverride; }
    public int packChangeSeq() { return packChangeSeq; }
    public int reserved0() { return reserved0; }

    /** Returns a sanitized float from {@code pp[0..6]} (index {@code 0..27}). */
    public float ppFloat(int index) {
        if (index < 0 || index >= 28) {
            throw new IndexOutOfBoundsException(index);
        }
        return paramsFloats[index];
    }

    /** Returns a sanitized float from {@code sp[0..15]} (index {@code 0..63}). */
    public float spFloat(int index) {
        if (index < 0 || index >= 64) {
            throw new IndexOutOfBoundsException(index);
        }
        return paramsFloats[28 + index];
    }

    public float bloomStrength() { return paramsFloats[IDX_PP0_BLOOM_STRENGTH]; }
    public float bloomThreshold() { return paramsFloats[IDX_PP0_BLOOM_THRESHOLD]; }
    public int styleMode() { return Math.round(paramsFloats[IDX_SP0_STYLE_MODE]); }
    public int cloudMode() { return Math.round(paramsFloats[IDX_SP0_CLOUD_MODE]); }
    public float wetnessOverride() { return paramsFloats[IDX_SP2_WETNESS_OVERRIDE]; }
    public float kuwaharaRadius() { return paramsFloats[IDX_SP3_KUWAHARA_RADIUS]; }
    public float anamorphicBloom() { return paramsFloats[IDX_SP6_ANAMORPHIC_BLOOM]; }
    public float dofTiltShift() { return paramsFloats[IDX_SP7_DOF_TILT_SHIFT]; }
    public float dofAperture() { return paramsFloats[IDX_SP7_DOF_APERTURE]; }
    public float heatHaze() { return paramsFloats[IDX_SP8_HEAT_HAZE]; }

    /**
     * Returns {@code true} when Pass 9 ({@code style_post.frag}) must run for the current state.
     */
    public boolean needsStylePass() {
        return kuwaharaRadius() > 0.5f
            || dofTiltShift() > 0.01f
            || (fxDof() && dofAperture() > 0.005f)
            || heatHaze() > 0.01f
            || fxMotionBlur();
    }

    private static int getIntLe(ByteBuffer buf, int off) {
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            return buf.getInt(off);
        }
        return (buf.get(off) & 0xFF)
            | ((buf.get(off + 1) & 0xFF) << 8)
            | ((buf.get(off + 2) & 0xFF) << 16)
            | ((buf.get(off + 3) & 0xFF) << 24);
    }

    private static float sanitizeFinite(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    private static float clampFloat(float v, float lo, float hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}