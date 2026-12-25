package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SimpleSmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.level.Level;

/**
 * Component-aware {@link SimpleSmithingRecipe} subclass backing
 * {@code "type": "marrow:custom_smithing"}.
 *
 * <p>Pre-filters {@code template} (optional), {@code base} (required), and {@code addition}
 * (optional) in Java with zero FFM cost on non-matching inputs, then delegates {@code matches} and
 * {@code assemble} on the server thread to {@code .CraftEval} ({@code CRF1}) with
 * {@link HostCallCodec#CRAFT_KIND_SMITHING} ({@code 3x1} grid {@code [template, base, addition]}).
 */
public final class MarrowCustomSmithingRecipe extends SimpleSmithingRecipe {
    public static final Identifier SERIALIZER_ID = Identifier.fromNamespaceAndPath("marrow", "custom_smithing");

    public static final MapCodec<MarrowCustomSmithingRecipe> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
        Recipe.CommonInfo.MAP_CODEC.forGetter(r -> r.commonInfo),
        Identifier.CODEC.fieldOf("id").forGetter(r -> r.recipeId),
        Ingredient.CODEC.optionalFieldOf("template").forGetter(r -> r.template),
        Ingredient.CODEC.fieldOf("base").forGetter(r -> r.base),
        Ingredient.CODEC.optionalFieldOf("addition").forGetter(r -> r.addition),
        ItemStackTemplate.CODEC.optionalFieldOf("result").forGetter(r -> r.displayResult)
    ).apply(inst, MarrowCustomSmithingRecipe::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, MarrowCustomSmithingRecipe> STREAM_CODEC =
        StreamCodec.composite(
            Recipe.CommonInfo.STREAM_CODEC, r -> r.commonInfo,
            Identifier.STREAM_CODEC, r -> r.recipeId,
            Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, r -> r.template,
            Ingredient.CONTENTS_STREAM_CODEC, r -> r.base,
            Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, r -> r.addition,
            ByteBufCodecs.optional(ItemStackTemplate.STREAM_CODEC), r -> r.displayResult,
            MarrowCustomSmithingRecipe::new
        );

    public static final RecipeSerializer<MarrowCustomSmithingRecipe> SERIALIZER =
        new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

    private record CachedSmith(
        long recipeHash, int tick,
        long tH, int tM, int tC,
        long bH, int bM, int bC,
        long aH, int aM, int aC,
        ItemStack result
    ) {}

    private static final ThreadLocal<CachedSmith> LAST_SMITH = new ThreadLocal<>();

    private final Identifier recipeId;
    private final long recipeHash;
    private final Optional<Ingredient> template;
    private final Ingredient base;
    private final Optional<Ingredient> addition;
    private final Optional<ItemStackTemplate> displayResult;

    public MarrowCustomSmithingRecipe(
        Recipe.CommonInfo commonInfo,
        Identifier recipeId,
        Optional<Ingredient> template,
        Ingredient base,
        Optional<Ingredient> addition,
        Optional<ItemStackTemplate> displayResult
    ) {
        super(commonInfo);
        this.recipeId = recipeId;
        this.recipeHash = Xxh64.hash(recipeId.toString());
        this.template = template != null ? template : Optional.empty();
        this.base = base;
        this.addition = addition != null ? addition : Optional.empty();
        this.displayResult = displayResult != null ? displayResult : Optional.empty();
    }

    /** Registers {@code marrow:custom_smithing} into {@link BuiltInRegistries#RECIPE_SERIALIZER} once before freeze. */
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

    @Override
    public RecipeSerializer<MarrowCustomSmithingRecipe> getSerializer() {
        return SERIALIZER;
    }

    @Override
    public Optional<Ingredient> templateIngredient() {
        return template;
    }

    @Override
    public Ingredient baseIngredient() {
        return base;
    }

    @Override
    public Optional<Ingredient> additionIngredient() {
        return addition;
    }

    @Override
    protected PlacementInfo createPlacementInfo() {
        return PlacementInfo.createFromOptionals(List.of(template, Optional.of(base), addition));
    }

    @Override
    public List<RecipeDisplay> display() {
        SlotDisplay outDisp = displayResult.isPresent()
            ? new SlotDisplay.ItemStackSlotDisplay(displayResult.get())
            : base.display();
        return List.of(new SmithingRecipeDisplay(
            Ingredient.optionalIngredientToDisplay(template),
            base.display(),
            Ingredient.optionalIngredientToDisplay(addition),
            outDisp,
            new SlotDisplay.ItemSlotDisplay(Items.SMITHING_TABLE)
        ));
    }

    private boolean matchesIngredients(SmithingRecipeInput input) {
        return input != null
            && Ingredient.testOptionalIngredient(template, input.template())
            && base.test(input.base())
            && Ingredient.testOptionalIngredient(addition, input.addition());
    }

    @Override
    public boolean matches(SmithingRecipeInput input, Level level) {
        if (level == null || level.isClientSide() || !matchesIngredients(input)) {
            return false;
        }
        ItemStack out = evaluate(input);
        return out != null && !out.isEmpty();
    }

    @Override
    public ItemStack assemble(SmithingRecipeInput input) {
        if (!matchesIngredients(input)) {
            return ItemStack.EMPTY;
        }
        ItemStack out = evaluate(input);
        return (out != null && !out.isEmpty()) ? out.copy() : ItemStack.EMPTY;
    }

    private ItemStack evaluate(SmithingRecipeInput input) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return ItemStack.EMPTY;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return ItemStack.EMPTY;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return ItemStack.EMPTY;
        }
        HostCallCodec.CraftStack ts = packSlot(ad, input.template());
        HostCallCodec.CraftStack bs = packSlot(ad, input.base());
        HostCallCodec.CraftStack as = packSlot(ad, input.addition());
        if (ts == null || bs == null || as == null || bs.isEmpty()) {
            return ItemStack.EMPTY;
        }
        int tick = srv.getTickCount();
        CachedSmith prev = LAST_SMITH.get();
        if (prev != null && prev.recipeHash == recipeHash && prev.tick == tick
            && prev.tH == ts.itemHash() && prev.tM == ts.metaId() && prev.tC == ts.count()
            && prev.bH == bs.itemHash() && prev.bM == bs.metaId() && prev.bC == bs.count()
            && prev.aH == as.itemHash() && prev.aM == as.metaId() && prev.aC == as.count()) {
            return prev.result;
        }
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[] { ts, bs, as };
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(
            recipeHash, 3, 1, slots, HostCallCodec.CRAFT_KIND_SMITHING, 0);
        ItemStack built = (res.matched() && !res.result().isEmpty())
            ? MarrowCustomRecipe.buildCraftStack(ad, res.result(), "SMITH_EVAL_OUT_META")
            : ItemStack.EMPTY;
        LAST_SMITH.set(new CachedSmith(
            recipeHash, tick,
            ts.itemHash(), ts.metaId(), ts.count(),
            bs.itemHash(), bs.metaId(), bs.count(),
            as.itemHash(), as.metaId(), as.count(),
            built));
        return built;
    }

    private static HostCallCodec.CraftStack packSlot(Mc264Adapter ad, ItemStack st) {
        if (st == null || st.isEmpty()) {
            return HostCallCodec.CraftStack.EMPTY;
        }
        long h = Mc264PortBeOps.itemHashOf(st.getItem());
        int m = st.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(st);
        if (h == 0L || m == ComponentInternBridge.META_ID_INVALID) {
            return null;
        }
        return new HostCallCodec.CraftStack(h, st.getCount(), m);
    }
}