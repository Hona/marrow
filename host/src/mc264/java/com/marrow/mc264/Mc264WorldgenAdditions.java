package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;

/**
 * Applies additive, multi-mod-safe jigsaw pool and structure processor list additions from
 * {@code data/<ns>/marrow_worldgen/pool_additions.json} and
 * {@code data/<ns>/marrow_worldgen/processor_additions.json} before level loading, and enforces
 * optional per-structure piece count caps during {@code JigsawPlacement$Placer.tryPlacingChildren}.
 *
 * <p>Uses {@link VarHandle} only on the mutable {@code ObjectArrayList} backing
 * {@code StructureTemplatePool.templates} and the non-final {@code maxSize} cache, plus
 * {@code ClassFileHooker} return filters on {@code StructureTemplatePool.getTemplates()} and
 * {@code StructureProcessorList.list()}, avoiding {@code setAccessible} and {@code final}-field
 * mutation on JDK 25+.
 */
public final class Mc264WorldgenAdditions {
    /** Canonical server-data path (relative to {@code data/<ns>/}) for additive jigsaw pool entries. */
    public static final String POOL_ADDITIONS_PATH = "marrow_worldgen/pool_additions.json";
    /** Canonical server-data path (relative to {@code data/<ns>/}) for additive processor list entries. */
    public static final String PROCESSOR_ADDITIONS_PATH = "marrow_worldgen/processor_additions.json";
    /** Maximum weight per pool addition entry (matches vanilla {@code StructureTemplatePool.DIRECT_CODEC}). */
    public static final int MAX_POOL_WEIGHT = 150;
    /** Maximum per-structure group piece cap. */
    public static final int MAX_GROUP_CAP = 255;

    private static final int MAX_JSON_DEPTH = 32;
    private static final int MAX_ENTRIES_PER_FILE = 1024;
    private static final int POOL_SIZE_UNSET = Integer.MIN_VALUE;

    private static final VarHandle VH_POOL_TEMPLATES;
    private static final VarHandle VH_POOL_MAX_SIZE;
    private static final Throwable HANDLE_INIT_ERROR;

    static {
        VarHandle templates = null;
        VarHandle maxSize = null;
        Throwable err = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(
                StructureTemplatePool.class, MethodHandles.lookup());
            templates = lookup.findVarHandle(StructureTemplatePool.class, "templates", ObjectArrayList.class);
            maxSize = lookup.findVarHandle(StructureTemplatePool.class, "maxSize", int.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            err = e;
        }
        VH_POOL_TEMPLATES = templates;
        VH_POOL_MAX_SIZE = maxSize;
        HANDLE_INIT_ERROR = err;
    }

    /** Inclusive per-structure piece count cap range for a named group of injected pool elements. */
    public record GroupCap(String id, int min, int max) {
        public GroupCap {
            if (id == null || id.isEmpty()) {
                throw new IllegalArgumentException("group id must be non-empty");
            }
            if (min < 0 || max < min || max > MAX_GROUP_CAP) {
                throw new IllegalArgumentException("invalid group cap range: " + min + ".." + max);
            }
        }
    }

    /** Summary of additions applied for one {@link RegistryAccess}. */
    public record ApplyResult(int poolEntriesAdded, int processorsAdded, int cappedGroups, int skipped) {}

    private record Snapshot(
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawTemplates,
        IdentityHashMap<StructureProcessorList, List<StructureProcessor>> processors,
        IdentityHashMap<StructurePoolElement, GroupCap> elementGroups
    ) {
        boolean isEmpty() {
            return rawTemplates.isEmpty() && processors.isEmpty() && elementGroups.isEmpty();
        }
    }

    private static final class ActiveCapRolls {
        WeakReference<List<?>> piecesRef = new WeakReference<>(null);
        final HashMap<String, Integer> caps = new HashMap<>();

        int capFor(List<?> pieces, GroupCap group, RandomSource random) {
            if (group.min() == group.max()) {
                return group.max();
            }
            if (piecesRef.get() != pieces) {
                piecesRef = new WeakReference<>(pieces);
                caps.clear();
            }
            Integer existing = caps.get(group.id());
            if (existing != null) {
                return existing.intValue();
            }
            int span = group.max() - group.min() + 1;
            int rolled = group.min() + (random != null ? random.nextInt(span) : 0);
            caps.put(group.id(), Integer.valueOf(rolled));
            return rolled;
        }
    }

    private static final ThreadLocal<ActiveCapRolls> ACTIVE_ROLLS = ThreadLocal.withInitial(ActiveCapRolls::new);
    private static volatile Snapshot activeSnapshot;
    private static volatile WeakReference<RegistryAccess> lastAppliedAccess = new WeakReference<>(null);

    private Mc264WorldgenAdditions() {}

    private record RuntimePoolAddition(
        Identifier poolId,
        Identifier templateId,
        int weight,
        StructureTemplatePool.Projection projection,
        long groupHash,
        int minPerStructure,
        int maxPerStructure
    ) {}

    private static final List<RuntimePoolAddition> RUNTIME_ADDITIONS =
        Collections.synchronizedList(new ArrayList<>());

    /** Handles {@link com.marrow.hostcore.PlayerOpsCodec#SUB_JIGSAW_POOL_ADD} ({@code 28 + pool + tmpl B}). */
    static boolean handleJigsawPoolAdd(
        MinecraftServer server,
        byte[] payload,
        int offset,
        int length,
        HostDiagRing diag
    ) {
        if (server == null || payload == null || length < com.marrow.hostcore.PlayerOpsCodec.JIGSAW_POOL_ADD_HDR_BYTES) {
            return false;
        }
        long groupHash = com.marrow.hostcore.PlayerOpsCodec.le64(payload, offset + 8);
        int weight = com.marrow.hostcore.PlayerOpsCodec.le16(payload, offset + 16);
        int proj = payload[offset + 18] & 0xFF;
        int minCap = payload[offset + 19] & 0xFF;
        int maxCap = payload[offset + 20] & 0xFF;
        int rsv1 = payload[offset + 21] & 0xFF;
        int poolLen = com.marrow.hostcore.PlayerOpsCodec.le16(payload, offset + 22);
        int tmplLen = com.marrow.hostcore.PlayerOpsCodec.le16(payload, offset + 24);
        int rsv2 = com.marrow.hostcore.PlayerOpsCodec.le16(payload, offset + 26);
        int hdr = com.marrow.hostcore.PlayerOpsCodec.JIGSAW_POOL_ADD_HDR_BYTES;
        if (rsv1 != 0 || rsv2 != 0 || poolLen <= 0 || poolLen > 256 || tmplLen <= 0 || tmplLen > 256
            || hdr + poolLen + tmplLen != length) {
            return false;
        }
        String poolId = new String(payload, offset + hdr, poolLen, StandardCharsets.UTF_8);
        String tmplId = new String(payload, offset + hdr + poolLen, tmplLen, StandardCharsets.UTF_8);
        return addRuntimePoolAddition(server.registryAccess(), poolId, tmplId, weight, proj, groupHash, minCap, maxCap, diag);
    }

    /**
     * Appends a single-pool template entry at runtime (for {@code .bcfg}-configured weights via
     * {@code WorldWrite.jigsaw_pool_add}), updating {@link #activeSnapshot} and retaining the entry
     * for datapack reloads until {@link #reset()}.
     */
    public static synchronized boolean addRuntimePoolAddition(
        RegistryAccess registries,
        String poolIdStr,
        String templateIdStr,
        int weight,
        int projectionCode,
        long groupHash,
        int minPerStructure,
        int maxPerStructure,
        HostDiagRing diag
    ) {
        if (registries == null || weight < 1 || weight > MAX_POOL_WEIGHT
            || projectionCode < 0 || projectionCode > 1
            || minPerStructure < 0 || maxPerStructure > MAX_GROUP_CAP || minPerStructure > maxPerStructure) {
            return false;
        }
        Identifier poolId = Identifier.tryParse(poolIdStr);
        Identifier tmplId = Identifier.tryParse(templateIdStr);
        if (poolId == null || tmplId == null) {
            return false;
        }
        StructureTemplatePool.Projection proj = projectionCode == 1
            ? StructureTemplatePool.Projection.TERRAIN_MATCHING
            : StructureTemplatePool.Projection.RIGID;
        RuntimePoolAddition add = new RuntimePoolAddition(
            poolId, tmplId, weight, proj, groupHash, minPerStructure, maxPerStructure);
        if (RUNTIME_ADDITIONS.contains(add)) {
            return true;
        }
        if (RUNTIME_ADDITIONS.size() >= 1024) {
            warn(diag, "WG_POOL_LIMIT", "Runtime jigsaw_pool_add cap (1024) reached");
            return false;
        }
        boolean ok = applyOneRuntimeAddition(registries, add, diag);
        if (ok) {
            RUNTIME_ADDITIONS.add(add);
        }
        return ok;
    }

    private static boolean applyOneRuntimeAddition(
        RegistryAccess registries,
        RuntimePoolAddition add,
        HostDiagRing diag
    ) {
        Optional<Registry<StructureTemplatePool>> poolRegOpt = registries.lookup(Registries.TEMPLATE_POOL);
        if (poolRegOpt.isEmpty()) {
            return false;
        }
        Optional<Holder.Reference<StructureTemplatePool>> targetOpt =
            poolRegOpt.get().get(ResourceKey.create(Registries.TEMPLATE_POOL, add.poolId()));
        if (targetOpt.isEmpty() || !targetOpt.get().isBound()) {
            logMissing(diag, true, "WG_POOL_MISSING", "runtime jigsaw_pool_add: unknown pool '" + add.poolId() + "'");
            return false;
        }
        StructureTemplatePool target = targetOpt.get().value();
        StructurePoolElement element = StructurePoolElement.single(add.templateId().toString()).apply(add.projection());
        if (!appendPoolElement(target, element, add.weight())) {
            warn(diag, "WG_POOL_APPEND_FAIL", "runtime jigsaw_pool_add: failed appending to '" + add.poolId() + "'");
            return false;
        }
        Snapshot prev = activeSnapshot;
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> raw =
            prev != null ? new IdentityHashMap<>(prev.rawTemplates()) : new IdentityHashMap<>();
        IdentityHashMap<StructureProcessorList, List<StructureProcessor>> procs =
            prev != null ? new IdentityHashMap<>(prev.processors()) : new IdentityHashMap<>();
        IdentityHashMap<StructurePoolElement, GroupCap> groups =
            prev != null ? new IdentityHashMap<>(prev.elementGroups()) : new IdentityHashMap<>();
        List<Pair<StructurePoolElement, Integer>> list = new ArrayList<>(
            raw.containsKey(target) ? raw.get(target) : target.getTemplates());
        list.add(Pair.of(element, Integer.valueOf(add.weight())));
        raw.put(target, Collections.unmodifiableList(list));
        if (add.groupHash() != 0L) {
            String gid = "marrow:g_" + Long.toHexString(add.groupHash());
            groups.put(element, new GroupCap(gid, add.minPerStructure(), add.maxPerStructure()));
        }
        activeSnapshot = new Snapshot(raw, procs, groups);
        return true;
    }

    private static volatile IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> savedPoolOriginals;

    /** Clears active return-filter snapshots and per-structure group caps on server stop. */
    public static void reset() {
        restoreSavedPoolOriginals();
        activeSnapshot = null;
        lastAppliedAccess = new WeakReference<>(null);
        RUNTIME_ADDITIONS.clear();
        ACTIVE_ROLLS.remove();
    }

    @SuppressWarnings("unchecked")
    private static void restoreSavedPoolOriginals() {
        IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> saved = savedPoolOriginals;
        savedPoolOriginals = null;
        if (saved == null || saved.isEmpty() || VH_POOL_TEMPLATES == null || VH_POOL_MAX_SIZE == null) {
            return;
        }
        for (Map.Entry<StructureTemplatePool, List<StructurePoolElement>> e : saved.entrySet()) {
            ObjectArrayList<StructurePoolElement> templates =
                (ObjectArrayList<StructurePoolElement>) VH_POOL_TEMPLATES.get(e.getKey());
            if (templates != null) {
                templates.clear();
                templates.addAll(e.getValue());
                VH_POOL_MAX_SIZE.set(e.getKey(), POOL_SIZE_UNSET);
            }
        }
    }

    /**
     * Applies all mounted {@code marrow_worldgen} additions to {@code server}'s
     * {@link RegistryAccess} before level generation starts. Idempotent per {@link RegistryAccess}.
     */
    public static ApplyResult apply(MinecraftServer server, VirtualPackV2 vpack, HostDiagRing diag) {
        if (server == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0);
        }
        return apply(server.registryAccess(), vpack, diag);
    }

    /**
     * Applies all mounted {@code marrow_worldgen} additions to {@code registries}.
     * Idempotent when called repeatedly for the same {@link RegistryAccess} instance.
     */
    public static ApplyResult apply(RegistryAccess registries, VirtualPackV2 vpack, HostDiagRing diag) {
        return apply(registries, vpack, Mc264WorldgenConfig.EMPTY, diag);
    }

    /** Applies all mounted {@code marrow_worldgen} pool and processor additions with {@code .bcfg} gating. */
    public static ApplyResult apply(
        RegistryAccess registries,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;
        if (registries == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0);
        }
        // Clear any prior server's snapshot before reading base getTemplates()/list() views.
        restoreSavedPoolOriginals();
        activeSnapshot = null;
        ACTIVE_ROLLS.remove();

        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0);
        }
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);

        Optional<Registry<StructureTemplatePool>> poolRegOpt = registries.lookup(Registries.TEMPLATE_POOL);
        Optional<Registry<StructureProcessorList>> procRegOpt = registries.lookup(Registries.PROCESSOR_LIST);
        Registry<StructureTemplatePool> poolReg = poolRegOpt.orElse(null);
        Registry<StructureProcessorList> procReg = procRegOpt.orElse(null);

        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawMut =
            new IdentityHashMap<>();
        IdentityHashMap<StructureProcessorList, List<StructureProcessor>> procMut =
            new IdentityHashMap<>();
        IdentityHashMap<StructurePoolElement, GroupCap> elemGroups = new IdentityHashMap<>();
        HashMap<String, GroupCap> groupDefs = new HashMap<>();

        int[] counts = new int[3]; // [0]=pools, [1]=procs, [2]=skipped
        DynamicOps<JsonElement> regOps = null;

        for (String ns : namespaces) {
            byte[] procBytes = vpack.getResource(true, ns, PROCESSOR_ADDITIONS_PATH);
            if (procBytes != null) {
                if (regOps == null) {
                    regOps = RegistryOps.create(JsonOps.INSTANCE, registries);
                }
                applyProcessorFile(ns, procBytes, procReg, regOps, cfg, procMut, counts, diag);
            }
        }
        IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> savedOriginals =
            new IdentityHashMap<>();
        Mc264WorldgenRemovals.applyPoolRemovals(
            namespaces, vpack, poolReg, cfg, rawMut, savedOriginals, counts, diag);
        if (!savedOriginals.isEmpty()) {
            savedPoolOriginals = savedOriginals;
        }
        for (String ns : namespaces) {
            byte[] poolBytes = vpack.getResource(true, ns, POOL_ADDITIONS_PATH);
            if (poolBytes != null) {
                applyPoolFile(ns, poolBytes, poolReg, procReg, cfg, rawMut, elemGroups, groupDefs, counts, diag);
            }
        }

        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawFinal =
            new IdentityHashMap<>(rawMut.size());
        for (Map.Entry<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> e : rawMut.entrySet()) {
            rawFinal.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        IdentityHashMap<StructureProcessorList, List<StructureProcessor>> procFinal =
            new IdentityHashMap<>(procMut.size());
        for (Map.Entry<StructureProcessorList, List<StructureProcessor>> e : procMut.entrySet()) {
            procFinal.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }

        Snapshot snap = new Snapshot(rawFinal, procFinal, elemGroups);
        activeSnapshot = snap.isEmpty() ? null : snap;
        lastAppliedAccess = new WeakReference<>(registries);
        if (!RUNTIME_ADDITIONS.isEmpty()) {
            List<RuntimePoolAddition> copy;
            synchronized (RUNTIME_ADDITIONS) {
                copy = new ArrayList<>(RUNTIME_ADDITIONS);
            }
            for (RuntimePoolAddition add : copy) {
                if (applyOneRuntimeAddition(registries, add, diag)) {
                    counts[0]++;
                }
            }
        }

        ApplyResult res = new ApplyResult(counts[0], counts[1], groupDefs.size(), counts[2]);
        if (diag != null && (res.poolEntriesAdded() > 0 || res.processorsAdded() > 0)) {
            diag.info("WG_ADDITIONS_APPLIED",
                "Applied marrow_worldgen additions: pool_entries=" + res.poolEntriesAdded()
                    + " processors=" + res.processorsAdded()
                    + " capped_groups=" + res.cappedGroups()
                    + " skipped=" + res.skipped());
        }
        return res;
    }

    /**
     * Appends {@code element} with {@code weight} copies into {@code pool}'s live
     * {@code templates} list and invalidates its cached {@code maxSize}.
     *
     * <p>Exposed package-privately so unit tests (and a future runtime SDK opcode) can reuse the
     * exact same injection path without duplicating {@link VarHandle} logic.
     */
    @SuppressWarnings("unchecked")
    static boolean appendPoolElement(StructureTemplatePool pool, StructurePoolElement element, int weight) {
        if (pool == null || element == null || weight < 1 || weight > MAX_POOL_WEIGHT) {
            return false;
        }
        if (VH_POOL_TEMPLATES == null || VH_POOL_MAX_SIZE == null) {
            return false;
        }
        ObjectArrayList<StructurePoolElement> templates =
            (ObjectArrayList<StructurePoolElement>) VH_POOL_TEMPLATES.get(pool);
        if (templates == null) {
            return false;
        }
        for (int i = 0; i < weight; i++) {
            templates.add(element);
        }
        VH_POOL_MAX_SIZE.set(pool, POOL_SIZE_UNSET);
        return true;
    }

    /**
     * Removes or replaces matching elements in {@code pool}'s live {@code templates} list with
     * {@code EmptyPoolElement.INSTANCE}, saving the pre-mutation list in {@code savedOriginals}
     * (when non-null) and invalidating {@code maxSize}.
     */
    @SuppressWarnings("unchecked")
    static boolean removeOrReplacePoolElements(
        StructureTemplatePool pool,
        Set<StructurePoolElement> matched,
        boolean replaceWithEmpty,
        IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> savedOriginals
    ) {
        if (pool == null || matched == null || matched.isEmpty()) return false;
        if (VH_POOL_TEMPLATES == null || VH_POOL_MAX_SIZE == null) return false;
        ObjectArrayList<StructurePoolElement> templates =
            (ObjectArrayList<StructurePoolElement>) VH_POOL_TEMPLATES.get(pool);
        if (templates == null) return false;
        if (savedOriginals != null && !savedOriginals.containsKey(pool)) {
            savedOriginals.put(pool, new ArrayList<>(templates));
        }
        if (replaceWithEmpty) {
            StructurePoolElement empty = net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement.INSTANCE;
            for (int i = 0; i < templates.size(); i++) {
                if (matched.contains(templates.get(i))) {
                    templates.set(i, empty);
                }
            }
        } else {
            templates.removeIf(matched::contains);
        }
        VH_POOL_MAX_SIZE.set(pool, POOL_SIZE_UNSET);
        return true;
    }

    /** Installs an explicit snapshot for direct-typed unit tests. */
    static void installSnapshotForTest(
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawTemplates,
        IdentityHashMap<StructureProcessorList, List<StructureProcessor>> processors,
        IdentityHashMap<StructurePoolElement, GroupCap> elementGroups
    ) {
        Snapshot snap = new Snapshot(
            rawTemplates != null ? rawTemplates : new IdentityHashMap<>(),
            processors != null ? processors : new IdentityHashMap<>(),
            elementGroups != null ? elementGroups : new IdentityHashMap<>()
        );
        activeSnapshot = snap.isEmpty() ? null : snap;
        ACTIVE_ROLLS.remove();
    }

    /**
     * {@code TAIL_FILTER_RETURN} hook for {@link StructureTemplatePool#getTemplates()}.
     */
    public static List<Pair<StructurePoolElement, Integer>> filterRawTemplates(
        List<Pair<StructurePoolElement, Integer>> original,
        StructureTemplatePool pool
    ) {
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.rawTemplates.isEmpty() || pool == null) {
            return original;
        }
        List<Pair<StructurePoolElement, Integer>> override = snap.rawTemplates.get(pool);
        return override != null ? override : original;
    }

    /**
     * {@code TAIL_FILTER_RETURN} hook for {@link StructureProcessorList#list()}.
     */
    public static List<StructureProcessor> filterProcessorList(
        List<StructureProcessor> original,
        StructureProcessorList owner
    ) {
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.processors.isEmpty() || owner == null) {
            return original;
        }
        List<StructureProcessor> override = snap.processors.get(owner);
        return override != null ? override : original;
    }

    /**
     * {@code REDIRECT_INVOKE} hook replacing {@link StructureTemplatePool#getShuffledTemplates}
     * inside {@code JigsawPlacement$Placer.tryPlacingChildren}. Filters out injected elements
     * whose {@link GroupCap} has already been reached in {@code pieces}.
     */
    public static List<StructurePoolElement> getShuffledTemplates(
        StructureTemplatePool pool,
        RandomSource random,
        List<?> pieces
    ) {
        List<StructurePoolElement> shuffled = pool.getShuffledTemplates(random);
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.elementGroups.isEmpty() || shuffled.isEmpty() || pieces == null) {
            return shuffled;
        }
        return filterByGroupCaps(shuffled, pieces, random, snap.elementGroups);
    }

    static List<StructurePoolElement> filterByGroupCaps(
        List<StructurePoolElement> shuffled,
        List<?> pieces,
        RandomSource random,
        IdentityHashMap<StructurePoolElement, GroupCap> elementGroups
    ) {
        boolean anyTracked = false;
        int n = shuffled.size();
        for (int i = 0; i < n; i++) {
            if (elementGroups.containsKey(shuffled.get(i))) {
                anyTracked = true;
                break;
            }
        }
        if (!anyTracked) {
            return shuffled;
        }

        HashMap<String, Integer> placedCounts = null;
        int pn = pieces.size();
        for (int i = 0; i < pn; i++) {
            Object obj = pieces.get(i);
            if (obj instanceof PoolElementStructurePiece piece) {
                GroupCap g = elementGroups.get(piece.getElement());
                if (g != null) {
                    if (placedCounts == null) {
                        placedCounts = new HashMap<>();
                    }
                    placedCounts.merge(g.id(), Integer.valueOf(1), Integer::sum);
                }
            }
        }

        ActiveCapRolls rolls = null;
        ArrayList<StructurePoolElement> filtered = null;
        for (int i = 0; i < n; i++) {
            StructurePoolElement el = shuffled.get(i);
            GroupCap g = elementGroups.get(el);
            boolean drop = false;
            if (g != null) {
                int cap;
                if (g.min() == g.max()) {
                    cap = g.max();
                } else {
                    if (rolls == null) {
                        rolls = ACTIVE_ROLLS.get();
                    }
                    cap = rolls.capFor(pieces, g, random);
                }
                int placed = placedCounts != null ? placedCounts.getOrDefault(g.id(), Integer.valueOf(0)).intValue() : 0;
                drop = placed >= cap;
            }
            if (drop) {
                if (filtered == null) {
                    filtered = new ArrayList<>(n - 1);
                    for (int j = 0; j < i; j++) {
                        filtered.add(shuffled.get(j));
                    }
                }
            } else if (filtered != null) {
                filtered.add(el);
            }
        }
        return filtered != null ? filtered : shuffled;
    }

    private static void applyPoolFile(
        String ns,
        byte[] bytes,
        Registry<StructureTemplatePool> poolReg,
        Registry<StructureProcessorList> procReg,
        Mc264WorldgenConfig cfg,
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawMut,
        IdentityHashMap<StructurePoolElement, GroupCap> elemGroups,
        HashMap<String, GroupCap> groupDefs,
        int[] counts,
        HostDiagRing diag
    ) {
        String src = "data/" + ns + "/" + POOL_ADDITIONS_PATH;
        if (VH_POOL_TEMPLATES == null || VH_POOL_MAX_SIZE == null) {
            warn(diag, "WG_POOL_HANDLE_FAIL", src + ": StructureTemplatePool handles unavailable: " + HANDLE_INIT_ERROR);
            counts[2]++;
            return;
        }
        if (poolReg == null) {
            warn(diag, "WG_POOL_NO_REGISTRY", src + ": TEMPLATE_POOL registry unavailable");
            counts[2]++;
            return;
        }
        JsonArray entries = parseEntriesArray(src, bytes, diag);
        if (entries == null) {
            counts[2]++;
            return;
        }
        for (int i = 0; i < entries.size(); i++) {
            JsonElement item = entries.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_POOL_INVALID", src + " entries[" + i + "]: expected JSON object");
                counts[2]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                continue;
            }
            if (hasLoaderOrCustomCodecKey(obj, false, 0)) {
                warn(diag, "WG_POOL_INVALID", src + " entries[" + i + "]: loader-prefixed key is not allowed");
                counts[2]++;
                continue;
            }
            boolean optional = optBoolean(obj, "optional", false);
            Identifier poolId = reqIdentifier(obj, "pool");
            Identifier locId = reqIdentifier(obj, "location");
            Integer weightObj = reqInt(obj, "weight", 1, MAX_POOL_WEIGHT);
            if (poolId == null || locId == null || weightObj == null) {
                warn(diag, "WG_POOL_INVALID",
                    src + " entries[" + i + "]: requires valid 'pool', 'location', and integer 'weight' (1.." + MAX_POOL_WEIGHT + ")");
                counts[2]++;
                continue;
            }
            String projName = optString(obj, "projection", "rigid");
            StructureTemplatePool.Projection projection = switch (projName) {
                case "rigid" -> StructureTemplatePool.Projection.RIGID;
                case "terrain_matching" -> StructureTemplatePool.Projection.TERRAIN_MATCHING;
                default -> null;
            };
            if (projection == null) {
                warn(diag, "WG_POOL_INVALID",
                    src + " entries[" + i + "]: unsupported projection '" + projName + "'");
                counts[2]++;
                continue;
            }
            String elemType = optString(obj, "element_type", "single");
            boolean legacy;
            if ("single".equals(elemType) || "minecraft:single_pool_element".equals(elemType)) {
                legacy = false;
            } else if ("legacy_single".equals(elemType) || "minecraft:legacy_single_pool_element".equals(elemType)) {
                legacy = true;
            } else {
                warn(diag, "WG_POOL_INVALID",
                    src + " entries[" + i + "]: unsupported element_type '" + elemType + "'");
                counts[2]++;
                continue;
            }
            String procRaw = optString(obj, "processors", null);
            Holder<StructureProcessorList> procHolder = null;
            if (procRaw != null && !"minecraft:empty".equals(procRaw) && !"empty".equals(procRaw)) {
                Identifier procId = Identifier.tryParse(procRaw);
                if (procId == null || procReg == null) {
                    warn(diag, "WG_POOL_INVALID",
                        src + " entries[" + i + "]: invalid processors id '" + procRaw + "'");
                    counts[2]++;
                    continue;
                }
                Optional<Holder.Reference<StructureProcessorList>> foundProc =
                    procReg.get(ResourceKey.create(Registries.PROCESSOR_LIST, procId));
                if (foundProc.isEmpty()) {
                    logMissing(diag, optional, "WG_PROCESSOR_MISSING",
                        src + " entries[" + i + "]: unknown processor list '" + procId + "'");
                    counts[2]++;
                    continue;
                }
                procHolder = foundProc.get();
            }

            GroupCap cap = null;
            boolean hasGroup = obj.has("group");
            boolean hasMax = obj.has("max_per_structure");
            boolean hasMin = obj.has("min_per_structure");
            if (hasGroup || hasMax || hasMin) {
                Identifier groupId = hasGroup ? reqIdentifier(obj, "group") : locId;
                Integer maxCap = reqInt(obj, "max_per_structure", 0, MAX_GROUP_CAP);
                Integer minCap = hasMin ? reqInt(obj, "min_per_structure", 0, MAX_GROUP_CAP) : maxCap;
                if (groupId == null || maxCap == null || minCap == null || minCap.intValue() > maxCap.intValue()) {
                    warn(diag, "WG_POOL_INVALID",
                        src + " entries[" + i + "]: invalid group/min_per_structure/max_per_structure");
                    counts[2]++;
                    continue;
                }
                String gid = groupId.toString();
                GroupCap candidate = new GroupCap(gid, minCap.intValue(), maxCap.intValue());
                GroupCap prev = groupDefs.putIfAbsent(gid, candidate);
                if (prev != null && !prev.equals(candidate)) {
                    warn(diag, "WG_GROUP_CAP_CONFLICT",
                        src + " entries[" + i + "]: group '" + gid + "' already uses cap "
                            + prev.min() + ".." + prev.max() + "; keeping first");
                    cap = prev;
                } else {
                    cap = prev != null ? prev : candidate;
                }
            }

            Optional<Holder.Reference<StructureTemplatePool>> targetOpt =
                poolReg.get(ResourceKey.create(Registries.TEMPLATE_POOL, poolId));
            if (targetOpt.isEmpty() || !targetOpt.get().isBound()) {
                logMissing(diag, optional, "WG_POOL_MISSING",
                    src + " entries[" + i + "]: unknown template pool '" + poolId + "'");
                counts[2]++;
                continue;
            }
            StructureTemplatePool target = targetOpt.get().value();
            String locStr = locId.toString();
            StructurePoolElement element;
            if (legacy) {
                element = (procHolder != null
                    ? StructurePoolElement.legacy(locStr, procHolder)
                    : StructurePoolElement.legacy(locStr)).apply(projection);
            } else {
                element = (procHolder != null
                    ? StructurePoolElement.single(locStr, procHolder)
                    : StructurePoolElement.single(locStr)).apply(projection);
            }
            int weight = weightObj.intValue();
            if (!appendPoolElement(target, element, weight)) {
                warn(diag, "WG_POOL_APPEND_FAIL", src + " entries[" + i + "]: failed appending to '" + poolId + "'");
                counts[2]++;
                continue;
            }
            List<Pair<StructurePoolElement, Integer>> rawList = rawMut.computeIfAbsent(
                target, p -> new ArrayList<>(p.getTemplates()));
            rawList.add(Pair.of(element, Integer.valueOf(weight)));
            if (cap != null) {
                elemGroups.put(element, cap);
            }
            counts[0]++;
        }
    }

    private static void applyProcessorFile(
        String ns,
        byte[] bytes,
        Registry<StructureProcessorList> procReg,
        DynamicOps<JsonElement> regOps,
        Mc264WorldgenConfig cfg,
        IdentityHashMap<StructureProcessorList, List<StructureProcessor>> procMut,
        int[] counts,
        HostDiagRing diag
    ) {
        String src = "data/" + ns + "/" + PROCESSOR_ADDITIONS_PATH;
        if (procReg == null) {
            warn(diag, "WG_PROCESSOR_NO_REGISTRY", src + ": PROCESSOR_LIST registry unavailable");
            counts[2]++;
            return;
        }
        JsonArray entries = parseEntriesArray(src, bytes, diag);
        if (entries == null) {
            counts[2]++;
            return;
        }
        for (int i = 0; i < entries.size(); i++) {
            JsonElement item = entries.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_PROCESSOR_INVALID", src + " entries[" + i + "]: expected JSON object");
                counts[2]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                continue;
            }
            if (hasLoaderOrCustomCodecKey(obj, true, 0)) {
                warn(diag, "WG_PROCESSOR_INVALID",
                    src + " entries[" + i + "]: loader-prefixed key or non-vanilla codec type is not allowed");
                counts[2]++;
                continue;
            }
            boolean optional = optBoolean(obj, "optional", false);
            Identifier targetId = reqIdentifier(obj, "target");
            JsonElement procsEl = obj.get("processors");
            if (targetId == null || procsEl == null || !procsEl.isJsonArray()) {
                warn(diag, "WG_PROCESSOR_INVALID",
                    src + " entries[" + i + "]: requires valid 'target' and 'processors' array");
                counts[2]++;
                continue;
            }
            Optional<Holder.Reference<StructureProcessorList>> targetOpt =
                procReg.get(ResourceKey.create(Registries.PROCESSOR_LIST, targetId));
            if (targetOpt.isEmpty() || !targetOpt.get().isBound()) {
                logMissing(diag, optional, "WG_PROCESSOR_MISSING",
                    src + " entries[" + i + "]: unknown processor list '" + targetId + "'");
                counts[2]++;
                continue;
            }
            StructureProcessorList target = targetOpt.get().value();
            JsonArray procsArr = procsEl.getAsJsonArray();
            if (procsArr.size() > MAX_ENTRIES_PER_FILE) {
                warn(diag, "WG_PROCESSOR_INVALID",
                    src + " entries[" + i + "]: processors array exceeds limit " + MAX_ENTRIES_PER_FILE);
                counts[2]++;
                continue;
            }
            for (int j = 0; j < procsArr.size(); j++) {
                JsonElement pe = procsArr.get(j);
                if (!pe.isJsonObject()) {
                    warn(diag, "WG_PROCESSOR_INVALID",
                        src + " entries[" + i + "].processors[" + j + "]: expected JSON object");
                    counts[2]++;
                    continue;
                }
                DataResult<StructureProcessor> parsed = StructureProcessorType.SINGLE_CODEC.parse(regOps, pe);
                Optional<StructureProcessor> ok = parsed.result();
                if (ok.isEmpty()) {
                    String errMsg = parsed.error().map(DataResult.Error::message).orElse("decode failed");
                    warn(diag, "WG_PROCESSOR_INVALID",
                        src + " entries[" + i + "].processors[" + j + "]: " + errMsg);
                    counts[2]++;
                    continue;
                }
                List<StructureProcessor> list = procMut.computeIfAbsent(
                    target, pl -> new ArrayList<>(pl.list()));
                list.add(ok.get());
                counts[1]++;
            }
        }
    }

    private static JsonArray parseEntriesArray(String src, byte[] bytes, HostDiagRing diag) {
        if (bytes == null || bytes.length == 0) {
            warn(diag, "WG_JSON_INVALID", src + ": empty JSON");
            return null;
        }
        JsonElement root;
        try {
            root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        } catch (JsonParseException e) {
            warn(diag, "WG_JSON_INVALID", src + ": malformed JSON: " + e.getMessage());
            return null;
        }
        if (!root.isJsonObject()) {
            warn(diag, "WG_JSON_INVALID", src + ": root must be a JSON object");
            return null;
        }
        JsonElement entriesEl = root.getAsJsonObject().get("entries");
        if (entriesEl == null || !entriesEl.isJsonArray()) {
            warn(diag, "WG_JSON_INVALID", src + ": missing 'entries' array");
            return null;
        }
        JsonArray arr = entriesEl.getAsJsonArray();
        if (arr.size() > MAX_ENTRIES_PER_FILE) {
            warn(diag, "WG_JSON_INVALID", src + ": entries exceeds limit " + MAX_ENTRIES_PER_FILE);
            return null;
        }
        return arr;
    }

    private static boolean hasLoaderOrCustomCodecKey(JsonElement el, boolean checkCodecTypes, int depth) {
        if (el == null || depth > MAX_JSON_DEPTH) {
            return depth > MAX_JSON_DEPTH;
        }
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                String k = e.getKey();
                if (k.startsWith("neoforge:") || k.startsWith("forge:")
                    || "fabric:load_conditions".equals(k) || "quilt:load_conditions".equals(k)) {
                    return true;
                }
                JsonElement v = e.getValue();
                if (checkCodecTypes && v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()
                    && ("type".equals(k) || "processor_type".equals(k) || "predicate_type".equals(k)
                        || "rule_test".equals(k) || k.endsWith("_type"))) {
                    String s = v.getAsString();
                    int colon = s.indexOf(':');
                    if (colon > 0 && !s.startsWith("minecraft:")
                        && !("processor_type".equals(k) && "marrow:biome_block_swap".equals(s))) {
                        return true;
                    }
                }
                if (hasLoaderOrCustomCodecKey(v, checkCodecTypes, depth + 1)) {
                    return true;
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                if (hasLoaderOrCustomCodecKey(child, checkCodecTypes, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Identifier reqIdentifier(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        String raw = el.getAsString();
        return raw.isEmpty() ? null : Identifier.tryParse(raw);
    }

    private static String optString(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        if (el == null) {
            return fallback;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return "";
        }
        return el.getAsString();
    }

    private static boolean optBoolean(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            return fallback;
        }
        return el.getAsBoolean();
    }

    private static Integer reqInt(JsonObject obj, String key, int min, int max) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive prim = el.getAsJsonPrimitive();
        if (!prim.isNumber()) {
            return null;
        }
        String raw = prim.getAsString();
        if (raw.indexOf('.') >= 0 || raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0) {
            return null;
        }
        try {
            long v = Long.parseLong(raw);
            if (v < min || v > max) {
                return null;
            }
            return Integer.valueOf((int) v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void logMissing(HostDiagRing diag, boolean optional, String code, String msg) {
        if (diag == null) {
            return;
        }
        if (optional) {
            diag.info(code, msg + " (optional, skipped)");
        } else {
            diag.warn(code, msg);
        }
    }

    private static void warn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }
}