package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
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
        testScopedStatePropIds();
        testStateBitPropertyOverlap();
        testMttpAndTooltipWire();
        testMblxV1AndV2DescKey();
        testMblxFlagsHi();
        testMvprV1AndV2HeroGift();
        testMbapV1AndV2CfgKey();
        testMitxKeepCraftRemainderComponentsFlag();
        testMblbFallingBlock();
        testMvblVanillaBlockLight();
        System.out.println("McntExtensionsTest: OK (" + checks + " checks)");
    }

    private static void testMapColorAndKeybindCategory() {
        check(McntDefs.extractMapColorRgb(0) == -1, "0 -> unspecified");
        check(McntDefs.extractMapColorRgb(0xFF707070) == 0x707070, "ARGB stone");
        check(McntDefs.extractMapColorRgb(0x707070FF) == 0x707070, "RGBA stone");
        check(McntDefs.extractMapColorRgb(0xFF8F7748) == 0x8F7748, "ARGB wood");
        check(McntDefs.extractMapColorRgb(0x00707070) == 0x707070, "24-bit RGB");
        check(McntDefs.extractMapColorRgb(0xFFFFFFFF) == 0xFFFFFF, "white");

        check(Arrays.equals(new String[] { "theoneprobe", "keys" },
            McntDefs.parseKeybindCategory("key.category.theoneprobe.keys", "theoneprobe")), "26.4 key.category.*");
        check(Arrays.equals(new String[] { "constructionwand", "constructionwand" },
            McntDefs.parseKeybindCategory("key.categories.constructionwand", "constructionwand")), "legacy key.categories.<mod>");
        check(Arrays.equals(new String[] { "minecraft", "misc" },
            McntDefs.parseKeybindCategory("key.categories.misc", "demo")), "vanilla misc");
        check(Arrays.equals(new String[] { "demo", "custom" },
            McntDefs.parseKeybindCategory("demo:custom", "demo")), "explicit ns:path");
        check(Arrays.equals(new String[] { "jei", "jei" },
            McntDefs.parseKeybindCategory("jei", "jei")), "bare mod category");
        check(McntDefs.parseKeybindCategory("", "demo") == null, "empty category rejected");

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

        check(ItemDetailsCodec.FLAG_MASK == 0x003F_FFFF, "ItemDetails FLAG_MASK=0x3FFFFF");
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

    private static byte[] buildStatePropMcnt(
        String[] blockIds,
        String[] propIds,
        int[] propKinds,
        String[] propValues,
        int[][] blockPropLinks
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[][] sBlocks = new int[blockIds.length][];
        for (int i = 0; i < blockIds.length; i++) {
            sBlocks[i] = addStr(pool, blockIds[i]);
        }
        int[][] sProps = new int[propIds.length][];
        int[][] sVals = new int[propIds.length][];
        for (int i = 0; i < propIds.length; i++) {
            sProps[i] = addStr(pool, propIds[i]);
            sVals[i] = propValues[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, propValues[i]);
        }
        byte[] poolBytes = pool.toByteArray();

        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int spOff = align8(blkOff + blockIds.length * McntDefs.STRIDE_BLOCK);
        int poolOff = align8(spOff + propIds.length * McntDefs.STRIDE_STATE_PROP);
        int entryCount = 0;
        int indexCount = 0;
        for (int[] links : blockPropLinks) {
            if (links.length > 0) {
                entryCount++;
                indexCount += links.length;
            }
        }
        boolean hasMbsp = entryCount > 0;
        int mbspOff = hasMbsp ? align8(poolOff + poolBytes.length) : 0;
        int mbspLen = hasMbsp ? McntDefs.MBSP_HEADER_BYTES + entryCount * McntDefs.STRIDE_MBSP_ENTRY + indexCount * 4 : 0;
        int total = hasMbsp ? mbspOff + mbspLen : poolOff + poolBytes.length;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, hasMbsp ? (1 | McntDefs.MCNT_FLAG_BLOCK_STATE_PROPS) : 1);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);

        if (blockIds.length > 0) {
            putDir(bb, McntDefs.TBL_BLOCK, blkOff, blockIds.length, McntDefs.STRIDE_BLOCK, 0);
        }
        putDir(bb, McntDefs.TBL_STATE_PROP, spOff, propIds.length, McntDefs.STRIDE_STATE_PROP, mbspOff);

        for (int i = 0; i < blockIds.length; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            bb.putLong(at, Xxh64.hash(blockIds[i]));
            bb.putInt(at + 8, sBlocks[i][0]);
            bb.putInt(at + 12, sBlocks[i][1]);
            bb.putFloat(at + 16, 1.5f);
            bb.putFloat(at + 20, 6.0f);
        }
        for (int i = 0; i < propIds.length; i++) {
            int at = spOff + i * McntDefs.STRIDE_STATE_PROP;
            bb.putLong(at, Xxh64.hash(propIds[i]));
            bb.putInt(at + 8, sProps[i][0]);
            bb.putInt(at + 12, sProps[i][1]);
            bb.putInt(at + 16, sVals[i][0]);
            bb.putInt(at + 20, sVals[i][1]);
            raw[at + 24] = (byte) propKinds[i];
            int valCount = propKinds[i] == McntDefs.PROP_ENUM ? propValues[i].split(",", -1).length : 2;
            raw[at + 25] = (byte) (valCount > 2 ? 2 : 1);
            bb.putShort(at + 26, (short) valCount);
        }
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        if (hasMbsp) {
            bb.putInt(mbspOff, McntDefs.MBSP_MAGIC);
            bb.putInt(mbspOff + 4, entryCount);
            bb.putInt(mbspOff + 8, McntDefs.STRIDE_MBSP_ENTRY);
            bb.putInt(mbspOff + 12, indexCount);
            int recOff = mbspOff + McntDefs.MBSP_HEADER_BYTES;
            int idxOff = recOff + entryCount * McntDefs.STRIDE_MBSP_ENTRY;
            int curStart = 0;
            for (int bi = 0; bi < blockPropLinks.length; bi++) {
                int[] links = blockPropLinks[bi];
                if (links.length == 0) {
                    continue;
                }
                bb.putInt(recOff, bi);
                bb.putShort(recOff + 4, (short) curStart);
                raw[recOff + 6] = (byte) links.length;
                raw[recOff + 7] = 0;
                recOff += McntDefs.STRIDE_MBSP_ENTRY;
                for (int pidx : links) {
                    bb.putInt(idxOff + curStart * 4, pidx);
                    curStart++;
                }
            }
        }
        return raw;
    }

    private static void testScopedStatePropIds() {
        // Valid unscoped, scoped, nested-scope, and dotted/hyphenated-namespace IDs.
        check("north".equals(McntDefs.parseStatePropName("tconstruct:north")), "unscoped ns:name");
        check("north".equals(McntDefs.parseStatePropName("tconstruct:channel/north")), "scoped ns:scope/name");
        check("north_1".equals(McntDefs.parseStatePropName("tconstruct:smeltery/channel_2/north_1")),
            "nested scoped ns:a/b/name");
        check("north".equals(McntDefs.parseStatePropName("my-mod.v2:scope_1/north")),
            "namespace allows hyphen and dot");

        // Invalid IDs fail closed in parseStatePropName, parseStateProps, and decodeBlocksFromMcnt.
        checkThrows(() -> McntDefs.parseStatePropName(null), "null state prop id rejected");
        String[] invalidIds = {
            "",
            "north",
            ":north",
            "ns:",
            "ns:/",
            "ns://",
            "ns:/north",
            "ns:scope/",
            "ns:a//north",
            "ns:a/b/",
            "ns:Scope/north",
            "ns:scope/North",
            "ns:a-b/north",
            "ns:scope/a-b",
            "ns:../north",
            "ns:./north",
            "ns:a:b",
            "ns:a:b/north",
            "ns:scope\\north",
            "ns:scope/north ",
            "ns:scope/north\n",
            "NS:north",
            "ns/bad:north"
        };
        for (String bad : invalidIds) {
            checkThrows(() -> McntDefs.parseStatePropName(bad), "parseStatePropName rejects '" + bad + "'");
            byte[] badRaw = buildStatePropMcnt(
                new String[] { "tconstruct:blk" },
                new String[] { bad },
                new int[] { McntDefs.PROP_BOOL },
                new String[] { "" },
                new int[][] { { 0 } });
            checkThrows(() -> McntDefs.parseStateProps(badRaw), "parseStateProps rejects '" + bad + "'");
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badRaw, 0), "decodeBlocksFromMcnt rejects '" + bad + "'");
        }

        // Same namespace, distinct scoped TBL_STATE_PROP entries sharing derived propName on different blocks.
        byte[] okRaw = buildStatePropMcnt(
            new String[] { "tconstruct:platform", "tconstruct:seared_channel" },
            new String[] { "tconstruct:north", "tconstruct:channel/north", "tconstruct:smeltery/door/half" },
            new int[] { McntDefs.PROP_BOOL, McntDefs.PROP_ENUM, McntDefs.PROP_ENUM },
            new String[] { "", "none,in,out", "lower,upper" },
            new int[][] { { 0 }, { 1, 2 } });
        McntDefs.StatePropDef[] props = McntDefs.parseStateProps(okRaw);
        check(props.length == 3, "3 scoped/unscoped state props parsed");
        check("tconstruct:north".equals(props[0].id()) && "north".equals(props[0].propName()),
            "unscoped north keeps id and propName");
        check("tconstruct:channel/north".equals(props[1].id()) && "north".equals(props[1].propName()),
            "scoped channel/north keeps full id and derives north");
        check(props[0].idHash() != props[1].idHash(), "unscoped and scoped north have distinct idHash");
        check("half".equals(props[2].propName()) && props[2].isDoubleBlockHalf(),
            "nested scoped half recognized as DoubleBlockHalf");

        McntDefs.BlockDef[] blocks = McntDefs.decodeBlocksFromMcnt(okRaw, 0);
        check(blocks.length == 2, "2 blocks decoded with same-name scoped props");
        check(blocks[0].stateProps().size() == 1
                && blocks[0].stateProps().get(0).allowedValueStrings().equals(Set.of("false", "true")),
            "platform gets bool north");
        check(blocks[1].stateProps().size() == 2
                && blocks[1].stateProps().get(0).allowedValueStrings().equals(Set.of("none", "in", "out"))
                && "half".equals(blocks[1].stateProps().get(1).propName()),
            "seared_channel gets enum north + scoped half");

        // Same block linking two distinct TBL_STATE_PROP entries with the same derived propName fails closed.
        String[][] collidingPairs = {
            { "tconstruct:north", "tconstruct:channel/north" },
            { "tconstruct:a/north", "tconstruct:b/north" },
            { "mod_a:north", "mod_b:north" }
        };
        for (String[] pair : collidingPairs) {
            byte[] dupRaw = buildStatePropMcnt(
                new String[] { "tconstruct:broken" },
                pair,
                new int[] { McntDefs.PROP_BOOL, McntDefs.PROP_ENUM },
                new String[] { "", "none,in,out" },
                new int[][] { { 0, 1 } });
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(dupRaw, 0),
                "MBSP rejects colliding propName: " + pair[0] + " vs " + pair[1]);
        }

        // Direct BlockDef construction also fails closed on distinct entries sharing propName,
        // while keeping identical-entry tolerance and STATE_DOUBLE_HALF + single ext:half compatibility.
        McntDefs.StatePropDef pA = new McntDefs.StatePropDef(
            0, "tconstruct:a/north", "north", Xxh64.hash("tconstruct:a/north"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef pB = new McntDefs.StatePropDef(
            1, "tconstruct:b/north", "north", Xxh64.hash("tconstruct:b/north"),
            McntDefs.PROP_ENUM, 2, 3, 0, 0, List.of("none", "in", "out"));
        checkThrows(() -> new McntDefs.BlockDef(
            0, "tconstruct:broken", Xxh64.hash("tconstruct:broken"), 1.0f, 1.0f, 0, 0,
            McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(pA, pB)),
            "BlockDef rejects distinct stateProps with duplicate propName");
        McntDefs.validateDistinctStatePropNames("tconstruct:same", List.of(pA, pA));
        McntDefs.StatePropDef halfProp = new McntDefs.StatePropDef(
            0, "ext:half", "half", Xxh64.hash("ext:half"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.BlockDef tallCompat = new McntDefs.BlockDef(
            0, "ext:tall", Xxh64.hash("ext:tall"), 1.0f, 1.0f, 0, 0,
            McntDefs.RENDER_SOLID, 0, McntDefs.STATE_DOUBLE_HALF, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(halfProp));
        check(tallCompat.stateProps().size() == 1, "STATE_DOUBLE_HALF + single ext:half remains allowed");
    }

    private static McntDefs.StatePropDef makeProp(
        String id, int kind, int bitWidth, int valueCount, int minVal, int defaultVal, List<String> enumValues
    ) {
        return new McntDefs.StatePropDef(
            0, id, McntDefs.parseStatePropName(id), Xxh64.hash(id),
            kind, bitWidth, valueCount, minVal, defaultVal, enumValues);
    }

    private static void testStateBitPropertyOverlap() {
        // stateBitNameForProperty covers all 10 STATE_* bits, precedence, and null/unset cases.
        check(McntDefs.stateBitNameForProperty(0, "facing") == null, "no stateBits -> null");
        check(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING, null) == null, "null name -> null");
        check(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING, "direction") == null, "unowned name -> null");
        check(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING_6, "facing_6") == null, "facing_6 unowned");
        check("STATE_FACING".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING, "facing")),
            "STATE_FACING owns facing");
        check("STATE_FACING_6".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING_6, "facing")),
            "STATE_FACING_6 owns facing");
        check("STATE_FACING_6".equals(McntDefs.stateBitNameForProperty(
            McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING, "facing")),
            "STATE_FACING_6 takes precedence over STATE_FACING");
        check("STATE_LIT".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_LIT, "lit")), "STATE_LIT");
        check("STATE_TIER".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_TIER, "tier")), "STATE_TIER");
        check("STATE_AXIS".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_AXIS, "axis")), "STATE_AXIS");
        check("STATE_OPEN".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_OPEN, "open")), "STATE_OPEN");
        check("STATE_POWERED".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_POWERED, "powered")), "STATE_POWERED");
        check("STATE_WATERLOGGED".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_WATERLOGGED, "waterlogged")),
            "STATE_WATERLOGGED");
        check("STATE_ACTIVE".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_ACTIVE, "active")), "STATE_ACTIVE");
        check("STATE_DOUBLE_HALF".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_DOUBLE_HALF, "half")),
            "STATE_DOUBLE_HALF");

        // Null / unset stateBits never match.
        McntDefs.StatePropDef mekActive = makeProp("mekanism:active", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        check(!McntDefs.matchesStateBitProperty(0, mekActive), "0 stateBits does not match");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE, null), "null prop does not match");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_LIT, mekActive), "wrong bit does not match");

        // Real Marrow Tech / Workshop compatible duplicates (issue #985) match cleanly.
        McntDefs.StatePropDef mekFacing = makeProp("mekanism:facing", McntDefs.PROP_DIR, 2, 4, 0, 0, List.of());
        McntDefs.StatePropDef mekWater = makeProp("mekanism:waterlogged", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef eioFacing = makeProp("enderio:facing", McntDefs.PROP_DIR, 2, 4, 0, 0, List.of());
        McntDefs.StatePropDef eioLit = makeProp("enderio:lit", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef eioPowered = makeProp("enderio:powered", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef eioWater = makeProp("enderio:waterlogged", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef rsActive = makeProp("refinedstorage:active", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef rsPowered = makeProp("refinedstorage:powered", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef lioFacing6 = makeProp("laserio:facing", McntDefs.PROP_DIR, 3, 6, 0, 2, List.of());
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE, mekActive), "mekanism:active matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING, mekFacing), "mekanism:facing matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_WATERLOGGED, mekWater), "mekanism:waterlogged matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING, eioFacing), "enderio:facing matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_LIT, eioLit), "enderio:lit matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_POWERED, eioPowered), "enderio:powered matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_WATERLOGGED, eioWater), "enderio:waterlogged matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE, rsActive), "refinedstorage:active matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_POWERED, rsPowered), "refinedstorage:powered matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING, lioFacing6),
            "6-way PROP_DIR matches STATE_FACING_6");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_OPEN,
            makeProp("ext:open", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of())), "open bool matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE,
            makeProp("ext:machine/active", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of())), "scoped active matches");

        // Facing cardinality mismatches and PROP_ENUM equivalents.
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING, lioFacing6),
            "6-way PROP_DIR conflicts with 4-way STATE_FACING");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6, mekFacing),
            "4-way PROP_DIR conflicts with 6-way STATE_FACING_6");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING, mekFacing),
            "4-way PROP_DIR conflicts when STATE_FACING_6 overrides STATE_FACING");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING,
            makeProp("ext:facing", McntDefs.PROP_ENUM, 2, 4, 0, 0, List.of("north", "east", "south", "west"))),
            "4-way PROP_ENUM matches STATE_FACING");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING,
            makeProp("ext:facing", McntDefs.PROP_ENUM, 2, 4, 0, 0, List.of("north", "north", "south", "east"))),
            "duplicate-value PROP_ENUM does not match STATE_FACING");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6,
            makeProp("ext:facing", McntDefs.PROP_ENUM, 3, 6, 0, 0,
                List.of("north", "south", "east", "west", "up", "down"))),
            "6-way PROP_ENUM matches STATE_FACING_6");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING,
            makeProp("ext:facing", McntDefs.PROP_INT, 2, 4, 0, 0, List.of())),
            "PROP_INT facing conflicts with STATE_FACING");

        // Boolean default/kind mismatches.
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_LIT,
            makeProp("ext:lit", McntDefs.PROP_BOOL, 1, 2, 0, 1, List.of())),
            "PROP_BOOL default=true conflicts with STATE_LIT default=false");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE,
            makeProp("ext:active", McntDefs.PROP_ENUM, 2, 3, 0, 0, List.of("off", "idle", "on"))),
            "PROP_ENUM active conflicts with STATE_ACTIVE");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_POWERED,
            makeProp("ext:powered", McntDefs.PROP_INT, 4, 16, 0, 0, List.of())),
            "PROP_INT powered conflicts with STATE_POWERED");

        // STATE_TIER (int 0..3, default 0) vs matching int and conflicting mod-side PROP_ENUMs.
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 2, 4, 0, 0, List.of())), "int 0..3 matches STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 2, 4, 1, 0, List.of())), "int 1..4 conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 3, 5, 0, 0, List.of())), "int 0..4 conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 2, 4, 0, 1, List.of())), "int default=1 conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("mekanism:tier", McntDefs.PROP_ENUM, 3, 5, 0, 0,
                List.of("basic", "advanced", "elite", "ultimate", "creative"))),
            "mekanism:tier 5-value enum conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("enderio:tier", McntDefs.PROP_ENUM, 2, 4, 0, 0,
                List.of("simple", "basic", "advanced", "vibrant"))),
            "enderio:tier 4-value enum conflicts with STATE_TIER");

        // STATE_AXIS and STATE_DOUBLE_HALF.
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_AXIS, 2, 3, 0, 1, List.of())), "3-way PROP_AXIS matches STATE_AXIS");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_AXIS, 1, 2, 0, 0, List.of())), "2-way PROP_AXIS conflicts with STATE_AXIS");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_ENUM, 2, 3, 0, 1, List.of("x", "y", "z"))),
            "x,y,z PROP_ENUM matches STATE_AXIS");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("x", "z"))),
            "x,z PROP_ENUM conflicts with STATE_AXIS");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("lower", "upper"))),
            "lower,upper default=0 matches STATE_DOUBLE_HALF");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 1, List.of("upper", "lower"))),
            "upper,lower default=1 (lower) matches STATE_DOUBLE_HALF");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 1, List.of("lower", "upper"))),
            "lower,upper default=1 (upper) conflicts with STATE_DOUBLE_HALF");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("bottom", "top"))),
            "bottom,top conflicts with STATE_DOUBLE_HALF");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of())),
            "PROP_BOOL half conflicts with STATE_DOUBLE_HALF");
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

    private static byte[] buildMblxMcnt(int version, int stride, String descKey, int descOffOverride, boolean includeSecond) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sBlk0 = addStr(pool, "enderio:clear_glass_a");
        int[] sBlk1 = addStr(pool, "enderio:wild_crop");
        int[] sTag = addStr(pool, "minecraft:dirt");
        int[] sDesc = (descKey != null && !descKey.isEmpty()) ? addStr(pool, descKey) : new int[] { 0, 0 };
        byte[] poolBytes = pool.toByteArray();

        int blkCount = includeSecond ? 2 : 1;
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = align8(blkOff + blkCount * McntDefs.STRIDE_BLOCK);
        int mblxOff = align8(poolOff + poolBytes.length);
        int recStride = version == McntDefs.MBLX_VERSION_V2 ? McntDefs.STRIDE_BLOCK_EXTRAS_V2 : McntDefs.STRIDE_BLOCK_EXTRAS;
        int total = mblxOff + McntDefs.MBLX_HEADER_BYTES + blkCount * recStride;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntDefs.MCNT_FLAG_BLOCK_EXTRAS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        putDir(bb, McntDefs.TBL_BLOCK, blkOff, blkCount, McntDefs.STRIDE_BLOCK, 0);
        bb.putInt(McntDefs.MCNT_MBLX_DIR_EXT_OFF, mblxOff);

        bb.putLong(blkOff, Xxh64.hash("enderio:clear_glass_a"));
        bb.putInt(blkOff + 8, sBlk0[0]);
        bb.putInt(blkOff + 12, sBlk0[1]);
        bb.putFloat(blkOff + 16, 1.5f);
        bb.putFloat(blkOff + 20, 6.0f);
        if (includeSecond) {
            int b1 = blkOff + McntDefs.STRIDE_BLOCK;
            bb.putLong(b1, Xxh64.hash("enderio:wild_crop"));
            bb.putInt(b1 + 8, sBlk1[0]);
            bb.putInt(b1 + 12, sBlk1[1]);
        }

        bb.putInt(mblxOff, McntDefs.MBLX_MAGIC);
        bb.putInt(mblxOff + 4, blkCount);
        bb.putInt(mblxOff + 8, stride);
        bb.putInt(mblxOff + 12, version);

        int r0 = mblxOff + McntDefs.MBLX_HEADER_BYTES;
        bb.putInt(r0, 0);
        bb.putInt(r0 + 4, version == McntDefs.MBLX_VERSION ? McntDefs.MBLX_RANDOM_TICKS : 0);
        bb.putFloat(r0 + 16, 1.0f);
        if (version == McntDefs.MBLX_VERSION_V2) {
            bb.putInt(r0 + 48, descOffOverride >= 0 ? descOffOverride : sDesc[0]);
            bb.putInt(r0 + 52, sDesc[1]);
        }
        if (includeSecond) {
            int r1 = r0 + recStride;
            bb.putInt(r1, 1);
            bb.putInt(r1 + 4, McntDefs.MBLX_RANDOM_TICKS);
            raw[r1 + 10] = (byte) McntDefs.SUPPORT_TAG_BELOW;
            bb.putFloat(r1 + 16, 1.0f);
            bb.putInt(r1 + 40, sTag[0]);
            bb.putInt(r1 + 44, sTag[1]);
        }
        return raw;
    }

    private static void testMblxV1AndV2DescKey() {
        // 12-arg constructor preserves backwards compatibility with empty descKey.
        McntDefs.BlockExtras compat = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "");
        check(compat.isNone() && compat.descKey().isEmpty(), "BlockExtras 12-arg compat equals NONE");

        // Legacy MBLX v1 (stride 48) decodes cleanly with empty descKey.
        byte[] v1 = buildMblxMcnt(McntDefs.MBLX_VERSION, McntDefs.STRIDE_BLOCK_EXTRAS, "", -1, true);
        McntDefs.BlockDef[] d1 = McntDefs.decodeBlocksFromMcnt(v1, 0);
        check(d1.length == 2, "MBLX v1 block count");
        check(d1[0].extras().hasFlag(McntDefs.MBLX_RANDOM_TICKS) && d1[0].extras().descKey().isEmpty(),
            "MBLX v1 block 0 empty descKey");
        check("minecraft:dirt".equals(d1[1].extras().supportTag()) && d1[1].extras().descKey().isEmpty(),
            "MBLX v1 block 1 supportTag + empty descKey");

        // MBLX v2 (stride 56) decodes descKey-only and empty-descKey records.
        byte[] v2 = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2,
            "block.enderio.clear_glass", -1, true);
        McntDefs.BlockDef[] d2 = McntDefs.decodeBlocksFromMcnt(v2, 0);
        check(d2.length == 2, "MBLX v2 block count");
        check(!d2[0].extras().isNone() && "block.enderio.clear_glass".equals(d2[0].extras().descKey()),
            "MBLX v2 block 0 descKey");
        check("minecraft:dirt".equals(d2[1].extras().supportTag()) && d2[1].extras().descKey().isEmpty(),
            "MBLX v2 block 1 empty descKey");

        // Exact 256-byte UTF-8 descKey accepted; 257-byte rejected.
        String maxKey = "k".repeat(256);
        byte[] v2Max = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, maxKey, -1, false);
        check(maxKey.equals(McntDefs.decodeBlocksFromMcnt(v2Max, 0)[0].extras().descKey()), "MBLX v2 256-byte descKey");
        byte[] v2Over = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "k".repeat(257), -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(v2Over, 0), "MBLX v2 >256-byte descKey rejected");

        // Header version/stride mismatches and truncated v2.
        byte[] badVer = buildMblxMcnt(3, McntDefs.STRIDE_BLOCK_EXTRAS, "", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badVer, 0), "MBLX version 3 rejected");
        byte[] badS1 = buildMblxMcnt(McntDefs.MBLX_VERSION, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badS1, 0), "MBLX v1 with stride 56 rejected");
        byte[] badS2 = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS, "block.a.b", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badS2, 0), "MBLX v2 with stride 48 rejected");
        byte[] trunc = java.util.Arrays.copyOf(v2, v2.length - 4);
        ByteBuffer.wrap(trunc).order(ByteOrder.LITTLE_ENDIAN).putLong(16, trunc.length);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(trunc, 0), "MBLX v2 truncated rejected");

        // Non-zero offset for empty descKey, OOB span, invalid UTF-8, control char, and DEL.
        byte[] badNz = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "", 4, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badNz, 0), "MBLX v2 non-zero offset for empty descKey");
        byte[] badOob = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "block.a.b", 9999, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badOob, 0), "MBLX v2 OOB descKey");
        byte[] badCtrl = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "block.a\nb", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badCtrl, 0), "MBLX v2 control char descKey");
        byte[] badDel = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "block.a\u007fb", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badDel, 0), "MBLX v2 DEL descKey");
        byte[] badUtf8 = v2.clone();
        int mblxOff = Xxh64.le32(badUtf8, McntDefs.MCNT_MBLX_DIR_EXT_OFF);
        int poolOff = Xxh64.le32(badUtf8, 24);
        int descOff = Xxh64.le32(badUtf8, mblxOff + McntDefs.MBLX_HEADER_BYTES + 48);
        badUtf8[poolOff + descOff] = (byte) 0xFF;
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badUtf8, 0), "MBLX v2 invalid UTF-8 descKey");
    }

    private static void testMblxFlagsHi() {
        check(McntDefs.MBLX_FLAGS_MASK == 0xFFFF_FFFF, "MBLX_FLAGS_MASK all 32 low bits");
        check(McntDefs.MBLX_FLAGS_HI_MASK == 7, "MBLX_FLAGS_HI_MASK matches assigned high bits");

        // 12-arg and 13-arg constructors default flagsHi to 0; 14-arg sets flagsHi directly.
        McntDefs.BlockExtras c12 = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "");
        McntDefs.BlockExtras c13 = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
        McntDefs.BlockExtras c14Zero = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", 0);
        McntDefs.BlockExtras c14Hi = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", 1 << 31);
        check(c12.isNone() && c12.flagsHi() == 0 && !c12.hasFlagHi(1), "BlockExtras 12-arg flagsHi == 0");
        check(c13.isNone() && c13.flagsHi() == 0 && !c13.hasFlagHi(1), "BlockExtras 13-arg flagsHi == 0");
        check(c14Zero.isNone() && c14Zero.flagsHi() == 0, "BlockExtras 14-arg zero equals NONE");
        check(!c14Hi.isNone() && c14Hi.flagsHi() == (1 << 31)
            && c14Hi.hasFlagHi(1 << 31) && !c14Hi.hasFlagHi(1) && !c14Hi.hasFlag(1 << 31),
            "BlockExtras 14-arg flagsHi isolated from flags and breaks isNone");

        // v1 (48 B) and v2 (56 B) layout parity around offset +28 (bounceOther @ +24, flagsHi @ +28, cloneItemHash @ +32).
        byte[] v1 = buildMblxMcnt(McntDefs.MBLX_VERSION, McntDefs.STRIDE_BLOCK_EXTRAS, "", -1, true);
        int v1R0 = Xxh64.le32(v1, McntDefs.MCNT_MBLX_DIR_EXT_OFF) + McntDefs.MBLX_HEADER_BYTES;
        int v1R1 = v1R0 + McntDefs.STRIDE_BLOCK_EXTRAS;
        ByteBuffer bb1 = ByteBuffer.wrap(v1).order(ByteOrder.LITTLE_ENDIAN);
        bb1.putInt(v1R0 + 4, McntDefs.MBLX_FLAGS_MASK);
        bb1.putFloat(v1R0 + 24, 0.75f);
        bb1.putInt(v1R0 + 28, 0);
        bb1.putLong(v1R0 + 32, 0x0102_0304_0506_0708L);
        McntDefs.BlockDef[] d1 = McntDefs.decodeBlocksFromMcnt(v1, 0);
        check(d1[0].extras().flags() == McntDefs.MBLX_FLAGS_MASK
            && d1[0].extras().flagsHi() == 0
            && d1[0].extras().bounceOther() == 0.75f
            && d1[0].extras().cloneItemHash() == 0x0102_0304_0506_0708L,
            "MBLX v1 offset +28 layout and flagsHi == 0");
        check(d1[1].extras().flagsHi() == 0, "MBLX v1 second record flagsHi == 0");

        byte[] v2 = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2,
            "block.enderio.clear_glass", -1, true);
        int v2R0 = Xxh64.le32(v2, McntDefs.MCNT_MBLX_DIR_EXT_OFF) + McntDefs.MBLX_HEADER_BYTES;
        int v2R1 = v2R0 + McntDefs.STRIDE_BLOCK_EXTRAS_V2;
        ByteBuffer bb2 = ByteBuffer.wrap(v2).order(ByteOrder.LITTLE_ENDIAN);
        bb2.putInt(v2R0 + 4, McntDefs.MBLX_DYNAMIC_SHAPE);
        bb2.putFloat(v2R0 + 24, 0.5f);
        bb2.putInt(v2R0 + 28, 0);
        bb2.putLong(v2R0 + 32, 0x1122_3344_5566_7788L);
        McntDefs.BlockDef[] d2 = McntDefs.decodeBlocksFromMcnt(v2, 0);
        check(d2[0].extras().flags() == McntDefs.MBLX_DYNAMIC_SHAPE
            && d2[0].extras().flagsHi() == 0
            && d2[0].extras().bounceOther() == 0.5f
            && d2[0].extras().cloneItemHash() == 0x1122_3344_5566_7788L
            && "block.enderio.clear_glass".equals(d2[0].extras().descKey()),
            "MBLX v2 offset +28 layout and flagsHi == 0");
        check(d2[1].extras().flagsHi() == 0, "MBLX v2 second record flagsHi == 0");

        // Every unassigned bit in flags_hi at offset +28 fails closed in both v1 and v2.
        int unassigned = ~McntDefs.MBLX_FLAGS_HI_MASK;
        for (int b = 0; b < 32; b++) {
            int bit = 1 << b;
            if ((bit & unassigned) == 0) continue;
            byte[] badV1 = v1.clone();
            ByteBuffer.wrap(badV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, bit);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV1, 0), "MBLX v1 unassigned flags_hi bit " + b);

            byte[] badV2 = v2.clone();
            ByteBuffer.wrap(badV2).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R0 + 28, bit);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV2, 0), "MBLX v2 unassigned flags_hi bit " + b);
        }
        if (unassigned != 0) {
            byte[] badV1R1 = v1.clone();
            ByteBuffer.wrap(badV1R1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R1 + 28, unassigned);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV1R1, 0), "MBLX v1 rec 1 all unassigned flags_hi");

            byte[] badV2R1 = v2.clone();
            ByteBuffer.wrap(badV2R1).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R1 + 28, unassigned);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV2R1, 0), "MBLX v2 rec 1 all unassigned flags_hi");
        }
    }

    private static byte[] buildMvprMcnt(
        int dirVer, int hdrVer, int hdrStride, int recStride,
        String gift0, int gift0OffOverride, int gift0LenOverride,
        boolean includeSecond, boolean swapOrder
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sId0 = addStr(pool, "modern_industrialization:industrialist");
        int[] sPoi0 = addStr(pool, "modern_industrialization:forge_hammer");
        int[] sSnd0 = addStr(pool, "minecraft:entity.villager.work_toolsmith");
        int[] sKey0 = addStr(pool, "entity.minecraft.villager.industrialist");
        int[] sTrd0 = addStr(pool, "1=modern_industrialization:industrialist/level_1");
        int[] sGift0 = (gift0 != null && !gift0.isEmpty()) ? addStr(pool, gift0) : new int[] { 0, 0 };
        int[] sId1 = addStr(pool, "aa:engineer");
        int[] sPoi1 = addStr(pool, "aa:engineer");
        byte[] poolBytes = pool.toByteArray();

        int cnt = includeSecond ? 2 : 1;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mvprOff = align8(poolOff + poolBytes.length);
        int mvprLen = 16 + cnt * recStride;
        int mextOff = align8(mvprOff + mvprLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mvprOff, McntExtDir.MVPR_MAGIC);
        bb.putInt(mvprOff + 4, cnt);
        bb.putInt(mvprOff + 8, hdrStride);
        bb.putInt(mvprOff + 12, hdrVer);

        long h0 = Xxh64.hash("modern_industrialization:industrialist");
        long h1 = Xxh64.hash("aa:engineer");
        boolean firstIs0 = !includeSecond || (Long.compareUnsigned(h0, h1) < 0) ^ swapOrder;
        int r0 = mvprOff + 16 + (firstIs0 ? 0 : recStride);
        bb.putLong(r0, h0);
        bb.putInt(r0 + 8, sId0[0]);
        bb.putInt(r0 + 12, sId0[1]);
        bb.putInt(r0 + 16, sPoi0[0]);
        bb.putInt(r0 + 20, sPoi0[1]);
        bb.putInt(r0 + 24, sSnd0[0]);
        bb.putInt(r0 + 28, sSnd0[1]);
        bb.putInt(r0 + 32, sKey0[0]);
        bb.putInt(r0 + 36, sKey0[1]);
        bb.putInt(r0 + 40, sTrd0[0]);
        bb.putInt(r0 + 44, sTrd0[1]);
        if (recStride >= McntExtDir.STRIDE_VILLAGER_PROF_V2) {
            bb.putInt(r0 + 48, gift0OffOverride >= 0 ? gift0OffOverride : sGift0[0]);
            bb.putInt(r0 + 52, gift0LenOverride != Integer.MIN_VALUE ? gift0LenOverride : sGift0[1]);
        }
        if (includeSecond) {
            int r1 = mvprOff + 16 + (firstIs0 ? recStride : 0);
            bb.putLong(r1, h1);
            bb.putInt(r1 + 8, sId1[0]);
            bb.putInt(r1 + 12, sId1[1]);
            bb.putInt(r1 + 16, sPoi1[0]);
            bb.putInt(r1 + 20, sPoi1[1]);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MVPR_MAGIC);
        bb.putInt(mextOff + 20, mvprOff);
        bb.putInt(mextOff + 24, mvprLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMvprV1AndV2HeroGift() {
        String gift = "modern_industrialization:gameplay/hero_of_the_village/industrialist_gift";
        McntExtDir.VillagerProfDef legacy = new McntExtDir.VillagerProfDef(1L, "a:b", "a:p", "", "", "");
        check(legacy.heroGiftLootTable().isEmpty(), "VillagerProfDef 6-arg ctor defaults empty gift");
        McntExtDir.VillagerProfDef nullGift = new McntExtDir.VillagerProfDef(1L, "a:b", "a:p", "", "", "", null);
        check(nullGift.heroGiftLootTable().isEmpty(), "VillagerProfDef null gift normalizes to empty");

        // MVPR v1 (48 B) decodes with empty heroGiftLootTable.
        byte[] v1 = buildMvprMcnt(1, 1, 48, 48, "", -1, Integer.MIN_VALUE, false, false);
        McntExtDir.Parsed p1 = McntExtDir.parse(v1);
        check(p1.villagerProfs().length == 1
            && "modern_industrialization:industrialist".equals(p1.villagerProfs()[0].id())
            && "modern_industrialization:forge_hammer".equals(p1.villagerProfs()[0].poiId())
            && p1.villagerProfs()[0].heroGiftLootTable().isEmpty(),
            "MVPR v1 decodes with empty heroGiftLootTable");

        // MVPR v2 (56 B) decodes both populated and empty gift spans.
        byte[] v2 = buildMvprMcnt(2, 2, 56, 56, gift, -1, Integer.MIN_VALUE, true, false);
        McntExtDir.Parsed p2 = McntExtDir.parse(v2);
        check(p2.villagerProfs().length == 2, "MVPR v2 count == 2");
        boolean foundInd = false;
        boolean foundEng = false;
        for (McntExtDir.VillagerProfDef d : p2.villagerProfs()) {
            if ("modern_industrialization:industrialist".equals(d.id())) {
                check(gift.equals(d.heroGiftLootTable()), "MVPR v2 industrialist gift");
                foundInd = true;
            } else if ("aa:engineer".equals(d.id())) {
                check(d.heroGiftLootTable().isEmpty(), "MVPR v2 engineer empty gift");
                foundEng = true;
            }
        }
        check(foundInd && foundEng, "MVPR v2 both professions decoded");

        // Malformed versions, strides, lengths, ordering, and spans fail closed.
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(0, 0, 48, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR ver 0");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(3, 3, 56, 56, gift, -1, Integer.MIN_VALUE, false, false)), "MVPR ver 3");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 1, 56, 56, gift, -1, Integer.MIN_VALUE, false, false)), "MVPR dir 2 hdr 1");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(1, 2, 48, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR dir 1 hdr 2");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(1, 1, 56, 56, "", -1, Integer.MIN_VALUE, false, false)), "MVPR v1 stride 56");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 48, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR v2 stride 48");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR v2 truncated len");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, "", 4, 0, false, false)), "MVPR v2 non-zero off for empty gift");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, gift, -1, -1, false, false)), "MVPR v2 negative gift len");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, gift, 99999, Integer.MIN_VALUE, false, false)), "MVPR v2 OOB gift off");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, gift, -1, Integer.MIN_VALUE, true, true)), "MVPR v2 unsorted id_hash");

        byte[] badUtf8 = buildMvprMcnt(2, 2, 56, 56, "mi:gift", -1, Integer.MIN_VALUE, false, false);
        int mextOff = Xxh64.le32(badUtf8, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mvprOff = Xxh64.le32(badUtf8, mextOff + 20);
        int gOff = Xxh64.le32(badUtf8, mvprOff + 16 + 48);
        badUtf8[ItemDef88.MCNT_HEADER_AND_DIR_BYTES + gOff + 3] = (byte) 0xFF;
        checkThrows(() -> McntExtDir.parse(badUtf8), "MVPR v2 invalid UTF-8 gift");

        for (String bad : new String[] { "no_colon", ":path", "ns:", "ns:a:b", "NS:gift", "ns:Gift", "ns:bad space", "ns:bad\ngift" }) {
            byte[] raw = buildMvprMcnt(2, 2, 56, 56, bad, -1, Integer.MIN_VALUE, false, false);
            checkThrows(() -> McntExtDir.parse(raw), "MVPR v2 invalid Identifier: " + bad);
        }
    }

    private static byte[] buildMbapMcnt(
        int dirVer, int hdrVer, int hdrStride, int recStride,
        String key0, int key0OffOverride, int key0LenOverride,
        boolean includeSecond, boolean swapOrder
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sKey0 = (key0 != null && !key0.isEmpty()) ? addStr(pool, key0) : new int[] { 0, 0 };
        byte[] poolBytes = pool.toByteArray();

        int cnt = includeSecond ? 2 : 1;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = align8(poolOff + poolBytes.length);
        int mbapLen = 16 + cnt * recStride;
        int mextOff = align8(mbapOff + mbapLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, cnt);
        bb.putInt(mbapOff + 8, hdrStride);
        bb.putInt(mbapOff + 12, hdrVer);

        long h0 = Xxh64.hash("quartzelv:elevator");
        long h1 = Xxh64.hash("quartzelv:always_on");
        boolean firstIs0 = !includeSecond || ((Long.compareUnsigned(h0, h1) < 0) ^ swapOrder);
        int r0 = mbapOff + 16 + (firstIs0 ? 0 : recStride);
        bb.putLong(r0, h0);
        bb.putLong(r0 + 8, Xxh64.hash("minecraft:reverse_portal"));
        bb.putFloat(r0 + 16, 1.0f);
        bb.putInt(r0 + 20, 0);
        if (recStride >= McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2) {
            bb.putInt(r0 + 24, key0OffOverride >= 0 ? key0OffOverride : sKey0[0]);
            bb.putInt(r0 + 28, key0LenOverride != Integer.MIN_VALUE ? key0LenOverride : sKey0[1]);
        }
        if (includeSecond) {
            int r1 = mbapOff + 16 + (firstIs0 ? recStride : 0);
            bb.putLong(r1, h1);
            bb.putLong(r1 + 8, Xxh64.hash("minecraft:smoke"));
            bb.putFloat(r1 + 16, 0.25f);
            bb.putInt(r1 + 20, McntExtDir.BLOCK_ANIM_PARTICLE_BELOW);
            if (recStride >= McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2) {
                bb.putInt(r1 + 24, 0);
                bb.putInt(r1 + 28, 0);
            }
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbapV1AndV2CfgKey() {
        String key = "quartzelv.displayParticles";
        // MBAP v1 (24 B) decodes with empty cfgKey.
        McntExtDir.Parsed p1 = McntExtDir.parse(buildMbapMcnt(1, 1, 24, 24, "", -1, Integer.MIN_VALUE, false, false));
        check(p1.blockAnimParticles().length == 1, "MBAP v1 count == 1");
        check(p1.blockAnimParticles()[0].cfgKey().isEmpty(), "MBAP v1 empty cfgKey");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 0.5f, 0).cfgKey().isEmpty(), "MBAP 4-arg ctor empty cfgKey");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 0.5f, 0, null).cfgKey().isEmpty(), "MBAP null cfgKey -> empty");

        // MBAP v2 (32 B) decodes both gated and ungated records.
        McntExtDir.Parsed p2 = McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, -1, Integer.MIN_VALUE, true, false));
        check(p2.blockAnimParticles().length == 2, "MBAP v2 count == 2");
        boolean foundElv = false;
        boolean foundOn = false;
        for (McntExtDir.BlockAnimParticleDef d : p2.blockAnimParticles()) {
            if (d.blockHash() == Xxh64.hash("quartzelv:elevator")) {
                check(key.equals(d.cfgKey()), "MBAP v2 elevator cfgKey");
                foundElv = true;
            } else if (d.blockHash() == Xxh64.hash("quartzelv:always_on")) {
                check(d.cfgKey().isEmpty(), "MBAP v2 always_on empty cfgKey");
                foundOn = true;
            }
        }
        check(foundElv && foundOn, "MBAP v2 both records decoded");

        // Exact 256-byte UTF-8 boundary (ASCII and multibyte) and depth 64 boundary.
        String ok256 = "q." + "a".repeat(254);
        String bad257 = "q." + "a".repeat(255);
        check(McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, ok256, -1, Integer.MIN_VALUE, false, false))
            .blockAnimParticles()[0].cfgKey().equals(ok256), "MBAP v2 256 B ASCII ok");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, bad257, -1, Integer.MIN_VALUE, false, false)),
            "MBAP v2 257 B ASCII rejected");
        String okUtf8 = "q." + "\u00E9".repeat(127); // 2 + 254 = 256 UTF-8 bytes
        String badUtf8Len = "q." + "\u00E9".repeat(127) + "a"; // 257 UTF-8 bytes, 130 chars
        check(McntExtDir.isValidBlockAnimParticleCfgKey(okUtf8), "MBAP v2 256 B UTF-8 ok");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey(badUtf8Len), "MBAP v2 257 B UTF-8 rejected");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey("q.\uD800"), "MBAP v2 lone surrogate rejected");
        String d64 = "q." + "k.".repeat(63) + "k";
        String d65 = d64 + ".k";
        check(McntExtDir.isValidBlockAnimParticleCfgKey(d64), "MBAP v2 depth 64 ok");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey(d65), "MBAP v2 depth 65 rejected");
        check(McntExtDir.isValidBlockAnimParticleCfgKey("a".repeat(64) + ".k"), "MBAP v2 64 B mod_id ok");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey("a".repeat(65) + ".k"), "MBAP v2 65 B mod_id rejected");

        // Header/version/stride/span rejections.
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(0, 0, 24, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP ver 0");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(3, 3, 32, 32, key, -1, Integer.MIN_VALUE, false, false)), "MBAP ver 3");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 1, 32, 32, key, -1, Integer.MIN_VALUE, false, false)), "MBAP dir 2 hdr 1");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(1, 2, 24, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP dir 1 hdr 2");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(1, 1, 32, 32, "", -1, Integer.MIN_VALUE, false, false)), "MBAP v1 stride 32");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 24, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP v2 stride 24");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP v2 truncated len");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, "", 4, 0, false, false)), "MBAP v2 non-zero off for empty key");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, -1, -1, false, false)), "MBAP v2 negative key len");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, 99999, Integer.MIN_VALUE, false, false)), "MBAP v2 OOB key off");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, -1, Integer.MIN_VALUE, true, true)), "MBAP v2 unsorted block_hash");

        byte[] badUtf8 = buildMbapMcnt(2, 2, 32, 32, "q.flag", -1, Integer.MIN_VALUE, false, false);
        int mextOff = Xxh64.le32(badUtf8, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mbapOff = Xxh64.le32(badUtf8, mextOff + 20);
        int kOff = Xxh64.le32(badUtf8, mbapOff + 16 + 24);
        badUtf8[ItemDef88.MCNT_HEADER_AND_DIR_BYTES + kOff + 2] = (byte) 0xFF;
        checkThrows(() -> McntExtDir.parse(badUtf8), "MBAP v2 invalid UTF-8 key");

        for (String bad : new String[] {
            "nodot", ".k", "q.", "q..k", "q.k.", "q.__secret", "marrow.dev", "Q.flag",
            "con.flag", "prn.flag", "aux.flag", "nul.flag", "com9.flag", "lpt1.flag",
            "q.has space", "q.has\n", "q.has\t", "q.has\u0000", "q.has\u007F", "q.has\u0085",
            "q.\uFEFFk", "q.a=b", "q.a:b", "q.a\"b", "q.a[b]", "q.a\\b", "q.a#b", "q.a;b", "q.a//b"
        }) {
            byte[] raw = buildMbapMcnt(2, 2, 32, 32, bad, -1, Integer.MIN_VALUE, false, false);
            checkThrows(() -> McntExtDir.parse(raw), "MBAP v2 invalid cfg_key: " + bad);
        }
    }

    private static byte[] buildSingleItemMitxMcnt(String itemId, int mitxFlags, String craftRemainder) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sId = addStr(pool, itemId);
        int[] sRem = craftRemainder.isEmpty() ? new int[] { 0, 0 } : addStr(pool, craftRemainder);
        byte[] poolBytes = pool.toByteArray();

        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = align8(poolOff + poolBytes.length);
        int mitxOff = align8(itemOff + ItemDef88.STRIDE);
        int total = mitxOff + ItemExtras.HEADER_BYTES + ItemExtras.ENTRY_STRIDE;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, ItemExtras.CONTENT_FLAG_ITEM_EXTRAS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        putDir(bb, ItemDef88.TBL_ITEM, itemOff, 1, ItemDef88.STRIDE, 0);
        putDir(bb, ItemExtras.TBL_ENCHANTMENT, 0, 0, 0, mitxOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putLong(itemOff + ItemDef88.OFF_ID_HASH, Xxh64.hash(itemId));
        bb.putInt(itemOff + ItemDef88.OFF_NAME_OFF, sId[0]);
        bb.putInt(itemOff + ItemDef88.OFF_NAME_LEN, sId[1]);
        bb.putShort(itemOff + ItemDef88.OFF_MAX_STACK, (short) 1);
        bb.putInt(itemOff + ItemDef88.OFF_DURABILITY, 64);
        raw[itemOff + ItemDef88.OFF_CATEGORY] = (byte) ItemDef88.ITEM_TOOL;

        bb.putInt(mitxOff, ItemExtras.MAGIC);
        bb.putShort(mitxOff + 4, (short) ItemExtras.VERSION);
        bb.putShort(mitxOff + 6, (short) ItemExtras.ENTRY_STRIDE);
        bb.putInt(mitxOff + 8, 1);
        bb.putInt(mitxOff + 12, 0);

        int rec = mitxOff + ItemExtras.HEADER_BYTES;
        bb.putInt(rec, 0);
        bb.putInt(rec + 4, mitxFlags);
        // String slot 1 is craft_remainder (offset 32 + 1 * 8 = 40).
        bb.putInt(rec + 40, sRem[0]);
        bb.putInt(rec + 44, sRem[1]);
        return raw;
    }

    private static void testMitxKeepCraftRemainderComponentsFlag() {
        check(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS == (1 << 21),
            "FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS is bit 21");
        check(ItemExtras.FLAGS_MASK == ((1 << 22) - 1), "ItemExtras.FLAGS_MASK covers 22 bits");
        check((ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS & ((1 << 21) - 1)) == 0,
            "FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS disjoint from bits 0..20");

        ItemDef88[] withSelf = ItemDef88.decodeTableFromMcnt(
            buildSingleItemMitxMcnt("hc:mortar", ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS, "hc:mortar"));
        check(withSelf.length == 1
            && withSelf[0].extras.hasFlag(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS)
            && "hc:mortar".equals(withSelf[0].extras.craftRemainder),
            "MITX decodes FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS with self craft_remainder");

        ItemDef88[] withEmpty = ItemDef88.decodeTableFromMcnt(
            buildSingleItemMitxMcnt("hc:pestle", ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS, ""));
        check(withEmpty.length == 1
            && withEmpty[0].extras.hasFlag(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS)
            && withEmpty[0].extras.craftRemainder.isEmpty(),
            "MITX decodes FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS with empty craft_remainder");

        checkThrows(
            () -> ItemDef88.decodeTableFromMcnt(buildSingleItemMitxMcnt("hc:bad", 1 << 22, "hc:bad")),
            "MITX rejects reserved bit 22");
        checkThrows(
            () -> ItemDef88.decodeTableFromMcnt(buildSingleItemMitxMcnt(
                "hc:bad2", ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS | (1 << 22), "")),
            "MITX rejects reserved bit 22 combined with bit 21");
    }

    private static byte[] buildSingleMblbMcnt(
        String id, int stateBits, int kind, int flags, int param, int rsvHi, int ofOff, int ofLen
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] ns = addStr(pool, id);
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = blkOff + McntDefs.STRIDE_BLOCK;
        int mblbOff = align8(poolOff + poolBytes.length);
        int total = mblbOff + McntDefs.MBLB_HEADER_BYTES + McntDefs.STRIDE_BLOCK_BASE;
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        putDir(bb, McntDefs.TBL_BLOCK, blkOff, 1, McntDefs.STRIDE_BLOCK, 0);
        putDir(bb, McntDefs.TBL_FLUID, 0, 0, 0, mblbOff);
        bb.putLong(blkOff, Xxh64.hash(id));
        bb.putInt(blkOff + 8, ns[0]);
        bb.putInt(blkOff + 12, ns[1]);
        bb.putFloat(blkOff + 16, 0.5f);
        bb.putFloat(blkOff + 20, 0.5f);
        bb.putShort(blkOff + 28, (short) McntDefs.TOOL_SHOVEL);
        bb.putShort(blkOff + 30, (short) stateBits);
        bb.position(poolOff);
        bb.put(poolBytes);
        bb.putInt(mblbOff, McntDefs.MBLB_MAGIC);
        bb.putInt(mblbOff + 4, 1);
        bb.putInt(mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
        bb.putInt(mblbOff + 12, McntDefs.MBLB_VERSION);
        int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES;
        bb.putInt(rec, 0);
        bb.put(rec + 4, (byte) kind);
        bb.put(rec + 5, (byte) flags);
        bb.put(rec + 6, (byte) param);
        bb.put(rec + 7, (byte) rsvHi);
        bb.putInt(rec + 8, ofOff);
        bb.putInt(rec + 12, ofLen);
        return bb.array();
    }

    private static void testMblbFallingBlock() {
        int k = McntDefs.BLOCK_BASE_FALLING;
        int set = McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET;
        check(k == 19 && McntDefs.BLOCK_BASE_MAX == 21, "BLOCK_BASE_FALLING == 19, BLOCK_BASE_MAX == 21");

        McntDefs.BlockDef[] def = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:dust", 0, k, 0, 0, 0, 0, 0), 0);
        check(def[0].base().kind() == k && def[0].base().dustColorRgb() == -1
            && def[0].base().defaultTextColorId() == -1 && def[0].base().of().isEmpty(),
            "falling default dust color is -1");

        McntDefs.BlockDef[] sand = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:silt", 0, k, McntDefs.BLOCK_BASE_FLAG_NO_DEFAULT_TAGS, set, 0, 0xDBD3A0, 0), 0);
        check(sand[0].base().dustColorRgb() == 0xDBD3A0 && sand[0].base().noDefaultTags()
            && sand[0].base().defaultTextColorId() == -1,
            "falling explicit RGB dust color and flag");

        McntDefs.BlockDef[] black = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:ash", 0, k, 0, set, 0, 0x000000, 0), 0);
        check(black[0].base().dustColorRgb() == 0, "falling explicit black 0x000000 distinct from -1");

        McntDefs.BlockDef[] white = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:salt", 0, k, 0, set, 0, 0x00FF_FFFF, 0), 0);
        check(white[0].base().dustColorRgb() == 0x00FF_FFFF, "falling max 24-bit RGB white");

        // Sign param bit 0 (dye 1 -> 0x81) does not leak into dustColorRgb, and non-sign 0x80 does not leak into defaultTextColorId.
        McntDefs.BlockBase signBase = new McntDefs.BlockBase(McntDefs.BLOCK_BASE_STANDING_SIGN, 0, "minecraft:oak", 0x81);
        check(signBase.defaultTextColorId() == 1 && signBase.dustColorRgb() == -1, "sign base has no dustColorRgb");
        McntDefs.BlockBase fallRaw = new McntDefs.BlockBase(k, 0, "", 0x80, 0);
        check(fallRaw.defaultTextColorId() == -1, "falling base has no defaultTextColorId");

        // Fail-closed wire validation.
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, McntDefs.BLOCK_BASE_MAX + 1, 0, 0, 0, 0, 0), 0), "kind MAX+1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0x02, 0, 0, 0, 0), 0), "falling unknown flag");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 2, 0, 0, 0), 0), "falling param 2");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0x80, 0, 0, 0), 0), "falling param 0x80");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0, 1, 0, 0), 0), "falling rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 1, 0x112233, 0), 0), "falling colored rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0, 0, 1, 0), 0), "falling dust color without param bit");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 0, 0x0100_0000, 0), 0), "falling dust color > 24-bit");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 0, 0xFFFF_FFFF, 0), 0), "falling dust color 0xFFFFFFFF");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0, 0, 0, 1), 0), "falling non-zero of_len (unset)");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 0, 0x112233, 1), 0), "falling non-zero of_len (set)");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", McntDefs.STATE_LIT, k, 0, 0, 0, 0, 0), 0), "falling conflicting stateBits");

        // BlockBaseAssets: cube_all default client assets, respects explicit item model, no default vanilla tags.
        Map<String, String> assets = BlockBaseAssets.synthesizeClientAssets(def[0], Set.of("textures/block/dust.png"));
        check("{\"variants\":{\"\":{\"model\":\"ex:block/dust\"}}}".equals(assets.get("blockstates/dust.json")),
            "falling blockstate synthesized");
        check("{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"ex:block/dust\"}}"
                .equals(assets.get("models/block/dust.json")),
            "falling cube_all model synthesized");
        check(assets.containsKey("items/dust.json"), "falling item def synthesized");
        Map<String, String> withItemModel = BlockBaseAssets.synthesizeClientAssets(
            def[0], Set.of("textures/block/dust.png", "models/item/dust.json"));
        check(!withItemModel.containsKey("items/dust.json"), "falling skips items/*.json when models/item exists");
        check(BlockBaseAssets.synthesizeDefaultTags(List.of(def[0]), Set.of("ex:dust")).isEmpty(),
            "falling synthesizes no default minecraft:* tags");

        // BLOCK_BASE_CHEST (20) and BLOCK_BASE_SHULKER_BOX (21) (#1095).
        int ck = McntDefs.BLOCK_BASE_CHEST;
        int sk = McntDefs.BLOCK_BASE_SHULKER_BOX;
        int dbl = McntDefs.BLOCK_BASE_CHEST_DOUBLE;
        check(ck == 20 && sk == 21 && dbl == 0x01 && McntDefs.BLOCK_BASE_MAX == 21,
            "BLOCK_BASE_CHEST == 20, BLOCK_BASE_SHULKER_BOX == 21 == BLOCK_BASE_MAX");

        McntDefs.BlockDef[] singleChest = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:iron_chest", 0, ck, 0, 0, 0, 0, 0), 0);
        check(singleChest[0].base().kind() == ck && !singleChest[0].base().isDoubleChest()
            && singleChest[0].base().dustColorRgb() == -1 && singleChest[0].base().defaultTextColorId() == -1,
            "single chest base decoded");
        McntDefs.BlockDef[] doubleChest = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:oak_var_chest", 0, ck, 0, dbl, 0, 0, 0), 0);
        check(doubleChest[0].base().kind() == ck && doubleChest[0].base().isDoubleChest()
            && doubleChest[0].base().dustColorRgb() == -1,
            "double chest base decoded");
        McntDefs.BlockDef[] shulker = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:iron_shulker", 0, sk, 0, 0, 0, 0, 0), 0);
        check(shulker[0].base().kind() == sk && !shulker[0].base().isDoubleChest(),
            "shulker box base decoded");
        check(!sand[0].base().isDoubleChest() && !signBase.isDoubleChest(),
            "non-chest param bit 0 does not leak into isDoubleChest");

        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, 2, 0, 0, 0), 0), "chest param 2");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, dbl, 1, 0, 0), 0), "chest rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, 0, 0, 1, 0), 0), "chest non-zero of_off");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, 0, 0, 0, 1), 0), "chest non-zero of_len");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", McntDefs.STATE_FACING, ck, 0, 0, 0, 0, 0), 0), "chest stateBits");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, sk, 0, 1, 0, 0, 0), 0), "shulker param 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, sk, 0, 0, 1, 0, 0), 0), "shulker rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, sk, 0, 0, 0, 1, 0), 0), "shulker non-zero of_off");

        Map<String, String> cAssets = BlockBaseAssets.synthesizeClientAssets(singleChest[0], Set.of());
        check("{\"variants\":{\"\":{\"model\":\"ex:block/iron_chest\"}}}".equals(cAssets.get("blockstates/iron_chest.json")),
            "chest blockstate synthesized");
        check("{\"textures\":{\"particle\":\"minecraft:block/oak_planks\"}}".equals(cAssets.get("models/block/iron_chest.json")),
            "chest default particle model synthesized");
        check(cAssets.get("items/iron_chest.json").contains("\"type\":\"minecraft:chest\"")
            && cAssets.get("items/iron_chest.json").contains("\"texture\":\"ex:iron_chest\""),
            "chest 3D special item synthesized");
        Map<String, String> cPart = BlockBaseAssets.synthesizeClientAssets(
            singleChest[0], Set.of("textures/block/iron_chest.png"));
        check("{\"textures\":{\"particle\":\"ex:block/iron_chest\"}}".equals(cPart.get("models/block/iron_chest.json")),
            "chest uses custom block particle texture when present");
        Map<String, String> cExplicit = BlockBaseAssets.synthesizeClientAssets(
            singleChest[0], Set.of("models/item/iron_chest.json"));
        check(!cExplicit.containsKey("items/iron_chest.json") && !cExplicit.containsKey("models/item/iron_chest.json"),
            "chest skips item synthesis when models/item exists");

        Map<String, String> sAssets = BlockBaseAssets.synthesizeClientAssets(shulker[0], Set.of());
        check("{\"textures\":{\"particle\":\"minecraft:block/shulker_box\"}}".equals(sAssets.get("models/block/iron_shulker.json")),
            "shulker default particle model synthesized");
        check(sAssets.get("items/iron_shulker.json").contains("\"type\":\"minecraft:shulker_box\"")
            && sAssets.get("items/iron_shulker.json").contains("\"texture\":\"ex:iron_shulker\"")
            && sAssets.get("items/iron_shulker.json").contains("\"translation\":[0.5,1.4995,0.5]"),
            "shulker 3D special item synthesized with 26.4.1 transform");

        Map<String, String> csTags = BlockBaseAssets.synthesizeDefaultTags(
            List.of(singleChest[0], shulker[0]), Set.of("ex:iron_chest", "ex:iron_shulker"));
        check(csTags.get("tags/block/guarded_by_piglins.json").contains("\"ex:iron_chest\""),
            "chest added to block/guarded_by_piglins");
        check(csTags.get("tags/block/shulker_boxes.json").contains("\"ex:iron_shulker\""),
            "shulker added to block/shulker_boxes");
        check(!csTags.containsKey("tags/item/shulker_boxes.json"),
            "shulker omitted from item/shulker_boxes to avoid vanilla dye downgrade");
    }

    private static byte[] buildMvblMcnt(
        String[] ids,
        int[] lights,
        int dirVer,
        int hdrVer,
        int hdrStride,
        boolean swapFirstTwo,
        boolean corruptFirstHash,
        int flags0,
        int rsv0,
        int rsv1
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = ids.length;
        int[][] spans = new int[n][];
        Integer[] order = new Integer[n];
        long[] hashes = new long[n];
        for (int i = 0; i < n; i++) {
            spans[i] = addStr(pool, ids[i]);
            hashes[i] = Xxh64.hash(ids[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]));
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0];
            order[0] = order[1];
            order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mvblOff = align8(poolOff + poolBytes.length);
        int mvblLen = 16 + n * McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
        int mextOff = align8(mvblOff + mvblLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mvblOff, McntExtDir.MVBL_MAGIC);
        bb.putInt(mvblOff + 4, n);
        bb.putInt(mvblOff + 8, hdrStride);
        bb.putInt(mvblOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int src = order[i].intValue();
            int at = mvblOff + 16 + i * McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
            bb.putLong(at, (i == 0 && corruptFirstHash) ? (hashes[src] ^ 1L) : hashes[src]);
            bb.putInt(at + 8, spans[src][0]);
            bb.putInt(at + 12, spans[src][1]);
            raw[at + 16] = (byte) lights[src];
            raw[at + 17] = (byte) (i == 0 ? flags0 : 0);
            bb.putShort(at + 18, (short) (i == 0 ? rsv0 : 0));
            bb.putInt(at + 20, i == 0 ? rsv1 : 0);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MVBL_MAGIC);
        bb.putInt(mextOff + 20, mvblOff);
        bb.putInt(mextOff + 24, mvblLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMvblVanillaBlockLight() {
        check(McntExtDir.isValidVanillaBlockId("minecraft:torchflower"), "MVBL valid torchflower");
        check(McntExtDir.isValidVanillaBlockId("minecraft:a"), "MVBL valid min length");
        check(McntExtDir.isValidVanillaBlockId("minecraft:" + "a".repeat(246)), "MVBL valid max length 256");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:" + "a".repeat(247)), "MVBL rejects 257 bytes");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:"), "MVBL rejects empty path");
        check(!McntExtDir.isValidVanillaBlockId("ember:torchflower"), "MVBL rejects non-minecraft ns");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:Torch"), "MVBL rejects uppercase");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:a:b"), "MVBL rejects second colon");
        check(!McntExtDir.isValidVanillaBlockId(null), "MVBL rejects null");

        int st = McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
        byte[] ok = buildMvblMcnt(
            new String[] { "minecraft:torchflower", "minecraft:potted_torchflower", "minecraft:jack_o_lantern" },
            new int[] { 10, 0, 15 },
            1, 1, st, false, false, 0, 0, 0);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        check(parsed.vanillaBlockLights().length == 3, "MVBL parsed 3 records");
        Map<String, Integer> got = new java.util.HashMap<>();
        long prev = 0L;
        for (int i = 0; i < parsed.vanillaBlockLights().length; i++) {
            McntExtDir.VanillaBlockLightDef d = parsed.vanillaBlockLights()[i];
            if (i > 0) {
                check(Long.compareUnsigned(d.blockHash(), prev) > 0, "MVBL strictly ascending hash");
            }
            prev = d.blockHash();
            got.put(d.blockId(), Integer.valueOf(d.light()));
        }
        check(Integer.valueOf(10).equals(got.get("minecraft:torchflower")), "MVBL torchflower=10");
        check(Integer.valueOf(0).equals(got.get("minecraft:potted_torchflower")), "MVBL potted_torchflower=0");
        check(Integer.valueOf(15).equals(got.get("minecraft:jack_o_lantern")), "MVBL jack_o_lantern=15");

        // Fail-closed wire validation.
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 16 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects light 16");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 255 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects light 255");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "ember:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects mod namespace");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:Torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects uppercase id");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects empty path");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:" + "a".repeat(247) }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects >256-byte id");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 2, 2, st, false, false, 0, 0, 0)),
            "MVBL rejects dir version 2");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 2, st, false, false, 0, 0, 0)),
            "MVBL rejects header version 2");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, 16, false, false, 0, 0, 0)),
            "MVBL rejects bad stride");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower", "minecraft:stone" }, new int[] { 10, 5 },
            1, 1, st, true, false, 0, 0, 0)),
            "MVBL rejects unsorted");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower", "minecraft:torchflower" }, new int[] { 10, 12 },
            1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects duplicate");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, true, 0, 0, 0)),
            "MVBL rejects hash mismatch");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 1, 0, 0)),
            "MVBL rejects non-zero flags");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 1, 0)),
            "MVBL rejects non-zero rsv0");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 1)),
            "MVBL rejects non-zero rsv1");

        // Zero block_hash rejected.
        byte[] zeroHash = buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0);
        int mextOff = Xxh64.le32(zeroHash, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mvblOff = Xxh64.le32(zeroHash, mextOff + 20);
        ByteBuffer.wrap(zeroHash).order(ByteOrder.LITTLE_ENDIAN).putLong(mvblOff + 16, 0L);
        checkThrows(() -> McntExtDir.parse(zeroHash), "MVBL rejects zero hash");

        // Count > 1024 rejected.
        int over = McntExtDir.VANILLA_BLOCK_LIGHT_MAX_COUNT + 1;
        String[] overIds = new String[over];
        int[] overLights = new int[over];
        for (int i = 0; i < over; i++) {
            overIds[i] = "minecraft:b_" + i;
            overLights[i] = i & 15;
        }
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            overIds, overLights, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects count > 1024");

        // HostCoreRuntime merges MVBL with higher-value-wins across zero-item MCNT blobs and clears cleanly.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mvbl-hcr-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                byte[] p1 = buildMvblMcnt(
                    new String[] { "minecraft:torchflower", "minecraft:potted_torchflower" },
                    new int[] { 6, 12 }, 1, 1, st, false, false, 0, 0, 0);
                byte[] p2 = buildMvblMcnt(
                    new String[] { "minecraft:torchflower", "minecraft:potted_torchflower", "minecraft:glow_lichen" },
                    new int[] { 10, 4, 9 }, 1, 1, st, false, false, 0, 0, 0);
                rt.loadContentDefs(p1, 0, true);
                rt.loadContentDefs(p2, 0, false);
                McntExtDir.VanillaBlockLightDef[] merged = rt.vanillaBlockLightDefs();
                check(merged.length == 3, "HCR MVBL merged count 3");
                Map<String, Integer> mm = new java.util.HashMap<>();
                for (McntExtDir.VanillaBlockLightDef d : merged) {
                    mm.put(d.blockId(), Integer.valueOf(d.light()));
                }
                check(Integer.valueOf(10).equals(mm.get("minecraft:torchflower")), "HCR MVBL higher wins (6 vs 10)");
                check(Integer.valueOf(12).equals(mm.get("minecraft:potted_torchflower")), "HCR MVBL higher wins (12 vs 4)");
                check(Integer.valueOf(9).equals(mm.get("minecraft:glow_lichen")), "HCR MVBL keeps unique");
                rt.clearContentDefs();
                check(rt.vanillaBlockLightDefs().length == 0, "HCR clearContentDefs clears MVBL");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }
}
