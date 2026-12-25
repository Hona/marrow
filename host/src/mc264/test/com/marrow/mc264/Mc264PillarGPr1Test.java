package com.marrow.mc264;

import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

/**
 * Unit tests for exact integer XP math ({@link Mc264XpOps}), {@code MITD} v1 decoding
 * ({@link ItemDisplay}), custom item fill bars / dynamic {@code isFoil} / {@code ITEM_NO_ANVIL} /
 * anchored multi-tab placements ({@link Mc264ItemDisplay}), and {@link McntDefs#BLK_AIR}.
 */
public final class Mc264PillarGPr1Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264PillarGPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarGPr1Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        testExactXpMath();
        testMitdDecodeAndFailClosed();
        testBarWidthMath();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarGPr1Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarGPr1Test] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static float simulateSetExperiencePoints(int rem, int level) {
        float need = (float) Mc264XpOps.xpNeededForNextLevel(level);
        float maxP = (need - 1.0f) / need;
        return Math.clamp((float) rem / need, 0.0f, maxP);
    }

    private static void testExactXpMath() {
        long running = 0L;
        for (int lvl = 0; lvl <= Mc264XpOps.MAX_I32_XP_LEVEL; lvl++) {
            long exact = Mc264XpOps.xpForLevel(lvl);
            if (exact != running) {
                throw new AssertionError("xpForLevel(" + lvl + ")=" + exact + " != " + running);
            }
            int gotLvl = Mc264XpOps.levelForTotalXp((int) exact);
            if (gotLvl != lvl) {
                throw new AssertionError("levelForTotalXp(" + exact + ")=" + gotLvl + " != " + lvl);
            }
            if (lvl > 0 && Mc264XpOps.levelForTotalXp((int) exact - 1) != lvl - 1) {
                throw new AssertionError("levelForTotalXp(" + (exact - 1) + ") != " + (lvl - 1));
            }
            running += Mc264XpOps.xpNeededForNextLevel(lvl);
        }
        checks++;
        checkEq(550L, Mc264XpOps.xpForLevel(20), "level 20 is 550 XP");
        checkEq(20, Mc264XpOps.levelForTotalXp(550), "550 XP lands on level 20");
        checkEq(30970L, Mc264XpOps.xpForLevel(100), "level 100 is 30970 XP");
        checkEq(2_147_407_943L, Mc264XpOps.xpForLevel(21_863), "level 21863 XP");
        check(Mc264XpOps.xpForLevel(21_864) > Integer.MAX_VALUE, "level 21864 exceeds i32");

        // Zero XP duplication above 2^24 through ServerPlayer.setExperiencePoints's f32 encoding.
        int[] samples = { 0, 1, 549, 550, 551, 1395, 30_970, 16_777_217, 20_000_000, 50_000_000, 100_000_000, Integer.MAX_VALUE };
        for (int xp : samples) {
            int lvl = Mc264XpOps.levelForTotalXp(xp);
            int rem = xp - (int) Mc264XpOps.xpForLevel(lvl);
            float prog = simulateSetExperiencePoints(rem, lvl);
            checkEq((long) xp, Mc264XpOps.totalXpFromLevelAndProgress(lvl, prog), "round-trip XP " + xp);
        }

        // Post-enchanting: level 27 (1089 XP) - 100 = 989 (level 25), ignoring stale totalExperience=1395.
        checkEq(989, Mc264XpOps.computeNextTotalXp(27, 0.0f, -100), "lvl 27 - 100");
        checkEq(25, Mc264XpOps.levelForTotalXp(989), "989 XP is level 25");
        checkEq(0, Mc264XpOps.computeNextTotalXp(0, 0.0f, -500), "clamp at 0");
        checkEq(Integer.MAX_VALUE, Mc264XpOps.computeNextTotalXp(21_863, 0.0f, Integer.MAX_VALUE), "clamp at i32.MAX");
        checkEq(0L, Mc264XpOps.totalXpFromLevelAndProgress(-5, Float.NaN), "negative lvl + NaN prog");

        // Score delta clamping (no i32 wrap, no-op drain stays 0).
        checkEq(0, Mc264XpOps.computeClampedScoreDelta(0, 0L, 0), "no-op drain score delta");
        checkEq(7, Mc264XpOps.computeClampedScoreDelta(Integer.MAX_VALUE - 7, 0L, 100), "score overflow clamp");
        checkEq(-5, Mc264XpOps.computeClampedScoreDelta(Integer.MIN_VALUE + 5, 100L, 0), "score underflow clamp");
        checkEq(-100, Mc264XpOps.computeClampedScoreDelta(100, 100L, 0), "score symmetric subtract");

        // Vanilla PLAYER_LEVELUP milestone (first crossed multiple of 5).
        checkEq(0, Mc264XpOps.firstLevelUpSoundMilestone(0, 4), "0->4 no milestone");
        checkEq(5, Mc264XpOps.firstLevelUpSoundMilestone(0, 5), "0->5 milestone 5");
        checkEq(5, Mc264XpOps.firstLevelUpSoundMilestone(3, 12), "3->12 first milestone 5");
        checkEq(10, Mc264XpOps.firstLevelUpSoundMilestone(5, 10), "5->10 milestone 10");
        checkEq(0, Mc264XpOps.firstLevelUpSoundMilestone(5, 9), "5->9 no milestone");
        checkEq(0, Mc264XpOps.firstLevelUpSoundMilestone(10, 5), "10->5 level drop no milestone");
        checkEq(5, Mc264XpOps.firstLevelUpSoundMilestone(-3, 6), "-3->6 clamps base to 0");
    }

    private static void testBarWidthMath() {
        checkEq(0, Mc264ItemDisplay.computeBarWidth(0L, 1395L, false), "empty floor");
        checkEq(13, Mc264ItemDisplay.computeBarWidth(1395L, 1395L, false), "full floor");
        checkEq(13, Mc264ItemDisplay.computeBarWidth(5000L, 1395L, false), "over-full clamp");
        checkEq(6, Mc264ItemDisplay.computeBarWidth(698L, 1395L, false), "half floor");
        checkEq(7, Mc264ItemDisplay.computeBarWidth(698L, 1395L, true), "half round");
        checkEq(6, Mc264ItemDisplay.computeBarWidth(Long.MAX_VALUE / 2L, Long.MAX_VALUE, false), "i64.MAX half floor");
        checkEq(0, Mc264ItemDisplay.computeBarWidth(10L, 0L, false), "zero max");
    }

    private static byte[] buildMinimalMitdMcnt(int version, int headerRsv, int visMode, int rgb, int tabFlags) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] idSpan = addStr(pool, "xpbook:xp_tome");
        int[] valSpan = addStr(pool, "xpbook:stored_xp");
        int[] maxSpan = addStr(pool, "xpbook:max_xp");
        int[] tab1Span = addStr(pool, "minecraft:functional_blocks");
        int[] anc1Span = addStr(pool, "minecraft:enchanting_table");
        int[] tab2Span = addStr(pool, "minecraft:ingredients");
        int[] anc2Span = addStr(pool, "minecraft:book");
        byte[] poolBytes = pool.toByteArray();

        int itemOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = itemOff + ItemDef88.STRIDE;
        int mitdOff = (poolOff + poolBytes.length + 7) & ~7;
        int total = mitdOff + ItemDisplay.HEADER_BYTES + ItemDisplay.BAR_STRIDE + 2 * ItemDisplay.TAB_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, ItemDisplay.CONTENT_FLAG_ITEM_DISPLAY);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);

        int itemDir = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(itemDir, itemOff);
        bb.putInt(itemDir + 4, 1);
        bb.putInt(itemDir + 8, ItemDef88.STRIDE);
        bb.putInt(ItemDisplay.MCNT_MITD_DIR_EXT_OFF, mitdOff);

        ItemDef88 def = new ItemDef88(
            0, "xpbook:xp_tome", Xxh64.hash("xpbook:xp_tome"), idSpan[0], idSpan[1],
            1, 0, 0, 0, ItemDef88.ITEM_PLAIN, 0, 0,
            0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
            ItemDef88.ITEM_NO_ANVIL, 0L, 0, 0, McntDefs.CREATIVE_TAB_UNASSIGNED, 0);
        def.encodeRecord(raw, itemOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putInt(mitdOff, ItemDisplay.MAGIC);
        bb.putShort(mitdOff + 4, (short) version);
        bb.putShort(mitdOff + 6, (short) headerRsv);
        bb.putInt(mitdOff + 8, 1);
        bb.putInt(mitdOff + 12, 2);

        int b = mitdOff + ItemDisplay.HEADER_BYTES;
        bb.putInt(b, 0);
        raw[b + 4] = (byte) visMode;
        raw[b + 5] = (byte) ItemDisplay.BAR_COLOR_HSV_DURABILITY;
        raw[b + 6] = (byte) ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE;
        bb.putLong(b + 8, 1395L);
        bb.putInt(b + 16, rgb);
        bb.putInt(b + 24, valSpan[0]);
        bb.putInt(b + 28, valSpan[1]);
        bb.putInt(b + 32, maxSpan[0]);
        bb.putInt(b + 36, maxSpan[1]);

        int t0 = b + ItemDisplay.BAR_STRIDE;
        bb.putInt(t0, 0);
        bb.putInt(t0 + 4, tabFlags);
        bb.putInt(t0 + 8, tab1Span[0]);
        bb.putInt(t0 + 12, tab1Span[1]);
        bb.putInt(t0 + 16, anc1Span[0]);
        bb.putInt(t0 + 20, anc1Span[1]);

        int t1 = t0 + ItemDisplay.TAB_STRIDE;
        bb.putInt(t1, 0);
        bb.putInt(t1 + 4, 0);
        bb.putInt(t1 + 8, tab2Span[0]);
        bb.putInt(t1 + 12, tab2Span[1]);
        bb.putInt(t1 + 16, anc2Span[0]);
        bb.putInt(t1 + 20, anc2Span[1]);
        return raw;
    }

    private static int[] addStr(ByteArrayOutputStream pool, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int off = pool.size();
        pool.writeBytes(b);
        return new int[] { off, b.length };
    }

    private static void expectReject(byte[] raw, String label) {
        boolean threw = false;
        try {
            ItemDef88.decodeTableFromMcnt(raw);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "MITD rejects " + label);
    }

    private static void testMitdDecodeAndFailClosed() {
        byte[] ok = buildMinimalMitdMcnt(1, 0, ItemDisplay.BAR_VIS_ALWAYS, 0, 0);
        ItemDef88[] items = ItemDef88.decodeTableFromMcnt(ok, 5);
        checkEq(1, items.length, "decoded 1 item");
        ItemDef88 it = items[0].withDefId(9).withTabId(McntDefs.CREATIVE_TAB_UNASSIGNED);
        check(it.isNoAnvil(), "ITEM_NO_ANVIL set");
        check(it.display.hasBar() && it.display.hasTabPlacements(), "display preserved across withDefId");
        checkEq("xpbook:stored_xp", it.display.bar.valueKey(), "valueKey");
        checkEq("xpbook:max_xp", it.display.bar.maxKey(), "maxKey");
        checkEq(1395L, it.display.bar.defaultMax(), "defaultMax");
        check(it.display.bar.foilWhenPositive(), "foilWhenPositive");
        checkEq(2, it.display.tabPlacements.size(), "2 tab placements");
        checkEq("minecraft:functional_blocks", it.display.tabPlacements.get(0).tabId(), "tab 0");
        checkEq("minecraft:enchanting_table", it.display.tabPlacements.get(0).afterItemId(), "anchor 0");
        checkEq("minecraft:ingredients", it.display.tabPlacements.get(1).tabId(), "tab 1");
        checkEq("minecraft:book", it.display.tabPlacements.get(1).afterItemId(), "anchor 1");

        expectReject(buildMinimalMitdMcnt(3, 0, ItemDisplay.BAR_VIS_ALWAYS, 0, 0), "bad version");
        expectReject(buildMinimalMitdMcnt(1, 1, ItemDisplay.BAR_VIS_ALWAYS, 0, 0), "non-zero header reserved");
        expectReject(buildMinimalMitdMcnt(1, 0, 99, 0, 0), "bad visMode");
        expectReject(buildMinimalMitdMcnt(1, 0, ItemDisplay.BAR_VIS_ALWAYS, 0xFF000000, 0), "upper RGB byte");
        expectReject(buildMinimalMitdMcnt(1, 0, ItemDisplay.BAR_VIS_ALWAYS, 0,
            ItemDisplay.TAB_PLACE_PARENT_ONLY | ItemDisplay.TAB_PLACE_SEARCH_ONLY), "both parent+search only");
    }

    private static final class BootstrapRunner {
        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            // 1. Custom fill bar & dynamic isFoil evaluation on real bootstrapped ItemStacks.
            ItemDisplay.BarDef tomeBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE, 1395L, 0,
                "xpbook:stored_xp", "xpbook:max_xp", "");

            ItemStack empty = new ItemStack(Items.BOOK);
            check(Mc264ItemDisplay.isBarVisible(empty, tomeBar), "empty tome bar visible (ALWAYS)");
            checkEq(0, Mc264ItemDisplay.getBarWidth(empty, tomeBar), "empty tome bar width 0");
            checkEq(Mth.hsvToRgb(0.0f, 1.0f, 1.0f), Mc264ItemDisplay.getBarColor(empty, tomeBar), "empty tome bar red");
            check(!Mc264ItemDisplay.isFoil(empty, tomeBar), "empty tome not glinted");

            ItemStack mid = new ItemStack(Items.BOOK);
            CompoundTag midTag = new CompoundTag();
            midTag.putInt("xpbook:stored_xp", 698);
            mid.set(DataComponents.CUSTOM_DATA, CustomData.of(midTag));
            check(Mc264ItemDisplay.isBarVisible(mid, tomeBar), "mid tome bar visible");
            checkEq(6, Mc264ItemDisplay.getBarWidth(mid, tomeBar), "mid tome bar width floor(13*698/1395)=6");
            check(Mc264ItemDisplay.isFoil(mid, tomeBar), "mid tome glinted dynamically");

            // Per-stack max_key override.
            CompoundTag capTag = new CompoundTag();
            capTag.putInt("xpbook:stored_xp", 500);
            capTag.putInt("xpbook:max_xp", 500);
            ItemStack full = new ItemStack(Items.BOOK);
            full.set(DataComponents.CUSTOM_DATA, CustomData.of(capTag));
            check(Mc264ItemDisplay.isBarVisible(full, tomeBar), "full tome bar visible (ALWAYS)");
            checkEq(13, Mc264ItemDisplay.getBarWidth(full, tomeBar), "full tome bar width 13 with max_key");
            checkEq(Mth.hsvToRgb(1.0f / 3.0f, 1.0f, 1.0f), Mc264ItemDisplay.getBarColor(full, tomeBar), "full tome bar green");

            // Legacy damage-remaining foil-only rule (BAR_VIS_NONE).
            ItemDisplay.BarDef legacyBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NONE, ItemDisplay.BAR_COLOR_HSV_DURABILITY,
                ItemDisplay.BAR_FLAG_FOIL_WHEN_POSITIVE | ItemDisplay.BAR_FLAG_USE_DAMAGE_REMAINING,
                1395L, 0, "", "", "");
            ItemStack legEmpty = new ItemStack(Items.DIAMOND_SWORD);
            legEmpty.setDamageValue(1395);
            check(!Mc264ItemDisplay.isFoil(legEmpty, legacyBar), "legacy damage=1395 has no foil");
            ItemStack legSome = new ItemStack(Items.DIAMOND_SWORD);
            legSome.setDamageValue(1000);
            check(Mc264ItemDisplay.isFoil(legSome, legacyBar), "legacy damage=1000 has foil");

            // Custom-data color & visibility modes (PARTIAL, NON_EMPTY, NOT_FULL).
            ItemDisplay.BarDef colorBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_PARTIAL, ItemDisplay.BAR_COLOR_FROM_CUSTOM_DATA,
                0, 100L, 0x00112233, "m:v", "", "m:c");
            ItemDisplay.BarDef nonEmptyBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NON_EMPTY, ItemDisplay.BAR_COLOR_FIXED_RGB,
                0, 100L, 0x00336699, "m:v", "", "");
            ItemDisplay.BarDef notFullBar = new ItemDisplay.BarDef(
                ItemDisplay.BAR_VIS_NOT_FULL, ItemDisplay.BAR_COLOR_FIXED_RGB,
                0, 100L, 0x00336699, "m:v", "", "");
            ItemStack probe = new ItemStack(Items.PAPER);
            check(!Mc264ItemDisplay.isBarVisible(probe, colorBar), "PARTIAL hidden at 0");
            check(!Mc264ItemDisplay.isBarVisible(probe, nonEmptyBar), "NON_EMPTY hidden at 0");
            check(Mc264ItemDisplay.isBarVisible(probe, notFullBar), "NOT_FULL visible at 0");
            checkEq(0x00112233, Mc264ItemDisplay.getBarColor(probe, colorBar), "color fallback to fixedRgb");
            checkEq(0x00336699, Mc264ItemDisplay.getBarColor(probe, nonEmptyBar), "fixedRgb mode");
            CompoundTag ct = new CompoundTag();
            ct.putInt("m:v", 50);
            ct.putInt("m:c", 0x00ABCDEF);
            probe.set(DataComponents.CUSTOM_DATA, CustomData.of(ct));
            check(Mc264ItemDisplay.isBarVisible(probe, colorBar), "PARTIAL visible at 50/100");
            check(Mc264ItemDisplay.isBarVisible(probe, nonEmptyBar), "NON_EMPTY visible at 50/100");
            check(Mc264ItemDisplay.isBarVisible(probe, notFullBar), "NOT_FULL visible at 50/100");
            checkEq(0x00ABCDEF, Mc264ItemDisplay.getBarColor(probe, colorBar), "color from custom_data");
            ct.putInt("m:v", 100);
            probe.set(DataComponents.CUSTOM_DATA, CustomData.of(ct));
            check(!Mc264ItemDisplay.isBarVisible(probe, colorBar), "PARTIAL hidden at 100/100");
            check(Mc264ItemDisplay.isBarVisible(probe, nonEmptyBar), "NON_EMPTY visible at 100/100");
            check(!Mc264ItemDisplay.isBarVisible(probe, notFullBar), "NOT_FULL hidden at 100/100");

            // 2. ITEM_NO_ANVIL allows vanilla items and null/empty containers cleanly.
            SimpleContainer inv = new SimpleContainer(2);
            inv.setItem(0, new ItemStack(Items.IRON_SWORD));
            inv.setItem(1, new ItemStack(Items.IRON_INGOT));
            check(!Mc264ItemDisplay.shouldVetoAnvil(inv), "vanilla items allowed in anvil");
            check(!Mc264ItemDisplay.shouldVetoAnvil(null), "null container allowed in anvil");
            check(!Mc264ItemDisplay.isNoAnvil(ItemStack.EMPTY), "empty stack allowed in anvil");

            // 3. Anchored multi-tab placement (including chained anchor, move, missing anchor, PARENT_ONLY).
            Set<ItemStack> display = ItemStackLinkedSet.createTypeAndComponentsSet();
            Set<ItemStack> search = ItemStackLinkedSet.createTypeAndComponentsSet();
            for (Item it : List.of(Items.PAPER, Items.BOOK, Items.WRITABLE_BOOK, Items.COMPASS)) {
                display.add(new ItemStack(it));
                search.add(new ItemStack(it));
            }
            List<Mc264ItemDisplay.PlacedItem> placed = List.of(
                new Mc264ItemDisplay.PlacedItem(Items.COMPASS, Identifier.parse("minecraft:book"), 0),
                new Mc264ItemDisplay.PlacedItem(Items.CLOCK, Identifier.parse("minecraft:compass"), 0),
                new Mc264ItemDisplay.PlacedItem(Items.APPLE, Identifier.parse("minecraft:does_not_exist"), 0),
                new Mc264ItemDisplay.PlacedItem(Items.STICK, Identifier.parse("minecraft:paper"), ItemDisplay.TAB_PLACE_PARENT_ONLY)
            );
            Mc264ItemDisplay.applyTabPlacements(display, search, placed, FeatureFlags.DEFAULT_FLAGS);
            List<Item> dOrder = new ArrayList<>();
            for (ItemStack s : display) { dOrder.add(s.getItem()); }
            List<Item> sOrder = new ArrayList<>();
            for (ItemStack s : search) { sOrder.add(s.getItem()); }
            checkEq(
                List.of(Items.PAPER, Items.STICK, Items.BOOK, Items.COMPASS, Items.CLOCK, Items.WRITABLE_BOOK, Items.APPLE),
                dOrder, "display tab anchored order");
            checkEq(
                List.of(Items.PAPER, Items.BOOK, Items.COMPASS, Items.CLOCK, Items.WRITABLE_BOOK, Items.APPLE),
                sOrder, "search tab omits PARENT_ONLY");

            // 4. MarrowBlockItem placement guard defaults to false outside place().
            check(!MarrowBlockItem.isInsideBlockItemPlace(), "not inside BlockItem.place");
        }
    }
}
