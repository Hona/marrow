package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAssetsCodec;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ScreenMetaCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.AbstractContainerEventHandler;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarrationElementOutput;

/**
 * Unit tests for Pillar P PR 1 (GAP-EMI-01, GAP-EMI-03, GAP-EMI-06; GAP-EMI-02 landed in #809):
 * {@code SUPPRESS_INVENTORY_EFFECTS}, {@code SCREEN_FLAG_RECIPE_BOOK_OPEN}/{@code EFFECTS_VISIBLE},
 * {@code MMX1} companion exclusion rects, {@code EVENT_RECIPE_BOOK_TOGGLE}, {@code mob_effect}
 * sprite aliases, {@code MAX_CREATIVE_TAB_STACKS = 2048}, and {@link HostQueryCodec} ops 40..42.
 */
public final class Mc264PillarPPr1Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    public static void main(String[] args) {
        testFlagsAndCodecs();
        testFocusedTextInputDetection();
        testMmx1Encoding();
        testMobEffectAliases();
        testEffectsHeightMath();
        testEmiQueryValidation();
        System.out.println("[Mc264PillarPPr1Test] PASS (" + checks + " checks)");
    }

    private static void testFlagsAndCodecs() {
        checkEq(1 << 8, HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS, "SUPPRESS_INVENTORY_EFFECTS bit 8");
        checkEq(HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS,
            HudPhaseCodec.SUPPRESS_VALID_MASK & HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS,
            "SUPPRESS_INVENTORY_EFFECTS in valid mask");
        checkEq(0, HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS & 0xFF, "disjoint from bits 0..7");

        checkEq(1 << 12, MenuScreenCodec.SCREEN_FLAG_RECIPE_BOOK_OPEN, "SCREEN_FLAG_RECIPE_BOOK_OPEN bit 12");
        checkEq(1 << 13, MenuScreenCodec.SCREEN_FLAG_EFFECTS_VISIBLE, "SCREEN_FLAG_EFFECTS_VISIBLE bit 13");
        checkEq(1 << 14, MenuScreenCodec.SCREEN_FLAG_PAUSES, "SCREEN_FLAG_PAUSES bit 14");
        checkEq(1 << 15, MenuScreenCodec.SCREEN_FLAG_NON_CONTAINER, "SCREEN_FLAG_NON_CONTAINER bit 15");
        checkEq(1 << 16, MenuScreenCodec.SCREEN_FLAG_DISABLE_OVERLAYS, "SCREEN_FLAG_DISABLE_OVERLAYS bit 16");
        checkEq(1 << 17, MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED, "SCREEN_FLAG_TEXT_FOCUSED bit 17");
        checkEq(0, MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED & 0x1_FFFF,
            "SCREEN_FLAG_TEXT_FOCUSED disjoint from bits 0..16");
        checkEq(0, MenuScreenCodec.SCREEN_META_OPT_MASK & MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED,
            "SCREEN_FLAG_TEXT_FOCUSED excluded from SCREEN_META_OPT_MASK");
        check(!MenuScreenCodec.isTextFocused(0), "isTextFocused false when clear");
        check(MenuScreenCodec.isTextFocused(MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED), "isTextFocused true when set");
        check(MenuScreenCodec.allowsOverlays(MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED),
            "TEXT_FOCUSED allows overlays");
        int newScreenBits = MenuScreenCodec.SCREEN_FLAG_PAUSES
            | MenuScreenCodec.SCREEN_FLAG_NON_CONTAINER
            | MenuScreenCodec.SCREEN_FLAG_DISABLE_OVERLAYS
            | MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED;
        checkEq(0, newScreenBits & 0x3FFF, "new MenuScreenInfo flags disjoint from bits 0..13");
        checkEq(
            MenuScreenCodec.SCREEN_FLAG_DISABLE_TWEAKS
                | MenuScreenCodec.SCREEN_FLAG_DISABLE_WHEEL
                | MenuScreenCodec.SCREEN_FLAG_DISABLE_OVERLAYS,
            MenuScreenCodec.SCREEN_META_OPT_MASK,
            "SCREEN_META_OPT_MASK includes DISABLE_OVERLAYS only"
        );
        check(MenuScreenCodec.allowsOverlays(0), "vanilla container allows overlays");
        check(MenuScreenCodec.allowsOverlays(
            MenuScreenCodec.SCREEN_FLAG_MARROW_SCREEN | MenuScreenCodec.SCREEN_FLAG_DISABLE_TWEAKS
        ), "container MarrowScreen allows overlays");
        check(!MenuScreenCodec.allowsOverlays(
            MenuScreenCodec.SCREEN_FLAG_MARROW_SCREEN
                | MenuScreenCodec.SCREEN_FLAG_PAUSES
                | MenuScreenCodec.SCREEN_FLAG_NON_CONTAINER
        ), "non-container pausing MarrowScreen blocks overlays");
        check(!MenuScreenCodec.allowsOverlays(
            MenuScreenCodec.SCREEN_FLAG_MARROW_SCREEN | MenuScreenCodec.SCREEN_FLAG_DISABLE_OVERLAYS
        ), "DISABLE_OVERLAYS blocks overlays");
        byte[] siBuf = new byte[MenuScreenCodec.MENU_SCREEN_INFO_BYTES];
        int modMenuFlags = MenuScreenCodec.SCREEN_FLAG_MARROW_SCREEN | newScreenBits;
        MenuScreenCodec.putScreenInfo(siBuf, 0, 0L, -20789, 0, 0, 0, 0, -1, -1, modMenuFlags, 0L, 0, 0, 0, 0);
        checkEq(modMenuFlags, PlayerOpsCodec.le32(siBuf, 36), "putScreenInfo preserves bits 14..17");
        checkEq(16976, MenuScreenCodec.MMS1_MAX_RECORD_BYTES, "MMS1_MAX_RECORD_BYTES unchanged");

        checkEq(1 << 0, ScreenMetaCodec.SCREEN_FLAG_ALLOW_OVER_MENU, "SCREEN_FLAG_ALLOW_OVER_MENU bit 0");
        checkEq(1 << 1, ScreenMetaCodec.SCREEN_FLAG_PAUSE, "SCREEN_FLAG_PAUSE bit 1");
        checkEq(1 << 2, ScreenMetaCodec.SCREEN_FLAG_MENU_BG, "SCREEN_FLAG_MENU_BG bit 2");
        checkEq(1 << 3, ScreenMetaCodec.SCREEN_FLAG_NO_OVERLAYS, "SCREEN_FLAG_NO_OVERLAYS bit 3");
        checkEq(0x0F, ScreenMetaCodec.SCREEN_FLAG_VALID_MASK, "SCREEN_FLAG_VALID_MASK bits 0..3");
        checkEq(1 << 3, ScreenMetaCodec.REPLACE_NO_OVERLAYS, "REPLACE_NO_OVERLAYS bit 3");
        checkEq(0x0F, ScreenMetaCodec.REPLACE_VALID_MASK, "REPLACE_VALID_MASK bits 0..3");
        int btnFlags = ScreenMetaCodec.SCREEN_FLAG_ALLOW_OVER_MENU
            | ScreenMetaCodec.SCREEN_FLAG_PAUSE
            | ScreenMetaCodec.SCREEN_FLAG_MENU_BG;
        byte[] clickRec = ScreenMetaCodec.encodeMenuButtonClick(2, 1, 0x4D4D, btnFlags);
        checkEq(btnFlags, ByteBuffer.wrap(clickRec).order(ByteOrder.LITTLE_ENDIAN).getShort(18) & 0xFFFF,
            "encodeMenuButtonClick preserves ALLOW_OVER_MENU | PAUSE | MENU_BG");

        check(Mc264ScreenFlags.shouldSetPauseFlag(true, false, true), "vanilla pause screen sets FLAG_PAUSE");
        check(!Mc264ScreenFlags.shouldSetPauseFlag(true, false, false), "vanilla non-pause screen clears FLAG_PAUSE");
        check(Mc264ScreenFlags.shouldSetPauseFlag(false, true, true), "pausing MarrowScreen sets FLAG_PAUSE");
        check(!Mc264ScreenFlags.shouldSetPauseFlag(false, true, false), "container MarrowScreen clears FLAG_PAUSE");
        check(!Mc264ScreenFlags.shouldSetPauseFlag(false, false, true), "inactive screen clears FLAG_PAUSE");

        checkEq(5, ScreenMetaCodec.EVENT_RECIPE_BOOK_TOGGLE, "EVENT_RECIPE_BOOK_TOGGLE == 5");
        checkEq(1 << 4, ScreenMetaCodec.EV_RECIPE_BOOK_OPEN, "EV_RECIPE_BOOK_OPEN bit 4");
        check(ScreenMetaCodec.isValidEventKind(ScreenMetaCodec.EVENT_RECIPE_BOOK_TOGGLE), "event 5 valid");
        check(!ScreenMetaCodec.isValidEventKind(6), "event 6 rejected");
        byte[] mb = new byte[ScreenMetaCodec.MSL1_MAILBOX_BYTES];
        check(ScreenMetaCodec.encodeLifecycleMailbox(
            mb, ScreenMetaCodec.EVENT_RECIPE_BOOK_TOGGLE, ScreenMetaCodec.KIND_OTHER,
            ScreenMetaCodec.EV_IN_WORLD | ScreenMetaCodec.EV_RECIPE_BOOK_OPEN,
            640, 360, 123L, 0L, 0L), "encode MSL1 recipe book toggle");
        ByteBuffer bb = ByteBuffer.wrap(mb).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(ScreenMetaCodec.EVENT_RECIPE_BOOK_TOGGLE, bb.getInt(4), "MSL1 kind");
        checkEq(ScreenMetaCodec.EV_IN_WORLD | ScreenMetaCodec.EV_RECIPE_BOOK_OPEN, bb.getInt(12), "MSL1 flags");

        checkEq(2048, ClientMediaCodec.MAX_CREATIVE_TAB_STACKS, "MAX_CREATIVE_TAB_STACKS == 2048");
        checkEq(40, HostQueryCodec.OP_CREATIVE_TAB_STACKS, "HQ op 40");
        checkEq(41, HostQueryCodec.OP_COMPONENT_INTERN_SNBT_CLIENT, "HQ op 41");
        checkEq(42, HostQueryCodec.OP_MENU_SELECTABLE_RECIPES, "HQ op 42");
        checkEq(20, HostQueryCodec.CREATIVE_TAB_ENTRY_BYTES, "creative tab entry 20 B");
        checkEq(16, HostQueryCodec.SELECTABLE_RECIPE_BYTES, "selectable recipe entry 16 B");
    }

    private static void testMmx1Encoding() {
        byte[] buf = new byte[MenuScreenCodec.MMX1_MAX_RECORD_BYTES];
        checkEq(16, MenuScreenCodec.encodeExclusions(buf, 3, null, 0), "empty MMX1 is 16 B");
        checkEq(MenuScreenCodec.MMX1_MAGIC, PlayerOpsCodec.le32(buf, 0), "MMX1 magic");
        checkEq(0, PlayerOpsCodec.le32(buf, 4), "MMX1 count 0");
        checkEq(3, PlayerOpsCodec.le32(buf, 8), "MMX1 containerId");

        float[] rects = new float[] { 10.0f, 20.0f, 147.0f, 166.0f, 410.0f, 20.0f, 96.0f, 65.0f };
        int n = MenuScreenCodec.encodeExclusions(buf, 0, rects, 2);
        checkEq(48, n, "2-rect MMX1 is 48 B");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(buf, 16)) == 10.0f, "r0.x");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(buf, 24)) == 147.0f, "r0.w");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(buf, 32)) == 410.0f, "r1.x");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(buf, 44)) == 65.0f, "r1.h");

        checkEq(0, MenuScreenCodec.encodeExclusions(buf, 0, new float[] { 0, 0, 0, 10 }, 1), "zero w rejected");
        checkEq(0, MenuScreenCodec.encodeExclusions(buf, 0, new float[] { Float.NaN, 0, 10, 10 }, 1), "NaN rejected");
        checkEq(0, MenuScreenCodec.encodeExclusions(buf, 0, rects, 9), "count > 8 rejected");
        checkEq(0, MenuScreenCodec.encodeExclusions(new byte[32], 0, rects, 2), "short dst rejected");
    }

    private static void testMobEffectAliases() {
        List<String> aliases = HostAssetsCodec.aliasesForResource("minecraft", "textures/mob_effect/speed.png");
        check(aliases.contains("minecraft:textures/mob_effect/speed.png"), "full alias");
        check(aliases.contains("assets/minecraft/textures/mob_effect/speed.png"), "asset alias");
        check(aliases.contains("minecraft:mob_effect/speed"), "short mob_effect alias");
    }

    private static void testEffectsHeightMath() {
        checkEq(0, Mc264EmiMenu.computeEffectsHeight(0), "0 effects");
        checkEq(32, Mc264EmiMenu.computeEffectsHeight(1), "1 effect");
        checkEq(65, Mc264EmiMenu.computeEffectsHeight(2), "2 effects");
        checkEq(164, Mc264EmiMenu.computeEffectsHeight(5), "5 effects uncompressed");
        checkEq(162, Mc264EmiMenu.computeEffectsHeight(6), "6 effects compressed (step=26)");
    }

    private static void testEmiQueryValidation() {
        byte[] out = new byte[64];
        checkEq(HostQueryCodec.ERR_NOT_FOUND, Mc264EmiMenu.handleCreativeTabStacks(new byte[8], out), "bad len 40");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, Mc264EmiMenu.handleComponentInternSnbtClient(new byte[8], out), "bad len 41");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, Mc264EmiMenu.handleMenuSelectableRecipes(new byte[2], out), "bad len 42");

        byte[] snbtReq = new byte[14];
        snbtReq[4] = (byte) PlayerOpsCodec.SNBT_ITEM_COMPONENTS;
        snbtReq[5] = 1;
        PlayerOpsCodec.putLe32(snbtReq, 8, 2);
        snbtReq[12] = '{';
        snbtReq[13] = '}';
        checkEq(4L, Mc264EmiMenu.handleComponentInternSnbtClient(snbtReq, out), "bad pad returns 4B");
        checkEq(ComponentInternBridge.META_ID_INVALID, PlayerOpsCodec.le32(out, 0), "bad pad -> META_ID_INVALID");
        checkEq(ComponentInternBridge.META_ID_INVALID,
            Mc264EmiMenu.internSnbtClient(null, null, null, 0, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, snbtReq, 12, 2),
            "null registries -> META_ID_INVALID");
    }

    private static void testFocusedTextInputDetection() {
        check(!Mc264ScreenFlags.hasFocusedTextInput(null), "null has no focused text input");
        check(!Mc264ScreenFlags.hasFocusedTextInput("screen"), "non-container has no focused text input");
        check(!Mc264ContainerScreen.isTextFocusStale(null), "null mc is never stale");

        StubContainer root = new StubContainer();
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "empty focus has no text input");

        GuiEventListener nonText = new GuiEventListener() {
            private boolean focused;
            @Override public void setFocused(boolean f) { this.focused = f; }
            @Override public boolean isFocused() { return focused; }
        };
        root.setFocused(nonText);
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "non-EditBox focus is not text input");

        StubTextWidget box = new StubTextWidget();
        box.captures = true;
        root.setFocused(box);
        check(Mc264ScreenFlags.hasFocusedTextInput(root), "direct capturing text widget sets text focus");

        box.captures = false;
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "non-capturing text widget (uneditable/arrow-nav) clears text focus");

        box.captures = true;
        box.setVisible(false);
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "hidden text widget clears text focus");

        box.setVisible(true);
        box.active = false;
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "inactive text widget clears text focus");

        box.active = true;
        StubContainerWidget nested = new StubContainerWidget();
        root.setFocused(nested);
        nested.setFocused(box);
        check(Mc264ScreenFlags.hasFocusedTextInput(root), "nested container widget text focus detected");

        // Mirrors RecipeBookComponent.setVisible(false) leaving a stale focused searchBox.
        nested.setVisible(false);
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "hidden nested container clears text focus");
        check(!Mc264ScreenFlags.hasFocusedTextInput(nested), "hidden root container widget clears text focus");

        // Mirrors RecipeBookComponent.capturesInput() returning true directly while visible, ignored when hidden.
        nested.setFocused((GuiEventListener) null);
        nested.captures = true;
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "hidden capturing container clears text focus");
        nested.setVisible(true);
        check(Mc264ScreenFlags.hasFocusedTextInput(root), "visible capturing container sets text focus");

        nested.captures = false;
        nested.setFocused(box);
        nested.active = false;
        check(!Mc264ScreenFlags.hasFocusedTextInput(root), "inactive nested container clears text focus");

        // Depth cap (MAX_FOCUS_DEPTH = 8) bounds cycles and overly deep focus chains.
        StubContainer cycle = new StubContainer();
        cycle.directFocused = cycle;
        check(!Mc264ScreenFlags.hasFocusedTextInput(cycle), "cyclic focus chain terminates cleanly");

        StubContainer deep = new StubContainer();
        StubContainer cur = deep;
        for (int i = 0; i < 8; i++) {
            StubContainer next = new StubContainer();
            cur.directFocused = next;
            cur = next;
        }
        cur.directFocused = box;
        check(!Mc264ScreenFlags.hasFocusedTextInput(deep), "focus chain past MAX_FOCUS_DEPTH returns false");
    }

    private static final class StubContainer extends AbstractContainerEventHandler {
        GuiEventListener directFocused;

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of();
        }

        @Override
        public GuiEventListener getFocused() {
            return directFocused != null ? directFocused : super.getFocused();
        }
    }

    // Extends AbstractWidget directly (not AbstractScrollArea/EditBox) so the test avoids
    // Identifier.<clinit> on CI's minimal compile-only MARROW_MC264_CP (no netty-codec).
    private static final class StubContainerWidget extends AbstractWidget implements ContainerEventHandler {
        private GuiEventListener focusedChild;
        private boolean dragging;
        boolean captures;

        StubContainerWidget() {
            super(0, 0, 100, 100, null);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of();
        }

        @Override
        public boolean isDragging() {
            return dragging;
        }

        @Override
        public void setDragging(boolean dragging) {
            this.dragging = dragging;
        }

        @Override
        public GuiEventListener getFocused() {
            return focusedChild;
        }

        @Override
        public void setFocused(GuiEventListener listener) {
            if (this.focusedChild != null) {
                this.focusedChild.setFocused(false);
            }
            if (listener != null) {
                listener.setFocused(true);
            }
            this.focusedChild = listener;
        }

        @Override
        public boolean isFocused() {
            return ContainerEventHandler.super.isFocused();
        }

        @Override
        public void setFocused(boolean focused) {
            ContainerEventHandler.super.setFocused(focused);
        }

        @Override
        public boolean capturesInput() {
            return captures;
        }

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor graphics) {}

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {}
    }

    private static final class StubTextWidget extends AbstractWidget {
        boolean captures;

        StubTextWidget() {
            super(0, 0, 100, 20, null);
        }

        @Override
        public boolean capturesInput() {
            return captures && isActive() && isFocused();
        }

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor graphics) {}

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {}
    }
}
