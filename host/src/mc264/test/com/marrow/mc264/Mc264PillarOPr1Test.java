package com.marrow.mc264;

import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.MimicCodec;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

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
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");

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
            checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "empty outline is not large collision");
            check(!Mc264BlockExtras.hasAnyLargeImitates(), "no large imitates for empty outline");
            Mc264CollisionPolicy.resetRemoteClient();
            checkEq(0, Mc264BlockExtras.remoteImitateCount(), "remote imitate cleared on disconnect");
            checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large imitate count stays 0");
        } finally {
            Mc264BlockExtras.reset();
        }
    }

    private static void testIssue910TagMatchersAndBlockTypePolicy() {
        checkEq(9, HostCallCodec.COLL_MATCH_ENTITY_TAG, "COLL_MATCH_ENTITY_TAG");
        checkEq(10, HostCallCodec.COLL_MATCH_ITEM_TAG, "COLL_MATCH_ITEM_TAG");
        checkEq(10, HostCallCodec.COLL_MATCH_MAX, "COLL_MATCH_MAX");
        checkEq(4096, HostCallCodec.COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT, "COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT");
        checkEq(171, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, "HC_SET_BLOCK_TYPE_COLLISION_POLICY");
        checkEq(9, HostCallCodec.MBS1_BLOCK_TYPE_POLICY_SET, "MBS1_BLOCK_TYPE_POLICY_SET");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY), "171 is host call op");

        long entTag = Xxh64.hash("example:can_pass_leaves");
        long itemTag = Xxh64.hash("example:seeds");
        long leavesA = Xxh64.hash("example:oak_leaves");
        long leavesB = Xxh64.hash("example:birch_leaves");

        // decodeRules accepts COLL_MATCH_ENTITY_TAG (9) and COLL_MATCH_ITEM_TAG (10) with keyHi == 0,
        // rejects keyHi != 0 and matchKind == 11.
        byte[] raw = new byte[HostCallCodec.COLL_RULE_BYTES * 2];
        raw[0] = (byte) HostCallCodec.COLL_MATCH_ENTITY_TAG;
        raw[1] = 0;
        HostCallCodec.putLe64(raw, 16, entTag);
        raw[24] = (byte) HostCallCodec.COLL_MATCH_ITEM_TAG;
        raw[25] = 0;
        HostCallCodec.putLe64(raw, 40, itemTag);
        Mc264CollisionPolicy.Rule[] dec = Mc264CollisionPolicy.decodeRules(raw, 0, 2);
        check(dec != null && dec.length == 2, "decode tag rules");
        checkEq(HostCallCodec.COLL_MATCH_ENTITY_TAG, dec[0].matchKind(), "dec[0] kind");
        checkEq(entTag, dec[0].keyLo(), "dec[0] keyLo");
        checkEq(HostCallCodec.COLL_MATCH_ITEM_TAG, dec[1].matchKind(), "dec[1] kind");
        checkEq(itemTag, dec[1].keyLo(), "dec[1] keyLo");

        HostCallCodec.putLe64(raw, 8, 1L);
        check(Mc264CollisionPolicy.decodeRules(raw, 0, 2) == null, "reject entity tag keyHi != 0");
        HostCallCodec.putLe64(raw, 8, 0L);
        HostCallCodec.putLe64(raw, 32, 1L);
        check(Mc264CollisionPolicy.decodeRules(raw, 0, 2) == null, "reject item tag keyHi != 0");
        HostCallCodec.putLe64(raw, 32, 0L);
        raw[0] = 11;
        check(Mc264CollisionPolicy.decodeRules(raw, 0, 2) == null, "reject matchKind 11");

        Mc264CollisionPolicy.reset();
        try {
            // Host-call validation without a live server.
            byte[] hcIn = new byte[16];
            byte[] hcOut = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 15, hcOut, 1),
                "HC 171 rejects short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 0),
                "HC 171 rejects small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 1),
                "HC 171 rejects zero blockHash");
            HostCallCodec.putLe32(hcIn, 0, -1);
            HostCallCodec.putLe64(hcIn, 4, leavesA);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 1),
                "HC 171 rejects neg slot");
            HostCallCodec.putLe32(hcIn, 0, 1);
            HostCallCodec.putLe32(hcIn, 12, 1);
            checkEq(1,
                Mc264CollisionPolicy.handleHostCall(null, HostCallCodec.HC_SET_BLOCK_TYPE_COLLISION_POLICY, hcIn, 16, hcOut, 1),
                "HC 171 replies 1B without server");
            checkEq(0, hcOut[0], "HC 171 returns false without server");

            // setPolicyServer rejects invalid tag rules and accepts valid ones without touching MC <clinit>.
            Mc264CollisionPolicy.Rule[] badTag = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ENTITY_TAG, false, 7L, entTag),
            };
            check(!Mc264CollisionPolicy.setPolicyServer(1, 1, 0, badTag), "setPolicyServer rejects keyHi != 0");
            Mc264CollisionPolicy.Rule[] leafRules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ENTITY_TAG, false, 0L, entTag),
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ITEM_TAG, false, 0L, itemTag),
            };
            Mc264CollisionPolicy.Rule[] solidRules = {
                new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, true, 0L, 0L),
            };
            check(Mc264CollisionPolicy.setPolicyServer(1, 1, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, leafRules), "set leaf policy");
            check(Mc264CollisionPolicy.setPolicyServer(1, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules), "set solid policy");
            check(Mc264CollisionPolicy.setPolicyServer(2, 1, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules), "set slot 2 policy");

            check(!Mc264CollisionPolicy.hasAnyBlockPolicies(), "inactive before binding");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(-1, leavesA, 1), "reject neg slot");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(1, 0L, 1), "reject zero hash");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(1, leavesA, 99), "reject unknown policy");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, leavesA, 0), "idempotent clear when unbound");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, leavesA, 1), "bind leavesA");
            check(Mc264CollisionPolicy.hasAnyBlockPolicies(), "active after block-type binding");
            checkEq(1, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "1 block-type binding");

            // Cross-slot isolation: slot 2 cannot overwrite or clear slot 1's block-type binding.
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(2, leavesA, 1), "slot 2 cannot overwrite");
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(2, leavesA, 0), "slot 2 cannot clear");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(2, leavesB, 1), "slot 2 binds leavesB");

            // Per-position takes precedence over per-block-type default.
            long p1 = Mc264CollisionPolicy.packPos(3, 70, 3);
            long p2 = Mc264CollisionPolicy.packPos(4, 70, 3);
            Mc264CollisionPolicy.Policy lp = Mc264CollisionPolicy.lookupPolicy(false, true, 0, p1, leavesA);
            check(lp != null && lp.policyId() == 1, "fallback to block-type policy 1");
            checkEq(1, Mc264CollisionPolicy.setBlockPoliciesServer(1, 0, 2, new long[] { p1 }).length, "bind pos override");
            lp = Mc264CollisionPolicy.lookupPolicy(false, true, 0, p1, leavesA);
            check(lp != null && lp.policyId() == 2, "per-position policy 2 overrides block-type");
            lp = Mc264CollisionPolicy.lookupPolicy(false, true, 0, p2, leavesA);
            check(lp != null && lp.policyId() == 1, "other pos keeps block-type policy 1");
            check(Mc264CollisionPolicy.lookupPolicy(false, false, 0, 0L, 0L) == null, "zero hash returns null");

            // Deleting policy 1 clears its block-type binding without touching policy 2 or slot 2.
            check(Mc264CollisionPolicy.setPolicyServer(1, 1, 0, new Mc264CollisionPolicy.Rule[0]), "delete policy 1");
            check(Mc264CollisionPolicy.lookupPolicy(false, true, 0, p2, leavesA) == null, "leavesA cleared on policy delete");
            checkEq(1, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "slot 2 leavesB kept");

            // Per-slot cap (4096), replace at cap, other slot independent, clearSlot releases cap.
            check(Mc264CollisionPolicy.setPolicyServer(3, 1, 0, solidRules), "slot 3 policy 1");
            check(Mc264CollisionPolicy.setPolicyServer(3, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules), "slot 3 policy 2");
            for (int i = 0; i < HostCallCodec.COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT; i++) {
                boolean ok = Mc264CollisionPolicy.setBlockTypePolicyServer(3, 1_000_000L + i, 1);
                if (!ok) check(false, "slot 3 bind " + i + " failed before cap");
            }
            check(!Mc264CollisionPolicy.setBlockTypePolicyServer(3, 2_000_000L, 1), "slot 3 blocked at 4096 cap");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(3, 1_000_000L, 2), "slot 3 replace at cap succeeds");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(2, 2_000_000L, 1), "slot 2 unaffected by slot 3 cap");
            // Deleting policy 2 frees 1 slot entry for slot 3.
            check(Mc264CollisionPolicy.setPolicyServer(3, 2, 0, new Mc264CollisionPolicy.Rule[0]), "slot 3 delete policy 2");
            check(Mc264CollisionPolicy.setBlockTypePolicyServer(3, 2_000_001L, 1), "slot 3 rebinds after delete freed cap");
            Mc264CollisionPolicy.clearSlot(null, 3);
            checkEq(2, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "slot 3 cleared, slot 2's 2 kept");
            Mc264CollisionPolicy.clearSlot(null, 1);
            Mc264CollisionPolicy.clearSlot(null, 2);
            checkEq(0, Mc264CollisionPolicy.serverBlockTypePolicyCount(), "all server type bindings cleared");
            check(!Mc264CollisionPolicy.hasAnyBlockPolicies(), "inactive after all cleared");

            // MBS1_BLOCK_TYPE_POLICY_SET round-trip + validation + remote cleanup.
            byte[] pol1 = Mc264CollisionPolicy.encodePolicySet(1, 1, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, leafRules);
            byte[] pol2 = Mc264CollisionPolicy.encodePolicySet(1, 2, HostCallCodec.COLL_POLICY_DEFAULT_SOLID, solidRules);
            byte[] bt1 = Mc264CollisionPolicy.encodeBlockTypePolicySet(1, leavesA, 1);
            checkEq(24, bt1.length, "MBS1_BLOCK_TYPE_POLICY_SET is 24 bytes");
            check(!Mc264CollisionPolicy.onClientPayload(null, java.util.Arrays.copyOf(bt1, 23)), "reject truncated bt frame");
            check(!Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(-1, leavesA, 1)), "reject neg slot bt frame");
            check(!Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(1, 0L, 1)), "reject zero hash bt frame");
            check(Mc264CollisionPolicy.onClientPayload(null, pol1), "remote policy 1 with tag rules");
            check(Mc264CollisionPolicy.onClientPayload(null, pol2), "remote policy 2");
            check(Mc264CollisionPolicy.onClientPayload(null, bt1), "apply MBS1_BLOCK_TYPE_POLICY_SET");
            check(Mc264CollisionPolicy.hasAnyBlockPolicies(), "active on remote block-type binding");
            checkEq(1, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "1 remote type binding");
            // Remote per-position overrides remote block-type.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockPolicySet(1, 0, 2, new long[] { p1 }, 0, 1)), "remote pos override");
            checkEq(2, Mc264CollisionPolicy.lookupPolicy(true, true, 0, p1, leavesA).policyId(), "remote pos precedence");
            checkEq(1, Mc264CollisionPolicy.lookupPolicy(true, true, 0, p2, leavesA).policyId(), "remote type fallback");
            // Wrong slot clear is ignored; owning slot clear removes it.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(2, leavesA, 0)), "remote wrong-slot clear frame ok");
            checkEq(1, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote wrong-slot clear ignored");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(1, leavesA, 0)), "remote owner clear");
            checkEq(0, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote type binding cleared");
            // Empty-rules MBS1_POLICY_SET clears remote type binding too.
            check(Mc264CollisionPolicy.onClientPayload(null, bt1), "re-apply remote bt1");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodePolicySet(1, 1, 0, new Mc264CollisionPolicy.Rule[0])), "remote delete policy 1");
            checkEq(0, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote policy delete clears type binding");
            // MBS1_CLEAR_SLOT and MBS1_RESET_ALL clear remote type bindings.
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(1, leavesA, 2)), "re-apply slot 1");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeBlockTypePolicySet(2, leavesB, 1)), "apply slot 2");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(1)), "remote clear slot 1");
            checkEq(1, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote slot 2 kept");
            check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeResetAll()), "remote reset all");
            checkEq(0, Mc264CollisionPolicy.remoteBlockTypePolicyCount(), "remote reset clears all");
            check(!Mc264CollisionPolicy.hasAnyBlockPolicies(), "inactive after remote reset");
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

            // #839: MRHI_RES_BLOCK_MIMIC_CLEAR must not wipe synchronous block tints.
            ByteBuffer mimicClr = ByteBuffer.allocate(MimicCodec.BLOCK_MIMIC_CLEAR_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            mimicClr.putInt(0, MimicCodec.MRHI_RES_BLOCK_MIMIC_CLEAR);
            mimicClr.putInt(4, 5);
            check(Mc264MimicModels.applyResourcePacket(mimicClr, null, null), "mimic clear slot 5 ok");
            checkEq(2, Mc264MimicModels.totalTintCount(), "mimic clear slot 5 keeps tints");
            mimicClr.putInt(4, MimicCodec.ALL_SLOTS);
            check(Mc264MimicModels.applyResourcePacket(mimicClr, null, null), "mimic clear ALL_SLOTS ok");
            checkEq(2, Mc264MimicModels.totalTintCount(), "mimic clear ALL_SLOTS keeps tints");

            // clearTintsBySlot(5) removes both.
            checkEq(2, Mc264MimicModels.clearTintsBySlot(5), "clearTintsBySlot(5)");
            checkEq(0, Mc264MimicModels.totalTintCount(), "totalTintCount=0");
            check(!Mc264MimicModels.hasAnyTints(), "!hasAnyTints");

            // SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT still clears slot 5 tints on disable/quarantine/unload.
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, req, req.length, out, out.length), "tint batch re-add rc");
            byte[] slotReq = new byte[4];
            HostCallCodec.putLe32(slotReq, 0, 5);
            byte[] slotOut = new byte[1];
            checkEq(1, Mc264ClientParticles.handleSyncCall(
                null, ClientVfxCodec.SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT, slotReq, slotReq.length, slotOut, slotOut.length),
                "SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT rc");
            checkEq(0, Mc264MimicModels.totalTintCount(), "totalTintCount=0 after client VFX clear");
            check(!Mc264MimicModels.hasAnyTints(), "!hasAnyTints after client VFX clear");
        } finally {
            Mc264MimicModels.reset();
        }
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarOPr1Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) return false;
        }
        return true;
    }

    private static byte[] encodeImitateFrame(int dim, long posLong, int stateId, float maxProg, int flags, int slot) {
        byte[] frame = new byte[10 + 28];
        HostCallCodec.putLe32(frame, 0, HostCallCodec.MBS1_MAGIC);
        frame[4] = (byte) HostCallCodec.MBS1_VERSION;
        frame[6] = (byte) HostCallCodec.MBS1_IMITATE_SET;
        frame[8] = 1;
        HostCallCodec.putLe32(frame, 10, dim);
        HostCallCodec.putLe64(frame, 14, posLong);
        HostCallCodec.putLe32(frame, 22, stateId);
        HostCallCodec.putLe32(frame, 26, Float.floatToRawIntBits(maxProg));
        HostCallCodec.putLe32(frame, 30, flags);
        HostCallCodec.putLe32(frame, 34, slot);
        return frame;
    }

    /**
     * Isolated from {@link Mc264PillarOPr1Test} so compile-only {@code MARROW_MC264_CP} never
     * loads {@link Bootstrap} or {@link Blocks}. Regression suite for #827 ({@code > 1.0}-tall
     * {@code IMITATE_COLLISION_SHAPE} targets such as fences, walls, and closed fence gates).
     */
    private static final class BootstrapRunner {
        private static final double HALF_WIDTH = 0.125;
        private static final double STAND_HEIGHT = 0.9875;
        private static final double EPS = 1.0e-6;

        private static final class StubLevel extends ServerLevel {
            private Map<Long, BlockState> blocks;
            private ResourceKey<Level> dimKey;
            private boolean clientSide;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            void put(BlockPos pos, BlockState state) {
                blocks.put(pos.asLong(), state);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return blocks.getOrDefault(pos.asLong(), Blocks.AIR.defaultBlockState());
            }

            @Override
            public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
                return this;
            }

            @Override
            public boolean isClientSide() {
                return clientSide;
            }

            @Override
            public ResourceKey<Level> dimension() {
                return dimKey;
            }
        }

        private static final class SingleClassLoader extends ClassLoader {
            private final String targetName;
            private final byte[] targetBytes;

            SingleClassLoader(ClassLoader parent, String targetName, byte[] targetBytes) {
                super(parent);
                this.targetName = targetName;
                this.targetBytes = targetBytes;
            }

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (targetName.equals(name)) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            c = defineClass(name, targetBytes, 0, targetBytes.length);
                        }
                        if (resolve) resolveClass(c);
                        return c;
                    }
                }
                return super.loadClass(name, resolve);
            }
        }

        private static StubLevel makeLevel(Object unsafe, ResourceKey<Level> dim, boolean clientSide) throws Exception {
            StubLevel lvl = StubLevel.class.cast(
                Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, StubLevel.class));
            lvl.blocks = new HashMap<>();
            lvl.dimKey = dim;
            lvl.clientSide = clientSide;
            // Stone floor at y = 63 (top surface y = 64.0) under the test column.
            for (int x = -4; x <= 0; x++) {
                for (int z = 0; z <= 10; z++) {
                    lvl.put(new BlockPos(x, 63, z), Blocks.STONE.defaultBlockState());
                }
            }
            return lvl;
        }

        private static Constructor<?> loadPatchedBlockCollisions(
            ClassLoader parent, byte[] raw, boolean dedicatedServer, ClassHierarchyResolver resolver
        ) throws Exception {
            byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_BLOCK_COLLISIONS, raw, dedicatedServer, resolver);
            check(patched != null && patched.length > 0, "patched BlockCollisions (dedicated=" + dedicatedServer + ")");
            List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
            check(errs.isEmpty(), "verified patched BlockCollisions (dedicated=" + dedicatedServer + "): " + errs);
            String binName = Mc264Hooks.CLS_BLOCK_COLLISIONS.replace('/', '.');
            Class<?> cls = new SingleClassLoader(parent, binName, patched).loadClass(binName);
            return cls.getConstructor(
                CollisionGetter.class, CollisionContext.class, AABB.class, boolean.class, BiFunction.class);
        }

        private static List<VoxelShape> collectShapes(Constructor<?> ctor, CollisionGetter level, AABB box)
            throws Exception {
            BiFunction<BlockPos.MutableBlockPos, VoxelShape, VoxelShape> provider = (p, s) -> s;
            Iterator<?> it = (Iterator<?>) ctor.newInstance(level, CollisionContext.empty(), box, Boolean.FALSE, provider);
            List<VoxelShape> out = new ArrayList<>();
            while (it.hasNext()) {
                out.add((VoxelShape) it.next());
            }
            return out;
        }

        private static List<BlockPos> collectPositions(Constructor<?> ctor, CollisionGetter level, AABB box)
            throws Exception {
            BiFunction<BlockPos.MutableBlockPos, VoxelShape, BlockPos> provider = (p, s) -> p.immutable();
            Iterator<?> it = (Iterator<?>) ctor.newInstance(level, CollisionContext.empty(), box, Boolean.FALSE, provider);
            List<BlockPos> out = new ArrayList<>();
            while (it.hasNext()) {
                out.add((BlockPos) it.next());
            }
            return out;
        }

        private static AABB smallStandBox(double x, double y, double z) {
            return new AABB(x - HALF_WIDTH, y, z - HALF_WIDTH, x + HALF_WIDTH, y + STAND_HEIGHT, z + HALF_WIDTH);
        }

        private static double simulateDrop(Constructor<?> ctor, CollisionGetter level, double x, double startY, double z)
            throws Exception {
            AABB box = smallStandBox(x, startY, z);
            double vy = 0.0;
            for (int tick = 0; tick < 25; tick++) {
                vy -= 0.08;
                List<VoxelShape> shapes = collectShapes(ctor, level, box.expandTowards(0.0, vy, 0.0));
                double dy = Shapes.collide(Direction.Axis.Y, box, shapes, vy);
                box = box.move(0.0, dy, 0.0);
                vy = (dy != vy) ? 0.0 : vy * 0.98;
            }
            return box.minY;
        }

        private static double simulateMoveZ(
            Constructor<?> ctor, CollisionGetter level, double x, double y, double startZ, double dz
        ) throws Exception {
            AABB box = smallStandBox(x, y, startZ);
            List<VoxelShape> shapes = collectShapes(ctor, level, box.expandTowards(0.0, 0.0, dz));
            double actual = Shapes.collide(Direction.Axis.Z, box, shapes, dz);
            box = box.move(0.0, 0.0, actual);
            return 0.5 * (box.minZ + box.maxZ);
        }

        private static void checkNear(double exp, double got, String msg) {
            check(Math.abs(exp - got) <= EPS, msg + ": expected " + exp + " got " + got);
        }

        private static boolean setImitate(
            Mc264Adapter ad, int dim, BlockPos pos, int stateId, int flags, int ownerSlot
        ) {
            byte[] in = new byte[32];
            HostCallCodec.putLe32(in, 0, dim);
            HostCallCodec.putLe32(in, 4, pos.getX());
            HostCallCodec.putLe32(in, 8, pos.getY());
            HostCallCodec.putLe32(in, 12, pos.getZ());
            HostCallCodec.putLe32(in, 16, stateId);
            HostCallCodec.putLe32(in, 20, Float.floatToRawIntBits(0.0f));
            HostCallCodec.putLe32(in, 24, flags);
            HostCallCodec.putLe32(in, 28, ownerSlot);
            byte[] out = new byte[1];
            int rc = Mc264BlockExtras.handleHostCall(ad, HostCallCodec.HC_SET_BLOCK_IMITATE, in, in.length, out, out.length);
            return rc == 1 && out[0] == 1;
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(BuiltInRegistries.BLOCK, false);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(BuiltInRegistries.BLOCK, new IdentityHashMap<>());

            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            Path tmpDir = Files.createTempDirectory("mc264-imitate-tall");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmpDir, HostAbi.MC_26_4_1, true, false, true);
            Mc264BlockExtras.reset();
            try {
                Mc264Adapter adapter = new Mc264Adapter(rt);
                MarrowBlock facade = adapter.registerBlock(
                    827, "xnet_test:facade", BlockBehaviour.Properties.of(), false, Shapes.block(), Shapes.block());
                BlockState facadeState = facade.defaultBlockState();
                check(!facade.hasDynamicShape(), "facade keeps static shape cache");
                check(!facadeState.hasLargeCollisionShape(), "base facade hasLargeCollisionShape is false");

                BlockState oakFence = Blocks.OAK_FENCE.defaultBlockState();
                BlockState cobbleWall = Blocks.COBBLESTONE_WALL.defaultBlockState();
                BlockState closedGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false);
                BlockState openGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, true);
                BlockState bottomSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                check(oakFence.hasLargeCollisionShape(), "oak_fence is large collision (1.5 tall)");
                check(cobbleWall.hasLargeCollisionShape(), "cobblestone_wall is large collision (1.5 tall)");
                check(closedGate.hasLargeCollisionShape(), "closed oak_fence_gate is large collision (1.5 tall)");
                check(!openGate.hasLargeCollisionShape(), "open oak_fence_gate is not large collision");
                check(!bottomSlab.hasLargeCollisionShape(), "bottom oak_slab is not large collision");

                ClassLoader cl = Mc264PillarOPr1Test.class.getClassLoader();
                byte[] rawBc;
                try (InputStream in = cl.getResourceAsStream(Mc264Hooks.CLS_BLOCK_COLLISIONS + ".class")) {
                    check(in != null, "BlockCollisions.class present on classpath");
                    rawBc = in.readAllBytes();
                }
                ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(cl);
                Constructor<?> unpatched = BlockCollisions.class.getConstructor(
                    CollisionGetter.class, CollisionContext.class, AABB.class, boolean.class, BiFunction.class);
                Constructor<?> serverPatched = loadPatchedBlockCollisions(cl, rawBc, true, resolver);
                Constructor<?> clientPatched = loadPatchedBlockCollisions(cl, rawBc, false, resolver);

                BlockPos realFencePos = new BlockPos(-2, 64, 2);
                BlockPos facadePos = new BlockPos(-2, 64, 5);
                BlockPos otherFacadePos = new BlockPos(-2, 64, 8);

                StubLevel serverLevel = makeLevel(unsafe, Level.OVERWORLD, false);
                serverLevel.put(realFencePos, oakFence);
                serverLevel.put(facadePos, facadeState);
                serverLevel.put(otherFacadePos, facadeState);

                StubLevel netherLevel = makeLevel(unsafe, Level.NETHER, false);
                netherLevel.put(facadePos, facadeState);

                StubLevel clientLevel = makeLevel(unsafe, Level.OVERWORLD, true);
                clientLevel.put(facadePos, facadeState);

                int bothFlags = Mc264BlockExtras.IMITATE_SHAPE | Mc264BlockExtras.IMITATE_COLLISION_SHAPE;

                // 1. Imitate oak_fence at (-2, 64, 5) via HC_SET_BLOCK_IMITATE.
                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "set oak_fence imitate");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "largeImitateCount after oak_fence");
                check(Mc264BlockExtras.hasAnyLargeImitates(), "hasAnyLargeImitates after oak_fence");
                check(!facadeState.hasLargeCollisionShape(), "raw BlockState cache remains false");
                check(Mc264BlockExtras.hasLargeCollisionShape(facadeState, serverLevel, facadePos),
                    "hook returns true for oak_fence facade pos");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, serverLevel, otherFacadePos),
                    "hook returns false for unrelated MarrowBlock pos");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, netherLevel, facadePos),
                    "hook returns false in other dimension");
                check(!Mc264BlockExtras.hasLargeCollisionShape(Blocks.STONE.defaultBlockState(), serverLevel, facadePos),
                    "hook returns false for non-MarrowBlock");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, serverLevel, null),
                    "hook returns false for null pos");
                check(!Mc264BlockExtras.hasLargeCollisionShape(facadeState, null, facadePos),
                    "hook returns false for null CollisionGetter");

                // Negative control: unpatched BlockCollisions reproduces #827 (drops through to 64.0).
                checkNear(65.5, simulateDrop(unpatched, serverLevel, -1.5, 66.0, 2.5), "unpatched real oak_fence");
                checkNear(64.0, simulateDrop(unpatched, serverLevel, -1.5, 66.0, 5.5),
                    "unpatched oak_fence facade drops through (#827 repro)");

                // Patched BlockCollisions matches the real oak_fence across all four #827 probes.
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 2.5), "fr real oak_fence");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "fc oak_fence facade");
                checkNear(64.0, simulateDrop(serverPatched, serverLevel, -1.15, 65.2, 5.5), "fs beside fence post");
                checkNear(5.75, simulateMoveZ(serverPatched, serverLevel, -1.5, 64.0, 6.2, -0.8),
                    "fh horizontal push into fence facade");
                // Entity.checkSupportingBlock-style thin probe at y = [65.5 - 1e-6, 65.5].
                AABB supportProbe = new AABB(-1.5 - HALF_WIDTH, 65.5 - 1.0e-6, 5.5 - HALF_WIDTH,
                    -1.5 + HALF_WIDTH, 65.5, 5.5 + HALF_WIDTH);
                check(collectPositions(serverPatched, serverLevel, supportProbe).contains(facadePos),
                    "supporting-block probe finds (-2, 64, 5) at y=65.5");
                // Unrelated facade at (-2, 64, 8) keeps its 1.0-tall base collision.
                checkNear(65.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 8.5), "unrelated facade");

                // 2. Replace with cobblestone_wall (1.5 tall): count stays 1, stops at 65.5.
                check(setImitate(adapter, 0, facadePos, Block.getId(cobbleWall), bothFlags, 1),
                    "replace with cobblestone_wall");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "largeImitateCount stays 1 for wall");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "cobblestone_wall facade");

                // 3. Replace with closed oak_fence_gate (1.5 tall), then open oak_fence_gate (empty).
                check(setImitate(adapter, 0, facadePos, Block.getId(closedGate), bothFlags, 1),
                    "replace with closed oak_fence_gate");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "largeImitateCount stays 1 for closed gate");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "closed fence gate facade");

                check(setImitate(adapter, 0, facadePos, Block.getId(openGate), bothFlags, 1),
                    "replace with open oak_fence_gate");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "largeImitateCount drops to 0 for open gate");
                checkNear(64.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "open fence gate facade");

                // 4. Replace with bottom oak_slab (0.5 tall) and with IMITATE_SHAPE-only oak_fence.
                check(setImitate(adapter, 0, facadePos, Block.getId(bottomSlab), bothFlags, 1),
                    "replace with bottom oak_slab");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "largeImitateCount stays 0 for slab");
                checkNear(64.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "bottom slab facade");

                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), Mc264BlockExtras.IMITATE_SHAPE, 1),
                    "set oak_fence IMITATE_SHAPE only");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "IMITATE_SHAPE alone does not increment count");
                checkNear(65.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5),
                    "IMITATE_SHAPE alone keeps base 1.0 collision");

                // 5. Counter lifecycle: clearImitatesBySlot, clearImitate, stateId=0 clear, reset.
                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "slot 1 fence");
                check(setImitate(adapter, 0, otherFacadePos, Block.getId(cobbleWall), bothFlags, 2), "slot 2 wall");
                checkEq(2, Mc264BlockExtras.largeImitateCount(), "2 large imitates");
                check(Mc264BlockExtras.clearImitatesBySlot(1), "clearImitatesBySlot(1)");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "1 large imitate after slot 1 clear");
                checkNear(65.0, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 5.5), "slot 1 cleared to base");
                checkNear(65.5, simulateDrop(serverPatched, serverLevel, -1.5, 66.0, 8.5), "slot 2 wall preserved");
                Mc264BlockExtras.clearImitate(0, otherFacadePos);
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "0 large imitates after clearImitate");

                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "re-set fence");
                checkEq(1, Mc264BlockExtras.largeImitateCount(), "1 large imitate before stateId=0 clear");
                check(setImitate(adapter, 0, facadePos, 0, 0, 1), "clear via stateId=0");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "0 large imitates after stateId=0 clear");

                check(setImitate(adapter, 0, facadePos, Block.getId(oakFence), bothFlags, 1), "re-set fence for reset");
                Mc264BlockExtras.reset();
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "0 large imitates after reset");

                // 6. Remote-client MBS1_IMITATE_SET path with client-patched BlockCollisions.
                long facadeLong = facadePos.asLong();
                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence MBS1");
                checkEq(0, Mc264BlockExtras.largeImitateCount(), "server large count stays 0");
                checkEq(1, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count is 1");
                checkNear(65.5, simulateDrop(clientPatched, clientLevel, -1.5, 66.0, 5.5),
                    "remote client oak_fence facade");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(cobbleWall), 0.0f, bothFlags, 3)),
                    "remote cobblestone_wall MBS1");
                checkEq(1, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count stays 1 for wall");
                checkNear(65.5, simulateDrop(clientPatched, clientLevel, -1.5, 66.0, 5.5),
                    "remote client cobblestone_wall facade");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(bottomSlab), 0.0f, bothFlags, 3)),
                    "remote oak_slab MBS1");
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count drops to 0 for slab");
                checkNear(64.5, simulateDrop(clientPatched, clientLevel, -1.5, 66.0, 5.5),
                    "remote client oak_slab facade");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence for clear-slot");
                check(Mc264CollisionPolicy.onClientPayload(adapter, Mc264CollisionPolicy.encodeClearSlot(3)),
                    "remote MBS1_CLEAR_SLOT");
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count 0 after clear-slot");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence for delta clear");
                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, 0, 0.0f, 0, 3)),
                    "remote delta clear");
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count 0 after delta clear");

                check(Mc264CollisionPolicy.onClientPayload(
                    adapter, encodeImitateFrame(0, facadeLong, Block.getId(oakFence), 0.0f, bothFlags, 3)),
                    "remote oak_fence for disconnect");
                Mc264CollisionPolicy.resetRemoteClient();
                checkEq(0, Mc264BlockExtras.remoteLargeImitateCount(), "remote large count 0 after disconnect");
                check(!Mc264BlockExtras.hasAnyLargeImitates(), "no large imitates remaining");

                // --- Issue #910: unbound-tag safety, PendingTags.apply(), tag reload, and block-type collision ---
                Mc264CollisionPolicy.reset();
                long facadeHash = Xxh64.hash("xnet_test:facade");
                checkEq(facadeHash, facade.blockHash(), "registerBlock populates MarrowBlock.blockHash");
                check(Mc264CollisionPolicy.isMarrowBlockHash(adapter, facadeHash), "MarrowBlock accepted");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, Xxh64.hash("minecraft:stone")), "vanilla stone rejected");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, Xxh64.hash("minecraft:oak_leaves")), "vanilla oak_leaves rejected");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, Xxh64.hash("example:nope")), "unknown block rejected");
                check(!Mc264CollisionPolicy.isMarrowBlockHash(adapter, 0L), "zero block hash rejected");

                ResourceKey<Block> paneKey = ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.parse("example:grate_pane"));
                MarrowBlockBases.MarrowPaneBlock gratePane = new MarrowBlockBases.MarrowPaneBlock(
                    911, BlockBehaviour.Properties.of().setId(paneKey), rt);
                net.minecraft.core.Registry.register(BuiltInRegistries.BLOCK, paneKey, gratePane);
                long paneHash = Xxh64.hash("example:grate_pane");
                check(Mc264CollisionPolicy.isMarrowBlockHash(adapter, paneHash), "MarrowPaneBlock accepted as MarrowBlockRef");

                ResourceKey<Block> fallKey = ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.parse("example:loose_dust"));
                MarrowBlockBases.MarrowFallingBlock looseDust = new MarrowBlockBases.MarrowFallingBlock(
                    912, 0xDBD3A0, BlockBehaviour.Properties.of().setId(fallKey), rt);
                net.minecraft.core.Registry.register(BuiltInRegistries.BLOCK, fallKey, looseDust);
                long fallHash = Xxh64.hash("example:loose_dust");
                check(Mc264CollisionPolicy.isMarrowBlockHash(adapter, fallHash), "MarrowFallingBlock accepted as MarrowBlockRef");

                net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> passLeavesTag =
                    net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        net.minecraft.resources.Identifier.parse("example:can_pass_leaves"));
                net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> reloadTag =
                    net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        net.minecraft.resources.Identifier.parse("example:reload_pass"));
                net.minecraft.tags.TagKey<net.minecraft.world.item.Item> seedsTag =
                    net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ITEM,
                        net.minecraft.resources.Identifier.parse("example:seeds"));
                long passLeavesHash = Xxh64.hash("example:can_pass_leaves");
                long reloadHash = Xxh64.hash("example:reload_pass");
                long seedsHash = Xxh64.hash("example:seeds");

                var beeHolder = BuiltInRegistries.ENTITY_TYPE.get(net.minecraft.resources.Identifier.parse("minecraft:bee")).orElseThrow();
                var cowHolder = BuiltInRegistries.ENTITY_TYPE.get(net.minecraft.resources.Identifier.parse("minecraft:cow")).orElseThrow();
                var seedHolder = BuiltInRegistries.ITEM.get(net.minecraft.resources.Identifier.parse("minecraft:wheat_seeds")).orElseThrow();
                var stoneHolder = BuiltInRegistries.ITEM.get(net.minecraft.resources.Identifier.parse("minecraft:stone")).orElseThrow();

                // Truly unbound MappedRegistry (TagSet.unbound() throws IllegalStateException) and unbound Holder.Reference.
                MappedRegistry<net.minecraft.world.entity.EntityType<?>> unboundReg = new MappedRegistry<>(
                    net.minecraft.core.registries.Registries.ENTITY_TYPE,
                    com.mojang.serialization.Lifecycle.stable());
                check(Mc264CollisionPolicy.buildTagIndex(unboundReg) == null,
                    "buildTagIndex returns null on unbound MappedRegistry");
                var unboundHolder = net.minecraft.core.Holder.Reference.createStandAlone(
                    unboundReg,
                    ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        net.minecraft.resources.Identifier.parse("example:unbound_entity")));
                check(!Mc264CollisionPolicy.safeHolderIs(unboundHolder, passLeavesTag),
                    "safeHolderIs returns false on unbound Holder.Reference");

                // Before PendingTags.apply(): bootstrapped all-empty registries must fail closed and not poison cache.
                check(Mc264CollisionPolicy.buildTagIndex(BuiltInRegistries.ENTITY_TYPE) == null,
                    "buildTagIndex returns null for all-empty bootstrapped ENTITY_TYPE");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "unbound entity tag fails closed");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, seedsHash),
                    "unbound item tag fails closed");

                // Prepare and apply tags; ensure unbound probe did not poison the cache.
                net.minecraft.core.Registry.PendingTags<net.minecraft.world.entity.EntityType<?>> pendingEnt =
                    BuiltInRegistries.ENTITY_TYPE.prepareTagReload(
                        new net.minecraft.tags.TagLoader.LoadResult<>(
                            net.minecraft.core.registries.Registries.ENTITY_TYPE,
                            Map.of(passLeavesTag, List.of(beeHolder))));
                net.minecraft.core.Registry.PendingTags<net.minecraft.world.item.Item> pendingItem =
                    BuiltInRegistries.ITEM.prepareTagReload(
                        new net.minecraft.tags.TagLoader.LoadResult<>(
                            net.minecraft.core.registries.Registries.ITEM,
                            Map.of(seedsTag, List.of(seedHolder))));
                // Still before apply(): must remain non-matching and not throw.
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "pending entity tag before apply fails closed");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, seedsHash),
                    "pending item tag before apply fails closed");

                pendingEnt.apply();
                pendingItem.apply();
                check(Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "bee matches example:can_pass_leaves after PendingTags.apply");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(cowHolder, passLeavesHash),
                    "cow does not match example:can_pass_leaves");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, Xxh64.hash("example:unknown")),
                    "unknown entity tag fails closed");
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, 0L),
                    "zero entity tag hash fails closed");
                check(Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, seedsHash),
                    "wheat_seeds matches example:seeds after PendingTags.apply");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(stoneHolder, seedsHash),
                    "stone does not match example:seeds");
                check(!Mc264CollisionPolicy.matchesItemHolderTag(seedHolder, 0L),
                    "zero item tag hash fails closed");

                // Tag reload: swap membership and add a brand-new tag, then invalidate via onTagsUpdated().
                BuiltInRegistries.ENTITY_TYPE.prepareTagReload(
                    new net.minecraft.tags.TagLoader.LoadResult<>(
                        net.minecraft.core.registries.Registries.ENTITY_TYPE,
                        Map.of(passLeavesTag, List.of(), reloadTag, List.of(cowHolder)))).apply();
                Mc264CollisionPolicy.onTagsUpdated();
                check(!Mc264CollisionPolicy.matchesEntityTypeHolderTag(beeHolder, passLeavesHash),
                    "bee no longer matches after tag reload");
                check(Mc264CollisionPolicy.matchesEntityTypeHolderTag(cowHolder, reloadHash),
                    "cow matches newly added tag after onTagsUpdated");

                // Real MarrowBlock and MarrowPaneBlock getCollisionShape with block-type default + pos precedence.
                Mc264CollisionPolicy.Rule[] passAll = {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, false, 0L, 0L),
                };
                Mc264CollisionPolicy.Rule[] solidAll = {
                    new Mc264CollisionPolicy.Rule(HostCallCodec.COLL_MATCH_ALL, true, 0L, 0L),
                };
                check(Mc264CollisionPolicy.setPolicyServer(1, 10, 0, passAll), "bootstrap pass policy");
                check(Mc264CollisionPolicy.setPolicyServer(1, 11,
                    HostCallCodec.COLL_POLICY_DEFAULT_SOLID | HostCallCodec.COLL_POLICY_INSET_CONTACT, solidAll),
                    "bootstrap solid inset policy");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, facadeHash, 10), "bind facade type default");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, paneHash, 10), "bind pane type default");
                check(facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowBlock uses block-type default PASS");
                check(facadeState.getCollisionShape(serverLevel, otherFacadePos, CollisionContext.empty()).isEmpty(),
                    "other MarrowBlock pos also uses block-type default PASS");
                check(gratePane.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowPaneBlock uses block-type default PASS");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, fallHash, 10), "bind falling type default");
                check(looseDust.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowFallingBlock uses block-type default PASS");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, fallHash, 11), "bind falling solid inset");
                check(looseDust.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty())
                    == Mc264CollisionPolicy.insetShape(), "MarrowFallingBlock uses SOLID_INSET");
                check(Mc264CollisionPolicy.setBlockTypePolicyServer(1, fallHash, 0), "clear falling type default");
                check(!looseDust.defaultBlockState().getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "MarrowFallingBlock restores full collision after clear");
                // Per-position binding overrides block-type default at facadePos only.
                checkEq(1, Mc264CollisionPolicy.setBlockPoliciesServer(1, 0, 11, new long[] { facadePos.asLong() }).length,
                    "bind facadePos override");
                check(facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty())
                    == Mc264CollisionPolicy.insetShape(), "per-position overrides block-type default");
                check(facadeState.getCollisionShape(serverLevel, otherFacadePos, CollisionContext.empty()).isEmpty(),
                    "otherFacadePos stays on block-type default");
                // Removing facadePos clears only the per-position override, leaving the block-type default active.
                Mc264CollisionPolicy.clearPos(serverLevel, 0, facadePos);
                check(facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "clearPos preserves block-type default");
                // Remote client level uses MBS1_BLOCK_TYPE_POLICY_SET.
                Mc264CollisionPolicy.reset();
                check(Mc264CollisionPolicy.onClientPayload(adapter,
                    Mc264CollisionPolicy.encodePolicySet(1, 10, 0, passAll)), "remote pass policy");
                check(Mc264CollisionPolicy.onClientPayload(adapter,
                    Mc264CollisionPolicy.encodeBlockTypePolicySet(1, facadeHash, 10)), "remote facade type default");
                check(facadeState.getCollisionShape(clientLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "remote client MarrowBlock uses MBS1 block-type default PASS");
                check(!facadeState.getCollisionShape(serverLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "server level unaffected by remote-only block-type binding");
                Mc264CollisionPolicy.resetRemoteClient();
                check(!facadeState.getCollisionShape(clientLevel, facadePos, CollisionContext.empty()).isEmpty(),
                    "remote client restored to solid after disconnect");
            } finally {
                Mc264BlockExtras.reset();
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmpDir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                    });
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        testConstantsAndChannel();
        testMbtnParse();
        testCollisionPolicyAndMbs1();
        testIssue910TagMatchersAndBlockTypePolicy();
        testBlockTintBatch();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarOPr1Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarOPr1Test] PASS (" + checks + " checks, bootstrap skipped)");
        }
    }
}
