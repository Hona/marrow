package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerOpsCodec;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Unit tests for Pillar L PR 2: {@code Mc264ItemDisplay} 9-byte tagged {@code marrow:energy},
 * {@code SET_BLOCK_SKIP_BE_SIDEEFFECTS}, {@code MBLX_FULL_SHADE_BRIGHTNESS},
 * {@code GAP-ED-01} Creative mining flags, {@code GAP-ED-02} runtime container-nesting flags &
 * {@code FLAG_NO_CONTAINER_NEST}, {@link Mc264Clipboard} strict UTF-8 / gating, and
 * {@link Mc264BlockEntityNbt} enchantment exclusion filter.
 */
public final class Mc264BuilderOpsTest {
    private static int checks;

    private Mc264BuilderOpsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264BuilderOpsTest] " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("[Mc264BuilderOpsTest] " + msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws IOException {
        // 1. Mc264ItemDisplay.decodeNumericPayload: 4B, 8B, and canonical 9B tagged marrow:energy.
        byte[] b4 = new byte[4];
        HostCallCodec.putLe32(b4, 0, 123_456);
        checkEq(123_456L, Mc264ItemDisplay.decodeNumericPayload(b4, 0, 4).longValue(), "4B i32");

        byte[] b8 = new byte[8];
        HostCallCodec.putLe64(b8, 0, 5_000_000_000L);
        checkEq(5_000_000_000L, Mc264ItemDisplay.decodeNumericPayload(b8, 0, 8).longValue(), "8B i64");

        for (int tag = 1; tag <= 4; tag++) {
            byte[] b9 = new byte[12]; // non-zero offset test
            b9[2] = (byte) tag;
            HostCallCodec.putLe64(b9, 3, 500_000L + tag);
            Long got = Mc264ItemDisplay.decodeNumericPayload(b9, 2, 9);
            check(got != null && got.longValue() == 500_000L + tag, "9B tagged NBT tag=" + tag);
        }
        byte[] b9Bad = new byte[9];
        b9Bad[0] = 0; // TAG_END
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 9) == null, "9B tag=0 rejected");
        b9Bad[0] = 5; // TAG_FLOAT
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 9) == null, "9B tag=5 rejected");
        b9Bad[0] = 8; // TAG_STRING
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 9) == null, "9B tag=8 rejected");
        check(Mc264ItemDisplay.decodeNumericPayload(b9Bad, 0, 7) == null, "7B rejected");

        // 2. Additive flag masks.
        check((Mc264BlockExtras.SET_BLOCK_FLAGS_MASK & 256) == 256, "SET_BLOCK_SKIP_BE_SIDEEFFECTS=256");
        check((Mc264BlockExtras.SET_BLOCK_FLAGS_MASK & 512) == 512, "SET_BLOCK_SKIP_ON_PLACE=512");
        checkEq(1 << 18, McntDefs.MBLX_FULL_SHADE_BRIGHTNESS, "MBLX_FULL_SHADE_BRIGHTNESS");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");
        checkEq(0xFF, HostCallCodec.MINING_FLAGS_MASK, "MINING_FLAGS_MASK");
        checkEq(1 << 3, HostCallCodec.MINING_FLAG_CREATIVE_MINE_FRONT, "MINE_FRONT");
        checkEq(1 << 4, HostCallCodec.MINING_FLAG_CREATIVE_MINE_SIDE, "MINE_SIDE");
        checkEq(1 << 5, HostCallCodec.MINING_FLAG_CREATIVE_NO_BREAK_FRONT, "NO_BREAK_FRONT");
        checkEq(1 << 6, HostCallCodec.MINING_FLAG_CREATIVE_NO_BREAK_SIDE, "NO_BREAK_SIDE");
        checkEq(1 << 7, HostCallCodec.MINING_FLAG_KEEP_HARDNESS, "KEEP_HARDNESS");
        checkEq(4, PlayerOpsCodec.ITEM_RT_ALLOW_CONTAINER_NEST, "ITEM_RT_ALLOW");
        checkEq(8, PlayerOpsCodec.ITEM_RT_DENY_CONTAINER_NEST, "ITEM_RT_DENY");
        checkEq(16, PlayerOpsCodec.ITEM_RT_RESET_CONTAINER_NEST, "ITEM_RT_RESET");
        checkEq(127, PlayerOpsCodec.ITEM_RT_MASK, "ITEM_RT_MASK");
        checkEq(1 << 21, ItemDetailsCodec.FLAG_NO_CONTAINER_NEST, "FLAG_NO_CONTAINER_NEST");
        checkEq(0x003F_FFFF, ItemDetailsCodec.FLAG_MASK, "ItemDetails FLAG_MASK");

        // 3. BlockMiningOverride compat constructor & creative-mode fields.
        HostCoreRuntime.BlockMiningOverride ov5 = new HostCoreRuntime.BlockMiningOverride(2.0f, 1, 0, true, false);
        check(!ov5.keepHardness() && ov5.creativeFrontMode() == 0 && ov5.creativeSideMode() == 0, "5-arg compat");
        HostCoreRuntime.BlockMiningOverride ov8 = new HostCoreRuntime.BlockMiningOverride(
            0.0f, 0, 0, false, false,
            HostCoreRuntime.CREATIVE_MINE, HostCoreRuntime.CREATIVE_NO_BREAK, true);
        check(ov8.hasCreativeMode() && ov8.keepHardness(), "8-arg creative + keepHardness");

        // 4. Mc264Clipboard strict UTF-8 and null/denied fail-closed behavior.
        byte[] okUtf8 = "hello-bg2-\u00E9".getBytes(StandardCharsets.UTF_8);
        check("hello-bg2-\u00E9".equals(Mc264Clipboard.decodeStrictUtf8(okUtf8, 0, okUtf8.length)), "valid utf8");
        byte[] badUtf8 = new byte[] { (byte) 0xC3, (byte) 0x28 };
        check(Mc264Clipboard.decodeStrictUtf8(badUtf8, 0, 2) == null, "malformed utf8 rejected");
        byte[] cin = new byte[8];
        byte[] cout = new byte[16];
        checkEq(8, Mc264Clipboard.handleSyncCall(null, null, DebugScreenCodec.SYNC_OP_CLIPBOARD_GET, cin, 8, cout, 16), "clip get len");
        checkEq(-1L, HostCallCodec.getLe64(cout, 0), "clip get denied without screen");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CLIPBOARD_GET), "211 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CLIPBOARD_SET), "212 in debug sync range");

        // 5. Mc264BlockEntityNbt enchant filter & reset.
        Mc264BlockEntityNbt.reset();
        try {
            Mc264BlockEntityNbt.setEnchantFilterForTest(0x10L, HostCallCodec.ENCH_DENY_PRIMARY, new long[] { 0x99L, 0x42L });
            checkEq(1, Mc264BlockEntityNbt.enchantFilterCountForTest(), "filter count 1");
            check(Mc264BlockEntityNbt.isEnchantDeniedForTest(0x10L, 0x42L, HostCallCodec.ENCH_DENY_PRIMARY), "denies primary 0x42");
            check(!Mc264BlockEntityNbt.isEnchantDeniedForTest(0x10L, 0x42L, HostCallCodec.ENCH_DENY_SUPPORTED), "allows supported 0x42");
            check(!Mc264BlockEntityNbt.isEnchantDeniedForTest(0x10L, 0x55L, HostCallCodec.ENCH_DENY_PRIMARY), "allows silk 0x55");
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ENCHANTMENT, true).size() == 6, "6 Enchantment hooks");
        } finally {
            Mc264BlockEntityNbt.reset();
            Mc264Clipboard.reset();
        }
        checkEq(0, Mc264BlockEntityNbt.enchantFilterCountForTest(), "reset clears filters");

        // 6. Issue #939: BlockMiningOverride.min_tool_tier parity with BlockDef.min_tool_tier (0..=5).
        testToolTierParityAndValidation();
        testToolTierExemplarBytecodeContract();
        testChatInputContract();
        if (hasBootstrapRuntimeDeps()) {
            ToolTierBootstrapChecks.run();
            AdventurePlaceBootstrapChecks.run();
            ChatInputEditBoxChecks.run();
        } else {
            System.out.println("[Mc264BuilderOpsTest] NOTE: skipped ToolTierBootstrapChecks and AdventurePlaceBootstrapChecks (compile-only MARROW_MC264_CP)");
        }

        System.out.println("[Mc264BuilderOpsTest] PASS (" + checks + " checks)");
    }

    /**
     * Issue #1098 pure checks (runs on the 18-JAR compile-only {@code MARROW_MC264_CP}):
     * sync-op gating, vanilla {@code SharedConstants.MAX_CHAT_LENGTH} / {@code StringUtil} parity,
     * and bytecode verification that {@link Mc264ScreenText} uses zero reflection, checks
     * {@code isSameThread()}, and never submits chat or closes {@code ChatScreen}.
     */
    private static void testChatInputContract() throws IOException {
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET), "213 in debug sync range");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET), "214 in debug sync range");
        check(!DebugScreenCodec.isDebugSyncOp(215), "215 outside debug sync range");
        checkEq(net.minecraft.SharedConstants.MAX_CHAT_LENGTH,
            com.marrow.hostcore.HudBridgeCodec.CHAT_INPUT_MAX_CHARS, "MAX_CHAT_LENGTH == 256");

        String[] samples = {
            "", "hello", "/tp @s 1 2 3",
            "a".repeat(256), "a".repeat(257),
            "\u4E2D".repeat(256), "\u4E2D".repeat(256) + "a",
            "\uD83D\uDE00".repeat(128), "\uD83D\uDE00".repeat(128) + "a",
            "a\nb", "a\rb", "a\tb", "a\0b", "a\u007Fb", "a\u00A7b",
            "\uD83D", "\uDE00", null
        };
        for (String s : samples) {
            check(Mc264ScreenText.isAllowedVanillaChatText(s)
                    == com.marrow.hostcore.HudBridgeCodec.isValidChatInput(s),
                "vanilla/codec chat validity parity for len=" + (s == null ? -1 : s.length()));
        }

        byte[] out = new byte[com.marrow.hostcore.HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES];
        checkEq(12, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, null, 0, out, out.length), "get null -> closed 12 B");
        checkEq(0, out[0], "get null present=0");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, new byte[1], 1, out, out.length), "get bad inLen");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, null, 0, out, 11), "get short out");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, null, 0, null, 12), "get null out");

        byte[] setReq = new byte[10];
        HostCallCodec.putLe32(setReq, 0, 2);
        HostCallCodec.putLe32(setReq, 4, 2);
        setReq[8] = 'h';
        setReq[9] = 'i';
        out[0] = 9;
        checkEq(1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 10, out, 1), "set null -> 1 B");
        checkEq(0, out[0], "set null -> false");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 7, out, 1), "set short hdr");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 9, out, 1), "set len mismatch");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, setReq, 10, out, 0), "set short out");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, null, 10, out, 1), "set null in");
        checkEq(-1, Mc264ScreenText.handleChatInputSyncCall(
            null, null, 215, null, 0, out, out.length), "unknown op -> -1");
        checkEq(12, Mc264ScreenText.readChatInput(null, out, out.length), "readChatInput(null) -> closed");
        check(!Mc264ScreenText.applyChatInput(null, null, "hi", 0), "applyChatInput(null) -> false");

        byte[] clsBytes;
        try (InputStream in = Mc264BuilderOpsTest.class.getClassLoader()
            .getResourceAsStream("com/marrow/mc264/Mc264ScreenText.class")) {
            check(in != null, "Mc264ScreenText.class readable");
            clsBytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(clsBytes);
        boolean getChecksThread = false;
        boolean setChecksThread = false;
        boolean applySetsValue = false;
        boolean applyMovesCursor = false;
        boolean applyUpdatesSuggestions = false;
        for (MethodModel mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            boolean isChatMethod = mn.equals("handleChatInputSyncCall")
                || mn.equals("handleChatInputGet")
                || mn.equals("handleChatInputSet")
                || mn.equals("readChatInput")
                || mn.equals("applyChatInput");
            if (mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("java/lang/reflect/")
                            && !owner.equals("java/lang/invoke/MethodHandles")
                            && !(owner.equals("java/lang/Class") && name.startsWith("getDeclared")),
                        "Mc264ScreenText zero reflection: " + mn + " -> " + owner + "." + name);
                    if (isChatMethod) {
                        check(!name.equals("handleChatInput")
                                && !name.equals("sendChat")
                                && !name.equals("sendCommand")
                                && !name.equals("sendUnvalidatedCommand")
                                && !name.equals("onClose")
                                && !name.equals("setScreen"),
                            "chat input never submits or closes: " + mn + " -> " + owner + "." + name);
                    }
                    if (mn.equals("handleChatInputGet") && name.equals("isSameThread")) getChecksThread = true;
                    if (mn.equals("handleChatInputSet") && name.equals("isSameThread")) setChecksThread = true;
                    if (mn.equals("applyChatInput") && owner.equals("net/minecraft/client/gui/components/EditBox")
                        && name.equals("setValue")) applySetsValue = true;
                    if (mn.equals("applyChatInput") && owner.equals("net/minecraft/client/gui/components/EditBox")
                        && name.equals("moveCursorTo")) applyMovesCursor = true;
                    if (mn.equals("applyChatInput")
                        && owner.equals("net/minecraft/client/gui/components/CommandSuggestions")
                        && name.equals("updateCommandInfo")) applyUpdatesSuggestions = true;
                }
            }
        }
        check(getChecksThread, "handleChatInputGet checks isSameThread");
        check(setChecksThread, "handleChatInputSet checks isSameThread");
        check(applySetsValue, "applyChatInput calls EditBox.setValue");
        check(applyMovesCursor, "applyChatInput calls EditBox.moveCursorTo");
        check(applyUpdatesSuggestions, "applyChatInput calls CommandSuggestions.updateCommandInfo");
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code EditBox.<clinit>}. */
    private static final class ChatInputEditBoxChecks {
        static void run() {
            net.minecraft.client.gui.components.EditBox box = new net.minecraft.client.gui.components.EditBox(
                null, 0, 0, 200, 12, net.minecraft.network.chat.Component.translatable("chat.editBox"));
            box.setMaxLength(net.minecraft.SharedConstants.MAX_CHAT_LENGTH);
            java.util.List<String> edits = new java.util.ArrayList<>();
            box.setResponder(edits::add);

            // Seed a selection, then replace with mixed ASCII + 2B + 3B + 4B emoji and mid-surrogate cursor.
            box.setValue("old text");
            box.setCursorPosition(0);
            box.setHighlightPos(3);
            edits.clear();

            String mixed = "a\u00E9\u4E2D\uD83D\uDE00z";
            check(Mc264ScreenText.applyChatInput(box, null, mixed, 4), "applyChatInput mixed ok");
            check(mixed.equals(box.getValue()), "EditBox value updated");
            checkEq(3, box.getCursorPosition(), "mid-surrogate cursor stepped back to 3");
            check("".equals(box.getHighlighted()), "selection cleared");
            checkEq(1, edits.size(), "responder invoked once");
            check(mixed.equals(edits.get(0)), "responder received new text");

            byte[] out = new byte[com.marrow.hostcore.HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES];
            int n = Mc264ScreenText.readChatInput(box, out, out.length);
            checkEq(23, n, "readChatInput len");
            checkEq(1, out[0], "readChatInput present=1");
            checkEq(6, HostCallCodec.getLe32(out, 4), "readChatInput utf8 cursor=6");
            checkEq(11, HostCallCodec.getLe32(out, 8), "readChatInput utf8 len=11");
            check(mixed.equals(new String(out, 12, 11, StandardCharsets.UTF_8)), "readChatInput text");

            // Disallowed input is rejected without modifying EditBox or firing responder.
            edits.clear();
            check(!Mc264ScreenText.applyChatInput(box, null, "bad\nline", 0), "newline rejected");
            check(!Mc264ScreenText.applyChatInput(box, null, "bad\u00A7c", 0), "section sign rejected");
            check(!Mc264ScreenText.applyChatInput(box, null, "x".repeat(257), 0), "257 chars rejected");
            check(mixed.equals(box.getValue()), "rejected edit leaves value intact");
            checkEq(3, box.getCursorPosition(), "rejected edit leaves cursor intact");
            checkEq(0, edits.size(), "rejected edit does not fire responder");

            // 256-char BMP draft (768 UTF-8 bytes) and cursor at end.
            String bmp256 = "\u4E2D".repeat(256);
            check(Mc264ScreenText.applyChatInput(box, null, bmp256, 999), "applyChatInput 256 bmp ok");
            checkEq(256, box.getCursorPosition(), "cursor clamped to 256");
            checkEq(780, Mc264ScreenText.readChatInput(box, out, out.length), "readChatInput 780 B");
            checkEq(768, HostCallCodec.getLe32(out, 4), "readChatInput utf8 cursor=768");
        }
    }

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264BuilderOpsTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static byte[] encodeMiningReq(int kind, int flags, int tier, int perm, float value, long blockHash) {
        byte[] req = new byte[32];
        req[0] = (byte) kind;
        req[1] = (byte) flags;
        req[2] = (byte) tier;
        req[3] = (byte) perm;
        HostCallCodec.putLe32(req, 4, Float.floatToRawIntBits(value));
        HostCallCodec.putLe64(req, 8, blockHash);
        return req;
    }

    private static void testToolTierParityAndValidation() throws IOException {
        checkEq(0, McntDefs.TOOL_TIER_HAND, "McntDefs.TOOL_TIER_HAND");
        checkEq(1, McntDefs.TOOL_TIER_WOOD, "McntDefs.TOOL_TIER_WOOD");
        checkEq(2, McntDefs.TOOL_TIER_STONE, "McntDefs.TOOL_TIER_STONE");
        checkEq(3, McntDefs.TOOL_TIER_IRON, "McntDefs.TOOL_TIER_IRON");
        checkEq(4, McntDefs.TOOL_TIER_DIAMOND, "McntDefs.TOOL_TIER_DIAMOND");
        checkEq(5, McntDefs.TOOL_TIER_NETHERITE, "McntDefs.TOOL_TIER_NETHERITE");
        checkEq(5, McntDefs.TOOL_TIER_MAX, "McntDefs.TOOL_TIER_MAX");

        checkEq(McntDefs.TOOL_TIER_HAND, HostCallCodec.TOOL_TIER_HAND, "HostCallCodec.TOOL_TIER_HAND");
        checkEq(McntDefs.TOOL_TIER_WOOD, HostCallCodec.TOOL_TIER_WOOD, "HostCallCodec.TOOL_TIER_WOOD");
        checkEq(McntDefs.TOOL_TIER_STONE, HostCallCodec.TOOL_TIER_STONE, "HostCallCodec.TOOL_TIER_STONE");
        checkEq(McntDefs.TOOL_TIER_IRON, HostCallCodec.TOOL_TIER_IRON, "HostCallCodec.TOOL_TIER_IRON");
        checkEq(McntDefs.TOOL_TIER_DIAMOND, HostCallCodec.TOOL_TIER_DIAMOND, "HostCallCodec.TOOL_TIER_DIAMOND");
        checkEq(McntDefs.TOOL_TIER_NETHERITE, HostCallCodec.TOOL_TIER_NETHERITE, "HostCallCodec.TOOL_TIER_NETHERITE");
        checkEq(McntDefs.TOOL_TIER_MAX, HostCallCodec.TOOL_TIER_MAX, "HostCallCodec.TOOL_TIER_MAX");

        for (int t = McntDefs.TOOL_TIER_HAND; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
            check(Mc264CraftBlockOps.isValidToolTier(t), "isValidToolTier(" + t + ")");
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 6, 7, 255, Integer.MAX_VALUE }) {
            check(!Mc264CraftBlockOps.isValidToolTier(bad), "!isValidToolTier(" + bad + ")");
            check(!Mc264CraftBlockOps.meetsToolTier(null, null, bad), "meetsToolTier rejects " + bad);
        }
        check(Mc264CraftBlockOps.meetsToolTier(null, null, McntDefs.TOOL_TIER_HAND), "hand tier allows null player");
        for (int t = McntDefs.TOOL_TIER_WOOD; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
            check(!Mc264CraftBlockOps.meetsToolTier(null, null, t), "tier " + t + " rejects null player");
        }

        Path tmp = Files.createTempDirectory("marrow-bops-939-");
        HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
        try {
            byte[] out = new byte[1];
            long hash = 0x9390_BEEFL;
            for (int t = McntDefs.TOOL_TIER_HAND; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
                byte[] req = encodeMiningReq(
                    HostCallCodec.MINING_KIND_BLOCK, HostCallCodec.MINING_FLAG_SET_TIER, t, 0, 4.0f, hash);
                checkEq(1, Mc264CraftBlockOps.applySetBlockMining(rt, req, 32, out, 1), "apply tier " + t + " rc");
                checkEq(1, out[0], "apply tier " + t + " ok");
                HostCoreRuntime.BlockMiningOverride got = rt.getBlockMiningOverride(hash);
                check(got != null && got.hasTier() && got.minToolTier() == t && got.hardness() == 4.0f,
                    "stored tier " + t);
            }

            // Out-of-range tiers (6..=255) fail closed without overwriting the stored netherite override.
            for (int bad : new int[] { 6, 7, 255 }) {
                byte[] req = encodeMiningReq(
                    HostCallCodec.MINING_KIND_BLOCK, HostCallCodec.MINING_FLAG_SET_TIER, bad, 0, 1.0f, hash);
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264CraftBlockOps.applySetBlockMining(rt, req, 32, out, 1), "reject block tier " + bad);
                checkEq(0, out[0], "reject block tier " + bad + " out=0");

                byte[] posReq = encodeMiningReq(HostCallCodec.MINING_KIND_POS, 0, bad, 0, 1.0f, 0L);
                checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264CraftBlockOps.applySetBlockMining(rt, posReq, 32, out, 1), "reject pos tier " + bad);
            }
            // Permission level remains bounded to 0..=4.
            byte[] badPerm = encodeMiningReq(
                HostCallCodec.MINING_KIND_BLOCK,
                HostCallCodec.MINING_FLAG_SET_TIER | HostCallCodec.MINING_FLAG_SET_PERM,
                McntDefs.TOOL_TIER_NETHERITE, 5, 1.0f, hash);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CraftBlockOps.applySetBlockMining(rt, badPerm, 32, out, 1), "reject perm 5");

            HostCoreRuntime.BlockMiningOverride kept = rt.getBlockMiningOverride(hash);
            check(kept != null && kept.minToolTier() == McntDefs.TOOL_TIER_NETHERITE && kept.hardness() == 4.0f,
                "rejected calls keep prior netherite override");

            byte[] clr = encodeMiningReq(
                HostCallCodec.MINING_KIND_BLOCK, HostCallCodec.MINING_FLAG_CLEAR, 0, 0, 0.0f, hash);
            checkEq(1, Mc264CraftBlockOps.applySetBlockMining(rt, clr, 32, out, 1), "clear rc");
            checkEq(1, out[0], "clear ok");
            check(rt.getBlockMiningOverride(hash) == null, "cleared override");
        } finally {
            rt.shutdown();
            try (Stream<Path> walk = Files.walk(tmp)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    /**
     * Verifies {@link Mc264CraftBlockOps#toolTierExemplar} switch targets directly from bytecode
     * so the canonical {@code 1..=5} mapping is enforced even on the 18-JAR compile-only
     * {@code MARROW_MC264_CP} without initializing {@code Blocks}.
     */
    private static void testToolTierExemplarBytecodeContract() throws IOException {
        byte[] bytes;
        try (InputStream in = Mc264BuilderOpsTest.class.getClassLoader()
            .getResourceAsStream("com/marrow/mc264/Mc264CraftBlockOps.class")) {
            check(in != null, "Mc264CraftBlockOps.class present");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        MethodModel target = null;
        for (MethodModel mm : cm.methods()) {
            if ("toolTierExemplar".equals(mm.methodName().stringValue())) {
                target = mm;
                break;
            }
        }
        check(target != null && target.code().isPresent(), "toolTierExemplar has code");
        List<CodeElement> elems = target.code().get().elementList();
        List<SwitchCase> cases = null;
        Label defaultLabel = null;
        Map<Label, Integer> labelIdx = new HashMap<>();
        for (int i = 0; i < elems.size(); i++) {
            CodeElement ce = elems.get(i);
            if (ce instanceof LabelTarget lt) {
                labelIdx.put(lt.label(), Integer.valueOf(i));
            } else if (ce instanceof TableSwitchInstruction ts) {
                cases = ts.cases();
                defaultLabel = ts.defaultTarget();
            } else if (ce instanceof LookupSwitchInstruction ls) {
                cases = ls.cases();
                defaultLabel = ls.defaultTarget();
            }
        }
        check(cases != null && defaultLabel != null, "toolTierExemplar uses switch");
        Map<Integer, String> mapped = new HashMap<>();
        for (SwitchCase sc : cases) {
            Integer idx = labelIdx.get(sc.target());
            check(idx != null, "switch case label resolved for " + sc.caseValue());
            mapped.put(Integer.valueOf(sc.caseValue()), firstBlocksFieldOrNull(elems, idx.intValue()));
        }
        checkEq(5, mapped.size(), "toolTierExemplar has 5 tier cases");
        check("STONE".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_WOOD))),
            "tier 1 (wood/gold) -> Blocks.STONE, got " + mapped.get(Integer.valueOf(1)));
        check("IRON_ORE".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_STONE))),
            "tier 2 (stone/copper) -> Blocks.IRON_ORE, got " + mapped.get(Integer.valueOf(2)));
        check("DIAMOND_ORE".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_IRON))),
            "tier 3 (iron) -> Blocks.DIAMOND_ORE, got " + mapped.get(Integer.valueOf(3)));
        check("OBSIDIAN".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_DIAMOND))),
            "tier 4 (diamond) -> Blocks.OBSIDIAN, got " + mapped.get(Integer.valueOf(4)));
        check("ANCIENT_DEBRIS".equals(mapped.get(Integer.valueOf(McntDefs.TOOL_TIER_NETHERITE))),
            "tier 5 (netherite) -> Blocks.ANCIENT_DEBRIS, got " + mapped.get(Integer.valueOf(5)));
        Integer defIdx = labelIdx.get(defaultLabel);
        check(defIdx != null && "NULL".equals(firstBlocksFieldOrNull(elems, defIdx.intValue())),
            "default tier -> null");
    }

    private static String firstBlocksFieldOrNull(List<CodeElement> elems, int start) {
        for (int i = start; i < elems.size(); i++) {
            CodeElement ce = elems.get(i);
            if (ce instanceof FieldInstruction fi
                && fi.opcode() == Opcode.GETSTATIC
                && "net/minecraft/world/level/block/Blocks".equals(fi.owner().asInternalName())) {
                return fi.name().stringValue();
            }
            if (ce instanceof ConstantInstruction ci && ci.opcode() == Opcode.ACONST_NULL) {
                return "NULL";
            }
        }
        return "UNKNOWN";
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never loads {@code Bootstrap} or {@code Blocks}. */
    private static final class ToolTierBootstrapChecks {
        private ToolTierBootstrapChecks() {}

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            var blockReg = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
            var stone = net.minecraft.world.level.block.Blocks.STONE;
            var ironOre = net.minecraft.world.level.block.Blocks.IRON_ORE;
            var diamondOre = net.minecraft.world.level.block.Blocks.DIAMOND_ORE;
            var obsidian = net.minecraft.world.level.block.Blocks.OBSIDIAN;
            var debris = net.minecraft.world.level.block.Blocks.ANCIENT_DEBRIS;

            check(Mc264CraftBlockOps.toolTierExemplar(-1) == null, "exemplar(-1) null");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_HAND) == null, "exemplar(0) null");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_WOOD) == stone, "exemplar(1) STONE");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_STONE) == ironOre, "exemplar(2) IRON_ORE");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_IRON) == diamondOre, "exemplar(3) DIAMOND_ORE");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_DIAMOND) == obsidian, "exemplar(4) OBSIDIAN");
            check(Mc264CraftBlockOps.toolTierExemplar(McntDefs.TOOL_TIER_NETHERITE) == debris, "exemplar(5) ANCIENT_DEBRIS");
            check(Mc264CraftBlockOps.toolTierExemplar(6) == null, "exemplar(6) null");

            for (int t = McntDefs.TOOL_TIER_WOOD; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
                var ex = Mc264CraftBlockOps.toolTierExemplar(t);
                check(ex != null && ex.defaultBlockState().requiresCorrectToolForDrops(),
                    "exemplar(" + t + ") requiresCorrectToolForDrops");
            }

            // Bind vanilla-equivalent pickaxe & incorrect_for_* tags for the 5 exemplar blocks.
            var hStone = blockReg.wrapAsHolder(stone);
            var hIron = blockReg.wrapAsHolder(ironOre);
            var hDiamond = blockReg.wrapAsHolder(diamondOre);
            var hObsidian = blockReg.wrapAsHolder(obsidian);
            var hDebris = blockReg.wrapAsHolder(debris);
            Map<net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block>,
                List<net.minecraft.core.Holder<net.minecraft.world.level.block.Block>>> tags = new HashMap<>();
            tags.put(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE,
                List.of(hStone, hIron, hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_WOODEN_TOOL,
                List.of(hIron, hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_GOLD_TOOL,
                List.of(hIron, hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_STONE_TOOL,
                List.of(hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_COPPER_TOOL,
                List.of(hDiamond, hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_IRON_TOOL,
                List.of(hObsidian, hDebris));
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_DIAMOND_TOOL, List.of());
            tags.put(net.minecraft.tags.BlockTags.INCORRECT_FOR_NETHERITE_TOOL, List.of());
            blockReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                net.minecraft.core.registries.Registries.BLOCK, tags)).apply();

            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadableLookup = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (var pending : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadableLookup)) {
                pending.apply();
            }

            // Modded netherite-tier pickaxe (non-netherite_ item ID, INCORRECT_FOR_NETHERITE_TOOL deny rule).
            var moddedNetherite = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
            moddedNetherite.set(
                net.minecraft.core.component.DataComponents.TOOL,
                new net.minecraft.world.item.component.Tool(
                    List.of(
                        net.minecraft.world.item.component.Tool.Rule.deniesDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.INCORRECT_FOR_NETHERITE_TOOL)),
                        net.minecraft.world.item.component.Tool.Rule.minesAndDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE), 12.0f)
                    ),
                    1.0f, 1, true
                )
            );
            // Netherite pickaxe whose TOOL component is downgraded to diamond tier.
            var downgradedNetherite = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_PICKAXE);
            downgradedNetherite.set(
                net.minecraft.core.component.DataComponents.TOOL,
                new net.minecraft.world.item.component.Tool(
                    List.of(
                        net.minecraft.world.item.component.Tool.Rule.deniesDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.INCORRECT_FOR_DIAMOND_TOOL)),
                        net.minecraft.world.item.component.Tool.Rule.minesAndDrops(
                            reloadableLookup.getOrThrow(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE), 8.0f)
                    ),
                    1.0f, 1, true
                )
            );

            checkStackMaxTier("empty/hand", net.minecraft.world.item.ItemStack.EMPTY, McntDefs.TOOL_TIER_HAND);
            checkStackMaxTier("wooden_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_PICKAXE), McntDefs.TOOL_TIER_WOOD);
            checkStackMaxTier("golden_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLDEN_PICKAXE), McntDefs.TOOL_TIER_WOOD);
            checkStackMaxTier("stone_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE_PICKAXE), McntDefs.TOOL_TIER_STONE);
            checkStackMaxTier("copper_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COPPER_PICKAXE), McntDefs.TOOL_TIER_STONE);
            checkStackMaxTier("iron_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE), McntDefs.TOOL_TIER_IRON);
            checkStackMaxTier("diamond_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE), McntDefs.TOOL_TIER_DIAMOND);
            checkStackMaxTier("netherite_pickaxe", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_PICKAXE), McntDefs.TOOL_TIER_NETHERITE);
            checkStackMaxTier("modded_netherite_tool", moddedNetherite, McntDefs.TOOL_TIER_NETHERITE);
            checkStackMaxTier("downgraded_netherite_pickaxe", downgradedNetherite, McntDefs.TOOL_TIER_DIAMOND);
            checkStackMaxTier("netherite_ingot", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_INGOT), McntDefs.TOOL_TIER_HAND);
            checkStackMaxTier("netherite_sword", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_SWORD), McntDefs.TOOL_TIER_HAND);
            checkStackMaxTier("netherite_shovel", new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_SHOVEL), McntDefs.TOOL_TIER_HAND);

            check(!Mc264CraftBlockOps.isNetheriteTool(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_INGOT)),
                "netherite_ingot is not a netherite tool");
            check(!Mc264CraftBlockOps.isNetheriteTool(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE)),
                "diamond_pickaxe is not a netherite tool");
            check(!Mc264CraftBlockOps.isNetheriteTool(downgradedNetherite),
                "downgraded netherite_pickaxe is not a netherite tool");
            check(Mc264CraftBlockOps.isNetheriteTool(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHERITE_PICKAXE)),
                "netherite_pickaxe is a netherite tool");
            check(Mc264CraftBlockOps.isNetheriteTool(moddedNetherite),
                "modded harvest_tier=4 tool is a netherite tool");
        }

        private static void checkStackMaxTier(String label, net.minecraft.world.item.ItemStack stack, int maxTier) {
            for (int t = McntDefs.TOOL_TIER_HAND; t <= McntDefs.TOOL_TIER_NETHERITE; t++) {
                boolean want = t <= maxTier;
                boolean got = Mc264CraftBlockOps.stackMeetsToolTier(stack, t);
                check(got == want, label + " tier=" + t + " expected=" + want + " actual=" + got);
            }
            for (int bad : new int[] { -1, 6, 255 }) {
                check(!Mc264CraftBlockOps.stackMeetsToolTier(stack, bad), label + " rejects tier=" + bad);
            }
        }
    }

    /** {@code place_block_as} in Adventure mode. Isolated for the same reason as {@link ToolTierBootstrapChecks}. */
    private static final class AdventurePlaceBootstrapChecks {
        private AdventurePlaceBootstrapChecks() {}

        static void run() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(4, 64, 4);
            net.minecraft.world.item.Item ladder = net.minecraft.world.item.Items.LADDER;
            net.minecraft.world.item.ItemStack none = net.minecraft.world.item.ItemStack.EMPTY;
            net.minecraft.world.item.ItemStack plain = new net.minecraft.world.item.ItemStack(ladder);
            net.minecraft.world.item.ItemStack onStone = new net.minecraft.world.item.ItemStack(ladder);
            onStone.set(net.minecraft.core.component.DataComponents.CAN_PLACE_ON, new net.minecraft.world.item.AdventureModePredicate(
                List.of(net.minecraft.advancements.predicates.BlockPredicate.Builder.block()
                    .of(net.minecraft.core.registries.BuiltInRegistries.BLOCK, net.minecraft.world.level.block.Blocks.STONE)
                    .build())));

            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                net.minecraft.world.level.LevelReader level = levelWith(pos.relative(dir), net.minecraft.world.level.block.Blocks.STONE);
                check(!Mc264BlockOps.mayPlaceInAdventure(level, pos, ladder, plain, none), "no can_place_on, stone " + dir);
                check(Mc264BlockOps.mayPlaceInAdventure(level, pos, ladder, onStone, none), "main hand, stone " + dir);
                check(Mc264BlockOps.mayPlaceInAdventure(level, pos, ladder, plain, onStone), "offhand, stone " + dir);
                check(!Mc264BlockOps.mayPlaceInAdventure(level, pos, net.minecraft.world.item.Items.TORCH, onStone, none),
                    "another item than the held one");
                check(!Mc264BlockOps.mayPlaceInAdventure(level, pos, null, onStone, none), "no item");
            }
            net.minecraft.world.level.LevelReader dirt = levelWith(pos.below(), net.minecraft.world.level.block.Blocks.DIRT);
            check(!Mc264BlockOps.mayPlaceInAdventure(dirt, pos, ladder, onStone, none), "against another block");
            net.minecraft.world.level.LevelReader far = levelWith(pos.below(2), net.minecraft.world.level.block.Blocks.STONE);
            check(!Mc264BlockOps.mayPlaceInAdventure(far, pos, ladder, onStone, none), "stone that is not next to it");
        }

        /** A level of air with one block in it. */
        private static net.minecraft.world.level.LevelReader levelWith(
            net.minecraft.core.BlockPos at, net.minecraft.world.level.block.Block block
        ) {
            return (net.minecraft.world.level.LevelReader) java.lang.reflect.Proxy.newProxyInstance(
                Mc264BuilderOpsTest.class.getClassLoader(),
                new Class<?>[] { net.minecraft.world.level.LevelReader.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasChunkAt" -> true;
                    case "getBlockState" -> (at.equals(args[0]) ? block : net.minecraft.world.level.block.Blocks.AIR).defaultBlockState();
                    case "getBlockEntity" -> null;
                    default -> throw new UnsupportedOperationException(method.toString());
                });
        }
    }
}
