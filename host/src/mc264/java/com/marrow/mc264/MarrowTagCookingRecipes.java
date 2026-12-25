package com.marrow.mc264;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.level.Level;

/**
 * Dedicated-server-safe {@code marrow:tag_smelting} and {@code marrow:tag_blasting} recipe
 * serializers. Each resolves the first non-air entry of {@code result_tag} at match/assemble/display
 * time and cleanly skips (no match, empty output, empty display) when the tag is empty.
 */
public final class MarrowTagCookingRecipes {
    public static final Identifier SMELTING_ID = Identifier.fromNamespaceAndPath("marrow", "tag_smelting");
    public static final Identifier BLASTING_ID = Identifier.fromNamespaceAndPath("marrow", "tag_blasting");

    private static final Codec<TagKey<Item>> TAG_CODEC = Codec.STRING.comapFlatMap(
        raw -> {
            String s = (raw != null && raw.startsWith("#")) ? raw.substring(1) : raw;
            Identifier id = s != null ? Identifier.tryParse(s) : null;
            if (id == null) {
                return DataResult.error(() -> "invalid result_tag identifier: " + raw);
            }
            return DataResult.success(TagKey.create(Registries.ITEM, id));
        },
        tk -> tk.location().toString()
    );

    @FunctionalInterface
    private interface Factory<T> {
        T create(
            Recipe.CommonInfo common,
            AbstractCookingRecipe.CookingBookInfo book,
            Ingredient ingredient,
            TagKey<Item> resultTag,
            int count,
            float experience,
            int cookingTime
        );
    }

    private interface TagCookingView {
        Recipe.CommonInfo common();
        AbstractCookingRecipe.CookingBookInfo book();
        Ingredient ingredient();
        TagKey<Item> resultTag();
        int count();
        float xp();
        int time();
    }

    public static final MapCodec<TagSmeltingRecipe> SMELTING_MAP_CODEC = mapCodec(TagSmeltingRecipe::new, 200);
    public static final StreamCodec<RegistryFriendlyByteBuf, TagSmeltingRecipe> SMELTING_STREAM_CODEC =
        streamCodec(TagSmeltingRecipe::new);
    public static final RecipeSerializer<TagSmeltingRecipe> SMELTING_SERIALIZER =
        new RecipeSerializer<>(SMELTING_MAP_CODEC, SMELTING_STREAM_CODEC);

    public static final MapCodec<TagBlastingRecipe> BLASTING_MAP_CODEC = mapCodec(TagBlastingRecipe::new, 100);
    public static final StreamCodec<RegistryFriendlyByteBuf, TagBlastingRecipe> BLASTING_STREAM_CODEC =
        streamCodec(TagBlastingRecipe::new);
    public static final RecipeSerializer<TagBlastingRecipe> BLASTING_SERIALIZER =
        new RecipeSerializer<>(BLASTING_MAP_CODEC, BLASTING_STREAM_CODEC);

    private MarrowTagCookingRecipes() {}

    /** Registers {@code marrow:tag_smelting} and {@code marrow:tag_blasting} once before registry freeze. */
    public static void registerSerializers() {
        if (!BuiltInRegistries.RECIPE_SERIALIZER.containsKey(SMELTING_ID)) {
            Registry.register(
                BuiltInRegistries.RECIPE_SERIALIZER,
                ResourceKey.create(Registries.RECIPE_SERIALIZER, SMELTING_ID),
                SMELTING_SERIALIZER);
        }
        if (!BuiltInRegistries.RECIPE_SERIALIZER.containsKey(BLASTING_ID)) {
            Registry.register(
                BuiltInRegistries.RECIPE_SERIALIZER,
                ResourceKey.create(Registries.RECIPE_SERIALIZER, BLASTING_ID),
                BLASTING_SERIALIZER);
        }
    }

    static Item resolveFirstItem(TagKey<Item> tag) {
        if (tag == null) return null;
        Optional<HolderSet.Named<Item>> opt = BuiltInRegistries.ITEM.get(tag);
        if (opt.isEmpty()) return null;
        HolderSet.Named<Item> set = opt.get();
        int n = set.size();
        for (int i = 0; i < n; i++) {
            Item it = set.get(i).value();
            if (it != null && it != Items.AIR) {
                return it;
            }
        }
        return null;
    }

    private static List<RecipeDisplay> buildDisplay(
        Ingredient input, TagKey<Item> resultTag, int count, Item station, int time, float xp
    ) {
        Item out = resolveFirstItem(resultTag);
        if (out == null) return List.of();
        return List.of(new FurnaceRecipeDisplay(
            input.display(),
            SlotDisplay.AnyFuel.INSTANCE,
            new SlotDisplay.ItemStackSlotDisplay(new ItemStackTemplate(out, count)),
            new SlotDisplay.ItemSlotDisplay(station),
            time,
            xp
        ));
    }

    private static <T extends TagCookingView> MapCodec<T> mapCodec(Factory<T> factory, int defaultTime) {
        return RecordCodecBuilder.mapCodec(inst -> inst.group(
            Codec.BOOL.optionalFieldOf("show_notification", Boolean.TRUE).forGetter(r -> r.common().showNotification()),
            CookingBookCategory.CODEC.optionalFieldOf("category", CookingBookCategory.MISC).forGetter(r -> r.book().category()),
            Codec.STRING.optionalFieldOf("group", "").forGetter(r -> r.book().group()),
            Ingredient.CODEC.fieldOf("ingredient").forGetter(TagCookingView::ingredient),
            TAG_CODEC.fieldOf("result_tag").forGetter(TagCookingView::resultTag),
            Codec.intRange(1, 99).optionalFieldOf("count", 1).forGetter(TagCookingView::count),
            Codec.FLOAT.optionalFieldOf("experience", 0.0f).forGetter(TagCookingView::xp),
            Codec.intRange(1, 72000).optionalFieldOf("cookingtime", defaultTime).forGetter(TagCookingView::time)
        ).apply(inst, (show, cat, grp, ing, tag, cnt, xp, time) -> factory.create(
            new Recipe.CommonInfo(show),
            new AbstractCookingRecipe.CookingBookInfo(cat, grp),
            ing, tag, cnt, Float.isFinite(xp) && xp >= 0.0f ? xp : 0.0f, time)));
    }

    private static <T extends TagCookingView> StreamCodec<RegistryFriendlyByteBuf, T> streamCodec(Factory<T> factory) {
        return StreamCodec.of(
            (buf, r) -> {
                Recipe.CommonInfo.STREAM_CODEC.encode(buf, r.common());
                AbstractCookingRecipe.CookingBookInfo.STREAM_CODEC.encode(buf, r.book());
                Ingredient.CONTENTS_STREAM_CODEC.encode(buf, r.ingredient());
                buf.writeUtf(r.resultTag().location().toString());
                buf.writeVarInt(r.count());
                buf.writeFloat(r.xp());
                buf.writeVarInt(r.time());
            },
            buf -> {
                Recipe.CommonInfo common = Recipe.CommonInfo.STREAM_CODEC.decode(buf);
                AbstractCookingRecipe.CookingBookInfo book = AbstractCookingRecipe.CookingBookInfo.STREAM_CODEC.decode(buf);
                Ingredient ing = Ingredient.CONTENTS_STREAM_CODEC.decode(buf);
                TagKey<Item> tag = TagKey.create(Registries.ITEM, Identifier.parse(buf.readUtf()));
                int cnt = Math.clamp(buf.readVarInt(), 1, 99);
                float xp = buf.readFloat();
                int time = Math.max(1, buf.readVarInt());
                return factory.create(common, book, ing, tag, cnt, xp, time);
            }
        );
    }

    /** {@link SmeltingRecipe} resolving its output from {@code result_tag}. */
    public static final class TagSmeltingRecipe extends SmeltingRecipe implements TagCookingView {
        private final TagKey<Item> resultTag;
        private final int count;

        public TagSmeltingRecipe(
            Recipe.CommonInfo common, CookingBookInfo book, Ingredient ingredient,
            TagKey<Item> resultTag, int count, float experience, int cookingTime
        ) {
            super(common, book, ingredient, new ItemStackTemplate(Items.BARRIER), experience, cookingTime);
            this.resultTag = resultTag;
            this.count = Math.clamp(count, 1, 99);
        }

        @Override public Recipe.CommonInfo common() { return this.commonInfo; }
        @Override public CookingBookInfo book() { return this.bookInfo; }
        @Override public Ingredient ingredient() { return input(); }
        @Override public TagKey<Item> resultTag() { return resultTag; }
        @Override public int count() { return count; }
        @Override public float xp() { return experience(); }
        @Override public int time() { return cookingTime(); }

        @Override
        @SuppressWarnings("unchecked")
        public RecipeSerializer<SmeltingRecipe> getSerializer() {
            return (RecipeSerializer<SmeltingRecipe>) (RecipeSerializer<?>) SMELTING_SERIALIZER;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return resolveFirstItem(resultTag) != null && super.matches(input, level);
        }

        @Override
        public ItemStack assemble(SingleRecipeInput input) {
            Item out = resolveFirstItem(resultTag);
            return out != null ? new ItemStack(out, count) : ItemStack.EMPTY;
        }

        @Override
        protected ItemStackTemplate result() {
            Item out = resolveFirstItem(resultTag);
            return out != null ? new ItemStackTemplate(out, count) : super.result();
        }

        @Override
        public List<RecipeDisplay> display() {
            return buildDisplay(input(), resultTag, count, furnaceIcon(), cookingTime(), experience());
        }
    }

    /** {@link BlastingRecipe} resolving its output from {@code result_tag}. */
    public static final class TagBlastingRecipe extends BlastingRecipe implements TagCookingView {
        private final TagKey<Item> resultTag;
        private final int count;

        public TagBlastingRecipe(
            Recipe.CommonInfo common, CookingBookInfo book, Ingredient ingredient,
            TagKey<Item> resultTag, int count, float experience, int cookingTime
        ) {
            super(common, book, ingredient, new ItemStackTemplate(Items.BARRIER), experience, cookingTime);
            this.resultTag = resultTag;
            this.count = Math.clamp(count, 1, 99);
        }

        @Override public Recipe.CommonInfo common() { return this.commonInfo; }
        @Override public CookingBookInfo book() { return this.bookInfo; }
        @Override public Ingredient ingredient() { return input(); }
        @Override public TagKey<Item> resultTag() { return resultTag; }
        @Override public int count() { return count; }
        @Override public float xp() { return experience(); }
        @Override public int time() { return cookingTime(); }

        @Override
        @SuppressWarnings("unchecked")
        public RecipeSerializer<BlastingRecipe> getSerializer() {
            return (RecipeSerializer<BlastingRecipe>) (RecipeSerializer<?>) BLASTING_SERIALIZER;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return resolveFirstItem(resultTag) != null && super.matches(input, level);
        }

        @Override
        public ItemStack assemble(SingleRecipeInput input) {
            Item out = resolveFirstItem(resultTag);
            return out != null ? new ItemStack(out, count) : ItemStack.EMPTY;
        }

        @Override
        protected ItemStackTemplate result() {
            Item out = resolveFirstItem(resultTag);
            return out != null ? new ItemStackTemplate(out, count) : super.result();
        }

        @Override
        public List<RecipeDisplay> display() {
            return buildDisplay(input(), resultTag, count, furnaceIcon(), cookingTime(), experience());
        }
    }
}