package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostCoreRuntime.ExportedRecipe;
import com.marrow.hostcore.HostCoreRuntime.VcatEntry;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Exports Minecraft {@code 26.4.1}'s live item/fluid registry ({@code VCAT} v1) and
 * {@code RecipeManager} ({@code MRC2} v2) into {@link HostCoreRuntime} using only public
 * {@code 26.4.1} APIs (zero reflection).
 */
final class Mc264VanillaCatalog {
    private static final int MAX_ATOMS_PER_SLOT = 256;
    private static final long[] EMPTY_LONGS = new long[0];

    private static final long TYPE_SHAPED = Xxh64.hash("minecraft:crafting_shaped");
    private static final long TYPE_SHAPELESS = Xxh64.hash("minecraft:crafting_shapeless");
    private static final long TYPE_SMELTING = Xxh64.hash("minecraft:smelting");
    private static final long TYPE_BLASTING = Xxh64.hash("minecraft:blasting");
    private static final long TYPE_SMOKING = Xxh64.hash("minecraft:smoking");
    private static final long TYPE_CAMPFIRE = Xxh64.hash("minecraft:campfire_cooking");
    private static final long TYPE_STONECUTTING = Xxh64.hash("minecraft:stonecutting");
    private static final long TYPE_SMITHING_TRANSFORM = Xxh64.hash("minecraft:smithing_transform");

    private static final String[] FIREWORK_STAR_VARIANTS = {
        "small_ball", "large_ball", "star", "creeper", "burst", "flicker", "trail", "fade"
    };
    private static volatile Map<Long, ItemStack> subtypeIcons;
    private static volatile boolean subtypeIconsHaveEnchants;

    /**
     * Immutable snapshot mapping each {@link Item} to its first non-search {@link CreativeModeTab}
     * identifier string, paired with a strictly monotonic sequence number for publish ordering.
     */
    record TabSnapshot(long seq, Map<Item, String> tabByItem) {
        static final TabSnapshot EMPTY = new TabSnapshot(0L, Map.of());
    }

    /** Encoded {@code VCAT} v1 payload paired with the {@link TabSnapshot} used to populate tabs. */
    record VcatBuild(byte[] bytes, TabSnapshot snapshot) {}

    private static final Object TAB_SNAPSHOT_LOCK = new Object();
    private static long tabSnapshotSeq;
    private static long tabSnapshotClearGen;
    private static volatile TabSnapshot creativeTabSnapshot = TabSnapshot.EMPTY;

    private Mc264VanillaCatalog() {}

    /**
     * Resolves canonical synthetic subtype icon hashes used by JEI (potions, splash/lingering
     * potions, tipped arrows, enchanted books, suspicious stews, colored shields, and fireworks)
     * into real component-bearing {@link ItemStack}s for {@link RenderpearlItemIconBaker}.
     */
    static ItemStack resolveSubtypeIcon(long keyBits, Level level) {
        Map<Long, ItemStack> map = subtypeIcons;
        boolean needEnchants = !subtypeIconsHaveEnchants && level != null;
        if (map == null || needEnchants) {
            try {
                HashMap<Long, ItemStack> built = new HashMap<>(1024);
                BuiltInRegistries.POTION.listElements().forEach(ref -> {
                    if (!ref.isBound()) return;
                    String path = ref.key().identifier().getPath();
                    built.put(Xxh64.hash("minecraft:potion/" + path), PotionContents.createItemStack(Items.POTION, ref));
                    built.put(Xxh64.hash("minecraft:splash_potion/" + path), PotionContents.createItemStack(Items.SPLASH_POTION, ref));
                    built.put(Xxh64.hash("minecraft:lingering_potion/" + path), PotionContents.createItemStack(Items.LINGERING_POTION, ref));
                    built.put(Xxh64.hash("minecraft:tipped_arrow/" + path), PotionContents.createItemStack(Items.TIPPED_ARROW, ref));
                });
                BuiltInRegistries.MOB_EFFECT.listElements().forEach(ref -> {
                    String path = ref.key().identifier().getPath();
                    built.put(Xxh64.hash("minecraft:suspicious_stew/" + path), new ItemStack(Items.SUSPICIOUS_STEW));
                });
                for (DyeColor dye : DyeColor.values()) {
                    ItemStack shield = new ItemStack(Items.SHIELD);
                    shield.set(DataComponents.BASE_COLOR, dye);
                    built.put(Xxh64.hash("minecraft:shield/" + dye.getName()), shield);
                    built.put(Xxh64.hash("minecraft:firework_star/" + dye.getName()), new ItemStack(Items.FIREWORK_STAR));
                }
                for (int flight = 1; flight <= 3; flight++) {
                    built.put(Xxh64.hash("minecraft:firework_rocket/flight_" + flight), new ItemStack(Items.FIREWORK_ROCKET));
                    built.put(Xxh64.hash("minecraft:firework_rocket/flight_" + flight + "_star"), new ItemStack(Items.FIREWORK_ROCKET));
                }
                for (String v : FIREWORK_STAR_VARIANTS) {
                    built.put(Xxh64.hash("minecraft:firework_star/" + v), new ItemStack(Items.FIREWORK_STAR));
                }
                boolean hasEnch = false;
                if (level != null) {
                    var enchReg = level.registryAccess().lookup(Registries.ENCHANTMENT).orElse(null);
                    if (enchReg != null) {
                        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
                        for (Identifier eid : enchReg.keySet()) {
                            String p = eid.getPath();
                            for (int lvl = 1; lvl <= 10; lvl++) {
                                built.put(Xxh64.hash("minecraft:enchanted_book/" + p + "/" + lvl), book);
                            }
                        }
                        hasEnch = true;
                    }
                }
                subtypeIcons = built;
                subtypeIconsHaveEnchants = hasEnch;
                map = built;
            } catch (RuntimeException ex) {
                return ItemStack.EMPTY;
            }
        }
        ItemStack hit = map.get(keyBits);
        return hit != null ? hit.copy() : ItemStack.EMPTY;
    }

    /**
     * Returns the latest immutable creative-tab snapshot without touching {@link CreativeModeTab}
     * or {@code CreativeModeTabs}. Safe to call from any thread.
     */
    static TabSnapshot currentCreativeTabSnapshot() {
        return creativeTabSnapshot;
    }

    /**
     * Clears the published creative-tab snapshot and advances the sequence number so any
     * in-flight capture started before this clear cannot resurrect stale tab entries.
     */
    static TabSnapshot clearCreativeTabSnapshot() {
        synchronized (TAB_SNAPSHOT_LOCK) {
            tabSnapshotClearGen++;
            TabSnapshot cleared = new TabSnapshot(++tabSnapshotSeq, Map.of());
            creativeTabSnapshot = cleared;
            return cleared;
        }
    }

    /**
     * Captures and publishes an immutable {@link TabSnapshot} from live
     * {@link CreativeModeTab#getDisplayItems()} sets.
     *
     * <p>Caller MUST be on the thread that owns {@code CreativeModeTabs} (the {@code Render thread}
     * on a client or integrated server, or the {@code Server thread} on a dedicated server):
     * vanilla stores {@code displayItems} in a non-volatile, unsynchronized fastutil
     * {@code ObjectLinkedOpenCustomHashSet} that {@code buildContents} replaces and
     * {@link Mc264Adapter#onBuildCreativeTabContents} mutates in place.
     */
    static TabSnapshot captureCreativeTabSnapshot() {
        final long startGen;
        final long startSeq;
        synchronized (TAB_SNAPSHOT_LOCK) {
            startGen = tabSnapshotClearGen;
            startSeq = tabSnapshotSeq;
        }
        IdentityHashMap<Item, String> tabByItem = new IdentityHashMap<>();
        BuiltInRegistries.CREATIVE_MODE_TAB.listElements().forEach(ref -> {
            if (!ref.isBound()) return;
            CreativeModeTab tab = ref.value();
            Identifier tid = ref.key().identifier();
            if (tab == null || tid == null || "search".equals(tid.getPath())) return;
            Collection<ItemStack> shown = tab.getDisplayItems();
            if (shown == null || shown.isEmpty()) return;
            String tabStr = tid.toString();
            for (ItemStack st : shown) {
                if (st != null && !st.isEmpty()) {
                    tabByItem.putIfAbsent(st.getItem(), tabStr);
                }
            }
        });
        Map<Item, String> immutable = tabByItem.isEmpty()
            ? Map.of()
            : Collections.unmodifiableMap(tabByItem);
        synchronized (TAB_SNAPSHOT_LOCK) {
            if (tabSnapshotClearGen != startGen) {
                return new TabSnapshot(startSeq, immutable);
            }
            TabSnapshot snap = new TabSnapshot(++tabSnapshotSeq, immutable);
            creativeTabSnapshot = snap;
            return snap;
        }
    }

    /**
     * Captures live creative-tab membership on the {@code CreativeModeTabs}-owning thread and
     * encodes a {@code VCAT} v1 snapshot paired with the captured {@link TabSnapshot}.
     */
    static VcatBuild buildVcatWithSnapshot() {
        TabSnapshot snap = captureCreativeTabSnapshot();
        byte[] bytes = buildVcat(snap.tabByItem());
        return bytes != null ? new VcatBuild(bytes, snap) : null;
    }

    /**
     * Builds a {@code VCAT} v1 snapshot from the latest immutable {@link TabSnapshot} without
     * reading {@link CreativeModeTab#getDisplayItems()} or touching {@code CreativeModeTabs}.
     * Safe to call from the integrated {@code Server thread} while {@code Render thread} rebuilds
     * creative tabs.
     */
    static VcatBuild buildVcatFromSnapshot() {
        TabSnapshot snap = creativeTabSnapshot;
        byte[] bytes = buildVcat(snap.tabByItem());
        return bytes != null ? new VcatBuild(bytes, snap) : null;
    }

    /**
     * Builds a {@code VCAT} v1 snapshot for a {@code MinecraftServer} tick. Only a dedicated
     * server running on its own {@code Server thread} may scan live {@link CreativeModeTab}
     * display sets; an integrated server reads the immutable snapshot published by
     * {@code Render thread}.
     */
    static VcatBuild buildServerVcat(boolean dedicatedServer) {
        return dedicatedServer ? buildVcatWithSnapshot() : buildVcatFromSnapshot();
    }

    /**
     * Builds a {@code VCAT} v1 snapshot covering all registered items (excluding air) and source
     * fluids. Caller MUST be on the {@code CreativeModeTabs}-owning thread.
     */
    static byte[] buildVcat() {
        VcatBuild built = buildVcatWithSnapshot();
        return built != null ? built.bytes() : null;
    }

    /**
     * Encodes a {@code VCAT} v1 snapshot covering all registered items (excluding air) and source
     * fluids using only the supplied {@code tabByItem} mapping (never reads live
     * {@link CreativeModeTab} collections).
     */
    static byte[] buildVcat(Map<Item, String> tabByItem) {
        Map<Item, String> tabs = tabByItem != null ? tabByItem : Map.of();
        List<VcatEntry> entries = new ArrayList<>(BuiltInRegistries.ITEM.size() + 16);
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == null || item == Items.AIR) continue;
            Identifier id = BuiltInRegistries.ITEM.getKey(item);
            if (id == null) continue;
            String name = "";
            int maxStack = 64;
            int maxDamage = 0;
            try {
                ItemStack stack = new ItemStack(item);
                maxStack = stack.getMaxStackSize();
                maxDamage = stack.getMaxDamage();
                name = stack.getHoverName().getString();
            } catch (RuntimeException ex) {
                // Retry on a later tick if 26.4.1 data components are not bound yet.
                if ("Components not bound yet".equals(ex.getMessage())) {
                    return null;
                }
                name = "";
            }
            String tab = tabs.getOrDefault(item, "");
            entries.add(new VcatEntry(
                HostCoreRuntime.VCAT_KIND_ITEM,
                maxStack,
                maxDamage,
                id.toString(),
                name,
                tab
            ));
        }
        for (Fluid fluid : BuiltInRegistries.FLUID) {
            if (fluid == null || fluid == Fluids.EMPTY) continue;
            FluidState fs = fluid.defaultFluidState();
            if (fs == null || !fs.isSource()) continue;
            Identifier id = BuiltInRegistries.FLUID.getKey(fluid);
            if (id == null) continue;
            String name = "";
            try {
                name = fs.createLegacyBlock().getBlock().getName().getString();
            } catch (RuntimeException ignored) {
                name = "";
            }
            entries.add(new VcatEntry(HostCoreRuntime.VCAT_KIND_FLUID, 1, 0, id.toString(), name, ""));
        }
        return HostCoreRuntime.encodeVcatV1(entries);
    }

    /** Builds a compact {@code MRC2} v2 graph from {@code srv}'s live {@code RecipeManager}. */
    static byte[] buildMrc2(MinecraftServer srv, int mcCode) {
        if (srv == null || srv.getRecipeManager() == null) return null;
        ServerLevel overworld = srv.overworld();
        if (overworld == null) return null;
        Collection<RecipeHolder<?>> all = srv.getRecipeManager().getRecipes();
        if (all == null || all.isEmpty()) return null;

        ContextMap ctx = SlotDisplayContext.fromLevel(overworld);
        FeatureFlagSet features = overworld.enabledFeatures();
        List<ExportedRecipe> out = new ArrayList<>(all.size());
        for (RecipeHolder<?> holder : all) {
            if (holder == null || holder.id() == null || holder.value() == null) continue;
            Identifier rid = holder.id().identifier();
            if (rid == null) continue;
            Recipe<?> rec = holder.value();
            List<RecipeDisplay> displays;
            try {
                displays = rec.display();
            } catch (RuntimeException ignored) {
                continue;
            }
            if (displays == null || displays.isEmpty()) continue;
            RecipeDisplay disp = displays.getFirst();
            if (disp == null || !disp.isEnabled(features)) continue;

            ExportedRecipe exp = convertDisplay(Xxh64.hash(rid.toString()), rec, disp, ctx);
            if (exp != null) {
                out.add(exp);
            }
        }
        if (out.isEmpty()) return null;
        return HostCoreRuntime.encodeCompactMrcp2(mcCode, out);
    }

    private static ExportedRecipe convertDisplay(long ridHash, Recipe<?> rec, RecipeDisplay disp, ContextMap ctx) {
        ItemStack result;
        try {
            result = disp.result().resolveForFirstStack(ctx);
        } catch (RuntimeException ignored) {
            return null;
        }
        if (result == null || result.isEmpty()) return null;
        Identifier outId = BuiltInRegistries.ITEM.getKey(result.getItem());
        if (outId == null) return null;
        long outHash = Xxh64.hash(outId.toString());
        int outCount = Math.max(1, result.getCount());

        if (disp instanceof ShapedCraftingRecipeDisplay d) {
            int w = d.width(), h = d.height();
            List<SlotDisplay> ings = d.ingredients();
            if (w < 1 || w > 3 || h < 1 || h > 3 || ings.size() < w * h) return null;
            int cells = w * h;
            long[][] slots = new long[cells][];
            int[] pat = new int[cells];
            boolean any = false;
            for (int i = 0; i < cells; i++) {
                long[] atoms = resolveAtoms(ings.get(i), ctx);
                slots[i] = atoms;
                if (atoms.length > 0) {
                    pat[i] = i;
                    any = true;
                } else {
                    pat[i] = -1;
                }
            }
            if (!any) return null;
            return new ExportedRecipe(ridHash, TYPE_SHAPED, 0, w, h, 0, 0f, slots, pat, outHash, outCount);
        }
        if (disp instanceof ShapelessCraftingRecipeDisplay d) {
            List<SlotDisplay> ings = d.ingredients();
            if (ings.isEmpty() || ings.size() > 9) return null;
            long[][] slots = new long[ings.size()][];
            for (int i = 0; i < ings.size(); i++) {
                long[] atoms = resolveAtoms(ings.get(i), ctx);
                if (atoms.length == 0) return null;
                slots[i] = atoms;
            }
            return new ExportedRecipe(ridHash, TYPE_SHAPELESS, 1, 0, 0, 0, 0f, slots, null, outHash, outCount);
        }
        if (disp instanceof FurnaceRecipeDisplay d) {
            RecipeType<?> rt = rec.getType();
            int kind;
            long typeHash;
            if (rt == RecipeType.SMELTING) { kind = 2; typeHash = TYPE_SMELTING; }
            else if (rt == RecipeType.BLASTING) { kind = 3; typeHash = TYPE_BLASTING; }
            else if (rt == RecipeType.SMOKING) { kind = 4; typeHash = TYPE_SMOKING; }
            else if (rt == RecipeType.CAMPFIRE_COOKING) { kind = 5; typeHash = TYPE_CAMPFIRE; }
            else { return null; }
            long[] in = resolveAtoms(d.ingredient(), ctx);
            if (in.length == 0) return null;
            return new ExportedRecipe(ridHash, typeHash, kind, 0, 0, Math.max(0, d.duration()), Math.max(0f, d.experience()), new long[][] { in }, null, outHash, outCount);
        }
        if (disp instanceof StonecutterRecipeDisplay d) {
            long[] in = resolveAtoms(d.input(), ctx);
            if (in.length == 0) return null;
            return new ExportedRecipe(ridHash, TYPE_STONECUTTING, 6, 0, 0, 0, 0f, new long[][] { in }, null, outHash, outCount);
        }
        if (disp instanceof SmithingRecipeDisplay d
            && (rec instanceof SmithingTransformRecipe || rec instanceof MarrowCustomSmithingRecipe)) {
            long[] tpl = resolveAtoms(d.template(), ctx);
            long[] base = resolveAtoms(d.base(), ctx);
            long[] add = resolveAtoms(d.addition(), ctx);
            if (base.length == 0) return null;
            return new ExportedRecipe(ridHash, TYPE_SMITHING_TRANSFORM, 7, 0, 0, 0, 0f, new long[][] { tpl, base, add }, null, outHash, outCount);
        }
        return null;
    }

    private static long[] resolveAtoms(SlotDisplay sd, ContextMap ctx) {
        if (sd == null) return EMPTY_LONGS;
        List<ItemStack> stacks;
        try {
            stacks = sd.resolveForStacks(ctx);
        } catch (RuntimeException ignored) {
            return EMPTY_LONGS;
        }
        if (stacks == null || stacks.isEmpty()) return EMPTY_LONGS;
        LinkedHashSet<Long> set = new LinkedHashSet<>(Math.min(stacks.size() * 2, MAX_ATOMS_PER_SLOT * 2));
        for (ItemStack st : stacks) {
            if (st == null || st.isEmpty()) continue;
            Identifier id = BuiltInRegistries.ITEM.getKey(st.getItem());
            if (id == null) continue;
            long h = Xxh64.hash(id.toString());
            if (h != 0L) {
                set.add(h);
                if (set.size() >= MAX_ATOMS_PER_SLOT) break;
            }
        }
        if (set.isEmpty()) return EMPTY_LONGS;
        long[] out = new long[set.size()];
        int i = 0;
        for (Long v : set) out[i++] = v;
        return out;
    }
}
