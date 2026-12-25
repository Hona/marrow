package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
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
        } finally {
            Mc264MimicModels.reset();
        }
        System.out.println("[Mc264MimicModelsTest] PASS (" + checks + " checks)");
    }
}
