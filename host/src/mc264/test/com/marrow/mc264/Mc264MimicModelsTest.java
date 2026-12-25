package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.MimicCodec;
import com.marrow.hostcore.MimicCodec.SetMaterialsCmd;
import com.marrow.hostcore.MimicCodec.SetMimicCmd;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TypedEntityData;
import org.joml.Vector3fc;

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
        testEntityItemRendererPure();
        boolean ranEntityItemBoot = false;
        if (hasBootstrapRuntimeDeps()) {
            EntityItemBootstrapChecks.run();
            ranEntityItemBoot = true;
        } else {
            System.out.println("[Mc264MimicModelsTest] NOTE: skipped EntityItemBootstrapChecks (compile-only MARROW_MC264_CP)");
        }
        System.out.println("[Mc264MimicModelsTest] PASS (" + checks + " checks, entityItemBootstrap=" + ranEntityItemBoot + ")");
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264MimicModelsTest.class.getClassLoader();
        return cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null
            && cl.getResource("io/netty/handler/codec/ByteToMessageDecoder.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }

    /** #906: Pure codec, bounds, MCP1, LRU, lifecycle, pose-unwind, and recursion-guard checks (18-JAR CP). */
    private static void testEntityItemRendererPure() {
        Mc264EntityItemRenderer.reset();
        try {
            // 1. Config & SpecialUnbaked codec defaults and round-trip.
            DataResult<Mc264EntityItemRenderer.SpecialUnbaked> defRes =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, new JsonObject());
            check(defRes.isSuccess(), "#906 empty JSON decodes default SpecialUnbaked: " + defRes);
            Mc264EntityItemRenderer.Config defCfg = defRes.getOrThrow().config();
            check(Mc264EntityItemRenderer.DEFAULT_ENTITY_KEY.equals(defCfg.entityKey()), "#906 default entity_key");
            checkNear(defCfg.scale(), Mc264EntityItemRenderer.DEFAULT_SCALE, 1e-6f, "#906 default scale");
            check(List.of(0.0f, 0.0f, 0.0f).equals(defCfg.offset()), "#906 default offset");
            check(List.of(0.0f, 0.0f, 0.0f).equals(defCfg.rotation()), "#906 default rotation");

            JsonElement customJson = JsonParser.parseString(
                "{\"entity_key\":\"demo:captured\",\"scale\":0.75,\"offset\":[0.1,-0.2,0.25],\"rotation\":[15,-35,5]}");
            DataResult<Mc264EntityItemRenderer.SpecialUnbaked> parsed =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, customJson);
            check(parsed.isSuccess(), "#906 custom SpecialUnbaked parses: " + parsed);
            Mc264EntityItemRenderer.SpecialUnbaked unbaked = parsed.getOrThrow();
            check(unbaked.type() == Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC, "#906 SpecialUnbaked.type()");
            DataResult<JsonElement> encoded =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().encodeStart(JsonOps.INSTANCE, unbaked);
            check(encoded.isSuccess(), "#906 SpecialUnbaked encodes: " + encoded);
            DataResult<Mc264EntityItemRenderer.SpecialUnbaked> reparsed =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, encoded.getOrThrow());
            check(reparsed.isSuccess() && unbaked.equals(reparsed.getOrThrow()), "#906 SpecialUnbaked round-trip");

            // 2. Codec validation & bounds rejection (plus exact boundary acceptance).
            String[] validEdge = {
                "{\"scale\":0.01}",
                "{\"scale\":4.0}",
                "{\"offset\":[-4.0,0.0,4.0]}",
                "{\"rotation\":[-360.0,0.0,360.0]}"
            };
            for (String js : validEdge) {
                check(Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString(js)).isSuccess(),
                    "#906 accepts boundary config: " + js);
            }
            String longKey = "a".repeat(Mc264EntityItemRenderer.MAX_ENTITY_KEY_LEN + 1);
            String[] invalidConfigs = {
                "{\"entity_key\":\"\"}",
                "{\"entity_key\":\"   \"}",
                "{\"entity_key\":\"bad\\nkey\"}",
                "{\"entity_key\":\"" + longKey + "\"}",
                "{\"scale\":0.0}",
                "{\"scale\":-0.5}",
                "{\"scale\":0.009}",
                "{\"scale\":4.01}",
                "{\"offset\":[0,0]}",
                "{\"offset\":[0,0,0,0]}",
                "{\"offset\":[4.1,0,0]}",
                "{\"offset\":[0,-4.1,0]}",
                "{\"rotation\":[0,0]}",
                "{\"rotation\":[360.5,0,0]}",
                "{\"rotation\":[0,-361,0]}"
            };
            for (String js : invalidConfigs) {
                check(Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString(js)).isError(),
                    "#906 rejects invalid config: " + js.substring(0, Math.min(48, js.length())));
            }
            boolean threwNan = false;
            try {
                new Mc264EntityItemRenderer.Config("marrow:entity_preview", Float.NaN,
                    List.of(0f, 0f, 0f), List.of(0f, 0f, 0f));
            } catch (IllegalArgumentException expected) {
                threwNan = true;
            }
            check(threwNan, "#906 Config rejects NaN scale");
            boolean threwInf = false;
            try {
                new Mc264EntityItemRenderer.Config("marrow:entity_preview", 0.5f,
                    List.of(Float.POSITIVE_INFINITY, 0f, 0f), List.of(0f, 0f, 0f));
            } catch (IllegalArgumentException expected) {
                threwInf = true;
            }
            check(threwInf, "#906 Config rejects infinite offset");

            // 3. Entity ID normalization and forbidden IDs.
            check("minecraft:cow".equals(Mc264EntityItemRenderer.normalizeEntityId("cow")), "#906 normalize bare id");
            check("minecraft:cow".equals(Mc264EntityItemRenderer.normalizeEntityId(" minecraft:cow ")), "#906 trim id");
            check("demo:sub/mob_1".equals(Mc264EntityItemRenderer.normalizeEntityId("demo:sub/mob_1")), "#906 mod id");
            for (String bad : new String[] {
                null, "", "   ", "minecraft:player", "player",
                "minecraft:command_block_minecart", "minecraft:spawner_minecart",
                "minecraft:lightning_bolt", "minecraft:marker", "minecraft:fishing_bobber",
                "Minecraft:Cow", "a:b:c", ":cow", "minecraft:", "bad/ns:cow",
                "demo:" + "x".repeat(Mc264EntityItemRenderer.MAX_ENTITY_ID_LEN)
            }) {
                check(Mc264EntityItemRenderer.normalizeEntityId(bad) == null, "#906 rejects entity id: " + bad);
            }

            // 4. UTF-8 byte-length and unpaired surrogate guard.
            check(!Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("abc", 3), "#906 utf8 exact fit");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("abcd", 3), "#906 utf8 overflow");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\u00E9\u00E9", 3), "#906 utf8 2-byte overflow");
            check(!Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\uD83D\uDE00", 4), "#906 utf8 valid pair");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\uD83D", 10), "#906 utf8 lone high surrogate");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\uDE00", 10), "#906 utf8 lone low surrogate");

            // 5. Pure MCP1 raw payload decoding.
            byte[] idBytes = "minecraft:sheep".getBytes(StandardCharsets.UTF_8);
            var rId = Mc264EntityItemRenderer.decodeMcp1Raw(idBytes, 0, idBytes.length);
            check(rId != null && "minecraft:sheep".equals(rId.entityId()) && rId.entityHash() == 0L
                && rId.rawSnbt().isEmpty(), "#906 mcp1 UTF-8 id");

            byte[] id8 = "mod:wolf".getBytes(StandardCharsets.UTF_8);
            check(id8.length == 8, "#906 mod:wolf is 8 bytes");
            var rId8 = Mc264EntityItemRenderer.decodeMcp1Raw(id8, 0, 8);
            check(rId8 != null && "mod:wolf".equals(rId8.entityId()), "#906 mcp1 8-byte id preferred over hash");

            byte[] forbId = "minecraft:player".getBytes(StandardCharsets.UTF_8);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(forbId, 0, forbId.length) == null,
                "#906 mcp1 rejects forbidden id");

            long cowHash = Xxh64.hash("minecraft:cow");
            byte[] hash8 = new byte[8];
            HostCallCodec.putLe64(hash8, 0, cowHash);
            var rHash = Mc264EntityItemRenderer.decodeMcp1Raw(hash8, 0, 8);
            check(rHash != null && rHash.entityHash() == cowHash && rHash.entityId().isEmpty(),
                "#906 mcp1 8-byte LE hash");
            check(Mc264EntityItemRenderer.decodeMcp1Raw(new byte[8], 0, 8) == null, "#906 mcp1 rejects zero hash");

            byte[] snbtBytes = "  {id:\"minecraft:sheep\",Color:14b} \n".getBytes(StandardCharsets.UTF_8);
            var rSnbt = Mc264EntityItemRenderer.decodeMcp1Raw(snbtBytes, 0, snbtBytes.length);
            check(rSnbt != null && "{id:\"minecraft:sheep\",Color:14b}".equals(rSnbt.rawSnbt()),
                "#906 mcp1 UTF-8 SNBT");

            byte[] snbt8 = "{id:cow}".getBytes(StandardCharsets.UTF_8);
            var rSnbt8 = Mc264EntityItemRenderer.decodeMcp1Raw(snbt8, 0, snbt8.length);
            check(rSnbt8 != null && "{id:cow}".equals(rSnbt8.rawSnbt()), "#906 mcp1 8-byte SNBT");

            byte[] tailSnbt = "{Color:14b}".getBytes(StandardCharsets.UTF_8);
            byte[] hashPlusSnbt = new byte[8 + tailSnbt.length];
            HostCallCodec.putLe64(hashPlusSnbt, 0, cowHash);
            System.arraycopy(tailSnbt, 0, hashPlusSnbt, 8, tailSnbt.length);
            var rBoth = Mc264EntityItemRenderer.decodeMcp1Raw(hashPlusSnbt, 0, hashPlusSnbt.length);
            check(rBoth != null && rBoth.entityHash() == cowHash && "{Color:14b}".equals(rBoth.rawSnbt()),
                "#906 mcp1 hash + SNBT");

            byte[] zeroHashPlusSnbt = hashPlusSnbt.clone();
            HostCallCodec.putLe64(zeroHashPlusSnbt, 0, 0L);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(zeroHashPlusSnbt, 0, zeroHashPlusSnbt.length) == null,
                "#906 mcp1 rejects zero hash + SNBT");

            byte[] badUtf8 = new byte[] { '{', 'a', ':', '"', (byte) 0xFF, '"', '}', ' ', ' ' };
            check(Mc264EntityItemRenderer.decodeMcp1Raw(badUtf8, 0, badUtf8.length) == null,
                "#906 mcp1 rejects malformed UTF-8 SNBT");

            String deep = "{a:".repeat(Mc264EntityItemRenderer.MAX_NBT_DEPTH + 1) + "1"
                + "}".repeat(Mc264EntityItemRenderer.MAX_NBT_DEPTH + 1);
            byte[] deepBytes = deep.getBytes(StandardCharsets.UTF_8);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(deepBytes, 0, deepBytes.length) == null,
                "#906 mcp1 rejects overly deep SNBT");

            byte[] huge = ("{a:\"" + "x".repeat(Mc264EntityItemRenderer.MAX_SNBT_BYTES) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(huge, 0, huge.length) == null,
                "#906 mcp1 rejects oversized SNBT");
            check(Mc264EntityItemRenderer.decodeMcp1Raw(idBytes, 1, idBytes.length) == null,
                "#906 mcp1 rejects out-of-bounds slice");

            // 6. Fit-scale math, extents, and PoseStack unwind.
            checkNear(Mc264EntityItemRenderer.computeFitScale(0.62f, 0.6f, 2.0f), 0.31f, 1e-6f, "#906 fit tall mob");
            checkNear(Mc264EntityItemRenderer.computeFitScale(0.62f, 4.0f, 4.0f), 0.155f, 1e-6f, "#906 fit large mob");
            checkNear(Mc264EntityItemRenderer.computeFitScale(0.5f, 0.2f, 0.2f), 1.0f, 1e-6f, "#906 fit tiny floor");
            checkNear(Mc264EntityItemRenderer.computeFitScale(Float.NaN, Float.NaN, -1f),
                Mc264EntityItemRenderer.DEFAULT_SCALE, 1e-6f, "#906 fit non-finite fallback");

            SpecialModelRenderer<Mc264EntityItemRenderer.RenderArg> baked = unbaked.bake(null);
            List<Vector3fc> ext = new ArrayList<>();
            baked.getExtents(ext::add);
            check(ext.size() == 8, "#906 getExtents emits 8 corners");
            float minX = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            for (Vector3fc v : ext) {
                minX = Math.min(minX, v.x());
                maxX = Math.max(maxX, v.x());
            }
            checkNear(minX, 0.5f + 0.1f - 0.375f, 1e-5f, "#906 extents minX");
            checkNear(maxX, 0.5f + 0.1f + 0.375f, 1e-5f, "#906 extents maxX");

            PoseStack ps = new PoseStack();
            ps.pushPose();
            PoseStack.Pose saved = ps.last();
            ps.pushPose();
            ps.pushPose();
            Mc264EntityItemRenderer.unwindPoseStack(ps, saved);
            check(ps.last() == saved && !ps.isEmpty(), "#906 unwindPoseStack restores exact depth");
            ps.popPose();
            check(ps.isEmpty(), "#906 PoseStack balanced");

            // 7. Bounded LRU, failure cache eviction, epoch bumps, and Mc264MimicModels.reset propagation.
            Map<Integer, String> lru = Mc264EntityItemRenderer.newBoundedLru(2);
            lru.put(1, "a");
            lru.put(2, "b");
            check("a".equals(lru.get(1)), "#906 LRU touch 1");
            lru.put(3, "c");
            check(lru.size() == 2 && lru.containsKey(1) && !lru.containsKey(2) && lru.containsKey(3),
                "#906 LRU evicts least-recently-used");

            for (int i = 0; i < Mc264EntityItemRenderer.MAX_FAILED_SPECS + 20; i++) {
                Mc264EntityItemRenderer.markFailed(
                    new Mc264EntityItemRenderer.EntitySpec("demo:bad_" + i, 0L, ""));
            }
            check(Mc264EntityItemRenderer.failedCacheSize() == Mc264EntityItemRenderer.MAX_FAILED_SPECS,
                "#906 FAILED_CACHE bounded");
            check(!Mc264EntityItemRenderer.isFailed(
                new Mc264EntityItemRenderer.EntitySpec("demo:bad_0", 0L, "")), "#906 oldest failure evicted");
            check(Mc264EntityItemRenderer.isFailed(
                new Mc264EntityItemRenderer.EntitySpec(
                    "demo:bad_" + (Mc264EntityItemRenderer.MAX_FAILED_SPECS + 19), 0L, "")),
                "#906 newest failure retained");

            long e0 = Mc264EntityItemRenderer.cacheEpoch();
            Mc264EntityItemRenderer.onModelsReloaded();
            long e1 = Mc264EntityItemRenderer.cacheEpoch();
            check(e1 > e0 && Mc264EntityItemRenderer.failedCacheSize() == 0
                && Mc264EntityItemRenderer.entityCacheSize() == 0, "#906 onModelsReloaded clears and bumps epoch");

            Mc264EntityItemRenderer.markFailed(new Mc264EntityItemRenderer.EntitySpec("demo:x", 0L, ""));
            Mc264MimicModels.reset();
            long e2 = Mc264EntityItemRenderer.cacheEpoch();
            check(e2 > e1 && Mc264EntityItemRenderer.failedCacheSize() == 0,
                "#906 Mc264MimicModels.reset clears entity item caches and bumps epoch");

            // RenderArg equality includes epoch so GuiItemAtlas invalidates across resets/reloads.
            var specA = new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "");
            check(!new Mc264EntityItemRenderer.RenderArg(specA, e1)
                .equals(new Mc264EntityItemRenderer.RenderArg(specA, e2)), "#906 RenderArg differs across epochs");
            check(new Mc264EntityItemRenderer.RenderArg(specA, e2)
                .equals(new Mc264EntityItemRenderer.RenderArg(specA, e2)), "#906 RenderArg equal within epoch");

            // 8. Null / recursion-guard safety and BoatRenderState preparation.
            check(baked.extractArgument(null) == null, "#906 extractArgument(null) == null");
            baked.submit(null, ps, null, 0x00F0_00F0, 0, false, 0);
            check(!Mc264EntityItemRenderer.isRendering(), "#906 not rendering initially");
            Mc264EntityItemRenderer.runWithRenderGuardForTest(() -> {
                check(Mc264EntityItemRenderer.isRendering(), "#906 render guard active");
                check(baked.extractArgument(null) == null, "#906 guarded extractArgument returns null");
                baked.submit(new Mc264EntityItemRenderer.RenderArg(specA, e2), ps, null, 0x00F0_00F0, 0, false, 0);
            });
            check(!Mc264EntityItemRenderer.isRendering(), "#906 render guard released");

            BoatRenderState boat = new BoatRenderState();
            boat.isUnderWater = false;
            boat.displayFireAnimation = true;
            boat.isInvisible = true;
            boat.shadowRadius = 0.8f;
            Mc264EntityItemRenderer.prepareItemEntityState(boat, 0x00F0_00F0, 0xFF00_FF00);
            check(boat.isUnderWater && !boat.displayFireAnimation && !boat.isInvisible
                && boat.shadowRadius == 0.0f && boat.lightCoords == 0x00F0_00F0
                && boat.outlineColor == 0xFF00_FF00, "#906 prepareItemEntityState boat");
        } finally {
            Mc264EntityItemRenderer.reset();
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads Bootstrap, CompoundTag, or registries. */
    private static final class EntityItemBootstrapChecks {
        private EntityItemBootstrapChecks() {}

        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                pending.apply();
            }
            Mc264EntityItemRenderer.reset();
            try {
                // 1. ItemUnbaked codec round-trip (with and without base) + dependency resolution.
                JsonElement withBase = JsonParser.parseString(
                    "{\"base\":\"demo:item/catcher\",\"entity_key\":\"demo:mob\","
                        + "\"scale\":0.5,\"offset\":[0,0.05,0.2],\"rotation\":[10,30,0]}");
                var iuRes = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, withBase);
                check(iuRes.isSuccess(), "#906 ItemUnbaked with base parses: " + iuRes);
                Mc264EntityItemRenderer.ItemUnbaked iu = iuRes.getOrThrow();
                check(iu.base().equals(Optional.of(Identifier.fromNamespaceAndPath("demo", "item/catcher"))),
                    "#906 ItemUnbaked base id");
                var iuEnc = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec().encodeStart(JsonOps.INSTANCE, iu);
                check(iuEnc.isSuccess(), "#906 ItemUnbaked encodes");
                var iuRt = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, iuEnc.getOrThrow());
                check(iuRt.isSuccess() && iu.equals(iuRt.getOrThrow()), "#906 ItemUnbaked round-trip");

                List<Identifier> deps = new ArrayList<>();
                iu.resolveDependencies(deps::add);
                check(deps.equals(List.of(Identifier.fromNamespaceAndPath("demo", "item/catcher"))),
                    "#906 ItemUnbaked marks base dependency");

                var bare = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
                deps.clear();
                bare.resolveDependencies(deps::add);
                check(bare.base().isEmpty()
                    && deps.equals(List.of(Identifier.withDefaultNamespace("item/generated"))),
                    "#906 bare ItemUnbaked marks item/generated dependency");

                // 2. Real MappedRegistry registration for both SpecialModelRenderers and ItemModels.
                Identifier targetId = Identifier.fromNamespaceAndPath("marrow", "entity_item");
                MappedRegistry<MapCodec<? extends SpecialModelRenderer.Unbaked<?>>> smrReg =
                    new MappedRegistry<>(
                        ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("marrow", "test_smr")),
                        Lifecycle.stable());
                Mc264EntityItemRenderer.onSpecialModelRenderersBootstrap(smrReg);
                smrReg.freeze();
                check(smrReg.getValue(targetId) == Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC,
                    "#906 registers marrow:entity_item in SpecialModelRenderers registry");

                MappedRegistry<MapCodec<? extends ItemModel.Unbaked>> imReg =
                    new MappedRegistry<>(
                        ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("marrow", "test_im")),
                        Lifecycle.stable());
                Mc264MimicModels.onItemModelsBootstrap(imReg);
                imReg.freeze();
                check(imReg.getValue(targetId) == Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC,
                    "#906 registers marrow:entity_item in ItemModels registry");

                // 3. EntityType allowlist and DefaultedRegistry non-fallback to pig.
                check(Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.COW), "#906 allows cow");
                check(Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.SHEEP), "#906 allows sheep");
                check(Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.ZOMBIE), "#906 allows zombie");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.PLAYER), "#906 denies player");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.COMMAND_BLOCK_MINECART),
                    "#906 denies command_block_minecart");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.SPAWNER_MINECART),
                    "#906 denies spawner_minecart");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.LIGHTNING_BOLT),
                    "#906 denies lightning_bolt");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.MARKER), "#906 denies marker");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.FISHING_BOBBER),
                    "#906 denies fishing_bobber");

                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("minecraft:does_not_exist", 0L, "")) == null,
                    "#906 unknown entity id returns null, never pig");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "")) == EntityTypes.COW,
                    "#906 resolves cow by id");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("", Xxh64.hash("minecraft:sheep"), "")) == EntityTypes.SHEEP,
                    "#906 resolves sheep by xxh64 hash");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("", Xxh64.hash("minecraft:player"), "")) == null,
                    "#906 denies player by xxh64 hash");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("", Xxh64.hash("minecraft:fishing_bobber"), "")) == null,
                    "#906 denies non-summonable by xxh64 hash");

                // 4. custom_data extraction variants (string ID, string SNBT, numeric hash, compound, MCP1).
                String key = Mc264EntityItemRenderer.DEFAULT_ENTITY_KEY;
                CompoundTag cd = new CompoundTag();
                cd.putString(key, "minecraft:cow");
                check(new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "")
                    .equals(Mc264EntityItemRenderer.readEntitySpec(cd, key)), "#906 direct string id");

                cd = new CompoundTag();
                cd.putString(key, "{id:\"minecraft:sheep\",Color:14b,Pos:[1.0d,2.0d,3.0d],UUID:[I;1,2,3,4],"
                    + "Passengers:[{id:\"minecraft:zombie\"}],HurtTime:5s,Fire:40s}");
                var sheepSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(sheepSpec != null && "minecraft:sheep".equals(sheepSpec.entityId())
                    && sheepSpec.snbt().contains("Color:14b")
                    && !sheepSpec.snbt().contains("Pos")
                    && !sheepSpec.snbt().contains("UUID")
                    && !sheepSpec.snbt().contains("Passengers")
                    && !sheepSpec.snbt().contains("HurtTime")
                    && !sheepSpec.snbt().contains("Fire"),
                    "#906 direct SNBT sanitized: " + sheepSpec);

                cd = new CompoundTag();
                cd.putLong(key, Xxh64.hash("minecraft:zombie"));
                var hashSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(hashSpec != null && hashSpec.entityHash() == Xxh64.hash("minecraft:zombie"),
                    "#906 direct numeric hash");

                // Compound with wrapped nbt string (and inner id stripped in favor of outer id).
                CompoundTag wrap = new CompoundTag();
                wrap.putString("id", "minecraft:sheep");
                wrap.putString("nbt", "{id:\"minecraft:player\",Color:3b}");
                cd = new CompoundTag();
                cd.put(key, wrap);
                var wrapSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(wrapSpec != null && "minecraft:sheep".equals(wrapSpec.entityId())
                    && wrapSpec.snbt().contains("Color:3b") && !wrapSpec.snbt().contains("player"),
                    "#906 wrapped nbt strips inner id");

                // Raw saved entity compound containing vanilla "data" tag keeps sibling visual fields.
                CompoundTag rawEnt = new CompoundTag();
                rawEnt.putString("id", "minecraft:sheep");
                rawEnt.putByte("Color", (byte) 6);
                CompoundTag extraData = new CompoundTag();
                extraData.putInt("foo", 1);
                rawEnt.put("data", extraData);
                cd = new CompoundTag();
                cd.put(key, rawEnt);
                var rawSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(rawSpec != null && "minecraft:sheep".equals(rawSpec.entityId())
                    && rawSpec.snbt().contains("Color:6b"),
                    "#906 raw compound with vanilla data tag preserves Color: " + rawSpec);

                // Invalid / oversized SNBT rejected.
                CompoundTag badWrap = new CompoundTag();
                badWrap.putString("id", "minecraft:sheep");
                badWrap.putString("snbt", "{Color:broken");
                cd = new CompoundTag();
                cd.put(key, badWrap);
                check(Mc264EntityItemRenderer.readEntitySpec(cd, key) == null, "#906 rejects malformed snbt");

                CompoundTag tooManyNodes = new CompoundTag();
                tooManyNodes.putString("id", "minecraft:sheep");
                ListTag bigList = new ListTag();
                for (int i = 0; i < Mc264EntityItemRenderer.MAX_NBT_NODES + 5; i++) {
                    bigList.add(new CompoundTag());
                }
                tooManyNodes.put("junk", bigList);
                cd = new CompoundTag();
                cd.put(key, tooManyNodes);
                check(Mc264EntityItemRenderer.readEntitySpec(cd, key) == null, "#906 rejects node-budget overflow");

                // Canonical marrow:mcp1 envelope (SNBT and hash+SNBT and 8-byte {id:cow}).
                byte[] mcp1Snbt = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present(key, "{id:\"minecraft:sheep\",Color:11b}".getBytes(StandardCharsets.UTF_8))));
                cd = new CompoundTag();
                cd.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, mcp1Snbt);
                var mcp1Spec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(mcp1Spec != null && "minecraft:sheep".equals(mcp1Spec.entityId())
                    && mcp1Spec.snbt().contains("Color:11b"), "#906 mcp1 canonical SNBT");

                byte[] h8 = "{id:cow}".getBytes(StandardCharsets.UTF_8);
                var cow8 = Mc264EntityItemRenderer.resolveMcp1EntityEntry(h8, 0, h8.length);
                check(cow8 != null && "minecraft:cow".equals(cow8.entityId()) && cow8.snbt().isEmpty(),
                    "#906 mcp1 8-byte {id:cow} resolves");

                // 5. ItemStack extraction: ENTITY_DATA, CUSTOM_DATA precedence, and no silent fallback on invalid key.
                ItemStack stack = new ItemStack(Items.STICK);
                CompoundTag edTag = new CompoundTag();
                edTag.putByte("Color", (byte) 2);
                edTag.putShort("DeathTime", (short) 10);
                stack.set(DataComponents.ENTITY_DATA, TypedEntityData.of(EntityTypes.SHEEP, edTag));
                var fromEd = Mc264EntityItemRenderer.extractSpec(stack, key);
                check(fromEd != null && "minecraft:sheep".equals(fromEd.entityId())
                    && fromEd.snbt().contains("Color:2b") && !fromEd.snbt().contains("DeathTime"),
                    "#906 extractSpec from minecraft:entity_data");

                // Unrelated custom_data still reads minecraft:entity_data.
                CompoundTag unrelated = new CompoundTag();
                unrelated.putInt("demo:energy", 50);
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(unrelated));
                check(fromEd.equals(Mc264EntityItemRenderer.extractSpec(stack, key)),
                    "#906 unrelated custom_data allows entity_data");

                // Explicit valid custom_data[entity_key] overrides entity_data.
                CompoundTag override = new CompoundTag();
                override.putString(key, "minecraft:cow");
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(override));
                var fromOv = Mc264EntityItemRenderer.extractSpec(stack, key);
                check(fromOv != null && "minecraft:cow".equals(fromOv.entityId()),
                    "#906 custom_data[entity_key] takes precedence");

                // Explicit forbidden custom_data[entity_key] does NOT fall through to entity_data.
                CompoundTag forbiddenOv = new CompoundTag();
                forbiddenOv.putString(key, "minecraft:player");
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(forbiddenOv));
                check(Mc264EntityItemRenderer.extractSpec(stack, key) == null,
                    "#906 forbidden custom_data[entity_key] does not fall through to entity_data");

                // Forbidden ENTITY_DATA rejected.
                ItemStack badEd = new ItemStack(Items.STICK);
                badEd.set(DataComponents.ENTITY_DATA, TypedEntityData.of(EntityTypes.PLAYER, new CompoundTag()));
                check(Mc264EntityItemRenderer.extractSpec(badEd, key) == null,
                    "#906 forbidden ENTITY_DATA rejected");

                // extractArgumentFor returns null when level or dispatcher is null or guard is active.
                Mc264EntityItemRenderer.Renderer renderer =
                    new Mc264EntityItemRenderer.Renderer(Mc264EntityItemRenderer.Config.defaults());
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(override));
                check(renderer.extractArgumentFor(stack, null, null) == null,
                    "#906 extractArgumentFor returns null when level is null");

                // 6. LivingEntityRenderState faces +Z (bodyRot == 0) and clears hurt/death/fire/invis.
                LivingEntityRenderState lrs = new LivingEntityRenderState();
                lrs.scale = 2.0f;
                lrs.boundingBoxWidth = 1.2f;
                lrs.boundingBoxHeight = 3.6f;
                lrs.eyeHeight = 3.2f;
                lrs.bodyRot = 90.0f;
                lrs.yRot = 25.0f;
                lrs.xRot = -15.0f;
                lrs.deathTime = 12.0f;
                lrs.hasRedOverlay = true;
                lrs.isInvisible = true;
                lrs.isInvisibleToPlayer = true;
                lrs.displayFireAnimation = true;
                Mc264EntityItemRenderer.prepareItemEntityState(lrs, 0x00C0_0080, 0);
                checkNear(lrs.scale, 1.0f, 1e-6f, "#906 living scale normalized");
                checkNear(lrs.boundingBoxHeight, 1.8f, 1e-6f, "#906 living bbH normalized");
                checkNear(lrs.bodyRot, 0.0f, 1e-6f, "#906 living bodyRot=0 faces +Z");
                checkNear(lrs.yRot, 0.0f, 1e-6f, "#906 living yRot=0");
                checkNear(lrs.xRot, 0.0f, 1e-6f, "#906 living xRot=0");
                checkNear(lrs.deathTime, 0.0f, 1e-6f, "#906 living deathTime=0");
                check(!lrs.hasRedOverlay && !lrs.isInvisible && !lrs.isInvisibleToPlayer
                    && !lrs.displayFireAnimation && lrs.lightCoords == 0x00C0_0080,
                    "#906 living overlay/invis/fire/light");

                // Ensure EntityType import is referenced cleanly via TypedEntityData check.
                TypedEntityData<EntityType<?>> ted = TypedEntityData.of(EntityTypes.COW, new CompoundTag());
                check(new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "")
                    .equals(Mc264EntityItemRenderer.readTypedEntityData(ted)), "#906 empty TypedEntityData");
            } finally {
                Mc264EntityItemRenderer.reset();
            }
        }
    }
}
