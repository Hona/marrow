package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unit tests for {@code TBL_STATE_PROP}/{@code MBSP}, {@code MITM}, {@code TBL_KEYBIND}, map colors, and break/item flags. */
public final class McntExtensionsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkThrows(Runnable r, String msg) {
        checks++;
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + msg);
    }

    private static int align8(int n) {
        return (n + 7) & ~7;
    }

    private static int[] addStr(ByteArrayOutputStream pool, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int off = pool.size();
        pool.write(b, 0, b.length);
        return new int[] { off, b.length };
    }

    private static void putDir(ByteBuffer bb, int tbl, int off, int cnt, int stride, int ext) {
        int base = ItemDef88.MCNT_HEADER_BYTES + tbl * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(base, off);
        bb.putInt(base + 4, cnt);
        bb.putInt(base + 8, stride);
        bb.putInt(base + 12, ext);
    }

    public static void main(String[] args) {
        testMapColorAndKeybindCategory();
        testEventAndItemFlags();
        testMbspMitmAndKeybinds();
        testMttpAndTooltipWire();
        System.out.println("McntExtensionsTest: OK (" + checks + " checks)");
    }

    private static void testMapColorAndKeybindCategory() {
        check(McntDefs.extractMapColorRgb(0) == -1, "0 -> unspecified");
        check(McntDefs.extractMapColorRgb(0xFF707070) == 0x707070, "ARGB stone");
        check(McntDefs.extractMapColorRgb(0x707070FF) == 0x707070, "RGBA stone");
        check(McntDefs.extractMapColorRgb(0xFF8F7748) == 0x8F7748, "ARGB wood");
        check(McntDefs.extractMapColorRgb(0x00707070) == 0x707070, "24-bit RGB");
        check(McntDefs.extractMapColorRgb(0xFFFFFFFF) == 0xFFFFFF, "white");

        check("theoneprobe:keys".equals(McntDefs.normalizeKeybindCategoryId(
            "theoneprobe:toggle_visible", "key.category.theoneprobe.keys")), "26.4 key.category.*");
        check("constructionwand:main".equals(McntDefs.normalizeKeybindCategoryId(
            "constructionwand:opt_key", "key.categories.constructionwand")), "legacy key.categories.<mod>");
        check("minecraft:misc".equals(McntDefs.normalizeKeybindCategoryId(
            "demo:k", "key.categories.misc")), "vanilla misc");
        check("demo:custom".equals(McntDefs.normalizeKeybindCategoryId(
            "demo:k", "demo:custom")), "explicit ns:path");
        check("demo:keys".equals(McntDefs.normalizeKeybindCategoryId(
            "demo:k", "")), "empty fallback");

        check(McntDefs.isValidPropertyToken("half_2"), "valid prop token");
        check(!McntDefs.isValidPropertyToken("Half"), "uppercase rejected");
        check(!McntDefs.isValidPropertyToken("a-b"), "hyphen rejected");
        check(!McntDefs.isValidPropertyToken(""), "empty rejected");
        check(Msh2ShapeReader.MAX_STATE_KEY == 4095, "MSH2 MAX_STATE_KEY=4095");
    }

    private static void testEventAndItemFlags() {
        int brk = WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, 0, true,
            WorldEventGate.EV_FLAG_CAN_HARVEST | WorldEventGate.EV_FLAG_CREATIVE | (1 << 12));
        check((brk & WorldEventGate.EV_FLAG_CAN_HARVEST) != 0, "CAN_HARVEST kept on BREAK");
        check((brk & WorldEventGate.EV_FLAG_CREATIVE) != 0, "CREATIVE kept on BREAK");
        check((brk & (1 << 12)) == 0, "unknown bit stripped");

        int inter = WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_INTERACT, 0, false,
            WorldEventGate.EV_FLAG_CAN_HARVEST);
        check((inter & WorldEventGate.EV_FLAG_CAN_HARVEST) == 0, "CAN_HARVEST stripped on INTERACT");
        int place = WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_PLACE, 0, false,
            WorldEventGate.EV_FLAG_CAN_HARVEST);
        check((place & WorldEventGate.EV_FLAG_CAN_HARVEST) == 0, "CAN_HARVEST stripped on PLACE");

        check(ItemDetailsCodec.FLAG_MASK == 0x001F_FFFF, "ItemDetails FLAG_MASK=0x1FFFFF");
        byte[] sum = new byte[ItemDetailsCodec.SUMMARY_BYTES];
        int inFlags = ItemDetailsCodec.FLAG_GLINT
            | (ItemDetailsCodec.EQUIP_HEAD << ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT)
            | (ItemDetailsCodec.FLAG_MASK + 1);
        check(ItemDetailsCodec.encodeSummary(sum, 0, 1, 0, 165, inFlags, 0L, 0, 0, 0) == 36, "encodeSummary");
        int outFlags = Xxh64.le32(sum, 12);
        check(((outFlags & ItemDetailsCodec.FLAG_EQUIP_SLOT_MASK) >>> ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT)
            == ItemDetailsCodec.EQUIP_HEAD, "EQUIP_HEAD preserved");
        check((outFlags & (ItemDetailsCodec.FLAG_MASK + 1)) == 0, "reserved flag stripped");
    }

    private static void testMbspMitmAndKeybinds() {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sBlk = addStr(pool, "fwaystones:waystone");
        int[] sHalf = addStr(pool, "fwaystones:half");
        int[] sHalfVals = addStr(pool, "lower,upper");
        int[] sMossy = addStr(pool, "fwaystones:mossy");
        int[] sAge = addStr(pool, "demo:age");
        int[] sKb = addStr(pool, "theoneprobe:toggle_visible");
        int[] sKbCat = addStr(pool, "key.category.theoneprobe.keys");
        int[] sRep = addStr(pool, "#minecraft:iron_tool_materials");
        int[] sAst = addStr(pool, "minecraft:iron");
        int[] sSnd = addStr(pool, "minecraft:item.armor.equip_iron");
        byte[] poolBytes = pool.toByteArray();

        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES; // 320
        int kbOff = align8(blkOff + McntDefs.STRIDE_BLOCK);
        int spOff = align8(kbOff + McntDefs.STRIDE_KEYBIND);
        int poolOff = align8(spOff + 3 * McntDefs.STRIDE_STATE_PROP);
        int mbspOff = align8(poolOff + poolBytes.length);
        int mbspLen = McntDefs.MBSP_HEADER_BYTES + McntDefs.STRIDE_MBSP_ENTRY + 2 * 4;
        int mitmOff = align8(mbspOff + mbspLen);
        int mitmLen = McntDefs.MITM_HEADER_BYTES + McntDefs.STRIDE_ITEM_META;
        int total = mitmOff + mitmLen;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, 1 | McntDefs.MCNT_FLAG_BLOCK_STATE_PROPS | McntDefs.MCNT_FLAG_ITEM_META);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);

        putDir(bb, McntDefs.TBL_BLOCK, blkOff, 1, McntDefs.STRIDE_BLOCK, 0);
        putDir(bb, McntDefs.TBL_CHEMICAL, 0, 0, 0, mitmOff);
        putDir(bb, McntDefs.TBL_KEYBIND, kbOff, 1, McntDefs.STRIDE_KEYBIND, 0);
        putDir(bb, McntDefs.TBL_STATE_PROP, spOff, 3, McntDefs.STRIDE_STATE_PROP, mbspOff);

        // Block 0
        bb.putLong(blkOff, Xxh64.hash("fwaystones:waystone"));
        bb.putInt(blkOff + 8, sBlk[0]);
        bb.putInt(blkOff + 12, sBlk[1]);
        bb.putFloat(blkOff + 16, 4.0f);
        bb.putFloat(blkOff + 20, 6.0f);
        raw[blkOff + McntDefs.BLOCK_SOUND_OFFSET] = (byte) McntDefs.BLOCK_SOUND_DEEPSLATE;
        bb.putShort(blkOff + 30, (short) (McntDefs.STATE_FACING | McntDefs.STATE_WATERLOGGED));
        bb.putInt(blkOff + 44, 0x707070FF);

        // Keybind 0
        bb.putLong(kbOff, Xxh64.hash("theoneprobe:toggle_visible"));
        bb.putInt(kbOff + 8, sKb[0]);
        bb.putInt(kbOff + 12, sKb[1]);
        bb.putInt(kbOff + 16, sKbCat[0]);
        bb.putInt(kbOff + 20, sKbCat[1]);
        bb.putShort(kbOff + 24, (short) 0);
        bb.putShort(kbOff + 26, (short) 0);
        raw[kbOff + 28] = McntDefs.KEYCTX_INGAME;

        // StateProp 0: mossy (bool), 1: half (enum lower,upper), 2: age (int 0..3)
        bb.putLong(spOff, Xxh64.hash("fwaystones:mossy"));
        bb.putInt(spOff + 8, sMossy[0]); bb.putInt(spOff + 12, sMossy[1]);
        raw[spOff + 24] = McntDefs.PROP_BOOL; raw[spOff + 25] = 1;
        bb.putShort(spOff + 26, (short) 2);

        int sp1 = spOff + 32;
        bb.putLong(sp1, Xxh64.hash("fwaystones:half"));
        bb.putInt(sp1 + 8, sHalf[0]); bb.putInt(sp1 + 12, sHalf[1]);
        bb.putInt(sp1 + 16, sHalfVals[0]); bb.putInt(sp1 + 20, sHalfVals[1]);
        raw[sp1 + 24] = McntDefs.PROP_ENUM; raw[sp1 + 25] = 1;
        bb.putShort(sp1 + 26, (short) 2);

        int sp2 = spOff + 64;
        bb.putLong(sp2, Xxh64.hash("demo:age"));
        bb.putInt(sp2 + 8, sAge[0]); bb.putInt(sp2 + 12, sAge[1]);
        raw[sp2 + 24] = McntDefs.PROP_INT; raw[sp2 + 25] = 2;
        bb.putShort(sp2 + 26, (short) 4);
        bb.putShort(sp2 + 28, (short) 0);

        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        // MBSP links block 0 -> [1 (half), 0 (mossy)] in exact insertion order (not sorted by propIdx).
        bb.putInt(mbspOff, McntDefs.MBSP_MAGIC);
        bb.putInt(mbspOff + 4, 1);
        bb.putInt(mbspOff + 8, McntDefs.STRIDE_MBSP_ENTRY);
        bb.putInt(mbspOff + 12, 2);
        bb.putInt(mbspOff + 16, 0);
        bb.putShort(mbspOff + 20, (short) 0);
        raw[mbspOff + 22] = 2;
        raw[mbspOff + 23] = 0;
        bb.putInt(mbspOff + 24, 1);
        bb.putInt(mbspOff + 28, 0);

        // MITM entry for item_idx 1 (of 2)
        bb.putInt(mitmOff, McntDefs.MITM_MAGIC);
        bb.putInt(mitmOff + 4, 1);
        bb.putInt(mitmOff + 8, McntDefs.STRIDE_ITEM_META);
        bb.putInt(mitmOff + 12, McntDefs.MITM_VERSION);
        bb.putInt(mitmOff + 16, 1);
        bb.putInt(mitmOff + 20, 0);
        bb.putInt(mitmOff + 24, sRep[0]); bb.putInt(mitmOff + 28, sRep[1]);
        bb.putInt(mitmOff + 32, sAst[0]); bb.putInt(mitmOff + 36, sAst[1]);
        bb.putInt(mitmOff + 40, sSnd[0]); bb.putInt(mitmOff + 44, sSnd[1]);

        McntDefs.BlockDef[] blocks = McntDefs.decodeBlocksFromMcnt(raw, 0);
        check(blocks.length == 1, "1 block decoded");
        check(blocks[0].sound() == McntDefs.BLOCK_SOUND_DEEPSLATE, "MBSP preserves BlockDef sound");
        List<McntDefs.StatePropDef> linked = blocks[0].stateProps();
        check(linked.size() == 2, "2 linked MBSP props");
        check("half".equals(linked.get(0).propName()) && linked.get(0).isDoubleBlockHalf(), "first is half (DoubleBlockHalf)");
        check(linked.get(0).allowedValueStrings().equals(Set.of("lower", "upper")), "half allowed values");
        check("mossy".equals(linked.get(1).propName()) && !linked.get(1).isDoubleBlockHalf(), "second is mossy");
        check(linked.get(1).allowedValueStrings().equals(Set.of("false", "true")), "mossy allowed values");

        McntDefs.StatePropDef[] allProps = McntDefs.parseStateProps(raw);
        check(allProps[2].allowedValueStrings().equals(Set.of("0", "1", "2", "3")), "age 0..3");

        McntDefs.KeybindDef[] kbs = McntDefs.parseKeybinds(raw, 5);
        check(kbs.length == 1 && kbs[0].defId() == 5, "keybind rebased");
        check("theoneprobe:toggle_visible".equals(kbs[0].id()) && kbs[0].defaultKey() == 0, "keybind fields");

        Map<Integer, McntDefs.ItemMeta> metas = McntDefs.parseItemMeta(raw, 2, 10);
        check(metas.size() == 1 && metas.containsKey(11), "MITM rebased to 11");
        McntDefs.ItemMeta im = metas.get(11);
        check("#minecraft:iron_tool_materials".equals(im.repairIngredient()), "MITM repair");
        check("minecraft:iron".equals(im.equipAsset()), "MITM asset");
        check("minecraft:item.armor.equip_iron".equals(im.equipSound()), "MITM sound");

        // Negative validation checks.
        byte[] badMbsp = raw.clone();
        ByteBuffer.wrap(badMbsp).order(ByteOrder.LITTLE_ENDIAN).putInt(mbspOff + 24, 99);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badMbsp, 0), "MBSP prop_idx OOB");

        byte[] badMitm = raw.clone();
        ByteBuffer.wrap(badMitm).order(ByteOrder.LITTLE_ENDIAN).putInt(mitmOff + 20, 1);
        checkThrows(() -> McntDefs.parseItemMeta(badMitm, 2, 0), "MITM non-zero flags");
    }

    private static void testMttpAndTooltipWire() {
        check(McntDefs.MCNT_MTTP_DIR_EXT_OFF == 0xAC, "MTTP dir ext offset is 0xAC (TBL_EFFECT + 12)");
        check(McntDefs.MCNT_MTTP_DIR_EXT_OFF
            == ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_EFFECT * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12,
            "MTTP dir ext offset matches TBL_EFFECT");

        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] k0 = addStr(pool, "tooltip.wand.desc");
        int[] k1 = addStr(pool, "tooltip.wand.shift");
        int[] k2 = addStr(pool, "tooltip.chisel.caf\u00e9");
        int[] kCtrl = addStr(pool, "bad\nkey");
        byte[] poolBytes = pool.toByteArray();

        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mttpOff = align8(poolOff + poolBytes.length);
        int entriesOff = mttpOff + McntDefs.MTTP_HEADER_BYTES;
        int linesOff = entriesOff + 2 * McntDefs.STRIDE_ITEM_TOOLTIP_ENTRY;
        int total = linesOff + 3 * McntDefs.STRIDE_ITEM_TOOLTIP_LINE;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntDefs.MCNT_FLAG_ITEM_TOOLTIPS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        putDir(bb, McntDefs.TBL_EFFECT, 0, 0, McntDefs.STRIDE_EFFECT, mttpOff);

        // MTTP header: 2 entries, 3 lines.
        bb.putInt(mttpOff, McntDefs.MTTP_MAGIC);
        bb.putInt(mttpOff + 4, 2);
        bb.putInt(mttpOff + 8, McntDefs.STRIDE_ITEM_TOOLTIP_ENTRY);
        bb.putInt(mttpOff + 12, McntDefs.MTTP_VERSION);
        bb.putInt(mttpOff + 16, 3);
        bb.putInt(mttpOff + 20, McntDefs.STRIDE_ITEM_TOOLTIP_LINE);
        // Entry 0: item_idx=0, start=0, count=2.
        bb.putInt(entriesOff, 0);
        bb.putShort(entriesOff + 4, (short) 0);
        raw[entriesOff + 6] = 2;
        raw[entriesOff + 7] = 0;
        // Entry 1: item_idx=2, start=2, count=1.
        bb.putInt(entriesOff + 8, 2);
        bb.putShort(entriesOff + 12, (short) 2);
        raw[entriesOff + 14] = 1;
        raw[entriesOff + 15] = 0;
        // Lines 0..2.
        bb.putInt(linesOff, k0[0]);
        bb.putInt(linesOff + 4, k0[1]);
        bb.putInt(linesOff + 8, 0);
        raw[linesOff + 12] = 0;
        int l1 = linesOff + 16;
        bb.putInt(l1, k1[0]);
        bb.putInt(l1 + 4, k1[1]);
        bb.putInt(l1 + 8, 0x55FFFF);
        raw[l1 + 12] = (byte) (McntDefs.ITEM_TOOLTIP_FLAG_ITALIC | McntDefs.ITEM_TOOLTIP_FLAG_BOLD);
        int l2 = linesOff + 32;
        bb.putInt(l2, k2[0]);
        bb.putInt(l2 + 4, k2[1]);
        bb.putInt(l2 + 8, 0);
        raw[l2 + 12] = (byte) McntDefs.ITEM_TOOLTIP_FLAG_HAS_COLOR;

        Map<Integer, List<McntDefs.ItemTooltipLine>> parsed = McntDefs.parseItemTooltips(raw, 3, 20);
        check(parsed.size() == 2 && parsed.containsKey(20) && parsed.containsKey(22), "MTTP rebased keys");
        check(parsed.get(20).size() == 2, "MTTP item 20 has 2 lines");
        check("tooltip.wand.desc".equals(parsed.get(20).get(0).key()) && parsed.get(20).get(0).colorRgb() == 0, "MTTP line 0");
        check("tooltip.wand.shift".equals(parsed.get(20).get(1).key())
            && parsed.get(20).get(1).colorRgb() == 0x55FFFF
            && parsed.get(20).get(1).flags() == (McntDefs.ITEM_TOOLTIP_FLAG_ITALIC | McntDefs.ITEM_TOOLTIP_FLAG_BOLD),
            "MTTP line 1 styled");
        check("tooltip.chisel.caf\u00e9".equals(parsed.get(22).get(0).key())
            && parsed.get(22).get(0).flags() == McntDefs.ITEM_TOOLTIP_FLAG_HAS_COLOR, "MTTP line 2 UTF-8 + black");

        // Flag clear -> empty map (legacy .clot compatibility).
        byte[] noFlag = raw.clone();
        ByteBuffer.wrap(noFlag).order(ByteOrder.LITTLE_ENDIAN).putInt(8, 1);
        check(McntDefs.parseItemTooltips(noFlag, 3, 0).isEmpty(), "MTTP absent when flag clear");

        // Negative MTTP checks.
        checkThrows(() -> McntDefs.parseItemTooltips(raw, 0, 0), "MTTP entry_count > itemCount=0");
        checkThrows(() -> McntDefs.parseItemTooltips(raw, 3, -1), "MTTP negative baseDefIndex");
        checkThrows(() -> McntDefs.parseItemTooltips(raw, 3, Integer.MAX_VALUE), "MTTP defId overflow");
        byte[] badMagic = raw.clone();
        ByteBuffer.wrap(badMagic).order(ByteOrder.LITTLE_ENDIAN).putInt(mttpOff, 0x12345678);
        checkThrows(() -> McntDefs.parseItemTooltips(badMagic, 3, 0), "MTTP bad magic");
        byte[] badVer = raw.clone();
        ByteBuffer.wrap(badVer).order(ByteOrder.LITTLE_ENDIAN).putInt(mttpOff + 12, 2);
        checkThrows(() -> McntDefs.parseItemTooltips(badVer, 3, 0), "MTTP bad version");
        byte[] badUnsorted = raw.clone();
        ByteBuffer.wrap(badUnsorted).order(ByteOrder.LITTLE_ENDIAN).putInt(entriesOff + 8, 0);
        checkThrows(() -> McntDefs.parseItemTooltips(badUnsorted, 3, 0), "MTTP unsorted item_idx");
        byte[] badRsvd = raw.clone();
        badRsvd[entriesOff + 7] = 1;
        checkThrows(() -> McntDefs.parseItemTooltips(badRsvd, 3, 0), "MTTP entry reserved byte");
        byte[] badColor = raw.clone();
        ByteBuffer.wrap(badColor).order(ByteOrder.LITTLE_ENDIAN).putInt(linesOff + 8, 0xFF000000);
        checkThrows(() -> McntDefs.parseItemTooltips(badColor, 3, 0), "MTTP color > 24-bit");
        byte[] badFlags = raw.clone();
        badFlags[linesOff + 12] = 0x20;
        checkThrows(() -> McntDefs.parseItemTooltips(badFlags, 3, 0), "MTTP unknown flag");
        byte[] badPad = raw.clone();
        badPad[linesOff + 15] = 1;
        checkThrows(() -> McntDefs.parseItemTooltips(badPad, 3, 0), "MTTP line pad non-zero");
        byte[] badCtrl = raw.clone();
        ByteBuffer.wrap(badCtrl).order(ByteOrder.LITTLE_ENDIAN).putInt(linesOff, kCtrl[0]).putInt(linesOff + 4, kCtrl[1]);
        checkThrows(() -> McntDefs.parseItemTooltips(badCtrl, 3, 0), "MTTP control char in key");
        byte[] badUtf8 = raw.clone();
        badUtf8[poolOff + k0[0]] = (byte) 0xFF;
        checkThrows(() -> McntDefs.parseItemTooltips(badUtf8, 3, 0), "MTTP invalid UTF-8");
        byte[] badGap = raw.clone();
        badGap[entriesOff + 6] = 1;
        checkThrows(() -> McntDefs.parseItemTooltips(badGap, 3, 0), "MTTP non-contiguous CSR");

        // MHD1_OP_TOOLTIP_TARGET encode checks.
        byte[] tb = new byte[HudBridgeCodec.MHD1_TOOLTIP_TARGET_BYTES];
        check(HudBridgeCodec.encodeTooltipTarget(new byte[55], 0, 1L, 2L, 3L, 1, 0, 0, 0, -1, 0) == 0, "target short buf");
        check(HudBridgeCodec.encodeTooltipTarget(tb, 0, 0L, 2L, 3L, 1, 0, 0, 0, -1, 0) == 0, "target seq=0 rejected");
        check(HudBridgeCodec.encodeTooltipTarget(tb, 0, 1L, 2L, 3L, 1, 0, 0, 0, -2, 0) == 0, "target slot<-1 rejected");
        check(HudBridgeCodec.encodeTooltipTarget(tb, 0, 1L, 2L, 3L, 1, 0, 0, 0, 0, 0x40) == 0, "target bad flag rejected");
        int tw = HudBridgeCodec.encodeTooltipTarget(
            tb, 0, 9L, 0x1122L, 0x3344L, 4, 5, 100, 7, 3,
            HudBridgeCodec.TOOLTIP_CTX_SHIFT | HudBridgeCodec.TOOLTIP_CTX_ADVANCED);
        check(tw == 56 && Xxh64.le32(tb, 4) == HudBridgeCodec.MHD1_OP_TOOLTIP_TARGET && Xxh64.le64(tb, 8) == 9L,
            "target encoded");
        check(HudBridgeCodec.encodeTooltipTargetClear(tb, 0) == 56
            && Xxh64.le64(tb, 8) == 0L && Xxh64.le32(tb, 48) == -1, "target clear encoded");

        // MTL1 decode checks (valid + strict rejections).
        byte[] s0 = "Energy: 500 FE".getBytes(StandardCharsets.UTF_8);
        byte[] s1 = "tooltip.demo.key".getBytes(StandardCharsets.UTF_8);
        int mtlLen = HudBridgeCodec.MTL1_HEADER_BYTES + 3 * HudBridgeCodec.MTL1_LINE_HEADER_BYTES + s0.length + s1.length;
        byte[] mtl = new byte[mtlLen];
        ByteBuffer mb = ByteBuffer.wrap(mtl).order(ByteOrder.LITTLE_ENDIAN);
        mb.putInt(HudBridgeCodec.MTL1_MAGIC).putInt(3).putLong(42L);
        mb.putInt(0x55FF55).putInt(HudBridgeCodec.TOOLTIP_LINE_BOLD).putInt(s0.length).put(s0);
        mb.putInt(0).putInt(0).putInt(0); // blank spacer line
        mb.putInt(0).putInt(HudBridgeCodec.TOOLTIP_LINE_TRANSLATABLE).putInt(s1.length).put(s1);
        HudBridgeCodec.TooltipLinesPacket pkt = HudBridgeCodec.decodeTooltipLines(mtl, 0, mtlLen);
        check(pkt != null && pkt.targetSeq() == 42L && pkt.lines().size() == 3, "MTL1 decoded 3 lines");
        check("Energy: 500 FE".equals(pkt.lines().get(0).text()) && !pkt.lines().get(0).isTranslatable(), "MTL1 line 0");
        check("".equals(pkt.lines().get(1).text()), "MTL1 blank spacer");
        check("tooltip.demo.key".equals(pkt.lines().get(2).text()) && pkt.lines().get(2).isTranslatable(), "MTL1 line 2");

        check(HudBridgeCodec.decodeTooltipLines(mtl, 0, mtlLen - 1) == null, "MTL1 truncated rejected");
        byte[] trailing = java.util.Arrays.copyOf(mtl, mtlLen + 1);
        check(HudBridgeCodec.decodeTooltipLines(trailing, 0, trailing.length) == null, "MTL1 trailing byte rejected");
        byte[] emptyKey = mtl.clone();
        int spacerOff = HudBridgeCodec.MTL1_HEADER_BYTES + HudBridgeCodec.MTL1_LINE_HEADER_BYTES + s0.length;
        ByteBuffer.wrap(emptyKey).order(ByteOrder.LITTLE_ENDIAN).putInt(spacerOff + 4, HudBridgeCodec.TOOLTIP_LINE_TRANSLATABLE);
        check(HudBridgeCodec.decodeTooltipLines(emptyKey, 0, mtlLen) == null, "MTL1 empty translatable rejected");
        byte[] badMtlUtf8 = mtl.clone();
        badMtlUtf8[HudBridgeCodec.MTL1_HEADER_BYTES + HudBridgeCodec.MTL1_LINE_HEADER_BYTES] = (byte) 0x80;
        check(HudBridgeCodec.decodeTooltipLines(badMtlUtf8, 0, mtlLen) == null, "MTL1 bad UTF-8 rejected");
        byte[] badMtlCtrl = mtl.clone();
        badMtlCtrl[HudBridgeCodec.MTL1_HEADER_BYTES + HudBridgeCodec.MTL1_LINE_HEADER_BYTES] = 0x0A;
        check(HudBridgeCodec.decodeTooltipLines(badMtlCtrl, 0, mtlLen) == null, "MTL1 newline rejected");
        byte[] badMtlSeq = mtl.clone();
        ByteBuffer.wrap(badMtlSeq).order(ByteOrder.LITTLE_ENDIAN).putLong(8, 0L);
        check(HudBridgeCodec.decodeTooltipLines(badMtlSeq, 0, mtlLen) == null, "MTL1 seq=0 rejected");
    }
}
