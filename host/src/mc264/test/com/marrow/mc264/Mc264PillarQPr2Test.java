package com.marrow.mc264;

import com.marrow.hostcore.BlockBaseAssets;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3f;

/**
 * Unit checks for Pillar Q PR 2: {@code MFLX_INVERTED_FLOW}, {@code MEXT}/{@code MPOT} &amp;
 * {@code MENX}, {@code BLOCK_BASE_FLOWER_POT}, {@code MBX2} ({@code STICKY_*}, {@code MBX2_LIGHT_DAMPEN_FULL}), {@code ENT_BASE_{SLIME,ARMOR_STAND,ITEM_FRAME}},
 * {@code SYNC_OP_ENTITY_SET_SIZE}, {@code EntityDetails} v2, {@code .EffectApply} ({@code MEF1}),
 * and {@code TRAIT_STAT_*} {@code 14..21}.
 */
public final class Mc264PillarQPr2Test {
    private static int checks;

    private Mc264PillarQPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarQPr2Test] FAIL: " + msg);
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1e-5f;
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarQPr2Test.class.getClassLoader());
            Class.forName("com.mojang.util.UndashedUuid", false, Mc264PillarQPr2Test.class.getClassLoader());
            Class.forName("org.apache.commons.lang3.StringEscapeUtils", false, Mc264PillarQPr2Test.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void testConstants() {
        check(McntDefs.MFLX_INVERTED_FLOW == (1 << 11), "MFLX_INVERTED_FLOW");
        check(McntDefs.MFLX_FLAGS_MASK == ((1 << 12) - 1), "MFLX_FLAGS_MASK");
        check(McntExtDir.MBX2_MAGIC == 0x3258_424D && McntExtDir.STRIDE_BLOCK_EXT2 == 48, "MBX2 magic/stride");
        check(McntExtDir.MBX2_LIGHT_DAMPEN_FULL == (1 << 2) && McntExtDir.MBX2_STICKY_SHIFT == 3
            && McntExtDir.MBX2_STICKY_MASK == (7 << 3) && (McntExtDir.MBX2_FLAGS_MASK & 0x3F) == 0x3F, "MBX2 flags");
        check(McntExtDir.STICKY_NONE == 0 && McntExtDir.STICKY_ALL == 1 && McntExtDir.STICKY_SELF_ONLY == 2, "STICKY 0..2");
        check(McntExtDir.STICKY_NOT_SELF == 3 && McntExtDir.STICKY_GROUP_A == 4 && McntExtDir.STICKY_GROUP_D == 7, "STICKY 3..7");
        check(McntExtDir.STICKY_MODE_MAX == 7, "STICKY_MODE_MAX");
        check(McntDefs.MBLX_FLAGS_MASK == 0xFFFF_FFFF, "MBLX_FLAGS_MASK untouched");

        check(McntDefs.BLOCK_BASE_FLOWER_POT == 18 && McntDefs.BLOCK_BASE_FALLING == 19
            && McntDefs.BLOCK_BASE_CHEST == 20 && McntDefs.BLOCK_BASE_SHULKER_BOX == 21
            && McntDefs.BLOCK_BASE_MAX == 21, "BLOCK_BASE_FLOWER_POT..BLOCK_BASE_SHULKER_BOX");
        check(McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_FLOWER_POT), "flower pot uses of");
        check(McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_FLOWER_POT), "flower pot refs block");
        check(McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_FLOWER_POT, 0, 0), "flower pot param 0");
        check(!McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_FLOWER_POT, 1, 0), "flower pot param 1 rejected");
        check(BlockBaseAssets.isSynthesizedTagPath("tags/block/flower_pots.json"), "flower_pots tag synthesized");
        check(!McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_FALLING)
            && !McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_FALLING), "falling does not use of");
        check(McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_FALLING, 0, 0)
            && McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_FALLING, McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET, 0)
            && !McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_FALLING, 2, 0)
            && !McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_FALLING, 0, 1), "falling param validation");

        check(EntityBase.KIND_SLIME == 8 && EntityBase.KIND_ARMOR_STAND == 9 && EntityBase.KIND_ITEM_FRAME == 10, "MENB 8..10");
        check(EntityBase.KIND_MAX == 10, "MENB KIND_MAX");
        check(CombatEntityCodec.SYNC_OP_ENTITY_SET_SIZE == 517, "SYNC_OP_ENTITY_SET_SIZE");
        check(CombatEntityCodec.isCombatEntitySyncOp(517), "517 in combat sync range");
        check(ServerEventCodec.ENTITY_DETAILS_BYTES == 72 && ServerEventCodec.ENTITY_DETAILS_V2_BYTES == 104, "EntityDetails v1/v2");
        check(HostCoreRuntime.EXT_HOOK_ID_EFFECT_APPLY == 18, "EXT_HOOK_ID_EFFECT_APPLY");
        check(HostCoreRuntime.EFFECT_APPLY_MAGIC == 0x3146_454D, "MEF1 magic");
        check(HostCoreRuntime.EFFECT_APPLY_OUT_CANCEL == 1 && HostCoreRuntime.EFFECT_APPLY_OUT_MODIFY == 2, "MEF1 out flags");

        check(WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY == (1 << 20), "TRAIT_NO_AIR_MINE_PENALTY");
        check(WearablesCodec.TRAIT_MASK == ((1 << 21) - 1), "TRAIT_MASK 21 bits");
        check(WearablesCodec.TRAIT_STAT_USE_ITEM_SPEED_MULT == 14, "STAT 14");
        check(WearablesCodec.TRAIT_STAT_BOUNCY == 15, "STAT 15");
        check(WearablesCodec.TRAIT_STAT_JUMP_COUNT == 16, "STAT 16");
        check(WearablesCodec.TRAIT_STAT_PROTECTION_CAP == 17, "STAT 17");
        check(WearablesCodec.TRAIT_STAT_CRITICAL_DAMAGE_MULT == 18, "STAT 18");
        check(WearablesCodec.TRAIT_STAT_KNOCKBACK_MULT == 19, "STAT 19");
        check(WearablesCodec.TRAIT_STAT_GOOD_EFFECT_DURATION_MULT == 20, "STAT 20");
        check(WearablesCodec.TRAIT_STAT_BAD_EFFECT_DURATION_MULT == 21, "STAT 21");
        check(WearablesCodec.TRAIT_STAT_MAX == 21, "TRAIT_STAT_MAX");
        check(WearablesCodec.MTR1_SET_BYTES_V1 == 40 && WearablesCodec.MTR1_SET_BYTES_V2 == 44 && WearablesCodec.MTR1_SET_BYTES == 56, "MTR1 sizes");

        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PISTON_STRUCTURE_RESOLVER, true), "hook piston srv");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FLOWER_POT_BLOCK, true), "hook pot srv");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SECTION_COMPILER, true), "no section compiler srv");
    }

    private static int putStr(ByteArrayOutputStream pool, String s) {
        int off = pool.size();
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        pool.write(b, 0, b.length);
        return off;
    }

    private static void testMpotAndMenxParse() {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        String pIdA = "pq2:sky_leap";
        String pIdB = "pq2:empty_base";
        long hA = Xxh64.hash(pIdA);
        long hB = Xxh64.hash(pIdB);
        if (Long.compareUnsigned(hA, hB) > 0) {
            String ts = pIdA; pIdA = pIdB; pIdB = ts;
            long th = hA; hA = hB; hB = th;
        }
        String baseName = "sky_leap";
        String eff1 = "minecraft:jump_boost";
        String eff2 = "minecraft:slow_falling";
        String tex = "pq2:entity/sky_slime";
        String aux = "minecraft:item_slime";
        int oA = putStr(pool, pIdA);
        int oB = putStr(pool, pIdB);
        int oBase = putStr(pool, baseName);
        int oE1 = putStr(pool, eff1);
        int oE2 = putStr(pool, eff2);
        int oTex = putStr(pool, tex);
        int oAux = putStr(pool, aux);
        byte[] poolBytes = pool.toByteArray();

        int poolOff = (ItemDef88.MCNT_HEADER_AND_DIR_BYTES + 7) & ~7;
        int mpotOff = (poolOff + poolBytes.length + 7) & ~7;
        int mpotLen = 16 + 2 * McntExtDir.STRIDE_POTION_DEF + 2 * McntExtDir.STRIDE_POTION_EFF;
        int menxOff = (mpotOff + mpotLen + 7) & ~7;
        int menxLen = 16 + McntExtDir.STRIDE_ENTITY_EXT;
        int mbl2Off = (menxOff + menxLen + 7) & ~7;
        int mbl2Len = 16 + McntExtDir.STRIDE_BLOCK_EXT2;
        int mextOff = (mbl2Off + mbl2Len + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + 3 * McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        // MPOT: 2 potions, 2 effects on potion 0, 0 effects on potion 1.
        bb.putInt(mpotOff, McntExtDir.MPOT_MAGIC);
        bb.putInt(mpotOff + 4, 2);
        bb.putInt(mpotOff + 8, McntExtDir.STRIDE_POTION_DEF);
        bb.putInt(mpotOff + 12, McntExtDir.MPOT_VERSION);
        int p0 = mpotOff + 16;
        bb.putLong(p0, hA);
        bb.putInt(p0 + 8, oA);
        bb.putInt(p0 + 12, pIdA.length());
        bb.putInt(p0 + 16, oBase);
        bb.putInt(p0 + 20, baseName.length());
        bb.putInt(p0 + 24, 0);
        bb.putShort(p0 + 28, (short) 2);
        bb.putShort(p0 + 30, (short) 0);
        int p1 = p0 + 32;
        bb.putLong(p1, hB);
        bb.putInt(p1 + 8, oB);
        bb.putInt(p1 + 12, pIdB.length());
        bb.putInt(p1 + 24, 2);
        bb.putShort(p1 + 28, (short) 0);
        int e0 = p1 + 32;
        bb.putInt(e0, oE1);
        bb.putInt(e0 + 4, eff1.length());
        bb.putInt(e0 + 8, 600);
        bb.put(e0 + 12, (byte) 1);
        bb.put(e0 + 13, (byte) (McntExtDir.POTION_EFF_AMBIENT | McntExtDir.POTION_EFF_HIDE_PARTICLES));
        int e1 = e0 + 16;
        bb.putInt(e1, oE2);
        bb.putInt(e1 + 4, eff2.length());
        bb.putInt(e1 + 8, -1); // infinite duration
        bb.put(e1 + 12, (byte) 0);
        bb.put(e1 + 13, (byte) McntExtDir.POTION_EFF_HIDE_ICON);

        // MENX: 1 entity ext.
        long eh = Xxh64.hash("pq2:sky_slime");
        bb.putInt(menxOff, McntExtDir.MENX_MAGIC);
        bb.putInt(menxOff + 4, 1);
        bb.putInt(menxOff + 8, McntExtDir.STRIDE_ENTITY_EXT);
        bb.putInt(menxOff + 12, McntExtDir.MENX_VERSION);
        int x0 = menxOff + 16;
        bb.putLong(x0, eh);
        bb.putInt(x0 + 8, oTex);
        bb.putInt(x0 + 12, tex.length());
        bb.putInt(x0 + 16, oAux);
        bb.putInt(x0 + 20, aux.length());
        bb.putInt(x0 + 24, McntExtDir.MENX_FLAG_PASSIVE | McntExtDir.MENX_FLAG_NO_SPLIT | McntExtDir.MENX_FLAG_ROTATIONS_16);
        bb.putInt(x0 + 28, 0xFF44CCEE);
        bb.put(x0 + 32, (byte) 2);
        bb.put(x0 + 33, (byte) 1);
        bb.put(x0 + 34, (byte) 4);
        bb.put(x0 + 35, (byte) 0);
        bb.putFloat(x0 + 36, 1.25f);

        // MBX2: 1 block ext2 with LIGHT_DAMPEN_FULL + STICKY_ALL (48 B, speed/stuck default 0).
        long bh = Xxh64.hash("pq2:sky_slime_block");
        bb.putInt(mbl2Off, McntExtDir.MBX2_MAGIC);
        bb.putInt(mbl2Off + 4, 1);
        bb.putInt(mbl2Off + 8, McntExtDir.STRIDE_BLOCK_EXT2);
        bb.putInt(mbl2Off + 12, McntExtDir.MBX2_VERSION);
        int b0 = mbl2Off + 16;
        bb.putLong(b0, bh);
        bb.putInt(b0 + 8, McntExtDir.MBX2_LIGHT_DAMPEN_FULL | (McntExtDir.STICKY_ALL << McntExtDir.MBX2_STICKY_SHIFT));

        // MEXT dir (tags sorted ascending: MBX2=0x3258424D < MPOT=0x544F504D < MENX=0x584E454D).
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 3);
        bb.putInt(mextOff + 16, McntExtDir.MBX2_MAGIC);
        bb.putInt(mextOff + 20, mbl2Off);
        bb.putInt(mextOff + 24, mbl2Len);
        bb.putShort(mextOff + 28, (short) 1);
        bb.putInt(mextOff + 32, McntExtDir.MPOT_MAGIC);
        bb.putInt(mextOff + 36, mpotOff);
        bb.putInt(mextOff + 40, mpotLen);
        bb.putShort(mextOff + 44, (short) 1);
        bb.putInt(mextOff + 48, McntExtDir.MENX_MAGIC);
        bb.putInt(mextOff + 52, menxOff);
        bb.putInt(mextOff + 56, menxLen);
        bb.putShort(mextOff + 60, (short) 1);

        McntExtDir.Parsed parsed = McntExtDir.parse(raw);
        check(parsed.potions().length == 2, "MPOT count 2");
        check(parsed.potions()[0].id().equals(pIdA) && parsed.potions()[0].baseName().equals("sky_leap"), "MPOT[0] id/base");
        check(parsed.potions()[0].effects().length == 2, "MPOT[0] 2 effects");
        McntExtDir.PotionEffectDef ef0 = parsed.potions()[0].effects()[0];
        check(ef0.effectId().equals(eff1) && ef0.durationTicks() == 600 && ef0.amplifier() == 1, "MPOT eff0");
        check(ef0.ambient() && !ef0.visible() && ef0.showIcon(), "MPOT eff0 flags");
        McntExtDir.PotionEffectDef ef1 = parsed.potions()[0].effects()[1];
        check(ef1.durationTicks() == -1 && !ef1.ambient() && ef1.visible() && !ef1.showIcon(), "MPOT eff1 infinite");
        check(parsed.potions()[1].baseName().isEmpty() && parsed.potions()[1].effects().length == 0, "MPOT[1] empty");

        check(parsed.entityExts().length == 1, "MENX count 1");
        McntExtDir.EntityExtDef ex = parsed.entityExts()[0];
        check(ex.entityHash() == eh && ex.texture().equals(tex) && ex.auxId().equals(aux), "MENX strings");
        check(ex.passive() && ex.noSplit() && ex.rotations16() && !ex.small() && !ex.fullBright(), "MENX flags");
        check(ex.tintArgb() == 0xFF44CCEE && ex.defaultSize() == 2 && ex.minSize() == 1 && ex.maxSize() == 4, "MENX sizes");
        check(near(ex.modelScale(), 1.25f), "MENX scale");
        check(parsed.blockExt2().length == 1, "MBX2 count 1");
        check(parsed.blockExt2()[0].blockHash() == bh && parsed.blockExt2()[0].lightDampenFull()
            && parsed.blockExt2()[0].stickyMode() == McntExtDir.STICKY_ALL, "MBX2 record");
        expectReject(raw, b0 + 8, 1 << 6, "MBX2 unknown flag bit 6");

        // Malformed rejections.
        expectReject(raw, e0 + 8, -2, "MPOT duration < -1");
        expectRejectByte(raw, e0 + 13, (byte) 0x08, "MPOT bad effect flag");
        expectRejectByte(raw, p0 + 28, (byte) 1, "MPOT non-contiguous / orphan effect");
        expectReject(raw, x0 + 24, 1 << 12, "MENX unknown flag");
        expectRejectByte(raw, x0 + 32, (byte) 128, "MENX defaultSize > 127");
        expectRejectByte(raw, x0 + 33, (byte) 8, "MENX minSize > maxSize");
        expectRejectByte(raw, x0 + 35, (byte) 1, "MENX reserved != 0");
        expectReject(raw, x0 + 36, Float.floatToRawIntBits(Float.NaN), "MENX NaN scale");
        expectReject(raw, x0 + 36, Float.floatToRawIntBits(17.0f), "MENX scale > 16");
        byte[] dup = raw.clone();
        ByteBuffer.wrap(dup).order(ByteOrder.LITTLE_ENDIAN).putLong(p1, hA);
        boolean dupRej = false;
        try { McntExtDir.parse(dup); } catch (IllegalArgumentException expected) { dupRej = true; }
        check(dupRej, "MPOT duplicate hash rejected");
    }

    private static void expectReject(byte[] orig, int off, int val, String label) {
        byte[] copy = orig.clone();
        ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN).putInt(off, val);
        boolean rej = false;
        try { McntExtDir.parse(copy); } catch (IllegalArgumentException expected) { rej = true; }
        check(rej, label);
    }

    private static void expectRejectByte(byte[] orig, int off, byte val, String label) {
        byte[] copy = orig.clone();
        copy[off] = val;
        boolean rej = false;
        try { McntExtDir.parse(copy); } catch (IllegalArgumentException expected) { rej = true; }
        check(rej, label);
    }

    private static void testStickyMatrix() {
        int NONE = McntExtDir.STICKY_NONE;
        int ALL = McntExtDir.STICKY_ALL;
        int SELF = McntExtDir.STICKY_SELF_ONLY;
        int NOT_SELF = McntExtDir.STICKY_NOT_SELF;
        int GA = McntExtDir.STICKY_GROUP_A;
        int GB = McntExtDir.STICKY_GROUP_B;

        // Symmetry across all 10 block classes (stone, slime, honey, ALL, SELF, NOT_SELF, GA..GD).
        int[] modes = { NONE, NONE, NONE, ALL, SELF, NOT_SELF, GA, GB, McntExtDir.STICKY_GROUP_C, McntExtDir.STICKY_GROUP_D };
        for (int i = 0; i < modes.length; i++) {
            for (int j = 0; j < modes.length; j++) {
                boolean ab = Mc264BlockExtras.canStickModes(modes[i], modes[j], i == j, i == 1, i == 2, j == 1, j == 2);
                boolean ba = Mc264BlockExtras.canStickModes(modes[j], modes[i], i == j, j == 1, j == 2, i == 1, i == 2);
                check(ab == ba, "sticky symmetry " + i + "," + j);
            }
        }
        // Key semantics.
        check(!Mc264BlockExtras.canStickModes(NONE, NONE, true, false, false, false, false), "stone+stone");
        check(Mc264BlockExtras.canStickModes(ALL, NONE, false, false, false, true, false), "ALL+slime");
        check(Mc264BlockExtras.canStickModes(ALL, NONE, false, false, false, false, true), "ALL+honey");
        check(Mc264BlockExtras.canStickModes(ALL, GA, false, false, false, false, false), "ALL+GA");
        check(Mc264BlockExtras.canStickModes(SELF, SELF, true, false, false, false, false), "SELF+same");
        check(!Mc264BlockExtras.canStickModes(SELF, SELF, false, false, false, false, false), "SELF+other SELF");
        check(!Mc264BlockExtras.canStickModes(SELF, NONE, false, false, false, false, false), "SELF+stone");
        check(!Mc264BlockExtras.canStickModes(SELF, ALL, false, false, false, false, false), "SELF+ALL");
        check(!Mc264BlockExtras.canStickModes(NOT_SELF, NOT_SELF, true, false, false, false, false), "NOT_SELF+same");
        check(Mc264BlockExtras.canStickModes(NOT_SELF, NONE, false, false, false, false, false), "NOT_SELF+stone");
        check(Mc264BlockExtras.canStickModes(NOT_SELF, NONE, false, false, false, true, false), "NOT_SELF+slime");
        check(Mc264BlockExtras.canStickModes(GA, NONE, false, false, false, false, false), "GA+stone");
        check(Mc264BlockExtras.canStickModes(GA, GA, false, false, false, false, false), "GA+GA");
        check(!Mc264BlockExtras.canStickModes(GA, GB, false, false, false, false, false), "GA+GB");
        check(!Mc264BlockExtras.canStickModes(GA, NONE, false, false, false, true, false), "GA+slime");
        check(!Mc264BlockExtras.canStickModes(GA, NONE, false, false, false, false, true), "GA+honey");
    }

    private static void testTraitsAndMtr1() {
        int eid = 777;
        try {
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_USE_ITEM_SPEED_MULT, 2.0f), "set useSpd 1");
            check(Mc264EntityTraits.setScalar(2, eid, WearablesCodec.TRAIT_STAT_USE_ITEM_SPEED_MULT, 3.0f), "set useSpd 2");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_BOUNCY, 0.8f), "set bouncy 1");
            check(Mc264EntityTraits.setScalar(2, eid, WearablesCodec.TRAIT_STAT_BOUNCY, 1.1f), "set bouncy 2");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_JUMP_COUNT, 1.0f), "set jump 1");
            check(Mc264EntityTraits.setScalar(2, eid, WearablesCodec.TRAIT_STAT_JUMP_COUNT, 2.0f), "set jump 2");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_PROTECTION_CAP, 3.0f), "set protCap 1");
            check(Mc264EntityTraits.setScalar(2, eid, WearablesCodec.TRAIT_STAT_PROTECTION_CAP, 3.0f), "set protCap 2");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_CRITICAL_DAMAGE_MULT, 1.5f), "set crit");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_KNOCKBACK_MULT, 0.5f), "set kb");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_GOOD_EFFECT_DURATION_MULT, 2.0f), "set goodEff");
            check(Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_BAD_EFFECT_DURATION_MULT, 0.25f), "set badEff");
            check(!Mc264EntityTraits.setScalar(1, eid, 22, 1.0f), "reject stat 22");
            check(!Mc264EntityTraits.setScalar(1, eid, WearablesCodec.TRAIT_STAT_BOUNCY, Float.NaN), "reject NaN");

            Mc264EntityTraits.MergedScalars m = Mc264EntityTraits.serverScalarsOf(eid);
            check(near(m.useItemSpeedMult(), 5.0f), "useSpd clamped 5.0");
            check(near(m.bouncy(), 1.1f), "bouncy max 1.1");
            check(m.jumpCount() == 3, "jumpCount sum 3");
            check(near(m.protectionCapBonus(), 4.75f), "protCap clamped 4.75");
            check(near(m.criticalDamageMult(), 1.5f), "crit 1.5");
            check(near(m.knockbackMult(), 0.5f), "kb 0.5");
            check(near(m.goodEffectDurationMult(), 2.0f), "goodEff 2.0");
            check(near(m.badEffectDurationMult(), 0.25f), "badEff 0.25");

            // MTR1 52 B round-trip and legacy 40 B acceptance.
            int mask = WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY;
            byte[] pkt = Mc264EntityTraits.encodeMtr1(eid, mask, m);
            check(pkt.length == 56, "MTR1 56 B");
            check(near(Float.intBitsToFloat(WearablesCodec.le32(pkt, 44)), 5.0f), "MTR1[44] useSpd");
            check(near(Float.intBitsToFloat(WearablesCodec.le32(pkt, 48)), 1.1f), "MTR1[48] bouncy");
            check(near(Float.intBitsToFloat(WearablesCodec.le32(pkt, 52)), 3.0f), "MTR1[52] jumpCount");
            check(Mc264EntityTraits.onClientTraitsPayload(pkt), "MTR1 56 B decode");
            check(Mc264EntityTraits.remoteTraitMaskOf(eid) == mask, "MTR1 remote mask");
            check(Mc264EntityTraits.onClientTraitsPayload(Arrays.copyOf(pkt, 40)), "MTR1 legacy 40 B decode");
            check(Mc264EntityTraits.onClientTraitsPayload(Arrays.copyOf(pkt, 44)), "MTR1 legacy 44 B decode");
            check(!Mc264EntityTraits.onClientTraitsPayload(Arrays.copyOf(pkt, 48)), "MTR1 48 B rejected");
            check(Mc264EntityTraits.onClientTraitsPayload(
                Mc264EntityTraits.encodeMtr1(eid, 0, Mc264EntityTraits.MergedScalars.DEFAULT)), "MTR1 clear");

            // Default magic absorb with null entity matches vanilla 20/25 = 80% cap.
            check(near(Mc264EntityTraits.applyMagicAbsorb(100.0f, 30.0f, null), 20.0f), "vanilla EPF cap 20");
            check(near(Mc264EntityTraits.applyMagicAbsorb(100.0f, 10.0f, null), 60.0f), "vanilla EPF 10");
            check(near(Mc264EntityTraits.scaleCriticalFactor(1.5f, null), 1.5f), "crit null");
            check(Math.abs(Mc264EntityTraits.scaleKnockback(0.4, null) - 0.4) < 1e-9, "kb null");
        } finally {
            Mc264EntityTraits.clearScalarsForSlot(1);
            Mc264EntityTraits.clearScalarsForSlot(2);
        }
    }

    private static void testSyncEntitySetSizeValidation() {
        byte[] in = new byte[16];
        byte[] out = new byte[1];
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 12, out, 1) == -1, "short inLen");
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 16, out, 0) == -1, "short outCap");
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 16, out, 1) == -1, "zero entity");
        PlayerOpsCodec.putLe64(in, 0, 42L);
        PlayerOpsCodec.putLe32(in, 8, 0);
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 16, out, 1) == -1, "size 0");
        PlayerOpsCodec.putLe32(in, 8, 128);
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 16, out, 1) == -1, "size 128");
        PlayerOpsCodec.putLe32(in, 8, 4);
        PlayerOpsCodec.putLe32(in, 12, 2);
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 16, out, 1) == -1, "bad reset flag");
        PlayerOpsCodec.putLe32(in, 12, 1);
        out[0] = 9;
        check(Mc264EntityBases.syncEntitySetSize(null, null, in, 16, out, 1) == 1 && out[0] == 0, "valid null srv -> 0");
    }

    private static void testFlowerPotTrackerAndFluidFlip() {
        Map<Object, Object> backing = new IdentityHashMap<>();
        Object kVanilla = new Object();
        Object vVanilla = new Object();
        Object kMod = new Object();
        Object vMod = new Object();
        backing.put(kVanilla, vVanilla);
        Mc264FlowerPots.onFlowerPotClinit(backing);
        Mc264FlowerPots.captureVanillaOnce();
        backing.put(kMod, vMod);
        backing.put(kVanilla, vMod);
        Mc264FlowerPots.revertToVanilla();
        check(backing.size() == 1 && backing.get(kVanilla) == vVanilla && !backing.containsKey(kMod),
            "FlowerPot revert restores vanilla and removes mod entry");
    }

    private static void testFluidFlip() {
        BakedQuad q = new BakedQuad(
            new Vector3f(0f, 0.875f, 0f),
            new Vector3f(0f, 0.875f, 1f),
            new Vector3f(1f, 0.5f, 1f),
            new Vector3f(1f, 0.5f, 0f),
            10L, 20L, 30L, 40L,
            Direction.UP, null
        );
        BakedQuad fq = Mc264FluidsClient.flipFluidQuadY(q);
        check(fq.direction() == Direction.DOWN, "flip UP -> DOWN");
        check(near(fq.position0().y(), 0.125f) && near(fq.position1().y(), 0.5f)
            && near(fq.position2().y(), 0.5f) && near(fq.position3().y(), 0.125f), "flip Y coords & winding");
        check(fq.packedUV0() == 10L && fq.packedUV1() == 40L && fq.packedUV2() == 30L && fq.packedUV3() == 20L,
            "flip UV winding (0,3,2,1)");
        BakedQuad ffq = Mc264FluidsClient.flipFluidQuadY(fq);
        check(ffq.direction() == Direction.UP && near(ffq.position2().y(), 0.5f) && ffq.packedUV1() == 20L,
            "double flip is identity");
        BakedQuad side = new BakedQuad(
            new Vector3f(0f, 0f, 0f), new Vector3f(0f, 1f, 0f),
            new Vector3f(1f, 1f, 0f), new Vector3f(1f, 0f, 0f),
            1L, 2L, 3L, 4L, Direction.NORTH, null
        );
        check(Mc264FluidsClient.flipFluidQuadY(side).direction() == Direction.NORTH, "side dir preserved");
    }

    public static void main(String[] args) {
        testConstants();
        testMpotAndMenxParse();
        testStickyMatrix();
        testTraitsAndMtr1();
        testSyncEntitySetSizeValidation();
        testFlowerPotTrackerAndFluidFlip();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testFluidFlip();
            check(Mc264Potions.registerPotions(null, null) == 0, "null potions noop");
            check(Mc264Potions.registerPotions(new McntExtDir.PotionDef[0], null) == 0, "empty potions noop");
        }
        System.out.println("[Mc264PillarQPr2Test] OK (" + checks + " checks, runtimeCp=" + rt + ")");
    }
}
