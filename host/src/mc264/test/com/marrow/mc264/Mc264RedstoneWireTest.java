package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Mc264Hooks;
import net.minecraft.core.Direction;
import net.minecraft.world.level.redstone.Orientation;

/**
 * Unit tests for {@link Mc264RedstoneWire} and {@code RWE1} v1 wire constants/hooks.
 */
public final class Mc264RedstoneWireTest {
    private static int checks;

    private Mc264RedstoneWireTest() {}

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, Mc264RedstoneWireTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264RedstoneWireTest] " + msg);
        }
    }

    public static void main(String[] args) {
        Mc264RedstoneWire.reset();
        try {
            // 1. Constants & region layout invariants.
            check(HostCoreRuntime.EXT_HOOK_ID_REDSTONE_WIRE == 10, "EXT_HOOK_ID_REDSTONE_WIRE == 10");
            check(HostCallCodec.RWE_MAGIC == 0x3145_5752, "RWE1 magic");
            check(HostCallCodec.RWE_REGION_BYTES == 262_144, "RWE1 256 KiB");
            check(HostCallCodec.RWE_PREFETCH_OFF + HostCallCodec.RWE_PREFETCH_CELLS * HostCallCodec.RWE_CELL_BYTES
                <= HostCallCodec.RWE_PROBE_OFF, "prefetch fits before probe");
            check(HostCallCodec.RWE_PROBE_OFF + HostCallCodec.RWE_PROBE_BOX_MAX_CELLS * HostCallCodec.RWE_CELL_BYTES
                == HostCallCodec.RWE_OPS_OFF, "probe box fits before ops");
            check(HostCallCodec.RWE_PROBE_BATCH_OUT_OFF + HostCallCodec.RWE_PROBE_BATCH_MAX_CELLS * HostCallCodec.RWE_CELL_BYTES
                == HostCallCodec.RWE_OPS_OFF, "probe batch out fits before ops");
            check(HostCallCodec.RWE_OPS_OFF + HostCallCodec.RWE_MAX_OPS_PER_BATCH * HostCallCodec.RWE_OP_BYTES
                <= HostCallCodec.RWE_REGION_BYTES, "ops fit in region");

            // 2. packCell matches Blood encode_redstone_cell (LE 8 bytes, prim.FACE_* nibble order).
            long packed = Mc264RedstoneWire.packCell(
                HostCallCodec.RWE_CELL_CONDUCTOR | HostCallCodec.RWE_CELL_SIGNAL_SOURCE | HostCallCodec.RWE_CELL_IN_BOUNDS,
                0x0D,
                0x00F1_2A3B,
                0x0005_4321
            );
            byte[] raw = new byte[8];
            HostCallCodec.putLe64(raw, 0, packed);
            check((raw[0] & 0xFF) == (4 | 8 | 32), "cell flags byte");
            check((raw[1] & 0xFF) == 0x0D, "cell power byte");
            check((raw[2] & 0xFF) == 0x3B && (raw[3] & 0xFF) == 0x2A && (raw[4] & 0xFF) == 0xF1, "weak bytes");
            check((raw[5] & 0xFF) == 0x21 && (raw[6] & 0xFF) == 0x43 && (raw[7] & 0xFF) == 0x05, "strong bytes");

            // 3. Fast-path skip flag is single-consume and cleared by reset().
            check(!Mc264RedstoneWire.consumeSkipUpdatePowerStrength(null), "skip initially false");
            Mc264RedstoneWire.armSkipForTest();
            check(Mc264RedstoneWire.consumeSkipUpdatePowerStrength(null), "skip consumed once");
            check(!Mc264RedstoneWire.consumeSkipUpdatePowerStrength(null), "skip cleared after consume");
            Mc264RedstoneWire.armSkipForTest();
            Mc264RedstoneWire.reset();
            check(!Mc264RedstoneWire.consumeSkipUpdatePowerStrength(null), "reset clears skip");

            // 4. HC_REDSTONE_WIRE_SET_MODE validates flags and toggles volatile mode.
            byte[] in = new byte[8];
            byte[] out = new byte[16];
            HostCallCodec.putLe32(in, 0, 3);
            HostCallCodec.putLe32(in, 4, 0x10);
            check(Mc264RedstoneWire.handleHostCall(null, HostCallCodec.HC_REDSTONE_WIRE_SET_MODE, in, 8, out, 16) == 16,
                "invalid flags returns 16B");
            check(HostCallCodec.getLe32(out, 0) == 0, "invalid flags rejected");
            check(Mc264RedstoneWire.activeModeFlags() == 0, "mode stays 0");

            HostCallCodec.putLe32(in, 4, HostCallCodec.RWE_MODE_ENABLED | HostCallCodec.RWE_MODE_DETERMINISTIC_ORIENTATION);
            check(Mc264RedstoneWire.handleHostCall(null, HostCallCodec.HC_REDSTONE_WIRE_SET_MODE, in, 8, out, 16) == 16,
                "valid flags returns 16B");
            check(HostCallCodec.getLe32(out, 0) == 1, "valid flags accepted");
            check(Mc264RedstoneWire.activeOwnerSlot() == 3, "owner slot mirrored");
            check(Mc264RedstoneWire.activeModeFlags() == HostCallCodec.RWE_MODE_MASK, "mode flags mirrored");

            // 5. GAP-AC-03: filterInitialOrientation forces WEST only when ret != null && front == null && flag set.
            check(Mc264RedstoneWire.filterInitialOrientation(null, null, null) == null, "null ret preserved");
            if (hasClass("org.apache.commons.lang3.StringEscapeUtils")) {
                Orientation east = Orientation.of(Direction.UP, Direction.EAST, Orientation.SideBias.LEFT)
                    .withFront(Direction.EAST);
                Orientation filtered = Mc264RedstoneWire.filterInitialOrientation(east, null, null);
                check(filtered != null && filtered.getFront() == Direction.WEST, "front==null forced to WEST");
                Orientation kept = Mc264RedstoneWire.filterInitialOrientation(east, null, Direction.EAST);
                check(kept == east, "explicit front preserved");

                Mc264RedstoneWire.setModeForTest(3, HostCallCodec.RWE_MODE_ENABLED);
                check(Mc264RedstoneWire.filterInitialOrientation(east, null, null) == east,
                    "unchanged when RWE_MODE_DETERMINISTIC_ORIENTATION is off");
            }

            // 6. Clearing mode via HC_REDSTONE_WIRE_SET_MODE(0) restores vanilla.
            HostCallCodec.putLe32(in, 0, -1);
            HostCallCodec.putLe32(in, 4, 0);
            check(Mc264RedstoneWire.handleHostCall(null, HostCallCodec.HC_REDSTONE_WIRE_SET_MODE, in, 8, out, 16) == 16,
                "clear returns 16B");
            check(Mc264RedstoneWire.activeModeFlags() == 0 && Mc264RedstoneWire.activeOwnerSlot() == -1,
                "cleared to vanilla");

            // 7. Hooks registered on both dedicated server and client.
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_REDSTONE_WIRE_BLOCK, true).size() == 4, "4 RWB hooks");
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_EXPERIMENTAL_REDSTONE_UTILS, true).size() == 1, "1 ERU hook");
        } finally {
            Mc264RedstoneWire.reset();
        }
        System.out.println("[Mc264RedstoneWireTest] PASS (" + checks + " checks)");
    }
}