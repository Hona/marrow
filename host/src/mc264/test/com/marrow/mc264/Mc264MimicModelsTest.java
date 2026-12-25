package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.MimicCodec;
import com.marrow.hostcore.MimicCodec.SetMaterialsCmd;
import com.marrow.hostcore.MimicCodec.SetMimicCmd;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Unit tests for {@link MimicCodec}, {@link BlockFactsCodec} occlusion flags, and {@link Mc264MimicModels} table lifecycle. */
public final class Mc264MimicModelsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkNear(float got, float want, float eps, String msg) {
        checks++;
        if (!Float.isFinite(got) || Math.abs(got - want) > eps) {
            throw new AssertionError("FAIL: " + msg + " (got " + got + ", want " + want + ")");
        }
    }

    private static byte[] mimicPkt(int slot, int dim, int x, int y, int z, int stateId) {
        ByteBuffer bb = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MimicCodec.MRHI_RES_BLOCK_MIMIC);
        bb.putInt(4, slot);
        bb.putInt(8, dim);
        bb.putInt(12, x);
        bb.putInt(16, y);
        bb.putInt(20, z);
        bb.putInt(24, stateId);
        return bb.array();
    }

    private static byte[] clearPkt(int slot) {
        ByteBuffer bb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MimicCodec.MRHI_RES_BLOCK_MIMIC_CLEAR);
        bb.putInt(4, slot);
        return bb.array();
    }

    private static byte[] tintBatchReq(int slot, int dim, int tintRgba, int... coords) {
        int count = coords.length / 3;
        byte[] req = new byte[16 + count * 12];
        HostCallCodec.putLe32(req, 0, slot);
        HostCallCodec.putLe32(req, 4, dim);
        HostCallCodec.putLe32(req, 8, tintRgba);
        HostCallCodec.putLe32(req, 12, count);
        for (int i = 0; i < count * 3; i++) {
            HostCallCodec.putLe32(req, 16 + i * 4, coords[i]);
        }
        return req;
    }

    public static void main(String[] args) {
        check(BlockFactsCodec.BLOCK_OCCLUDES == 8192, "BLOCK_OCCLUDES == 1<<13");
        check(BlockFactsCodec.BLOCK_FULL_CUBE == 16384, "BLOCK_FULL_CUBE == 1<<14");

        // UV remapping & clamping.
        checkNear(MimicCodec.remapUv(0.15f, 0.1f, 0.2f, 0.5f, 0.7f), 0.6f, 1e-6f, "remap midpoint");
        checkNear(MimicCodec.remapUv(0.0f, 0.1f, 0.2f, 0.5f, 0.7f), 0.5f, 1e-6f, "remap clamp lo");
        checkNear(MimicCodec.remapUv(0.9f, 0.1f, 0.2f, 0.5f, 0.7f), 0.7f, 1e-6f, "remap clamp hi");

        // Position pack/unpack including negative coords.
        long pk = Mc264MimicModels.packPos(-12345, -60, 98765);
        check(Mc264MimicModels.unpackX(pk) == -12345, "unpackX");
        check(Mc264MimicModels.unpackY(pk) == -60, "unpackY");
        check(Mc264MimicModels.unpackZ(pk) == 98765, "unpackZ");

        // MCP1 material overrides text + @face suffix.
        Map<String, String> parsed = MimicCodec.parseMaterialOverridesText(
            "side=minecraft:oak_planks\ntrim=minecraft:gold_block;front=minecraft:grass_block@up\nbad\n".getBytes(StandardCharsets.UTF_8));
        check(parsed.size() == 3, "parsed 3 entries");
        check("minecraft:gold_block".equals(parsed.get("trim")), "trim entry");
        check(MimicCodec.parseFaceSuffix(parsed.get("front")) == 1, "face suffix @up");
        check("minecraft:grass_block".equals(MimicCodec.stripFaceSuffix(parsed.get("front"))), "strip @up");

        // Codec validation.
        SetMimicCmd sm = MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(3, 0, 1, 64, 2, 42)));
        check(sm != null && sm.modSlot() == 3 && sm.mimicStateId() == 42, "decodeSetMimic");
        check(MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(3, 0, 1, 64, 2, -1))) == null, "reject stateId=-1");
        check(MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(1023, 0, 1, 64, 2, 1))) != null, "accept slot=1023");
        check(MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(1024, 0, 1, 64, 2, 1))) == null, "reject slot=1024");

        ByteBuffer mb = ByteBuffer.allocate(32 + 24).order(ByteOrder.LITTLE_ENDIAN);
        mb.putInt(0, MimicCodec.MRHI_RES_BLOCK_MATERIALS);
        mb.putInt(4, 1);
        mb.putInt(12, 2); mb.putInt(16, 65); mb.putInt(20, 3);
        mb.putInt(24, MimicCodec.FLAG_ALLOW_TRANSLUCENT);
        mb.putInt(28, 1);
        mb.putLong(32 + 8, 0x1234L);
        mb.put(32 + 20, (byte) MimicCodec.MATCH_TINT_INDEX);
        mb.put(32 + 21, (byte) 2);
        mb.put(32 + 22, (byte) MimicCodec.FACE_AUTO);
        SetMaterialsCmd mc = MimicCodec.decodeSetMaterials(mb);
        check(mc != null && mc.slots().size() == 1 && mc.slots().get(0).matchArg() == 2, "decodeSetMaterials");
        mb.putInt(24, 0x80);
        check(MimicCodec.decodeSetMaterials(mb) == null, "reject unknown flag");

        // Table lifecycle & per-slot clear through RenderpearlWorldBridge.setMimicSink.
        Mc264MimicModels.reset();
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.setMimicSink(bb -> Mc264MimicModels.applyResourcePacket(bb, null, null));
            bridge.enqueueResourceCommand(mimicPkt(1, 0, 0, 64, 0, 10));
            bridge.enqueueResourceCommand(mimicPkt(2, 0, 1, 64, 0, 20));
            check(Mc264MimicModels.totalOverrideCount() == 2 && Mc264MimicModels.hasAnyOverrides(), "2 overrides added");
            bridge.enqueueResourceCommand(clearPkt(1));
            check(Mc264MimicModels.totalOverrideCount() == 1, "clear slot 1 keeps slot 2");
            bridge.enqueueResourceCommand(mimicPkt(2, 0, 1, 64, 0, 0));
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides(), "stateId=0 clears");
            bridge.enqueueResourceCommand(mimicPkt(2, 0, 1, 64, 0, 20));
            bridge.enqueueResourceCommand(clearPkt(MimicCodec.ALL_SLOTS));
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides(), "ALL_SLOTS clears");

            // #839: async MRHI_RES_BLOCK_MIMIC_CLEAR draining after synchronous set_block_tint_batch
            // must preserve per-position block tints (with 0 mimics, with active mimics/materials, and ALL_SLOTS).
            byte[] out = new byte[4];
            byte[] t5 = tintBatchReq(5, 0, 0xFF3366FF, 1, 64, 2);
            byte[] t6 = tintBatchReq(6, 0, 0x96FFC8FF, 3, 64, 4);
            check(Mc264MimicModels.syncSetBlockTintBatch(null, t5, t5.length, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 1, "#839 set slot 5 tint");
            check(Mc264MimicModels.syncSetBlockTintBatch(null, t6, t6.length, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 1, "#839 set slot 6 tint");
            bridge.enqueueResourceCommand(clearPkt(5));
            check(Mc264MimicModels.totalTintCount() == 2 && Mc264MimicModels.hasAnyTints(),
                "#839 clear_block_mimics with 0 mimics keeps tints");
            check(new Mc264MimicModels.TintEntry(5, 0xFFFF3366).equals(Mc264MimicModels.tintAt(0, 1, 64, 2)),
                "#839 slot 5 tint ARGB intact");
            check(new Mc264MimicModels.TintEntry(6, 0xFF96FFC8).equals(Mc264MimicModels.tintAt(0, 3, 64, 4)),
                "#839 slot 6 tint ARGB intact");

            // Active mimic + material override on slot 5 (including overlapping coord) and mimic on slot 6.
            bridge.enqueueResourceCommand(mimicPkt(5, 0, 1, 64, 2, 42));
            mb.putInt(4, 5);
            mb.putInt(24, MimicCodec.FLAG_ALLOW_TRANSLUCENT);
            bridge.enqueueResourceCommand(mb.array().clone());
            bridge.enqueueResourceCommand(mimicPkt(6, 0, 3, 64, 4, 99));
            check(Mc264MimicModels.totalOverrideCount() == 3, "#839 3 mimic/material overrides added");
            bridge.enqueueResourceCommand(clearPkt(5));
            check(Mc264MimicModels.totalOverrideCount() == 1, "#839 clear slot 5 drops slot 5 mimics only");
            check(Mc264MimicModels.totalTintCount() == 2
                && new Mc264MimicModels.TintEntry(5, 0xFFFF3366).equals(Mc264MimicModels.tintAt(0, 1, 64, 2)),
                "#839 clear slot 5 with active mimics keeps slot 5 tint");

            // Single-position mimic clear (stateId=0) and ALL_SLOTS clear also preserve tints.
            bridge.enqueueResourceCommand(mimicPkt(6, 0, 3, 64, 4, 0));
            check(Mc264MimicModels.totalOverrideCount() == 0
                && new Mc264MimicModels.TintEntry(6, 0xFF96FFC8).equals(Mc264MimicModels.tintAt(0, 3, 64, 4)),
                "#839 stateId=0 keeps overlapping tint");
            bridge.enqueueResourceCommand(mimicPkt(5, 0, 1, 64, 2, 42));
            bridge.enqueueResourceCommand(clearPkt(MimicCodec.ALL_SLOTS));
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides(),
                "#839 ALL_SLOTS drops mimics");
            check(Mc264MimicModels.totalTintCount() == 2 && Mc264MimicModels.hasAnyTints(),
                "#839 ALL_SLOTS mimic clear keeps tints");

            // Explicit set_block_tint_batch(0, 0, []) clears only slot 5 tints and keeps slot 5 mimics.
            bridge.enqueueResourceCommand(mimicPkt(5, 0, 1, 64, 2, 42));
            byte[] clrT5 = tintBatchReq(5, 0, 0);
            check(Mc264MimicModels.syncSetBlockTintBatch(null, clrT5, clrT5.length, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 1, "#839 explicit slot 5 tint clear");
            check(Mc264MimicModels.tintAt(0, 1, 64, 2) == null
                && Mc264MimicModels.totalTintCount() == 1
                && Mc264MimicModels.totalOverrideCount() == 1,
                "#839 explicit tint clear keeps slot 6 tint and slot 5 mimic");

            // Per-slot lifecycle cleanup via Mc264ClientParticles.clearSlot clears slot 6 tints.
            Mc264ClientParticles.clearSlot(6);
            check(Mc264MimicModels.totalTintCount() == 0 && !Mc264MimicModels.hasAnyTints()
                && Mc264MimicModels.totalOverrideCount() == 1,
                "#839 client VFX clearSlot clears slot 6 tint only");

            // Full reset (disconnect, world swap, pack swap, shutdown, uninstall) clears both tables.
            check(Mc264MimicModels.syncSetBlockTintBatch(null, t5, t5.length, out, out.length) == 4, "#839 re-add tint");
            Mc264MimicModels.reset();
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides()
                && Mc264MimicModels.totalTintCount() == 0 && !Mc264MimicModels.hasAnyTints(),
                "#839 reset clears mimics and tints");
        } finally {
            Mc264MimicModels.reset();
        }
        System.out.println("[Mc264MimicModelsTest] PASS (" + checks + " checks)");
    }
}
