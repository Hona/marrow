package com.marrow.hostcore;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure-data synthesizer for default Minecraft {@code 26.4.1} block/item tags, blockstates,
 * block models, item models, and client {@code items/*.json} definitions for {@code MBLB}
 * vanilla-base blocks. Zero reflection and zero external dependencies.
 */
public final class BlockBaseAssets {
    private static final Set<String> SYNTH_TAG_PATHS = Set.of(
        "tags/block/stairs.json",
        "tags/item/stairs.json",
        "tags/block/slabs.json",
        "tags/item/slabs.json",
        "tags/block/walls.json",
        "tags/item/walls.json",
        "tags/block/fences.json",
        "tags/item/fences.json",
        "tags/block/wooden_fences.json",
        "tags/item/wooden_fences.json",
        "tags/block/fence_gates.json",
        "tags/item/fence_gates.json",
        "tags/block/doors.json",
        "tags/item/doors.json",
        "tags/block/wooden_doors.json",
        "tags/item/wooden_doors.json",
        "tags/block/trapdoors.json",
        "tags/item/trapdoors.json",
        "tags/block/wooden_trapdoors.json",
        "tags/item/wooden_trapdoors.json",
        "tags/block/buttons.json",
        "tags/item/buttons.json",
        "tags/block/wooden_buttons.json",
        "tags/item/wooden_buttons.json",
        "tags/block/stone_buttons.json",
        "tags/item/stone_buttons.json",
        "tags/block/pressure_plates.json",
        "tags/block/wooden_pressure_plates.json",
        "tags/item/wooden_pressure_plates.json",
        "tags/block/stone_pressure_plates.json",
        "tags/block/standing_signs.json",
        "tags/block/wall_signs.json",
        "tags/block/signs.json",
        "tags/block/ceiling_hanging_signs.json",
        "tags/block/wall_hanging_signs.json",
        "tags/block/all_hanging_signs.json",
        "tags/item/signs.json",
        "tags/item/hanging_signs.json",
        "tags/item/skulls.json",
        "tags/block/flower_pots.json",
        "tags/block/guarded_by_piglins.json",
        "tags/block/shulker_boxes.json"
    );

    private static final String[] CARDINALS = { "north", "east", "south", "west" };
    private static final int[] CARDINAL_Y = { 0, 90, 180, 270 };
    private static final String[] STAIR_FACINGS = { "east", "south", "west", "north" };
    private static final int[] STAIR_BASE_Y = { 0, 90, 180, 270 };
    private static final String[] GATE_FACINGS = { "south", "west", "north", "east" };
    private static final int[] GATE_Y = { 0, 90, 180, 270 };

    private BlockBaseAssets() {}

    /** Returns {@code true} if {@code relPath} is a {@code data/minecraft/<relPath>} tag this class can synthesize. */
    public static boolean isSynthesizedTagPath(String relPath) {
        return relPath != null && SYNTH_TAG_PATHS.contains(relPath);
    }

    /**
     * Builds default {@code data/minecraft/tags/{block,item}/*.json} payloads for all
     * vanilla-base blocks that have not set {@link McntDefs#BLOCK_BASE_FLAG_NO_DEFAULT_TAGS}.
     * Item tags only include blocks whose ID is present in {@code knownItemIds}.
     */
    public static Map<String, String> synthesizeDefaultTags(
        List<McntDefs.BlockDef> blocks,
        Set<String> knownItemIds
    ) {
        if (blocks == null || blocks.isEmpty()) {
            return Collections.emptyMap();
        }
        TreeMap<String, TreeSet<String>> buckets = new TreeMap<>();
        for (McntDefs.BlockDef bd : blocks) {
            if (bd == null || bd.base().isNone() || bd.base().noDefaultTags()) {
                continue;
            }
            String id = bd.id();
            if (!McntDefs.isValidChannelId(id) || id.startsWith("minecraft:")) {
                continue;
            }
            boolean hasItem = knownItemIds != null && knownItemIds.contains(id);
            boolean wood = bd.isWoodLike();
            switch (bd.base().kind()) {
                case McntDefs.BLOCK_BASE_STAIRS -> addBlockAndItem(buckets, "stairs", id, hasItem);
                case McntDefs.BLOCK_BASE_SLAB -> addBlockAndItem(buckets, "slabs", id, hasItem);
                case McntDefs.BLOCK_BASE_WALL -> addBlockAndItem(buckets, "walls", id, hasItem);
                case McntDefs.BLOCK_BASE_FENCE -> {
                    addBlockAndItem(buckets, "fences", id, hasItem);
                    if (wood) {
                        addBlockAndItem(buckets, "wooden_fences", id, hasItem);
                    }
                }
                case McntDefs.BLOCK_BASE_FENCE_GATE -> addBlockAndItem(buckets, "fence_gates", id, hasItem);
                case McntDefs.BLOCK_BASE_DOOR -> {
                    addBlockAndItem(buckets, "doors", id, hasItem);
                    if (wood) {
                        addBlockAndItem(buckets, "wooden_doors", id, hasItem);
                    }
                }
                case McntDefs.BLOCK_BASE_TRAPDOOR -> {
                    addBlockAndItem(buckets, "trapdoors", id, hasItem);
                    if (wood) {
                        addBlockAndItem(buckets, "wooden_trapdoors", id, hasItem);
                    }
                }
                case McntDefs.BLOCK_BASE_BUTTON -> {
                    addBlockAndItem(buckets, "buttons", id, hasItem);
                    addBlockAndItem(buckets, wood ? "wooden_buttons" : "stone_buttons", id, hasItem);
                }
                case McntDefs.BLOCK_BASE_PRESSURE_PLATE -> {
                    addTag(buckets, "tags/block/pressure_plates.json", id);
                    if (wood) {
                        addBlockAndItem(buckets, "wooden_pressure_plates", id, hasItem);
                    } else {
                        addTag(buckets, "tags/block/stone_pressure_plates.json", id);
                    }
                }
                case McntDefs.BLOCK_BASE_STANDING_SIGN -> {
                    addTag(buckets, "tags/block/standing_signs.json", id);
                    addTag(buckets, "tags/block/signs.json", id);
                    if (hasItem) addTag(buckets, "tags/item/signs.json", id);
                }
                case McntDefs.BLOCK_BASE_WALL_SIGN -> {
                    addTag(buckets, "tags/block/wall_signs.json", id);
                    addTag(buckets, "tags/block/signs.json", id);
                }
                case McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN -> {
                    addTag(buckets, "tags/block/ceiling_hanging_signs.json", id);
                    addTag(buckets, "tags/block/all_hanging_signs.json", id);
                    if (hasItem) addTag(buckets, "tags/item/hanging_signs.json", id);
                }
                case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN -> {
                    addTag(buckets, "tags/block/wall_hanging_signs.json", id);
                    addTag(buckets, "tags/block/all_hanging_signs.json", id);
                }
                case McntDefs.BLOCK_BASE_SKULL -> {
                    if (hasItem) addTag(buckets, "tags/item/skulls.json", id);
                }
                case McntDefs.BLOCK_BASE_FLOWER_POT -> {
                    addTag(buckets, "tags/block/flower_pots.json", id);
                }
                case McntDefs.BLOCK_BASE_CHEST -> {
                    addTag(buckets, "tags/block/guarded_by_piglins.json", id);
                }
                case McntDefs.BLOCK_BASE_SHULKER_BOX -> {
                    // Omit tags/item/shulker_boxes.json so vanilla shulker_box_dye crafting_transmute
                    // recipes do not silently downgrade custom shulker boxes into vanilla dyed ones.
                    addTag(buckets, "tags/block/shulker_boxes.json", id);
                }
                default -> {
                    // Pane, Pillar, and Falling have no standard vanilla block/item tag in 26.4.1.
                }
            }
        }
        if (buckets.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<>(buckets.size());
        for (Map.Entry<String, TreeSet<String>> e : buckets.entrySet()) {
            StringBuilder sb = new StringBuilder(64);
            sb.append("{\"replace\":false,\"values\":[");
            boolean first = true;
            for (String v : e.getValue()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append('"').append(v).append('"');
            }
            sb.append("]}");
            out.put(e.getKey(), sb.toString());
        }
        return out;
    }

    /**
     * Synthesizes default {@code 26.4.1} relative client asset paths (under {@code assets/<ns>/})
     * and JSON bodies for one vanilla-base block. Existing paths in {@code existingRels} are used
     * to pick optional textures (such as {@code Stairs.of} fallback or {@code _top}/{@code _bottom})
     * and are never overwritten by callers.
     */
    public static Map<String, String> synthesizeClientAssets(
        McntDefs.BlockDef bd,
        Set<String> existingRels
    ) {
        if (bd == null || bd.base().isNone() || !McntDefs.isValidChannelId(bd.id())) {
            return Collections.emptyMap();
        }
        int colon = bd.id().indexOf(':');
        String ns = bd.id().substring(0, colon);
        String p = bd.id().substring(colon + 1);
        if ("minecraft".equals(ns)) {
            return Collections.emptyMap();
        }
        Set<String> rels = existingRels != null ? existingRels : Collections.emptySet();
        String tex = ns + ":block/" + p;
        if (McntDefs.blockBaseRefsBlock(bd.base().kind())
            && !rels.contains("textures/block/" + p + ".png")
            && McntDefs.isValidChannelId(bd.base().of())) {
            int oc = bd.base().of().indexOf(':');
            tex = bd.base().of().substring(0, oc) + ":block/" + bd.base().of().substring(oc + 1);
        }
        String m = ns + ":block/" + p;
        boolean hasExplicitItemModel = rels.contains("models/item/" + p + ".json");
        Map<String, String> out = new LinkedHashMap<>();
        switch (bd.base().kind()) {
            case McntDefs.BLOCK_BASE_STAIRS -> {
                out.put("blockstates/" + p + ".json", stairsBlockstate(m));
                out.put("models/block/" + p + ".json", modelBst("minecraft:block/stairs", tex));
                out.put("models/block/" + p + "_inner.json", modelBst("minecraft:block/inner_stairs", tex));
                out.put("models/block/" + p + "_outer.json", modelBst("minecraft:block/outer_stairs", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m));
                }
            }
            case McntDefs.BLOCK_BASE_SLAB -> {
                out.put("blockstates/" + p + ".json",
                    "{\"variants\":{"
                        + "\"type=bottom\":{\"model\":\"" + m + "\"},"
                        + "\"type=double\":{\"model\":\"" + m + "_double\"},"
                        + "\"type=top\":{\"model\":\"" + m + "_top\"}}}");
                out.put("models/block/" + p + ".json", modelBst("minecraft:block/slab", tex));
                out.put("models/block/" + p + "_top.json", modelBst("minecraft:block/slab_top", tex));
                out.put("models/block/" + p + "_double.json", modelOne("minecraft:block/cube_all", "all", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m));
                }
            }
            case McntDefs.BLOCK_BASE_WALL -> {
                out.put("blockstates/" + p + ".json", wallBlockstate(m));
                out.put("models/block/" + p + "_post.json", modelOne("minecraft:block/template_wall_post", "wall", tex));
                out.put("models/block/" + p + "_side.json", modelOne("minecraft:block/template_wall_side", "wall", tex));
                out.put("models/block/" + p + "_side_tall.json", modelOne("minecraft:block/template_wall_side_tall", "wall", tex));
                out.put("models/block/" + p + "_inventory.json", modelOne("minecraft:block/wall_inventory", "wall", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m + "_inventory"));
                }
            }
            case McntDefs.BLOCK_BASE_FENCE -> {
                out.put("blockstates/" + p + ".json", fenceBlockstate(m));
                out.put("models/block/" + p + "_post.json", modelOne("minecraft:block/fence_post", "texture", tex));
                out.put("models/block/" + p + "_side.json", modelOne("minecraft:block/fence_side", "texture", tex));
                out.put("models/block/" + p + "_inventory.json", modelOne("minecraft:block/fence_inventory", "texture", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m + "_inventory"));
                }
            }
            case McntDefs.BLOCK_BASE_FENCE_GATE -> {
                out.put("blockstates/" + p + ".json", fenceGateBlockstate(m));
                out.put("models/block/" + p + ".json", modelOne("minecraft:block/template_fence_gate", "texture", tex));
                out.put("models/block/" + p + "_open.json", modelOne("minecraft:block/template_fence_gate_open", "texture", tex));
                out.put("models/block/" + p + "_wall.json", modelOne("minecraft:block/template_fence_gate_wall", "texture", tex));
                out.put("models/block/" + p + "_wall_open.json", modelOne("minecraft:block/template_fence_gate_wall_open", "texture", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m));
                }
            }
            case McntDefs.BLOCK_BASE_PANE -> {
                String edgeTex = rels.contains("textures/block/" + p + "_top.png") ? (ns + ":block/" + p + "_top") : tex;
                boolean translucent = bd.renderLayer() == McntDefs.RENDER_TRANSLUCENT;
                String paneVal = texSlot(tex, translucent);
                String edgeVal = texSlot(edgeTex, translucent);
                out.put("blockstates/" + p + ".json", paneBlockstate(m));
                out.put("models/block/" + p + "_post.json", paneModel("minecraft:block/template_glass_pane_post", paneVal, edgeVal));
                out.put("models/block/" + p + "_side.json", paneModel("minecraft:block/template_glass_pane_side", paneVal, edgeVal));
                out.put("models/block/" + p + "_side_alt.json", paneModel("minecraft:block/template_glass_pane_side_alt", paneVal, edgeVal));
                out.put("models/block/" + p + "_noside.json", paneModel("minecraft:block/template_glass_pane_noside", paneVal, null));
                out.put("models/block/" + p + "_noside_alt.json", paneModel("minecraft:block/template_glass_pane_noside_alt", paneVal, null));
                out.put("models/item/" + p + ".json", modelOne("minecraft:item/generated", "layer0", tex));
                out.put("items/" + p + ".json", itemDef(ns + ":item/" + p));
            }
            case McntDefs.BLOCK_BASE_DOOR -> {
                String bot = rels.contains("textures/block/" + p + "_bottom.png") ? (ns + ":block/" + p + "_bottom") : tex;
                String top = rels.contains("textures/block/" + p + "_top.png") ? (ns + ":block/" + p + "_top") : tex;
                String itemTex = rels.contains("textures/item/" + p + ".png") ? (ns + ":item/" + p) : tex;
                out.put("blockstates/" + p + ".json", doorBlockstate(m));
                for (String half : new String[] { "bottom", "top" }) {
                    for (String hinge : new String[] { "left", "right" }) {
                        for (String open : new String[] { "", "_open" }) {
                            String sfx = "_" + half + "_" + hinge + open;
                            out.put("models/block/" + p + sfx + ".json",
                                "{\"parent\":\"minecraft:block/door" + sfx
                                    + "\",\"textures\":{\"bottom\":\"" + bot + "\",\"top\":\"" + top + "\"}}");
                        }
                    }
                }
                out.put("models/item/" + p + ".json", modelOne("minecraft:item/generated", "layer0", itemTex));
                out.put("items/" + p + ".json", itemDef(ns + ":item/" + p));
            }
            case McntDefs.BLOCK_BASE_TRAPDOOR -> {
                out.put("blockstates/" + p + ".json", trapdoorBlockstate(m));
                out.put("models/block/" + p + "_bottom.json", modelOne("minecraft:block/template_trapdoor_bottom", "texture", tex));
                out.put("models/block/" + p + "_top.json", modelOne("minecraft:block/template_trapdoor_top", "texture", tex));
                out.put("models/block/" + p + "_open.json", modelOne("minecraft:block/template_trapdoor_open", "texture", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m + "_bottom"));
                }
            }
            case McntDefs.BLOCK_BASE_BUTTON -> {
                out.put("blockstates/" + p + ".json", buttonBlockstate(m));
                out.put("models/block/" + p + ".json", modelOne("minecraft:block/button", "texture", tex));
                out.put("models/block/" + p + "_pressed.json", modelOne("minecraft:block/button_pressed", "texture", tex));
                out.put("models/block/" + p + "_inventory.json", modelOne("minecraft:block/button_inventory", "texture", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m + "_inventory"));
                }
            }
            case McntDefs.BLOCK_BASE_PRESSURE_PLATE -> {
                out.put("blockstates/" + p + ".json",
                    "{\"variants\":{"
                        + "\"powered=false\":{\"model\":\"" + m + "\"},"
                        + "\"powered=true\":{\"model\":\"" + m + "_down\"}}}");
                out.put("models/block/" + p + ".json", modelOne("minecraft:block/pressure_plate_up", "texture", tex));
                out.put("models/block/" + p + "_down.json", modelOne("minecraft:block/pressure_plate_down", "texture", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m));
                }
            }
            case McntDefs.BLOCK_BASE_PILLAR -> {
                String endTex = rels.contains("textures/block/" + p + "_top.png") ? (ns + ":block/" + p + "_top") : tex;
                out.put("blockstates/" + p + ".json",
                    "{\"variants\":{"
                        + "\"axis=x\":{\"model\":\"" + m + "_horizontal\",\"x\":90,\"y\":90},"
                        + "\"axis=y\":{\"model\":\"" + m + "\"},"
                        + "\"axis=z\":{\"model\":\"" + m + "_horizontal\",\"x\":90}}}");
                out.put("models/block/" + p + ".json",
                    "{\"parent\":\"minecraft:block/cube_column\",\"textures\":{\"end\":\"" + endTex + "\",\"side\":\"" + tex + "\"}}");
                out.put("models/block/" + p + "_horizontal.json",
                    "{\"parent\":\"minecraft:block/cube_column_horizontal\",\"textures\":{\"end\":\"" + endTex + "\",\"side\":\"" + tex + "\"}}");
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m));
                }
            }
            case McntDefs.BLOCK_BASE_STANDING_SIGN -> {
                String signTex = resolveSignTex(ns, p, tex, rels, false);
                out.put("blockstates/" + p + ".json", signRotBlockstate(m, false));
                for (int r = 0; r < 4; r++) {
                    out.put("models/block/" + p + "_rot_" + r + ".json",
                        signModel("minecraft:block/template_sign_rot_" + r, signTex, signTex));
                }
                if (!hasExplicitItemModel && rels.contains("textures/item/" + p + ".png")) {
                    out.put("models/item/" + p + ".json", modelOne("minecraft:item/generated", "layer0", ns + ":item/" + p));
                    out.put("items/" + p + ".json", itemDef(ns + ":item/" + p));
                }
            }
            case McntDefs.BLOCK_BASE_WALL_SIGN -> {
                String signTex = resolveSignTex(ns, p, tex, rels, false);
                out.put("blockstates/" + p + ".json", wallSignBlockstate(m));
                out.put("models/block/" + p + ".json", signModel("minecraft:block/template_wall_sign", signTex, signTex));
            }
            case McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN -> {
                String signTex = resolveSignTex(ns, p, tex, rels, true);
                out.put("blockstates/" + p + ".json", signRotBlockstate(m, true));
                for (int r = 0; r < 4; r++) {
                    out.put("models/block/" + p + "_rot_" + r + ".json",
                        signModel("minecraft:block/template_hanging_sign_rot_" + r, signTex, signTex));
                    out.put("models/block/" + p + "_attached_rot_" + r + ".json",
                        signModel("minecraft:block/template_attached_hanging_sign_rot_" + r, signTex, signTex));
                }
                if (!hasExplicitItemModel && rels.contains("textures/item/" + p + ".png")) {
                    out.put("models/item/" + p + ".json", modelOne("minecraft:item/generated", "layer0", ns + ":item/" + p));
                    out.put("items/" + p + ".json", itemDef(ns + ":item/" + p));
                }
            }
            case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN -> {
                String signTex = resolveSignTex(ns, p, tex, rels, true);
                out.put("blockstates/" + p + ".json", wallSignBlockstate(m));
                out.put("models/block/" + p + ".json", signModel("minecraft:block/template_wall_hanging_sign", signTex, signTex));
            }
            case McntDefs.BLOCK_BASE_SKULL -> {
                out.put("blockstates/" + p + ".json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/skull\"}}}");
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json",
                        "{\"model\":{\"type\":\"minecraft:special\",\"base\":\"minecraft:item/template_skull\","
                            + "\"model\":{\"type\":\"minecraft:head\",\"kind\":\"" + ns + ":" + p + "\"},"
                            + "\"transformation\":{\"left_rotation\":[1.0,0.0,0.0,0.0],"
                            + "\"right_rotation\":[0.0,0.0,0.0,1.0],\"scale\":[1.0,1.0,1.0],"
                            + "\"translation\":[0.5,0.0,0.5]}}}");
                }
            }
            case McntDefs.BLOCK_BASE_WALL_SKULL -> {
                out.put("blockstates/" + p + ".json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/skull\"}}}");
            }
            case McntDefs.BLOCK_BASE_FLOWER_POT -> {
                out.put("blockstates/" + p + ".json", "{\"variants\":{\"\":{\"model\":\"" + m + "\"}}}");
                out.put("models/block/" + p + ".json",
                    "{\"parent\":\"minecraft:block/flower_pot_cross\",\"textures\":{\"plant\":\"" + tex + "\"}}");
            }
            case McntDefs.BLOCK_BASE_FALLING -> {
                out.put("blockstates/" + p + ".json", "{\"variants\":{\"\":{\"model\":\"" + m + "\"}}}");
                out.put("models/block/" + p + ".json", modelOne("minecraft:block/cube_all", "all", tex));
                if (!hasExplicitItemModel) {
                    out.put("items/" + p + ".json", itemDef(m));
                }
            }
            case McntDefs.BLOCK_BASE_CHEST -> {
                String particle = rels.contains("textures/block/" + p + ".png") ? tex : "minecraft:block/oak_planks";
                out.put("blockstates/" + p + ".json", "{\"variants\":{\"\":{\"model\":\"" + m + "\"}}}");
                out.put("models/block/" + p + ".json", "{\"textures\":{\"particle\":\"" + particle + "\"}}");
                if (!hasExplicitItemModel) {
                    out.put("models/item/" + p + ".json",
                        modelOne("minecraft:item/template_chest", "particle", particle));
                    out.put("items/" + p + ".json",
                        "{\"model\":{\"type\":\"minecraft:special\",\"base\":\"" + ns + ":item/" + p + "\","
                            + "\"model\":{\"type\":\"minecraft:chest\",\"texture\":\"" + ns + ":" + p + "\"}}}");
                }
            }
            case McntDefs.BLOCK_BASE_SHULKER_BOX -> {
                String particle = rels.contains("textures/block/" + p + ".png") ? tex : "minecraft:block/shulker_box";
                out.put("blockstates/" + p + ".json", "{\"variants\":{\"\":{\"model\":\"" + m + "\"}}}");
                out.put("models/block/" + p + ".json", "{\"textures\":{\"particle\":\"" + particle + "\"}}");
                if (!hasExplicitItemModel) {
                    out.put("models/item/" + p + ".json",
                        modelOne("minecraft:item/template_shulker_box", "particle", particle));
                    out.put("items/" + p + ".json",
                        "{\"model\":{\"type\":\"minecraft:special\",\"base\":\"" + ns + ":item/" + p + "\","
                            + "\"model\":{\"type\":\"minecraft:shulker_box\",\"texture\":\"" + ns + ":" + p + "\"},"
                            + "\"transformation\":{\"left_rotation\":[1.0,0.0,0.0,0.0],"
                            + "\"right_rotation\":[0.0,0.0,0.0,1.0],\"scale\":[0.9995,0.9995,0.9995],"
                            + "\"translation\":[0.5,1.4995,0.5]}}}");
                }
            }
            default -> {
                return Collections.emptyMap();
            }
        }
        return out;
    }

    private static void addBlockAndItem(TreeMap<String, TreeSet<String>> buckets, String name, String id, boolean hasItem) {
        addTag(buckets, "tags/block/" + name + ".json", id);
        if (hasItem) {
            addTag(buckets, "tags/item/" + name + ".json", id);
        }
    }

    private static void addTag(TreeMap<String, TreeSet<String>> buckets, String rel, String id) {
        buckets.computeIfAbsent(rel, k -> new TreeSet<>()).add(id);
    }

    private static String resolveSignTex(String ns, String p, String fallback, Set<String> rels, boolean hanging) {
        if (rels.contains("textures/block/" + p + ".png")) return ns + ":block/" + p;
        if (fallback != null && !fallback.equals(ns + ":block/" + p)) {
            if (!fallback.startsWith(ns + ":block/")) return fallback;
            String fp = fallback.substring((ns + ":block/").length());
            if (rels.contains("textures/block/" + fp + ".png")) return fallback;
        }
        return hanging ? "minecraft:block/oak_hanging_sign" : "minecraft:block/oak_sign";
    }

    private static String signModel(String parent, String allTex, String particleTex) {
        return "{\"parent\":\"" + parent + "\",\"textures\":{\"all\":\"" + allTex
            + "\",\"particle\":\"" + particleTex + "\"}}";
    }

    private static String signRotBlockstate(String modelBase, boolean hanging) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"variants\":{");
        boolean first = true;
        int modes = hanging ? 2 : 1;
        for (int a = 0; a < modes; a++) {
            boolean attached = a == 1;
            for (int r = 0; r < 16; r++) {
                if (!first) sb.append(',');
                first = false;
                sb.append('"');
                if (hanging) sb.append("attached=").append(attached).append(',');
                sb.append("rotation=").append(r).append("\":{\"model\":\"").append(modelBase);
                if (attached) sb.append("_attached");
                sb.append("_rot_").append(r & 3).append('"');
                int y = (r >> 2) * 90;
                if (y != 0) sb.append(",\"y\":").append(y);
                sb.append('}');
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String wallSignBlockstate(String model) {
        return "{\"variants\":{"
            + "\"facing=south\":{\"model\":\"" + model + "\"},"
            + "\"facing=west\":{\"model\":\"" + model + "\",\"y\":90},"
            + "\"facing=north\":{\"model\":\"" + model + "\",\"y\":180},"
            + "\"facing=east\":{\"model\":\"" + model + "\",\"y\":270}}}";
    }

    private static String itemDef(String modelRef) {
        return "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"" + modelRef + "\"}}";
    }

    private static String modelOne(String parent, String key, String tex) {
        return "{\"parent\":\"" + parent + "\",\"textures\":{\"" + key + "\":\"" + tex + "\"}}";
    }

    private static String modelBst(String parent, String tex) {
        return "{\"parent\":\"" + parent + "\",\"textures\":{\"bottom\":\"" + tex
            + "\",\"side\":\"" + tex + "\",\"top\":\"" + tex + "\"}}";
    }

    private static String texSlot(String tex, boolean translucent) {
        return translucent ? ("{\"force_translucent\":true,\"sprite\":\"" + tex + "\"}") : ("\"" + tex + "\"");
    }

    private static String paneModel(String parent, String paneVal, String edgeVal) {
        if (edgeVal == null) {
            return "{\"parent\":\"" + parent + "\",\"textures\":{\"pane\":" + paneVal + "}}";
        }
        return "{\"parent\":\"" + parent + "\",\"textures\":{\"edge\":" + edgeVal + ",\"pane\":" + paneVal + "}}";
    }

    private static void appendVariant(StringBuilder sb, boolean first, String key, String model, int x, int y, boolean uvlock) {
        if (!first) {
            sb.append(',');
        }
        sb.append('"').append(key).append("\":{\"model\":\"").append(model).append('"');
        if (uvlock) {
            sb.append(",\"uvlock\":true");
        }
        if (x != 0) {
            sb.append(",\"x\":").append(x);
        }
        if (y != 0) {
            sb.append(",\"y\":").append(y);
        }
        sb.append('}');
    }

    private static String stairsBlockstate(String m) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"variants\":{");
        boolean first = true;
        String[] shapes = { "inner_left", "inner_right", "outer_left", "outer_right", "straight" };
        for (int fi = 0; fi < STAIR_FACINGS.length; fi++) {
            String f = STAIR_FACINGS[fi];
            int baseY = STAIR_BASE_Y[fi];
            for (int hi = 0; hi < 2; hi++) {
                boolean top = hi == 1;
                String half = top ? "top" : "bottom";
                int x = top ? 180 : 0;
                for (String shape : shapes) {
                    String model = shape.startsWith("inner") ? m + "_inner"
                        : shape.startsWith("outer") ? m + "_outer" : m;
                    int y = baseY;
                    if (!top && shape.endsWith("_left")) {
                        y = (baseY + 270) % 360;
                    } else if (top && shape.endsWith("_right")) {
                        y = (baseY + 90) % 360;
                    }
                    boolean uvlock = x != 0 || y != 0;
                    appendVariant(sb, first, "facing=" + f + ",half=" + half + ",shape=" + shape, model, x, y, uvlock);
                    first = false;
                }
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String wallBlockstate(String m) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"multipart\":[{\"apply\":{\"model\":\"").append(m).append("_post\"},\"when\":{\"up\":\"true\"}}");
        for (int i = 0; i < 4; i++) {
            appendPart(sb, m + "_side", CARDINAL_Y[i], true, CARDINALS[i], "low");
        }
        for (int i = 0; i < 4; i++) {
            appendPart(sb, m + "_side_tall", CARDINAL_Y[i], true, CARDINALS[i], "tall");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String fenceBlockstate(String m) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"multipart\":[{\"apply\":{\"model\":\"").append(m).append("_post\"}}");
        for (int i = 0; i < 4; i++) {
            appendPart(sb, m + "_side", CARDINAL_Y[i], true, CARDINALS[i], "true");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String paneBlockstate(String m) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"multipart\":[{\"apply\":{\"model\":\"").append(m).append("_post\"}}");
        appendPart(sb, m + "_side", 0, false, "north", "true");
        appendPart(sb, m + "_side", 90, false, "east", "true");
        appendPart(sb, m + "_side_alt", 0, false, "south", "true");
        appendPart(sb, m + "_side_alt", 90, false, "west", "true");
        appendPart(sb, m + "_noside", 0, false, "north", "false");
        appendPart(sb, m + "_noside_alt", 0, false, "east", "false");
        appendPart(sb, m + "_noside_alt", 90, false, "south", "false");
        appendPart(sb, m + "_noside", 270, false, "west", "false");
        sb.append("]}");
        return sb.toString();
    }

    private static void appendPart(StringBuilder sb, String model, int y, boolean uvlock, String prop, String val) {
        sb.append(",{\"apply\":{\"model\":\"").append(model).append('"');
        if (uvlock) {
            sb.append(",\"uvlock\":true");
        }
        if (y != 0) {
            sb.append(",\"y\":").append(y);
        }
        sb.append("},\"when\":{\"").append(prop).append("\":\"").append(val).append("\"}}");
    }

    private static String fenceGateBlockstate(String m) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"variants\":{");
        boolean first = true;
        for (int fi = 0; fi < 4; fi++) {
            for (boolean inWall : new boolean[] { false, true }) {
                for (boolean open : new boolean[] { false, true }) {
                    String sfx = (inWall ? "_wall" : "") + (open ? "_open" : "");
                    appendVariant(sb, first,
                        "facing=" + GATE_FACINGS[fi] + ",in_wall=" + inWall + ",open=" + open,
                        m + sfx, 0, GATE_Y[fi], true);
                    first = false;
                }
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String doorBlockstate(String m) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"variants\":{");
        boolean first = true;
        for (int fi = 0; fi < 4; fi++) {
            String f = STAIR_FACINGS[fi];
            int baseY = STAIR_BASE_Y[fi];
            for (boolean upper : new boolean[] { false, true }) {
                String half = upper ? "upper" : "lower";
                String mHalf = upper ? "top" : "bottom";
                for (boolean right : new boolean[] { false, true }) {
                    String hinge = right ? "right" : "left";
                    for (boolean open : new boolean[] { false, true }) {
                        int y = open ? (baseY + (right ? 270 : 90)) % 360 : baseY;
                        String model = m + "_" + mHalf + "_" + hinge + (open ? "_open" : "");
                        appendVariant(sb, first,
                            "facing=" + f + ",half=" + half + ",hinge=" + hinge + ",open=" + open,
                            model, 0, y, false);
                        first = false;
                    }
                }
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String trapdoorBlockstate(String m) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"variants\":{");
        boolean first = true;
        for (int fi = 0; fi < 4; fi++) {
            for (String half : new String[] { "bottom", "top" }) {
                for (boolean open : new boolean[] { false, true }) {
                    String model = open ? (m + "_open") : (m + "_" + half);
                    int y = open ? CARDINAL_Y[fi] : 0;
                    appendVariant(sb, first,
                        "facing=" + CARDINALS[fi] + ",half=" + half + ",open=" + open,
                        model, 0, y, false);
                    first = false;
                }
            }
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String buttonBlockstate(String m) {
        StringBuilder sb = new StringBuilder(1536);
        sb.append("{\"variants\":{");
        boolean first = true;
        for (String face : new String[] { "ceiling", "floor", "wall" }) {
            for (int fi = 0; fi < 4; fi++) {
                int x = "ceiling".equals(face) ? 180 : ("wall".equals(face) ? 90 : 0);
                int y = "ceiling".equals(face) ? (CARDINAL_Y[fi] + 180) % 360 : CARDINAL_Y[fi];
                boolean uvlock = "wall".equals(face);
                for (boolean powered : new boolean[] { false, true }) {
                    appendVariant(sb, first,
                        "face=" + face + ",facing=" + CARDINALS[fi] + ",powered=" + powered,
                        powered ? (m + "_pressed") : m, x, y, uvlock);
                    first = false;
                }
            }
        }
        sb.append("}}");
        return sb.toString();
    }
}
