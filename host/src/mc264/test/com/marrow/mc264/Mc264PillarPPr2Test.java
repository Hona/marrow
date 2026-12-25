package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.core.Direction;
import org.joml.Vector3f;

/**
 * Unit tests for Pillar P PR 2 (GAP-MI-01, GAP-MI-02, GAP-MI-04, and GAP-TC-01 fluid_tank):
 * {@code MBLX_DYNAMIC_SHAPE}, {@code HC_SET_BLOCK_SHAPE} / {@code MBS1_BLOCK_SHAPE_SET} table
 * semantics and auto-clear, {@code MITX_FLAG_NO_BREAK_RESET}, and {@link Mc264FluidBoxModel}
 * quantization, gas fill, UV mapping, and {@code MCP1} fluid decoding.
 */
public final class Mc264PillarPPr2Test {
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
        testFlagsAndConstants();
        testDynamicShapesTableAndMbs1();
        testFluidBoxHelpers();
        System.out.println("[Mc264PillarPPr2Test] PASS (" + checks + " checks)");
    }

    private static void testFlagsAndConstants() {
        checkEq(1 << 31, McntDefs.MBLX_DYNAMIC_SHAPE, "MBLX_DYNAMIC_SHAPE bit 31");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK 32 bits");
        checkEq(1 << 18, ItemExtras.FLAG_NO_BREAK_RESET, "FLAG_NO_BREAK_RESET bit 18");
        checkEq(ItemExtras.FLAG_NO_BREAK_RESET, ItemExtras.FLAGS_MASK & ItemExtras.FLAG_NO_BREAK_RESET, "FLAG_NO_BREAK_RESET in FLAGS_MASK");
        checkEq(151, HostCallCodec.HC_SET_BLOCK_SHAPE, "HC_SET_BLOCK_SHAPE == 151");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_BLOCK_SHAPE), "151 in HostCallCodec range");
        checkEq(7, HostCallCodec.MBS1_BLOCK_SHAPE_SET, "MBS1_BLOCK_SHAPE_SET == 7");
        checkEq(7, HostCallCodec.BLOCK_SHAPE_CH_MASK, "BLOCK_SHAPE_CH_MASK == 7");
        checkEq(32, HostCallCodec.BLOCK_SHAPE_MAX_BOXES, "BLOCK_SHAPE_MAX_BOXES == 32");
    }

    private static void testDynamicShapesTableAndMbs1() {
        Mc264DynamicShapes.reset();
        check(!Mc264DynamicShapes.hasAny(), "initially empty");

        check(Mc264DynamicShapes.isValidBox((short) -32, (short) 0, (short) 0, (short) 96, (short) 64, (short) 64), "extended bounds ok");
        check(!Mc264DynamicShapes.isValidBox((short) -33, (short) 0, (short) 0, (short) 64, (short) 64, (short) 64), "min < -32 rejected");
        check(!Mc264DynamicShapes.isValidBox((short) 0, (short) 0, (short) 0, (short) 97, (short) 64, (short) 64), "max > 96 rejected");
        check(!Mc264DynamicShapes.isValidBox((short) 16, (short) 0, (short) 0, (short) 16, (short) 64, (short) 64), "degenerate box rejected");

        long pos = Mc264CollisionPolicy.packPos(10, -60, -5);
        short[] pipe = new short[] { 20, 20, 20, 44, 44, 44, 24, 24, 0, 40, 40, 20 };
        check(Mc264DynamicShapes.applyServerForTest(3, 0, pos, HostCallCodec.BLOCK_SHAPE_CH_ALL, pipe, 0xCAFEL), "set all channels");
        check(Mc264DynamicShapes.hasAny(), "hasAny true");
        checkEq(1, Mc264DynamicShapes.serverEntryCount(), "1 server entry");
        Mc264DynamicShapes.ShapeEntry e = Mc264DynamicShapes.getServerForTest(0, pos);
        check(e != null && e.outline() != null && e.collision() != null && e.raycast() != null, "all 3 channels set");
        checkEq(0xCAFEL, e.pickItemHash(), "pickItemHash set");

        // Update pick item only (channelMask=0, empty boxes, non-zero pick).
        check(Mc264DynamicShapes.applyServerForTest(3, 0, pos, 0, new short[0], 0xBEEFL), "update pick only");
        e = Mc264DynamicShapes.getServerForTest(0, pos);
        check(e != null && e.outline() != null && e.pickItemHash() == 0xBEEFL, "shapes preserved, pick updated");

        // Clear only collision channel; outline, raycast, and pick survive.
        check(Mc264DynamicShapes.applyServerForTest(3, 0, pos, HostCallCodec.BLOCK_SHAPE_CH_COLLISION, new short[0], 0L), "clear collision");
        e = Mc264DynamicShapes.getServerForTest(0, pos);
        check(e != null && e.outline() != null && e.collision() == null && e.raycast() != null && e.pickItemHash() == 0xBEEFL,
            "only collision cleared");

        // Clear remaining channels with pick=0 removes entry cleanly.
        check(Mc264DynamicShapes.applyServerForTest(3, 0, pos,
            HostCallCodec.BLOCK_SHAPE_CH_OUTLINE | HostCallCodec.BLOCK_SHAPE_CH_RAYCAST, new short[0], 0L), "clear rest");
        checkEq(0, Mc264DynamicShapes.serverEntryCount(), "entry removed when all channels cleared");
        check(!Mc264DynamicShapes.hasAny(), "hasAny false");

        // MBS1_BLOCK_SHAPE_SET round-trip + MBS1_CLEAR_SLOT + MBS1_RESET_ALL.
        byte[] frame = Mc264DynamicShapes.encodeShapeFrame(5, 0, pos, HostCallCodec.BLOCK_SHAPE_CH_OUTLINE | HostCallCodec.BLOCK_SHAPE_CH_COLLISION, pipe, 0x1234L);
        checkEq(8 + 28 + 24, frame.length, "MBS1 frame size");
        check(Mc264CollisionPolicy.onClientPayload(null, frame), "onClientPayload applies MBS1_BLOCK_SHAPE_SET");
        checkEq(1, Mc264DynamicShapes.remoteEntryCount(), "1 remote entry");
        Mc264DynamicShapes.ShapeEntry re = Mc264DynamicShapes.getRemoteForTest(0, pos);
        check(re != null && re.outline() != null && re.collision() != null && re.raycast() == null && re.pickItemHash() == 0x1234L,
            "remote entry matches");

        // Malformed frame: channelMask=0 with non-zero boxCount rejected.
        byte[] bad = frame.clone();
        bad[24] = 0;
        check(!Mc264CollisionPolicy.onClientPayload(null, bad), "mask=0 with boxes rejected");

        // Slot clear via Mc264CollisionPolicy.clearSlot clears server shapes too.
        Mc264DynamicShapes.applyServerForTest(5, 0, pos, HostCallCodec.BLOCK_SHAPE_CH_ALL, pipe, 0L);
        Mc264DynamicShapes.applyServerForTest(6, 0, Mc264CollisionPolicy.packPos(11, -60, -5), HostCallCodec.BLOCK_SHAPE_CH_ALL, pipe, 0L);
        Mc264CollisionPolicy.clearSlot(null, 5);
        checkEq(1, Mc264DynamicShapes.serverEntryCount(), "clearSlot(5) keeps slot 6");
        check(Mc264DynamicShapes.getServerForTest(0, pos) == null, "slot 5 removed");

        // Remote clear via MBS1_CLEAR_SLOT.
        byte[] clr = new byte[12];
        HostCallCodec.putLe32(clr, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(clr, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(clr, 6, HostCallCodec.MBS1_CLEAR_SLOT);
        HostCallCodec.putLe32(clr, 8, 5);
        check(Mc264CollisionPolicy.onClientPayload(null, clr), "MBS1_CLEAR_SLOT ok");
        checkEq(0, Mc264DynamicShapes.remoteEntryCount(), "remote slot 5 cleared");

        // Host-call validation rejects bad args.
        byte[] out = new byte[1];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264DynamicShapes.handleSetBlockShape(null, new byte[16], 16, out, 1), "short req");
        byte[] req = new byte[32];
        req[20] = 8; // invalid channel bit
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264DynamicShapes.handleSetBlockShape(null, req, 32, out, 1), "bad channel bit");
        Mc264DynamicShapes.reset();
        check(!Mc264DynamicShapes.hasAny(), "reset clears all");
    }

    private static void testFluidBoxHelpers() {
        checkEq(0, Mc264FluidBoxModel.quantizeFillStep(0L, 4000L), "0 mB -> step 0");
        checkEq(1, Mc264FluidBoxModel.quantizeFillStep(1L, 1_000_000L), "1 mB -> step 1");
        checkEq(128, Mc264FluidBoxModel.quantizeFillStep(2000L, 4000L), "50% -> step 128");
        checkEq(256, Mc264FluidBoxModel.quantizeFillStep(4000L, 4000L), "100% -> step 256");
        checkEq(256, Mc264FluidBoxModel.quantizeFillStep(9000L, 4000L), "overfull clamped to 256");

        float[] liq = Mc264FluidBoxModel.computeFillYRange(1f, 15f, 128, false, 0f);
        check(Math.abs(liq[0] - 1f) < 1e-4f && Math.abs(liq[1] - 8f) < 1e-4f, "liquid 50% [1, 8]");
        float[] gas = Mc264FluidBoxModel.computeFillYRange(1f, 15f, 128, true, 0f);
        check(Math.abs(gas[0] - 8f) < 1e-4f && Math.abs(gas[1] - 15f) < 1e-4f, "gas 50% [8, 15]");
        float[] minF = Mc264FluidBoxModel.computeFillYRange(1f, 15f, 1, false, 2f);
        check(Math.abs(minF[1] - 3f) < 1e-4f, "minFillPx honored");

        try {
            CuboidFace.UVs up = Mc264FluidBoxModel.faceUvs(new Vector3f(1f, 1f, 2f), new Vector3f(15f, 8f, 14f), Direction.UP);
            check(up.minU() == 1f && up.minV() == 2f && up.maxU() == 15f && up.maxV() == 14f, "UP UVs");
            CuboidFace.UVs south = Mc264FluidBoxModel.faceUvs(new Vector3f(1f, 1f, 2f), new Vector3f(15f, 8f, 14f), Direction.SOUTH);
            check(south.minU() == 1f && south.minV() == 8f && south.maxU() == 15f && south.maxV() == 15f, "SOUTH UVs");
        } catch (NoClassDefFoundError | ExceptionInInitializerError ignored) {
            System.out.println("[Mc264PillarPPr2Test] NOTE: skipped Direction.<clinit> UV check (compile-only CP)");
        }

        byte[] idBytes = "minecraft:water".getBytes(StandardCharsets.UTF_8);
        Mc264FluidBoxModel.FluidSpec s1 = Mc264FluidBoxModel.decodeMcp1FluidEntry(idBytes, 0, idBytes.length, false);
        check(s1 != null && "minecraft:water".equals(s1.fluidId()), "UTF-8 fluid ID");

        byte[] packed16 = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(0x0102_0304_0506_0708L).putLong(2500L).array();
        Mc264FluidBoxModel.FluidSpec s2 = Mc264FluidBoxModel.decodeMcp1FluidEntry(packed16, 0, 16, true);
        check(s2 != null && s2.fluidHash() == 0x0102_0304_0506_0708L && s2.amount() == 2500L, "16B packed (hash, i64)");

        byte[] hash8 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0xFF00_1122_3344_5566L).array();
        Mc264FluidBoxModel.FluidSpec s3 = Mc264FluidBoxModel.decodeMcp1FluidEntry(hash8, 0, 8, false);
        check(s3 != null && s3.fluidHash() == 0xFF00_1122_3344_5566L && s3.amount() == -1L, "8B fluid hash");
    }
}
