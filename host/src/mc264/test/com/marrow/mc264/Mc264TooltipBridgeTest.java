package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongToIntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link Mc264TooltipBridge}
 * (rich-text parsing, tooltip-line encoding, replay-command validation, RGBA/ARGB conversion),
 * {@link Mc264ItemComponents#isBlockedFromContainer}, and server-authoritative bundle-style
 * slot-stacking query/result validation.
 */
public final class Mc264TooltipBridgeTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264TooltipBridgeTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264TooltipBridgeTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264TooltipBridgeTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        int passed = Runner.runAll();
        System.out.println("[Mc264TooltipBridgeTest] PASS (" + passed + " checks)");
    }

    private static final class Runner {
        private static int checks;

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static void checkEq(Object expected, Object actual, String msg) {
            checks++;
            if (!Objects.equals(expected, actual)) {
                throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
            }
        }

        static int runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider regs = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(regs)) {
                p.apply();
            }

            // 1. RGBA (0xRRGGBBAA) -> ARGB (0xAARRGGBB).
            checkEq(0xCC112233, Mc264TooltipBridge.rgbaToArgb(0x112233CC), "rgbaToArgb");
            checkEq(0xFFFFAA00, Mc264TooltipBridge.rgbaToArgb(0xFFAA00FF), "rgbaToArgb gold");
            checkEq(0xFF000000, Mc264TooltipBridge.rgbaToArgb(0x000000FF), "rgbaToArgb black");

            // 2. Rich-text parsing: legacy § codes, §#RRGGBB, base color/style, translatable.
            Component plain = Mc264TooltipBridge.parseRichComponent("Max. 9 blocks", 0xAAAAAAFF, HostQueryCodec.TT_STYLE_ITALIC);
            checkEq("Max. 9 blocks", plain.getString(), "plain text");
            checkEq(0xAAAAAA, plain.getStyle().getColor().getValue(), "plain base rgb");
            check(plain.getStyle().isItalic(), "plain italic");

            Component inherit = Mc264TooltipBridge.parseRichComponent("Empty Scroll", 0, 0);
            check(inherit.getStyle().getColor() == null, "rgba=0 inherits default color");
            check(!inherit.getStyle().isItalic(), "not italic by default");

            Component mixed = Mc264TooltipBridge.parseRichComponent("\u00A76Left Shift: \u00A7fview \u00A7#12AB34\u00A7lcontents\u00A7r!", 0x55FFFFFF, 0);
            checkEq("Left Shift: view contents!", mixed.getString(), "mixed stripped string");
            checkEq(4, mixed.getSiblings().size(), "mixed sibling count");
            checkEq(0xFFAA00, mixed.getSiblings().get(0).getStyle().getColor().getValue(), "gold span");
            checkEq(0xFFFFFF, mixed.getSiblings().get(1).getStyle().getColor().getValue(), "white span");
            checkEq(0x12AB34, mixed.getSiblings().get(2).getStyle().getColor().getValue(), "hex span");
            check(mixed.getSiblings().get(2).getStyle().isBold(), "hex bold");
            checkEq(0x55FFFF, mixed.getSiblings().get(3).getStyle().getColor().getValue(), "reset restores base");

            Component tr = Mc264TooltipBridge.parseRichComponent("item.minecraft.apple", 0, HostQueryCodec.TT_LINE_TRANSLATABLE);
            checkEq("Apple", tr.getString(), "translatable key resolves");

            // 3. encodeTooltipLinesResponse: full, probe, truncated prefix, multi-span, 64-line cap.
            Component l0 = Component.literal("Shulker Box").withStyle(Style.EMPTY.withColor(0xFFFF55));
            Component l1 = mixed;
            byte[] out = new byte[256];
            long written = Mc264TooltipBridge.encodeTooltipLinesResponse(List.of(l0, l1), out, 252);
            ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            int fullLen = bb.getInt(0);
            checkEq(4L + fullLen, written, "full response length");
            checkEq(2, bb.getShort(4) & 0xFFFF, "line count 2");
            checkEq(0, bb.getShort(6) & 0xFFFF, "not truncated");
            checkEq(0xFFFF55FF, bb.getInt(8), "line 0 rgba");
            int l0Len = bb.getShort(14) & 0xFFFF;
            checkEq("Shulker Box", new String(out, 16, l0Len, StandardCharsets.UTF_8), "line 0 text");
            int l1Off = 16 + l0Len;
            checkEq(0xFFAA00FF, bb.getInt(l1Off), "line 1 primary gold rgba");
            int l1Len = bb.getShort(l1Off + 6) & 0xFFFF;
            String l1Str = new String(out, l1Off + 8, l1Len, StandardCharsets.UTF_8);
            check(l1Str.contains("\u00A7fview ") && l1Str.contains("\u00A7#12AB34\u00A7lcontents"), "line 1 preserves spans: " + l1Str);

            // Sizing probe (maxOut = 0).
            byte[] probe = new byte[4];
            checkEq(4L, Mc264TooltipBridge.encodeTooltipLinesResponse(List.of(l0, l1), probe, 0), "probe writes 4B");
            checkEq(fullLen, ByteBuffer.wrap(probe).order(ByteOrder.LITTLE_ENDIAN).getInt(0), "probe returns fullLen");

            // Truncated prefix keeps only line 0 and sets TT_LINES_TRUNCATED.
            byte[] small = new byte[32];
            long sw = Mc264TooltipBridge.encodeTooltipLinesResponse(List.of(l0, l1), small, 24);
            ByteBuffer sbb = ByteBuffer.wrap(small).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(fullLen, sbb.getInt(0), "truncated still reports fullLen");
            checkEq(1, sbb.getShort(4) & 0xFFFF, "truncated keeps 1 complete line");
            checkEq(HostQueryCodec.TT_LINES_TRUNCATED, sbb.getShort(6) & 0xFFFF, "truncated flag set");
            checkEq(4L + 4L + 8L + l0Len, sw, "truncated exact byte count");

            // 70 lines capped at 64 with TT_LINES_TRUNCATED.
            List<Component> many = new ArrayList<>();
            for (int i = 0; i < 70; i++) {
                many.add(Component.literal("L" + i));
            }
            byte[] big = new byte[4 + HostQueryCodec.TOOLTIP_MAX_QUERY_BYTES];
            Mc264TooltipBridge.encodeTooltipLinesResponse(many, big, HostQueryCodec.TOOLTIP_MAX_QUERY_BYTES);
            ByteBuffer bbb = ByteBuffer.wrap(big).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(64, bbb.getShort(4) & 0xFFFF, "capped at 64 lines");
            checkEq(HostQueryCodec.TT_LINES_TRUNCATED, bbb.getShort(6) & 0xFFFF, "64-line cap sets truncated");

            // 4. validateTooltipCmds: all 5 ops + malformed rejection.
            ByteBuffer cb = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
            cb.put((byte) HostQueryCodec.TT_CMD_FILL).putShort((short) -1).putShort((short) 0)
                .putShort((short) 64).putShort((short) 20).putInt(0x101018CC);
            byte[] texId = "minecraft:textures/gui/sprites/hud/food_full.png".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_BLIT_TEX).putShort((short) 0).putShort((short) 0)
                .putShort((short) 9).putShort((short) 9).putFloat(0f).putFloat(0f)
                .putShort((short) 9).putShort((short) 9).putShort((short) 9).putShort((short) 9)
                .putInt(0xFFFFFFFF).putShort((short) texId.length).put(texId);
            byte[] sprId = "minecraft:hud/food_half".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_BLIT_SPRITE).putShort((short) 10).putShort((short) 0)
                .putShort((short) 9).putShort((short) 9).putInt(0xFFFFFFFF)
                .putShort((short) sprId.length).put(sprId);
            byte[] lbl = "x4".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_ITEM).put((byte) HostQueryCodec.TT_ITEM_DECORATIONS)
                .putShort((short) 20).putShort((short) 0).putLong(Xxh64.hash("minecraft:apple"))
                .putInt(0).putInt(4).putShort((short) lbl.length).put(lbl);
            byte[] txt = "x3".getBytes(StandardCharsets.UTF_8);
            cb.put((byte) HostQueryCodec.TT_CMD_TEXT).put((byte) HostQueryCodec.TT_TEXT_SHADOW)
                .putShort((short) 38).putShort((short) 4).putFloat(0.75f).putInt(0xFFFFFFFF)
                .putShort((short) txt.length).put(txt);
            int clen = cb.position();
            check(Mc264TooltipBridge.validateTooltipCmds(cb.array(), 0, clen), "valid 5-op cmd buffer");
            check(Mc264TooltipBridge.validateTooltipCmds(cb.array(), 0, 0), "empty cmd buffer valid");
            check(!Mc264TooltipBridge.validateTooltipCmds(cb.array(), 0, clen - 1), "truncated rejected");

            // Bad Identifier (uppercase) rejected.
            byte[] badId = "BAD:UPPER".getBytes(StandardCharsets.UTF_8);
            ByteBuffer badSpr = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            badSpr.put((byte) HostQueryCodec.TT_CMD_BLIT_SPRITE).putShort((short) 0).putShort((short) 0)
                .putShort((short) 9).putShort((short) 9).putInt(-1).putShort((short) badId.length).put(badId);
            check(!Mc264TooltipBridge.validateTooltipCmds(badSpr.array(), 0, badSpr.position()), "bad sprite id rejected");

            // NaN text scale rejected.
            ByteBuffer badTxt = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            badTxt.put((byte) HostQueryCodec.TT_CMD_TEXT).put((byte) 0).putShort((short) 0).putShort((short) 0)
                .putFloat(Float.NaN).putInt(-1).putShort((short) 0);
            check(!Mc264TooltipBridge.validateTooltipCmds(badTxt.array(), 0, badTxt.position()), "NaN scale rejected");

            // 5. isBlockedFromContainer: vanilla, ITEM_NO_CONTAINER_NEST, MITX canFit=false, ITEM_NO_CONTAINER_WHEN_META.
            check(!Mc264ItemComponents.isBlockedFromContainer(ItemStack.EMPTY), "empty allowed");
            check(!Mc264ItemComponents.isBlockedFromContainer(new ItemStack(Items.APPLE)), "apple allowed");
            ItemStack namedApple = new ItemStack(Items.APPLE);
            namedApple.set(DataComponents.CUSTOM_NAME, Component.literal("Named"));
            check(!Mc264ItemComponents.isBlockedFromContainer(namedApple), "named vanilla apple allowed");
            check(!Mc264ItemComponents.isBlockedFromContainerFlags(0, true, false), "plain marrow item allowed");
            check(!Mc264ItemComponents.isBlockedFromContainerFlags(0, true, true), "plain patched marrow item allowed");
            check(Mc264ItemComponents.isBlockedFromContainerFlags(ItemDef88.ITEM_NO_CONTAINER_NEST, true, false), "ITEM_NO_CONTAINER_NEST blocked");
            check(Mc264ItemComponents.isBlockedFromContainerFlags(0, false, false), "MITX canFit=false blocked");
            check(!Mc264ItemComponents.isBlockedFromContainerFlags(ItemDef88.ITEM_NO_CONTAINER_WHEN_META, true, false), "empty ITEM_NO_CONTAINER_WHEN_META allowed");
            check(Mc264ItemComponents.isBlockedFromContainerFlags(ItemDef88.ITEM_NO_CONTAINER_WHEN_META, true, true), "patched ITEM_NO_CONTAINER_WHEN_META blocked");

            // 6. Bundle-style slot-stacking session (OP_ITEM_STACK_CLICK_CONTEXT / SET_RESULT).
            Path tmp = Files.createTempDirectory("marrow-tt-test-");
            HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
            HostDiagRing diag = rt.diagnostics();
            java.util.function.LongFunction<Item> resolver = h -> {
                for (Item it : BuiltInRegistries.ITEM) {
                    Identifier id = BuiltInRegistries.ITEM.getKey(it);
                    if (id != null && Xxh64.hash(id.toString()) == h) {
                        return it;
                    }
                }
                return null;
            };
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> regs, resolver, diag);
            Mc264ItemComponents ic = new Mc264ItemComponents(
                rt, ser, () -> regs, resolver,
                st -> rt.componentBridge().internStack(st, ser),
                id -> null, null, null
            );

            long appleH = Xxh64.hash("minecraft:apple");
            long stickH = Xxh64.hash("minecraft:stick");
            long swordH = Xxh64.hash("minecraft:diamond_sword");
            SimpleContainer cont = new SimpleContainer(1);
            Slot normalSlot = new Slot(cont, 0, 0, 0, Slot.Section.INVENTORY);
            normalSlot.index = 5;
            Slot rejectSlot = new Slot(cont, 0, 0, 0, Slot.Section.RESULT) {
                @Override
                public boolean mayPlace(ItemStack s) {
                    return false;
                }
            };

            // Outside session returns ERR_NOT_FOUND / 0.
            byte[] ctxOut = new byte[48];
            byte[] boolOut = new byte[1];
            checkEq(HostQueryCodec.ERR_NOT_FOUND, ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_CONTEXT, new byte[0], ctxOut), "no active ctx");
            checkEq(1L, ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, new byte[32], boolOut), "set_result outside len");
            checkEq((byte) 0, boolOut[0], "set_result outside false");

            // Valid ON_ME swap + invalid meta / over-max-stack / mismatched empty rejected.
            ItemStack[] res = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), new ItemStack(Items.STICK, 2),
                normalSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, true,
                () -> {
                    checkEq(48L, ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_CONTEXT, new byte[0], ctxOut), "ctx len");
                    ByteBuffer cbb = ByteBuffer.wrap(ctxOut).order(ByteOrder.LITTLE_ENDIAN);
                    checkEq(appleH, cbb.getLong(0), "ctx self hash");
                    checkEq(stickH, cbb.getLong(16), "ctx other hash");
                    checkEq(2, cbb.getInt(28), "ctx other count");
                    checkEq(5, cbb.getInt(40), "ctx slot index");
                    checkEq(HostQueryCodec.STACK_CLICK_ON_ME, cbb.get(44), "ctx kind");
                    checkEq(HostQueryCodec.CLICK_ACTION_SECONDARY, cbb.get(45), "ctx action");

                    // Reject unknown meta_id, over-max-stack (2 swords), and mismatched empty.
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(appleH, 99999, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "unknown meta rejected");
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(swordH, 0, 2, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "over max stack rejected");
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(appleH, 0, 0, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "mismatched empty rejected");

                    // Accept valid swap (sword x1 in slot, empty cursor).
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(swordH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 1, boolOut[0], "valid result accepted");
                }
            );
            check(res != null && res[0].is(Items.DIAMOND_SWORD) && res[1].isEmpty(), "staged result applied");

            // Clear-on-trap (0-byte payload) discards staged result.
            ItemStack[] cleared = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), ItemStack.EMPTY,
                normalSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, true,
                () -> {
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(stickH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 1, boolOut[0], "staged before trap");
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, new byte[0], boolOut);
                    checkEq((byte) 1, boolOut[0], "cleared on trap");
                }
            );
            check(cleared == null, "trap clear discards result");

            // slot.mayPlace == false and allowMod == false both reject.
            ItemStack[] blockedSlot = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), ItemStack.EMPTY,
                rejectSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, true,
                () -> {
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(stickH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "slot.mayPlace=false rejected");
                }
            );
            check(blockedSlot == null, "rejectSlot has no result");

            ItemStack[] noMod = ic.withTestStackClickSession(
                new ItemStack(Items.APPLE, 1), ItemStack.EMPTY,
                normalSlot, HostQueryCodec.STACK_CLICK_ON_ME, HostQueryCodec.CLICK_ACTION_SECONDARY, false,
                () -> {
                    ic.handle(HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT, packResult(stickH, 0, 1, 0L, 0, 0), boolOut);
                    checkEq((byte) 0, boolOut[0], "allowMod=false rejected");
                }
            );
            check(noMod == null, "noMod has no result");

            rt.shutdown();

            // 7. Issue #807: post-GUI Ui.tooltip_show_item dispatches HOOK_ITEM_TOOLTIP with
            // TT_FLAG_SHOW_ITEM when screenExtractDepth is 0, skips during active native dispatch,
            // restores depth/flags on throw, and blocks recursive Ui.tooltip_show_item loops.
            runPostGuiShowItemChecks(tmp.resolve("post-gui"), regs, resolver);

            return checks;
        }

        private static void runPostGuiShowItemChecks(
            Path dir,
            HolderLookup.Provider regs,
            java.util.function.LongFunction<Item> resolver
        ) throws Exception {
            Files.createDirectories(dir);
            StubTooltipBackend be = new StubTooltipBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, dir, HostAbi.MC_26_4_1, true, false, false);
            check(rt.init(0L), "i807: runtime init");
            try {
                OffHeapRegion fr = rt.hostFrame();
                fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_TOOLTIP | HostAbi.HOOK_HUD_2D);
                rt.syncHooksMask();

                Mc264StackSerializer ser = new Mc264StackSerializer(() -> regs, resolver, rt.diagnostics());
                java.util.function.ToIntFunction<ItemStack> interner = st -> rt.componentBridge().internStack(st, ser);
                Mc264ItemComponents ic = new Mc264ItemComponents(
                    rt, ser, () -> regs, resolver, interner, id -> null, null, null
                );
                Mc264TooltipBridge bridge = new Mc264TooltipBridge(interner, rt, ic);
                bridge.install();

                Item.TooltipContext ttCtx = Item.TooltipContext.EMPTY;
                long paperH = Xxh64.hash("minecraft:paper");
                long appleH = Xxh64.hash("minecraft:apple");
                long swordH = Xxh64.hash("minecraft:diamond_sword");
                ItemStack template = new ItemStack(Items.PAPER, 1);
                template.set(DataComponents.CUSTOM_NAME, Component.literal("Template"));
                int templateMeta = interner.applyAsInt(template);
                check(templateMeta > 0, "i807: template meta interned");

                byte[] boolOut = new byte[1];
                int[] tooltipCalls = new int[1];

                // 7a. Outside screen extraction (depth 0), HOOK_ITEM_TOOLTIP stays inactive.
                checkEq(0, bridge.screenExtractDepth(), "i807: initial depth 0");
                check(!bridge.canDispatchTooltipLines(), "i807: inactive at depth 0");
                check(bridge.dispatchTooltipLines(template, ttCtx, null, TooltipFlag.Default.NORMAL, 0) == null,
                    "i807: dispatchTooltipLines skipped at depth 0");
                check(Mc264TooltipBridge.onGetTooltipLines(template, ttCtx, null, TooltipFlag.Default.NORMAL) == null,
                    "i807: onGetTooltipLines skipped at depth 0");
                checkEq(0, tooltipCalls[0], "i807: zero dispatches at depth 0");

                // 7b. Post-GUI flush elevates screenExtractDepth (0 -> 1 -> 0), dispatches
                // HOOK_ITEM_TOOLTIP with TT_FLAG_SHOW_ITEM and request coords, and keeps added lines.
                checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(paperH, templateMeta, 1, 120, 80), boolOut), "i807: queue len");
                checkEq((byte) 1, boolOut[0], "i807: queue accepted");
                check(bridge.canFlushPostGuiShowItem(), "i807: pending flush ready");
                check(!Mc264TooltipBridge.hasPendingPostGuiShowItem(null), "i807: null mc hasPending false");
                Mc264TooltipBridge.flushPostGuiShowItem(null);
                check(bridge.canFlushPostGuiShowItem(), "i807: null mc flush preserves request");

                int expectedFlags = HostQueryCodec.TT_FLAG_SHOW_ITEM | HostQueryCodec.TT_FLAG_SHIFT;
                be.onDispatch = hookBit -> {
                    if (hookBit != HostAbi.HOOK_ITEM_TOOLTIP) {
                        return 0;
                    }
                    tooltipCalls[0]++;
                    check(rt.isInNativeDispatch(), "i807: in native dispatch during hook");
                    checkEq(paperH, fr.getLong(HostAbi.HF_HELD_STACK), "i807: frame item hash");
                    checkEq(1, fr.getInt(HostAbi.HF_HELD_STACK + 8L), "i807: frame count");
                    checkEq(templateMeta, fr.getInt(HostAbi.HF_HELD_STACK + 12L), "i807: frame meta");
                    checkEq(expectedFlags, fr.getInt(HostAbi.HF_INTERACT_FLAGS), "i807: frame flags");

                    byte[] ctxBuf = new byte[HostQueryCodec.TOOLTIP_CONTEXT_BYTES];
                    checkEq((long) HostQueryCodec.TOOLTIP_CONTEXT_BYTES,
                        ic.handle(HostQueryCodec.OP_TOOLTIP_CONTEXT, new byte[0], ctxBuf), "i807: ctx len");
                    ByteBuffer cb = ByteBuffer.wrap(ctxBuf).order(ByteOrder.LITTLE_ENDIAN);
                    checkEq(paperH, cb.getLong(0), "i807: ctx hash");
                    checkEq(templateMeta, cb.getInt(8), "i807: ctx meta");
                    checkEq(1, cb.getInt(12), "i807: ctx count");
                    checkEq(expectedFlags, cb.getInt(16), "i807: ctx flags");
                    checkEq(-1, cb.getInt(20), "i807: ctx containerId");
                    checkEq(-1, cb.getInt(24), "i807: ctx slotIndex");
                    checkEq(120, cb.getInt(44), "i807: ctx mouseX");
                    checkEq(80, cb.getInt(48), "i807: ctx mouseY");
                    checkEq(HostQueryCodec.TT_KIND_LINES, cb.get(52), "i807: ctx kind");

                    byte[] addOut = new byte[1];
                    checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_ADD_LINE,
                        packAddLine("Name: MiniHouse", 0xAAAAAAFF, 0), addOut), "i807: add_line len");
                    checkEq((byte) 1, addOut[0], "i807: add_line accepted");

                    byte[] supOut = new byte[1];
                    ByteBuffer supIn = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(HostQueryCodec.TT_SUPPRESS_IMAGE);
                    checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SUPPRESS, supIn.array(), supOut),
                        "i807: suppress len");
                    checkEq((byte) 1, supOut[0], "i807: suppress accepted");
                    return 1;
                };

                List<List<Component>> captured = new ArrayList<>();
                ItemStack[] emittedStack = new ItemStack[1];
                boolean flushed = bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                    emittedStack[0] = stack;
                    checkEq(120, x, "i807: emit x");
                    checkEq(80, y, "i807: emit y");
                    checkEq(1, stack.getCount(), "i807: emit count");
                    checkEq(1, bridge.screenExtractDepth(), "i807: depth elevated to 1");
                    check(bridge.canDispatchTooltipLines(), "i807: active during post-GUI flush");
                    List<Component> lines = bridge.dispatchTooltipLines(
                        stack, ttCtx, null, TooltipFlag.Default.NORMAL, HostQueryCodec.TT_FLAG_SHIFT);
                    captured.add(lines);
                    checkEq(Optional.empty(), Mc264TooltipBridge.onGetTooltipImage(stack),
                        "i807: pendingSession active for image suppression");
                });
                check(flushed, "i807: flush ran");
                checkEq(1, tooltipCalls[0], "i807: HOOK_ITEM_TOOLTIP dispatched once");
                checkEq(1, captured.size(), "i807: captured 1 tooltip");
                List<Component> lines = captured.get(0);
                check(lines != null && lines.size() == 2, "i807: title + mod line returned");
                checkEq("Template", lines.get(0).getString(), "i807: line 0 title");
                checkEq("Name: MiniHouse", lines.get(1).getString(), "i807: line 1 mod line");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth restored to 0");
                check(!bridge.canDispatchTooltipLines(), "i807: inactive after flush");
                check(!bridge.canFlushPostGuiShowItem(), "i807: one-shot consumed");
                check(Mc264TooltipBridge.onGetTooltipImage(emittedStack[0]) == null,
                    "i807: pendingSession cleared after flush");
                check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> {
                    throw new AssertionError("should not re-emit consumed request");
                }), "i807: second flush is no-op");

                // 7c. Flush must NOT run (or drop pendingShowItem) while a native dispatch is active.
                int[] hudEmits = new int[1];
                int[] nestedTooltipCalls = new int[1];
                be.onDispatch = hookBit -> {
                    if (hookBit == HostAbi.HOOK_HUD_2D) {
                        check(rt.isInNativeDispatch(), "i807: inside HOOK_HUD_2D dispatch");
                        byte[] qOut = new byte[1];
                        ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                            packShowItem(swordH, 0, 99, 15, 25), qOut);
                        checkEq((byte) 1, qOut[0], "i807: queue allowed during on_hud_2d");
                        check(!bridge.canFlushPostGuiShowItem(), "i807: flush blocked in native dispatch");
                        check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> hudEmits[0]++),
                            "i807: flushPending returns false in native dispatch");
                        checkEq(0, rt.dispatchItemTooltip(paperH, 1, templateMeta, 0),
                            "i807: dispatchItemTooltip blocked in native dispatch");
                        return 0;
                    }
                    if (hookBit == HostAbi.HOOK_ITEM_TOOLTIP) {
                        nestedTooltipCalls[0]++;
                        return 1;
                    }
                    return 0;
                };
                rt.onHud2d(0.5f);
                check(!rt.isInNativeDispatch(), "i807: exited HOOK_HUD_2D");
                checkEq(0, hudEmits[0], "i807: emitter not invoked during native dispatch");
                checkEq(0, nestedTooltipCalls[0], "i807: no nested tooltip dispatch during on_hud_2d");
                check(bridge.canFlushPostGuiShowItem(), "i807: queued request preserved until after dispatch");
                check(bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                    checkEq(1, stack.getCount(), "i807: count clamped to max stack size");
                    checkEq(15, x, "i807: preserved x");
                    checkEq(25, y, "i807: preserved y");
                    bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                }), "i807: deferred flush succeeds after native dispatch");
                checkEq(1, nestedTooltipCalls[0], "i807: deferred tooltip dispatched once");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after deferred flush");

                // 7d. Recursive Ui.tooltip_show_item inside HOOK_ITEM_TOOLTIP (and inside post-GUI
                // flush) is rejected so it cannot loop synchronously or across frames.
                int[] recCalls = new int[1];
                int[] recEmits = new int[1];
                ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(paperH, templateMeta, 1, 40, 50), boolOut);
                checkEq((byte) 1, boolOut[0], "i807: rec initial queue accepted");
                be.onDispatch = hookBit -> {
                    if (hookBit != HostAbi.HOOK_ITEM_TOOLTIP) {
                        return 0;
                    }
                    recCalls[0]++;
                    byte[] rOut = new byte[1];
                    checkEq(1L, ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                        packShowItem(appleH, 0, 1, 60, 70), rOut), "i807: rec show_item len");
                    checkEq((byte) 0, rOut[0], "i807: rec show_item rejected inside HOOK_ITEM_TOOLTIP");
                    check(!bridge.canFlushPostGuiShowItem(), "i807: rec canFlush false inside hook");
                    check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> recEmits[0]++),
                        "i807: rec flush blocked inside hook");
                    check(bridge.dispatchTooltipLines(template, ttCtx, null, TooltipFlag.Default.NORMAL, 0) == null,
                        "i807: nested dispatchTooltipLines blocked inside hook");
                    return 1;
                };
                check(bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                    bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0);
                    byte[] rOut = new byte[1];
                    ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                        packShowItem(appleH, 0, 1, 60, 70), rOut);
                    checkEq((byte) 0, rOut[0], "i807: show_item rejected during post-GUI flush");
                    check(!bridge.flushPendingPostGuiShowItem((s, rx, ry) -> recEmits[0]++),
                        "i807: re-entrant flush blocked during post-GUI flush");
                }), "i807: rec outer flush ran");
                checkEq(1, recCalls[0], "i807: rec hook ran exactly once");
                checkEq(0, recEmits[0], "i807: rec nested emitter never ran");
                check(!bridge.canFlushPostGuiShowItem(), "i807: no cross-frame requeue left behind");
                check(!bridge.flushPendingPostGuiShowItem((s, x, y) -> recEmits[0]++),
                    "i807: next-frame flush is no-op");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after rec flush");

                // 7e. Exception inside emitter or HOOK_ITEM_TOOLTIP restores depth and clears flags.
                ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(appleH, 0, 1, 10, 20), boolOut);
                checkEq((byte) 1, boolOut[0], "i807: fresh queue accepted after rec flush");
                be.onDispatch = hookBit -> {
                    throw new IllegalStateException("i807-hook-boom");
                };
                boolean threw = false;
                try {
                    bridge.flushPendingPostGuiShowItem((stack, x, y) ->
                        bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0));
                } catch (IllegalStateException expected) {
                    threw = true;
                }
                check(threw, "i807: hook exception propagated");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth restored after throw");
                check(!bridge.canDispatchTooltipLines(), "i807: inactive after throw");
                check(!bridge.canFlushPostGuiShowItem(), "i807: no pending after throw");
                check(!rt.isInNativeDispatch(), "i807: native dispatch cleared after throw");

                // Verify emittingShowItem / inPostGuiFlush were cleared and next request succeeds.
                ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                    packShowItem(appleH, 0, 1, 30, 35), boolOut);
                checkEq((byte) 1, boolOut[0], "i807: queue accepted after throw");
                int[] afterThrow = new int[1];
                be.onDispatch = hookBit -> {
                    if (hookBit == HostAbi.HOOK_ITEM_TOOLTIP) {
                        afterThrow[0]++;
                    }
                    return 0;
                };
                check(bridge.flushPendingPostGuiShowItem((stack, x, y) ->
                    bridge.dispatchTooltipLines(stack, ttCtx, null, TooltipFlag.Default.NORMAL, 0)),
                    "i807: flush succeeds after throw");
                checkEq(1, afterThrow[0], "i807: hook dispatched after throw recovery");
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after recovery");

                // 7f. Nested depth restore (1 -> 2 -> 1) when an outer screen extract is active.
                Mc264TooltipBridge.onScreenExtractHead(null, null);
                try {
                    checkEq(1, bridge.screenExtractDepth(), "i807: outer depth 1");
                    ic.handle(HostQueryCodec.OP_TOOLTIP_SHOW_ITEM,
                        packShowItem(appleH, 0, 1, 5, 6), boolOut);
                    checkEq((byte) 1, boolOut[0], "i807: nested queue accepted");
                    boolean nestedThrew = false;
                    try {
                        bridge.flushPendingPostGuiShowItem((stack, x, y) -> {
                            checkEq(2, bridge.screenExtractDepth(), "i807: nested depth 2");
                            throw new IllegalStateException("i807-nested-boom");
                        });
                    } catch (IllegalStateException expected) {
                        nestedThrew = true;
                    }
                    check(nestedThrew, "i807: nested throw propagated");
                    checkEq(1, bridge.screenExtractDepth(), "i807: outer depth 1 restored");
                } finally {
                    Mc264TooltipBridge.onScreenExtractExit();
                }
                checkEq(0, bridge.screenExtractDepth(), "i807: depth 0 after outer exit");
                bridge.reset();
            } finally {
                rt.shutdown();
            }
        }

        private static byte[] packShowItem(long itemHash, int metaId, int count, int x, int y) {
            ByteBuffer b = ByteBuffer.allocate(HostQueryCodec.TOOLTIP_SHOW_REQ_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(itemHash).putInt(metaId).putInt(count).putInt(x).putInt(y);
            return b.array();
        }

        private static byte[] packAddLine(String text, int rgba, int flags) {
            byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
            ByteBuffer b = ByteBuffer.allocate(8 + utf8.length).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(rgba).put((byte) flags).put((byte) 0).putShort((short) utf8.length).put(utf8);
            return b.array();
        }

        private static byte[] packResult(long sh, int sm, int sc, long oh, int om, int oc) {
            ByteBuffer b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(sh).putInt(sm).putInt(sc).putLong(oh).putInt(om).putInt(oc);
            return b.array();
        }

        private static final class StubTooltipBackend implements NativeBackend {
            private final NativeBackend delegate;
            LongToIntFunction onDispatch = hookBit -> 0;

            StubTooltipBackend(NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public OffHeapRegion allocAligned(long bytes, long align) {
                return delegate.allocAligned(bytes, align);
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) {
                return onDispatch.applyAsInt(hookBit);
            }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                    delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() { delegate.releaseFence(); }
            @Override public void acquireFence() { delegate.acquireFence(); }
            @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
            @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
        }
    }
}
