package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.util.context.ContextKeySet;
import net.minecraft.util.random.Weighted;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Compostable;
import net.minecraft.world.item.component.CookingFuel;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.enchantment.Repairable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.providers.number.DispatcherProvider;
import net.minecraft.world.level.storage.loot.providers.number.floats.ContextFloatProvider;
import net.minecraft.world.level.storage.loot.providers.number.floats.ResolvableFloat;
import net.minecraft.world.level.storage.loot.providers.number.ints.BinomialDistributionGenerator;
import net.minecraft.world.level.storage.loot.providers.number.ints.ConditionalValue;
import net.minecraft.world.level.storage.loot.providers.number.ints.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProvider;
import net.minecraft.world.level.storage.loot.providers.number.ints.NumberDispatcher;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;
import net.minecraft.world.level.storage.loot.providers.number.ints.UniformGenerator;
import net.minecraft.world.level.storage.loot.providers.number.ints.WeightedListValue;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe handlers for {@link HostCallCodec} ops {@code 145..150}:
 * {@code item_fuel_info}, {@code enchantment_check}, {@code item_craft_props},
 * {@code match_stonecutting}, {@code random_tick_block}, and {@code apply_bonemeal_ex}.
 */
public final class Mc264CropQueryOps {
    private static final int MAX_PROVIDER_DEPTH = 16;
    private static final int COMPOST_SAMPLE_COUNT = 64;
    private static final long COMPOST_SAMPLE_SEED = 0x4D41_5252_4F57_4350L;

    private static final byte OP_RANDOM_TICK = 1;
    private static final byte OP_BONEMEAL = 2;

    private record DeferredCropOp(byte kind, int dim, int x, int y, int z, Block expected, boolean forceSuccess) {}
    private record EnchIndex(Registry<Enchantment> reg, HashMap<Long, Holder.Reference<Enchantment>> byHash) {}
    private record StoneMatch(String id, StonecutterRecipe recipe) {}

    /** Lazy holder so {@code <clinit>} never triggers Minecraft static initializers in unit tests. */
    private static final class KeySets {
        static final ContextKeySet BLOCK_QUERY = new ContextKeySet.Builder()
            .optional(LootContextParams.BLOCK_STATE)
            .optional(LootContextParams.ORIGIN)
            .build();
    }

    private static volatile EnchIndex enchIndex;

    // Server-thread-only per-tick random-tick budget and deferred MarrowBlock queue.
    private static final ArrayDeque<DeferredCropOp> DEFERRED = new ArrayDeque<>();
    private static final HashMap<Integer, Integer> RANDOM_TICKS_BY_SLOT = new HashMap<>();
    private static int randomTicksThisTick;
    private static boolean inRandomTick;

    private Mc264CropQueryOps() {}

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_ITEM_FUEL_INFO -> hcItemFuelInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENCHANTMENT_CHECK -> hcEnchantmentCheck(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ITEM_CRAFT_PROPS -> hcItemCraftProps(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_MATCH_STONECUTTING -> hcMatchStonecutting(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_RANDOM_TICK_BLOCK -> hcRandomTickBlock(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_APPLY_BONEMEAL_EX -> hcApplyBonemealEx(ad, in, inLen, out, outCap);
            default -> Mc264WorldTelemetry.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    /** Clears per-tick budgets, deferred crop ops, and cached enchantment registry lookups. */
    static void reset() {
        synchronized (DEFERRED) {
            DEFERRED.clear();
            RANDOM_TICKS_BY_SLOT.clear();
            randomTicksThisTick = 0;
        }
        inRandomTick = false;
        enchIndex = null;
    }

    /**
     * Drains queued {@code MarrowBlockRef} {@code random_tick_block} and {@code apply_bonemeal_ex}
     * calls on the server thread outside {@code nativeDispatchDepth}, then resets per-tick budgets.
     */
    static void drainDeferred(Mc264Adapter ad, MinecraftServer srv) {
        if (ad == null || srv == null || !srv.isSameThread()) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt != null && rt.isInNativeDispatch()) return;
        DeferredCropOp[] batch;
        synchronized (DEFERRED) {
            if (DEFERRED.isEmpty()) {
                randomTicksThisTick = 0;
                RANDOM_TICKS_BY_SLOT.clear();
                return;
            }
            batch = DEFERRED.toArray(new DeferredCropOp[0]);
            DEFERRED.clear();
            randomTicksThisTick = 0;
            RANDOM_TICKS_BY_SLOT.clear();
        }
        for (DeferredCropOp op : batch) {
            ServerLevel sl = Mc264PortBeOps.serverLevelOnThread(ad, op.dim());
            if (sl == null) continue;
            BlockPos pos = new BlockPos(op.x(), op.y(), op.z());
            if (!sl.isInWorldBounds(pos) || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            BlockState state = sl.getBlockState(pos);
            if (state.getBlock() != op.expected()) continue;
            try {
                if (op.kind() == OP_RANDOM_TICK) {
                    if (state.isRandomlyTicking()) {
                        state.randomTick(sl, pos, sl.getRandom());
                    }
                } else if (op.kind() == OP_BONEMEAL && state.getBlock() instanceof BonemealableBlock bm) {
                    if (bm.isValidBonemealTarget(sl, pos, state, BonemealSource.INTERACTION)
                        && (op.forceSuccess() || bm.isBonemealSuccess(sl, sl.getRandom(), pos, state, BonemealSource.INTERACTION))) {
                        bm.performBonemeal(sl, sl.getRandom(), pos, state, BonemealSource.INTERACTION);
                    }
                }
            } catch (RuntimeException ex) {
                if (rt != null) {
                    rt.diagnostics().warn(
                        "CROP_OP_DEFERRED_FAIL",
                        "Deferred crop op failed at " + pos + ": " + ex.getClass().getSimpleName());
                }
            }
        }
        if (rt != null) {
            rt.drainServerCommands();
        }
    }

    private static boolean enqueueDeferred(DeferredCropOp op) {
        synchronized (DEFERRED) {
            if (DEFERRED.size() >= HostCallCodec.DEFERRED_CROP_OP_MAX) {
                return false;
            }
            DEFERRED.addLast(op);
            return true;
        }
    }

    private static boolean tryConsumeRandomTickBudget(int slot) {
        synchronized (DEFERRED) {
            if (randomTicksThisTick >= HostCallCodec.RANDOM_TICK_MAX_PER_TICK) {
                return false;
            }
            Integer key = Integer.valueOf(slot);
            int cur = RANDOM_TICKS_BY_SLOT.getOrDefault(key, Integer.valueOf(0)).intValue();
            if (cur >= HostCallCodec.RANDOM_TICK_MAX_PER_SLOT) {
                return false;
            }
            RANDOM_TICKS_BY_SLOT.put(key, Integer.valueOf(cur + 1));
            randomTicksThisTick++;
            return true;
        }
    }

    private static ItemStack buildQueryStack(Mc264Adapter ad, long itemHash, int metaId, String diag) {
        if (ad == null || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return ItemStack.EMPTY;
        }
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            return new ItemStack(item, 1);
        }
        ItemStack built = ad.buildItemStack(item, itemHash, 1, metaId, diag);
        return built != null ? built : ItemStack.EMPTY;
    }

    private static LootContext makeBlockLootContext(ServerLevel sl, BlockState state, RandomSource rng) {
        LootParams params = new LootParams.Builder(sl)
            .withParameter(LootContextParams.BLOCK_STATE, state)
            .withParameter(LootContextParams.ORIGIN, Vec3.ZERO)
            .create(KeySets.BLOCK_QUERY);
        LootContext.Builder b = new LootContext.Builder(params);
        if (rng != null) {
            b.withOptionalRandomSource(rng);
        }
        return b.create(Optional.empty());
    }

    private static RegistryAccess resolveRegistryAccess(Mc264Adapter ad) {
        if (ad == null) return null;
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            return srv.registryAccess();
        }
        RegistryAccess clientRa = Mc264BlockOps.clientRegistryAccess();
        if (clientRa != null) return clientRa;
        return srv != null ? srv.registryAccess() : null;
    }

    private static ServerLevel serverLevelIfOnThread(Mc264Adapter ad, int dim) {
        if (ad == null) return null;
        return Mc264PortBeOps.serverLevelOnThread(ad, dim);
    }

    private static Holder.Reference<Enchantment> resolveEnchantment(RegistryAccess ra, long enchHash) {
        if (ra == null || enchHash == 0L) return null;
        Optional<Registry<Enchantment>> regOpt = ra.lookup(Registries.ENCHANTMENT);
        if (regOpt.isEmpty()) return null;
        Registry<Enchantment> reg = regOpt.get();
        EnchIndex cur = enchIndex;
        if (cur == null || cur.reg() != reg) {
            HashMap<Long, Holder.Reference<Enchantment>> map = new HashMap<>(Math.max(16, reg.size() * 2));
            reg.listElements().forEach(ref -> {
                if (ref.isBound()) {
                    map.put(Long.valueOf(Xxh64.hash(ref.key().identifier().toString())), ref);
                }
            });
            cur = new EnchIndex(reg, map);
            enchIndex = cur;
        }
        return cur.byHash().get(Long.valueOf(enchHash));
    }

    private static int internRemainderMeta(Mc264Adapter ad, ItemStackTemplate tmpl) {
        if (tmpl.components().isEmpty()) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        ItemStack created = tmpl.create();
        if (created == null || created.isEmpty() || created.getComponentsPatch().isEmpty()) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        int m = ad.internItemStackMeta(created);
        return m == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : m;
    }

    // in: dim:i32@0, meta_id:u32@4, item_hash:u64@8 (16 B)
    // out: present:u8@0, pad[3], burn_ticks:i32@4, speed_mult:f32@8, remainder_meta_id:u32@12, remainder_hash:u64@16 (24 B)
    private static int hcItemFuelInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 24) return HostCallCodec.HC_ERR_TOO_SMALL;
        Arrays.fill(out, 0, 24, (byte) 0);
        int dim = HostCallCodec.getLe32(in, 0);
        int metaId = HostCallCodec.getLe32(in, 4);
        long itemHash = HostCallCodec.getLe64(in, 8);
        ServerLevel sl = serverLevelIfOnThread(ad, dim);
        if (sl == null) return 24;
        ItemStack stack = buildQueryStack(ad, itemHash, metaId, "ITEM_FUEL_INFO_META");
        if (stack.isEmpty() || !stack.has(DataComponents.COOKING_FUEL)) return 24;
        LootContext ctx = makeBlockLootContext(sl, Blocks.FURNACE.defaultBlockState(), null);
        int burn = ResolvableInt.getFromItem(stack, DataComponents.COOKING_FUEL, CookingFuel::burnTime, ctx, 0);
        if (burn <= 0) return 24;
        float speed = ResolvableFloat.getFromItem(stack, DataComponents.COOKING_FUEL, CookingFuel::speedMultiplier, ctx, 1.0f);
        if (!Float.isFinite(speed) || speed <= 0.0f) speed = 1.0f;
        long remHash = 0L;
        int remMeta = ComponentInternBridge.META_ID_EMPTY;
        ItemStackTemplate rem = stack.getItem().getCraftingRemainder();
        if (rem != null && rem.count() > 0) {
            Item remItem = rem.item().value();
            if (remItem != null && remItem != Items.AIR) {
                remHash = Mc264PortBeOps.itemHashOf(remItem);
                remMeta = internRemainderMeta(ad, rem);
            }
        }
        out[0] = 1;
        HostCallCodec.putLe32(out, 4, burn);
        HostCallCodec.putLe32(out, 8, Float.floatToRawIntBits(speed));
        HostCallCodec.putLe32(out, 12, remMeta);
        HostCallCodec.putLe64(out, 16, remHash);
        return 24;
    }

    // in: item_hash:u64@0, ench_hash:u64@8, meta_id:u32@16 (20 B)
    // out: present:u8@0, flags:u8@1 (bit0=can_enchant, bit1=compatible), max_level:u8@2, current_level:u8@3 (4 B)
    private static int hcEnchantmentCheck(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        long itemHash = HostCallCodec.getLe64(in, 0);
        long enchHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        RegistryAccess ra = resolveRegistryAccess(ad);
        Holder.Reference<Enchantment> target = resolveEnchantment(ra, enchHash);
        if (target == null) return 4;
        ItemStack stack = buildQueryStack(ad, itemHash, metaId, "ENCHANT_CHECK_META");
        if (stack.isEmpty()) return 4;
        Enchantment ench = target.value();
        boolean canEnchant = ench.canEnchant(stack);
        ItemEnchantments existing = EnchantmentHelper.getEnchantmentsForCrafting(stack);
        boolean compatible = true;
        for (Holder<Enchantment> h : existing.keySet()) {
            if (!h.equals(target) && !Enchantment.areCompatible(target, h)) {
                compatible = false;
                break;
            }
        }
        int maxLvl = Math.clamp(ench.getMaxLevel(), 0, 255);
        int curLvl = Math.clamp(existing.getLevel(target), 0, 255);
        out[0] = 1;
        out[1] = (byte) ((canEnchant ? 1 : 0) | (compatible ? 2 : 0));
        out[2] = (byte) maxLvl;
        out[3] = (byte) curLvl;
        return 4;
    }

    // in: item_hash:u64@0, meta_id:u32@8, max_repair:u32@12 (16 B)
    // out: present:u8@0, pad[3], fuel_burn_ticks:u32@4, fuel_speed_x1000:u32@8,
    //      compost_chance_bps:u16@12, craft_remainder_count:u16@14,
    //      craft_remainder_meta_id:u32@16, repair_count:u32@20,
    //      craft_remainder_hash:u64@24, repair_tag_hash:u64@32,
    //      repair_written:u32@40, pad2:u32@44, repair_hashes[written]*8@48
    private static int hcItemCraftProps(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < HostCallCodec.ITEM_CRAFT_PROPS_HDR_BYTES) return HostCallCodec.HC_ERR_TOO_SMALL;
        Arrays.fill(out, 0, HostCallCodec.ITEM_CRAFT_PROPS_HDR_BYTES, (byte) 0);
        long itemHash = HostCallCodec.getLe64(in, 0);
        int metaId = HostCallCodec.getLe32(in, 8);
        int reqMax = HostCallCodec.getLe32(in, 12);
        if (reqMax < 0) return HostCallCodec.HC_ERR_BAD_ARG;
        ItemStack stack = buildQueryStack(ad, itemHash, metaId, "ITEM_CRAFT_PROPS_META");
        if (stack.isEmpty()) return HostCallCodec.ITEM_CRAFT_PROPS_HDR_BYTES;

        MinecraftServer srv = ad.server();
        ServerLevel sl = (srv != null && srv.isSameThread()) ? srv.overworld() : null;
        RegistryAccess ra = sl != null ? sl.registryAccess() : resolveRegistryAccess(ad);

        int burnTicks = 0;
        int speedX1000 = 0;
        CookingFuel fuel = stack.get(DataComponents.COOKING_FUEL);
        if (fuel != null) {
            if (sl != null) {
                LootContext fctx = makeBlockLootContext(sl, Blocks.FURNACE.defaultBlockState(), null);
                int b = ResolvableInt.getFromItem(stack, DataComponents.COOKING_FUEL, CookingFuel::burnTime, fctx, 0);
                if (b > 0) {
                    burnTicks = b;
                    float sp = ResolvableFloat.getFromItem(stack, DataComponents.COOKING_FUEL, CookingFuel::speedMultiplier, fctx, 1.0f);
                    if (!Float.isFinite(sp) || sp <= 0.0f) sp = 1.0f;
                    speedX1000 = (int) Math.clamp(Math.round((double) sp * 1000.0d), 1L, 1_000_000L);
                }
            } else {
                int b = resolveIntWithoutContext(fuel.burnTime(), ra);
                if (b > 0) {
                    burnTicks = b;
                    float sp = resolveFloatWithoutContext(fuel.speedMultiplier(), ra, 1.0f);
                    if (!Float.isFinite(sp) || sp <= 0.0f) sp = 1.0f;
                    speedX1000 = (int) Math.clamp(Math.round((double) sp * 1000.0d), 1L, 1_000_000L);
                }
            }
        }

        int compostBps = 0;
        Compostable comp = stack.get(DataComponents.COMPOSTABLE);
        if (comp != null) {
            compostBps = resolveCompostChanceBps(comp.layers(), sl, ra);
        }

        long remHash = 0L;
        int remCount = 0;
        int remMeta = ComponentInternBridge.META_ID_EMPTY;
        if (Mc264ItemProps.keepsCraftRemainderComponents(stack.getItem())) {
            remHash = Mc264PortBeOps.itemHashOf(stack.getItem());
            remCount = 1;
            if (!stack.getComponentsPatch().isEmpty()) {
                int m = ad.internItemStackMeta(stack);
                remMeta = m == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : m;
            }
        } else {
            ItemStackTemplate rem = stack.getItem().getCraftingRemainder();
            if (rem != null && rem.count() > 0) {
                Item remItem = rem.item().value();
                if (remItem != null && remItem != Items.AIR) {
                    remHash = Mc264PortBeOps.itemHashOf(remItem);
                    remCount = Math.clamp(rem.count(), 0, 0xFFFF);
                    remMeta = internRemainderMeta(ad, rem);
                }
            }
        }

        long repairTagHash = 0L;
        int repairTotal = 0;
        int repairWritten = 0;
        int maxFit = Math.min(
            Math.min(reqMax, HostCallCodec.ITEM_CRAFT_PROPS_MAX_REPAIR),
            (outCap - HostCallCodec.ITEM_CRAFT_PROPS_HDR_BYTES) / 8);
        Repairable rep = stack.get(DataComponents.REPAIRABLE);
        if (rep != null && rep.items() != null) {
            HolderSet<Item> set = rep.items();
            if (set instanceof HolderSet.Named<Item> named) {
                repairTagHash = Xxh64.hash(named.key().location().toString());
            }
            for (Holder<Item> h : set) {
                if (h == null || !h.isBound()) continue;
                Item ri = h.value();
                if (ri == null || ri == Items.AIR) continue;
                long rh = Mc264PortBeOps.itemHashOf(ri);
                if (rh == 0L) continue;
                if (repairWritten < maxFit) {
                    HostCallCodec.putLe64(out, HostCallCodec.ITEM_CRAFT_PROPS_HDR_BYTES + repairWritten * 8, rh);
                    repairWritten++;
                }
                repairTotal++;
            }
        }

        out[0] = 1;
        HostCallCodec.putLe32(out, 4, burnTicks);
        HostCallCodec.putLe32(out, 8, speedX1000);
        out[12] = (byte) (compostBps & 0xFF);
        out[13] = (byte) ((compostBps >>> 8) & 0xFF);
        out[14] = (byte) (remCount & 0xFF);
        out[15] = (byte) ((remCount >>> 8) & 0xFF);
        HostCallCodec.putLe32(out, 16, remMeta);
        HostCallCodec.putLe32(out, 20, repairTotal);
        HostCallCodec.putLe64(out, 24, remHash);
        HostCallCodec.putLe64(out, 32, repairTagHash);
        HostCallCodec.putLe32(out, 40, repairWritten);
        return HostCallCodec.ITEM_CRAFT_PROPS_HDR_BYTES + repairWritten * 8;
    }

    /** Computes steady-state compost layer-increase chance in {@code 0..=10000} bps (composter level 1). */
    static int resolveCompostChanceBps(ResolvableInt layers, ServerLevel sl, RegistryAccess ra) {
        if (layers == null) return 0;
        if (layers instanceof ResolvableInt.Constant c) {
            return c.value() > 0 ? 10_000 : 0;
        }
        if (layers instanceof ResolvableInt.Reference ref) {
            LootContext ctx = sl != null
                ? makeBlockLootContext(
                    sl,
                    Blocks.COMPOSTER.defaultBlockState().setValue(ComposterBlock.LEVEL, Integer.valueOf(1)),
                    RandomSource.create(COMPOST_SAMPLE_SEED))
                : null;
            // CONTEXT_INT_PROVIDER is a reloadable server registry, so query LootContext.getResolver() first.
            Optional<Holder.Reference<ContextIntProvider>> holder = Optional.empty();
            if (ctx != null) {
                holder = ctx.getResolver().lookup(Registries.CONTEXT_INT_PROVIDER)
                    .flatMap(g -> g.get(ref.key()));
            }
            if (holder.isEmpty() && ra != null) {
                holder = ra.lookup(Registries.CONTEXT_INT_PROVIDER)
                    .flatMap(r -> r.get(ref.key()));
            }
            if (holder.isEmpty() || !holder.get().isBound()) return 0;
            double p = expectedPositiveChance(holder.get().value(), ctx, 0);
            if (!Double.isFinite(p) || p <= 0.0d) return 0;
            return (int) Math.clamp(Math.round(p * 10_000.0d), 0L, 10_000L);
        }
        return 0;
    }

    static double expectedPositiveChance(ContextIntProvider prov, LootContext ctx, int depth) {
        if (prov == null || depth > MAX_PROVIDER_DEPTH) return 0.0d;
        if (prov instanceof ConstantValue cv) {
            return cv.value() > 0 ? 1.0d : 0.0d;
        }
        if (prov instanceof NumberDispatcher nd) {
            if (ctx != null) {
                for (DispatcherProvider.Case<ContextIntProvider> c : nd.cases()) {
                    if (c.condition().isBound() && c.condition().value().test(ctx)) {
                        return c.value().isBound() ? expectedPositiveChance(c.value().value(), ctx, depth + 1) : 0.0d;
                    }
                }
            }
            return nd.defaultValue().isBound()
                ? expectedPositiveChance(nd.defaultValue().value(), ctx, depth + 1)
                : 0.0d;
        }
        if (prov instanceof WeightedListValue wlv) {
            long totalW = 0L;
            double acc = 0.0d;
            for (Weighted<Holder<ContextIntProvider>> entry : wlv.distribution().unwrap()) {
                int w = entry.weight();
                if (w <= 0) continue;
                totalW += w;
                Holder<ContextIntProvider> h = entry.value();
                if (h != null && h.isBound()) {
                    acc += (double) w * expectedPositiveChance(h.value(), ctx, depth + 1);
                }
            }
            return totalW > 0L ? acc / (double) totalW : 0.0d;
        }
        if (prov instanceof ConditionalValue cond) {
            boolean takeTrue = ctx != null && cond.condition().isBound() && cond.condition().value().test(ctx);
            Holder<ContextIntProvider> branch = takeTrue ? cond.onTrue() : cond.onFalse();
            return branch.isBound() ? expectedPositiveChance(branch.value(), ctx, depth + 1) : 0.0d;
        }
        if (prov instanceof BinomialDistributionGenerator bin) {
            int n = bin.n().isBound() ? evalIntSimple(bin.n().value(), ctx, depth + 1) : 0;
            double p = bin.p().isBound() ? evalFloatSimple(bin.p().value(), ctx, 0.0f) : 0.0d;
            if (n <= 0 || p <= 0.0d) return 0.0d;
            if (p >= 1.0d) return 1.0d;
            return 1.0d - Math.pow(1.0d - p, n);
        }
        if (prov instanceof UniformGenerator uni) {
            int lo = uni.min().isBound() ? evalIntSimple(uni.min().value(), ctx, depth + 1) : 0;
            int hi = uni.max().isBound() ? evalIntSimple(uni.max().value(), ctx, depth + 1) : 0;
            if (hi < lo) { int t = lo; lo = hi; hi = t; }
            if (hi <= 0) return 0.0d;
            if (lo >= 1) return 1.0d;
            return (double) hi / (double) ((long) hi - (long) lo + 1L);
        }
        if (ctx != null) {
            int hits = 0;
            for (int i = 0; i < COMPOST_SAMPLE_COUNT; i++) {
                if (prov.getInt(ctx) > 0) hits++;
            }
            return (double) hits / (double) COMPOST_SAMPLE_COUNT;
        }
        return 0.0d;
    }

    private static int evalIntSimple(ContextIntProvider prov, LootContext ctx, int depth) {
        if (prov == null || depth > MAX_PROVIDER_DEPTH) return 0;
        if (prov instanceof ConstantValue cv) return cv.value();
        if (ctx != null) return prov.getInt(ctx);
        if (prov instanceof ConditionalValue cond && cond.onFalse().isBound()) {
            return evalIntSimple(cond.onFalse().value(), null, depth + 1);
        }
        if (prov instanceof NumberDispatcher nd && nd.defaultValue().isBound()) {
            return evalIntSimple(nd.defaultValue().value(), null, depth + 1);
        }
        return 0;
    }

    private static float evalFloatSimple(ContextFloatProvider prov, LootContext ctx, float fallback) {
        if (prov == null) return fallback;
        if (prov instanceof net.minecraft.world.level.storage.loot.providers.number.floats.ConstantValue cv) {
            return cv.value();
        }
        if (ctx != null) return prov.getFloat(ctx);
        return fallback;
    }

    private static int resolveIntWithoutContext(ResolvableInt ri, RegistryAccess ra) {
        if (ri instanceof ResolvableInt.Constant c) return c.value();
        if (ri instanceof ResolvableInt.Reference ref && ra != null) {
            return ra.lookup(Registries.CONTEXT_INT_PROVIDER)
                .flatMap(r -> r.get(ref.key()))
                .filter(Holder::isBound)
                .map(h -> Integer.valueOf(evalIntSimple(h.value(), null, 0)))
                .orElse(Integer.valueOf(0))
                .intValue();
        }
        return 0;
    }

    private static float resolveFloatWithoutContext(ResolvableFloat rf, RegistryAccess ra, float fallback) {
        if (rf instanceof ResolvableFloat.Constant c) return c.value();
        if (rf instanceof ResolvableFloat.Reference ref && ra != null) {
            return ra.lookup(Registries.CONTEXT_FLOAT_PROVIDER)
                .flatMap(r -> r.get(ref.key()))
                .filter(Holder::isBound)
                .map(h -> Float.valueOf(evalFloatSimple(h.value(), null, fallback)))
                .orElse(Float.valueOf(fallback))
                .floatValue();
        }
        return fallback;
    }

    // in: dim:i32@0, meta_id:u32@4, item_hash:u64@8, start:u32@16, max_out:u32@20 (24 B)
    // out: total:u32@0, written:u32@4, stacks[written]*16@8
    private static int hcMatchStonecutting(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        int dim = HostCallCodec.getLe32(in, 0);
        int metaId = HostCallCodec.getLe32(in, 4);
        long itemHash = HostCallCodec.getLe64(in, 8);
        long start = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 16));
        int reqMax = HostCallCodec.getLe32(in, 20);
        if (reqMax < 0) return HostCallCodec.HC_ERR_BAD_ARG;
        ServerLevel sl = serverLevelIfOnThread(ad, dim);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (sl == null || srv == null || srv.getRecipeManager() == null) return 8;
        ItemStack stack = buildQueryStack(ad, itemHash, metaId, "MATCH_STONECUTTING_META");
        if (stack.isEmpty()) return 8;

        SingleRecipeInput input = new SingleRecipeInput(stack);
        List<StoneMatch> matches = new ArrayList<>();
        for (RecipeHolder<?> holder : srv.getRecipeManager().getRecipes()) {
            if (holder.value() instanceof StonecutterRecipe scr && scr.matches(input, sl)) {
                matches.add(new StoneMatch(holder.id().identifier().toString(), scr));
            }
        }
        if (matches.isEmpty()) return 8;
        matches.sort(Comparator.comparing(StoneMatch::id));

        int total = matches.size();
        int maxFit = Math.min(Math.min(reqMax, HostCallCodec.MATCH_STONECUTTING_MAX_OUT), (outCap - 8) / 16);
        int written = 0;
        for (long idx = start; idx < total && written < maxFit; idx++) {
            ItemStack res = matches.get((int) idx).recipe().assemble(input);
            if (res == null || res.isEmpty()) continue;
            long rh = Mc264PortBeOps.itemHashOf(res.getItem());
            int rm = res.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(res);
            if (rh == 0L || rm == ComponentInternBridge.META_ID_INVALID) continue;
            int off = 8 + written * 16;
            HostCallCodec.putLe64(out, off, rh);
            HostCallCodec.putLe32(out, off + 8, res.getCount());
            HostCallCodec.putLe32(out, off + 12, rm);
            written++;
        }
        HostCallCodec.putLe32(out, 0, total);
        HostCallCodec.putLe32(out, 4, written);
        return 8 + written * 16;
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, slot:u32@16 (20 B) -> out: ok:u8 (1 B)
    private static int hcRandomTickBlock(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        if (inRandomTick) return 1;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int slot = HostCallCodec.getLe32(in, 16);
        ServerLevel sl = serverLevelIfOnThread(ad, dim);
        if (sl == null) return 1;
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || !sl.hasChunk(x >> 4, z >> 4)) return 1;
        BlockState state = sl.getBlockState(pos);
        if (!state.isRandomlyTicking()) return 1;
        if (!tryConsumeRandomTickBudget(slot)) return 1;
        if (state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            if (enqueueDeferred(new DeferredCropOp(OP_RANDOM_TICK, dim, x, y, z, state.getBlock(), false))) {
                out[0] = 1;
            }
            return 1;
        }
        inRandomTick = true;
        try {
            state.randomTick(sl, pos, sl.getRandom());
            out[0] = 1;
        } finally {
            inRandomTick = false;
        }
        return 1;
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, flags:u32@16 (20 B) -> out: ok:u8 (1 B)
    private static int hcApplyBonemealEx(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int flags = HostCallCodec.getLe32(in, 16);
        if ((flags & ~HostCallCodec.BONEMEAL_FLAGS_MASK) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean force = (flags & HostCallCodec.BONEMEAL_FORCE_SUCCESS) != 0;
        boolean growTree = (flags & HostCallCodec.BONEMEAL_GROW_TREE) != 0;
        boolean allowMarrow = (flags & HostCallCodec.BONEMEAL_ALLOW_MARROW) != 0;

        ServerLevel sl = serverLevelIfOnThread(ad, dim);
        if (sl == null) return 1;
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || !sl.hasChunk(x >> 4, z >> 4)) return 1;
        BlockState state = sl.getBlockState(pos);
        Block blk = state.getBlock();

        if (blk instanceof MarrowBlockBases.MarrowBlockRef) {
            if (!allowMarrow || !(blk instanceof BonemealableBlock)) return 1;
            if (blk instanceof MarrowBlock mb && !mb.hasExtrasFlag(McntDefs.MBLX_BONEMEALABLE)) return 1;
            if (enqueueDeferred(new DeferredCropOp(OP_BONEMEAL, dim, x, y, z, blk, force))) {
                out[0] = 1;
            }
            return 1;
        }
        if (growTree && blk instanceof SaplingBlock sapling && state.hasProperty(SaplingBlock.STAGE)) {
            if (!sapling.isValidBonemealTarget(sl, pos, state, BonemealSource.INTERACTION)) return 1;
            // SaplingBlock.advanceTree delegates straight to treeGrower.growTree when STAGE != 0 (zero reflection).
            BlockState staged = state.setValue(SaplingBlock.STAGE, Integer.valueOf(1));
            sapling.advanceTree(sl, pos, staged, sl.getRandom());
            BlockState after = sl.getBlockState(pos);
            if (after.is(sapling)) {
                if (after != state) {
                    sl.setBlock(pos, state, 4);
                }
                return 1;
            }
            out[0] = 1;
            return 1;
        }
        if (!(blk instanceof BonemealableBlock bm)) return 1;
        if (!bm.isValidBonemealTarget(sl, pos, state, BonemealSource.INTERACTION)) return 1;
        if (force || bm.isBonemealSuccess(sl, sl.getRandom(), pos, state, BonemealSource.INTERACTION)) {
            bm.performBonemeal(sl, sl.getRandom(), pos, state, BonemealSource.INTERACTION);
            out[0] = 1;
        }
        return 1;
    }
}