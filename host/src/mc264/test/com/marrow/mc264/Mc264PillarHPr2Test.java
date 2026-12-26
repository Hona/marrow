package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.PublishedSlotTable;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.JsonOps;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Unit tests for Pillar H PR 2: {@link WearablesCodec} and {@link PublishedSlotTable} sync-op
 * disjointness, {@code MCRT} custom criterion-trigger parsing, {@link Mc264Wearables} attachment
 * decoding and slot cleanup, {@link Mc264Attributes} trait merging and cleanup, and (when full
 * runtime jars are present) {@code minecraft:attribute} in {@link Mc264RegistryIds} and
 * {@link Mc264Attributes.MarrowCriterionTrigger} JSON codec matching.
 */
public final class Mc264PillarHPr2Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "org/apache/commons/lang3/StringEscapeUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarHPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        testSyncOpDisjointnessAndFlags();
        testMcrtParseAndReject();
        testWearablesTableAndDecode();
        testHeldItemTintTableAndRendering();
        testTraitsMergeAndCleanup();

        ClassLoader cl = Mc264PillarHPr2Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                hasRuntime = false;
                break;
            }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
            testRegistryIdsIncludesAttribute();
            testCriterionTriggerCodec(reloadable);
            testHeldItemTintQuadsAndDispatch();
            testHeldItemTintTranslucentSheets();
            System.out.println("[Mc264PillarHPr2Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarHPr2Test] PASS (" + checks + " checks, bootstrap skipped)");
        }
    }

    private static void testSyncOpDisjointnessAndFlags() {
        for (int op = 1; op <= PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE; op++) {
            check(!PublishedSlotTable.isContainerSyncOp(op), "PlayerOps op " + op + " must not collide with container");
            check(!WearablesCodec.isClientSyncOp(op) && !WearablesCodec.isAttrSyncOp(op), "PlayerOps op " + op + " disjoint from wearables");
        }
        for (int op = WearablesCodec.SYNC_OP_CLIENT_BASE; op <= WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET; op++) {
            check(!DebugScreenCodec.isDebugSyncOp(op), "Wearables op " + op + " disjoint from debug");
            check(!PublishedSlotTable.isContainerSyncOp(op), "Wearables op " + op + " disjoint from container");
            check(op > HostCallCodec.HC_MOD_ITEM_PORT_MARK, "Wearables op " + op + " above HostCallCodec");
        }
        check(PlayerInvSync.PLAYER_FLAG_FALL_FLYING == (1 << 13), "PLAYER_FLAG_FALL_FLYING bit 13");
        check(MenuScreenCodec.SCREEN_FLAG_MOUNT == (1 << 11), "SCREEN_FLAG_MOUNT bit 11");
        check(HostCoreRuntime.EXT_HOOK_ID_DISPENSE == 8, "EXT_HOOK_ID_DISPENSE == 8");
        check(HostCoreRuntime.DISPENSE_MAGIC == 0x3153444D, "DISPENSE_MAGIC == MDS1");
        check(McntDefs.MCNT_MCRT_DIR_EXT_OFF == 0x0DC, "MCRT dir ext off == 0x0DC");
    }

    private static void testMcrtParseAndReject() {
        String id = "accessories:equip_accessory";
        byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mcrtOff = (poolOff + idBytes.length + 7) & ~7;
        int total = mcrtOff + McntDefs.MCRT_HEADER_BYTES + McntDefs.STRIDE_CRITERION_TRIGGER;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntDefs.MCNT_FLAG_CRITERION_TRIGGERS);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, idBytes.length);
        bb.putInt(McntDefs.MCNT_MCRT_DIR_EXT_OFF, mcrtOff);
        System.arraycopy(idBytes, 0, raw, poolOff, idBytes.length);
        bb.putInt(mcrtOff, McntDefs.MCRT_MAGIC);
        bb.putInt(mcrtOff + 4, 1);
        bb.putInt(mcrtOff + 8, McntDefs.STRIDE_CRITERION_TRIGGER);
        bb.putInt(mcrtOff + 12, McntDefs.MCRT_VERSION);
        int rec = mcrtOff + McntDefs.MCRT_HEADER_BYTES;
        long h = Xxh64.hash(id);
        bb.putLong(rec, h);
        bb.putInt(rec + 8, 0);
        bb.putInt(rec + 12, idBytes.length);
        bb.putInt(rec + 16, 0);
        bb.putInt(rec + 20, 0);

        McntDefs.CriterionTriggerDef[] parsed = McntDefs.parseCriterionTriggers(raw);
        check(parsed.length == 1 && parsed[0].id().equals(id) && parsed[0].idHash() == h, "MCRT valid round-trip");

        bb.putInt(rec + 16, 1);
        boolean rejected = false;
        try {
            McntDefs.parseCriterionTriggers(raw);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "MCRT rejects non-zero reserved flags");
    }

    private static void testWearablesTableAndDecode() {
        Mc264Wearables.reset();
        try {
            byte[] req = new byte[16 + WearablesCodec.ATTACHMENT_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, 3); // modSlot
            bb.putLong(4, (1L << 32) | 77L);
            bb.putInt(12, 1);
            req[16] = WearablesCodec.BONE_HEAD;
            req[17] = WearablesCodec.ATTACH_KIND_ITEM;
            req[18] = 5;
            req[19] = WearablesCodec.ATTACH_FLAG_HIDE_CAPE;
            bb.putInt(20, 0);
            bb.putLong(24, Xxh64.hash("minecraft:gold_helmet"));
            bb.putFloat(16 + 40, 1.0f);
            bb.putFloat(16 + 44, 1.0f);
            bb.putFloat(16 + 48, 1.0f);
            bb.putInt(16 + 52, 0xFFFF_FFFF);
            byte[] out = new byte[4];
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_SET, req, req.length, out, out.length) == 1 && out[0] == 1,
                "attachments_set succeeds");
            check(Mc264Wearables.activeEntityCount() == 1, "activeEntityCount == 1");

            // Reject NaN scale.
            bb.putFloat(16 + 40, Float.NaN);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_SET, req, req.length, out, out.length) == 1 && out[0] == 0,
                "attachments_set rejects NaN");

            // Equip override for slot 4 (different modSlot 5).
            byte[] ov = new byte[28];
            ByteBuffer ob = ByteBuffer.wrap(ov).order(ByteOrder.LITTLE_ENDIAN);
            ob.putInt(0, 5);
            ob.putLong(4, (1L << 32) | 77L);
            ov[12] = WearablesCodec.EQUIP_SLOT_CHEST;
            ov[13] = WearablesCodec.EQUIP_OVERRIDE_HIDE;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_EQUIP_OVERRIDE, ov, ov.length, out, out.length) == 1 && out[0] == 1,
                "equip_override succeeds");

            // Clearing modSlot 3 leaves modSlot 5's override active.
            Mc264Wearables.clearSlot(3);
            check(Mc264Wearables.activeEntityCount() == 1, "modSlot 5 override retained after clearing slot 3");
            Mc264Wearables.clearSlot(5);
            check(Mc264Wearables.activeEntityCount() == 0, "entity evicted after clearing slot 5");

            check(Mc264Wearables.computeLight(0, WearablesCodec.ATTACH_FLAG_FULLBRIGHT, 0xFFFF_FFFF) == 0x00F0_00F0,
                "fullbright packed light");
        } finally {
            Mc264Wearables.reset();
        }
    }

    private static void testTraitsMergeAndCleanup() {
        Mc264Attributes.clearAllTraitsForTest();
        try {
            check(Mc264Attributes.setTraitsForTest(1, 50, WearablesCodec.TRAIT_PIGLIN_SAFE, 0, 2, 1), "set slot 1 traits");
            check(Mc264Attributes.setTraitsForTest(2, 50, WearablesCodec.TRAIT_DENY_PIGLIN, 0, 1, 3), "set slot 2 traits");
            check(!Mc264Attributes.setTraitsForTest(1, 50, 1 << 21, 0, 0, 0), "reject unknown trait bit");
            check(Mc264Attributes.activeTraitCount() == 1, "one tracked entity");
            Mc264Attributes.clearTraitsForSlot(1);
            check(Mc264Attributes.activeTraitCount() == 1, "still tracked while slot 2 active");
            Mc264Attributes.clearTraitsForSlot(2);
            check(Mc264Attributes.activeTraitCount() == 0, "evicted when all slots cleared");
        } finally {
            Mc264Attributes.clearAllTraitsForTest();
        }
    }

    private static void testRegistryIdsIncludesAttribute() {
        check(Mc264RegistryIds.STATIC_REGISTRY_COUNT == 10, "STATIC_REGISTRY_COUNT == 10");
        byte[] mrg = Mc264RegistryIds.buildStaticMrg1(new HostDiagRing());
        check(mrg != null && mrg.length > 0, "buildStaticMrg1 non-empty");
        long attrRegHash = Xxh64.hash(RegistryIdsCodec.REG_ATTRIBUTE);
        ByteBuffer bb = ByteBuffer.wrap(mrg).order(ByteOrder.LITTLE_ENDIAN);
        int count = bb.getInt(8);
        boolean found = false;
        for (int i = 0; i < count; i++) {
            int at = RegistryIdsCodec.MRG1_HEADER_BYTES + i * RegistryIdsCodec.MRG1_ENTRY_BYTES;
            if (bb.getLong(at) == attrRegHash) {
                found = true;
                break;
            }
        }
        check(found, "MRG1 static snapshot includes minecraft:attribute");
    }

    private static void testCriterionTriggerCodec(net.minecraft.core.HolderLookup.Provider lookup) {
        var ops = lookup.createSerializationContext(JsonOps.INSTANCE);
        var json = JsonParser.parseString("{\"item\":{\"items\":\"minecraft:elytra\"},\"slot\":\"cape\"}");
        var res = Mc264Attributes.MarrowCriterionTrigger.Instance.CODEC.parse(ops, json);
        check(res.isSuccess(), "MarrowCriterionTrigger.Instance parses JSON: " + res);
        var inst = res.getOrThrow();
        check(inst.matches(new ItemStack(Items.ELYTRA), "cape"), "matches elytra in cape slot");
        check(!inst.matches(new ItemStack(Items.ELYTRA), "ring"), "rejects wrong slot");
        check(!inst.matches(new ItemStack(Items.STICK), "cape"), "rejects wrong item");
    }

    private static byte[] heldTintReq(int modSlot, long entityBits, int hand, int rgba) {
        byte[] req = new byte[WearablesCodec.HELD_ITEM_TINT_REQ_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, modSlot);
        bb.putLong(4, entityBits);
        req[12] = (byte) hand;
        bb.putInt(16, rgba);
        return req;
    }

    private static void testHeldItemTintTableAndRendering() {
        Mc264Wearables.reset();
        try {
            check(!Mc264HeldItemTint.hasAny(), "initially inactive");
            check(Mc264HeldItemTint.lookupTintArgb(42, WearablesCodec.HELD_ITEM_TINT_HAND_OFF) == -1, "inactive lookup returns -1");

            byte[] out = new byte[1];
            long e42 = (1L << 32) | 42L;

            // Validation: length, outCap, pad bytes, hand, null entity, gen=1 id=0, unknown gen, modSlot bounds.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, new byte[19], 19, out, 1) == -1, "reject short req");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, new byte[21], 21, out, 1) == -1, "reject long req");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e42, 0, 0x00FF_00FF), 20, out, 0) == -1, "reject 0 outCap");
            byte[] badPad = heldTintReq(0, e42, 0, 0x00FF_00FF);
            badPad[14] = 1;
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, badPad, 20, out, 1) == 1 && out[0] == 0, "reject non-zero pad");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e42, 2, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject hand 2");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, 0L, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject null entity");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, 1L << 32, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject gen=1 id=0");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, (2L << 32) | 42L, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject unresolved gen=2");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(-1, e42, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject negative slot");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(WearablesCodec.MAX_MOD_SLOTS, e42, 0, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 0, "reject slot >= MAX");

            // 0xRRGGBBAA -> 0xAARRGGBB and independent hands.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(1, e42, 1, 0x1234_5678), 20, out, 1) == 1 && out[0] == 1, "set offhand");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0x7812_3456, "RGBA 0x12345678 -> ARGB 0x78123456");
            check(Mc264HeldItemTint.lookupTintArgb(42, 0) == -1, "main hand unaffected");
            check(Mc264HeldItemTint.setTint(1, 42, 1, 0x1234_5678), "idempotent same-value update");
            check(Mc264HeldItemTint.totalEntryCount() == 1, "still 1 entry after idempotent update");

            // Negative entity IDs preserve distinct unsigned packed keys.
            check(Mc264HeldItemTint.setTint(1, -5, 0, 0xAA00_00FF), "set negative entity id");
            check(Mc264HeldItemTint.lookupTintArgb(-5, 0) == 0xFFAA_0000, "lookup negative entity id");
            check(Mc264HeldItemTint.setTint(1, -5, 0, 0), "clear negative entity id");

            // Multi-slot ownership: last writer wins; clearing slot 2 restores slot 1.
            check(Mc264HeldItemTint.setTint(2, 42, 1, 0xFF00_00FF), "slot 2 overrides");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0xFFFF_0000, "slot 2 wins");
            check(Mc264HeldItemTint.setTint(2, 42, 1, WearablesCodec.HELD_ITEM_TINT_IDENTITY), "slot 2 clears via 0xFFFFFFFF");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0x7812_3456, "slot 1 restored after slot 2 clear");

            // entity_attachments_clear(null) must NOT clear held-item tints; SYNC_OP_WEARABLES_CLEAR_SLOT MUST.
            byte[] clrAtt = new byte[12];
            ByteBuffer.wrap(clrAtt).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1).putLong(4, 0L);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_ATTACHMENTS_CLEAR, clrAtt, 12, out, 1) == 1 && out[0] == 1, "attachments_clear(null) ok");
            check(Mc264HeldItemTint.lookupTintArgb(42, 1) == 0x7812_3456, "attachments_clear preserves held-item tint");
            byte[] clrSlot = new byte[4];
            ByteBuffer.wrap(clrSlot).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1);
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_WEARABLES_CLEAR_SLOT, clrSlot, 4, out, 1) == 1 && out[0] == 1, "wearables_clear_slot ok");
            check(!Mc264HeldItemTint.hasAny() && Mc264HeldItemTint.totalEntryCount() == 0, "wearables_clear_slot clears held-item tint");

            // onEntityRemoved and pruneMissing.
            check(Mc264HeldItemTint.setTint(1, 42, 0, 0x00FF_00FF), "set 42 main");
            check(Mc264HeldItemTint.setTint(1, 42, 1, 0x00FF_00FF), "set 42 off");
            check(Mc264HeldItemTint.setTint(2, 42, 1, 0xFF00_00FF), "set 42 off slot 2");
            check(Mc264HeldItemTint.setTint(1, 43, 0, 0x0000_FFFF), "set 43 main");
            Mc264HeldItemTint.onEntityRemoved(42);
            check(Mc264HeldItemTint.lookupTintArgb(42, 0) == -1 && Mc264HeldItemTint.lookupTintArgb(42, 1) == -1, "onEntityRemoved drops both hands");
            check(Mc264HeldItemTint.totalEntryCount() == 1 && Mc264HeldItemTint.lookupTintArgb(43, 0) == 0xFF00_00FF, "entity 43 retained");
            check(Mc264HeldItemTint.pruneMissing(id -> id == 43) == 0, "pruneMissing keeps alive");
            check(Mc264HeldItemTint.pruneMissing(id -> false) == 1, "pruneMissing drops dead");
            check(!Mc264HeldItemTint.hasAny() && Mc264HeldItemTint.totalEntryCount() == 0, "empty after prune");

            // Per-slot cap (512) and global cap (4096 = 8 * 512), plus in-place update & clear at cap.
            for (int slot = 0; slot < 8; slot++) {
                for (int k = 1; k <= WearablesCodec.HELD_ITEM_TINT_MAX_PER_SLOT; k++) {
                    check(Mc264HeldItemTint.setTint(slot, k, 0, 0x2244_66FF), "cap fill slot " + slot + " k " + k);
                }
                check(!Mc264HeldItemTint.setTint(slot, 9999, 0, 0x2244_66FF), "per-slot cap rejects 513th");
                check(Mc264HeldItemTint.setTint(slot, 1, 0, 0x3355_77FF), "in-place update succeeds at per-slot cap");
            }
            check(Mc264HeldItemTint.totalEntryCount() == WearablesCodec.HELD_ITEM_TINT_MAX_GLOBAL, "global cap 4096 reached");
            check(!Mc264HeldItemTint.setTint(8, 1, 0, 0x4466_88FF), "global cap rejects 4097th");
            check(Mc264HeldItemTint.setTint(8, 1, 0, WearablesCodec.HELD_ITEM_TINT_CLEAR), "clear succeeds at global cap");
            Mc264HeldItemTint.clearSlot(0);
            check(Mc264HeldItemTint.totalEntryCount() == WearablesCodec.HELD_ITEM_TINT_MAX_GLOBAL - 512, "clearSlot frees 512");
            check(Mc264HeldItemTint.setTint(8, 1, 0, 0x4466_88FF), "insert succeeds after clearSlot");
            Mc264Wearables.reset();
            check(!Mc264HeldItemTint.hasAny() && Mc264HeldItemTint.totalEntryCount() == 0, "Mc264Wearables.reset clears tints");

            // Scoped SubmitNodeCollector wrapper: models (shield + ordered banner patterns + modelPart),
            // items (untinted -1, tinted 0, out-of-range 5), custom geometry, and zero leak.
            RecordingCollector rec = new RecordingCollector();
            int greenArgb = 0xFF00_FF00;
            net.minecraft.client.renderer.SubmitNodeCollector wrapped = Mc264HeldItemTint.wrapCollector(rec, greenArgb);
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();

            // Shield-like base (color -1) + outlineColor preserved.
            wrapped.submitModel(null, null, ps, (net.minecraft.client.renderer.rendertype.RenderType) null, 15, 0, -1, null, 0xFFAA_BBCC);
            check(rec.modelColors.size() == 1 && rec.modelColors.get(0) == 0xFF00_FF00, "model base -1 multiplied by green");
            check(rec.modelOutlines.get(0) == 0xFFAA_BBCC, "model outlineColor preserved");
            check(rec.modelOrders.get(0) == 0, "model base order 0");

            // Ordered banner pattern layer (yellow 0xFFFFFF00 * green 0xFF00FF00 -> 0xFF00FF00; 0xFF8080FF * 0xFF00FF00 -> 0xFF008000).
            wrapped.order(2).submitModel(null, null, ps, (net.minecraft.client.renderer.rendertype.RenderType) null, 15, 0, 0xFF80_80FF, null, 0);
            check(rec.modelColors.size() == 2 && rec.modelColors.get(1) == 0xFF00_8000, "ordered banner pattern multiplied");
            check(rec.modelOrders.get(1) == 2, "ordered banner pattern keeps order 2");

            // submitModelPart default method routes through 9-arg submitModel.
            net.minecraft.client.model.geom.ModelPart emptyPart = new net.minecraft.client.model.geom.ModelPart(java.util.List.of(), java.util.Map.of());
            wrapped.submitModelPart(emptyPart, ps, null, 15, 0, null, 0xFFFF_8080, 0);
            check(rec.modelColors.size() == 3 && rec.modelColors.get(2) == 0xFF00_8000, "submitModelPart multiplied");

            // Custom geometry vertex consumer chaining + color multiplication.
            wrapped.submitCustomGeometry(ps, null, (pose, vc) -> {
                vc.addVertex(0f, 0f, 0f).setColor(255, 128, 255, 255);
                vc.addVertex(1f, 0f, 0f).setColor(0xFFFF_40FF);
                vc.addVertex(2f, 0f, 0f, 0xFFFF_20FF, 0f, 0f, 0, 0, 0f, 1f, 0f);
            });
            check(rec.vcColors.size() == 3
                && rec.vcColors.get(0) == 0xFF00_8000
                && rec.vcColors.get(1) == 0xFF00_4000
                && rec.vcColors.get(2) == 0xFF00_2000, "custom geometry vertex colors multiplied across chained calls");
        } finally {
            Mc264Wearables.reset();
        }
    }

    /**
     * Exercises {@code BakedQuad}/{@code ItemQuads} remapping and 1P/3P dispatch. Gated on the
     * full runtime classpath because {@code Direction}, {@code ItemDisplayContext}, and
     * {@code HumanoidArm} initialize {@code StringRepresentable} -> {@code ExtraCodecs} ->
     * {@code org.apache.commons.lang3.StringEscapeUtils}, which is absent from the compile-only CP.
     */
    private static void testHeldItemTintQuadsAndDispatch() {
        Mc264Wearables.reset();
        try {
            byte[] out = new byte[1];
            long e42 = (1L << 32) | 42L;
            long e43 = (1L << 32) | 43L;
            RecordingCollector rec = new RecordingCollector();
            int greenArgb = 0xFF00_FF00;
            net.minecraft.client.renderer.SubmitNodeCollector wrapped = Mc264HeldItemTint.wrapCollector(rec, greenArgb);
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();

            // Regular item quads: untinted (-1), tinted (0), out-of-range (5).
            net.minecraft.client.resources.model.geometry.BakedQuad qUntinted = dummyQuad(-1, null);
            net.minecraft.client.resources.model.geometry.BakedQuad qTinted = dummyQuad(0, null);
            net.minecraft.client.resources.model.geometry.BakedQuad qOor = dummyQuad(5, null);
            java.util.List<net.minecraft.client.resources.model.geometry.BakedQuad> srcList = java.util.List.of(qUntinted, qTinted, qOor);
            net.minecraft.client.resources.model.geometry.ItemQuads srcQuads =
                new net.minecraft.client.resources.model.geometry.ItemQuads(srcList, srcList, java.util.List.of());
            int[] origTints = new int[] { 0xFFFF_8040 };
            wrapped.submitItem(ps, net.minecraft.world.item.ItemDisplayContext.FIRST_PERSON_RIGHT_HAND,
                15, 0, 0xFF11_2233, origTints, srcQuads, net.minecraft.client.renderer.item.ItemStackRenderState.FoilType.NONE);
            check(origTints[0] == 0xFFFF_8040, "caller tintLayers not mutated");
            check(srcQuads.solid().get(0).materialInfo().tintIndex() == -1, "source ItemQuads not mutated");
            check(rec.lastItemTints.length == 2 && rec.lastItemTints[0] == 0xFF00_8000 && rec.lastItemTints[1] == 0xFF00_FF00,
                "item tintLayers multiplied + fallback appended");
            check(rec.lastItemQuads.solid().get(0).materialInfo().tintIndex() == 1, "untinted quad remapped to fallback 1");
            check(rec.lastItemQuads.solid().get(1).materialInfo().tintIndex() == 0, "tinted quad keeps index 0");
            check(rec.lastItemQuads.solid().get(2).materialInfo().tintIndex() == 1, "out-of-range quad remapped to fallback 1");
            check(rec.lastItemOutline == 0xFF11_2233, "item outlineColor preserved");
            net.minecraft.client.resources.model.geometry.ItemQuads cached = rec.lastItemQuads;
            check(Mc264HeldItemTint.remapQuads(srcQuads, 1, false) == cached, "remapped ItemQuads cached");
            check(Mc264HeldItemTint.quadCacheSize() == 1, "quad cache size 1");
            Mc264HeldItemTint.clearQuadCache();
            check(Mc264HeldItemTint.quadCacheSize() == 0, "clearQuadCache empties cache");

            // First-person and third-person (right-handed and left-handed) dispatch + zero leak + alpha=0 skip.
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e42, 1, 0x00FF_00FF), 20, out, 1) == 1 && out[0] == 1, "tint 42 offhand green");
            check(Mc264Wearables.handleSyncCall(null, WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET, heldTintReq(0, e43, 0, 0xFF00_0000), 20, out, 1) == 1 && out[0] == 1, "tint 43 main alpha 0");
            net.minecraft.client.renderer.item.ItemStackRenderState isrs = new net.minecraft.client.renderer.item.ItemStackRenderState();
            net.minecraft.client.renderer.item.ItemStackRenderState.LayerRenderState layer = isrs.newLayer();
            layer.setQuads(srcQuads);

            net.minecraft.client.renderer.state.level.PlayerRenderState prs = new net.minecraft.client.renderer.state.level.PlayerRenderState();
            net.minecraft.client.renderer.entity.state.AvatarRenderState ars = new net.minecraft.client.renderer.entity.state.AvatarRenderState();
            ars.id = 42;
            prs.avatarRenderState = ars;

            rec.itemSubmits = 0;
            Mc264HeldItemTint.submitFirstPersonItem(isrs, ps, rec, 15, 0, 0, prs, net.minecraft.world.InteractionHand.OFF_HAND);
            check(rec.itemSubmits == 1 && rec.lastItemTints.length == 1 && rec.lastItemTints[0] == 0xFF00_FF00, "1P offhand tinted green");
            Mc264HeldItemTint.submitFirstPersonItem(isrs, ps, rec, 15, 0, 0, prs, net.minecraft.world.InteractionHand.MAIN_HAND);
            check(rec.itemSubmits == 2 && rec.lastItemTints.length == 0 && rec.lastItemQuads == srcQuads, "1P main hand untinted (no leak)");

            // Third person: left-handed entity (mainArm = LEFT -> RIGHT arm is OFF_HAND!).
            TaggedArmedState lefty = new TaggedArmedState(42);
            lefty.mainArm = net.minecraft.world.entity.HumanoidArm.LEFT;
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, lefty, net.minecraft.world.entity.HumanoidArm.RIGHT);
            check(rec.itemSubmits == 3 && rec.lastItemTints.length == 1 && rec.lastItemTints[0] == 0xFF00_FF00, "3P left-handed RIGHT arm (offhand) tinted");
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, lefty, net.minecraft.world.entity.HumanoidArm.LEFT);
            check(rec.itemSubmits == 4 && rec.lastItemTints.length == 0 && rec.lastItemQuads == srcQuads, "3P left-handed LEFT arm (main) untinted");

            // Third person: non-zero RGB with alpha 0 skips submit.
            TaggedArmedState hidden = new TaggedArmedState(43);
            hidden.mainArm = net.minecraft.world.entity.HumanoidArm.RIGHT;
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, hidden, net.minecraft.world.entity.HumanoidArm.RIGHT);
            check(rec.itemSubmits == 4, "alpha 0 non-zero RGB skips submit");

            // Third person: different untinted entity does not inherit tint.
            TaggedArmedState plain = new TaggedArmedState(99);
            plain.mainArm = net.minecraft.world.entity.HumanoidArm.RIGHT;
            Mc264HeldItemTint.submitThirdPersonItem(isrs, ps, rec, 15, 0, 0, plain, net.minecraft.world.entity.HumanoidArm.LEFT);
            check(rec.itemSubmits == 5 && rec.lastItemTints.length == 0 && rec.lastItemQuads == srcQuads, "other entity untinted");
        } finally {
            Mc264Wearables.reset();
        }
    }

    private static void testHeldItemTintTranslucentSheets() {
        Mc264HeldItemTint.clearQuadCache();
        try {
            net.minecraft.client.renderer.rendertype.RenderType cut = net.minecraft.client.renderer.Sheets.cutoutItemSheet();
            net.minecraft.client.renderer.rendertype.RenderType trans = net.minecraft.client.renderer.Sheets.translucentItemSheet();
            check(Mc264HeldItemTint.toTranslucentItemRenderType(cut) == trans, "cutoutItemSheet -> translucentItemSheet");
            check(Mc264HeldItemTint.toTranslucentItemRenderType(net.minecraft.client.renderer.Sheets.cutoutBlockItemSheet())
                == net.minecraft.client.renderer.Sheets.translucentBlockItemSheet(), "cutoutBlockItemSheet -> translucentBlockItemSheet");
            check(Mc264HeldItemTint.toTranslucentItemRenderType(net.minecraft.client.renderer.Sheets.cutoutItemGlintSheet())
                == net.minecraft.client.renderer.Sheets.translucentItemGlintSheet(), "cutoutItemGlintSheet -> translucentItemGlintSheet");
            net.minecraft.client.resources.model.geometry.BakedQuad q = dummyQuad(-1, cut);
            net.minecraft.client.resources.model.geometry.ItemQuads src =
                net.minecraft.client.resources.model.geometry.ItemQuads.split(java.util.List.of(q));
            check(src.solid().size() == 1 && src.translucent().isEmpty(), "source cutout quad starts in solid");
            net.minecraft.client.resources.model.geometry.ItemQuads out = Mc264HeldItemTint.remapQuads(src, 0, true);
            check(out.solid().isEmpty() && out.translucent().size() == 1, "alpha<255 moves cutout quad to translucent");
            check(out.translucent().get(0).materialInfo().itemRenderType() == trans, "remapped quad uses translucentItemSheet");
            check(out.translucent().get(0).materialInfo().tintIndex() == 0, "remapped quad uses fallback tintIndex 0");

            // Translucent banner pattern layer moves off forced-solid bannerPattern onto entityTranslucent.
            RecordingCollector rec = new RecordingCollector();
            net.minecraft.client.renderer.SubmitNodeCollector wrapped = Mc264HeldItemTint.wrapCollector(rec, 0x8000_FF00);
            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
            net.minecraft.client.renderer.rendertype.RenderType bp =
                net.minecraft.client.renderer.rendertype.RenderTypes.bannerPattern(net.minecraft.client.renderer.Sheets.SHIELD_SHEET);
            wrapped.order(1).submitModel(null, null, ps, bp, 15, 0, 0xFFFF_FFFF, null, 0);
            check(rec.lastModelRenderType == net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(
                net.minecraft.client.renderer.Sheets.SHIELD_SHEET), "alpha<255 upgrades shield bannerPattern to entityTranslucent");
            check(rec.modelColors.get(0) == 0x8000_FF00, "alpha<255 multiplies bannerPattern alpha and RGB");
        } finally {
            Mc264HeldItemTint.clearQuadCache();
        }
    }

    private static net.minecraft.client.resources.model.geometry.BakedQuad dummyQuad(
        int tintIndex, net.minecraft.client.renderer.rendertype.RenderType rt
    ) {
        org.joml.Vector3f v = new org.joml.Vector3f();
        net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo mi =
            new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
                null, null, rt, rt, rt, tintIndex, null, 0);
        return new net.minecraft.client.resources.model.geometry.BakedQuad(
            v, v, v, v, 0L, 0L, 0L, 0L, net.minecraft.core.Direction.NORTH, mi);
    }

    private static final class TaggedArmedState extends net.minecraft.client.renderer.entity.state.ArmedEntityRenderState
        implements com.marrow.hostcore.EntityRenderStateAccess {
        private int eid;
        TaggedArmedState(int eid) { this.eid = eid; }
        @Override public int marrow$entityId() { return eid; }
        @Override public void marrow$setEntityId(int id) { this.eid = id; }
    }

    private static final class RecordingCollector implements net.minecraft.client.renderer.SubmitNodeCollector {
        private final RecordingCollector root;
        private final int order;
        final java.util.List<Integer> modelColors;
        final java.util.List<Integer> modelOutlines;
        final java.util.List<Integer> modelOrders;
        final java.util.List<Integer> vcColors;
        net.minecraft.client.renderer.rendertype.RenderType lastModelRenderType;
        int[] lastItemTints;
        net.minecraft.client.resources.model.geometry.ItemQuads lastItemQuads;
        int lastItemOutline;
        int itemSubmits;

        RecordingCollector() {
            this.root = this;
            this.order = 0;
            this.modelColors = new java.util.ArrayList<>();
            this.modelOutlines = new java.util.ArrayList<>();
            this.modelOrders = new java.util.ArrayList<>();
            this.vcColors = new java.util.ArrayList<>();
        }

        private RecordingCollector(RecordingCollector root, int order) {
            this.root = root;
            this.order = order;
            this.modelColors = root.modelColors;
            this.modelOutlines = root.modelOutlines;
            this.modelOrders = root.modelOrders;
            this.vcColors = root.vcColors;
        }

        @Override public net.minecraft.client.renderer.OrderedSubmitNodeCollector order(int o) { return new RecordingCollector(root, o); }
        @Override public void submitShadow(com.mojang.blaze3d.vertex.PoseStack p, float r, java.util.List<net.minecraft.client.renderer.entity.state.EntityRenderState.ShadowPiece> s) {}
        @Override public void submitNameTag(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.world.phys.Vec3 v, int y, net.minecraft.network.chat.Component c, boolean b, int l, net.minecraft.client.renderer.state.level.CameraRenderState cam) {}
        @Override public void submitText(com.mojang.blaze3d.vertex.PoseStack p, float x, float y, net.minecraft.util.FormattedCharSequence t, boolean s, net.minecraft.client.gui.Font.DisplayMode m, int l, int c, int bg, int o) {}
        @Override public void submitTextBackground(com.mojang.blaze3d.vertex.PoseStack p, float x0, float y0, float x1, float y1, int c, net.minecraft.client.gui.Font.DisplayMode m, int l) {}
        @Override public void submitFlame(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.entity.state.EntityRenderState s, org.joml.Quaternionf q) {}
        @Override public void submitLeash(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.entity.state.EntityRenderState.LeashState s) {}
        @Override public <S> void submitModel(net.minecraft.client.model.Model<? super S> m, S s, com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, int l, int ov, int color, net.minecraft.client.renderer.texture.UvMapping uv, int outline) {
            root.modelColors.add(color);
            root.modelOutlines.add(outline);
            root.modelOrders.add(order);
            root.lastModelRenderType = rt;
        }
        @Override public <S> void submitCrumblingOverlay(net.minecraft.client.model.Model<? super S> m, S s, com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, int l, int ov, int c, net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay co) {}
        @Override public void submitMovingBlock(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.block.MovingBlockRenderState s, int l) {}
        @Override public void submitBlockModel(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, java.util.List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts, int[] t, int l, int ov, int o) {}
        @Override public void submitBreakingBlockModel(com.mojang.blaze3d.vertex.PoseStack p, java.util.List<net.minecraft.client.renderer.block.dispatch.BlockStateModelPart> parts, int prog, boolean f) {}
        @Override public void submitShapeOutline(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.world.phys.shapes.VoxelShape sh, net.minecraft.client.renderer.rendertype.RenderType rt, int c, float w, boolean f) {}
        @Override public void submitItem(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.world.item.ItemDisplayContext ctx, int l, int ov, int outline, int[] tints, net.minecraft.client.resources.model.geometry.ItemQuads quads, net.minecraft.client.renderer.item.ItemStackRenderState.FoilType foil) {
            root.lastItemTints = tints;
            root.lastItemQuads = quads;
            root.lastItemOutline = outline;
            root.itemSubmits++;
        }
        @Override public void submitCustomGeometry(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.rendertype.RenderType rt, net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer r) {
            r.render(p.last(), new com.mojang.blaze3d.vertex.VertexConsumer() {
                @Override public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x, float y, float z) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int cr, int cg, int cb, int ca) {
                    root.vcColors.add(((ca & 0xFF) << 24) | ((cr & 0xFF) << 16) | ((cg & 0xFF) << 8) | (cb & 0xFF));
                    return this;
                }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int argb) { root.vcColors.add(argb); return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setUv3(float u, float v) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) { return this; }
                @Override public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float w) { return this; }
            });
        }
        @Override public void submitQuadParticleGroup(net.minecraft.client.renderer.state.level.QuadParticleRenderState s) {}
        @Override public void submitGizmoPrimitives(net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group g, net.minecraft.client.renderer.state.level.CameraRenderState c, boolean f) {}
    }
}