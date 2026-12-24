package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.hostcore.MarrowPayloadFactory.PayloadClasses;
import com.marrow.hostcore.VanillaJeiTransferBridge.CheatGiveRequest;
import com.marrow.hostcore.VanillaJeiTransferBridge.CheatGiveTarget;
import com.marrow.hostcore.VanillaJeiTransferBridge.ItemIdentityResolver;
import com.marrow.hostcore.VanillaJeiTransferBridge.JeiTransferC2s;
import com.marrow.hostcore.VanillaJeiTransferBridge.JeiTransferC2sV2;
import com.marrow.hostcore.VanillaJeiTransferBridge.JeiTransferResultS2c;
import com.marrow.hostcore.VanillaJeiTransferBridge.JeiTransferStatus;
import com.marrow.hostcore.VanillaJeiTransferBridge.MenuOps;
import com.marrow.hostcore.VanillaJeiTransferBridge.RecipeSlot;
import com.marrow.hostcore.VanillaJeiTransferBridge.ReflectiveHandles;
import com.marrow.hostcore.VanillaJeiTransferBridge.ReflectiveMenuOps;
import com.marrow.hostcore.VanillaJeiTransferBridge.ReflectiveUtilityOps;
import com.marrow.hostcore.VanillaJeiTransferBridge.SlotRole;
import com.marrow.hostcore.VanillaJeiTransferBridge.SlotSnapshot;
import com.marrow.hostcore.VanillaJeiTransferBridge.TransferMode;
import com.marrow.hostcore.VanillaJeiTransferBridge.TransferRequest;
import com.marrow.hostcore.VanillaJeiTransferBridge.TransferResult;
import com.marrow.hostcore.VanillaJeiTransferBridge.UtilityAction;
import com.marrow.hostcore.VanillaJeiTransferBridge.UtilityEnvelope;
import com.marrow.hostcore.VanillaJeiTransferBridge.UtilityOps;
import com.marrow.hostcore.VanillaJeiTransferBridge.UtilityRequest;
import com.marrow.hostcore.VanillaJeiTransferBridge.UtilityResult;
import com.marrow.hostcore.VanillaJeiTransferBridge.VanillaMenuLayout;
import com.marrow.hostcore.VanillaJeiTransferBridge.WeatherKind;
import com.marrow.hostcore.VanillaRecipeSynthesizer.JsonArr;
import com.marrow.hostcore.VanillaRecipeSynthesizer.JsonBool;
import com.marrow.hostcore.VanillaRecipeSynthesizer.JsonNum;
import com.marrow.hostcore.VanillaRecipeSynthesizer.JsonObj;
import com.marrow.hostcore.VanillaRecipeSynthesizer.JsonStr;
import com.marrow.hostcore.VanillaRecipeSynthesizer.JsonVal;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure Java 8 test suite for {@link VanillaJeiTransferBridge}.
 */
public final class VanillaJeiTransferBridgeTest {
    private static final long ITEM_OAK_PLANKS = Xxh64.hash("minecraft:oak_planks");
    private static final long ITEM_BIRCH_PLANKS = Xxh64.hash("minecraft:birch_planks");
    private static final long ITEM_SPRUCE_PLANKS = Xxh64.hash("minecraft:spruce_planks");
    private static final long ITEM_STICK = Xxh64.hash("minecraft:stick");
    private static final long ITEM_DIRT = Xxh64.hash("minecraft:dirt");
    private static final long ITEM_COBBLE = Xxh64.hash("minecraft:cobblestone");
    private static final long ITEM_IRON_ORE = Xxh64.hash("minecraft:raw_iron");
    private static final long ITEM_COAL = Xxh64.hash("minecraft:coal");
    private static final long ITEM_DIAMOND = Xxh64.hash("minecraft:diamond");
    private static final long ITEM_BUCKET = Xxh64.hash("minecraft:bucket");
    private static final long ITEM_PEARL = Xxh64.hash("minecraft:ender_pearl");
    private static final long ITEM_SUGAR = Xxh64.hash("minecraft:sugar");
    private static final long ITEM_POTION = Xxh64.hash("minecraft:potion");
    private static final long ITEM_NETHER_WART = Xxh64.hash("minecraft:nether_wart");
    private static final long ITEM_BLAZE = Xxh64.hash("minecraft:blaze_powder");
    private static final long ITEM_STONE = Xxh64.hash("minecraft:stone");
    private static final long ITEM_TEMPLATE = Xxh64.hash("minecraft:netherite_upgrade_smithing_template");
    private static final long ITEM_NETHERITE = Xxh64.hash("minecraft:netherite_ingot");
    private static final long ITEM_SWORD = Xxh64.hash("minecraft:diamond_sword");
    private static final long ITEM_BOOK = Xxh64.hash("minecraft:enchanted_book");
    private static final long ITEM_WHEAT = Xxh64.hash("minecraft:wheat");
    private static final long ITEM_OVERSTACK = Xxh64.hash("minecraft:custom_stack_99");

    private static int passed;
    private static int failed;

    private VanillaJeiTransferBridgeTest() {}

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("Injected commit write failure", "Injected setChanged failure",
            "VXFER_COMMIT_FAIL: JEI transfer commit failed after 1 attempted writes");
        run("menuClassificationAndLayouts", new TestBody() {
            @Override public void run() throws Exception { testMenuClassificationAndLayouts(); }
        });
        run("wireCodecByteExactAndRoundTrip", new TestBody() {
            @Override public void run() { testWireCodecByteExactAndRoundTrip(); }
        });
        run("wireCodecRejections", new TestBody() {
            @Override public void run() { testWireCodecRejections(); }
        });
        run("utilityWireCodecJut1AndJup1", new TestBody() {
            @Override public void run() { testUtilityWireCodecJut1AndJup1(); }
        });
        run("legacy17WireChannelAndFrameBounds", new TestBody() {
            @Override public void run() { testLegacy17WireChannelAndFrameBounds(); }
        });
        run("utilityWireCodecJut2", new TestBody() {
            @Override public void run() { testUtilityWireCodecJut2(); }
        });
        run("utilityJut2TargetDispatchAndRejections", new TestBody() {
            @Override public void run() { testUtilityJut2TargetDispatchAndRejections(); }
        });
        run("gridTooLargeZeroMutation", new TestBody() {
            @Override public void run() { testGridTooLargeZeroMutation(); }
        });
        run("twoByTwoIntoThreeByThreeAndClear", new TestBody() {
            @Override public void run() { testTwoByTwoIntoThreeByThreeAndClear(); }
        });
        run("fullInventoryRollbackZeroVoid", new TestBody() {
            @Override public void run() { testFullInventoryRollbackZeroVoid(); }
        });
        run("craftModesAndMaxStackCaps", new TestBody() {
            @Override public void run() { testCraftModesAndMaxStackCaps(); }
        });
        run("unlimitedMaxStackCapAndIntMaxBinarySearch", new TestBody() {
            @Override public void run() { testUnlimitedMaxStackCapAndIntMaxBinarySearch(); }
        });
        run("missingMaskAndPartialGhost", new TestBody() {
            @Override public void run() { testMissingMaskAndPartialGhost(); }
        });
        run("fillGhostPattern", new TestBody() {
            @Override public void run() { testFillGhostPattern(); }
        });
        run("exactBeforeTagAndMetaIsolation", new TestBody() {
            @Override public void run() { testExactBeforeTagAndMetaIsolation(); }
        });
        run("overlappingAnyOfBacktracking", new TestBody() {
            @Override public void run() { testOverlappingAnyOfBacktracking(); }
        });
        run("inputDpiCursorRescaleOnViewportChange", new TestBody() {
            @Override public void run() { testInputDpiCursorRescaleOnViewportChange(); }
        });
        run("keybindKeypadEnter1710RoundTrip", new TestBody() {
            @Override public void run() throws Exception { testKeybindKeypadEnter1710RoundTrip(); }
        });
        run("validationReachRevisionAndTargetGuards", new TestBody() {
            @Override public void run() { testValidationReachRevisionAndTargetGuards(); }
        });
        run("commitFailureRollback", new TestBody() {
            @Override public void run() { testCommitFailureRollback(); }
        });
        run("massConservationAllMenuTypes", new TestBody() {
            @Override public void run() { testMassConservationAllMenuTypes(); }
        });
        run("randomizedConservationFuzz", new TestBody() {
            @Override public void run() { testRandomizedConservationFuzz(); }
        });
        run("utilityOpAndCreativeGates", new TestBody() {
            @Override public void run() { testUtilityOpAndCreativeGates(); }
        });
        run("reflectiveModernAdapter", new TestBody() {
            @Override public void run() throws Exception { testReflectiveModernAdapter(); }
        });
        run("reflectiveLegacy17Adapter", new TestBody() {
            @Override public void run() throws Exception { testReflectiveLegacy17Adapter(); }
        });
        run("reflectiveJut2HardeningAnd26Permissions", new TestBody() {
            @Override public void run() throws Exception { testReflectiveJut2HardeningAnd26Permissions(); }
        });
        run("payloadFactoryBytecodeVerify", new TestBody() {
            @Override public void run() throws Exception { testPayloadFactoryBytecodeVerify(); }
        });
        run("payloadFactoryRoundTripAndIdentity", new TestBody() {
            @Override public void run() throws Exception { testPayloadFactoryRoundTripAndIdentity(); }
        });
        run("payloadFactoryOversizedAndInvalidRejections", new TestBody() {
            @Override public void run() throws Exception { testPayloadFactoryOversizedAndInvalidRejections(); }
        });
        run("payloadFactorySymbolTableAndVariants", new TestBody() {
            @Override public void run() throws Exception { testPayloadFactorySymbolTableAndVariants(); }
        });
        run("recipeSynthesizerMekDataAndEnderioShaped", new TestBody() {
            @Override public void run() { testRecipeSynthesizerMekDataAndEnderioShaped(); }
        });
        run("recipeSynthesizerRs2RecolorAndUpgrades", new TestBody() {
            @Override public void run() { testRecipeSynthesizerRs2RecolorAndUpgrades(); }
        });
        run("recipeSynthesizerLaserioAndConditions", new TestBody() {
            @Override public void run() { testRecipeSynthesizerLaserioAndConditions(); }
        });
        run("recipeSynthesizerIngredientsAndRejections", new TestBody() {
            @Override public void run() { testRecipeSynthesizerIngredientsAndRejections(); }
        });
        run("recipeSynthesizerUpstreamCorpusProbe", new TestBody() {
            @Override public void run() throws Exception { testRecipeSynthesizerUpstreamCorpusProbe(); }
        });
        run("isGenuineVanillaContainerMenuGating", new TestBody() {
            @Override public void run() throws Exception { testIsGenuineVanillaContainerMenuGating(); }
        });

        System.out.println("[VanillaJeiTransferBridgeTest] passed=" + passed + " failed=" + failed
            + " java=" + System.getProperty("java.version"));
        if (failed != 0) {
            throw new AssertionError("VanillaJeiTransferBridgeTest had " + failed + " failure(s)");
        }
    }

    private interface TestBody {
        void run() throws Exception;
    }

    private static void run(String name, TestBody body) {
        try {
            body.run();
            passed++;
        } catch (Throwable t) {
            failed++;
            System.err.println("[FAIL] " + name + ": " + t);
            t.printStackTrace(System.err);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    // -----------------------------------------------------------------------
    // 1. Menu classification and layout geometry
    // -----------------------------------------------------------------------

    public static class SynthCraftingMenu {}
    public static final class SynthCraftingSub extends SynthCraftingMenu {}
    public static final class SynthLegacyWorkbench {}
    public static final class SynthUnknownMenu {}

    private static void testMenuClassificationAndLayouts() throws Exception {
        SymbolTable id26 = SymbolTable.identity(SymbolTable.MC_26_1_2);

        checkEq(VanillaMenuLayout.CRAFTING, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/CraftingMenu", id26), "26 CraftingMenu");
        checkEq(VanillaMenuLayout.INVENTORY, VanillaMenuLayout.classifyInternalName("net.minecraft.world.inventory.InventoryMenu", id26), "26 InventoryMenu");
        checkEq(VanillaMenuLayout.FURNACE, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/FurnaceMenu", id26), "26 FurnaceMenu");
        checkEq(VanillaMenuLayout.BLAST_FURNACE, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/BlastFurnaceMenu", id26), "26 BlastFurnaceMenu");
        checkEq(VanillaMenuLayout.SMOKER, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/SmokerMenu", id26), "26 SmokerMenu");
        checkEq(VanillaMenuLayout.BREWING_STAND, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/BrewingStandMenu", id26), "26 BrewingStandMenu");
        checkEq(VanillaMenuLayout.STONECUTTER, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/StonecutterMenu", id26), "26 StonecutterMenu");
        checkEq(VanillaMenuLayout.SMITHING, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/SmithingMenu", id26), "26 SmithingMenu");
        checkEq(VanillaMenuLayout.ANVIL, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/AnvilMenu", id26), "26 AnvilMenu");
        checkEq(VanillaMenuLayout.GRINDSTONE, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/GrindstoneMenu", id26), "26 GrindstoneMenu");

        // Legacy 1.7.10 canonical names (including null SymbolTable fallback).
        checkEq(VanillaMenuLayout.CRAFTING, VanillaMenuLayout.classifyInternalName("net/minecraft/inventory/ContainerWorkbench", null), "1.7 ContainerWorkbench");
        checkEq(VanillaMenuLayout.INVENTORY, VanillaMenuLayout.classifyInternalName("net/minecraft/inventory/ContainerPlayer", null), "1.7 ContainerPlayer");
        checkEq(VanillaMenuLayout.FURNACE, VanillaMenuLayout.classifyInternalName("net/minecraft/inventory/ContainerFurnace", null), "1.7 ContainerFurnace");
        checkEq(VanillaMenuLayout.BREWING_STAND_17, VanillaMenuLayout.classifyInternalName("net/minecraft/inventory/ContainerBrewingStand", null), "1.7 ContainerBrewingStand");
        checkEq(VanillaMenuLayout.ANVIL, VanillaMenuLayout.classifyInternalName("net/minecraft/inventory/ContainerRepair", null), "1.7 ContainerRepair");
        checkEq(null, VanillaMenuLayout.classifyInternalName("net/minecraft/world/inventory/ChestMenu", id26), "unknown ChestMenu");
        checkEq(null, VanillaMenuLayout.classify(null, id26), "null menu");

        // Synthetic mapped SymbolTable (no hardcoded obfuscated literals).
        String mappedCraft = SynthCraftingMenu.class.getName().replace('.', '/');
        String mappedWb17 = SynthLegacyWorkbench.class.getName().replace('.', '/');
        SymbolTable sym21 = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Arrays.asList(
            clsEntry("net/minecraft/world/inventory/CraftingMenu", mappedCraft)
        )));
        checkEq(VanillaMenuLayout.CRAFTING, VanillaMenuLayout.classify(new SynthCraftingMenu(), sym21), "mapped 1.21 CraftingMenu");
        checkEq(VanillaMenuLayout.CRAFTING, VanillaMenuLayout.classify(new SynthCraftingSub(), sym21), "mapped subclass");
        checkEq(null, VanillaMenuLayout.classify(new SynthUnknownMenu(), sym21), "unmapped class");

        String mappedBrew17 = SynthUnknownMenu.class.getName().replace('.', '/');
        SymbolTable sym17 = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10, Arrays.asList(
            clsEntry("net/minecraft/inventory/ContainerWorkbench", mappedWb17),
            clsEntry("net/minecraft/inventory/ContainerBrewingStand", mappedBrew17)
        )));
        checkEq(VanillaMenuLayout.CRAFTING, VanillaMenuLayout.classify(new SynthLegacyWorkbench(), sym17), "mapped 1.7 workbench");
        checkEq(VanillaMenuLayout.BREWING_STAND_17, VanillaMenuLayout.classify(new SynthUnknownMenu(), sym17), "mapped 1.7 brewing stand");

        // Verify exact slot ranges and disjointness across all 11 layouts.
        checkLayout(VanillaMenuLayout.CRAFTING, 0, new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9}, 3, 3, 10, 45);
        checkLayout(VanillaMenuLayout.INVENTORY, 0, new int[] {1, 2, 3, 4}, 2, 2, 9, 44);
        checkLayout(VanillaMenuLayout.FURNACE, 2, new int[] {0, 1}, 0, 0, 3, 38);
        checkLayout(VanillaMenuLayout.BLAST_FURNACE, 2, new int[] {0, 1}, 0, 0, 3, 38);
        checkLayout(VanillaMenuLayout.SMOKER, 2, new int[] {0, 1}, 0, 0, 3, 38);
        checkLayout(VanillaMenuLayout.BREWING_STAND, -1, new int[] {0, 1, 2, 3, 4}, 0, 0, 5, 40);
        checkLayout(VanillaMenuLayout.BREWING_STAND_17, -1, new int[] {0, 1, 2, 3}, 0, 0, 4, 39);
        checkLayout(VanillaMenuLayout.STONECUTTER, 1, new int[] {0}, 0, 0, 2, 37);
        checkLayout(VanillaMenuLayout.SMITHING, 3, new int[] {0, 1, 2}, 0, 0, 4, 39);
        checkLayout(VanillaMenuLayout.ANVIL, 2, new int[] {0, 1}, 0, 0, 3, 38);
        checkLayout(VanillaMenuLayout.GRINDSTONE, 2, new int[] {0, 1}, 0, 0, 3, 38);

        checkEq(SlotRole.BOTTLE, VanillaMenuLayout.BREWING_STAND.slotRole(0), "brew bottle 0");
        checkEq(SlotRole.INGREDIENT, VanillaMenuLayout.BREWING_STAND.slotRole(3), "brew ingredient");
        checkEq(SlotRole.BLAZE_POWDER, VanillaMenuLayout.BREWING_STAND.slotRole(4), "brew blaze");
        checkEq(SlotRole.BOTTLE, VanillaMenuLayout.BREWING_STAND_17.slotRole(0), "1.7 brew bottle 0");
        checkEq(SlotRole.INGREDIENT, VanillaMenuLayout.BREWING_STAND_17.slotRole(3), "1.7 brew ingredient");
        checkEq(SlotRole.PLAYER_MAIN, VanillaMenuLayout.BREWING_STAND_17.slotRole(4), "1.7 brew slot 4 is player main");
        checkEq(SlotRole.PLAYER_HOTBAR, VanillaMenuLayout.BREWING_STAND_17.slotRole(31), "1.7 brew slot 31 is hotbar");
        checkEq(SlotRole.FUEL, VanillaMenuLayout.FURNACE.slotRole(1), "furnace fuel");
        checkEq(SlotRole.TEMPLATE, VanillaMenuLayout.SMITHING.slotRole(0), "smithing template");
        checkEq(SlotRole.PLAYER_MAIN, VanillaMenuLayout.CRAFTING.slotRole(10), "craft main start");
        checkEq(SlotRole.PLAYER_HOTBAR, VanillaMenuLayout.CRAFTING.slotRole(37), "craft hotbar start");
        checkEq(SlotRole.OTHER, VanillaMenuLayout.INVENTORY.slotRole(5), "inv armor slot");
    }

    private static void checkLayout(
        VanillaMenuLayout l, int res, int[] inputs, int gw, int gh, int pStart, int pEnd
    ) {
        checkEq(res, l.resultSlot(), l + " result");
        check(Arrays.equals(inputs, l.inputSlots()), l + " inputs");
        checkEq(gw, l.gridWidth(), l + " gridW");
        checkEq(gh, l.gridHeight(), l + " gridH");
        checkEq(pStart, l.playerInvStart(), l + " invStart");
        checkEq(pEnd, l.playerInvEnd(), l + " invEnd");
        checkEq(36, pEnd - pStart + 1, l + " 36 player inv slots");
        Set<Integer> seen = new HashSet<Integer>();
        if (res >= 0) {
            check(seen.add(res), l + " res unique");
            check(res < l.minSlotCount(), l + " res in bounds");
        }
        for (int s : inputs) {
            check(seen.add(s), l + " input unique " + s);
            check(s < l.minSlotCount(), l + " input in bounds " + s);
        }
        for (int p = pStart; p <= pEnd; p++) {
            check(seen.add(p), l + " player unique " + p);
            check(p < l.minSlotCount(), l + " player in bounds " + p);
        }
    }

    // -----------------------------------------------------------------------
    // 2. Wire codecs (screen_session.blood byte-exact verification)
    // -----------------------------------------------------------------------

    private static void testWireCodecByteExactAndRoundTrip() {
        checkEq(7, VanillaJeiTransferBridge.PKT_JEI_TRANSFER_C2S, "v1 opcode");
        checkEq(10, VanillaJeiTransferBridge.PKT_JEI_TRANSFER_RESULT_S2C, "s2c opcode");
        checkEq(11, VanillaJeiTransferBridge.PKT_JEI_TRANSFER_V2_C2S, "v2 opcode");
        checkEq(22, VanillaJeiTransferBridge.JEI_TRANSFER_V1_C2S_BYTES, "v1 bytes");
        checkEq(30, VanillaJeiTransferBridge.JEI_TRANSFER_V2_C2S_BYTES, "v2 bytes");
        checkEq(48, VanillaJeiTransferBridge.JEI_TRANSFER_RESULT_S2C_BYTES, "s2c bytes");

        // Exact byte vector check for JeiTransferC2sV2 (30 B).
        JeiTransferC2sV2 v2 = new JeiTransferC2sV2(
            0x0102030405060708L,
            0x11223344,
            0x55667788,
            0x99AABBCC,
            0xFEDCBA9876543210L,
            TransferMode.CRAFT_ALL,
            true
        );
        byte[] expectedV2 = new byte[] {
            0x0B,                                                       // [0] opcode 11
            0x08, 0x07, 0x06, 0x05, 0x04, 0x03, 0x02, 0x01,             // [1..8] player_entity_id LE
            0x44, 0x33, 0x22, 0x11,                                     // [9..12] screen_id LE
            (byte) 0x88, 0x77, 0x66, 0x55,                              // [13..16] screen_rev LE
            (byte) 0xCC, (byte) 0xBB, (byte) 0xAA, (byte) 0x99,         // [17..20] recipe_id LE
            0x10, 0x32, 0x54, 0x76, (byte) 0x98, (byte) 0xBA, (byte) 0xDC, (byte) 0xFE, // [21..28] category_hash LE
            0x06                                                        // [29] flags: CraftAll(2) | PartialGhost(4)
        };
        byte[] rawV2 = v2.encode();
        check(Arrays.equals(expectedV2, rawV2), "JeiTransferC2sV2 exact wire bytes");
        checkEq(v2, JeiTransferC2sV2.decode(rawV2), "JeiTransferC2sV2 decode");
        checkEq(v2, JeiTransferC2sV2.decodeCompat(rawV2), "JeiTransferC2sV2 decodeCompat");

        // Exact byte vector check for JeiTransferResultS2c (48 B).
        JeiTransferResultS2c s2c = new JeiTransferResultS2c(
            0x0102030405060708L,
            42,
            100,
            12345,
            JeiTransferStatus.PARTIAL_GHOST,
            TransferMode.CRAFT_STACK,
            true,
            0x01020304,
            0x05060708,
            0x8000000100020001L,
            0x8000000000020000L,
            255
        );
        byte[] rawS2c = s2c.encode();
        checkEq(48, rawS2c.length, "s2c len");
        checkEq(10, rawS2c[0] & 0xFF, "s2c[0] opcode");
        checkEq(0x08, rawS2c[1] & 0xFF, "s2c[1] pid lsb");
        checkEq(0x01, rawS2c[8] & 0xFF, "s2c[8] pid msb");
        checkEq(42, Xxh64.le32(rawS2c, 9), "s2c[9..12] screen_id");
        checkEq(100, Xxh64.le32(rawS2c, 13), "s2c[13..16] screen_rev");
        checkEq(12345, Xxh64.le32(rawS2c, 17), "s2c[17..20] recipe_id");
        checkEq(9, rawS2c[21] & 0xFF, "s2c[21] status PartialGhost=9");
        checkEq(0x05, rawS2c[22] & 0xFF, "s2c[22] flags CraftStack(1)|Changed(4)=5");
        checkEq(255, rawS2c[23] & 0xFF, "s2c[23] missing_count=255");
        checkEq(0x01020304, Xxh64.le32(rawS2c, 24), "s2c[24..27] craft_count");
        checkEq(0x05060708, Xxh64.le32(rawS2c, 28), "s2c[28..31] dirty_count");
        checkEq(0x8000000100020001L, Xxh64.le64(rawS2c, 32), "s2c[32..39] missing_mask");
        checkEq(0x8000000000020000L, Xxh64.le64(rawS2c, 40), "s2c[40..47] ghost_mask");
        checkEq(s2c, JeiTransferResultS2c.decode(rawS2c), "s2c round-trip");

        // Legacy v1 promote/project and decodeCompat.
        JeiTransferC2s v1Max = new JeiTransferC2s(7L, 3, 5, 88, true);
        byte[] rawV1 = v1Max.encode();
        checkEq(22, rawV1.length, "v1 len");
        checkEq(7, rawV1[0] & 0xFF, "v1 opcode");
        checkEq(1, rawV1[21] & 0xFF, "v1 max flag");
        checkEq(v1Max, JeiTransferC2s.decode(rawV1), "v1 round-trip");
        JeiTransferC2sV2 promoted = JeiTransferC2sV2.decodeCompat(rawV1);
        checkEq(TransferMode.CRAFT_STACK, promoted.mode, "v1 max -> CraftStack");
        checkEq(0L, promoted.categoryHash, "v1 catHash=0");
        check(!promoted.allowPartialGhost, "v1 partialGhost=false");
        checkEq(v1Max, promoted.toV1(), "v2 -> v1 projection");

        JeiTransferC2s v1One = new JeiTransferC2s(7L, 3, 5, 88, false);
        checkEq(TransferMode.CRAFT_ONE, JeiTransferC2sV2.decodeCompat(v1One.encode()).mode, "v1 one -> CraftOne");
        check(!new JeiTransferC2sV2(1, 2, 3, 4, 5, TransferMode.FILL_GHOST_PATTERN, false).toV1().maxTransfer,
            "FillGhostPattern is not max");

        // Full matrix of all 4 TransferModes x 10 JeiTransferStatuses with non-zero slice offset.
        byte[] framed = new byte[5 + 30 + 48 + 3];
        for (TransferMode m : TransferMode.values()) {
            for (JeiTransferStatus st : JeiTransferStatus.values()) {
                JeiTransferC2sV2 c = new JeiTransferC2sV2(-1L ^ m.code(), m.code(), st.code(), 9, 0xCAFEBABEL, m, (st.code() & 1) == 1);
                c.encode(framed, 5);
                checkEq(c, JeiTransferC2sV2.decode(framed, 5, 30), "matrix c2s " + m + "/" + st);
                JeiTransferResultS2c r = new JeiTransferResultS2c(
                    c.playerEntityId, c.screenId, c.screenRev + 1, c.recipeId,
                    st, m, st == JeiTransferStatus.OK, 12, 3, 1L << 63, 1L << 0, st.code());
                r.encode(framed, 35);
                checkEq(r, JeiTransferResultS2c.decode(framed, 35, 48), "matrix s2c " + m + "/" + st);
            }
        }
    }

    private static void testWireCodecRejections() {
        byte[] v1 = new JeiTransferC2s(1, 2, 3, 4, true).encode();
        byte[] v2 = new JeiTransferC2sV2(1, 2, 3, 4, 5, TransferMode.CRAFT_ONE, false).encode();
        byte[] s2c = new JeiTransferResultS2c(1, 2, 3, 4, JeiTransferStatus.OK, TransferMode.CRAFT_ONE, false, 0, 0, 0, 0, 0).encode();

        expectIAE("v1 truncated", () -> JeiTransferC2s.decode(Arrays.copyOf(v1, 21)));
        expectIAE("v1 trailing", () -> JeiTransferC2s.decode(Arrays.copyOf(v1, 23)));
        expectIAE("v2 truncated", () -> JeiTransferC2sV2.decode(Arrays.copyOf(v2, 29)));
        expectIAE("v2 trailing", () -> JeiTransferC2sV2.decode(Arrays.copyOf(v2, 31)));
        expectIAE("s2c truncated", () -> JeiTransferResultS2c.decode(Arrays.copyOf(s2c, 47)));
        expectIAE("s2c trailing", () -> JeiTransferResultS2c.decode(Arrays.copyOf(s2c, 49)));

        // Reserved flags.
        for (int bit = 1; bit < 8; bit++) {
            final byte[] bad = v1.clone();
            bad[21] = (byte) (1 << bit);
            expectIAE("v1 reserved bit " + bit, () -> JeiTransferC2s.decode(bad));
        }
        for (int bit = 3; bit < 8; bit++) {
            final byte[] bad2 = v2.clone();
            bad2[29] = (byte) (1 << bit);
            expectIAE("v2 reserved bit " + bit, () -> JeiTransferC2sV2.decode(bad2));
            final byte[] badS = s2c.clone();
            badS[22] = (byte) (1 << bit);
            expectIAE("s2c reserved bit " + bit, () -> JeiTransferResultS2c.decode(badS));
        }

        // Invalid status tag and wrong opcodes.
        byte[] badStatus = s2c.clone();
        badStatus[21] = 10;
        expectIAE("s2c status=10", () -> JeiTransferResultS2c.decode(badStatus));
        byte[] badOp = v2.clone();
        badOp[0] = 9;
        expectIAE("v2 wrong op", () -> JeiTransferC2sV2.decodeCompat(badOp));
        expectIAE("missingCount 256", () -> new JeiTransferResultS2c(1, 2, 3, 4, JeiTransferStatus.OK, TransferMode.CRAFT_ONE, false, 0, 0, 0, 0, 256));
        expectIAE("missingCount -1", () -> new JeiTransferResultS2c(1, 2, 3, 4, JeiTransferStatus.OK, TransferMode.CRAFT_ONE, false, 0, 0, 0, 0, -1));
    }

    private static void testUtilityWireCodecJut1AndJup1() {
        byte[] jut = new byte[24];
        Xxh64.putLe32(jut, 0, VanillaJeiTransferBridge.UTILITY_MAGIC);
        jut[4] = 1;
        jut[5] = 0;
        jut[6] = 12; // GiveItem
        putLe64(jut, 8, ITEM_DIAMOND);
        putLe64(jut, 16, 16L);
        UtilityRequest req = UtilityRequest.decodeJut1(jut, 0, 24);
        checkEq(UtilityAction.GIVE_ITEM, req.action, "jut1 action");
        checkEq(ITEM_DIAMOND, req.itemHash, "jut1 itemHash");
        checkEq(16, req.count, "jut1 count");
        checkEq(VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, req.giveKind, "jut1 default giveKind");
        checkEq(VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, req.giveKind(), "jut1 default giveKind()");
        checkEq(CheatGiveTarget.INVENTORY, req.giveTarget, "jut1 default giveTarget");
        checkEq(CheatGiveTarget.INVENTORY, req.giveTarget(), "jut1 default giveTarget()");
        checkEq(VanillaJeiTransferBridge.UTILITY_NO_HOTBAR_SLOT, req.giveHotbarSlot, "jut1 default hotbarSlot");
        checkEq(VanillaJeiTransferBridge.UTILITY_NO_HOTBAR_SLOT, req.giveHotbarSlot(), "jut1 default hotbarSlot()");

        byte[] jup = new byte[36];
        Xxh64.putLe32(jup, 0, VanillaJeiTransferBridge.UTILITY_PKT_MAGIC);
        jup[4] = 1;
        Xxh64.putLe32(jup, 8, 77);
        System.arraycopy(jut, 0, jup, 12, 24);
        UtilityEnvelope env = UtilityEnvelope.decode(jup, 0, 36);
        checkEq(77, env.seq, "jup1 seq");
        checkEq(UtilityAction.GIVE_ITEM, env.request.action, "jup1 action");

        byte[] badJup = jup.clone();
        badJup[6] = 1; // reserved non-zero
        expectIAE("jup1 reserved", () -> UtilityEnvelope.decode(badJup, 0, 36));
        byte[] badGive = jut.clone();
        putLe64(badGive, 16, VanillaJeiTransferBridge.MAX_GIVE_COUNT + 1L);
        expectIAE("jut1 give overflow", () -> UtilityRequest.decodeJut1(badGive, 0, 24));
    }

    private static void testLegacy17WireChannelAndFrameBounds() {
        checkEq(20, VanillaJeiTransferBridge.LEGACY_17_MAX_CHANNEL_LEN, "legacy 1.7 max channel len");
        checkEq(80, VanillaJeiTransferBridge.LEGACY_17_MAX_CHANNEL_UTF8_BYTES, "legacy 1.7 max channel UTF-8 bytes");
        checkEq(32_766, VanillaJeiTransferBridge.LEGACY_17_MAX_C2S_PAYLOAD_BYTES, "legacy 1.7 max C2S payload bytes");
        checkEq(65_535, VanillaJeiTransferBridge.LEGACY_17_MAX_PAYLOAD_BYTES, "legacy 1.7 max S2C payload bytes");
        checkEq("marrow:jei_tx", VanillaJeiTransferBridge.CHANNEL_LEGACY_17, "legacy 1.7 tx channel");
        checkEq("marrow:jei_util", VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17, "legacy 1.7 util channel");
        check(VanillaJeiTransferBridge.CHANNEL_LEGACY_17.length() <= 20, "legacy 1.7 tx len <= 20");
        check(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17.length() <= 20, "legacy 1.7 util len <= 20");

        check(VanillaJeiTransferBridge.isReservedLegacy17WireAlias(VanillaJeiTransferBridge.CHANNEL_LEGACY_17),
            "marrow:jei_tx is reserved alias");
        check(VanillaJeiTransferBridge.isReservedLegacy17WireAlias(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17),
            "marrow:jei_util is reserved alias");
        check(!VanillaJeiTransferBridge.isReservedLegacy17WireAlias(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL),
            "canonical recipe_transfer not reserved alias");
        check(!VanillaJeiTransferBridge.isReservedLegacy17WireAlias(VanillaJeiTransferBridge.UTILITY_CHANNEL),
            "canonical jei_utility not reserved alias");
        check(!VanillaJeiTransferBridge.isReservedLegacy17WireAlias("marrow:ghost_set"),
            "other short channel not reserved alias");
        check(!VanillaJeiTransferBridge.isReservedLegacy17WireAlias(null), "null not reserved alias");

        String ch20 = "12345678901234567890";
        String ch21 = "123456789012345678901";

        checkEq(VanillaJeiTransferBridge.CHANNEL_LEGACY_17,
            VanillaJeiTransferBridge.toLegacy17WireChannel(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL),
            "canonical recipe_transfer -> legacy");
        checkEq(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17,
            VanillaJeiTransferBridge.toLegacy17WireChannel(VanillaJeiTransferBridge.UTILITY_CHANNEL),
            "canonical jei_utility -> legacy");
        // Reserved wire aliases must be rejected as canonical inputs so they cannot collide on round-trip.
        checkEq(null, VanillaJeiTransferBridge.toLegacy17WireChannel(VanillaJeiTransferBridge.CHANNEL_LEGACY_17),
            "reserved legacy tx alias rejected as canonical input");
        checkEq(null, VanillaJeiTransferBridge.toLegacy17WireChannel(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17),
            "reserved legacy util alias rejected as canonical input");
        checkEq(null, VanillaJeiTransferBridge.fromLegacy17WireChannel(
            VanillaJeiTransferBridge.toLegacy17WireChannel("marrow:jei_tx")),
            "raw marrow:jei_tx does not silently rewrite to recipe_transfer");
        checkEq(null, VanillaJeiTransferBridge.fromLegacy17WireChannel(
            VanillaJeiTransferBridge.toLegacy17WireChannel("marrow:jei_util")),
            "raw marrow:jei_util does not silently rewrite to jei_utility");
        checkEq("a", VanillaJeiTransferBridge.toLegacy17WireChannel("a"), "1-char passthrough");
        checkEq("marrow:ghost_set", VanillaJeiTransferBridge.toLegacy17WireChannel("marrow:ghost_set"),
            "unknown <= 20 passthrough");
        checkEq(ch20, VanillaJeiTransferBridge.toLegacy17WireChannel(ch20), "unknown 20-char passthrough");
        checkEq(null, VanillaJeiTransferBridge.toLegacy17WireChannel(ch21), "unknown 21-char rejected");
        checkEq(null, VanillaJeiTransferBridge.toLegacy17WireChannel(""), "empty rejected");
        checkEq(null, VanillaJeiTransferBridge.toLegacy17WireChannel(null), "null rejected");

        checkEq(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL,
            VanillaJeiTransferBridge.fromLegacy17WireChannel(VanillaJeiTransferBridge.CHANNEL_LEGACY_17),
            "legacy tx -> canonical");
        checkEq(VanillaJeiTransferBridge.UTILITY_CHANNEL,
            VanillaJeiTransferBridge.fromLegacy17WireChannel(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17),
            "legacy util -> canonical");
        checkEq(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL,
            VanillaJeiTransferBridge.fromLegacy17WireChannel(
                VanillaJeiTransferBridge.toLegacy17WireChannel(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL)),
            "round-trip recipe_transfer");
        checkEq(VanillaJeiTransferBridge.UTILITY_CHANNEL,
            VanillaJeiTransferBridge.fromLegacy17WireChannel(
                VanillaJeiTransferBridge.toLegacy17WireChannel(VanillaJeiTransferBridge.UTILITY_CHANNEL)),
            "round-trip jei_utility");
        checkEq(VanillaJeiTransferBridge.CHANNEL_LEGACY_17,
            VanillaJeiTransferBridge.toLegacy17WireChannel(
                VanillaJeiTransferBridge.fromLegacy17WireChannel(VanillaJeiTransferBridge.CHANNEL_LEGACY_17)),
            "wire -> canonical -> wire round-trip tx");
        checkEq(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17,
            VanillaJeiTransferBridge.toLegacy17WireChannel(
                VanillaJeiTransferBridge.fromLegacy17WireChannel(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17)),
            "wire -> canonical -> wire round-trip util");
        checkEq("marrow:ghost_set",
            VanillaJeiTransferBridge.fromLegacy17WireChannel(
                VanillaJeiTransferBridge.toLegacy17WireChannel("marrow:ghost_set")),
            "round-trip unknown short channel");
        checkEq(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL,
            VanillaJeiTransferBridge.fromLegacy17WireChannel(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL),
            "canonical passthrough on fromLegacy17");
        checkEq(VanillaJeiTransferBridge.UTILITY_CHANNEL,
            VanillaJeiTransferBridge.fromLegacy17WireChannel(VanillaJeiTransferBridge.UTILITY_CHANNEL),
            "canonical utility passthrough on fromLegacy17");
        checkEq(null, VanillaJeiTransferBridge.fromLegacy17WireChannel(""), "fromLegacy17 empty rejected");
        checkEq(null, VanillaJeiTransferBridge.fromLegacy17WireChannel(null), "fromLegacy17 null rejected");

        // UTF-8 / UTF-16 char-length and unpaired surrogate guards (PacketBuffer.readStringFromBuffer(20)).
        String twoByte20 = repeatString("\u00E9", 20);
        String cjk20 = repeatString("\u4E2D", 20);
        String cjk21 = repeatString("\u4E2D", 21);
        String supp10 = repeatString("\uD83D\uDE00", 10);
        String supp11 = repeatString("\uD83D\uDE00", 11);
        String supp20 = repeatString("\uD83D\uDE00", 20);
        String ascii19PlusSupp = "1234567890123456789\uD83D\uDE00";
        checkEq(40, twoByte20.getBytes(StandardCharsets.UTF_8).length, "20x 2-byte UTF-8 is 40 B");
        checkEq(60, cjk20.getBytes(StandardCharsets.UTF_8).length, "20x 3-byte UTF-8 is 60 B");
        checkEq(40, supp10.getBytes(StandardCharsets.UTF_8).length, "10x 4-byte UTF-8 is 40 B");
        checkEq(80, supp20.getBytes(StandardCharsets.UTF_8).length, "20x 4-byte UTF-8 is 80 B");
        checkEq(40, supp20.length(), "20x 4-byte UTF-8 is 40 UTF-16 units");

        byte[] empty = new byte[0];
        String[] validUtf8Channels = new String[] { twoByte20, cjk20, supp10 };
        for (int i = 0; i < validUtf8Channels.length; i++) {
            String ch = validUtf8Channels[i];
            checkEq(ch, VanillaJeiTransferBridge.toLegacy17WireChannel(ch), "valid UTF-8 channel " + i);
            check(VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch, empty), "C2S valid UTF-8 channel " + i);
            check(VanillaJeiTransferBridge.isValidLegacy17S2cFrame(ch, empty), "S2C valid UTF-8 channel " + i);
            check(VanillaJeiTransferBridge.isValidLegacy17Frame(ch, empty), "frame valid UTF-8 channel " + i);
        }
        String loneHigh = String.valueOf((char) 0xD800);
        String loneLow = String.valueOf((char) 0xDC00);
        String[] invalidUtf8Channels = new String[] {
            cjk21, supp11, supp20, ascii19PlusSupp,
            loneHigh, loneHigh + "a", loneLow, "a" + loneLow, loneLow + loneHigh, loneHigh + "\uD83D\uDE00"
        };
        for (int i = 0; i < invalidUtf8Channels.length; i++) {
            String ch = invalidUtf8Channels[i];
            checkEq(null, VanillaJeiTransferBridge.toLegacy17WireChannel(ch), "invalid UTF-8 channel " + i);
            check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch, empty), "C2S invalid UTF-8 channel " + i);
            check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(ch, empty), "S2C invalid UTF-8 channel " + i);
            check(!VanillaJeiTransferBridge.isValidLegacy17Frame(ch, empty), "frame invalid UTF-8 channel " + i);
        }

        // Directional payload bounds: C17 C2S max 32,766 vs S3F S2C max 65,535.
        byte[] c2sMax = new byte[32_766];
        byte[] c2sTooBig = new byte[32_767];
        byte[] s2cMax = new byte[65_535];
        byte[] s2cTooBig = new byte[65_536];

        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(null, empty), "C2S null channel invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, null),
            "C2S null payload invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(null, empty), "S2C null channel invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, null),
            "S2C null payload invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17Frame(null, null), "both null invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame("", empty), "C2S empty channel invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame("", empty), "S2C empty channel invalid");
        check(VanillaJeiTransferBridge.isValidLegacy17C2sFrame("a", empty), "C2S 1-char empty payload valid");
        check(VanillaJeiTransferBridge.isValidLegacy17S2cFrame("a", empty), "S2C 1-char empty payload valid");
        check(VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch20, empty), "C2S 20-char channel valid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch21, empty), "C2S 21-char channel invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(ch21, empty), "S2C 21-char channel invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, empty),
            "C2S 22-char canonical channel invalid on legacy 1.7 wire");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, empty),
            "S2C 22-char canonical channel invalid on legacy 1.7 wire");

        check(VanillaJeiTransferBridge.isValidLegacy17C2sFrame("a", c2sMax), "C2S 32766-byte payload valid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame("a", c2sTooBig), "C2S 32767-byte payload invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, s2cMax),
            "C2S 65535-byte payload invalid");
        check(VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch20, c2sMax), "C2S 20-char + 32766 bytes valid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch20, c2sTooBig), "C2S 20-char + 32767 bytes invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(ch21, c2sMax), "C2S 21-char + 32766 bytes invalid");

        check(VanillaJeiTransferBridge.isValidLegacy17S2cFrame("a", c2sMax), "S2C 32766-byte payload valid");
        check(VanillaJeiTransferBridge.isValidLegacy17S2cFrame("a", c2sTooBig), "S2C 32767-byte payload valid");
        check(VanillaJeiTransferBridge.isValidLegacy17S2cFrame(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, s2cMax),
            "S2C 65535-byte payload valid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, s2cTooBig),
            "S2C 65536-byte payload invalid");
        check(VanillaJeiTransferBridge.isValidLegacy17S2cFrame(ch20, s2cMax), "S2C 20-char + 65535 bytes valid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(ch20, s2cTooBig), "S2C 20-char + 65536 bytes invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(ch21, s2cMax), "S2C 21-char + 65535 bytes invalid");

        // Direction-agnostic helper stays fail-closed at the tighter C2S cap (32,766).
        check(VanillaJeiTransferBridge.isValidLegacy17Frame("a", c2sMax), "frame 32766-byte payload valid");
        check(!VanillaJeiTransferBridge.isValidLegacy17Frame("a", c2sTooBig), "frame 32767-byte payload invalid");
        check(!VanillaJeiTransferBridge.isValidLegacy17Frame(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, s2cMax),
            "frame 65535-byte payload invalid");
    }

    private static String repeatString(String unit, int count) {
        StringBuilder sb = new StringBuilder(unit.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(unit);
        }
        return sb.toString();
    }

    private static byte[] buildRawJut2(
        int magic, int version, int targetTag, int hotbarSlot, int kind,
        int metaId, long key, long count
    ) {
        byte[] raw = new byte[32];
        Xxh64.putLe32(raw, 0, magic);
        raw[4] = (byte) version;
        raw[5] = (byte) (version >>> 8);
        raw[6] = (byte) targetTag;
        raw[7] = (byte) hotbarSlot;
        raw[8] = (byte) kind;
        Xxh64.putLe32(raw, 12, metaId);
        putLe64(raw, 16, key);
        putLe64(raw, 24, count);
        return raw;
    }

    private static void testUtilityWireCodecJut2() {
        checkEq(0x4A555432, VanillaJeiTransferBridge.UTILITY_GIVE_EX_MAGIC, "jut2 magic constant");
        checkEq(1, VanillaJeiTransferBridge.UTILITY_GIVE_EX_VERSION, "jut2 version constant");
        checkEq(32, VanillaJeiTransferBridge.UTILITY_GIVE_EX_BYTES, "jut2 length constant");
        checkEq(9, VanillaJeiTransferBridge.UTILITY_HOTBAR_SLOTS, "jut2 hotbar slots constant");
        checkEq(-1, VanillaJeiTransferBridge.UTILITY_NO_HOTBAR_SLOT, "jut2 no-hotbar-slot sentinel");
        checkEq(0, VanillaJeiTransferBridge.UTILITY_GIVE_TARGET_INVENTORY, "jut2 target inventory constant");
        checkEq(1, VanillaJeiTransferBridge.UTILITY_GIVE_TARGET_CURSOR, "jut2 target cursor constant");
        checkEq(2, VanillaJeiTransferBridge.UTILITY_GIVE_TARGET_HOTBAR_SLOT, "jut2 target hotbar constant");
        checkEq(2, VanillaJeiTransferBridge.UTILITY_GIVE_TARGET_MAX, "jut2 target max constant");
        checkEq(0, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, "jut2 kind item constant");
        checkEq(1, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BLOCK, "jut2 kind block constant");
        checkEq(2, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_FLUID, "jut2 kind fluid constant");
        checkEq(3, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_CHEMICAL, "jut2 kind chemical constant");
        checkEq(4, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ENERGY, "jut2 kind energy constant");
        checkEq(5, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ENTITY, "jut2 kind entity constant");
        checkEq(6, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BIOME, "jut2 kind biome constant");
        checkEq(255, VanillaJeiTransferBridge.UTILITY_GIVE_KIND_MAX, "jut2 kind max constant");
        check(!VanillaJeiTransferBridge.isValidGiveKind(-1), "isValidGiveKind rejects -1");
        check(VanillaJeiTransferBridge.isValidGiveKind(0), "isValidGiveKind accepts 0");
        check(VanillaJeiTransferBridge.isValidGiveKind(6), "isValidGiveKind accepts 6");
        check(VanillaJeiTransferBridge.isValidGiveKind(255), "isValidGiveKind accepts 255");
        check(!VanillaJeiTransferBridge.isValidGiveKind(256), "isValidGiveKind rejects 256");

        checkEq(CheatGiveTarget.INVENTORY, CheatGiveTarget.fromCode(0), "target 0");
        checkEq(CheatGiveTarget.MOUSE_PICKUP, CheatGiveTarget.fromCode(1), "target 1");
        checkEq(CheatGiveTarget.HOTBAR_SLOT, CheatGiveTarget.fromCode(2), "target 2");
        checkEq(null, CheatGiveTarget.fromCode(-1), "target -1");
        checkEq(null, CheatGiveTarget.fromCode(3), "target 3");
        checkEq(null, CheatGiveTarget.fromCode(255), "target 255");

        // Exact little-endian wire layout matching mods/jei/utility.blood.
        long highBitKey = 0x8000000012345678L;
        int highBitMeta = 0xDEADBEEF;
        byte[] rawInv = buildRawJut2(0x4A555432, 1, 0, 0, 0xFF, highBitMeta, highBitKey, 32L);
        checkEq('2', rawInv[0], "jut2 magic byte 0");
        checkEq('T', rawInv[1], "jut2 magic byte 1");
        checkEq('U', rawInv[2], "jut2 magic byte 2");
        checkEq('J', rawInv[3], "jut2 magic byte 3");
        CheatGiveRequest decInv = CheatGiveRequest.decode(rawInv);
        checkEq(255, decInv.kind, "jut2 inv kind");
        checkEq(highBitKey, decInv.key, "jut2 inv key");
        checkEq(highBitMeta, decInv.metaId, "jut2 inv metaId");
        checkEq(32, decInv.count, "jut2 inv count");
        checkEq(CheatGiveTarget.INVENTORY, decInv.target, "jut2 inv target");
        checkEq(0, decInv.hotbarSlot, "jut2 inv slot");
        check(Arrays.equals(rawInv, decInv.encode()), "jut2 inv encode byte-exact");

        // MousePickup with subtype (matches mods/jei/p2_tests.blood).
        CheatGiveRequest cur = new CheatGiveRequest(1, ITEM_DIAMOND, 555, 1, CheatGiveTarget.MOUSE_PICKUP, 0);
        byte[] framed = new byte[5 + 32 + 4];
        Arrays.fill(framed, (byte) 0xA5);
        cur.encode(framed, 5);
        for (int i = 0; i < 5; i++) {
            checkEq((byte) 0xA5, framed[i], "jut2 leading sentinel " + i);
        }
        for (int i = 37; i < framed.length; i++) {
            checkEq((byte) 0xA5, framed[i], "jut2 trailing sentinel " + i);
        }
        CheatGiveRequest decCur = CheatGiveRequest.decode(framed, 5, 32);
        checkEq(cur, decCur, "jut2 cursor slice round-trip");
        checkEq(cur.hashCode(), decCur.hashCode(), "jut2 cursor hashCode");
        check(decCur.toString().contains("MOUSE_PICKUP"), "jut2 toString target");
        check(!decCur.equals(decInv), "jut2 distinct requests unequal");

        // UtilityRequest.decodeJut2 preserves kind, target, and hotbarSlot, and does not fall back to inventory.
        UtilityRequest projInv = UtilityRequest.decodeJut2(rawInv, 0, 32);
        checkEq(255, projInv.giveKind, "jut2 inv decoded kind");
        checkEq(CheatGiveTarget.INVENTORY, projInv.giveTarget, "jut2 inv decoded target");
        checkEq(VanillaJeiTransferBridge.UTILITY_NO_HOTBAR_SLOT, projInv.giveHotbarSlot, "jut2 inv decoded hotbarSlot");
        FakeUtilityOps opInv = new FakeUtilityOps(true, false);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
            VanillaJeiTransferBridge.executeUtility(opInv, projInv, true).statusCode,
            "jut2 non-item kind 255 rejected on basic ops");
        checkEq(0, opInv.mutations, "jut2 non-item kind 255 zero mutations on basic ops");
        TargetedUtilityOps awareInv = new TargetedUtilityOps(true, false);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(awareInv, projInv, true).statusCode,
            "jut2 kind 255 allowed on kind-aware ops");
        checkEq(255, awareInv.lastKind, "jut2 kind-aware ops saw kind 255");
        byte[] rawItemInv = new CheatGiveRequest(
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, ITEM_DIAMOND, highBitMeta, 32,
            CheatGiveTarget.INVENTORY, 0).encode();
        UtilityRequest projItemInv = UtilityRequest.decodeJut2(rawItemInv, 0, 32);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(opInv, projItemInv, true).statusCode,
            "jut2 ITEM inventory allowed for OP on basic ops");
        checkEq(1, opInv.mutations, "jut2 ITEM inventory mutated once");

        UtilityRequest proj = UtilityRequest.decodeJut2(framed, 5, 32);
        checkEq(UtilityAction.GIVE_ITEM, proj.action, "jut2 projected action");
        checkEq(ITEM_DIAMOND, proj.itemHash, "jut2 projected itemHash");
        checkEq(1, proj.count, "jut2 projected count");
        checkEq(555, proj.metaId, "jut2 projected metaId");
        checkEq(1, proj.giveKind, "jut2 projected kind");
        checkEq(CheatGiveTarget.MOUSE_PICKUP, proj.giveTarget, "jut2 projected target");
        checkEq(VanillaJeiTransferBridge.UTILITY_NO_HOTBAR_SLOT, proj.giveHotbarSlot, "jut2 projected hotbarSlot");
        FakeUtilityOps survCur = new FakeUtilityOps(false, false);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN,
            VanillaJeiTransferBridge.executeUtility(survCur, proj, true).statusCode,
            "jut2 denied for non-OP survival");
        checkEq(0, survCur.mutations, "jut2 denied non-OP zero mutations");
        FakeUtilityOps opBasicCur = new FakeUtilityOps(true, false);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
            VanillaJeiTransferBridge.executeUtility(opBasicCur, proj, true).statusCode,
            "jut2 cursor rejected on ops without cursor support");
        checkEq(0, opBasicCur.mutations, "jut2 unsupported cursor zero inventory mutations");

        // HotbarSlot 0..8 and MAX_GIVE_COUNT boundary.
        for (int slot = 0; slot < 9; slot++) {
            int cnt = (slot == 8) ? VanillaJeiTransferBridge.MAX_GIVE_COUNT : (slot + 1);
            CheatGiveRequest hb = new CheatGiveRequest(slot, ITEM_STICK, slot * 17, cnt, CheatGiveTarget.HOTBAR_SLOT, slot);
            byte[] hbRaw = hb.encode();
            checkEq(hb, CheatGiveRequest.decode(hbRaw), "jut2 hotbar slot " + slot);
            UtilityRequest hbReq = UtilityRequest.decodeJut2(hbRaw, 0, 32);
            checkEq(slot, hbReq.giveKind, "jut2 decodeJut2 hotbar kind " + slot);
            checkEq(CheatGiveTarget.HOTBAR_SLOT, hbReq.giveTarget, "jut2 decodeJut2 hotbar target " + slot);
            checkEq(slot, hbReq.giveHotbarSlot, "jut2 decodeJut2 hotbar slot " + slot);
        }

        // Null and slice-bounds rejections.
        final byte[] valid = rawInv.clone();
        expectIAE("jut2 null decode", () -> CheatGiveRequest.decode(null));
        expectIAE("jut2 null slice", () -> CheatGiveRequest.decode(null, 0, 32));
        expectIAE("jut2 neg off", () -> CheatGiveRequest.decode(valid, -1, 32));
        expectIAE("jut2 neg len", () -> CheatGiveRequest.decode(valid, 0, -1));
        expectIAE("jut2 slice past end", () -> CheatGiveRequest.decode(valid, 1, 32));
        expectIAE("jut2 off overflow", () -> CheatGiveRequest.decode(valid, Integer.MAX_VALUE, 32));
        expectIAE("jut2 len overflow", () -> CheatGiveRequest.decode(valid, 0, Integer.MAX_VALUE));
        expectIAE("jut2 encode null", () -> cur.encode(null, 0));
        expectIAE("jut2 encode short", () -> cur.encode(new byte[31], 0));

        // Length rejections (including 24 B JUT1 and 36 B JUP1).
        for (int badLen : new int[] { 0, 24, 31, 33, 36 }) {
            final byte[] buf = Arrays.copyOf(valid, badLen);
            expectIAE("jut2 len " + badLen, () -> CheatGiveRequest.decode(buf));
        }

        // Bad magic (each byte flipped, JUT1 magic, and big-endian ASCII).
        for (int b = 0; b < 4; b++) {
            final byte[] bad = valid.clone();
            bad[b] ^= 0x01;
            expectIAE("jut2 magic byte " + b, () -> CheatGiveRequest.decode(bad));
        }
        expectIAE("jut2 jut1 magic", () -> CheatGiveRequest.decode(
            buildRawJut2(VanillaJeiTransferBridge.UTILITY_MAGIC, 1, 0, 0, 0, 0, ITEM_DIAMOND, 1L)));
        expectIAE("jut2 big-endian magic", () -> CheatGiveRequest.decode(
            buildRawJut2(0x3254554A, 1, 0, 0, 0, 0, ITEM_DIAMOND, 1L)));

        // Bad version.
        for (int badVer : new int[] { 0, 2, 0x0101, 0xFFFF }) {
            final byte[] bad = buildRawJut2(0x4A555432, badVer, 0, 0, 0, 0, ITEM_DIAMOND, 1L);
            expectIAE("jut2 version " + badVer, () -> CheatGiveRequest.decode(bad));
        }

        // Non-zero reserved bytes 9..11.
        for (int idx = 9; idx <= 11; idx++) {
            for (int val : new int[] { 1, 0x80 }) {
                final byte[] bad = valid.clone();
                bad[idx] = (byte) val;
                expectIAE("jut2 reserved[" + idx + "]=" + val, () -> CheatGiveRequest.decode(bad));
            }
        }

        // Invalid target tags and hotbar slots (both CheatGiveRequest.decode and UtilityRequest.decodeJut2).
        for (int badTag : new int[] { 3, 0xFF }) {
            final byte[] bad = buildRawJut2(0x4A555432, 1, badTag, 0, 0, 0, ITEM_DIAMOND, 1L);
            expectIAE("jut2 target tag " + badTag, () -> CheatGiveRequest.decode(bad));
            expectIAE("decodeJut2 target tag " + badTag, () -> UtilityRequest.decodeJut2(bad, 0, 32));
        }
        final byte[] invBadSlot = buildRawJut2(0x4A555432, 1, 0, 1, 0, 0, ITEM_DIAMOND, 1L);
        final byte[] curBadSlot = buildRawJut2(0x4A555432, 1, 1, 0xFF, 0, 0, ITEM_DIAMOND, 1L);
        final byte[] hbSlot9 = buildRawJut2(0x4A555432, 1, 2, 9, 0, 0, ITEM_DIAMOND, 1L);
        final byte[] hbSlot255 = buildRawJut2(0x4A555432, 1, 2, 0xFF, 0, 0, ITEM_DIAMOND, 1L);
        expectIAE("jut2 inv nonzero slot", () -> CheatGiveRequest.decode(invBadSlot));
        expectIAE("decodeJut2 inv nonzero slot", () -> UtilityRequest.decodeJut2(invBadSlot, 0, 32));
        expectIAE("jut2 cursor nonzero slot", () -> CheatGiveRequest.decode(curBadSlot));
        expectIAE("decodeJut2 cursor nonzero slot", () -> UtilityRequest.decodeJut2(curBadSlot, 0, 32));
        expectIAE("jut2 hotbar slot 9", () -> CheatGiveRequest.decode(hbSlot9));
        expectIAE("decodeJut2 hotbar slot 9", () -> UtilityRequest.decodeJut2(hbSlot9, 0, 32));
        expectIAE("jut2 hotbar slot 255", () -> CheatGiveRequest.decode(hbSlot255));
        expectIAE("decodeJut2 hotbar slot 255", () -> UtilityRequest.decodeJut2(hbSlot255, 0, 32));

        // Zero key and invalid counts (including i64.MIN, 2305, and upper-32-bit overflow).
        checkEq(2304, VanillaJeiTransferBridge.MAX_GIVE_COUNT, "max give count is 36 * 64");
        check(VanillaJeiTransferBridge.isValidGiveCount(1L), "isValidGiveCount(1)");
        check(VanillaJeiTransferBridge.isValidGiveCount(2304L), "isValidGiveCount(2304)");
        expectIAE("jut2 zero key", () -> CheatGiveRequest.decode(
            buildRawJut2(0x4A555432, 1, 0, 0, 0, 0, 0L, 1L)));
        checkEq(2304, CheatGiveRequest.decode(
            buildRawJut2(0x4A555432, 1, 0, 0, 0, 0, 1L, 2304L)).count, "jut2 key=1 inv count=2304 accepted");
        checkEq(2304, UtilityRequest.decodeJut2(
            buildRawJut2(0x4A555432, 1, 0, 0, 0, 0, 1L, 2304L), 0, 32).count, "decodeJut2 count=2304 accepted");
        byte[] okJut1 = new byte[24];
        Xxh64.putLe32(okJut1, 0, VanillaJeiTransferBridge.UTILITY_MAGIC);
        okJut1[4] = 1;
        okJut1[6] = 12; // GiveItem
        putLe64(okJut1, 8, 1L);
        putLe64(okJut1, 16, 2304L);
        checkEq(2304, UtilityRequest.decodeJut1(okJut1, 0, 24).count, "decodeJut1 count=2304 accepted");
        putLe64(okJut1, 16, 1L);
        checkEq(1, UtilityRequest.decodeJut1(okJut1, 0, 24).count, "decodeJut1 count=1 accepted");
        checkEq(1, CheatGiveRequest.decode(
            buildRawJut2(0x4A555432, 1, 0, 0, 0, 0, 1L, 1L)).count, "jut2 count=1 accepted");
        long[] badCounts = new long[] {
            0L, -1L, Long.MIN_VALUE,
            VanillaJeiTransferBridge.MAX_GIVE_COUNT + 1L,
            1L << 32, (1L << 32) | 1L, 0xFFFFFFFF00000001L, Long.MAX_VALUE
        };
        for (long bc : badCounts) {
            check(!VanillaJeiTransferBridge.isValidGiveCount(bc), "isValidGiveCount rejects " + bc);
            final byte[] bad = buildRawJut2(0x4A555432, 1, 0, 0, 0, 0, 1L, bc);
            expectIAE("jut2 count " + bc, () -> CheatGiveRequest.decode(bad));
            expectIAE("decodeJut2 count " + bc, () -> UtilityRequest.decodeJut2(bad, 0, 32));
            final byte[] badJut1 = okJut1.clone();
            putLe64(badJut1, 16, bc);
            expectIAE("jut1 count parity " + bc, () -> UtilityRequest.decodeJut1(badJut1, 0, 24));
        }

        // Constructor invariants.
        expectIAE("jut2 ctor kind -1", () -> new CheatGiveRequest(-1, ITEM_DIAMOND, 0, 1, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor kind 256", () -> new CheatGiveRequest(256, ITEM_DIAMOND, 0, 1, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor key 0", () -> new CheatGiveRequest(0, 0L, 0, 1, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor count 0", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, 0, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor count -1", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, -1, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor count min", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, Integer.MIN_VALUE, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor count over", () -> new CheatGiveRequest(
            0, ITEM_DIAMOND, 0, VanillaJeiTransferBridge.MAX_GIVE_COUNT + 1, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor count max", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, Integer.MAX_VALUE, CheatGiveTarget.INVENTORY, 0));
        expectIAE("jut2 ctor null target", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, 1, null, 0));
        expectIAE("jut2 ctor inv slot 1", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, 1, CheatGiveTarget.INVENTORY, 1));
        expectIAE("jut2 ctor hotbar -1", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, 1, CheatGiveTarget.HOTBAR_SLOT, -1));
        expectIAE("jut2 ctor hotbar 9", () -> new CheatGiveRequest(0, ITEM_DIAMOND, 0, 1, CheatGiveTarget.HOTBAR_SLOT, 9));
    }

    private static void testUtilityJut2TargetDispatchAndRejections() {
        // 1. INVENTORY target through TargetedUtilityOps preserves kind and touches only inventory.
        byte[] invRaw = new CheatGiveRequest(
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BLOCK,
            ITEM_COBBLE, 42, 64, CheatGiveTarget.INVENTORY, 0
        ).encode();
        UtilityRequest invReq = UtilityRequest.decodeJut2(invRaw, 0, invRaw.length);
        TargetedUtilityOps op = new TargetedUtilityOps(true, false);
        UtilityResult invRes = VanillaJeiTransferBridge.executeUtility(op, invReq, true);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK, invRes.statusCode, "targeted inv ok");
        checkEq(1, op.invCalls, "targeted inv call count");
        checkEq(0, op.cursorCalls, "targeted inv zero cursor calls");
        checkEq(0, op.hotbarCalls, "targeted inv zero hotbar calls");
        checkEq(VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BLOCK, op.lastKind, "targeted inv kind");
        checkEq(ITEM_COBBLE, op.lastHash, "targeted inv hash");
        checkEq(64, op.lastCount, "targeted inv count");
        checkEq(42, op.lastMeta, "targeted inv meta");

        // 2. CURSOR target (supported): routes strictly to giveToCursor, never giveItem.
        byte[] curRaw = new CheatGiveRequest(
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM,
            ITEM_DIAMOND, 19, 16, CheatGiveTarget.MOUSE_PICKUP, 0
        ).encode();
        UtilityRequest curReq = UtilityRequest.decodeJut2(curRaw, 0, curRaw.length);
        TargetedUtilityOps opCur = new TargetedUtilityOps(true, false);
        UtilityResult curRes = VanillaJeiTransferBridge.executeUtility(opCur, curReq, true);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK, curRes.statusCode, "targeted cursor ok");
        checkEq(0, opCur.invCalls, "targeted cursor zero inv calls");
        checkEq(1, opCur.cursorCalls, "targeted cursor call count");
        checkEq(0, opCur.hotbarCalls, "targeted cursor zero hotbar calls");
        checkEq(VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, opCur.lastKind, "targeted cursor kind");
        checkEq(ITEM_DIAMOND, opCur.lastHash, "targeted cursor hash");
        checkEq(16, opCur.lastCount, "targeted cursor count");
        checkEq(19, opCur.lastMeta, "targeted cursor meta");

        // 2b. CURSOR target (unsupported default UtilityOps): rejects with 503 and zero inventory mutations.
        FakeUtilityOps basicCur = new FakeUtilityOps(true, false);
        UtilityResult basicCurRes = VanillaJeiTransferBridge.executeUtility(basicCur, curReq, true);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE, basicCurRes.statusCode, "unsupported cursor 503");
        check(basicCurRes.message != null && basicCurRes.message.contains("cursor"), "unsupported cursor message");
        checkEq(0, basicCur.mutations, "unsupported cursor zero mutations");

        // 2c. CURSOR target when ops returns false: no fallback to giveItem.
        TargetedUtilityOps failCur = new TargetedUtilityOps(true, false);
        failCur.allowCursor = false;
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
            VanillaJeiTransferBridge.executeUtility(failCur, curReq, true).statusCode,
            "failing cursor 503");
        checkEq(1, failCur.cursorCalls, "failing cursor attempted once");
        checkEq(0, failCur.invCalls, "failing cursor never falls back to inv");

        // 3. HOTBAR_SLOT 0 and 8 (supported and unsupported).
        for (int slot : new int[] { 0, 8 }) {
            int kind = slot == 0 ? VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM : VanillaJeiTransferBridge.UTILITY_GIVE_KIND_FLUID;
            byte[] hbRaw = new CheatGiveRequest(
                kind, ITEM_STICK, 100 + slot, slot + 1, CheatGiveTarget.HOTBAR_SLOT, slot
            ).encode();
            UtilityRequest hbReq = UtilityRequest.decodeJut2(hbRaw, 0, hbRaw.length);
            TargetedUtilityOps opHb = new TargetedUtilityOps(true, false);
            UtilityResult hbRes = VanillaJeiTransferBridge.executeUtility(opHb, hbReq, true);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK, hbRes.statusCode, "targeted hotbar " + slot + " ok");
            checkEq(0, opHb.invCalls, "targeted hotbar " + slot + " zero inv calls");
            checkEq(0, opHb.cursorCalls, "targeted hotbar " + slot + " zero cursor calls");
            checkEq(1, opHb.hotbarCalls, "targeted hotbar " + slot + " call count");
            checkEq(kind, opHb.lastKind, "targeted hotbar " + slot + " kind");
            checkEq(slot, opHb.lastSlot, "targeted hotbar " + slot + " slot");
            checkEq(ITEM_STICK, opHb.lastHash, "targeted hotbar " + slot + " hash");
            checkEq(slot + 1, opHb.lastCount, "targeted hotbar " + slot + " count");
            checkEq(100 + slot, opHb.lastMeta, "targeted hotbar " + slot + " meta");

            FakeUtilityOps basicHb = new FakeUtilityOps(true, false);
            UtilityRequest hbItemReq = UtilityRequest.giveItem(
                VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, ITEM_STICK, 100 + slot, slot + 1,
                CheatGiveTarget.HOTBAR_SLOT, slot);
            UtilityResult basicHbRes = VanillaJeiTransferBridge.executeUtility(basicHb, hbItemReq, true);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE, basicHbRes.statusCode, "unsupported hotbar " + slot + " 503");
            check(basicHbRes.message != null && basicHbRes.message.contains("hotbar"), "unsupported hotbar message");
            checkEq(0, basicHb.mutations, "unsupported hotbar " + slot + " zero mutations");

            TargetedUtilityOps failHb = new TargetedUtilityOps(true, false);
            failHb.allowHotbar = false;
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
                VanillaJeiTransferBridge.executeUtility(failHb, hbReq, true).statusCode,
                "failing hotbar " + slot + " 503");
            checkEq(1, failHb.hotbarCalls, "failing hotbar attempted once");
            checkEq(0, failHb.invCalls, "failing hotbar never falls back to inv");
        }

        // 4. Default kind-bearing forwarding delegates only ITEM (0) and rejects non-item kinds.
        LegacyTargetOverrideOps legacy = new LegacyTargetOverrideOps(true, false);
        UtilityRequest invItem = UtilityRequest.giveItem(
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, ITEM_COAL, 1, 2, CheatGiveTarget.INVENTORY, -1);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(legacy, invItem, true).statusCode,
            "3-arg inv override forwarded for ITEM");
        checkEq(1, legacy.invCalls, "3-arg inv override called");
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(legacy, curReq, true).statusCode,
            "3-arg cursor override forwarded for ITEM");
        checkEq(1, legacy.cursorCalls, "3-arg cursor override called");
        checkEq(1, legacy.invCalls, "3-arg cursor override did not call inv");
        UtilityRequest hb4Item = UtilityRequest.giveItem(
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, ITEM_COAL, 3, 7, CheatGiveTarget.HOTBAR_SLOT, 4);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(legacy, hb4Item, true).statusCode,
            "4-arg hotbar override forwarded for ITEM");
        checkEq(1, legacy.hotbarCalls, "4-arg hotbar override called");
        checkEq(4, legacy.lastSlot, "4-arg hotbar override slot");
        checkEq(1, legacy.invCalls, "4-arg hotbar override did not call inv");

        int[] nonItemKinds = new int[] {
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BLOCK,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_FLUID,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_CHEMICAL,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ENERGY,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ENTITY,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BIOME,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_MAX
        };
        LegacyTargetOverrideOps legacyReject = new LegacyTargetOverrideOps(true, true);
        FakeUtilityOps basicReject = new FakeUtilityOps(true, true);
        for (int k : nonItemKinds) {
            UtilityRequest rInv = UtilityRequest.giveItem(k, ITEM_COAL, 1, 0, CheatGiveTarget.INVENTORY, -1);
            UtilityRequest rCur = UtilityRequest.giveItem(k, ITEM_COAL, 1, 0, CheatGiveTarget.MOUSE_PICKUP, -1);
            UtilityRequest rHb = UtilityRequest.giveItem(k, ITEM_COAL, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 4);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
                VanillaJeiTransferBridge.executeUtility(legacyReject, rInv, true).statusCode,
                "kind-blind inv rejects kind " + k);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
                VanillaJeiTransferBridge.executeUtility(legacyReject, rCur, true).statusCode,
                "kind-blind cursor rejects kind " + k);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
                VanillaJeiTransferBridge.executeUtility(legacyReject, rHb, true).statusCode,
                "kind-blind hotbar rejects kind " + k);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE,
                VanillaJeiTransferBridge.executeUtility(basicReject, rInv, true).statusCode,
                "basic inv rejects kind " + k);
        }
        checkEq(0, legacyReject.invCalls + legacyReject.cursorCalls + legacyReject.hotbarCalls,
            "kind-blind non-item rejections perform zero calls");
        checkEq(0, basicReject.mutations, "basic non-item rejections perform zero mutations");

        UtilityRequest hb4 = UtilityRequest.giveItem(
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_CHEMICAL, ITEM_COAL, 3, 7, CheatGiveTarget.HOTBAR_SLOT, 4);

        // 5. Permission gating applies to cursor and hotbar targets before any mutation.
        TargetedUtilityOps surv = new TargetedUtilityOps(false, false);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN,
            VanillaJeiTransferBridge.executeUtility(surv, curReq, true).statusCode,
            "survival cursor denied 403");
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN,
            VanillaJeiTransferBridge.executeUtility(surv, hb4, true).statusCode,
            "survival hotbar denied 403");
        checkEq(0, surv.invCalls + surv.cursorCalls + surv.hotbarCalls, "survival zero mutations");
        TargetedUtilityOps creative = new TargetedUtilityOps(false, true);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(creative, curReq, true).statusCode,
            "creative cursor allowed 200");
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(creative, hb4, true).statusCode,
            "creative hotbar allowed 200");
        TargetedUtilityOps cheatOff = new TargetedUtilityOps(true, true);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN,
            VanillaJeiTransferBridge.executeUtility(cheatOff, curReq, false).statusCode,
            "cheatOff cursor denied 403");
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN,
            VanillaJeiTransferBridge.executeUtility(cheatOff, hb4, false).statusCode,
            "cheatOff hotbar denied 403");
        checkEq(0, cheatOff.invCalls + cheatOff.cursorCalls + cheatOff.hotbarCalls, "cheatOff zero mutations");

        // 6. Invalid UtilityRequest parameters rejected with 400 before inventory mutation.
        UtilityRequest[] invalidReqs = new UtilityRequest[] {
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, -1),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 9),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, Integer.MAX_VALUE),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.INVENTORY, 0),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.INVENTORY, 1),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.MOUSE_PICKUP, 0),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.MOUSE_PICKUP, 2),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, null, -1),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.fromCode(3), -1),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.fromCode(-1), -1),
            UtilityRequest.giveItem(-1, ITEM_DIAMOND, 1, 0, CheatGiveTarget.INVENTORY, -1),
            UtilityRequest.giveItem(256, ITEM_DIAMOND, 1, 0, CheatGiveTarget.INVENTORY, -1),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 0, 0, CheatGiveTarget.INVENTORY, -1),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, VanillaJeiTransferBridge.MAX_GIVE_COUNT + 1, 0, CheatGiveTarget.INVENTORY, -1),
            UtilityRequest.giveItem(0, 0L, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)
        };
        TargetedUtilityOps opInvalid = new TargetedUtilityOps(true, true);
        for (int i = 0; i < invalidReqs.length; i++) {
            UtilityResult r = VanillaJeiTransferBridge.executeUtility(opInvalid, invalidReqs[i], true);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST, r.statusCode, "invalid req[" + i + "] 400");
        }
        checkEq(0, opInvalid.invCalls + opInvalid.cursorCalls + opInvalid.hotbarCalls, "invalid reqs zero mutations");

        // 7. JUT1 3-arg factory and wire packet compatibility.
        UtilityRequest j1Factory = UtilityRequest.giveItem(ITEM_IRON_ORE, 12, 3);
        checkEq(VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ITEM, j1Factory.giveKind, "j1 factory kind");
        checkEq(CheatGiveTarget.INVENTORY, j1Factory.giveTarget, "j1 factory target");
        checkEq(VanillaJeiTransferBridge.UTILITY_NO_HOTBAR_SLOT, j1Factory.giveHotbarSlot, "j1 factory slot");
        TargetedUtilityOps opJ1 = new TargetedUtilityOps(true, false);
        checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK,
            VanillaJeiTransferBridge.executeUtility(opJ1, j1Factory, true).statusCode,
            "j1 factory executes ok");
        checkEq(1, opJ1.invCalls, "j1 factory routed to inventory");
        checkEq(0, opJ1.cursorCalls + opJ1.hotbarCalls, "j1 factory zero cursor/hotbar calls");
    }

    // -----------------------------------------------------------------------
    // 3. Transfer engine tests
    // -----------------------------------------------------------------------

    private static void testGridTooLargeZeroMutation() {
        FakeMenuOps ops = new FakeMenuOps(46, 5);
        ops.set(1, SlotSnapshot.of(ITEM_DIRT, 3, 64));
        ops.set(9, SlotSnapshot.of(ITEM_OAK_PLANKS, 64, 64));
        SlotSnapshot[] before = ops.snapshotAll();

        RecipeSlot[] chest3x3 = chestRecipe(ITEM_OAK_PLANKS);
        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.INVENTORY,
            TransferRequest.of(10, TransferMode.CRAFT_ONE, 3, 3, false),
            chest3x3);
        checkEq(JeiTransferStatus.TOO_LARGE_FOR_GRID, res.status, "3x3 into 2x2 status");
        check(!res.changed, "no change");
        checkEq(0, ops.writeCalls, "zero writes");
        checkEq(0, ops.readCalls, "zero reads (dimension check runs first)");
        checkEq(0, ops.broadcastCalls, "zero broadcasts");
        checkSnapshotsEqual(before, ops.snapshotAll(), "slots untouched");

        // 3x1 bread and 1x3 vertical into 2x2.
        RecipeSlot[] bread3x1 = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_WHEAT, 1),
            RecipeSlot.exact(1, ITEM_WHEAT, 1),
            RecipeSlot.exact(2, ITEM_WHEAT, 1)
        };
        checkEq(JeiTransferStatus.TOO_LARGE_FOR_GRID,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.INVENTORY,
                TransferRequest.of(11, TransferMode.CRAFT_ONE, 3, 1, false), bread3x1).status,
            "3x1 into 2x2");
        checkEq(JeiTransferStatus.TOO_LARGE_FOR_GRID,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.INVENTORY,
                TransferRequest.of(12, TransferMode.CRAFT_ONE, 1, 3, false), bread3x1).status,
            "1x3 into 2x2");
        // Unspecified dims but localIndex=8 active.
        checkEq(JeiTransferStatus.TOO_LARGE_FOR_GRID,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.INVENTORY,
                TransferRequest.of(13, TransferMode.CRAFT_ONE, 0, 0, false),
                new RecipeSlot[] { RecipeSlot.exact(8, ITEM_OAK_PLANKS, 1) }).status,
            "localIndex 8 into 2x2");
        checkEq(0, ops.writeCalls, "still zero writes");
    }

    private static void testTwoByTwoIntoThreeByThreeAndClear() {
        FakeMenuOps ops = new FakeMenuOps(46, 1);
        ops.set(9, SlotSnapshot.of(ITEM_DIRT, 5, 64)); // stray item outside 2x2 top-left
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 10, 64));
        Map<String, Long> massBefore = ops.massMap();

        RecipeSlot[] table2x2 = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exact(1, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exact(2, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exact(3, ITEM_OAK_PLANKS, 1)
        };
        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING,
            TransferRequest.of(20, TransferMode.CRAFT_ONE, 2, 2, false),
            table2x2);
        checkEq(JeiTransferStatus.OK, res.status, "2x2 into 3x3");
        checkEq(1, res.craftCount, "craftCount=1");
        checkEq(1, ops.broadcastCalls, "broadcast called once");
        checkEq(1, ops.readSlot(1).count, "slot (0,0)=1");
        checkEq(1, ops.readSlot(2).count, "slot (0,1)=2");
        check(ops.readSlot(3).isEmpty(), "slot (0,2)=3 empty");
        checkEq(1, ops.readSlot(4).count, "slot (1,0)=4");
        checkEq(1, ops.readSlot(5).count, "slot (1,1)=5");
        check(ops.readSlot(9).isEmpty(), "stray slot 9 cleared");
        checkEq(6, ops.readSlot(10).count, "remaining planks=6");
        checkEq(ITEM_DIRT, ops.readSlot(11).itemHash, "dirt returned to player inv");
        checkEq(5, ops.readSlot(11).count, "dirt count=5");
        checkEq(massBefore, ops.massMap(), "mass conserved");
    }

    private static void testFullInventoryRollbackZeroVoid() {
        FakeMenuOps ops = new FakeMenuOps(46, 2);
        ops.set(1, SlotSnapshot.of(ITEM_DIRT, 12, 64)); // incompatible
        for (int p = 10; p <= 45; p++) {
            ops.set(p, SlotSnapshot.of(ITEM_COBBLE, 64, 64));
        }
        SlotSnapshot[] before = ops.snapshotAll();
        Map<String, Long> massBefore = ops.massMap();

        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING,
            TransferRequest.of(30, TransferMode.CRAFT_ONE, 2, 2, false),
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) });
        checkEq(JeiTransferStatus.INVENTORY_FULL, res.status, "full inv -> INVENTORY_FULL");
        check(!res.changed, "no change");
        checkEq(0, ops.writeCalls, "zero writes on full inv");
        checkEq(0, ops.broadcastCalls, "zero broadcasts on full inv");
        checkSnapshotsEqual(before, ops.snapshotAll(), "slots untouched");
        checkEq(massBefore, ops.massMap(), "mass conserved");

        // Now free 7 space in main (slot 12: 57 dirt) and 5 space in hotbar (slot 40: 59 dirt) -> fits 12 dirt!
        ops.set(12, SlotSnapshot.of(ITEM_DIRT, 57, 64));
        ops.set(40, SlotSnapshot.of(ITEM_DIRT, 59, 64));
        ops.set(15, SlotSnapshot.of(ITEM_OAK_PLANKS, 4, 64));
        Map<String, Long> massBefore2 = ops.massMap();
        TransferResult res2 = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING,
            TransferRequest.of(31, TransferMode.CRAFT_ONE, 1, 1, false),
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) });
        checkEq(JeiTransferStatus.OK, res2.status, "split merge fits dirt");
        checkEq(64, ops.readSlot(12).count, "main partial topped to 64");
        checkEq(64, ops.readSlot(40).count, "hotbar partial topped to 64");
        checkEq(ITEM_OAK_PLANKS, ops.readSlot(1).itemHash, "planks placed");
        checkEq(1, ops.readSlot(1).count, "planks count 1");
        checkEq(massBefore2, ops.massMap(), "mass conserved after split merge");
    }

    private static void testCraftModesAndMaxStackCaps() {
        // 1. CraftOne single and repeated click (0 -> 1 -> 2 -> NO_CHANGE).
        FakeMenuOps ops = new FakeMenuOps(46, 0);
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 2, 64));
        RecipeSlot[] onePlank = new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) };
        TransferResult r1 = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(1, TransferMode.CRAFT_ONE, 1, 1, false), onePlank);
        checkEq(JeiTransferStatus.OK, r1.status, "first CraftOne");
        checkEq(1, r1.craftCount, "craftCount=1");
        TransferResult r2 = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(1, TransferMode.CRAFT_ONE, 1, 1, false), onePlank);
        checkEq(JeiTransferStatus.OK, r2.status, "second CraftOne");
        checkEq(2, r2.craftCount, "craftCount=2");
        TransferResult r3 = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(1, TransferMode.CRAFT_ONE, 1, 1, false), onePlank);
        checkEq(JeiTransferStatus.NO_CHANGE, r3.status, "third CraftOne NO_CHANGE");
        checkEq(2, ops.broadcastCalls, "broadcast only on real changes");

        // 2. maxStack = 1 (bucket) + maxStack = 64 (sugar) -> CraftAll clamps to 1.
        FakeMenuOps ops1 = new FakeMenuOps(46, 0);
        ops1.set(10, SlotSnapshot.of(ITEM_BUCKET, 1, 1));
        ops1.set(11, SlotSnapshot.of(ITEM_BUCKET, 1, 1));
        ops1.set(12, SlotSnapshot.of(ITEM_BUCKET, 1, 1));
        ops1.set(13, SlotSnapshot.of(ITEM_SUGAR, 64, 64));
        Map<String, Long> m1 = ops1.massMap();
        RecipeSlot[] bucketSugar = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_BUCKET, 1),
            RecipeSlot.exact(1, ITEM_SUGAR, 1)
        };
        TransferResult rm1 = VanillaJeiTransferBridge.executeTransfer(
            ops1, VanillaMenuLayout.CRAFTING, TransferRequest.of(2, TransferMode.CRAFT_ALL, 2, 1, false), bucketSugar);
        checkEq(JeiTransferStatus.OK, rm1.status, "maxStack=1");
        checkEq(1, rm1.craftCount, "capped at 1");
        checkEq(1, ops1.readSlot(1).count, "1 bucket");
        checkEq(1, ops1.readSlot(2).count, "1 sugar");
        checkEq(m1, ops1.massMap(), "mass conserved maxStack=1");

        // 3. maxStack = 16 (ender pearl) + maxStack = 64 (blaze) -> CraftStack clamps to 16.
        FakeMenuOps ops16 = new FakeMenuOps(46, 0);
        ops16.set(10, SlotSnapshot.of(ITEM_PEARL, 16, 16));
        ops16.set(11, SlotSnapshot.of(ITEM_PEARL, 16, 16));
        ops16.set(12, SlotSnapshot.of(ITEM_BLAZE, 64, 64));
        Map<String, Long> m16 = ops16.massMap();
        RecipeSlot[] eye = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_PEARL, 1),
            RecipeSlot.exact(1, ITEM_BLAZE, 1)
        };
        TransferResult rm16 = VanillaJeiTransferBridge.executeTransfer(
            ops16, VanillaMenuLayout.CRAFTING, TransferRequest.of(3, TransferMode.CRAFT_STACK, 2, 1, false), eye);
        checkEq(JeiTransferStatus.OK, rm16.status, "maxStack=16");
        checkEq(16, rm16.craftCount, "capped at 16");
        checkEq(16, ops16.readSlot(1).count, "16 pearls");
        checkEq(16, ops16.readSlot(2).count, "16 blaze");
        checkEq(m16, ops16.massMap(), "mass conserved maxStack=16");

        // 4. maxStack = 64 shared across 8 chest slots with 2 partial stacks (40 + 24 = 64 -> 8 each).
        FakeMenuOps opsChest = new FakeMenuOps(46, 0);
        opsChest.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 40, 64));
        opsChest.set(11, SlotSnapshot.of(ITEM_OAK_PLANKS, 24, 64));
        Map<String, Long> mc = opsChest.massMap();
        TransferResult rChest = VanillaJeiTransferBridge.executeTransfer(
            opsChest, VanillaMenuLayout.CRAFTING, TransferRequest.of(4, TransferMode.CRAFT_STACK, 3, 3, false),
            chestRecipe(ITEM_OAK_PLANKS));
        checkEq(JeiTransferStatus.OK, rChest.status, "chest 64/8");
        checkEq(8, rChest.craftCount, "8 chests");
        for (int s = 1; s <= 9; s++) {
            checkEq(s == 5 ? 0 : 8, opsChest.readSlot(s).count, "chest slot " + s);
        }
        checkEq(mc, opsChest.massMap(), "chest mass conserved");

        // 5. CraftStack (<= 64) vs CraftAll (<= min(maxStack)) for custom maxStack=99.
        FakeMenuOps ops99a = new FakeMenuOps(46, 0, 99);
        ops99a.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 99, 99));
        RecipeSlot[] over = new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OVERSTACK, 1) };
        TransferResult rStack = VanillaJeiTransferBridge.executeTransfer(
            ops99a, VanillaMenuLayout.CRAFTING, TransferRequest.of(5, TransferMode.CRAFT_STACK, 1, 1, false), over);
        checkEq(64, rStack.craftCount, "CraftStack caps at 64");
        checkEq(35, ops99a.readSlot(10).count, "35 left");

        FakeMenuOps ops99b = new FakeMenuOps(46, 0, 99);
        ops99b.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 99, 99));
        TransferResult rAll = VanillaJeiTransferBridge.executeTransfer(
            ops99b, VanillaMenuLayout.CRAFTING, TransferRequest.of(5, TransferMode.CRAFT_ALL, 1, 1, false), over);
        checkEq(99, rAll.craftCount, "CraftAll fills up to 99");
        check(ops99b.readSlot(10).isEmpty(), "0 left");

        // 6. countPerCraft = 2 with maxStack = 64 -> capped at 32.
        FakeMenuOps ops2 = new FakeMenuOps(46, 0);
        ops2.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 64, 64));
        ops2.set(11, SlotSnapshot.of(ITEM_OAK_PLANKS, 64, 64));
        TransferResult rc2 = VanillaJeiTransferBridge.executeTransfer(
            ops2, VanillaMenuLayout.CRAFTING, TransferRequest.of(6, TransferMode.CRAFT_ALL, 1, 1, false),
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 2) });
        checkEq(32, rc2.craftCount, "countPerCraft=2 -> 32");
        checkEq(64, ops2.readSlot(1).count, "slot 1 count 64");
    }

    private static void testUnlimitedMaxStackCapAndIntMaxBinarySearch() {
        RecipeSlot[] oneOver = new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OVERSTACK, 1) };

        // 1. Item and slot caps both at Integer.MAX_VALUE with 80 items: CraftStack=64, CraftAll=80.
        FakeMenuOps opsStack = new FakeMenuOps(46, 0, Integer.MAX_VALUE);
        opsStack.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 80, Integer.MAX_VALUE));
        Map<String, Long> mStack = opsStack.massMap();
        TransferResult rStack = VanillaJeiTransferBridge.executeTransfer(
            opsStack, VanillaMenuLayout.CRAFTING, TransferRequest.of(70, TransferMode.CRAFT_STACK, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.OK, rStack.status, "unlimited cap CraftStack status");
        checkEq(64, rStack.craftCount, "unlimited cap CraftStack caps at 64");
        checkEq(64, opsStack.readSlot(1).count, "unlimited cap CraftStack slot 1");
        checkEq(16, opsStack.readSlot(10).count, "unlimited cap CraftStack remainder");
        checkEq(mStack, opsStack.massMap(), "unlimited cap CraftStack mass conserved");

        FakeMenuOps opsAll = new FakeMenuOps(46, 0, Integer.MAX_VALUE);
        opsAll.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 80, Integer.MAX_VALUE));
        Map<String, Long> mAll = opsAll.massMap();
        TransferResult rAll = VanillaJeiTransferBridge.executeTransfer(
            opsAll, VanillaMenuLayout.CRAFTING, TransferRequest.of(70, TransferMode.CRAFT_ALL, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.OK, rAll.status, "unlimited cap CraftAll status");
        checkEq(80, rAll.craftCount, "unlimited cap CraftAll transfers all 80");
        checkEq(80, opsAll.readSlot(1).count, "unlimited cap CraftAll slot 1");
        check(opsAll.readSlot(10).isEmpty(), "unlimited cap CraftAll slot 10 empty");
        checkEq(mAll, opsAll.massMap(), "unlimited cap CraftAll mass conserved");

        // 2. Reaching hi == Integer.MAX_VALUE stops cleanly without overflowing mid + 1.
        FakeMenuOps opsMax = new FakeMenuOps(46, 0, Integer.MAX_VALUE);
        int firstChunk = 1_500_000_000;
        int secondChunk = (Integer.MAX_VALUE - firstChunk) + 10;
        opsMax.set(10, SlotSnapshot.of(ITEM_OVERSTACK, firstChunk, Integer.MAX_VALUE));
        opsMax.set(11, SlotSnapshot.of(ITEM_OVERSTACK, secondChunk, Integer.MAX_VALUE));
        Map<String, Long> mMax = opsMax.massMap();
        TransferResult rMax = VanillaJeiTransferBridge.executeTransfer(
            opsMax, VanillaMenuLayout.CRAFTING, TransferRequest.of(71, TransferMode.CRAFT_ALL, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.OK, rMax.status, "exact Integer.MAX_VALUE CraftAll status");
        checkEq(Integer.MAX_VALUE, rMax.craftCount, "exact Integer.MAX_VALUE CraftAll craftCount");
        checkEq(Integer.MAX_VALUE, opsMax.readSlot(1).count, "exact Integer.MAX_VALUE slot 1");
        check(opsMax.readSlot(10).isEmpty(), "exact Integer.MAX_VALUE slot 10 empty");
        checkEq(10, opsMax.readSlot(11).count, "exact Integer.MAX_VALUE slot 11 remainder");
        checkEq(mMax, opsMax.massMap(), "exact Integer.MAX_VALUE mass conserved");

        // 3. Pre-filled Integer.MAX_VALUE grid slot stays preserved (no sentinel reset to 0 or overflow).
        FakeMenuOps opsFull = new FakeMenuOps(46, 0, Integer.MAX_VALUE);
        opsFull.set(1, SlotSnapshot.of(ITEM_OVERSTACK, Integer.MAX_VALUE, Integer.MAX_VALUE));
        opsFull.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 5, Integer.MAX_VALUE));
        TransferResult rFullOne = VanillaJeiTransferBridge.executeTransfer(
            opsFull, VanillaMenuLayout.CRAFTING, TransferRequest.of(72, TransferMode.CRAFT_ONE, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.NO_CHANGE, rFullOne.status, "already Integer.MAX_VALUE CraftOne NO_CHANGE");
        checkEq(Integer.MAX_VALUE, rFullOne.craftCount, "already Integer.MAX_VALUE CraftOne craftCount");
        TransferResult rFullAll = VanillaJeiTransferBridge.executeTransfer(
            opsFull, VanillaMenuLayout.CRAFTING, TransferRequest.of(72, TransferMode.CRAFT_ALL, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.NO_CHANGE, rFullAll.status, "already Integer.MAX_VALUE CraftAll NO_CHANGE");
        checkEq(Integer.MAX_VALUE, rFullAll.craftCount, "already Integer.MAX_VALUE CraftAll craftCount");
        checkEq(Integer.MAX_VALUE, opsFull.readSlot(1).count, "already Integer.MAX_VALUE slot 1 intact");
        checkEq(5, opsFull.readSlot(10).count, "already Integer.MAX_VALUE slot 10 intact");

        // 4. Pre-filled Integer.MAX_VALUE - 1 tops up by 1 cleanly in both CraftOne and CraftAll.
        FakeMenuOps opsNearOne = new FakeMenuOps(46, 0, Integer.MAX_VALUE);
        opsNearOne.set(1, SlotSnapshot.of(ITEM_OVERSTACK, Integer.MAX_VALUE - 1, Integer.MAX_VALUE));
        opsNearOne.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 1, Integer.MAX_VALUE));
        TransferResult rNearOne = VanillaJeiTransferBridge.executeTransfer(
            opsNearOne, VanillaMenuLayout.CRAFTING, TransferRequest.of(73, TransferMode.CRAFT_ONE, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.OK, rNearOne.status, "near Integer.MAX_VALUE CraftOne status");
        checkEq(Integer.MAX_VALUE, rNearOne.craftCount, "near Integer.MAX_VALUE CraftOne craftCount");
        checkEq(Integer.MAX_VALUE, opsNearOne.readSlot(1).count, "near Integer.MAX_VALUE CraftOne slot 1");
        check(opsNearOne.readSlot(10).isEmpty(), "near Integer.MAX_VALUE CraftOne slot 10 empty");

        FakeMenuOps opsNearAll = new FakeMenuOps(46, 0, Integer.MAX_VALUE);
        opsNearAll.set(1, SlotSnapshot.of(ITEM_OVERSTACK, Integer.MAX_VALUE - 1, Integer.MAX_VALUE));
        opsNearAll.set(10, SlotSnapshot.of(ITEM_OVERSTACK, 1, Integer.MAX_VALUE));
        TransferResult rNearAll = VanillaJeiTransferBridge.executeTransfer(
            opsNearAll, VanillaMenuLayout.CRAFTING, TransferRequest.of(73, TransferMode.CRAFT_ALL, 1, 1, false),
            oneOver);
        checkEq(JeiTransferStatus.OK, rNearAll.status, "near Integer.MAX_VALUE CraftAll status");
        checkEq(Integer.MAX_VALUE, rNearAll.craftCount, "near Integer.MAX_VALUE CraftAll craftCount");
        checkEq(Integer.MAX_VALUE, opsNearAll.readSlot(1).count, "near Integer.MAX_VALUE CraftAll slot 1");
        check(opsNearAll.readSlot(10).isEmpty(), "near Integer.MAX_VALUE CraftAll slot 10 empty");
    }

    private static void testMissingMaskAndPartialGhost() {
        FakeMenuOps ops = new FakeMenuOps(46, 4);
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        // Diamond pickaxe: indices 0,1,2 diamond; 4,7 stick -> we supply only 1 stick (index 4).
        ops.set(11, SlotSnapshot.of(ITEM_STICK, 1, 64));
        RecipeSlot[] pick = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_DIAMOND, 1), // bit 0 missing
            RecipeSlot.exact(1, ITEM_DIAMOND, 1), // bit 1 missing
            RecipeSlot.exact(2, ITEM_DIAMOND, 1), // bit 2 missing
            RecipeSlot.empty(3),
            RecipeSlot.exact(4, ITEM_STICK, 1),   // bit 4 present
            RecipeSlot.empty(5),
            RecipeSlot.empty(6),
            RecipeSlot.exact(7, ITEM_STICK, 1),   // bit 7 missing (only 1 stick total)
            RecipeSlot.empty(8)
        };
        SlotSnapshot[] before = ops.snapshotAll();
        long expectedMask = (1L << 0) | (1L << 1) | (1L << 2) | (1L << 7);

        TransferResult miss = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(40, TransferMode.CRAFT_ONE, 3, 3, false), pick);
        checkEq(JeiTransferStatus.MISSING_INGREDIENTS, miss.status, "missing status");
        checkEq(expectedMask, miss.missingMask, "missing_mask bits");
        checkEq(0L, miss.ghostMask, "ghost_mask=0 when partial disabled");
        checkEq(4, miss.missingCount, "missingCount=4");
        checkEq(0, miss.firstMissingIndex, "firstMissing=0");
        checkEq(0, ops.writeCalls, "zero writes on missing");
        checkSnapshotsEqual(before, ops.snapshotAll(), "slots unchanged");

        // With allowPartialGhost=true and ghost support.
        ops.ghostSupported = true;
        Map<String, Long> massBefore = ops.massMap();
        TransferResult partial = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(40, TransferMode.CRAFT_ONE, 3, 3, true), pick);
        checkEq(JeiTransferStatus.PARTIAL_GHOST, partial.status, "PARTIAL_GHOST");
        check(partial.changed, "partial changed");
        checkEq(0, partial.craftCount, "partial craftCount=0");
        checkEq(expectedMask, partial.missingMask, "partial missing_mask");
        checkEq(expectedMask, partial.ghostMask, "partial ghost_mask");
        checkEq(1, ops.readSlot(5).count, "stick moved to slot 5 (index 4)");
        checkEq(ITEM_DIAMOND, ops.ghostSlots.get(1).longValue(), "ghost slot 1 diamond");
        checkEq(ITEM_STICK, ops.ghostSlots.get(8).longValue(), "ghost slot 8 stick");
        checkEq(massBefore, ops.massMap(), "mass conserved in partial ghost");
    }

    private static void testFillGhostPattern() {
        FakeMenuOps ops = new FakeMenuOps(46, 0);
        ops.set(10, SlotSnapshot.of(ITEM_DIAMOND, 5, 64));
        RecipeSlot[] rec = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_DIAMOND, 1),
            RecipeSlot.exact(1, ITEM_STICK, 2)
        };
        TransferResult denied = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(50, TransferMode.FILL_GHOST_PATTERN, 2, 1, false), rec);
        checkEq(JeiTransferStatus.INVALID_TARGET, denied.status, "ghost unsupported -> INVALID_TARGET");
        checkEq(0, ops.writeCalls, "zero real writes");

        ops.ghostSupported = true;
        TransferResult ok = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(50, TransferMode.FILL_GHOST_PATTERN, 2, 1, false), rec);
        checkEq(JeiTransferStatus.OK, ok.status, "ghost pattern ok");
        checkEq(0b11L, ok.ghostMask, "ghost mask");
        checkEq(0, ops.writeCalls, "zero real writes for ghost pattern");
        checkEq(5, ops.readSlot(10).count, "diamond untouched");
        checkEq(ITEM_DIAMOND, ops.ghostSlots.get(1).longValue(), "ghost 1");
        checkEq(ITEM_STICK, ops.ghostSlots.get(2).longValue(), "ghost 2");
    }

    private static void testExactBeforeTagAndMetaIsolation() {
        // Slot 0 accepts any plank (oak or spruce); slot 1 requires exact oak.
        // Inv has 1 oak and 1 spruce. Exact must run first so slot 1 gets oak and slot 0 gets spruce!
        FakeMenuOps ops = new FakeMenuOps(46, 0);
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        ops.set(11, SlotSnapshot.of(ITEM_SPRUCE_PLANKS, 1, 64));
        RecipeSlot[] rec = new RecipeSlot[] {
            RecipeSlot.anyOf(0, new long[] {ITEM_OAK_PLANKS, ITEM_SPRUCE_PLANKS}, 1),
            RecipeSlot.exact(1, ITEM_OAK_PLANKS, 1)
        };
        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(60, TransferMode.CRAFT_ONE, 2, 1, false), rec);
        checkEq(JeiTransferStatus.OK, res.status, "exact before tag succeeds");
        checkEq(ITEM_SPRUCE_PLANKS, ops.readSlot(1).itemHash, "tag slot got spruce");
        checkEq(ITEM_OAK_PLANKS, ops.readSlot(2).itemHash, "exact slot got oak");

        // Meta isolation: slot 1 already holds 2 named planks (meta=7); inv holds 10 plain planks (meta=0).
        FakeMenuOps opsMeta = new FakeMenuOps(46, 0);
        opsMeta.set(1, SlotSnapshot.of(ITEM_OAK_PLANKS, 2, 64, 7));
        opsMeta.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 10, 64, 0));
        TransferResult rMeta = VanillaJeiTransferBridge.executeTransfer(
            opsMeta, VanillaMenuLayout.CRAFTING, TransferRequest.of(61, TransferMode.CRAFT_ALL, 1, 1, false),
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) });
        checkEq(JeiTransferStatus.NO_CHANGE, rMeta.status, "different meta must not merge");
        checkEq(2, opsMeta.readSlot(1).count, "named planks count 2");
        checkEq(7, opsMeta.readSlot(1).metaId, "named planks meta preserved");
        checkEq(10, opsMeta.readSlot(10).count, "plain planks untouched");

        // exactWithMeta rejects non-matching meta.
        TransferResult rNeedMeta = VanillaJeiTransferBridge.executeTransfer(
            opsMeta, VanillaMenuLayout.CRAFTING, TransferRequest.of(62, TransferMode.CRAFT_ONE, 1, 1, false),
            new RecipeSlot[] { RecipeSlot.exactWithMeta(0, ITEM_OAK_PLANKS, 1, 99) });
        checkEq(JeiTransferStatus.MISSING_INGREDIENTS, rNeedMeta.status, "missing meta=99");
        checkEq(1L, rNeedMeta.missingMask, "bit 0 missing");
    }

    private static void testOverlappingAnyOfBacktracking() {
        // Two overlapping anyOf slots {oak, birch} and {oak, spruce} with oak before birch in inventory.
        RecipeSlot[] pair = new RecipeSlot[] {
            RecipeSlot.anyOf(0, new long[] {ITEM_OAK_PLANKS, ITEM_BIRCH_PLANKS}, 1),
            RecipeSlot.anyOf(1, new long[] {ITEM_OAK_PLANKS, ITEM_SPRUCE_PLANKS}, 1)
        };
        FakeMenuOps ops = new FakeMenuOps(46, 0);
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        ops.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 1, 64));
        Map<String, Long> massBefore = ops.massMap();
        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(63, TransferMode.CRAFT_ONE, 2, 1, false), pair);
        checkEq(JeiTransferStatus.OK, res.status, "overlapping anyOf succeeds without partial ghost");
        checkEq(1, res.craftCount, "overlapping anyOf craftCount=1");
        checkEq(ITEM_BIRCH_PLANKS, ops.readSlot(1).itemHash, "slot 0 reassigned to birch");
        checkEq(ITEM_OAK_PLANKS, ops.readSlot(2).itemHash, "slot 1 receives oak");
        checkEq(massBefore, ops.massMap(), "overlapping anyOf mass conserved");

        // Same setup with allowPartialGhost=true must still complete cleanly instead of returning PARTIAL_GHOST.
        FakeMenuOps opsPartial = new FakeMenuOps(46, 0);
        opsPartial.ghostSupported = true;
        opsPartial.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        opsPartial.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 1, 64));
        TransferResult resPartial = VanillaJeiTransferBridge.executeTransfer(
            opsPartial, VanillaMenuLayout.CRAFTING, TransferRequest.of(64, TransferMode.CRAFT_ONE, 2, 1, true), pair);
        checkEq(JeiTransferStatus.OK, resPartial.status, "overlapping anyOf prefers OK over PARTIAL_GHOST");
        checkEq(0L, resPartial.ghostMask, "overlapping anyOf sets no ghosts");

        // Multi-hop augmenting chain: {oak, birch}, {oak, spruce}, {birch, cobble} with {oak, birch, cobble}.
        RecipeSlot[] chain = new RecipeSlot[] {
            RecipeSlot.anyOf(0, new long[] {ITEM_OAK_PLANKS, ITEM_BIRCH_PLANKS}, 1),
            RecipeSlot.anyOf(1, new long[] {ITEM_BIRCH_PLANKS, ITEM_COBBLE}, 1),
            RecipeSlot.anyOf(2, new long[] {ITEM_OAK_PLANKS, ITEM_SPRUCE_PLANKS}, 1)
        };
        FakeMenuOps opsChain = new FakeMenuOps(46, 0);
        opsChain.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        opsChain.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 1, 64));
        opsChain.set(12, SlotSnapshot.of(ITEM_COBBLE, 1, 64));
        Map<String, Long> chainMass = opsChain.massMap();
        TransferResult resChain = VanillaJeiTransferBridge.executeTransfer(
            opsChain, VanillaMenuLayout.CRAFTING, TransferRequest.of(65, TransferMode.CRAFT_ONE, 3, 1, false), chain);
        checkEq(JeiTransferStatus.OK, resChain.status, "3-slot augmenting chain succeeds");
        checkEq(ITEM_BIRCH_PLANKS, opsChain.readSlot(1).itemHash, "chain slot 0 gets birch");
        checkEq(ITEM_COBBLE, opsChain.readSlot(2).itemHash, "chain slot 1 gets cobble");
        checkEq(ITEM_OAK_PLANKS, opsChain.readSlot(3).itemHash, "chain slot 2 gets oak");
        checkEq(chainMass, opsChain.massMap(), "chain mass conserved");

        // CRAFT_ALL binary search must also retry alternatives so both batches succeed.
        FakeMenuOps opsMax = new FakeMenuOps(46, 0);
        opsMax.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 2, 64));
        opsMax.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 2, 64));
        TransferResult resMax = VanillaJeiTransferBridge.executeTransfer(
            opsMax, VanillaMenuLayout.CRAFTING, TransferRequest.of(66, TransferMode.CRAFT_ALL, 2, 1, false), pair);
        checkEq(JeiTransferStatus.OK, resMax.status, "CRAFT_ALL overlapping anyOf succeeds");
        checkEq(2, resMax.craftCount, "CRAFT_ALL craftCount=2");
        checkEq(ITEM_BIRCH_PLANKS, opsMax.readSlot(1).itemHash, "CRAFT_ALL slot 0 birch");
        checkEq(2, opsMax.readSlot(1).count, "CRAFT_ALL slot 0 count=2");
        checkEq(ITEM_OAK_PLANKS, opsMax.readSlot(2).itemHash, "CRAFT_ALL slot 1 oak");
        checkEq(2, opsMax.readSlot(2).count, "CRAFT_ALL slot 1 count=2");

        // Mixed countPerCraft exercises the weighted backtracking path.
        RecipeSlot[] weighted = new RecipeSlot[] {
            RecipeSlot.anyOf(0, new long[] {ITEM_OAK_PLANKS, ITEM_BIRCH_PLANKS}, 2),
            RecipeSlot.anyOf(1, new long[] {ITEM_OAK_PLANKS, ITEM_SPRUCE_PLANKS}, 1)
        };
        FakeMenuOps opsWeighted = new FakeMenuOps(46, 0);
        opsWeighted.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 2, 64));
        opsWeighted.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 2, 64));
        TransferResult resWeighted = VanillaJeiTransferBridge.executeTransfer(
            opsWeighted, VanillaMenuLayout.CRAFTING, TransferRequest.of(67, TransferMode.CRAFT_ONE, 2, 1, false), weighted);
        checkEq(JeiTransferStatus.OK, resWeighted.status, "weighted overlapping anyOf succeeds");
        checkEq(ITEM_BIRCH_PLANKS, opsWeighted.readSlot(1).itemHash, "weighted slot 0 gets birch");
        checkEq(2, opsWeighted.readSlot(1).count, "weighted slot 0 count=2");
        checkEq(ITEM_OAK_PLANKS, opsWeighted.readSlot(2).itemHash, "weighted slot 1 gets oak");
        checkEq(1, opsWeighted.readSlot(2).count, "weighted slot 1 count=1");
        checkEq(1, opsWeighted.readSlot(10).count, "weighted leaves 1 oak in inventory");

        // Pre-filled later slot must have its top-up reserved before filling an earlier empty anyOf slot.
        FakeMenuOps opsPinned = new FakeMenuOps(46, 0);
        opsPinned.set(2, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        opsPinned.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 2, 64));
        opsPinned.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 2, 64));
        TransferResult resPinned = VanillaJeiTransferBridge.executeTransfer(
            opsPinned, VanillaMenuLayout.CRAFTING, TransferRequest.of(68, TransferMode.CRAFT_ALL, 2, 1, false), pair);
        checkEq(JeiTransferStatus.OK, resPinned.status, "pinned slot reservation succeeds for batch 2");
        checkEq(2, resPinned.craftCount, "pinned slot reservation craftCount=2");
        checkEq(ITEM_BIRCH_PLANKS, opsPinned.readSlot(1).itemHash, "empty slot 0 gets birch");
        checkEq(2, opsPinned.readSlot(1).count, "empty slot 0 count=2");
        checkEq(ITEM_OAK_PLANKS, opsPinned.readSlot(2).itemHash, "pinned slot 1 keeps oak");
        checkEq(2, opsPinned.readSlot(2).count, "pinned slot 1 topped up to 2");

        // Exact (any meta) followed by exactWithMeta must reassign when metadata-bearing stack comes first.
        RecipeSlot[] metaPair = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exactWithMeta(1, ITEM_OAK_PLANKS, 1, 7)
        };
        FakeMenuOps opsMeta = new FakeMenuOps(46, 0);
        opsMeta.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64, 7));
        opsMeta.set(11, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64, 0));
        TransferResult resMeta = VanillaJeiTransferBridge.executeTransfer(
            opsMeta, VanillaMenuLayout.CRAFTING, TransferRequest.of(69, TransferMode.CRAFT_ONE, 2, 1, false), metaPair);
        checkEq(JeiTransferStatus.OK, resMeta.status, "exact plus exactWithMeta succeeds");
        checkEq(0, opsMeta.readSlot(1).metaId, "any-meta slot gets meta=0");
        checkEq(7, opsMeta.readSlot(2).metaId, "exactWithMeta slot gets meta=7");

        // Genuinely impossible overlapping recipe keeps MISSING_INGREDIENTS, greedy mask, and zero writes.
        FakeMenuOps opsMiss = new FakeMenuOps(46, 0);
        opsMiss.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        opsMiss.set(11, SlotSnapshot.of(ITEM_DIRT, 1, 64));
        TransferResult resMiss = VanillaJeiTransferBridge.executeTransfer(
            opsMiss, VanillaMenuLayout.CRAFTING, TransferRequest.of(70, TransferMode.CRAFT_ONE, 2, 1, false), pair);
        checkEq(JeiTransferStatus.MISSING_INGREDIENTS, resMiss.status, "impossible overlap reports missing");
        checkEq(1L << 1, resMiss.missingMask, "impossible overlap preserves missing mask");
        checkEq(1, resMiss.firstMissingIndex, "impossible overlap preserves firstMissingIndex");
        checkEq(1, resMiss.missingCount, "impossible overlap preserves missingCount");
        checkEq(0, opsMiss.writeCalls, "impossible overlap performs zero writes");

        // Impossible weighted recipe returns MISSING_INGREDIENTS cleanly.
        RecipeSlot[] weightedMiss = new RecipeSlot[] {
            RecipeSlot.anyOf(0, new long[] {ITEM_OAK_PLANKS, ITEM_BIRCH_PLANKS}, 2),
            RecipeSlot.anyOf(1, new long[] {ITEM_OAK_PLANKS, ITEM_SPRUCE_PLANKS}, 1),
            RecipeSlot.anyOf(2, new long[] {ITEM_OAK_PLANKS, ITEM_SPRUCE_PLANKS}, 1)
        };
        FakeMenuOps opsWMiss = new FakeMenuOps(46, 0);
        opsWMiss.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 2, 64));
        opsWMiss.set(11, SlotSnapshot.of(ITEM_BIRCH_PLANKS, 1, 64));
        TransferResult resWMiss = VanillaJeiTransferBridge.executeTransfer(
            opsWMiss, VanillaMenuLayout.CRAFTING, TransferRequest.of(71, TransferMode.CRAFT_ONE, 3, 1, false), weightedMiss);
        checkEq(JeiTransferStatus.MISSING_INGREDIENTS, resWMiss.status, "impossible weighted overlap reports missing");
        checkEq(0, opsWMiss.writeCalls, "impossible weighted overlap performs zero writes");
    }

    private static void testInputDpiCursorRescaleOnViewportChange() {
        InputDpiNormalizer norm = new InputDpiNormalizer();
        // Before any mouse input, viewport changes keep cursor at (0, 0).
        norm.updateGlfwViewport(800, 600, 800, 600, 1);
        checkEq(Float.floatToIntBits(0.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "initial cursor x");
        checkEq(Float.floatToIntBits(0.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "initial cursor y");

        // Changing framebuffer DPI from 1x to 2x without a mouse move rescales the cursor.
        norm.updateGlfwMouse(400.0, 300.0);
        checkEq(Float.floatToIntBits(400.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "1x cursor x");
        checkEq(Float.floatToIntBits(300.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "1x cursor y");
        norm.updateGlfwViewport(1600, 1200, 800, 600, 1);
        checkEq(Float.floatToIntBits(800.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "2x cursor x");
        checkEq(Float.floatToIntBits(600.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "2x cursor y");

        ByteBuffer frame = ByteBuffer.allocate(InputDpiNormalizer.MIN_HOST_FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        norm.writeToHostFrame(frame, 0);
        checkEq(Float.floatToIntBits(800.0f), Float.floatToIntBits(frame.getFloat(InputDpiNormalizer.HF_MOUSE_X)),
            "HostFrame mouse x after DPI change");
        checkEq(Float.floatToIntBits(600.0f), Float.floatToIntBits(frame.getFloat(InputDpiNormalizer.HF_MOUSE_Y)),
            "HostFrame mouse y after DPI change");

        // Temporary shrink clamps; restoring viewport recomputes from retained raw GLFW coordinates.
        norm.updateGlfwViewport(200, 150, 200, 150, 1);
        checkEq(Float.floatToIntBits(199.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "clamped cursor x");
        checkEq(Float.floatToIntBits(149.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "clamped cursor y");
        norm.updateGlfwViewport(1600, 1200, 800, 600, 1);
        checkEq(Float.floatToIntBits(800.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "restored cursor x");
        checkEq(Float.floatToIntBits(600.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "restored cursor y");

        // reset() clears retained raw coordinates so later viewport updates stay at (0, 0).
        norm.reset();
        norm.updateGlfwViewport(1600, 1200, 800, 600, 1);
        checkEq(Float.floatToIntBits(0.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "reset cursor x");
        checkEq(Float.floatToIntBits(0.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "reset cursor y");

        // LWJGL 2 pixel-scale change also recomputes from retained raw bottom-up coordinates.
        norm.updateLwjgl2Viewport(800, 600, 1.0f, 1);
        norm.updateLwjgl2Mouse(400, 299);
        checkEq(Float.floatToIntBits(400.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "lwjgl2 1x x");
        checkEq(Float.floatToIntBits(300.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "lwjgl2 1x y");
        norm.updateLwjgl2Viewport(800, 600, 2.0f, 1);
        checkEq(Float.floatToIntBits(800.0f), Float.floatToIntBits(norm.getCurrentMouse().x), "lwjgl2 2x x");
        checkEq(Float.floatToIntBits(600.0f), Float.floatToIntBits(norm.getCurrentMouse().y), "lwjgl2 2x y");
    }

    public static final class FakeKb17Binding {
        static int resetCalls;
        final String desc;
        int code;

        public FakeKb17Binding(String desc, int code, String category) {
            this.desc = desc;
            this.code = code;
        }

        public String getKeyDescription() { return desc; }
        public int getKeyCode() { return code; }
        public static void resetKeyBindingArrayAndHash() { resetCalls++; }
    }

    public static final class FakeKb17Settings {
        public FakeKb17Binding[] keyBindings = new FakeKb17Binding[0];
    }

    private static void testKeybindKeypadEnter1710RoundTrip() throws Exception {
        checkEq(0x9C, HostKeybindBridge.glfwToLwjgl2Key(335), "GLFW KPEnter 335 -> LWJGL2 0x9C");
        checkEq(335, HostKeybindBridge.lwjgl2ToGlfwKey(0x9C), "LWJGL2 0x9C -> GLFW KPEnter 335");

        FakeKb17Binding.resetCalls = 0;
        FakeKb17Settings settings = new FakeKb17Settings();
        String base = "com/marrow/hostcore/VanillaJeiTransferBridgeTest$";
        SymbolTable syms = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10, Arrays.asList(
            clsEntry("net/minecraft/client/settings/GameSettings", base + "FakeKb17Settings"),
            clsEntry("net/minecraft/client/settings/KeyBinding", base + "FakeKb17Binding"),
            fldEntry("net/minecraft/client/settings/GameSettings", "keyBindings", "keyBindings",
                "[L" + base + "FakeKb17Binding;"),
            mthEntry("net/minecraft/client/settings/KeyBinding", "getKeyDescription", "()Ljava/lang/String;",
                "getKeyDescription", "()Ljava/lang/String;"),
            mthEntry("net/minecraft/client/settings/KeyBinding", "getKeyCode", "()I",
                "getKeyCode", "()I"),
            mthEntry("net/minecraft/client/settings/KeyBinding", "resetKeyBindingArrayAndHash", "()V",
                "resetKeyBindingArrayAndHash", "()V")
        )));
        List<HostKeybindBridge.KeybindSpec> specs = Collections.singletonList(
            new HostKeybindBridge.KeybindSpec("jei:kp_enter", "JEI", 335, 0, 1));
        int added = HostKeybindBridge.registerKeybinds(
            HostAbi.MC_1_7_10, settings, specs, syms, VanillaJeiTransferBridgeTest.class.getClassLoader(), null);
        checkEq(1, added, "1.7.10 registers KPEnter keybind");
        checkEq(1, FakeKb17Binding.resetCalls, "1.7.10 resets keybinding table once");
        checkEq(0x9C, settings.keyBindings[0].code, "1.7.10 stores LWJGL2 KEY_NUMPADENTER 0x9C");
        checkEq(335, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, settings.keyBindings[0], syms),
            "1.7.10 reads KPEnter back as GLFW 335");
        settings.keyBindings[0].code = 0x1C;
        checkEq(257, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, settings.keyBindings[0], syms),
            "1.7.10 reads main Enter back as GLFW 257");
        settings.keyBindings[0].code = 0x9C;
        checkEq(335, HostKeybindBridge.readCurrentKeyCode(HostAbi.MC_1_7_10, settings.keyBindings[0], syms),
            "1.7.10 reads rebound KPEnter back as GLFW 335");
    }

    private static void testValidationReachRevisionAndTargetGuards() {
        FakeMenuOps ops = new FakeMenuOps(46, 12);
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 4, 64));
        RecipeSlot[] one = new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) };

        JeiTransferC2sV2 pkt = new JeiTransferC2sV2(1L, 2, 12, 1, 0L, TransferMode.CRAFT_ONE, false);
        checkEq(JeiTransferStatus.OUT_OF_REACH,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.fromPacket(pkt, false, 1, 1), one).status,
            "out of reach");

        JeiTransferC2sV2 stale = new JeiTransferC2sV2(1L, 2, 11, 1, 0L, TransferMode.CRAFT_ONE, false);
        checkEq(JeiTransferStatus.STALE_REVISION,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.fromPacket(stale, true, 1, 1), one).status,
            "stale rev");

        // Target result slot / player inv slot / duplicate target slot.
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 0, 0, false),
                new RecipeSlot[] { RecipeSlot.forMenuSlot(0, ITEM_OAK_PLANKS, 1) }).status,
            "result slot rejected");
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 0, 0, false),
                new RecipeSlot[] { RecipeSlot.forMenuSlot(10, ITEM_OAK_PLANKS, 1) }).status,
            "player slot rejected");
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 0, 0, false),
                new RecipeSlot[] {
                    RecipeSlot.forMenuSlot(1, ITEM_OAK_PLANKS, 1),
                    RecipeSlot.forMenuSlot(1, ITEM_OAK_PLANKS, 1)
                }).status,
            "duplicate target rejected");

        // Modern 41-slot BrewingStandMenu rejects 40 slots; legacy 1.7.10 ContainerBrewingStand
        // uses BREWING_STAND_17 (40 slots, inputs 0..3, inv 4..39) and rejects 39 slots or slot 4 input.
        FakeMenuOps smallBrew = new FakeMenuOps(40, 0);
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(smallBrew, VanillaMenuLayout.BREWING_STAND,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 0, 0, false), one).status,
            "modern 41-slot brew rejects 40-slot menu");
        FakeMenuOps tinyBrew17 = new FakeMenuOps(39, 0);
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(tinyBrew17, VanillaMenuLayout.BREWING_STAND_17,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 0, 0, false), one).status,
            "legacy 40-slot brew rejects 39-slot menu");
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(smallBrew, VanillaMenuLayout.BREWING_STAND_17,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 0, 0, false),
                new RecipeSlot[] { RecipeSlot.forMenuSlot(4, ITEM_BLAZE, 1) }).status,
            "legacy 40-slot brew rejects slot 4 blaze target (player inv)");

        // Unpickable incompatible item in slot 1.
        ops.set(1, SlotSnapshot.of(ITEM_DIRT, 1, 64));
        ops.blockedPickup.add(1);
        checkEq(JeiTransferStatus.INVALID_TARGET,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 1, 1, false), one).status,
            "mayPickup=false rejected");
        ops.blockedPickup.clear();

        // Invalid request.
        checkEq(JeiTransferStatus.INVALID_REQUEST,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 1, 1, false),
                new RecipeSlot[] { RecipeSlot.exact(0, 0L, 1) }).status,
            "zero hash active rejected");
        checkEq(JeiTransferStatus.INVALID_REQUEST,
            VanillaJeiTransferBridge.executeTransfer(ops, VanillaMenuLayout.CRAFTING,
                TransferRequest.of(1, TransferMode.CRAFT_ONE, 1, 1, false),
                new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, -1) }).status,
            "negative count rejected");
        checkEq(0, ops.writeCalls, "zero writes across all guard rejections");
    }

    private static void testCommitFailureRollback() {
        FakeMenuOps ops = new FakeMenuOps(46, 7);
        ops.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 16, 64));
        SlotSnapshot[] before = ops.snapshotAll();
        ops.failOnWriteCall = 3; // throw after 2 writes (slots 1 and 2 written, fails on slot 4)
        HostDiagRing diag = new HostDiagRing();

        RecipeSlot[] table = new RecipeSlot[] {
            RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exact(1, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exact(2, ITEM_OAK_PLANKS, 1),
            RecipeSlot.exact(3, ITEM_OAK_PLANKS, 1)
        };
        boolean threw = false;
        try {
            VanillaJeiTransferBridge.executeTransfer(
                ops, VanillaMenuLayout.CRAFTING, TransferRequest.of(70, TransferMode.CRAFT_ONE, 2, 2, false),
                table, diag);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "commit failure rethrown");
        checkSnapshotsEqual(before, ops.snapshotAll(), "rolled back to exact original state");
        checkEq(1, ops.broadcastCalls, "broadcast called after rollback");
        check(diag.size() > 0, "diagnostic logged");
        checkEq("VXFER_COMMIT_FAIL", diag.snapshot().get(0).code(), "diag code");

        // Post-write failure on the VERY FIRST write (simulates setItem succeeding and setChanged throwing).
        FakeMenuOps post1 = new FakeMenuOps(46, 12);
        post1.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 1, 64));
        SlotSnapshot[] beforePost1 = post1.snapshotAll();
        post1.failAfterWriteCall = 1;
        boolean threwPost1 = false;
        try {
            VanillaJeiTransferBridge.executeTransfer(
                post1, VanillaMenuLayout.CRAFTING, TransferRequest.of(71, TransferMode.CRAFT_ONE, 1, 1, false),
                new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) });
        } catch (IllegalStateException expected) {
            threwPost1 = true;
        }
        check(threwPost1, "post-write failure on 1st write rethrown");
        checkSnapshotsEqual(beforePost1, post1.snapshotAll(), "1st-write post-mutation slot rolled back (no dupe)");
        checkEq(1, post1.broadcastCalls, "broadcast called after 1st-write post-mutation rollback");

        // Post-write failure on 2nd write rolls back attempted slots in reverse order (slot 2 then slot 1).
        FakeMenuOps post2 = new FakeMenuOps(46, 13);
        post2.set(10, SlotSnapshot.of(ITEM_OAK_PLANKS, 4, 64));
        SlotSnapshot[] beforePost2 = post2.snapshotAll();
        post2.failAfterWriteCall = 2;
        boolean threwPost2 = false;
        try {
            VanillaJeiTransferBridge.executeTransfer(
                post2, VanillaMenuLayout.CRAFTING, TransferRequest.of(72, TransferMode.CRAFT_ONE, 2, 1, false),
                new RecipeSlot[] {
                    RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1),
                    RecipeSlot.exact(1, ITEM_OAK_PLANKS, 1)
                });
        } catch (IllegalStateException expected) {
            threwPost2 = true;
        }
        check(threwPost2, "post-write failure on 2nd write rethrown");
        checkSnapshotsEqual(beforePost2, post2.snapshotAll(), "2nd-write post-mutation slots rolled back");
        checkEq(1, post2.broadcastCalls, "broadcast called after 2nd-write rollback");
        checkEq(Arrays.asList(1, 2, 2, 1), post2.writeOrder, "rollback restores attempted slots in reverse order");
    }

    private static void testMassConservationAllMenuTypes() {
        // 1. CraftingMenu
        assertSingleMenuTransfer(VanillaMenuLayout.CRAFTING, 46, 10,
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1), RecipeSlot.exact(4, ITEM_STICK, 1) },
            3, 3, ITEM_OAK_PLANKS, 64, 64, ITEM_STICK, 64, 64);

        // 2. InventoryMenu (2x2)
        assertSingleMenuTransfer(VanillaMenuLayout.INVENTORY, 45, 9,
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1), RecipeSlot.exact(2, ITEM_OAK_PLANKS, 1) },
            2, 2, ITEM_OAK_PLANKS, 32, 64, ITEM_DIRT, 10, 64);

        // 3. FurnaceMenu / BlastFurnaceMenu / SmokerMenu (verify untouched fuel stays intact!)
        VanillaMenuLayout[] furnaces = new VanillaMenuLayout[] {
            VanillaMenuLayout.FURNACE, VanillaMenuLayout.BLAST_FURNACE, VanillaMenuLayout.SMOKER
        };
        for (VanillaMenuLayout fl : furnaces) {
            FakeMenuOps fops = new FakeMenuOps(39, 0);
            fops.set(1, SlotSnapshot.of(ITEM_COAL, 12, 64)); // existing fuel
            fops.set(3, SlotSnapshot.of(ITEM_IRON_ORE, 64, 64));
            Map<String, Long> before = fops.massMap();
            TransferResult r = VanillaJeiTransferBridge.executeTransfer(
                fops, fl, TransferRequest.of(100, TransferMode.CRAFT_STACK, 0, 0, false),
                new RecipeSlot[] { RecipeSlot.exact(0, ITEM_IRON_ORE, 1) });
            checkEq(JeiTransferStatus.OK, r.status, fl + " smelt ok");
            checkEq(64, r.craftCount, fl + " 64 ore");
            checkEq(12, fops.readSlot(1).count, fl + " fuel untouched");
            checkEq(before, fops.massMap(), fl + " mass conserved");
        }

        // 4. BrewingStandMenu (bottle slot cap = 1)
        FakeMenuOps bops = new FakeMenuOps(41, 0);
        bops.slotCaps.put(0, 1);
        bops.slotCaps.put(1, 1);
        bops.slotCaps.put(2, 1);
        bops.set(4, SlotSnapshot.of(ITEM_BLAZE, 10, 64)); // untouched blaze
        bops.set(5, SlotSnapshot.of(ITEM_POTION, 1, 1));
        bops.set(6, SlotSnapshot.of(ITEM_POTION, 1, 1));
        bops.set(7, SlotSnapshot.of(ITEM_NETHER_WART, 16, 64));
        Map<String, Long> bm = bops.massMap();
        TransferResult br = VanillaJeiTransferBridge.executeTransfer(
            bops, VanillaMenuLayout.BREWING_STAND, TransferRequest.of(101, TransferMode.CRAFT_ALL, 0, 0, false),
            new RecipeSlot[] {
                RecipeSlot.exact(0, ITEM_POTION, 1),
                RecipeSlot.exact(3, ITEM_NETHER_WART, 1)
            });
        checkEq(JeiTransferStatus.OK, br.status, "brewing ok");
        checkEq(1, br.craftCount, "brewing capped by bottle maxStack=1");
        checkEq(1, bops.readSlot(0).count, "bottle 0");
        checkEq(1, bops.readSlot(3).count, "nether wart 3");
        checkEq(10, bops.readSlot(4).count, "blaze preserved");
        checkEq(bm, bops.massMap(), "brewing mass conserved");

        // 4b. Legacy 1.7.10 ContainerBrewingStand (40 slots, no blaze slot, inv 4..39)
        FakeMenuOps b17 = new FakeMenuOps(40, 0);
        b17.slotCaps.put(0, 1);
        b17.slotCaps.put(1, 1);
        b17.slotCaps.put(2, 1);
        b17.set(4, SlotSnapshot.of(ITEM_POTION, 1, 1)); // first player main slot in 1.7.10
        b17.set(39, SlotSnapshot.of(ITEM_NETHER_WART, 8, 64)); // last hotbar slot in 1.7.10
        Map<String, Long> b17m = b17.massMap();
        TransferResult b17r = VanillaJeiTransferBridge.executeTransfer(
            b17, VanillaMenuLayout.BREWING_STAND_17, TransferRequest.of(103, TransferMode.CRAFT_ONE, 0, 0, false),
            new RecipeSlot[] {
                RecipeSlot.exact(0, ITEM_POTION, 1),
                RecipeSlot.exact(3, ITEM_NETHER_WART, 1)
            });
        checkEq(JeiTransferStatus.OK, b17r.status, "1.7 brewing 40-slot ok");
        checkEq(1, b17.readSlot(0).count, "1.7 bottle 0");
        checkEq(1, b17.readSlot(3).count, "1.7 ingredient 3");
        check(b17.readSlot(4).isEmpty(), "1.7 player inv slot 4 consumed");
        checkEq(7, b17.readSlot(39).count, "1.7 hotbar slot 39 decremented");
        checkEq(b17m, b17.massMap(), "1.7 brewing mass conserved");

        // 5. StonecutterMenu
        assertSingleMenuTransfer(VanillaMenuLayout.STONECUTTER, 38, 2,
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_STONE, 1) },
            0, 0, ITEM_STONE, 40, 64, ITEM_DIRT, 5, 64);

        // 6. SmithingMenu (template 0, base 1, addition 2)
        FakeMenuOps sops = new FakeMenuOps(40, 0);
        sops.set(4, SlotSnapshot.of(ITEM_TEMPLATE, 4, 64));
        sops.set(5, SlotSnapshot.of(ITEM_SWORD, 1, 1));
        sops.set(6, SlotSnapshot.of(ITEM_NETHERITE, 3, 64));
        Map<String, Long> sm = sops.massMap();
        TransferResult sr = VanillaJeiTransferBridge.executeTransfer(
            sops, VanillaMenuLayout.SMITHING, TransferRequest.of(102, TransferMode.CRAFT_ALL, 0, 0, false),
            new RecipeSlot[] {
                RecipeSlot.exact(0, ITEM_TEMPLATE, 1),
                RecipeSlot.exact(1, ITEM_SWORD, 1),
                RecipeSlot.exact(2, ITEM_NETHERITE, 1)
            });
        checkEq(JeiTransferStatus.OK, sr.status, "smithing ok");
        checkEq(1, sr.craftCount, "smithing capped by sword maxStack=1");
        checkEq(sm, sops.massMap(), "smithing mass conserved");

        // 7. AnvilMenu (left 0, right 1)
        assertSingleMenuTransfer(VanillaMenuLayout.ANVIL, 39, 3,
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_SWORD, 1), RecipeSlot.exact(1, ITEM_BOOK, 1) },
            0, 0, ITEM_SWORD, 1, 1, ITEM_BOOK, 1, 1);

        // 8. GrindstoneMenu (top 0, bottom 1)
        assertSingleMenuTransfer(VanillaMenuLayout.GRINDSTONE, 39, 3,
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_SWORD, 1), RecipeSlot.exact(1, ITEM_SWORD, 1) },
            0, 0, ITEM_SWORD, 1, 1, ITEM_SWORD, 1, 1);
    }

    private static void assertSingleMenuTransfer(
        VanillaMenuLayout layout, int slotCount, int invStart, RecipeSlot[] recipe, int rw, int rh,
        long itemA, int cntA, int maxA, long itemB, int cntB, int maxB
    ) {
        FakeMenuOps ops = new FakeMenuOps(slotCount, 0);
        ops.set(invStart, SlotSnapshot.of(itemA, cntA, maxA));
        ops.set(invStart + 1, SlotSnapshot.of(itemB, cntB, maxB));
        Map<String, Long> before = ops.massMap();
        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            ops, layout, TransferRequest.of(99, TransferMode.CRAFT_STACK, rw, rh, false), recipe);
        checkEq(JeiTransferStatus.OK, res.status, layout + " ok");
        check(res.changed, layout + " changed");
        checkEq(1, ops.broadcastCalls, layout + " broadcast");
        checkEq(before, ops.massMap(), layout + " mass conserved");
    }

    private static void testRandomizedConservationFuzz() {
        Random rng = new Random(0x5EED1234L);
        long[] items = new long[] {ITEM_OAK_PLANKS, ITEM_STICK, ITEM_DIRT, ITEM_BUCKET, ITEM_PEARL, ITEM_DIAMOND};
        int[] maxes = new int[] {64, 64, 64, 1, 16, 64};
        VanillaMenuLayout[] layouts = VanillaMenuLayout.values();
        TransferMode[] modes = new TransferMode[] {TransferMode.CRAFT_ONE, TransferMode.CRAFT_STACK, TransferMode.CRAFT_ALL};

        for (int round = 0; round < 200; round++) {
            VanillaMenuLayout layout = layouts[rng.nextInt(layouts.length)];
            FakeMenuOps ops = new FakeMenuOps(layout.minSlotCount() + 2, round);
            // Populate inputs and player inventory randomly.
            for (int i = 0; i < layout.inputSlotCount(); i++) {
                if (rng.nextInt(3) == 0) {
                    int idx = rng.nextInt(items.length);
                    int cnt = 1 + rng.nextInt(maxes[idx]);
                    ops.set(layout.inputSlot(i), SlotSnapshot.of(items[idx], cnt, maxes[idx], rng.nextInt(3)));
                }
            }
            for (int p = layout.playerInvStart(); p <= layout.playerInvEnd(); p++) {
                if (rng.nextInt(2) == 0) {
                    int idx = rng.nextInt(items.length);
                    int cnt = 1 + rng.nextInt(maxes[idx]);
                    ops.set(p, SlotSnapshot.of(items[idx], cnt, maxes[idx], rng.nextInt(3)));
                }
            }
            int inLen = layout.inputSlotCount();
            RecipeSlot[] rec = new RecipeSlot[inLen];
            for (int i = 0; i < inLen; i++) {
                if (rng.nextBoolean()) {
                    int idx = rng.nextInt(items.length);
                    rec[i] = RecipeSlot.exact(i, items[idx], 1);
                } else {
                    rec[i] = RecipeSlot.empty(i);
                }
            }
            Map<String, Long> massBefore = ops.massMap();
            SlotSnapshot[] snapBefore = ops.snapshotAll();
            TransferMode mode = modes[rng.nextInt(modes.length)];
            boolean partial = rng.nextBoolean();
            TransferResult res = VanillaJeiTransferBridge.executeTransfer(
                ops, layout, TransferRequest.of(round, mode, 0, 0, partial), rec);

            checkEq(massBefore, ops.massMap(), "fuzz round " + round + " (" + layout + ") mass conserved");
            for (int s = 0; s < ops.slotCount(); s++) {
                SlotSnapshot ss = ops.readSlot(s);
                if (!ss.isEmpty()) {
                    check(ss.count >= 1 && ss.count <= ss.maxStack,
                        "fuzz round " + round + " slot " + s + " cap " + ss);
                }
            }
            if (res.dirtyCount == 0) {
                checkEq(0, ops.writeCalls, "fuzz round " + round + " dirty=0 -> 0 writes");
                checkEq(0, ops.broadcastCalls, "fuzz round " + round + " dirty=0 -> 0 broadcasts");
                checkSnapshotsEqual(snapBefore, ops.snapshotAll(), "fuzz round " + round + " unchanged");
            } else {
                checkEq(1, ops.broadcastCalls, "fuzz round " + round + " dirty>0 -> 1 broadcast");
            }
        }
    }

    // -----------------------------------------------------------------------
    // 4. Utility OP-gate and Creative-gate tests
    // -----------------------------------------------------------------------

    private static void testUtilityOpAndCreativeGates() {
        UtilityRequest[] all = new UtilityRequest[] {
            UtilityRequest.trashCursor(),
            UtilityRequest.giveItem(ITEM_DIAMOND, 64, 0),
            UtilityRequest.setTime(6000L),
            UtilityRequest.setWeather(WeatherKind.RAIN, 1200),
            UtilityRequest.setGamemode(PlayerInvSync.GAME_MODE_CREATIVE),
            UtilityRequest.heal(),
            UtilityRequest.feed(),
            UtilityRequest.toggleRain()
        };

        // Survival non-OP: ALL 8 denied (403), zero mutations.
        FakeUtilityOps surv = new FakeUtilityOps(false, false);
        for (UtilityRequest r : all) {
            UtilityResult res = VanillaJeiTransferBridge.executeUtility(surv, r);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN, res.statusCode,
                "survival non-OP denied " + r.action);
        }
        checkEq(0, surv.mutations, "survival non-OP zero mutations");

        // Creative non-OP: TrashCursor + GiveItem allowed; world/privilege actions denied.
        FakeUtilityOps creative = new FakeUtilityOps(false, true);
        for (UtilityRequest r : all) {
            UtilityResult res = VanillaJeiTransferBridge.executeUtility(creative, r);
            int expected = (r.action == UtilityAction.TRASH_CURSOR || r.action == UtilityAction.GIVE_ITEM)
                ? VanillaJeiTransferBridge.UTILITY_STATUS_OK
                : VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN;
            checkEq(expected, res.statusCode, "creative non-OP " + r.action);
        }
        checkEq(2, creative.mutations, "creative non-OP only 2 mutations");

        // OP survival: ALL 8 allowed (200).
        FakeUtilityOps op = new FakeUtilityOps(true, false);
        op.dayTime = 26000L; // day 1, tod 2000
        for (UtilityRequest r : all) {
            UtilityResult res = VanillaJeiTransferBridge.executeUtility(op, r);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_OK, res.statusCode, "OP allowed " + r.action);
        }
        checkEq(8, op.mutations, "OP all 8 executed");
        checkEq(30000L, op.dayTime, "nextForwardWorldTime monotonic (26000 -> 30000)");
        // Weather was set to RAIN then toggled to CLEAR.
        checkEq(WeatherKind.CLEAR, op.weather, "toggleRain flipped RAIN -> CLEAR");

        // cheatEnabled = false denies OP as well.
        FakeUtilityOps opNoCheat = new FakeUtilityOps(true, true);
        for (UtilityRequest r : all) {
            UtilityResult res = VanillaJeiTransferBridge.executeUtility(opNoCheat, r, false);
            checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN, res.statusCode, "cheat=false denied " + r.action);
        }
        checkEq(0, opNoCheat.mutations, "cheat=false zero mutations");

        // Parameter validation (400).
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.giveItem(0L, 1, 0)).statusCode, "give hash=0");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.giveItem(ITEM_DIAMOND, 0, 0)).statusCode, "give cnt=0");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.giveItem(ITEM_DIAMOND, -5, 0)).statusCode, "give cnt=-5");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.giveItem(ITEM_DIAMOND, 99999, 0)).statusCode, "give cnt>max");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.setTime(-1L)).statusCode, "time=-1");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.setWeather(null, 100)).statusCode, "weather=null");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.setWeather(WeatherKind.CLEAR, -1)).statusCode, "weather dur=-1");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.setGamemode(4)).statusCode, "gm=4");
        checkEq(400, VanillaJeiTransferBridge.executeUtility(op, UtilityRequest.setGamemode(-1)).statusCode, "gm=-1");

        // nextForwardWorldTime wrap check.
        checkEq(18000L, VanillaJeiTransferBridge.nextForwardWorldTime(18000L, 18000L), "same tod");
        checkEq(24000L, VanillaJeiTransferBridge.nextForwardWorldTime(18000L, 0L), "wrap to dawn");
        checkEq(54000L, VanillaJeiTransferBridge.nextForwardWorldTime(48000L, 6000L), "preserve day count");
    }

    // -----------------------------------------------------------------------
    // 5. Reflective MethodHandle adapters (modern 1.21/26 + legacy 1.7.10)
    // -----------------------------------------------------------------------

    public static final class MockModStack {
        public static final MockModStack EMPTY = new MockModStack("air", 0, 64, "");
        public final String id;
        public int count;
        public final int maxStack;
        public final String nbt;

        public MockModStack(String id, int count, int maxStack, String nbt) {
            this.id = id;
            this.count = count;
            this.maxStack = maxStack;
            this.nbt = nbt;
        }

        public boolean throwOnGetMaxStack;

        public boolean isEmpty() { return count <= 0 || this == EMPTY; }
        public int getCount() { return count; }
        public void setCount(int c) { this.count = c; }
        public int getMaxStackSize() {
            if (throwOnGetMaxStack) {
                throw new IllegalStateException("Injected getMaxStackSize failure");
            }
            return maxStack;
        }
        public MockModStack copy() { return new MockModStack(id, count, maxStack, nbt); }
        public static boolean isSameItemSameComponents(MockModStack a, MockModStack b) {
            return a.id.equals(b.id) && a.nbt.equals(b.nbt);
        }
    }

    public static final class MockModSlot {
        public MockModStack stack = MockModStack.EMPTY;
        public int changedCount;
        public int throwOnSetChangedCount;
        public MockModStack getItem() { return stack; }
        public void set(MockModStack s) { this.stack = s; }
        public void setChanged() {
            changedCount++;
            if (throwOnSetChangedCount > 0) {
                throwOnSetChangedCount--;
                throw new IllegalStateException("Injected setChanged failure");
            }
        }
        public int getMaxStackSize() { return 64; }
        public boolean mayPlace(MockModStack s) { return true; }
        public boolean mayPickup(MockModPlayer p) { return true; }
    }

    public static class MockModMenu {
        public final List<MockModSlot> slots = new ArrayList<MockModSlot>();
        public MockModStack carried = MockModStack.EMPTY;
        public int broadcasts;
        public MockModMenu(int n) {
            for (int i = 0; i < n; i++) {
                slots.add(new MockModSlot());
            }
        }
        public MockModStack getCarried() { return carried; }
        public void setCarried(MockModStack s) { this.carried = s; }
        public void broadcastChanges() { broadcasts++; }
    }

    public interface MockModContainer {
        MockModStack getItem(int slot);
        void setChanged();
    }

    public static final class MockModInv implements MockModContainer {
        public final List<MockModStack> added = new ArrayList<MockModStack>();
        public final MockModStack[] slots = new MockModStack[36];
        public int changedCount;
        public boolean throwOnSetChanged;
        public boolean add(MockModStack s) { added.add(s); return true; }
        @Override public MockModStack getItem(int slot) { return slots[slot]; }
        public void setItem(int slot, MockModStack s) { slots[slot] = s; }
        @Override public void setChanged() {
            changedCount++;
            if (throwOnSetChanged) {
                throw new IllegalStateException("Injected setChanged failure");
            }
        }
    }

    public static final class MockModFood {
        public int level = 2;
        public float sat = 0.0f;
        public void setFoodLevel(int l) { this.level = l; }
        public void setSaturation(float s) { this.sat = s; }
    }

    public static final class MockModLevel {
        public long dayTime = 1000L;
        public boolean raining;
        public boolean thundering;
        public long getDayTime() { return dayTime; }
        public void setDayTime(long t) { this.dayTime = t; }
        public boolean isRaining() { return raining; }
        public void setWeatherParameters(int clear, int rain, boolean isRain, boolean isThunder) {
            this.raining = isRain;
            this.thundering = isThunder;
        }
    }

    public enum MockModGameType {
        SURVIVAL(0), CREATIVE(1), ADVENTURE(2), SPECTATOR(3);
        public final int id;
        MockModGameType(int id) { this.id = id; }
        public int getId() { return id; }
        public static MockModGameType byId(int id) { return values()[id]; }
    }

    public static final class MockModPlayer {
        public int permLevel;
        public boolean creative;
        public float health = 5.0f;
        public final MockModInv inv = new MockModInv();
        public final MockModFood food = new MockModFood();
        public final MockModLevel level = new MockModLevel();
        public MockModGameType gm = MockModGameType.SURVIVAL;
        public boolean hasPermissions(int lvl) { return permLevel >= lvl; }
        public boolean isCreative() { return creative; }
        public MockModInv getInventory() { return inv; }
        public MockModLevel serverLevel() { return level; }
        public boolean setGameMode(MockModGameType g) { this.gm = g; return true; }
        public float getMaxHealth() { return 20.0f; }
        public void setHealth(float h) { this.health = h; }
        public MockModFood getFoodData() { return food; }
    }

    private static void testReflectiveModernAdapter() throws Exception {
        String cMenu = iname(MockModMenu.class);
        String cSlot = iname(MockModSlot.class);
        String cStk = iname(MockModStack.class);
        String cPl = iname(MockModPlayer.class);
        String cInv = iname(MockModInv.class);
        String cFood = iname(MockModFood.class);
        String cLvl = iname(MockModLevel.class);
        String cGt = iname(MockModGameType.class);

        SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Arrays.asList(
            clsEntry("net/minecraft/world/inventory/AbstractContainerMenu", cMenu),
            clsEntry("net/minecraft/world/inventory/CraftingMenu", cMenu),
            clsEntry("net/minecraft/world/inventory/Slot", cSlot),
            clsEntry("net/minecraft/world/item/ItemStack", cStk),
            clsEntry("net/minecraft/world/entity/Entity", cPl),
            clsEntry("net/minecraft/world/entity/LivingEntity", cPl),
            clsEntry("net/minecraft/world/entity/player/Player", cPl),
            clsEntry("net/minecraft/server/level/ServerPlayer", cPl),
            clsEntry("net/minecraft/world/entity/player/Inventory", cInv),
            clsEntry("net/minecraft/world/food/FoodData", cFood),
            clsEntry("net/minecraft/world/level/Level", cLvl),
            clsEntry("net/minecraft/server/level/ServerLevel", cLvl),
            clsEntry("net/minecraft/world/level/GameType", cGt),
            fldEntry("net/minecraft/world/inventory/AbstractContainerMenu", "slots", "slots", "Ljava/util/List;"),
            fldEntry("net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", "L" + cStk + ";"),
            mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges", "()V", "broadcastChanges", "()V"),
            mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "getCarried", "()Lnet/minecraft/world/item/ItemStack;", "getCarried", "()L" + cStk + ";"),
            mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "setCarried", "(Lnet/minecraft/world/item/ItemStack;)V", "setCarried", "(L" + cStk + ";)V"),
            mthEntry("net/minecraft/world/inventory/Slot", "getItem", "()Lnet/minecraft/world/item/ItemStack;", "getItem", "()L" + cStk + ";"),
            mthEntry("net/minecraft/world/inventory/Slot", "set", "(Lnet/minecraft/world/item/ItemStack;)V", "set", "(L" + cStk + ";)V"),
            mthEntry("net/minecraft/world/inventory/Slot", "setChanged", "()V", "setChanged", "()V"),
            mthEntry("net/minecraft/world/inventory/Slot", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
            mthEntry("net/minecraft/world/inventory/Slot", "mayPlace", "(Lnet/minecraft/world/item/ItemStack;)Z", "mayPlace", "(L" + cStk + ";)Z"),
            mthEntry("net/minecraft/world/inventory/Slot", "mayPickup", "(Lnet/minecraft/world/entity/player/Player;)Z", "mayPickup", "(L" + cPl + ";)Z"),
            mthEntry("net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z"),
            mthEntry("net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I"),
            mthEntry("net/minecraft/world/item/ItemStack", "setCount", "(I)V", "setCount", "(I)V"),
            mthEntry("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
            mthEntry("net/minecraft/world/item/ItemStack", "copy", "()Lnet/minecraft/world/item/ItemStack;", "copy", "()L" + cStk + ";"),
            mthEntry("net/minecraft/world/item/ItemStack", "isSameItemSameComponents", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z", "isSameItemSameComponents", "(L" + cStk + ";L" + cStk + ";)Z"),
            mthEntry("net/minecraft/world/entity/Entity", "hasPermissions", "(I)Z", "hasPermissions", "(I)Z"),
            mthEntry("net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z"),
            mthEntry("net/minecraft/world/entity/player/Player", "getInventory", "()Lnet/minecraft/world/entity/player/Inventory;", "getInventory", "()L" + cInv + ";"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "add", "(Lnet/minecraft/world/item/ItemStack;)Z", "add", "(L" + cStk + ";)Z"),
            mthEntry("net/minecraft/server/level/ServerPlayer", "serverLevel", "()Lnet/minecraft/server/level/ServerLevel;", "serverLevel", "()L" + cLvl + ";"),
            mthEntry("net/minecraft/world/level/Level", "getDayTime", "()J", "getDayTime", "()J"),
            mthEntry("net/minecraft/server/level/ServerLevel", "setDayTime", "(J)V", "setDayTime", "(J)V"),
            mthEntry("net/minecraft/world/level/Level", "isRaining", "()Z", "isRaining", "()Z"),
            mthEntry("net/minecraft/server/level/ServerLevel", "setWeatherParameters", "(IIZZ)V", "setWeatherParameters", "(IIZZ)V"),
            mthEntry("net/minecraft/world/level/GameType", "byId", "(I)Lnet/minecraft/world/level/GameType;", "byId", "(I)L" + cGt + ";"),
            mthEntry("net/minecraft/server/level/ServerPlayer", "setGameMode", "(Lnet/minecraft/world/level/GameType;)Z", "setGameMode", "(L" + cGt + ";)Z"),
            mthEntry("net/minecraft/world/entity/LivingEntity", "getMaxHealth", "()F", "getMaxHealth", "()F"),
            mthEntry("net/minecraft/world/entity/LivingEntity", "setHealth", "(F)V", "setHealth", "(F)V"),
            mthEntry("net/minecraft/world/entity/player/Player", "getFoodData", "()Lnet/minecraft/world/food/FoodData;", "getFoodData", "()L" + cFood + ";"),
            mthEntry("net/minecraft/world/food/FoodData", "setFoodLevel", "(I)V", "setFoodLevel", "(I)V"),
            mthEntry("net/minecraft/world/food/FoodData", "setSaturation", "(F)V", "setSaturation", "(F)V")
        )));

        HostDiagRing diag = new HostDiagRing();
        ReflectiveHandles handles = ReflectiveHandles.bind(sym, VanillaJeiTransferBridgeTest.class.getClassLoader(),
            MethodHandles.publicLookup(), diag);
        check(handles.isMenuReady(), "modern handles ready");

        MockModMenu menu = new MockModMenu(46);
        MockModPlayer player = new MockModPlayer();
        menu.slots.get(1).stack = new MockModStack("minecraft:oak_planks", 2, 64, "tagA");
        menu.slots.get(2).stack = new MockModStack("mod:mystery_relic", 1, 1, "relic"); // unmapped item!
        menu.slots.get(10).stack = new MockModStack("minecraft:oak_planks", 5, 64, "tagB"); // different NBT, same metaId=0
        menu.slots.get(11).stack = new MockModStack("minecraft:oak_planks", 3, 64, "tagA");

        ItemIdentityResolver resolver = new ItemIdentityResolver() {
            @Override public long itemHash(Object s) {
                String id = ((MockModStack) s).id;
                if ("mod:mystery_relic".equals(id)) {
                    return 0L; // simulate unmapped item
                }
                return Xxh64.hash(id);
            }
            @Override public int metaId(Object s) { return 0; } // deliberate collision to test isSameItemSameComponents!
            @Override public Object createStack(long h, int count, int meta) {
                if (h == ITEM_PEARL) {
                    return new MockModStack("minecraft:ender_pearl", count, 16, "");
                }
                return null;
            }
        };

        ReflectiveMenuOps mops = new ReflectiveMenuOps(handles, menu, player, resolver, 1, diag);
        VanillaMenuLayout layout = VanillaMenuLayout.classify(menu, sym);
        checkEq(VanillaMenuLayout.CRAFTING, layout, "classified mock modern menu");

        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            mops, layout, TransferRequest.of(1, TransferMode.CRAFT_ALL, 1, 1, false),
            new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) }, diag);
        checkEq(JeiTransferStatus.OK, res.status, "modern reflective transfer ok");
        checkEq(5, menu.slots.get(1).stack.count, "merged only matching tagA (2+3=5)");
        checkEq("tagA", menu.slots.get(1).stack.nbt, "preserved tagA");
        checkEq(5, menu.slots.get(10).stack.count, "tagB untouched");
        check(menu.slots.get(11).stack.isEmpty(), "slot 11 emptied");
        check(menu.slots.get(2).stack.isEmpty(), "mystery relic cleared from slot 2");
        checkEq("mod:mystery_relic", menu.slots.get(12).stack.id, "mystery relic preserved in player inv (not voided!)");
        checkEq(1, menu.broadcasts, "broadcastChanges invoked");

        // Reflective post-write failure: set() succeeds on empty slot 1, then setChanged() throws.
        MockModMenu rbMenu = new MockModMenu(46);
        rbMenu.slots.get(10).stack = new MockModStack("minecraft:oak_planks", 1, 64, "tagA");
        rbMenu.slots.get(1).throwOnSetChangedCount = 1;
        ReflectiveMenuOps rbOps = new ReflectiveMenuOps(handles, rbMenu, player, resolver, 2, diag);
        boolean rbThrew = false;
        try {
            VanillaJeiTransferBridge.executeTransfer(
                rbOps, VanillaMenuLayout.CRAFTING, TransferRequest.of(2, TransferMode.CRAFT_ONE, 1, 1, false),
                new RecipeSlot[] { RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1) }, diag);
        } catch (IllegalStateException expected) {
            rbThrew = true;
        }
        check(rbThrew, "reflective setChanged throw propagated");
        check(rbMenu.slots.get(1).stack.isEmpty(), "reflective slot 1 restored to empty after setChanged throw");
        checkEq(1, rbMenu.slots.get(10).stack.count, "reflective slot 10 preserved (no dupe)");
        checkEq(1, rbMenu.broadcasts, "reflective broadcastChanges called after rollback");

        // Reflective utility ops: survival non-OP denied, then OP succeeds.
        menu.carried = new MockModStack("minecraft:dirt", 4, 64, "");
        ReflectiveUtilityOps uops = new ReflectiveUtilityOps(handles, player, menu, resolver, diag);
        checkEq(403, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.trashCursor()).statusCode, "non-OP trash denied");
        checkEq(4, menu.carried.count, "cursor untouched");

        player.permLevel = 2;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.trashCursor()).statusCode, "OP trash ok");
        check(menu.carried.isEmpty(), "cursor cleared");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.giveItem(ITEM_PEARL, 20, 0)).statusCode, "OP give 20 pearls");
        checkEq(2, player.inv.added.size(), "split into 16 + 4");
        checkEq(16, player.inv.added.get(0).count, "first stack 16");
        checkEq(4, player.inv.added.get(1).count, "second stack 4");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.setTime(6000L)).statusCode, "setTime");
        checkEq(6000L, player.level.dayTime, "dayTime=6000");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.toggleRain()).statusCode, "toggleRain on");
        check(player.level.raining, "raining=true");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.setGamemode(1)).statusCode, "setGamemode");
        checkEq(MockModGameType.CREATIVE, player.gm, "gm=CREATIVE");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.heal()).statusCode, "heal");
        checkEq(20, (int) player.health, "health=20");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.feed()).statusCode, "feed");
        checkEq(20, player.food.level, "food=20");

        // Modern JUT2 cursor and hotbar placement via ReflectiveUtilityOps.
        int addedBefore = player.inv.added.size();
        int broadcastsBefore = menu.broadcasts;
        byte[] modCurPkt = new CheatGiveRequest(0, ITEM_PEARL, 0, 20, CheatGiveTarget.MOUSE_PICKUP, 0).encode();
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.decodeJut2(modCurPkt, 0, 32)).statusCode,
            "modern reflective cursor give ok");
        checkEq("minecraft:ender_pearl", menu.carried.id, "modern cursor item set");
        checkEq(16, menu.carried.count, "modern cursor clamped to maxStack 16");
        checkEq(broadcastsBefore + 1, menu.broadcasts, "modern cursor broadcast");
        checkEq(addedBefore, player.inv.added.size(), "modern cursor did not mutate inv.added");

        // Missing menu fails closed on cursor give without falling back to inv.added.
        ReflectiveUtilityOps uopsNoMenu = new ReflectiveUtilityOps(handles, player, null, resolver, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uopsNoMenu, UtilityRequest.decodeJut2(modCurPkt, 0, 32)).statusCode,
            "modern reflective cursor without menu 503");
        checkEq(addedBefore, player.inv.added.size(), "modern cursor without menu did not mutate inv.added");

        // Unbound Inventory.setItem fails closed on hotbar give without falling back to inv.added.
        byte[] modHb0Pkt = new CheatGiveRequest(0, ITEM_PEARL, 0, 20, CheatGiveTarget.HOTBAR_SLOT, 0).encode();
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.decodeJut2(modHb0Pkt, 0, 32)).statusCode,
            "modern reflective hotbar without setItem 503");
        checkEq(addedBefore, player.inv.added.size(), "modern unbound hotbar did not mutate inv.added");

        // With Inventory.setItem, getItem, and Container.setChanged bound, hotbar 0 and 8 write, notify, and broadcast.
        String cCont = iname(MockModContainer.class);
        SymbolTable symWithSet = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, Arrays.asList(
            clsEntry("net/minecraft/world/inventory/AbstractContainerMenu", cMenu),
            clsEntry("net/minecraft/world/item/ItemStack", cStk),
            clsEntry("net/minecraft/world/entity/Entity", cPl),
            clsEntry("net/minecraft/world/entity/player/Player", cPl),
            clsEntry("net/minecraft/world/entity/player/Inventory", cInv),
            clsEntry("net/minecraft/world/Container", cCont),
            mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges", "()V", "broadcastChanges", "()V"),
            mthEntry("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
            mthEntry("net/minecraft/world/entity/Entity", "hasPermissions", "(I)Z", "hasPermissions", "(I)Z"),
            mthEntry("net/minecraft/world/entity/player/Player", "getInventory", "()Lnet/minecraft/world/entity/player/Inventory;", "getInventory", "()L" + cInv + ";"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "add", "(Lnet/minecraft/world/item/ItemStack;)Z", "add", "(L" + cStk + ";)Z"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "getItem", "(I)L" + cStk + ";"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "setItem", "(ILnet/minecraft/world/item/ItemStack;)V", "setItem", "(IL" + cStk + ";)V"),
            mthEntry("net/minecraft/world/Container", "setChanged", "()V", "setChanged", "()V")
        )));
        ReflectiveHandles handlesWithSet = ReflectiveHandles.bind(symWithSet, VanillaJeiTransferBridgeTest.class.getClassLoader(),
            MethodHandles.publicLookup(), diag);
        ReflectiveUtilityOps uopsSet = new ReflectiveUtilityOps(handlesWithSet, player, menu, resolver, diag);
        int changedBefore = player.inv.changedCount;
        int hbBroadcastsBefore = menu.broadcasts;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uopsSet, UtilityRequest.decodeJut2(modHb0Pkt, 0, 32)).statusCode,
            "modern reflective hotbar 0 ok");
        checkEq(16, player.inv.slots[0].count, "modern hotbar 0 clamped to 16");
        checkEq(changedBefore + 1, player.inv.changedCount, "modern hotbar 0 called setChanged");
        checkEq(hbBroadcastsBefore + 1, menu.broadcasts, "modern hotbar 0 called broadcastChanges");
        byte[] modHb8Pkt = new CheatGiveRequest(0, ITEM_PEARL, 0, 1, CheatGiveTarget.HOTBAR_SLOT, 8).encode();
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uopsSet, UtilityRequest.decodeJut2(modHb8Pkt, 0, 32)).statusCode,
            "modern reflective hotbar 8 ok");
        checkEq(1, player.inv.slots[8].count, "modern hotbar 8 set to 1");
        checkEq(changedBefore + 2, player.inv.changedCount, "modern hotbar 8 called setChanged");
        checkEq(hbBroadcastsBefore + 2, menu.broadcasts, "modern hotbar 8 called broadcastChanges");
        check(!uopsSet.giveToHotbarSlot(-1, ITEM_PEARL, 1, 0), "modern direct hotbar -1 false");
        check(!uopsSet.giveToHotbarSlot(9, ITEM_PEARL, 1, 0), "modern direct hotbar 9 false");
        checkEq(addedBefore, player.inv.added.size(), "modern hotbar writes did not mutate inv.added");
    }

    public static final class Mock17Stack {
        public final String id;
        public int stackSize;
        public final int maxStack;
        public final int dmg;
        public final String tag;
        public Mock17Stack(String id, int stackSize, int maxStack, int dmg, String tag) {
            this.id = id; this.stackSize = stackSize; this.maxStack = maxStack; this.dmg = dmg; this.tag = tag;
        }
        public boolean throwOnGetMaxStack;
        public int getMaxStackSize() {
            if (throwOnGetMaxStack) {
                throw new IllegalStateException("Injected 1.7 getMaxStackSize failure");
            }
            return maxStack;
        }
        public Mock17Stack copy() { return new Mock17Stack(id, stackSize, maxStack, dmg, tag); }
        public boolean isItemEqual(Mock17Stack o) { return id.equals(o.id) && dmg == o.dmg; }
        public static boolean areItemStackTagsEqual(Mock17Stack a, Mock17Stack b) { return Objects.equals(a.tag, b.tag); }
    }

    public static final class Mock17Slot {
        public Mock17Stack stack;
        public Mock17Stack getStack() { return stack; }
        public void putStack(Mock17Stack s) { this.stack = s; }
        public void onSlotChanged() {}
        public int getSlotStackLimit() { return 64; }
        public boolean isItemValid(Mock17Stack s) { return true; }
        public boolean canTakeStack(Mock17Player p) { return true; }
    }

    public static final class Mock17Container {
        public final List<Mock17Slot> inventorySlots = new ArrayList<Mock17Slot>();
        public int detected;
        public Mock17Container(int n) {
            for (int i = 0; i < n; i++) {
                inventorySlots.add(new Mock17Slot());
            }
        }
        public void detectAndSendChanges() { detected++; }
    }

    public interface Mock17IInventory {
        Mock17Stack getStackInSlot(int slot);
        void setInventorySlotContents(int slot, Mock17Stack s);
        void markDirty();
    }

    public static final class Mock17Inv implements Mock17IInventory {
        public Mock17Stack cursor;
        public final List<Mock17Stack> added = new ArrayList<Mock17Stack>();
        public final Mock17Stack[] slots = new Mock17Stack[36];
        public int dirtyCount;
        public boolean throwOnMarkDirty;
        public Mock17Stack getItemStack() { return cursor; }
        public void setItemStack(Mock17Stack s) { this.cursor = s; }
        public boolean addItemStackToInventory(Mock17Stack s) { added.add(s); return true; }
        @Override public Mock17Stack getStackInSlot(int slot) { return slots[slot]; }
        @Override public void setInventorySlotContents(int slot, Mock17Stack s) { slots[slot] = s; }
        @Override public void markDirty() {
            dirtyCount++;
            if (throwOnMarkDirty) {
                throw new IllegalStateException("Injected markDirty failure");
            }
        }
    }

    public static final class Mock17Caps {
        public boolean isCreativeMode;
    }

    public static final class Mock17Food {
        public int level = 1;
        public float sat = 0.0f;
        public void addStats(int f, float s) { this.level = f; this.sat = s; }
    }

    public static final class Mock17WorldInfo {
        public boolean raining;
        public boolean thundering;
        public int rainTime;
        public int thunderTime;
        public boolean isRaining() { return raining; }
        public void setRaining(boolean r) { this.raining = r; }
        public void setThundering(boolean t) { this.thundering = t; }
        public void setRainTime(int t) { this.rainTime = t; }
        public void setThunderTime(int t) { this.thunderTime = t; }
    }

    public static final class Mock17World {
        public long time = 500L;
        public final Mock17WorldInfo info = new Mock17WorldInfo();
        public long getWorldTime() { return time; }
        public void setWorldTime(long t) { this.time = t; }
        public boolean isRaining() { return info.raining; }
        public Mock17WorldInfo getWorldInfo() { return info; }
    }

    public static final class Mock17Player {
        public int opLevel;
        public final Mock17Caps capabilities = new Mock17Caps();
        public final Mock17Inv inventory = new Mock17Inv();
        public final Mock17Food food = new Mock17Food();
        public final Mock17World world = new Mock17World();
        public float health = 3.0f;
        public int heldItemUpdates;
        public Mock17Stack lastSyncedCursor;
        public boolean throwOnUpdateHeldItem;
        public boolean canCommandSenderUseCommand(int lvl, String cmd) { return opLevel >= lvl; }
        public void updateHeldItem() {
            heldItemUpdates++;
            if (throwOnUpdateHeldItem) {
                throw new IllegalStateException("Injected updateHeldItem failure");
            }
            lastSyncedCursor = inventory.cursor;
        }
        public Mock17World getServerForPlayer() { return world; }
        public float getMaxHealth() { return 20.0f; }
        public void setHealth(float h) { this.health = h; }
        public Mock17Food getFoodStats() { return food; }
    }

    private static void testReflectiveLegacy17Adapter() throws Exception {
        String cCont = iname(Mock17Container.class);
        String cSlot = iname(Mock17Slot.class);
        String cStk = iname(Mock17Stack.class);
        String cPl = iname(Mock17Player.class);
        String cInv = iname(Mock17Inv.class);
        String cCaps = iname(Mock17Caps.class);
        String cFood = iname(Mock17Food.class);
        String cWorld = iname(Mock17World.class);
        String cInfo = iname(Mock17WorldInfo.class);

        SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10, Arrays.asList(
            clsEntry("net/minecraft/inventory/Container", cCont),
            clsEntry("net/minecraft/inventory/ContainerWorkbench", cCont),
            clsEntry("net/minecraft/inventory/Slot", cSlot),
            clsEntry("net/minecraft/item/ItemStack", cStk),
            clsEntry("net/minecraft/entity/EntityLivingBase", cPl),
            clsEntry("net/minecraft/entity/player/EntityPlayer", cPl),
            clsEntry("net/minecraft/entity/player/EntityPlayerMP", cPl),
            clsEntry("net/minecraft/entity/player/InventoryPlayer", cInv),
            clsEntry("net/minecraft/entity/player/PlayerCapabilities", cCaps),
            clsEntry("net/minecraft/util/FoodStats", cFood),
            clsEntry("net/minecraft/world/World", cWorld),
            clsEntry("net/minecraft/world/WorldServer", cWorld),
            clsEntry("net/minecraft/world/storage/WorldInfo", cInfo),
            fldEntry("net/minecraft/inventory/Container", "inventorySlots", "inventorySlots", "Ljava/util/List;"),
            fldEntry("net/minecraft/item/ItemStack", "stackSize", "stackSize", "I"),
            fldEntry("net/minecraft/entity/player/EntityPlayer", "inventory", "inventory", "L" + cInv + ";"),
            fldEntry("net/minecraft/entity/player/InventoryPlayer", "itemStack", "cursor", "L" + cStk + ";"),
            fldEntry("net/minecraft/entity/player/EntityPlayer", "capabilities", "capabilities", "L" + cCaps + ";"),
            fldEntry("net/minecraft/entity/player/PlayerCapabilities", "isCreativeMode", "isCreativeMode", "Z"),
            mthEntry("net/minecraft/inventory/Container", "detectAndSendChanges", "()V", "detectAndSendChanges", "()V"),
            mthEntry("net/minecraft/inventory/Slot", "getStack", "()Lnet/minecraft/item/ItemStack;", "getStack", "()L" + cStk + ";"),
            mthEntry("net/minecraft/inventory/Slot", "putStack", "(Lnet/minecraft/item/ItemStack;)V", "putStack", "(L" + cStk + ";)V"),
            mthEntry("net/minecraft/inventory/Slot", "onSlotChanged", "()V", "onSlotChanged", "()V"),
            mthEntry("net/minecraft/inventory/Slot", "getSlotStackLimit", "()I", "getSlotStackLimit", "()I"),
            mthEntry("net/minecraft/inventory/Slot", "isItemValid", "(Lnet/minecraft/item/ItemStack;)Z", "isItemValid", "(L" + cStk + ";)Z"),
            mthEntry("net/minecraft/inventory/Slot", "canTakeStack", "(Lnet/minecraft/entity/player/EntityPlayer;)Z", "canTakeStack", "(L" + cPl + ";)Z"),
            mthEntry("net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
            mthEntry("net/minecraft/item/ItemStack", "copy", "()Lnet/minecraft/item/ItemStack;", "copy", "()L" + cStk + ";"),
            mthEntry("net/minecraft/item/ItemStack", "isItemEqual", "(Lnet/minecraft/item/ItemStack;)Z", "isItemEqual", "(L" + cStk + ";)Z"),
            mthEntry("net/minecraft/item/ItemStack", "areItemStackTagsEqual", "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/item/ItemStack;)Z", "areItemStackTagsEqual", "(L" + cStk + ";L" + cStk + ";)Z"),
            mthEntry("net/minecraft/entity/player/EntityPlayerMP", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z"),
            mthEntry("net/minecraft/entity/player/EntityPlayerMP", "updateHeldItem", "()V", "updateHeldItem", "()V"),
            mthEntry("net/minecraft/entity/player/InventoryPlayer", "setItemStack", "(Lnet/minecraft/item/ItemStack;)V", "setItemStack", "(L" + cStk + ";)V"),
            mthEntry("net/minecraft/entity/player/InventoryPlayer", "addItemStackToInventory", "(Lnet/minecraft/item/ItemStack;)Z", "addItemStackToInventory", "(L" + cStk + ";)Z"),
            mthEntry("net/minecraft/entity/player/EntityPlayerMP", "getServerForPlayer", "()Lnet/minecraft/world/WorldServer;", "getServerForPlayer", "()L" + cWorld + ";"),
            mthEntry("net/minecraft/world/World", "getWorldTime", "()J", "getWorldTime", "()J"),
            mthEntry("net/minecraft/world/World", "setWorldTime", "(J)V", "setWorldTime", "(J)V"),
            mthEntry("net/minecraft/world/World", "isRaining", "()Z", "isRaining", "()Z"),
            mthEntry("net/minecraft/world/World", "getWorldInfo", "()Lnet/minecraft/world/storage/WorldInfo;", "getWorldInfo", "()L" + cInfo + ";"),
            mthEntry("net/minecraft/world/storage/WorldInfo", "isRaining", "()Z", "isRaining", "()Z"),
            mthEntry("net/minecraft/world/storage/WorldInfo", "setRaining", "(Z)V", "setRaining", "(Z)V"),
            mthEntry("net/minecraft/world/storage/WorldInfo", "setThundering", "(Z)V", "setThundering", "(Z)V"),
            mthEntry("net/minecraft/world/storage/WorldInfo", "setRainTime", "(I)V", "setRainTime", "(I)V"),
            mthEntry("net/minecraft/world/storage/WorldInfo", "setThunderTime", "(I)V", "setThunderTime", "(I)V"),
            mthEntry("net/minecraft/entity/EntityLivingBase", "getMaxHealth", "()F", "getMaxHealth", "()F"),
            mthEntry("net/minecraft/entity/EntityLivingBase", "setHealth", "(F)V", "setHealth", "(F)V"),
            mthEntry("net/minecraft/entity/player/EntityPlayer", "getFoodStats", "()Lnet/minecraft/util/FoodStats;", "getFoodStats", "()L" + cFood + ";"),
            mthEntry("net/minecraft/util/FoodStats", "addStats", "(IF)V", "addStats", "(IF)V")
        )));

        ReflectiveHandles h = ReflectiveHandles.bind(sym, VanillaJeiTransferBridgeTest.class.getClassLoader(),
            MethodHandles.publicLookup(), null);
        check(h.legacy17 && h.isMenuReady(), "1.7.10 handles ready");

        Mock17Container cont = new Mock17Container(46);
        Mock17Player pl = new Mock17Player();
        cont.inventorySlots.get(10).stack = new Mock17Stack("minecraft:oak_planks", 8, 64, 0, null);
        ItemIdentityResolver resolver = new ItemIdentityResolver() {
            @Override public long itemHash(Object s) { return Xxh64.hash(((Mock17Stack) s).id); }
            @Override public int metaId(Object s) { return ((Mock17Stack) s).dmg; }
            @Override public Object createStack(long itemHash, int count, int meta) {
                if (itemHash == ITEM_DIAMOND) {
                    return new Mock17Stack("minecraft:diamond", count, 64, meta, null);
                }
                return null;
            }
        };
        ReflectiveMenuOps mops = new ReflectiveMenuOps(h, cont, pl, resolver, 0, null);
        TransferResult res = VanillaJeiTransferBridge.executeTransfer(
            mops, VanillaMenuLayout.CRAFTING, TransferRequest.of(1, TransferMode.CRAFT_STACK, 2, 1, false),
            new RecipeSlot[] {
                RecipeSlot.exact(0, ITEM_OAK_PLANKS, 1),
                RecipeSlot.exact(1, ITEM_OAK_PLANKS, 1)
            });
        checkEq(JeiTransferStatus.OK, res.status, "1.7.10 transfer ok");
        checkEq(4, res.craftCount, "1.7.10 4 crafts");
        checkEq(4, cont.inventorySlots.get(1).stack.stackSize, "slot 1 = 4");
        checkEq(4, cont.inventorySlots.get(2).stack.stackSize, "slot 2 = 4");
        checkEq(null, cont.inventorySlots.get(10).stack, "slot 10 cleared to null in 1.7.10");
        checkEq(1, cont.detected, "detectAndSendChanges invoked");

        // 1.7.10 utility ops.
        ReflectiveUtilityOps uops = new ReflectiveUtilityOps(h, pl, cont, resolver, null);
        pl.inventory.cursor = new Mock17Stack("minecraft:dirt", 3, 64, 0, null);
        checkEq(403, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.trashCursor()).statusCode, "1.7 non-OP denied");
        pl.lastSyncedCursor = pl.inventory.cursor;
        pl.capabilities.isCreativeMode = true;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.trashCursor()).statusCode, "1.7 creative trash ok");
        checkEq(null, pl.inventory.cursor, "1.7 cursor cleared to null");
        checkEq(1, pl.heldItemUpdates, "1.7 trashCursor invoked updateHeldItem");
        checkEq(null, pl.lastSyncedCursor, "1.7 trashCursor synced null cursor");
        checkEq(403, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.setTime(0L)).statusCode, "1.7 creative setTime denied");
        pl.opLevel = 2;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.setWeather(WeatherKind.THUNDER, 300)).statusCode, "1.7 thunder");
        check(pl.world.info.raining && pl.world.info.thundering, "1.7 raining & thundering");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.feed()).statusCode, "1.7 feed");
        checkEq(20, pl.food.level, "1.7 food=20");

        // 1.7.10 JUT2 cursor and hotbar placement via ReflectiveUtilityOps.
        int lAddedBefore = pl.inventory.added.size();
        int heldBefore = pl.heldItemUpdates;
        byte[] lCurPkt = new CheatGiveRequest(0, ITEM_DIAMOND, 2, 200, CheatGiveTarget.MOUSE_PICKUP, 0).encode();
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.decodeJut2(lCurPkt, 0, 32)).statusCode,
            "1.7 reflective cursor give ok");
        checkEq(64, pl.inventory.cursor.stackSize, "1.7 cursor clamped to 64");
        checkEq(2, pl.inventory.cursor.dmg, "1.7 cursor meta preserved");
        checkEq(heldBefore + 1, pl.heldItemUpdates, "1.7 cursor give invoked updateHeldItem");
        check(pl.lastSyncedCursor == pl.inventory.cursor, "1.7 cursor synced to match server cursor");
        checkEq(lAddedBefore, pl.inventory.added.size(), "1.7 cursor did not mutate added");

        // Unbound IInventory.setInventorySlotContents fails closed on hotbar give.
        byte[] lHb0Pkt = new CheatGiveRequest(0, ITEM_DIAMOND, 0, 5, CheatGiveTarget.HOTBAR_SLOT, 0).encode();
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uops, UtilityRequest.decodeJut2(lHb0Pkt, 0, 32)).statusCode,
            "1.7 reflective hotbar without IInventory 503");
        checkEq(lAddedBefore, pl.inventory.added.size(), "1.7 unbound hotbar did not mutate added");

        String cIInv = Mock17IInventory.class.getName().replace('.', '/');
        SymbolTable sym17Set = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_7_10, Arrays.asList(
            clsEntry("net/minecraft/inventory/Container", cCont),
            clsEntry("net/minecraft/item/ItemStack", cStk),
            clsEntry("net/minecraft/entity/player/EntityPlayer", cPl),
            clsEntry("net/minecraft/entity/player/EntityPlayerMP", cPl),
            clsEntry("net/minecraft/entity/player/InventoryPlayer", cInv),
            clsEntry("net/minecraft/inventory/IInventory", cIInv),
            fldEntry("net/minecraft/entity/player/EntityPlayer", "inventory", "inventory", "L" + cInv + ";"),
            mthEntry("net/minecraft/inventory/Container", "detectAndSendChanges", "()V", "detectAndSendChanges", "()V"),
            mthEntry("net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
            mthEntry("net/minecraft/entity/player/EntityPlayerMP", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z"),
            mthEntry("net/minecraft/inventory/IInventory", "getStackInSlot", "(I)Lnet/minecraft/item/ItemStack;", "getStackInSlot", "(I)L" + cStk + ";"),
            mthEntry("net/minecraft/inventory/IInventory", "setInventorySlotContents", "(ILnet/minecraft/item/ItemStack;)V", "setInventorySlotContents", "(IL" + cStk + ";)V"),
            mthEntry("net/minecraft/inventory/IInventory", "markDirty", "()V", "markDirty", "()V")
        )));
        ReflectiveHandles h17Set = ReflectiveHandles.bind(sym17Set, VanillaJeiTransferBridgeTest.class.getClassLoader(),
            MethodHandles.publicLookup(), null);
        ReflectiveUtilityOps uops17Set = new ReflectiveUtilityOps(h17Set, pl, cont, resolver, null);
        int detectedBefore = cont.detected;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops17Set, UtilityRequest.decodeJut2(lHb0Pkt, 0, 32)).statusCode,
            "1.7 reflective hotbar 0 ok");
        checkEq(5, pl.inventory.slots[0].stackSize, "1.7 hotbar 0 set to 5");
        checkEq(detectedBefore + 1, cont.detected, "1.7 hotbar 0 called detectAndSendChanges");
        byte[] lHb8Pkt = new CheatGiveRequest(0, ITEM_DIAMOND, 4, 128, CheatGiveTarget.HOTBAR_SLOT, 8).encode();
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uops17Set, UtilityRequest.decodeJut2(lHb8Pkt, 0, 32)).statusCode,
            "1.7 reflective hotbar 8 ok");
        checkEq(64, pl.inventory.slots[8].stackSize, "1.7 hotbar 8 clamped to 64");
        checkEq(4, pl.inventory.slots[8].dmg, "1.7 hotbar 8 meta preserved");
        checkEq(2, pl.inventory.dirtyCount, "1.7 markDirty called twice");
        checkEq(detectedBefore + 2, cont.detected, "1.7 hotbar 8 called detectAndSendChanges");
        checkEq(lAddedBefore, pl.inventory.added.size(), "1.7 hotbar writes did not mutate added");
    }

    public interface Mock26Perm {
        int level();
    }

    public static final class Mock26CmdLevelPerm implements Mock26Perm {
        private final int lvl;
        public Mock26CmdLevelPerm(int lvl) { this.lvl = lvl; }
        @Override public int level() { return lvl; }
    }

    public static final class Mock26Perms {
        public static final Mock26Perm COMMANDS_MODERATOR = new Mock26CmdLevelPerm(1);
        public static final Mock26Perm COMMANDS_GAMEMASTER = new Mock26CmdLevelPerm(2);
        public static final Mock26Perm COMMANDS_ADMIN = new Mock26CmdLevelPerm(3);
        public static final Mock26Perm COMMANDS_OWNER = new Mock26CmdLevelPerm(4);
    }

    public static final class Mock26PermsEmpty {
    }

    public interface Mock26PermSet {
        boolean hasPermission(Mock26Perm perm);
    }

    public static final class Mock26LevelPermSet implements Mock26PermSet {
        public int level;
        public boolean throwOnCheck;
        public Mock26LevelPermSet(int level) { this.level = level; }
        @Override public boolean hasPermission(Mock26Perm perm) {
            if (throwOnCheck) {
                throw new IllegalStateException("Injected PermissionSet.hasPermission failure");
            }
            return perm != null && level >= perm.level();
        }
    }

    public static final class Mock26CmdSource {
        public Mock26PermSet perms;
        public Mock26CmdSource(Mock26PermSet perms) { this.perms = perms; }
        public Mock26PermSet permissions() { return perms; }
    }

    public static final class Mock26Player {
        public Mock26PermSet perms;
        public boolean throwOnPermissions;
        public boolean creative;
        public final MockModInv inv = new MockModInv();
        public final MockModLevel level = new MockModLevel();
        public Mock26PermSet permissions() {
            if (throwOnPermissions) {
                throw new IllegalStateException("Injected Player.permissions failure");
            }
            return perms;
        }
        public boolean isCreative() { return creative; }
        public MockModInv getInventory() { return inv; }
        public MockModLevel serverLevel() { return level; }
    }

    public static final class Mock26CmdSourceOnlyPlayer {
        public Mock26CmdSource source;
        public boolean creative;
        public final MockModInv inv = new MockModInv();
        public Mock26CmdSource createCommandSourceStack() { return source; }
        public boolean isCreative() { return creative; }
        public MockModInv getInventory() { return inv; }
    }

    public interface Mock26ItemInstance {
        default int maxStack() { return 16; }
    }

    public static final class Mock26Stack implements Mock26ItemInstance {
        public final int count;
        public final int cap;
        public Mock26Stack(int count, int cap) { this.count = count; this.cap = cap; }
        @Override public int maxStack() { return cap; }
    }

    public static final class Mock26InvStack implements Mock26ContainerStack {
        public final Mock26Stack[] slots = new Mock26Stack[36];
        public int changedCount;
        @Override public Mock26Stack getItem(int slot) { return slots[slot]; }
        public void setItem(int slot, Mock26Stack s) { slots[slot] = s; }
        @Override public void setChanged() { changedCount++; }
    }

    public interface Mock26ContainerStack {
        Mock26Stack getItem(int slot);
        void setChanged();
    }

    public static final class Mock26PlayerInst {
        public Mock26PermSet perms;
        public final Mock26InvStack inv = new Mock26InvStack();
        public Mock26PermSet permissions() { return perms; }
        public Mock26InvStack getInventory() { return inv; }
    }

    private static List<MvEntry> modernHotbarBaseEntries(
        boolean includeMaxStack,
        boolean includeGetItem,
        boolean useContainerGetItem,
        boolean includeSetChanged,
        boolean includeMenu
    ) {
        String cMenu = iname(MockModMenu.class);
        String cStk = iname(MockModStack.class);
        String cPl = iname(MockModPlayer.class);
        String cInv = iname(MockModInv.class);
        String cCont = iname(MockModContainer.class);
        List<MvEntry> entries = new ArrayList<MvEntry>();
        entries.add(clsEntry("net/minecraft/world/item/ItemStack", cStk));
        entries.add(clsEntry("net/minecraft/world/entity/Entity", cPl));
        entries.add(clsEntry("net/minecraft/world/entity/player/Player", cPl));
        entries.add(clsEntry("net/minecraft/world/entity/player/Inventory", cInv));
        entries.add(mthEntry("net/minecraft/world/entity/Entity", "hasPermissions", "(I)Z", "hasPermissions", "(I)Z"));
        entries.add(mthEntry("net/minecraft/world/entity/player/Player", "getInventory",
            "()Lnet/minecraft/world/entity/player/Inventory;", "getInventory", "()L" + cInv + ";"));
        entries.add(mthEntry("net/minecraft/world/entity/player/Inventory", "add",
            "(Lnet/minecraft/world/item/ItemStack;)Z", "add", "(L" + cStk + ";)Z"));
        entries.add(mthEntry("net/minecraft/world/entity/player/Inventory", "setItem",
            "(ILnet/minecraft/world/item/ItemStack;)V", "setItem", "(IL" + cStk + ";)V"));
        if (includeMaxStack) {
            entries.add(mthEntry("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"));
        }
        if (includeSetChanged || useContainerGetItem) {
            entries.add(clsEntry("net/minecraft/world/Container", cCont));
        }
        if (includeGetItem) {
            String owner = useContainerGetItem ? "net/minecraft/world/Container" : "net/minecraft/world/entity/player/Inventory";
            entries.add(mthEntry(owner, "getItem", "(I)Lnet/minecraft/world/item/ItemStack;", "getItem", "(I)L" + cStk + ";"));
        }
        if (includeSetChanged) {
            entries.add(mthEntry("net/minecraft/world/Container", "setChanged", "()V", "setChanged", "()V"));
        }
        if (includeMenu) {
            entries.add(clsEntry("net/minecraft/world/inventory/AbstractContainerMenu", cMenu));
            entries.add(mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "setCarried",
                "(Lnet/minecraft/world/item/ItemStack;)V", "setCarried", "(L" + cStk + ";)V"));
            entries.add(mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges",
                "()V", "broadcastChanges", "()V"));
        }
        return entries;
    }

    private static List<MvEntry> legacy17Entries(
        boolean includeMaxStack,
        boolean includeUpdateHeld,
        boolean includeCursorField,
        boolean includeCursorGetter,
        boolean includeGetSlot,
        boolean includeMarkDirty
    ) {
        String cCont = iname(Mock17Container.class);
        String cStk = iname(Mock17Stack.class);
        String cPl = iname(Mock17Player.class);
        String cInv = iname(Mock17Inv.class);
        String cIInv = iname(Mock17IInventory.class);
        List<MvEntry> entries = new ArrayList<MvEntry>();
        entries.add(clsEntry("net/minecraft/inventory/Container", cCont));
        entries.add(clsEntry("net/minecraft/item/ItemStack", cStk));
        entries.add(clsEntry("net/minecraft/entity/player/EntityPlayer", cPl));
        entries.add(clsEntry("net/minecraft/entity/player/EntityPlayerMP", cPl));
        entries.add(clsEntry("net/minecraft/entity/player/InventoryPlayer", cInv));
        entries.add(clsEntry("net/minecraft/inventory/IInventory", cIInv));
        entries.add(fldEntry("net/minecraft/entity/player/EntityPlayer", "inventory", "inventory", "L" + cInv + ";"));
        if (includeCursorField) {
            entries.add(fldEntry("net/minecraft/entity/player/InventoryPlayer", "itemStack", "cursor", "L" + cStk + ";"));
        }
        if (includeCursorGetter) {
            entries.add(mthEntry("net/minecraft/entity/player/InventoryPlayer", "getItemStack",
                "()Lnet/minecraft/item/ItemStack;", "getItemStack", "()L" + cStk + ";"));
        }
        entries.add(mthEntry("net/minecraft/inventory/Container", "detectAndSendChanges",
            "()V", "detectAndSendChanges", "()V"));
        entries.add(mthEntry("net/minecraft/entity/player/EntityPlayerMP", "canCommandSenderUseCommand",
            "(ILjava/lang/String;)Z", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z"));
        entries.add(mthEntry("net/minecraft/entity/player/InventoryPlayer", "addItemStackToInventory",
            "(Lnet/minecraft/item/ItemStack;)Z", "addItemStackToInventory", "(L" + cStk + ";)Z"));
        entries.add(mthEntry("net/minecraft/entity/player/InventoryPlayer", "setItemStack",
            "(Lnet/minecraft/item/ItemStack;)V", "setItemStack", "(L" + cStk + ";)V"));
        entries.add(mthEntry("net/minecraft/inventory/IInventory", "setInventorySlotContents",
            "(ILnet/minecraft/item/ItemStack;)V", "setInventorySlotContents", "(IL" + cStk + ";)V"));
        if (includeMaxStack) {
            entries.add(mthEntry("net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"));
        }
        if (includeUpdateHeld) {
            entries.add(mthEntry("net/minecraft/entity/player/EntityPlayerMP", "updateHeldItem",
                "()V", "updateHeldItem", "()V"));
        }
        if (includeGetSlot) {
            entries.add(mthEntry("net/minecraft/inventory/IInventory", "getStackInSlot",
                "(I)Lnet/minecraft/item/ItemStack;", "getStackInSlot", "(I)L" + cStk + ";"));
        }
        if (includeMarkDirty) {
            entries.add(mthEntry("net/minecraft/inventory/IInventory", "markDirty", "()V", "markDirty", "()V"));
        }
        return entries;
    }

    private static void testReflectiveJut2HardeningAnd26Permissions() throws Exception {
        ClassLoader cl = VanillaJeiTransferBridgeTest.class.getClassLoader();
        MethodHandles.Lookup lkp = MethodHandles.publicLookup();
        HostDiagRing diag = new HostDiagRing();

        // 1. Modern reflective: non-item kinds fail closed (503, zero resolver calls, zero writes) on all 3 targets.
        final int[] modCreateCalls = new int[1];
        final int[] modPearlCap = new int[] { 16 };
        final boolean[] modThrowCap = new boolean[1];
        ItemIdentityResolver modRes = new ItemIdentityResolver() {
            @Override public long itemHash(Object s) { return Xxh64.hash(((MockModStack) s).id); }
            @Override public int metaId(Object s) { return 0; }
            @Override public Object createStack(long h, int count, int meta) {
                modCreateCalls[0]++;
                if (h == ITEM_PEARL) {
                    MockModStack st = new MockModStack("minecraft:ender_pearl", count, modPearlCap[0], "");
                    st.throwOnGetMaxStack = modThrowCap[0];
                    return st;
                }
                return null;
            }
        };
        ReflectiveHandles hModFull = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
                modernHotbarBaseEntries(true, true, false, true, true))), cl, lkp, diag);
        MockModPlayer mp = new MockModPlayer();
        mp.permLevel = 2;
        MockModMenu mm = new MockModMenu(46);
        ReflectiveUtilityOps uMod = new ReflectiveUtilityOps(hModFull, mp, mm, modRes, diag);

        int[] nonItemKinds = new int[] {
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BLOCK,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_FLUID,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_CHEMICAL,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ENERGY,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_ENTITY,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_BIOME,
            VanillaJeiTransferBridge.UTILITY_GIVE_KIND_MAX
        };
        for (int k : nonItemKinds) {
            checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
                UtilityRequest.giveItem(k, ITEM_PEARL, 1, 0, CheatGiveTarget.INVENTORY, -1)).statusCode,
                "modern inv rejects kind " + k);
            checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
                UtilityRequest.giveItem(k, ITEM_PEARL, 1, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
                "modern cursor rejects kind " + k);
            checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
                UtilityRequest.giveItem(k, ITEM_PEARL, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
                "modern hotbar rejects kind " + k);
        }
        checkEq(0, modCreateCalls[0], "modern non-item never calls createStack");
        checkEq(0, mp.inv.added.size(), "modern non-item zero inv adds");
        check(mm.carried.isEmpty(), "modern non-item cursor untouched");
        check(mp.inv.slots[0] == null, "modern non-item hotbar untouched");
        checkEq(0, mp.inv.changedCount, "modern non-item zero setChanged");
        checkEq(0, mm.broadcasts, "modern non-item zero broadcasts");

        // 2. Modern reflective: missing setChanged / getItem fail closed; throwing setChanged restores old slot.
        ReflectiveHandles hModNoChanged = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
                modernHotbarBaseEntries(true, true, false, false, true))), cl, lkp, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(hModNoChanged, mp, mm, modRes, diag),
            UtilityRequest.giveItem(0, ITEM_PEARL, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "modern hotbar without Container.setChanged 503");
        check(mp.inv.slots[0] == null, "modern missing setChanged leaves slot untouched");

        ReflectiveHandles hModNoGet = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
                modernHotbarBaseEntries(true, false, false, true, true))), cl, lkp, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(hModNoGet, mp, mm, modRes, diag),
            UtilityRequest.giveItem(0, ITEM_PEARL, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "modern hotbar without getItem 503");
        check(mp.inv.slots[0] == null, "modern missing getItem leaves slot untouched");

        // Container.getItem fallback when Inventory.getItem is omitted succeeds.
        ReflectiveHandles hModContGet = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
                modernHotbarBaseEntries(true, true, true, true, true))), cl, lkp, diag);
        checkEq(200, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(hModContGet, mp, mm, modRes, diag),
            UtilityRequest.giveItem(0, ITEM_PEARL, 3, 0, CheatGiveTarget.HOTBAR_SLOT, 1)).statusCode,
            "modern hotbar with Container.getItem fallback 200");
        checkEq(3, mp.inv.slots[1].count, "modern Container.getItem fallback wrote slot 1");

        // Throwing setChanged restores empty slot to null and occupied slot to prior stack.
        mp.inv.throwOnSetChanged = true;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 2, 0, CheatGiveTarget.HOTBAR_SLOT, 2)).statusCode,
            "modern hotbar throwing setChanged on empty slot 503");
        check(mp.inv.slots[2] == null, "modern empty slot restored after setChanged throw");
        MockModStack priorDirt = new MockModStack("minecraft:dirt", 9, 64, "");
        mp.inv.slots[2] = priorDirt;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 2, 0, CheatGiveTarget.HOTBAR_SLOT, 2)).statusCode,
            "modern hotbar throwing setChanged on occupied slot 503");
        check(mp.inv.slots[2] == priorDirt, "modern occupied slot restored after setChanged throw");
        mp.inv.throwOnSetChanged = false;

        // 3. Modern reflective: occupied cursor and occupied hotbar replace without merging or returning old stack.
        int addedBeforeReplace = mp.inv.added.size();
        mm.carried = new MockModStack("minecraft:dirt", 4, 64, "");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 5, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "modern occupied cursor replaced");
        checkEq("minecraft:ender_pearl", mm.carried.id, "modern occupied cursor new item");
        checkEq(5, mm.carried.count, "modern occupied cursor exact count");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 6, 0, CheatGiveTarget.HOTBAR_SLOT, 2)).statusCode,
            "modern occupied hotbar replaced");
        checkEq("minecraft:ender_pearl", mp.inv.slots[2].id, "modern occupied hotbar new item");
        checkEq(6, mp.inv.slots[2].count, "modern occupied hotbar exact count");
        checkEq(addedBeforeReplace, mp.inv.added.size(), "modern occupied replacement did not return old stack");

        // 4. Modern reflective: missing, throwing, and non-positive getMaxStackSize fail closed for multi-item grants.
        ReflectiveHandles hModNoMax = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1,
                modernHotbarBaseEntries(false, true, false, true, true))), cl, lkp, diag);
        MockModPlayer mpNoMax = new MockModPlayer();
        mpNoMax.permLevel = 2;
        MockModMenu mmNoMax = new MockModMenu(46);
        ReflectiveUtilityOps uModNoMax = new ReflectiveUtilityOps(hModNoMax, mpNoMax, mmNoMax, modRes, diag);
        int createsBeforeNoMax = modCreateCalls[0];
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uModNoMax,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "modern missing maxStack rejects multi-item hotbar 503");
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uModNoMax,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "modern missing maxStack rejects multi-item cursor 503");
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uModNoMax,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.INVENTORY, -1)).statusCode,
            "modern missing maxStack rejects multi-item inv 503");
        checkEq(createsBeforeNoMax, modCreateCalls[0], "modern missing maxStack fails before createStack");
        check(mpNoMax.inv.slots[0] == null && mmNoMax.carried.isEmpty() && mpNoMax.inv.added.isEmpty(),
            "modern missing maxStack zero mutations");
        checkEq(0, mpNoMax.inv.changedCount, "modern missing maxStack zero setChanged");
        checkEq(0, mmNoMax.broadcasts, "modern missing maxStack zero broadcasts");

        // Single-item grant succeeds even when getMaxStackSize is unbound.
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uModNoMax,
            UtilityRequest.giveItem(0, ITEM_PEARL, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "modern missing maxStack allows count 1 hotbar");
        checkEq(1, mpNoMax.inv.slots[0].count, "modern count 1 hotbar");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uModNoMax,
            UtilityRequest.giveItem(0, ITEM_PEARL, 1, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "modern missing maxStack allows count 1 cursor");
        checkEq(1, mmNoMax.carried.count, "modern count 1 cursor");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uModNoMax,
            UtilityRequest.giveItem(0, ITEM_PEARL, 1, 0, CheatGiveTarget.INVENTORY, -1)).statusCode,
            "modern missing maxStack allows count 1 inv");

        // Throwing getMaxStackSize and non-positive maxStack (0, -3) fail closed without mutation.
        mpNoMax.inv.slots[3] = null;
        modThrowCap[0] = true;
        int chBeforeThrow = mp.inv.changedCount;
        int bcBeforeThrow = mm.broadcasts;
        int addBeforeThrow = mp.inv.added.size();
        MockModStack curBeforeThrow = mm.carried;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 3)).statusCode,
            "modern throwing maxStack hotbar 503");
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "modern throwing maxStack cursor 503");
        checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.INVENTORY, -1)).statusCode,
            "modern throwing maxStack inv 503");
        check(mp.inv.slots[3] == null && mm.carried == curBeforeThrow && mp.inv.added.size() == addBeforeThrow,
            "modern throwing maxStack zero mutations");
        checkEq(chBeforeThrow, mp.inv.changedCount, "modern throwing maxStack zero setChanged");
        checkEq(bcBeforeThrow, mm.broadcasts, "modern throwing maxStack zero broadcasts");
        modThrowCap[0] = false;

        for (int badCap : new int[] { 0, -3 }) {
            modPearlCap[0] = badCap;
            checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
                UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 3)).statusCode,
                "modern cap " + badCap + " hotbar 503");
            checkEq(503, VanillaJeiTransferBridge.executeUtility(uMod,
                UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
                "modern cap " + badCap + " cursor 503");
            check(mp.inv.slots[3] == null && mm.carried == curBeforeThrow, "modern bad cap zero mutations");
        }
        modPearlCap[0] = 1;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uMod,
            UtilityRequest.giveItem(0, ITEM_PEARL, 5, 0, CheatGiveTarget.HOTBAR_SLOT, 3)).statusCode,
            "modern cap 1 clamped 200");
        checkEq(1, mp.inv.slots[3].count, "modern cap 1 clamped to 1");
        modPearlCap[0] = 16;

        // 5. Legacy 1.7.10 reflective: non-item kinds, cursor sync requirements/rollback, markDirty requirements/rollback, maxStack.
        final int[] lCreateCalls = new int[1];
        final int[] lCap = new int[] { 16 };
        final boolean[] lThrowCap = new boolean[1];
        ItemIdentityResolver lRes = new ItemIdentityResolver() {
            @Override public long itemHash(Object s) { return Xxh64.hash(((Mock17Stack) s).id); }
            @Override public int metaId(Object s) { return ((Mock17Stack) s).dmg; }
            @Override public Object createStack(long h, int count, int meta) {
                lCreateCalls[0]++;
                if (h == ITEM_DIAMOND) {
                    Mock17Stack st = new Mock17Stack("minecraft:diamond", count, lCap[0], meta, null);
                    st.throwOnGetMaxStack = lThrowCap[0];
                    return st;
                }
                return null;
            }
        };
        ReflectiveHandles h17Full = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10,
                legacy17Entries(true, true, true, false, true, true))), cl, lkp, diag);
        Mock17Player lp = new Mock17Player();
        lp.opLevel = 2;
        Mock17Container lc = new Mock17Container(46);
        ReflectiveUtilityOps u17 = new ReflectiveUtilityOps(h17Full, lp, lc, lRes, diag);

        for (int k : nonItemKinds) {
            checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
                UtilityRequest.giveItem(k, ITEM_DIAMOND, 1, 0, CheatGiveTarget.INVENTORY, -1)).statusCode,
                "1.7 inv rejects kind " + k);
            checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
                UtilityRequest.giveItem(k, ITEM_DIAMOND, 1, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
                "1.7 cursor rejects kind " + k);
            checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
                UtilityRequest.giveItem(k, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
                "1.7 hotbar rejects kind " + k);
        }
        checkEq(0, lCreateCalls[0], "1.7 non-item never calls createStack");
        check(lp.inventory.cursor == null && lp.inventory.slots[0] == null && lp.inventory.added.isEmpty(),
            "1.7 non-item zero mutations");

        // Missing updateHeldItem fails closed before writing cursor.
        Mock17Stack prevCursor = new Mock17Stack("minecraft:dirt", 3, 64, 0, null);
        lp.inventory.cursor = prevCursor;
        ReflectiveHandles h17NoSync = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10,
                legacy17Entries(true, false, true, false, true, true))), cl, lkp, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(h17NoSync, lp, lc, lRes, diag),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "1.7 cursor without updateHeldItem 503");
        check(lp.inventory.cursor == prevCursor, "1.7 missing updateHeldItem leaves cursor untouched");
        checkEq(0, lp.heldItemUpdates, "1.7 missing updateHeldItem zero sync calls");

        // Throwing updateHeldItem restores previous cursor (both via itemStack field and getItemStack method).
        lp.throwOnUpdateHeldItem = true;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 4, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "1.7 cursor throwing updateHeldItem 503 (field)");
        check(lp.inventory.cursor == prevCursor, "1.7 cursor restored via itemStack field");
        ReflectiveHandles h17Getter = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10,
                legacy17Entries(true, true, false, true, true, true))), cl, lkp, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(h17Getter, lp, lc, lRes, diag),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 4, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "1.7 cursor throwing updateHeldItem 503 (getter)");
        check(lp.inventory.cursor == prevCursor, "1.7 cursor restored via getItemStack getter");
        lp.throwOnUpdateHeldItem = false;

        // Successful 1.7.10 cursor grant with null menu still invokes updateHeldItem and replaces occupied cursor.
        int lHeldBefore = lp.heldItemUpdates;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(h17Full, lp, null, lRes, diag),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 20, 1, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "1.7 cursor with null menu ok");
        checkEq(16, lp.inventory.cursor.stackSize, "1.7 cursor clamped to 16");
        checkEq(lHeldBefore + 1, lp.heldItemUpdates, "1.7 cursor invoked updateHeldItem");
        check(lp.lastSyncedCursor == lp.inventory.cursor, "1.7 cursor packet stack matches server");
        checkEq(0, lp.inventory.added.size(), "1.7 occupied cursor replacement did not return old stack");

        // 1.7.10 hotbar missing markDirty / getStackInSlot fail closed; throwing markDirty restores old slot.
        ReflectiveHandles h17NoDirty = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10,
                legacy17Entries(true, true, true, false, true, false))), cl, lkp, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(h17NoDirty, lp, lc, lRes, diag),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "1.7 hotbar without markDirty 503");
        check(lp.inventory.slots[0] == null, "1.7 missing markDirty leaves slot untouched");

        ReflectiveHandles h17NoGetSlot = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10,
                legacy17Entries(true, true, true, false, false, true))), cl, lkp, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(
            new ReflectiveUtilityOps(h17NoGetSlot, lp, lc, lRes, diag),
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "1.7 hotbar without getStackInSlot 503");
        check(lp.inventory.slots[0] == null, "1.7 missing getStackInSlot leaves slot untouched");

        lp.inventory.throwOnMarkDirty = true;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 2, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "1.7 hotbar throwing markDirty on empty slot 503");
        check(lp.inventory.slots[0] == null, "1.7 empty slot restored after markDirty throw");
        Mock17Stack prior17 = new Mock17Stack("minecraft:dirt", 7, 64, 0, null);
        lp.inventory.slots[0] = prior17;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 2, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "1.7 hotbar throwing markDirty on occupied slot 503");
        check(lp.inventory.slots[0] == prior17, "1.7 occupied slot restored after markDirty throw");
        lp.inventory.throwOnMarkDirty = false;

        // 1.7.10 occupied hotbar replacement.
        checkEq(200, VanillaJeiTransferBridge.executeUtility(u17,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 5, 0, CheatGiveTarget.HOTBAR_SLOT, 0)).statusCode,
            "1.7 occupied hotbar replaced");
        checkEq("minecraft:diamond", lp.inventory.slots[0].id, "1.7 occupied hotbar new item");
        checkEq(5, lp.inventory.slots[0].stackSize, "1.7 occupied hotbar count");
        checkEq(0, lp.inventory.added.size(), "1.7 occupied hotbar replacement did not return old stack");

        // 1.7.10 missing / throwing / zero maxStack.
        ReflectiveHandles h17NoMax = ReflectiveHandles.bind(
            SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_7_10,
                legacy17Entries(false, true, true, false, true, true))), cl, lkp, diag);
        ReflectiveUtilityOps u17NoMax = new ReflectiveUtilityOps(h17NoMax, lp, lc, lRes, diag);
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17NoMax,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 5)).statusCode,
            "1.7 missing maxStack rejects multi-item hotbar");
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17NoMax,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 20, 0, CheatGiveTarget.MOUSE_PICKUP, -1)).statusCode,
            "1.7 missing maxStack rejects multi-item cursor");
        check(lp.inventory.slots[5] == null, "1.7 missing maxStack hotbar untouched");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(u17NoMax,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 1, 0, CheatGiveTarget.HOTBAR_SLOT, 5)).statusCode,
            "1.7 missing maxStack allows count 1");
        lThrowCap[0] = true;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 6)).statusCode,
            "1.7 throwing maxStack rejects multi-item hotbar");
        check(lp.inventory.slots[6] == null, "1.7 throwing maxStack untouched");
        lThrowCap[0] = false;
        lCap[0] = 0;
        checkEq(503, VanillaJeiTransferBridge.executeUtility(u17,
            UtilityRequest.giveItem(0, ITEM_DIAMOND, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 6)).statusCode,
            "1.7 zero maxStack rejects multi-item hotbar");
        lCap[0] = 16;

        // 6. Minecraft 26.1.2 PermissionSet authorization (no integer hasPermissions/hasPermission methods).
        String cMenu = iname(MockModMenu.class);
        String cStk = iname(MockModStack.class);
        String cInv = iname(MockModInv.class);
        String cCont = iname(MockModContainer.class);
        String cLvl = iname(MockModLevel.class);
        String cPl26 = iname(Mock26Player.class);
        String cPerm = iname(Mock26Perm.class);
        String cPermSet = iname(Mock26PermSet.class);
        String cPerms = iname(Mock26Perms.class);

        SymbolTable sym26 = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_26_1_2, Arrays.asList(
            clsEntry("net/minecraft/world/inventory/AbstractContainerMenu", cMenu),
            clsEntry("net/minecraft/world/item/ItemStack", cStk),
            clsEntry("net/minecraft/world/entity/player/Player", cPl26),
            clsEntry("net/minecraft/server/level/ServerPlayer", cPl26),
            clsEntry("net/minecraft/world/entity/player/Inventory", cInv),
            clsEntry("net/minecraft/world/Container", cCont),
            clsEntry("net/minecraft/world/level/Level", cLvl),
            clsEntry("net/minecraft/server/level/ServerLevel", cLvl),
            clsEntry("net/minecraft/server/permissions/Permission", cPerm),
            clsEntry("net/minecraft/server/permissions/PermissionSet", cPermSet),
            clsEntry("net/minecraft/server/permissions/Permissions", cPerms),
            fldEntry("net/minecraft/server/permissions/Permissions", "COMMANDS_MODERATOR", "COMMANDS_MODERATOR", "L" + cPerm + ";"),
            fldEntry("net/minecraft/server/permissions/Permissions", "COMMANDS_GAMEMASTER", "COMMANDS_GAMEMASTER", "L" + cPerm + ";"),
            fldEntry("net/minecraft/server/permissions/Permissions", "COMMANDS_ADMIN", "COMMANDS_ADMIN", "L" + cPerm + ";"),
            fldEntry("net/minecraft/server/permissions/Permissions", "COMMANDS_OWNER", "COMMANDS_OWNER", "L" + cPerm + ";"),
            mthEntry("net/minecraft/world/entity/player/Player", "permissions",
                "()Lnet/minecraft/server/permissions/PermissionSet;", "permissions", "()L" + cPermSet + ";"),
            mthEntry("net/minecraft/server/permissions/PermissionSet", "hasPermission",
                "(Lnet/minecraft/server/permissions/Permission;)Z", "hasPermission", "(L" + cPerm + ";)Z"),
            mthEntry("net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z"),
            mthEntry("net/minecraft/world/entity/player/Player", "getInventory",
                "()Lnet/minecraft/world/entity/player/Inventory;", "getInventory", "()L" + cInv + ";"),
            mthEntry("net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges",
                "()V", "broadcastChanges", "()V"),
            mthEntry("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "getItem",
                "(I)Lnet/minecraft/world/item/ItemStack;", "getItem", "(I)L" + cStk + ";"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "setItem",
                "(ILnet/minecraft/world/item/ItemStack;)V", "setItem", "(IL" + cStk + ";)V"),
            mthEntry("net/minecraft/world/Container", "setChanged", "()V", "setChanged", "()V"),
            mthEntry("net/minecraft/server/level/ServerPlayer", "serverLevel",
                "()Lnet/minecraft/server/level/ServerLevel;", "serverLevel", "()L" + cLvl + ";"),
            mthEntry("net/minecraft/world/level/Level", "getDayTime", "()J", "getDayTime", "()J"),
            mthEntry("net/minecraft/server/level/ServerLevel", "setDayTime", "(J)V", "setDayTime", "(J)V")
        )));
        ReflectiveHandles h26 = ReflectiveHandles.bind(sym26, cl, lkp, diag);
        Mock26Player p26 = new Mock26Player();
        Mock26LevelPermSet ps26 = new Mock26LevelPermSet(0);
        p26.perms = ps26;
        MockModMenu m26 = new MockModMenu(46);
        ReflectiveUtilityOps u26 = new ReflectiveUtilityOps(h26, p26, m26, modRes, diag);

        // Survival non-operator (level 0 and level 1): denied 403.
        UtilityRequest hb26 = UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 0);
        check(!u26.hasPermission(2), "26.1.2 level 0 denies hasPermission(2)");
        check(!u26.hasPermission(1), "26.1.2 level 0 denies hasPermission(1)");
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 survival level 0 hotbar 403");
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, UtilityRequest.setTime(6000L)).statusCode,
            "26.1.2 survival level 0 setTime 403");
        check(p26.inv.slots[0] == null, "26.1.2 denied hotbar untouched");

        ps26.level = 1;
        check(u26.hasPermission(1), "26.1.2 level 1 allows hasPermission(1)");
        check(!u26.hasPermission(2), "26.1.2 level 1 denies hasPermission(2)");
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 survival level 1 hotbar 403");

        // Creative non-operator allowed for hotbar give, denied for setTime.
        p26.creative = true;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 creative non-OP hotbar 200");
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, UtilityRequest.setTime(6000L)).statusCode,
            "26.1.2 creative non-OP setTime 403");
        p26.creative = false;
        p26.inv.slots[0] = null;

        // Survival level-2 operator (COMMANDS_GAMEMASTER): authorized for hotbar give and setTime.
        ps26.level = 2;
        check(u26.hasPermission(2), "26.1.2 level 2 allows hasPermission(2)");
        check(!u26.hasPermission(3), "26.1.2 level 2 denies hasPermission(3)");
        int ch26 = p26.inv.changedCount;
        int bc26 = m26.broadcasts;
        checkEq(200, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 survival OP level 2 hotbar 200");
        checkEq(16, p26.inv.slots[0].count, "26.1.2 hotbar clamped to 16");
        checkEq(ch26 + 1, p26.inv.changedCount, "26.1.2 hotbar incremented setChanged");
        checkEq(bc26 + 1, m26.broadcasts, "26.1.2 hotbar incremented broadcastChanges");
        checkEq(200, VanillaJeiTransferBridge.executeUtility(u26, UtilityRequest.setTime(6000L)).statusCode,
            "26.1.2 survival OP level 2 setTime 200");

        // Level 3/4 and out-of-range levels.
        ps26.level = 4;
        check(u26.hasPermission(3) && u26.hasPermission(4), "26.1.2 level 4 allows 3 and 4");
        check(!u26.hasPermission(5) && !u26.hasPermission(0) && !u26.hasPermission(-1),
            "26.1.2 out-of-range permission levels fail closed");

        // Null PermissionSet, throwing permissions(), throwing hasPermission() all fail closed.
        ps26.throwOnCheck = true;
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 throwing hasPermission 403");
        ps26.throwOnCheck = false;
        p26.perms = null;
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 null permissions 403");
        p26.throwOnPermissions = true;
        checkEq(403, VanillaJeiTransferBridge.executeUtility(u26, hb26).statusCode, "26.1.2 throwing permissions() 403");
        p26.throwOnPermissions = false;
        p26.perms = ps26;

        // Missing COMMANDS_GAMEMASTER fails closed.
        SymbolTable sym26NoGm = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_26_1_2, Arrays.asList(
            clsEntry("net/minecraft/world/entity/player/Player", cPl26),
            clsEntry("net/minecraft/server/level/ServerPlayer", cPl26),
            clsEntry("net/minecraft/server/permissions/Permission", cPerm),
            clsEntry("net/minecraft/server/permissions/PermissionSet", cPermSet),
            clsEntry("net/minecraft/server/permissions/Permissions", iname(Mock26PermsEmpty.class)),
            mthEntry("net/minecraft/world/entity/player/Player", "permissions",
                "()Lnet/minecraft/server/permissions/PermissionSet;", "permissions", "()L" + cPermSet + ";"),
            mthEntry("net/minecraft/server/permissions/PermissionSet", "hasPermission",
                "(Lnet/minecraft/server/permissions/Permission;)Z", "hasPermission", "(L" + cPerm + ";)Z")
        )));
        check(!new ReflectiveUtilityOps(ReflectiveHandles.bind(sym26NoGm, cl, lkp, diag), p26, m26, modRes, diag).hasPermission(2),
            "26.1.2 missing COMMANDS_GAMEMASTER fails closed");

        // CommandSourceStack.permissions() fallback when Player.permissions() is absent.
        String cPlSrc = iname(Mock26CmdSourceOnlyPlayer.class);
        String cSrc = iname(Mock26CmdSource.class);
        SymbolTable sym26Src = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_26_1_2, Arrays.asList(
            clsEntry("net/minecraft/world/entity/player/Player", cPlSrc),
            clsEntry("net/minecraft/server/level/ServerPlayer", cPlSrc),
            clsEntry("net/minecraft/commands/CommandSourceStack", cSrc),
            clsEntry("net/minecraft/server/permissions/Permission", cPerm),
            clsEntry("net/minecraft/server/permissions/PermissionSet", cPermSet),
            clsEntry("net/minecraft/server/permissions/Permissions", cPerms),
            fldEntry("net/minecraft/server/permissions/Permissions", "COMMANDS_GAMEMASTER", "COMMANDS_GAMEMASTER", "L" + cPerm + ";"),
            mthEntry("net/minecraft/server/level/ServerPlayer", "createCommandSourceStack",
                "()Lnet/minecraft/commands/CommandSourceStack;", "createCommandSourceStack", "()L" + cSrc + ";"),
            mthEntry("net/minecraft/commands/CommandSourceStack", "permissions",
                "()Lnet/minecraft/server/permissions/PermissionSet;", "permissions", "()L" + cPermSet + ";"),
            mthEntry("net/minecraft/server/permissions/PermissionSet", "hasPermission",
                "(Lnet/minecraft/server/permissions/Permission;)Z", "hasPermission", "(L" + cPerm + ";)Z")
        )));
        Mock26CmdSourceOnlyPlayer pSrc = new Mock26CmdSourceOnlyPlayer();
        ReflectiveHandles h26Src = ReflectiveHandles.bind(sym26Src, cl, lkp, diag);
        pSrc.source = new Mock26CmdSource(new Mock26LevelPermSet(1));
        check(!new ReflectiveUtilityOps(h26Src, pSrc, m26, modRes, diag).hasPermission(2),
            "26.1.2 CommandSourceStack level 1 denied");
        pSrc.source = new Mock26CmdSource(new Mock26LevelPermSet(2));
        check(new ReflectiveUtilityOps(h26Src, pSrc, m26, modRes, diag).hasPermission(2),
            "26.1.2 CommandSourceStack level 2 allowed");

        // 26.1.2 ItemInstance.getMaxStackSize fallback (when ItemStack lacks getMaxStackSize directly).
        String cStkInst = iname(Mock26Stack.class);
        String cInst = iname(Mock26ItemInstance.class);
        String cInvInst = iname(Mock26InvStack.class);
        String cContInst = iname(Mock26ContainerStack.class);
        String cPlInst = iname(Mock26PlayerInst.class);
        SymbolTable sym26Inst = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_26_1_2, Arrays.asList(
            clsEntry("net/minecraft/world/item/ItemStack", cStkInst),
            clsEntry("net/minecraft/world/item/ItemInstance", cInst),
            clsEntry("net/minecraft/world/entity/player/Inventory", cInvInst),
            clsEntry("net/minecraft/world/Container", cContInst),
            clsEntry("net/minecraft/world/entity/player/Player", cPlInst),
            clsEntry("net/minecraft/server/level/ServerPlayer", cPlInst),
            clsEntry("net/minecraft/server/permissions/Permission", cPerm),
            clsEntry("net/minecraft/server/permissions/PermissionSet", cPermSet),
            clsEntry("net/minecraft/server/permissions/Permissions", cPerms),
            fldEntry("net/minecraft/server/permissions/Permissions", "COMMANDS_GAMEMASTER", "COMMANDS_GAMEMASTER", "L" + cPerm + ";"),
            mthEntry("net/minecraft/world/entity/player/Player", "permissions",
                "()Lnet/minecraft/server/permissions/PermissionSet;", "permissions", "()L" + cPermSet + ";"),
            mthEntry("net/minecraft/server/permissions/PermissionSet", "hasPermission",
                "(Lnet/minecraft/server/permissions/Permission;)Z", "hasPermission", "(L" + cPerm + ";)Z"),
            mthEntry("net/minecraft/world/entity/player/Player", "getInventory",
                "()Lnet/minecraft/world/entity/player/Inventory;", "getInventory", "()L" + cInvInst + ";"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "getItem",
                "(I)Lnet/minecraft/world/item/ItemStack;", "getItem", "(I)L" + cStkInst + ";"),
            mthEntry("net/minecraft/world/entity/player/Inventory", "setItem",
                "(ILnet/minecraft/world/item/ItemStack;)V", "setItem", "(IL" + cStkInst + ";)V"),
            mthEntry("net/minecraft/world/Container", "setChanged", "()V", "setChanged", "()V"),
            mthEntry("net/minecraft/world/item/ItemInstance", "getMaxStackSize", "()I", "maxStack", "()I")
        )));
        Mock26PlayerInst pInst = new Mock26PlayerInst();
        pInst.perms = new Mock26LevelPermSet(2);
        ItemIdentityResolver instRes = new ItemIdentityResolver() {
            @Override public long itemHash(Object s) { return ITEM_PEARL; }
            @Override public int metaId(Object s) { return 0; }
            @Override public Object createStack(long h, int count, int meta) {
                return h == ITEM_PEARL ? new Mock26Stack(count, 16) : null;
            }
        };
        ReflectiveUtilityOps uInst = new ReflectiveUtilityOps(
            ReflectiveHandles.bind(sym26Inst, cl, lkp, diag), pInst, null, instRes, diag);
        checkEq(200, VanillaJeiTransferBridge.executeUtility(uInst,
            UtilityRequest.giveItem(0, ITEM_PEARL, 20, 0, CheatGiveTarget.HOTBAR_SLOT, 4)).statusCode,
            "26.1.2 ItemInstance.getMaxStackSize hotbar 200");
        checkEq(16, pInst.inv.slots[4].count, "26.1.2 ItemInstance.getMaxStackSize clamped to 16");
        checkEq(1, pInst.inv.changedCount, "26.1.2 ItemInstance hotbar incremented setChanged");
    }

    // -----------------------------------------------------------------------
    // Helpers and fakes
    // -----------------------------------------------------------------------

    private static RecipeSlot[] chestRecipe(long plank) {
        return new RecipeSlot[] {
            RecipeSlot.exact(0, plank, 1), RecipeSlot.exact(1, plank, 1), RecipeSlot.exact(2, plank, 1),
            RecipeSlot.exact(3, plank, 1), RecipeSlot.empty(4),           RecipeSlot.exact(5, plank, 1),
            RecipeSlot.exact(6, plank, 1), RecipeSlot.exact(7, plank, 1), RecipeSlot.exact(8, plank, 1)
        };
    }

    private static void checkSnapshotsEqual(SlotSnapshot[] a, SlotSnapshot[] b, String msg) {
        checkEq(a.length, b.length, msg + " len");
        for (int i = 0; i < a.length; i++) {
            checkEq(a[i].itemHash, b[i].itemHash, msg + " slot " + i + " hash");
            checkEq(a[i].count, b[i].count, msg + " slot " + i + " count");
            checkEq(a[i].metaId, b[i].metaId, msg + " slot " + i + " meta");
        }
    }

    private interface ThrowingRunnable {
        void run();
    }

    private static void expectIAE(String label, ThrowingRunnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException for: " + label);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        Xxh64.putLe32(dst, off, (int) v);
        Xxh64.putLe32(dst, off + 4, (int) (v >>> 32));
    }

    private static String iname(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    private static final class FakeMenuOps implements MenuOps {
        private final SlotSnapshot[] slots;
        private final int defaultSlotCap;
        private final int rev;
        final Map<Integer, Integer> slotCaps = new HashMap<Integer, Integer>();
        final Set<Integer> blockedPickup = new HashSet<Integer>();
        final Map<Integer, Long> ghostSlots = new HashMap<Integer, Long>();
        boolean ghostSupported;
        int readCalls;
        int writeCalls;
        int broadcastCalls;
        int failOnWriteCall = -1;
        int failAfterWriteCall = -1;
        final List<Integer> writeOrder = new ArrayList<Integer>();

        FakeMenuOps(int size, int rev) {
            this(size, rev, 64);
        }

        FakeMenuOps(int size, int rev, int defaultSlotCap) {
            this.slots = new SlotSnapshot[size];
            Arrays.fill(this.slots, SlotSnapshot.EMPTY);
            this.rev = rev;
            this.defaultSlotCap = defaultSlotCap;
        }

        void set(int idx, SlotSnapshot s) {
            slots[idx] = s == null ? SlotSnapshot.EMPTY : s;
        }

        SlotSnapshot[] snapshotAll() {
            return slots.clone();
        }

        Map<String, Long> massMap() {
            Map<String, Long> map = new HashMap<String, Long>();
            for (int i = 0; i < slots.length; i++) {
                SlotSnapshot s = slots[i];
                if (!s.isEmpty()) {
                    String k = Long.toHexString(s.itemHash) + ":" + s.metaId;
                    Long prev = map.get(k);
                    map.put(k, (prev == null ? 0L : prev.longValue()) + s.count);
                }
            }
            return map;
        }

        @Override public int slotCount() { return slots.length; }
        @Override public int currentRevision() { return rev; }
        @Override public SlotSnapshot readSlot(int slotIndex) { readCalls++; return slots[slotIndex]; }
        @Override public int slotMaxStackSize(int slotIndex) {
            Integer c = slotCaps.get(slotIndex);
            return c != null ? c.intValue() : defaultSlotCap;
        }
        @Override public boolean mayPlace(int slotIndex, SlotSnapshot stack) { return true; }
        @Override public boolean mayPickup(int slotIndex) { return !blockedPickup.contains(slotIndex); }
        @Override public void writeSlot(int slotIndex, SlotSnapshot template, int count) {
            writeCalls++;
            writeOrder.add(Integer.valueOf(slotIndex));
            if (failOnWriteCall > 0 && writeCalls == failOnWriteCall) {
                throw new IllegalStateException("Injected commit write failure");
            }
            if (template == null || template.isEmpty() || count <= 0) {
                slots[slotIndex] = SlotSnapshot.EMPTY;
            } else {
                slots[slotIndex] = new SlotSnapshot(template.itemHash, count, template.maxStack, template.metaId, template.hostToken);
            }
            if (failAfterWriteCall > 0 && writeCalls == failAfterWriteCall) {
                throw new IllegalStateException("Injected post-write setChanged failure");
            }
        }
        @Override public void broadcastChanges() { broadcastCalls++; }
        @Override public boolean supportsGhostSlots() { return ghostSupported; }
        @Override public void setGhostSlot(int slotIndex, long itemHash, int count, int metaId) {
            if (itemHash == 0L || count <= 0) {
                ghostSlots.remove(slotIndex);
            } else {
                ghostSlots.put(slotIndex, itemHash);
            }
        }
    }

    private static final class FakeUtilityOps implements UtilityOps {
        private final boolean op;
        private final boolean creative;
        long dayTime;
        WeatherKind weather = WeatherKind.CLEAR;
        int mutations;

        FakeUtilityOps(boolean op, boolean creative) {
            this.op = op;
            this.creative = creative;
        }

        @Override public boolean hasPermission(int level) { return op && level <= 2; }
        @Override public boolean isCreative() { return creative; }
        @Override public boolean trashCursor() { mutations++; return true; }
        @Override public boolean giveItem(long h, int c, int m) { mutations++; return true; }
        @Override public long getDayTime() { return dayTime; }
        @Override public boolean setDayTime(long t) { dayTime = t; mutations++; return true; }
        @Override public boolean isRaining() { return weather != WeatherKind.CLEAR; }
        @Override public boolean setWeather(WeatherKind w, int d) { weather = w; mutations++; return true; }
        @Override public boolean setGamemode(int gm) { mutations++; return true; }
        @Override public boolean heal() { mutations++; return true; }
        @Override public boolean feed() { mutations++; return true; }
    }

    private static final class TargetedUtilityOps implements UtilityOps {
        private final boolean op;
        private final boolean creative;
        boolean allowCursor = true;
        boolean allowHotbar = true;
        int invCalls;
        int cursorCalls;
        int hotbarCalls;
        int lastKind = -1;
        int lastSlot = -1;
        long lastHash;
        int lastCount;
        int lastMeta;

        TargetedUtilityOps(boolean op, boolean creative) {
            this.op = op;
            this.creative = creative;
        }

        @Override public boolean hasPermission(int level) { return op && level <= 2; }
        @Override public boolean isCreative() { return creative; }
        @Override public boolean trashCursor() { return true; }
        @Override public boolean giveItem(long h, int c, int m) {
            throw new AssertionError("Expected 4-arg giveItem override to be invoked");
        }
        @Override public boolean giveItem(int kind, long h, int c, int m) {
            invCalls++;
            lastKind = kind;
            lastSlot = -1;
            lastHash = h;
            lastCount = c;
            lastMeta = m;
            return true;
        }
        @Override public boolean giveToCursor(int kind, long h, int c, int m) {
            cursorCalls++;
            lastKind = kind;
            lastSlot = -1;
            lastHash = h;
            lastCount = c;
            lastMeta = m;
            return allowCursor;
        }
        @Override public boolean giveToHotbarSlot(int kind, int slot, long h, int c, int m) {
            hotbarCalls++;
            lastKind = kind;
            lastSlot = slot;
            lastHash = h;
            lastCount = c;
            lastMeta = m;
            return allowHotbar;
        }
        @Override public long getDayTime() { return 0L; }
        @Override public boolean setDayTime(long t) { return true; }
        @Override public boolean isRaining() { return false; }
        @Override public boolean setWeather(WeatherKind w, int d) { return true; }
        @Override public boolean setGamemode(int gm) { return true; }
        @Override public boolean heal() { return true; }
        @Override public boolean feed() { return true; }
    }

    private static final class LegacyTargetOverrideOps implements UtilityOps {
        private final boolean op;
        private final boolean creative;
        int invCalls;
        int cursorCalls;
        int hotbarCalls;
        int lastSlot = -1;

        LegacyTargetOverrideOps(boolean op, boolean creative) {
            this.op = op;
            this.creative = creative;
        }

        @Override public boolean hasPermission(int level) { return op && level <= 2; }
        @Override public boolean isCreative() { return creative; }
        @Override public boolean trashCursor() { return true; }
        @Override public boolean giveItem(long h, int c, int m) { invCalls++; return true; }
        @Override public boolean giveToCursor(long h, int c, int m) { cursorCalls++; return true; }
        @Override public boolean giveToHotbarSlot(int slot, long h, int c, int m) {
            hotbarCalls++;
            lastSlot = slot;
            return true;
        }
        @Override public long getDayTime() { return 0L; }
        @Override public boolean setDayTime(long t) { return true; }
        @Override public boolean isRaining() { return false; }
        @Override public boolean setWeather(WeatherKind w, int d) { return true; }
        @Override public boolean setGamemode(int gm) { return true; }
        @Override public boolean heal() { return true; }
        @Override public boolean feed() { return true; }
    }

    private static MvEntry clsEntry(String canonical, String target) {
        return new MvEntry("C\t" + canonical, target, "", SymbolTable.KIND_CLASS);
    }

    private static MvEntry fldEntry(String owner, String name, String target, String desc) {
        return new MvEntry("F\t" + owner + "\t" + name, target, desc, SymbolTable.KIND_FIELD);
    }

    private static MvEntry mthEntry(String owner, String name, String desc, String target, String targetDesc) {
        return new MvEntry("M\t" + owner + "\t" + name + "\t" + desc, target, targetDesc, SymbolTable.KIND_METHOD);
    }

    // -----------------------------------------------------------------------
    // MarrowPayloadFactory tests (byte-preserving CustomPacketPayload + codec)
    // -----------------------------------------------------------------------

    public static final class FakeType {
        public final String id;
        public FakeType(String id) { this.id = id; }
        @Override public String toString() { return id; }
    }

    public static final class FakeTypeAlt {
        public final String id;
        public FakeTypeAlt(String id) { this.id = id; }
    }

    public static final class FakeTypeVoid {
        public final String id;
        public FakeTypeVoid(String id) { this.id = id; }
    }

    public static final class FakeTypeBridge {
        public final String id;
        public FakeTypeBridge(String id) { this.id = id; }
    }

    public static final class FakeTypeIface {
        public final String id;
        public FakeTypeIface(String id) { this.id = id; }
    }

    public static final class FakeTypeSym {
        public final String id;
        public FakeTypeSym(String id) { this.id = id; }
    }

    public static final class FakeTypeSymCanon {
        public final String id;
        public FakeTypeSymCanon(String id) { this.id = id; }
    }

    public interface FakeCustomPacketPayload {
        FakeType type();
    }

    public interface FakeStreamCodec {
        Object decode(Object buf);
        void encode(Object buf, Object value);
    }

    public static class FakeByteBuf {
        private final ByteArrayOutputStream written = new ByteArrayOutputStream();
        private byte[] readBacking = new byte[0];
        private int readPos;
        private boolean overrideReadable;
        private int forcedReadable;
        public int readableBytesCalls;
        public int readBytesCalls;
        public int writeBytesCalls;

        public void loadForRead(byte[] bytes) {
            this.readBacking = bytes.clone();
            this.readPos = 0;
            this.overrideReadable = false;
        }

        public void flipWrittenToRead() {
            loadForRead(written.toByteArray());
        }

        public void forceReadableBytes(int count) {
            this.readBacking = new byte[0];
            this.readPos = 0;
            this.overrideReadable = true;
            this.forcedReadable = count;
        }

        public byte[] writtenBytes() {
            return written.toByteArray();
        }

        public int readableBytes() {
            readableBytesCalls++;
            return overrideReadable ? forcedReadable : (readBacking.length - readPos);
        }

        public FakeByteBuf readBytes(byte[] dst) {
            readBytesCalls++;
            if (readPos + dst.length > readBacking.length) {
                throw new IndexOutOfBoundsException("underflow: need " + dst.length);
            }
            System.arraycopy(readBacking, readPos, dst, 0, dst.length);
            readPos += dst.length;
            return this;
        }

        public FakeByteBuf writeBytes(byte[] src) {
            writeBytesCalls++;
            written.write(src, 0, src.length);
            return this;
        }
    }

    public static final class FakeVoidByteBuf {
        private byte[] data = new byte[0];
        public int readCalls;
        public int writeCalls;

        public int readableBytes() { return data.length; }

        public void readBytes(byte[] dst) {
            readCalls++;
            System.arraycopy(data, 0, dst, 0, dst.length);
            data = new byte[0];
        }

        public void writeBytes(byte[] src) {
            writeCalls++;
            data = src.clone();
        }
    }

    public static class FakeBaseBuf {
        protected byte[] backing = new byte[0];
        public int readCalls;
        public int writeCalls;

        public FakeBaseBuf readBytes(byte[] dst) {
            readCalls++;
            System.arraycopy(backing, 0, dst, 0, dst.length);
            backing = new byte[0];
            return this;
        }

        public FakeBaseBuf writeBytes(byte[] src) {
            writeCalls++;
            backing = src.clone();
            return this;
        }
    }

    public static final class FakeSubBridgeBuf extends FakeBaseBuf {
        public int readableBytes() { return backing.length; }

        @Override
        public FakeBaseBuf readBytes(byte[] dst) {
            return super.readBytes(dst);
        }

        @Override
        public FakeBaseBuf writeBytes(byte[] src) {
            return super.writeBytes(src);
        }
    }

    public interface FakeByteBufIface {
        int readableBytes();
        FakeByteBufIface readBytes(byte[] dst);
        FakeByteBufIface writeBytes(byte[] src);
    }

    public static final class FakeByteBufIfaceImpl implements FakeByteBufIface {
        private byte[] backing = new byte[0];
        public int readCalls;
        public int writeCalls;

        @Override public int readableBytes() { return backing.length; }

        @Override
        public FakeByteBufIface readBytes(byte[] dst) {
            readCalls++;
            System.arraycopy(backing, 0, dst, 0, dst.length);
            backing = new byte[0];
            return this;
        }

        @Override
        public FakeByteBufIface writeBytes(byte[] src) {
            writeCalls++;
            backing = src.clone();
            return this;
        }
    }

    public interface FakeMappedPayload {
        FakeTypeSym token();
    }

    public interface FakeMappedCodec {
        Object dec(Object buf);
        void enc(Object buf, Object value);
    }

    public static final class FakeMappedBuf {
        private byte[] backing = new byte[0];
        public int rem() { return backing.length; }
        public FakeMappedBuf rd(byte[] dst) {
            System.arraycopy(backing, 0, dst, 0, dst.length);
            backing = new byte[0];
            return this;
        }
        public FakeMappedBuf wr(byte[] src) {
            backing = src.clone();
            return this;
        }
    }

    public interface FakeCanonPayload {
        FakeTypeSymCanon kind();
    }

    public interface FakePayloadVoid {
        FakeTypeVoid type();
    }

    public interface FakePayloadBridge {
        FakeTypeBridge type();
    }

    public interface FakePayloadIface {
        FakeTypeIface type();
    }

    public static final class FakeForgedPayload {
        public final Object type = new FakeType("marrow:forged");
        public final byte[] data = new byte[] { 1, 2, 3 };
    }

    private static PayloadClasses defineFakePayloadClasses() {
        return MarrowPayloadFactory.definePayloadClasses(
                VanillaJeiTransferBridgeTest.class.getClassLoader(),
                iname(FakeCustomPacketPayload.class),
                iname(FakeType.class),
                iname(FakeStreamCodec.class),
                iname(FakeByteBuf.class),
                "type",
                "decode",
                "encode",
                "readableBytes",
                "readBytes",
                "writeBytes");
    }

    private static void verifyClassfileIfJdk24Plus(byte[] bytecode, String label, String... extraClasses)
            throws ReflectiveOperationException {
        check(bytecode.length >= 10, label + " classfile too short");
        int magic = ((bytecode[0] & 0xFF) << 24)
                | ((bytecode[1] & 0xFF) << 16)
                | ((bytecode[2] & 0xFF) << 8)
                | (bytecode[3] & 0xFF);
        int minor = ((bytecode[4] & 0xFF) << 8) | (bytecode[5] & 0xFF);
        int major = ((bytecode[6] & 0xFF) << 8) | (bytecode[7] & 0xFF);
        checkEq(0xCAFEBABE, magic, label + " magic");
        checkEq(0, minor, label + " minor");
        checkEq(52, major, label + " major (Java 8)");

        Class<?> cfCls;
        try {
            cfCls = Class.forName("java.lang.classfile.ClassFile");
        } catch (ClassNotFoundException e) {
            String spec = System.getProperty("java.specification.version", "8");
            if (!spec.startsWith("1.") && Integer.parseInt(spec) >= 24) {
                throw new IllegalStateException("JDK " + spec + " missing java.lang.classfile.ClassFile", e);
            }
            return;
        }
        Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
        Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
        Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
        Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");
        Method ofInt = cdCls.getMethod("ofInternalName", String.class);

        Object cdObj = ofInt.invoke(null, "java/lang/Object");
        Set<Object> ifaces = new HashSet<Object>();
        ifaces.add(ofInt.invoke(null, MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD));
        ifaces.add(ofInt.invoke(null, MarrowPayloadFactory.MOJANG_STREAM_CODEC));
        Map<Object, Object> supers = new HashMap<Object, Object>();
        supers.put(ofInt.invoke(null, MarrowPayloadFactory.DEFAULT_PAYLOAD_CLASS_NAME), cdObj);
        supers.put(ofInt.invoke(null, MarrowPayloadFactory.DEFAULT_CODEC_CLASS_NAME), cdObj);
        supers.put(ofInt.invoke(null, MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE), cdObj);
        supers.put(ofInt.invoke(null, MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF), cdObj);
        supers.put(ofInt.invoke(null, MarrowPayloadFactory.NETTY_BYTE_BUF), cdObj);
        for (int i = 0; i < extraClasses.length; i++) {
            supers.put(ofInt.invoke(null, extraClasses[i]), cdObj);
        }

        Object def = chrCls.getMethod("defaultResolver").invoke(null);
        Object res = chrCls.getMethod("ofResourceParsing", ClassLoader.class)
                .invoke(null, VanillaJeiTransferBridgeTest.class.getClassLoader());
        Object extra = chrCls.getMethod("of", Collection.class, Map.class).invoke(null, ifaces, supers);
        Method orElse = chrCls.getMethod("orElse", chrCls);
        Object combined = orElse.invoke(orElse.invoke(def, res), extra);
        Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
        Object optArr = Array.newInstance(optCls, 1);
        Array.set(optArr, 0, opt);
        Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
        List<?> errors = (List<?>) cfCls.getMethod("verify", byte[].class).invoke(cf, new Object[] { bytecode });
        check(errors.isEmpty(), label + " ClassFile.verify errors: " + errors);
    }

    private static void testPayloadFactoryBytecodeVerify() throws Exception {
        PayloadClasses pc = defineFakePayloadClasses();
        verifyClassfileIfJdk24Plus(pc.payloadBytecode(), "fake-payload");
        verifyClassfileIfJdk24Plus(pc.codecBytecode(), "fake-codec");

        ClassLoader cl = VanillaJeiTransferBridgeTest.class.getClassLoader();
        PayloadClasses voidPc = MarrowPayloadFactory.definePayloadClasses(
                cl, iname(FakePayloadVoid.class), iname(FakeTypeVoid.class), iname(FakeStreamCodec.class),
                iname(FakeVoidByteBuf.class), "type", "decode", "encode", "readableBytes", "readBytes", "writeBytes");
        verifyClassfileIfJdk24Plus(voidPc.payloadBytecode(), "void-payload");
        verifyClassfileIfJdk24Plus(voidPc.codecBytecode(), "void-codec");

        PayloadClasses bridgePc = MarrowPayloadFactory.definePayloadClasses(
                cl, iname(FakePayloadBridge.class), iname(FakeTypeBridge.class), iname(FakeStreamCodec.class),
                iname(FakeSubBridgeBuf.class), "type", "decode", "encode", "readableBytes", "readBytes", "writeBytes");
        verifyClassfileIfJdk24Plus(bridgePc.payloadBytecode(), "bridge-payload");
        verifyClassfileIfJdk24Plus(bridgePc.codecBytecode(), "bridge-codec");

        PayloadClasses ifacePc = MarrowPayloadFactory.definePayloadClasses(
                cl, iname(FakePayloadIface.class), iname(FakeTypeIface.class), iname(FakeStreamCodec.class),
                iname(FakeByteBufIface.class), "type", "decode", "encode", "readableBytes", "readBytes", "writeBytes");
        verifyClassfileIfJdk24Plus(ifacePc.payloadBytecode(), "iface-payload");
        verifyClassfileIfJdk24Plus(ifacePc.codecBytecode(), "iface-codec");

        byte[] canonPayload = MarrowPayloadFactory.emitPayloadClass(
                MarrowPayloadFactory.DEFAULT_PAYLOAD_CLASS_NAME,
                MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD,
                MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE,
                "type");
        byte[] canonCodec = MarrowPayloadFactory.emitCodecClass(
                MarrowPayloadFactory.DEFAULT_CODEC_CLASS_NAME,
                MarrowPayloadFactory.DEFAULT_PAYLOAD_CLASS_NAME,
                MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE,
                MarrowPayloadFactory.MOJANG_STREAM_CODEC,
                MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF,
                false,
                "decode",
                "encode",
                "readableBytes",
                "readBytes",
                "L" + MarrowPayloadFactory.NETTY_BYTE_BUF + ";",
                "writeBytes",
                "L" + MarrowPayloadFactory.NETTY_BYTE_BUF + ";");
        verifyClassfileIfJdk24Plus(canonPayload, "canonical-payload");
        verifyClassfileIfJdk24Plus(canonCodec, "canonical-codec-netty-bridge");
    }

    private static void testPayloadFactoryRoundTripAndIdentity() throws Exception {
        checkEq(130_816, MarrowPayloadFactory.MAX_PAYLOAD_BYTES, "MAX_PAYLOAD_BYTES constant");
        checkEq(HostAbi.PACKET_MAX_PAYLOAD_BYTES + HostAbi.PACKET_HEADER_BYTES, MarrowPayloadFactory.MAX_PAYLOAD_BYTES, "matches HostAbi max payload + header");

        PayloadClasses pc = defineFakePayloadClasses();
        PayloadClasses cached = defineFakePayloadClasses();
        check(pc == cached, "identical definePayloadClasses call returns cached holder");
        check(pc.payloadClass.getClassLoader() == pc.codecClass.getClassLoader(), "shared defining loader");

        FakeType jeiType = new FakeType(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
        FakeStreamCodec codec = (FakeStreamCodec) MarrowPayloadFactory.newCodec(jeiType);
        check(pc.codecClass.isInstance(codec), "codec instance of generated codecClass");

        JeiTransferResultS2c s2c = new JeiTransferResultS2c(
                7, 2, 3, 4, JeiTransferStatus.OK, TransferMode.CRAFT_ONE, false, 4, 0, 0, 0, 0);
        byte[] jei48 = s2c.encode();
        checkEq(48, jei48.length, "JeiTransferResultS2c encoded length");

        byte[] maxBytes = new byte[MarrowPayloadFactory.MAX_PAYLOAD_BYTES];
        for (int i = 0; i < maxBytes.length; i++) {
            maxBytes[i] = (byte) ((i * 131) ^ (i >>> 8) ^ 0x5A);
        }

        byte[][] cases = new byte[][] {
                new byte[0],
                new byte[] { 0x01, (byte) 0xFE },
                jei48,
                maxBytes
        };
        for (int i = 0; i < cases.length; i++) {
            byte[] input = cases[i];
            byte[] originalCopy = input.clone();
            Object payloadObj = (i % 2 == 0)
                    ? MarrowPayloadFactory.newPayload(jeiType, input)
                    : pc.newPayload(jeiType, input);
            check(pc.payloadClass.isInstance(payloadObj), "payload instance of generated class len=" + input.length);
            FakeCustomPacketPayload payload = (FakeCustomPacketPayload) payloadObj;
            check(payload.type() == jeiType, "payload.type() exact identity len=" + input.length);
            check(MarrowPayloadFactory.extractType(payloadObj) == jeiType, "extractType identity len=" + input.length);

            // Mutate caller buffer to confirm defensive copy on construction.
            if (input.length > 0) {
                input[0] ^= (byte) 0xFF;
            }
            byte[] extracted = MarrowPayloadFactory.extractData(payloadObj);
            check(Arrays.equals(originalCopy, extracted), "extractData matches original len=" + originalCopy.length);
            if (extracted.length > 0) {
                extracted[0] ^= 0x55;
            }
            check(Arrays.equals(originalCopy, MarrowPayloadFactory.extractData(payloadObj)),
                    "extractData defensive copy len=" + originalCopy.length);

            FakeByteBuf buf = new FakeByteBuf();
            codec.encode(buf, payloadObj);
            check(Arrays.equals(originalCopy, buf.writtenBytes()), "encoded raw bytes match len=" + originalCopy.length);
            checkEq(originalCopy.length == 0 ? 0 : 1, buf.writeBytesCalls, "writeBytes call count len=" + originalCopy.length);

            buf.flipWrittenToRead();
            Object decodedObj = codec.decode(buf);
            check(pc.payloadClass.isInstance(decodedObj), "decoded instance of generated class len=" + originalCopy.length);
            FakeCustomPacketPayload decoded = (FakeCustomPacketPayload) decodedObj;
            check(decoded.type() == jeiType, "decoded.type() exact identity len=" + originalCopy.length);
            check(Arrays.equals(originalCopy, MarrowPayloadFactory.extractData(decodedObj)),
                    "decoded extractData matches len=" + originalCopy.length);
            checkEq(originalCopy.length == 0 ? 0 : 1, buf.readBytesCalls, "readBytes call count len=" + originalCopy.length);
            checkEq(0, buf.readableBytes(), "all remaining bytes consumed len=" + originalCopy.length);
        }

        // extractData rejects null and foreign objects with matching field names.
        check(MarrowPayloadFactory.extractData(null) == null, "extractData(null)");
        check(MarrowPayloadFactory.extractData("not-a-payload") == null, "extractData(String)");
        check(MarrowPayloadFactory.extractData(new FakeForgedPayload()) == null, "extractData(forged)");
        check(MarrowPayloadFactory.extractType(new FakeForgedPayload()) == null, "extractType(forged)");
    }

    private static void testPayloadFactoryOversizedAndInvalidRejections() throws Exception {
        PayloadClasses pc = defineFakePayloadClasses();
        FakeType type = new FakeType("marrow:test");
        FakeStreamCodec codec = (FakeStreamCodec) pc.newCodec(type);
        byte[] over = new byte[MarrowPayloadFactory.MAX_PAYLOAD_BYTES + 1];

        // 130,817 B rejected on construction (zero copy).
        expectIae("newPayload 130817", new TestBody() {
            @Override public void run() { pc.newPayload(type, over); }
        });
        expectIae("static newPayload 130817", new TestBody() {
            @Override public void run() { MarrowPayloadFactory.newPayload(type, over); }
        });

        // 130,817 B, Integer.MAX_VALUE, -1, Integer.MIN_VALUE rejected on decode with zero read/allocation.
        int[] badSizes = new int[] {
                MarrowPayloadFactory.MAX_PAYLOAD_BYTES + 1,
                Integer.MAX_VALUE,
                -1,
                Integer.MIN_VALUE
        };
        for (int i = 0; i < badSizes.length; i++) {
            final int sz = badSizes[i];
            final FakeByteBuf buf = new FakeByteBuf();
            buf.forceReadableBytes(sz);
            expectIae("decode size=" + sz, new TestBody() {
                @Override public void run() { codec.decode(buf); }
            });
            checkEq(0, buf.readBytesCalls, "decode rejected without calling readBytes size=" + sz);
        }

        // 130,817 B rejected directly inside encode when bypassing ctor.
        final Object valid = pc.newPayload(type, new byte[0]);
        Field dataField = pc.payloadClass.getField(MarrowPayloadFactory.FIELD_DATA);
        dataField.setAccessible(true);
        dataField.set(valid, over);
        final FakeByteBuf outBuf = new FakeByteBuf();
        expectIae("encode 130817", new TestBody() {
            @Override public void run() { codec.encode(outBuf, valid); }
        });
        checkEq(0, outBuf.writeBytesCalls, "encode rejected without calling writeBytes");
        expectIae("extractData 130817", new TestBody() {
            @Override public void run() { MarrowPayloadFactory.extractData(valid); }
        });

        // Null and wrong-type rejections.
        expectIae("newPayload null type", new TestBody() {
            @Override public void run() { pc.newPayload(null, new byte[0]); }
        });
        expectIae("newPayload null data", new TestBody() {
            @Override public void run() { pc.newPayload(type, null); }
        });
        expectIae("newCodec null type", new TestBody() {
            @Override public void run() { pc.newCodec(null); }
        });
        expectIae("decode null buf", new TestBody() {
            @Override public void run() { codec.decode(null); }
        });
        expectIae("encode null buf", new TestBody() {
            @Override public void run() { codec.encode(null, pc.newPayload(type, new byte[0])); }
        });
        expectIae("encode null payload", new TestBody() {
            @Override public void run() { codec.encode(new FakeByteBuf(), null); }
        });

        expectCce("newPayload wrong type", new TestBody() {
            @Override public void run() { pc.newPayload("wrong", new byte[0]); }
        });
        expectCce("decode wrong buf", new TestBody() {
            @Override public void run() { codec.decode("wrong"); }
        });
        expectCce("encode wrong buf even for 0 B", new TestBody() {
            @Override public void run() { codec.encode("wrong", pc.newPayload(type, new byte[0])); }
        });
        expectCce("encode wrong payload", new TestBody() {
            @Override public void run() { codec.encode(new FakeByteBuf(), new FakeForgedPayload()); }
        });

        // Unregistered type class throws IllegalStateException.
        boolean threwIse = false;
        try {
            MarrowPayloadFactory.newPayload(new FakeTypeAlt("marrow:unreg"), new byte[0]);
        } catch (IllegalStateException expected) {
            threwIse = true;
        }
        check(threwIse, "unregistered type throws IllegalStateException");
    }

    private static void testPayloadFactorySymbolTableAndVariants() throws Exception {
        ClassLoader cl = VanillaJeiTransferBridgeTest.class.getClassLoader();
        String cPay = iname(FakeMappedPayload.class);
        String cType = iname(FakeTypeSym.class);
        String cCodec = iname(FakeMappedCodec.class);
        String cBuf = iname(FakeMappedBuf.class);

        List<MvEntry> entries = new ArrayList<MvEntry>();
        entries.add(clsEntry(MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD, cPay));
        entries.add(clsEntry(MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE, cType));
        entries.add(clsEntry(MarrowPayloadFactory.MOJANG_STREAM_CODEC, cCodec));
        entries.add(clsEntry(MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF, cBuf));
        entries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD, "type",
                "()L" + MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE + ";",
                "token", "()L" + cType + ";"));
        entries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_STREAM_DECODER, "decode",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                "dec", "(Ljava/lang/Object;)Ljava/lang/Object;"));
        entries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_STREAM_ENCODER, "encode",
                "(Ljava/lang/Object;Ljava/lang/Object;)V",
                "enc", "(Ljava/lang/Object;Ljava/lang/Object;)V"));
        entries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF, "readableBytes", "()I", "rem", "()I"));
        entries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF, "readBytes",
                "([B)L" + MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF + ";",
                "rd", "([B)L" + cBuf + ";"));
        entries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF, "writeBytes",
                "([B)L" + MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF + ";",
                "wr", "([B)L" + cBuf + ";"));

        SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, entries));
        PayloadClasses symPc = MarrowPayloadFactory.definePayloadClasses(cl, sym);
        FakeTypeSym tok = new FakeTypeSym("marrow:mapped");
        FakeMappedCodec mCodec = (FakeMappedCodec) symPc.newCodec(tok);
        byte[] sample = new byte[] { 10, 20, 30, 40, 50 };
        FakeMappedBuf mBuf = new FakeMappedBuf();
        mCodec.enc(mBuf, symPc.newPayload(tok, sample));
        FakeMappedPayload mDec = (FakeMappedPayload) mCodec.dec(mBuf);
        check(mDec.token() == tok, "SymbolTable mapped type() identity");
        check(Arrays.equals(sample, MarrowPayloadFactory.extractData(mDec)), "SymbolTable mapped round-trip");

        // Non-identity SymbolTable with only 4 classes + type() keeps canonical decode/encode/ByteBuf names.
        String cCanonPay = iname(FakeCanonPayload.class);
        String cCanonType = iname(FakeTypeSymCanon.class);
        String cBridgeBuf = iname(FakeSubBridgeBuf.class);
        List<MvEntry> minEntries = new ArrayList<MvEntry>();
        minEntries.add(clsEntry(MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD, cCanonPay));
        minEntries.add(clsEntry(MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE, cCanonType));
        minEntries.add(clsEntry(MarrowPayloadFactory.MOJANG_STREAM_CODEC, iname(FakeStreamCodec.class)));
        minEntries.add(clsEntry(MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF, cBridgeBuf));
        minEntries.add(mthEntry(
                MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD, "type",
                "()L" + MarrowPayloadFactory.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE + ";",
                "kind", "()L" + cCanonType + ";"));
        SymbolTable minSym = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, minEntries));
        PayloadClasses canonPc = MarrowPayloadFactory.definePayloadClasses(cl, minSym);
        FakeTypeSymCanon cTok = new FakeTypeSymCanon("marrow:bridge");
        FakeStreamCodec bCodec = (FakeStreamCodec) canonPc.newCodec(cTok);
        FakeSubBridgeBuf bBuf = new FakeSubBridgeBuf();
        bCodec.encode(bBuf, canonPc.newPayload(cTok, sample));
        FakeCanonPayload bDec = (FakeCanonPayload) bCodec.decode(bBuf);
        check(bDec.kind() == cTok, "supertype-bridge buf type() identity");
        check(Arrays.equals(sample, MarrowPayloadFactory.extractData(bDec)), "supertype-bridge buf round-trip");

        // Void-returning buffer round-trip.
        PayloadClasses voidPc = MarrowPayloadFactory.definePayloadClasses(
                cl, iname(FakePayloadVoid.class), iname(FakeTypeVoid.class), iname(FakeStreamCodec.class),
                iname(FakeVoidByteBuf.class), "type", "decode", "encode", "readableBytes", "readBytes", "writeBytes");
        FakeTypeVoid vTok = new FakeTypeVoid("marrow:void");
        FakeStreamCodec vCodec = (FakeStreamCodec) voidPc.newCodec(vTok);
        FakeVoidByteBuf vBuf = new FakeVoidByteBuf();
        vCodec.encode(vBuf, voidPc.newPayload(vTok, sample));
        FakePayloadVoid vDec = (FakePayloadVoid) vCodec.decode(vBuf);
        check(vDec.type() == vTok, "void buf type() identity");
        check(Arrays.equals(sample, MarrowPayloadFactory.extractData(vDec)), "void buf round-trip");

        // Interface buffer (invokeinterface) round-trip.
        PayloadClasses ifacePc = MarrowPayloadFactory.definePayloadClasses(
                cl, iname(FakePayloadIface.class), iname(FakeTypeIface.class), iname(FakeStreamCodec.class),
                iname(FakeByteBufIface.class), "type", "decode", "encode", "readableBytes", "readBytes", "writeBytes");
        FakeTypeIface iTok = new FakeTypeIface("marrow:iface");
        FakeStreamCodec iCodec = (FakeStreamCodec) ifacePc.newCodec(iTok);
        FakeByteBufIfaceImpl iBuf = new FakeByteBufIfaceImpl();
        iCodec.encode(iBuf, ifacePc.newPayload(iTok, sample));
        FakePayloadIface iDec = (FakePayloadIface) iCodec.decode(iBuf);
        check(iDec.type() == iTok, "iface buf type() identity");
        check(Arrays.equals(sample, MarrowPayloadFactory.extractData(iDec)), "iface buf round-trip");

        // Missing required SymbolTable mapping fails loudly.
        SymbolTable empty121 = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, new ArrayList<MvEntry>()));
        boolean missingThrew = false;
        try {
            MarrowPayloadFactory.definePayloadClasses(cl, empty121);
        } catch (IllegalStateException expected) {
            missingThrew = true;
        }
        check(missingThrew, "missing SymbolTable mapping throws IllegalStateException");
    }

    private static void expectIae(String label, TestBody body) throws Exception {
        try {
            body.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(label + ": expected IllegalArgumentException");
    }

    private static void expectCce(String label, TestBody body) throws Exception {
        try {
            body.run();
        } catch (ClassCastException expected) {
            return;
        }
        throw new AssertionError(label + ": expected ClassCastException");
    }

    private static JsonObj assertHelperShaped(String path, String json, int mcVersion, String label) {
        JsonVal parsed = VanillaRecipeSynthesizer.parseStrictJson(json);
        check(parsed instanceof JsonObj, label + ": test input must parse as JSON object");
        JsonObj outObj = VanillaRecipeSynthesizer.synthesizeShaped((JsonObj) parsed, mcVersion >= HostAbi.MC_26_1_2);
        return verifySynthesizedObject(path, outObj, mcVersion, label);
    }

    private static void assertHelperShapedRejected(String json, int mcVersion, String label) {
        JsonVal parsed = VanillaRecipeSynthesizer.parseStrictJson(json);
        JsonObj outObj = (parsed instanceof JsonObj)
            ? VanillaRecipeSynthesizer.synthesizeShaped((JsonObj) parsed, mcVersion >= HostAbi.MC_26_1_2)
            : null;
        check(outObj == null, label + ": expected null from synthesizeShaped");
    }

    private static void assertHelperShapelessRejected(String json, int mcVersion, String label) {
        JsonVal parsed = VanillaRecipeSynthesizer.parseStrictJson(json);
        JsonObj outObj = (parsed instanceof JsonObj)
            ? VanillaRecipeSynthesizer.synthesizeShapeless((JsonObj) parsed, mcVersion >= HostAbi.MC_26_1_2)
            : null;
        check(outObj == null, label + ": expected null from synthesizeShapeless");
    }

    private static JsonObj verifySynthesizedObject(String path, JsonObj outObj, int mcVersion, String label) {
        check(outObj != null, label + ": expected non-null synthesized object");
        byte[] out = VanillaRecipeSynthesizer.serializeJson(outObj);
        check(out != null && out.length > 0, label + ": expected non-empty serialized output");
        String text = new String(out, StandardCharsets.UTF_8);
        check(text.indexOf("neoforge:") < 0 && text.indexOf("forge:") < 0
            && text.indexOf("fabric:") < 0 && text.indexOf("quilt:") < 0
            && text.indexOf("curios:") < 0,
            label + ": leaked loader token in " + text);
        JsonVal parsed = VanillaRecipeSynthesizer.parseStrictJson(text);
        check(parsed instanceof JsonObj, label + ": output must be strict JSON object");
        check(VirtualPackV2.isSafeVanillaServerData(path, out), label + ": VirtualPackV2 rejected " + path);
        JsonObj root = (JsonObj) parsed;
        String type = root.getString("type");
        check("minecraft:crafting_shaped".equals(type) || "minecraft:crafting_shapeless".equals(type),
            label + ": unexpected type " + type);
        assertVersionIngredientShape(root, mcVersion >= HostAbi.MC_26_1_2, label);
        return root;
    }

    private static void assertVersionIngredientShape(JsonObj root, boolean inline, String label) {
        JsonVal keyVal = root.get("key");
        if (keyVal instanceof JsonObj) {
            for (JsonVal v : ((JsonObj) keyVal).fields.values()) {
                assertSingleIngredientShape(v, inline, label + " key");
            }
        }
        JsonVal ingVal = root.get("ingredients");
        if (ingVal instanceof JsonArr) {
            List<JsonVal> items = ((JsonArr) ingVal).items;
            check(!items.isEmpty() && items.size() <= 9, label + ": shapeless ingredient count out of range");
            for (int i = 0; i < items.size(); i++) {
                assertSingleIngredientShape(items.get(i), inline, label + " ing[" + i + "]");
            }
        }
    }

    private static void assertSingleIngredientShape(JsonVal v, boolean inline, String label) {
        if (inline) {
            if (v instanceof JsonStr) {
                String s = ((JsonStr) v).value;
                check(!s.isEmpty() && !"minecraft:air".equals(s), label + ": invalid 26.1.2 string " + s);
                return;
            }
            check(v instanceof JsonArr, label + ": 26.1.2 ingredient must be string or string array");
            List<JsonVal> arr = ((JsonArr) v).items;
            check(arr.size() >= 2, label + ": 26.1.2 array must contain >= 2 items");
            for (int i = 0; i < arr.size(); i++) {
                check(arr.get(i) instanceof JsonStr, label + ": 26.1.2 array element must be string");
                String s = ((JsonStr) arr.get(i)).value;
                check(!s.startsWith("#") && !"minecraft:air".equals(s),
                    label + ": 26.1.2 array cannot hold tag or air: " + s);
            }
            return;
        }
        if (v instanceof JsonObj) {
            JsonObj o = (JsonObj) v;
            check(o.fields.size() == 1 && (o.getString("item") != null || o.getString("tag") != null),
                label + ": 1.21.1 ingredient object must have sole item or tag");
            return;
        }
        check(v instanceof JsonArr, label + ": 1.21.1 ingredient must be object or object array");
        List<JsonVal> arr = ((JsonArr) v).items;
        check(arr.size() >= 2, label + ": 1.21.1 array must contain >= 2 entries");
        for (int i = 0; i < arr.size(); i++) {
            check(arr.get(i) instanceof JsonObj, label + ": 1.21.1 array element must be object");
            JsonObj o = (JsonObj) arr.get(i);
            check(o.fields.size() == 1 && (o.getString("item") != null || o.getString("tag") != null),
                label + ": 1.21.1 array object must have sole item or tag");
        }
    }

    private static void assertRejected(String path, String json, int mcVersion, String label) {
        byte[] raw = json == null ? null : json.getBytes(StandardCharsets.UTF_8);
        byte[] out = VanillaRecipeSynthesizer.trySynthesizeVanilla(path, raw, mcVersion);
        check(out == null, label + ": expected null, got " + (out == null ? "null" : new String(out, StandardCharsets.UTF_8)));
    }

    private static void assertRejectedBoth(String path, String json, String label) {
        assertRejected(path, json, HostAbi.MC_1_21_1, label + " 1.21.1");
        assertRejected(path, json, HostAbi.MC_26_1_2, label + " 26.1.2");
    }

    private static boolean evalConditionsJson(String json) {
        JsonVal parsed = VanillaRecipeSynthesizer.parseStrictJson(json);
        check(parsed instanceof JsonObj, "condition test input must be JSON object");
        return VanillaRecipeSynthesizer.evaluateRootConditions((JsonObj) parsed);
    }

    private static JsonObj parseResultJson(String resultJson, boolean isMc26) {
        JsonVal parsed = VanillaRecipeSynthesizer.parseStrictJson(resultJson);
        return VanillaRecipeSynthesizer.parseAndEncodeResult(parsed, true, isMc26);
    }

    private static void testRecipeSynthesizerMekDataAndEnderioShaped() {
        String mekPath = "data/mekanism/recipe/atomic_disassembler.json";
        String mekJson = "{\"type\":\"mekanism:mek_data\",\"category\":\"equipment\","
            + "\"group\":\"mek_tools\",\"show_notification\":false,"
            + "\"key\":{\"#\":{\"tag\":\"mekanism:alloys/atomic\"},\"A\":{\"tag\":\"mekanism:alloys/infused\"},"
            + "\"E\":{\"item\":\"mekanism:energy_tablet\"},\"I\":{\"tag\":\"c:ingots/refined_obsidian\"}},"
            + "\"pattern\":[\"AEA\",\"A#A\",\" I \"],\"result\":{\"count\":1,\"id\":\"mekanism:atomic_disassembler\"}}";
        // mekanism:mek_data transfers RecipeUpgradeData (items/fluids/chemicals/energy/config);
        // public trySynthesizeVanilla must reject it until runtime craft assembly runs.
        assertRejectedBoth(mekPath, mekJson, "mek_data atomic_disassembler deferred");

        String binPath = "data/mekanism/recipe/bin/advanced.json";
        String binJson = "{\"type\":\"mekanism:mek_data\",\"category\":\"misc\","
            + "\"key\":{\"A\":{\"tag\":\"mekanism:alloys/infused\"},\"C\":{\"tag\":\"c:circuits/advanced\"},"
            + "\"P\":{\"item\":\"mekanism:basic_bin\"},\"_\":{\"tag\":\"mekanism:stone_crafting_materials\"}},"
            + "\"pattern\":[\"_C_\",\"APA\",\"___\"],\"result\":{\"count\":1,\"id\":\"mekanism:advanced_bin\"}}";
        assertRejectedBoth(binPath, binJson, "mek_data bin/advanced deferred (preserves contents)");

        // enderio:shaped_entity_storage requires a bound soul and copies it onto the output.
        String eioPath = "data/enderio/recipe/powered_spawner.json";
        String eioJson = "{\"type\":\"enderio:shaped_entity_storage\",\"category\":\"misc\","
            + "\"key\":{\"B\":{\"item\":\"enderio:broken_spawner\"},\"C\":{\"item\":\"enderio:ensouled_chassis\"},"
            + "\"I\":{\"tag\":\"c:ingots/soularium\"},\"V\":{\"tag\":\"c:gems/vibrant_crystal\"},"
            + "\"Z\":{\"item\":\"enderio:z_logic_controller\"}},"
            + "\"pattern\":[\"IBI\",\"ICI\",\"VZV\"],\"result\":{\"count\":1,\"id\":\"enderio:powered_spawner\"}}";
        assertRejectedBoth(eioPath, eioJson, "enderio shaped_entity_storage deferred (preserves soul)");

        // Public API rejects 26.1.2 custom_model_data recipe on mek_data (must never emit raw int 7).
        String cmdProbePath = "recipe/test.json";
        String cmdProbe = "{\"type\":\"mekanism:mek_data\",\"pattern\":[\"X\"],"
            + "\"key\":{\"X\":{\"item\":\"minecraft:stick\"}},"
            + "\"result\":{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":7}}}";
        assertRejectedBoth(cmdProbePath, cmdProbe, "mek_data custom_model_data probe deferred");

        // Internal shaped helper still encodes 1.21.1 and 26.1.2 layouts cleanly.
        JsonObj out21 = assertHelperShaped(mekPath, mekJson, HostAbi.MC_1_21_1, "shaped helper 1.21.1");
        check("minecraft:crafting_shaped".equals(out21.getString("type")), "shaped type");
        check("equipment".equals(out21.getString("category")), "shaped category");
        check("mek_tools".equals(out21.getString("group")), "shaped group");
        check(out21.get("show_notification") == JsonBool.FALSE, "shaped show_notification");
        JsonObj key21 = (JsonObj) out21.get("key");
        check("mekanism:alloys/atomic".equals(((JsonObj) key21.get("#")).getString("tag")), "1.21.1 tag key");
        check("mekanism:energy_tablet".equals(((JsonObj) key21.get("E")).getString("item")), "1.21.1 item key");
        JsonObj res21 = (JsonObj) out21.get("result");
        check("mekanism:atomic_disassembler".equals(res21.getString("id")), "1.21.1 result id");
        check("1".equals(((JsonNum) res21.get("count")).raw), "1.21.1 result count=1");

        JsonObj out26 = assertHelperShaped(mekPath, mekJson, HostAbi.MC_26_1_2, "shaped helper 26.1.2");
        JsonObj key26 = (JsonObj) out26.get("key");
        check("#mekanism:alloys/atomic".equals(key26.getString("#")), "26.1.2 inline tag key");
        check("mekanism:energy_tablet".equals(key26.getString("E")), "26.1.2 inline item key");
        JsonObj res26 = (JsonObj) out26.get("result");
        check("mekanism:atomic_disassembler".equals(res26.getString("id")), "26.1.2 result id");
        check(res26.get("count") == null, "26.1.2 omits default count=1");

        // Count > 1 preserved on both versions.
        String multiJson = "{\"pattern\":[\"AA\"],"
            + "\"key\":{\"A\":{\"item\":\"stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\",\"count\":4}}";
        JsonObj m21 = assertHelperShaped(mekPath, multiJson, HostAbi.MC_1_21_1, "count 4 1.21.1");
        check("minecraft:stick".equals(((JsonObj) ((JsonObj) m21.get("key")).get("A")).getString("item")), "normalized stick");
        check("4".equals(((JsonNum) ((JsonObj) m21.get("result")).get("count")).raw), "count 4 on 1.21.1");
        JsonObj m26 = assertHelperShaped(mekPath, multiJson, HostAbi.MC_26_1_2, "count 4 26.1.2");
        check("4".equals(((JsonNum) ((JsonObj) m26.get("result")).get("count")).raw), "count 4 on 26.1.2");

        // 26.1.2-authored inline input converts cleanly to 1.21.1 object form.
        String inlineIn = "{\"pattern\":[\"AB\"],"
            + "\"key\":{\"A\":\"#c:ingots/iron\",\"B\":\"minecraft:redstone\"},\"result\":{\"id\":\"mekanism:basic_energy_cube\"}}";
        JsonObj down21 = assertHelperShaped(mekPath, inlineIn, HostAbi.MC_1_21_1, "inline->1.21.1");
        check("c:ingots/iron".equals(((JsonObj) ((JsonObj) down21.get("key")).get("A")).getString("tag")), "inline tag downgraded");
        check("minecraft:redstone".equals(((JsonObj) ((JsonObj) down21.get("key")).get("B")).getString("item")), "inline item downgraded");

        // Result component patch validation & version conversion.
        JsonObj cmd21 = parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":7}}", false);
        check(cmd21 != null, "1.21.1 custom_model_data int accepted");
        check("7".equals(((JsonNum) ((JsonObj) cmd21.get("components")).get("minecraft:custom_model_data")).raw),
            "1.21.1 custom_model_data stays int 7");

        JsonObj cmd26 = parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":7}}", true);
        check(cmd26 != null, "26.1.2 custom_model_data int converted");
        JsonVal cmd26Val = ((JsonObj) cmd26.get("components")).get("minecraft:custom_model_data");
        check(cmd26Val instanceof JsonObj, "26.1.2 custom_model_data must be object, not int");
        JsonArr cmd26Floats = (JsonArr) ((JsonObj) cmd26Val).get("floats");
        check(cmd26Floats != null && cmd26Floats.items.size() == 1
            && "7".equals(((JsonNum) cmd26Floats.items.get(0)).raw),
            "26.1.2 custom_model_data converts 7 to floats:[7]");

        // Exact IEEE-754 float integer boundary for custom_model_data conversion on 26.1.2.
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":16777216}}", true) != null,
            "26.1.2 custom_model_data 2^24 accepted");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":-16777216}}", true) != null,
            "26.1.2 custom_model_data -2^24 accepted");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":16777217}}", true) == null,
            "26.1.2 custom_model_data 2^24+1 rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":-16777217}}", true) == null,
            "26.1.2 custom_model_data -2^24-1 rejected");

        // 26.1.2 object form accepted on 26.1.2, rejected on 1.21.1.
        String cmdObj = "{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":"
            + "{\"floats\":[7,1.5],\"flags\":[true],\"strings\":[\"v1\"],\"colors\":[16711680]}}}";
        check(parseResultJson(cmdObj, true) != null, "26.1.2 custom_model_data object accepted");
        check(parseResultJson(cmdObj, false) == null, "1.21.1 rejects 26.1.2 custom_model_data object");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":{\"extra\":[]}}}", true) == null,
            "26.1.2 custom_model_data unknown key rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":{\"floats\":[\"x\"]}}}", true) == null,
            "26.1.2 custom_model_data non-numeric float rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":{\"floats\":[1e39]}}}", true) == null,
            "26.1.2 custom_model_data float overflow rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_model_data\":7.0}}", false) == null,
            "1.21.1 custom_model_data non-int rejected");

        // custom_name / item_name: FLAT_CODEC on 1.21.1 only; rejected on 26.1.2.
        String vanillaComp = "{\"pattern\":[\"A\"],\"key\":{\"A\":\"minecraft:iron_ingot\"},"
            + "\"result\":{\"id\":\"mekanism:steel_casing\",\"components\":{\"minecraft:custom_name\":\"\\\"Box\\\"\"}}}";
        JsonObj vc = assertHelperShaped(mekPath, vanillaComp, HostAbi.MC_1_21_1, "vanilla custom_name 1.21.1 preserved");
        check(((JsonObj) vc.get("result")).get("components") instanceof JsonObj, "vanilla components kept");
        assertHelperShapedRejected(vanillaComp, HostAbi.MC_26_1_2, "1.21.1 custom_name rejected on 26.1.2");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_name\":\"Box\"}}", false) == null,
            "unquoted custom_name rejected on 1.21.1");

        // unbreakable, rarity, glint override, repair_cost, custom_data.
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:unbreakable\":{}}}", false) != null,
            "unbreakable empty 1.21.1");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:unbreakable\":{}}}", true) != null,
            "unbreakable empty 26.1.2");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:unbreakable\":{\"show_in_tooltip\":false}}}", false) != null,
            "unbreakable show_in_tooltip 1.21.1");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:unbreakable\":{\"show_in_tooltip\":false}}}", true) == null,
            "unbreakable show_in_tooltip rejected 26.1.2");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:rarity\":\"rare\",\"minecraft:enchantment_glint_override\":true,\"minecraft:repair_cost\":0}}", true) != null,
            "cross-version scalar components accepted");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:rarity\":\"mythic\"}}", true) == null,
            "invalid rarity rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:repair_cost\":-1}}", true) == null,
            "negative repair_cost rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"k\":\"v\",\"n\":[1,2]}}}", true) != null,
            "clean custom_data accepted");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"neoforge:x\":1}}}", false) == null,
            "loader key inside custom_data rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"list\":[{\"fabric:x\":1}]}}}", true) == null,
            "fabric key inside the first element of a list rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"fabric:x\":1}}}", true) == null,
            "fabric key inside custom_data rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"x\":null}}}", true) == null,
            "null inside custom_data rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"x\":[1,\"a\"]}}}", true) == null,
            "heterogeneous array inside custom_data rejected");
        check(parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{\"minecraft:custom_data\":{\"x\":1e400}}}", true) == null,
            "non-finite double inside custom_data rejected");

        // Removed, unvalidated, custom, removal, and duplicate normalized components rejected.
        String[] badComps = new String[] {
            "{\"enderio:conduit\":\"enderio:energy\"}",
            "{\"!enderio:conduit\":{}}",
            "{\"!minecraft:custom_model_data\":{}}",
            "{\"minecraft:fire_resistant\":{}}",
            "{\"minecraft:hide_tooltip\":{}}",
            "{\"minecraft:dyed_color\":16711680}",
            "{\"minecraft:enchantments\":{\"minecraft:sharpness\":1}}",
            "{\"minecraft:max_damage\":10}",
            "{\"minecraft:bogus\":1}",
            "{\"rarity\":\"common\",\"minecraft:rarity\":\"rare\"}"
        };
        for (int i = 0; i < badComps.length; i++) {
            String rj = "{\"id\":\"minecraft:paper\",\"components\":" + badComps[i] + "}";
            check(parseResultJson(rj, false) == null, "badComp[" + i + "] rejected 1.21.1");
            check(parseResultJson(rj, true) == null, "badComp[" + i + "] rejected 26.1.2");
        }
        JsonObj emptyComp = parseResultJson("{\"id\":\"minecraft:paper\",\"components\":{}}", true);
        check(emptyComp != null && emptyComp.get("components") == null, "empty components omitted");
    }

    private static void testRecipeSynthesizerRs2RecolorAndUpgrades() {
        // refinedstorage:recoloring copies minecraft:block_entity_data (e.g. autocrafter patterns).
        String autocrafterPath = "data/refinedstorage/recipe/coloring/white_autocrafter.json";
        String autocrafterJson = "{\"type\":\"refinedstorage:recoloring\","
            + "\"dye\":{\"tag\":\"c:dyes/white\"},"
            + "\"ingredient\":{\"tag\":\"refinedstorage:autocrafters\"},"
            + "\"result\":\"refinedstorage:white_autocrafter\"}";
        assertRejectedBoth(autocrafterPath, autocrafterJson, "rs2 recolor white_autocrafter deferred");

        String recolorPath = "data/refinedstorage/recipe/coloring/light_blue_controller.json";
        String recolorJson = "{\"type\":\"refinedstorage:recoloring\","
            + "\"dye\":{\"tag\":\"c:dyes/light_blue\"},"
            + "\"ingredient\":{\"tag\":\"refinedstorage:controllers\"},"
            + "\"result\":\"refinedstorage:controller\"}";
        assertRejectedBoth(recolorPath, recolorJson, "rs2 recolor controller deferred");

        String recolorAlias = "{\"type\":\"refinedstorage:recoloring\",\"input\":{\"tag\":\"refinedstorage:cables\"},"
            + "\"dye\":{\"tag\":\"c:dyes/red\"},\"result\":{\"id\":\"refinedstorage:red_cable\"}}";
        assertRejectedBoth(recolorPath, recolorAlias, "rs2 recolor input alias deferred");

        // Storage disk/block upgrades transfer the storage link and return the old part in remainders.
        assertRejectedBoth("data/refinedstorage/recipe/4k_storage_disk_upgrade.json",
            "{\"type\":\"refinedstorage:storage_disk_upgrade\",\"to\":\"4k\"}", "rs2 4k disk upgrade deferred");
        assertRejectedBoth("data/refinedstorage/recipe/64k_storage_disk_upgrade.json",
            "{\"type\":\"refinedstorage:storage_disk_upgrade\",\"to\":\"64k\"}", "rs2 64k disk upgrade deferred");
        assertRejectedBoth("data/refinedstorage/recipe/16k_storage_block_upgrade.json",
            "{\"type\":\"refinedstorage:storage_block_upgrade\",\"to\":\"16k\"}", "rs2 16k block upgrade deferred");
        assertRejectedBoth("data/refinedstorage/recipe/256b_fluid_storage_disk_upgrade.json",
            "{\"type\":\"refinedstorage:fluid_storage_disk_upgrade\",\"to\":\"256b\"}", "rs2 256b fluid disk deferred");
        assertRejectedBoth("data/refinedstorage/recipe/4096b_fluid_storage_block_upgrade.json",
            "{\"type\":\"refinedstorage:fluid_storage_block_upgrade\",\"to\":\"4096b\"}", "rs2 4096b fluid block deferred");

        String badUpgPath = "data/refinedstorage/recipe/bad_upgrade.json";
        assertRejectedBoth(badUpgPath, "{\"type\":\"refinedstorage:storage_disk_upgrade\",\"to\":\"1k\"}", "1k base tier");
        assertRejectedBoth(badUpgPath, "{\"type\":\"refinedstorage:storage_disk_upgrade\",\"to\":\"creative\"}", "creative tier");
        assertRejectedBoth(badUpgPath, "{\"type\":\"refinedstorage:fluid_storage_disk_upgrade\",\"to\":\"64b\"}", "64b base tier");
        assertRejectedBoth(badUpgPath, "{\"type\":\"refinedstorage:storage_block_upgrade\",\"to\":\"128k\"}", "unknown tier");
        assertRejectedBoth(badUpgPath, "{\"type\":\"refinedstorage:storage_disk_upgrade\"}", "missing to");

        // Enchanted book upgrades share EKE/BUB/EEE and require exact enchantment/level matching.
        String silkPath = "data/refinedstorage/recipe/silk_touch_upgrade.json";
        assertRejectedBoth(silkPath,
            "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"enchantment\":\"minecraft:silk_touch\",\"result\":{\"id\":\"refinedstorage:silk_touch_upgrade\"}}",
            "rs2 silk_touch deferred");
        assertRejectedBoth("data/refinedstorage/recipe/fortune_1_upgrade.json",
            "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"enchantment\":\"minecraft:fortune\",\"level\":1,\"result\":{\"id\":\"refinedstorage:fortune_1_upgrade\"}}",
            "rs2 fortune_1 deferred");
        assertRejectedBoth("data/refinedstorage/recipe/fortune_3_upgrade.json",
            "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"enchantment\":\"minecraft:fortune\",\"level\":3,\"result\":{\"id\":\"refinedstorage:fortune_3_upgrade\"}}",
            "rs2 fortune_3 deferred");
        String explicitBook = "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"enchantment\":\"minecraft:fortune\",\"level\":2,"
            + "\"pattern\":[\"EKE\",\"BUB\",\"EEE\"],\"key\":{\"E\":\"refinedstorage:quartz_enriched_iron\","
            + "\"K\":\"minecraft:enchanted_book\",\"B\":\"minecraft:bookshelf\",\"U\":\"refinedstorage:upgrade\"},"
            + "\"result\":{\"id\":\"refinedstorage:fortune_2_upgrade\"}}";
        assertRejectedBoth("data/refinedstorage/recipe/fortune_2_upgrade.json", explicitBook, "rs2 explicit book grid deferred");
        assertRejectedBoth(silkPath, "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"enchantment\":\"minecraft:fortune\",\"level\":0,\"result\":{\"id\":\"refinedstorage:fortune_1_upgrade\"}}", "level 0");
        assertRejectedBoth(silkPath, "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"enchantment\":\"neoforge:bad\",\"result\":{\"id\":\"refinedstorage:fortune_1_upgrade\"}}", "blocked enchant ns");
        assertRejectedBoth(silkPath, "{\"type\":\"refinedstorage:upgrade_with_enchanted_book\",\"result\":{\"id\":\"refinedstorage:fortune_1_upgrade\"}}", "missing enchant");
    }

    private static void testRecipeSynthesizerLaserioAndConditions() {
        // laserio:cardclear extracts slot 0 and returns the modified card in getRemainingItems.
        String chemPath = "data/laserio/recipe/card_chemical_nbtclear.json";
        String chemJson = "{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"mekanism\"}],"
            + "\"type\":\"laserio:cardclear\",\"category\":\"misc\",\"group\":\"laserio\","
            + "\"ingredients\":[{\"item\":\"laserio:card_chemical\"}],"
            + "\"result\":{\"count\":1,\"id\":\"laserio:card_chemical\"}}";
        assertRejectedBoth(chemPath, chemJson, "cardclear chemical deferred");
        String[] cardIds = new String[] { "card_item", "card_fluid", "card_energy", "card_redstone" };
        for (int i = 0; i < cardIds.length; i++) {
            String cid = cardIds[i];
            String cp = "data/laserio/recipe/" + cid + "_nbtclear.json";
            String cj = "{\"type\":\"laserio:cardclear\",\"category\":\"misc\",\"group\":\"laserio\","
                + "\"ingredients\":[{\"item\":\"laserio:" + cid + "\"}],"
                + "\"result\":{\"count\":1,\"id\":\"laserio:" + cid + "\"}}";
            assertRejectedBoth(cp, cj, "cardclear " + cid + " deferred");
        }

        // Three-valued fail-closed condition evaluation helper.
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"curios\"}]}"), "curios rejected");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"computercraft\"}]}"), "computercraft rejected");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"ae2\"}]}"), "ae2 rejected");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"patchouli\"}]}"), "patchouli rejected");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:not\",\"value\":{\"type\":\"neoforge:tag_empty\",\"tag\":\"c:ingots/unobtainium\"}}]}"), "not(tag_empty) fail-closed");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"mekanism:mod_version_loaded\",\"modid\":\"mekanism\",\"version\":\"10.0\"}]}"), "unknown condition fail-closed");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:false\"}]}"), "false condition");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:and\",\"values\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"mekanism\"},{\"type\":\"neoforge:mod_loaded\",\"modid\":\"curios\"}]}]}"), "and false");
        check(!evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:or\",\"values\":[]}]}"), "empty or false");
        check(!evalConditionsJson("{\"fabric:load_conditions\":[{\"condition\":\"fabric:all_mods_loaded\"}]}"), "fabric conditions rejected");
        check(!evalConditionsJson("{\"neoforge:unknown_directive\":true}"), "unknown top-level loader key rejected");

        check(evalConditionsJson("{\"neoforge:conditions\":[{\"type\":\"neoforge:true\"},{\"type\":\"neoforge:not\",\"value\":{\"type\":\"neoforge:mod_loaded\",\"modid\":\"curios\"}},{\"type\":\"neoforge:or\",\"values\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"ae2\"},{\"type\":\"neoforge:mod_loaded\",\"modid\":\"marrow\"}]}]}"), "compound true conditions");
        check(evalConditionsJson("{\"forge:conditions\":[{\"type\":\"forge:mod_loaded\",\"modid\":\"minecraft\"}]}"), "legacy forge condition accepted");
    }

    private static void testRecipeSynthesizerIngredientsAndRejections() {
        String p = "data/mekanism/recipe/test.json";

        // neoforge:compound with items + deduplication.
        String compItems = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:compound\",\"children\":[{\"item\":\"minecraft:coal\"},{\"item\":\"minecraft:charcoal\"},{\"item\":\"minecraft:coal\"}]}},"
            + "\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        JsonObj ci21 = assertHelperShaped(p, compItems, HostAbi.MC_1_21_1, "compound items 1.21.1");
        checkEq(2, ((JsonArr) ((JsonObj) ci21.get("key")).get("A")).items.size(), "compound deduped to 2");
        assertHelperShaped(p, compItems, HostAbi.MC_26_1_2, "compound items 26.1.2");

        // neoforge:compound mixing item + tag: valid on 1.21.1, rejected on 26.1.2 (HolderSetCodec rule).
        String compMixed = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:compound\",\"children\":[{\"item\":\"minecraft:coal\"},{\"tag\":\"c:gems/quartz\"}]}},"
            + "\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        assertHelperShaped(p, compMixed, HostAbi.MC_1_21_1, "compound mixed 1.21.1");
        assertHelperShapedRejected(compMixed, HostAbi.MC_26_1_2, "compound mixed rejected on 26.1.2");

        // neoforge:compound with single tag collapses cleanly on 26.1.2.
        String compSingleTag = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:compound\",\"children\":[{\"tag\":\"c:ingots/iron\"}]}},"
            + "\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        JsonObj cst26 = assertHelperShaped(p, compSingleTag, HostAbi.MC_26_1_2, "compound single tag 26.1.2");
        check("#c:ingots/iron".equals(((JsonObj) cst26.get("key")).getString("A")), "single tag unwrapped");

        // neoforge:difference item-only vs tag vs empty remainder.
        String diffItems = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:difference\",\"base\":[{\"item\":\"minecraft:coal\"},{\"item\":\"minecraft:charcoal\"}],"
            + "\"subtracted\":{\"item\":\"minecraft:coal\"}}},\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        JsonObj di26 = assertHelperShaped(p, diffItems, HostAbi.MC_26_1_2, "difference items 26.1.2");
        check("minecraft:charcoal".equals(((JsonObj) di26.get("key")).getString("A")), "difference leaves charcoal");
        String diffTag = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:difference\",\"base\":{\"tag\":\"c:ingots\"},\"subtracted\":{\"item\":\"minecraft:iron_ingot\"}}},"
            + "\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        assertHelperShapedRejected(diffTag, HostAbi.MC_1_21_1, "difference with tag rejected");
        String diffEmpty = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:difference\",\"base\":{\"item\":\"minecraft:coal\"},\"subtracted\":{\"item\":\"minecraft:coal\"}}},"
            + "\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        assertHelperShapedRejected(diffEmpty, HostAbi.MC_1_21_1, "empty difference rejected");

        // neoforge:intersection item-only vs empty vs tag.
        String interItems = "{\"pattern\":[\"A\"],\"key\":{\"A\":{"
            + "\"type\":\"neoforge:intersection\",\"children\":[[{\"item\":\"minecraft:coal\"},{\"item\":\"minecraft:charcoal\"}],"
            + "[{\"item\":\"minecraft:charcoal\"},{\"item\":\"minecraft:stick\"}]]}},\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        JsonObj ii26 = assertHelperShaped(p, interItems, HostAbi.MC_26_1_2, "intersection items 26.1.2");
        check("minecraft:charcoal".equals(((JsonObj) ii26.get("key")).getString("A")), "intersection leaves charcoal");
        assertHelperShapedRejected("{\"pattern\":[\"A\"],\"key\":{\"A\":{\"type\":\"neoforge:tag_empty\",\"tag\":\"c:ingots/iron\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}", HostAbi.MC_1_21_1, "tag_empty ingredient rejected");
        assertHelperShapedRejected("{\"pattern\":[\"A\"],\"key\":{\"A\":{\"type\":\"enderio:conduit\",\"conduit_type\":\"enderio:chemical\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}", HostAbi.MC_1_21_1, "custom conduit ingredient rejected");

        // Unsupported serializers stay null.
        assertRejected("data/mekanism/recipe/crushing/bio_fuel.json",
            "{\"type\":\"mekanism:crushing\",\"input\":{\"item\":\"minecraft:apple\"},\"output\":{\"id\":\"mekanism:bio_fuel\",\"count\":4}}",
            HostAbi.MC_1_21_1, "mekanism:crushing");
        assertRejected("data/enderio/recipe/alloy_smelting/bronze.json",
            "{\"type\":\"enderio:alloy_smelting\",\"energy\":3200,\"inputs\":[],\"output\":{\"id\":\"mekanism:ingot_bronze\"}}",
            HostAbi.MC_1_21_1, "enderio:alloy_smelting");
        assertRejected(p, "{\"type\":\"minecraft:crafting_shaped\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"minecraft:torch\"}}",
            HostAbi.MC_1_21_1, "already vanilla shaped");
        assertRejected(p, "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[{\"item\":\"minecraft:oak_log\"}],\"result\":{\"id\":\"minecraft:oak_planks\",\"count\":4}}",
            HostAbi.MC_1_21_1, "already vanilla shapeless");
        assertRejected(p, "{\"type\":\"mekanism:bin_extract\",\"category\":\"misc\"}", HostAbi.MC_1_21_1, "bin_extract");
        assertRejected(p, "{\"type\":\"mekanism:clear_configuration\",\"category\":\"misc\"}", HostAbi.MC_1_21_1, "clear_configuration");
        assertRejected("data/enderio/recipes/darksteel_upgrade.json", "{\"type\":\"enderio:dark_steel_upgrade\"}", HostAbi.MC_1_21_1, "dark_steel_upgrade");

        // Blocked output and ingredient namespaces + air.
        String[] blockedIds = new String[] { "neoforge:ingot", "forge:ingot", "curios:ring", "fabric:gear", "minecraft:air", "air",
            "Mekanism:ingot", "mek anism:ingot", "mekanism{:ingot", ":ingot", "mekanism:", "a:b:c" };
        for (int i = 0; i < blockedIds.length; i++) {
            String bid = blockedIds[i];
            assertHelperShapedRejected("{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"" + bid + "\"}}", HostAbi.MC_1_21_1, "blocked result " + bid);
            assertHelperShapedRejected("{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"" + bid + "\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}", HostAbi.MC_1_21_1, "blocked ing " + bid);
        }

        // Blocked/invalid paths and mcVersion.
        check(VanillaRecipeSynthesizer.isRecipePath("data/mekanism/recipe/x.json"), "valid recipe path");
        check(VanillaRecipeSynthesizer.isRecipePath("recipe/test.json"), "valid relative recipe path");
        String[] badPaths = new String[] {
            null, "", "data/neoforge/recipe/x.json", "data/forge/recipe/x.json",
            "data/curios/recipe/x.json", "data/mekanism/loot_table/x.json",
            "assets/mekanism/models/item/x.json", "data/mekanism/recipe/.json",
            "data/mekanism/recipe/../x.json"
        };
        String validSimple = "{\"type\":\"mekanism:mek_data\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}";
        for (int i = 0; i < badPaths.length; i++) {
            check(!VanillaRecipeSynthesizer.isRecipePath(badPaths[i]), "badPath[" + i + "]");
            assertRejected(badPaths[i], validSimple, HostAbi.MC_1_21_1, "badPath[" + i + "] trySynthesize");
        }
        assertRejected(p, validSimple, HostAbi.MC_1_7_10, "mc 1.7.10");
        assertRejected(p, validSimple, 0, "mc 0");
        assertRejected(p, validSimple, -1, "mc -1");

        // UTF-8 BOM accepted by decoder; malformed bytes rejected without throwing.
        byte[] validBytes = validSimple.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[validBytes.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(validBytes, 0, withBom, 3, validBytes.length);
        check(validSimple.equals(VanillaRecipeSynthesizer.decodeStrictUtf8(withBom)), "UTF-8 BOM decoded");
        check(VanillaRecipeSynthesizer.decodeStrictUtf8(new byte[] { (byte) 0xFF, (byte) 0xFE }) == null, "bad UTF-8 rejected");
        check(VanillaRecipeSynthesizer.trySynthesizeVanilla(p, withBom, HostAbi.MC_1_21_1) == null, "BOM deferred mek_data");
        check(VanillaRecipeSynthesizer.trySynthesizeVanilla(p, new byte[] { (byte) 0xFF, (byte) 0xFE }, HostAbi.MC_1_21_1) == null, "bad UTF-8 trySynthesize rejected");
        check(VanillaRecipeSynthesizer.trySynthesizeVanilla(p, new byte[0], HostAbi.MC_1_21_1) == null, "empty bytes rejected");
        check(VanillaRecipeSynthesizer.trySynthesizeVanilla(p, null, HostAbi.MC_1_21_1) == null, "null bytes rejected");

        // Malformed JSON and schema edge cases.
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 200; i++) { deep.append("{\"a\":"); }
        deep.append("1");
        for (int i = 0; i < 200; i++) { deep.append("}"); }
        String[] badJsons = new String[] {
            "{not json",
            "[]",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"},}",
            "{\"type\":\"mekanism:mek_data\",\"type\":\"mekanism:mek_data\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"group\":\"\\uD800\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            deep.toString(),
            "{\"pattern\":[\"AA\",\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\",\"A\",\"A\",\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"AAAA\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"   \"],\"key\":{},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\" A \"],\"key\":{\" \":{\"item\":\"minecraft:stick\"},\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"},\"B\":{\"item\":\"minecraft:coal\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"AB\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"AA\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\",\"tag\":\"c:rods\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\",\"extra\":1}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":[[\"minecraft:stick\"]]},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":[]},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\",\"count\":0}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\",\"count\":100}}",
            "{\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\",\"count\":1.5}}",
            "{\"category\":\"bogus\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"show_notification\":\"yes\",\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}",
            "{\"group\":123,\"pattern\":[\"A\"],\"key\":{\"A\":{\"item\":\"minecraft:stick\"}},\"result\":{\"id\":\"mekanism:steel_casing\"}}"
        };
        for (int i = 0; i < badJsons.length; i++) {
            assertHelperShapedRejected(badJsons[i], HostAbi.MC_1_21_1, "badJson[" + i + "]");
            assertRejected(p, badJsons[i], HostAbi.MC_1_21_1, "badJson[" + i + "] trySynthesize");
        }
        assertHelperShapelessRejected("{\"ingredients\":[],\"result\":{\"id\":\"laserio:card_item\"}}", HostAbi.MC_1_21_1, "empty shapeless");
        assertHelperShapelessRejected("{\"ingredients\":[\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\",\"minecraft:stick\"],\"result\":{\"id\":\"laserio:card_item\"}}", HostAbi.MC_1_21_1, "10-item shapeless");
    }

    private static void testRecipeSynthesizerUpstreamCorpusProbe() throws IOException {
        String override = System.getProperty("marrow.upstream.jars.dir");
        File upDir;
        if (override != null && !override.isEmpty()) {
            upDir = new File(override);
        } else {
            String tmp = System.getProperty("java.io.tmpdir", "");
            if (tmp.isEmpty()) {
                return;
            }
            upDir = new File(new File(tmp), "opencode" + File.separator + "live-all17-v2" + File.separator + "upstream");
        }
        File[] jars = upDir.isDirectory() ? upDir.listFiles() : null;
        if (jars == null || jars.length == 0) {
            System.out.println("[VanillaRecipeSynthesizer] corpus probe skipped (upstream jars not present)");
            return;
        }
        Arrays.sort(jars, new Comparator<File>() {
            @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        Set<String> deferredCustomTypes = new HashSet<String>(Arrays.asList(
            "mekanism:mek_data",
            "enderio:shaped_entity_storage",
            "laserio:cardclear",
            "refinedstorage:recoloring",
            "refinedstorage:storage_disk_upgrade",
            "refinedstorage:storage_block_upgrade",
            "refinedstorage:fluid_storage_disk_upgrade",
            "refinedstorage:fluid_storage_block_upgrade",
            "refinedstorage:upgrade_with_enchanted_book"
        ));
        int jarCount = 0;
        int totalRecipes = 0;
        int synth21 = 0;
        int synth26 = 0;
        int excluded = 0;
        Map<String, Integer> byType = new TreeMap<String, Integer>();
        Map<String, Integer> excludedByType = new TreeMap<String, Integer>();
        for (int i = 0; i < jars.length; i++) {
            File jar = jars[i];
            if (!jar.isFile() || !jar.getName().endsWith(".jar")) {
                continue;
            }
            jarCount++;
            try (ZipFile zf = new ZipFile(jar)) {
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName();
                    if (!name.startsWith("data/") || !name.endsWith(".json")) {
                        continue;
                    }
                    int sep = name.indexOf('/', 5);
                    if (sep <= 5) {
                        continue;
                    }
                    String rel = name.substring(sep + 1);
                    if (!rel.startsWith("recipe/") && !rel.startsWith("recipes/")) {
                        continue;
                    }
                    long declaredSize = entry.getSize();
                    if (declaredSize > 4 * 1024 * 1024) {
                        continue;
                    }
                    byte[] raw;
                    try (InputStream in = zf.getInputStream(entry)) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
                        byte[] buf = new byte[4096];
                        int n;
                        int total = 0;
                        while ((n = in.read(buf)) >= 0) {
                            total += n;
                            check(total <= 4 * 1024 * 1024, "oversized recipe entry " + name);
                            baos.write(buf, 0, n);
                        }
                        raw = baos.toByteArray();
                    }
                    totalRecipes++;
                    String rawText = new String(raw, StandardCharsets.UTF_8);
                    JsonVal rawVal = VanillaRecipeSynthesizer.parseStrictJson(rawText);
                    String srcType = (rawVal instanceof JsonObj) ? ((JsonObj) rawVal).getString("type") : null;

                    byte[] out21 = VanillaRecipeSynthesizer.trySynthesizeVanilla(name, raw, HostAbi.MC_1_21_1);
                    byte[] out26 = VanillaRecipeSynthesizer.trySynthesizeVanilla(name, raw, HostAbi.MC_26_1_2);
                    check((out21 == null) == (out26 == null), "1.21.1/26.1.2 parity mismatch for " + name);
                    if (srcType != null && deferredCustomTypes.contains(srcType)) {
                        check(out21 == null && out26 == null, "stateful custom serializer must be excluded: " + name);
                        excluded++;
                        Integer prev = excludedByType.get(srcType);
                        excludedByType.put(srcType, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
                    }
                    if (out21 != null) {
                        synth21++;
                        String t21 = new String(out21, StandardCharsets.UTF_8);
                        check(t21.indexOf("neoforge:") < 0 && t21.indexOf("forge:") < 0 && t21.indexOf("curios:") < 0,
                            "corpus 1.21.1 loader token in " + name);
                        JsonVal p21 = VanillaRecipeSynthesizer.parseStrictJson(t21);
                        check(p21 instanceof JsonObj, "corpus 1.21.1 strict json " + name);
                        check(VirtualPackV2.isSafeVanillaServerData(name, out21), "corpus 1.21.1 safe " + name);
                        assertVersionIngredientShape((JsonObj) p21, false, "corpus 1.21.1 " + name);
                        if (srcType != null) {
                            Integer prev = byType.get(srcType);
                            byType.put(srcType, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
                            check(!"mekanism:crushing".equals(srcType) && !"enderio:alloy_smelting".equals(srcType),
                                "machine recipe must not be synthesized: " + name);
                        }
                    }
                    if (out26 != null) {
                        synth26++;
                        String t26 = new String(out26, StandardCharsets.UTF_8);
                        check(t26.indexOf("neoforge:") < 0 && t26.indexOf("forge:") < 0 && t26.indexOf("curios:") < 0,
                            "corpus 26.1.2 loader token in " + name);
                        JsonVal p26 = VanillaRecipeSynthesizer.parseStrictJson(t26);
                        check(p26 instanceof JsonObj, "corpus 26.1.2 strict json " + name);
                        check(VirtualPackV2.isSafeVanillaServerData(name, out26), "corpus 26.1.2 safe " + name);
                        assertVersionIngredientShape((JsonObj) p26, true, "corpus 26.1.2 " + name);
                    }
                }
            }
        }
        System.out.println("[VanillaRecipeSynthesizer] corpus jars=" + jarCount
            + " total=" + totalRecipes + " synth21=" + synth21 + " synth26=" + synth26
            + " excluded=" + excluded + " byType=" + byType + " excludedByType=" + excludedByType);
        check(jarCount >= 7, "expected at least 7 upstream jars, got " + jarCount);
        checkEq(0, synth21, "expected 0 synthesized stateful recipes for 1.21.1");
        checkEq(0, synth26, "expected 0 synthesized stateful recipes for 26.1.2");
        checkEq(428, excluded, "expected all 428 stateful/remainder/component-matching custom recipes excluded");
        checkEq(86, excludedByType.get("mekanism:mek_data").intValue(), "excluded mekanism:mek_data");
        checkEq(1, excludedByType.get("enderio:shaped_entity_storage").intValue(), "excluded enderio:shaped_entity_storage");
        checkEq(5, excludedByType.get("laserio:cardclear").intValue(), "excluded laserio:cardclear");
        checkEq(320, excludedByType.get("refinedstorage:recoloring").intValue(), "excluded refinedstorage:recoloring");
        checkEq(3, excludedByType.get("refinedstorage:storage_disk_upgrade").intValue(), "excluded storage_disk_upgrade");
        checkEq(3, excludedByType.get("refinedstorage:storage_block_upgrade").intValue(), "excluded storage_block_upgrade");
        checkEq(3, excludedByType.get("refinedstorage:fluid_storage_disk_upgrade").intValue(), "excluded fluid_storage_disk_upgrade");
        checkEq(3, excludedByType.get("refinedstorage:fluid_storage_block_upgrade").intValue(), "excluded fluid_storage_block_upgrade");
        checkEq(4, excludedByType.get("refinedstorage:upgrade_with_enchanted_book").intValue(), "excluded upgrade_with_enchanted_book");
    }

    private static final class CraftingMenu {}
    private static final class InventoryMenu {}

    private static void testIsGenuineVanillaContainerMenuGating() throws Exception {
        Object craft = new CraftingMenu();
        Object inv = new InventoryMenu();
        Object unknown = new Object();
        SymbolTable syms = SymbolTable.identity(SymbolTable.MC_26_1_2);
        check(!VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            craft, inv, true, true, true, syms), "marrowScreenOpen rejects CraftingMenu");
        check(!VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            null, inv, false, true, true, syms), "null menu rejected");
        check(!VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            unknown, inv, false, true, true, syms), "unknown menu rejected");
        check(!VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            new PortMirrorContainer(0, 0, 0, 0, 0, 1, 0), inv, false, true, true, syms),
            "PortMirrorContainer proxy rejected");
        check(VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            inv, inv, false, false, true, syms) == false,
            "InventoryMenu rejected when checkClientScreenForInventory && !vanillaScreenOpen");
        // Verify classify with explicit SymbolTable mapping.
        SymbolTable mapped = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Arrays.asList(
            clsEntry("net/minecraft/world/inventory/CraftingMenu", CraftingMenu.class.getName().replace('.', '/')),
            clsEntry("net/minecraft/world/inventory/InventoryMenu", InventoryMenu.class.getName().replace('.', '/'))
        )));
        check(VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            craft, inv, false, false, true, mapped), "CraftingMenu allowed when !marrowScreenOpen");
        check(!VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            craft, inv, true, true, true, mapped), "CraftingMenu rejected when marrowScreenOpen");
        check(!VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            inv, inv, false, false, true, mapped), "InventoryMenu rejected without vanilla screen on client");
        check(VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            inv, inv, false, true, true, mapped), "InventoryMenu allowed when vanilla screen open");
        check(VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
            inv, inv, false, false, false, mapped), "InventoryMenu allowed when client screen check disabled");
    }
}
