package com.marrow.mc264;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.LayeredModelCodec.ArmorLayerSpec;
import com.marrow.hostcore.LayeredModelCodec.CtmMode;
import com.marrow.hostcore.LayeredModelCodec.CtmNaming;
import com.marrow.hostcore.LayeredModelCodec.ItemLayerSpec;
import com.marrow.hostcore.Mc264Hooks;
import com.mojang.serialization.JsonOps;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Vector3f;

/**
 * Unit checks for Pillar Q PR 1 (zero-ABI {@code marrow:layered_item}, {@code marrow:armor_layers},
 * and {@code marrow:connected}).
 */
public final class Mc264PillarQPr1Test {
    private static int checks;

    private Mc264PillarQPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarQPr1Test] FAIL: " + msg);
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("com.mojang.util.UndashedUuid");
            return true;
        } catch (ClassNotFoundException | NoClassDefFoundError ex) {
            return false;
        }
    }

    public static void main(String[] args) {
        testArgbParsing();
        testItemLayerParsingPure();
        testArmorLayerParsingPure();
        testCtmMasksAnd47Bijection();
        testHookRegistration();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testItemLayerSelectionAndReload();
            testItemModelJsonCodecAndMcp1();
            testSideSpanExtrusion();
            testArmorLayersRuntime();
            testCtmJsonAndUvAxes();
        }
        System.out.println("[Mc264PillarQPr1Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }

    private static void testArgbParsing() {
        check(LayeredModelCodec.parseArgb("#112233", 0) == 0xFF11_2233, "#RRGGBB");
        check(LayeredModelCodec.parseArgb("#80112233", 0) == 0x8011_2233, "#AARRGGBB");
        check(LayeredModelCodec.parseArgb("0xabcdef", 0) == 0xFFAB_CDEF, "0xRRGGBB");
        check(LayeredModelCodec.parseArgb("0x40abcdef", 0) == 0x40AB_CDEF, "0xAARRGGBB");
        check(LayeredModelCodec.parseArgb("-1", 0) == 0xFFFF_FFFF, "signed -1");
        check(LayeredModelCodec.parseArgb("4294967295", 0) == 0xFFFF_FFFF, "unsigned u32 max");
        check(LayeredModelCodec.parseArgb("not_a_color", 42) == 42, "invalid fallback");
        check(LayeredModelCodec.parseArgb("#12345", 42) == 42, "bad hex len");
        check(LayeredModelCodec.multiplyArgb(0xFFFF_FFFF, 0xFF20_4080) == 0xFF20_4080, "mul white");
        check(LayeredModelCodec.multiplyArgb(0xFFFF_0000, 0xFF00_FF00) == 0xFF00_0000, "mul disjoint");
        check(LayeredModelCodec.multiplyArgb(0x80FF_FFFF, 0xFFFF_FFFF) == 0x80FF_FFFF, "mul alpha");
    }

    private static void testItemLayerParsingPure() {
        String text = "# comment\n"
            + "demo:item/handle\n"
            + "demo:item/head,#ff2376dd,0,0,0,0;"
            + "demo:item/glow,#80ffaa00,99,-1.5,2.25,48\n"
            + "demo:item/../evil,#ffffff\n"
            + "INVALID:item/x\n"
            + "demo:item/clamped,-1,-5,100,-99,0xffff\n";
        List<ItemLayerSpec> list = LayeredModelCodec.parseItemLayers(text);
        check(list.size() == 4, "parsed 4 valid item layers, got " + list.size());
        check(list.get(0).argbTint() == -1 && list.get(0).luminosity() == 0, "defaults");
        check(list.get(1).argbTint() == 0xFF23_76DD && !list.get(1).isTranslucent(), "opaque tint");
        check(list.get(2).isTranslucent() && list.get(2).luminosity() == 15, "alpha translucent + lum clamp");
        check(list.get(2).offsetX() == -1.5f && list.get(2).offsetY() == 2.25f, "offsets");
        check(list.get(2).flags() == (LayeredModelCodec.ITEM_FLAG_UNSHADED | LayeredModelCodec.ITEM_FLAG_SKIP_MISSING), "flags");
        check(list.get(3).luminosity() == 0 && list.get(3).offsetX() == 32.0f && list.get(3).offsetY() == -32.0f, "clamped");
        check(list.get(3).flags() == LayeredModelCodec.ITEM_FLAGS_MASK, "flags masked");

        // Cap at 32.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("demo:item/l").append(i).append('\n');
        check(LayeredModelCodec.parseItemLayers(sb.toString()).size() == LayeredModelCodec.MAX_ITEM_LAYERS, "cap 32");

        // Oversized payload rejected.
        byte[] huge = new byte[LayeredModelCodec.MAX_PAYLOAD_BYTES + 1];
        check(LayeredModelCodec.parseItemLayers(huge, 0, huge.length).isEmpty(), "oversized rejected");

    }

    private static void testItemLayerSelectionAndReload() {
        // Large vs small selection.
        ItemLayerSpec sOnly = new ItemLayerSpec("demo:item/s", -1, 0, 0, 0, LayeredModelCodec.ITEM_FLAG_SMALL_ONLY);
        ItemLayerSpec lOnly = new ItemLayerSpec("demo:item/l", -1, 0, 0, 0, LayeredModelCodec.ITEM_FLAG_LARGE_ONLY);
        ItemLayerSpec both = new ItemLayerSpec("demo:item/b", -1, 0, 0, 0, 0);
        ItemLayerSpec defS = new ItemLayerSpec("demo:item/ds", -1, 0, 0, 0, 0);
        ItemLayerSpec defL = new ItemLayerSpec("demo:item/dl", -1, 0, 0, 0, 0);

        var guiSel = Mc264LayeredItemModel.selectLayers(false, true, List.of(sOnly, lOnly, both), false, List.of(), List.of(defS), List.of(defL));
        check(!guiSel.useLarge() && guiSel.layers().equals(List.of(sOnly, both)), "gui filters LARGE_ONLY");

        var handSel = Mc264LayeredItemModel.selectLayers(true, true, List.of(sOnly, lOnly, both), false, List.of(), List.of(defS), List.of(defL));
        check(handSel.useLarge() && handSel.layers().equals(List.of(lOnly, both)), "hand filters SMALL_ONLY when LARGE_ONLY present");

        var handExplicit = Mc264LayeredItemModel.selectLayers(true, true, List.of(both), true, List.of(defL), List.of(defS), List.of());
        check(handExplicit.useLarge() && handExplicit.layers().equals(List.of(defL)), "explicit large_key wins");

        var handSmallOnly = Mc264LayeredItemModel.selectLayers(true, true, List.of(both), false, List.of(), List.of(defS), List.of(defL));
        check(!handSmallOnly.useLarge() && handSmallOnly.layers().equals(List.of(both)), "stack small without large stays small");

        var defHand = Mc264LayeredItemModel.selectLayers(true, false, List.of(), false, List.of(), List.of(defS), List.of(defL));
        check(defHand.useLarge() && defHand.layers().equals(List.of(defL)), "default large in hand");

        check(!Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.GUI), "GUI not large");
        check(!Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.GROUND), "GROUND not large");
        check(!Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.FIXED), "FIXED not large");
        check(Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.FIRST_PERSON_RIGHT_HAND), "1P right large");
        check(Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND), "3P right large");

        int g0 = Mc264LayeredItemModel.reloadGeneration();
        Mc264LayeredItemModel.onModelsReloaded();
        check(Mc264LayeredItemModel.reloadGeneration() == g0 + 1 && Mc264LayeredItemModel.bakedCacheSize() == 0, "reload bumps gen");
    }

    private static void testItemModelJsonCodecAndMcp1() {
        String json = """
            {
              "base": "minecraft:item/handheld",
              "large_scale": 2.0,
              "large_offset": [-1.0, 1.0],
              "default_layers": [
                { "sprite": "demo:item/handle", "tint": "#8B5A2B" },
                { "sprite": "demo:item/head", "tint": -1, "luminosity": 12, "offset_x": 0.5, "flags": 16 }
              ]
            }
            """;
        var res = Mc264LayeredItemModel.Unbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json));
        check(res.result().isPresent(), "Unbaked MAP_CODEC parses: " + res.error());
        var u = res.result().get();
        check(u.base().equals(Identifier.withDefaultNamespace("item/handheld")), "base");
        check(u.largeScale() == 2.0f && u.largeOffset().size() == 2, "large scale/offset");
        check(u.defaultLayers().size() == 2 && u.defaultLayers().get(0).tint() == 0xFF8B_5A2B, "hex tint in JSON");
        check(u.defaultLayers().get(1).luminosity() == 12 && u.defaultLayers().get(1).offsetX() == 0.5f, "lum/offset");

        var bad = Mc264LayeredItemModel.ARGB_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"not-hex\""));
        check(bad.error().isPresent(), "invalid ARGB string rejected by codec");

        // Direct string and canonical MCP1 lookup.
        CompoundTag direct = new CompoundTag();
        direct.putString(LayeredModelCodec.KEY_ITEM_LAYERS, "demo:item/a\n");
        check("demo:item/a\n".equals(Mc264LayeredItemModel.readCustomDataString(
            direct, LayeredModelCodec.KEY_ITEM_LAYERS, LayeredModelCodec.HASH_ITEM_LAYERS)), "direct NBT read");

        byte[] payload = "demo:item/mcp1,#ff00ff00,15\n".getBytes(StandardCharsets.UTF_8);
        byte[] mcp1 = ComponentInternBridge.encodePatchChecked(List.of(
            ComponentInternBridge.ComponentEntry.present(LayeredModelCodec.KEY_ITEM_LAYERS, payload)
        ));
        CompoundTag wrapped = new CompoundTag();
        wrapped.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, mcp1);
        String got = Mc264LayeredItemModel.readCustomDataString(
            wrapped, LayeredModelCodec.KEY_ITEM_LAYERS, LayeredModelCodec.HASH_ITEM_LAYERS);
        check("demo:item/mcp1,#ff00ff00,15\n".equals(got), "canonical MCP1 read");
    }

    private static void testSideSpanExtrusion() {
        // 2x2 solid square inside a 4x4 sprite at (1..2, 1..2) -> exactly 4 merged spans (1 per side).
        BitSet sq = new BitSet(16);
        sq.set(1 * 4 + 1);
        sq.set(1 * 4 + 2);
        sq.set(2 * 4 + 1);
        sq.set(2 * 4 + 2);
        var spans = Mc264LayeredItemModel.computeSideSpans(sq, 4, 4);
        check(spans.size() == 4, "2x2 square produces 4 merged spans, got " + spans.size());
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.UP, 1, 1, 2, 1)), "UP span");
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.DOWN, 1, 2, 2, 2)), "DOWN span");
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.LEFT, 1, 1, 1, 2)), "LEFT span");
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.RIGHT, 2, 1, 2, 2)), "RIGHT span");

        // 3x3 ring with 1x1 hole in center -> 4 outer + 4 inner = 8 spans.
        BitSet ring = new BitSet(9);
        ring.set(0, 9);
        ring.clear(4);
        check(Mc264LayeredItemModel.computeSideSpans(ring, 3, 3).size() == 8, "3x3 hollow ring produces 8 spans");
        check(Mc264LayeredItemModel.computeSideSpans(new BitSet(16), 4, 4).isEmpty(), "empty sprite has 0 spans");
    }

    private static final String SAMPLE_ARMOR_RAW = "humanoid,demo:plate_maille,#ffaaaaaa\n"
        + "humanoid,demo:textures/models/armor/custom.png,#ff33cc99,12,2\n"
        + "humanoid_leggings,demo:legs_overlay,-1,0,4\n"
        + "wings,-\n"
        + "bad_no_tex\n";

    private static void testArmorLayerParsingPure() {
        List<ArmorLayerSpec> specs = LayeredModelCodec.parseArmorLayers(SAMPLE_ARMOR_RAW);
        check(specs.size() == 4, "parsed 4 armor layers, got " + specs.size());
        check(specs.get(0).argbTint() == 0xFFAA_AAAA && !specs.get(0).isOverlay(), "armor 0");
        check(specs.get(1).luminosity() == 12 && specs.get(1).flags() == LayeredModelCodec.ARMOR_FLAG_EMISSIVE, "armor 1");
        check(specs.get(2).isOverlay(), "armor 2 overlay");
        check(specs.get(3).isHideMarker(), "armor 3 hide");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) sb.append("humanoid,demo:a").append(i).append('\n');
        check(LayeredModelCodec.parseArmorLayers(sb.toString()).size() == LayeredModelCodec.MAX_ARMOR_LAYERS, "armor cap 16");
    }

    private static void testArmorLayersRuntime() {
        String raw = SAMPLE_ARMOR_RAW;
        check(!Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.HUMANOID), "humanoid replaces base");
        check(Mc264ArmorLayers.visibleCountForTest(raw, EquipmentClientInfo.LayerType.HUMANOID) == 2, "humanoid 2 visible");
        check(Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS), "overlay keeps base");
        check(Mc264ArmorLayers.visibleCountForTest(raw, EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS) == 1, "leggings 1 visible");
        check(!Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.WINGS), "hide marker replaces base");
        check(Mc264ArmorLayers.visibleCountForTest(raw, EquipmentClientInfo.LayerType.WINGS) == 0, "hide marker 0 visible");
        check(Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.WOLF_BODY), "untouched type keeps base");

        Identifier shortTex = Mc264ArmorLayers.resolveTextureLocation(EquipmentClientInfo.LayerType.HUMANOID, "tconstruct:plate_bronze");
        check(Identifier.fromNamespaceAndPath("tconstruct", "textures/entity/equipment/humanoid/plate_bronze.png").equals(shortTex), "short armor tex");
        Identifier fullTex = Mc264ArmorLayers.resolveTextureLocation(EquipmentClientInfo.LayerType.HUMANOID, "demo:textures/models/armor/custom.png");
        check(Identifier.fromNamespaceAndPath("demo", "textures/models/armor/custom.png").equals(fullTex), "full armor tex");
        Identifier relPng = Mc264ArmorLayers.resolveTextureLocation(EquipmentClientInfo.LayerType.WINGS, "demo:entity/wings.png");
        check(Identifier.fromNamespaceAndPath("demo", "textures/entity/wings.png").equals(relPng), "rel png armor tex");
        check(Mc264ArmorLayers.resolvedTextureCacheSize() >= 3, "armor tex cache populated");
        Mc264ArmorLayers.onModelsReloaded();
        check(Mc264ArmorLayers.resolvedTextureCacheSize() == 0, "armor tex cache cleared on reload");

        int baseLight = LightCoordsUtil.pack(3, 7);
        int boosted = Mc264ArmorLayers.applyLuminosity(baseLight, 12, false);
        check(LightCoordsUtil.block(boosted) == 12 && LightCoordsUtil.sky(boosted) == 7, "luminosity boost");
        check(Mc264ArmorLayers.applyLuminosity(baseLight, 2, false) == baseLight, "luminosity never dims");
        check(Mc264ArmorLayers.applyLuminosity(baseLight, 0, true) == LightCoordsUtil.FULL_BRIGHT, "emissive fullbright");
    }

    private static void testCtmMasksAnd47Bijection() {
        Set<Integer> canonSet = new HashSet<>();
        Set<Integer> idxSet = new HashSet<>();
        for (int raw = 0; raw < 256; raw++) {
            int c = LayeredModelCodec.canonicalizeCtmMask(CtmMode.FULL, raw);
            int idx = LayeredModelCodec.full47Index(raw);
            check(idx >= 0 && idx < 47, "valid full47 index for raw=" + raw + " canon=" + c + " got " + idx);
            check(LayeredModelCodec.full47Mask(idx) == c, "roundtrip full47 mask for " + c);
            canonSet.add(c);
            idxSet.add(idx);
        }
        check(canonSet.size() == 47 && idxSet.size() == 47, "exact 47 canonical FULL masks");
        check(LayeredModelCodec.full47Index(0) == 0, "isolated is 0");
        check(LayeredModelCodec.full47Index(0xFF) == 26, "all-8 connected is 26");
        check(LayeredModelCodec.full47Index(0x0F) == 46, "4-way cross is 46");

        // Diagonal stripped without both adjacent cardinals.
        check(LayeredModelCodec.canonicalizeCtmMask(CtmMode.FULL, LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_UL) == LayeredModelCodec.CTM_U, "strip UL without L");
        check("".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.UDLR, 0)), "mask 0 empty udlr");
        check("udlr".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.UDLR, 0xFF)), "udlr");
        check("dlr".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.UDLR, LayeredModelCodec.CTM_D | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_R)), "dlr");
        check("lr".equals(LayeredModelCodec.ctmSuffix(CtmMode.HORIZONTAL, CtmNaming.UDLR, 0xFF)), "horiz lr");
        check("ud".equals(LayeredModelCodec.ctmSuffix(CtmMode.VERTICAL, CtmNaming.UDLR, 0xFF)), "vert ud");
        check("ul_ul".equals(LayeredModelCodec.ctmSuffix(CtmMode.FULL, CtmNaming.UDLR, LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_UL)), "full udlr corner");
        check("26".equals(LayeredModelCodec.ctmSuffix(CtmMode.FULL, CtmNaming.INDEX, 0xFF)), "full index 26");
        check("3".equals(LayeredModelCodec.ctmSuffix(CtmMode.HORIZONTAL, CtmNaming.INDEX, 0xFF)), "horiz index 3");
        check("15".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.MASK, 0xFF)), "mask 15");

        // Mirror U swaps L<->R and UL<->UR, DL<->DR.
        int m = LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_UL;
        int mirrored = LayeredModelCodec.remapCtmMaskForUvAxes(m, 1, 2);
        check(mirrored == (LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_R | LayeredModelCodec.CTM_UR), "mirror U swaps L/R");
        // 90-deg rotation: +U = +D (2), +V = -R (1) -> old D becomes R, old L becomes D, old U becomes L, old R becomes U.
        int rot = LayeredModelCodec.remapCtmMaskForUvAxes(LayeredModelCodec.CTM_D | LayeredModelCodec.CTM_R, 2, 1);
        check(rot == (LayeredModelCodec.CTM_R | LayeredModelCodec.CTM_U), "rotate 90");
    }

    private static void testCtmJsonAndUvAxes() {
        JsonObject single = JsonParser.parseString("""
            {
              "type": "marrow:connected",
              "mode": "cornerless_full",
              "sprite": "tconstruct:block/clear_glass",
              "connect": ["self", "#c:glass_blocks"]
            }
            """).getAsJsonObject();
        var p1 = Mc264ConnectedModels.parseJson(Identifier.fromNamespaceAndPath("tconstruct", "clear_glass"), single);
        check(p1 != null && p1.targetBlocks().size() == 1 && p1.rules().size() == 1, "single rule parsed");
        var r1 = p1.rules().get(0);
        check(r1.checkOcclusion && r1.connect.matchSelf() && r1.connect.tags().size() == 1, "connect + occlusion");
        check(Identifier.fromNamespaceAndPath("tconstruct", "block/clear_glass/udlr")
            .equals(r1.targetSpriteId(Identifier.fromNamespaceAndPath("tconstruct", "block/clear_glass"), 15)), "target udlr sprite");
        check(r1.targetSpriteId(Identifier.fromNamespaceAndPath("tconstruct", "block/clear_glass"), 0) == null, "mask 0 keeps base");

        JsonObject pane = JsonParser.parseString("""
            {
              "type": "marrow:connected",
              "predicate": "pane",
              "blocks": ["tconstruct:clear_glass_pane", "tconstruct:soul_glass_pane"],
              "textures": {
                "tconstruct:block/clear_glass": "cornerless_full"
              }
            }
            """).getAsJsonObject();
        var p2 = Mc264ConnectedModels.parseJson(Identifier.fromNamespaceAndPath("tconstruct", "ignored"), pane);
        check(p2.targetBlocks().size() == 2 && !p2.rules().get(0).checkOcclusion, "pane disables occlusion by default");
        check(p2.rules().get(0).predicate == Mc264ConnectedModels.PredicateKind.PANE, "pane predicate");

        // Canonical SOUTH face: p0=(0,1,1) uv=(0,0), p1=(0,0,1) uv=(0,1), p3=(1,1,1) uv=(1,0).
        int southAxes = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(0, 1, 1), new Vector3f(0, 0, 1), new Vector3f(1, 1, 1),
            0f, 0f, 0f, 1f, 1f, 0f, Direction.SOUTH);
        check(southAxes == (0 | (2 << 2)), "SOUTH canonical UV axes");

        // Mirrored SOUTH face (u goes 1 -> 0 left to right).
        int southMir = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(0, 1, 1), new Vector3f(0, 0, 1), new Vector3f(1, 1, 1),
            1f, 0f, 1f, 1f, 0f, 0f, Direction.SOUTH);
        check(southMir == (1 | (2 << 2)), "SOUTH mirrored UV axes");

        // Canonical NORTH face: p0=(1,1,0) uv=(0,0), p1=(1,0,0) uv=(0,1), p3=(0,1,0) uv=(1,0).
        int northAxes = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(1, 1, 0), new Vector3f(1, 0, 0), new Vector3f(0, 1, 0),
            0f, 0f, 0f, 1f, 1f, 0f, Direction.NORTH);
        check(northAxes == (0 | (2 << 2)), "NORTH canonical UV axes");

        // Canonical DOWN face: p0=(0,0,1) uv=(0,0), p1=(0,0,0) uv=(0,1), p3=(1,0,1) uv=(1,0).
        int downAxes = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(0, 0, 1), new Vector3f(0, 0, 0), new Vector3f(1, 0, 1),
            0f, 0f, 0f, 1f, 1f, 0f, Direction.DOWN);
        check(downAxes == (0 | (2 << 2)), "DOWN canonical UV axes");
    }

    private static void testHookRegistration() {
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EQUIPMENT_LAYER_RENDERER, true), "server skips EquipmentLayerRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EQUIPMENT_LAYER_RENDERER, false, false, false), "base client targets EquipmentLayerRenderer");
    }
}
