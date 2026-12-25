package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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
            return checks;
        }

        private static byte[] packResult(long sh, int sm, int sc, long oh, int om, int oc) {
            ByteBuffer b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(sh).putInt(sm).putInt(sc).putLong(oh).putInt(om).putInt(oc);
            return b.array();
        }
    }
}
