package com.marrow.mc264;

import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.LayeredModelCodec.ItemLayerSpec;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.platform.Transparency;
import com.mojang.datafixers.util.Either;
import com.mojang.math.Quadrant;
import com.mojang.math.Transformation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.ints.IntList;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.client.resources.model.cuboid.ItemTransforms;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.data.AtlasIds;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Dynamic, lazily baked, per-stack {@code "type": "marrow:layered_item"} {@link ItemModel} for
 * modular tools, parts, and multi-overlay items on standalone Minecraft {@code 26.4.1}
 * (Renderpearl-only, zero OpenGL, zero ABI opcodes).
 *
 * <p>Reads {@value LayeredModelCodec#KEY_ITEM_LAYERS} (and optional
 * {@value LayeredModelCodec#KEY_ITEM_LAYERS_LARGE} for large in-hand contexts) from
 * {@link DataComponents#CUSTOM_DATA}, accepting either a direct NBT string tag or a canonical
 * {@code MCP1} UTF-8 entry inside {@code marrow:mcp1}. Each layer specifies a sprite ID, ARGB tint,
 * emissive luminosity ({@code 0..15}), pixel offset, and flags. Baked quads are extruded using
 * vanilla {@link FaceBakery} with per-layer Z/edge expansion to prevent Z-fighting, cached in a
 * bounded LRU, and invalidated on {@code F3+T} resource reload and client registry swap.
 */
public final class Mc264LayeredItemModel implements ItemModel {
    /** Registry ID for this {@link ItemModel} type. */
    public static final Identifier MODEL_TYPE_ID = Identifier.fromNamespaceAndPath("marrow", "layered_item");
    /** Default base model used for display transforms and GUI lighting when {@code base} is omitted. */
    public static final Identifier DEFAULT_BASE_MODEL = Identifier.withDefaultNamespace("item/generated");

    /** Maximum cached baked layer-stack variants across all {@code marrow:layered_item} models. */
    public static final int MAX_BAKED_CACHE = 2048;
    /** Maximum cached per-sprite extruded side-edge lists. */
    public static final int MAX_EDGE_CACHE = 2048;
    /** Maximum sprite dimension (pixels) scanned pixel-by-pixel for side-edge extrusion. */
    private static final int MAX_EXTRUDE_DIM = 256;
    private static final int PARSED_CACHE_SLOTS = 512;
    private static final int PARSED_CACHE_MASK = PARSED_CACHE_SLOTS - 1;

    private static final float MIN_Z = 7.5f;
    private static final float MAX_Z = 8.5f;
    private static final float FACE_INSET = 0.01f;
    private static final float LAYER_OFFSET = 0.004f;
    private static final float UV_SHRINK = 0.01f;
    private static final CuboidFace.UVs SOUTH_UVS = new CuboidFace.UVs(0.0f, 0.0f, 16.0f, 16.0f);
    private static final CuboidFace.UVs NORTH_UVS = new CuboidFace.UVs(16.0f, 0.0f, 0.0f, 16.0f);

    private static final Set<ItemDisplayContext> DEFAULT_LARGE_CONTEXTS = Collections.unmodifiableSet(
        EnumSet.of(
            ItemDisplayContext.FIRST_PERSON_LEFT_HAND,
            ItemDisplayContext.FIRST_PERSON_RIGHT_HAND,
            ItemDisplayContext.THIRD_PERSON_LEFT_HAND,
            ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
            ItemDisplayContext.HEAD
        )
    );

    private static final ModelBaker.Interner NO_OP_INTERNER = new ModelBaker.Interner() {
        @Override
        public Vector3fc vector(Vector3fc v) {
            return new Vector3f(v);
        }

        @Override
        public BakedQuad.MaterialInfo materialInfo(BakedQuad.MaterialInfo info) {
            return info;
        }
    };

    private static final AtomicInteger RELOAD_GEN = new AtomicInteger(1);

    private static final Map<BakeKey, BakedVariant> BAKED_CACHE =
        Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<BakeKey, BakedVariant> eldest) {
                return size() > MAX_BAKED_CACHE;
            }
        });

    private static final Map<EdgeKey, List<SideSpan>> EDGE_CACHE =
        Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<EdgeKey, List<SideSpan>> eldest) {
                return size() > MAX_EDGE_CACHE;
            }
        });

    private static final AtomicReferenceArray<ParsedSlot> PARSED_CACHE =
        new AtomicReferenceArray<>(PARSED_CACHE_SLOTS);

    /** Side-face orientation matching vanilla {@code ItemModelGenerator.SideDirection}. */
    enum SideDir {
        UP(Direction.UP, true),
        DOWN(Direction.DOWN, true),
        LEFT(Direction.EAST, false),
        RIGHT(Direction.WEST, false);

        final Direction bakeDir;
        final boolean horizontal;

        SideDir(Direction bakeDir, boolean horizontal) {
            this.bakeDir = bakeDir;
            this.horizontal = horizontal;
        }
    }

    /** One merged opaque-to-transparent edge span in sprite pixel coordinates (inclusive). */
    record SideSpan(SideDir dir, int startX, int startY, int endX, int endY) {}

    private record EdgeKey(int gen, Identifier atlas, Identifier sprite) {}

    private record BakeKey(
        int gen,
        List<ItemLayerSpec> layers,
        int scaleBits,
        int offXBits,
        int offYBits
    ) {}

    private record AtlasBatch(
        ItemQuads quads,
        int[] tints,
        Supplier<Vector3fc[]> extents,
        Material.Baked particle,
        boolean animated
    ) {}

    private record BakedVariant(List<AtlasBatch> batches, boolean animated) {
        static final BakedVariant EMPTY = new BakedVariant(List.of(), false);
    }

    private record ParsedLayers(
        boolean hasSmall,
        List<ItemLayerSpec> small,
        boolean hasLarge,
        List<ItemLayerSpec> large
    ) {
        static final ParsedLayers EMPTY = new ParsedLayers(false, List.of(), false, List.of());
    }

    private record ParsedSlot(
        WeakReference<CustomData> ref,
        long keyHash,
        long largeKeyHash,
        ParsedLayers parsed
    ) {}

    private record DisplayProps(boolean usesBlockLight, ItemTransforms transforms, Material.Baked fallbackParticle) {}

    private final DisplayProps baseProps;
    private final DisplayProps largeProps;
    private final Set<ItemDisplayContext> largeContexts;
    private final float largeScale;
    private final float largeOffsetX;
    private final float largeOffsetY;
    private final String key;
    private final long keyHash;
    private final String largeKey;
    private final long largeKeyHash;
    private final List<ItemLayerSpec> defaultLayers;
    private final List<ItemLayerSpec> defaultLargeLayers;
    private final Matrix4fc transformation;

    Mc264LayeredItemModel(
        DisplayProps baseProps,
        DisplayProps largeProps,
        Set<ItemDisplayContext> largeContexts,
        float largeScale,
        float largeOffsetX,
        float largeOffsetY,
        String key,
        String largeKey,
        List<ItemLayerSpec> defaultLayers,
        List<ItemLayerSpec> defaultLargeLayers,
        Matrix4fc transformation
    ) {
        this.baseProps = baseProps;
        this.largeProps = largeProps != null ? largeProps : baseProps;
        this.largeContexts = largeContexts;
        this.largeScale = clampScale(largeScale);
        this.largeOffsetX = LayeredModelCodec.clampOffset(largeOffsetX);
        this.largeOffsetY = LayeredModelCodec.clampOffset(largeOffsetY);
        this.key = key;
        this.keyHash = Xxh64.hash(key);
        this.largeKey = largeKey;
        this.largeKeyHash = Xxh64.hash(largeKey);
        this.defaultLayers = List.copyOf(defaultLayers);
        this.defaultLargeLayers = List.copyOf(defaultLargeLayers);
        this.transformation = transformation;
    }

    /** Registers {@code marrow:layered_item} in {@code ItemModels.bootstrap}. */
    public static void register(WritableRegistry<MapCodec<? extends ItemModel.Unbaked>> registry) {
        if (registry == null) return;
        Registry.register(registry, MODEL_TYPE_ID, Unbaked.MAP_CODEC);
    }

    /** Clears all baked quad, sprite-edge, and parsed {@code CustomData} caches on reload or reset. */
    public static void onModelsReloaded() {
        RELOAD_GEN.incrementAndGet();
        BAKED_CACHE.clear();
        EDGE_CACHE.clear();
        for (int i = 0; i < PARSED_CACHE_SLOTS; i++) {
            PARSED_CACHE.set(i, null);
        }
    }

    /** Returns the current reload generation (for tests and diagnostics). */
    public static int reloadGeneration() {
        return RELOAD_GEN.get();
    }

    /** Returns the number of currently cached baked variants (for tests and diagnostics). */
    public static int bakedCacheSize() {
        return BAKED_CACHE.size();
    }

    static float clampScale(float s) {
        if (!Float.isFinite(s)) return 1.0f;
        if (s < 0.25f) return 0.25f;
        return Math.min(s, 4.0f);
    }

    /** Returns the default large-model display contexts (non-GUI, non-ground, non-fixed, non-shelf). */
    public static Set<ItemDisplayContext> defaultLargeContexts() {
        return DEFAULT_LARGE_CONTEXTS;
    }

    /** Selects the active layer list and whether large display transforms apply. */
    static SelectedLayers selectLayers(
        boolean isLargeCtx,
        boolean hasSmall,
        List<ItemLayerSpec> small,
        boolean hasLarge,
        List<ItemLayerSpec> large,
        List<ItemLayerSpec> defaultSmall,
        List<ItemLayerSpec> defaultLarge
    ) {
        if (isLargeCtx) {
            if (hasLarge && !large.isEmpty()) {
                return new SelectedLayers(filterByContext(large, true), true);
            }
            if (hasSmall) {
                if (containsFlag(small, LayeredModelCodec.ITEM_FLAG_LARGE_ONLY)) {
                    return new SelectedLayers(filterByContext(small, true), true);
                }
                return new SelectedLayers(filterByContext(small, false), false);
            }
            if (!defaultLarge.isEmpty()) {
                return new SelectedLayers(filterByContext(defaultLarge, true), true);
            }
            if (containsFlag(defaultSmall, LayeredModelCodec.ITEM_FLAG_LARGE_ONLY)) {
                return new SelectedLayers(filterByContext(defaultSmall, true), true);
            }
            return new SelectedLayers(filterByContext(defaultSmall, false), false);
        }
        if (hasSmall) {
            return new SelectedLayers(filterByContext(small, false), false);
        }
        return new SelectedLayers(filterByContext(defaultSmall, false), false);
    }

    record SelectedLayers(List<ItemLayerSpec> layers, boolean useLarge) {}

    private static boolean containsFlag(List<ItemLayerSpec> list, int flag) {
        for (int i = 0; i < list.size(); i++) {
            if ((list.get(i).flags() & flag) != 0) return true;
        }
        return false;
    }

    private static List<ItemLayerSpec> filterByContext(List<ItemLayerSpec> list, boolean large) {
        int dropFlag = large ? LayeredModelCodec.ITEM_FLAG_SMALL_ONLY : LayeredModelCodec.ITEM_FLAG_LARGE_ONLY;
        if (!containsFlag(list, dropFlag)) return list;
        ArrayList<ItemLayerSpec> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            ItemLayerSpec s = list.get(i);
            if ((s.flags() & dropFlag) == 0) out.add(s);
        }
        return out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
    }

    /**
     * Reads a UTF-8 layer payload from {@code tag}, checking a direct string key first and then
     * the canonical {@code MCP1} envelope in {@code marrow:mcp1}.
     */
    static String readCustomDataString(CompoundTag tag, String key, long keyHash) {
        if (tag == null || key == null || key.isEmpty()) return null;
        Optional<String> direct = tag.getString(key);
        if (direct.isPresent()) {
            String s = direct.get();
            return s.length() <= LayeredModelCodec.MAX_PAYLOAD_BYTES ? s : null;
        }
        Optional<byte[]> rawOpt = tag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
        if (rawOpt.isEmpty()) return null;
        byte[] raw = rawOpt.get();
        int[] span = Mc264ItemComponents.findCanonicalEntrySpan(raw, keyHash);
        if (span == null || span[1] > LayeredModelCodec.MAX_PAYLOAD_BYTES) return null;
        return new String(raw, span[0], span[1], java.nio.charset.StandardCharsets.UTF_8);
    }

    private ParsedLayers extractLayers(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return ParsedLayers.EMPTY;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) return ParsedLayers.EMPTY;
        int slotIdx = System.identityHashCode(cd) & PARSED_CACHE_MASK;
        ParsedSlot cached = PARSED_CACHE.get(slotIdx);
        if (cached != null && cached.ref().get() == cd
            && cached.keyHash() == this.keyHash && cached.largeKeyHash() == this.largeKeyHash) {
            return cached.parsed();
        }
        CompoundTag tag = cd.copyTag();
        String smallRaw = readCustomDataString(tag, this.key, this.keyHash);
        String largeRaw = readCustomDataString(tag, this.largeKey, this.largeKeyHash);
        boolean hasSmall = smallRaw != null && !smallRaw.isBlank();
        boolean hasLarge = largeRaw != null && !largeRaw.isBlank();
        ParsedLayers parsed = (!hasSmall && !hasLarge)
            ? ParsedLayers.EMPTY
            : new ParsedLayers(
                hasSmall,
                hasSmall ? LayeredModelCodec.parseItemLayers(smallRaw) : List.of(),
                hasLarge,
                hasLarge ? LayeredModelCodec.parseItemLayers(largeRaw) : List.of()
            );
        PARSED_CACHE.set(slotIdx, new ParsedSlot(new WeakReference<>(cd), this.keyHash, this.largeKeyHash, parsed));
        return parsed;
    }

    @Override
    public void update(
        ItemStackRenderState state,
        ItemStack stack,
        ItemModelResolver resolver,
        ItemDisplayContext displayContext,
        ClientLevel level,
        ItemOwner owner,
        int seed
    ) {
        ParsedLayers parsed = extractLayers(stack);
        boolean isLargeCtx = displayContext != null && this.largeContexts.contains(displayContext);
        SelectedLayers sel = selectLayers(
            isLargeCtx,
            parsed.hasSmall(), parsed.small(),
            parsed.hasLarge(), parsed.large(),
            this.defaultLayers, this.defaultLargeLayers
        );
        state.appendModelIdentityElement(this);
        if (sel.layers().isEmpty()) {
            return;
        }
        float scale = sel.useLarge() ? this.largeScale : 1.0f;
        float ox = sel.useLarge() ? this.largeOffsetX : 0.0f;
        float oy = sel.useLarge() ? this.largeOffsetY : 0.0f;
        int gen = RELOAD_GEN.get();
        BakeKey bakeKey = new BakeKey(
            gen, sel.layers(),
            Float.floatToIntBits(scale),
            Float.floatToIntBits(ox),
            Float.floatToIntBits(oy)
        );
        state.appendModelIdentityElement(bakeKey);
        if (sel.useLarge()) {
            state.appendModelIdentityElement(Boolean.TRUE);
        }

        BakedVariant variant = getOrBake(bakeKey, scale, ox, oy);
        if (variant == null || variant.batches().isEmpty()) {
            return;
        }
        DisplayProps props = sel.useLarge() ? this.largeProps : this.baseProps;
        boolean foil = stack.hasFoil();
        if (foil) {
            state.setAnimated();
            state.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
        }
        for (int i = 0; i < variant.batches().size(); i++) {
            AtlasBatch batch = variant.batches().get(i);
            ItemStackRenderState.LayerRenderState layer = state.newLayer();
            if (foil) {
                layer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
            }
            if (batch.tints().length > 0) {
                IntList tl = layer.tintLayers();
                for (int c : batch.tints()) tl.add(c);
            }
            layer.setExtents(batch.extents());
            layer.setLocalTransform(this.transformation);
            layer.setUsesBlockLight(props.usesBlockLight());
            layer.setParticleMaterial(batch.particle() != null ? batch.particle() : props.fallbackParticle());
            layer.setItemTransform(props.transforms().getTransform(displayContext));
            layer.setQuads(batch.quads());
        }
        if (variant.animated()) {
            state.setAnimated();
        }
    }

    private static BakedVariant getOrBake(BakeKey key, float scale, float baseOffX, float baseOffY) {
        BakedVariant cached = BAKED_CACHE.get(key);
        if (cached != null) return cached;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        AtlasManager am = mc.getAtlasManager();
        if (am == null) return null;
        TextureAtlas itemAtlas;
        TextureAtlas blockAtlas;
        try {
            itemAtlas = am.getAtlasOrThrow(AtlasIds.ITEMS);
            blockAtlas = am.getAtlasOrThrow(AtlasIds.BLOCKS);
        } catch (RuntimeException ex) {
            return null;
        }
        if (itemAtlas == null || itemAtlas.missingSprite() == null) {
            return null;
        }

        // Keep quads partitioned by atlas so every LayerRenderState uses a single atlas,
        // matching CuboidItemModelWrapper's atlas invariant while allowing block/fluid overlays.
        ArrayList<BakedQuad> itemQuads = null;
        ArrayList<Integer> itemTints = null;
        Material.Baked itemParticle = null;
        boolean itemAnim = false;

        ArrayList<BakedQuad> blockQuads = null;
        ArrayList<Integer> blockTints = null;
        Material.Baked blockParticle = null;
        boolean blockAnim = false;

        boolean[] cacheable = { true };
        List<ItemLayerSpec> specs = key.layers();
        int emittedIndex = 0;
        for (int i = 0; i < specs.size(); i++) {
            ItemLayerSpec spec = specs.get(i);
            Identifier spriteId = Identifier.tryParse(spec.sprite());
            if (spriteId == null) continue;
            TextureAtlasSprite sprite = resolveSprite(spriteId, spec.flags(), itemAtlas, blockAtlas);
            if (sprite == null) continue;
            boolean isBlockAtlas = blockAtlas != null && blockAtlas.location().equals(sprite.atlasLocation());
            boolean forceTrans = spec.isTranslucent();
            Transparency trans = sprite.transparency();
            if (forceTrans) {
                trans = trans.or(Transparency.TRANSLUCENT);
            }
            Material.Baked bakedMat = new Material.Baked(sprite, forceTrans);
            ArrayList<BakedQuad> dstQuads;
            ArrayList<Integer> dstTints;
            if (isBlockAtlas) {
                if (blockQuads == null) {
                    blockQuads = new ArrayList<>();
                    blockTints = new ArrayList<>();
                }
                dstQuads = blockQuads;
                dstTints = blockTints;
                if (blockParticle == null) blockParticle = bakedMat;
            } else {
                if (itemQuads == null) {
                    itemQuads = new ArrayList<>();
                    itemTints = new ArrayList<>();
                }
                dstQuads = itemQuads;
                dstTints = itemTints;
                if (itemParticle == null) itemParticle = bakedMat;
            }
            int tintIndex = -1;
            if (spec.argbTint() != LayeredModelCodec.DEFAULT_TINT) {
                tintIndex = dstTints.size();
                dstTints.add(spec.argbTint());
            }
            Direction shadeOverride = (spec.flags() & LayeredModelCodec.ITEM_FLAG_UNSHADED) != 0
                ? Direction.UP : null;
            BakedQuad.MaterialInfo mi = BakedQuad.MaterialInfo.of(
                bakedMat, trans, tintIndex, shadeOverride, spec.luminosity());
            if ((spec.flags() & LayeredModelCodec.ITEM_FLAG_NO_FOIL) != 0) {
                mi = new BakedQuad.MaterialInfo(
                    mi.sprite(), mi.layer(), mi.itemRenderType(),
                    mi.itemRenderType(), mi.itemRenderType(),
                    mi.tintIndex(), mi.shadeDirectionOverride(), mi.lightEmission());
            }
            boolean extrude = (spec.flags() & LayeredModelCodec.ITEM_FLAG_NO_EXTRUDE) == 0;
            bakeLayerQuads(
                dstQuads, key.gen(), sprite, mi, emittedIndex,
                scale, baseOffX + spec.offsetX(), baseOffY + spec.offsetY(),
                extrude, cacheable
            );
            if (sprite.isAnimated()) {
                if (isBlockAtlas) blockAnim = true;
                else itemAnim = true;
            }
            emittedIndex++;
        }

        ArrayList<AtlasBatch> batches = new ArrayList<>(2);
        if (itemQuads != null && !itemQuads.isEmpty()) {
            batches.add(buildBatch(itemQuads, itemTints, itemParticle, itemAnim));
        }
        if (blockQuads != null && !blockQuads.isEmpty()) {
            batches.add(buildBatch(blockQuads, blockTints, blockParticle, blockAnim));
        }
        BakedVariant result = batches.isEmpty()
            ? BakedVariant.EMPTY
            : new BakedVariant(Collections.unmodifiableList(batches), itemAnim || blockAnim);
        if (cacheable[0] && key.gen() == RELOAD_GEN.get()) {
            BAKED_CACHE.put(key, result);
        }
        return result;
    }

    private static AtlasBatch buildBatch(
        List<BakedQuad> quads, List<Integer> tintList, Material.Baked particle, boolean animated
    ) {
        int[] tints = new int[tintList.size()];
        for (int i = 0; i < tints.length; i++) tints[i] = tintList.get(i);
        Vector3fc[] ext = CuboidItemModelWrapper.computeExtents(quads);
        return new AtlasBatch(ItemQuads.split(quads), tints, () -> ext, particle, animated);
    }

    private static TextureAtlasSprite resolveSprite(
        Identifier id, int flags, TextureAtlas itemAtlas, TextureAtlas blockAtlas
    ) {
        boolean skipMissing = (flags & LayeredModelCodec.ITEM_FLAG_SKIP_MISSING) != 0;
        boolean preferBlock = (flags & LayeredModelCodec.ITEM_FLAG_BLOCK_ATLAS) != 0
            || id.getPath().startsWith("block/")
            || id.getPath().startsWith("fluid/");
        TextureAtlas primary = (preferBlock && blockAtlas != null) ? blockAtlas : itemAtlas;
        TextureAtlas secondary = (primary == itemAtlas) ? blockAtlas : itemAtlas;
        TextureAtlasSprite sp = primary.getSprite(id);
        if (sp != null && sp != primary.missingSprite()) {
            return sp;
        }
        if (secondary != null && secondary.missingSprite() != null) {
            TextureAtlasSprite sp2 = secondary.getSprite(id);
            if (sp2 != null && sp2 != secondary.missingSprite()) {
                return sp2;
            }
        }
        return skipMissing ? null : primary.missingSprite();
    }

    private static float transformCoord(float c, float scale, float offset) {
        return (c - 8.0f) * scale + 8.0f + offset;
    }

    private static void bakeLayerQuads(
        List<BakedQuad> out,
        int gen,
        TextureAtlasSprite sprite,
        BakedQuad.MaterialInfo mi,
        int layerIndex,
        float scale,
        float offX,
        float offY,
        boolean extrude,
        boolean[] cacheable
    ) {
        float expand = LAYER_OFFSET * layerIndex;
        float zFrontMin = MIN_Z + FACE_INSET - expand;
        float zFrontMax = MAX_Z - FACE_INSET + expand;
        float x0 = transformCoord(0.0f, scale, offX);
        float x1 = transformCoord(16.0f, scale, offX);
        float y0 = transformCoord(0.0f, scale, offY);
        float y1 = transformCoord(16.0f, scale, offY);
        Vector3f from = new Vector3f(x0, y0, zFrontMin);
        Vector3f to = new Vector3f(x1, y1, zFrontMax);
        out.add(FaceBakery.bakeQuad(
            NO_OP_INTERNER, from, to, SOUTH_UVS, Quadrant.R0, mi,
            Direction.SOUTH, BlockModelRotation.IDENTITY, null));
        out.add(FaceBakery.bakeQuad(
            NO_OP_INTERNER, from, to, NORTH_UVS, Quadrant.R0, mi,
            Direction.NORTH, BlockModelRotation.IDENTITY, null));

        if (!extrude) return;
        SpriteContents contents = sprite.contents();
        if (contents == null) return;
        int w = contents.width();
        int h = contents.height();
        if (w <= 0 || h <= 0) return;

        List<SideSpan> spans = getOrComputeEdges(gen, sprite, contents, w, h, cacheable);
        if (spans.isEmpty()) return;

        float sx = 16.0f / w;
        float sy = 16.0f / h;
        float zMin = MIN_Z - expand;
        float zMax = MAX_Z + expand;
        for (int i = 0; i < spans.size(); i++) {
            SideSpan span = spans.get(i);
            SideDir sd = span.dir();
            float fx0 = span.startX();
            float fy0 = span.startY();
            float fx1 = span.endX();
            float fy1 = span.endY();
            float u0 = fx0 + UV_SHRINK;
            float u1 = fx1 + 1.0f - UV_SHRINK;
            float v0;
            float v1;
            if (sd.horizontal) {
                v0 = fy0 + UV_SHRINK;
                v1 = fy1 + 1.0f - UV_SHRINK;
            } else {
                v0 = fy1 + 1.0f - UV_SHRINK;
                v1 = fy0 + UV_SHRINK;
            }
            switch (sd) {
                case UP -> fx1 += 1.0f;
                case DOWN -> {
                    fx1 += 1.0f;
                    fy0 += 1.0f;
                    fy1 += 1.0f;
                }
                case LEFT -> fy1 += 1.0f;
                case RIGHT -> {
                    fx0 += 1.0f;
                    fx1 += 1.0f;
                    fy1 += 1.0f;
                }
            }
            fx0 *= sx;
            fx1 *= sx;
            fy0 *= sy;
            fy1 *= sy;
            float stepX = sd.bakeDir.getStepX() * expand;
            float stepY = sd.bakeDir.getStepY() * expand;
            fx0 -= stepX;
            fx1 -= stepX;
            fy0 = 16.0f - (fy0 - stepY);
            fy1 = 16.0f - (fy1 - stepY);
            fx0 = transformCoord(fx0, scale, offX);
            fx1 = transformCoord(fx1, scale, offX);
            fy0 = transformCoord(fy0, scale, offY);
            fy1 = transformCoord(fy1, scale, offY);
            switch (sd) {
                case UP -> {
                    from.set(fx0, fy0, zMin);
                    to.set(fx1, fy0, zMax);
                }
                case DOWN -> {
                    from.set(fx0, fy1, zMin);
                    to.set(fx1, fy1, zMax);
                }
                case LEFT -> {
                    from.set(fx0, fy0, zMin);
                    to.set(fx0, fy1, zMax);
                }
                case RIGHT -> {
                    from.set(fx1, fy0, zMin);
                    to.set(fx1, fy1, zMax);
                }
            }
            CuboidFace.UVs uvs = new CuboidFace.UVs(u0 * sx, v0 * sy, u1 * sx, v1 * sy);
            out.add(FaceBakery.bakeQuad(
                NO_OP_INTERNER, from, to, uvs, Quadrant.R0, mi,
                sd.bakeDir, BlockModelRotation.IDENTITY, null));
        }
    }

    private static List<SideSpan> getOrComputeEdges(
        int gen, TextureAtlasSprite sprite, SpriteContents contents, int w, int h, boolean[] cacheable
    ) {
        EdgeKey ek = new EdgeKey(gen, sprite.atlasLocation(), contents.name());
        List<SideSpan> cached = EDGE_CACHE.get(ek);
        if (cached != null) return cached;
        if (w > MAX_EXTRUDE_DIM || h > MAX_EXTRUDE_DIM) {
            List<SideSpan> box = List.of(
                new SideSpan(SideDir.UP, 0, 0, w - 1, 0),
                new SideSpan(SideDir.DOWN, 0, h - 1, w - 1, h - 1),
                new SideSpan(SideDir.LEFT, 0, 0, 0, h - 1),
                new SideSpan(SideDir.RIGHT, w - 1, 0, w - 1, h - 1)
            );
            EDGE_CACHE.put(ek, box);
            return box;
        }
        BitSet opaque = new BitSet(w * h);
        try {
            IntList frames = contents.getUniqueFrames();
            int fc = (frames == null || frames.isEmpty()) ? 1 : frames.size();
            for (int fi = 0; fi < fc; fi++) {
                int frame = (frames == null || frames.isEmpty()) ? 0 : frames.getInt(fi);
                for (int y = 0; y < h; y++) {
                    int row = y * w;
                    for (int x = 0; x < w; x++) {
                        if (!opaque.get(row + x) && !contents.isTransparent(frame, x, y)) {
                            opaque.set(row + x);
                        }
                    }
                }
            }
        } catch (IllegalStateException closedDuringReload) {
            cacheable[0] = false;
            return List.of();
        }
        List<SideSpan> spans = computeSideSpans(opaque, w, h);
        if (gen == RELOAD_GEN.get()) {
            EDGE_CACHE.put(ek, spans);
        }
        return spans;
    }

    /** Computes merged horizontal and vertical outer-edge spans from a row-major opacity mask. */
    static List<SideSpan> computeSideSpans(BitSet opaque, int w, int h) {
        if (opaque.isEmpty() || w <= 0 || h <= 0) return List.of();
        ArrayList<SideSpan> out = new ArrayList<>();
        // UP and DOWN runs along each row.
        for (int y = 0; y < h; y++) {
            int upStart = -1;
            int dnStart = -1;
            int row = y * w;
            for (int x = 0; x < w; x++) {
                boolean cur = opaque.get(row + x);
                boolean upEdge = cur && (y == 0 || !opaque.get(row - w + x));
                boolean dnEdge = cur && (y == h - 1 || !opaque.get(row + w + x));
                if (upEdge) {
                    if (upStart < 0) upStart = x;
                } else if (upStart >= 0) {
                    out.add(new SideSpan(SideDir.UP, upStart, y, x - 1, y));
                    upStart = -1;
                }
                if (dnEdge) {
                    if (dnStart < 0) dnStart = x;
                } else if (dnStart >= 0) {
                    out.add(new SideSpan(SideDir.DOWN, dnStart, y, x - 1, y));
                    dnStart = -1;
                }
            }
            if (upStart >= 0) out.add(new SideSpan(SideDir.UP, upStart, y, w - 1, y));
            if (dnStart >= 0) out.add(new SideSpan(SideDir.DOWN, dnStart, y, w - 1, y));
        }
        // LEFT and RIGHT runs along each column.
        for (int x = 0; x < w; x++) {
            int ltStart = -1;
            int rtStart = -1;
            for (int y = 0; y < h; y++) {
                int idx = y * w + x;
                boolean cur = opaque.get(idx);
                boolean ltEdge = cur && (x == 0 || !opaque.get(idx - 1));
                boolean rtEdge = cur && (x == w - 1 || !opaque.get(idx + 1));
                if (ltEdge) {
                    if (ltStart < 0) ltStart = y;
                } else if (ltStart >= 0) {
                    out.add(new SideSpan(SideDir.LEFT, x, ltStart, x, y - 1));
                    ltStart = -1;
                }
                if (rtEdge) {
                    if (rtStart < 0) rtStart = y;
                } else if (rtStart >= 0) {
                    out.add(new SideSpan(SideDir.RIGHT, x, rtStart, x, y - 1));
                    rtStart = -1;
                }
            }
            if (ltStart >= 0) out.add(new SideSpan(SideDir.LEFT, x, ltStart, x, h - 1));
            if (rtStart >= 0) out.add(new SideSpan(SideDir.RIGHT, x, rtStart, x, h - 1));
        }
        return out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
    }

    /** Codec accepting either a signed 32-bit ARGB int or a {@code #RRGGBB}/{@code #AARRGGBB}/{@code 0x...} string. */
    public static final Codec<Integer> ARGB_CODEC = Codec.either(Codec.INT, Codec.STRING).comapFlatMap(
        either -> either.map(
            DataResult::success,
            s -> {
                if (s == null || s.isBlank()) return DataResult.success(LayeredModelCodec.DEFAULT_TINT);
                int parsed = LayeredModelCodec.parseArgb(s, 0x1234_5678);
                if (parsed == 0x1234_5678 && LayeredModelCodec.parseArgb(s, 0x0000_0001) == 0x0000_0001) {
                    return DataResult.error(() -> "Invalid ARGB color: " + s);
                }
                return DataResult.success(parsed);
            }
        ),
        Either::left
    );

    /** JSON representation of one {@code default_layers} / {@code default_large_layers} entry. */
    public record LayerEntry(
        Identifier sprite,
        int tint,
        int luminosity,
        float offsetX,
        float offsetY,
        int flags
    ) {
        public static final Codec<LayerEntry> CODEC = RecordCodecBuilder.create(inst -> inst.group(
            Identifier.CODEC.fieldOf("sprite").forGetter(LayerEntry::sprite),
            ARGB_CODEC.optionalFieldOf("tint", LayeredModelCodec.DEFAULT_TINT).forGetter(LayerEntry::tint),
            Codec.intRange(0, 15).optionalFieldOf("luminosity", 0).forGetter(LayerEntry::luminosity),
            Codec.FLOAT.optionalFieldOf("offset_x", 0.0f).forGetter(LayerEntry::offsetX),
            Codec.FLOAT.optionalFieldOf("offset_y", 0.0f).forGetter(LayerEntry::offsetY),
            Codec.INT.optionalFieldOf("flags", 0).forGetter(LayerEntry::flags)
        ).apply(inst, LayerEntry::new));

        ItemLayerSpec toSpec() {
            return new ItemLayerSpec(sprite.toString(), tint, luminosity, offsetX, offsetY, flags);
        }
    }

    /** Unbaked JSON codec for {@code "type": "marrow:layered_item"}. */
    public record Unbaked(
        Identifier base,
        Optional<Identifier> largeBase,
        Optional<List<ItemDisplayContext>> largeContexts,
        float largeScale,
        List<Float> largeOffset,
        String key,
        String largeKey,
        List<LayerEntry> defaultLayers,
        List<LayerEntry> defaultLargeLayers,
        Optional<Transformation> transformation
    ) implements ItemModel.Unbaked {
        public static final MapCodec<Unbaked> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
            Identifier.CODEC.optionalFieldOf("base", DEFAULT_BASE_MODEL).forGetter(Unbaked::base),
            Identifier.CODEC.optionalFieldOf("large_base").forGetter(Unbaked::largeBase),
            ItemDisplayContext.CODEC.listOf().optionalFieldOf("large_contexts").forGetter(Unbaked::largeContexts),
            Codec.FLOAT.optionalFieldOf("large_scale", 1.0f).forGetter(Unbaked::largeScale),
            Codec.FLOAT.listOf().optionalFieldOf("large_offset", List.of()).forGetter(Unbaked::largeOffset),
            Codec.STRING.optionalFieldOf("key", LayeredModelCodec.KEY_ITEM_LAYERS).forGetter(Unbaked::key),
            Codec.STRING.optionalFieldOf("large_key", LayeredModelCodec.KEY_ITEM_LAYERS_LARGE).forGetter(Unbaked::largeKey),
            LayerEntry.CODEC.listOf().optionalFieldOf("default_layers", List.of()).forGetter(Unbaked::defaultLayers),
            LayerEntry.CODEC.listOf().optionalFieldOf("default_large_layers", List.of()).forGetter(Unbaked::defaultLargeLayers),
            Transformation.EXTENDED_CODEC.optionalFieldOf("transformation").forGetter(Unbaked::transformation)
        ).apply(inst, Unbaked::new));

        @Override
        public void resolveDependencies(ResolvableModel.Resolver resolver) {
            resolver.markDependency(this.base);
            this.largeBase.ifPresent(resolver::markDependency);
        }

        private static DisplayProps resolveDisplayProps(ModelBaker baker, Identifier modelId) {
            ResolvedModel resolved = baker.getModel(modelId);
            boolean usesBlockLight = resolved.getTopGuiLight().lightLikeBlock();
            ItemTransforms transforms = resolved.getTopTransforms();
            // Only resolve an explicit particle slot so template parents like minecraft:item/handheld
            // (which reference #layer0 without defining it) do not emit missing-texture warnings.
            Material.Baked particle = null;
            TextureSlots slots = resolved.getTopTextureSlots();
            if (slots != null && slots.getMaterial("particle") != null) {
                particle = resolved.resolveParticleMaterial(slots, baker);
            }
            return new DisplayProps(usesBlockLight, transforms, particle);
        }

        private static List<ItemLayerSpec> toSpecs(List<LayerEntry> entries) {
            if (entries == null || entries.isEmpty()) return List.of();
            int n = Math.min(entries.size(), LayeredModelCodec.MAX_ITEM_LAYERS);
            ArrayList<ItemLayerSpec> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(entries.get(i).toSpec());
            }
            return Collections.unmodifiableList(out);
        }

        @Override
        public ItemModel bake(ItemModel.BakingContext ctx, Matrix4fc parentTransform) {
            ModelBaker baker = ctx.blockModelBaker();
            DisplayProps bp = resolveDisplayProps(baker, this.base);
            DisplayProps lp = this.largeBase.map(id -> resolveDisplayProps(baker, id)).orElse(bp);
            Set<ItemDisplayContext> ctxs;
            if (this.largeContexts.isPresent()) {
                List<ItemDisplayContext> raw = this.largeContexts.get();
                ctxs = raw.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(raw));
            } else {
                ctxs = DEFAULT_LARGE_CONTEXTS;
            }
            float lox = this.largeOffset.size() >= 1 ? this.largeOffset.get(0) : 0.0f;
            float loy = this.largeOffset.size() >= 2 ? this.largeOffset.get(1) : 0.0f;
            String k = (this.key == null || this.key.isBlank()) ? LayeredModelCodec.KEY_ITEM_LAYERS : this.key;
            String lk = (this.largeKey == null || this.largeKey.isBlank()) ? LayeredModelCodec.KEY_ITEM_LAYERS_LARGE : this.largeKey;
            Matrix4fc xform = Transformation.compose(parentTransform, this.transformation);
            return new Mc264LayeredItemModel(
                bp, lp, ctxs, this.largeScale, lox, loy, k, lk,
                toSpecs(this.defaultLayers), toSpecs(this.defaultLargeLayers), xform
            );
        }

        @Override
        public MapCodec<Unbaked> type() {
            return MAP_CODEC;
        }
    }
}
