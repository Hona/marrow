package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.BrewingInput;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PotionIngredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Component-aware {@link BrewingRecipe} subclass backing {@code "type": "marrow:custom_brewing"}.
 *
 * <p>Because this extends {@link BrewingRecipe}, vanilla {@code RecipeManager} automatically indexes
 * {@code getInput()} and {@code getReagent()} into {@code BREWING_INPUTS} and {@code BREWING_REAGENTS}
 * for {@code PotionIngredient.isPotionInput}, {@code PotionSlot.mayPlace}, and
 * {@code IngredientsSlot.mayPlace}. Non-matching stacks are rejected by the declared
 * {@link Ingredient} filters before crossing FFM; matching pairs evaluate through
 * {@code .CraftEval} ({@code CRF1}) with {@link HostCallCodec#CRAFT_KIND_BREWING} ({@code 2x1} grid
 * {@code [input, reagent]} with full {@code meta_id}).
 */
public final class MarrowCustomBrewingRecipe extends BrewingRecipe {
    public static final Identifier SERIALIZER_ID = Identifier.fromNamespaceAndPath("marrow", "custom_brewing");

    private record RawSpec(
        Identifier id,
        Optional<Ingredient> input,
        Optional<Ingredient> base,
        Optional<Ingredient> reagent,
        Optional<Ingredient> ingredient,
        Optional<ItemStackTemplate> output,
        Optional<ItemStackTemplate> result
    ) {}

    private static final MapCodec<RawSpec> RAW_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
        Identifier.CODEC.fieldOf("id").forGetter(RawSpec::id),
        Ingredient.CODEC.optionalFieldOf("input").forGetter(RawSpec::input),
        Ingredient.CODEC.optionalFieldOf("base").forGetter(RawSpec::base),
        Ingredient.CODEC.optionalFieldOf("reagent").forGetter(RawSpec::reagent),
        Ingredient.CODEC.optionalFieldOf("ingredient").forGetter(RawSpec::ingredient),
        ItemStackTemplate.CODEC.optionalFieldOf("output").forGetter(RawSpec::output),
        ItemStackTemplate.CODEC.optionalFieldOf("result").forGetter(RawSpec::result)
    ).apply(inst, RawSpec::new));

    public static final MapCodec<MarrowCustomBrewingRecipe> MAP_CODEC = RAW_CODEC.flatXmap(
        raw -> {
            Optional<Ingredient> in = raw.input().isPresent() ? raw.input() : raw.base();
            Optional<Ingredient> rg = raw.reagent().isPresent() ? raw.reagent() : raw.ingredient();
            if (in.isEmpty() || rg.isEmpty()) {
                return DataResult.error(() -> "marrow:custom_brewing requires 'input' (or 'base') and 'reagent' (or 'ingredient')");
            }
            ItemStackTemplate out = raw.output().or(raw::result).orElseGet(() -> new ItemStackTemplate(Items.POTION));
            return DataResult.success(new MarrowCustomBrewingRecipe(
                raw.id(),
                new PotionIngredient(in.get(), Optional.empty()),
                new PotionIngredient(rg.get(), Optional.empty()),
                out));
        },
        rec -> DataResult.success(new RawSpec(
            rec.recipeId,
            Optional.of(rec.getInput().ingredient()),
            Optional.empty(),
            Optional.of(rec.getReagent().ingredient()),
            Optional.empty(),
            Optional.of(rec.getOutput()),
            Optional.empty()))
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, MarrowCustomBrewingRecipe> STREAM_CODEC =
        StreamCodec.composite(
            Identifier.STREAM_CODEC, r -> r.recipeId,
            PotionIngredient.STREAM_CODEC, BrewingRecipe::getInput,
            PotionIngredient.STREAM_CODEC, BrewingRecipe::getReagent,
            ItemStackTemplate.STREAM_CODEC, BrewingRecipe::getOutput,
            MarrowCustomBrewingRecipe::new
        );

    public static final RecipeSerializer<MarrowCustomBrewingRecipe> SERIALIZER =
        new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

    private record CachedBrew(long recipeHash, int tick, long inH, int inM, long rgH, int rgM, ItemStack result) {}
    private static final ThreadLocal<CachedBrew> LAST_BREW = new ThreadLocal<>();

    private final Identifier recipeId;
    private final long recipeHash;

    public MarrowCustomBrewingRecipe(
        Identifier recipeId,
        PotionIngredient input,
        PotionIngredient reagent,
        ItemStackTemplate output
    ) {
        super(input, reagent, output);
        this.recipeId = recipeId;
        this.recipeHash = Xxh64.hash(recipeId.toString());
    }

    /** Registers {@code marrow:custom_brewing} into {@link BuiltInRegistries#RECIPE_SERIALIZER} once before freeze. */
    public static void registerSerializer() {
        if (!BuiltInRegistries.RECIPE_SERIALIZER.containsKey(SERIALIZER_ID)) {
            ResourceKey<RecipeSerializer<?>> key = ResourceKey.create(Registries.RECIPE_SERIALIZER, SERIALIZER_ID);
            Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, key, SERIALIZER);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public RecipeSerializer<BrewingRecipe> getSerializer() {
        return (RecipeSerializer<BrewingRecipe>) (RecipeSerializer<?>) SERIALIZER;
    }

    @Override
    public boolean matches(BrewingInput input, Level level) {
        if (level == null || level.isClientSide()) return false;
        return matches(input);
    }

    @Override
    public boolean matches(BrewingInput input) {
        if (input == null || !super.matches(input)) return false;
        ItemStack out = evaluate(input);
        return out != null && !out.isEmpty();
    }

    @Override
    public ItemStack assemble(BrewingInput input) {
        if (input == null || !super.matches(input)) return ItemStack.EMPTY;
        ItemStack out = evaluate(input);
        return (out != null && !out.isEmpty()) ? out.copy() : ItemStack.EMPTY;
    }

    private ItemStack evaluate(BrewingInput input) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return ItemStack.EMPTY;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return ItemStack.EMPTY;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return ItemStack.EMPTY;
        }
        ItemStack inSt = input.input();
        ItemStack rgSt = input.reagent();
        if (inSt == null || inSt.isEmpty() || rgSt == null || rgSt.isEmpty()) return ItemStack.EMPTY;
        long inH = Mc264PortBeOps.itemHashOf(inSt.getItem());
        long rgH = Mc264PortBeOps.itemHashOf(rgSt.getItem());
        int inM = inSt.getComponentsPatch().isEmpty() ? ComponentInternBridge.META_ID_EMPTY : ad.internItemStackMeta(inSt);
        int rgM = rgSt.getComponentsPatch().isEmpty() ? ComponentInternBridge.META_ID_EMPTY : ad.internItemStackMeta(rgSt);
        if (inH == 0L || rgH == 0L || inM == ComponentInternBridge.META_ID_INVALID || rgM == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        int tick = srv.getTickCount();
        CachedBrew prev = LAST_BREW.get();
        if (prev != null && prev.recipeHash == recipeHash && prev.tick == tick
            && prev.inH == inH && prev.inM == inM && prev.rgH == rgH && prev.rgM == rgM) {
            return prev.result;
        }
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[] {
            new HostCallCodec.CraftStack(inH, inSt.getCount(), inM),
            new HostCallCodec.CraftStack(rgH, rgSt.getCount(), rgM),
        };
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(
            recipeHash, 2, 1, slots, HostCallCodec.CRAFT_KIND_BREWING, 0);
        ItemStack built = (res.matched() && !res.result().isEmpty())
            ? MarrowCustomRecipe.buildCraftStack(ad, res.result(), "BREW_EVAL_OUT_META")
            : ItemStack.EMPTY;
        LAST_BREW.set(new CachedBrew(recipeHash, tick, inH, inM, rgH, rgM, built));
        return built;
    }

    /** Tail hook on {@code BrewingStandMenu$PotionSlot.onTake(Player, ItemStack)}. */
    public static void onPotionSlotTake(Player player, ItemStack stack) {
        if (!(player instanceof ServerPlayer sp) || stack == null || stack.isEmpty()) return;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) return;
        long ih = Mc264PortBeOps.itemHashOf(stack.getItem());
        int meta = stack.getComponentsPatch().isEmpty() ? ComponentInternBridge.META_ID_EMPTY : ad.internItemStackMeta(stack);
        if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) return;
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[] {
            new HostCallCodec.CraftStack(ih, stack.getCount(), meta)
        };
        rt.invokeCraftEval(
            HostCallCodec.CRAFT_BREW_TAKE_HASH, 1, 1, slots,
            HostCallCodec.CRAFT_KIND_BREW_TAKE, sp.getId());
    }
}
