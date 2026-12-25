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

        check(ItemDetailsCodec.FLAG_MASK == 0x0001_FFFF, "ItemDetails FLAG_MASK=0x1FFFF");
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
}
