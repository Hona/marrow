package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Compile-classpath unit tests for Pillar O PR 1: {@code IMITATE_*} flags, {@code MBLX_*} flags,
 * {@code ED_FLAG_PISTON_IGNORE}, {@code MEXT}/{@code MBTN} parsing, {@link Mc264CollisionPolicy}
 * (tables, null-entity verdict, blast resistance, {@code MBS1} S2C round-trip, slot clear, reset),
 * and {@link Mc264MimicModels} batched per-position block tints.
 */
public final class Mc264PillarOPr1Test {
    private static int checks;

    private Mc264PillarOPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarOPr1Test] " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static void testConstantsAndChannel() {
        checkEq(1 << 2, Mc264BlockExtras.IMITATE_SHAPE, "IMITATE_SHAPE");
        checkEq(1 << 3, Mc264BlockExtras.IMITATE_COLLISION_SHAPE, "IMITATE_COLLISION_SHAPE");
        checkEq(1 << 4, Mc264BlockExtras.IMITATE_EMPTY_OUTLINE, "IMITATE_EMPTY_OUTLINE");
        checkEq(1 << 5, Mc264BlockExtras.IMITATE_EXPLOSION_RESISTANCE, "IMITATE_EXPLOSION_RESISTANCE");
        checkEq(1 << 6, Mc264BlockExtras.IMITATE_REDSTONE, "IMITATE_REDSTONE");
        checkEq(1 << 7, Mc264BlockExtras.IMITATE_CLONE_GHOST_SUFFIX, "IMITATE_CLONE_GHOST_SUFFIX");
        checkEq(0xFF, Mc264BlockExtras.IMITATE_FLAGS_MASK, "IMITATE_FLAGS_MASK");

        checkEq(1 << 19, McntDefs.MBLX_SKIP_SAME_NEIGHBOR, "MBLX_SKIP_SAME_NEIGHBOR");
        checkEq(1 << 20, McntDefs.MBLX_EMPTY_OCCLUSION, "MBLX_EMPTY_OCCLUSION");
        checkEq(1 << 21, McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, "MBLX_LIGHT_DAMPEN_WHEN_ACTIVE");
        checkEq(1 << 22, McntDefs.MBLX_FORCE_SOLID_ON, "MBLX_FORCE_SOLID_ON");
        checkEq(1 << 23, McntDefs.MBLX_NO_LOOT_TABLE, "MBLX_NO_LOOT_TABLE");
        checkEq(1 << 24, McntDefs.MBLX_LIGHT_FROM_PROP, "MBLX_LIGHT_FROM_PROP");
        checkEq(1 << 25, McntDefs.MBLX_SIGNAL_SOURCE_PROP, "MBLX_SIGNAL_SOURCE_PROP");
        checkEq(1 << 26, McntDefs.MBLX_NO_MOB_SPAWN, "MBLX_NO_MOB_SPAWN");
        checkEq((1 << 27) - 1, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");

        checkEq(1 << 14, ServerEventCodec.ED_FLAG_PISTON_IGNORE, "ED_FLAG_PISTON_IGNORE");
        check(McntDefs.DEFAULT_CHANNELS.contains(HostCallCodec.CHANNEL_BLOCK_SYNC), "marrow:block_sync in DEFAULT_CHANNELS");
        check(HostCallCodec.isReservedChannel("marrow:block_sync"), "marrow:block_sync reserved");
        check(HostCallCodec.isReservedChannelHash(HostCallCodec.CHANNEL_BLOCK_SYNC_HASH), "marrow:block_sync hash reserved");
        check(!HostCallCodec.isReservedChannel("marrow:raw"), "marrow:raw not reserved by HostCallCodec");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_BLOCK_TINT_BATCH), "421 is client sync op");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_COLLISION_POLICY), "130 is host call op");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_POLICY_CLEAR_SLOT), "133 is host call op");
    }

    private static void testMbtnParse() {
        int hdrEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbtnOff = (hdrEnd + 7) & ~7;
        int mbtnLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_TINT;
        int mextOff = (mbtnOff + mbtnLen + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        long h = Xxh64.hash("mysticalagriculture:inferium_farmland");
        bb.putInt(mbtnOff, McntExtDir.MBTN_MAGIC);
        bb.putInt(mbtnOff + 4, 2);
        bb.putInt(mbtnOff + 8, McntExtDir.STRIDE_BLOCK_TINT);
        bb.putInt(mbtnOff + 12, McntExtDir.MBTN_VERSION);
        bb.putLong(mbtnOff + 16, h);
        bb.put(mbtnOff + 24, (byte) 0);
        bb.put(mbtnOff + 25, (byte) McntExtDir.BLOCK_TINT_CONSTANT);
        bb.putShort(mbtnOff + 26, (short) 0);
        bb.putInt(mbtnOff + 28, 0xFF748E00);
        bb.putLong(mbtnOff + 32, h);
        bb.put(mbtnOff + 40, (byte) 2);
        bb.put(mbtnOff + 41, (byte) McntExtDir.BLOCK_TINT_GRASS);
        bb.putShort(mbtnOff + 42, (short) 0);
        bb.putInt(mbtnOff + 44, 0);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBTN_MAGIC);
        bb.putInt(mextOff + 20, mbtnOff);
        bb.putInt(mextOff + 24, mbtnLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBTN_VERSION);
        bb.putShort(mextOff + 30, (short) 0);

        McntExtDir.Parsed p = McntExtDir.parse(raw);
        checkEq(2, p.blockTints().length, "MBTN count");
        checkEq(h, p.blockTints()[0].blockHash(), "MBTN[0] hash");
        checkEq(0xFF748E00, p.blockTints()[0].tintArgb(), "MBTN[0] argb");
        checkEq(2, p.blockTints()[1].tintIndex(), "MBTN[1] idx");
        checkEq(McntExtDir.BLOCK_TINT_GRASS, p.blockTints()[1].tintKind(), "MBTN[1] kind");

        // Non-zero argb on biome tint rejected.
        bb.putInt(mbtnOff + 44, 1);
        boolean rejected = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MBTN rejects non-zero argb on biome tint");

        // Duplicate (hash, tint_index) rejected.
        bb.putInt(mbtnOff + 44, 0);
        bb.put(mbtnOff + 40, (byte) 0);
        rejected = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MBTN rejects duplicate (hash, tint_index)");
    }

    private static void testCollisionPolicyAndMbs1() {
        Mc264CollisionPolicy.reset();
        try {
            Mc264CollisionPolicy.Rule[] rules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_HOSTILE, true, 0L, 0L),
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_PLAYER, false, 0L, 0L),
            };
            check(!Mc264CollisionPolicy.setPolicyServer(1, 0, 0, rules), "reject policyId=0");
            check(!Mc264CollisionPolicy.setPolicyServer(1, 1, 0x80, rules), "reject bad flags");
            check(Mc264CollisionPolicy.setPolicyServer(1, 7,
                HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT, rules), "set policy");
            Mc264CollisionPolicy.Policy pol = new Mc264CollisionPolicy.Policy(
                1, 7, HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT, rules);
            check(Mc264CollisionPolicy.evaluatePolicy(pol, null) == Mc264CollisionPolicy.Verdict.SOLID_INSET,
                "null entity default solid + inset");
            Mc264CollisionPolicy.Policy passPol = new Mc264CollisionPolicy.Policy(1, 8, 0, rules);
            check(Mc264CollisionPolicy.evaluatePolicy(passPol, null) == Mc264CollisionPolicy.Verdict.PASS,
                "null entity default pass");

            long p1 = Mc264CollisionPolicy.packPos(10, 64, -5);
            long p2 = Mc264CollisionPolicy.packPos(11, 64, -5);
            checkEq(0, Mc264CollisionPolicy.setBlockPoliciesServer(2, 0, 7, new long[] { p1 }).length,
                "slot 2 cannot bind slot 1's policy");
            checkEq(2, Mc264CollisionPolicy.setBlockPoliciesServer(1, 0, 7, new long[] { p1, p2 }).length,
                "bind 2 blocks");
            checkEq(0, Mc264CollisionPolicy.setBlockPoliciesServer(2, 0, 0, new long[] { p1 }).length,
                "slot 2 cannot clear slot 1's binding");
            checkEq(2, Mc264CollisionPolicy.serverBlockPolicyCount(), "2 server bindings");

            // Blast resistance + clamping + NO_ENTITY_DESTROY.
            check(!Mc264CollisionPolicy.setBlastResistanceServer(1, 0, 10, 64, -5, Float.NaN, 0), "reject NaN");
            check(!Mc264CollisionPolicy.setBlastResistanceServer(1, 0, 10, 64, -5, 100.0f, 0x2), "reject bad blast flag");
            check(Mc264CollisionPolicy.setBlastResistanceServer(1, 0, 10, 64, -5, 9_000_000.0f,
                HostCallCodec.BLAST_FLAG_NO_ENTITY_DESTROY), "set blast res");
            check(Mc264CollisionPolicy.lookupBlastResistance(0, p1) == HostCallCodec.BLAST_RESISTANCE_MAX, "clamped to bedrock");
            check(Mc264CollisionPolicy.isEntityDestroyBlocked(0, p1), "entity destroy blocked");
            check(!Mc264CollisionPolicy.isEntityDestroyBlocked(0, p2), "other pos not blocked");

            // MBS1 S2C round-trip into remote client maps (separate from server maps).
            byte[] polFrame = Mc264CollisionPolicy.encodePolicySet(1, 7, HostCallCodec.COLL_POLICY_INSET_CONTACT, rules);
            byte[] blkFrame = Mc264CollisionPolicy.encodeBlockPolicySet(1, 0, 7, new long[] { p1, p2 }, 0, 2);
            check(Mc264CollisionPolicy.onClientPayload(null, polFrame), "decode MBS1_POLICY_SET");
            check(Mc264CollisionPolicy.onClientPayload(null, blkFrame), "decode MBS1_BLOCK_POLICY_SET");
            checkEq(1, Mc264CollisionPolicy.remotePolicyCount(), "1 remote policy");
            checkEq(2, Mc264CollisionPolicy.remoteBlockPolicyCount(), "2 remote bindings");
            // Corrupt magic rejected.
            polFrame[0] ^= 1;
            check(!Mc264CollisionPolicy.onClientPayload(null, polFrame), "reject corrupt MBS1");
            // Remote clear-slot clears remote only.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(1)), "decode MBS1_CLEAR_SLOT");
            checkEq(0, Mc264CollisionPolicy.remotePolicyCount(), "remote policy cleared");
            checkEq(0, Mc264CollisionPolicy.remoteBlockPolicyCount(), "remote bindings cleared");
            checkEq(2, Mc264CollisionPolicy.serverBlockPolicyCount(), "server bindings untouched by remote clear");

            // Server clearSlot cleans policies, bindings, and blast overrides for slot 1 only.
            check(Mc264CollisionPolicy.setBlastResistanceServer(2, 0, 11, 64, -5, 50.0f, 0), "slot 2 blast");
            Mc264CollisionPolicy.clearSlot(null, 1);
            checkEq(0, Mc264CollisionPolicy.serverPolicyCount(), "slot 1 policies cleared");
            checkEq(0, Mc264CollisionPolicy.serverBlockPolicyCount(), "slot 1 bindings cleared");
            check(!Mc264CollisionPolicy.isEntityDestroyBlocked(0, p1), "slot 1 blast cleared");
            checkEq(1, Mc264CollisionPolicy.blastOverrideCount(), "slot 2 blast kept");

            // Remote IMITATE_EMPTY_OUTLINE with stateId=0 round-trip.
            byte[] imFrame = new byte[10 + 28];
            HostCallCodec.putLe32(imFrame, 0, HostCallCodec.MBS1_MAGIC);
            imFrame[4] = (byte) HostCallCodec.MBS1_VERSION;
            imFrame[6] = (byte) HostCallCodec.MBS1_IMITATE_SET;
            imFrame[8] = 1;
            HostCallCodec.putLe32(imFrame, 10, 0);
            HostCallCodec.putLe64(imFrame, 14, p1);
            HostCallCodec.putLe32(imFrame, 22, 0);
            HostCallCodec.putLe32(imFrame, 26, 0);
            HostCallCodec.putLe32(imFrame, 30, Mc264BlockExtras.IMITATE_EMPTY_OUTLINE);
            HostCallCodec.putLe32(imFrame, 34, 3);
            check(Mc264CollisionPolicy.onClientPayload(null, imFrame), "decode MBS1_IMITATE_SET empty outline");
            checkEq(1, Mc264BlockExtras.remoteImitateCount(), "1 remote imitate");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(0, Mc264BlockExtras.remoteImitateCount(), "remote imitate cleared on disconnect");
        } finally {
            Mc264BlockExtras.reset();
        }
    }

    private static void testBlockTintBatch() {
        Mc264MimicModels.reset();
        try {
            checkEq(0xFF96FFC8, Mc264MimicModels.rgbaToArgb(0x96FFC8FF), "rgbaToArgb opaque");
            checkEq(0x40FFFFFF, Mc264MimicModels.rgbaToArgb(0xFFFFFF40), "rgbaToArgb 0.25 alpha");
            checkEq(0xFF96FFC8, Mc264MimicModels.multiplyArgb(0xFFFFFFFF, 0xFF96FFC8), "multiplyArgb white identity");
            checkEq(0x40804020, Mc264MimicModels.multiplyArgb(0xFFFFFFFF, 0x40804020), "multiplyArgb alpha");

            byte[] req = new byte[16 + 2 * 12];
            HostCallCodec.putLe32(req, 0, 5); // slot
            HostCallCodec.putLe32(req, 4, 0); // dim
            HostCallCodec.putLe32(req, 8, 0x96FFC8FF); // tint_rgba
            HostCallCodec.putLe32(req, 12, 2); // count
            HostCallCodec.putLe32(req, 16, 1); HostCallCodec.putLe32(req, 20, 64); HostCallCodec.putLe32(req, 24, 2);
            HostCallCodec.putLe32(req, 28, 3); HostCallCodec.putLe32(req, 32, 64); HostCallCodec.putLe32(req, 36, 4);
            byte[] out = new byte[4];
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, req, req.length, out, out.length), "tint batch rc");
            checkEq(2, HostCallCodec.getLe32(out, 0), "tint batch applied");
            checkEq(2, Mc264MimicModels.totalTintCount(), "totalTintCount=2");
            check(Mc264MimicModels.hasAnyTints(), "hasAnyTints");

            // Slot 6 cannot clear slot 5's tint.
            byte[] clr = new byte[16 + 12];
            HostCallCodec.putLe32(clr, 0, 6);
            HostCallCodec.putLe32(clr, 4, 0);
            HostCallCodec.putLe32(clr, 8, 0);
            HostCallCodec.putLe32(clr, 12, 1);
            HostCallCodec.putLe32(clr, 16, 1); HostCallCodec.putLe32(clr, 20, 64); HostCallCodec.putLe32(clr, 24, 2);
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, clr, clr.length, out, out.length), "other slot clear rc");
            checkEq(0, HostCallCodec.getLe32(out, 0), "other slot clear 0");

            // clearTintsBySlot(5) removes both.
            checkEq(2, Mc264MimicModels.clearTintsBySlot(5), "clearTintsBySlot(5)");
            checkEq(0, Mc264MimicModels.totalTintCount(), "totalTintCount=0");
            check(!Mc264MimicModels.hasAnyTints(), "!hasAnyTints");
        } finally {
            Mc264MimicModels.reset();
        }
    }

    public static void main(String[] args) {
        testConstantsAndChannel();
        testMbtnParse();
        testCollisionPolicyAndMbs1();
        testBlockTintBatch();
        System.out.println("[Mc264PillarOPr1Test] PASS (" + checks + " checks)");
    }
}
