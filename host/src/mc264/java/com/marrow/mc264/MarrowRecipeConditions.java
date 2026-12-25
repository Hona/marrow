package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.item.Item;

/**
 * Dedicated-server-safe evaluator for standalone {@code marrow:conditions} on Minecraft
 * {@code 26.4.1} recipe JSONs (currently {@code marrow:tag_not_empty}).
 *
 * <p>In {@code 26.4.1}, {@code ReloadableServerRegistries.reload} decodes {@link Registries#RECIPE}
 * via {@code RegistryLoadTask$PendingRegistration.loadFromResource} while static-registry
 * {@link HolderSet.Named} tags created by {@link TagLoader} are still unbound (until
 * {@code PendingTags.apply()} runs later). {@link #prepareTagReloadAndRecord} captures the
 * already-resolved set of non-empty {@link Registries#ITEM} tag IDs from
 * {@link TagLoader.LoadResult} in a {@link WeakHashMap} keyed by the exact
 * {@link Registry.PendingTags#lookup()} instance passed into {@link RegistryOps}. That keeps
 * evaluation scoped to a single world load or {@code /reload}, immune to stale {@code frozenTags}
 * contents, and strictly safe before {@code PendingTags.apply()} with zero reflection.
 *
 * <p>When every listed condition holds, {@code marrow:conditions} is stripped and the recipe
 * decodes through its normal serializer (zero wrapper, zero FFM). When any listed tag is missing
 * or empty, {@link #parseRegistryElement} returns {@link MarrowCustomRecipe#disabled(Identifier)}
 * so {@link Registries#RECIPE} stays bound for {@code minecraft:recipe_unlocked} advancements and
 * saved {@code ServerRecipeBook} keys while emitting zero empty-ingredient warnings, zero
 * recipe-book or catalog displays, and zero FFM calls.
 */
public final class MarrowRecipeConditions {
    private static final Map<HolderGetter<?>, Set<Identifier>> PENDING_NON_EMPTY_ITEM_TAGS =
        new WeakHashMap<>();

    private MarrowRecipeConditions() {}

    /**
     * Redirect target for {@link Registry#prepareTagReload(TagLoader.LoadResult)} inside
     * {@code TagLoader.loadPendingTags}. Records non-empty {@link Registries#ITEM} tags keyed by
     * the returned {@link Registry.PendingTags#lookup()}.
     */
    public static <T> Registry.PendingTags<T> prepareTagReloadAndRecord(
        Registry<T> registry,
        TagLoader.LoadResult<T> loadResult
    ) {
        Registry.PendingTags<T> pending = registry.prepareTagReload(loadResult);
        recordPendingTags(pending, loadResult);
        return pending;
    }

    /**
     * Records the non-empty item tag IDs from {@code loadResult} against {@code pending.lookup()}.
     * Non-item registries are ignored.
     */
    static <T> void recordPendingTags(
        Registry.PendingTags<T> pending,
        TagLoader.LoadResult<T> loadResult
    ) {
        if (pending == null || loadResult == null || !Registries.ITEM.equals(loadResult.key())) {
            return;
        }
        HolderGetter<?> lookup = pending.lookup();
        if (lookup == null) {
            return;
        }
        Map<TagKey<T>, List<Holder<T>>> tags = loadResult.tags();
        Set<Identifier> nonEmpty;
        if (tags == null || tags.isEmpty()) {
            nonEmpty = Set.of();
        } else {
            HashSet<Identifier> set = new HashSet<>();
            for (Map.Entry<TagKey<T>, List<Holder<T>>> e : tags.entrySet()) {
                TagKey<T> tk = e.getKey();
                List<Holder<T>> members = e.getValue();
                if (tk != null && members != null && !members.isEmpty()) {
                    set.add(tk.location());
                }
            }
            nonEmpty = set.isEmpty() ? Set.of() : Set.copyOf(set);
        }
        synchronized (PENDING_NON_EMPTY_ITEM_TAGS) {
            PENDING_NON_EMPTY_ITEM_TAGS.put(lookup, nonEmpty);
        }
    }

    private static Set<Identifier> lookupPendingNonEmptyItemTags(HolderGetter<?> itemGetter) {
        synchronized (PENDING_NON_EMPTY_ITEM_TAGS) {
            return PENDING_NON_EMPTY_ITEM_TAGS.get(itemGetter);
        }
    }

    /**
     * Redirect target for {@link Decoder#parse(DynamicOps, Object)} inside
     * {@code RegistryLoadTask$PendingRegistration.loadFromResource}.
     *
     * <p>Non-recipe entries and recipe JSONs without a root {@code marrow:conditions} key pass
     * straight through to {@code decoder.parse(ops, input)} with zero allocation.
     */
    @SuppressWarnings("unchecked")
    public static <A, T> DataResult<A> parseRegistryElement(
        Decoder<A> decoder,
        DynamicOps<T> ops,
        T input,
        ResourceKey<?> key
    ) {
        if (key == null || !key.isFor(Registries.RECIPE)) {
            return decoder.parse(ops, input);
        }
        if (!(input instanceof JsonObject obj) || !obj.has(VirtualPackV2.KEY_MARROW_CONDITIONS)) {
            return decoder.parse(ops, input);
        }
        DataResult<List<Identifier>> parsed = parseRequiredItemTags(obj.get(VirtualPackV2.KEY_MARROW_CONDITIONS));
        if (parsed.isError()) {
            String msg = parsed.error().map(DataResult.Error::message).orElse("invalid marrow:conditions");
            return DataResult.error(() -> msg);
        }
        if (!(ops instanceof RegistryOps<?> regOps)) {
            return DataResult.error(() -> "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                + "' requires RegistryOps with minecraft:item lookup");
        }
        Optional<? extends HolderGetter<Item>> getterOpt = regOps.getter(Registries.ITEM);
        if (getterOpt.isEmpty()) {
            return DataResult.error(() -> "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                + "' requires minecraft:item lookup in RegistryOps");
        }
        HolderGetter<Item> itemGetter = getterOpt.get();
        Set<Identifier> pendingNonEmpty = lookupPendingNonEmptyItemTags(itemGetter);
        List<Identifier> requiredTags = parsed.getOrThrow();
        for (int i = 0; i < requiredTags.size(); i++) {
            if (!isItemTagNonEmpty(itemGetter, pendingNonEmpty, requiredTags.get(i))) {
                return DataResult.success((A) MarrowCustomRecipe.disabled(key.identifier()));
            }
        }
        JsonObject stripped = new JsonObject();
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if (!VirtualPackV2.KEY_MARROW_CONDITIONS.equals(e.getKey())) {
                stripped.add(e.getKey(), e.getValue());
            }
        }
        return decoder.parse(ops, (T) stripped);
    }

    /**
     * Strictly validates a {@code marrow:conditions} JSON value and returns the normalized item
     * tag {@link Identifier}s required to be non-empty.
     */
    static DataResult<List<Identifier>> parseRequiredItemTags(JsonElement raw) {
        if (raw == null || !raw.isJsonArray()) {
            return DataResult.error(() -> "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                + "' must be an array of 1.." + VirtualPackV2.MAX_MARROW_CONDITIONS + " condition objects");
        }
        JsonArray arr = raw.getAsJsonArray();
        int n = arr.size();
        if (n == 0 || n > VirtualPackV2.MAX_MARROW_CONDITIONS) {
            return DataResult.error(() -> "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                + "' must contain 1.." + VirtualPackV2.MAX_MARROW_CONDITIONS + " entries (got " + n + ")");
        }
        ArrayList<Identifier> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final int idx = i;
            JsonElement elem = arr.get(i);
            if (elem == null || !elem.isJsonObject()) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: expected a JSON object");
            }
            JsonObject cond = elem.getAsJsonObject();
            for (String field : cond.keySet()) {
                if (!"type".equals(field) && !"tag".equals(field)) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: unknown field '" + field + "'");
                }
            }
            String type = strictString(cond.get("type"));
            if (type == null) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: missing string 'type'");
            }
            if (!VirtualPackV2.MARROW_TAG_NOT_EMPTY_TYPE.equals(type)) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: unsupported condition type '" + type + "'");
            }
            String rawTag = strictString(cond.get("tag"));
            if (rawTag == null) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: missing string 'tag'");
            }
            String norm = VirtualPackV2.normalizeConditionTagId(rawTag);
            Identifier id = norm != null ? Identifier.tryParse(norm) : null;
            if (id == null) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: invalid or loader-namespaced tag '" + rawTag + "'");
            }
            out.add(id);
        }
        return DataResult.success(List.copyOf(out));
    }

    /**
     * Returns {@code true} iff {@code tagId} is known to be present and non-empty. Uses the
     * recorded {@code pendingNonEmpty} snapshot when available; otherwise inspects
     * {@code itemGetter} only when the resolved {@link HolderSet.Named} is already bound, failing
     * closed ({@code false}) on missing or unrecorded unbound tags.
     */
    static boolean isItemTagNonEmpty(
        HolderGetter<Item> itemGetter,
        Set<Identifier> pendingNonEmpty,
        Identifier tagId
    ) {
        if (pendingNonEmpty != null) {
            return pendingNonEmpty.contains(tagId);
        }
        if (itemGetter == null || tagId == null) {
            return false;
        }
        Optional<HolderSet.Named<Item>> opt = itemGetter.get(TagKey.create(Registries.ITEM, tagId));
        if (opt.isEmpty()) {
            return false;
        }
        HolderSet.Named<Item> named = opt.get();
        if (!named.isBound()) {
            return false;
        }
        return named.size() > 0;
    }

    private static String strictString(JsonElement el) {
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
        }
        return null;
    }
}
