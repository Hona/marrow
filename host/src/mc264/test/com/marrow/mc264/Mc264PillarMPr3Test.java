package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Unit tests for Pillar M PR 3: {@code MENB} projectile kinds/flags, {@code MEXT} {@code MPRJ}/{@code MIT2}/{@code MIAM}
 * constants, {@code MPJ1} {@code .ProjectileEvent} offset alignment, {@code CombatEntityCodec} 502..505,
 * {@code CRF1} brewing sub-kinds, velocity bounce reflection, extra supported enchantments,
 * {@code ED_FLAG_IS_PASSENGER}, and 26.4.1 canonical vanilla effects 40/41.
 */
public final class Mc264PillarMPr3Test {
    private static int checks;
    private Mc264PillarMPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr3Test] FAIL: " + msg);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-5d; }

    public static void main(String[] args) {
        check(EntityBase.KIND_ARROW == 2 && EntityBase.KIND_THROWN_WEAPON == 3 && EntityBase.KIND_FUSED_THROWN == 4, "MENB kinds");
        check(EntityBase.KIND_MAX >= 4 && EntityBase.FLAGS_MASK == 0x3F, "MENB max/mask");
        check(McntExtDir.MPRJ_MAGIC == 0x4A52_504D && McntExtDir.STRIDE_PROJ_EXTRA == 40, "MPRJ");
        check(McntExtDir.MIT2_MAGIC == 0x3254_494D && McntExtDir.STRIDE_ITEM_EXT2 == 64, "MIT2");
        check(McntExtDir.MIAM_MAGIC == 0x4D41_494D && McntExtDir.STRIDE_ITEM_ATTR_MOD == 48, "MIAM");
        check(ItemExtras.FLAG_CAN_SWEEP == (1 << 15) && ItemExtras.FLAG_EXPLICIT_START_USE == (1 << 16), "MITX 15/16");
        check(ServerEventCodec.ED_FLAG_IS_PASSENGER == (1 << 13), "ED_FLAG_IS_PASSENGER");
        check(PlayerOpsCodec.SUB_ENTITY_SET_INVULN_TIME == 28
            && PlayerOpsCodec.SUB_PLAYER_RESET_ATTACK_STRENGTH == 29, "SUB 28..29");
        check(CombatEntityCodec.SYNC_OP_SPAWN_PROJECTILE_EX == 503
            && CombatEntityCodec.SYNC_OP_PROJECTILE_SET_STATE == 504
            && CombatEntityCodec.SYNC_OP_PLAYER_ATTACK_STRENGTH == 505
            && CombatEntityCodec.SYNC_OP_PLAYER_START_USING_ITEM == 506, "SYNC_OP 503..506");
        check(HostCoreRuntime.EXT_HOOK_ID_PROJECTILE_EVENT == 12, "EXT_HOOK_ID_PROJECTILE_EVENT");
        check(HostCoreRuntime.PROJECTILE_EVENT_MAGIC == 0x314A_504D, "MPJ1 magic");
        check(HostAbi.HF_COMBAT_LOOT_OUT_AMT - HostAbi.HF_COMBAT_LOOT_MAILBOX == 28L, "MPJ1 out_damage aligns with OUT_AMT");
        check(HostCallCodec.CRAFT_KIND_CRAFTING == 0 && HostCallCodec.CRAFT_KIND_BREWING == 1
            && HostCallCodec.CRAFT_KIND_BREW_TAKE == 2, "CRAFT_KIND");
        check("minecraft:breath_of_the_nautilus".equals(HostCoreRuntime.canonicalVanillaEffectId(40)), "effect 40");
        check("minecraft:freezing".equals(HostCoreRuntime.canonicalVanillaEffectId(41)), "effect 41");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_SKELETON, true), "server hooks AbstractSkeleton");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RANGED_BOW_ATTACK_GOAL, true), "server hooks RangedBowAttackGoal");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_POTION_SLOT, true), "server hooks PotionSlot");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, true),
            "server hooks BrewingStandBlockEntity");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, false, false, false),
            "base client hooks BrewingStandBlockEntity");

        // Bounce reflection across X/Y/Z axes (Direction.<clinit> requires commons-lang3 from runtime CP).
        boolean hasRuntimeCp = false;
        try {
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            hasRuntimeCp = true;
        } catch (ClassNotFoundException ignored) {}
        if (hasRuntimeCp) {
            Vec3 rY = Mc264Projectiles.reflectVelocity(new Vec3(1.0d, -2.0d, 0.5d), Direction.UP, 0.5f);
            check(near(rY.x, 0.8d) && near(rY.y, 1.0d) && near(rY.z, 0.4d), "reflect Y");
            Vec3 rX = Mc264Projectiles.reflectVelocity(new Vec3(2.0d, 1.0d, -1.0d), Direction.WEST, 0.25f);
            check(near(rX.x, -0.5d) && near(rX.y, 0.8d) && near(rX.z, -0.8d), "reflect X");
        }

        boolean hasBootstrapCp = false;
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarMPr3Test.class.getClassLoader());
            Class.forName("org.slf4j.LoggerFactory", false, Mc264PillarMPr3Test.class.getClassLoader());
            hasBootstrapCp = true;
        } catch (ClassNotFoundException ignored) {}
        if (hasBootstrapCp) {
            BrewRuntimeChecks.run();
        }

        // Extra supported enchantments (Loyalty) + reset.
        long jav = Xxh64.hash("spartanweaponry:iron_javelin");
        long loy = Xxh64.hash("minecraft:loyalty");
        long rip = Xxh64.hash("minecraft:riptide");
        Mc264BlockEntityNbt.resetExtraSupportedEnchants();
        try {
            Mc264BlockEntityNbt.registerExtraSupportedEnchants(jav, "minecraft:loyalty", false);
            check(Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, false), "loyalty supported");
            check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, true), "loyalty not primary unless flagged");
            check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, rip, false), "riptide not granted");
            Mc264BlockEntityNbt.registerExtraSupportedEnchants(jav, "minecraft:loyalty", true);
            check(Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, true), "loyalty primary when flagged");
        } finally {
            Mc264BlockEntityNbt.resetExtraSupportedEnchants();
        }
        check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, false), "extra enchants cleared on reset");

        // Full 100% armor pierce returns unreduced damage without calling CombatRules.
        check(near(Mc264Projectiles.splitArmorPierce(null, 10.0f, null, 20.0f, 8.0f, 1.0f), 10.0f), "100% armor pierce");

        System.out.println("[Mc264PillarMPr3Test] PASS (" + checks + " checks, bootstrapCp=" + hasBootstrapCp + ")");
    }

    /** Isolated so compile-only {@code MARROW_MC264_CP} runs never load {@code Bootstrap} or {@code ItemStack}. */
    private static final class BrewRuntimeChecks {
        private BrewRuntimeChecks() {}

        private static final class CountingStand extends net.minecraft.world.level.block.entity.BrewingStandBlockEntity {
            int dirtyCalls;

            CountingStand(net.minecraft.core.BlockPos pos) {
                super(pos, net.minecraft.world.level.block.Blocks.BREWING_STAND.defaultBlockState());
            }

            @Override
            public void setChanged() {
                dirtyCalls++;
                super.setChanged();
            }
        }

        private static net.minecraft.world.item.ItemStack xpBook(int count, int xp, String owner) {
            net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(
                net.minecraft.world.item.Items.BOOK, count);
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putInt("xp", xp);
            tag.putString("owner", owner);
            st.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                net.minecraft.world.item.component.CustomData.of(tag));
            return st;
        }

        private static int readXp(net.minecraft.world.item.ItemStack st) {
            net.minecraft.world.item.component.CustomData cd =
                st.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            return cd == null ? -1 : cd.copyTag().getIntOr("xp", -1);
        }

        private static String readOwner(net.minecraft.world.item.ItemStack st) {
            net.minecraft.world.item.component.CustomData cd =
                st.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            return cd == null ? "" : cd.copyTag().getStringOr("owner", "");
        }

        private static net.minecraft.world.item.ItemStack tagged(
            net.minecraft.world.item.Item item, int count, String key, int val
        ) {
            net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(item, count);
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putInt(key, val);
            st.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                net.minecraft.world.item.component.CustomData.of(tag));
            return st;
        }

        private static int readIntTag(net.minecraft.world.item.ItemStack st, String key) {
            net.minecraft.world.item.component.CustomData cd =
                st.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            return cd == null ? 0 : cd.copyTag().getIntOr(key, 0);
        }

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            testDecodeBrewEvalWithMcp1(worldLookup);
            testApplyBrewSequentialAndClear();
            testApplyBrewEmptyRemainders();
            testApplyBrewStackedReagent();
            testApplyBrewMixedAndNoOp();
        }

        private static void testDecodeBrewEvalWithMcp1(net.minecraft.core.HolderLookup.Provider lookup) {
            java.util.Map<Long, net.minecraft.world.item.Item> byHash = new java.util.HashMap<>();
            for (net.minecraft.world.item.Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
                net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
                if (id != null) {
                    byHash.put(Xxh64.hash(id.toString()), item);
                }
            }
            com.marrow.hostcore.HostDiagRing diag = new com.marrow.hostcore.HostDiagRing(64, 0L);
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> lookup, byHash::get, diag);
            com.marrow.hostcore.ComponentInternBridge bridge = new com.marrow.hostcore.ComponentInternBridge();

            long bookH = Xxh64.hash("minecraft:book");
            long xpBottleH = Xxh64.hash("minecraft:experience_bottle");
            long paperH = Xxh64.hash("minecraft:paper");

            net.minecraft.world.item.ItemStack book15 = xpBook(1, 15, "alex");
            book15.set(net.minecraft.core.component.DataComponents.ITEM_NAME,
                net.minecraft.network.chat.Component.literal("XP Tome"));
            int meta15 = bridge.internStack(book15, ser);
            check(meta15 != com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
                && meta15 != com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, "interned book MCP1");

            java.util.function.Function<HostCallCodec.CraftStack, net.minecraft.world.item.ItemStack> builder = cs -> {
                if (cs == null || cs.isEmpty()
                    || cs.metaId() == com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID) {
                    return net.minecraft.world.item.ItemStack.EMPTY;
                }
                net.minecraft.world.item.Item item = byHash.get(cs.itemHash());
                if (item == null) return net.minecraft.world.item.ItemStack.EMPTY;
                if (cs.metaId() == com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY) {
                    return new net.minecraft.world.item.ItemStack(item, cs.count());
                }
                byte[] mcp1 = bridge.lookupBytes(cs.metaId());
                if (mcp1 == null) return net.minecraft.world.item.ItemStack.EMPTY;
                net.minecraft.world.item.ItemStack dec = ser.decodeStack(item, cs.count(), cs.metaId(), mcp1);
                return dec == null ? net.minecraft.world.item.ItemStack.EMPTY : dec;
            };

            HostCallCodec.CraftStack outCs = new HostCallCodec.CraftStack(xpBottleH, 1, 0);

            // Unmatched.
            MarrowCustomBrewingRecipe.BrewEval miss = MarrowCustomBrewingRecipe.decodeBrewEval(
                HostCallCodec.CraftEvalResult.NO_MATCH, builder, builder);
            check(miss != null && !miss.matched() && !miss.hasReagentRemainder(), "decode NO_MATCH");

            // Empty remainders -> vanilla default consumption.
            MarrowCustomBrewingRecipe.BrewEval noRem = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, false, outCs, new HostCallCodec.CraftStack[0]),
                builder, builder);
            check(noRem != null && noRem.matched() && !noRem.hasReagentRemainder()
                && noRem.reagentRemainder().isEmpty(), "decode empty remainders");

            // 2-entry remainders uses last entry and preserves full MCP1 components (custom_data + item_name).
            MarrowCustomBrewingRecipe.BrewEval kept = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    HostCallCodec.CraftStack.EMPTY,
                    new HostCallCodec.CraftStack(bookH, 1, meta15),
                }), builder, builder);
            check(kept != null && kept.matched() && kept.hasReagentRemainder(), "decode MCP1 remainder matched");
            check(kept.reagentRemainder().is(net.minecraft.world.item.Items.BOOK)
                && kept.reagentRemainder().getCount() == 1
                && readXp(kept.reagentRemainder()) == 15
                && "alex".equals(readOwner(kept.reagentRemainder()))
                && "XP Tome".equals(kept.reagentRemainder()
                    .get(net.minecraft.core.component.DataComponents.ITEM_NAME).getString()),
                "decode MCP1 remainder preserves custom_data and item_name");

            // Explicit empty last entry stays distinct from empty remainders list.
            MarrowCustomBrewingRecipe.BrewEval cleared = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    new HostCallCodec.CraftStack(paperH, 1, 0),
                    HostCallCodec.CraftStack.EMPTY,
                }), builder, builder);
            check(cleared != null && cleared.matched() && cleared.hasReagentRemainder()
                && cleared.reagentRemainder().isEmpty(), "decode explicit empty reagent remainder");

            // Unknown remainder meta_id, unknown remainder item, and unknown output all fail closed (null).
            check(MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    HostCallCodec.CraftStack.EMPTY,
                    new HostCallCodec.CraftStack(bookH, 1, 0x7FFF_1234),
                }), builder, builder) == null, "decode fails closed on unknown remainder meta_id");
            check(MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    HostCallCodec.CraftStack.EMPTY,
                    new HostCallCodec.CraftStack(0xDEAD_BEEF_1234L, 1, 0),
                }), builder, builder) == null, "decode fails closed on unknown remainder item");
            check(MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, false,
                    new HostCallCodec.CraftStack(0xDEAD_BEEF_1234L, 1, 0), new HostCallCodec.CraftStack[0]),
                builder, builder) == null, "decode fails closed on unknown output item");

            // Wrong remainder length (1 != 2) does not apply a custom remainder.
            MarrowCustomBrewingRecipe.BrewEval badLen = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    new HostCallCodec.CraftStack(bookH, 1, meta15),
                }), builder, builder);
            check(badLen != null && badLen.matched() && !badLen.hasReagentRemainder(),
                "decode ignores wrong-length remainders");
        }

        private static void testApplyBrewSequentialAndClear() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(1, 64, 2);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;

            // 1. Partial drain: 25 XP, 3 bottles, 10 XP each -> 2 brewed, 1 left, book keeps 5 XP + owner.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 25, "alex"));
                stand.dirtyCalls = 0;
                java.util.List<Integer> seenXp = new java.util.ArrayList<>();
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    check(bi.reagent().getCount() == 1, "partial drain probe count == 1");
                    int xp = readXp(bi.reagent());
                    seenXp.add(xp);
                    if (xp < 10) return null;
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, xpBook(1, xp - 10, readOwner(bi.reagent())));
                }, drops::add);
                check(handled, "partial drain handled");
                check(seenXp.equals(java.util.List.of(25, 15, 5)), "partial drain saw updated XP: " + seenXp);
                check(stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot) && stand.getItem(2).is(glass),
                    "partial drain bottle outputs");
                check(stand.getItem(3).is(net.minecraft.world.item.Items.BOOK)
                    && stand.getItem(3).getCount() == 1
                    && readXp(stand.getItem(3)) == 5
                    && "alex".equals(readOwner(stand.getItem(3))),
                    "partial drain keeps book with 5 XP and owner (no extra shrink)");
                check(drops.isEmpty() && stand.dirtyCalls > 0, "partial drain no drops and setChanged called");
            }

            // 2. Explicit empty remainder on 2nd bottle clears slot 3 and stops before bottle 3.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 20, "alex"));
                stand.dirtyCalls = 0;
                int[] calls = new int[1];
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    calls[0]++;
                    int xp = readXp(bi.reagent());
                    if (xp < 10) return null;
                    int next = xp - 10;
                    net.minecraft.world.item.ItemStack rem = next == 0
                        ? net.minecraft.world.item.ItemStack.EMPTY
                        : xpBook(1, next, "alex");
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), true, rem);
                }, drops::add);
                check(handled && calls[0] == 2, "explicit empty stops before bottle 3 (calls=" + calls[0] + ")");
                check(stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot) && stand.getItem(2).is(glass),
                    "explicit empty does not grant free 3rd bottle");
                check(stand.getItem(3).isEmpty() && drops.isEmpty() && stand.dirtyCalls > 0,
                    "explicit empty clears reagent slot");
            }

            // 3. Reagent changes into a different item before bottle 1 is matched.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 10, "alex"));
                java.util.List<net.minecraft.world.item.Item> seenItems = new java.util.ArrayList<>();
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    seenItems.add(bi.reagent().getItem());
                    if (!bi.reagent().is(net.minecraft.world.item.Items.BOOK)) return null;
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, tagged(net.minecraft.world.item.Items.PAPER, 1, "spent", 1));
                }, drops::add);
                check(handled, "reagent transform handled");
                check(seenItems.equals(java.util.List.of(
                    net.minecraft.world.item.Items.BOOK, net.minecraft.world.item.Items.PAPER)),
                    "bottle 1 observed transformed reagent");
                check(stand.getItem(0).is(xpBot) && stand.getItem(1).is(glass), "reagent transform bottles");
                check(stand.getItem(3).is(net.minecraft.world.item.Items.PAPER)
                    && stand.getItem(3).getCount() == 1
                    && readIntTag(stand.getItem(3), "spent") == 1 && drops.isEmpty(),
                    "reagent transform kept paper with custom_data");
            }
        }

        private static void testApplyBrewEmptyRemainders() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;

            // 1. Plain reagent without crafting remainder shrinks by 1 for all 3 bottles.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHER_WART, 2));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), false,
                        net.minecraft.world.item.ItemStack.EMPTY), drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(xpBot), "empty remainders brews all 3 bottles");
                check(stand.getItem(3).is(net.minecraft.world.item.Items.NETHER_WART)
                    && stand.getItem(3).getCount() == 1 && drops.isEmpty(),
                    "empty remainders shrinks 1 reagent");
            }

            // 2. Single water_bucket applies vanilla getCraftingRemainder() -> bucket.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WATER_BUCKET));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), false,
                        net.minecraft.world.item.ItemStack.EMPTY), drops::add);
                check(handled && stand.getItem(3).is(net.minecraft.world.item.Items.BUCKET)
                    && stand.getItem(3).getCount() == 1 && drops.isEmpty(),
                    "empty remainders applies vanilla water_bucket -> bucket");
            }

            // 3. Stacked reagent with vanilla getCraftingRemainder() shrinks 1 and drops the remainder.
            net.minecraft.world.item.Item honey = net.minecraft.world.item.Items.HONEY_BOTTLE;
            if (honey.getCraftingRemainder() != null) {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(honey, 3));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), false,
                        net.minecraft.world.item.ItemStack.EMPTY), drops::add);
                check(handled && stand.getItem(3).is(honey) && stand.getItem(3).getCount() == 2
                    && drops.size() == 1 && drops.get(0).is(glass) && drops.get(0).getCount() == 1,
                    "empty remainders stacked honey_bottle shrinks 1 and drops glass_bottle");
            }
        }

        private static void testApplyBrewStackedReagent() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;
            net.minecraft.world.item.Item book = net.minecraft.world.item.Items.BOOK;
            net.minecraft.world.item.Item paper = net.minecraft.world.item.Items.PAPER;
            net.minecraft.world.item.Item feather = net.minecraft.world.item.Items.FEATHER;

            // 1. 3x book{xp: 20} + 1 bottle (costs 10) -> keeps 2x book{xp: 20}, drops 1x book{xp: 10}.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(3, 20, "alex"));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    check(bi.reagent().getCount() == 1, "stacked reagent evaluated with count 1");
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, xpBook(1, readXp(bi.reagent()) - 10, "alex"));
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot), "stacked partial brewed");
                check(stand.getItem(3).is(book) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 20, "stacked partial keeps 2 untouched books");
                check(drops.size() == 1 && drops.get(0).is(book) && drops.get(0).getCount() == 1
                    && readXp(drops.get(0)) == 10 && "alex".equals(readOwner(drops.get(0))),
                    "stacked partial drops modified 1x book{xp: 10}");
            }

            // 2. 3x book{xp: 20} + 3 bottles (costs 10, EMPTY at 0) -> 2 brewed, 2 untouched books remain, 0 drops.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(3, 20, "alex"));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    int next = readXp(bi.reagent()) - 10;
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), true,
                        next <= 0 ? net.minecraft.world.item.ItemStack.EMPTY : xpBook(1, next, "alex"));
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(glass), "stacked consume uses only 1 reagent per cycle");
                check(stand.getItem(3).is(book) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 20 && drops.isEmpty(),
                    "stacked consume preserves remaining 2 books with no drops");
            }

            // 3. 3x reusable catalyst (identical item + components) merges cleanly back to 3x, 0 drops.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(3, 20, "alex"));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, bi.reagent().copy()), drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(xpBot), "stacked catalyst brews all 3");
                check(stand.getItem(3).is(book) && stand.getItem(3).getCount() == 3
                    && readXp(stand.getItem(3)) == 20 && drops.isEmpty(),
                    "stacked catalyst merges back to 3 with no dupe or drop");
            }

            // 4. Full 64x stack returning 2x identical item caps slot at 64 and drops 1 overflow.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(book, 64));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, new net.minecraft.world.item.ItemStack(book, 2)), drops::add);
                check(handled && stand.getItem(3).getCount() == 64
                    && drops.size() == 1 && drops.get(0).is(book) && drops.get(0).getCount() == 1,
                    "stacked overflow caps at 64 and drops 1");
            }

            // 5. Mid-cycle 1 -> 3 split followed by consuming 1 of the 3 into feather drops the other 2 paper.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(book, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.reagent().is(book)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(paper, 3));
                    }
                    if (bi.reagent().is(paper)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(feather, 1));
                    }
                    return null;
                }, drops::add);
                check(handled && stand.getItem(3).is(feather) && stand.getItem(3).getCount() == 1
                    && drops.size() == 1 && drops.get(0).is(paper) && drops.get(0).getCount() == 2,
                    "mid-cycle split keeps feather and drops 2 leftover paper");
            }

            // 6. Mid-cycle 1 -> 3 split followed by explicit EMPTY puts leftover 2 paper into slot 3.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(book, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.reagent().is(book)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(paper, 3));
                    }
                    if (bi.reagent().is(paper)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    return null;
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(glass)
                    && stand.getItem(3).is(paper) && stand.getItem(3).getCount() == 2 && drops.isEmpty(),
                    "mid-cycle split to empty places leftover 2 paper in slot 3");
            }
        }

        private static void testApplyBrewMixedAndNoOp() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item potion = net.minecraft.world.item.Items.POTION;
            net.minecraft.world.item.Item splash = net.minecraft.world.item.Items.SPLASH_POTION;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;
            net.minecraft.world.item.Item wart = net.minecraft.world.item.Items.NETHER_WART;
            net.minecraft.world.item.Item paper = net.minecraft.world.item.Items.PAPER;

            // 1. Custom-with-remainder (0) + vanilla (1) + custom-with-remainder (2):
            //    slots 0 and 2 brew, slot 1 is deferred (no free vanilla brew, no extra shrink).
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(wart, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.input().is(glass)) {
                        int used = readIntTag(bi.reagent(), "used") + 1;
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, tagged(wart, 1, "used", used));
                    }
                    if (bi.input().is(potion)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            false, new net.minecraft.world.item.ItemStack(splash),
                            false, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    return null;
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(potion)
                    && stand.getItem(2).is(xpBot), "mixed custom-first defers vanilla bottle");
                check(stand.getItem(3).is(wart) && stand.getItem(3).getCount() == 1
                    && readIntTag(stand.getItem(3), "used") == 2 && drops.isEmpty(),
                    "mixed custom-first keeps updated reagent without extra shrink");
            }

            // 2. Vanilla (0) + custom-with-remainder (1):
            //    returns true (vetoes vanilla doBrew), brews slot 0, defers slot 1, shrinks 1 wart.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(wart, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.input().is(potion)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            false, new net.minecraft.world.item.ItemStack(splash),
                            false, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    if (bi.input().is(glass)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(paper, 1));
                    }
                    return null;
                }, drops::add);
                check(handled, "mixed vanilla-first still vetoes vanilla doBrew");
                check(stand.getItem(0).is(splash) && stand.getItem(1).is(glass)
                    && stand.getItem(3).isEmpty() && drops.isEmpty(),
                    "mixed vanilla-first brews vanilla, defers custom-remainder, consumes 1 wart");
            }

            // 3. Custom with empty remainders (0) + vanilla (1): both brew together, 1 wart consumed.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(wart, 1));
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.input().is(glass)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            false, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        false, new net.minecraft.world.item.ItemStack(splash),
                        false, net.minecraft.world.item.ItemStack.EMPTY);
                }, d -> check(false, "unexpected drop"));
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(splash)
                    && stand.getItem(3).isEmpty(), "mixed default-consume custom + vanilla share 1 reagent");
            }

            // 4. Pure vanilla and 0-match both return false without mutating the stand or marking dirty.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(3, xpBook(2, 25, "alex"));
                stand.dirtyCalls = 0;
                boolean pureVanilla = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        false, new net.minecraft.world.item.ItemStack(splash),
                        false, net.minecraft.world.item.ItemStack.EMPTY),
                    d -> check(false, "unexpected drop on pure vanilla"));
                check(!pureVanilla && stand.getItem(0).is(potion) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 25 && stand.dirtyCalls == 0,
                    "pure vanilla returns false without mutating stand");

                boolean zeroMatch = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> null,
                    d -> check(false, "unexpected drop on zero match"));
                check(!zeroMatch && stand.getItem(0).is(potion) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 25 && stand.dirtyCalls == 0,
                    "zero match returns false without mutating stand");
            }

            // 5. Sparse slot (only slot 1 occupied) + matches/onDoBrew guards never mutate reagent.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 15, "alex"));
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, xpBook(1, 5, "alex")),
                    d -> check(false, "unexpected drop on sparse"));
                check(handled && stand.getItem(0).isEmpty() && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).isEmpty() && readXp(stand.getItem(3)) == 5,
                    "sparse slot 1 brews cleanly");

                MarrowCustomBrewingRecipe recipe = new MarrowCustomBrewingRecipe(
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("test", "xp_brew"),
                    new net.minecraft.world.item.crafting.PotionIngredient(
                        net.minecraft.world.item.crafting.Ingredient.of(glass), java.util.Optional.empty()),
                    new net.minecraft.world.item.crafting.PotionIngredient(
                        net.minecraft.world.item.crafting.Ingredient.of(net.minecraft.world.item.Items.BOOK),
                        java.util.Optional.empty()),
                    new net.minecraft.world.item.ItemStackTemplate(xpBot));
                net.minecraft.world.item.ItemStack rg = xpBook(3, 25, "alex");
                net.minecraft.world.item.crafting.BrewingInput bi =
                    new net.minecraft.world.item.crafting.BrewingInput(
                        new net.minecraft.world.item.ItemStack(glass), rg);
                check(!recipe.matches(bi, null) && !recipe.matches(bi), "matches returns false without active server");
                check(rg.getCount() == 3 && readXp(rg) == 25, "matches does not mutate reagent stack");
                stand.dirtyCalls = 0;
                check(!MarrowCustomBrewingRecipe.onDoBrew(null, pos, stand) && stand.dirtyCalls == 0,
                    "onDoBrew null level guard returns false without mutating stand");
            }
        }
    }
}
