package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Unit tests for {@link BloodstreamStatePacket} (512-byte little-endian {@code BSV2} wire format).
 */
public final class BloodstreamStateTest {
    private static int checks;

    private BloodstreamStateTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static ByteBuffer makeValidPacket() {
        ByteBuffer bb = ByteBuffer.allocate(BloodstreamStatePacket.PACKET_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, BloodstreamStatePacket.SUBOP);
        bb.putInt(4, BloodstreamStatePacket.HANDLE);
        bb.putInt(8, BloodstreamStatePacket.MAGIC);
        bb.putInt(12, BloodstreamStatePacket.VERSION);
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE | BloodstreamStatePacket.FLAG_SPLIT_ENABLED
            | BloodstreamStatePacket.FLAG_FX_SHADOWS | BloodstreamStatePacket.FLAG_FX_TAA);
        bb.putInt(20, 42);       // seq
        bb.putInt(24, 31);       // active_pack (solstice)
        bb.putInt(28, 32);       // prev_pack (aetherblock)
        bb.putInt(32, 3);        // profile (crimson)
        bb.putInt(36, 2);        // trans_mode (diagonal)
        bb.putFloat(40, 0.375f); // trans_progress
        bb.putFloat(44, 0.625f); // split_pos
        bb.putFloat(48, 6000.0f); // time_override
        bb.putFloat(52, 0.5f);   // weather_override
        bb.putInt(56, 7);        // pack_change_seq
        bb.putInt(60, 0);        // reserved0
        for (int i = 0; i < BloodstreamStatePacket.PARAMS_FLOATS; i++) {
            bb.putFloat(BloodstreamStatePacket.PP_OFFSET + i * 4, (i + 1) * 0.25f);
        }
        return bb;
    }

    private static void testValidDecodeAndOffsets() {
        ByteBuffer bb = makeValidPacket();
        BloodstreamStatePacket pkt = new BloodstreamStatePacket();
        check(!pkt.isValid() && !pkt.shouldRender(), "initial packet is invalid and inactive");
        check(pkt.parse(bb), "valid 512 B packet parses");
        check(bb.position() == 0, "parse does not mutate buffer position");
        check(pkt.isValid() && pkt.shouldRender(), "valid active packet shouldRender");
        check(pkt.seq() == 42, "seq at offset 20");
        check(pkt.activePack() == 31, "active_pack at offset 24");
        check(pkt.prevPack() == 32, "prev_pack at offset 28");
        check(pkt.profile() == 3, "profile at offset 32");
        check(pkt.transMode() == 2, "trans_mode at offset 36");
        check(pkt.transProgress() == 0.375f, "trans_progress at offset 40");
        check(pkt.splitPos() == 0.625f, "split_pos at offset 44");
        check(pkt.timeOverride() == 6000.0f, "time_override at offset 48");
        check(pkt.weatherOverride() == 0.5f, "weather_override at offset 52");
        check(pkt.packChangeSeq() == 7, "pack_change_seq at offset 56");
        check(pkt.reserved0() == 0, "reserved0 at offset 60");

        for (int i = 0; i < 28; i++) {
            check(pkt.ppFloat(i) == (i + 1) * 0.25f, "ppFloat(" + i + ")");
        }
        for (int i = 0; i < 64; i++) {
            check(pkt.spFloat(i) == (28 + i + 1) * 0.25f, "spFloat(" + i + ")");
        }

        // Verify named param accessors match exact CONTRACT.md offsets.
        check(pkt.bloomStrength() == 2 * 0.25f, "pp0.y bloom_strength (offset 68)");
        check(pkt.bloomThreshold() == 3 * 0.25f, "pp0.z bloom_threshold (offset 72)");
        check(pkt.wetnessOverride() == (28 + 9 + 1) * 0.25f, "sp2.y wetness_override (offset 212)");
        check(pkt.kuwaharaRadius() == (28 + 15 + 1) * 0.25f, "sp3.w kuwahara_radius (offset 236)");
        check(pkt.anamorphicBloom() == (28 + 26 + 1) * 0.25f, "sp6.z anamorphic_bloom (offset 280)");
        check(pkt.dofTiltShift() == (28 + 29 + 1) * 0.25f, "sp7.y dof_tilt_shift (offset 292)");
        check(pkt.dofAperture() == (28 + 31 + 1) * 0.25f, "sp7.w dof_aperture (offset 300)");
        check(pkt.heatHaze() == (28 + 32 + 1) * 0.25f, "sp8.x heat_haze (offset 304)");

        // Big-endian ByteBuffer view over the same LE bytes + non-zero position must still decode cleanly.
        ByteBuffer padded = ByteBuffer.allocate(13 + 520).order(ByteOrder.BIG_ENDIAN);
        padded.position(13);
        padded.put(bb.array());
        padded.position(13);
        BloodstreamStatePacket bePkt = new BloodstreamStatePacket();
        check(bePkt.parse(padded), "parses LE packet from BIG_ENDIAN buffer at offset 13");
        check(padded.position() == 13 && padded.order() == ByteOrder.BIG_ENDIAN, "preserves position and order");
        check(bePkt.seq() == 42 && bePkt.activePack() == 31 && bePkt.spFloat(63) == 92 * 0.25f,
            "decoded fields match from BIG_ENDIAN buffer");

        // Negative overrides and disabled split clamp to -1.0f.
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE);
        bb.putFloat(44, 0.5f);
        bb.putFloat(48, -1.0f);
        bb.putFloat(52, -1.0f);
        bb.putInt(32, 99);
        bb.putInt(36, 99);
        check(pkt.parse(bb), "parses negative overrides");
        check(pkt.splitPos() == -1.0f, "splitPos is -1 when FLAG_SPLIT_ENABLED unset");
        check(pkt.timeOverride() == -1.0f, "timeOverride -1 preserved");
        check(pkt.weatherOverride() == -1.0f, "weatherOverride -1 preserved");
        check(pkt.profile() == 4, "profile clamped to 4");
        check(pkt.transMode() == 5, "transMode clamped to 5");
    }

    private static void testAll24FlagBits() {
        ByteBuffer bb = makeValidPacket();
        BloodstreamStatePacket pkt = new BloodstreamStatePacket();
        int[] masks = {
            BloodstreamStatePacket.FLAG_ACTIVE,
            BloodstreamStatePacket.FLAG_PEEK_VANILLA,
            BloodstreamStatePacket.FLAG_SPLIT_ENABLED,
            BloodstreamStatePacket.FLAG_DRAWER_OPEN,
            BloodstreamStatePacket.FLAG_TRANS_ACTIVE,
            BloodstreamStatePacket.FLAG_IS_ZIP_PACK,
            BloodstreamStatePacket.FLAG_FX_BLOOM,
            BloodstreamStatePacket.FLAG_FX_CLOUDS,
            BloodstreamStatePacket.FLAG_FX_GODRAYS,
            BloodstreamStatePacket.FLAG_FX_VIGNETTE,
            BloodstreamStatePacket.FLAG_FX_SHADOWS,
            BloodstreamStatePacket.FLAG_FX_GI,
            BloodstreamStatePacket.FLAG_FX_SSR,
            BloodstreamStatePacket.FLAG_FX_TAA,
            BloodstreamStatePacket.FLAG_FX_WAVING,
            BloodstreamStatePacket.FLAG_FX_COLORED_LIGHT,
            BloodstreamStatePacket.FLAG_FX_PBR,
            BloodstreamStatePacket.FLAG_FX_AUTO_EXPOSURE,
            BloodstreamStatePacket.FLAG_FX_PUDDLES,
            BloodstreamStatePacket.FLAG_FX_LENS_FLARE,
            BloodstreamStatePacket.FLAG_FX_SHADOW_CACHE,
            BloodstreamStatePacket.FLAG_FX_DOF,
            BloodstreamStatePacket.FLAG_FX_MOTION_BLUR,
            BloodstreamStatePacket.FLAG_FX_PROFILER_HUD,
        };
        check(masks.length == 24, "24 flag bits");
        for (int bit = 0; bit < 24; bit++) {
            check(masks[bit] == (1 << bit), "mask " + bit + " equals 1<<" + bit);
            bb.putInt(16, 1 << bit);
            check(pkt.parse(bb), "parse single flag bit " + bit);
            boolean[] vals = {
                pkt.active(), pkt.peekVanilla(), pkt.splitEnabled(), pkt.drawerOpen(),
                pkt.transActive(), pkt.isZipPack(), pkt.fxBloom(), pkt.fxClouds(),
                pkt.fxGodrays(), pkt.fxVignette(), pkt.fxShadows(), pkt.fxGi(),
                pkt.fxSsr(), pkt.fxTaa(), pkt.fxWaving(), pkt.fxColoredLight(),
                pkt.fxPbr(), pkt.fxAutoExposure(), pkt.fxPuddles(), pkt.fxLensFlare(),
                pkt.fxShadowCache(), pkt.fxDof(), pkt.fxMotionBlur(), pkt.fxProfilerHud(),
            };
            for (int j = 0; j < 24; j++) {
                check(vals[j] == (j == bit), "flag helper " + j + " when bit " + bit + " set");
            }
        }

        // shouldRender respects ACTIVE, PEEK_VANILLA, and IS_ZIP_PACK.
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE | BloodstreamStatePacket.FLAG_PEEK_VANILLA);
        pkt.parse(bb);
        check(!pkt.shouldRender(), "peekVanilla disables shouldRender");
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE | BloodstreamStatePacket.FLAG_IS_ZIP_PACK);
        pkt.parse(bb);
        check(!pkt.shouldRender(), "isZipPack disables shouldRender");
        check(pkt.wantsZipPack() && pkt.shouldRenderZip(), "isZipPack enables shouldRenderZip");
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE | BloodstreamStatePacket.FLAG_IS_ZIP_PACK | BloodstreamStatePacket.FLAG_PEEK_VANILLA);
        pkt.parse(bb);
        check(pkt.wantsZipPack() && !pkt.shouldRenderZip(), "peekVanilla disables shouldRenderZip");
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE);
        bb.putInt(24, 1000);
        pkt.parse(bb);
        check(!pkt.shouldRender() && pkt.wantsZipPack() && pkt.shouldRenderZip(), "activePack>=1000 routes to zip only");
    }

    private static void testRejectionsPreserveState() {
        BloodstreamStatePacket pkt = new BloodstreamStatePacket();
        check(pkt.parse(makeValidPacket()), "seed valid packet");

        check(!pkt.parse(null), "reject null");
        check(!pkt.parse(ByteBuffer.allocate(511)), "reject 511 B short buffer");

        ByteBuffer badSubop = makeValidPacket();
        badSubop.putInt(0, 19);
        check(!pkt.parse(badSubop), "reject bad subop");

        ByteBuffer badHandle = makeValidPacket();
        badHandle.putInt(4, 0x4000_0101);
        check(!pkt.parse(badHandle), "reject bad handle");

        ByteBuffer badMagic = makeValidPacket();
        badMagic.putInt(8, 0x3156_5342);
        check(!pkt.parse(badMagic), "reject bad magic");

        ByteBuffer badVer = makeValidPacket();
        badVer.putInt(12, 1);
        check(!pkt.parse(badVer), "reject bad version 1");
        badVer.putInt(12, 3);
        check(!pkt.parse(badVer), "reject bad version 3");

        ByteBuffer badRange = makeValidPacket();
        check(!pkt.parse(badRange, 4, 512), "reject out-of-bounds offset+length");
        check(!pkt.parse(badRange, -1, 512), "reject negative offset");

        check(pkt.isValid() && pkt.seq() == 42 && pkt.activePack() == 31, "rejected packets preserve prior state");
    }

    private static void testNanInfSanitizationAndCopyParams() {
        ByteBuffer bb = makeValidPacket();
        bb.putFloat(40, Float.NaN);
        bb.putFloat(48, Float.POSITIVE_INFINITY);
        bb.putFloat(52, Float.NEGATIVE_INFINITY);
        bb.putFloat(64, Float.NaN);                  // pp[0].x
        bb.putFloat(172, Float.POSITIVE_INFINITY);   // pp[6].w
        bb.putFloat(176, Float.NEGATIVE_INFINITY);   // sp[0].x
        bb.putFloat(428, Float.NaN);                 // sp[15].w

        BloodstreamStatePacket pkt = new BloodstreamStatePacket();
        check(pkt.parse(bb), "packet with NaN/Inf still parses and sanitizes");
        check(pkt.transProgress() == 0.0f, "NaN transProgress -> 0");
        check(pkt.timeOverride() == 0.0f, "+Inf timeOverride -> 0");
        check(pkt.weatherOverride() == 0.0f, "-Inf weatherOverride -> 0");
        check(pkt.ppFloat(0) == 0.0f, "NaN pp[0].x -> 0");
        check(pkt.ppFloat(27) == 0.0f, "+Inf pp[6].w -> 0");
        check(pkt.spFloat(0) == 0.0f, "-Inf sp[0].x -> 0");
        check(pkt.spFloat(63) == 0.0f, "NaN sp[15].w -> 0");
        check(pkt.ppFloat(1) == 0.5f, "finite pp[0].y untouched");

        // copyParamsInto writes exact 368 bytes at offset 1200 without clobbering sentinels.
        ByteBuffer ubo = ByteBuffer.allocateDirect(1792).order(ByteOrder.LITTLE_ENDIAN);
        ubo.putInt(1196, 0xDEAD_BEEF);
        ubo.putInt(1568, 0xCAFE_BABE);
        ubo.position(77);
        pkt.copyParamsInto(ubo, BloodstreamStatePacket.UBO_PARAMS_OFFSET);
        check(ubo.position() == 77, "copyParamsInto preserves dst position");
        check(ubo.getInt(1196) == 0xDEAD_BEEF, "sentinel before 1200 untouched");
        check(ubo.getInt(1568) == 0xCAFE_BABE, "sentinel at 1568 untouched");
        check(ubo.getInt(1200) == 0, "sanitized pp[0].x is +0.0f raw bits");
        check(ubo.getInt(1200 + 27 * 4) == 0, "sanitized pp[6].w is +0.0f raw bits");
        check(ubo.getInt(1312) == 0, "sanitized sp[0].x is +0.0f raw bits");
        check(ubo.getInt(1312 + 63 * 4) == 0, "sanitized sp[15].w is +0.0f raw bits");
        for (int i = 0; i < BloodstreamStatePacket.PARAMS_FLOATS; i++) {
            if (i == 0 || i == 27 || i == 28 || i == 91) continue;
            check(ubo.getFloat(1200 + i * 4) == (i + 1) * 0.25f, "copied float " + i);
        }

        // copyFrom duplicates all state cleanly.
        BloodstreamStatePacket copy = new BloodstreamStatePacket();
        copy.copyFrom(pkt);
        check(copy.seq() == 42 && copy.ppFloat(1) == 0.5f && copy.spFloat(63) == 0.0f, "copyFrom matches");
        copy.reset();
        check(!copy.isValid() && copy.flags() == 0 && copy.ppFloat(1) == 0.0f, "reset clears state");
    }

    private static void testNeedsStylePass() {
        ByteBuffer bb = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, BloodstreamStatePacket.SUBOP);
        bb.putInt(4, BloodstreamStatePacket.HANDLE);
        bb.putInt(8, BloodstreamStatePacket.MAGIC);
        bb.putInt(12, BloodstreamStatePacket.VERSION);
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE);

        BloodstreamStatePacket pkt = new BloodstreamStatePacket();
        pkt.parse(bb);
        check(!pkt.needsStylePass(), "all zero -> no style pass");

        // kuwahara_radius (sp3.w @ 236) > 0.5
        bb.putFloat(236, 0.5f); pkt.parse(bb);
        check(!pkt.needsStylePass(), "kuwahara 0.5 -> false");
        bb.putFloat(236, 2.0f); pkt.parse(bb);
        check(pkt.needsStylePass(), "kuwahara 2.0 -> true");
        bb.putFloat(236, 0.0f);

        // dof_tilt_shift (sp7.y @ 292) > 0.01
        bb.putFloat(292, 0.01f); pkt.parse(bb);
        check(!pkt.needsStylePass(), "tilt_shift 0.01 -> false");
        bb.putFloat(292, 0.85f); pkt.parse(bb);
        check(pkt.needsStylePass(), "tilt_shift 0.85 -> true");
        bb.putFloat(292, 0.0f);

        // fxDof && dof_aperture (sp7.w @ 300) > 0.005
        bb.putFloat(300, 0.35f); pkt.parse(bb);
        check(!pkt.needsStylePass(), "dof_aperture without FX_DOF -> false");
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE | BloodstreamStatePacket.FLAG_FX_DOF);
        bb.putFloat(300, 0.005f); pkt.parse(bb);
        check(!pkt.needsStylePass(), "FX_DOF with aperture 0.005 -> false");
        bb.putFloat(300, 0.35f); pkt.parse(bb);
        check(pkt.needsStylePass(), "FX_DOF with aperture 0.35 -> true");
        bb.putFloat(300, 0.0f);
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE);

        // heat_haze (sp8.x @ 304) > 0.01
        bb.putFloat(304, 0.01f); pkt.parse(bb);
        check(!pkt.needsStylePass(), "heat_haze 0.01 -> false");
        bb.putFloat(304, 0.65f); pkt.parse(bb);
        check(pkt.needsStylePass(), "heat_haze 0.65 -> true");
        bb.putFloat(304, 0.0f);

        // fxMotionBlur
        bb.putInt(16, BloodstreamStatePacket.FLAG_ACTIVE | BloodstreamStatePacket.FLAG_FX_MOTION_BLUR);
        pkt.parse(bb);
        check(pkt.needsStylePass(), "FX_MOTION_BLUR -> true");
    }

    public static void main(String[] args) {
        testValidDecodeAndOffsets();
        testAll24FlagBits();
        testRejectionsPreserveState();
        testNanInfSanitizationAndCopyParams();
        testNeedsStylePass();
        System.out.println("[BloodstreamStateTest] PASS (" + checks + " checks)");
    }
}