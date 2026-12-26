package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.RecipeBookCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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
        checkEq(32_768, RecipeBookCodec.MAX_RECIPES, "RecipeBookCodec.MAX_RECIPES");
        checkEq(RecipeBookCodec.MAX_RECIPES, HostCallCodec.MATCH_CRAFTING_MAX_CUSTOM_RECIPES,
            "MATCH_CRAFTING_MAX_CUSTOM_RECIPES");
        checkEq(HostCallCodec.MATCH_CRAFTING_MAX_CUSTOM_RECIPES, Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES,
            "MAX_CUSTOM_RECIPE_HASHES");
        check(Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES <= 0xFFFF, "MAX_CUSTOM_RECIPE_HASHES fits u16");
        check(HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES
                + Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES * 8 <= 1024 * 1024,
            "max unmatched HC_MATCH_CRAFTING reply fits 1 MiB FFM sync cap");
        checkEq(16, HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES, "MATCH_CRAFTING_UNMATCHED_HDR_BYTES");
        checkEq(7, HostCallCodec.MATCH_CRAFTING_REQ_FLAGS_MASK, "MATCH_CRAFTING_REQ_FLAGS_MASK");
        checkEq(3, HostCallCodec.MATCH_CRAFTING_RESP_FLAGS_MASK, "MATCH_CRAFTING_RESP_FLAGS_MASK");

        checkEq(422, ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW, "SYNC_OP_WORLD_ENTITY_DRAW");
        check(ClientVfxCodec.isClientSyncOp(422), "isClientSyncOp 422");
        check(!ClientVfxCodec.isClientSyncOp(429), "!isClientSyncOp 429");
        checkEq(48, ClientVfxCodec.WORLD_ENTITY_INSTANCE_BYTES, "WORLD_ENTITY_INSTANCE_BYTES");
        checkEq(256, ClientVfxCodec.WORLD_ENTITY_MAX_PER_FRAME, "WORLD_ENTITY_MAX_PER_FRAME");

        checkEq(1 << 21, McntDefs.BLK_CROP, "BLK_CROP");
        checkEq(1 << 22, McntDefs.BLK_EXPLOSION_IMMUNE, "BLK_EXPLOSION_IMMUNE");
        checkEq(1 << 23, McntDefs.BLK_AXIS_FROM_LOOK, "BLK_AXIS_FROM_LOOK");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");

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
            Mc264CropQueryOps.handleHostCall(null, 199, new byte[0], 0, out, 64),
            "unknown op 199");

        // 4. Null-safe hook fast paths.
        check(Mc264ItemProps.filterCraftingRemainder(null, null) == null, "filterCraftingRemainder null");
        check(Mc264ItemProps.filterDefaultCraftingRemainder(null, null) == null, "filterDefaultCraftingRemainder null");
        check(!Mc264ItemProps.keepsCraftRemainderComponents(null), "keepsCraftRemainderComponents null");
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

        // 6. Issue #936: HC_MATCH_CRAFTING custom recipe hash cap (> 255), validation, and overflow diagnostics.
        testMatchCraftingCustomRecipeCap();

        System.out.println("[Mc264PillarOPr3Test] PASS (" + checks + " checks)");
    }

    private static void testMatchCraftingCustomRecipeCap() {
        int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
        int maxCap = Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES;

        // Buffer-capacity math (16 B header + 8 B per hash, clamped to 32_768).
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(0), "maxH 0");
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(15), "maxH 15");
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(16), "maxH 16");
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(23), "maxH 23");
        checkEq(1, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(24), "maxH 24");
        checkEq(19, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(168), "maxH 168");
        checkEq(254, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(2048), "maxH 2048");
        checkEq(510, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(4096), "maxH 4096");
        checkEq(maxCap, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(hdr + maxCap * 8), "maxH exact cap");
        checkEq(maxCap, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(1024 * 1024), "maxH clamped at 1 MiB");

        // Request validation & stale-scratch zeroing on null adapter.
        byte[] req = new byte[152];
        req[4] = 3;
        req[5] = 3;
        byte[] resp = new byte[256];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, null, 152, resp, 168),
            "match_crafting null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 151, resp, 168),
            "match_crafting short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, new byte[100], 152, resp, 168),
            "match_crafting short in array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, null, 168),
            "match_crafting null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 167),
            "match_crafting outCap < 168");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, new byte[168], 256),
            "match_crafting out.length < outCap");

        req[4] = 0;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting w=0");
        req[4] = 4;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting w=4");
        req[4] = 2;
        req[5] = 0;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting h=0");
        req[5] = 4;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting h=4");
        req[5] = 2;

        req[6] = 1 << 3;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting unknown req flag");
        req[6] = (byte) (HostCallCodec.MATCH_CRAFTING_REQ_VANILLA_ONLY
            | HostCallCodec.MATCH_CRAFTING_REQ_CUSTOM_ONLY);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting conflicting VANILLA_ONLY|CUSTOM_ONLY");
        req[6] = 0;
        req[7] = 1;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting non-zero reserved byte");
        req[7] = 0;

        int[] validFlags = {
            0,
            HostCallCodec.MATCH_CRAFTING_REQ_VANILLA_ONLY,
            HostCallCodec.MATCH_CRAFTING_REQ_CUSTOM_ONLY,
            HostCallCodec.MATCH_CRAFTING_REQ_WILL_GROW,
        };
        for (int fl : validFlags) {
            req[6] = (byte) fl;
            Arrays.fill(resp, (byte) 0xAA);
            checkEq(hdr,
                Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
                "match_crafting null adapter flag=" + fl);
            for (int i = 0; i < hdr; i++) {
                checkEq(0, resp[i] & 0xFF, "match_crafting zeroes stale header byte " + i + " flag=" + fl);
            }
        }

        // Empty and null-holder recipe collections (no Bootstrap required).
        HostDiagRing diag = new HostDiagRing(16, 5_000L, () -> 1_000L, () -> 1_000_000L);
        Arrays.fill(resp, (byte) 0x55);
        checkEq(hdr,
            Mc264CraftBlockOps.writeCustomRecipeHashes(List.of(), 1, 2, 1, 1, true, resp, 256, diag),
            "writeCustomRecipeHashes empty");
        checkEq(0, resp[0] & 0xFF, "empty status");
        checkEq(0, resp[1] & 0xFF, "empty flags");
        checkEq(1, resp[2] & 0xFF, "empty left");
        checkEq(2, resp[3] & 0xFF, "empty top");
        checkEq(1, resp[4] & 0xFF, "empty tw");
        checkEq(1, resp[5] & 0xFF, "empty th");
        checkEq(0, HostCallCodec.getLe16(resp, 6), "empty written");
        checkEq(0, HostCallCodec.getLe32(resp, 8), "empty total");
        checkEq(0, HostCallCodec.getLe32(resp, 12), "empty reserved");
        checkEq(hdr,
            Mc264CraftBlockOps.writeCustomRecipeHashes(Collections.singletonList(null), 0, 0, 1, 1, false, resp, 256, diag),
            "writeCustomRecipeHashes null holder");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.writeCustomRecipeHashes(null, 0, 0, 0, 0, false, resp, 15, diag),
            "writeCustomRecipeHashes outCap < 16");
        check(diag.snapshot().isEmpty(), "no warning on empty custom recipes");

        // Header encoding across u8 boundary (255 -> 256 -> 320 -> 510 -> 511 -> 600 -> 32_768).
        byte[] big = new byte[hdr + maxCap * 8];
        int[] exactCounts = { 0, 255, 256, 320, 510, 511, 600, maxCap };
        for (int cnt : exactCounts) {
            int cap = hdr + cnt * 8;
            Arrays.fill(big, 0, hdr, (byte) 0xCC);
            int writtenBytes = Mc264CraftBlockOps.finishUnmatchedCustomReply(
                big, cap, 1, 0, 2, 3, cnt, cnt, false, diag);
            checkEq(cap, writtenBytes, "finish exact bytes cnt=" + cnt);
            checkEq(0, big[0] & 0xFF, "finish status cnt=" + cnt);
            checkEq(0, big[1] & 0xFF, "finish flags cnt=" + cnt);
            checkEq(1, big[2] & 0xFF, "finish left cnt=" + cnt);
            checkEq(0, big[3] & 0xFF, "finish top cnt=" + cnt);
            checkEq(2, big[4] & 0xFF, "finish tw cnt=" + cnt);
            checkEq(3, big[5] & 0xFF, "finish th cnt=" + cnt);
            checkEq(cnt, HostCallCodec.getLe16(big, 6), "finish u16 written cnt=" + cnt);
            checkEq(cnt, HostCallCodec.getLe32(big, 8), "finish u32 total cnt=" + cnt);
            checkEq(0, HostCallCodec.getLe32(big, 12), "finish reserved cnt=" + cnt);
        }
        check(diag.snapshot().isEmpty(), "no warning when all active recipes fit up to 32_768");

        // Probe with willGrow=true below hard cap: sets TRUNCATED without warning.
        byte[] fast = new byte[4096];
        checkEq(4096,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 1, 2, 2, 510, 600, true, diag),
            "probe 510/600 bytes");
        checkEq(HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED, fast[1] & 0xFF, "probe 510/600 TRUNCATED only");
        checkEq(510, HostCallCodec.getLe16(fast, 6), "probe 510/600 written");
        checkEq(600, HostCallCodec.getLe32(fast, 8), "probe 510/600 total");
        check(diag.snapshot().isEmpty(), "willGrow probe below hard cap does not warn");

        // Non-growing truncation below hard cap: sets TRUNCATED and emits MATCH_CRAFT_CUSTOM_CAP.
        checkEq(2048,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 2048, 0, 0, 1, 1, 254, 320, false, diag),
            "non-grow 254/320 bytes");
        checkEq(HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED, fast[1] & 0xFF, "non-grow 254/320 TRUNCATED");
        List<HostDiagRing.Entry> snap1 = diag.snapshot();
        checkEq(1, snap1.size(), "non-grow truncation records 1 warning");
        check(Mc264CraftBlockOps.DIAG_CUSTOM_RECIPE_CAP.equals(snap1.get(0).code()), "non-grow warn code");
        check(snap1.get(0).message().contains("254 of 320") && snap1.get(0).message().contains("dropping 66"),
            "non-grow warn details: " + snap1.get(0).message());

        // Hard-cap overflow (32_769 and 40_000): warns even when willGrow=true, and probe + retry deduplicate.
        HostDiagRing capDiag = new HostDiagRing(16, 5_000L, () -> 2_000L, () -> 2_000_000L);
        int bothFlags = HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED | HostCallCodec.MATCH_CRAFTING_RESP_CAP_EXCEEDED;
        checkEq(4096,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, 510, maxCap + 1, true, capDiag),
            "overflow probe 510/32769");
        checkEq(bothFlags, fast[1] & 0xFF, "overflow probe flags");
        checkEq(maxCap + 1, HostCallCodec.getLe32(fast, 8), "overflow probe total");
        checkEq(big.length,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(big, big.length, 0, 0, 0, 0, maxCap, maxCap + 1, false, capDiag),
            "overflow retry 32768/32769");
        checkEq(bothFlags, big[1] & 0xFF, "overflow retry flags");
        checkEq(maxCap, HostCallCodec.getLe16(big, 6), "overflow retry written");
        checkEq(maxCap + 1, HostCallCodec.getLe32(big, 8), "overflow retry total");
        List<HostDiagRing.Entry> capSnap = capDiag.snapshot();
        checkEq(1, capSnap.size(), "overflow probe + retry deduplicate to 1 warning");
        check(Mc264CraftBlockOps.DIAG_CUSTOM_RECIPE_CAP.equals(capSnap.get(0).code()), "overflow warn code");
        check(capSnap.get(0).severity() == HostDiagRing.Severity.WARN, "overflow warn severity");
        check(capSnap.get(0).message().contains("32769") && capSnap.get(0).message().contains("dropping 1"),
            "overflow warn message: " + capSnap.get(0).message());
        checkEq(1, capSnap.get(0).suppressed(), "overflow retry deduplicated");

        // Invalid finishUnmatchedCustomReply arguments fail closed.
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 15, 0, 0, 1, 1, 0, 0, false, capDiag),
            "finish outCap < 16");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, 511, 511, false, capDiag),
            "finish written > maxH");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, 10, 9, false, capDiag),
            "finish total < written");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, -1, 0, false, capDiag),
            "finish negative written");
    }
}