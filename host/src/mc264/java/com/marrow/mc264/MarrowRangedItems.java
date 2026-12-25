package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntExtDir;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Position;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/**
 * Dedicated-server-safe {@link ArrowItem}, {@link BowItem}, and {@link CrossbowItem} subclasses
 * registered via {@code MEXT}/{@code MIT2} {@code item_base}.
 */
public final class MarrowRangedItems {
    /** Common marker for Marrow-registered non-{@link MarrowItem} items carrying a cached {@code itemHash}. */
    public interface HashedMarrowItem {
        long marrowItemHash();
        boolean marrowCanSweep();
    }

    private MarrowRangedItems() {}

    static Predicate<ItemStack> ammoPredicate(String tagId, Predicate<ItemStack> fallback) {
        if (tagId == null || tagId.isEmpty()) return fallback;
        String clean = tagId.startsWith("#") ? tagId.substring(1) : tagId;
        Identifier id = Identifier.tryParse(clean);
        if (id == null) return fallback;
        TagKey<Item> tag = TagKey.create(Registries.ITEM, id);
        return stack -> stack != null && !stack.isEmpty() && stack.is(tag);
    }

    /** {@link ArrowItem} subclass spawning a bound {@code ENT_BASE_ARROW} / {@code ENT_BASE_THROWN_WEAPON}. */
    public static final class MarrowArrowItem extends ArrowItem implements HashedMarrowItem {
        private final long itemHash;
        private final long targetEntityHash;
        private final float armorPiercePct;
        private final HostCoreRuntime runtime;

        public MarrowArrowItem(
            long itemHash,
            long targetEntityHash,
            float armorPiercePct,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.targetEntityHash = targetEntityHash;
            this.armorPiercePct = armorPiercePct;
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return false; }

        @Override
        public AbstractArrow createArrow(Level level, ItemStack ammo, LivingEntity shooter, ItemStack weapon) {
            double x = shooter.getX();
            double y = shooter.getEyeY() - 0.1d;
            double z = shooter.getZ();
            MarrowArrowEntity ent = Mc264Projectiles.createArrowByTypeHash(
                targetEntityHash, level, x, y, z, ammo, weapon);
            if (ent != null) {
                ent.setOwner(shooter);
                if (armorPiercePct > 0.0f) ent.setArmorPiercePct(armorPiercePct);
                return ent;
            }
            return super.createArrow(level, ammo, shooter, weapon);
        }

        @Override
        public Projectile asProjectile(Level level, Position pos, ItemStack stack, Direction dir) {
            MarrowArrowEntity ent = Mc264Projectiles.createArrowByTypeHash(
                targetEntityHash, level, pos.x(), pos.y(), pos.z(), stack, null);
            if (ent != null) {
                ent.pickup = AbstractArrow.Pickup.ALLOWED;
                if (armorPiercePct > 0.0f) ent.setArmorPiercePct(armorPiercePct);
                return ent;
            }
            return super.asProjectile(level, pos, stack, dir);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }

    /** {@link BowItem} subclass with custom ammo tag, range, draw ticks, velocity multiplier, and hook dispatch. */
    public static final class MarrowBowItem extends BowItem implements HashedMarrowItem {
        private final long itemHash;
        private final int itemFlags;
        private final int range;
        private final int drawTicks;
        private final float velocityMult;
        private final boolean explicitStartUse;
        private final boolean canSweep;
        private final Predicate<ItemStack> ammo;
        private final HostCoreRuntime runtime;

        public MarrowBowItem(
            long itemHash,
            int itemFlags,
            McntExtDir.ItemExt2Def ext2,
            boolean explicitStartUse,
            boolean canSweep,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.itemFlags = itemFlags;
            this.range = ext2.projRange() > 0 ? ext2.projRange() : BowItem.DEFAULT_RANGE;
            this.drawTicks = ext2.drawTicks() > 0 ? ext2.drawTicks() : BowItem.MAX_DRAW_DURATION;
            this.velocityMult = ext2.velocityMult() > 0.0f ? ext2.velocityMult() : 1.0f;
            this.explicitStartUse = explicitStartUse;
            this.canSweep = canSweep;
            this.ammo = ammoPredicate(ext2.refId(), ARROW_ONLY);
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return canSweep; }
        public int drawTicks() { return drawTicks; }
        public float velocityMult() { return velocityMult; }

        @Override
        public Predicate<ItemStack> getAllSupportedProjectiles() { return ammo; }

        @Override
        public int getDefaultProjectileRange() { return range; }

        @Override
        protected void shootProjectile(
            LivingEntity shooter, Projectile projectile, int index,
            float power, float uncertainty, float angle, LivingEntity target
        ) {
            super.shootProjectile(shooter, projectile, index, power * velocityMult, uncertainty, angle, target);
        }

        @Override
        public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (runtime == null || player == null) return super.use(level, player, hand);
            if (level.isClientSide()) {
                if (explicitStartUse) {
                    return (itemFlags & ItemDef88.ITEM_CONSUME_USE_CLIENT) != 0
                        ? InteractionResult.CONSUME : InteractionResult.PASS;
                }
                return super.use(level, player, hand);
            }
            if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
                Mc264Adapter.refreshActingPlayer(player);
                BlockPos pos = player.blockPosition();
                ItemStack stack = player.getItemInHand(hand);
                boolean handled = runtime.dispatchItemAction(
                    player.getId(), Mc264Adapter.dimensionId(level),
                    pos.getX(), pos.getY(), pos.getZ(), -1, 0,
                    hand.ordinal(), player.isShiftKeyDown(), itemHash,
                    stack.getCount(), stack, true, player.isCreative());
                if (explicitStartUse) {
                    if (player.isUsingItem()) return InteractionResult.CONSUME;
                    return handled ? InteractionResult.SUCCESS_SERVER : InteractionResult.PASS;
                }
                if (handled) {
                    return player.isUsingItem() ? InteractionResult.CONSUME : InteractionResult.SUCCESS_SERVER;
                }
            }
            return explicitStartUse ? InteractionResult.PASS : super.use(level, player, hand);
        }

        @Override
        public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remaining) {
            if (runtime != null && Mc264ItemComponents.dispatchUseLifecycle(
                runtime, level, entity, stack, itemHash, HostCoreRuntime.EV_FLAG_ITEM_USE_TICK, remaining)) {
                return;
            }
            super.onUseTick(level, entity, stack, remaining);
        }

        @Override
        public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
            if (runtime != null && Mc264ItemComponents.dispatchUseLifecycle(
                runtime, level, entity, stack, itemHash, HostCoreRuntime.EV_FLAG_ITEM_RELEASE_USE, timeLeft)) {
                return true;
            }
            return super.releaseUsing(stack, level, entity, timeLeft);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }

    /** {@link CrossbowItem} subclass with custom ammo tag, range, velocity multiplier, dynamic use animation, and hook dispatch. */
    public static final class MarrowCrossbowItem extends CrossbowItem implements HashedMarrowItem {
        private final long itemHash;
        private final int itemFlags;
        private final int range;
        private final float velocityMult;
        private final boolean explicitStartUse;
        private final boolean canSweep;
        private final Predicate<ItemStack> allAmmo;
        private final Predicate<ItemStack> heldAmmo;
        private final HostCoreRuntime runtime;

        public MarrowCrossbowItem(
            long itemHash,
            int itemFlags,
            McntExtDir.ItemExt2Def ext2,
            boolean explicitStartUse,
            boolean canSweep,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.itemFlags = itemFlags;
            this.range = ext2.projRange() > 0 ? ext2.projRange() : CrossbowItem.DEFAULT_RANGE;
            this.velocityMult = ext2.velocityMult() > 0.0f ? ext2.velocityMult() : 1.0f;
            this.explicitStartUse = explicitStartUse;
            this.canSweep = canSweep;
            this.allAmmo = ammoPredicate(ext2.refId(), ARROW_ONLY);
            this.heldAmmo = ext2.allowFireworks()
                ? this.allAmmo.or(s -> s != null && s.is(Items.FIREWORK_ROCKET))
                : this.allAmmo;
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return canSweep; }

        @Override public Predicate<ItemStack> getAllSupportedProjectiles() { return allAmmo; }
        @Override public Predicate<ItemStack> getSupportedHeldProjectiles() { return heldAmmo; }
        @Override public int getDefaultProjectileRange() { return range; }

        @Override
        public ItemUseAnimation getUseAnimation(ItemStack stack) {
            return CrossbowItem.isCharged(stack) ? ItemUseAnimation.NONE : ItemUseAnimation.CROSSBOW;
        }

        @Override
        protected void shootProjectile(
            LivingEntity shooter, Projectile projectile, int index,
            float power, float uncertainty, float angle, LivingEntity target
        ) {
            super.shootProjectile(shooter, projectile, index, power * velocityMult, uncertainty, angle, target);
        }

        @Override
        public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (runtime == null || player == null) return super.use(level, player, hand);
            if (level.isClientSide()) {
                if (explicitStartUse) {
                    return (itemFlags & ItemDef88.ITEM_CONSUME_USE_CLIENT) != 0
                        ? InteractionResult.CONSUME : InteractionResult.PASS;
                }
                return super.use(level, player, hand);
            }
            if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
                Mc264Adapter.refreshActingPlayer(player);
                BlockPos pos = player.blockPosition();
                ItemStack stack = player.getItemInHand(hand);
                boolean handled = runtime.dispatchItemAction(
                    player.getId(), Mc264Adapter.dimensionId(level),
                    pos.getX(), pos.getY(), pos.getZ(), -1, 0,
                    hand.ordinal(), player.isShiftKeyDown(), itemHash,
                    stack.getCount(), stack, true, player.isCreative());
                if (explicitStartUse) {
                    if (player.isUsingItem()) return InteractionResult.CONSUME;
                    return handled ? InteractionResult.SUCCESS_SERVER : InteractionResult.PASS;
                }
                if (handled) {
                    return player.isUsingItem() ? InteractionResult.CONSUME : InteractionResult.SUCCESS_SERVER;
                }
            }
            return explicitStartUse ? InteractionResult.PASS : super.use(level, player, hand);
        }

        @Override
        public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remaining) {
            if (runtime != null && Mc264ItemComponents.dispatchUseLifecycle(
                runtime, level, entity, stack, itemHash, HostCoreRuntime.EV_FLAG_ITEM_USE_TICK, remaining)) {
                return;
            }
            super.onUseTick(level, entity, stack, remaining);
        }

        @Override
        public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
            if (runtime != null && Mc264ItemComponents.dispatchUseLifecycle(
                runtime, level, entity, stack, itemHash, HostCoreRuntime.EV_FLAG_ITEM_RELEASE_USE, timeLeft)) {
                return true;
            }
            return super.releaseUsing(stack, level, entity, timeLeft);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }
}
