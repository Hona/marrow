package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.SlotWrapperAccess;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.ticks.ContainerSingleItem;

/**
 * Unit tests for Pillar G PR 3 (extended client menu metadata, {@code DYED_COLOR},
 * creative search-tab order, server-side open-menu inspect/permute/move, creative slot
 * planning, and {@code HUD_PHASE_CONTAINER_WIDGETS}).
 */
public final class Mc264PillarGPr3Test {
    private static int passed;

    private Mc264PillarGPr3Test() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkEq(long exp, long got, String msg) {
        if (exp != got) {
            throw new AssertionError("FAIL: " + msg + " expected=" + exp + " got=" + got);
        }
        passed++;
    }

    private static void checkStr(String exp, String got, String msg) {
        if (!exp.equals(got)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + exp + " got=" + got);
        }
        passed++;
    }

    private static final class TestMenu extends AbstractContainerMenu {
        TestMenu(int id) {
            super(null, id);
        }

        Slot add(Slot s) {
            return addSlot(s);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }
    }

    private static final class FakeWrappedSlot extends Slot implements SlotWrapperAccess {
        private final Slot target;

        FakeWrappedSlot(Slot target, int idx) {
            super(target.container, idx, 0, 0, Slot.Section.CONTAINER);
            this.target = target;
        }

        @Override
        public Object marrow$targetSlot() {
            return target;
        }

        @Override
        public ItemStack getItem() {
            return target.getItem();
        }
    }

    private static final class SingleBox extends SimpleContainer implements ContainerSingleItem {
        SingleBox() {
            super(1);
        }

        @Override
        public ItemStack getTheItem() {
            return getItem(0);
        }

        @Override
        public void setTheItem(ItemStack stack) {
            setItem(0, stack);
        }

        @Override
        public ItemStack splitTheItem(int count) {
            return removeItem(0, count);
        }
    }

    private static final class CustomBox extends SimpleContainer {
        CustomBox(int size) {
            super(size);
        }
    }

    public static void main(String[] args) {
        // Pure constant & codec checks (always run on compile-only CP).
        checkEq(1 << 10, MenuScreenCodec.SCREEN_FLAG_INVENTORY_SCREEN, "SCREEN_FLAG_INVENTORY_SCREEN");
        checkEq(15, HudPhaseCodec.PHASE_CONTAINER_WIDGETS, "PHASE_CONTAINER_WIDGETS");
        checkEq(16, HudPhaseCodec.PHASE_COUNT, "PHASE_COUNT");
        checkEq(16, HostQueryCodec.MENU_SLOT_META_EX_BYTES, "MENU_SLOT_META_EX_BYTES");
        checkEq(24, HostQueryCodec.SERVER_MENU_INFO_BYTES, "SERVER_MENU_INFO_BYTES");
        checkEq(32, HostQueryCodec.SERVER_MENU_SLOT_BYTES, "SERVER_MENU_SLOT_BYTES");
        checkEq(6, HostQueryCodec.CREATIVE_SLOT_OP_BYTES, "CREATIVE_SLOT_OP_BYTES");
        checkEq(28, HostQueryCodec.OP_MENU_SLOT_META_EX, "OP_MENU_SLOT_META_EX");
        checkEq(37, HostQueryCodec.OP_MENU_CREATIVE_APPLY, "OP_MENU_CREATIVE_APPLY");

        byte[] tbuf = new byte[12];
        long trc = Mc264ServerMenu.encodeTextResponse("hello world!", 5, tbuf);
        checkEq(9, trc, "encodeTextResponse truncated len");
        checkEq(12, Mc264ServerMenu.le32(tbuf, 0), "encodeTextResponse total");
        checkStr("hello", new String(tbuf, 4, 5, StandardCharsets.UTF_8), "encodeTextResponse prefix");

        String supers = Mc264ServerMenu.formatSuperclasses(CustomBox.class, 2048);
        checkStr(SimpleContainer.class.getName(), supers, "formatSuperclasses stops before Object");
        checkStr("", Mc264ServerMenu.formatSuperclasses(CustomBox.class, 4), "formatSuperclasses honors cap");

        long ep0 = MarrowCreativeReset.tabsResetEpoch();
        MarrowCreativeReset.resetTabsCache();
        checkEq(ep0 + 1, MarrowCreativeReset.tabsResetEpoch(), "tabsResetEpoch increments");

        // Multi-byte UTF-8 clamp boundary check.
        String many = "\u00E9".repeat(1025); // 2050 UTF-8 bytes
        byte[] big = new byte[4 + HostQueryCodec.MENU_TEXT_MAX_BYTES];
        long brc = Mc264ServerMenu.encodeTextResponse("a" + many, 2048, big);
        checkEq(2047, Mc264ServerMenu.le32(big, 0), "UTF-8 clamp avoids split 2-byte char");
        checkEq(4 + 2047, brc, "UTF-8 clamp bytes written");

        // Bootstrap-gated real 26.4.1 tests.
        try {
            Class.forName("org.slf4j.LoggerFactory");
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
        } catch (Throwable t) {
            System.out.println("[Mc264PillarGPr3Test] PASS (" + passed + " pure checks; bootstrap skipped on compile-only CP)");
            return;
        }

        testSlotMetaExAndDye();
        testCreativeOrderIndex();
        testServerMenuPermuteAndMove();
        testCreativeOpPlanning();
        System.out.println("[Mc264PillarGPr3Test] PASS (" + passed + " checks)");
    }

    private static void testSlotMetaExAndDye() {
        SimpleContainer c1 = new SimpleContainer(3);
        SingleBox c2 = new SingleBox();
        ItemStack plainTunic = new ItemStack(Items.LEATHER_CHESTPLATE);
        ItemStack dyedTunic = new ItemStack(Items.LEATHER_CHESTPLATE);
        dyedTunic.set(DataComponents.DYED_COLOR, new DyedItemColor(0x112233));
        ItemStack apple = new ItemStack(Items.APPLE, 4);
        c1.setItem(0, plainTunic);
        c1.setItem(1, dyedTunic);
        c1.setItem(2, apple);

        TestMenu menu = new TestMenu(7);
        Slot s0 = menu.add(new Slot(c1, 0, 0, 0, Slot.Section.CONTAINER));
        menu.add(new Slot(c1, 1, 0, 0, Slot.Section.CONTAINER) {
            @Override
            public int getMaxStackSize() {
                return 12;
            }
        });
        menu.add(new Slot(c2, 0, 0, 0, Slot.Section.CONTAINER) {
            @Override
            public boolean mayPlace(ItemStack st) {
                return st.is(Items.APPLE);
            }
        });
        Slot target = new Slot(c1, 2, 0, 0, Slot.Section.CONTAINER);
        target.index = 38;
        menu.add(new FakeWrappedSlot(target, 9));

        byte[] out = new byte[4 + 4 * HostQueryCodec.MENU_SLOT_META_EX_BYTES];
        long rc = Mc264ClientMenuEx.encodeSlotMetaEx(menu, 4, out);
        checkEq(out.length, rc, "encodeSlotMetaEx len");
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(4, bb.getInt(0), "total slots");

        // Slot 0: c1 (group 1), generic ok, leather tunic
        checkEq(1, bb.getShort(4) & 0xFFFF, "s0 group");
        checkEq(s0.index, bb.getShort(6) & 0xFFFF, "s0 targetIdx");
        int f0 = bb.getShort(12) & 0xFFFF;
        check((f0 & HostQueryCodec.MENU_SLOT_EX_MAY_PLACE_GENERIC) != 0, "s0 generic");
        check((f0 & HostQueryCodec.MENU_SLOT_EX_SINGLE_ITEM) == 0, "s0 not single");

        // Slot 1: dyed tunic, slot_cap 12, HAS_DYE, rgb 0x112233
        int o1 = 4 + 16;
        checkEq(1, bb.getShort(o1) & 0xFFFF, "s1 same group as s0");
        checkEq(12, bb.getShort(o1 + 6) & 0xFFFF, "s1 slot_cap");
        int f1 = bb.getShort(o1 + 8) & 0xFFFF;
        check((f1 & HostQueryCodec.MENU_SLOT_EX_HAS_DYE) != 0, "s1 HAS_DYE");
        checkEq(0x112233, bb.getInt(o1 + 12), "s1 dye_rgb");

        // Slot 2: SingleBox (group 2), SINGLE_ITEM, not generic (rejects LIGHT)
        int o2 = 4 + 32;
        checkEq(2, bb.getShort(o2) & 0xFFFF, "s2 distinct group");
        int f2 = bb.getShort(o2 + 8) & 0xFFFF;
        check((f2 & HostQueryCodec.MENU_SLOT_EX_SINGLE_ITEM) != 0, "s2 SINGLE_ITEM");
        check((f2 & HostQueryCodec.MENU_SLOT_EX_MAY_PLACE_GENERIC) == 0, "s2 not generic");

        // Slot 3: wrapped slot -> unwraps target.index=38, target.containerSlot=2, group=1
        int o3 = 4 + 48;
        checkEq(1, bb.getShort(o3) & 0xFFFF, "s3 unwrapped group");
        checkEq(38, bb.getShort(o3 + 2) & 0xFFFF, "s3 target_menu_index");
        checkEq(2, bb.getShort(o3 + 4) & 0xFFFF, "s3 unwrapped container_slot");
        check(((bb.getShort(o3 + 8) & 0xFFFF) & HostQueryCodec.MENU_SLOT_EX_WRAPPED) != 0, "s3 WRAPPED");
        checkEq(0, bb.getInt(o3 + 12), "s3 apple dye_rgb=0");

        // SimpleContainer substitutes menu class.
        check(Mc264ServerMenu.resolveContainerRefClass(menu, null) == TestMenu.class, "SimpleContainer -> menu class");
    }

    private static void testCreativeOrderIndex() {
        ItemStack p1 = new ItemStack(Items.POTION);
        p1.set(DataComponents.CUSTOM_NAME, Component.literal("Alpha"));
        ItemStack p2 = new ItemStack(Items.POTION);
        p2.set(DataComponents.CUSTOM_NAME, Component.literal("Beta"));
        ItemStack p3 = new ItemStack(Items.POTION);
        p3.set(DataComponents.CUSTOM_NAME, Component.literal("Other"));
        Mc264ClientMenuEx.CreativeOrderIndex idx = new Mc264ClientMenuEx.CreativeOrderIndex(
            List.of(new ItemStack(Items.STONE), p1, p2));
        checkEq(0, idx.indexOf(new ItemStack(Items.STONE, 64)), "stone exact");
        checkEq(1, idx.indexOf(p1), "p1 exact");
        checkEq(2, idx.indexOf(p2), "p2 exact");
        checkEq(1, idx.indexOf(p3), "p3 falls back to first plain Item index");
        checkEq(HostQueryCodec.CREATIVE_ORDER_ABSENT, idx.indexOf(new ItemStack(Items.DIAMOND)), "absent");
        checkEq(HostQueryCodec.CREATIVE_ORDER_ABSENT, idx.indexOf(ItemStack.EMPTY), "empty");
    }

    private static void testServerMenuPermuteAndMove() {
        SimpleContainer box = new SimpleContainer(4);
        SimpleContainer other = new SimpleContainer(2);
        ResultContainer res = new ResultContainer();
        ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Excalibur"));
        named.setDamageValue(42);
        box.setItem(0, named);
        box.setItem(1, new ItemStack(Items.APPLE, 10));
        box.setItem(2, new ItemStack(Items.APPLE, 20));
        box.setItem(3, ItemStack.EMPTY);

        TestMenu menu = new TestMenu(3);
        for (int i = 0; i < 4; i++) {
            menu.add(new Slot(box, i, 0, 0, Slot.Section.CONTAINER));
        }
        menu.add(new Slot(other, 0, 0, 0, Slot.Section.CONTAINER));
        menu.add(new Slot(other, 1, 0, 0, Slot.Section.CONTAINER));
        menu.add(new Slot(res, 0, 0, 0, Slot.Section.RESULT));

        // encodeMenuInfo (null MenuType -> 0 hash)
        byte[] info = new byte[HostQueryCodec.SERVER_MENU_INFO_BYTES];
        Mc264ServerMenu.encodeMenuInfo(menu, null, false, true, info, 0);
        ByteBuffer ib = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(3, ib.getInt(0), "info cid");
        checkEq(7, ib.getInt(8), "info slot_count");
        checkEq(HostQueryCodec.SERVER_MENU_FLAG_IS_DEDICATED, ib.getInt(12), "info dedicated flag");
        checkEq(0L, ib.getLong(16), "info null MenuType -> 0");

        // encodeMenuSlots: apples share eq_id, sword differs
        byte[] sbuf = new byte[4 + 7 * HostQueryCodec.SERVER_MENU_SLOT_BYTES];
        checkEq(sbuf.length, Mc264ServerMenu.encodeMenuSlots(menu, null, null, 7, sbuf), "slots len");
        ByteBuffer sb = ByteBuffer.wrap(sbuf).order(ByteOrder.LITTLE_ENDIAN);
        long eq0 = sb.getLong(4 + 8);
        long eq1 = sb.getLong(4 + 32 + 8);
        long eq2 = sb.getLong(4 + 64 + 8);
        check(eq0 != 0 && eq1 != 0 && eq0 != eq1 && eq1 == eq2, "eq_id groups matching stacks");

        // Permute rejections (must leave box untouched!)
        checkEq(HostQueryCodec.MENU_OP_ERR_BAD_ARGS,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 1}, null), "non-bijection rejected");
        checkEq(HostQueryCodec.MENU_OP_ERR_BAD_ARGS,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 1, 0, 2}, null), "dup src rejected");
        checkEq(HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 4, 4, 0}, null), "mixed container rejected");
        checkEq(HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{6, 6}, null), "result slot rejected");
        check(box.getItem(0).is(Items.DIAMOND_SWORD), "box untouched after rejections");

        // Permute 3-cycle 0->3, 3->1, 1->0 preserving custom name & damage
        checkEq(3, Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 3, 3, 1, 1, 0}, null), "3-cycle moved 3");
        check(box.getItem(3).is(Items.DIAMOND_SWORD), "sword moved to 3");
        checkStr("Excalibur", box.getItem(3).get(DataComponents.CUSTOM_NAME).getString(), "custom name preserved");
        checkEq(42, box.getItem(3).getDamageValue(), "damage preserved");
        check(box.getItem(0).is(Items.APPLE) && box.getItem(0).getCount() == 10, "apple 10 at 0");
        check(box.getItem(1).isEmpty(), "slot 1 empty");

        // Move: collect partial apples (0 has 10, 2 has 20 -> 0 gets 30, 2 empty)
        checkEq(HostQueryCodec.MENU_OP_ERR_BAD_ARGS,
            Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0, 2}, new int[]{0, 2}, 0, 0, null),
            "overlap rejected without COLLECT_SAME");
        int collected = Mc264ServerMenu.moveMenu(
            menu, null, null, new int[]{0, 1, 2, 3}, new int[]{0, 1, 2, 3},
            HostQueryCodec.MENU_MOVE_COLLECT_SAME | HostQueryCodec.MENU_MOVE_REVERSE_SRC
                | HostQueryCodec.MENU_MOVE_VALIDATE_TYPE | HostQueryCodec.MENU_MOVE_VALIDATE_SIZE,
            0, null);
        checkEq(20, collected, "collected 20 apples");
        checkEq(30, box.getItem(0).getCount(), "slot 0 has 30 apples");
        check(box.getItem(2).isEmpty(), "slot 2 emptied");

        // Stack-fill (no ALLOW_EMPTY) into empty `other` moves 0; with matching apple merges.
        checkEq(0, Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0, 3}, new int[]{4, 5}, 0, 0, null),
            "stack_fill skips empty dst");
        other.setItem(0, new ItemStack(Items.APPLE, 50));
        checkEq(14, Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0, 3}, new int[]{4, 5}, 0, 0, null),
            "stack_fill fills 50->64");
        checkEq(64, other.getItem(0).getCount(), "other[0]=64");
        checkEq(16, box.getItem(0).getCount(), "box[0]=16");

        // Transfer (ALLOW_EMPTY) moves remaining 16 apples into other[1].
        checkEq(16, Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0}, new int[]{4, 5},
            HostQueryCodec.MENU_MOVE_ALLOW_EMPTY, 0, null), "transfer 16");
        checkEq(16, other.getItem(1).getCount(), "other[1]=16");
        check(box.getItem(0).isEmpty(), "box[0] empty");

        // Mismatch detection on a buggy slot that discards 2 items on safeInsert.
        SimpleContainer weird = new SimpleContainer(2);
        weird.setItem(0, new ItemStack(Items.APPLE, 10));
        TestMenu wm = new TestMenu(9);
        wm.add(new Slot(weird, 0, 0, 0, Slot.Section.CONTAINER));
        wm.add(new Slot(weird, 1, 0, 0, Slot.Section.CONTAINER) {
            @Override
            public ItemStack safeInsert(ItemStack st) {
                set(st.copyWithCount(Math.max(0, st.getCount() - 2)));
                return ItemStack.EMPTY;
            }
        });
        int mrc = Mc264ServerMenu.moveMenu(wm, null, null, new int[]{0}, new int[]{1},
            HostQueryCodec.MENU_MOVE_ALLOW_EMPTY | HostQueryCodec.MENU_MOVE_VALIDATE_SIZE
                | HostQueryCodec.MENU_MOVE_ABORT_ON_MISMATCH, 0, null);
        checkEq(HostQueryCodec.MENU_OP_ERR_MISMATCH, mrc, "size mismatch detected");
    }

    private static void testCreativeOpPlanning() {
        SimpleContainer inv = new SimpleContainer(10);
        ItemStack named = new ItemStack(Items.APPLE, 5);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Golden-ish"));
        inv.setItem(1, named);
        inv.setItem(2, new ItemStack(Items.STONE, 10));
        TestMenu m = new TestMenu(0);
        for (int i = 0; i < 10; i++) {
            m.add(new Slot(inv, i, 0, 0, Slot.Section.CONTAINER));
        }
        // Swap 1 <-> 2 (snapshot before write!) and clear 3.
        byte[] ops = new byte[18];
        ByteBuffer bb = ByteBuffer.wrap(ops).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort(0, (short) 1).putShort(2, (short) 2).putShort(4, (short) 5);
        bb.putShort(6, (short) 2).putShort(8, (short) 1).putShort(10, (short) 10);
        bb.putShort(12, (short) 0).putShort(14, (short) 3).putShort(16, (short) 0);
        ItemStack[] planned = Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 3);
        check(planned != null && planned.length == 3, "valid creative plan");
        checkStr("Golden-ish", planned[0].get(DataComponents.CUSTOM_NAME).getString(), "creative preserves components");
        check(planned[1].is(Items.STONE) && planned[1].getCount() == 10, "creative stone 10");
        check(planned[2].isEmpty(), "creative clear");

        // Reject dst=0 (craft result), duplicate dst, and count > maxStackSize.
        bb.putShort(2, (short) 0);
        check(Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 1) == null, "reject dst=0");
        bb.putShort(2, (short) 1);
        check(Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 2) == null, "reject dup dst");
        bb.putShort(2, (short) 2).putShort(4, (short) 65);
        check(Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 1) == null, "reject qty > maxStack");
    }
}
