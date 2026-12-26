package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootTable;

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
        checkEq(172, HostCallCodec.HC_ENTITY_SET_AGE, "HC_ENTITY_SET_AGE");
        checkEq(174, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, "HC_ENTITY_PLAY_AMBIENT_SOUND");
        checkEq(176, HostCallCodec.HC_ENTITY_PANIC, "HC_ENTITY_PANIC");
        for (int op = 165; op <= 168; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_SET_AGE), "isHostCallOp 172");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND), "isHostCallOp 174");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_PANIC), "isHostCallOp 176");
        checkEq(423, ClientVfxCodec.SYNC_OP_SET_ENTITY_GLOW_OVERRIDES, "SYNC_OP_SET_ENTITY_GLOW_OVERRIDES");
        check(ClientVfxCodec.isClientSyncOp(423), "isClientSyncOp 423");
        checkEq(426, ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS, "SYNC_OP_ENTITY_AGE_TICKS");
        check(!ClientVfxCodec.isClientSyncOp(426), "!isClientSyncOp 426");
        check(ClientVfxCodec.isCommonSyncOp(426), "isCommonSyncOp 426");
        checkEq(427, ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES, "SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES");
        check(ClientVfxCodec.isClientSyncOp(427), "isClientSyncOp 427");
        check(!ClientVfxCodec.isCommonSyncOp(427), "!isCommonSyncOp 427");
        check(!ClientVfxCodec.isClientSyncOp(429), "!isClientSyncOp 429");
        check(!ClientVfxCodec.isCommonSyncOp(429), "!isCommonSyncOp 429");
        checkEq(256, ClientVfxCodec.ENTITY_GLOW_MAX_PER_SLOT, "ENTITY_GLOW_MAX_PER_SLOT");
        checkEq(256, ClientVfxCodec.ENTITY_HIDDEN_MAX_PER_SLOT, "ENTITY_HIDDEN_MAX_PER_SLOT");

        checkEq(16, HostCoreRuntime.EXT_HOOK_ID_EXPLOSION_DETONATE, "EXT_HOOK_ID_EXPLOSION_DETONATE");
        checkEq(0x3158_454D, HostCoreRuntime.EXPLOSION_DETONATE_MAGIC, "EXPLOSION_DETONATE_MAGIC");
        checkEq(1, PlayerOpsCodec.VANILLA_MENU_CRAFTING, "VANILLA_MENU_CRAFTING");

        checkEq(0x494F_504D, McntExtDir.MPOI_MAGIC, "MPOI_MAGIC");
        checkEq(32, McntExtDir.STRIDE_POI_TYPE, "STRIDE_POI_TYPE");
        checkEq(0x5250_564D, McntExtDir.MVPR_MAGIC, "MVPR_MAGIC");
        checkEq(1, McntExtDir.MVPR_VERSION, "MVPR_VERSION");
        checkEq(2, McntExtDir.MVPR_VERSION_V2, "MVPR_VERSION_V2");
        checkEq(48, McntExtDir.STRIDE_VILLAGER_PROF, "STRIDE_VILLAGER_PROF");
        checkEq(56, McntExtDir.STRIDE_VILLAGER_PROF_V2, "STRIDE_VILLAGER_PROF_V2");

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
        // HC_ENTITY_SET_AGE (172): 12 B (entity_bits:u64, age:i32) -> 1 B bool.
        byte[] ageReq = new byte[12];
        HostCallCodec.putLe64(ageReq, 0, (1L << 32) | 42L);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, null, 12, out, 1),
            "set_age null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 11, out, 1),
            "set_age short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, new byte[13], 13, out, 1),
            "set_age long inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, new byte[8], 12, out, 1),
            "set_age short backing array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, null, 1),
            "set_age null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, out, 0),
            "set_age zero outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, new byte[0], 1),
            "set_age empty out array");
        for (int age : new int[] { Integer.MIN_VALUE, -24_000, -1, 0, 1, 6_000, 120_000, Integer.MAX_VALUE }) {
            HostCallCodec.putLe32(ageReq, 8, age);
            out[0] = 9;
            checkEq(1,
                Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_SET_AGE, ageReq, 12, out, 1),
                "set_age null ad accepts age " + age);
            checkEq(0, out[0], "set_age null ad returns false for age " + age);
        }
        check(!Mc264ExplosionAnimalOps.applyEntitySetAge(null, 0), "applyEntitySetAge null entity false");

        // HC_ENTITY_PLAY_AMBIENT_SOUND (174): 8 B (entity_bits:u64) -> 1 B bool.
        byte[] ambReq = new byte[8];
        HostCallCodec.putLe64(ambReq, 0, (1L << 32) | 42L);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, null, 8, out, 1),
            "ambient null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 7, out, 1),
            "ambient short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, new byte[9], 9, out, 1),
            "ambient long inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, new byte[4], 8, out, 1),
            "ambient short backing array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, null, 1),
            "ambient null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, out, 0),
            "ambient zero outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, new byte[0], 1),
            "ambient empty out array");
        out[0] = 9;
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, ambReq, 8, out, 1),
            "ambient null ad returns 1 B");
        checkEq(0, out[0], "ambient null ad returns false");
        out[0] = 9;
        checkEq(1,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND, new byte[8], 8, out, 1),
            "ambient zero entity returns 1 B");
        checkEq(0, out[0], "ambient zero entity returns false");
        check(!Mc264ExplosionAnimalOps.applyEntityPlayAmbientSound(null), "applyEntityPlayAmbientSound null entity false");

        // HC_ENTITY_PANIC (176): 20 B (entity_bits:u64, attacker_bits:u64, ticks:i32) -> 1 B bool.
        byte[] panicReq = new byte[20];
        HostCallCodec.putLe64(panicReq, 0, (1L << 32) | 42L);
        HostCallCodec.putLe64(panicReq, 8, (1L << 32) | 7L);
        HostCallCodec.putLe32(panicReq, 16, 100);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, null, 20, out, 1),
            "panic null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 19, out, 1),
            "panic short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, new byte[21], 21, out, 1),
            "panic long inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, new byte[16], 20, out, 1),
            "panic short backing array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, null, 1),
            "panic null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, out, 0),
            "panic zero outCap");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, new byte[0], 1),
            "panic empty out array");
        for (int ticks : new int[] { Integer.MIN_VALUE, -1, 0, 1, 100, 1_200, 1_201, Integer.MAX_VALUE }) {
            HostCallCodec.putLe32(panicReq, 16, ticks);
            out[0] = 9;
            checkEq(1,
                Mc264ExplosionAnimalOps.handleHostCall(null, HostCallCodec.HC_ENTITY_PANIC, panicReq, 20, out, 1),
                "panic null ad returns 1 B for ticks " + ticks);
            checkEq(0, out[0], "panic null ad returns false for ticks " + ticks);
        }
        check(!Mc264ExplosionAnimalOps.applyEntityPanic(null, null, 100), "applyEntityPanic null entity false");
        checkEq(0, Mc264ExplosionAnimalOps.activePanicCount(), "no active panics after rejected calls");
        verifyExplosionAnimalOpsBytecode();
        verifyPanicDamageTypeTags();

        // #1031: SYNC_OP_ENTITY_EYE_HEIGHT (34): 8 B (entity_bits:u64) -> 1 B (0) or 5 B (1, f32 LE).
        checkEq(34, PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT, "SYNC_OP_ENTITY_EYE_HEIGHT");
        checkEq(8, PlayerOpsCodec.ENTITY_EYE_HEIGHT_REQ_BYTES, "ENTITY_EYE_HEIGHT_REQ_BYTES");
        checkEq(5, PlayerOpsCodec.ENTITY_EYE_HEIGHT_RESP_BYTES, "ENTITY_EYE_HEIGHT_RESP_BYTES");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT), "isPlayerSyncOp 34");
        byte[] eyeReq = new byte[8];
        PlayerOpsCodec.putLe64(eyeReq, 0, (1L << 32) | 42L);
        byte[] eyeOut = new byte[5];
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, null, 8, eyeOut, 5), "eye_height null in");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 7, eyeOut, 5), "eye_height short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, new byte[9], 9, eyeOut, 5), "eye_height long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, new byte[4], 8, eyeOut, 5), "eye_height short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 8, null, 5), "eye_height null out");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 8, eyeOut, 4), "eye_height short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityEyeHeight(null, null, eyeReq, 8, new byte[4], 5), "eye_height short out array");
        Mc264PlayerOps pOps = new Mc264PlayerOps(null);
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(eyeReq, 0, badId);
            eyeOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT, eyeReq, 8, eyeOut, 5),
                "eye_height routed before server-thread check for id=" + badId);
            checkEq(0, eyeOut[0], "eye_height absent for null srv/adapter id=" + badId);
        }
        eyeOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityEyeHeight(null, eyeOut), "encodeEntityEyeHeight null len");
        checkEq(0, eyeOut[0], "encodeEntityEyeHeight null absent");
        verifyEntityInspectEyeHeightBytecode();

        // #1154: SYNC_OP_VILLAGER_INFO (37, common) and SYNC_OP_VILLAGER_RESTOCK (38, server-only).
        checkEq(37, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, "SYNC_OP_VILLAGER_INFO");
        checkEq(38, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, "SYNC_OP_VILLAGER_RESTOCK");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_INFO), "isPlayerSyncOp 37");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK), "isPlayerSyncOp 38");
        byte[] vReq = new byte[8];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        byte[] viOut = new byte[PlayerOpsCodec.VILLAGER_INFO_MAX_RESP_BYTES];
        byte[] vrOut = new byte[PlayerOpsCodec.VILLAGER_RESTOCK_RESP_BYTES];
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, null, 8, viOut, viOut.length), "villager_info null in");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 7, viOut, viOut.length), "villager_info short inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 9, viOut, viOut.length), "villager_info long inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, new byte[7], 8, viOut, viOut.length), "villager_info short in");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 8, null, 1), "villager_info null out");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 8, viOut, 0), "villager_info zero outCap");
        checkEq(-1, Mc264EntityInspect.syncVillagerInfo(null, null, vReq, 8, new byte[4], 5), "villager_info short out");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, null, 8, vrOut, 22), "villager_restock null in");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 7, vrOut, 22), "villager_restock short inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 9, vrOut, 22), "villager_restock long inLen");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, new byte[7], 8, vrOut, 22), "villager_restock short in");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, null, 22), "villager_restock null out");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, vrOut, 21), "villager_restock short outCap");
        checkEq(-1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, new byte[21], 22), "villager_restock short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            viOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_VILLAGER_INFO, vReq, 8, viOut, viOut.length),
                "villager_info routed before server-thread check for id=" + badId);
            checkEq(0, viOut[0], "villager_info absent for null srv/adapter id=" + badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK, vReq, 8, vrOut, 22),
                "villager_restock gated behind server-thread check for id=" + badId);
            vrOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncVillagerRestock(null, null, vReq, 8, vrOut, 22),
                "syncVillagerRestock direct null srv absent len id=" + badId);
            checkEq(0, vrOut[0], "syncVillagerRestock direct null srv absent id=" + badId);
        }
        viOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeVillagerInfo(null, viOut, viOut.length), "encodeVillagerInfo null len");
        checkEq(0, viOut[0], "encodeVillagerInfo null absent");
        viOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeVillagerData(null, viOut, viOut.length), "encodeVillagerData null len");
        checkEq(0, viOut[0], "encodeVillagerData null absent");
        vrOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeVillagerRestock(null, vrOut, 22), "encodeVillagerRestock null len");
        checkEq(0, vrOut[0], "encodeVillagerRestock null absent");
        verifyEntityInspectVillagerBytecode();

        // #1168: SYNC_OP_ZOMBIE_VILLAGER_CONVERTING (42, common) and SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS (43, server-only).
        checkEq(42, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, "SYNC_OP_ZOMBIE_VILLAGER_CONVERTING");
        checkEq(43, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, "SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING), "isPlayerSyncOp 42");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS), "isPlayerSyncOp 43");
        byte[] zvcOut = new byte[PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES];
        byte[] zvtOut = new byte[PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, null, 8, zvcOut, 2), "zv_conv null in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 7, zvcOut, 2), "zv_conv short inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 9, zvcOut, 2), "zv_conv long inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, new byte[7], 8, zvcOut, 2), "zv_conv short in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 8, null, 2), "zv_conv null out");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 8, zvcOut, 1), "zv_conv short outCap");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConverting(null, null, vReq, 8, new byte[1], 2), "zv_conv short out");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, null, 8, zvtOut, 5), "zv_ticks null in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 7, zvtOut, 5), "zv_ticks short inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 9, zvtOut, 5), "zv_ticks long inLen");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, new byte[7], 8, zvtOut, 5), "zv_ticks short in");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, null, 5), "zv_ticks null out");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, zvtOut, 4), "zv_ticks short outCap");
        checkEq(-1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, new byte[4], 5), "zv_ticks short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            zvcOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING, vReq, 8, zvcOut, 2),
                "zv_conv routed before server-thread check for id=" + badId);
            checkEq(0, zvcOut[0], "zv_conv absent for null srv/adapter id=" + badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS, vReq, 8, zvtOut, 5),
                "zv_ticks gated behind server-thread check for id=" + badId);
            zvtOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncZombieVillagerConversionTicks(null, null, vReq, 8, zvtOut, 5),
                "syncZombieVillagerConversionTicks direct null srv absent len id=" + badId);
            checkEq(0, zvtOut[0], "syncZombieVillagerConversionTicks direct null srv absent id=" + badId);
        }
        zvcOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConverting(null, zvcOut, 2), "encodeZombieVillagerConverting null len");
        checkEq(0, zvcOut[0], "encodeZombieVillagerConverting null absent");
        zvtOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeZombieVillagerConversionTicks(null, zvtOut, 5), "encodeZombieVillagerConversionTicks null len");
        checkEq(0, zvtOut[0], "encodeZombieVillagerConversionTicks null absent");
        verifyEntityInspectZombieVillagerBytecode();

        // #1172: SYNC_OP_ENTITY_POSE_INFO (44, common: server and client thread).
        checkEq(44, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, "SYNC_OP_ENTITY_POSE_INFO");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO), "isPlayerSyncOp 44");
        byte[] epiOut = new byte[PlayerOpsCodec.ENTITY_POSE_INFO_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, null, 8, epiOut, 6), "epi null in");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 7, epiOut, 6), "epi short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 9, epiOut, 6), "epi long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, new byte[7], 8, epiOut, 6), "epi short in");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 8, null, 6), "epi null out");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 8, epiOut, 5), "epi short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityPoseInfo(null, null, vReq, 8, new byte[5], 6), "epi short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            epiOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO, vReq, 8, epiOut, 6),
                "epi routed before server-thread check for id=" + badId);
            checkEq(0, epiOut[0], "epi absent for null srv/adapter id=" + badId);
        }
        epiOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityPoseInfo(null, epiOut, 6), "encodeEntityPoseInfo null len");
        checkEq(0, epiOut[0], "encodeEntityPoseInfo null absent");
        checkEq(-1, Mc264EntityInspect.encodeEntityPoseInfo(null, epiOut, 5), "encodeEntityPoseInfo short outCap");
        checkEq(-1, Mc264EntityInspect.encodeEntityPoseInfo(null, null, 6), "encodeEntityPoseInfo null out");
        verifyEntityInspectPoseInfoBytecode();
        // #1171: SYNC_OP_COPPER_GOLEM_WEATHER_STATE (45, common) and SYNC_OP_COPPER_GOLEM_IS_WAXED (46, server-only).
        checkEq(45, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, "SYNC_OP_COPPER_GOLEM_WEATHER_STATE");
        checkEq(46, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, "SYNC_OP_COPPER_GOLEM_IS_WAXED");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE), "isPlayerSyncOp 45");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED), "isPlayerSyncOp 46");
        byte[] cgwOut = new byte[PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_RESP_BYTES];
        byte[] cgxOut = new byte[PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 44L);
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, null, 8, cgwOut, 2), "cg_ws null in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 7, cgwOut, 2), "cg_ws short inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 9, cgwOut, 2), "cg_ws long inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, new byte[7], 8, cgwOut, 2), "cg_ws short in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 8, null, 2), "cg_ws null out");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 8, cgwOut, 1), "cg_ws short outCap");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemWeatherState(null, null, vReq, 8, new byte[1], 2), "cg_ws short out");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, null, 8, cgxOut, 2), "cg_wax null in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 7, cgxOut, 2), "cg_wax short inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 9, cgxOut, 2), "cg_wax long inLen");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, new byte[7], 8, cgxOut, 2), "cg_wax short in");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, null, 2), "cg_wax null out");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, cgxOut, 1), "cg_wax short outCap");
        checkEq(-1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, new byte[1], 2), "cg_wax short out");
        for (long badId : new long[] { 0L, 44L, 1L << 32, (2L << 32) | 44L, (0x8000_0000L << 32) | 44L, (1L << 32) | 44L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            cgwOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE, vReq, 8, cgwOut, 2),
                "cg_ws routed before server-thread check for id=" + badId);
            checkEq(0, cgwOut[0], "cg_ws absent for null srv/adapter id=" + badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED, vReq, 8, cgxOut, 2),
                "cg_wax gated behind server-thread check for id=" + badId);
            cgxOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncCopperGolemIsWaxed(null, null, vReq, 8, cgxOut, 2),
                "syncCopperGolemIsWaxed direct null srv absent len id=" + badId);
            checkEq(0, cgxOut[0], "syncCopperGolemIsWaxed direct null srv absent id=" + badId);
        }
        cgwOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeCopperGolemWeatherState(null, cgwOut, 2), "encodeCopperGolemWeatherState null len");
        checkEq(0, cgwOut[0], "encodeCopperGolemWeatherState null absent");
        cgxOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeCopperGolemIsWaxed(null, cgxOut, 2), "encodeCopperGolemIsWaxed null len");
        checkEq(0, cgxOut[0], "encodeCopperGolemIsWaxed null absent");
        verifyEntityInspectCopperGolemBytecode();


        // #1159: SYNC_OP_ENTITY_EFFECTS_EX (39, server-only) + monotonic timing helpers.
        checkEq(39, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, "SYNC_OP_ENTITY_EFFECTS_EX");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX), "isPlayerSyncOp 39");
        checkEq(12, PlayerOpsCodec.ENTITY_EFFECTS_EX_REQ_BYTES, "ENTITY_EFFECTS_EX_REQ_BYTES");
        checkEq(2564, PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES, "ENTITY_EFFECTS_EX_MAX_RESP_BYTES");
        check(PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES <= 4096, "entity_effects_ex fits 4096 B scratch");
        byte[] eReq = new byte[12];
        PlayerOpsCodec.putLe64(eReq, 0, (1L << 32) | 42L);
        PlayerOpsCodec.putLe32(eReq, 8, 64);
        byte[] eOut = new byte[PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES];
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, null, 12, eOut, eOut.length), "eex null in");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 11, eOut, eOut.length), "eex short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 13, eOut, eOut.length), "eex long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, new byte[11], 12, eOut, eOut.length), "eex short in");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, null, 4), "eex null out");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, eOut, 3), "eex short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, new byte[3], 4), "eex short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(eReq, 0, badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX, eReq, 12, eOut, eOut.length),
                "entity_effects_ex gated behind server-thread check for id=" + badId);
            PlayerOpsCodec.putLe32(eOut, 0, 99);
            checkEq(4, Mc264EntityInspect.syncEntityEffectsEx(null, null, eReq, 12, eOut, eOut.length),
                "syncEntityEffectsEx direct null srv len id=" + badId);
            checkEq(0, PlayerOpsCodec.le32(eOut, 0), "syncEntityEffectsEx direct null srv count 0 id=" + badId);
        }
        checkEq(-1, Mc264EntityInspect.encodeEntityEffectsEx(null, 4, 100L, null, 4), "encodeEntityEffectsEx null out");
        checkEq(-1, Mc264EntityInspect.encodeEntityEffectsEx(null, 4, 100L, eOut, 3), "encodeEntityEffectsEx short outCap");
        PlayerOpsCodec.putLe32(eOut, 0, 99);
        checkEq(4, Mc264EntityInspect.encodeEntityEffectsEx(null, 4, 100L, eOut, eOut.length), "encodeEntityEffectsEx null entity len");
        checkEq(0, PlayerOpsCodec.le32(eOut, 0), "encodeEntityEffectsEx null entity count 0");
        checkEq(1L, Mc264EntityInspect.nonZeroNanoTime(0L), "nonZeroNanoTime maps 0L -> 1L");
        checkEq(-5L, Mc264EntityInspect.nonZeroNanoTime(-5L), "nonZeroNanoTime preserves negative");
        checkEq(42L, Mc264EntityInspect.nonZeroNanoTime(42L), "nonZeroNanoTime preserves positive");
        checkEq(com.marrow.hostcore.ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN,
            Mc264EntityInspect.elapsedMillis(10_000_000L, 0L), "elapsedMillis 0L stamp -> UNKNOWN");
        checkEq(0L, Mc264EntityInspect.elapsedMillis(1_000_000L, 5_000_000L), "elapsedMillis negative delta clamps to 0");
        checkEq(0L, Mc264EntityInspect.elapsedMillis(1_999_999L, 1_000_000L), "elapsedMillis sub-ms truncates to 0");
        checkEq(250L, Mc264EntityInspect.elapsedMillis(251_000_000L, 1_000_000L), "elapsedMillis exact 250 ms");
        // Signed subtraction handles System.nanoTime() wrap-around across Long.MAX_VALUE -> Long.MIN_VALUE.
        checkEq(5L, Mc264EntityInspect.elapsedMillis(Long.MIN_VALUE + 3_000_000L, Long.MAX_VALUE - 2_000_000L + 1L),
            "elapsedMillis handles nanoTime wrap-around");
        // Non-null MobEffectCategory.<clinit> touches StringRepresentable/ExtraCodecs (commons-lang3,
        // outside the 18-JAR compile-only CP); non-null enum values are tested in Mc264EntityInteractHookTest.
        checkEq(com.marrow.hostcore.HostQueryCodec.EFFECT_CAT_NEUTRAL,
            Mc264EntityInspect.effectCategoryCode(null), "cat null -> NEUTRAL");
        // Null-safe hook entry points.
        Mc264EntityInspect.onLivingEffectApplied(null, null);
        Mc264EntityInspect.onLivingEffectUpdated(null, null, true);
        Mc264EntityInspect.onLivingEffectUpdated(null, null, false);
        verifyEntityInspectEffectsExBytecode();

        // #1160: SYNC_OP_ENTITY_DROP_TIMER (40, server-only).
        checkEq(40, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, "SYNC_OP_ENTITY_DROP_TIMER");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER), "isPlayerSyncOp 40");
        byte[] dtOut = new byte[PlayerOpsCodec.ENTITY_DROP_TIMER_RESP_BYTES];
        PlayerOpsCodec.putLe64(vReq, 0, (1L << 32) | 42L);
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, null, 8, dtOut, 10), "drop_timer null in");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 7, dtOut, 10), "drop_timer short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 9, dtOut, 10), "drop_timer long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, new byte[7], 8, dtOut, 10), "drop_timer short in");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, null, 10), "drop_timer null out");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, dtOut, 9), "drop_timer short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, new byte[9], 10), "drop_timer short out");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(vReq, 0, badId);
            checkEq(-1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER, vReq, 8, dtOut, 10),
                "drop_timer gated behind server-thread check for id=" + badId);
            dtOut[0] = 9;
            checkEq(1, Mc264EntityInspect.syncEntityDropTimer(null, null, vReq, 8, dtOut, 10),
                "syncEntityDropTimer direct null srv absent len id=" + badId);
            checkEq(0, dtOut[0], "syncEntityDropTimer direct null srv absent id=" + badId);
        }
        dtOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityDropTimer(null, dtOut, 10), "encodeEntityDropTimer null len");
        checkEq(0, dtOut[0], "encodeEntityDropTimer null absent");
        checkEq(-1, Mc264EntityInspect.encodeEntityDropTimer(null, null, 10), "encodeEntityDropTimer null out");
        checkEq(-1, Mc264EntityInspect.encodeEntityDropTimer(null, dtOut, 9), "encodeEntityDropTimer short outCap");
        checkEq(-1, Mc264EntityInspect.encodeEntityDropTimer(null, new byte[9], 10), "encodeEntityDropTimer short out");
        verifyEntityInspectDropTimerBytecode();

        // #1162: SYNC_OP_ENTITY_BLOCK_STATE (41, common): 8 B (entity_bits:u64) -> 1 B (0) or 5 B (1, u32 LE).
        checkEq(41, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, "SYNC_OP_ENTITY_BLOCK_STATE");
        checkEq(8, PlayerOpsCodec.ENTITY_BLOCK_STATE_REQ_BYTES, "ENTITY_BLOCK_STATE_REQ_BYTES");
        checkEq(5, PlayerOpsCodec.ENTITY_BLOCK_STATE_RESP_BYTES, "ENTITY_BLOCK_STATE_RESP_BYTES");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE), "isPlayerSyncOp 41");
        byte[] bsReq = new byte[8];
        PlayerOpsCodec.putLe64(bsReq, 0, (1L << 32) | 42L);
        byte[] bsOut = new byte[5];
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, null, 8, bsOut, 5), "block_state null in");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 7, bsOut, 5), "block_state short inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, new byte[9], 9, bsOut, 5), "block_state long inLen");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, new byte[4], 8, bsOut, 5), "block_state short in array");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 8, null, 5), "block_state null out");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 8, bsOut, 4), "block_state short outCap");
        checkEq(-1, Mc264EntityInspect.syncEntityBlockState(null, null, bsReq, 8, new byte[4], 5), "block_state short out array");
        for (long badId : new long[] { 0L, 42L, 1L << 32, (2L << 32) | 42L, (0x8000_0000L << 32) | 42L, (1L << 32) | 42L }) {
            PlayerOpsCodec.putLe64(bsReq, 0, badId);
            bsOut[0] = 9;
            checkEq(1, pOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE, bsReq, 8, bsOut, 5),
                "block_state routed before server-thread check for id=" + badId);
            checkEq(0, bsOut[0], "block_state absent for null srv/adapter id=" + badId);
        }
        checkEq(-1, Mc264EntityInspect.encodeEntityBlockState(null, null), "encodeEntityBlockState null out");
        checkEq(-1, Mc264EntityInspect.encodeEntityBlockState(null, new byte[4]), "encodeEntityBlockState short out");
        bsOut[0] = 9;
        checkEq(1, Mc264EntityInspect.encodeEntityBlockState(null, bsOut), "encodeEntityBlockState null len");
        checkEq(0, bsOut[0], "encodeEntityBlockState null absent");
        verifyDisplayAndFallingBlockBytecode();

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

            // #1070: Mc264EntityGlow hidden overrides per-slot union, glow independence, clearSlot, and reset.
            check(!Mc264EntityGlow.shouldHideId(42), "hidden initially empty");
            check(!Mc264EntityGlow.shouldHide(null), "shouldHide(null) false");
            check(!Mc264DetachedCamera.shouldVetoEntityRender(null), "shouldVetoEntityRender(null) false");
            checkEq(1, Mc264EntityGlow.syncSetEntityGlowOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "glow s3 again");
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "hide s3");
            checkEq(1, r[0], "hide s3 ok");
            check(Mc264EntityGlow.shouldHideId(42) && Mc264EntityGlow.shouldHideId(99), "42 & 99 hidden");
            check(!Mc264EntityGlow.shouldHideId(7), "7 not hidden");

            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b2.array(), b2.capacity(), r, 1), "hide s5");
            checkEq(3, Mc264EntityGlow.activeHiddenUnionSize(), "hidden union size 3");

            // Clearing hidden on slot 3 leaves slot 3's glow overrides and slot 5's hidden overrides intact.
            ByteBuffer bClr3 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bClr3.putInt(3).putInt(0);
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bClr3.array(), 8, r, 1), "hide clear s3");
            check(Mc264EntityGlow.shouldGlowId(42) && Mc264EntityGlow.shouldGlowId(99), "glow s3 kept when hidden cleared");
            check(Mc264EntityGlow.shouldHideId(42) && Mc264EntityGlow.shouldHideId(7), "42 & 7 still hidden via s5");
            check(!Mc264EntityGlow.shouldHideId(99), "99 unhidden with s3");

            // gen == 0 (null EntityId with non-zero low bits) is ignored and clears the slot when alone.
            ByteBuffer bNull = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            bNull.putInt(5).putInt(1).putLong(42L);
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bNull.array(), 16, r, 1), "hide gen0 ignored");
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "hidden union empty after gen0-only");

            // clearSlot clears both glow and hidden for that slot.
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "hide s3 re-set");
            Mc264EntityGlow.clearSlot(3);
            checkEq(0, Mc264EntityGlow.activeUnionSize(), "clearSlot clears glow");
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "clearSlot clears hidden");

            // Negative slot, over-cap, mismatched length, and null Minecraft thread guard.
            ByteBuffer bNegSlot = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            bNegSlot.putInt(-1).putInt(0);
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bNegSlot.array(), 8, r, 1), "hide neg slot");
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, bOver.array(), 8, r, 1), "hide over cap");
            checkEq(-1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), 16, r, 1), "hide bad len");
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverrides(null, null, b1.array(), b1.capacity(), r, 1), "hide null mc");
            checkEq(0, r[0], "hide null mc returns false");

            // reset clears hidden too.
            checkEq(1, Mc264EntityGlow.syncSetEntityHiddenOverridesUnchecked(null, b1.array(), b1.capacity(), r, 1), "hide s3 before reset");
            Mc264EntityGlow.reset();
            checkEq(0, Mc264EntityGlow.activeHiddenUnionSize(), "reset clears hidden");
        } finally {
            Mc264EntityGlow.reset();
        }

        // 4. Null-safe POI and anvil fast paths.
        check(!Mc264VillagerPoi.filterHasPoi(false, null), "filterHasPoi false");
        check(Mc264VillagerPoi.filterHasPoi(true, null), "filterHasPoi true");
        check(Mc264VillagerPoi.filterPoiForState(Optional.empty(), null).isEmpty(), "filterPoiForState empty");
        check(Mc264PickupAnvil.filterAnvilMayPickup(true, null, false, null), "anvil orig true");
        check(!Mc264PickupAnvil.filterAnvilMayPickup(false, null, true, null), "anvil null cost false");

        // 5. MVPR v2 Hero of the Village gift fast paths, validation, and bytecode contract (18-JAR safe).
        Mc264VillagerPoi.resetHeroGiftsForTest();
        try {
            check(!Mc264VillagerPoi.hasCustomHeroGifts(), "hero gifts initially empty");
            check(Mc264VillagerPoi.filterHeroGiftLootTable(null, null) == null, "filterHeroGift null/null");
            check(Mc264VillagerPoi.resolveHeroGiftLootTable(null, false, null) == null, "resolveHeroGift null adult");
            check(Mc264VillagerPoi.resolveHeroGiftLootTable(null, true, null) == null, "resolveHeroGift null baby");

            HostDiagRing diag = new HostDiagRing(32, 0L);
            check(!Mc264VillagerPoi.registerHeroGift(null, "mi:ind", null, diag), "null gift skipped");
            check(!Mc264VillagerPoi.registerHeroGift(null, "mi:ind", "", diag), "empty gift skipped");
            checkEq(0, diag.snapshot().size(), "empty/null gift emits no warning");

            String[] badColon = { "no_colon", ":path", "ns:", "ns:a:b" };
            for (String bad : badColon) {
                check(!Mc264VillagerPoi.registerHeroGift(null, "mi:ind", bad, diag), "reject " + bad);
            }
            checkEq(badColon.length,
                diag.snapshot().stream().filter(e -> "MVPR_GIFT".equals(e.code())).count(),
                "MVPR_GIFT warnings for malformed colon IDs");
            check(!Mc264VillagerPoi.hasCustomHeroGifts(), "hero gifts still empty after invalid IDs");
        } finally {
            Mc264VillagerPoi.resetHeroGiftsForTest();
        }
        verifyVillagerPoiBytecode();
        if (hasRuntimeDeps()) {
            HeroGiftRuntimeChecks.run();
        } else {
            System.out.println("[Mc264PillarOPr4Test] NOTE: skipped HeroGiftRuntimeChecks (compile-only MARROW_MC264_CP)");
        }

        System.out.println("[Mc264PillarOPr4Test] PASS (" + checks + " checks)");
    }

    private static void verifyEntityInspectEyeHeightBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            boolean callsGetEyeHeight = false;
            boolean callsIsRemoved = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    if (ce.asInternalName().startsWith("net/minecraft/client/")) {
                        usesClient = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    String desc = mr.type().stringValue();
                    if ("net/minecraft/world/entity/Entity".equals(owner) && "getEyeHeight".equals(name) && "()F".equals(desc)) {
                        callsGetEyeHeight = true;
                    } else if ("net/minecraft/world/entity/Entity".equals(owner) && "isRemoved".equals(name) && "()Z".equals(desc)) {
                        callsIsRemoved = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityInspect has zero net.minecraft.client refs");
            check(callsGetEyeHeight, "Mc264EntityInspect invokes Entity.getEyeHeight()F directly");
            check(callsIsRemoved, "Mc264EntityInspect invokes Entity.isRemoved()Z directly");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectEffectsExBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for effects_ex check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsWallClock = false;
            boolean callsNanoTime = false;
            boolean callsGetApplied = false;
            boolean callsSetApplied = false;
            boolean callsGetUpdated = false;
            boolean callsSetUpdated = false;
            boolean usesClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    usesClient = true;
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("java/lang/System".equals(owner) && "currentTimeMillis".equals(name)) {
                        callsWallClock = true;
                    } else if ("java/lang/System".equals(owner) && "nanoTime".equals(name)) {
                        callsNanoTime = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    String owner = imr.owner().asInternalName();
                    String name = imr.name().stringValue();
                    if ("com/marrow/bridge/MarrowMobEffectInstanceAccess".equals(owner)) {
                        if ("marrow$getAppliedNanos".equals(name)) callsGetApplied = true;
                        else if ("marrow$setAppliedNanos".equals(name)) callsSetApplied = true;
                        else if ("marrow$getUpdatedNanos".equals(name)) callsGetUpdated = true;
                        else if ("marrow$setUpdatedNanos".equals(name)) callsSetUpdated = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityInspect has zero net.minecraft.client refs");
            check(!callsWallClock, "Mc264EntityInspect never uses System.currentTimeMillis");
            check(callsNanoTime, "Mc264EntityInspect uses monotonic System.nanoTime");
            check(callsGetApplied && callsSetApplied && callsGetUpdated && callsSetUpdated,
                "Mc264EntityInspect uses MarrowMobEffectInstanceAccess getters and setters");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectPoseInfoBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for pose info check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            for (var pe : cm.constantPool()) {
                if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                    check(!ce.asInternalName().startsWith("net/minecraft/client/"),
                        "Mc264EntityInspect must not reference net.minecraft.client.*: " + ce.asInternalName());
                }
            }
            java.lang.classfile.MethodModel enc = null;
            for (var mm : cm.methods()) {
                if ("encodeEntityPoseInfo".equals(mm.methodName().stringValue())) {
                    enc = mm;
                    break;
                }
            }
            check(enc != null && enc.code().isPresent(), "encodeEntityPoseInfo method with code present");
            boolean callsGetPose = false;
            boolean callsPoseId = false;
            boolean callsTamableSitPose = false;
            boolean callsPandaSit = false;
            boolean callsCamelSit = false;
            boolean callsFoxSit = false;
            boolean callsLivingSleep = false;
            boolean callsAxolotlDead = false;
            boolean callsArmadilloState = false;
            boolean readsRolling = false;
            for (var el : enc.code().get()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    String desc = inv.type().stringValue();
                    check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("java/lang/invoke/"),
                        "encodeEntityPoseInfo must not use reflection: " + owner + "." + name);
                    check(!"isOrderedToSit".equals(name) && !"setOrderedToSit".equals(name)
                        && !"setInSittingPose".equals(name) && !"setPose".equals(name)
                        && !"sit".equals(name) && !"sitDown".equals(name) && !"setSitting".equals(name)
                        && !"setSleeping".equals(name) && !"setPlayingDead".equals(name)
                        && !"switchToState".equals(name) && !"rollUp".equals(name) && !"rollOut".equals(name)
                        && !"startSleeping".equals(name) && !"stopSleeping".equals(name)
                        && !"isRolling".equals(name),
                        "encodeEntityPoseInfo must not read AI orders or mutate state: " + owner + "." + name);
                    if ("net/minecraft/world/entity/Entity".equals(owner) && "getPose".equals(name)
                        && "()Lnet/minecraft/world/entity/Pose;".equals(desc)) {
                        callsGetPose = true;
                    } else if ("net/minecraft/world/entity/Pose".equals(owner) && "id".equals(name) && "()I".equals(desc)) {
                        callsPoseId = true;
                    } else if ("net/minecraft/world/entity/TamableAnimal".equals(owner) && "isInSittingPose".equals(name) && "()Z".equals(desc)) {
                        callsTamableSitPose = true;
                    } else if ("net/minecraft/world/entity/animal/panda/Panda".equals(owner) && "isSitting".equals(name) && "()Z".equals(desc)) {
                        callsPandaSit = true;
                    } else if ("net/minecraft/world/entity/animal/camel/Camel".equals(owner) && "isCamelSitting".equals(name) && "()Z".equals(desc)) {
                        callsCamelSit = true;
                    } else if ("net/minecraft/world/entity/animal/fox/Fox".equals(owner) && "isSitting".equals(name) && "()Z".equals(desc)) {
                        callsFoxSit = true;
                    } else if ("net/minecraft/world/entity/LivingEntity".equals(owner) && "isSleeping".equals(name) && "()Z".equals(desc)) {
                        callsLivingSleep = true;
                    } else if ("net/minecraft/world/entity/animal/axolotl/Axolotl".equals(owner) && "isPlayingDead".equals(name) && "()Z".equals(desc)) {
                        callsAxolotlDead = true;
                    } else if ("net/minecraft/world/entity/animal/armadillo/Armadillo".equals(owner) && "getState".equals(name)
                        && "()Lnet/minecraft/world/entity/animal/armadillo/Armadillo$ArmadilloState;".equals(desc)) {
                        callsArmadilloState = true;
                    }
                } else if (el instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                    if ("net/minecraft/world/entity/animal/armadillo/Armadillo$ArmadilloState".equals(fi.owner().asInternalName())
                        && "ROLLING".equals(fi.name().stringValue())) {
                        readsRolling = true;
                    }
                }
            }
            check(callsGetPose, "encodeEntityPoseInfo calls Entity.getPose()");
            check(callsPoseId, "encodeEntityPoseInfo calls Pose.id()");
            check(callsTamableSitPose, "encodeEntityPoseInfo calls TamableAnimal.isInSittingPose()");
            check(callsPandaSit, "encodeEntityPoseInfo calls Panda.isSitting()");
            check(callsCamelSit, "encodeEntityPoseInfo calls Camel.isCamelSitting()");
            check(callsFoxSit, "encodeEntityPoseInfo calls Fox.isSitting()");
            check(callsLivingSleep, "encodeEntityPoseInfo calls LivingEntity.isSleeping()");
            check(callsAxolotlDead, "encodeEntityPoseInfo calls Axolotl.isPlayingDead()");
            check(callsArmadilloState, "encodeEntityPoseInfo calls Armadillo.getState()");
            check(readsRolling, "encodeEntityPoseInfo checks ArmadilloState.ROLLING");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectCopperGolemBytecode() {
        final String cgInternal = "net/minecraft/world/entity/animal/golem/CopperGolem";
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for copper golem check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsGetWeather = false;
            boolean callsIsWaxed = false;
            boolean callsForbidden = false;
            boolean refsSchedule = false;
            boolean refsClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if (cgInternal.equals(owner) && "getWeatherState".equals(name)
                        && "()Lnet/minecraft/world/level/block/WeatheringCopper$WeatherState;".equals(mr.type().stringValue())) {
                        callsGetWeather = true;
                    } else if (cgInternal.equals(owner) && "isWaxed".equals(name)
                        && "()Z".equals(mr.type().stringValue())) {
                        callsIsWaxed = true;
                    } else if (cgInternal.equals(owner) && ("setWeatherState".equals(name)
                        || "setWaxed".equals(name) || "updateWeathering".equals(name)
                        || "turnToStatue".equals(name))) {
                        callsForbidden = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                    String s = ue.stringValue();
                    if (s.contains("nextWeatheringTick") || s.contains("next_weather_age")) {
                        refsSchedule = true;
                    }
                    if (s.contains("net/minecraft/client/")) {
                        refsClient = true;
                    }
                }
            }
            check(callsGetWeather, "Mc264EntityInspect invokes CopperGolem.getWeatherState()");
            check(callsIsWaxed, "Mc264EntityInspect invokes CopperGolem.isWaxed()Z");
            check(!callsForbidden, "Mc264EntityInspect never mutates CopperGolem state");
            check(!refsSchedule, "Mc264EntityInspect never references nextWeatheringTick or next_weather_age");
            check(!refsClient, "Mc264EntityInspect never references net/minecraft/client/");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
        // Confirm vanilla 26.4.1 CopperGolem.isWaxed() is public and checks nextWeatheringTick == -2L (IGNORE_WEATHERING_TICK).
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/" + cgInternal + ".class")) {
            check(in != null, "CopperGolem.class present");
            ClassModel cg = ClassFile.of().parse(in.readAllBytes());
            var isWaxed = cg.methods().stream()
                .filter(m -> "isWaxed".equals(m.methodName().stringValue()) && "()Z".equals(m.methodType().stringValue()))
                .findFirst().orElse(null);
            check(isWaxed != null && isWaxed.flags().has(java.lang.reflect.AccessFlag.PUBLIC),
                "CopperGolem.isWaxed()Z is public in 26.4.1");
            boolean readsNextTick = isWaxed.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                    && "nextWeatheringTick".equals(fi.name().stringValue())
                    && "J".equals(fi.type().stringValue()));
            boolean loadsMinusTwo = isWaxed.code().orElseThrow().elementStream().anyMatch(ce ->
                ce instanceof java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction lci
                    && Long.valueOf(-2L).equals(lci.constantValue()));
            check(readsNextTick && loadsMinusTwo, "CopperGolem.isWaxed() compares nextWeatheringTick to -2L");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading CopperGolem.class", ex);
        }
    }

    private static void verifyEntityInspectZombieVillagerBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for zombie villager check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsIsConverting = false;
            boolean callsGetConvTime = false;
            boolean callsForbidden = false;
            boolean refsStarter = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("net/minecraft/world/entity/monster/zombie/ZombieVillager".equals(owner)
                        && "isConverting".equals(name) && "()Z".equals(mr.type().stringValue())) {
                        callsIsConverting = true;
                    } else if ("startConverting".equals(name) || "finishConversion".equals(name)
                        || "setVillagerConversionTime".equals(name)) {
                        callsForbidden = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/bridge/MarrowZombieVillagerAccess".equals(imr.owner().asInternalName())
                        && "marrow$getVillagerConversionTime".equals(imr.name().stringValue())
                        && "()I".equals(imr.type().stringValue())) {
                        callsGetConvTime = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                    if (ue.stringValue().contains("conversionStarter")) {
                        refsStarter = true;
                    }
                }
            }
            check(callsIsConverting, "Mc264EntityInspect invokes ZombieVillager.isConverting()Z");
            check(callsGetConvTime, "Mc264EntityInspect reads MarrowZombieVillagerAccess.marrow$getVillagerConversionTime()I");
            check(!callsForbidden, "Mc264EntityInspect never mutates ZombieVillager conversion state");
            check(!refsStarter, "Mc264EntityInspect never references conversionStarter");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyEntityInspectVillagerBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for villager check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean callsForbidden = false;
            boolean callsRawOffers = false;
            boolean callsRestocksToday = false;
            boolean callsLastRestock = false;
            boolean callsGetUses = false;
            boolean callsGetGameTime = false;
            boolean callsGetResourceKey = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("getOffers".equals(name) || "needsToRestock".equals(name) || "shouldRestock".equals(name)) {
                        callsForbidden = true;
                    } else if ("net/minecraft/world/item/trading/MerchantOffer".equals(owner) && "getUses".equals(name)) {
                        callsGetUses = true;
                    } else if (("net/minecraft/server/level/ServerLevel".equals(owner)
                        || "net/minecraft/world/level/Level".equals(owner)) && "getGameTime".equals(name)) {
                        callsGetGameTime = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    String owner = imr.owner().asInternalName();
                    String name = imr.name().stringValue();
                    if ("getOffers".equals(name) || "needsToRestock".equals(name) || "shouldRestock".equals(name)) {
                        callsForbidden = true;
                    } else if ("com/marrow/mc264/AbstractVillagerOffersAccess".equals(owner)
                        && "marrow$getRawOffers".equals(name)) {
                        callsRawOffers = true;
                    } else if ("com/marrow/bridge/MarrowVillagerAccess".equals(owner)
                        && "marrow$getNumberOfRestocksToday".equals(name)) {
                        callsRestocksToday = true;
                    } else if ("com/marrow/bridge/MarrowVillagerAccess".equals(owner)
                        && "marrow$getLastRestockGameTime".equals(name)) {
                        callsLastRestock = true;
                    } else if ("net/minecraft/core/Registry".equals(owner) && "getResourceKey".equals(name)) {
                        callsGetResourceKey = true;
                    }
                }
            }
            check(!callsForbidden, "Mc264EntityInspect never invokes getOffers/needsToRestock/shouldRestock");
            check(callsRawOffers, "Mc264EntityInspect reads AbstractVillagerOffersAccess.marrow$getRawOffers");
            check(callsRestocksToday, "Mc264EntityInspect reads MarrowVillagerAccess.marrow$getNumberOfRestocksToday");
            check(callsLastRestock, "Mc264EntityInspect reads MarrowVillagerAccess.marrow$getLastRestockGameTime");
            check(callsGetUses, "Mc264EntityInspect reads MerchantOffer.getUses");
            check(callsGetGameTime, "Mc264EntityInspect reads Level/ServerLevel.getGameTime");
            check(callsGetResourceKey, "Mc264EntityInspect uses Registry.getResourceKey (not DefaultedRegistry.getKey)");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/AbstractVillagerOffersAccess.class")) {
            check(in != null, "AbstractVillagerOffersAccess.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    usesClient = true;
                }
            }
            check(!usesClient, "AbstractVillagerOffersAccess has zero net.minecraft.client refs");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading AbstractVillagerOffersAccess.class", ex);
        }
    }

    private static void verifyEntityInspectDropTimerBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present for drop timer check");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean readsEggTime = false;
            boolean readsSniffCooldown = false;
            boolean callsScuteTime = false;
            boolean callsHasMemory = false;
            boolean callsTimeUntilExpiry = false;
            boolean callsBrainWrite = false;
            boolean usesReflect = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("java/lang/reflect/")) {
                    usesReflect = true;
                } else if (pe instanceof java.lang.classfile.constantpool.FieldRefEntry fr) {
                    String owner = fr.owner().asInternalName();
                    String name = fr.name().stringValue();
                    if ("net/minecraft/world/entity/animal/chicken/Chicken".equals(owner) && "eggTime".equals(name)) {
                        readsEggTime = true;
                    } else if ("net/minecraft/world/entity/ai/memory/MemoryModuleType".equals(owner)
                        && "SNIFF_COOLDOWN".equals(name)) {
                        readsSniffCooldown = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    if ("net/minecraft/world/entity/ai/Brain".equals(owner)) {
                        if ("hasMemoryValue".equals(name)) {
                            callsHasMemory = true;
                        } else if ("getTimeUntilExpiry".equals(name)) {
                            callsTimeUntilExpiry = true;
                        } else if ("setMemory".equals(name) || "setMemoryWithExpiry".equals(name)
                            || "eraseMemory".equals(name) || "tick".equals(name)) {
                            callsBrainWrite = true;
                        }
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/bridge/MarrowArmadilloAccess".equals(imr.owner().asInternalName())
                        && "marrow$getScuteTime".equals(imr.name().stringValue())) {
                        callsScuteTime = true;
                    }
                }
            }
            check(!usesReflect, "Mc264EntityInspect has zero java.lang.reflect refs");
            check(readsEggTime, "Mc264EntityInspect reads Chicken.eggTime directly");
            check(callsScuteTime, "Mc264EntityInspect reads MarrowArmadilloAccess.marrow$getScuteTime");
            check(readsSniffCooldown, "Mc264EntityInspect references MemoryModuleType.SNIFF_COOLDOWN");
            check(callsHasMemory, "Mc264EntityInspect guards SNIFF_COOLDOWN with Brain.hasMemoryValue");
            check(callsTimeUntilExpiry, "Mc264EntityInspect reads Brain.getTimeUntilExpiry");
            check(!callsBrainWrite, "Mc264EntityInspect never mutates or ticks Brain");
            // Ensure encodeEntityDropTimer emits no L2I narrowing or PUTFIELD writes.
            var enc = cm.methods().stream()
                .filter(m -> "encodeEntityDropTimer".equals(m.methodName().stringValue()))
                .findFirst().orElseThrow();
            boolean narrowsOrWrites = enc.code().orElseThrow().elementStream().anyMatch(ce ->
                (ce instanceof java.lang.classfile.Instruction ins
                    && ins.opcode() == java.lang.classfile.Opcode.L2I)
                || (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && (fi.opcode() == java.lang.classfile.Opcode.PUTFIELD
                        || fi.opcode() == java.lang.classfile.Opcode.PUTSTATIC)));
            check(!narrowsOrWrites, "encodeEntityDropTimer never narrows long to int or writes fields");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
    }

    private static void verifyDisplayAndFallingBlockBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityInspect.class")) {
            check(in != null, "Mc264EntityInspect.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            boolean callsBlockDisplayAcc = false;
            boolean callsFallingGetState = false;
            boolean callsBlockGetId = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    usesClient = true;
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    String desc = mr.type().stringValue();
                    if ("net/minecraft/world/entity/item/FallingBlockEntity".equals(owner)
                        && "getBlockState".equals(name)
                        && "()Lnet/minecraft/world/level/block/state/BlockState;".equals(desc)) {
                        callsFallingGetState = true;
                    } else if ("net/minecraft/world/level/block/Block".equals(owner)
                        && "getId".equals(name)
                        && "(Lnet/minecraft/world/level/block/state/BlockState;)I".equals(desc)) {
                        callsBlockGetId = true;
                    }
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/mc264/BlockDisplayAccess".equals(imr.owner().asInternalName())
                        && "marrow$getBlockState".equals(imr.name().stringValue())
                        && "()Lnet/minecraft/world/level/block/state/BlockState;".equals(imr.type().stringValue())) {
                        callsBlockDisplayAcc = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityInspect has zero net.minecraft.client refs (#1162)");
            check(callsBlockDisplayAcc, "Mc264EntityInspect invokes BlockDisplayAccess.marrow$getBlockState");
            check(callsFallingGetState, "Mc264EntityInspect invokes FallingBlockEntity.getBlockState");
            check(callsBlockGetId, "Mc264EntityInspect invokes Block.getId(BlockState)I");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityInspect.class", ex);
        }
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityExtras$Tracker.class")) {
            check(in != null, "Mc264EntityExtras$Tracker.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesClient = false;
            boolean usesReflect = false;
            boolean callsItemDisplayAcc = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String cn = ce.asInternalName();
                    if (cn.startsWith("net/minecraft/client/")) usesClient = true;
                    if (cn.startsWith("java/lang/reflect/")) usesReflect = true;
                } else if (pe instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry imr) {
                    if ("com/marrow/mc264/ItemDisplayAccess".equals(imr.owner().asInternalName())
                        && "marrow$getItemStack".equals(imr.name().stringValue())
                        && "()Lnet/minecraft/world/item/ItemStack;".equals(imr.type().stringValue())) {
                        callsItemDisplayAcc = true;
                    }
                }
            }
            check(!usesClient, "Mc264EntityExtras$Tracker has zero net.minecraft.client refs");
            check(!usesReflect, "Mc264EntityExtras$Tracker has zero java.lang.reflect refs");
            check(callsItemDisplayAcc, "Mc264EntityExtras$Tracker invokes ItemDisplayAccess.marrow$getItemStack");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264EntityExtras$Tracker.class", ex);
        }
        for (String res : new String[] {
            "/com/marrow/mc264/ItemDisplayAccess.class",
            "/com/marrow/mc264/BlockDisplayAccess.class",
        }) {
            try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream(res)) {
                check(in != null, res + " present");
                ClassModel cm = ClassFile.of().parse(in.readAllBytes());
                boolean usesClient = false;
                for (var pe : cm.constantPool()) {
                    if (pe instanceof ClassEntry ce && ce.asInternalName().startsWith("net/minecraft/client/")) {
                        usesClient = true;
                    }
                }
                check(!usesClient, res + " has zero net.minecraft.client refs");
            } catch (java.io.IOException ex) {
                throw new AssertionError("failed reading " + res, ex);
            }
        }
    }

    private static void verifyExplosionAnimalOpsBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264ExplosionAnimalOps.class")) {
            check(in != null, "Mc264ExplosionAnimalOps.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean usesReflectOrClient = false;
            boolean callsSetAge = false;
            boolean callsCanBeABaby = false;
            boolean callsResetLove = false;
            boolean callsPlayAmbient = false;
            boolean callsStopping = false;
            boolean callsInChunkGen = false;
            boolean callsSetLastDamageSource = false;
            boolean callsCheckMemory = false;
            boolean callsSetMemoryWithExpiry = false;
            boolean callsForbiddenHurtOrAggro = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String n = ce.asInternalName();
                    if (n.startsWith("java/lang/reflect/") || n.startsWith("net/minecraft/client/")) {
                        usesReflectOrClient = true;
                    }
                } else if (pe instanceof MethodRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    String name = mr.name().stringValue();
                    String desc = mr.type().stringValue();
                    if ("net/minecraft/world/entity/AgeableMob".equals(owner) && "setAge".equals(name) && "(I)V".equals(desc)) {
                        callsSetAge = true;
                    } else if ("net/minecraft/world/entity/AgeableMob".equals(owner) && "canBeABaby".equals(name) && "()Z".equals(desc)) {
                        callsCanBeABaby = true;
                    } else if ("net/minecraft/world/entity/animal/Animal".equals(owner) && "resetLove".equals(name) && "()V".equals(desc)) {
                        callsResetLove = true;
                    } else if ("net/minecraft/world/entity/Mob".equals(owner) && "playAmbientSound".equals(name) && "()V".equals(desc)) {
                        callsPlayAmbient = true;
                    } else if ("com/marrow/mc264/Mc264Adapter".equals(owner) && "isServerStoppingOrStopped".equals(name) && "()Z".equals(desc)) {
                        callsStopping = true;
                    } else if ("com/marrow/mc264/Mc264StagedChunkGen".equals(owner) && "isInChunkGen".equals(name) && "(Lcom/marrow/mc264/Mc264Adapter;)Z".equals(desc)) {
                        callsInChunkGen = true;
                    } else if (("net/minecraft/world/entity/PathfinderMob".equals(owner)
                            || "net/minecraft/world/entity/LivingEntity".equals(owner))
                        && "setLastDamageSource".equals(name)
                        && "(Lnet/minecraft/world/damagesource/DamageSource;)V".equals(desc)) {
                        callsSetLastDamageSource = true;
                    } else if ("net/minecraft/world/entity/ai/Brain".equals(owner) && "checkMemory".equals(name)) {
                        callsCheckMemory = true;
                    } else if ("net/minecraft/world/entity/ai/Brain".equals(owner) && "setMemoryWithExpiry".equals(name)) {
                        callsSetMemoryWithExpiry = true;
                    } else if ("setLastHurtByMob".equals(name) || "hurtServer".equals(name)
                        || "playHurtSound".equals(name) || "knockback".equals(name)
                        || "thunderHit".equals(name)) {
                        callsForbiddenHurtOrAggro = true;
                    }
                }
            }
            check(!usesReflectOrClient, "Mc264ExplosionAnimalOps has zero reflection and zero client refs");
            check(callsSetAge, "Mc264ExplosionAnimalOps invokes AgeableMob.setAge(I)V directly");
            check(callsCanBeABaby, "Mc264ExplosionAnimalOps invokes AgeableMob.canBeABaby()Z directly");
            check(callsResetLove, "Mc264ExplosionAnimalOps invokes Animal.resetLove()V directly");
            check(callsPlayAmbient, "Mc264ExplosionAnimalOps invokes Mob.playAmbientSound()V directly");
            check(callsStopping, "Mc264ExplosionAnimalOps checks isServerStoppingOrStopped()");
            check(callsInChunkGen, "Mc264ExplosionAnimalOps checks Mc264StagedChunkGen.isInChunkGen");
            check(callsSetLastDamageSource, "Mc264ExplosionAnimalOps invokes setLastDamageSource directly");
            check(callsCheckMemory, "Mc264ExplosionAnimalOps invokes Brain.checkMemory directly");
            check(callsSetMemoryWithExpiry, "Mc264ExplosionAnimalOps invokes Brain.setMemoryWithExpiry directly");
            check(!callsForbiddenHurtOrAggro, "Mc264ExplosionAnimalOps never calls setLastHurtByMob/hurtServer/playHurtSound/knockback/thunderHit");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264ExplosionAnimalOps.class", ex);
        }
    }

    private static String readTagJson(String path) throws java.io.IOException {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream(path)) {
            check(in != null, "missing vanilla tag " + path);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void verifyPanicDamageTypeTags() {
        try {
            String causes = readTagJson("/data/minecraft/tags/damage_type/panic_causes.json");
            String env = readTagJson("/data/minecraft/tags/damage_type/panic_environmental_causes.json");
            String playerAtk = readTagJson("/data/minecraft/tags/damage_type/is_player_attack.json");
            String isFire = readTagJson("/data/minecraft/tags/damage_type/is_fire.json");
            check(causes.contains("\"#minecraft:panic_environmental_causes\""), "panic_causes includes panic_environmental_causes");
            check(causes.contains("\"minecraft:mob_attack\""), "panic_causes includes mob_attack");
            check(causes.contains("\"#minecraft:is_player_attack\""), "panic_causes includes is_player_attack");
            check(playerAtk.contains("\"minecraft:player_attack\""), "is_player_attack includes player_attack");
            check(env.contains("\"minecraft:lightning_bolt\""), "panic_environmental_causes includes lightning_bolt");
            check(!isFire.contains("\"minecraft:lightning_bolt\""), "lightning_bolt is not in is_fire");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading vanilla panic damage_type tags", ex);
        }
    }

    private static void verifyVillagerPoiBytecode() {
        try (InputStream in = Mc264PillarOPr4Test.class.getResourceAsStream("/com/marrow/mc264/Mc264VillagerPoi.class")) {
            check(in != null, "Mc264VillagerPoi.class present");
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            boolean foundFilter = false;
            String wantDesc = "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/entity/npc/villager/Villager;)Lnet/minecraft/resources/ResourceKey;";
            for (MethodModel mm : cm.methods()) {
                if ("filterHeroGiftLootTable".equals(mm.methodName().stringValue())
                    && wantDesc.equals(mm.methodType().stringValue())) {
                    int flags = mm.flags().flagsMask();
                    foundFilter = (flags & (ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC))
                        == (ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                }
            }
            check(foundFilter, "Mc264VillagerPoi.filterHeroGiftLootTable public static descriptor");
            boolean usesReflect = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof ClassEntry ce) {
                    String n = ce.asInternalName();
                    if (n.startsWith("java/lang/reflect/") || n.startsWith("net/minecraft/client/")) {
                        usesReflect = true;
                    }
                }
            }
            check(!usesReflect, "Mc264VillagerPoi has zero reflection and zero client refs");
        } catch (java.io.IOException ex) {
            throw new AssertionError("failed reading Mc264VillagerPoi.class", ex);
        }
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264PillarOPr4Test.class.getClassLoader();
        return cl.getResource("io/netty/handler/codec/DecoderException.class") != null
            && cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Identifier.<clinit>}. */
    private static final class HeroGiftRuntimeChecks {
        static void run() {
            Mc264VillagerPoi.resetHeroGiftsForTest();
            try {
                ResourceKey<VillagerProfession> indKey = ResourceKey.create(
                    Registries.VILLAGER_PROFESSION, Identifier.parse("modern_industrialization:industrialist"));
                ResourceKey<VillagerProfession> otherKey = ResourceKey.create(
                    Registries.VILLAGER_PROFESSION, Identifier.parse("aa:engineer"));
                String giftStr = "modern_industrialization:gameplay/hero_of_the_village/industrialist_gift";
                ResourceKey<LootTable> expectedGift = ResourceKey.create(
                    Registries.LOOT_TABLE, Identifier.parse(giftStr));

                HostDiagRing diag = new HostDiagRing(32, 0L);
                check(!Mc264VillagerPoi.registerHeroGift(indKey, "modern_industrialization:industrialist", "mi:BadUpper", diag),
                    "reject uppercase gift ID");
                check(!Mc264VillagerPoi.registerHeroGift(indKey, "modern_industrialization:industrialist", "mi:bad space", diag),
                    "reject space in gift ID");
                checkEq(2, diag.snapshot().stream().filter(e -> "MVPR_GIFT".equals(e.code())).count(),
                    "MVPR_GIFT warnings for invalid Identifier chars");
                check(!Mc264VillagerPoi.hasCustomHeroGifts(), "no custom gifts registered after invalid IDs");

                check(Mc264VillagerPoi.registerHeroGift(indKey, "modern_industrialization:industrialist", giftStr, diag),
                    "register valid hero gift");
                check(Mc264VillagerPoi.hasCustomHeroGifts(), "hasCustomHeroGifts true");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, false, indKey)
                        .equals(expectedGift),
                    "adult custom profession resolves registered gift");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.BABY_VILLAGER_GIFT, true, indKey)
                        == BuiltInLootTables.BABY_VILLAGER_GIFT,
                    "baby villager keeps BABY_VILLAGER_GIFT");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, false, otherKey)
                        == BuiltInLootTables.UNEMPLOYED_GIFT,
                    "unregistered profession keeps UNEMPLOYED_GIFT");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.ARMORER_GIFT, false, VillagerProfession.ARMORER)
                        == BuiltInLootTables.ARMORER_GIFT,
                    "vanilla profession keeps ARMORER_GIFT");
                check(Mc264VillagerPoi.resolveHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, false, null)
                        == BuiltInLootTables.UNEMPLOYED_GIFT,
                    "null profession key keeps orig");
                check(Mc264VillagerPoi.filterHeroGiftLootTable(BuiltInLootTables.UNEMPLOYED_GIFT, null)
                        == BuiltInLootTables.UNEMPLOYED_GIFT,
                    "null villager keeps orig when gifts active");
            } finally {
                Mc264VillagerPoi.resetHeroGiftsForTest();
            }
            check(!Mc264VillagerPoi.hasCustomHeroGifts(), "reset clears custom gifts");
        }
    }
}