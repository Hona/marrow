package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Unit tests for Pillar O PR 3 (MIT2 v2 + fishing rod/shears bases, BLK_CROP / BLK_EXPLOSION_IMMUNE,
 * EV_FLAG_ITEM_BROKEN, HostCallCodec 145..150, and ClientVfxCodec 422 world_entity_draw).
 */
public final class Mc264PillarOPr3Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        // 1. Constants & flag masks.
        checkEq(145, HostCallCodec.HC_ITEM_FUEL_INFO, "HC_ITEM_FUEL_INFO");
        checkEq(146, HostCallCodec.HC_ENCHANTMENT_CHECK, "HC_ENCHANTMENT_CHECK");
        checkEq(147, HostCallCodec.HC_ITEM_CRAFT_PROPS, "HC_ITEM_CRAFT_PROPS");
        checkEq(148, HostCallCodec.HC_MATCH_STONECUTTING, "HC_MATCH_STONECUTTING");
        checkEq(149, HostCallCodec.HC_RANDOM_TICK_BLOCK, "HC_RANDOM_TICK_BLOCK");
        checkEq(150, HostCallCodec.HC_APPLY_BONEMEAL_EX, "HC_APPLY_BONEMEAL_EX");
        for (int op = 145; op <= 150; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        checkEq(7, HostCallCodec.BONEMEAL_FLAGS_MASK, "BONEMEAL_FLAGS_MASK");
        checkEq(255, Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES, "MAX_CUSTOM_RECIPE_HASHES");

        checkEq(422, ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW, "SYNC_OP_WORLD_ENTITY_DRAW");
        check(ClientVfxCodec.isClientSyncOp(422), "isClientSyncOp 422");
        check(!ClientVfxCodec.isClientSyncOp(423), "!isClientSyncOp 423");
        checkEq(48, ClientVfxCodec.WORLD_ENTITY_INSTANCE_BYTES, "WORLD_ENTITY_INSTANCE_BYTES");
        checkEq(256, ClientVfxCodec.WORLD_ENTITY_MAX_PER_FRAME, "WORLD_ENTITY_MAX_PER_FRAME");

        checkEq(1 << 21, McntDefs.BLK_CROP, "BLK_CROP");
        checkEq(1 << 22, McntDefs.BLK_EXPLOSION_IMMUNE, "BLK_EXPLOSION_IMMUNE");
        checkEq((1 << 31) - 1, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");

        checkEq(1 << 14, HostCoreRuntime.EV_FLAG_ITEM_BROKEN, "EV_FLAG_ITEM_BROKEN");
        check((HostCoreRuntime.EV_FLAG_ITEM_BROKEN & HostCoreRuntime.EV_FLAG_ITEM_CRAFTED) == 0,
            "EV_FLAG_ITEM_BROKEN disjoint");

        checkEq(5, McntExtDir.ITEM_BASE_FISHING_ROD, "ITEM_BASE_FISHING_ROD");
        checkEq(6, McntExtDir.ITEM_BASE_SHEARS, "ITEM_BASE_SHEARS");
        checkEq(6, McntExtDir.ITEM_BASE_MAX, "ITEM_BASE_MAX");
        checkEq(2, McntExtDir.MIT2_VERSION_V2, "MIT2_VERSION_V2");
        checkEq(72, McntExtDir.STRIDE_ITEM_EXT2_V2, "STRIDE_ITEM_EXT2_V2");

        // 2. Pure bow/crossbow scaling helpers.
        checkEq(25, MarrowRangedItems.scaleCrossbowChargeDuration(25, 25, 1.0f), "xbow default");
        checkEq(13, MarrowRangedItems.scaleCrossbowChargeDuration(25, 25, 2.0f), "xbow 2x speed");
        checkEq(12, MarrowRangedItems.scaleCrossbowChargeDuration(25, 25, 2.1f), "xbow 2.1x speed");
        checkEq(1, MarrowRangedItems.scaleCrossbowChargeDuration(5, 25, 16.0f), "xbow clamp >= 1");
        checkEq(71990, MarrowRangedItems.scaleBowTimeLeft(72000, 71990, 20, 1.0f), "bow default");
        checkEq(71980, MarrowRangedItems.scaleBowTimeLeft(72000, 71990, 20, 2.0f), "bow 2x speed");
        checkEq(71980, MarrowRangedItems.scaleBowTimeLeft(72000, 71990, 10, 1.0f), "bow drawTicks=10");

        // 3. HostCallCodec 143..148 bad-arg / too-small / null-adapter fail-closed checks.
        byte[] out = new byte[64];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_FUEL_INFO, new byte[8], 8, out, 64),
            "fuel bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_FUEL_INFO, new byte[16], 16, out, 23),
            "fuel too small");
        checkEq(24,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_FUEL_INFO, new byte[16], 16, out, 64),
            "fuel null adapter");
        checkEq(0, out[0], "fuel null adapter absent");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_CHECK, new byte[16], 16, out, 64),
            "ench bad len");
        checkEq(4,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_CHECK, new byte[20], 20, out, 64),
            "ench null adapter");
        checkEq(0, out[0], "ench null adapter absent");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_CRAFT_PROPS, new byte[12], 12, out, 64),
            "props bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_CRAFT_PROPS, new byte[16], 16, out, 47),
            "props too small");
        byte[] negMax = new byte[16];
        HostCallCodec.putLe32(negMax, 12, -1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_CRAFT_PROPS, negMax, 16, out, 64),
            "props negative max_repair");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_MATCH_STONECUTTING, new byte[20], 20, out, 64),
            "stone bad len");
        checkEq(8,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_MATCH_STONECUTTING, new byte[24], 24, out, 64),
            "stone null adapter");
        checkEq(0, HostCallCodec.getLe32(out, 0), "stone null total");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_RANDOM_TICK_BLOCK, new byte[16], 16, out, 64),
            "rtick bad len");
        checkEq(1,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_RANDOM_TICK_BLOCK, new byte[20], 20, out, 64),
            "rtick null adapter");
        checkEq(0, out[0], "rtick null false");

        byte[] bmBad = new byte[20];
        HostCallCodec.putLe32(bmBad, 16, 1 << 3);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_APPLY_BONEMEAL_EX, bmBad, 20, out, 64),
            "bonemeal_ex unknown flag");
        checkEq(1,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_APPLY_BONEMEAL_EX, new byte[20], 20, out, 64),
            "bonemeal_ex null adapter");
        checkEq(0, out[0], "bonemeal_ex null false");
        checkEq(HostCallCodec.HC_ERR_UNKNOWN_OP,
            Mc264CropQueryOps.handleHostCall(null, 151, new byte[0], 0, out, 64),
            "unknown op 151");

        // 4. Null-safe hook fast paths.
        check(Mc264ItemProps.filterCraftingRemainder(null, null) == null, "filterCraftingRemainder null");
        check(Mc264CollisionPolicy.filterShouldBlockExplode(true, null), "filterShouldBlockExplode null");
        check(!Mc264CollisionPolicy.filterShouldBlockExplode(false, null), "filterShouldBlockExplode false");
        check(!Mc264CraftBlockOps.isMarrowCrop(null), "isMarrowCrop null");
        check(!Mc264CraftBlockOps.isExplosionImmune(null), "isExplosionImmune null");

        // 5. SYNC_OP_WORLD_ENTITY_DRAW validation, per-slot clear, and 256/frame cap.
        Mc264WorldItemText.clearPendingWorldEntities();
        try {
            ByteBuffer bb = ByteBuffer.allocate(8 + 3 * 48).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(7).putInt(3);
            // valid #1
            bb.putLong(0x1111L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(45.0f).putFloat(0.0f).putFloat(1.0f)
                .putInt(ClientVfxCodec.WORLD_ENTITY_FLAG_SPAWNER_FIT);
            // invalid #2 (NaN scale)
            bb.putLong(0x2222L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(0.0f).putFloat(0.0f).putFloat(Float.NaN).putInt(0);
            // invalid #3 (unknown flag)
            bb.putLong(0x3333L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(0.0f).putFloat(0.0f).putFloat(1.0f).putInt(1 << 4);
            byte[] r = new byte[4];
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb.array(), bb.capacity(), r, 4), "wed rc");
            checkEq(1, HostCallCodec.getLe32(r, 0), "wed accepted 1/3");
            checkEq(1, Mc264WorldItemText.pendingWorldEntityCount(), "wed pending 1");

            // Second slot
            ByteBuffer bb2 = ByteBuffer.allocate(8 + 48).order(ByteOrder.LITTLE_ENDIAN);
            bb2.putInt(9).putInt(1);
            bb2.putLong(0x4444L).putDouble(0.0).putDouble(65.0).putDouble(0.0)
                .putFloat(90.0f).putFloat(10.0f).putFloat(0.5f)
                .putInt(ClientVfxCodec.WORLD_ENTITY_FLAG_FULLBRIGHT);
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb2.array(), bb2.capacity(), r, 4), "wed2 rc");
            checkEq(2, Mc264WorldItemText.pendingWorldEntityCount(), "wed pending 2");
            Mc264WorldItemText.clearWorldEntitiesBySlot(7);
            checkEq(1, Mc264WorldItemText.pendingWorldEntityCount(), "wed after clear slot 7");

            // Bad length rejected
            checkEq(-1, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb2.array(), 12, r, 4), "wed bad len");
        } finally {
            Mc264WorldItemText.clearPendingWorldEntities();
        }

        System.out.println("[Mc264PillarOPr3Test] PASS (" + checks + " checks)");
    }
}