package com.marrow.mc264.bloodstream;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.resources.Identifier;

/**
 * Builds and uploads the block-atlas material lookup texture ({@code matLut}, {@code RGBA8_UNORM})
 * on {@link TextureAtlas#upload} for {@link TextureAtlas#LOCATION_BLOCKS}.
 *
 * <p>Each texel packs {@code (materialId, baseRoughness, metallic, emissiveOrSss)} in {@code 0..255}.
 * CPU data is staged immediately in the upload hook (even before Bloodstream is first enabled) and
 * uploaded lazily on the next active render frame, rebuilding cleanly on {@code F3+T} reload.
 */
public final class BloodstreamMaterialAtlas implements AutoCloseable {
    static final int MAT_DEFAULT = 0;
    static final int MAT_STONE = 1;
    static final int MAT_POLISHED = 2;
    static final int MAT_WOOD = 3;
    static final int MAT_DIRT_GRASS = 4;
    static final int MAT_SAND = 5;
    static final int MAT_SNOW = 6;
    static final int MAT_METAL = 7;
    static final int MAT_GOLD_COPPER = 8;
    static final int MAT_CRYSTAL = 9;
    static final int MAT_SOFT = 10;
    static final int MAT_LEAVES = 11;
    static final int MAT_PLANT_SHORT = 12;
    static final int MAT_PLANT_TALL_BOT = 13;
    static final int MAT_PLANT_TALL_TOP = 14;
    static final int MAT_CROP = 15;
    static final int MAT_VINE_HANGING = 16;
    static final int MAT_LILY_PAD = 17;
    static final int MAT_ORE_EMISSIVE = 18;
    static final int MAT_EMISSIVE_FULL = 19;
    public static final int MAT_WATER = 20;
    public static final int MAT_ICE = 21;
    public static final int MAT_GLASS_CLEAR = 22;
    public static final int MAT_GLASS_STAINED = 23;
    public static final int MAT_PORTAL = 24;
    public static final int MAT_SLIME_HONEY = 25;
    static final int MAT_ENTITY = 26;
    static final int MAT_EMISSIVE_ENTITY = 27;
    static final int MAT_PARTICLE = 28;
    static final int MAT_LANTERN_HANG = 29;
    static final int MAT_BIOLUM = 30;
    /** Flowing or falling water ({@code block/water_flow}). */
    public static final int MAT_WATER_FLOW = 31;
    /** Still water side face against {@code HalfTransparentBlock} or {@code LeavesBlock} ({@code block/water_overlay}). */
    public static final int MAT_WATER_OVERLAY = 32;

    // Resolved lazily so classifySprite() does not trigger TextureAtlas.<clinit> (LogUtils/SLF4J) in unit tests.
    @SuppressWarnings("deprecation")
    private static Identifier blocksAtlas() {
        return TextureAtlas.LOCATION_BLOCKS;
    }
    private static final int MAX_LUT_DIM = 1024;
    private static final int DEFAULT_PACKED = pack(MAT_DEFAULT, 0.82f, 0.0f, 0.0f);

    private record PendingLut(int atlasW, int atlasH, int lutW, int lutH, byte[] rgba, long seq) {}

    private volatile PendingLut pending;
    private long nextSeq;
    private long uploadedSeq = -1L;

    private int atlasW = 1;
    private int atlasH = 1;
    private int gpuLutW;
    private int gpuLutH;
    private GpuTexture lutTex;
    private GpuTextureView lutView;

    /** Called from the {@code TextureAtlas.upload} tail hook. */
    void onAtlasUpload(TextureAtlas atlas, SpriteLoader.Preparations prep) {
        if (atlas == null || prep == null) {
            return;
        }
        if (!blocksAtlas().equals(atlas.location())) {
            return;
        }
        int aw = Math.max(1, prep.width());
        int ah = Math.max(1, prep.height());
        int lw = Math.min(MAX_LUT_DIM, Math.max(1, aw / 4));
        int lh = Math.min(MAX_LUT_DIM, Math.max(1, ah / 4));
        byte[] rgba = new byte[lw * lh * 4];

        byte defR = (byte) (DEFAULT_PACKED & 0xFF);
        byte defG = (byte) ((DEFAULT_PACKED >>> 8) & 0xFF);
        byte defB = (byte) ((DEFAULT_PACKED >>> 16) & 0xFF);
        byte defA = (byte) ((DEFAULT_PACKED >>> 24) & 0xFF);
        for (int i = 0; i < rgba.length; i += 4) {
            rgba[i] = defR;
            rgba[i + 1] = defG;
            rgba[i + 2] = defB;
            rgba[i + 3] = defA;
        }

        Map<Identifier, TextureAtlasSprite> regions = prep.regions();
        if (regions != null) {
            for (Map.Entry<Identifier, TextureAtlasSprite> entry : regions.entrySet()) {
                TextureAtlasSprite sprite = entry.getValue();
                if (sprite == null) {
                    continue;
                }
                Identifier id = entry.getKey();
                if (id == null && sprite.contents() != null) {
                    id = sprite.contents().name();
                }
                if (id == null) {
                    continue;
                }
                int packed = classifySprite(id.getPath());
                byte r = (byte) (packed & 0xFF);
                byte g = (byte) ((packed >>> 8) & 0xFF);
                byte b = (byte) ((packed >>> 16) & 0xFF);
                byte a = (byte) ((packed >>> 24) & 0xFF);

                int x0 = clamp((int) Math.floor(sprite.getU0() * lw), 0, lw - 1);
                int y0 = clamp((int) Math.floor(sprite.getV0() * lh), 0, lh - 1);
                int x1 = clamp((int) Math.ceil(sprite.getU1() * lw), x0 + 1, lw);
                int y1 = clamp((int) Math.ceil(sprite.getV1() * lh), y0 + 1, lh);
                for (int y = y0; y < y1; y++) {
                    int row = y * lw;
                    for (int x = x0; x < x1; x++) {
                        int p = (row + x) << 2;
                        rgba[p] = r;
                        rgba[p + 1] = g;
                        rgba[p + 2] = b;
                        rgba[p + 3] = a;
                    }
                }
            }
        }

        long seq = ++nextSeq;
        this.pending = new PendingLut(aw, ah, lw, lh, rgba, seq);
    }

    /** Ensures {@code matLut} is uploaded to the GPU and returns its {@link GpuTextureView}. */
    GpuTextureView ensureUploaded(GpuDevice device, CommandEncoder encoder, GpuTextureView blockAtlasView) {
        PendingLut p = this.pending;
        if (p != null && (p.seq != uploadedSeq || lutView == null)) {
            if (lutTex == null || gpuLutW != p.lutW || gpuLutH != p.lutH) {
                closeGpu();
                lutTex = device.createTexture(
                    "bs_mat_lut",
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, p.lutW, p.lutH, 1, 1);
                lutView = device.createTextureView(lutTex);
                gpuLutW = p.lutW;
                gpuLutH = p.lutH;
            }
            ByteBuffer direct = ByteBuffer.allocateDirect(p.rgba.length).order(ByteOrder.LITTLE_ENDIAN);
            direct.put(p.rgba).flip();
            encoder.writeToTexture(lutTex, direct, 0, 0, 0, 0, p.lutW, p.lutH);
            this.atlasW = p.atlasW;
            this.atlasH = p.atlasH;
            this.uploadedSeq = p.seq;
            return lutView;
        }
        if (lutView == null) {
            // Fallback 1x1 default LUT if the atlas was somehow uploaded before the hook attached.
            lutTex = device.createTexture(
                "bs_mat_lut_default",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
            ByteBuffer direct = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
            direct.putInt(DEFAULT_PACKED).flip();
            encoder.writeToTexture(lutTex, direct, 0, 0, 0, 0, 1, 1);
            lutView = device.createTextureView(lutTex);
            gpuLutW = 1;
            gpuLutH = 1;
        }
        if (blockAtlasView != null) {
            int bw = blockAtlasView.getWidth(0);
            int bh = blockAtlasView.getHeight(0);
            if (bw > 0 && bh > 0) {
                this.atlasW = bw;
                this.atlasH = bh;
            }
        }
        return lutView;
    }

    int atlasWidth() { return atlasW; }
    int atlasHeight() { return atlasH; }

    static TextureHandle lookupBlockAtlas(Minecraft mc) {
        if (mc == null || mc.getTextureManager() == null) {
            return null;
        }
        return mc.getTextureManager().getTexture(blocksAtlas());
    }

    static GpuSampler resolveAtlasSampler(TextureHandle handle, GpuSampler fallback) {
        if (handle != null && handle.sampler() != null && !handle.sampler().isClosed()) {
            return handle.sampler();
        }
        return fallback;
    }

    /**
     * Classifies a block-atlas sprite path (for example {@code "block/oak_leaves"} or
     * {@code "block/grass_block_top"}) into packed {@code RGBA8} {@code (matId, rough, metal, emOrSss)}.
     */
    public static int classifySprite(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return DEFAULT_PACKED;
        }
        int slash = rawPath.lastIndexOf('/');
        String n = slash >= 0 ? rawPath.substring(slash + 1) : rawPath;

        // 1. Fluids & portals. Keep water_still, water_flow, and water_overlay distinct so
        // water.frag only applies scrolling waterfall normals and foam streaks to water_flow.
        if (n.startsWith("water_flow")) {
            return pack(MAT_WATER_FLOW, 0.04f, 0.0f, 0.0f);
        }
        if (n.startsWith("water_overlay")) {
            return pack(MAT_WATER_OVERLAY, 0.04f, 0.0f, 0.0f);
        }
        if (n.startsWith("water_still")) {
            return pack(MAT_WATER, 0.04f, 0.0f, 0.0f);
        }
        if (n.equals("nether_portal") || n.startsWith("nether_portal")) {
            return pack(MAT_PORTAL, 0.08f, 0.0f, 1.0f);
        }
        if (n.startsWith("lava_") || n.equals("lava") || n.startsWith("fire_") || n.equals("fire")
            || n.startsWith("soul_fire_") || n.equals("soul_fire")
            || n.equals("campfire_fire") || n.equals("soul_campfire_fire")) {
            return pack(MAT_EMISSIVE_FULL, 0.90f, 0.0f, 1.0f);
        }

        // 2. Glass, ice, slime/honey.
        if (n.contains("stained_glass")) {
            return pack(MAT_GLASS_STAINED, 0.06f, 0.0f, 0.0f);
        }
        if (n.equals("glass") || n.equals("glass_pane_top") || n.equals("tinted_glass")
            || n.endsWith("_glass") || n.endsWith("_glass_pane_top")) {
            return pack(MAT_GLASS_CLEAR, 0.05f, 0.0f, 0.0f);
        }
        if (n.equals("ice") || n.startsWith("frosted_ice") || n.equals("packed_ice") || n.equals("blue_ice")) {
            return pack(MAT_ICE, n.equals("blue_ice") ? 0.08f : 0.10f, 0.0f, 0.55f);
        }
        if (n.equals("slime_block") || n.startsWith("honey_block")) {
            return pack(MAT_SLIME_HONEY, 0.18f, 0.0f, 0.70f);
        }

        // 3. Explicit unlit variants of toggleable emitters (must precede emissive checks).
        if (n.equals("redstone_lamp") || n.equals("redstone_torch_off")
            || n.equals("respawn_anchor_top_off") || n.equals("respawn_anchor_side0")
            || n.equals("respawn_anchor_bottom") || n.equals("trial_spawner_top_inactive")
            || n.equals("vault_front_off") || n.equals("vault_front_off_ominous")) {
            return pack(MAT_STONE, 0.65f, 0.0f, 0.0f);
        }
        if (n.equals("campfire_log") || n.equals("soul_campfire_log")) {
            return pack(MAT_WOOD, 0.80f, 0.0f, 0.0f);
        }
        if (n.equals("furnace_front") || n.equals("smoker_front") || n.equals("blast_furnace_front")) {
            return pack(MAT_STONE, 0.76f, 0.05f, 0.0f);
        }
        if (n.contains("copper_bulb") && !n.contains("_lit")) {
            return n.contains("oxidized") || n.contains("weathered")
                ? pack(MAT_STONE, 0.58f, 0.35f, 0.0f)
                : pack(MAT_GOLD_COPPER, 0.30f, 0.85f, 0.0f);
        }

        // 4. Lanterns (dark metallic frame + bright emissive core).
        if (n.equals("lantern") || n.equals("soul_lantern") || n.endsWith("_lantern")) {
            if (n.equals("sea_lantern")) {
                return pack(MAT_EMISSIVE_FULL, 0.22f, 0.0f, 1.0f);
            }
            if (n.equals("jack_o_lantern")) {
                return pack(MAT_EMISSIVE_FULL, 0.68f, 0.0f, 0.95f);
            }
            return pack(MAT_LANTERN_HANG, 0.32f, 0.75f, 1.0f);
        }

        // 5. Bioluminescent flora/blocks (MAT_BIOLUM: extra glow in Borealis, gentle emissive elsewhere).
        if (n.startsWith("sculk") || n.equals("glow_lichen") || n.equals("sea_pickle")
            || n.equals("cave_vines_lit") || n.equals("cave_vines_plant_lit")
            || n.equals("spore_blossom") || n.equals("spore_blossom_base")
            || n.equals("amethyst_cluster") || n.endsWith("_amethyst_bud")
            || n.equals("warped_fungus") || n.equals("crimson_fungus")
            || n.equals("warped_roots") || n.equals("warped_wart_block")
            || n.equals("twisting_vines") || n.equals("twisting_vines_plant")
            || n.equals("open_eyeblossom") || n.equals("open_eyeblossom_emissive")
            || n.equals("firefly_bush") || n.equals("firefly_bush_emissive")) {
            float em = (n.contains("lit") || n.equals("glow_lichen") || n.equals("sea_pickle")
                || n.contains("emissive") || n.equals("amethyst_cluster") || n.endsWith("_amethyst_bud"))
                ? 0.85f : 0.45f;
            float rough = n.contains("amethyst") ? 0.16f : 0.68f;
            return pack(MAT_BIOLUM, rough, 0.0f, em);
        }

        // 6. Full/partial emissive blocks.
        if (n.equals("glowstone") || n.equals("shroomlight") || n.endsWith("_froglight_top")
            || n.endsWith("_froglight_side") || n.endsWith("_froglight")
            || n.equals("beacon") || n.equals("end_rod") || n.equals("conduit")
            || n.equals("redstone_lamp_on") || n.contains("copper_bulb_lit")
            || (n.contains("copper_bulb") && n.contains("_lit"))
            || n.equals("magma") || n.equals("campfire_log_lit") || n.equals("soul_campfire_log_lit")
            || n.equals("torch") || n.equals("soul_torch") || n.equals("redstone_torch")
            || n.equals("copper_torch")
            || (n.contains("candle") && n.endsWith("_lit"))
            || n.equals("crying_obsidian") || n.equals("respawn_anchor_top")
            || n.equals("respawn_anchor_side1") || n.equals("respawn_anchor_side2")
            || n.equals("respawn_anchor_side3") || n.equals("respawn_anchor_side4")
            || n.equals("furnace_front_on") || n.equals("smoker_front_on")
            || n.equals("blast_furnace_front_on") || n.equals("end_portal_frame_eye")
            || n.equals("creaking_heart_awake") || n.equals("creaking_heart_dormant")
            || n.equals("vault_front_on") || n.equals("vault_front_ejecting")
            || n.equals("vault_front_on_ominous") || n.equals("vault_front_ejecting_ominous")
            || n.equals("trial_spawner_top_active") || n.equals("trial_spawner_top_active_ominous")
            || n.equals("trial_spawner_top_ejecting_reward")
            || n.equals("trial_spawner_side_active") || n.equals("trial_spawner_side_active_ominous")
            || n.equals("repeater_on") || n.equals("comparator_on")
            || n.equals("observer_back_on") || n.equals("powered_rail_on")
            || n.equals("activator_rail_on") || n.equals("detector_rail_on")
            || n.equals("redstone_dust_dot") || n.startsWith("redstone_dust_line")
            || n.equals("redstone_block") || n.equals("brewing_stand")
            || n.equals("dragon_egg")
            || n.equals("command_block_front") || n.equals("chain_command_block_front")
            || n.equals("repeating_command_block_front") || n.equals("crafter_top_crafting")
            || n.equals("crafter_north_crafting") || n.equals("crafter_south_triggered")
            || n.endsWith("_emissive") || n.endsWith("_lamp_on") || n.endsWith("_glow")) {
            float em = (n.equals("crying_obsidian") || n.equals("redstone_block")
                || n.startsWith("redstone_dust") || n.equals("dragon_egg")) ? 0.65f : 0.95f;
            float rough = n.equals("crying_obsidian") ? 0.22f
                : (n.contains("copper_bulb") ? 0.28f : 0.50f);
            float metal = n.contains("copper_bulb") ? 0.60f : 0.0f;
            return pack(MAT_EMISSIVE_FULL, rough, metal, em);
        }

        // 7. Ores (coal_ore is NOT emissive!).
        if (n.equals("coal_ore") || n.equals("deepslate_coal_ore") || n.endsWith("_coal_ore")) {
            return pack(MAT_STONE, 0.78f, 0.0f, 0.0f);
        }
        if (n.endsWith("_ore") || n.equals("ancient_debris_side") || n.equals("ancient_debris_top")) {
            return pack(MAT_ORE_EMISSIVE, 0.68f, 0.25f, 0.85f);
        }

        // 8. Grass block & dirt (MUST precede plant checks so grass_block_* never waves!).
        if (n.startsWith("grass_block") || n.equals("dirt") || n.equals("coarse_dirt")
            || n.equals("rooted_dirt") || n.equals("dirt_path_top") || n.equals("dirt_path_side")
            || n.startsWith("podzol") || n.startsWith("mycelium") || n.equals("moss_block")
            || n.equals("pale_moss_block") || n.equals("pale_moss_carpet") || n.equals("moss_carpet")
            || n.equals("mud") || n.equals("packed_mud") || n.startsWith("muddy_mangrove_roots")
            || n.startsWith("farmland") || n.startsWith("crimson_nylium") || n.startsWith("warped_nylium")
            || n.equals("leaf_litter") || n.equals("pink_petals") || n.equals("pink_petals_stem")
            || n.equals("wildflowers") || n.equals("wildflowers_stem")) {
            if (n.equals("grass_block_snow")) {
                return pack(MAT_SNOW, 0.72f, 0.0f, 0.45f);
            }
            if (n.equals("pink_petals") || n.equals("wildflowers")) {
                return pack(MAT_DIRT_GRASS, 0.78f, 0.0f, 0.35f);
            }
            return pack(MAT_DIRT_GRASS, n.equals("farmland_moist") || n.equals("mud") ? 0.55f : 0.90f, 0.0f, 0.0f);
        }

        // 9. Lily pad.
        if (n.equals("lily_pad")) {
            return pack(MAT_LILY_PAD, 0.58f, 0.0f, 0.60f);
        }

        // 10. Leaves & canopy foliage.
        if (n.endsWith("_leaves") || n.equals("leaves") || n.equals("azalea_top") || n.equals("azalea_side")
            || n.equals("flowering_azalea_top") || n.equals("flowering_azalea_side")
            || n.equals("mangrove_roots_top") || n.equals("mangrove_roots_side")
            || n.equals("nether_wart_block") || n.equals("bush")) {
            return pack(MAT_LEAVES, 0.62f, 0.0f, 0.75f);
        }

        // 11. Tall two-block plants (bottom / top).
        if (isTallPlant(n)) {
            if (n.endsWith("_top") || n.endsWith("_upper") || n.equals("sunflower_front")
                || n.equals("sunflower_back") || n.contains("_top_stage")) {
                return pack(MAT_PLANT_TALL_TOP, 0.70f, 0.0f, 0.80f);
            }
            return pack(MAT_PLANT_TALL_BOT, 0.72f, 0.0f, 0.80f);
        }

        // 12. Hanging vines & kelp.
        if (n.equals("vine") || n.startsWith("weeping_vines") || n.startsWith("cave_vines")
            || n.equals("hanging_roots") || n.startsWith("pale_hanging_moss")
            || n.equals("kelp") || n.equals("kelp_plant") || n.equals("mangrove_propagule_hanging")
            || n.equals("pale_moss_carpet_side_small") || n.equals("pale_moss_carpet_side_tall")) {
            return pack(MAT_VINE_HANGING, 0.68f, 0.0f, 0.70f);
        }

        // 13. Crops.
        if (n.startsWith("wheat_stage") || n.startsWith("carrots_stage") || n.startsWith("potatoes_stage")
            || n.startsWith("beetroots_stage") || n.startsWith("nether_wart_stage")
            || n.startsWith("torchflower_crop_stage") || n.startsWith("pitcher_crop_")
            || n.startsWith("melon_stem") || n.startsWith("pumpkin_stem")
            || n.startsWith("attached_melon_stem") || n.startsWith("attached_pumpkin_stem")
            || n.startsWith("cocoa_stage")) {
            return pack(MAT_CROP, 0.72f, 0.0f, 0.70f);
        }

        // 14. Short plants, flowers, saplings, seagrass, mushrooms, sugar cane.
        if (n.equals("short_grass") || n.equals("grass") || n.equals("fern") || n.equals("dead_bush")
            || n.equals("short_dry_grass") || n.equals("tall_dry_grass")
            || n.endsWith("_sapling") || n.equals("mangrove_propagule") || n.equals("azalea_plant")
            || n.equals("dandelion") || n.equals("poppy") || n.equals("blue_orchid")
            || n.equals("allium") || n.equals("azure_bluet") || n.endsWith("_tulip")
            || n.equals("oxeye_daisy") || n.equals("cornflower") || n.equals("lily_of_the_valley") || n.equals("torchflower")
            || n.equals("wither_rose") || n.equals("closed_eyeblossom") || n.equals("cactus_flower")
            || n.equals("seagrass") || n.startsWith("sweet_berry_bush")
            || n.equals("nether_sprouts") || n.equals("crimson_roots") || n.equals("crimson_roots_pot")
            || n.equals("warped_roots_pot") || n.equals("red_mushroom") || n.equals("brown_mushroom")
            || n.equals("sugar_cane") || n.startsWith("small_dripleaf") || n.startsWith("big_dripleaf")
            || n.equals("bamboo_stage0") || n.equals("bamboo_singleleaf")
            || n.equals("bamboo_small_leaves") || n.equals("bamboo_large_leaves")
            || n.equals("cobweb") || (n.contains("coral") && !n.contains("block") && !n.startsWith("dead_"))
            || n.endsWith("_flower")) {
            return pack(MAT_PLANT_SHORT, 0.70f, 0.0f, 0.80f);
        }

        // 15. Snow.
        if (n.equals("snow") || n.equals("powder_snow") || n.endsWith("_snow")) {
            return pack(MAT_SNOW, 0.65f, 0.0f, 0.65f);
        }

        // 16. Crystals & gems (before metals/stone).
        if (n.equals("diamond_block") || n.equals("emerald_block") || n.equals("amethyst_block")
            || n.equals("budding_amethyst") || n.equals("lapis_block") || n.equals("obsidian")
            || n.startsWith("enchanting_table")) {
            float em = n.contains("amethyst") ? 0.18f : 0.0f;
            return pack(MAT_CRYSTAL, n.equals("obsidian") ? 0.18f : 0.15f, 0.15f, em);
        }

        // 17. Gold & copper metals.
        if (n.equals("gold_block") || n.equals("raw_gold_block") || n.equals("gilded_blackstone")
            || n.startsWith("bell_") || n.equals("bell") || n.equals("light_weighted_pressure_plate")
            || n.contains("copper")) {
            if (n.contains("oxidized")) {
                return pack(MAT_STONE, 0.68f, 0.20f, 0.0f);
            }
            if (n.contains("weathered")) {
                return pack(MAT_GOLD_COPPER, 0.52f, 0.52f, 0.0f);
            }
            if (n.contains("exposed")) {
                return pack(MAT_GOLD_COPPER, 0.36f, 0.78f, 0.0f);
            }
            if (n.equals("gilded_blackstone")) {
                return pack(MAT_GOLD_COPPER, 0.42f, 0.55f, 0.0f);
            }
            if (n.equals("raw_gold_block") || n.equals("raw_copper_block")) {
                return pack(MAT_GOLD_COPPER, 0.45f, 0.78f, 0.0f);
            }
            return pack(MAT_GOLD_COPPER, 0.24f, 0.94f, 0.0f);
        }

        // 18. Iron, netherite, & industrial metals.
        if (n.equals("iron_block") || n.equals("raw_iron_block") || n.startsWith("iron_door")
            || n.equals("iron_trapdoor") || n.equals("iron_bars") || n.equals("netherite_block")
            || n.startsWith("anvil") || n.equals("chipped_anvil_top") || n.equals("damaged_anvil_top")
            || n.startsWith("cauldron") || n.equals("chain") || n.equals("iron_chain")
            || n.equals("rail") || n.equals("rail_corner") || n.endsWith("_rail")
            || n.startsWith("hopper") || n.startsWith("lodestone") || n.equals("lightning_rod")
            || n.equals("heavy_core") || n.equals("spawner") || n.equals("stonecutter_saw")
            || n.startsWith("piston_top") || n.startsWith("smithing_table_top")
            || n.endsWith("_metal") || n.endsWith("_steel_block") || n.endsWith("_ingot_block")) {
            float rough = n.equals("netherite_block") ? 0.34f
                : (n.equals("raw_iron_block") ? 0.48f : 0.28f);
            return pack(MAT_METAL, rough, 0.88f, 0.0f);
        }

        // 19. Polished stone, quartz, glazed terracotta, prismarine, purpur.
        if (n.startsWith("polished_") || n.contains("quartz") || n.endsWith("_glazed_terracotta")
            || n.contains("prismarine") || n.startsWith("purpur") || n.equals("smooth_stone")
            || n.equals("smooth_stone_slab_side") || n.equals("smooth_basalt")
            || n.equals("calcite") || n.startsWith("bone_block") || n.startsWith("resin_brick")
            || n.equals("resin_block") || n.equals("chiseled_resin_bricks")) {
            return pack(MAT_POLISHED, n.endsWith("_glazed_terracotta") ? 0.24f : 0.32f, 0.0f, 0.0f);
        }

        // 20. Sand, gravel, sandstone, soul sand/soil, clay.
        if (n.equals("sand") || n.equals("red_sand") || n.startsWith("suspicious_sand")
            || n.equals("gravel") || n.startsWith("suspicious_gravel")
            || n.contains("sandstone") || n.equals("soul_sand") || n.equals("soul_soil")
            || n.equals("clay") || n.endsWith("_concrete_powder")) {
            return pack(MAT_SAND, n.contains("smooth_") ? 0.62f : 0.86f, 0.0f, 0.0f);
        }

        // 21. Soft / matte / fabric / terracotta / organic blocks.
        if (n.endsWith("_wool") || n.endsWith("_carpet") || n.startsWith("hay_block")
            || n.equals("sponge") || n.equals("wet_sponge") || n.endsWith("terracotta")
            || n.endsWith("_bed") || n.contains("candle") || n.equals("honeycomb_block")
            || n.startsWith("dried_kelp") || n.startsWith("target_") || n.startsWith("cake_")
            || n.endsWith("_mushroom_block") || n.equals("mushroom_stem")
            || n.startsWith("pumpkin") || n.startsWith("carved_pumpkin") || n.startsWith("melon_")
            || n.startsWith("cactus_") || n.endsWith("_shulker_box") || n.equals("shulker_box")) {
            float sss = (n.contains("candle") || n.equals("honeycomb_block")) ? 0.50f : 0.20f;
            float rough = n.equals("wet_sponge") ? 0.55f : (n.endsWith("terracotta") ? 0.88f : 0.94f);
            return pack(MAT_SOFT, rough, 0.0f, sss);
        }

        // 22. Wood, planks, logs, bamboo, wooden workstations.
        if (n.endsWith("_planks") || n.contains("_log") || n.endsWith("_wood")
            || n.contains("_stem") || n.contains("_hyphae") || n.startsWith("stripped_")
            || n.startsWith("bamboo") || n.contains("bookshelf") || n.startsWith("crafting_table")
            || n.startsWith("barrel") || n.startsWith("composter") || n.startsWith("lectern")
            || n.startsWith("loom") || n.startsWith("cartography_table") || n.startsWith("fletching_table")
            || n.startsWith("beehive") || n.startsWith("bee_nest") || n.startsWith("jukebox")
            || n.equals("note_block") || n.equals("ladder") || n.startsWith("scaffolding")
            || n.contains("_door_") || n.endsWith("_trapdoor") || n.startsWith("chiseled_bookshelf")
            || n.equals("creaking_heart") || n.equals("creaking_heart_top")) {
            return pack(MAT_WOOD, n.endsWith("_planks") ? 0.70f : 0.78f, 0.0f, 0.0f);
        }

        // 23. Stone, cobble, deepslate, bricks, concrete, rock variants.
        if (n.contains("stone") || n.contains("cobble") || n.contains("deepslate")
            || n.contains("brick") || n.endsWith("_concrete") || n.contains("andesite")
            || n.contains("granite") || n.contains("diorite") || n.contains("tuff")
            || n.contains("basalt") || n.contains("blackstone") || n.contains("netherrack")
            || n.contains("bedrock") || n.contains("dripstone") || n.contains("end_stone")
            || n.contains("furnace") || n.contains("smoker") || n.contains("dispenser")
            || n.contains("dropper") || n.contains("observer") || n.contains("piston")
            || n.equals("coal_block") || n.contains("coral_block") || n.startsWith("dead_")) {
            return pack(MAT_STONE, n.endsWith("_concrete") ? 0.72f : 0.78f, 0.0f, 0.0f);
        }

        return DEFAULT_PACKED;
    }

    private static boolean isTallPlant(String n) {
        return n.startsWith("tall_grass_") || n.startsWith("large_fern_")
            || n.startsWith("rose_bush_") || n.startsWith("peony_")
            || n.startsWith("lilac_") || n.startsWith("sunflower_")
            || n.startsWith("pitcher_plant_") || n.startsWith("tall_seagrass_");
    }

    private static int pack(int matId, float rough, float metal, float emOrSss) {
        int r = clamp(matId, 0, 255);
        int g = clamp(Math.round(Math.max(0.04f, Math.min(1.0f, rough)) * 255.0f), 0, 255);
        int b = clamp(Math.round(Math.max(0.0f, Math.min(1.0f, metal)) * 255.0f), 0, 255);
        int a = clamp(Math.round(Math.max(0.0f, Math.min(1.0f, emOrSss)) * 255.0f), 0, 255);
        return r | (g << 8) | (b << 16) | (a << 24);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    private void closeGpu() {
        if (lutView != null && !lutView.isClosed()) {
            lutView.close();
        }
        lutView = null;
        if (lutTex != null && !lutTex.isClosed()) {
            lutTex.close();
        }
        lutTex = null;
        gpuLutW = 0;
        gpuLutH = 0;
    }

    @Override
    public void close() {
        closeGpu();
        uploadedSeq = -1L;
    }
}