package com.marrow.mc264;

import com.marrow.mc264.bloodstream.zip.BloodstreamZipTargets.PendingClears;
import com.marrow.mc264.metal.MetalBackend;

/**
 * Pure-Java unit tests for {@link PendingClears} lazy {@code LoadOp.CLEAR} folding and
 * {@link MetalBackend#tryGenerateMipmaps} null/non-Metal fast-path handling.
 */
public final class BloodstreamZipLazyClearTest {
    private static int checks;

    private BloodstreamZipLazyClearTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testBeginConsumeAndDrop() {
        PendingClears pc = new PendingClears();
        int[] ctRead = new int[16];
        ctRead[0] = 0;
        ctRead[1] = 1;
        ctRead[5] = 1;
        int[] scRead = { 0, 1 };

        // Clear colortex0 (side 0), colortex1 (side 1), colortex5 (side 1); leave colortex2 (history) untouched.
        int ctMask = (1 << 0) | (1 << 1) | (1 << 5);
        pc.beginFrame(ctMask, ctRead, true, false, true, true, 0b11, scRead);

        check(pc.isColortex(0, 0) && !pc.isColortex(0, 1), "ct0 armed on read side 0 only");
        check(pc.isColortex(1, 1) && !pc.isColortex(1, 0), "ct1 armed on read side 1 only");
        check(!pc.isColortex(2, 0) && !pc.isColortex(2, 1), "ct2 history not armed");
        check(pc.isDepth(0) && pc.isDepth(1) && !pc.isDepth(2), "depth0/1 armed, depth2 skipped");
        check(pc.isShadow(0) && pc.isShadow(1), "shadow0/1 armed");
        check(pc.isShadowcolor(0, 0) && !pc.isShadowcolor(0, 1), "sc0 armed on side 0");
        check(pc.isShadowcolor(1, 1) && !pc.isShadowcolor(1, 0), "sc1 armed on side 1");

        // First attach folds LoadOp.CLEAR; second attach loads.
        check(pc.consumeColortex(0, 0), "ct0 first consume folds clear");
        check(!pc.consumeColortex(0, 0), "ct0 second consume is load");
        check(pc.consumeDepth(0) && !pc.consumeDepth(0), "depth0 consumed once");
        check(pc.consumeShadow(0) && !pc.consumeShadow(0), "shadow0 consumed once");
        check(pc.consumeShadowcolor(0, 0) && !pc.consumeShadowcolor(0, 0), "sc0 consumed once");

        // DontLoad drops pending clear without issuing a clear.
        pc.dropColortex(1, 1);
        check(!pc.isColortex(1, 1) && !pc.consumeColortex(1, 1), "ct1 dropped on DontLoad");
        pc.dropShadowcolor(1, 1);
        check(!pc.isShadowcolor(1, 1), "sc1 dropped on DontLoad");

        // Next frame with flipped readIdx resets stale side bits and disables shadow when absent.
        ctRead[5] = 0;
        pc.beginFrame(1 << 5, ctRead, false, true, false, true, 0b11, scRead);
        check(pc.isColortex(5, 0) && !pc.isColortex(5, 1), "ct5 old side cleared on beginFrame");
        check(pc.isDepth(0) && !pc.isDepth(1) && pc.isDepth(2), "depth0/2 armed, depth1 skipped");
        check(!pc.isShadow(0) && !pc.isShadow(1), "no shadow bits when hasShadow=false");
        check(!pc.isShadowcolor(0, 0) && !pc.isShadowcolor(1, 1), "no sc bits when hasShadow=false");
    }

    private static void testCopyPropagationAndDrop() {
        PendingClears pc = new PendingClears();
        int[] ctRead = new int[16];
        int[] scRead = { 0, 0 };
        pc.beginFrame(0b11, ctRead, true, true, true, true, 0b01, scRead);

        // Read-while-write copy while src is still pending clear: skip GPU copy, keep src pending, mark dst pending.
        check(!pc.onCopyColortexMip0(0, 0, 1), "copy skipped when ct0 src pending");
        check(pc.isColortex(0, 0), "ct0 src stays pending for LoadOp.CLEAR fold");
        check(pc.isColortex(0, 1), "ct0 dst marked pending for lazy sample flush");

        // After src is rendered, copying src -> dst must execute and drop dst's pending clear.
        check(pc.consumeColortex(0, 0), "ct0 src consumed on attach");
        check(pc.onCopyColortexMip0(0, 0, 1), "copy runs when ct0 src already written");
        check(!pc.isColortex(0, 1), "ct0 dst pending clear dropped after full copy");

        // Depth0 -> depth1/2 while depth0 still pending clear skips copy and arms dst.
        pc.dropDepth(1);
        check(!pc.onCopyDepth0To(1), "depth0->1 skipped when depth0 pending");
        check(pc.isDepth(0) && pc.isDepth(1), "depth0 kept and depth1 armed");
        check(pc.consumeDepth(0), "depth0 consumed");
        check(pc.onCopyDepth0To(1) && !pc.isDepth(1), "depth0->1 runs and drops depth1 pending");
        check(pc.onCopyDepth0To(2) && !pc.isDepth(2), "depth0->2 runs and drops depth2 pending");

        // Shadow0 -> shadow1 while shadow0 still pending clear skips copy; after render drops shadow1.
        pc.dropShadow(1);
        check(!pc.onCopyShadow0To1() && pc.isShadow(0) && pc.isShadow(1), "shadow0->1 skipped when pending");
        check(pc.consumeShadow(0), "shadow0 consumed");
        check(pc.onCopyShadow0To1() && !pc.isShadow(1), "shadow0->1 runs and drops shadow1 pending");
    }

    private static void testHazardRedirectionAndResets() {
        check(PendingClears.resolveSampledDepthMask(0b101, true) == 0b110, "depth0 redirected to depth1");
        check(PendingClears.resolveSampledDepthMask(0b101, false) == 0b101, "depth0 unchanged when detached");
        check(PendingClears.resolveSampledDepthMask(0b010, true) == 0b010, "depth1 stays depth1");

        check(PendingClears.resolveSampledShadowMask(0b01, true) == 0b10, "shadow0 redirected to shadow1");
        check(PendingClears.resolveSampledShadowMask(0b11, true) == 0b10, "shadow0|1 collapses to shadow1");
        check(PendingClears.resolveSampledShadowMask(0b01, false) == 0b01, "shadow0 unchanged when detached");

        int[] sampleSide = new int[16];
        int[] attSide = new int[16];
        sampleSide[3] = 1;
        attSide[3] = 1;
        check(PendingClears.resolveSampledColortexSide(3, sampleSide, 1 << 3, attSide) == 0,
            "ct3 flips away from attached side");
        check(PendingClears.resolveSampledColortexSide(3, sampleSide, 0, attSide) == 1,
            "ct3 keeps sample side when detached");
        attSide[3] = 0;
        check(PendingClears.resolveSampledColortexSide(3, sampleSide, 1 << 3, attSide) == 1,
            "ct3 keeps sample side when opposite side attached");

        int[] scRead = { 0, 1 };
        int[] scAtt = { 0, 0 };
        check(PendingClears.resolveSampledShadowcolorSide(0, scRead, 0b01, scAtt, true) == -1,
            "aliased attached sc0 returns -1 (dummy)");
        check(PendingClears.resolveSampledShadowcolorSide(0, scRead, 0b01, scAtt, false) == 1,
            "ping-pong attached sc0 flips to side 1");
        check(PendingClears.resolveSampledShadowcolorSide(1, scRead, 0b10, scAtt, false) == 1,
            "ping-pong sc1 reading opposite side stays 1");

        PendingClears pc = new PendingClears();
        pc.beginFrame(0xFFFF, new int[16], true, true, true, true, 0b11, new int[2]);
        pc.resetViewport();
        check(!pc.isColortex(0, 0) && !pc.isDepth(0) && pc.isShadow(0) && pc.isShadowcolor(0, 0),
            "resetViewport preserves shadow clears");
        pc.resetShadow();
        check(!pc.isShadow(0) && !pc.isShadowcolor(0, 0), "resetShadow clears shadow bits");

        pc.beginFrame(1, new int[16], true, true, true, true, 0b01, new int[2]);
        pc.resetAll();
        check(!pc.isColortex(0, 0) && !pc.isDepth(0) && !pc.isShadow(0) && !pc.isShadowcolor(0, 0),
            "resetAll clears everything");

        check(!MetalBackend.tryGenerateMipmaps(null), "tryGenerateMipmaps(null) returns false");
    }

    public static void main(String[] args) {
        testBeginConsumeAndDrop();
        testCopyPropagationAndDrop();
        testHazardRedirectionAndResets();
        System.out.println("[BloodstreamZipLazyClearTest] PASS (" + checks + " checks)");
    }
}
