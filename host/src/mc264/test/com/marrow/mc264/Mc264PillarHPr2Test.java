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
        for (int op = WearablesCodec.SYNC_OP_CLIENT_BASE; op <= WearablesCodec.SYNC_OP_ATTR_END; op++) {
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
            check(!Mc264Attributes.setTraitsForTest(1, 50, 1 << 19, 0, 0, 0), "reject unknown trait bit");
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
}