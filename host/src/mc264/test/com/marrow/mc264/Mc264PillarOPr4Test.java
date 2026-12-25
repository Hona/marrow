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