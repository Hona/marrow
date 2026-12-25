package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.math.Transformation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.ModelRenderProperties;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Client-only declarative {@code marrow:entity_item} {@link SpecialModelRenderer} (and matching
 * standalone {@link ItemModel} with an optional rendered {@code "base"} model) for miniature 3D
 * captured-entity item icons on standalone vanilla Minecraft {@code 26.4.1}.
 *
 * <p>Registered in {@code SpecialModelRenderers.bootstrap} (for {@code minecraft:special} inside
 * {@code assets/<ns>/items/<name>.json}) and in {@code ItemModels.bootstrap} (via
 * {@link Mc264MimicModels#onItemModelsBootstrap}, for standalone {@code "type": "marrow:entity_item"}
 * definitions with an optional {@code "base"} model).
 *
 * <p>Reads an entity type ID or {@code xxh64} hash and optional SNBT/NBT from
 * {@link DataComponents#CUSTOM_DATA} (direct NBT key or canonical {@code marrow:mcp1} entry under
 * {@code entity_key}, defaulting to {@value #DEFAULT_ENTITY_KEY}), or from
 * {@link DataComponents#ENTITY_DATA} when {@code entity_key} is absent.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}. Avoids eager Minecraft
 * {@code <clinit>} in the outer class so codec, bounds, and cache tests run on compile-only
 * classpaths.
 */
public final class Mc264EntityItemRenderer {
    /** Default {@code minecraft:custom_data} / {@code marrow:mcp1} key storing the preview entity. */
    public static final String DEFAULT_ENTITY_KEY = "marrow:entity_preview";
    /** Default target max-dimension scale in item-block units (matches {@code Ui.entity} fit). */
    public static final float DEFAULT_SCALE = 0.62f;
    /** Minimum accepted {@code scale} in JSON. */
    public static final float MIN_SCALE = 0.01f;
    /** Maximum accepted {@code scale} in JSON. */
    public static final float MAX_SCALE = 4.0f;
    /** Minimum accepted per-axis {@code offset} in item-block units. */
    public static final float MIN_OFFSET = -4.0f;
    /** Maximum accepted per-axis {@code offset} in item-block units. */
    public static final float MAX_OFFSET = 4.0f;
    /** Minimum accepted per-axis Euler {@code rotation} in degrees. */
    public static final float MIN_ROTATION_DEG = -360.0f;
    /** Maximum accepted per-axis Euler {@code rotation} in degrees. */
    public static final float MAX_ROTATION_DEG = 360.0f;

    static final int MAX_ENTITY_KEY_LEN = 256;
    static final int MAX_ENTITY_ID_LEN = 256;
    static final int MAX_SNBT_BYTES = CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES;
    static final int MAX_NBT_DEPTH = PlayerOpsCodec.SNBT_MAX_DEPTH;
    static final int MAX_NBT_NODES = PlayerOpsCodec.SNBT_MAX_NODES;
    static final int MAX_PARSED_NBT_BYTES = 262_144;
    static final int MAX_CACHED_ENTITIES = 64;
    static final int MAX_FAILED_SPECS = 128;
    static final float MIN_FIT_EXTENT = 0.5f;

    private static final List<Float> ZERO_VEC3 = List.of(0.0f, 0.0f, 0.0f);
    private static final Set<String> EXTRA_FORBIDDEN_PREVIEW_IDS = Set.of(
        "minecraft:lightning_bolt",
        "minecraft:marker",
        "minecraft:fishing_bobber"
    );
    private static final String[] STRIPPED_PREVIEW_TAGS = {
        "id",
        "UUID",
        "Pos",
        "Motion",
        "Rotation",
        "fall_distance",
        "PortalCooldown",
        "Passengers",
        "Inventory",
        "Items",
        "Brain",
        "Offers",
        "Gossips",
        "leash",
        "Leash",
        "active_effects",
        "ActiveEffects",
        "Fire",
        "HurtTime",
        "DeathTime",
        "HurtByTimestamp",
        "sleeping_pos"
    };

    private static final int PARSED_CACHE_SLOTS = 64;
    private static final int PARSED_CACHE_MASK = PARSED_CACHE_SLOTS - 1;

    private record ParsedCustomSlot(WeakReference<CustomData> ref, long keyHash, CustomLookup result) {}
    private record ParsedTypedSlot(WeakReference<TypedEntityData<?>> ref, EntitySpec spec) {}

    /** Result of inspecting {@code minecraft:custom_data} for {@code entity_key}. */
    record CustomLookup(boolean present, EntitySpec spec) {
        static final CustomLookup ABSENT = new CustomLookup(false, null);
        static final CustomLookup INVALID = new CustomLookup(true, null);
    }

    /** Validated, immutable captured-entity preview descriptor. */
    public record EntitySpec(String entityId, long entityHash, String snbt) {
        public EntitySpec {
            entityId = entityId == null ? "" : entityId;
            snbt = snbt == null ? "" : snbt;
        }
    }

    /**
     * Per-stack argument returned by {@link Renderer#extractArgument(ItemStack)} and included in
     * {@code TrackingItemStackRenderState}'s model identity for {@code GuiItemAtlas} caching.
     *
     * <p>The {@code epoch} advances on level swap, disconnect, reset, and resource reload so a
     * cached atlas tile is never reused across levels or reloads.
     */
    public record RenderArg(EntitySpec spec, long epoch) {}

    /** Pure-byte decoded {@code marrow:mcp1} entry prior to {@link TagParser} parsing. */
    record RawEntityEntry(String entityId, long entityHash, String rawSnbt) {}

    private static final Object CACHE_LOCK = new Object();
    private static final Map<EntitySpec, Entity> ENTITY_CACHE = newBoundedLru(MAX_CACHED_ENTITIES);
    private static final Map<EntitySpec, Boolean> FAILED_CACHE = newBoundedLru(MAX_FAILED_SPECS);
    private static final AtomicLong CACHE_EPOCH = new AtomicLong(1L);
    private static WeakReference<ClientLevel> cachedLevelRef;
    private static boolean warnedRenderFail;

    private static final AtomicReferenceArray<ParsedCustomSlot> CUSTOM_CACHE =
        new AtomicReferenceArray<>(PARSED_CACHE_SLOTS);
    private static final AtomicReferenceArray<ParsedTypedSlot> TYPED_CACHE =
        new AtomicReferenceArray<>(PARSED_CACHE_SLOTS);

    private static volatile Map<Long, EntityType<?>> entityTypeByHash = Collections.emptyMap();
    private static volatile int indexedEntityTypeCount = -1;
    private static CameraRenderState previewCamera;

    private static final ThreadLocal<Boolean> IN_RENDER = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final Codec<String> ENTITY_KEY_CODEC = Codec.STRING.validate(key -> {
        if (key == null || key.isBlank()) {
            return DataResult.error(() -> "entity_key must be non-empty");
        }
        if (key.length() > MAX_ENTITY_KEY_LEN) {
            return DataResult.error(() -> "entity_key exceeds max length " + MAX_ENTITY_KEY_LEN);
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return DataResult.error(() -> "entity_key must not contain control characters");
            }
        }
        return DataResult.success(key);
    });

    private static final Codec<Float> SCALE_CODEC = Codec.FLOAT.validate(v -> {
        if (v == null || !Float.isFinite(v.floatValue())) {
            return DataResult.error(() -> "scale must be finite");
        }
        float f = v.floatValue();
        if (f < MIN_SCALE || f > MAX_SCALE) {
            return DataResult.error(() -> "scale must be in [" + MIN_SCALE + ", " + MAX_SCALE + "], got " + f);
        }
        return DataResult.success(v);
    });

    private static final Codec<List<Float>> OFFSET_CODEC = boundedVec3Codec("offset", MIN_OFFSET, MAX_OFFSET);
    private static final Codec<List<Float>> ROTATION_CODEC =
        boundedVec3Codec("rotation", MIN_ROTATION_DEG, MAX_ROTATION_DEG);

    private Mc264EntityItemRenderer() {}

    private static Codec<List<Float>> boundedVec3Codec(String field, float min, float max) {
        return Codec.FLOAT.listOf().validate(list -> {
            if (list == null || list.size() != 3) {
                int got = list == null ? 0 : list.size();
                return DataResult.error(() -> field + " must be a 3-element [x, y, z] float list, got " + got);
            }
            for (int i = 0; i < 3; i++) {
                Float v = list.get(i);
                if (v == null || !Float.isFinite(v.floatValue())) {
                    return DataResult.error(() -> field + " components must be finite");
                }
                float f = v.floatValue();
                if (f < min || f > max) {
                    return DataResult.error(() -> field + " components must be in [" + min + ", " + max + "], got " + f);
                }
            }
            return DataResult.success(list);
        });
    }

    /** Creates an access-order LRU map capped at {@code maxEntries}. */
    static <K, V> Map<K, V> newBoundedLru(int maxEntries) {
        int cap = Math.max(1, maxEntries);
        return new LinkedHashMap<>(Math.min(32, cap), 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > cap;
            }
        };
    }

    /** Tail hook on {@code SpecialModelRenderers.bootstrap}: registers {@code marrow:entity_item}. */
    public static void onSpecialModelRenderersBootstrap(
        WritableRegistry<MapCodec<? extends SpecialModelRenderer.Unbaked<?>>> registry
    ) {
        if (registry == null) {
            return;
        }
        Registry.register(
            registry,
            Identifier.fromNamespaceAndPath("marrow", "entity_item"),
            SpecialUnbaked.MAP_CODEC
        );
    }

    /** Registers standalone {@code marrow:entity_item} in {@code ItemModels.bootstrap}. */
    static void registerItemModel(WritableRegistry<MapCodec<? extends ItemModel.Unbaked>> registry) {
        if (registry == null) {
            return;
        }
        Registry.register(
            registry,
            Identifier.fromNamespaceAndPath("marrow", "entity_item"),
            ItemUnbaked.MAP_CODEC
        );
    }

    /** Clears cached dummy entities, failure marks, and parsed component slots on resource reload. */
    public static void onModelsReloaded() {
        synchronized (CACHE_LOCK) {
            ENTITY_CACHE.clear();
            FAILED_CACHE.clear();
            warnedRenderFail = false;
            CACHE_EPOCH.incrementAndGet();
        }
        clearParsedCaches();
    }

    /** Clears all level-scoped dummy entities, registry hash indexes, and caches on reset/disconnect. */
    public static void reset() {
        synchronized (CACHE_LOCK) {
            ENTITY_CACHE.clear();
            FAILED_CACHE.clear();
            cachedLevelRef = null;
            warnedRenderFail = false;
            previewCamera = null;
            CACHE_EPOCH.incrementAndGet();
        }
        entityTypeByHash = Collections.emptyMap();
        indexedEntityTypeCount = -1;
        clearParsedCaches();
    }

    private static void clearParsedCaches() {
        for (int i = 0; i < PARSED_CACHE_SLOTS; i++) {
            CUSTOM_CACHE.set(i, null);
            TYPED_CACHE.set(i, null);
        }
    }

    static long cacheEpoch() {
        return CACHE_EPOCH.get();
    }

    static int entityCacheSize() {
        synchronized (CACHE_LOCK) {
            return ENTITY_CACHE.size();
        }
    }

    static int failedCacheSize() {
        synchronized (CACHE_LOCK) {
            return FAILED_CACHE.size();
        }
    }

    static boolean isFailed(EntitySpec spec) {
        if (spec == null) {
            return false;
        }
        synchronized (CACHE_LOCK) {
            return FAILED_CACHE.containsKey(spec);
        }
    }

    static void markFailed(EntitySpec spec) {
        if (spec == null) {
            return;
        }
        synchronized (CACHE_LOCK) {
            ENTITY_CACHE.remove(spec);
            FAILED_CACHE.put(spec, Boolean.TRUE);
        }
    }

    static boolean isRendering() {
        return Boolean.TRUE.equals(IN_RENDER.get());
    }

    /** Runs {@code action} with the re-entrancy guard active (package-private for tests). */
    static void runWithRenderGuardForTest(Runnable action) {
        boolean prev = Boolean.TRUE.equals(IN_RENDER.get());
        IN_RENDER.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            IN_RENDER.set(Boolean.valueOf(prev));
        }
    }

    /**
     * Synchronizes the bound {@link ClientLevel} weak reference, clearing caches and advancing
     * {@link #CACHE_EPOCH} whenever the active level instance changes.
     */
    static long syncLevelEpoch(ClientLevel level) {
        synchronized (CACHE_LOCK) {
            ClientLevel bound = cachedLevelRef != null ? cachedLevelRef.get() : null;
            if (bound != level || (level == null && cachedLevelRef != null)) {
                ENTITY_CACHE.clear();
                FAILED_CACHE.clear();
                cachedLevelRef = level != null ? new WeakReference<>(level) : null;
                warnedRenderFail = false;
                return CACHE_EPOCH.incrementAndGet();
            }
            return CACHE_EPOCH.get();
        }
    }

    /** Shared declarative configuration for {@code marrow:entity_item}. */
    public record Config(
        String entityKey,
        float scale,
        List<Float> offset,
        List<Float> rotation
    ) {
        /** Codec for {@code entity_key}, {@code scale}, {@code offset}, and {@code rotation}. */
        public static final MapCodec<Config> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
            ENTITY_KEY_CODEC.optionalFieldOf("entity_key", DEFAULT_ENTITY_KEY).forGetter(Config::entityKey),
            SCALE_CODEC.optionalFieldOf("scale", DEFAULT_SCALE).forGetter(Config::scale),
            OFFSET_CODEC.optionalFieldOf("offset", ZERO_VEC3).forGetter(Config::offset),
            ROTATION_CODEC.optionalFieldOf("rotation", ZERO_VEC3).forGetter(Config::rotation)
        ).apply(inst, Config::new));

        public Config {
            if (entityKey == null || entityKey.isBlank() || entityKey.length() > MAX_ENTITY_KEY_LEN) {
                throw new IllegalArgumentException("invalid entity_key");
            }
            for (int i = 0; i < entityKey.length(); i++) {
                char c = entityKey.charAt(i);
                if (c < 0x20 || c == 0x7F) {
                    throw new IllegalArgumentException("entity_key contains control character");
                }
            }
            if (!Float.isFinite(scale) || scale < MIN_SCALE || scale > MAX_SCALE) {
                throw new IllegalArgumentException("scale out of range: " + scale);
            }
            offset = copyValidatedVec3("offset", offset, MIN_OFFSET, MAX_OFFSET);
            rotation = copyValidatedVec3("rotation", rotation, MIN_ROTATION_DEG, MAX_ROTATION_DEG);
        }

        /** Returns the default configuration. */
        public static Config defaults() {
            return new Config(DEFAULT_ENTITY_KEY, DEFAULT_SCALE, ZERO_VEC3, ZERO_VEC3);
        }

        private static List<Float> copyValidatedVec3(String name, List<Float> in, float min, float max) {
            if (in == null || in.size() != 3) {
                throw new IllegalArgumentException(name + " must have 3 elements");
            }
            float x = requireBounded(name, in.get(0), min, max);
            float y = requireBounded(name, in.get(1), min, max);
            float z = requireBounded(name, in.get(2), min, max);
            return List.of(x, y, z);
        }

        private static float requireBounded(String name, Float v, float min, float max) {
            if (v == null || !Float.isFinite(v.floatValue()) || v.floatValue() < min || v.floatValue() > max) {
                throw new IllegalArgumentException(name + " component out of range: " + v);
            }
            return v.floatValue();
        }
    }

    /** Unbaked {@link SpecialModelRenderer} codec for {@code minecraft:special} ({@code marrow:entity_item}). */
    public record SpecialUnbaked(Config config) implements SpecialModelRenderer.Unbaked<RenderArg> {
        /** MapCodec registered under {@code marrow:entity_item} in {@code SpecialModelRenderers}. */
        public static final MapCodec<SpecialUnbaked> MAP_CODEC =
            Config.MAP_CODEC.xmap(SpecialUnbaked::new, SpecialUnbaked::config);

        public SpecialUnbaked {
            if (config == null) {
                throw new IllegalArgumentException("config must not be null");
            }
        }

        @Override
        public SpecialModelRenderer<RenderArg> bake(SpecialModelRenderer.BakingContext ctx) {
            return new Renderer(this.config);
        }

        @Override
        public MapCodec<SpecialUnbaked> type() {
            return MAP_CODEC;
        }
    }

    /**
     * Unbaked standalone {@link ItemModel} codec for {@code "type": "marrow:entity_item"} with an
     * optional rendered {@code "base"} model and optional {@code "transformation"}.
     */
    public record ItemUnbaked(
        Optional<Identifier> base,
        Config config,
        Optional<Transformation> transformation
    ) implements ItemModel.Unbaked {
        /** MapCodec registered under {@code marrow:entity_item} in {@code ItemModels}. */
        public static final MapCodec<ItemUnbaked> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
            Identifier.CODEC.optionalFieldOf("base").forGetter(ItemUnbaked::base),
            Config.MAP_CODEC.forGetter(ItemUnbaked::config),
            Transformation.EXTENDED_CODEC.optionalFieldOf("transformation").forGetter(ItemUnbaked::transformation)
        ).apply(inst, ItemUnbaked::new));

        public ItemUnbaked {
            base = base == null ? Optional.empty() : base;
            if (config == null) {
                throw new IllegalArgumentException("config must not be null");
            }
            transformation = transformation == null ? Optional.empty() : transformation;
        }

        private static Identifier propsModel(Optional<Identifier> base) {
            return base.orElseGet(() -> Identifier.withDefaultNamespace("item/generated"));
        }

        @Override
        public void resolveDependencies(ResolvableModel.Resolver resolver) {
            resolver.markDependency(propsModel(this.base));
        }

        @Override
        public ItemModel bake(ItemModel.BakingContext ctx, Matrix4fc parentTransform) {
            Matrix4fc composed = Transformation.compose(parentTransform, this.transformation);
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
                if (!all.isEmpty()) {
                    baseQuads = ItemQuads.split(all);
                    baseAnimated = qc.hasMaterialFlag(BakedQuad.FLAG_ANIMATED);
                    Vector3fc[] ext = CuboidItemModelWrapper.computeExtents(all);
                    baseExtents = () -> ext;
                }
            } else {
                // Use item/generated transforms (unrotated GUI slot) with 3D item lighting and no
                // particle lookup, because minecraft:item/generated defines no #particle texture.
                props = new ModelRenderProperties(true, null, resolved.getTopTransforms());
            }
            Renderer renderer = new Renderer(this.config);
            return new BakedItemModel(baseQuads, baseAnimated, baseExtents, props, composed, renderer);
        }

        @Override
        public MapCodec<ItemUnbaked> type() {
            return MAP_CODEC;
        }
    }

    private static final class BakedItemModel implements ItemModel {
        private final ItemQuads baseQuads;
        private final boolean baseAnimated;
        private final Supplier<Vector3fc[]> baseExtents;
        private final ModelRenderProperties properties;
        private final Matrix4fc transformation;
        private final Renderer renderer;
        private final Supplier<Vector3fc[]> entityExtents;

        BakedItemModel(
            ItemQuads baseQuads,
            boolean baseAnimated,
            Supplier<Vector3fc[]> baseExtents,
            ModelRenderProperties properties,
            Matrix4fc transformation,
            Renderer renderer
        ) {
            this.baseQuads = baseQuads;
            this.baseAnimated = baseAnimated;
            this.baseExtents = baseExtents;
            this.properties = properties;
            this.transformation = transformation;
            this.renderer = renderer;
            Vector3fc[] ext = renderer.buildExtentsArray();
            this.entityExtents = () -> ext;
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
            boolean foil = stack != null && stack.hasFoil();
            boolean foilRecorded = false;
            if (this.baseQuads != null) {
                ItemStackRenderState.LayerRenderState baseLayer = state.newLayer();
                if (foil) {
                    baseLayer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
                    state.setAnimated();
                    state.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
                    foilRecorded = true;
                }
                baseLayer.setExtents(this.baseExtents);
                baseLayer.setLocalTransform(this.transformation);
                this.properties.applyToLayer(baseLayer, displayContext);
                baseLayer.setQuads(this.baseQuads);
                if (this.baseAnimated) {
                    state.setAnimated();
                }
            }

            RenderArg arg = this.renderer.extractArgument(stack);
            if (arg == null) {
                return;
            }
            ItemStackRenderState.LayerRenderState entityLayer = state.newLayer();
            if (foil) {
                entityLayer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
                if (!foilRecorded) {
                    state.setAnimated();
                    state.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
                }
            }
            entityLayer.setExtents(this.entityExtents);
            entityLayer.setLocalTransform(this.transformation);
            entityLayer.setupSpecialModel(this.renderer, arg);
            state.appendModelIdentityElement(arg);
            this.properties.applyToLayer(entityLayer, displayContext);
        }
    }

    /** Baked {@link SpecialModelRenderer} that draws a cached dummy client entity in item space. */
    public static final class Renderer implements SpecialModelRenderer<RenderArg> {
        private final String entityKey;
        private final long entityKeyHash;
        private final float scale;
        private final float offsetX;
        private final float offsetY;
        private final float offsetZ;
        private final boolean hasRotation;
        private final Quaternionf rotationQuat;

        /** Creates a baked renderer from a validated {@link Config}. */
        public Renderer(Config config) {
            if (config == null) {
                throw new IllegalArgumentException("config must not be null");
            }
            this.entityKey = config.entityKey();
            this.entityKeyHash = Xxh64.hash(this.entityKey);
            this.scale = config.scale();
            this.offsetX = config.offset().get(0).floatValue();
            this.offsetY = config.offset().get(1).floatValue();
            this.offsetZ = config.offset().get(2).floatValue();
            float rx = config.rotation().get(0).floatValue();
            float ry = config.rotation().get(1).floatValue();
            float rz = config.rotation().get(2).floatValue();
            this.hasRotation = rx != 0.0f || ry != 0.0f || rz != 0.0f;
            // Matches vanilla ItemTransform.apply Euler XYZ convention.
            this.rotationQuat = new Quaternionf().rotationXYZ(
                (float) Math.toRadians(rx),
                (float) Math.toRadians(ry),
                (float) Math.toRadians(rz)
            );
        }

        Vector3fc[] buildExtentsArray() {
            float cx = 0.5f + this.offsetX;
            float cy = 0.5f + this.offsetY;
            float cz = 0.5f + this.offsetZ;
            float h = Math.max(0.0625f, 0.5f * this.scale);
            return new Vector3fc[] {
                new Vector3f(cx - h, cy - h, cz - h),
                new Vector3f(cx + h, cy - h, cz - h),
                new Vector3f(cx - h, cy + h, cz - h),
                new Vector3f(cx + h, cy + h, cz - h),
                new Vector3f(cx - h, cy - h, cz + h),
                new Vector3f(cx + h, cy - h, cz + h),
                new Vector3f(cx - h, cy + h, cz + h),
                new Vector3f(cx + h, cy + h, cz + h)
            };
        }

        @Override
        public void getExtents(Consumer<Vector3fc> out) {
            if (out == null) {
                return;
            }
            for (Vector3fc corner : buildExtentsArray()) {
                out.accept(corner);
            }
        }

        @Override
        public RenderArg extractArgument(ItemStack stack) {
            if (stack == null || stack.isEmpty() || Boolean.TRUE.equals(IN_RENDER.get())) {
                return null;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return null;
            }
            return extractArgumentFor(stack, mc.level, mc.getEntityRenderDispatcher());
        }

        /**
         * Returns {@code null} whenever {@code level} or {@code erd} is unavailable or rendering is
         * recursive so {@code GuiItemAtlas} never caches a blank tile under a live entity identity.
         */
        RenderArg extractArgumentFor(ItemStack stack, ClientLevel level, EntityRenderDispatcher erd) {
            if (stack == null || stack.isEmpty() || level == null || erd == null
                || Boolean.TRUE.equals(IN_RENDER.get())) {
                return null;
            }
            EntitySpec spec = extractSpec(stack, this.entityKey, this.entityKeyHash);
            if (spec == null) {
                return null;
            }
            long epoch = syncLevelEpoch(level);
            return new RenderArg(spec, epoch);
        }

        @Override
        public void submit(
            RenderArg arg,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int lightCoords,
            int overlayCoords,
            boolean hasFoil,
            int outlineColor
        ) {
            if (arg == null || arg.spec() == null || poseStack == null || collector == null) {
                return;
            }
            if (Boolean.TRUE.equals(IN_RENDER.get())) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || !mc.isSameThread()) {
                return;
            }
            ClientLevel level = mc.level;
            EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (level == null || erd == null) {
                return;
            }
            IN_RENDER.set(Boolean.TRUE);
            PoseStack.Pose savedPose = poseStack.last();
            try {
                Entity entity = resolveDummyEntity(level, arg.spec());
                if (entity == null) {
                    return;
                }
                // Guard against mid-reload frames before EntityRenderDispatcher populates renderers;
                // do not mark failed so the entity draws once the reload finishes.
                if (erd.getRenderer(entity) == null) {
                    return;
                }
                EntityRenderState state = erd.extractEntity(entity, 0.0f);
                if (state == null) {
                    return;
                }
                prepareItemEntityState(state, lightCoords, outlineColor);
                float bbW = sanitizeDim(state.boundingBoxWidth, 0.6f);
                float bbH = sanitizeDim(state.boundingBoxHeight, 1.0f);
                float fitScale = computeFitScale(this.scale, bbW, bbH);
                poseStack.pushPose();
                poseStack.translate(0.5f + this.offsetX, 0.5f + this.offsetY, 0.5f + this.offsetZ);
                if (this.hasRotation) {
                    poseStack.rotate(this.rotationQuat);
                }
                poseStack.scale(fitScale, fitScale, fitScale);
                poseStack.translate(0.0f, -bbH * 0.5f, 0.0f);
                erd.submit(state, ensurePreviewCamera(), 0.0d, 0.0d, 0.0d, poseStack, collector);
            } catch (RuntimeException | LinkageError ex) {
                markFailed(arg.spec());
                warnOnce("ENTITY_ITEM_RENDER_FAIL", arg.spec(), ex);
            } finally {
                unwindPoseStack(poseStack, savedPose);
                IN_RENDER.set(Boolean.FALSE);
            }
        }
    }

    /**
     * Restores {@code poseStack} to {@code savedPose} even if {@code EntityRenderDispatcher.submit}
     * threw after pushing its own frame without popping it.
     */
    static void unwindPoseStack(PoseStack poseStack, PoseStack.Pose savedPose) {
        if (poseStack == null || savedPose == null) {
            return;
        }
        while (poseStack.last() != savedPose && !poseStack.isEmpty()) {
            poseStack.popPose();
        }
    }

    private static CameraRenderState ensurePreviewCamera() {
        CameraRenderState cam = previewCamera;
        if (cam == null) {
            cam = new CameraRenderState();
            previewCamera = cam;
        }
        return cam;
    }

    static float sanitizeDim(float dim, float fallback) {
        if (!Float.isFinite(dim) || dim <= 1.0e-4f) {
            return fallback;
        }
        return Math.min(dim, 64.0f);
    }

    /**
     * Computes uniform item-space scale so an entity's largest bounding-box dimension fits inside
     * {@code targetScale} item-block units (with a {@value #MIN_FIT_EXTENT}-block floor so tiny
     * mobs stay readable without exploding in size).
     */
    static float computeFitScale(float targetScale, float bbWidth, float bbHeight) {
        float clamped = Float.isFinite(targetScale)
            ? Math.clamp(targetScale, MIN_SCALE, MAX_SCALE)
            : DEFAULT_SCALE;
        float w = sanitizeDim(bbWidth, 0.6f);
        float h = sanitizeDim(bbHeight, 1.0f);
        float extent = Math.max(MIN_FIT_EXTENT, Math.max(w, h));
        return clamped / extent;
    }

    /**
     * Prepares an extracted {@link EntityRenderState} for upright, {@code +Z}-facing item-space
     * rendering (reusing {@link Mc264WorldItemText#prepareGuiEntityState} for shadow/name-tag/leash
     * clearing, scale normalization, and the {@code 26.4.1} boat water-mask guard).
     */
    static void prepareItemEntityState(EntityRenderState state, int lightCoords, int outlineColor) {
        if (state == null) {
            return;
        }
        Mc264WorldItemText.prepareGuiEntityState(state);
        state.displayFireAnimation = false;
        state.isInvisible = false;
        state.lightCoords = lightCoords;
        state.outlineColor = outlineColor;
        if (state instanceof LivingEntityRenderState living) {
            // In Y-up item-model space, LivingEntityRenderer rotates by (180 - bodyRot) around Y,
            // so bodyRot = 0 turns the model's -Z front toward +Z (the GUI viewer).
            living.bodyRot = 0.0f;
            living.yRot = 0.0f;
            living.xRot = 0.0f;
            living.deathTime = 0.0f;
            living.hasRedOverlay = false;
            living.isInvisibleToPlayer = false;
        }
    }

    // ---- Component extraction & validation ----

    /**
     * Extracts a validated {@link EntitySpec} from {@code stack} without requiring a live
     * {@link Minecraft} or {@link ClientLevel}.
     */
    static EntitySpec extractSpec(ItemStack stack, String entityKey) {
        if (entityKey == null || entityKey.isEmpty()) {
            return null;
        }
        return extractSpec(stack, entityKey, Xxh64.hash(entityKey));
    }

    private static EntitySpec extractSpec(ItemStack stack, String entityKey, long entityKeyHash) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd != null && !cd.isEmpty()) {
            CustomLookup lookup = lookupCustomDataCached(cd, entityKey, entityKeyHash);
            if (lookup.present()) {
                // Do not silently fall through to minecraft:entity_data when entity_key is explicitly
                // present but invalid, oversized, or forbidden.
                return lookup.spec();
            }
        }
        TypedEntityData<EntityType<?>> ted = stack.get(DataComponents.ENTITY_DATA);
        if (ted != null) {
            return lookupTypedEntityDataCached(ted);
        }
        return null;
    }

    private static CustomLookup lookupCustomDataCached(CustomData cd, String entityKey, long keyHash) {
        int idx = (System.identityHashCode(cd) ^ (int) (keyHash ^ (keyHash >>> 32))) & PARSED_CACHE_MASK;
        ParsedCustomSlot hit = CUSTOM_CACHE.get(idx);
        if (hit != null && hit.ref().get() == cd && hit.keyHash() == keyHash) {
            return hit.result();
        }
        CustomLookup res = lookupCustomDataTag(cd.copyTag(), entityKey, keyHash);
        CUSTOM_CACHE.set(idx, new ParsedCustomSlot(new WeakReference<>(cd), keyHash, res));
        return res;
    }

    private static EntitySpec lookupTypedEntityDataCached(TypedEntityData<EntityType<?>> ted) {
        int idx = System.identityHashCode(ted) & PARSED_CACHE_MASK;
        ParsedTypedSlot hit = TYPED_CACHE.get(idx);
        if (hit != null && hit.ref().get() == ted) {
            return hit.spec();
        }
        EntitySpec spec = readTypedEntityData(ted);
        TYPED_CACHE.set(idx, new ParsedTypedSlot(new WeakReference<>(ted), spec));
        return spec;
    }

    /** Reads a validated {@link EntitySpec} from a {@code minecraft:entity_data} component. */
    static EntitySpec readTypedEntityData(TypedEntityData<EntityType<?>> ted) {
        if (ted == null) {
            return null;
        }
        EntityType<?> type = ted.type();
        if (!isAllowedEntityType(type)) {
            return null;
        }
        Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (key == null) {
            return null;
        }
        String normId = normalizeEntityId(key.toString());
        if (normId == null) {
            return null;
        }
        CompoundTag copy = ted.copyTagWithoutId();
        if (copy == null || copy.isEmpty()) {
            return new EntitySpec(normId, 0L, "");
        }
        if (!Mc264WorldOps.checkTagBudget(copy, MAX_NBT_DEPTH, MAX_NBT_NODES, MAX_PARSED_NBT_BYTES)) {
            return null;
        }
        String snbt = sanitizeAndSerialize(copy);
        if (snbt == null) {
            return null;
        }
        return new EntitySpec(normId, 0L, snbt);
    }

    /** Reads a validated {@link EntitySpec} from a {@code custom_data} {@link CompoundTag}. */
    static EntitySpec readEntitySpec(CompoundTag customTag, String entityKey) {
        if (customTag == null || entityKey == null || entityKey.isEmpty()) {
            return null;
        }
        return lookupCustomDataTag(customTag, entityKey, Xxh64.hash(entityKey)).spec();
    }

    static CustomLookup lookupCustomDataTag(CompoundTag customTag, String entityKey, long keyHash) {
        if (customTag == null || entityKey == null || entityKey.isEmpty()) {
            return CustomLookup.ABSENT;
        }
        Tag direct = customTag.get(entityKey);
        if (direct != null) {
            EntitySpec spec = parseDirectTag(direct);
            return spec != null ? new CustomLookup(true, spec) : CustomLookup.INVALID;
        }
        Optional<byte[]> rawOpt = customTag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
        if (rawOpt.isPresent()) {
            byte[] raw = rawOpt.get();
            int[] span = Mc264ItemComponents.findCanonicalEntrySpan(raw, keyHash);
            if (span != null) {
                EntitySpec spec = span[1] > 0 ? resolveMcp1EntityEntry(raw, span[0], span[1]) : null;
                return spec != null ? new CustomLookup(true, spec) : CustomLookup.INVALID;
            }
        }
        return CustomLookup.ABSENT;
    }

    private static EntitySpec parseDirectTag(Tag direct) {
        if (direct instanceof StringTag st) {
            return parseStringPayload(st.value());
        }
        if (direct instanceof NumericTag nt) {
            long h = nt.longValue();
            return h != 0L ? new EntitySpec("", h, "") : null;
        }
        if (direct instanceof CompoundTag ct) {
            return parseCompoundPayload(ct);
        }
        return null;
    }

    private static EntitySpec parseStringPayload(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.charAt(0) == '{') {
            CompoundTag parsed = parseBoundedSnbt(trimmed);
            if (parsed == null) {
                return null;
            }
            String normId = normalizeEntityId(parsed.getStringOr("id", ""));
            if (normId == null) {
                return null;
            }
            String snbt = sanitizeAndSerialize(parsed);
            return snbt != null ? new EntitySpec(normId, 0L, snbt) : null;
        }
        String normId = normalizeEntityId(trimmed);
        return normId != null ? new EntitySpec(normId, 0L, "") : null;
    }

    private static EntitySpec parseCompoundPayload(CompoundTag ct) {
        if (!Mc264WorldOps.checkTagBudget(ct, MAX_NBT_DEPTH, MAX_NBT_NODES, MAX_PARSED_NBT_BYTES)) {
            return null;
        }
        String entityId = "";
        long entityHash = 0L;
        boolean hasExplicitId = false;

        Tag idTag = ct.get("id");
        Tag entityTag = ct.get("entity");
        if (idTag instanceof StringTag st) {
            hasExplicitId = true;
            String norm = normalizeEntityId(st.value());
            if (norm == null) {
                return null;
            }
            entityId = norm;
        } else if (entityTag instanceof StringTag st) {
            hasExplicitId = true;
            String norm = normalizeEntityId(st.value());
            if (norm == null) {
                return null;
            }
            entityId = norm;
        } else {
            Tag ht = ct.get("entity_hash");
            if (ht == null) {
                ht = ct.get("type_hash");
            }
            if (ht == null) {
                ht = idTag;
            }
            if (ht instanceof NumericTag nt) {
                hasExplicitId = true;
                entityHash = nt.longValue();
                if (entityHash == 0L) {
                    return null;
                }
            } else if (idTag != null || entityTag != null || ht != null) {
                return null;
            }
        }

        // Do not read "data" as a wrapper key because vanilla Entity.TAG_DATA uses "data".
        Tag nbtField = ct.get("nbt");
        if (nbtField == null) {
            nbtField = ct.get("snbt");
        }

        CompoundTag payloadTag = null;
        if (nbtField != null) {
            if (nbtField instanceof StringTag st) {
                String trimmed = st.value().trim();
                if (!trimmed.isEmpty()) {
                    payloadTag = parseBoundedSnbt(trimmed);
                    if (payloadTag == null) {
                        return null;
                    }
                }
            } else if (nbtField instanceof CompoundTag sub) {
                payloadTag = sub.copy();
            } else {
                return null;
            }
        } else if (hasExtraEntityFields(ct)) {
            payloadTag = ct.copy();
            payloadTag.remove("entity");
            payloadTag.remove("entity_hash");
            payloadTag.remove("type_hash");
        }

        if (!hasExplicitId) {
            if (payloadTag == null) {
                return null;
            }
            String norm = normalizeEntityId(payloadTag.getStringOr("id", ""));
            if (norm == null) {
                return null;
            }
            entityId = norm;
        }

        String snbt = "";
        if (payloadTag != null) {
            snbt = sanitizeAndSerialize(payloadTag);
            if (snbt == null) {
                return null;
            }
        }
        return new EntitySpec(entityId, entityHash, snbt);
    }

    private static boolean hasExtraEntityFields(CompoundTag ct) {
        for (String k : ct.keySet()) {
            if (!"id".equals(k) && !"entity".equals(k)
                && !"entity_hash".equals(k) && !"type_hash".equals(k)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Decodes a {@code marrow:mcp1} entity-preview payload without invoking {@link TagParser}
     * (pure byte helper for compile-only classpath tests).
     *
     * <p>Accepted encodings:
     * <ul>
     *   <li>UTF-8 {@code namespace:path} identifier (up to {@value #MAX_ENTITY_ID_LEN} bytes).</li>
     *   <li>UTF-8 SNBT compound {@code {...}} containing {@code id} (up to {@value #MAX_SNBT_BYTES} bytes).</li>
     *   <li>8-byte little-endian non-zero {@code u64} entity type {@code xxh64} hash.</li>
     *   <li>8-byte little-endian non-zero {@code u64} hash followed by UTF-8 SNBT compound {@code {...}}.</li>
     * </ul>
     */
    static RawEntityEntry decodeMcp1Raw(byte[] raw, int off, int len) {
        if (raw == null || off < 0 || len <= 0 || len > raw.length - off || len > MAX_SNBT_BYTES + 8) {
            return null;
        }
        if (len <= MAX_ENTITY_ID_LEN && looksLikeIdentifier(raw, off, len)) {
            String id = normalizeEntityId(new String(raw, off, len, StandardCharsets.UTF_8));
            return id != null ? new RawEntityEntry(id, 0L, "") : null;
        }
        int start = off;
        int end = off + len;
        while (start < end && isAsciiWhitespace(raw[start])) {
            start++;
        }
        while (end > start && isAsciiWhitespace(raw[end - 1])) {
            end--;
        }
        int tlen = end - start;
        if (tlen >= 2 && raw[start] == '{' && raw[end - 1] == '}') {
            if (tlen <= MAX_SNBT_BYTES) {
                String s = Mc264WorldOps.decodeStrictUtf8(raw, start, tlen);
                if (s != null && PlayerOpsCodec.checkSnbtLexicalBounds(s, MAX_NBT_DEPTH)) {
                    return new RawEntityEntry("", 0L, s);
                }
            }
            if (len != 8) {
                return null;
            }
        }
        if (len == 8) {
            long h = HostCallCodec.getLe64(raw, off);
            return h != 0L ? new RawEntityEntry("", h, "") : null;
        }
        if (len > 8) {
            int sStart = off + 8;
            int sEnd = off + len;
            while (sStart < sEnd && isAsciiWhitespace(raw[sStart])) {
                sStart++;
            }
            while (sEnd > sStart && isAsciiWhitespace(raw[sEnd - 1])) {
                sEnd--;
            }
            int sLen = sEnd - sStart;
            if (sLen >= 2 && sLen <= MAX_SNBT_BYTES && raw[sStart] == '{' && raw[sEnd - 1] == '}') {
                long h = HostCallCodec.getLe64(raw, off);
                if (h == 0L) {
                    return null;
                }
                String s = Mc264WorldOps.decodeStrictUtf8(raw, sStart, sLen);
                if (s != null && PlayerOpsCodec.checkSnbtLexicalBounds(s, MAX_NBT_DEPTH)) {
                    return new RawEntityEntry("", h, s);
                }
            }
        }
        return null;
    }

    /** Decodes and fully validates a {@code marrow:mcp1} entity-preview payload. */
    static EntitySpec resolveMcp1EntityEntry(byte[] raw, int off, int len) {
        RawEntityEntry entry = decodeMcp1Raw(raw, off, len);
        if (entry == null) {
            return null;
        }
        if (entry.rawSnbt().isEmpty()) {
            return new EntitySpec(entry.entityId(), entry.entityHash(), "");
        }
        CompoundTag parsed = parseBoundedSnbt(entry.rawSnbt());
        if (parsed == null) {
            // An 8-byte binary hash whose bytes happened to be bracketed by '{' and '}' is still
            // a valid u64 hash when it does not parse as SNBT.
            if (len == 8 && entry.entityId().isEmpty() && entry.entityHash() == 0L) {
                long h = HostCallCodec.getLe64(raw, off);
                return h != 0L ? new EntitySpec("", h, "") : null;
            }
            return null;
        }
        String entityId = entry.entityId();
        long entityHash = entry.entityHash();
        if (entityId.isEmpty() && entityHash == 0L) {
            String norm = normalizeEntityId(parsed.getStringOr("id", ""));
            if (norm == null) {
                return null;
            }
            entityId = norm;
        }
        String snbt = sanitizeAndSerialize(parsed);
        return snbt != null ? new EntitySpec(entityId, entityHash, snbt) : null;
    }

    private static boolean isAsciiWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\n' || b == '\r';
    }

    static boolean looksLikeIdentifier(byte[] raw, int off, int len) {
        int colons = 0;
        for (int i = 0; i < len; i++) {
            int c = raw[off + i] & 0xFF;
            if (c == ':') {
                if (i == 0 || i == len - 1 || ++colons > 1) {
                    return false;
                }
            } else if (!isIdentChar((char) c, colons == 1)) {
                return false;
            }
        }
        return colons == 1;
    }

    private static boolean isIdentChar(char c, boolean allowSlash) {
        return (c >= 'a' && c <= 'z')
            || (c >= '0' && c <= '9')
            || c == '_' || c == '-' || c == '.'
            || (allowSlash && c == '/');
    }

    /**
     * Validates and normalizes an entity type ID to {@code namespace:path}, returning {@code null}
     * if malformed, oversized, or forbidden for preview rendering.
     */
    static String normalizeEntityId(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > MAX_ENTITY_ID_LEN) {
            return null;
        }
        String norm = s.indexOf(':') >= 0 ? s : "minecraft:" + s;
        if (norm.length() > MAX_ENTITY_ID_LEN) {
            return null;
        }
        int colons = 0;
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if (c == ':') {
                if (i == 0 || i == norm.length() - 1 || ++colons > 1) {
                    return null;
                }
            } else if (!isIdentChar(c, colons == 1)) {
                return null;
            }
        }
        if (colons != 1 || isForbiddenPreviewEntityId(norm)) {
            return null;
        }
        return norm;
    }

    /** Returns {@code true} for forbidden/privileged or non-previewable entity type IDs. */
    static boolean isForbiddenPreviewEntityId(String rawId) {
        if (Mc264WorldOps.isForbiddenEntityId(rawId)) {
            return true;
        }
        String norm = rawId.indexOf(':') >= 0 ? rawId : "minecraft:" + rawId;
        return EXTRA_FORBIDDEN_PREVIEW_IDS.contains(norm);
    }

    /** Returns {@code true} if {@code s} exceeds {@code maxBytes} in UTF-8 or has unpaired surrogates. */
    static boolean utf8ByteLengthInvalidOrExceeds(String s, int maxBytes) {
        if (s == null || maxBytes < 0 || s.length() > maxBytes) {
            return true;
        }
        int bytes = 0;
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= n || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return true;
                }
                i++;
                bytes += 4;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            } else {
                bytes += 3;
            }
            if (bytes > maxBytes) {
                return true;
            }
        }
        return false;
    }

    /** Parses a bounded SNBT compound string using lexical and iterative NBT budget checks. */
    static CompoundTag parseBoundedSnbt(String rawSnbt) {
        if (rawSnbt == null) {
            return null;
        }
        String trimmed = rawSnbt.trim();
        if (trimmed.isEmpty()) {
            return new CompoundTag();
        }
        if (utf8ByteLengthInvalidOrExceeds(trimmed, MAX_SNBT_BYTES)) {
            return null;
        }
        if (!PlayerOpsCodec.checkSnbtLexicalBounds(trimmed, MAX_NBT_DEPTH)) {
            return null;
        }
        CompoundTag tag;
        try {
            tag = TagParser.parseCompoundFully(trimmed);
        } catch (CommandSyntaxException | RuntimeException ex) {
            return null;
        }
        if (tag == null || !Mc264WorldOps.checkTagBudget(tag, MAX_NBT_DEPTH, MAX_NBT_NODES, MAX_PARSED_NBT_BYTES)) {
            return null;
        }
        return tag;
    }

    /** Strips identity, world-position, passenger, inventory, AI, and transient damage tags in place. */
    static void sanitizePreviewTag(CompoundTag tag) {
        if (tag == null) {
            return;
        }
        for (String key : STRIPPED_PREVIEW_TAGS) {
            tag.remove(key);
        }
    }

    private static String sanitizeAndSerialize(CompoundTag tag) {
        sanitizePreviewTag(tag);
        if (tag.isEmpty()) {
            return "";
        }
        String snbt = tag.toString();
        return utf8ByteLengthInvalidOrExceeds(snbt, MAX_SNBT_BYTES) ? null : snbt;
    }

    // ---- EntityType resolution & bounded dummy-entity LRU ----

    /** Returns {@code true} only for summonable, non-player, non-forbidden entity types. */
    static boolean isAllowedEntityType(EntityType<?> type) {
        if (type == null || !type.canSummon()) {
            return false;
        }
        if (type == EntityTypes.PLAYER
            || type == EntityTypes.COMMAND_BLOCK_MINECART
            || type == EntityTypes.SPAWNER_MINECART
            || type == EntityTypes.LIGHTNING_BOLT
            || type == EntityTypes.MARKER
            || type == EntityTypes.FISHING_BOBBER) {
            return false;
        }
        Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        return key != null && !isForbiddenPreviewEntityId(key.toString());
    }

    /**
     * Resolves {@code spec} to a registered, allowed {@link EntityType}, using {@code getOptional}
     * so {@code DefaultedRegistry} never silently falls back to {@code minecraft:pig}.
     */
    static EntityType<?> resolveEntityType(EntitySpec spec) {
        if (spec == null) {
            return null;
        }
        if (!spec.entityId().isEmpty()) {
            String norm = normalizeEntityId(spec.entityId());
            if (norm == null) {
                return null;
            }
            Identifier id = Identifier.tryParse(norm);
            if (id == null) {
                return null;
            }
            Optional<EntityType<?>> opt = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
            if (opt.isEmpty()) {
                return null;
            }
            EntityType<?> type = opt.get();
            return isAllowedEntityType(type) ? type : null;
        }
        long hash = spec.entityHash();
        if (hash == 0L) {
            return null;
        }
        int sz = BuiltInRegistries.ENTITY_TYPE.size();
        Map<Long, EntityType<?>> idx = entityTypeByHash;
        if (indexedEntityTypeCount != sz) {
            HashMap<Long, EntityType<?>> built = new HashMap<>(Math.max(16, sz * 2));
            for (EntityType<?> t : BuiltInRegistries.ENTITY_TYPE) {
                if (t == null) {
                    continue;
                }
                Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(t);
                if (key != null) {
                    built.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), t);
                }
            }
            idx = built;
            entityTypeByHash = built;
            indexedEntityTypeCount = sz;
        }
        EntityType<?> hit = idx.get(Long.valueOf(hash));
        return isAllowedEntityType(hit) ? hit : null;
    }

    private static Entity resolveDummyEntity(ClientLevel level, EntitySpec spec) {
        if (level == null || spec == null) {
            return null;
        }
        synchronized (CACHE_LOCK) {
            ClientLevel bound = cachedLevelRef != null ? cachedLevelRef.get() : null;
            if (bound != level) {
                ENTITY_CACHE.clear();
                FAILED_CACHE.clear();
                cachedLevelRef = new WeakReference<>(level);
                warnedRenderFail = false;
                CACHE_EPOCH.incrementAndGet();
            }
            if (FAILED_CACHE.containsKey(spec)) {
                return null;
            }
            Entity cached = ENTITY_CACHE.get(spec);
            if (cached != null && !cached.isRemoved() && cached.level() == level) {
                return cached;
            }
        }

        Entity created;
        try {
            EntityType<?> type = resolveEntityType(spec);
            if (type == null) {
                markFailed(spec);
                return null;
            }
            created = type.create(level, EntitySpawnReason.LOAD);
            if (created == null || created instanceof Player) {
                markFailed(spec);
                return null;
            }
            created.setId(-1);
            created.setSilent(true);
            created.setNoGravity(true);
            if (!spec.snbt().isEmpty()) {
                CompoundTag overlayTag = parseBoundedSnbt(spec.snbt());
                if (overlayTag == null) {
                    markFailed(spec);
                    return null;
                }
                sanitizePreviewTag(overlayTag);
                if (!overlayTag.isEmpty()) {
                    // Merge onto the freshly created entity's defaults (matching TypedEntityData.loadInto)
                    // so partial SNBT such as {Color:14b} preserves default fields.
                    TagValueOutput baseOut =
                        TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
                    created.saveWithoutId(baseOut);
                    CompoundTag merged = baseOut.buildResult();
                    merged.merge(overlayTag);
                    created.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), merged));
                }
            }
            created.setId(-1);
            created.setSilent(true);
            created.setNoGravity(true);
            created.setPosRaw(0.0d, 0.0d, 0.0d);
            created.setDeltaMovement(0.0d, 0.0d, 0.0d);
            created.setYRot(0.0f);
            created.setXRot(0.0f);
            created.setYBodyRot(0.0f);
            created.setYHeadRot(0.0f);
            created.setOldPosAndRot();
            created.setOnGround(true);
            created.clearFire();
            created.setCustomNameVisible(false);
            if (created instanceof LivingEntity living) {
                living.yBodyRot = 0.0f;
                living.yBodyRotO = 0.0f;
                living.yHeadRot = 0.0f;
                living.yHeadRotO = 0.0f;
            }
            created.refreshDimensions();
        } catch (RuntimeException | LinkageError ex) {
            markFailed(spec);
            warnOnce("ENTITY_ITEM_CREATE_FAIL", spec, ex);
            return null;
        }

        synchronized (CACHE_LOCK) {
            ClientLevel bound = cachedLevelRef != null ? cachedLevelRef.get() : null;
            if (bound == level) {
                ENTITY_CACHE.put(spec, created);
            }
        }
        return created;
    }

    private static void warnOnce(String code, EntitySpec spec, Throwable ex) {
        synchronized (CACHE_LOCK) {
            if (warnedRenderFail) {
                return;
            }
            warnedRenderFail = true;
        }
        String target = spec == null
            ? "<null>"
            : (!spec.entityId().isEmpty() ? spec.entityId() : ("0x" + Long.toHexString(spec.entityHash())));
        System.err.println("[marrow] " + code + " (" + target + "): "
            + ex.getClass().getSimpleName() + ": " + ex.getMessage());
    }
}
