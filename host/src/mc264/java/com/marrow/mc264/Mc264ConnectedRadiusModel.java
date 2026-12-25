package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import com.mojang.math.Quadrant;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Client-only, neighbor-aware, chunk-baked {@code marrow:connected_radius} {@link BlockStateModel}
 * evaluator driven by {@code assets/<ns>/marrow_models/*.json}.
 *
 * <p>Evaluated purely in Java inside {@link Mc264MimicModels#onTesselateBlock} (and
 * {@link Mc264BlockScene}) with zero FFM calls, zero extra {@link BlockState} permutations, and a
 * bounded {@value #MAX_CACHED_MODELS}-entry LRU cache of baked {@link BlockStateModel}s.
 *
 * <p>Supports two modes:
 * <ul>
 *   <li>{@code "branch"}: centered core {@code [8-r, 8+r]} for {@code r = 1..8} with 6-way
 *       in-block sleeves {@code [8+r, 16]} / {@code [0, 8-r]} sized to {@code min(r, neighbor_r)},
 *       plus thick trunks {@code r = 9..24} ({@code [8-r, 0, 8-r]..[8+r, 16, 8+r]}) with 16 px
 *       tiled bark slabs and {@code thick_rings} (for example a {@code 48x48}
 *       {@code marrow:concentric_rings} sprite) plus a 1 px bark rim for {@code r < 8 * scale}.</li>
 *   <li>{@code "surface_root"}: ground-hugging core {@code [8-r, 0, 8-r]..[8+r, h, 8+r]} with
 *       4-way {@code NONE}/{@code LOW}/{@code MID}/{@code HIGH} stepped-slope sleeves inspecting
 *       {@code pos.relative(d)} and its {@code above()}/{@code below()} neighbors.</li>
 * </ul>
 *
 * <p>Each spec may declare an optional top-level {@code "when": { "<prop>": "<value>" }} predicate
 * (supporting {@code |}-separated alternatives and leading {@code !} negation, matching vanilla
 * multipart key-value terms). Up to {@value #MAX_SPECS_PER_BLOCK} valid specs may target the same
 * block; conditional specs are checked before unconditional specs in deterministic resource-ID
 * order, and the first match wins. When no spec matches a {@link BlockState}, {@link #resolveModel}
 * returns {@code fallback} so the block's normal {@code blockstates/*.json} model renders.
 */
public final class Mc264ConnectedRadiusModel {
    /** Resource directory scanned under {@code assets/<ns>/}. */
    public static final String MODELS_DIR = "marrow_models";
    /** Required {@code "type"} string inside {@code marrow_models/*.json}. */
    public static final String TYPE_ID = "marrow:connected_radius";
    /** Maximum cached baked {@link BlockStateModel} variants across all blocks. */
    public static final int MAX_CACHED_MODELS = 4096;
    /** Maximum bytes read from a single {@code marrow_models/*.json} file (256 KiB). */
    public static final int MAX_FILE_BYTES = 256 * 1024;
    /** Maximum supported branch radius (3x3 block trunk, {@code [-16, 32]}). */
    public static final int MAX_BRANCH_RADIUS = 24;
    /** Maximum supported in-block sleeve / surface-root radius. */
    public static final int MAX_SLEEVE_RADIUS = 8;
    /** Maximum overlay layers per spec (fits in an 8-bit cache-key mask). */
    public static final int MAX_OVERLAYS = 8;
    /** Maximum active {@code marrow:connected_radius} specs registered for a single block. */
    public static final int MAX_SPECS_PER_BLOCK = 8;

    /** Surface-root neighbor connection level: no connection. */
    public static final int ROOT_NONE = 0;
    /** Surface-root neighbor connection level: neighbor is one block lower. */
    public static final int ROOT_LOW = 1;
    /** Surface-root neighbor connection level: neighbor is at the same Y. */
    public static final int ROOT_MID = 2;
    /** Surface-root neighbor connection level: neighbor is one block higher (adds vertical riser). */
    public static final int ROOT_HIGH = 3;

    private static final float OVERLAY_EPS = 0.02f;
    private static final float[] SLAB_BOUNDS = { -16.0f, 0.0f, 16.0f, 32.0f };
    private static final int FACE_MASK_ALL = 0x3F;
    private static final int FACE_MASK_HORIZ = (1 << 2) | (1 << 3) | (1 << 4) | (1 << 5); // N, S, W, E

    /** Geometry mode for a {@code marrow:connected_radius} spec. */
    public enum Mode {
        BRANCH,
        SURFACE_ROOT
    }

    /** One per-face non-group block connection rule (exact ID, {@code #tag}, or {@code *} glob). */
    public record ConnectRule(String pattern, boolean isTag, int radius) {}

    /** Optional overlay sprite layer rendered slightly outside core (and optionally sleeve) faces. */
    public record OverlaySpec(
        Identifier sprite,
        int faceMask,
        int tintIndex,
        int emissive,
        boolean onSleeves,
        Map<String, String> when
    ) {}

    /** Parsed {@code marrow:connected_radius} JSON definition. */
    public record ModelSpec(
        Identifier blockId,
        Mode mode,
        String radiusProperty,
        int defaultRadius,
        int maxRadius,
        int sleeveMaxRadius,
        float heightScale,
        Identifier bark,
        Identifier rings,
        Identifier thickRings,
        int thickRingsScale,
        boolean ambientOcclusion,
        int tintIndex,
        int ringsTintIndex,
        int lightEmission,
        Set<String> connectGroups,
        List<List<ConnectRule>> connectBlocksByFace, // length 6, indexed by Direction.ordinal()
        List<OverlaySpec> overlays,
        Map<String, String> when
    ) {
        /** Normalizes a {@code null} or empty {@code when} map to {@link Map#of()}. */
        public ModelSpec {
            when = (when == null || when.isEmpty()) ? Map.of() : when;
        }

        boolean sharesGroup(ModelSpec other) {
            if (other == null) return false;
            for (String g : connectGroups) {
                if (other.connectGroups.contains(g)) return true;
            }
            return false;
        }
    }

    private record CompiledConnect(
        IdentityHashMap<Block, Integer> exact,
        List<TagRule> tags
    ) {
        static final CompiledConnect EMPTY = new CompiledConnect(new IdentityHashMap<>(), List.of());

        int matchRadius(BlockState state) {
            if (state == null || state.isAir()) return 0;
            if (!exact.isEmpty()) {
                Integer r = exact.get(state.getBlock());
                if (r != null) return r.intValue();
            }
            for (int i = 0; i < tags.size(); i++) {
                TagRule tr = tags.get(i);
                try {
                    if (state.is(tr.tag())) return tr.radius();
                } catch (RuntimeException ignored) {
                    // Unbound tag during early client load; fail closed.
                }
            }
            return 0;
        }
    }

    private record TagRule(TagKey<Block> tag, int radius) {}

    /** Compiled single-property predicate for a {@code "when"} entry (zero-allocation match). */
    record PropClause<T extends Comparable<T>>(Property<T> prop, List<T> values, boolean negated) {
        boolean matches(BlockState state) {
            if (!state.hasProperty(prop)) return false;
            return matchesValue(state.getValue(prop));
        }

        boolean matchesValue(T actual) {
            boolean hit = false;
            for (int i = 0; i < values.size(); i++) {
                if (actual.equals(values.get(i))) {
                    hit = true;
                    break;
                }
            }
            return negated ? !hit : hit;
        }
    }

    private static final PropClause<?>[] EMPTY_CLAUSES = new PropClause<?>[0];
    private static final Consumer<String> STDERR_WARN = msg -> System.err.println("[marrow-models] " + msg);

    private static boolean matchesAll(PropClause<?>[] clauses, BlockState state) {
        for (int i = 0; i < clauses.length; i++) {
            if (!clauses[i].matches(state)) return false;
        }
        return true;
    }

    private record CompiledSpec(
        ModelSpec spec,
        IntegerProperty radiusProp,
        PropClause<?>[] when,
        CompiledConnect[] connectByFace,
        List<PropClause<?>[]> overlayWhen
    ) {
        boolean matchesWhen(BlockState state) {
            return when.length == 0 || matchesAll(when, state);
        }

        int readRadius(BlockState state) {
            int r = spec.defaultRadius();
            if (radiusProp != null && state.hasProperty(radiusProp)) {
                r = state.getValue(radiusProp).intValue();
            }
            return Math.clamp(r, 1, spec.maxRadius());
        }

        int activeOverlayMask(BlockState state) {
            if (overlayWhen.isEmpty()) return 0;
            int mask = 0;
            for (int i = 0; i < overlayWhen.size(); i++) {
                PropClause<?>[] req = overlayWhen.get(i);
                if (req == null) continue; // invalid or unsatisfiable overlay predicate
                if (matchesAll(req, state)) mask |= (1 << i);
            }
            return mask;
        }
    }

    record CacheKey(Block block, int specIndex, long packed) {}

    private record BakedPart(
        List<BakedQuad>[] byDir,
        boolean ao,
        Material.Baked particle,
        int flags
    ) implements BlockStateModelPart {
        @Override
        public List<BakedQuad> getQuads(Direction dir) {
            return byDir[dir == null ? 6 : dir.ordinal()];
        }

        @Override
        public boolean useAmbientOcclusion() {
            return ao;
        }

        @Override
        public Material.Baked particleMaterial() {
            return particle;
        }

        @Override
        public int materialFlags() {
            return flags;
        }
    }

    private record BakedModel(
        BlockStateModelPart part,
        Material.Baked particle,
        int flags
    ) implements BlockStateModel {
        @Override
        public void collectParts(RandomSource random, List<BlockStateModelPart> out) {
            out.add(part);
        }

        @Override
        public Material.Baked particleMaterial() {
            return particle;
        }

        @Override
        public int materialFlags() {
            return flags;
        }
    }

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

    /** Single-read fast-path flag checked inside {@link Mc264MimicModels#onTesselateBlock}. */
    static volatile boolean hasAnySpecs;
    private static volatile Map<Block, CompiledSpec[]> specsByBlock = Collections.emptyMap();
    private static volatile TextureAtlas cachedBlockAtlas;
    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<CacheKey, BlockStateModel> LRU_CACHE =
        new LinkedHashMap<>(256, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override
            protected boolean removeEldestEntry(Map.Entry<CacheKey, BlockStateModel> eldest) {
                return size() > MAX_CACHED_MODELS;
            }
        };
    private static final Set<Identifier> WARNED_MISSING = ConcurrentHashMap.newKeySet();

    private Mc264ConnectedRadiusModel() {}

    /** Clears caches and reloads all {@code assets/<ns>/marrow_models/*.json} definitions. */
    public static void onModelsReloaded() {
        clearCache();
        WARNED_MISSING.clear();
        cachedBlockAtlas = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getResourceManager() == null) {
            specsByBlock = Collections.emptyMap();
            hasAnySpecs = false;
            return;
        }
        reloadFrom(mc.getResourceManager());
        refreshAtlas(mc);
    }

    /** Refreshes the cached {@code blocks} atlas pointer after all reload listeners complete. */
    public static void onResourceLoadFinished(Minecraft mc) {
        clearCache();
        if (mc != null) {
            refreshAtlas(mc);
        }
    }

    /** Clears all loaded specs and cached baked models on registry reset or shutdown. */
    public static void reset() {
        clearCache();
        WARNED_MISSING.clear();
        cachedBlockAtlas = null;
        specsByBlock = Collections.emptyMap();
        hasAnySpecs = false;
    }

    /** Returns the number of blocks with active {@code marrow:connected_radius} specs. */
    public static int activeBlockCount() {
        return specsByBlock.size();
    }

    /** Returns the current number of cached baked {@link BlockStateModel} variants. */
    public static int cacheSize() {
        synchronized (CACHE_LOCK) {
            return LRU_CACHE.size();
        }
    }

    private static void clearCache() {
        synchronized (CACHE_LOCK) {
            LRU_CACHE.clear();
        }
    }

    private static void refreshAtlas(Minecraft mc) {
        AtlasManager am = mc.getAtlasManager();
        if (am == null) return;
        try {
            TextureAtlas atlas = am.getAtlasOrThrow(AtlasIds.BLOCKS);
            if (atlas != null && atlas.missingSprite() != null) {
                cachedBlockAtlas = atlas;
            }
        } catch (RuntimeException ignored) {
            // Atlas may not be uploaded yet during early reload; resolved lazily on compile.
        }
    }

    private static TextureAtlas blockAtlas() {
        TextureAtlas a = cachedBlockAtlas;
        if (a != null && a.missingSprite() != null) return a;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        refreshAtlas(mc);
        return cachedBlockAtlas;
    }

    /** Scans {@code resourceManager} for {@code assets/<ns>/marrow_models/*.json} and installs specs. */
    public static void reloadFrom(ResourceManager resourceManager) {
        reloadFrom(resourceManager, Mc264ConnectedRadiusModel::lookupMarrowBlock, STDERR_WARN);
    }

    private static Block lookupMarrowBlock(Identifier id) {
        Optional<Block> blkOpt = BuiltInRegistries.BLOCK.getOptional(id);
        if (blkOpt.isEmpty() || !(blkOpt.get() instanceof MarrowBlockBases.MarrowBlockRef)) {
            return null;
        }
        return blkOpt.get();
    }

    static void reloadFrom(
        ResourceManager resourceManager,
        Function<Identifier, Block> blockLookup,
        Consumer<String> diag
    ) {
        if (resourceManager == null || blockLookup == null) {
            specsByBlock = Collections.emptyMap();
            hasAnySpecs = false;
            clearCache();
            return;
        }
        Map<Identifier, Resource> found;
        try {
            found = resourceManager.listResources(MODELS_DIR, id -> id.getPath().endsWith(".json"));
        } catch (RuntimeException e) {
            specsByBlock = Collections.emptyMap();
            hasAnySpecs = false;
            clearCache();
            return;
        }
        if (found.isEmpty()) {
            specsByBlock = Collections.emptyMap();
            hasAnySpecs = false;
            clearCache();
            return;
        }
        ArrayList<Map.Entry<Identifier, Resource>> entries = new ArrayList<>(found.entrySet());
        entries.sort(Comparator.comparing(e -> e.getKey().toString()));
        IdentityHashMap<Block, ArrayList<CompiledSpec>> accum = new IdentityHashMap<>();
        String prefix = MODELS_DIR + "/";
        for (Map.Entry<Identifier, Resource> e : entries) {
            Identifier fileId = e.getKey();
            String path = fileId.getPath();
            if (!path.startsWith(prefix) || path.length() <= prefix.length() + 5) continue;
            String rel = path.substring(prefix.length(), path.length() - 5);
            Identifier defaultBlockId = Identifier.tryBuild(fileId.getNamespace(), rel);
            if (defaultBlockId == null) continue;
            byte[] bytes = readBounded(e.getValue(), MAX_FILE_BYTES);
            if (bytes == null) continue;
            String source = fileId.toString();
            ModelSpec spec = parseJson(defaultBlockId, new String(bytes, StandardCharsets.UTF_8), source, diag);
            if (spec == null) continue;
            Block blk = blockLookup.apply(spec.blockId());
            if (blk == null) continue;
            CompiledSpec compiled = compileSpec(source, blk, spec, diag);
            if (compiled == null) continue;
            ArrayList<CompiledSpec> list = accum.computeIfAbsent(blk, k -> new ArrayList<>(2));
            if (list.size() >= MAX_SPECS_PER_BLOCK) {
                emitDiag(diag, "ignoring spec in " + source + ": block " + spec.blockId()
                    + " already has " + MAX_SPECS_PER_BLOCK + " specs (max " + MAX_SPECS_PER_BLOCK + ")");
                continue;
            }
            list.add(compiled);
        }
        IdentityHashMap<Block, CompiledSpec[]> next = new IdentityHashMap<>(accum.size());
        for (Map.Entry<Block, ArrayList<CompiledSpec>> e : accum.entrySet()) {
            ArrayList<CompiledSpec> list = e.getValue();
            if (list.size() > 1) {
                // Stable sort keeps conditional specs ahead of unconditional defaults in fileId order.
                list.sort(Comparator.comparing(cs -> cs.when().length == 0));
            }
            next.put(e.getKey(), list.toArray(new CompiledSpec[0]));
        }
        specsByBlock = next.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(next);
        hasAnySpecs = !next.isEmpty();
        clearCache();
    }

    private static byte[] readBounded(Resource res, int maxBytes) {
        try (InputStream in = res.open()) {
            byte[] data = in.readNBytes(maxBytes + 1);
            return data.length <= maxBytes ? data : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static CompiledSpec compileSpec(String source, Block blk, ModelSpec spec, Consumer<String> diag) {
        Function<String, Property<?>> propLookup = blk.getStateDefinition()::getProperty;
        PropClause<?>[] topWhen = compileWhen(
            propLookup, spec.when(), source, "spec for " + spec.blockId(), diag);
        if (topWhen == null) {
            return null;
        }
        IntegerProperty rProp = null;
        Property<?> raw = propLookup.apply(spec.radiusProperty());
        if (raw instanceof IntegerProperty ip) {
            rProp = ip;
        }
        CompiledConnect[] byFace = new CompiledConnect[6];
        for (int f = 0; f < 6; f++) {
            List<ConnectRule> rules = spec.connectBlocksByFace().get(f);
            if (rules.isEmpty()) {
                byFace[f] = CompiledConnect.EMPTY;
                continue;
            }
            IdentityHashMap<Block, Integer> exact = new IdentityHashMap<>();
            ArrayList<TagRule> tags = new ArrayList<>();
            for (ConnectRule cr : rules) {
                if (cr.isTag()) {
                    Identifier tid = Identifier.tryParse(cr.pattern());
                    if (tid != null) {
                        tags.add(new TagRule(TagKey.create(Registries.BLOCK, tid), cr.radius()));
                    }
                } else if (cr.pattern().indexOf('*') >= 0) {
                    for (Block cand : BuiltInRegistries.BLOCK) {
                        Identifier cid = BuiltInRegistries.BLOCK.getKey(cand);
                        if (cid != null && Mc264WorldgenRemovals.globMatches(cr.pattern(), cid.toString())) {
                            exact.putIfAbsent(cand, Integer.valueOf(cr.radius()));
                        }
                    }
                } else {
                    Identifier bid = Identifier.tryParse(cr.pattern());
                    if (bid != null) {
                        BuiltInRegistries.BLOCK.getOptional(bid)
                            .ifPresent(b -> exact.put(b, Integer.valueOf(cr.radius())));
                    }
                }
            }
            byFace[f] = (exact.isEmpty() && tags.isEmpty())
                ? CompiledConnect.EMPTY : new CompiledConnect(exact, List.copyOf(tags));
        }
        ArrayList<PropClause<?>[]> whenList = new ArrayList<>(spec.overlays().size());
        for (int i = 0; i < spec.overlays().size(); i++) {
            OverlaySpec ov = spec.overlays().get(i);
            if (ov.when().isEmpty()) {
                whenList.add(EMPTY_CLAUSES);
                continue;
            }
            whenList.add(compileWhen(
                propLookup, ov.when(), source, "overlay " + i + " for " + spec.blockId(), diag));
        }
        return new CompiledSpec(spec, rProp, topWhen, byFace, Collections.unmodifiableList(whenList));
    }

    /**
     * Compiles a parsed {@code "when"} map against {@code propLookup}. Returns {@link #EMPTY_CLAUSES}
     * when {@code when} is empty, or {@code null} (after emitting a diagnostic) if any property is
     * unknown, any value is invalid or non-canonical, or a clause matches no possible value.
     */
    static PropClause<?>[] compileWhen(
        Function<String, Property<?>> propLookup,
        Map<String, String> when,
        String source,
        String context,
        Consumer<String> diag
    ) {
        if (when == null || when.isEmpty()) return EMPTY_CLAUSES;
        PropClause<?>[] out = new PropClause<?>[when.size()];
        int idx = 0;
        for (Map.Entry<String, String> we : when.entrySet()) {
            String key = we.getKey();
            Property<?> p = propLookup.apply(key);
            if (p == null) {
                emitDiag(diag, "ignoring " + context + " in " + source
                    + ": unknown 'when' property '" + key + "'");
                return null;
            }
            PropClause<?> clause = compileClause(p, we.getValue(), source, context, diag);
            if (clause == null) {
                return null;
            }
            out[idx++] = clause;
        }
        return out;
    }

    static <T extends Comparable<T>> PropClause<T> compileClause(
        Property<T> prop,
        String raw,
        String source,
        String context,
        Consumer<String> diag
    ) {
        if (!hasValidWhenTerms(raw)) {
            emitDiag(diag, "ignoring " + context + " in " + source
                + ": malformed 'when' value '" + raw + "' for property '" + prop.getName() + "'");
            return null;
        }
        ArrayList<T> termVals = new ArrayList<>(2);
        ArrayList<Boolean> termNegs = new ArrayList<>(2);
        boolean anyNeg = false;
        int start = 0;
        int len = raw.length();
        while (true) {
            int bar = raw.indexOf('|', start);
            int end = bar < 0 ? len : bar;
            boolean neg = raw.charAt(start) == '!';
            String token = raw.substring(neg ? start + 1 : start, end);
            Optional<T> parsed = prop.getValue(token);
            if (parsed.isEmpty() || !prop.getName(parsed.get()).equals(token)) {
                emitDiag(diag, "ignoring " + context + " in " + source
                    + ": invalid 'when' value '" + token + "' for property '" + prop.getName() + "'");
                return null;
            }
            termVals.add(parsed.get());
            termNegs.add(Boolean.valueOf(neg));
            if (neg) anyNeg = true;
            if (bar < 0) break;
            start = bar + 1;
        }
        if (termVals.size() == 1) {
            if (anyNeg && prop.getPossibleValues().size() <= 1) {
                emitDiag(diag, "ignoring " + context + " in " + source
                    + ": 'when' condition '" + prop.getName() + "=" + raw + "' matches no state");
                return null;
            }
            return new PropClause<>(prop, List.of(termVals.get(0)), anyNeg);
        }
        if (!anyNeg) {
            ArrayList<T> dedup = new ArrayList<>(termVals.size());
            for (int i = 0; i < termVals.size(); i++) {
                T v = termVals.get(i);
                if (!dedup.contains(v)) dedup.add(v);
            }
            return new PropClause<>(prop, List.copyOf(dedup), false);
        }
        // Multiple terms including negation: match vanilla KeyValueCondition.Terms (OR of terms).
        ArrayList<T> allowed = new ArrayList<>();
        for (T cand : prop.getPossibleValues()) {
            for (int i = 0; i < termVals.size(); i++) {
                boolean eq = cand.equals(termVals.get(i));
                if (termNegs.get(i).booleanValue() ? !eq : eq) {
                    allowed.add(cand);
                    break;
                }
            }
        }
        if (allowed.isEmpty()) {
            emitDiag(diag, "ignoring " + context + " in " + source
                + ": 'when' condition '" + prop.getName() + "=" + raw + "' matches no state");
            return null;
        }
        return new PropClause<>(prop, List.copyOf(allowed), false);
    }

    private static int selectSpecIndex(CompiledSpec[] list, BlockState state) {
        if (list == null || state == null) return -1;
        for (int i = 0; i < list.length; i++) {
            if (list[i].matchesWhen(state)) return i;
        }
        return -1;
    }

    private static CompiledSpec selectSpec(Map<Block, CompiledSpec[]> map, BlockState state) {
        if (state == null) return null;
        CompiledSpec[] list = map.get(state.getBlock());
        int idx = selectSpecIndex(list, state);
        return idx >= 0 ? list[idx] : null;
    }

    private static long computePackedKey(
        Map<Block, CompiledSpec[]> map,
        CompiledSpec cs,
        BlockAndTintGetter getter,
        BlockPos pos,
        BlockState state
    ) {
        int r = cs.readRadius(state);
        int overlayMask = cs.activeOverlayMask(state);
        return cs.spec().mode() == Mode.SURFACE_ROOT
            ? computeSurfaceRootKey(map, cs, getter, pos, r, overlayMask)
            : computeBranchKey(map, cs, getter, pos, r, overlayMask);
    }

    static int specCountForBlock(Block block) {
        if (block == null) return 0;
        CompiledSpec[] list = specsByBlock.get(block);
        return list != null ? list.length : 0;
    }

    static ModelSpec matchSpecForTest(BlockState state) {
        CompiledSpec cs = selectSpec(specsByBlock, state);
        return cs != null ? cs.spec() : null;
    }

    static CacheKey resolveCacheKeyForTest(BlockAndTintGetter getter, BlockPos pos, BlockState state) {
        if (!hasAnySpecs || getter == null || pos == null || state == null) return null;
        Map<Block, CompiledSpec[]> map = specsByBlock;
        Block blk = state.getBlock();
        CompiledSpec[] list = map.get(blk);
        int specIndex = selectSpecIndex(list, state);
        if (specIndex < 0) return null;
        return new CacheKey(blk, specIndex, computePackedKey(map, list[specIndex], getter, pos, state));
    }

    /**
     * Resolves the neighbor-aware {@link BlockStateModel} for {@code (getter, pos, state)}, or
     * returns {@code fallback} when {@code state} matches no {@code marrow:connected_radius} spec
     * (including when top-level {@code "when"} predicates do not match) or the block atlas is not
     * yet ready.
     */
    public static BlockStateModel resolveModel(
        BlockAndTintGetter getter,
        BlockPos pos,
        BlockState state,
        BlockStateModel fallback
    ) {
        if (!hasAnySpecs || getter == null || pos == null || state == null) {
            return fallback;
        }
        Map<Block, CompiledSpec[]> map = specsByBlock;
        Block blk = state.getBlock();
        CompiledSpec[] list = map.get(blk);
        int specIndex = selectSpecIndex(list, state);
        if (specIndex < 0) {
            return fallback;
        }
        CompiledSpec cs = list[specIndex];
        TextureAtlas atlas = blockAtlas();
        if (atlas == null) {
            return fallback;
        }
        long packed = computePackedKey(map, cs, getter, pos, state);
        CacheKey key = new CacheKey(blk, specIndex, packed);
        synchronized (CACHE_LOCK) {
            BlockStateModel hit = LRU_CACHE.get(key);
            if (hit != null) return hit;
        }
        BlockStateModel baked = cs.spec().mode() == Mode.SURFACE_ROOT
            ? bakeSurfaceRoot(atlas, cs.spec(), packed)
            : bakeBranch(atlas, cs.spec(), packed);
        if (baked == null) {
            return fallback;
        }
        synchronized (CACHE_LOCK) {
            BlockStateModel existing = LRU_CACHE.putIfAbsent(key, baked);
            return existing != null ? existing : baked;
        }
    }

    /**
     * Packs branch key bits into one {@code long}:
     * {@code r:5@0, nr[0..5]:6*4@5, capMask:6@29, overlayMask:8@35, thickCull:2@43}.
     */
    static long packBranchKey(int r, int[] nr, int capMask, int overlayMask, int thickCull) {
        long k = (r & 0x1FL);
        for (int i = 0; i < 6; i++) {
            k |= ((long) (nr[i] & 0xF)) << (5 + i * 4);
        }
        k |= ((long) (capMask & 0x3F)) << 29;
        k |= ((long) (overlayMask & 0xFF)) << 35;
        k |= ((long) (thickCull & 0x3)) << 43;
        return k;
    }

    /**
     * Packs surface-root key bits into one {@code long}:
     * {@code r:5@0, hr[0..3]:4*4@5, lvl[0..3]:4*2@21, overlayMask:8@35, modeBit:1@62}.
     * Horizontal indices {@code 0..3} correspond to {@code NORTH, SOUTH, WEST, EAST}.
     */
    static long packSurfaceRootKey(int r, int[] hr, int[] lvl, int overlayMask) {
        long k = (1L << 62) | (r & 0x1FL);
        for (int i = 0; i < 4; i++) {
            k |= ((long) (hr[i] & 0xF)) << (5 + i * 4);
            k |= ((long) (lvl[i] & 0x3)) << (21 + i * 2);
        }
        k |= ((long) (overlayMask & 0xFF)) << 35;
        return k;
    }

    private static long computeBranchKey(
        Map<Block, CompiledSpec[]> map,
        CompiledSpec cs,
        BlockAndTintGetter getter,
        BlockPos pos,
        int r,
        int overlayMask
    ) {
        ModelSpec spec = cs.spec();
        int[] nr = new int[6];
        int capMask = 0;
        int thickCull = 0;
        int sleeveCap = Math.min(r, spec.sleeveMaxRadius());
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        Direction[] dirs = Direction.values();
        for (int i = 0; i < 6; i++) {
            Direction d = dirs[i];
            mp.setWithOffset(pos, d);
            BlockState ns = getter.getBlockState(mp);
            if (ns == null || ns.isAir()) continue;
            CompiledSpec ncs = selectSpec(map, ns);
            if (ncs != null && ncs.spec().mode() == Mode.BRANCH && spec.sharesGroup(ncs.spec())) {
                int neighborR = ncs.readRadius(ns);
                nr[i] = Math.min(sleeveCap, Math.min(neighborR, MAX_SLEEVE_RADIUS));
                if (r > 8 && neighborR >= r) {
                    if (d == Direction.DOWN) thickCull |= 1;
                    else if (d == Direction.UP) thickCull |= 2;
                }
                continue;
            }
            if (r < 8) {
                int mr = cs.connectByFace()[i].matchRadius(ns);
                if (mr > 0) {
                    nr[i] = Math.min(sleeveCap, Math.min(mr, MAX_SLEEVE_RADIUS));
                    capMask |= (1 << i);
                }
            }
        }
        return packBranchKey(r, nr, capMask, overlayMask, thickCull);
    }

    private static Direction horizDir(int idx) {
        return switch (idx) {
            case 0 -> Direction.NORTH;
            case 1 -> Direction.SOUTH;
            case 2 -> Direction.WEST;
            default -> Direction.EAST;
        };
    }

    private static long computeSurfaceRootKey(
        Map<Block, CompiledSpec[]> map,
        CompiledSpec cs,
        BlockAndTintGetter getter,
        BlockPos pos,
        int r,
        int overlayMask
    ) {
        ModelSpec spec = cs.spec();
        int[] hr = new int[4];
        int[] lvl = new int[4];
        int sleeveCap = Math.min(r, spec.sleeveMaxRadius());
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 4; i++) {
            Direction d = horizDir(i);
            int fOrd = d.ordinal();
            mp.setWithOffset(pos, d);
            int midR = matchRootNeighbor(map, cs, fOrd, getter.getBlockState(mp), true);
            if (midR > 0) {
                hr[i] = Math.min(sleeveCap, midR);
                lvl[i] = ROOT_MID;
                continue;
            }
            mp.move(Direction.UP);
            int highR = matchRootNeighbor(map, cs, fOrd, getter.getBlockState(mp), true);
            if (highR > 0) {
                hr[i] = Math.min(sleeveCap, highR);
                lvl[i] = ROOT_HIGH;
                continue;
            }
            mp.move(0, -2, 0);
            int lowR = matchRootNeighbor(map, cs, fOrd, getter.getBlockState(mp), false);
            if (lowR > 0) {
                hr[i] = Math.min(sleeveCap, lowR);
                lvl[i] = ROOT_LOW;
            }
        }
        return packSurfaceRootKey(r, hr, lvl, overlayMask);
    }

    private static int matchRootNeighbor(
        Map<Block, CompiledSpec[]> map,
        CompiledSpec cs,
        int faceOrd,
        BlockState ns,
        boolean allowBranch
    ) {
        if (ns == null || ns.isAir()) return 0;
        CompiledSpec ncs = selectSpec(map, ns);
        if (ncs != null && cs.spec().sharesGroup(ncs.spec())) {
            if (ncs.spec().mode() == Mode.SURFACE_ROOT || allowBranch) {
                return Math.min(ncs.readRadius(ns), MAX_SLEEVE_RADIUS);
            }
        }
        if (allowBranch) {
            return cs.connectByFace()[faceOrd].matchRadius(ns);
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static List<BakedQuad>[] newQuadBuckets() {
        List<BakedQuad>[] arr = (List<BakedQuad>[]) new List<?>[7];
        for (int i = 0; i < 7; i++) {
            arr[i] = new ArrayList<>();
        }
        return arr;
    }

    private static TextureAtlasSprite spriteOrMissing(TextureAtlas atlas, Identifier id) {
        TextureAtlasSprite s = atlas.getSprite(id);
        if (s == null || s == atlas.missingSprite()) {
            WARNED_MISSING.add(id);
            return atlas.missingSprite();
        }
        return s;
    }

    private static BakedQuad.MaterialInfo matInfo(TextureAtlasSprite sprite, int tintIndex, int light) {
        Material.Baked mb = new Material.Baked(sprite, false);
        return BakedQuad.MaterialInfo.of(mb, sprite.transparency(), tintIndex, null, light);
    }

    private static BlockStateModel bakeBranch(TextureAtlas atlas, ModelSpec spec, long packed) {
        int r = (int) (packed & 0x1FL);
        int[] nr = new int[6];
        for (int i = 0; i < 6; i++) {
            nr[i] = (int) ((packed >>> (5 + i * 4)) & 0xFL);
        }
        int capMask = (int) ((packed >>> 29) & 0x3FL);
        int overlayMask = (int) ((packed >>> 35) & 0xFFL);
        int thickCull = (int) ((packed >>> 43) & 0x3L);

        TextureAtlasSprite barkSp = spriteOrMissing(atlas, spec.bark());
        TextureAtlasSprite ringsSp = spriteOrMissing(atlas, spec.rings());
        Material.Baked particle = new Material.Baked(barkSp, false);
        BakedQuad.MaterialInfo barkMi = matInfo(barkSp, spec.tintIndex(), spec.lightEmission());
        BakedQuad.MaterialInfo ringsMi = matInfo(ringsSp, spec.ringsTintIndex(), spec.lightEmission());
        int flags = barkMi.flags() | ringsMi.flags();

        List<BakedQuad>[] buckets = newQuadBuckets();
        if (r > 8) {
            flags |= bakeThickBranch(atlas, spec, r, thickCull, overlayMask, barkMi, ringsMi, buckets);
            return finishModel(buckets, spec.ambientOcclusion(), particle, flags);
        }

        float lo = 8.0f - r;
        float hi = 8.0f + r;
        Vector3f cFrom = new Vector3f(lo, lo, lo);
        Vector3f cTo = new Vector3f(hi, hi, hi);
        boolean hasY = nr[Direction.DOWN.ordinal()] > 0 || nr[Direction.UP.ordinal()] > 0;
        boolean hasZ = nr[Direction.NORTH.ordinal()] > 0 || nr[Direction.SOUTH.ordinal()] > 0;
        boolean hasX = nr[Direction.WEST.ordinal()] > 0 || nr[Direction.EAST.ordinal()] > 0;
        Direction[] dirs = Direction.values();

        for (int i = 0; i < 6; i++) {
            Direction d = dirs[i];
            int sr = nr[i];
            if (r < 8 && sr >= r) {
                continue; // Sleeve completely covers this core face.
            }
            boolean useRings;
            if (d == Direction.UP || d == Direction.DOWN) {
                useRings = hasY || (!hasX && !hasZ);
            } else if (d == Direction.EAST || d == Direction.WEST) {
                useRings = hasX && !hasY && !hasZ && sr == 0;
            } else {
                useRings = hasZ && !hasY && !hasX && sr == 0;
            }
            Quadrant rot = Quadrant.R0;
            if (!useRings && (d == Direction.UP || d == Direction.DOWN) && hasX && !hasZ) {
                rot = Quadrant.R90;
            } else if (!useRings && !hasY && hasX && !hasZ && (d == Direction.NORTH || d == Direction.SOUTH)) {
                rot = Quadrant.R90;
            } else if (!useRings && !hasY && hasZ && !hasX && (d == Direction.WEST || d == Direction.EAST)) {
                rot = Quadrant.R90;
            }
            int bucket = (r == 8) ? i : 6;
            emitFace(buckets[bucket], cFrom, cTo, d, useRings ? ringsMi : barkMi, rot);
        }

        // 6-way in-block sleeves for r < 8.
        if (r < 8) {
            for (int i = 0; i < 6; i++) {
                int sr = nr[i];
                if (sr <= 0) continue;
                Direction d = dirs[i];
                float slo = 8.0f - sr;
                float shi = 8.0f + sr;
                Vector3f sFrom;
                Vector3f sTo;
                switch (d) {
                    case DOWN -> { sFrom = new Vector3f(slo, 0.0f, slo); sTo = new Vector3f(shi, lo, shi); }
                    case UP -> { sFrom = new Vector3f(slo, hi, slo); sTo = new Vector3f(shi, 16.0f, shi); }
                    case NORTH -> { sFrom = new Vector3f(slo, slo, 0.0f); sTo = new Vector3f(shi, shi, lo); }
                    case SOUTH -> { sFrom = new Vector3f(slo, slo, hi); sTo = new Vector3f(shi, shi, 16.0f); }
                    case WEST -> { sFrom = new Vector3f(0.0f, slo, slo); sTo = new Vector3f(lo, shi, shi); }
                    case EAST -> { sFrom = new Vector3f(hi, slo, slo); sTo = new Vector3f(16.0f, shi, shi); }
                    default -> throw new IllegalStateException();
                }
                Direction opp = d.getOpposite();
                for (int f = 0; f < 6; f++) {
                    Direction fd = dirs[f];
                    if (fd == opp) continue;
                    if (fd == d) {
                        if ((capMask & (1 << i)) != 0) {
                            emitFace(buckets[i], sFrom, sTo, fd, ringsMi, Quadrant.R0);
                        }
                        continue;
                    }
                    Quadrant rot = sleeveBarkRotation(d, fd);
                    emitFace(buckets[6], sFrom, sTo, fd, barkMi, rot);
                }
            }
        }

        // Optional overlays on core (and optionally sleeves).
        if (overlayMask != 0) {
            for (int oi = 0; oi < spec.overlays().size(); oi++) {
                if ((overlayMask & (1 << oi)) == 0) continue;
                OverlaySpec ov = spec.overlays().get(oi);
                TextureAtlasSprite ovSp = spriteOrMissing(atlas, ov.sprite());
                BakedQuad.MaterialInfo ovMi = matInfo(ovSp, ov.tintIndex(), ov.emissive());
                flags |= ovMi.flags();
                float eps = OVERLAY_EPS * (oi + 1);
                Vector3f oFrom = new Vector3f(lo - eps, lo - eps, lo - eps);
                Vector3f oTo = new Vector3f(hi + eps, hi + eps, hi + eps);
                for (int i = 0; i < 6; i++) {
                    if ((ov.faceMask() & (1 << i)) == 0) continue;
                    if (r < 8 && nr[i] >= r) continue;
                    Direction d = dirs[i];
                    CuboidFace.UVs uvs = Mc264FluidBoxModel.faceUvs(cFrom, cTo, d);
                    buckets[6].add(FaceBakery.bakeQuad(
                        COPY_INTERNER, oFrom, oTo, uvs, Quadrant.R0, ovMi, d, BlockModelRotation.IDENTITY, null));
                }
                if (ov.onSleeves() && r < 8) {
                    for (int i = 0; i < 6; i++) {
                        int sr = nr[i];
                        if (sr <= 0) continue;
                        Direction d = dirs[i];
                        float slo = 8.0f - sr;
                        float shi = 8.0f + sr;
                        Vector3f sFrom;
                        Vector3f sTo;
                        switch (d) {
                            case DOWN -> { sFrom = new Vector3f(slo, 0.0f, slo); sTo = new Vector3f(shi, lo, shi); }
                            case UP -> { sFrom = new Vector3f(slo, hi, slo); sTo = new Vector3f(shi, 16.0f, shi); }
                            case NORTH -> { sFrom = new Vector3f(slo, slo, 0.0f); sTo = new Vector3f(shi, shi, lo); }
                            case SOUTH -> { sFrom = new Vector3f(slo, slo, hi); sTo = new Vector3f(shi, shi, 16.0f); }
                            case WEST -> { sFrom = new Vector3f(0.0f, slo, slo); sTo = new Vector3f(lo, shi, shi); }
                            case EAST -> { sFrom = new Vector3f(hi, slo, slo); sTo = new Vector3f(16.0f, shi, shi); }
                            default -> throw new IllegalStateException();
                        }
                        Vector3f osFrom = new Vector3f(sFrom.x - eps, sFrom.y - eps, sFrom.z - eps);
                        Vector3f osTo = new Vector3f(sTo.x + eps, sTo.y + eps, sTo.z + eps);
                        for (int f = 0; f < 6; f++) {
                            Direction fd = dirs[f];
                            if (fd == d || fd == d.getOpposite() || (ov.faceMask() & (1 << f)) == 0) continue;
                            CuboidFace.UVs uvs = Mc264FluidBoxModel.faceUvs(sFrom, sTo, fd);
                            buckets[6].add(FaceBakery.bakeQuad(
                                COPY_INTERNER, osFrom, osTo, uvs, Quadrant.R0, ovMi, fd, BlockModelRotation.IDENTITY, null));
                        }
                    }
                }
            }
        }
        return finishModel(buckets, spec.ambientOcclusion(), particle, flags);
    }

    private static int bakeThickBranch(
        TextureAtlas atlas,
        ModelSpec spec,
        int r,
        int thickCull,
        int overlayMask,
        BakedQuad.MaterialInfo barkMi,
        BakedQuad.MaterialInfo ringsMi,
        List<BakedQuad>[] buckets
    ) {
        int flags = 0;
        float lo = 8.0f - r;
        float hi = 8.0f + r;
        List<BakedQuad> out = buckets[6]; // Uncullable because quads extend outside [0, 16].

        // 4 horizontal bark faces split on 16 px boundaries so UVs never stretch or clamp.
        emitTiledHorizontalSides(out, lo, hi, 0.0f, 16.0f, 0.0f, FACE_MASK_HORIZ, barkMi);

        // Top and bottom caps.
        boolean hasThickRings = spec.thickRings() != null;
        BakedQuad.MaterialInfo thickMi = ringsMi;
        if (hasThickRings) {
            TextureAtlasSprite ts = spriteOrMissing(atlas, spec.thickRings());
            thickMi = matInfo(ts, spec.ringsTintIndex(), spec.lightEmission());
            flags |= thickMi.flags();
        }
        if ((thickCull & 1) == 0) {
            emitThickCap(out, r, lo, hi, Direction.DOWN, hasThickRings, spec.thickRingsScale(), thickMi, barkMi);
        }
        if ((thickCull & 2) == 0) {
            emitThickCap(out, r, lo, hi, Direction.UP, hasThickRings, spec.thickRingsScale(), thickMi, barkMi);
        }

        // Optional overlays on thick trunk horizontal faces.
        if (overlayMask != 0) {
            for (int oi = 0; oi < spec.overlays().size(); oi++) {
                if ((overlayMask & (1 << oi)) == 0) continue;
                OverlaySpec ov = spec.overlays().get(oi);
                TextureAtlasSprite ovSp = spriteOrMissing(atlas, ov.sprite());
                BakedQuad.MaterialInfo ovMi = matInfo(ovSp, ov.tintIndex(), ov.emissive());
                flags |= ovMi.flags();
                emitTiledHorizontalSides(out, lo, hi, 0.0f, 16.0f, OVERLAY_EPS * (oi + 1), ov.faceMask(), ovMi);
            }
        }
        return flags;
    }

    private static void emitTiledHorizontalSides(
        List<BakedQuad> out,
        float lo,
        float hi,
        float y0,
        float y1,
        float eps,
        int faceMask,
        BakedQuad.MaterialInfo mi
    ) {
        for (int s = 0; s < SLAB_BOUNDS.length - 1; s++) {
            float a = Math.max(lo, SLAB_BOUNDS[s]);
            float b = Math.min(hi, SLAB_BOUNDS[s + 1]);
            if (b - a <= 0.001f) continue;
            float base = SLAB_BOUNDS[s];
            float u0 = a - base;
            float u1 = b - base;
            float v0 = 16.0f - y1;
            float v1 = 16.0f - y0;
            if ((faceMask & (1 << Direction.NORTH.ordinal())) != 0) {
                out.add(FaceBakery.bakeQuad(
                    COPY_INTERNER,
                    new Vector3f(a, y0, lo - eps), new Vector3f(b, y1, hi + eps),
                    new CuboidFace.UVs(16.0f - u1, v0, 16.0f - u0, v1),
                    Quadrant.R0, mi, Direction.NORTH, BlockModelRotation.IDENTITY, null));
            }
            if ((faceMask & (1 << Direction.SOUTH.ordinal())) != 0) {
                out.add(FaceBakery.bakeQuad(
                    COPY_INTERNER,
                    new Vector3f(a, y0, lo - eps), new Vector3f(b, y1, hi + eps),
                    new CuboidFace.UVs(u0, v0, u1, v1),
                    Quadrant.R0, mi, Direction.SOUTH, BlockModelRotation.IDENTITY, null));
            }
            if ((faceMask & (1 << Direction.WEST.ordinal())) != 0) {
                out.add(FaceBakery.bakeQuad(
                    COPY_INTERNER,
                    new Vector3f(lo - eps, y0, a), new Vector3f(hi + eps, y1, b),
                    new CuboidFace.UVs(u0, v0, u1, v1),
                    Quadrant.R0, mi, Direction.WEST, BlockModelRotation.IDENTITY, null));
            }
            if ((faceMask & (1 << Direction.EAST.ordinal())) != 0) {
                out.add(FaceBakery.bakeQuad(
                    COPY_INTERNER,
                    new Vector3f(lo - eps, y0, a), new Vector3f(hi + eps, y1, b),
                    new CuboidFace.UVs(16.0f - u1, v0, 16.0f - u0, v1),
                    Quadrant.R0, mi, Direction.EAST, BlockModelRotation.IDENTITY, null));
            }
        }
    }

    private static void emitThickCap(
        List<BakedQuad> out,
        int r,
        float lo,
        float hi,
        Direction dir,
        boolean hasThickRings,
        int scale,
        BakedQuad.MaterialInfo ringsMi,
        BakedQuad.MaterialInfo barkMi
    ) {
        if (hasThickRings) {
            float half = 8.0f * scale;
            if (r >= half) {
                out.add(FaceBakery.bakeQuad(
                    COPY_INTERNER,
                    new Vector3f(lo, 0.0f, lo), new Vector3f(hi, 16.0f, hi),
                    new CuboidFace.UVs(0.0f, 0.0f, 16.0f, 16.0f),
                    Quadrant.R0, ringsMi, dir, BlockModelRotation.IDENTITY, null));
                return;
            }
            // Inner concentric rings at exact 16 px/block texel density + crisp 1 px outer bark rim.
            float ilo = lo + 1.0f;
            float ihi = hi - 1.0f;
            float uv0 = (half - (r - 1)) / scale;
            float uv1 = (half + (r - 1)) / scale;
            out.add(FaceBakery.bakeQuad(
                COPY_INTERNER,
                new Vector3f(ilo, 0.0f, ilo), new Vector3f(ihi, 16.0f, ihi),
                new CuboidFace.UVs(uv0, uv0, uv1, uv1),
                Quadrant.R0, ringsMi, dir, BlockModelRotation.IDENTITY, null));
            emitTiledCapRect(out, lo, hi, lo, ilo, dir, barkMi); // north rim
            emitTiledCapRect(out, lo, hi, ihi, hi, dir, barkMi); // south rim
            emitTiledCapRect(out, lo, ilo, ilo, ihi, dir, barkMi); // west rim
            emitTiledCapRect(out, ihi, hi, ilo, ihi, dir, barkMi); // east rim
            return;
        }
        emitTiledCapRect(out, lo, hi, lo, hi, dir, ringsMi);
    }

    private static void emitTiledCapRect(
        List<BakedQuad> out,
        float x0, float x1, float z0, float z1,
        Direction dir,
        BakedQuad.MaterialInfo mi
    ) {
        for (int sx = 0; sx < SLAB_BOUNDS.length - 1; sx++) {
            float ax = Math.max(x0, SLAB_BOUNDS[sx]);
            float bx = Math.min(x1, SLAB_BOUNDS[sx + 1]);
            if (bx - ax <= 0.001f) continue;
            float u0 = ax - SLAB_BOUNDS[sx];
            float u1 = bx - SLAB_BOUNDS[sx];
            for (int sz = 0; sz < SLAB_BOUNDS.length - 1; sz++) {
                float az = Math.max(z0, SLAB_BOUNDS[sz]);
                float bz = Math.min(z1, SLAB_BOUNDS[sz + 1]);
                if (bz - az <= 0.001f) continue;
                float v0 = az - SLAB_BOUNDS[sz];
                float v1 = bz - SLAB_BOUNDS[sz];
                CuboidFace.UVs uvs = dir == Direction.UP
                    ? new CuboidFace.UVs(u0, v0, u1, v1)
                    : new CuboidFace.UVs(u0, 16.0f - v1, u1, 16.0f - v0);
                out.add(FaceBakery.bakeQuad(
                    COPY_INTERNER,
                    new Vector3f(ax, 0.0f, az), new Vector3f(bx, 16.0f, bz),
                    uvs, Quadrant.R0, mi, dir, BlockModelRotation.IDENTITY, null));
            }
        }
    }

    private static BlockStateModel bakeSurfaceRoot(TextureAtlas atlas, ModelSpec spec, long packed) {
        int r = Math.clamp((int) (packed & 0x1FL), 1, MAX_SLEEVE_RADIUS);
        int[] hr = new int[4];
        int[] lvl = new int[4];
        for (int i = 0; i < 4; i++) {
            hr[i] = (int) ((packed >>> (5 + i * 4)) & 0xFL);
            lvl[i] = (int) ((packed >>> (21 + i * 2)) & 0x3L);
        }
        TextureAtlasSprite barkSp = spriteOrMissing(atlas, spec.bark());
        Material.Baked particle = new Material.Baked(barkSp, false);
        BakedQuad.MaterialInfo barkMi = matInfo(barkSp, spec.tintIndex(), spec.lightEmission());
        List<BakedQuad>[] buckets = newQuadBuckets();

        float lo = 8.0f - r;
        float hi = 8.0f + r;
        float h = rootHeight(r, spec.heightScale());
        Vector3f cFrom = new Vector3f(lo, 0.0f, lo);
        Vector3f cTo = new Vector3f(hi, h, hi);
        emitFace(buckets[Direction.DOWN.ordinal()], cFrom, cTo, Direction.DOWN, barkMi, Quadrant.R0);
        emitFace(buckets[6], cFrom, cTo, Direction.UP, barkMi, Quadrant.R0);
        for (int i = 0; i < 4; i++) {
            Direction d = horizDir(i);
            if (r < 8 && lvl[i] != ROOT_NONE && hr[i] >= r) continue;
            emitFace(buckets[6], cFrom, cTo, d, barkMi, Quadrant.R0);
        }

        for (int i = 0; i < 4; i++) {
            int lv = lvl[i];
            int sr = hr[i];
            if (lv == ROOT_NONE || sr <= 0) continue;
            Direction d = horizDir(i);
            float slo = 8.0f - sr;
            float shi = 8.0f + sr;
            float sh = rootHeight(sr, spec.heightScale());
            if (r < 8) {
                Vector3f sFrom;
                Vector3f sTo;
                switch (d) {
                    case NORTH -> { sFrom = new Vector3f(slo, 0.0f, 0.0f); sTo = new Vector3f(shi, sh, lo); }
                    case SOUTH -> { sFrom = new Vector3f(slo, 0.0f, hi); sTo = new Vector3f(shi, sh, 16.0f); }
                    case WEST -> { sFrom = new Vector3f(0.0f, 0.0f, slo); sTo = new Vector3f(lo, sh, shi); }
                    case EAST -> { sFrom = new Vector3f(hi, 0.0f, slo); sTo = new Vector3f(16.0f, sh, shi); }
                    default -> throw new IllegalStateException();
                }
                emitBoxExcept(buckets[6], sFrom, sTo, d.getOpposite(), d, barkMi, d);
            }
            if (lv == ROOT_HIGH) {
                // Vertical riser along the outer block face up to 16 + sh to meet the upper root flush.
                float thick = Math.min(Math.max(1.0f, sh), 8.0f);
                float rx0;
                float rx1;
                float rz0;
                float rz1;
                switch (d) {
                    case NORTH -> { rx0 = slo; rx1 = shi; rz0 = 0.0f; rz1 = thick; }
                    case SOUTH -> { rx0 = slo; rx1 = shi; rz0 = 16.0f - thick; rz1 = 16.0f; }
                    case WEST -> { rx0 = 0.0f; rx1 = thick; rz0 = slo; rz1 = shi; }
                    case EAST -> { rx0 = 16.0f - thick; rx1 = 16.0f; rz0 = slo; rz1 = shi; }
                    default -> throw new IllegalStateException();
                }
                if (sh < 16.0f) {
                    emitRiserSegment(buckets[6], rx0, sh, rz0, rx1, 16.0f, rz1, 0.0f, false, d, barkMi);
                }
                emitRiserSegment(buckets[6], rx0, 16.0f, rz0, rx1, 16.0f + sh, rz1, 16.0f, true, d, barkMi);
            }
        }
        return finishModel(buckets, spec.ambientOcclusion(), particle, barkMi.flags());
    }

    static float rootHeight(int r, float scale) {
        return Math.clamp(Math.round(r * scale), 1, 16);
    }

    private static void emitRiserSegment(
        List<BakedQuad> out,
        float x0, float y0, float z0,
        float x1, float y1, float z1,
        float yUvBase,
        boolean emitTop,
        Direction towardUpper,
        BakedQuad.MaterialInfo mi
    ) {
        Vector3f from = new Vector3f(x0, y0, z0);
        Vector3f to = new Vector3f(x1, y1, z1);
        Vector3f uvFrom = new Vector3f(x0, y0 - yUvBase, z0);
        Vector3f uvTo = new Vector3f(x1, y1 - yUvBase, z1);
        for (Direction fd : Direction.values()) {
            if (fd == Direction.DOWN) continue;
            if (fd == Direction.UP && !emitTop) continue;
            if (fd == towardUpper && emitTop) continue; // Flush with upper root's LOW sleeve.
            CuboidFace.UVs uvs = Mc264FluidBoxModel.faceUvs(uvFrom, uvTo, fd);
            out.add(FaceBakery.bakeQuad(
                COPY_INTERNER, from, to, uvs, Quadrant.R0, mi, fd, BlockModelRotation.IDENTITY, null));
        }
    }

    private static void emitBoxExcept(
        List<BakedQuad> out,
        Vector3f from,
        Vector3f to,
        Direction skipA,
        Direction skipB,
        BakedQuad.MaterialInfo mi,
        Direction sleeveAxis
    ) {
        for (Direction fd : Direction.values()) {
            if (fd == skipA || fd == skipB) continue;
            emitFace(out, from, to, fd, mi, sleeveBarkRotation(sleeveAxis, fd));
        }
    }

    private static Quadrant sleeveBarkRotation(Direction sleeveDir, Direction face) {
        if (sleeveDir == Direction.EAST || sleeveDir == Direction.WEST) {
            return Quadrant.R90;
        }
        if ((sleeveDir == Direction.NORTH || sleeveDir == Direction.SOUTH)
            && (face == Direction.EAST || face == Direction.WEST)) {
            return Quadrant.R90;
        }
        return Quadrant.R0;
    }

    private static void emitFace(
        List<BakedQuad> out,
        Vector3f from,
        Vector3f to,
        Direction dir,
        BakedQuad.MaterialInfo mi,
        Quadrant rot
    ) {
        CuboidFace.UVs uvs = Mc264FluidBoxModel.faceUvs(from, to, dir);
        out.add(FaceBakery.bakeQuad(
            COPY_INTERNER, from, to, uvs, rot, mi, dir, BlockModelRotation.IDENTITY, null));
    }

    @SuppressWarnings("unchecked")
    private static BlockStateModel finishModel(
        List<BakedQuad>[] buckets,
        boolean ao,
        Material.Baked particle,
        int flags
    ) {
        List<BakedQuad>[] frozen = (List<BakedQuad>[]) new List<?>[7];
        for (int i = 0; i < 7; i++) {
            frozen[i] = buckets[i].isEmpty() ? List.of() : List.copyOf(buckets[i]);
        }
        BakedPart part = new BakedPart(frozen, ao, particle, flags);
        return new BakedModel(part, particle, flags);
    }

    /**
     * Parses a {@code marrow:connected_radius} JSON string (pure, no {@code Bootstrap} required).
     * Returns {@code null} if the JSON is invalid, uses another {@code type}, omits {@code bark},
     * or has a malformed top-level {@code when} predicate.
     */
    public static ModelSpec parseJson(Identifier defaultBlockId, String json) {
        return parseJson(
            defaultBlockId, json, defaultBlockId != null ? defaultBlockId.toString() : null, STDERR_WARN);
    }

    static ModelSpec parseJson(Identifier defaultBlockId, String json, String source, Consumer<String> diag) {
        if (defaultBlockId == null || json == null || json.isBlank()) return null;
        String src = source != null ? source : defaultBlockId.toString();
        JsonObject obj;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) return null;
            obj = root.getAsJsonObject();
        } catch (JsonSyntaxException | IllegalStateException e) {
            return null;
        }
        String type = optString(obj, "type");
        if (!TYPE_ID.equals(type)) return null;

        Identifier blockId = defaultBlockId;
        String blkStr = optString(obj, "block");
        if (blkStr != null) {
            Identifier parsed = Identifier.tryParse(blkStr);
            if (parsed == null) return null;
            blockId = parsed;
        }

        String modeStr = optString(obj, "mode");
        Mode mode;
        if (modeStr == null || "branch".equals(modeStr)) {
            mode = Mode.BRANCH;
        } else if ("surface_root".equals(modeStr)) {
            mode = Mode.SURFACE_ROOT;
        } else {
            return null;
        }

        String barkStr = optString(obj, "bark");
        Identifier bark = barkStr != null ? Identifier.tryParse(barkStr) : null;
        if (bark == null) return null;

        String ringsStr = optString(obj, "rings");
        Identifier rings = ringsStr != null ? Identifier.tryParse(ringsStr) : bark;
        if (rings == null) return null;

        String thickStr = optString(obj, "thick_rings");
        Identifier thickRings = thickStr != null ? Identifier.tryParse(thickStr) : null;
        if (thickStr != null && thickRings == null) return null;
        int thickScale = Math.clamp(optInt(obj, "thick_rings_scale", 3), 2, 4);

        String radiusProp = optString(obj, "radius_property");
        if (radiusProp == null) radiusProp = "radius";
        int modeMax = mode == Mode.SURFACE_ROOT ? MAX_SLEEVE_RADIUS : MAX_BRANCH_RADIUS;
        int maxRadius = Math.clamp(optInt(obj, "max_radius", modeMax), 1, modeMax);
        int defaultRadius = Math.clamp(optInt(obj, "default_radius", Math.min(8, maxRadius)), 1, maxRadius);
        int sleeveMax = Math.clamp(optInt(obj, "sleeve_max_radius", MAX_SLEEVE_RADIUS), 1, MAX_SLEEVE_RADIUS);
        float heightScale = Math.clamp(optFloat(obj, "height_scale", 1.0f), 0.25f, 2.0f);
        boolean ao = optBool(obj, "ambient_occlusion", true);
        int tintIndex = Math.clamp(optInt(obj, "tint_index", -1), -1, 7);
        int ringsTintIndex = Math.clamp(optInt(obj, "rings_tint_index", tintIndex), -1, 7);
        int lightEmission = Math.clamp(optInt(obj, "light_emission", 0), 0, 15);

        HashSet<String> groups = new HashSet<>();
        String cg = optString(obj, "connect_group");
        if (cg != null) groups.add(cg);
        JsonElement cgs = obj.get("connect_groups");
        if (cgs != null && cgs.isJsonArray()) {
            for (JsonElement el : cgs.getAsJsonArray()) {
                if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                    String s = el.getAsString().trim();
                    if (!s.isEmpty()) groups.add(s);
                }
            }
        }
        if (groups.isEmpty()) {
            groups.add(blockId.toString());
        }

        ArrayList<ArrayList<ConnectRule>> byFace = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) byFace.add(new ArrayList<>());
        JsonElement cbEl = obj.get("connect_blocks");
        if (cbEl != null && cbEl.isJsonObject()) {
            JsonObject cb = cbEl.getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : cb.entrySet()) {
                if (!e.getValue().isJsonArray()) continue;
                int mask = parseFaceKey(e.getKey());
                if (mask == 0) continue;
                for (JsonElement item : e.getValue().getAsJsonArray()) {
                    ConnectRule cr = parseConnectRule(item);
                    if (cr == null) continue;
                    for (int f = 0; f < 6; f++) {
                        if ((mask & (1 << f)) != 0) byFace.get(f).add(cr);
                    }
                }
            }
        }
        ArrayList<List<ConnectRule>> frozenFaces = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) frozenFaces.add(List.copyOf(byFace.get(i)));

        Map<String, String> topWhen = parseWhen(obj.get("when"), src, "spec (invalid 'when')", diag);
        if (topWhen == null) return null;

        ArrayList<OverlaySpec> overlays = new ArrayList<>();
        String singleOv = optString(obj, "overlay");
        if (singleOv != null) {
            Identifier ovId = Identifier.tryParse(singleOv);
            if (ovId != null) {
                Map<String, String> ovWhen = parseWhen(
                    obj.get("overlay_when"), src, "overlay (invalid 'overlay_when')", diag);
                if (ovWhen != null) {
                    overlays.add(new OverlaySpec(
                        ovId,
                        parseFaceMask(obj.get("overlay_faces"), FACE_MASK_HORIZ),
                        Math.clamp(optInt(obj, "overlay_tint_index", -1), -1, 7),
                        Math.clamp(optInt(obj, "overlay_emissive", 0), 0, 15),
                        optBool(obj, "overlay_on_sleeves", false),
                        ovWhen));
                }
            }
        }
        JsonElement ovArr = obj.get("overlays");
        if (ovArr != null && ovArr.isJsonArray()) {
            int ovIdx = -1;
            for (JsonElement el : ovArr.getAsJsonArray()) {
                ovIdx++;
                if (overlays.size() >= MAX_OVERLAYS) break;
                if (!el.isJsonObject()) continue;
                JsonObject oo = el.getAsJsonObject();
                String sp = optString(oo, "sprite");
                Identifier ovId = sp != null ? Identifier.tryParse(sp) : null;
                if (ovId == null) continue;
                Map<String, String> ovWhen = parseWhen(
                    oo.get("when"), src, "overlays[" + ovIdx + "] (invalid 'when')", diag);
                if (ovWhen == null) continue;
                overlays.add(new OverlaySpec(
                    ovId,
                    parseFaceMask(oo.get("faces"), FACE_MASK_HORIZ),
                    Math.clamp(optInt(oo, "tint_index", -1), -1, 7),
                    Math.clamp(optInt(oo, "emissive", 0), 0, 15),
                    optBool(oo, "on_sleeves", false),
                    ovWhen));
            }
        }

        return new ModelSpec(
            blockId, mode, radiusProp, defaultRadius, maxRadius, sleeveMax, heightScale,
            bark, rings, thickRings, thickScale, ao, tintIndex, ringsTintIndex, lightEmission,
            Collections.unmodifiableSet(groups), List.copyOf(frozenFaces), List.copyOf(overlays),
            topWhen);
    }

    private static ConnectRule parseConnectRule(JsonElement el) {
        if (el == null) return null;
        String raw;
        int radius = MAX_SLEEVE_RADIUS;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            raw = el.getAsString().trim();
        } else if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            raw = optString(o, "block");
            radius = Math.clamp(optInt(o, "radius", MAX_SLEEVE_RADIUS), 1, MAX_SLEEVE_RADIUS);
        } else {
            return null;
        }
        if (raw == null || raw.isEmpty()) return null;
        if (raw.startsWith("#")) {
            String tag = raw.substring(1).trim();
            return tag.isEmpty() ? null : new ConnectRule(tag, true, radius);
        }
        return new ConnectRule(Mc264WorldgenRemovals.normalizePattern(raw), false, radius);
    }

    private static int parseFaceKey(String key) {
        if (key == null) return 0;
        return switch (key.trim().toLowerCase(Locale.ROOT)) {
            case "down" -> 1 << 0;
            case "up" -> 1 << 1;
            case "north" -> 1 << 2;
            case "south" -> 1 << 3;
            case "west" -> 1 << 4;
            case "east" -> 1 << 5;
            case "horizontal", "sides" -> FACE_MASK_HORIZ;
            case "vertical" -> (1 << 0) | (1 << 1);
            case "all" -> FACE_MASK_ALL;
            default -> 0;
        };
    }

    private static int parseFaceMask(JsonElement el, int def) {
        if (el == null) return def;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            int m = parseFaceKey(el.getAsString());
            return m != 0 ? m : def;
        }
        if (!el.isJsonArray()) return def;
        int mask = 0;
        for (JsonElement item : el.getAsJsonArray()) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                mask |= parseFaceKey(item.getAsString());
            }
        }
        return mask;
    }

    /**
     * Parses an optional {@code "when"} JSON object into an unmodifiable property-to-value map.
     * Returns an empty map when {@code el} is {@code null} (field omitted), or {@code null} when
     * {@code el} is present but malformed (including {@code null}, non-object, empty object, blank
     * or padded property name, non-primitive or non-integer numeric value, or empty/whitespace
     * {@code |}/{@code !} term).
     */
    static Map<String, String> parseWhen(JsonElement el, String source, String what, Consumer<String> diag) {
        if (el == null) return Map.of();
        if (!el.isJsonObject()) {
            emitWhenError(diag, source, what, "expected a non-empty JSON object");
            return null;
        }
        JsonObject wo = el.getAsJsonObject();
        if (wo.isEmpty()) {
            emitWhenError(diag, source, what, "must not be empty (omit to match all states)");
            return null;
        }
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : wo.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isBlank() || !key.equals(key.trim())) {
                emitWhenError(diag, source, what, "blank or padded property name '" + key + "'");
                return null;
            }
            JsonElement v = e.getValue();
            if (v == null || !v.isJsonPrimitive()) {
                emitWhenError(diag, source, what, "property '" + key + "' must be a string, boolean, or integer");
                return null;
            }
            JsonPrimitive p = v.getAsJsonPrimitive();
            String raw = p.getAsString();
            if (p.isNumber()) {
                try {
                    int iv = Integer.parseInt(raw);
                    if (!Integer.toString(iv).equals(raw)) {
                        emitWhenError(diag, source, what,
                            "property '" + key + "' has non-canonical integer value '" + raw + "'");
                        return null;
                    }
                } catch (NumberFormatException ex) {
                    emitWhenError(diag, source, what,
                        "property '" + key + "' must be an integer, got '" + raw + "'");
                    return null;
                }
            }
            if (!hasValidWhenTerms(raw)) {
                emitWhenError(diag, source, what,
                    "property '" + key + "' has empty or malformed value '" + raw + "'");
                return null;
            }
            out.put(key, raw);
        }
        return Collections.unmodifiableMap(out);
    }

    private static boolean hasValidWhenTerms(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        int start = 0;
        int len = raw.length();
        while (true) {
            int bar = raw.indexOf('|', start);
            int end = bar < 0 ? len : bar;
            int tokStart = (start < end && raw.charAt(start) == '!') ? start + 1 : start;
            if (tokStart >= end || raw.charAt(tokStart) == '!') return false;
            for (int i = tokStart; i < end; i++) {
                if (Character.isWhitespace(raw.charAt(i))) return false;
            }
            if (bar < 0) return true;
            start = bar + 1;
        }
    }

    private static void emitWhenError(Consumer<String> diag, String source, String what, String reason) {
        if (diag == null) return;
        String where = source != null ? source : "<unknown>";
        String label = what != null ? what : "spec (invalid 'when')";
        diag.accept("ignoring " + label + " in " + where + ": " + reason);
    }

    private static void emitDiag(Consumer<String> diag, String msg) {
        if (diag != null) {
            diag.accept(msg);
        }
    }

    private static String optString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) return null;
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isString()) return null;
        String s = p.getAsString().trim();
        return s.isEmpty() ? null : s;
    }

    private static int optInt(JsonObject obj, String key, int def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try {
            return el.getAsInt();
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float optFloat(JsonObject obj, String key, float def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try {
            float v = el.getAsFloat();
            return Float.isFinite(v) ? v : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static boolean optBool(JsonObject obj, String key, boolean def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) return def;
        return el.getAsBoolean();
    }
}