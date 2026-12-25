package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.level.Level;

/**
 * Reusable server-safe {@link CustomRecipe} backing {@code {"type":"marrow:custom_crafting","id":"<ns>:<path>"}}.
 *
 * <p>Optionally accepts {@code pattern}, {@code key}, and {@code result} (plus optional {@code category},
 * {@code group}, and {@code show_notification}) to expose a {@link ShapedCraftingRecipeDisplay} and
 * {@link PlacementInfo} to the vanilla recipe book while still evaluating {@code matches},
 * {@code assemble}, and {@code getRemainingItems} via {@link HostCoreRuntime#invokeCraftEval}
 * ({@code .CraftEval}, {@code CRF1} v1) on the server thread. Uses a single-entry same-tick cache so
 * {@code matches -> assemble -> getRemainingItems} dispatches into Blood once. Fails closed to
 * {@code false} / {@link ItemStack#EMPTY} / {@link CraftingRecipe#defaultCraftingReminder} on unmatched,
 * invalid, client-side, or re-entrant calls.
 */
public final class MarrowCustomRecipe extends CustomRecipe {
    public static final Identifier SERIALIZER_ID = Identifier.fromNamespaceAndPath("marrow", "custom_crafting");

    /** Optional shaped recipe-book display metadata attached to a {@code marrow:custom_crafting} recipe. */
    public record ShapedDisplay(
        CraftingBookCategory category,
        String group,
        boolean showNotification,
        ShapedRecipePattern pattern,
        ItemStackTemplate result
    ) {}

    private record RawSpec(
        Identifier id,
        CraftingBookCategory category,
        String group,
        boolean showNotification,
        Optional<ShapedRecipePattern> pattern,
        Optional<ItemStackTemplate> result
    ) {}

    private static final MapCodec<Optional<ShapedRecipePattern>> OPTIONAL_PATTERN_CODEC = new MapCodec<>() {
        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return ShapedRecipePattern.MAP_CODEC.keys(ops);
        }

        @Override
        public <T> DataResult<Optional<ShapedRecipePattern>> decode(DynamicOps<T> ops, MapLike<T> input) {
            if (input.get("pattern") == null && input.get("key") == null) {
                return DataResult.success(Optional.empty());
            }
            return ShapedRecipePattern.MAP_CODEC.decode(ops, input).map(Optional::of);
        }

        @Override
        public <T> RecordBuilder<T> encode(
            Optional<ShapedRecipePattern> input, DynamicOps<T> ops, RecordBuilder<T> prefix
        ) {
            if (input.isEmpty()) {
                return prefix;
            }
            return ShapedRecipePattern.MAP_CODEC.encode(input.get(), ops, prefix);
        }
    };

    private static final MapCodec<RawSpec> RAW_MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
        Identifier.CODEC.fieldOf("id").forGetter(RawSpec::id),
        CraftingBookCategory.CODEC.optionalFieldOf("category", CraftingBookCategory.MISC).forGetter(RawSpec::category),
        Codec.STRING.optionalFieldOf("group", "").forGetter(RawSpec::group),
        Codec.BOOL.optionalFieldOf("show_notification", true).forGetter(RawSpec::showNotification),
        OPTIONAL_PATTERN_CODEC.forGetter(RawSpec::pattern),
        ItemStackTemplate.CODEC.optionalFieldOf("result").forGetter(RawSpec::result)
    ).apply(inst, RawSpec::new));

    public static final MapCodec<MarrowCustomRecipe> MAP_CODEC = RAW_MAP_CODEC.flatXmap(
        raw -> {
            if (raw.pattern().isPresent() != raw.result().isPresent()) {
                return DataResult.error(
                    () -> "marrow:custom_crafting shaped display requires pattern, key, and result together"
                );
            }
            if (raw.pattern().isPresent()) {
                return DataResult.success(new MarrowCustomRecipe(
                    raw.id(),
                    new ShapedDisplay(
                        raw.category(),
                        raw.group(),
                        raw.showNotification(),
                        raw.pattern().get(),
                        raw.result().get()
                    )
                ));
            }
            return DataResult.success(new MarrowCustomRecipe(raw.id(), null));
        },
        rec -> {
            ShapedDisplay d = rec.shapedDisplay;
            if (d == null) {
                return DataResult.success(new RawSpec(
                    rec.recipeId, CraftingBookCategory.MISC, "", true, Optional.empty(), Optional.empty()
                ));
            }
            return DataResult.success(new RawSpec(
                rec.recipeId, d.category(), d.group(), d.showNotification(),
                Optional.of(d.pattern()), Optional.of(d.result())
            ));
        }
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, MarrowCustomRecipe> STREAM_CODEC =
        StreamCodec.of(
            (buf, rec) -> {
                Identifier.STREAM_CODEC.encode(buf, rec.recipeId);
                ShapedDisplay d = rec.shapedDisplay;
                buf.writeBoolean(d != null);
                if (d != null) {
                    CraftingBookCategory.STREAM_CODEC.encode(buf, d.category());
                    ByteBufCodecs.STRING_UTF8.encode(buf, d.group());
                    buf.writeBoolean(d.showNotification());
                    ShapedRecipePattern.STREAM_CODEC.encode(buf, d.pattern());
                    ItemStackTemplate.STREAM_CODEC.encode(buf, d.result());
                }
            },
            buf -> {
                Identifier id = Identifier.STREAM_CODEC.decode(buf);
                if (!buf.readBoolean()) {
                    return new MarrowCustomRecipe(id, null);
                }
                CraftingBookCategory cat = CraftingBookCategory.STREAM_CODEC.decode(buf);
                String grp = ByteBufCodecs.STRING_UTF8.decode(buf);
                boolean notif = buf.readBoolean();
                ShapedRecipePattern pat = ShapedRecipePattern.STREAM_CODEC.decode(buf);
                ItemStackTemplate res = ItemStackTemplate.STREAM_CODEC.decode(buf);
                return new MarrowCustomRecipe(id, new ShapedDisplay(cat, grp, notif, pat, res));
            }
        );

    public static final RecipeSerializer<MarrowCustomRecipe> SERIALIZER =
        new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

    private record CachedEval(
        long recipeHash,
        int tick,
        int width,
        int height,
        HostCallCodec.CraftStack[] inputs,
        ItemStack result,
        boolean hasRemainders,
        ItemStack[] remainders
    ) {
        boolean matchesKey(long rh, int t, int w, int h, HostCallCodec.CraftStack[] in) {
            return this.recipeHash == rh && this.tick == t && this.width == w && this.height == h
                && Arrays.equals(this.inputs, in);
        }
    }

    private static final ThreadLocal<CachedEval> LAST_EVAL = new ThreadLocal<>();

    private final Identifier recipeId;
    private final long recipeHash;
    private final ShapedDisplay shapedDisplay;
    private volatile PlacementInfo cachedPlacement;

    public MarrowCustomRecipe(Identifier recipeId) {
        this(recipeId, null);
    }

    public MarrowCustomRecipe(Identifier recipeId, ShapedDisplay shapedDisplay) {
        super();
        this.recipeId = recipeId;
        this.recipeHash = Xxh64.hash(recipeId.toString());
        this.shapedDisplay = shapedDisplay;
    }

    /** Registers {@code marrow:custom_crafting} into {@link BuiltInRegistries#RECIPE_SERIALIZER} once before freeze. */
    public static void registerSerializer() {
        if (!BuiltInRegistries.RECIPE_SERIALIZER.containsKey(SERIALIZER_ID)) {
            ResourceKey<RecipeSerializer<?>> key = ResourceKey.create(Registries.RECIPE_SERIALIZER, SERIALIZER_ID);
            Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, key, SERIALIZER);
        }
    }

    public Identifier recipeId() {
        return recipeId;
    }

    public long recipeHash() {
        return recipeHash;
    }

    /** Returns {@code true} when optional shaped recipe-book display metadata is present. */
    public boolean hasShapedDisplay() {
        return shapedDisplay != null;
    }

    /** Returns the optional shaped display pattern width, or {@code 0} when absent. */
    public int displayWidth() {
        return shapedDisplay != null ? shapedDisplay.pattern().width() : 0;
    }

    /** Returns the optional shaped display pattern height, or {@code 0} when absent. */
    public int displayHeight() {
        return shapedDisplay != null ? shapedDisplay.pattern().height() : 0;
    }

    @Override
    public boolean isSpecial() {
        return shapedDisplay == null;
    }

    @Override
    public boolean showNotification() {
        return shapedDisplay != null && shapedDisplay.showNotification();
    }

    @Override
    public String group() {
        return shapedDisplay != null ? shapedDisplay.group() : "";
    }

    @Override
    public CraftingBookCategory category() {
        return shapedDisplay != null ? shapedDisplay.category() : CraftingBookCategory.MISC;
    }

    @Override
    public PlacementInfo placementInfo() {
        if (shapedDisplay == null) {
            return PlacementInfo.NOT_PLACEABLE;
        }
        PlacementInfo pi = this.cachedPlacement;
        if (pi == null) {
            pi = PlacementInfo.createFromOptionals(shapedDisplay.pattern().ingredients());
            this.cachedPlacement = pi;
        }
        return pi;
    }

    @Override
    public List<RecipeDisplay> display() {
        if (shapedDisplay == null) {
            return List.of();
        }
        ShapedRecipePattern pat = shapedDisplay.pattern();
        return List.of(new ShapedCraftingRecipeDisplay(
            pat.width(),
            pat.height(),
            pat.ingredients().stream().map(Ingredient::optionalIngredientToDisplay).toList(),
            new SlotDisplay.ItemStackSlotDisplay(shapedDisplay.result()),
            new SlotDisplay.ItemSlotDisplay(Items.CRAFTING_TABLE)
        ));
    }

    @Override
    public RecipeSerializer<? extends CustomRecipe> getSerializer() {
        return SERIALIZER;
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        if (level == null || level.isClientSide() || input == null || input.isEmpty()) {
            return false;
        }
        CachedEval ev = evaluate(input);
        return ev != null && !ev.result().isEmpty();
    }

    @Override
    public ItemStack assemble(CraftingInput input) {
        if (input == null || input.isEmpty()) {
            return ItemStack.EMPTY;
        }
        CachedEval ev = evaluate(input);
        return (ev != null && !ev.result().isEmpty()) ? ev.result().copy() : ItemStack.EMPTY;
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
        if (input == null || input.isEmpty()) {
            return NonNullList.create();
        }
        CachedEval ev = evaluate(input);
        if (ev == null || !ev.hasRemainders() || ev.remainders().length != input.size()) {
            return CraftingRecipe.defaultCraftingReminder(input);
        }
        NonNullList<ItemStack> out = NonNullList.withSize(input.size(), ItemStack.EMPTY);
        for (int i = 0; i < input.size(); i++) {
            ItemStack r = ev.remainders()[i];
            if (r != null && !r.isEmpty()) {
                out.set(i, r.copy());
            }
        }
        return out;
    }

    private CachedEval evaluate(CraftingInput input) {
        int w = input.width();
        int h = input.height();
        if (w <= 0 || h <= 0 || w > 3 || h > 3) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return null;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return null;
        }
        int n = w * h;
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[n];
        for (int i = 0; i < n; i++) {
            ItemStack st = input.getItem(i);
            if (st == null || st.isEmpty()) {
                slots[i] = HostCallCodec.CraftStack.EMPTY;
            } else {
                long ih = Mc264PortBeOps.itemHashOf(st.getItem());
                int meta = st.getComponentsPatch().isEmpty()
                    ? ComponentInternBridge.META_ID_EMPTY
                    : ad.internItemStackMeta(st);
                if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) {
                    return null;
                }
                slots[i] = new HostCallCodec.CraftStack(ih, st.getCount(), meta);
            }
        }
        int tick = srv.getTickCount();
        CachedEval prev = LAST_EVAL.get();
        if (prev != null && prev.matchesKey(recipeHash, tick, w, h, slots)) {
            return prev;
        }
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(recipeHash, w, h, slots);
        if (!res.matched() || res.result().isEmpty()) {
            CachedEval miss = new CachedEval(recipeHash, tick, w, h, slots, ItemStack.EMPTY, false, new ItemStack[0]);
            LAST_EVAL.set(miss);
            return miss;
        }
        ItemStack outStack = buildCraftStack(ad, res.result(), "CRAFT_EVAL_OUT_META");
        if (outStack.isEmpty()) {
            return null;
        }
        ItemStack[] rems = new ItemStack[0];
        boolean hasRem = res.hasRemainders() && res.remainders().length == n;
        if (hasRem) {
            rems = new ItemStack[n];
            for (int i = 0; i < n; i++) {
                HostCallCodec.CraftStack rs = res.remainders()[i];
                if (rs == null || rs.isEmpty()) {
                    rems[i] = ItemStack.EMPTY;
                } else {
                    ItemStack built = buildCraftStack(ad, rs, "CRAFT_EVAL_REM_META");
                    if (built.isEmpty()) {
                        return null;
                    }
                    rems[i] = built;
                }
            }
        }
        CachedEval hit = new CachedEval(recipeHash, tick, w, h, slots, outStack, hasRem, rems);
        LAST_EVAL.set(hit);
        return hit;
    }

    static ItemStack buildCraftStack(Mc264Adapter ad, HostCallCodec.CraftStack cs, String diag) {
        if (cs == null || cs.isEmpty() || cs.metaId() == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        Item item = ad.resolveItemByHash(cs.itemHash());
        if (item == null) {
            return ItemStack.EMPTY;
        }
        ItemStack st = ad.buildItemStack(item, cs.itemHash(), 1, cs.metaId(), diag);
        if (st == null || st.isEmpty()) {
            return ItemStack.EMPTY;
        }
        int cnt = Math.min(cs.count(), Math.max(1, st.getMaxStackSize()));
        st.setCount(cnt);
        return st;
    }
}
