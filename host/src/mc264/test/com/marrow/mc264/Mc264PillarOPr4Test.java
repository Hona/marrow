package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;

/**
 * Unit tests for Pillar O PR 4 (.ExplosionDetonate, animal breeding, MPOI/MVPR,
 * client entity glow overrides, VANILLA_MENU_CRAFTING, and zero-cost anvil mayPickup).
 */
public final class Mc264PillarOPr4Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        // 1. Constants & ranges.
        checkEq(165, HostCallCodec.HC_ANIMAL_CAN_BREED_WITH, "HC_ANIMAL_CAN_BREED_WITH");
        checkEq(166, HostCallCodec.HC_ANIMAL_SET_IN_LOVE, "HC_ANIMAL_SET_IN_LOVE");
        checkEq(167, HostCallCodec.HC_EXPLOSION_TARGETS, "HC_EXPLOSION_TARGETS");
        checkEq(168, HostCallCodec.HC_EXPLOSION_REMOVE, "HC_EXPLOSION_REMOVE");
        for (int op = 165; op <= 168; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        checkEq(423, ClientVfxCodec.SYNC_OP_SET_ENTITY_GLOW_OVERRIDES, "SYNC_OP_SET_ENTITY_GLOW_OVERRIDES");
        check(ClientVfxCodec.isClientSyncOp(423), "isClientSyncOp 423");
        check(!ClientVfxCodec.isClientSyncOp(424), "!isClientSyncOp 424");
        checkEq(256, ClientVfxCodec.ENTITY_GLOW_MAX_PER_SLOT, "ENTITY_GLOW_MAX_PER_SLOT");

        checkEq(16, HostCoreRuntime.EXT_HOOK_ID_EXPLOSION_DETONATE, "EXT_HOOK_ID_EXPLOSION_DETONATE");
        checkEq(0x3158_454D, HostCoreRuntime.EXPLOSION_DETONATE_MAGIC, "EXPLOSION_DETONATE_MAGIC");
        checkEq(1, PlayerOpsCodec.VANILLA_MENU_CRAFTING, "VANILLA_MENU_CRAFTING");

        checkEq(0x494F_504D, McntExtDir.MPOI_MAGIC, "MPOI_MAGIC");
        checkEq(32, McntExtDir.STRIDE_POI_TYPE, "STRIDE_POI_TYPE");
        checkEq(0x5250_564D, McntExtDir.MVPR_MAGIC, "MVPR_MAGIC");
        checkEq(48, McntExtDir.STRIDE_VILLAGER_PROF, "STRIDE_VILLAGER_PROF");

        // 2. HostCallCodec 165..168 fail-closed checks.
        byte[] out = new byte[64];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 165, new byte[16], 16, out, 64), "breed bad len");
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, 165, new byte[20], 20, out, 64), "breed null ad");
        checkEq(0, out[0], "breed null false");

        byte[] badTicks = new byte[16];
        HostCallCodec.putLe32(badTicks, 12, -5);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 166, badTicks, 16, out, 64), "love neg ticks");
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, 166, new byte[16], 16, out, 64), "love null ad");
        checkEq(0, out[0], "love null false");

        byte[] badKind = new byte[12];
        badKind[0] = 2;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 167, badKind, 12, out, 64), "targets bad kind");
        checkEq(8,
            Mc264ExplosionAnimalOps.handleHostCall(null, 167, new byte[12], 12, out, 64), "targets outside hook");
        checkEq(0, HostCallCodec.getLe32(out, 0), "targets total 0");

        byte[] remReq = new byte[12];
        HostCallCodec.putLe32(remReq, 4, 1);
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, 168, remReq, 12, out, 64), "remove outside hook");
        checkEq(0, out[0], "remove outside false");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, 168, remReq, 10, out, 64), "remove bad len");
        checkEq(HostCallCodec.HC_ERR_UNKNOWN_OP,
            Mc264ExplosionAnimalOps.handleHostCall(null, 199, new byte[0], 0, out, 64), "unknown op 199");

        // 3. Mc264EntityGlow per-slot union, replace, clearSlot, and reset.
        Mc264EntityGlow.reset();
        try {
            check(!Mc264EntityGlow.shouldGlowId(42), "initially empty");
            byte[] r = new byte[1];
            ByteBuffer b1 = ByteBuffer.allocate(8 + 16).order(ByteOrder.LITTLE_ENDIAN);
            b1.putInt(3).putInt(2).putLong((1L << 32) | 42L).putLong((1L << 32) | 99L);
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "glow s3");
            checkEq(1, r[0], "glow s3 ok");
            check(Mc264EntityGlow.shouldGlowId(42) && Mc264EntityGlow.shouldGlowId(99), "42 & 99 glow");
            check(!Mc264EntityGlow.shouldGlowId(7), "7 not glowing");

            ByteBuffer b2 = ByteBuffer.allocate(8 + 16).order(ByteOrder.LITTLE_ENDIAN);
            b2.putInt(5).putInt(2).putLong((1L << 32) | 42L).putLong((1L << 32) | 7L);
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b2.array(), b2.capacity(), r, 1), "glow s5");
            checkEq(3, Mc264EntityGlow.activeUnionSize(), "union size 3");

            Mc264EntityGlow.clearSlot(3);
            check(Mc264EntityGlow.shouldGlowId(42), "42 still glowing via slot 5");
            check(Mc264EntityGlow.shouldGlowId(7), "7 still glowing via slot 5");
            check(!Mc264EntityGlow.shouldGlowId(99), "99 cleared with slot 3");

            // Empty slice clears slot 5.
            ByteBuffer bClr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bClr.putInt(5).putInt(0);
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, bClr.array(), 8, r, 1), "glow clear");
            checkEq(0, Mc264EntityGlow.activeUnionSize(), "union empty");
            check(!Mc264EntityGlow.shouldGlowId(42), "42 cleared");

            // Over-cap rejected.
            ByteBuffer bOver = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bOver.putInt(1).putInt(257);
            checkEq(-1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, bOver.array(), 8, r, 1), "glow over cap");
        } finally {
            Mc264EntityGlow.reset();
        }

        // 4. Null-safe POI and anvil fast paths.
        check(!Mc264VillagerPoi.filterHasPoi(false, null), "filterHasPoi false");
        check(Mc264VillagerPoi.filterHasPoi(true, null), "filterHasPoi true");
        check(Mc264VillagerPoi.filterPoiForState(Optional.empty(), null).isEmpty(), "filterPoiForState empty");
        check(Mc264PickupAnvil.filterAnvilMayPickup(true, null, false, null), "anvil orig true");
        check(!Mc264PickupAnvil.filterAnvilMayPickup(false, null, true, null), "anvil null cost false");

        System.out.println("[Mc264PillarOPr4Test] PASS (" + checks + " checks)");
    }
}