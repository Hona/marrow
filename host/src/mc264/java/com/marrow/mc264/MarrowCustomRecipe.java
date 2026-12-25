package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.MapCodec;
import java.util.Arrays;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Reusable server-safe {@link CustomRecipe} backing {@code {"type":"marrow:custom_crafting","id":"<ns>:<path>"}}.
 *
 * <p>Evaluates via {@link HostCoreRuntime#invokeCraftEval} ({@code .CraftEval}, {@code CRF1} v1) on the
 * server thread with a single-entry same-tick cache so {@code matches -> assemble -> getRemainingItems}
 * dispatches into Blood once. Fails closed to {@code false} / {@link ItemStack#EMPTY} /
 * {@link CraftingRecipe#defaultCraftingReminder} on unmatched, invalid, client-side, or re-entrant calls.
 */
public final class MarrowCustomRecipe extends CustomRecipe {
    public static final Identifier SERIALIZER_ID = Identifier.fromNamespaceAndPath("marrow", "custom_crafting");

    public static final MapCodec<MarrowCustomRecipe> MAP_CODEC =
        Identifier.CODEC.fieldOf("id").xmap(MarrowCustomRecipe::new, MarrowCustomRecipe::recipeId);

    public static final StreamCodec<RegistryFriendlyByteBuf, MarrowCustomRecipe> STREAM_CODEC =
        StreamCodec.of(
            (buf, rec) -> Identifier.STREAM_CODEC.encode(buf, rec.recipeId),
            buf -> new MarrowCustomRecipe(Identifier.STREAM_CODEC.decode(buf))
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

    public MarrowCustomRecipe(Identifier recipeId) {
        super();
        this.recipeId = recipeId;
        this.recipeHash = Xxh64.hash(recipeId.toString());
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
