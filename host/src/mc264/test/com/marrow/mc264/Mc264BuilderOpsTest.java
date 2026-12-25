package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import java.nio.charset.StandardCharsets;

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

    public static void main(String[] args) {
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
        checkEq((1 << 19) - 1, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");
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
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ENCHANTMENT, true).size() == 3, "3 Enchantment hooks");
        } finally {
            Mc264BlockEntityNbt.reset();
            Mc264Clipboard.reset();
        }
        checkEq(0, Mc264BlockEntityNbt.enchantFilterCountForTest(), "reset clears filters");

        System.out.println("[Mc264BuilderOpsTest] PASS (" + checks + " checks)");
    }
}