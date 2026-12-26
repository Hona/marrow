package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.BrewingInput;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PotionIngredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;

/**
 * Component-aware {@link BrewingRecipe} subclass backing {@code "type": "marrow:custom_brewing"}.
 *
 * <p>Because this extends {@link BrewingRecipe}, vanilla {@code RecipeManager} automatically indexes
 * {@code getInput()} and {@code getReagent()} into {@code BREWING_INPUTS} and {@code BREWING_REAGENTS}
 * for {@code PotionIngredient.isPotionInput}, {@code PotionSlot.mayPlace}, and
 * {@code IngredientsSlot.mayPlace}. Non-matching stacks are rejected by the declared
 * {@link Ingredient} filters before crossing FFM; matching pairs evaluate through
 * {@code .CraftEval} ({@code CRF1}) with {@link HostCallCodec#CRAFT_KIND_BREWING} ({@code 2x1} grid
 * {@code [input, reagent]} with full {@code meta_id} and {@code reagent} count {@code 1}). When
 * {@code on_craft_eval} returns a 2-entry {@code remainders} slice, {@link #onDoBrew} applies its
 * last entry ({@code remainders[1]}) as the updated active reagent before matching the next bottle
 * slot and skips vanilla's extra {@code shrink(1)}.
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

    static final int BOTTLE_SLOT_COUNT = 3;
    static final int INGREDIENT_SLOT = 3;
    private static final int GRID_SLOTS = 2;
    private static final int MODE_NONE = 0;
    private static final int MODE_DEFAULT_CONSUME = 1;
    private static final int MODE_CUSTOM_REMAINDER = 2;

    /** Result of evaluating one {@code marrow:custom_brewing} bottle and single active reagent item. */
    record BrewEval(ItemStack result, boolean hasReagentRemainder, ItemStack reagentRemainder) {
        static final BrewEval NO_MATCH = new BrewEval(ItemStack.EMPTY, false, ItemStack.EMPTY);
        boolean matched() { return result != null && !result.isEmpty(); }
    }

    /** One matched brewing slot outcome (custom or vanilla) applied by {@link #applyBrew}. */
    record SlotMatch(boolean custom, ItemStack result, boolean hasReagentRemainder, ItemStack reagentRemainder) {}

    private record CachedBrew(
        long recipeHash, int tick,
        long inH, int inC, int inM,
        long rgH, int rgM,
        BrewEval eval
    ) {}
    private static final ThreadLocal<CachedBrew> LAST_BREW = new ThreadLocal<>();
    private static volatile boolean hasAnyCustomBrewing;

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
        hasAnyCustomBrewing = true;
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
        BrewEval ev = evaluate(input);
        return ev != null && ev.matched();
    }

    @Override
    public ItemStack assemble(BrewingInput input) {
        if (input == null || !super.matches(input)) return ItemStack.EMPTY;
        BrewEval ev = evaluate(input);
        return (ev != null && ev.matched()) ? ev.result().copy() : ItemStack.EMPTY;
    }

    private BrewEval evaluate(BrewingInput input) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return null;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return null;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return null;
        }
        ItemStack inSt = input.input();
        ItemStack rgSt = input.reagent();
        if (inSt == null || inSt.isEmpty() || rgSt == null || rgSt.isEmpty()) return null;
        long inH = Mc264PortBeOps.itemHashOf(inSt.getItem());
        long rgH = Mc264PortBeOps.itemHashOf(rgSt.getItem());
        int inC = inSt.getCount();
        int inM = inSt.getComponentsPatch().isEmpty() ? ComponentInternBridge.META_ID_EMPTY : ad.internItemStackMeta(inSt);
        int rgM = rgSt.getComponentsPatch().isEmpty() ? ComponentInternBridge.META_ID_EMPTY : ad.internItemStackMeta(rgSt);
        if (inH == 0L || rgH == 0L || inM == ComponentInternBridge.META_ID_INVALID || rgM == ComponentInternBridge.META_ID_INVALID) {
            return null;
        }
        int tick = srv.getTickCount();
        CachedBrew prev = LAST_BREW.get();
        if (prev != null && prev.recipeHash == recipeHash && prev.tick == tick
            && prev.inH == inH && prev.inC == inC && prev.inM == inM
            && prev.rgH == rgH && prev.rgM == rgM) {
            return prev.eval;
        }
        // Always pass count=1 for the reagent: each brew cycle operates on one active reagent item,
        // keeping isBrewable and doBrew consistent and preventing stacked-reagent duplication when
        // a mod copies slots[1] into remainders[1].
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[] {
            new HostCallCodec.CraftStack(inH, inC, inM),
            new HostCallCodec.CraftStack(rgH, 1, rgM),
        };
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(
            recipeHash, GRID_SLOTS, 1, slots, HostCallCodec.CRAFT_KIND_BREWING, 0);
        BrewEval ev = decodeBrewEval(
            res,
            cs -> MarrowCustomRecipe.buildCraftStack(ad, cs, "BREW_EVAL_OUT_META"),
            cs -> MarrowCustomRecipe.buildCraftStack(ad, cs, "BREW_EVAL_REM_META"));
        if (ev == null) {
            return null;
        }
        LAST_BREW.set(new CachedBrew(recipeHash, tick, inH, inC, inM, rgH, rgM, ev));
        return ev;
    }

    /**
     * Decodes a {@code CRF1} {@link HostCallCodec#CRAFT_KIND_BREWING} reply into a {@link BrewEval}.
     * Uses the last entry ({@code remainders[1]}) of a 2-entry {@code remainders} slice as the
     * replacement for the single active reagent item. Returns {@code null} (fail closed, no match)
     * if a non-empty output or reagent remainder cannot be constructed, so a reagent is never
     * silently voided.
     */
    static BrewEval decodeBrewEval(
        HostCallCodec.CraftEvalResult res,
        Function<HostCallCodec.CraftStack, ItemStack> buildOut,
        Function<HostCallCodec.CraftStack, ItemStack> buildRem
    ) {
        if (res == null || !res.matched() || res.result() == null || res.result().isEmpty()) {
            return BrewEval.NO_MATCH;
        }
        ItemStack out = buildOut.apply(res.result());
        if (out == null || out.isEmpty()) {
            return null;
        }
        HostCallCodec.CraftStack[] rems = res.remainders();
        if (!res.hasRemainders() || rems == null || rems.length != GRID_SLOTS) {
            return new BrewEval(out, false, ItemStack.EMPTY);
        }
        HostCallCodec.CraftStack rgRem = rems[rems.length - 1];
        if (rgRem == null || rgRem.isEmpty()) {
            return new BrewEval(out, true, ItemStack.EMPTY);
        }
        ItemStack builtRem = buildRem.apply(rgRem);
        if (builtRem == null || builtRem.isEmpty()) {
            return null;
        }
        return new BrewEval(out, true, builtRem);
    }

    private static final class RecipeLookup implements Function<BrewingInput, SlotMatch> {
        private final ServerLevel level;
        private final RecipeManager recipes;
        private ResourceKey<Recipe<?>> lastKey;

        RecipeLookup(ServerLevel level, RecipeManager recipes) {
            this.level = level;
            this.recipes = recipes;
        }

        @Override
        public SlotMatch apply(BrewingInput bi) {
            Optional<RecipeHolder<BrewingRecipe>> opt =
                recipes.getRecipeFor(RecipeType.BREWING, bi, level, lastKey);
            if (opt.isEmpty()) return null;
            RecipeHolder<BrewingRecipe> holder = opt.get();
            lastKey = holder.id();
            BrewingRecipe recipe = holder.value();
            if (recipe instanceof MarrowCustomBrewingRecipe custom) {
                BrewEval ev = custom.evaluate(bi);
                if (ev == null || !ev.matched()) return null;
                ItemStack rem = ev.reagentRemainder().isEmpty() ? ItemStack.EMPTY : ev.reagentRemainder().copy();
                return new SlotMatch(true, ev.result().copy(), ev.hasReagentRemainder(), rem);
            }
            return new SlotMatch(false, recipe.assemble(bi), false, ItemStack.EMPTY);
        }
    }

    /**
     * HEAD veto hook on {@code BrewingStandBlockEntity.doBrew(ServerLevel, BlockPos, BrewingStandBlockEntity)}.
     *
     * <p>When a {@code marrow:custom_brewing} recipe matches and supplies a 2-entry
     * {@code remainders} slice, its last entry ({@code remainders[1]}) replaces the single active
     * reagent item before the next bottle slot is matched, preserving full {@code MCP1} components
     * and skipping vanilla's extra {@code shrink(1)}. Returns {@code false} when no custom brewing
     * recipe matched so vanilla {@code doBrew} executes untouched.
     */
    public static boolean onDoBrew(ServerLevel level, BlockPos pos, BrewingStandBlockEntity stand) {
        if (!hasAnyCustomBrewing || level == null || pos == null || stand == null
            || stand.getContainerSize() <= INGREDIENT_SLOT) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return false;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return false;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        RecipeManager recipes = level.recipeAccess();
        if (recipes == null) return false;
        boolean handled = applyBrew(
            stand,
            new RecipeLookup(level, recipes),
            drop -> Containers.dropItemStack(level, pos.getX(), pos.getY(), pos.getZ(), drop));
        if (handled) {
            level.levelEvent(LevelEvent.SOUND_BREWING_STAND_BREW, pos, 0);
        }
        return handled;
    }

    /**
     * Runs one brewing-stand cycle across bottle slots {@code 0..2} and reagent slot {@code 3}.
     *
     * <p>Splits one active reagent item from slot {@code 3} and holds any remaining
     * {@code count - 1} items in reserve. Returns {@code false} without mutating {@code stand}
     * when no custom brewing recipe matched.
     *
     * <p>The first matched bottle picks the cycle's reagent consumption mode: custom per-bottle
     * remainder (replacing the active reagent before matching the next bottle, stopping when
     * cleared to empty) or vanilla shared consumption ({@code shrink(1)} plus
     * {@code getCraftingRemainder()} once after the loop, used by vanilla recipes and custom
     * recipes with empty {@code remainders}). Later bottles in the opposite mode are left for a
     * subsequent brew cycle so a kept remainder neither funds a free vanilla brew nor gets shrunk
     * away by vanilla consumption.
     *
     * <p>For stacked reagents ({@code count > 1}), the final custom remainder merges back into the
     * {@code count - 1} reserve when item and components match (up to the slot max stack size);
     * otherwise it and any overflow are passed to {@code dropper}.
     */
    static boolean applyBrew(
        Container stand,
        Function<BrewingInput, SlotMatch> matcher,
        Consumer<ItemStack> dropper
    ) {
        if (stand == null || stand.getContainerSize() <= INGREDIENT_SLOT || matcher == null) {
            return false;
        }
        ItemStack originalReagent = stand.getItem(INGREDIENT_SLOT);
        if (originalReagent == null || originalReagent.isEmpty()) {
            return false;
        }
        ItemStack active = originalReagent.copyWithCount(1);
        ItemStack reserve = originalReagent.getCount() > 1
            ? originalReagent.copyWithCount(originalReagent.getCount() - 1)
            : ItemStack.EMPTY;

        ItemStack[] outputs = new ItemStack[BOTTLE_SLOT_COUNT];
        List<ItemStack> extraRemainders = null;
        int mode = MODE_NONE;
        boolean sawCustom = false;

        for (int i = 0; i < BOTTLE_SLOT_COUNT; i++) {
            if (active.isEmpty()) {
                break;
            }
            ItemStack bottle = stand.getItem(i);
            if (bottle == null || bottle.isEmpty()) {
                continue;
            }
            ItemStack probe = active.getCount() == 1 ? active : active.copyWithCount(1);
            SlotMatch match = matcher.apply(new BrewingInput(bottle, probe));
            if (match == null || match.result() == null) {
                continue;
            }
            if (match.custom() && match.result().isEmpty()) {
                continue;
            }
            if (match.hasReagentRemainder()) {
                if (mode == MODE_DEFAULT_CONSUME) {
                    // Defer to the next cycle, and still veto vanilla doBrew so it cannot brew
                    // this slot while discarding its custom remainder.
                    sawCustom = true;
                    continue;
                }
                mode = MODE_CUSTOM_REMAINDER;
                sawCustom = true;
                outputs[i] = match.result().copy();
                if (active.getCount() > 1) {
                    if (extraRemainders == null) {
                        extraRemainders = new ArrayList<>(2);
                    }
                    extraRemainders.add(active.copyWithCount(active.getCount() - 1));
                }
                ItemStack rem = match.reagentRemainder();
                active = (rem == null || rem.isEmpty()) ? ItemStack.EMPTY : rem.copy();
            } else {
                if (mode == MODE_CUSTOM_REMAINDER) {
                    // Defer to the next cycle so a kept remainder cannot fund a free brew.
                    continue;
                }
                mode = MODE_DEFAULT_CONSUME;
                if (match.custom()) {
                    sawCustom = true;
                }
                outputs[i] = match.result().copy();
            }
        }

        if (!sawCustom) {
            return false;
        }

        List<ItemStack> drops = null;
        ItemStack nextReagent;
        if (mode == MODE_CUSTOM_REMAINDER) {
            drops = new ArrayList<>(1);
            nextReagent = reserve.isEmpty() ? ItemStack.EMPTY : reserve;
            nextReagent = mergeOrCollectDrop(stand, nextReagent, active, drops);
            if (extraRemainders != null) {
                for (ItemStack extra : extraRemainders) {
                    nextReagent = mergeOrCollectDrop(stand, nextReagent, extra, drops);
                }
            }
        } else {
            ItemStackTemplate vanillaRem = originalReagent.getItem().getCraftingRemainder();
            ItemStack remaining = originalReagent.copy();
            remaining.shrink(1);
            if (vanillaRem != null) {
                ItemStack created = vanillaRem.create();
                if (remaining.isEmpty()) {
                    remaining = created;
                } else if (!created.isEmpty()) {
                    drops = new ArrayList<>(1);
                    drops.add(created);
                }
            }
            nextReagent = remaining.isEmpty() ? ItemStack.EMPTY : remaining;
        }

        for (int i = 0; i < BOTTLE_SLOT_COUNT; i++) {
            if (outputs[i] != null) {
                stand.setItem(i, outputs[i]);
            }
        }
        stand.setItem(INGREDIENT_SLOT, nextReagent);
        stand.setChanged();

        if (drops != null && dropper != null) {
            for (ItemStack drop : drops) {
                if (drop != null && !drop.isEmpty()) {
                    dropper.accept(drop);
                }
            }
        }
        return true;
    }

    private static ItemStack mergeOrCollectDrop(
        Container stand, ItemStack slotStack, ItemStack incoming, List<ItemStack> drops
    ) {
        if (incoming == null || incoming.isEmpty()) {
            return slotStack;
        }
        if (slotStack.isEmpty()) {
            int max = Math.max(1, stand.getMaxStackSize(incoming));
            if (incoming.getCount() <= max) {
                return incoming;
            }
            ItemStack kept = incoming.split(max);
            drops.add(incoming);
            return kept;
        }
        if (ItemStack.isSameItemSameComponents(slotStack, incoming)) {
            int max = Math.max(1, stand.getMaxStackSize(slotStack));
            int room = Math.max(0, max - slotStack.getCount());
            int move = Math.min(room, incoming.getCount());
            if (move > 0) {
                slotStack.grow(move);
                incoming.shrink(move);
            }
        }
        if (!incoming.isEmpty()) {
            drops.add(incoming);
        }
        return slotStack;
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
