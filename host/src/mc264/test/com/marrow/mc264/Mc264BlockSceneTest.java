package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import java.nio.charset.StandardCharsets;

/** Pure compile-only-CP unit tests for {@link Mc264BlockScene}, {@link ClientVfxCodec} 414..418, and {@link MarrowPackResources} grayscale shader. */
public final class Mc264BlockSceneTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkNear(float expected, float actual, float eps, String msg) {
        checks++;
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        try {
            testCodecAndShader();
            testColorAndFitDistance();
            testClipQuadY();
            testChunkedUpsertAndSlotIsolation();
            testWorldBlockAndUiQueueValidation();
        } finally {
            Mc264BlockScene.reset();
        }
        System.out.println("[Mc264BlockSceneTest] PASS (" + checks + " checks)");
    }

    private static void testCodecAndShader() {
        for (int op = 414; op <= 418; op++) {
            check(ClientVfxCodec.isClientSyncOp(op), "isClientSyncOp " + op);
            check(!ClientVfxCodec.isCommonSyncOp(op), "!isCommonSyncOp " + op);
        }
        check(!ClientVfxCodec.isClientSyncOp(413), "!isClientSyncOp 413");
        check(!ClientVfxCodec.isClientSyncOp(425), "!isClientSyncOp 425");
        check(ClientVfxCodec.isValidWorldBlockFlags(
            ClientVfxCodec.WORLD_BLOCK_FULLBRIGHT | ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST | ClientVfxCodec.WORLD_BLOCK_GRAYSCALE),
            "valid world block flags");
        check(!ClientVfxCodec.isValidWorldBlockFlags(
            ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST | ClientVfxCodec.WORLD_BLOCK_CLIP_UV_BOTTOM_UP),
            "mutually exclusive clip flags rejected");
        check(!ClientVfxCodec.isValidWorldBlockFlags(1 << 9), "reserved world block flag rejected");
        check(ClientVfxCodec.isValidBlockSceneScale(0.0f, 1.0f, 256.0f), "scale bounds ok");
        check(!ClientVfxCodec.isValidBlockSceneScale(-0.1f, 1.0f, 1.0f), "negative scale rejected");
        check(!ClientVfxCodec.isValidBlockSceneScale(Float.NaN, 1.0f, 1.0f), "NaN scale rejected");

        String fsh = new String(MarrowPackResources.builtinBlockGrayscaleFsh(), StandardCharsets.UTF_8);
        check(fsh.contains("0.299, 0.587, 0.114"), "grayscale shader uses Rec.601 luma");
        check(fsh.contains("ColorModulator"), "grayscale shader multiplies ColorModulator");
        check(MarrowPackResources.matchesBuiltinGrayscalePrefix("shaders"), "prefix shaders matches");
        check(MarrowPackResources.matchesBuiltinGrayscalePrefix("shaders/core"), "prefix shaders/core matches");
        check(!MarrowPackResources.matchesBuiltinGrayscalePrefix("textures"), "prefix textures rejected");
    }

    private static void testColorAndFitDistance() {
        check(Mc264BlockScene.multiplyColor(0xFFFFFFFF, 255, 0xFFFFFFFF) == 0xFFFFFFFF, "identity color");
        check(Mc264BlockScene.multiplyColor(0xFFFFFFFF, 255, 0xFF000080) == 0x80FF0000, "red half-alpha RGBA->ARGB");
        int shaded = Mc264BlockScene.multiplyColor(0xFFFFFFFF, 128, 0xFFFFFFFF);
        check(((shaded >>> 24) & 0xFF) == 255 && ((shaded >>> 16) & 0xFF) == 128, "brightness scales RGB only");

        float dSq = Mc264BlockScene.computeFitDistance(2.0f, 100, 100, 1.0f);
        float dNarrow = Mc264BlockScene.computeFitDistance(2.0f, 50, 100, 1.0f);
        float dZoom = Mc264BlockScene.computeFitDistance(2.0f, 100, 100, 2.0f);
        check(dNarrow > dSq, "narrow rect backs camera out to fit sphere");
        checkNear(dSq * 0.5f, dZoom, 1e-4f, "zoom 2x halves camera distance");
    }

    private static void testClipQuadY() {
        float[] side = {
            0, 0, 0, 0, 1, 255, 255, 255, 255,
            1, 0, 0, 1, 1, 255, 255, 255, 255,
            1, 1, 0, 1, 0, 255, 255, 255, 255,
            0, 1, 0, 0, 0, 255, 255, 255, 255,
        };
        float[] out = new float[72];

        int nGrow = Mc264BlockScene.clipQuadY(side, 0.0f, 0.5f, 1, false, out);
        check(nGrow == 1, "GROWUP emits 1 quad");
        float minY = 9, maxY = -9, minV = 9, maxV = -9;
        for (int i = 0; i < 4; i++) {
            minY = Math.min(minY, out[i * 9 + 1]);
            maxY = Math.max(maxY, out[i * 9 + 1]);
            minV = Math.min(minV, out[i * 9 + 4]);
            maxV = Math.max(maxV, out[i * 9 + 4]);
        }
        checkNear(0.0f, minY, 1e-4f, "GROWUP minY");
        checkNear(0.5f, maxY, 1e-4f, "GROWUP maxY");
        checkNear(0.5f, minV, 1e-4f, "GROWUP minV (mid texture)");
        checkNear(1.0f, maxV, 1e-4f, "GROWUP maxV (bottom texture)");

        int nRise = Mc264BlockScene.clipQuadY(side, 0.0f, 0.5f, 2, false, out);
        check(nRise == 1, "RISEUP emits 1 quad");
        minY = 9; maxY = -9; minV = 9; maxV = -9;
        for (int i = 0; i < 4; i++) {
            minY = Math.min(minY, out[i * 9 + 1]);
            maxY = Math.max(maxY, out[i * 9 + 1]);
            minV = Math.min(minV, out[i * 9 + 4]);
            maxV = Math.max(maxV, out[i * 9 + 4]);
        }
        checkNear(0.0f, minY, 1e-4f, "RISEUP minY");
        checkNear(0.5f, maxY, 1e-4f, "RISEUP maxY");
        checkNear(0.0f, minV, 1e-4f, "RISEUP minV (top texture)");
        checkNear(0.5f, maxV, 1e-4f, "RISEUP maxV (mid texture)");

        float[] top = {
            0, 1, 0, 0, 0, 255, 255, 255, 255,
            0, 1, 1, 0, 1, 255, 255, 255, 255,
            1, 1, 1, 1, 1, 255, 255, 255, 255,
            1, 1, 0, 1, 0, 255, 255, 255, 255,
        };
        check(Mc264BlockScene.clipQuadY(top, 0.0f, 0.5f, 1, true, out) == 1, "GROWUP caps UP face");
        checkNear(0.5f, out[1], 1e-4f, "GROWUP UP face clamped to 0.5");
        check(Mc264BlockScene.clipQuadY(top, 0.0f, 0.5f, 1, false, out) == 0, "GROWUP drops non-UP face above max");
        check(Mc264BlockScene.clipQuadY(top, 0.0f, 0.5f, 2, true, out) == 1, "RISEUP keeps UP face");
        checkNear(0.5f, out[1], 1e-4f, "RISEUP UP face shifted to 0.5");
        check(Mc264BlockScene.clipQuadY(side, 0.5f, 0.5f, 1, false, out) == 0, "zero-height clip dropped");
    }

    private static boolean upsertChunk(int slot, int sceneId, int flags, int total, int offset, int chunk, int stateId) {
        byte[] in = new byte[24 + chunk * 16];
        HostCallCodec.putLe32(in, 0, slot);
        HostCallCodec.putLe32(in, 4, sceneId);
        HostCallCodec.putLe32(in, 8, flags);
        HostCallCodec.putLe32(in, 12, total);
        HostCallCodec.putLe32(in, 16, offset);
        HostCallCodec.putLe32(in, 20, chunk);
        for (int i = 0; i < chunk; i++) {
            int o = 24 + i * 16;
            HostCallCodec.putLe32(in, o + 8, stateId);
            HostCallCodec.putLe32(in, o + 12, 0xFFFFFFFF);
        }
        byte[] out = new byte[1];
        int rc = Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT, in, in.length, out, 1);
        return rc == 1 && out[0] == 1;
    }

    private static void testChunkedUpsertAndSlotIsolation() {
        Mc264BlockScene.reset();
        int total = ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS;
        int sent = 0;
        while (sent < total) {
            int cn = Math.min(16_384, total - sent);
            check(upsertChunk(1, 10, ClientVfxCodec.SCENE_CULL_NEIGHBORS, total, sent, cn, 1), "chunk at " + sent);
            sent += cn;
        }
        check(Mc264BlockScene.retainedSceneCount() == 1, "1 scene committed");
        check(Mc264BlockScene.retainedTotalBlocks() == 100_000, "100k blocks retained");
        check(!upsertChunk(1, 10, ClientVfxCodec.SCENE_APPEND, 1, 0, 1, 1), "100,001 rejected");
        check(!upsertChunk(1, 11, 0, 20, 5, 5, 1), "out-of-order chunk rejected");
        check(upsertChunk(2, 10, 0, 4, 0, 4, 2), "slot 2 scene 10 ok");
        check(Mc264BlockScene.retainedTotalBlocks() == 100_004, "100,004 total");
        check(Mc264BlockScene.clearSlot(1) == 1, "clearSlot(1) removes 1");
        check(Mc264BlockScene.retainedSceneCount() == 1 && Mc264BlockScene.retainedTotalBlocks() == 4, "slot 2 preserved");
        byte[] freeReq = new byte[8];
        HostCallCodec.putLe32(freeReq, 0, 2);
        HostCallCodec.putLe32(freeReq, 4, 0);
        byte[] out = new byte[1];
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE, freeReq, 8, out, 1) == 1 && out[0] == 1, "free(0) ok");
        check(Mc264BlockScene.retainedSceneCount() == 0 && Mc264BlockScene.retainedTotalBlocks() == 0, "all freed");
    }

    private static void testWorldBlockAndUiQueueValidation() {
        Mc264BlockScene.reset();
        byte[] wb = new byte[8 + 60];
        HostCallCodec.putLe32(wb, 0, 3);
        HostCallCodec.putLe32(wb, 4, 1);
        HostCallCodec.putLe64(wb, 8, Double.doubleToRawLongBits(1.0));
        HostCallCodec.putLe64(wb, 16, Double.doubleToRawLongBits(64.0));
        HostCallCodec.putLe64(wb, 24, Double.doubleToRawLongBits(2.0));
        HostCallCodec.putLe32(wb, 32, 1);
        HostCallCodec.putLe32(wb, 36, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(wb, 40, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(wb, 44, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(wb, 48, 0xFFFFFF80);
        HostCallCodec.putLe32(wb, 52, Float.floatToRawIntBits(0.0f));
        HostCallCodec.putLe32(wb, 56, Float.floatToRawIntBits(0.6f));
        wb[61] = 15;
        wb[62] = 15;
        wb[64] = (byte) ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST;
        byte[] out4 = new byte[4];
        int rc = Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW, wb, wb.length, out4, 4);
        check(rc == 4 && HostCallCodec.getLe32(out4, 0) == 1, "world_block_draw accepts 1");
        check(Mc264BlockScene.hasPendingWorldDraws(), "hasPendingWorldDraws true");
        Mc264BlockScene.clearSlot(3);
        check(!Mc264BlockScene.hasPendingWorldDraws(), "clearSlot drops queued world blocks");

        byte[] ui = new byte[64];
        HostCallCodec.putLe32(ui, 0, 3);
        HostCallCodec.putLe32(ui, 4, 9);
        HostCallCodec.putLe32(ui, 8, ClientVfxCodec.UI_SCENE_GRAYSCALE);
        HostCallCodec.putLe32(ui, 20, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(ui, 24, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(ui, 44, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(ui, 56, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(ui, 60, Float.floatToRawIntBits(128.0f));
        byte[] out1 = new byte[1];
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, ui, 64, out1, 1) == 1 && out1[0] == 0, "ui scene missing rejected");
        check(upsertChunk(3, 9, 0, 1, 0, 1, 1), "upsert scene 9");
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, ui, 64, out1, 1) == 1 && out1[0] == 1, "ui scene accepted");
        check(Mc264BlockScene.hasPendingUiScenes(), "hasPendingUiScenes true");
        Mc264BlockScene.endFrame();
        check(!Mc264BlockScene.hasPendingUiScenes(), "endFrame clears ui scenes");
    }
}