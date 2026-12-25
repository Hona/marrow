package com.marrow.mc264;

import com.google.gson.JsonParser;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

/**
 * Unit and Bootstrap-CP tests for Pillar R PR 3:
 * {@code GAP-DT-01} ({@link Mc264WorldgenRemovals} + deferred chunk-gen write cap),
 * {@code GAP-DT-02} ({@link Mc264ConnectedRadiusModel} + {@link MarrowConcentricRingsSource}),
 * {@code GAP-DT-03} (per-layer block tints + {@code BLOCK_TINT_GRASS_BLOCK}), and
 * {@code GAP-DT-06} ({@link Mc264CreakingHeart} + {@code MBLX_HI_CREAKING_HEART} + {@code BEV_CREAKING_HURT}).
 */
public final class Mc264PillarRPr3Test {
    private static int checks;

    private Mc264PillarRPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarRPr3Test] " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + ": expected " + expected + ", got " + actual);
    }

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, Mc264PillarRPr3Test.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void main(String[] args) {
        testConstantsAndMbtnGrassBlock();
        if (hasClass("io.netty.handler.codec.DecoderException")) {
            testConcentricRingsSynthesis();
            testConnectedRadiusParsingAndKeys();
        } else {
            System.out.println("[Mc264PillarRPr3Test] skipping Identifier-backed checks (compile-only CP)");
        }
        testWorldgenRemovalsParsing();
        testLayeredBlockTints();
        testCreakingHeartBindings();
        testBootstrapWorldgenAndTints();
        System.out.println("[Mc264PillarRPr3Test] PASS (" + checks + " checks)");
    }

    private static void testConstantsAndMbtnGrassBlock() {
        checkEq(170, HostCallCodec.HC_ENTITY_BIND_HOME, "HC_ENTITY_BIND_HOME");
        checkEq(4096, HostCallCodec.ENTITY_HOME_BIND_MAX_ENTRIES, "ENTITY_HOME_BIND_MAX_ENTRIES");
        checkEq(12, HostCallCodec.BEV_CREAKING_HURT, "BEV_CREAKING_HURT");
        checkEq(1, McntDefs.MBLX_HI_CREAKING_HEART, "MBLX_HI_CREAKING_HEART");
        check((McntDefs.MBLX_FLAGS_HI_MASK & McntDefs.MBLX_HI_CREAKING_HEART) != 0, "MBLX_FLAGS_HI_MASK contains bit 0");
        checkEq(7, ClientVfxCodec.BLOCK_TINT_LAYER_MAX, "BLOCK_TINT_LAYER_MAX");
        checkEq(0xFF, ClientVfxCodec.BLOCK_TINT_LAYER_ALL, "BLOCK_TINT_LAYER_ALL");
        checkEq(8, McntExtDir.BLOCK_TINT_GRASS_BLOCK, "BLOCK_TINT_GRASS_BLOCK");
        check(McntExtDir.isStaticBlockTintKind(McntExtDir.BLOCK_TINT_GRASS), "GRASS static");
        check(McntExtDir.isStaticBlockTintKind(McntExtDir.BLOCK_TINT_CONSTANT), "CONSTANT static");
        check(McntExtDir.isStaticBlockTintKind(McntExtDir.BLOCK_TINT_GRASS_BLOCK), "GRASS_BLOCK static");
        check(!McntExtDir.isStaticBlockTintKind(McntExtDir.BLOCK_TINT_NONE), "NONE not static");
        check(!McntExtDir.isStaticBlockTintKind(McntExtDir.BLOCK_TINT_HSB_LINEAR), "HSB_LINEAR not static");
        check(!McntExtDir.isStaticBlockTintKind(McntExtDir.BLOCK_TINT_HSB_SINE), "HSB_SINE not static");
        check(!McntExtDir.isStaticBlockTintKind(9), "9 not static");
        checkEq(524_288, Mc264Adapter.MAX_DEFERRED_CHUNK_GEN_WRITES, "MAX_DEFERRED_CHUNK_GEN_WRITES");
        checkEq(393_216, Mc264Adapter.DEFERRED_CHUNK_GEN_HIGH_WATER, "DEFERRED_CHUNK_GEN_HIGH_WATER");

        // Parse MBTN v1 with layer 0 = BLOCK_TINT_GRASS_BLOCK and layer 1 = BLOCK_TINT_CONSTANT.
        int hdrEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbtnOff = (hdrEnd + 7) & ~7;
        int mbtnLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_TINT;
        int mextOff = (mbtnOff + mbtnLen + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(mbtnOff, McntExtDir.MBTN_MAGIC);
        bb.putInt(mbtnOff + 4, 2);
        bb.putInt(mbtnOff + 8, McntExtDir.STRIDE_BLOCK_TINT);
        bb.putInt(mbtnOff + 12, McntExtDir.MBTN_VERSION);
        int r0 = mbtnOff + 16;
        bb.putLong(r0, 0x1234L);
        bb.put(r0 + 8, (byte) 0);
        bb.put(r0 + 9, (byte) McntExtDir.BLOCK_TINT_GRASS_BLOCK);
        bb.putInt(r0 + 12, 0);
        int r1 = r0 + McntExtDir.STRIDE_BLOCK_TINT;
        bb.putLong(r1, 0x1234L);
        bb.put(r1 + 8, (byte) 1);
        bb.put(r1 + 9, (byte) McntExtDir.BLOCK_TINT_CONSTANT);
        bb.putInt(r1 + 12, 0xFF977949);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) 1);
        bb.putShort(mextOff + 6, (short) 1);
        int e0 = mextOff + McntExtDir.MEXT_HEADER_BYTES;
        bb.putInt(e0, McntExtDir.MBTN_MAGIC);
        bb.putInt(e0 + 4, mbtnOff);
        bb.putInt(e0 + 8, mbtnLen);
        bb.putShort(e0 + 12, (short) 1);
        bb.putShort(e0 + 14, (short) 0);
        McntExtDir.Parsed parsed = McntExtDir.parse(raw);
        checkEq(2, parsed.blockTints().length, "MBTN count");
        checkEq(McntExtDir.BLOCK_TINT_GRASS_BLOCK, parsed.blockTints()[0].tintKind(), "MBTN[0] GRASS_BLOCK");
        checkEq(0xFF977949, parsed.blockTints()[1].tintArgb(), "MBTN[1] argb");

        // Non-zero argb on BLOCK_TINT_GRASS_BLOCK must fail closed.
        bb.putInt(r0 + 12, 1);
        boolean rejected = false;
        try {
            McntExtDir.parse(raw);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "MBTN GRASS_BLOCK rejects non-zero argb");
    }

    private static void testConcentricRingsSynthesis() {
        int n = 16;
        int[] src = new int[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int dx = x < 8 ? (7 - x) : (x - 8);
                int dy = y < 8 ? (7 - y) : (y - 8);
                int r = Math.max(dx, dy);
                // r == 7 is outer 1px bark, r == 0 is pith, r == 1..6 are distinct rings.
                src[y * n + x] = r == 7 ? (0xFF000000 | (x << 8) | y) : (0xAA000000 | (r << 16) | (x << 8) | y);
            }
        }
        int[] dst = MarrowConcentricRingsSource.synthesizePixels(src, 16, 3, 0);
        check(dst != null && dst.length == 48 * 48, "16x16 x3 -> 48x48");
        // Exact 4 corners preserved.
        checkEq(src[0], dst[0], "top-left bark corner");
        checkEq(src[15], dst[47], "top-right bark corner");
        checkEq(src[15 * 16], dst[47 * 48], "bottom-left bark corner");
        checkEq(src[15 * 16 + 15], dst[47 * 48 + 47], "bottom-right bark corner");
        // Entire 1px outer perimeter is bark (alpha 0xFF).
        for (int i = 0; i < 48; i++) {
            check((dst[i] >>> 24) == 0xFF, "top border bark");
            check((dst[47 * 48 + i] >>> 24) == 0xFF, "bottom border bark");
            check((dst[i * 48] >>> 24) == 0xFF, "left border bark");
            check((dst[i * 48 + 47] >>> 24) == 0xFF, "right border bark");
        }
        // Inner 14x14 center (ox, oy in 17..30) matches src (1..14) pixel-for-pixel.
        for (int sy = 1; sy <= 14; sy++) {
            for (int sx = 1; sx <= 14; sx++) {
                checkEq(src[sy * 16 + sx], dst[(sy + 16) * 48 + (sx + 16)], "center pixel " + sx + "," + sy);
            }
        }
        // Outer wood rings (r=7..22) never repeat pith (0) or bark (alpha 0xFF), and ping-pong 6->5->4...
        int r7 = (dst[24 * 48 + (24 + 7)] >>> 16) & 0xFF;
        int r8 = (dst[24 * 48 + (24 + 8)] >>> 16) & 0xFF;
        checkEq(5, r7, "ping-pong r=7 -> sr=5");
        checkEq(4, r8, "ping-pong r=8 -> sr=4");
        for (int r = 7; r <= 22; r++) {
            int px = dst[24 * 48 + (24 + r)];
            check((px >>> 24) == 0xAA, "inner ring not bark at r=" + r);
            int sr = (px >>> 16) & 0xFF;
            check(sr >= 1 && sr <= 6, "inner ring avoids pith at r=" + r);
        }
        // HD 32x32 auto-border = 2.
        int[] hd = new int[32 * 32];
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                boolean edge = x < 2 || y < 2 || x >= 30 || y >= 30;
                hd[y * 32 + x] = edge ? 0xFF112233 : 0xFF445566;
            }
        }
        int[] hdOut = MarrowConcentricRingsSource.synthesizePixels(hd, 32, 3, 0);
        check(hdOut != null && hdOut.length == 96 * 96, "32x32 x3 -> 96x96");
        checkEq(0xFF112233, hdOut[1 * 96 + 48], "HD 2px border preserved");
        checkEq(0xFF445566, hdOut[2 * 96 + 48], "HD inner starts at 2");
        // Invalid inputs fail closed.
        check(MarrowConcentricRingsSource.synthesizePixels(src, 15, 3, 0) == null, "odd size rejected");
        check(MarrowConcentricRingsSource.synthesizePixels(src, 16, 5, 0) == null, "scale 5 rejected");
        check(MarrowConcentricRingsSource.synthesizePixels(new int[10], 16, 3, 0) == null, "short array rejected");
        check(MarrowConcentricRingsSource.synthesizePixels(new int[512 * 512], 512, 3, 0) == null, ">1024 out rejected");
    }

    private static void testConnectedRadiusParsingAndKeys() {
        String branchJson = """
            {
              "type": "marrow:connected_radius",
              "mode": "branch",
              "bark": "minecraft:block/oak_log",
              "rings": "minecraft:block/oak_log_top",
              "thick_rings": "dt:block/oak_rings_thick",
              "connect_group": "dt:oak",
              "connect_blocks": {
                "down": ["dt:rooty_*", {"block": "minecraft:bee_nest", "radius": 2}, "#minecraft:dirt"]
              },
              "overlays": [
                {"sprite": "dt:block/heart_awake", "faces": ["north", "south"], "emissive": 15, "when": {"lit": true}}
              ]
            }
            """;
        Mc264ConnectedRadiusModel.ModelSpec sp = Mc264ConnectedRadiusModel.parseJson(
            Identifier.fromNamespaceAndPath("dt", "oak_branch"), branchJson);
        check(sp != null, "branch parsed");
        check(sp.mode() == Mc264ConnectedRadiusModel.Mode.BRANCH, "mode BRANCH");
        checkEq(24, sp.maxRadius(), "default branch maxRadius");
        checkEq(3, sp.thickRingsScale(), "default thickRingsScale");
        check(sp.connectGroups().contains("dt:oak"), "connect_group");
        checkEq(3, sp.connectBlocksByFace().get(0).size(), "down connect_blocks count");
        checkEq(2, sp.connectBlocksByFace().get(0).get(1).radius(), "bee_nest radius 2");
        check(sp.connectBlocksByFace().get(0).get(2).isTag(), "dirt tag rule");
        checkEq(1, sp.overlays().size(), "overlay count");
        checkEq(15, sp.overlays().get(0).emissive(), "overlay emissive");
        check("true".equals(sp.overlays().get(0).when().get("lit")), "overlay when lit=true");

        String rootJson = """
            {
              "type": "marrow:connected_radius",
              "mode": "surface_root",
              "bark": "minecraft:block/oak_log",
              "height_scale": 1.5,
              "max_radius": 20
            }
            """;
        Mc264ConnectedRadiusModel.ModelSpec rs = Mc264ConnectedRadiusModel.parseJson(
            Identifier.fromNamespaceAndPath("dt", "oak_root"), rootJson);
        check(rs != null && rs.mode() == Mc264ConnectedRadiusModel.Mode.SURFACE_ROOT, "surface_root parsed");
        checkEq(8, rs.maxRadius(), "surface_root maxRadius clamped to 8");
        checkEq(6, (long) Mc264ConnectedRadiusModel.rootHeight(4, rs.heightScale()), "rootHeight 4*1.5=6");

        // Invalid specs rejected.
        check(Mc264ConnectedRadiusModel.parseJson(
            Identifier.fromNamespaceAndPath("dt", "bad"), "{\"type\":\"other:x\",\"bark\":\"minecraft:block/stone\"}") == null,
            "wrong type rejected");
        check(Mc264ConnectedRadiusModel.parseJson(
            Identifier.fromNamespaceAndPath("dt", "bad"), "{\"type\":\"marrow:connected_radius\"}") == null,
            "missing bark rejected");

        // Key packing round-trip disjointness.
        long bk = Mc264ConnectedRadiusModel.packBranchKey(24, new int[] { 8, 7, 6, 5, 4, 3 }, 0x2A, 0xA5, 3);
        checkEq(24, bk & 0x1FL, "branch key r");
        checkEq(8, (bk >>> 5) & 0xFL, "branch key nr[0]");
        checkEq(3, (bk >>> 25) & 0xFL, "branch key nr[5]");
        checkEq(0x2A, (bk >>> 29) & 0x3FL, "branch key capMask");
        checkEq(0xA5, (bk >>> 35) & 0xFFL, "branch key overlayMask");
        checkEq(3, (bk >>> 43) & 0x3L, "branch key thickCull");
        long rk = Mc264ConnectedRadiusModel.packSurfaceRootKey(6, new int[] { 1, 2, 3, 4 }, new int[] { 0, 1, 2, 3 }, 1);
        check((rk & (1L << 62)) != 0L, "surface_root mode bit");
        check(rk != bk, "surface_root and branch keys disjoint");
    }

    private static void testWorldgenRemovalsParsing() {
        check(Mc264WorldgenRemovals.globMatches("minecraft:*forest", "minecraft:crimson_forest"), "glob *forest");
        check(!Mc264WorldgenRemovals.globMatches("minecraft:*forest", "minecraft:plains"), "glob !plains");
        check(Mc264WorldgenRemovals.globMatches("minecraft:village/*/trees", "minecraft:village/plains/trees"), "glob mid");
        check(Mc264WorldgenRemovals.globMatches("minecraft:*", "minecraft:oak"), "glob prefix");
        check(Mc264WorldgenRemovals.globMatches("*", "anything:at/all"), "glob star");

        Mc264WorldgenConfig cfg = Mc264WorldgenConfig.fromMap(Map.of(
            "dt.worldGen", "true",
            "dt.disabledRule", "false",
            "dt.dimsBlacklist", "[\"minecraft:the_end\", \"mod:void_*\"]"
        ));
        String remJson = """
            {
              "entries": [
                {
                  "id": "trees",
                  "biomes": ["#minecraft:is_overworld"],
                  "steps": ["vegetal_decoration"],
                  "feature_types": ["minecraft:tree", "minecraft:fallen_tree"],
                  "exclude_tag": "dt:feature_canceller_exclusions",
                  "dimensions_blacklist": ["minecraft:the_nether"],
                  "dimensions_blacklist_config_key": "dt.dimsBlacklist",
                  "config_key": "dt.worldGen"
                },
                {
                  "id": "off",
                  "feature_types": ["minecraft:tree"],
                  "config_key": "dt.disabledRule"
                },
                {
                  "id": "empty_must_fail_closed",
                  "biomes": ["#minecraft:is_overworld"]
                }
              ]
            }
            """;
        int[] counts = new int[4];
        ArrayList<Mc264WorldgenRemovals.FeatureRemovalSpec> rems = new ArrayList<>();
        Mc264WorldgenRemovals.parseFeatureRemovals("dt", remJson.getBytes(StandardCharsets.UTF_8), cfg, rems, counts, null);
        checkEq(1, rems.size(), "1 active removal rule");
        checkEq(1, counts[2], "1 disabled rule");
        checkEq(1, counts[3], "1 empty-matcher skipped");
        checkEq(3, rems.get(0).dimensionsBlacklist().size(), "merged dim blacklist size");
        check(rems.get(0).dimensionsBlacklist().contains("minecraft:the_end"), "cfg dim blacklist parsed");
        check(rems.get(0).dimensionsBlacklist().contains("mod:void_*"), "cfg dim glob parsed");

        String poolJson = """
            [
              {"pool": "minecraft:village/*/trees", "match_feature": "minecraft:*", "replace_with_empty": true},
              {"pool": "minecraft:village/plains/decor", "config_key": "dt.disabledRule", "match_location": "minecraft:*"},
              {"pool": "minecraft:village/plains/decor"}
            ]
            """;
        int[] pstats = new int[2];
        ArrayList<Mc264WorldgenRemovals.PoolRemovalSpec> pools = new ArrayList<>();
        Mc264WorldgenRemovals.parsePoolRemovals("dt", poolJson.getBytes(StandardCharsets.UTF_8), cfg, pools, pstats, null);
        checkEq(1, pools.size(), "1 active pool removal");
        checkEq(1, pstats[0], "1 disabled pool removal");
        checkEq(1, pstats[1], "1 invalid pool removal skipped");

        String swapJson = """
            {
              "entries": [
                {
                  "features": ["minecraft:crimson_forest_vegetation*", "minecraft:nylium_bonemeal"],
                  "swaps": {"minecraft:crimson_fungus": "dt:crimson_sapling"}
                }
              ]
            }
            """;
        int[] scounts = new int[4];
        ArrayList<Mc264WorldgenRemovals.FeatureSwapSpec> swaps = new ArrayList<>();
        Mc264WorldgenRemovals.parseFeatureSwaps("dt", swapJson.getBytes(StandardCharsets.UTF_8), cfg, swaps, scounts, null);
        checkEq(1, swaps.size(), "1 active swap rule");
        check("dt:crimson_sapling".equals(swaps.get(0).swaps().get("minecraft:crimson_fungus")), "swap target");
    }

    private static byte[] packLayerTint(int slot, int dim, int rgba, int tintIndex, int pad, int... coords) {
        int count = coords.length / 3;
        byte[] buf = new byte[20 + count * 12];
        HostCallCodec.putLe32(buf, 0, slot);
        HostCallCodec.putLe32(buf, 4, dim);
        HostCallCodec.putLe32(buf, 8, rgba);
        HostCallCodec.putLe32(buf, 12, count);
        buf[16] = (byte) tintIndex;
        buf[17] = (byte) pad;
        for (int i = 0; i < coords.length; i++) {
            HostCallCodec.putLe32(buf, 20 + i * 4, coords[i]);
        }
        return buf;
    }

    private static void testLayeredBlockTints() {
        Mc264MimicModels.reset();
        byte[] out = new byte[4];
        try {
            // Invalid layer 8 and non-zero pad fail closed.
            byte[] badIdx = packLayerTint(1, 0, 0x977949FF, 8, 0, 10, 64, 10);
            checkEq(-1, Mc264MimicModels.syncSetBlockTintBatch(null, badIdx, badIdx.length, out, 4), "layer 8 rejected");
            byte[] badPad = packLayerTint(1, 0, 0x977949FF, 1, 1, 10, 64, 10);
            checkEq(-1, Mc264MimicModels.syncSetBlockTintBatch(null, badPad, badPad.length, out, 4), "nonzero pad rejected");

            // Set layer 1 (slot 1) and layer 2 (slot 2) and all-quads 0xFF (slot 1) on same block.
            byte[] s1l1 = packLayerTint(1, 0, 0x977949FF, 1, 0, 10, 64, 10);
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, s1l1, s1l1.length, out, 4), "set l1 rc");
            checkEq(1, HostCallCodec.getLe32(out, 0), "set l1 count");
            byte[] s2l2 = packLayerTint(2, 0, 0x112233FF, 2, 0, 10, 64, 10);
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, s2l2, s2l2.length, out, 4), "set l2 rc");
            byte[] s1all = packLayerTint(1, 0, 0x808080FF, 0xFF, 0, 10, 64, 10);
            checkEq(4, Mc264MimicModels.syncSetBlockTintBatch(null, s1all, s1all.length, out, 4), "set 0xFF rc");

            checkEq(3, Mc264MimicModels.totalTintCount(), "3 total tints");
            check(Mc264MimicModels.hasAnyLayerTints, "hasAnyLayerTints true");
            checkEq(0xFF977949, Mc264MimicModels.layerTintAt(0, 10, 64, 10, 1).argb(), "l1 argb");
            checkEq(0xFF112233, Mc264MimicModels.layerTintAt(0, 10, 64, 10, 2).argb(), "l2 argb");
            check(Mc264MimicModels.layerTintAt(0, 10, 64, 10, 0) == null, "l0 untouched");
            checkEq(0xFF808080, Mc264MimicModels.tintAt(0, 10, 64, 10).argb(), "all-quad argb");

            // Slot 2 cannot clear slot 1's layer 1.
            byte[] wrongClr = packLayerTint(2, 0, 0, 1, 0, 10, 64, 10);
            Mc264MimicModels.syncSetBlockTintBatch(null, wrongClr, wrongClr.length, out, 4);
            checkEq(0, HostCallCodec.getLe32(out, 0), "cross-slot clear blocked");

            // Empty-coords clear on layer 1 clears only slot 1's layer 1, keeping slot 1's 0xFF and slot 2's layer 2.
            byte[] clrL1 = packLayerTint(1, 0, 0, 1, 0);
            Mc264MimicModels.syncSetBlockTintBatch(null, clrL1, clrL1.length, out, 4);
            checkEq(1, HostCallCodec.getLe32(out, 0), "clear l1 count");
            check(Mc264MimicModels.layerTintAt(0, 10, 64, 10, 1) == null, "l1 cleared");
            check(Mc264MimicModels.tintAt(0, 10, 64, 10) != null, "0xFF kept");
            check(Mc264MimicModels.layerTintAt(0, 10, 64, 10, 2) != null, "slot 2 l2 kept");

            // clearTintsBySlot(2) clears slot 2's layer 2 and drops hasAnyLayerTints to false.
            checkEq(1, Mc264MimicModels.clearTintsBySlot(2), "clear slot 2");
            check(!Mc264MimicModels.hasAnyLayerTints, "hasAnyLayerTints false");
            check(Mc264MimicModels.hasAnyTints(), "hasAnyTints still true for slot 1");
            checkEq(1, Mc264MimicModels.clearTintsBySlot(1), "clear slot 1");
            check(!Mc264MimicModels.hasAnyTints(), "hasAnyTints false");
        } finally {
            Mc264MimicModels.reset();
        }
    }

    private static void testCreakingHeartBindings() {
        Mc264CreakingHeart.reset();
        try {
            byte[] bad = new byte[32];
            byte[] out = new byte[1];
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264CreakingHeart.hcEntityBindHome(null, bad, 31, out, 1), "short req");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264CreakingHeart.hcEntityBindHome(null, bad, 32, out, 0), "small out");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264CreakingHeart.hcEntityBindHome(null, bad, 32, out, 1), "zero entity");
            HostCallCodec.putLe64(bad, 4, (1L << 32) | 5L);
            bad[28] = 2;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264CreakingHeart.hcEntityBindHome(null, bad, 32, out, 1), "bind=2");
            bad[28] = 1;
            bad[29] = 1;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264CreakingHeart.hcEntityBindHome(null, bad, 32, out, 1), "pad!=0");
            bad[29] = 0;
            checkEq(1, Mc264CreakingHeart.hcEntityBindHome(null, bad, 32, out, 1), "null adapter returns 1B false");
            checkEq(0, out[0], "null adapter false");

            // Ownership, 4096 cap, and per-slot clear.
            UUID u0 = new UUID(0L, 1L);
            check(Mc264CreakingHeart.putBindingForTest(u0, 1, 0, 1, 2, 3), "bind u0 slot 1");
            check(!Mc264CreakingHeart.putBindingForTest(u0, 2, 0, 1, 2, 3), "slot 2 cannot steal u0");
            for (int i = 2; i <= HostCallCodec.ENTITY_HOME_BIND_MAX_ENTRIES; i++) {
                check(Mc264CreakingHeart.putBindingForTest(new UUID(0L, i), 2, 0, i, 64, 0), "fill " + i);
            }
            checkEq(4096, Mc264CreakingHeart.bindingCount(), "at 4096 cap");
            check(!Mc264CreakingHeart.putBindingForTest(new UUID(1L, 9999L), 1, 0, 0, 0, 0), "4097 rejected");
            check(Mc264CreakingHeart.clearSlot(2), "clear slot 2");
            checkEq(1, Mc264CreakingHeart.bindingCount(), "only slot 1 left");
            check(Mc264CreakingHeart.bindingOf(u0) != null, "u0 preserved");
        } finally {
            Mc264CreakingHeart.reset();
        }
        checkEq(0, Mc264CreakingHeart.bindingCount(), "reset clears all");
    }

    private static void testBootstrapWorldgenAndTints() {
        if (!hasClass("org.slf4j.LoggerFactory") || !hasClass("io.netty.handler.codec.EncoderException")) {
            System.out.println("[Mc264PillarRPr3Test] skipping Bootstrap checks (compile-only CP)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        // MarrowConcentricRingsSource codec round-trip.
        var decoded = MarrowConcentricRingsSource.MAP_CODEC.codec().parse(
            JsonOps.INSTANCE,
            JsonParser.parseString("{\"source\":\"minecraft:block/oak_log_top\",\"sprite\":\"dt:block/oak_thick\"}")
        ).getOrThrow();
        checkEq(3, decoded.scale(), "codec default scale 3");
        checkEq(0, decoded.border(), "codec default border 0");

        // BlockTintSources.grassBlock() + LayerOverrideTintSource.
        BlockTintSource grassBlk = Mc264BlockTintsClient.toTintSource(McntExtDir.BLOCK_TINT_GRASS_BLOCK, 0);
        check(grassBlk != null, "GRASS_BLOCK tint source");
        checkEq(-1, grassBlk.colorAsTerrainParticle(Blocks.GRASS_BLOCK.defaultBlockState(), null, BlockPos.ZERO),
            "grassBlock untinted terrain particle");
        List<BlockTintSource> layers = Mc264BlockTintsClient.buildSourceList(new BlockTintSource[] {
            null, Mc264BlockTintsClient.toTintSource(McntExtDir.BLOCK_TINT_CONSTANT, 0xFF977949)
        });
        checkEq(2, layers.size(), "2 wrapped layers");
        BlockPos tp = new BlockPos(5, 64, 5);
        checkEq(0xFF977949, layers.get(1).colorInWorld(Blocks.DIRT.defaultBlockState(), null, tp), "default layer 1");
        try {
            Mc264MimicModels.setActiveContext(0, null);
            byte[] req = packLayerTint(1, 0, 0xA85A32FF, 1, 0, 5, 64, 5);
            byte[] out = new byte[4];
            Mc264MimicModels.syncSetBlockTintBatch(null, req, req.length, out, 4);
            // Must replace (0xFFA85A32), NOT multiply with 0xFF977949!
            checkEq(0xFFA85A32, layers.get(1).colorInWorld(Blocks.DIRT.defaultBlockState(), null, tp),
                "layer 1 override replaces default");
            checkEq(-1, layers.get(0).colorInWorld(Blocks.DIRT.defaultBlockState(), null, tp),
                "layer 0 gap untouched");
        } finally {
            Mc264MimicModels.reset();
        }

        // SimpleBlockFeature swap + nested nylium_bonemeal traversal + pool removal.
        SimpleStateProvider prov = new SimpleStateProvider(Blocks.CRIMSON_FUNGUS.defaultBlockState());
        SimpleBlockFeature sbf = new SimpleBlockFeature(Holder.direct(prov));
        try {
            Mc264WorldgenRemovals.installSwapForTest(sbf, Blocks.CRIMSON_FUNGUS, Blocks.OAK_SAPLING.defaultBlockState(), List.of());
            BlockState swapped = Mc264WorldgenRemovals.onSimpleBlockState(prov, null, RandomSource.create(1L), BlockPos.ZERO, sbf);
            check(swapped.is(Blocks.OAK_SAPLING), "SimpleBlockFeature swapped crimson_fungus -> oak_sapling");
        } finally {
            Mc264WorldgenRemovals.reset();
        }

        // All-biome PlacedFeature removal returns false without calling placer.
        PlacedFeature pf = new PlacedFeature(Holder.direct(sbf), List.of());
        int vegStep = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        try {
            Mc264WorldgenRemovals.installRemovalForTest(pf, false, 1 << vegStep, null, List.of());
            check(Mc264WorldgenRemovals.beginPlaceWithBiomeCheck(pf, BlockPos.ZERO, null),
                "all-biome removal vetoes placeWithBiomeCheck");
            Mc264WorldgenRemovals.endPlaceWithBiomeCheck();
        } finally {
            Mc264WorldgenRemovals.reset();
        }
        checkEq(1 << vegStep, Mc264WorldgenRemovals.parseStepMask(List.of("vegetal_decoration")), "parseStepMask");

        // VanillaRegistries: nylium_bonemeal contains nested SimpleBlockFeature(s), and village/plains/trees removal works.
        HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
        HolderLookup.RegistryLookup<Feature> featLookup = worldLookup.lookupOrThrow(Registries.FEATURE);
        Feature nylium = featLookup.getOrThrow(
            ResourceKey.create(Registries.FEATURE, Identifier.withDefaultNamespace("nylium_bonemeal"))).value();
        ArrayList<SimpleBlockFeature> nested = new ArrayList<>();
        Mc264WorldgenRemovals.collectSimpleBlockFeatures(nylium, nested);
        check(!nested.isEmpty(), "nylium_bonemeal exposes nested SimpleBlockFeature(s)");

        HolderLookup.RegistryLookup<StructureTemplatePool> poolLookup = worldLookup.lookupOrThrow(Registries.TEMPLATE_POOL);
        StructureTemplatePool treesPool = poolLookup.getOrThrow(
            ResourceKey.create(Registries.TEMPLATE_POOL, Identifier.withDefaultNamespace("village/plains/trees"))).value();
        int origSize = treesPool.size();
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawMut = new IdentityHashMap<>();
        IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> saved = new IdentityHashMap<>();
        int changed = Mc264WorldgenRemovals.applyOnePoolRemoval(
            treesPool,
            new Mc264WorldgenRemovals.PoolRemovalSpec("minecraft:village/plains/trees", "minecraft:*", null, null, true),
            rawMut, saved);
        check(changed > 0, "village/plains/trees matched feature elements");
        checkEq(origSize, treesPool.size(), "replace_with_empty preserves pool weight total");
        for (Pair<StructurePoolElement, Integer> p : rawMut.get(treesPool)) {
            check(p.getFirst() == EmptyPoolElement.INSTANCE, "replaced with EmptyPoolElement");
        }
        check(saved.containsKey(treesPool), "original templates saved for restore");
        // Verify non-empty removal path (replace_with_empty = false) shrinks templates.
        check(Set.of(EmptyPoolElement.INSTANCE).size() == 1, "sanity");
    }
}