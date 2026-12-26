package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Unit tests for Pillar P PR 3 ({@code GAP-JDT-01..08}, {@code GAP-IF-01/02}, {@code GAP-TC-07}):
 * constants, {@code MITD} v2 dual stacked item bars (plus v1 backwards-compat & fail-closed checks),
 * {@code entity_save_nbt} tag stripping, per-slot {@code ENT_CTRL_*} merge & cleanup,
 * {@code setTarget} ignore rules & {@code TRAIT_STAT_MOB_DETECT_RANGE_MULT},
 * {@code TRAIT_PHASE_WALLS} floor math & {@code activePhaseCount},
 * {@code TRAIT_NO_AIR_MINE_PENALTY} / {@code TRAIT_STAT_BREAK_SPEED_MULT} {@code MTR1} round-trip,
 * and {@code MTR1_FLAG_BREAK_POS} per-player per-position break-speed overrides.
 */
public final class Mc264PillarPPr3Test {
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

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1e-4f;
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarPPr3Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        testConstants();
        try {
            testEntitySaveStrip();
        } catch (NoClassDefFoundError | ExceptionInInitializerError ex) {
            System.out.println("[Mc264PillarPPr3Test] NOTE: skipped CompoundTag strip check (compile-only CP)");
        }
        testEntityFlagsMergeAndClear();
        testTargetIgnoreAndDetectRange();
        testTraitsScalarsAndMtr1();
        testBreakPosOverridesAndMtr1();
        testPhaseFloorMath();
        testMitdV2DecodeAndFailClosed();
        testSyncCallGuards();
        if (hasBootstrapRuntimeDeps()) {
            InvisibleBootstrapChecks.run();
        } else {
            System.out.println("[Mc264PillarPPr3Test] NOTE: skipped InvisibleBootstrapChecks (compile-only MARROW_MC264_CP)");
        }
        System.out.println("[Mc264PillarPPr3Test] PASS (" + checks + " checks)");
    }

    private static void testConstants() {
        checkEq(511, CombatEntityCodec.SYNC_OP_ENTITY_SAVE_NBT, "SYNC_OP_ENTITY_SAVE_NBT");
        checkEq(512, CombatEntityCodec.SYNC_OP_TICK_BLOCK_ENTITY, "SYNC_OP_TICK_BLOCK_ENTITY");
        checkEq(513, CombatEntityCodec.SYNC_OP_ENTITY_SET_FLAGS, "SYNC_OP_ENTITY_SET_FLAGS");
        checkEq(514, CombatEntityCodec.SYNC_OP_ENTITY_SET_TARGET, "SYNC_OP_ENTITY_SET_TARGET");
        checkEq(515, CombatEntityCodec.SYNC_OP_ENTITY_SET_AIR_SUPPLY, "SYNC_OP_ENTITY_SET_AIR_SUPPLY");
        checkEq(516, CombatEntityCodec.SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT, "SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT");
        for (int op = 511; op <= 516; op++) {
            check(CombatEntityCodec.isCombatEntitySyncOp(op), "op " + op + " in CombatEntityCodec range");
        }
        checkEq(0x1F, CombatEntityCodec.ENTITY_SAVE_FLAGS_MASK, "ENTITY_SAVE_FLAGS_MASK");
        checkEq(65_536, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "ENTITY_SAVE_SNBT_MAX_BYTES");
        checkEq(256, CombatEntityCodec.TICK_BE_MAX_PER_CALL, "TICK_BE_MAX_PER_CALL");
        checkEq(1 << 4, CombatEntityCodec.ENT_CTRL_INVISIBLE, "ENT_CTRL_INVISIBLE");
        checkEq(0x1F, CombatEntityCodec.ENT_CTRL_FLAGS_MASK, "ENT_CTRL_FLAGS_MASK");
        checkEq(3, HostCallCodec.CRAFT_KIND_SMITHING, "CRAFT_KIND_SMITHING");
        checkEq(4, HostCallCodec.CRAFT_KIND_FUEL_CONSUME, "CRAFT_KIND_FUEL_CONSUME");
        checkEq(1 << 2, HostCallCodec.BE_FLAG_HAS_TICKER, "BE_FLAG_HAS_TICKER");
        checkEq(1 << 20, ServerEventCodec.ED_FLAG_NO_AI, "ED_FLAG_NO_AI");
        checkEq(1 << 21, ServerEventCodec.ED_FLAG_NO_GRAVITY, "ED_FLAG_NO_GRAVITY");
        checkEq(1 << 22, ServerEventCodec.ED_FLAG_SILENT, "ED_FLAG_SILENT");
        checkEq(1 << 19, WearablesCodec.TRAIT_PHASE_WALLS, "TRAIT_PHASE_WALLS");
        checkEq(1 << 20, WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY, "TRAIT_NO_AIR_MINE_PENALTY");
        checkEq((1 << 21) - 1, WearablesCodec.TRAIT_MASK, "TRAIT_MASK 21 bits");
        checkEq(12, WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT, "TRAIT_STAT_MOB_DETECT_RANGE_MULT");
        checkEq(13, WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT, "TRAIT_STAT_BREAK_SPEED_MULT");
        checkEq(21, WearablesCodec.TRAIT_STAT_MAX, "TRAIT_STAT_MAX");
        check(WearablesCodec.traitStatDefault(12) == 1.0f, "detect mult default 1.0");
        check(WearablesCodec.traitStatDefault(13) == 1.0f, "break speed mult default 1.0");
        checkEq(1 << 19, ItemExtras.FLAG_DYNAMIC_FUEL, "FLAG_DYNAMIC_FUEL");
        checkEq(1 << 20, ItemExtras.FLAG_ITEM_ENTITY_FLUID_EVENT, "FLAG_ITEM_ENTITY_FLUID_EVENT");
        checkEq((1 << 22) - 1, ItemExtras.FLAGS_MASK, "ItemExtras.FLAGS_MASK 22 bits");
        checkEq(2, ItemDisplay.VERSION_V2, "MITD VERSION_V2");
        checkEq(1 << 3, ItemDisplay.BAR_FLAG_SECONDARY_ROW, "BAR_FLAG_SECONDARY_ROW");
        checkEq(15, ItemDisplay.BAR_FLAGS_MASK, "BAR_FLAGS_MASK");
        checkEq(5, HostCoreRuntime.ENTITY_EVENT_ITEM_IN_FLUID, "ENTITY_EVENT_ITEM_IN_FLUID");
        checkEq(1, HostCoreRuntime.ITEM_FLUID_FLAG_WATER, "ITEM_FLUID_FLAG_WATER");
        checkEq(2, HostCoreRuntime.ITEM_FLUID_FLAG_LAVA, "ITEM_FLUID_FLAG_LAVA");
        checkEq(4, HostCoreRuntime.ITEM_FLUID_FLAG_SOURCE, "ITEM_FLUID_FLAG_SOURCE");
    }

    private static void testEntitySaveStrip() {
        CompoundTag t = new CompoundTag();
        t.putString("id", "minecraft:sheep");
        t.putByte("Color", (byte) 14);
        t.putString("UUID", "u");
        t.putString("Pos", "p");
        t.putString("Motion", "m");
        t.putString("Rotation", "r");
        t.putFloat("fall_distance", 3.0f);
        t.putInt("PortalCooldown", 10);
        t.putString("Passengers", "x");
        t.putString("Inventory", "i");
        t.putString("equipment", "e");
        t.putString("active_effects", "a");
        t.putString("ActiveEffects", "A");
        Mc264EntityControl.stripEntitySaveTag(t, CombatEntityCodec.ENTITY_SAVE_STRIP_UUID
            | CombatEntityCodec.ENTITY_SAVE_STRIP_POS);
        check(!t.contains("UUID") && !t.contains("Pos") && !t.contains("Motion")
            && !t.contains("Rotation") && !t.contains("fall_distance") && !t.contains("PortalCooldown"),
            "UUID + Pos stripped");
        check(t.contains("Passengers") && t.contains("Inventory") && t.contains("active_effects"),
            "unselected keys preserved");
        Mc264EntityControl.stripEntitySaveTag(t, CombatEntityCodec.ENTITY_SAVE_STRIP_PASSENGERS
            | CombatEntityCodec.ENTITY_SAVE_STRIP_INVENTORY
            | CombatEntityCodec.ENTITY_SAVE_STRIP_EFFECTS);
        check(!t.contains("Passengers") && !t.contains("Inventory") && !t.contains("equipment")
            && !t.contains("active_effects") && !t.contains("ActiveEffects"), "remaining keys stripped");
        check(t.contains("id") && t.getByteOr("Color", (byte) 0) == 14, "id and Color preserved");
    }

    private static void testEntityFlagsMergeAndClear() {
        Mc264EntityControl.resetServer();
        try {
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7, 1, 1, 0), "reject overlapping set/clear");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7,
                CombatEntityCodec.ENT_CTRL_INVISIBLE, CombatEntityCodec.ENT_CTRL_INVISIBLE, 0),
                "reject overlapping INVISIBLE");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7, 1 << 5, 0, 0), "reject unknown set flag bit");
            checkEq(-1, Mc264EntityControl.setFlagsForTest(1, 7, 0, 1 << 5, 0), "reject unknown clear flag bit");
            checkEq(1, Mc264EntityControl.setFlagsForTest(1, 7, CombatEntityCodec.ENT_CTRL_NO_AI, 0, 0), "slot 1 NO_AI");
            checkEq(3, Mc264EntityControl.setFlagsForTest(2, 7,
                CombatEntityCodec.ENT_CTRL_NO_AI | CombatEntityCodec.ENT_CTRL_NO_GRAVITY, 0, 0), "slot 2 NO_AI+NO_GRAV");
            checkEq(3 | CombatEntityCodec.ENT_CTRL_INVISIBLE, Mc264EntityControl.setFlagsForTest(1, 7,
                CombatEntityCodec.ENT_CTRL_INVISIBLE, 0, CombatEntityCodec.ENT_CTRL_INVISIBLE),
                "slot 1 INVISIBLE with baseline");
            checkEq(CombatEntityCodec.ENT_CTRL_INVISIBLE, Mc264EntityControl.baselineBitsForTest(7),
                "INVISIBLE baseline captured");
            Mc264EntityControl.clearSlot(null, null, 1);
            checkEq(3, Mc264EntityControl.mergedFlagsForTest(7), "slot 2 keeps NO_AI+NO_GRAV");
            checkEq(0, Mc264EntityControl.baselineBitsForTest(7), "INVISIBLE baseline released on slot 1 clear");
            Mc264EntityControl.clearSlot(null, null, 2);
            checkEq(0, Mc264EntityControl.mergedFlagsForTest(7), "evicted when all slots cleared");
        } finally {
            Mc264EntityControl.resetServer();
        }
    }

    private static void testTargetIgnoreAndDetectRange() {
        Mc264EntityControl.resetServer();
        try {
            check(Mc264EntityControl.putIgnoreRule(1, 100, 5, 200L), "add ignore rule");
            check(Mc264EntityControl.isTargetIgnored(100, 5, 199L), "ignored before expiry");
            check(!Mc264EntityControl.isTargetIgnored(100, 6, 199L), "other entity not ignored");
            check(!Mc264EntityControl.isTargetIgnored(100, 5, 200L), "expired at expireTick");
            check(Mc264EntityControl.putIgnoreRule(2, 101, 0, 500L), "wildcard ignore all");
            check(Mc264EntityControl.isTargetIgnored(101, 999, 10L), "wildcard ignores any target");
            Mc264EntityControl.clearSlot(null, null, 2);
            check(!Mc264EntityControl.isTargetIgnored(101, 999, 10L), "slot clear removes ignore");
            check(Mc264EntityControl.isBeyondDetectRange(100.0, 16.0, 0.5f), "10 > 8 vetoed");
            check(!Mc264EntityControl.isBeyondDetectRange(49.0, 16.0, 0.5f), "7 <= 8 allowed");
            check(!Mc264EntityControl.isBeyondDetectRange(10000.0, 16.0, 1.0f), "mult 1.0 never vetoes");
            check(Mc264EntityControl.isBeyondDetectRange(0.0, 16.0, 0.0f), "mult 0.0 always vetoes");
        } finally {
            Mc264EntityControl.resetServer();
        }
    }

    private static void testTraitsScalarsAndMtr1() {
        Mc264Attributes.clearAllTraitsForTest();
        Mc264EntityTraits.resetServer();
        Mc264EntityTraits.resetRemoteClient();
        try {
            checkEq(0, Mc264Attributes.activePhaseCount(), "initial phase count 0");
            check(Mc264Attributes.setTraitsForTest(1, 55, WearablesCodec.TRAIT_PHASE_WALLS, 0, 0, 0), "set phase");
            checkEq(1, Mc264Attributes.activePhaseCount(), "phase count 1");
            check(Mc264Attributes.setTraitsForTest(1, 55, WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY, 0, 0, 0), "set no-air");
            checkEq(1, Mc264Attributes.activePhaseCount(), "phase count still 1");
            check(Mc264Attributes.setTraitsForTest(1, 55, 0, WearablesCodec.TRAIT_PHASE_WALLS, 0, 0), "clear phase");
            checkEq(0, Mc264Attributes.activePhaseCount(), "phase count back to 0");
            check(!Mc264Attributes.setTraitsForTest(1, 55, 1 << 21, 0, 0, 0), "reject bit 21");

            check(Mc264EntityTraits.setScalar(1, 55, WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT, 0.5f), "detect 0.5");
            check(Mc264EntityTraits.setScalar(2, 55, WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT, 0.5f), "detect 0.5 #2");
            check(Mc264EntityTraits.setScalar(1, 55, WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT, 2.5f), "break 2.5");
            check(Mc264EntityTraits.setScalar(2, 55, WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT, 4.0f), "break 4.0");
            Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.serverScalarsOf(55);
            check(near(sc.mobDetectRangeMult(), 0.25f), "merged detect mult 0.25");
            check(near(sc.breakSpeedMult(), 10.0f), "merged break mult 10.0");

            byte[] pkt = Mc264EntityTraits.encodeMtr1(55, WearablesCodec.TRAIT_PHASE_WALLS, sc);
            checkEq(WearablesCodec.MTR1_SET_BYTES, pkt.length, "MTR1 44 B");
            check(Mc264EntityTraits.onClientTraitsPayload(pkt), "MTR1 decode");
            checkEq(1, Mc264EntityTraits.activeRemotePhaseCount(), "remote phase count 1");
            check(near(Mc264EntityTraits.remoteBreakSpeedMultForTest(55), 10.0f), "remote break mult 10.0");

            // Legacy 40-byte MTR1 frame still accepted with default breakSpeedMult = 1.0f.
            byte[] legacy = new byte[WearablesCodec.MTR1_SET_BYTES_V1];
            System.arraycopy(pkt, 0, legacy, 0, legacy.length);
            check(Mc264EntityTraits.onClientTraitsPayload(legacy), "legacy 40 B MTR1 accepted");
            check(near(Mc264EntityTraits.remoteBreakSpeedMultForTest(55), 1.0f), "legacy defaults break mult 1.0");

            byte[] clr = Mc264EntityTraits.encodeMtr1(55, 0, Mc264EntityTraits.MergedScalars.DEFAULT);
            check(Mc264EntityTraits.onClientTraitsPayload(clr), "MTR1 clear");
            checkEq(0, Mc264EntityTraits.activeRemotePhaseCount(), "remote phase count 0 after clear");
        } finally {
            Mc264Attributes.clearAllTraitsForTest();
            Mc264EntityTraits.resetServer();
            Mc264EntityTraits.resetRemoteClient();
        }
    }

    private static void testBreakPosOverridesAndMtr1() {
        Mc264EntityControl.resetServer();
        Mc264EntityControl.resetRemoteClient();
        try {
            check(Mc264EntityControl.setBreakPosForTest(1, 9, 0, 10, -60, 20, 0.5f), "set slot 1");
            check(Mc264EntityControl.setBreakPosForTest(2, 9, 0, 10, -60, 20, 0.5f), "set slot 2");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 10, -60, 20), 0.25f), "merged 0.25");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 11, -60, 20), 1.0f), "other pos 1.0");
            check(Mc264EntityControl.setBreakPosForTest(1, 9, 0, 10, -60, 20, 1.0f), "clear slot 1 via 1.0");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 10, -60, 20), 0.5f), "slot 2 remains");
            Mc264EntityControl.clearSlot(null, null, 2);
            check(near(Mc264EntityControl.lookupBreakPosMult(9, false, 0, 10, -60, 20), 1.0f), "cleared");

            byte[] frame = Mc264EntityControl.encodeBreakPosMtr1(9, 3, -1, 4, 64, -8, 10000.0f);
            checkEq(WearablesCodec.MTR1_BREAK_POS_BYTES, frame.length, "MTR1 break pos 36 B");
            check(Mc264EntityTraits.onClientTraitsPayload(frame), "MTR1 break pos decoded");
            check(near(Mc264EntityControl.lookupBreakPosMult(9, true, -1, 4, 64, -8), 10000.0f), "remote 10000x");
            Mc264EntityTraits.resetRemoteClient();
            check(near(Mc264EntityControl.lookupBreakPosMult(9, true, -1, 4, 64, -8), 1.0f), "remote reset clears");
        } finally {
            Mc264EntityControl.resetServer();
            Mc264EntityControl.resetRemoteClient();
        }
    }

    private static void testPhaseFloorMath() {
        // Standing on y=-60 (floor block y=-61 -> maxY=-60.0): keep floor.
        check(Mc264EntityTraits.isPhaseFloorShape(-60.0, -60.08, -60.0), "keep floor under feet");
        // Wall at y=-60 (maxY=-59.0) while standing on y=-60: phase through.
        check(!Mc264EntityTraits.isPhaseFloorShape(-59.0, -60.0, -60.0), "phase through wall at feet");
        // Wall at y=-59 (maxY=-58.0): phase through.
        check(!Mc264EntityTraits.isPhaseFloorShape(-58.0, -60.0, -60.0), "phase through wall at head");
        // Bottom slab at y=-60 (maxY=-59.5): keep for step-up.
        check(Mc264EntityTraits.isPhaseFloorShape(-59.5, -60.0, -60.0), "keep slab for step-up");
        // Falling fast from y=-59.0 toward floor maxY=-60.0 (expanded box.minY=-61.2): keep floor.
        check(Mc264EntityTraits.isPhaseFloorShape(-60.0, -61.2, -59.0), "keep floor when falling fast");
    }

    private static byte[] buildMitdMcnt(int version, int[] barItemIdx, int[] barFlags) {
        byte[] id = "jdt:time_wand".getBytes(StandardCharsets.UTF_8);
        byte[] k1 = "jdt:fe".getBytes(StandardCharsets.UTF_8);
        byte[] k2 = "jdt:fluid".getBytes(StandardCharsets.UTF_8);
        int poolLen = id.length + k1.length + k2.length;
        int itemOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = itemOff + ItemDef88.STRIDE;
        int mitdOff = (poolOff + poolLen + 7) & ~7;
        int barCount = barItemIdx.length;
        int total = mitdOff + ItemDisplay.HEADER_BYTES + barCount * ItemDisplay.BAR_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, ItemDisplay.CONTENT_FLAG_ITEM_DISPLAY);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(itemDir, itemOff);
        bb.putInt(itemDir + 4, 1);
        bb.putInt(itemDir + 8, ItemDef88.STRIDE);
        bb.putInt(ItemDisplay.MCNT_MITD_DIR_EXT_OFF, mitdOff);
        ItemDef88 def = new ItemDef88(
            0, "jdt:time_wand", Xxh64.hash("jdt:time_wand"), 0, id.length,
            1, 0, 0, 0, ItemDef88.ITEM_PLAIN, 0, 0,
            0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
            0, 0L, 0, 0, com.marrow.hostcore.McntDefs.CREATIVE_TAB_UNASSIGNED, 0);
        def.encodeRecord(raw, itemOff);
        // String pool
        System.arraycopy(id, 0, raw, poolOff, id.length);
        System.arraycopy(k1, 0, raw, poolOff + id.length, k1.length);
        System.arraycopy(k2, 0, raw, poolOff + id.length + k1.length, k2.length);
        // MITD header
        bb.putInt(mitdOff, ItemDisplay.MAGIC);
        bb.putShort(mitdOff + 4, (short) version);
        bb.putShort(mitdOff + 6, (short) 0);
        bb.putInt(mitdOff + 8, barCount);
        bb.putInt(mitdOff + 12, 0);
        for (int i = 0; i < barCount; i++) {
            int rec = mitdOff + ItemDisplay.HEADER_BYTES + i * ItemDisplay.BAR_STRIDE;
            boolean sec = (barFlags[i] & ItemDisplay.BAR_FLAG_SECONDARY_ROW) != 0;
            bb.putInt(rec, barItemIdx[i]);
            bb.put(rec + 4, (byte) ItemDisplay.BAR_VIS_ALWAYS);
            bb.put(rec + 5, (byte) ItemDisplay.BAR_COLOR_FIXED_RGB);
            bb.put(rec + 6, (byte) barFlags[i]);
            bb.putLong(rec + 8, sec ? 8000L : 100_000L);
            bb.putInt(rec + 16, sec ? 0x0033CCFF : 0x00FF3333);
            bb.putInt(rec + 24, sec ? id.length + k1.length : id.length);
            bb.putInt(rec + 28, sec ? k2.length : k1.length);
        }
        return raw;
    }

    private static void expectMitdReject(byte[] raw, String label) {
        boolean threw = false;
        try {
            ItemDef88.decodeTableFromMcnt(raw);
        } catch (IllegalArgumentException ex) {
            threw = true;
        }
        check(threw, "MITD rejects " + label);
    }

    private static void testMitdV2DecodeAndFailClosed() {
        // Dual bar (primary + secondary) in MITD v2.
        ItemDef88[] dual = ItemDef88.decodeTableFromMcnt(
            buildMitdMcnt(2, new int[] { 0, 0 }, new int[] { 0, ItemDisplay.BAR_FLAG_SECONDARY_ROW }));
        check(dual[0].display.hasBar() && dual[0].display.hasSecondaryBar(), "dual bars decoded");
        check("jdt:fe".equals(dual[0].display.bar.valueKey()), "primary key");
        check("jdt:fluid".equals(dual[0].display.secondaryBar.valueKey()), "secondary key");
        checkEq(0x0033CCFF, dual[0].display.secondaryBar.fixedRgb(), "secondary color");
        check(dual[0].display.secondaryBar.secondaryRow(), "secondaryRow() true");

        // Secondary-only bar in MITD v2.
        ItemDef88[] secOnly = ItemDef88.decodeTableFromMcnt(
            buildMitdMcnt(2, new int[] { 0 }, new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW }));
        check(!secOnly[0].display.hasBar() && secOnly[0].display.hasSecondaryBar(), "secondary-only decoded");

        // Fail-closed cases.
        expectMitdReject(buildMitdMcnt(1, new int[] { 0 }, new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW }),
            "v1 with SECONDARY_ROW");
        expectMitdReject(buildMitdMcnt(1, new int[] { 0, 0 }, new int[] { 0, 0 }), "v1 duplicate item_idx");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0, 0 }, new int[] { 0, 0 }), "v2 duplicate primary");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0, 0 },
            new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW, 0 }), "v2 secondary before primary");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0, 0 },
            new int[] { ItemDisplay.BAR_FLAG_SECONDARY_ROW, ItemDisplay.BAR_FLAG_SECONDARY_ROW }), "v2 duplicate secondary");
        expectMitdReject(buildMitdMcnt(3, new int[] { 0 }, new int[] { 0 }), "v3 unsupported");
        expectMitdReject(buildMitdMcnt(2, new int[] { 0 }, new int[] { 1 << 4 }), "unknown bar flag");
    }

    private static void testSyncCallGuards() {
        byte[] out = new byte[16];
        checkEq(-2, Mc264EntityControl.syncEntitySaveNbt(null, null, new byte[8], 8, out, 16), "save_nbt bad len");
        checkEq(8, Mc264EntityControl.syncEntitySaveNbt(null, null, new byte[16], 16, out, 16), "save_nbt null srv -> -1");
        checkEq(-1L, com.marrow.hostcore.PlayerOpsCodec.le64(out, 0), "save_nbt returns -1");
        checkEq(2, Mc264EntityControl.syncTickBlockEntity(null, null, new byte[20], 20, out, 16), "tick_be null srv -> 0");
        checkEq(0, WearablesCodec.le16u(out, 0), "tick_be returns 0");
        checkEq(1, Mc264EntityControl.syncEntitySetFlags(null, null, new byte[20], 20, out, 16), "set_flags null -> false");
        checkEq(0, out[0], "set_flags false");
        byte[] badFlags = new byte[20];
        ByteBuffer.wrap(badFlags).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 1).putLong(4, (1L << 32) | 7L).putInt(12, 1 << 5).putInt(16, 0);
        out[0] = 1;
        checkEq(1, Mc264EntityControl.syncEntitySetFlags(null, null, badFlags, 20, out, 16), "set_flags bit 5 -> false");
        checkEq(0, out[0], "set_flags bit 5 false");
        checkEq(1, Mc264EntityControl.syncEntitySetTarget(null, null, new byte[32], 32, out, 16), "set_target null -> false");
        checkEq(0, out[0], "set_target false");
        checkEq(1, Mc264EntityControl.syncEntitySetAirSupply(null, null, new byte[12], 12, out, 16), "set_air null -> false");
        checkEq(0, out[0], "set_air false");
        checkEq(1, Mc264EntityControl.syncPlayerSetBreakSpeedMult(null, null, new byte[32], 32, out, 16), "break_pos null -> false");
        checkEq(0, out[0], "break_pos false");
    }

    /** Isolated so compile-only {@code MARROW_MC264_CP} never loads {@code Bootstrap} or entities. */
    private static final class InvisibleBootstrapChecks {
        private static Object unsafe;
        private static int nextEntityId = 2000;

        private static final class TestServerLevel extends ServerLevel {
            TestServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return nextEntityId++;
            }
        }

        private static <T> T alloc(Class<T> cls) throws Exception {
            return cls.cast(Class.forName("sun.misc.Unsafe")
                .getMethod("allocateInstance", Class.class).invoke(unsafe, cls));
        }

        private static void setField(Object o, Class<?> c, String name, Object val) throws Exception {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        private static CompoundTag saveAdditional(Entity e, Class<?> owner, HolderLookup.Provider lookup) throws Exception {
            TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, lookup);
            Method m = owner.getDeclaredMethod("addAdditionalSaveData", ValueOutput.class);
            m.setAccessible(true);
            m.invoke(e, out);
            return out.buildResult();
        }

        private static void readAdditional(Entity e, Class<?> owner, HolderLookup.Provider lookup, CompoundTag tag) throws Exception {
            ValueInput in = TagValueInput.create(ProblemReporter.DISCARDING, lookup, tag);
            Method m = owner.getDeclaredMethod("readAdditionalSaveData", ValueInput.class);
            m.setAccessible(true);
            m.invoke(e, in);
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);

            ServerLevel lvl = alloc(TestServerLevel.class);
            setField(lvl, Level.class, "isClientSide", false);
            setField(lvl, Level.class, "random", RandomSource.create(1L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();

            int inv = CombatEntityCodec.ENT_CTRL_INVISIBLE;
            Mc264EntityControl.resetServer();
            try {
                // 1. ItemFrame (non-living, non-Mob): set, NBT save/reload, and post-restart untracked clear.
                ItemFrame frame = new ItemFrame(lvl, new BlockPos(0, 64, 0), Direction.NORTH);
                frame.setId(501);
                check(!frame.isInvisible(), "ItemFrame starts visible");
                check(Mc264EntityControl.applyEntityFlags(1, frame, inv, 0), "ItemFrame set INVISIBLE");
                check(frame.isInvisible(), "ItemFrame isInvisible after set");
                check((Mc264EntityControl.readFlagBits(frame) & inv) != 0, "ItemFrame readFlagBits INVISIBLE");
                check(!Mc264EntityControl.applyEntityFlags(1, frame, 1 << 5, 0), "ItemFrame rejects bit 5");
                check(!Mc264EntityControl.applyEntityFlags(1, frame, inv, inv), "ItemFrame rejects overlap");

                CompoundTag frameTag = saveAdditional(frame, ItemFrame.class, lookup);
                check(frameTag.getBooleanOr("Invisible", false), "ItemFrame saves Invisible:true");

                // Simulate server stop (resetServer drops map without reverting entity) + reload.
                Mc264EntityControl.resetServer();
                check(frame.isInvisible(), "resetServer leaves ItemFrame invisible");
                ItemFrame reloadedFrame = new ItemFrame(lvl, new BlockPos(0, 64, 0), Direction.NORTH);
                reloadedFrame.setId(502);
                readAdditional(reloadedFrame, ItemFrame.class, lookup, frameTag);
                check(reloadedFrame.isInvisible(), "ItemFrame reloads Invisible:true");
                check(Mc264EntityControl.applyEntityFlags(1, reloadedFrame, 0, inv),
                    "untracked explicit clear on reloaded ItemFrame");
                check(!reloadedFrame.isInvisible(), "reloaded ItemFrame visible after clear");

                // 2. GlowItemFrame inherits ItemFrame save/load of Invisible.
                GlowItemFrame glow = new GlowItemFrame(lvl, new BlockPos(1, 64, 0), Direction.SOUTH);
                glow.setId(503);
                check(Mc264EntityControl.applyEntityFlags(1, glow, inv, 0), "GlowItemFrame set INVISIBLE");
                CompoundTag glowTag = saveAdditional(glow, ItemFrame.class, lookup);
                check(glowTag.getBooleanOr("Invisible", false), "GlowItemFrame saves Invisible:true");
                GlowItemFrame reloadedGlow = new GlowItemFrame(lvl, new BlockPos(1, 64, 0), Direction.SOUTH);
                reloadedGlow.setId(504);
                readAdditional(reloadedGlow, ItemFrame.class, lookup, glowTag);
                check(reloadedGlow.isInvisible(), "GlowItemFrame reloads Invisible:true");

                // 3. ArmorStand: set, survives updateInvisibilityStatus, persists in NBT, multi-slot merge, baseline.
                ArmorStand stand = new ArmorStand(EntityTypes.ARMOR_STAND, lvl);
                stand.setId(505);
                check(Mc264EntityControl.applyEntityFlags(1, stand, inv, 0), "ArmorStand slot 1 set INVISIBLE");
                check(Mc264EntityControl.applyEntityFlags(2, stand, inv, 0), "ArmorStand slot 2 set INVISIBLE");
                Method standUpdate = ArmorStand.class.getDeclaredMethod("updateInvisibilityStatus");
                standUpdate.setAccessible(true);
                standUpdate.invoke(stand);
                check(stand.isInvisible(), "ArmorStand stays invisible after updateInvisibilityStatus");

                CompoundTag standTag = saveAdditional(stand, ArmorStand.class, lookup);
                check(standTag.getBooleanOr("Invisible", false), "ArmorStand saves Invisible:true");
                ArmorStand reloadedStand = new ArmorStand(EntityTypes.ARMOR_STAND, lvl);
                reloadedStand.setId(506);
                readAdditional(reloadedStand, ArmorStand.class, lookup, standTag);
                check(reloadedStand.isInvisible(), "ArmorStand reloads Invisible:true");
                check(Mc264EntityControl.applyEntityFlags(1, reloadedStand, inv, 0),
                    "claim INVISIBLE on already-invisible ArmorStand");
                checkEq(inv, Mc264EntityControl.baselineBitsForTest(506),
                    "already-invisible ArmorStand captures INVISIBLE baseline");
                check(Mc264EntityControl.applyEntityFlags(1, reloadedStand, 0, inv),
                    "explicit clear on already-invisible ArmorStand");
                check(!reloadedStand.isInvisible(), "explicit clear turns ArmorStand visible");
                checkEq(0, Mc264EntityControl.baselineBitsForTest(506),
                    "explicit clear drops ArmorStand baseline");

                check(Mc264EntityControl.applyEntityFlags(1, stand, 0, inv), "ArmorStand slot 1 clear");
                check(stand.isInvisible(), "ArmorStand stays invisible while slot 2 holds INVISIBLE");
                check(Mc264EntityControl.applyEntityFlags(2, stand, 0, inv), "ArmorStand slot 2 clear");
                check(!stand.isInvisible(), "ArmorStand visible once both slots clear");

                // 4. Non-ArmorStand LivingEntity (Zombie): setInvisible works, no Invisible NBT,
                //    updateInvisibilityStatus resets it when no invisibility effect is active.
                ClientLevel mobLvl = alloc(ClientLevel.class);
                setField(mobLvl, Level.class, "isClientSide", false);
                setField(mobLvl, Level.class, "random", RandomSource.create(2L));
                setField(mobLvl, Level.class, "dimension", Level.OVERWORLD);
                Zombie zombie = new Zombie(EntityTypes.ZOMBIE, mobLvl);
                zombie.setId(507);
                check(Mc264EntityControl.applyEntityFlags(1, zombie, inv, 0), "Zombie set INVISIBLE");
                check(zombie.isInvisible(), "Zombie isInvisible after set");
                TagValueOutput zOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, lookup);
                zombie.saveWithoutId(zOut);
                check(!zOut.buildResult().contains("Invisible"), "base Entity/Zombie does not save Invisible tag");
                Method livingUpdate = LivingEntity.class.getDeclaredMethod("updateInvisibilityStatus");
                livingUpdate.setAccessible(true);
                livingUpdate.invoke(zombie);
                check(!zombie.isInvisible(), "Zombie updateInvisibilityStatus recomputes from active effects");

                // 5. Rejects null, removed entities, and players.
                check(!Mc264EntityControl.applyEntityFlags(1, null, inv, 0), "reject null entity");
                frame.setRemoved(Entity.RemovalReason.DISCARDED);
                check(!Mc264EntityControl.applyEntityFlags(1, frame, inv, 0), "reject removed entity");
                ServerPlayer player = alloc(ServerPlayer.class);
                check(!Mc264EntityControl.applyEntityFlags(1, player, inv, 0), "reject ServerPlayer");
            } finally {
                Mc264EntityControl.resetServer();
            }
        }
    }
}