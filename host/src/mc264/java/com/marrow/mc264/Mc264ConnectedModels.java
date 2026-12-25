package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.LayeredModelCodec.CtmMode;
import com.marrow.hostcore.LayeredModelCodec.CtmNaming;
import com.marrow.hostcore.MimicCodec;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import org.joml.Vector3fc;

/**
 * Declarative, zero-ABI neighbor-connected block textures ({@code marrow:connected}) for
 * standalone Minecraft {@code 26.4.1}.
 *
 * <p>Loads {@code assets/<ns>/marrow_ctm/<block>.json} on startup and every {@code F3+T} resource
 * reload, restricts overrides to Marrow mod blocks ({@link MarrowBlockBases.MarrowBlockRef}), and
 * swaps visible {@link BakedQuad} sprites inside {@link Mc264MimicModels#onTesselateBlock} (and
 * {@link Mc264BlockScene}) using a single {@code volatile boolean} fast-path gate.
 *
 * <p>All chunk-compile lookups are thread-safe for background {@code SectionCompiler} workers and
 * reuse a {@link ThreadLocal} {@link BlockPos.MutableBlockPos} to avoid per-block position
 * allocations.
 */
public final class Mc264ConnectedModels {
    /** Resource directory scanned under {@code assets/<ns>/}. */
    public static final String RESOURCE_DIR = "marrow_ctm";
    /** Optional {@code "type"} tag accepted in {@code marrow_ctm/*.json}. */
    public static final String TYPE_ID = "marrow:connected";
    /** Bitmask of all 6 {@link Direction} ordinals. */
    public static final int ALL_FACES_MASK = 0x3F;
    private static final int MAX_QUAD_CACHE = 8192;
    private static final int MAX_WARNED_MISSING = 256;
    private static final int MAX_RULES_PER_BLOCK = 16;
    private static final FileToIdConverter LISTER = FileToIdConverter.json(RESOURCE_DIR);

    /** Fast-path gate read on every {@code SectionCompiler} block tessellation. */
    public static volatile boolean hasAnyRules;

    private static volatile Map<Block, BlockCtmSpec> rulesByBlock = Collections.emptyMap();
    private static volatile TextureAtlas cachedBlockAtlas;
    private static final ConcurrentHashMap<QuadRemapKey, BakedQuad> QUAD_CACHE = new ConcurrentHashMap<>();
    private static final Set<Identifier> WARNED_MISSING = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<BlockPos.MutableBlockPos> SCRATCH_POS =
        ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    /** Neighbor-matching predicate kind. */
    public enum PredicateKind {
        /** Standard coplanar block neighbor matching (with optional inner-corner occlusion check). */
        BLOCK,
        /** Glass-pane / {@link CrossCollisionBlock} arm-aware matching. */
        PANE;

        static PredicateKind parse(String raw) {
            if (raw == null || raw.isBlank()) return BLOCK;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "block" -> BLOCK;
                case "pane" -> PANE;
                default -> null;
            };
        }
    }

    /** Parsed neighbor matcher for one connected-texture rule. */
    public record ConnectMatcher(
        boolean matchSelf,
        boolean matchExactState,
        Set<Identifier> blockIds,
        List<TagKey<Block>> tags,
        Set<Block> resolvedBlocks
    ) {
        static final ConnectMatcher SELF = new ConnectMatcher(true, false, Set.of(), List.of(), Set.of());
        static final ConnectMatcher STATE = new ConnectMatcher(false, true, Set.of(), List.of(), Set.of());

        boolean matches(BlockState self, BlockState other) {
            if (other == null || other.isAir()) return false;
            if (matchExactState && other == self) return true;
            if (matchSelf && other.getBlock() == self.getBlock()) return true;
            if (!resolvedBlocks.isEmpty() && resolvedBlocks.contains(other.getBlock())) return true;
            for (int i = 0; i < tags.size(); i++) {
                if (other.is(tags.get(i))) return true;
            }
            return false;
        }

        ConnectMatcher resolveBlocks() {
            if (blockIds.isEmpty()) return this;
            Set<Block> set = Collections.newSetFromMap(new IdentityHashMap<>(blockIds.size()));
            for (Identifier id : blockIds) {
                Optional<Block> b = BuiltInRegistries.BLOCK.getOptional(id);
                if (b.isPresent() && b.get() != Blocks.AIR) {
                    set.add(b.get());
                }
            }
            return new ConnectMatcher(matchSelf, matchExactState, blockIds, tags, set);
        }
    }

    /** One sprite-level connected-texture rule. */
    public static final class SpriteRule {
        final Identifier matchSprite; // null matches any quad sprite on the block
        final CtmMode mode;
        final CtmNaming naming;
        final String prefix; // null -> "<srcSprite>/"
        final ConnectMatcher connect;
        final PredicateKind predicate;
        final int facesMask;
        final boolean checkOcclusion;
        final Map<String, Identifier> explicitSprites;
        final Identifier[] spriteIdByMask = new Identifier[256];
        final TextureAtlasSprite[] resolvedByMask = new TextureAtlasSprite[256];
        volatile TextureAtlas resolvedForAtlas;

        SpriteRule(
            Identifier matchSprite,
            CtmMode mode,
            CtmNaming naming,
            String prefix,
            ConnectMatcher connect,
            PredicateKind predicate,
            int facesMask,
            boolean checkOcclusion,
            Map<String, Identifier> explicitSprites
        ) {
            this.matchSprite = matchSprite;
            this.mode = mode;
            this.naming = naming;
            this.prefix = prefix;
            this.connect = connect;
            this.predicate = predicate;
            this.facesMask = facesMask;
            this.checkOcclusion = checkOcclusion;
            this.explicitSprites = explicitSprites;
        }

        Identifier targetSpriteId(Identifier srcSprite, int canonMask) {
            if (canonMask == 0 && !explicitSprites.containsKey("0") && !explicitSprites.containsKey("normal")) {
                return null;
            }
            if (!explicitSprites.isEmpty()) {
                String udlr = canonMask == 0 ? "normal" : LayeredModelCodec.ctmSuffix(mode, CtmNaming.UDLR, canonMask);
                Identifier ov = explicitSprites.get(udlr);
                if (ov != null) return ov;
                ov = explicitSprites.get(Integer.toString(canonMask));
                if (ov != null) return ov;
                if (canonMask == 0) return null;
            }
            if (canonMask == 0) return null;
            String suffix = LayeredModelCodec.ctmSuffix(mode, naming, canonMask);
            if (suffix.isEmpty()) return null;
            String pfx = this.prefix != null ? this.prefix : (srcSprite.toString() + "/");
            return Identifier.tryParse(pfx + suffix);
        }

        TextureAtlasSprite resolveSprite(TextureAtlas atlas, Identifier srcSprite, int canonMask) {
            if (this.prefix != null || this.matchSprite != null) {
                if (this.resolvedForAtlas != atlas) {
                    synchronized (this) {
                        if (this.resolvedForAtlas != atlas) {
                            java.util.Arrays.fill(this.resolvedByMask, null);
                            java.util.Arrays.fill(this.spriteIdByMask, null);
                            this.resolvedForAtlas = atlas;
                        }
                    }
                }
                TextureAtlasSprite hit = this.resolvedByMask[canonMask];
                if (hit != null) {
                    return hit == atlas.missingSprite() ? null : hit;
                }
                Identifier targetId = targetSpriteId(srcSprite, canonMask);
                if (targetId == null) return null;
                TextureAtlasSprite sp = atlas.getSprite(targetId);
                if (sp == null || sp == atlas.missingSprite()) {
                    warnMissingOnce(targetId);
                    this.resolvedByMask[canonMask] = atlas.missingSprite();
                    return null;
                }
                this.spriteIdByMask[canonMask] = targetId;
                this.resolvedByMask[canonMask] = sp;
                return sp;
            }
            Identifier targetId = targetSpriteId(srcSprite, canonMask);
            if (targetId == null) return null;
            TextureAtlasSprite sp = atlas.getSprite(targetId);
            if (sp == null || sp == atlas.missingSprite()) {
                warnMissingOnce(targetId);
                return null;
            }
            return sp;
        }
    }

    /** Parsed CTM rules for a single block (and optional explicit target block list). */
    public record ParsedCtmFile(List<Identifier> targetBlocks, List<SpriteRule> rules) {}

    private record BlockCtmSpec(Map<Identifier, SpriteRule> bySprite, SpriteRule wildcard) {
        SpriteRule find(Identifier spriteName, Direction face) {
            int bit = 1 << face.ordinal();
            if (!bySprite.isEmpty() && spriteName != null) {
                SpriteRule r = bySprite.get(spriteName);
                if (r != null && (r.facesMask & bit) != 0) return r;
            }
            if (wildcard != null && (wildcard.facesMask & bit) != 0) return wildcard;
            return null;
        }
    }

    private static final class QuadRemapKey {
        private final BakedQuad src;
        private final TextureAtlasSprite dst;
        private final int hash;

        QuadRemapKey(BakedQuad src, TextureAtlasSprite dst) {
            this.src = src;
            this.dst = dst;
            this.hash = System.identityHashCode(src) * 31 + System.identityHashCode(dst);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof QuadRemapKey other)) return false;
            return this.src == other.src && this.dst == other.dst;
        }
    }

    /** Canonical face tangent basis {@code (up, down, left, right)} when viewing a face from outside. */
    public record FaceBasis(Direction up, Direction down, Direction left, Direction right) {}

    private static final FaceBasis[] FACE_BASIS = new FaceBasis[6];

    static {
        FACE_BASIS[Direction.NORTH.ordinal()] = new FaceBasis(Direction.UP, Direction.DOWN, Direction.EAST, Direction.WEST);
        FACE_BASIS[Direction.SOUTH.ordinal()] = new FaceBasis(Direction.UP, Direction.DOWN, Direction.WEST, Direction.EAST);
        FACE_BASIS[Direction.WEST.ordinal()] = new FaceBasis(Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH);
        FACE_BASIS[Direction.EAST.ordinal()] = new FaceBasis(Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH);
        FACE_BASIS[Direction.UP.ordinal()] = new FaceBasis(Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST);
        FACE_BASIS[Direction.DOWN.ordinal()] = new FaceBasis(Direction.SOUTH, Direction.NORTH, Direction.WEST, Direction.EAST);
    }

    private Mc264ConnectedModels() {}

    /** Returns the canonical {@code (up, down, left, right)} tangent basis for {@code face}. */
    public static FaceBasis faceBasis(Direction face) {
        return FACE_BASIS[face.ordinal()];
    }

    /** Clears caches and reloads all {@code assets/<ns>/marrow_ctm/*.json} definitions. */
    public static void onModelsReloaded() {
        QUAD_CACHE.clear();
        WARNED_MISSING.clear();
        cachedBlockAtlas = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getResourceManager() == null) {
            rulesByBlock = Collections.emptyMap();
            hasAnyRules = false;
            return;
        }
        reloadFrom(mc.getResourceManager());
        refreshAtlas(mc);
    }

    /** Refreshes the cached {@code blocks} atlas pointer after all reload listeners complete. */
    public static void onResourceLoadFinished(Minecraft mc) {
        QUAD_CACHE.clear();
        if (mc != null) {
            refreshAtlas(mc);
        }
    }

    /** Clears all loaded rules and cached quads on client registry reset or shutdown. */
    public static void reset() {
        QUAD_CACHE.clear();
        WARNED_MISSING.clear();
        cachedBlockAtlas = null;
        rulesByBlock = Collections.emptyMap();
        hasAnyRules = false;
    }

    /** Returns the number of blocks with active connected-texture rules. */
    public static int activeBlockCount() {
        return rulesByBlock.size();
    }

    /** Returns the number of cached remapped quads (for tests and diagnostics). */
    public static int quadCacheSize() {
        return QUAD_CACHE.size();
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
            // Atlas may not be uploaded yet during early reload apply; resolved lazily on compile.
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

    /** Scans {@code resourceManager} for {@code assets/<ns>/marrow_ctm/*.json} and installs the rules. */
    public static void reloadFrom(ResourceManager resourceManager) {
        Map<Identifier, Resource> files;
        try {
            files = LISTER.listMatchingResources(resourceManager);
        } catch (RuntimeException ex) {
            rulesByBlock = Collections.emptyMap();
            hasAnyRules = false;
            return;
        }
        if (files.isEmpty()) {
            rulesByBlock = Collections.emptyMap();
            hasAnyRules = false;
            return;
        }
        IdentityHashMap<Block, ArrayList<SpriteRule>> accum = new IdentityHashMap<>();
        for (Map.Entry<Identifier, Resource> entry : files.entrySet()) {
            Identifier fileId = entry.getKey();
            Identifier defaultBlockId = LISTER.fileToId(fileId);
            try (Reader reader = entry.getValue().openAsReader()) {
                JsonElement el = JsonParser.parseReader(reader);
                if (!el.isJsonObject()) continue;
                ParsedCtmFile parsed = parseJson(defaultBlockId, el.getAsJsonObject());
                if (parsed == null || parsed.rules().isEmpty()) continue;
                for (Identifier bid : parsed.targetBlocks()) {
                    Optional<Block> ob = BuiltInRegistries.BLOCK.getOptional(bid);
                    if (ob.isEmpty()) continue;
                    Block block = ob.get();
                    if (!(block instanceof MarrowBlockBases.MarrowBlockRef)) continue;
                    ArrayList<SpriteRule> list = accum.computeIfAbsent(block, k -> new ArrayList<>(2));
                    for (SpriteRule r : parsed.rules()) {
                        if (list.size() >= MAX_RULES_PER_BLOCK) break;
                        list.add(new SpriteRule(
                            r.matchSprite, r.mode, r.naming, r.prefix,
                            r.connect.resolveBlocks(), r.predicate,
                            r.facesMask, r.checkOcclusion, r.explicitSprites
                        ));
                    }
                }
            } catch (IOException | RuntimeException ex) {
                System.err.println("[marrow-ctm] failed to parse " + fileId + ": " + ex.getMessage());
            }
        }
        if (accum.isEmpty()) {
            rulesByBlock = Collections.emptyMap();
            hasAnyRules = false;
            return;
        }
        IdentityHashMap<Block, BlockCtmSpec> built = new IdentityHashMap<>(accum.size());
        for (Map.Entry<Block, ArrayList<SpriteRule>> e : accum.entrySet()) {
            HashMap<Identifier, SpriteRule> bySprite = new HashMap<>();
            SpriteRule wildcard = null;
            for (SpriteRule r : e.getValue()) {
                if (r.matchSprite == null) {
                    wildcard = r;
                } else {
                    bySprite.put(r.matchSprite, r);
                }
            }
            built.put(e.getKey(), new BlockCtmSpec(
                bySprite.isEmpty() ? Map.of() : Collections.unmodifiableMap(bySprite),
                wildcard
            ));
        }
        rulesByBlock = Collections.unmodifiableMap(built);
        hasAnyRules = true;
    }

    /** Parses one {@code marrow_ctm/*.json} object without touching registries or atlases. */
    public static ParsedCtmFile parseJson(Identifier defaultBlockId, JsonObject root) {
        if (root == null) return null;
        if (root.has("type") && root.get("type").isJsonPrimitive()) {
            String type = root.get("type").getAsString();
            if (!TYPE_ID.equals(type)) {
                throw new IllegalArgumentException("Unsupported marrow_ctm type: " + type);
            }
        }
        ArrayList<Identifier> targets = new ArrayList<>(1);
        if (root.has("blocks") && root.get("blocks").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("blocks")) {
                if (el.isJsonPrimitive()) {
                    Identifier id = Identifier.tryParse(el.getAsString());
                    if (id != null) targets.add(id);
                }
            }
        } else if (root.has("block") && root.get("block").isJsonPrimitive()) {
            Identifier id = Identifier.tryParse(root.get("block").getAsString());
            if (id != null) targets.add(id);
        } else if (defaultBlockId != null) {
            targets.add(defaultBlockId);
        }
        if (targets.isEmpty()) return null;

        ConnectMatcher defaultConnect = parseConnect(root.get("connect"), ConnectMatcher.SELF);
        PredicateKind defaultPred = root.has("predicate") && root.get("predicate").isJsonPrimitive()
            ? PredicateKind.parse(root.get("predicate").getAsString())
            : PredicateKind.BLOCK;
        if (defaultPred == null) {
            throw new IllegalArgumentException("Unknown predicate in " + defaultBlockId);
        }
        CtmNaming defaultNaming = root.has("naming") && root.get("naming").isJsonPrimitive()
            ? CtmNaming.parse(root.get("naming").getAsString())
            : CtmNaming.UDLR;
        if (defaultNaming == null) {
            throw new IllegalArgumentException("Unknown naming in " + defaultBlockId);
        }
        int defaultFaces = parseFaces(root.get("faces"), ALL_FACES_MASK);
        boolean defaultOcc = root.has("check_occlusion") && root.get("check_occlusion").isJsonPrimitive()
            ? root.get("check_occlusion").getAsBoolean()
            : (defaultPred == PredicateKind.BLOCK);
        Map<String, Identifier> defaultExplicit = parseExplicitSprites(root.get("sprites"));

        ArrayList<SpriteRule> rules = new ArrayList<>(2);
        if (root.has("textures") && root.get("textures").isJsonObject()) {
            JsonObject texObj = root.getAsJsonObject("textures");
            for (Map.Entry<String, JsonElement> te : texObj.entrySet()) {
                if (rules.size() >= MAX_RULES_PER_BLOCK) break;
                Identifier matchSprite = "*".equals(te.getKey()) ? null : Identifier.tryParse(te.getKey());
                if (!"*".equals(te.getKey()) && matchSprite == null) {
                    throw new IllegalArgumentException("Invalid sprite key: " + te.getKey());
                }
                JsonElement val = te.getValue();
                if (val.isJsonPrimitive()) {
                    CtmMode mode = CtmMode.parse(val.getAsString());
                    if (mode == null) {
                        throw new IllegalArgumentException("Unknown CTM mode: " + val.getAsString());
                    }
                    String pfx = matchSprite != null ? (matchSprite.toString() + "/") : null;
                    rules.add(new SpriteRule(
                        matchSprite, mode, defaultNaming, pfx,
                        defaultConnect, defaultPred, defaultFaces, defaultOcc, defaultExplicit
                    ));
                } else if (val.isJsonObject()) {
                    rules.add(parseRuleObject(
                        matchSprite, val.getAsJsonObject(),
                        defaultConnect, defaultPred, defaultNaming, defaultFaces, defaultOcc, defaultExplicit
                    ));
                }
            }
        } else {
            Identifier matchSprite = null;
            if (root.has("sprite") && root.get("sprite").isJsonPrimitive()) {
                String s = root.get("sprite").getAsString();
                if (!"*".equals(s)) {
                    matchSprite = Identifier.tryParse(s);
                    if (matchSprite == null) {
                        throw new IllegalArgumentException("Invalid sprite: " + s);
                    }
                }
            }
            rules.add(parseRuleObject(
                matchSprite, root,
                defaultConnect, defaultPred, defaultNaming, defaultFaces, defaultOcc, defaultExplicit
            ));
        }
        return new ParsedCtmFile(Collections.unmodifiableList(targets), Collections.unmodifiableList(rules));
    }

    private static SpriteRule parseRuleObject(
        Identifier matchSprite,
        JsonObject obj,
        ConnectMatcher defConnect,
        PredicateKind defPred,
        CtmNaming defNaming,
        int defFaces,
        boolean defOcc,
        Map<String, Identifier> defExplicit
    ) {
        String modeStr = obj.has("mode") && obj.get("mode").isJsonPrimitive()
            ? obj.get("mode").getAsString() : "cornerless_full";
        CtmMode mode = CtmMode.parse(modeStr);
        if (mode == null) {
            throw new IllegalArgumentException("Unknown CTM mode: " + modeStr);
        }
        CtmNaming naming = obj.has("naming") && obj.get("naming").isJsonPrimitive()
            ? CtmNaming.parse(obj.get("naming").getAsString()) : defNaming;
        if (naming == null) {
            throw new IllegalArgumentException("Unknown CTM naming: " + obj.get("naming"));
        }
        PredicateKind pred = obj.has("predicate") && obj.get("predicate").isJsonPrimitive()
            ? PredicateKind.parse(obj.get("predicate").getAsString()) : defPred;
        if (pred == null) {
            throw new IllegalArgumentException("Unknown CTM predicate: " + obj.get("predicate"));
        }
        ConnectMatcher connect = obj.has("connect") ? parseConnect(obj.get("connect"), defConnect) : defConnect;
        int faces = obj.has("faces") ? parseFaces(obj.get("faces"), defFaces) : defFaces;
        boolean occ = obj.has("check_occlusion") && obj.get("check_occlusion").isJsonPrimitive()
            ? obj.get("check_occlusion").getAsBoolean()
            : (obj.has("predicate") ? pred == PredicateKind.BLOCK : defOcc);
        String prefix = null;
        if (obj.has("prefix") && obj.get("prefix").isJsonPrimitive()) {
            prefix = obj.get("prefix").getAsString().trim();
            if (prefix.isEmpty()) prefix = null;
        } else if (matchSprite != null) {
            prefix = matchSprite.toString() + "/";
        }
        Map<String, Identifier> explicit = obj.has("sprites")
            ? parseExplicitSprites(obj.get("sprites")) : defExplicit;
        return new SpriteRule(matchSprite, mode, naming, prefix, connect, pred, faces, occ, explicit);
    }

    private static ConnectMatcher parseConnect(JsonElement el, ConnectMatcher fallback) {
        if (el == null || el.isJsonNull()) return fallback;
        boolean self = false;
        boolean exact = false;
        java.util.LinkedHashSet<Identifier> blocks = new java.util.LinkedHashSet<>();
        ArrayList<TagKey<Block>> tags = new ArrayList<>();
        if (el.isJsonPrimitive()) {
            String s = el.getAsString().trim();
            if ("self".equalsIgnoreCase(s)) return ConnectMatcher.SELF;
            if ("state".equalsIgnoreCase(s)) return ConnectMatcher.STATE;
            addConnectToken(s, blocks, tags);
        } else if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            for (JsonElement item : arr) {
                if (!item.isJsonPrimitive()) continue;
                String s = item.getAsString().trim();
                if ("self".equalsIgnoreCase(s)) self = true;
                else if ("state".equalsIgnoreCase(s)) exact = true;
                else addConnectToken(s, blocks, tags);
            }
        } else {
            return fallback;
        }
        if (!self && !exact && blocks.isEmpty() && tags.isEmpty()) return fallback;
        return new ConnectMatcher(
            self, exact,
            blocks.isEmpty() ? Set.of() : Collections.unmodifiableSet(blocks),
            tags.isEmpty() ? List.of() : Collections.unmodifiableList(tags),
            Set.of()
        );
    }

    private static void addConnectToken(String s, Set<Identifier> blocks, List<TagKey<Block>> tags) {
        if (s.startsWith("#")) {
            Identifier id = Identifier.tryParse(s.substring(1));
            if (id != null) tags.add(TagKey.create(Registries.BLOCK, id));
        } else {
            Identifier id = Identifier.tryParse(s);
            if (id != null) blocks.add(id);
        }
    }

    private static int parseFaces(JsonElement el, int fallback) {
        if (el == null || !el.isJsonArray()) return fallback;
        int mask = 0;
        for (JsonElement item : el.getAsJsonArray()) {
            if (!item.isJsonPrimitive()) continue;
            Direction d = Direction.byName(item.getAsString().trim().toLowerCase(Locale.ROOT));
            if (d != null) mask |= 1 << d.ordinal();
        }
        return mask;
    }

    private static Map<String, Identifier> parseExplicitSprites(JsonElement el) {
        if (el == null || !el.isJsonObject()) return Map.of();
        HashMap<String, Identifier> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
            if (!e.getValue().isJsonPrimitive()) continue;
            Identifier id = Identifier.tryParse(e.getValue().getAsString().trim());
            if (id != null) out.put(e.getKey().trim().toLowerCase(Locale.ROOT), id);
        }
        return out.isEmpty() ? Map.of() : Collections.unmodifiableMap(out);
    }

    /**
     * Wraps {@code out} to swap connected-texture sprites for {@code state} at {@code pos}.
     * Returns {@code out} unchanged (zero allocation) when {@code state} has no CTM rules.
     */
    public static BlockQuadOutput wrapOutput(
        BlockQuadOutput out,
        BlockAndTintGetter getter,
        BlockPos pos,
        BlockState state
    ) {
        if (!hasAnyRules || out == null || getter == null || pos == null || state == null) {
            return out;
        }
        BlockCtmSpec spec = rulesByBlock.get(state.getBlock());
        if (spec == null) return out;
        TextureAtlas atlas = blockAtlas();
        if (atlas == null) return out;
        final int px = pos.getX();
        final int py = pos.getY();
        final int pz = pos.getZ();
        return (qx, qy, qz, quad, qi) -> {
            BakedQuad mapped = remapQuadIfConnected(spec, atlas, getter, px, py, pz, state, quad);
            out.put(qx, qy, qz, mapped, qi);
        };
    }

    private static BakedQuad remapQuadIfConnected(
        BlockCtmSpec spec,
        TextureAtlas atlas,
        BlockAndTintGetter getter,
        int px, int py, int pz,
        BlockState state,
        BakedQuad quad
    ) {
        Direction face = quad.direction();
        if (face == null) return quad;
        BakedQuad.MaterialInfo smi = quad.materialInfo();
        TextureAtlasSprite srcSp = smi.sprite();
        if (srcSp == null || srcSp.contents() == null) return quad;
        Identifier srcName = srcSp.contents().name();
        SpriteRule rule = spec.find(srcName, face);
        if (rule == null) return quad;

        BlockPos.MutableBlockPos scratch = SCRATCH_POS.get();
        int axes = detectUvAxes(quad, face);
        int rawMask = computeFaceMask(rule, getter, px, py, pz, state, face, quad, axes, scratch);
        int oriented = LayeredModelCodec.remapCtmMaskForUvAxes(rawMask, axes & 3, (axes >>> 2) & 3);
        int canon = LayeredModelCodec.canonicalizeCtmMask(rule.mode, oriented);
        TextureAtlasSprite dstSp = rule.resolveSprite(atlas, srcName, canon);
        if (dstSp == null || dstSp == srcSp) return quad;
        return getOrRemapQuad(quad, srcSp, dstSp);
    }

    private static int computeFaceMask(
        SpriteRule rule,
        BlockAndTintGetter getter,
        int px, int py, int pz,
        BlockState state,
        Direction face,
        BakedQuad quad,
        int axes,
        BlockPos.MutableBlockPos scratch
    ) {
        FaceBasis basis = FACE_BASIS[face.ordinal()];
        boolean needDiag = rule.mode == CtmMode.FULL;
        boolean needVert = rule.mode != CtmMode.HORIZONTAL;
        boolean needHoriz = rule.mode != CtmMode.VERTICAL;
        // For rotated quads (e.g. UP/DOWN rotated 90 deg), compute all 4 cardinals when UV axes swap.
        if ((axes & 3) >= 2) {
            needVert = true;
            needHoriz = true;
        }
        Direction paneArm = rule.predicate == PredicateKind.PANE ? detectPaneArm(quad, face) : null;
        int mask = 0;
        boolean u = needVert && connects(rule, getter, px, py, pz, state, face, basis.up(), null, paneArm, scratch);
        boolean d = needVert && connects(rule, getter, px, py, pz, state, face, basis.down(), null, paneArm, scratch);
        boolean l = needHoriz && connects(rule, getter, px, py, pz, state, face, basis.left(), null, paneArm, scratch);
        boolean r = needHoriz && connects(rule, getter, px, py, pz, state, face, basis.right(), null, paneArm, scratch);
        if (u) mask |= LayeredModelCodec.CTM_U;
        if (d) mask |= LayeredModelCodec.CTM_D;
        if (l) mask |= LayeredModelCodec.CTM_L;
        if (r) mask |= LayeredModelCodec.CTM_R;
        if (needDiag) {
            if (u && l && connects(rule, getter, px, py, pz, state, face, basis.up(), basis.left(), paneArm, scratch)) {
                mask |= LayeredModelCodec.CTM_UL;
            }
            if (u && r && connects(rule, getter, px, py, pz, state, face, basis.up(), basis.right(), paneArm, scratch)) {
                mask |= LayeredModelCodec.CTM_UR;
            }
            if (d && l && connects(rule, getter, px, py, pz, state, face, basis.down(), basis.left(), paneArm, scratch)) {
                mask |= LayeredModelCodec.CTM_DL;
            }
            if (d && r && connects(rule, getter, px, py, pz, state, face, basis.down(), basis.right(), paneArm, scratch)) {
                mask |= LayeredModelCodec.CTM_DR;
            }
        }
        return mask;
    }

    private static boolean connects(
        SpriteRule rule,
        BlockAndTintGetter getter,
        int px, int py, int pz,
        BlockState state,
        Direction face,
        Direction d1,
        Direction d2,
        Direction paneArm,
        BlockPos.MutableBlockPos scratch
    ) {
        int dx = d1.getStepX() + (d2 != null ? d2.getStepX() : 0);
        int dy = d1.getStepY() + (d2 != null ? d2.getStepY() : 0);
        int dz = d1.getStepZ() + (d2 != null ? d2.getStepZ() : 0);
        scratch.set(px + dx, py + dy, pz + dz);
        BlockState neighbor = getter.getBlockState(scratch);
        if (!rule.connect.matches(state, neighbor)) return false;

        if (rule.predicate == PredicateKind.PANE && d2 == null) {
            if (d1.getAxis().isHorizontal()) {
                BooleanProperty prop = CrossCollisionBlock.PROPERTY_BY_DIRECTION.get(d1);
                if (prop != null && state.hasProperty(prop) && !Boolean.TRUE.equals(state.getValue(prop))) {
                    return false;
                }
            } else if (paneArm != null) {
                BooleanProperty prop = CrossCollisionBlock.PROPERTY_BY_DIRECTION.get(paneArm);
                if (prop != null && neighbor.hasProperty(prop) && !Boolean.TRUE.equals(neighbor.getValue(prop))) {
                    return false;
                }
            }
        }
        if (rule.checkOcclusion) {
            scratch.set(px + dx + face.getStepX(), py + dy + face.getStepY(), pz + dz + face.getStepZ());
            BlockState front = getter.getBlockState(scratch);
            if (rule.connect.matches(state, front)) {
                return false;
            }
        }
        return true;
    }

    private static Direction detectPaneArm(BakedQuad quad, Direction face) {
        if (face.getAxis().isVertical()) return null;
        float cx = 0.25f * (quad.position0().x() + quad.position1().x() + quad.position2().x() + quad.position3().x());
        float cz = 0.25f * (quad.position0().z() + quad.position1().z() + quad.position2().z() + quad.position3().z());
        if (face == Direction.NORTH || face == Direction.SOUTH) {
            if (cx > 0.6f) return Direction.EAST;
            if (cx < 0.4f) return Direction.WEST;
        } else {
            if (cz > 0.6f) return Direction.SOUTH;
            if (cz < 0.4f) return Direction.NORTH;
        }
        return null;
    }

    /**
     * Detects a quad's {@code (+U, +V)} axes relative to {@link #faceBasis(Direction)}.
     * Returns {@code uAxis | (vAxis << 2)} where {@code 0=+R, 1=-R, 2=+D, 3=-D}.
     * Falls back to canonical {@code 0 | (2 << 2)} ({@code 8}) for degenerate quads.
     */
    public static int detectUvAxes(BakedQuad quad, Direction face) {
        return detectUvAxes(
            quad.position0(), quad.position1(), quad.position3(),
            UVPair.unpackU(quad.packedUV0()), UVPair.unpackV(quad.packedUV0()),
            UVPair.unpackU(quad.packedUV1()), UVPair.unpackV(quad.packedUV1()),
            UVPair.unpackU(quad.packedUV3()), UVPair.unpackV(quad.packedUV3()),
            face
        );
    }

    static int detectUvAxes(
        Vector3fc p0, Vector3fc p1, Vector3fc p3,
        float u0, float v0, float u1, float v1, float u3, float v3,
        Direction face
    ) {
        FaceBasis b = FACE_BASIS[face.ordinal()];
        Direction r = b.right();
        Direction d = b.down();
        float e1x = p1.x() - p0.x(), e1y = p1.y() - p0.y(), e1z = p1.z() - p0.z();
        float e2x = p3.x() - p0.x(), e2y = p3.y() - p0.y(), e2z = p3.z() - p0.z();
        float a1 = e1x * r.getStepX() + e1y * r.getStepY() + e1z * r.getStepZ();
        float b1 = e1x * d.getStepX() + e1y * d.getStepY() + e1z * d.getStepZ();
        float a2 = e2x * r.getStepX() + e2y * r.getStepY() + e2z * r.getStepZ();
        float b2 = e2x * d.getStepX() + e2y * d.getStepY() + e2z * d.getStepZ();
        float det = a1 * b2 - a2 * b1;
        if (Math.abs(det) < 1.0e-6f) return 0 | (2 << 2);
        float du1 = u1 - u0, du2 = u3 - u0;
        float dv1 = v1 - v0, dv2 = v3 - v0;
        float inv = 1.0f / det;
        float duDr = (du1 * b2 - du2 * b1) * inv;
        float duDd = (a1 * du2 - a2 * du1) * inv;
        float dvDr = (dv1 * b2 - dv2 * b1) * inv;
        float dvDd = (a1 * dv2 - a2 * dv1) * inv;
        int uAxis = dominantAxis(duDr, duDd);
        int vAxis = dominantAxis(dvDr, dvDd);
        if (uAxis < 0 || vAxis < 0 || (uAxis >>> 1) == (vAxis >>> 1)) {
            return 0 | (2 << 2);
        }
        return uAxis | (vAxis << 2);
    }

    private static int dominantAxis(float dr, float dd) {
        float ar = Math.abs(dr);
        float ad = Math.abs(dd);
        if (ar < 1.0e-7f && ad < 1.0e-7f) return -1;
        if (ar >= ad) return dr >= 0.0f ? 0 : 1;
        return dd >= 0.0f ? 2 : 3;
    }

    private static BakedQuad getOrRemapQuad(BakedQuad src, TextureAtlasSprite srcSp, TextureAtlasSprite dstSp) {
        QuadRemapKey key = new QuadRemapKey(src, dstSp);
        BakedQuad hit = QUAD_CACHE.get(key);
        if (hit != null) return hit;
        if (!dstSp.atlasLocation().equals(srcSp.atlasLocation())) return src;

        float su0 = srcSp.getU0(), su1 = srcSp.getU1(), sv0 = srcSp.getV0(), sv1 = srcSp.getV1();
        float du0 = dstSp.getU0(), du1 = dstSp.getU1(), dv0 = dstSp.getV0(), dv1 = dstSp.getV1();
        long uv0 = remapUv(src.packedUV0(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);
        long uv1 = remapUv(src.packedUV1(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);
        long uv2 = remapUv(src.packedUV2(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);
        long uv3 = remapUv(src.packedUV3(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);

        BakedQuad.MaterialInfo smi = src.materialInfo();
        ChunkSectionLayer layer = smi.layer();
        ChunkSectionLayer dstLayer = ChunkSectionLayer.byTransparency(dstSp.transparency());
        if (dstLayer == ChunkSectionLayer.TRANSLUCENT) {
            layer = ChunkSectionLayer.TRANSLUCENT;
        } else if (dstLayer == ChunkSectionLayer.CUTOUT && layer == ChunkSectionLayer.SOLID) {
            layer = ChunkSectionLayer.CUTOUT;
        }
        BakedQuad.MaterialInfo newMi = new BakedQuad.MaterialInfo(
            dstSp, layer,
            smi.itemRenderType(), smi.itemGlintRenderType(), smi.itemGlintSpecialRenderType(),
            smi.tintIndex(), smi.shadeDirectionOverride(), smi.lightEmission()
        );
        BakedQuad remapped = new BakedQuad(
            src.position0(), src.position1(), src.position2(), src.position3(),
            uv0, uv1, uv2, uv3, src.direction(), newMi
        );
        if (QUAD_CACHE.size() >= MAX_QUAD_CACHE) {
            QUAD_CACHE.clear();
        }
        QUAD_CACHE.put(key, remapped);
        return remapped;
    }

    private static long remapUv(
        long packed, float su0, float su1, float sv0, float sv1,
        float du0, float du1, float dv0, float dv1
    ) {
        float u = MimicCodec.remapUv(UVPair.unpackU(packed), su0, su1, du0, du1);
        float v = MimicCodec.remapUv(UVPair.unpackV(packed), sv0, sv1, dv0, dv1);
        return UVPair.pack(u, v);
    }

    private static void warnMissingOnce(Identifier id) {
        if (WARNED_MISSING.size() < MAX_WARNED_MISSING && WARNED_MISSING.add(id)) {
            System.err.println("[marrow-ctm] missing connected sprite in blocks atlas: " + id);
        }
    }
}
