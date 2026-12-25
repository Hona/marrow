package com.marrow.mc264;

import com.marrow.hostcore.WorldRenderCodec;
import com.marrow.hostcore.WorldRenderCodec.UiEntity;
import com.marrow.hostcore.WorldRenderCodec.WorldItem;
import com.marrow.hostcore.WorldRenderCodec.WorldText;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.item.ItemDisplayContext;

/** Unit tests for {@link WorldRenderCodec} and {@link Mc264WorldItemText}. */
public final class Mc264WorldItemTextTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkNear(float got, float want, float eps, String msg) {
        checks++;
        if (!Float.isFinite(got) || Math.abs(got - want) > eps) {
            throw new AssertionError("FAIL: " + msg + " (got " + got + ", want " + want + ")");
        }
    }

    private static void putItem(ByteBuffer bb, int o, long hash, int meta, int dctx, int space, int flags) {
        bb.putLong(o, hash);
        bb.putInt(o + 8, meta);
        bb.put(o + 12, (byte) dctx);
        bb.put(o + 13, (byte) space);
        bb.put(o + 14, (byte) 13);
        bb.put(o + 15, (byte) 15);
        bb.putDouble(o + 16, 1.5);
        bb.putDouble(o + 24, 65.25);
        bb.putDouble(o + 32, -3.5);
        bb.putFloat(o + 40, 0f);
        bb.putFloat(o + 44, 0f);
        bb.putFloat(o + 48, 0f);
        bb.putFloat(o + 52, 1f);
        bb.putFloat(o + 56, 0.5f);
        bb.putFloat(o + 60, 0.5f);
        bb.putFloat(o + 64, 0.01f);
        bb.putShort(o + 68, (short) flags);
        bb.putShort(o + 70, (short) 0);
    }

    private static void testCodecsAndCaps() {
        check(WorldRenderCodec.rgbaToArgb(0x11223344) == 0x44112233, "rgbaToArgb");
        check(WorldRenderCodec.rgbaToArgb(0xFF0000FF) == 0xFFFF0000, "rgbaToArgb opaque red");

        ByteBuffer ib = ByteBuffer.allocate(16 + 3 * 72).order(ByteOrder.LITTLE_ENDIAN);
        ib.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
        ib.putInt(4, 3);
        putItem(ib, 16, 0xAAAAL, 7, 6, WorldRenderCodec.SPACE_WORLD, WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT);
        putItem(ib, 88, 0xBBBBL, 0, 8, WorldRenderCodec.SPACE_FIRST_PERSON_MAIN_HAND, WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        putItem(ib, 160, 0L, 0, 8, WorldRenderCodec.SPACE_WORLD, 0); // invalid hash=0
        ArrayList<WorldItem> w = new ArrayList<>();
        ArrayList<WorldItem> mh = new ArrayList<>();
        ArrayList<WorldItem> oh = new ArrayList<>();
        int n = WorldRenderCodec.decodeWorldItems(ib, w, mh, oh);
        check(n == 2 && w.size() == 1 && mh.size() == 1 && oh.isEmpty(), "decodeWorldItems splits spaces and skips invalid");
        check(w.get(0).metaId() == 7 && w.get(0).blockLight() == 13, "world item meta & light");

        // ENTITY_PHASE is known, and refused together with the lighting it cannot have.
        putItem(ib, 160, 0xCCCCL, 0, 8, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE | WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        putItem(ib, 16, 0xAAAAL, 7, 6, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE | WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT);
        w.clear();
        mh.clear();
        check(WorldRenderCodec.decodeWorldItems(ib, w, mh, oh) == 2 && w.size() == 1 && w.get(0).itemHash() == 0xCCCCL,
            "decodeWorldItems accepts ENTITY_PHASE and skips ENTITY_PHASE | FLAT_LIGHT");

        // Reject malformed length.
        ib.putInt(4, 4);
        check(WorldRenderCodec.decodeWorldItems(ib, w, mh, oh) == -1, "reject bad item count framing");

        // World text decode + UTF-8 + transparent skip.
        byte[] pool = "12.5K".getBytes(StandardCharsets.UTF_8);
        ByteBuffer tb = ByteBuffer.allocate(16 + 2 * 64 + pool.length).order(ByteOrder.LITTLE_ENDIAN);
        tb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
        tb.putInt(4, 2);
        tb.putInt(8, pool.length);
        for (int i = 0; i < 2; i++) {
            int o = 16 + i * 64;
            tb.putDouble(o, 0.5); tb.putDouble(o + 8, 65.0); tb.putDouble(o + 16, 4.99);
            tb.putFloat(o + 36, 1.0f);
            tb.putFloat(o + 40, 0.015f);
            tb.putInt(o + 44, i == 0 ? 0xFFFFFFFF : 0xFFFFFF00); // second has alpha 0
            tb.putInt(o + 52, 0);
            tb.putShort(o + 56, (short) pool.length);
            tb.put(o + 58, (byte) 15);
            tb.put(o + 59, (byte) 12);
            tb.putShort(o + 60, (short) (WorldRenderCodec.TEXT_ALIGN_CENTER | WorldRenderCodec.TEXT_FLAG_POLYGON_OFFSET));
        }
        tb.position(16 + 128);
        tb.put(pool);
        tb.position(0);
        ArrayList<WorldText> texts = new ArrayList<>();
        check(WorldRenderCodec.decodeWorldTexts(tb, texts) == 1, "decodeWorldTexts skips alpha=0");
        check("12.5K".equals(texts.get(0).text()), "decoded UTF-8 text");
        check(texts.get(0).argb() == 0xFFFFFFFF, "decoded ARGB");
        check(texts.get(0).outlineArgb() == 0, "legacy world text has outlineArgb=0");

        // Outlined world text: hdrFlags=TEXT_HDR_FLAG_OUTLINES + trailing count*4 RGBA,
        // including non-zero buffer position, skipped alpha=0 foreground, and alpha=0 outline normalization.
        byte[] opool = "bzz".getBytes(StandardCharsets.UTF_8);
        int oPktLen = 16 + 4 * 64 + opool.length + 4 * 4;
        int lead = 7;
        ByteBuffer otb = ByteBuffer.allocate(lead + oPktLen).order(ByteOrder.LITTLE_ENDIAN);
        otb.putInt(lead, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
        otb.putInt(lead + 4, 4);
        otb.putInt(lead + 8, opool.length);
        otb.putInt(lead + 12, WorldRenderCodec.TEXT_HDR_FLAG_OUTLINES);
        for (int i = 0; i < 4; i++) {
            int o = lead + 16 + i * 64;
            otb.putDouble(o, 1.0); otb.putDouble(o + 8, 66.0); otb.putDouble(o + 16, 2.0);
            otb.putFloat(o + 36, 1.0f);
            otb.putFloat(o + 40, 0.02f);
            otb.putInt(o + 44, i == 1 ? 0xFFFFFF00 : 0xFFE066FF); // cmd 1 skipped (alpha=0)
            otb.putInt(o + 52, 0);
            otb.putShort(o + 56, (short) opool.length);
            otb.put(o + 58, (byte) 15);
            otb.put(o + 59, (byte) 15);
            otb.putShort(o + 60, (short) (WorldRenderCodec.TEXT_ALIGN_CENTER | WorldRenderCodec.TEXT_FLAG_BILLBOARD));
        }
        int opoolOff = lead + 16 + 4 * 64;
        otb.position(opoolOff);
        otb.put(opool);
        int oOutOff = opoolOff + opool.length;
        otb.putInt(oOutOff, 0xF0EBCCFF);      // cmd 0 -> 0xFFF0EBCC (vanilla black glow-sign cream)
        otb.putInt(oOutOff + 4, 0xFF0000FF);  // cmd 1 (skipped fg, must not shift cmd 2)
        otb.putInt(oOutOff + 8, 0x11223380);  // cmd 2 -> 0x80112233
        otb.putInt(oOutOff + 12, 0x11223300); // cmd 3 -> alpha 0 normalized to 0
        otb.position(lead);
        otb.limit(lead + oPktLen);
        ArrayList<WorldText> otexts = new ArrayList<>();
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == 3, "decodeWorldTexts outlined count");
        check(otexts.get(0).outlineArgb() == 0xFFF0EBCC, "outline 0 RGBA->ARGB");
        check(otexts.get(1).outlineArgb() == 0x80112233, "outline 2 aligned after skipped cmd");
        check(otexts.get(2).outlineArgb() == 0, "outline 3 alpha=0 normalized to 0");

        // Malformed outline framing and unknown header flags fail closed.
        otb.putInt(lead + 12, 0);
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == -1, "reject trailing bytes without flag");
        otb.putInt(lead + 12, 2);
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == -1, "reject unknown hdr flag");
        otb.putInt(lead + 12, WorldRenderCodec.TEXT_HDR_FLAG_OUTLINES);
        otb.limit(lead + oPktLen - 4);
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == -1, "reject truncated trailing outlines");
        otb.limit(lead + oPktLen);

        // UiEntity decode + cap of 16 via Mc264WorldItemText + RenderpearlWorldBridge sink.
        ByteBuffer eb = ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN);
        eb.putInt(0, WorldRenderCodec.MRHI_RES_UI_ENTITY);
        eb.putLong(16, 0xCAFEBABEL);
        eb.putFloat(24, 10f); eb.putFloat(28, 20f); eb.putFloat(32, 25f); eb.putFloat(36, 25f);
        eb.putFloat(40, 10f); eb.putFloat(44, 20f); eb.putFloat(48, 25f); eb.putFloat(52, 25f);
        eb.putFloat(56, 0f); eb.putFloat(60, 30f); eb.putFloat(64, 15f);
        UiEntity ue = WorldRenderCodec.decodeUiEntity(eb);
        check(ue != null && ue.typeHash() == 0xCAFEBABEL && ue.scale() == 0f, "decodeUiEntity");

        try (Mc264WorldItemText wit = new Mc264WorldItemText(null, null);
             RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.setWorldRenderSink(wit::applyResourcePacket);
            for (int i = 0; i < 20; i++) {
                bridge.enqueueResourceCommand(eb.array().clone());
            }
            check(wit.pendingUiEntityCount() == WorldRenderCodec.MAX_UI_ENTITIES_PER_FRAME, "Ui.entity capped at 16/frame");
            check(wit.hasPendingUiEntities(), "hasPendingUiEntities");
            byte[] oPktCopy = new byte[oPktLen];
            otb.duplicate().get(oPktCopy);
            bridge.enqueueResourceCommand(oPktCopy);
            check(wit.pendingWorldTextCount() == 3, "outlined world text routed via sink");
            check(wit.pendingWorldText(0).outlineArgb() == 0xFFF0EBCC, "queued outlineArgb 0");
            check(wit.pendingWorldText(1).outlineArgb() == 0x80112233, "queued outlineArgb 1");
            check(wit.pendingWorldText(2).outlineArgb() == 0, "queued outlineArgb 2 normalized");
            wit.endFrame();
            check(!wit.hasPendingUiEntities() && wit.pendingUiEntityCount() == 0, "endFrame clears Ui.entity");
            check(wit.pendingWorldTextCount() == 0, "endFrame clears world text");
        }
    }

    private static void testHelpersAndBoatState() {
        try {
            check(Mc264WorldItemText.mapDisplayContext(6) == ItemDisplayContext.GUI, "display ctx GUI");
            check(Mc264WorldItemText.mapDisplayContext(8) == ItemDisplayContext.FIXED, "display ctx FIXED");
            check(Mc264WorldItemText.mapDisplayContext(9) == ItemDisplayContext.ON_SHELF, "display ctx ON_SHELF");
        } catch (NoClassDefFoundError skip) {
            System.out.println("[Mc264WorldItemTextTest] SKIP ItemDisplayContext enum check on compile-only CP: " + skip.getMessage());
        }
        checkNear(Mc264WorldItemText.computeAlignedTextX(WorldRenderCodec.TEXT_ALIGN_LEFT, 40), 0f, 1e-6f, "align left");
        checkNear(Mc264WorldItemText.computeAlignedTextX(WorldRenderCodec.TEXT_ALIGN_CENTER, 40), -20f, 1e-6f, "align center");
        checkNear(Mc264WorldItemText.computeAlignedTextX(WorldRenderCodec.TEXT_ALIGN_RIGHT, 40), -40f, 1e-6f, "align right");
        checkNear(Mc264WorldItemText.computeEntityScale(0f, 50, 50, 0.6f, 1.8f), (50.0f * 0.62f) / 1.8f, 1e-4f, "auto-fit scale");
        checkNear(Mc264WorldItemText.computeEntityScale(30f, 50, 50, 0.6f, 1.8f), 30.0f, 1e-4f, "explicit scale");

        BoatRenderState boat = new BoatRenderState();
        boat.isUnderWater = false;
        boat.yRot = 90f;
        boat.shadowRadius = 1.0f;
        Mc264WorldItemText.prepareGuiEntityState(boat);
        check(boat.isUnderWater, "BoatRenderState.isUnderWater forced true for GUI");
        checkNear(boat.yRot, 0f, 1e-6f, "boat yRot zeroed");
        checkNear(boat.shadowRadius, 0f, 1e-6f, "boat shadow cleared");

        try {
            LivingEntityRenderState living = new LivingEntityRenderState();
            living.scale = 2.0f;
            living.boundingBoxWidth = 1.2f;
            living.boundingBoxHeight = 3.6f;
            living.eyeHeight = 3.2f;
            living.bodyRot = 42f;
            Mc264WorldItemText.prepareGuiEntityState(living);
            checkNear(living.scale, 1.0f, 1e-6f, "living scale normalized");
            checkNear(living.boundingBoxHeight, 1.8f, 1e-6f, "living bbH normalized");
            checkNear(living.bodyRot, 180.0f, 1e-6f, "living faces viewer");
        } catch (NoClassDefFoundError skip) {
            System.out.println("[Mc264WorldItemTextTest] SKIP LivingEntityRenderState check on compile-only CP: " + skip.getMessage());
        }
    }

    public static void main(String[] args) {
        testCodecsAndCaps();
        testHelpersAndBoatState();
        System.out.println("[Mc264WorldItemTextTest] PASS (" + checks + " checks)");
    }
}
