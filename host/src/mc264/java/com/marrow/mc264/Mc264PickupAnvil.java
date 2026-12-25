package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;

/**
 * Dedicated-server-safe Minecraft {@code 26.4.1} hooks and sync-op handlers for
 * {@code .ItemPickup} ({@code MIP1}), {@code .AnvilEval} ({@code MAV1}),
 * {@code WorldRead.potion_list}, and {@code WorldRead.potion_id}.
 */
public final class Mc264PickupAnvil {
    private static final int DEFAULT_WATER_COLOR_RGB = 0x0038_5DC6;
    /** Tracks server-side {@code AnvilMenu.cost} slots whose active {@code .AnvilEval} result set {@code xp_cost == 0}. */
    private static final java.util.Set<DataSlot> ZERO_COST_ANVILS =
        java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    /**
     * Tail filter on {@code AnvilMenu.mayPickup(Player, boolean)} allowing pickup when a custom
     * {@code .AnvilEval} result explicitly set {@code xp_cost == 0}.
     */
    public static boolean filterAnvilMayPickup(boolean orig, DataSlot cost, boolean hasStack, Player player) {
        if (orig) return true;
        if (!hasStack || cost == null || cost.get() != 0 || player == null) return false;
        if (player instanceof ServerPlayer) {
            return ZERO_COST_ANVILS.contains(cost);
        }
        return player.level().isClientSide();
    }
    private static volatile int cachedPotionSize = -1;
    private static volatile Map<Long, byte[]> cachedPotionIds = Collections.emptyMap();

    private Mc264PickupAnvil() {}

    /**
     * Redirects {@code Inventory.add(ItemStack)} inside {@code ItemEntity.playerTouch(Player)}
     * (after vanilla pickup-delay and owner-UUID checks).
     */
    public static boolean onItemEntityInventoryAdd(
        Inventory inv, ItemStack stack, ItemEntity self, Player player
    ) {
        if (inv == null) return false;
        if (!(player instanceof ServerPlayer sp) || self == null || self.isRemoved()
            || stack == null || stack.isEmpty()) {
            return inv.add(stack);
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return inv.add(stack);
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return inv.add(stack);
        }
        Item item = stack.getItem();
        int origCount = stack.getCount();
        long ih = Mc264PortBeOps.itemHashOf(item);
        int meta = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) {
            return inv.add(stack);
        }
        int consumed = rt.dispatchItemPickup(
            CombatEntityCodec.PICKUP_KIND_ITEM_ENTITY,
            sp.getId(),
            Mc264Adapter.liveEntityId(sp.getId()),
            Mc264Adapter.dimensionId(sp.level()),
            Mc264Adapter.liveEntityId(self.getId()),
            ih, meta, origCount,
            self.getX(), self.getY(), self.getZ()
        );
        if (consumed <= 0) {
            return inv.add(stack);
        }
        if (consumed >= origCount) {
            // Returning true with an empty stack lets ItemEntity.playerTouch run take/discard/stat/onItemPickup.
            stack.setCount(0);
            return true;
        }
        stack.shrink(consumed);
        boolean added = inv.add(stack);
        if (!stack.isEmpty()) {
            self.setItem(stack.copy());
        }
        if (!added) {
            sp.take(self, consumed);
            sp.awardStat(Stats.ITEM_PICKED_UP.get(item), consumed);
            sp.onItemPickup(self);
        }
        return added;
    }

    /**
     * {@code HEAD_VETO} (returning {@code true} on veto) on {@code AbstractArrow.tryPickup(Player)}.
     * Runs only after {@code AbstractArrow.playerTouch} verifies server-side, in-ground/no-physics,
     * and {@code shakeTime <= 0}.
     */
    public static boolean onArrowPickup(AbstractArrow self, Player player) {
        if (!(player instanceof ServerPlayer sp) || self == null || self.isRemoved()) {
            return false;
        }
        if (self.pickup != AbstractArrow.Pickup.ALLOWED) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return false;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        ItemStack origin = self.getPickupItemStackOrigin();
        if (origin == null || origin.isEmpty()) return false;
        long ih = Mc264PortBeOps.itemHashOf(origin.getItem());
        int meta = origin.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(origin);
        if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) return false;
        int consumed = rt.dispatchItemPickup(
            CombatEntityCodec.PICKUP_KIND_ARROW,
            sp.getId(),
            Mc264Adapter.liveEntityId(sp.getId()),
            Mc264Adapter.dimensionId(sp.level()),
            Mc264Adapter.liveEntityId(self.getId()),
            ih, meta, 1,
            self.getX(), self.getY(), self.getZ()
        );
        return consumed >= 1;
    }

    /**
     * Dispatches {@code .AnvilEval} at the head of {@code AnvilMenu.createResult()} (after
     * {@code Mc264ItemDisplay.shouldVetoAnvil}). Returns {@code -1} to pass to vanilla, {@code 0}
     * after clearing {@code resultSlots[0]} and {@code cost} when vetoed, or a non-negative
     * {@code repairItemCountCost} after populating {@code resultSlots} and {@code cost}.
     */
    public static int onAnvilCreateResult(
        Player player, Container inputSlots, ResultContainer resultSlots, DataSlot cost, String itemName
    ) {
        if (cost != null) {
            ZERO_COST_ANVILS.remove(cost);
        }
        if (!(player instanceof ServerPlayer sp) || inputSlots == null || resultSlots == null || cost == null) {
            return -1;
        }
        ItemStack left = inputSlots.getItem(0);
        if (left == null || left.isEmpty()) return -1;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return -1;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return -1;
        }
        long lh = Mc264PortBeOps.itemHashOf(left.getItem());
        int lm = left.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(left);
        if (lh == 0L || lm == ComponentInternBridge.META_ID_INVALID) return -1;
        ItemStack right = inputSlots.getContainerSize() > 1 ? inputSlots.getItem(1) : ItemStack.EMPTY;
        long rh = 0L;
        int rm = 0;
        int rc = 0;
        if (right != null && !right.isEmpty()) {
            rh = Mc264PortBeOps.itemHashOf(right.getItem());
            rm = right.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(right);
            if (rh == 0L || rm == ComponentInternBridge.META_ID_INVALID) return -1;
            rc = right.getCount();
        }
        HostCoreRuntime.AnvilEvalResult res = rt.dispatchAnvilEval(
            sp.getId(), Mc264Adapter.liveEntityId(sp.getId()),
            Mc264Adapter.dimensionId(sp.level()),
            lh, lm, left.getCount(),
            rh, rm, rc,
            itemName
        );
        return applyAnvilEvalResult(ad, res, resultSlots, cost);
    }

    /**
     * Applies a {@link HostCoreRuntime.AnvilEvalResult} to {@code resultSlots} and {@code cost}.
     * Returns {@code -1} to pass to vanilla, {@code 0} after clearing the output on veto, or a
     * non-negative {@code repairItemCountCost} for a custom output.
     */
    static int applyAnvilEvalResult(
        Mc264Adapter ad, HostCoreRuntime.AnvilEvalResult res, ResultContainer resultSlots, DataSlot cost
    ) {
        if (cost != null) {
            ZERO_COST_ANVILS.remove(cost);
        }
        if (res == null || resultSlots == null || cost == null) {
            return -1;
        }
        if (res.isVeto()) {
            resultSlots.setItem(0, ItemStack.EMPTY);
            cost.set(0);
            return 0;
        }
        if (ad == null || res.itemHash() == 0L || res.count() <= 0) {
            return -1;
        }
        ItemStack built = MarrowCustomRecipe.buildCraftStack(
            ad, new HostCallCodec.CraftStack(res.itemHash(), res.count(), res.metaId()), "ANVIL_EVAL_OUT_META");
        if (built == null || built.isEmpty()) {
            return -1;
        }
        resultSlots.setItem(0, built);
        int effCost = Math.max(0, res.xpCost());
        cost.set(effCost);
        if (effCost == 0) {
            ZERO_COST_ANVILS.add(cost);
        }
        return Math.max(0, res.materialCost());
    }

    static boolean isZeroCostAnvil(DataSlot cost) {
        return cost != null && ZERO_COST_ANVILS.contains(cost);
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_ANVIL_SET_RESULT} (24 B -> 1 B bool). */
    static int syncAnvilSetResult(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.ANVIL_SET_RESULT_REQ_BYTES
            || in.length < CombatEntityCodec.ANVIL_SET_RESULT_REQ_BYTES || outCap < 1 || out.length < 1) {
            return -1;
        }
        long ih = le64(in, 0);
        int meta = le32(in, 8);
        int count = le32(in, 12);
        int xpCost = le32(in, 16);
        int matCost = le32(in, 20);
        boolean isVeto = ih == 0L && meta == ComponentInternBridge.META_ID_EMPTY
            && count == 0 && xpCost == 0 && matCost == 0;
        if (!isVeto && (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID
            || count <= 0 || count > 99 || xpCost < 0 || matCost < 0)) {
            out[0] = 0;
            return 1;
        }
        boolean ok = HostCoreRuntime.setActiveAnvilResult(
            isVeto
                ? HostCoreRuntime.AnvilEvalResult.VETO
                : new HostCoreRuntime.AnvilEvalResult(ih, meta, count, xpCost, matCost));
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_POTION_LIST} (8 B -> 4 + 32*N B, common). */
    static int syncPotionList(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || in.length < 8 || outCap < 4 || out.length < 4) {
            return -1;
        }
        long offset = Integer.toUnsignedLong(le32(in, 0));
        int want = le32(in, 4);
        if (want <= 0 || want > CombatEntityCodec.POTION_LIST_MAX_BATCH) {
            return -1;
        }
        int need = 4 + want * CombatEntityCodec.POTION_INFO_BYTES;
        if (outCap < need || out.length < need) {
            return -1;
        }
        int total = BuiltInRegistries.POTION.size();
        int written = 0;
        for (long idx = offset; idx < total && written < want; idx++) {
            Potion potion = BuiltInRegistries.POTION.byId((int) idx);
            if (potion == null) continue;
            Identifier id = BuiltInRegistries.POTION.getKey(potion);
            if (id == null) continue;
            long idHash = Xxh64.hash(id.toString());
            List<MobEffectInstance> effects = potion.getEffects();
            int flags = 0;
            long primaryHash = 0L;
            int primaryDur = 0;
            int primaryAmp = 0;
            int effCount = effects != null ? effects.size() : 0;
            if (effCount > 0) {
                flags |= CombatEntityCodec.POTION_FLAG_HAS_EFFECTS;
                for (int i = 0; i < effCount; i++) {
                    MobEffectInstance inst = effects.get(i);
                    MobEffect eff = inst.getEffect().value();
                    MobEffectCategory cat = eff.getCategory();
                    if (cat == MobEffectCategory.HARMFUL) flags |= CombatEntityCodec.POTION_FLAG_HARMFUL;
                    else if (cat == MobEffectCategory.BENEFICIAL) flags |= CombatEntityCodec.POTION_FLAG_BENEFICIAL;
                    if (i == 0) {
                        Identifier eid = BuiltInRegistries.MOB_EFFECT.getKey(eff);
                        if (eid != null) primaryHash = Xxh64.hash(eid.toString());
                        primaryDur = inst.getDuration();
                        primaryAmp = Math.clamp(inst.getAmplifier(), 0, 0xFFFF);
                    }
                }
            }
            if (potion.hasInstantEffects()) {
                flags |= CombatEntityCodec.POTION_FLAG_INSTANT;
            }
            int color = (effCount > 0
                ? PotionContents.getColorOptional(effects).orElse(DEFAULT_WATER_COLOR_RGB)
                : DEFAULT_WATER_COLOR_RGB) & 0x00FF_FFFF;
            int at = 4 + written * CombatEntityCodec.POTION_INFO_BYTES;
            putLe64(out, at, idHash);
            putLe64(out, at + 8, primaryHash);
            putLe32(out, at + 16, color);
            putLe32(out, at + 20, flags);
            putLe32(out, at + 24, primaryDur);
            putLe16(out, at + 28, primaryAmp);
            putLe16(out, at + 30, Math.min(effCount, 0xFFFF));
            written++;
        }
        putLe32(out, 0, written);
        return 4 + written * CombatEntityCodec.POTION_INFO_BYTES;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_POTION_ID} (8 B -> 4 + len B, common). */
    static int syncPotionId(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || in.length < 8 || outCap < 4 || out.length < 4) {
            return -1;
        }
        long hash = le64(in, 0);
        if (hash == 0L) {
            putLe32(out, 0, 0);
            return 4;
        }
        int sz = BuiltInRegistries.POTION.size();
        Map<Long, byte[]> map = cachedPotionIds;
        if (cachedPotionSize != sz) {
            HashMap<Long, byte[]> next = new HashMap<>(Math.max(16, sz * 2));
            for (Identifier id : BuiltInRegistries.POTION.keySet()) {
                String s = id.toString();
                byte[] b = s.getBytes(StandardCharsets.UTF_8);
                if (b.length <= CombatEntityCodec.POTION_ID_MAX_BYTES) {
                    next.putIfAbsent(Long.valueOf(Xxh64.hash(s)), b);
                }
            }
            map = Collections.unmodifiableMap(next);
            cachedPotionIds = map;
            cachedPotionSize = sz;
        }
        byte[] hit = map.get(Long.valueOf(hash));
        if (hit == null) {
            putLe32(out, 0, 0);
            return 4;
        }
        if (4 + hit.length > outCap || 4 + hit.length > out.length) {
            return -1;
        }
        putLe32(out, 0, hit.length);
        System.arraycopy(hit, 0, out, 4, hit.length);
        return 4 + hit.length;
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }

    static long le64(byte[] b, int off) {
        return Integer.toUnsignedLong(le32(b, off))
            | (Integer.toUnsignedLong(le32(b, off + 4)) << 32);
    }
}