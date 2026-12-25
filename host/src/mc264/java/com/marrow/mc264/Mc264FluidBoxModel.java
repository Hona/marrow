package com.marrow.mc264;

import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.platform.Transparency;
import com.mojang.math.Quadrant;
import com.mojang.math.Transformation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.ModelRenderProperties;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Declarative, zero-FFM, Renderpearl-native {@link ItemModel} registered as both
 * {@code marrow:fluid_box} (for composing inside {@code minecraft:composite}) and
 * {@code marrow:fluid_tank} (standalone with an optional {@code "base"} block model).
 *
 * <p>Reads stored fluid ID/hash and amount from {@link DataComponents#CUSTOM_DATA} (direct NBT keys
 * or canonical {@code marrow:mcp1} entries), resolves the baked {@link FluidModel} from
 * {@link Mc264FluidsClient#onBakeFluidModels}, and renders a 6-face axis-aligned fluid cuboid
 * scaled by {@code amount / capacity} (quantized to {@value #FILL_STEPS} steps and cached in a
 * bounded LRU invalidated on every model reload).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264FluidBoxModel {
    /** Number of discrete fill-height steps cached per fluid ({@code 1..=256}). */
    static final int FILL_STEPS = 256;
    private static final int MAX_CACHE_ENTRIES = 512;
    private static final float MIN_COORD = -16.0f;
    private static final float MAX_COORD = 32.0f;
    private static final List<Float> DEFAULT_FROM = List.of(1.0f, 1.0f, 1.0f);
    private static final List<Float> DEFAULT_TO = List.of(15.0f, 15.0f, 15.0f);

    private static final AtomicLong FLUID_MODEL_EPOCH = new AtomicLong(1L);
    private static volatile Map<Fluid, FluidModel> bakedFluidModels = Map.of();
    private static volatile Map<Long, Fluid> fluidByHash;
    private static volatile int fluidIndexSize = -1;

    private static final ModelBaker.Interner COPY_INTERNER = new ModelBaker.Interner() {
        @Override
        public Vector3fc vector(Vector3fc v) {
            return new Vector3f(v);
        }

        @Override
        public BakedQuad.MaterialInfo materialInfo(BakedQuad.MaterialInfo info) {
            return info;
        }
    };

    private Mc264FluidBoxModel() {}

    /** Registers {@code marrow:fluid_box} and {@code marrow:fluid_tank} into {@code ItemModels}. */
    static void register(WritableRegistry<MapCodec<? extends ItemModel.Unbaked>> registry) {
        if (registry == null) {
            return;
        }
        Registry.register(registry, Identifier.fromNamespaceAndPath("marrow", "fluid_box"), FluidBoxUnbaked.MAP_CODEC);
        Registry.register(registry, Identifier.fromNamespaceAndPath("marrow", "fluid_tank"), FluidTankUnbaked.MAP_CODEC);
    }

    /** Updates the cached {@link FluidModel} map whenever {@code FluidStateModelSet.bake} completes. */
    static void onFluidModelsBaked(Map<Fluid, FluidModel> models) {
        if (models == null || models.isEmpty()) {
            bakedFluidModels = Map.of();
        } else {
            HashMap<Fluid, FluidModel> copy = new HashMap<>(models.size() * 2);
            for (Map.Entry<Fluid, FluidModel> e : models.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    copy.put(e.getKey(), e.getValue());
                }
            }
            bakedFluidModels = Collections.unmodifiableMap(copy);
        }
        fluidByHash = null;
        fluidIndexSize = -1;
        FLUID_MODEL_EPOCH.incrementAndGet();
    }

    /** Quantizes {@code amount / capacity} into {@code 0..=FILL_STEPS} ({@code >= 1} whenever {@code amount > 0}). */
    static int quantizeFillStep(long amount, long capacity) {
        if (amount <= 0L || capacity <= 0L) {
            return 0;
        }
        if (amount >= capacity) {
            return FILL_STEPS;
        }
        double frac = (double) amount / (double) capacity;
        int step = (int) Math.round(frac * FILL_STEPS);
        return Math.max(1, Math.min(FILL_STEPS, step));
    }

    /** Computes {@code [y0, y1]} in model pixels for a quantized fill step and optional top-down gas fill. */
    static float[] computeFillYRange(float fromY, float toY, int step, boolean fillFromTop, float minFillPx) {
        float span = toY - fromY;
        if (step <= 0 || span <= 0.0f) {
            return new float[] { fromY, fromY };
        }
        float frac = Math.max(0.0f, Math.min(1.0f, (float) step / (float) FILL_STEPS));
        float h = Math.max(Math.min(Math.max(0.0f, minFillPx), span), span * frac);
        if (h < 0.001f) {
            h = Math.min(span, 0.001f);
        }
        if (fillFromTop) {
            return new float[] { toY - h, toY };
        }
        return new float[] { fromY, fromY + h };
    }

    /** Computes vanilla-matching clamped {@code 0..16} face UVs for a cuboid face. */
    static CuboidFace.UVs faceUvs(Vector3fc from, Vector3fc to, Direction dir) {
        float x0 = clampUv(from.x());
        float y0 = clampUv(from.y());
        float z0 = clampUv(from.z());
        float x1 = clampUv(to.x());
        float y1 = clampUv(to.y());
        float z1 = clampUv(to.z());
        return switch (dir) {
            case DOWN -> new CuboidFace.UVs(x0, 16.0f - z1, x1, 16.0f - z0);
            case UP -> new CuboidFace.UVs(x0, z0, x1, z1);
            case NORTH -> new CuboidFace.UVs(16.0f - x1, 16.0f - y1, 16.0f - x0, 16.0f - y0);
            case SOUTH -> new CuboidFace.UVs(x0, 16.0f - y1, x1, 16.0f - y0);
            case WEST -> new CuboidFace.UVs(z0, 16.0f - y1, z1, 16.0f - y0);
            case EAST -> new CuboidFace.UVs(16.0f - z1, 16.0f - y1, 16.0f - z0, 16.0f - y0);
        };
    }

    private static float clampUv(float v) {
        return Math.max(0.0f, Math.min(16.0f, v));
    }

    /** Decoded {@code (fluidHash, fluidId, amount, capacityOverride)} from an item's {@code custom_data}. */
    record FluidSpec(long fluidHash, String fluidId, long amount, long capacityOverride) {}

    /**
     * Extracts fluid identity, amount, and optional capacity override from a {@link CompoundTag}
     * (supporting direct NBT tags, compound {@code {id/fluid, amount}}, and {@code marrow:mcp1}
     * entries of 8-byte hash, 12-byte {@code (hash, i32)}, 16-byte {@code (hash, i64)}, or UTF-8 ID).
     */
    static FluidSpec readFluidSpec(CompoundTag tag, String fluidKey, String amountKey, String capacityKey) {
        if (tag == null || fluidKey == null || fluidKey.isEmpty()) {
            return null;
        }
        long fluidHash = 0L;
        String fluidId = "";
        long packedAmount = -1L;

        Tag direct = tag.get(fluidKey);
        if (direct instanceof StringTag st) {
            fluidId = st.value().trim();
        } else if (direct instanceof NumericTag nt) {
            fluidHash = nt.longValue();
        } else if (direct instanceof CompoundTag ct) {
            String sid = ct.getStringOr("id", "");
            if (sid.isEmpty()) {
                sid = ct.getStringOr("fluid", "");
            }
            if (!sid.isEmpty()) {
                fluidId = sid.trim();
            } else {
                Tag ht = ct.get("fluid_hash");
                if (ht == null) ht = ct.get("id");
                if (ht instanceof NumericTag hnt) {
                    fluidHash = hnt.longValue();
                }
            }
            Tag at = ct.get("amount");
            if (at instanceof NumericTag ant) {
                packedAmount = ant.longValue();
            }
        } else {
            Optional<byte[]> rawOpt = tag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
            if (rawOpt.isPresent()) {
                byte[] raw = rawOpt.get();
                int[] span = Mc264ItemComponents.findCanonicalEntrySpan(raw, Xxh64.hash(fluidKey));
                if (span != null && span[1] > 0) {
                    FluidSpec parsed = decodeMcp1FluidEntry(raw, span[0], span[1], amountKey == null || amountKey.isEmpty());
                    if (parsed != null) {
                        fluidHash = parsed.fluidHash();
                        fluidId = parsed.fluidId();
                        packedAmount = parsed.amount();
                    }
                }
            }
        }

        if (fluidHash == 0L && fluidId.isEmpty()) {
            return null;
        }
        long amount = packedAmount;
        if (amountKey != null && !amountKey.isEmpty()) {
            Long av = Mc264ItemDisplay.readNumeric(tag, amountKey);
            if (av != null) {
                amount = av.longValue();
            }
        }
        if (amount <= 0L) {
            return null;
        }
        long capOv = 0L;
        if (capacityKey != null && !capacityKey.isEmpty()) {
            Long cv = Mc264ItemDisplay.readNumeric(tag, capacityKey);
            if (cv != null && cv.longValue() > 0L) {
                capOv = cv.longValue();
            }
        }
        return new FluidSpec(fluidHash, fluidId, amount, capOv);
    }

    /** Decodes a single {@code marrow:mcp1} fluid payload (pure byte helper for unit tests). */
    static FluidSpec decodeMcp1FluidEntry(byte[] raw, int off, int len, boolean allowPackedAmount) {
        if (raw == null || off < 0 || len <= 0 || len > raw.length - off || len > 256) {
            return null;
        }
        if (looksLikeIdentifier(raw, off, len)) {
            String s = new String(raw, off, len, StandardCharsets.UTF_8);
            return new FluidSpec(0L, s, -1L, 0L);
        }
        if (len == 8) {
            return new FluidSpec(le64(raw, off), "", -1L, 0L);
        }
        if (allowPackedAmount && len == 12) {
            return new FluidSpec(le64(raw, off), "", le32(raw, off + 8), 0L);
        }
        if (allowPackedAmount && len == 16) {
            return new FluidSpec(le64(raw, off), "", le64(raw, off + 8), 0L);
        }
        return null;
    }

    private static boolean looksLikeIdentifier(byte[] raw, int off, int len) {
        int colons = 0;
        for (int i = 0; i < len; i++) {
            int c = raw[off + i] & 0xFF;
            if (c == ':') {
                if (i == 0 || i == len - 1 || ++colons > 1) return false;
            } else if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.' || (colons == 1 && c == '/'))) {
                return false;
            }
        }
        return colons == 1;
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFF_FFFFL) | ((le32(d, i + 4) & 0xFFFF_FFFFL) << 32);
    }

    private static Fluid resolveFluid(FluidSpec spec) {
        if (!spec.fluidId().isEmpty()) {
            Identifier id = Identifier.tryParse(spec.fluidId());
            if (id == null || !BuiltInRegistries.FLUID.containsKey(id)) {
                return Fluids.EMPTY;
            }
            Fluid f = BuiltInRegistries.FLUID.getValue(id);
            return f != null ? f : Fluids.EMPTY;
        }
        if (spec.fluidHash() == 0L) {
            return Fluids.EMPTY;
        }
        int sz = BuiltInRegistries.FLUID.size();
        Map<Long, Fluid> idx = fluidByHash;
        if (idx == null || fluidIndexSize != sz) {
            HashMap<Long, Fluid> built = new HashMap<>(Math.max(16, sz * 2));
            for (Fluid f : BuiltInRegistries.FLUID) {
                if (f == null || f == Fluids.EMPTY) continue;
                Identifier id = BuiltInRegistries.FLUID.getKey(f);
                if (id != null) {
                    built.put(Long.valueOf(Xxh64.hash(id.toString())), f);
                }
            }
            idx = built;
            fluidByHash = built;
            fluidIndexSize = sz;
        }
        Fluid hit = idx.get(Long.valueOf(spec.fluidHash()));
        return hit != null ? hit : Fluids.EMPTY;
    }

    private static boolean isGaseous(Fluid fluid) {
        if (fluid instanceof Mc264Fluids.MarrowFlowingFluid mff) {
            return mff.def().isGas() || mff.def().density() < 0;
        }
        return false;
    }

    private static final Codec<List<Float>> VEC3_CODEC = Codec.FLOAT.listOf().validate(list -> {
        if (list.size() != 3) {
            return DataResult.error(() -> "expected 3-element [x, y, z] float list, got " + list.size());
        }
        for (Float f : list) {
            if (f == null || !Float.isFinite(f.floatValue())) {
                return DataResult.error(() -> "fluid box coordinate must be finite");
            }
        }
        return DataResult.success(list);
    });

    /** Shared declarative configuration for {@code marrow:fluid_box} and {@code marrow:fluid_tank}. */
    public record Config(
        Optional<Identifier> base,
        List<Float> from,
        List<Float> to,
        String fluidKey,
        String amountKey,
        String capacityKey,
        long capacity,
        boolean gasFromTop,
        float minFillPx,
        Optional<Transformation> transformation
    ) {
        static final MapCodec<Config> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
            Identifier.CODEC.optionalFieldOf("base").forGetter(Config::base),
            VEC3_CODEC.optionalFieldOf("from", DEFAULT_FROM).forGetter(Config::from),
            VEC3_CODEC.optionalFieldOf("to", DEFAULT_TO).forGetter(Config::to),
            Codec.STRING.optionalFieldOf("fluid_key", "marrow:fluid").forGetter(Config::fluidKey),
            Codec.STRING.optionalFieldOf("amount_key", "").forGetter(Config::amountKey),
            Codec.STRING.optionalFieldOf("capacity_key", "").forGetter(Config::capacityKey),
            Codec.LONG.optionalFieldOf("capacity", 1000L).forGetter(Config::capacity),
            Codec.BOOL.optionalFieldOf("gas_from_top", Boolean.TRUE).forGetter(Config::gasFromTop),
            Codec.FLOAT.optionalFieldOf("min_fill_px", 0.0f).forGetter(Config::minFillPx),
            Transformation.EXTENDED_CODEC.optionalFieldOf("transformation").forGetter(Config::transformation)
        ).apply(inst, Config::new));

        private static Identifier propsModel(Optional<Identifier> base) {
            return base.orElseGet(() -> Identifier.withDefaultNamespace("block/block"));
        }

        void resolveDependencies(ResolvableModel.Resolver resolver) {
            resolver.markDependency(propsModel(this.base));
        }

        ItemModel bake(ItemModel.BakingContext ctx, Matrix4fc parentTransform) {
            ModelBaker baker = ctx.blockModelBaker();
            ResolvedModel resolved = baker.getModel(propsModel(this.base));
            ModelRenderProperties props;
            ItemQuads baseQuads = null;
            boolean baseAnimated = false;
            Supplier<Vector3fc[]> baseExtents = null;
            if (this.base.isPresent()) {
                TextureSlots texSlots = resolved.getTopTextureSlots();
                props = ModelRenderProperties.fromResolvedModel(baker, resolved, texSlots);
                QuadCollection qc = resolved.bakeTopGeometry(texSlots, baker, BlockModelRotation.IDENTITY);
                List<BakedQuad> all = qc.getAll();
                baseQuads = ItemQuads.split(all);
                baseAnimated = qc.hasMaterialFlag(BakedQuad.FLAG_ANIMATED);
                Vector3fc[] ext = CuboidItemModelWrapper.computeExtents(all);
                baseExtents = () -> ext;
            } else {
                // minecraft:block/block defines no #particle texture; avoid resolveParticleMaterial
                // warning and supply the fluid's own stillMaterial on the fluid layer instead.
                props = new ModelRenderProperties(
                    resolved.getTopGuiLight().lightLikeBlock(), null, resolved.getTopTransforms());
            }
            float fx = Math.clamp(this.from.get(0), MIN_COORD, MAX_COORD);
            float fy = Math.clamp(this.from.get(1), MIN_COORD, MAX_COORD);
            float fz = Math.clamp(this.from.get(2), MIN_COORD, MAX_COORD);
            float tx = Math.clamp(this.to.get(0), MIN_COORD, MAX_COORD);
            float ty = Math.clamp(this.to.get(1), MIN_COORD, MAX_COORD);
            float tz = Math.clamp(this.to.get(2), MIN_COORD, MAX_COORD);
            Vector3f min = new Vector3f(Math.min(fx, tx), Math.min(fy, ty), Math.min(fz, tz));
            Vector3f max = new Vector3f(Math.max(fx, tx), Math.max(fy, ty), Math.max(fz, tz));
            Matrix4fc xform = Transformation.compose(parentTransform, this.transformation);
            long cap = Math.max(1L, this.capacity);
            float minPx = Float.isFinite(this.minFillPx) ? Math.max(0.0f, this.minFillPx) : 0.0f;
            return new BakedModel(
                baseQuads, baseAnimated, baseExtents, props, xform,
                min, max, this.fluidKey, this.amountKey, this.capacityKey,
                cap, this.gasFromTop, minPx
            );
        }
    }

    /** Unbaked JSON codec for {@code "type": "marrow:fluid_box"}. */
    public record FluidBoxUnbaked(Config config) implements ItemModel.Unbaked {
        public static final MapCodec<FluidBoxUnbaked> MAP_CODEC =
            Config.MAP_CODEC.xmap(FluidBoxUnbaked::new, FluidBoxUnbaked::config);

        @Override
        public void resolveDependencies(ResolvableModel.Resolver resolver) {
            config.resolveDependencies(resolver);
        }

        @Override
        public ItemModel bake(ItemModel.BakingContext ctx, Matrix4fc parentTransform) {
            return config.bake(ctx, parentTransform);
        }

        @Override
        public MapCodec<FluidBoxUnbaked> type() {
            return MAP_CODEC;
        }
    }

    /** Unbaked JSON codec for {@code "type": "marrow:fluid_tank"} (shares {@link Config} with {@code marrow:fluid_box}). */
    public record FluidTankUnbaked(Config config) implements ItemModel.Unbaked {
        public static final MapCodec<FluidTankUnbaked> MAP_CODEC =
            Config.MAP_CODEC.xmap(FluidTankUnbaked::new, FluidTankUnbaked::config);

        @Override
        public void resolveDependencies(ResolvableModel.Resolver resolver) {
            config.resolveDependencies(resolver);
        }

        @Override
        public ItemModel bake(ItemModel.BakingContext ctx, Matrix4fc parentTransform) {
            return config.bake(ctx, parentTransform);
        }

        @Override
        public MapCodec<FluidTankUnbaked> type() {
            return MAP_CODEC;
        }
    }

    private record CacheKey(Fluid fluid, int step, long epoch) {}
    private static final int DEFAULT_WATER_TINT_ARGB = 0xFF3F_76E4;
    private record BakedFluid(
        ItemQuads quads, Supplier<Vector3fc[]> extents, Material.Baked particle,
        boolean tinted, int tintArgb, boolean animated
    ) {}

    private static final class BakedModel implements ItemModel {
        private final ItemQuads baseQuads;
        private final boolean baseAnimated;
        private final Supplier<Vector3fc[]> baseExtents;
        private final ModelRenderProperties properties;
        private final Matrix4fc transformation;
        private final Vector3f from;
        private final Vector3f to;
        private final String fluidKey;
        private final String amountKey;
        private final String capacityKey;
        private final long defaultCapacity;
        private final boolean gasFromTop;
        private final float minFillPx;
        private final Map<CacheKey, BakedFluid> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                private static final long serialVersionUID = 1L;
                @Override
                protected boolean removeEldestEntry(Map.Entry<CacheKey, BakedFluid> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            }
        );
        private volatile long lastEpoch = -1L;

        BakedModel(
            ItemQuads baseQuads,
            boolean baseAnimated,
            Supplier<Vector3fc[]> baseExtents,
            ModelRenderProperties properties,
            Matrix4fc transformation,
            Vector3f from,
            Vector3f to,
            String fluidKey,
            String amountKey,
            String capacityKey,
            long defaultCapacity,
            boolean gasFromTop,
            float minFillPx
        ) {
            this.baseQuads = baseQuads;
            this.baseAnimated = baseAnimated;
            this.baseExtents = baseExtents;
            this.properties = properties;
            this.transformation = transformation;
            this.from = from;
            this.to = to;
            this.fluidKey = fluidKey;
            this.amountKey = amountKey;
            this.capacityKey = capacityKey;
            this.defaultCapacity = defaultCapacity;
            this.gasFromTop = gasFromTop;
            this.minFillPx = minFillPx;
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
            state.appendModelIdentityElement(this);
            boolean foil = stack.hasFoil();
            if (this.baseQuads != null) {
                ItemStackRenderState.LayerRenderState baseLayer = state.newLayer();
                if (foil) {
                    baseLayer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
                    state.setAnimated();
                    state.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
                }
                baseLayer.setExtents(this.baseExtents);
                baseLayer.setLocalTransform(this.transformation);
                this.properties.applyToLayer(baseLayer, displayContext);
                baseLayer.setQuads(this.baseQuads);
                if (this.baseAnimated) {
                    state.setAnimated();
                }
            }

            if (this.to.x <= this.from.x || this.to.y <= this.from.y || this.to.z <= this.from.z) {
                return;
            }
            CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
            if (cd == null || cd.isEmpty()) {
                return;
            }
            FluidSpec spec = readFluidSpec(cd.copyTag(), this.fluidKey, this.amountKey, this.capacityKey);
            if (spec == null) {
                return;
            }
            long cap = spec.capacityOverride() > 0L ? spec.capacityOverride() : this.defaultCapacity;
            int step = quantizeFillStep(spec.amount(), cap);
            if (step <= 0) {
                return;
            }
            Fluid fluid = resolveFluid(spec);
            if (fluid == Fluids.EMPTY) {
                return;
            }
            BakedFluid bf = getOrBakeFluid(fluid, step);
            if (bf == null) {
                return;
            }
            state.appendModelIdentityElement(fluid);
            state.appendModelIdentityElement(Integer.valueOf(step));
            ItemStackRenderState.LayerRenderState fl = state.newLayer();
            if (bf.tinted()) {
                IntList tl = fl.tintLayers();
                tl.add(bf.tintArgb());
            }
            fl.setExtents(bf.extents());
            fl.setLocalTransform(this.transformation);
            this.properties.applyToLayer(fl, displayContext);
            fl.setParticleMaterial(bf.particle());
            fl.setQuads(bf.quads());
            if (bf.animated()) {
                state.setAnimated();
            }
        }

        private BakedFluid getOrBakeFluid(Fluid fluid, int step) {
            long epoch = FLUID_MODEL_EPOCH.get();
            if (epoch != this.lastEpoch) {
                this.cache.clear();
                this.lastEpoch = epoch;
            }
            CacheKey key = new CacheKey(fluid, step, epoch);
            BakedFluid hit = this.cache.get(key);
            if (hit != null) {
                return hit;
            }
            FluidModel fm = bakedFluidModels.get(fluid);
            if (fm == null && fluid instanceof net.minecraft.world.level.material.FlowingFluid ff) {
                fm = bakedFluidModels.get(ff.getSource());
            }
            if (fm == null || fm.stillMaterial() == null || fm.stillMaterial().sprite() == null) {
                return null;
            }
            Material.Baked still = fm.stillMaterial();
            Transparency transp;
            if (still.forceTranslucent() || fm.layer() == ChunkSectionLayer.TRANSLUCENT) {
                transp = Transparency.TRANSLUCENT;
            } else if (fm.layer() == ChunkSectionLayer.CUTOUT) {
                transp = Transparency.TRANSPARENT;
            } else {
                transp = Transparency.NONE;
            }
            BlockState legacy = fluid.defaultFluidState().createLegacyBlock();
            int light = legacy != null ? Math.clamp(legacy.getLightEmission(), 0, 15) : 0;
            if (fluid instanceof Mc264Fluids.MarrowFlowingFluid mff) {
                light = Math.max(light, Math.clamp(mff.def().luminosity(), 0, 15));
            }
            boolean tinted = false;
            int tintArgb = -1;
            BlockTintSource ts = fm.tintSource();
            if (ts != null && legacy != null) {
                int c = ts.color(legacy);
                if ((c >>> 24) == 0) {
                    c |= 0xFF00_0000;
                }
                // BlockTintSources.water().color(state) returns -1 without a biome/level; use
                // vanilla's canonical default water tint (matching marrow.FLUID_TINT_WATER_RGB).
                if (fluid == Fluids.WATER
                    && (c & 0x00FF_FFFF) == 0x00FF_FFFF) {
                    c = DEFAULT_WATER_TINT_ARGB;
                }
                tinted = true;
                tintArgb = c;
            }
            BakedQuad.MaterialInfo mi = BakedQuad.MaterialInfo.of(still, transp, tinted ? 0 : -1, null, light);
            boolean fromTop = this.gasFromTop && isGaseous(fluid);
            float[] yr = computeFillYRange(this.from.y, this.to.y, step, fromTop, this.minFillPx);
            Vector3f bFrom = new Vector3f(this.from.x, yr[0], this.from.z);
            Vector3f bTo = new Vector3f(this.to.x, yr[1], this.to.z);
            ArrayList<BakedQuad> quads = new ArrayList<>(6);
            boolean animated = (mi.flags() & BakedQuad.FLAG_ANIMATED) != 0;
            for (Direction dir : Direction.values()) {
                CuboidFace.UVs uvs = faceUvs(bFrom, bTo, dir);
                quads.add(FaceBakery.bakeQuad(
                    COPY_INTERNER, bFrom, bTo, uvs, Quadrant.R0, mi, dir, BlockModelRotation.IDENTITY, null));
            }
            Vector3fc[] ext = CuboidItemModelWrapper.computeExtents(quads);
            BakedFluid built = new BakedFluid(ItemQuads.split(quads), () -> ext, still, tinted, tintArgb, animated);
            this.cache.put(key, built);
            return built;
        }
    }
}
