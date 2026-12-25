package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Unit tests for Pillar P PR 4 ({@code GAP-IF-03..08}): sync-op constants, {@code MBLX}
 * {@code flags_hi} bits ({@code MBLX_HI_STICKY_SLIME}, {@code MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL}),
 * {@code MBX2} {@code friction} ({@code MBX2_HAS_FRICTION} at offset {@code +36}) decoding and
 * fail-closed validation, destroy-stage normalization, and sync-call argument/null-server guards.
 */
public final class Mc264PillarPPr4Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        testConstants();
        testMbx2Friction();
        testMblxFlagsHi();
        testDestroyStageAndGuards();
        try {
            for (int c = 0; c <= CombatEntityCodec.MOB_CAT_MAX; c++) {
                check(Mc264IndustryOps.resolveMobCategory(c) != null, "mob cat " + c);
            }
            check(Mc264IndustryOps.resolveMobCategory(8) == null, "mob cat 8 null");
        } catch (NoClassDefFoundError | ExceptionInInitializerError ex) {
            System.out.println("[Mc264PillarPPr4Test] NOTE: skipped MobCategory.<clinit> (compile-only CP)");
        }
        System.out.println("[Mc264PillarPPr4Test] PASS (" + checks + " checks)");
    }

    private static void testConstants() {
        checkEq(518, CombatEntityCodec.SYNC_OP_ENTITY_XP_REWARD, "518");
        checkEq(519, CombatEntityCodec.SYNC_OP_MATCH_BREWING, "519");
        checkEq(520, CombatEntityCodec.SYNC_OP_ITEM_POTION_EFFECTS, "520");
        checkEq(521, CombatEntityCodec.SYNC_OP_BIOME_MOBS_AT, "521");
        checkEq(522, CombatEntityCodec.SYNC_OP_ITEM_FIREWORKS_INFO, "522");
        checkEq(523, CombatEntityCodec.SYNC_OP_ENTITY_SHEAR, "523");
        checkEq(524, CombatEntityCodec.SYNC_OP_ROLL_LOOT_TABLE, "524");
        checkEq(525, CombatEntityCodec.SYNC_OP_ENCHANT_ITEM_RANDOM, "525");
        checkEq(526, CombatEntityCodec.SYNC_OP_SET_BLOCK_DESTROY_PROGRESS, "526");
        checkEq(527, CombatEntityCodec.SYNC_OP_PLAYER_SPIN_ATTACK, "527");
        for (int op = 518; op <= 527; op++) {
            check(CombatEntityCodec.isCombatEntitySyncOp(op), "op " + op + " in range");
        }
        checkEq(1 << 17, ServerEventCodec.ED_FLAG_SHEARABLE, "reuses ED_FLAG_SHEARABLE");
        checkEq(1 << 1, McntDefs.MBLX_HI_STICKY_SLIME, "MBLX_HI_STICKY_SLIME");
        checkEq(1 << 2, McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL, "MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL");
        checkEq(7, McntDefs.MBLX_FLAGS_HI_MASK, "MBLX_FLAGS_HI_MASK");
        checkEq(1 << 6, McntExtDir.MBX2_HAS_FRICTION, "MBX2_HAS_FRICTION");
        checkEq(0x7F, McntExtDir.MBX2_FLAGS_MASK, "MBX2_FLAGS_MASK");
        checkEq(3, CombatEntityCodec.LOOT_SET_MAX, "LOOT_SET_MAX");
        checkEq(1, CombatEntityCodec.LOOT_ROLL_AS_PLAYER, "LOOT_ROLL_AS_PLAYER");
        checkEq(16, CombatEntityCodec.MOB_SPAWN_ENTRY_BYTES, "MOB_SPAWN_ENTRY_BYTES");
        checkEq(12, CombatEntityCodec.FIREWORKS_INFO_BYTES, "FIREWORKS_INFO_BYTES");
    }

    private static byte[] buildMbx2Mcnt(int flags, int rawFrictionBits) {
        int mbx2Off = (ItemDef88.MCNT_HEADER_AND_DIR_BYTES + 7) & ~7;
        int mbx2Len = 16 + McntExtDir.STRIDE_BLOCK_EXT2;
        int mextOff = (mbx2Off + mbx2Len + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbx2Off, McntExtDir.MBX2_MAGIC);
        bb.putInt(mbx2Off + 4, 1);
        bb.putInt(mbx2Off + 8, McntExtDir.STRIDE_BLOCK_EXT2);
        bb.putInt(mbx2Off + 12, McntExtDir.MBX2_VERSION);
        bb.putLong(mbx2Off + 16, Xxh64.hash("industrialforegoing:pink_slime_block"));
        bb.putInt(mbx2Off + 24, flags);
        bb.putInt(mbx2Off + 52, rawFrictionBits);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        int eo = mextOff + McntExtDir.MEXT_HEADER_BYTES;
        bb.putInt(eo, McntExtDir.MBX2_MAGIC);
        bb.putInt(eo + 4, mbx2Off);
        bb.putInt(eo + 8, mbx2Len);
        bb.putShort(eo + 12, (short) 1);
        return raw;
    }

    private static void expectMbx2Reject(byte[] raw, String label) {
        boolean threw = false;
        try {
            McntExtDir.parse(raw);
        } catch (IllegalArgumentException ex) {
            threw = true;
        }
        check(threw, "MBX2 rejects " + label);
    }

    private static void testMbx2Friction() {
        McntExtDir.Parsed ok = McntExtDir.parse(
            buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(0.8f)));
        checkEq(1, ok.blockExt2().length, "MBX2 len 1");
        check(ok.blockExt2()[0].hasFriction(), "hasFriction true");
        check(ok.blockExt2()[0].friction() == 0.8f, "friction == 0.8f");

        McntExtDir.Parsed def = McntExtDir.parse(buildMbx2Mcnt(0, 0));
        check(!def.blockExt2()[0].hasFriction() && def.blockExt2()[0].friction() == 0.0f, "no friction default");

        expectMbx2Reject(buildMbx2Mcnt(0, Float.floatToRawIntBits(0.8f)), "non-zero +36 without flag");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, 0), "friction 0.0 with flag");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(-0.5f)), "negative friction");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(1.2f)), "friction > 1.0");
        expectMbx2Reject(buildMbx2Mcnt(McntExtDir.MBX2_HAS_FRICTION, Float.floatToRawIntBits(Float.NaN)), "NaN friction");
    }

    private static void testMblxFlagsHi() {
        McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
            0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "",
            McntDefs.MBLX_HI_STICKY_SLIME | McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL);
        check(!ex.isNone(), "flags_hi non-empty");
        check(ex.hasFlagHi(McntDefs.MBLX_HI_STICKY_SLIME), "has sticky slime");
        check(ex.hasFlagHi(McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL), "has sustain fungus");
    }

    private static void testDestroyStageAndGuards() {
        checkEq(-1, Mc264IndustryOps.normalizeDestroyStage(-5), "stage -5 -> -1");
        checkEq(0, Mc264IndustryOps.normalizeDestroyStage(0), "stage 0");
        checkEq(9, Mc264IndustryOps.normalizeDestroyStage(9), "stage 9");
        checkEq(-1, Mc264IndustryOps.normalizeDestroyStage(10), "stage 10 -> -1");

        byte[] out = new byte[32];
        checkEq(4, Mc264IndustryOps.syncEntityXpReward(null, null, new byte[12], 12, out, 32), "xp null");
        checkEq(-1, PlayerOpsCodec.le32(out, 0), "xp -1");
        checkEq(16, Mc264IndustryOps.syncMatchBrewing(null, null, new byte[36], 36, out, 32), "brew null");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "brew empty");
        checkEq(4, Mc264IndustryOps.syncItemPotionEffects(null, new byte[16], 16, out, 32), "pot null");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "pot 0");
        checkEq(4, Mc264IndustryOps.syncBiomeMobsAt(null, null, new byte[24], 24, out, 32), "mobs null");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "mobs 0");
        checkEq(12, Mc264IndustryOps.syncItemFireworksInfo(null, new byte[12], 12, out, 32), "fw null");
        checkEq(0, out[0], "fw absent");
        checkEq(4, Mc264IndustryOps.syncEntityShear(null, null, new byte[28], 28, out, 32), "shear null");
        checkEq(-1, PlayerOpsCodec.le32(out, 0), "shear -1");
        checkEq(4, Mc264IndustryOps.syncRollLootTable(null, null, new byte[72], 72, out, 32), "loot null");
        checkEq(0, PlayerOpsCodec.le32(out, 0), "loot 0");
        checkEq(16, Mc264IndustryOps.syncEnchantItemRandom(null, null, new byte[40], 40, out, 32), "ench null");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "ench empty");
        checkEq(1, Mc264IndustryOps.syncSetBlockDestroyProgress(null, null, new byte[24], 24, out, 32), "prog null");
        checkEq(0, out[0], "prog false");
        checkEq(1, Mc264IndustryOps.syncPlayerSpinAttack(null, new byte[12], 12, out, 32), "spin null");
        checkEq(0, out[0], "spin false");
        check(!Mc264IndustryOps.onServerLevelAddFreshEntity(null), "capture fast-path false");
        check(!Mc264IndustryOps.filterPistonIsSticky(false, null), "sticky fast-path false");
        check(Mc264IndustryOps.filterPistonCanStick(true, null, null), "canStick fast-path true");
        check(!Mc264IndustryOps.isValidFungusBase(null, null), "fungus null false");
    }
}