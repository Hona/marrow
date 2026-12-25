package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import java.util.function.Predicate;
import net.minecraft.advancements.predicates.ItemPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Position;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Dedicated-server-safe {@link ArrowItem}, {@link BowItem}, {@link CrossbowItem},
 * {@link FishingRodItem}, and {@link ShearsItem} subclasses registered via
 * {@code MEXT}/{@code MIT2} {@code item_base}, plus their vanilla identity-check redirects.
 */
public final class MarrowRangedItems {
    /** Vanilla {@link AbstractArrow} default {@code baseDamage} (verified in MC 26.4.1). */
    private static final double VANILLA_ARROW_BASE_DAMAGE = 2.0d;
    /** Vanilla {@link CrossbowItem} default charge duration in ticks ({@code 1.25f * 20}). */
    private static final int VANILLA_CROSSBOW_CHARGE_TICKS = 25;

    /** Common marker for Marrow-registered non-{@link MarrowItem} items carrying a cached {@code itemHash}. */
    public interface HashedMarrowItem {
        long marrowItemHash();
        boolean marrowCanSweep();
    }

    private MarrowRangedItems() {}

    /** {@code tailFilterReturn} on {@code CrossbowItem.getChargeDuration} for {@code MIT2} scaling. */
    public static int filterCrossbowChargeDuration(int orig, ItemStack stack) {
        if (stack == null || !(stack.getItem() instanceof MarrowCrossbowItem mcb)) {
            return orig;
        }
        return scaleCrossbowChargeDuration(orig, mcb.drawTicks(), mcb.drawSpeedMult());
    }

    /** Pure scaling helper shared with unit tests (no Minecraft bootstrap needed). */
    static int scaleCrossbowChargeDuration(int orig, int drawTicks, float drawSpeedMult) {
        float scaled = (float) orig;
        if (drawTicks > 0 && drawTicks != VANILLA_CROSSBOW_CHARGE_TICKS) {
            scaled *= (float) drawTicks / (float) VANILLA_CROSSBOW_CHARGE_TICKS;
        }
        if (drawSpeedMult > 0.0f && drawSpeedMult != 1.0f) {
            scaled /= drawSpeedMult;
        }
        return Math.max(1, Math.round(scaled));
    }

    /** Pure bow {@code timeLeft} scaling helper shared with unit tests (no Minecraft bootstrap needed). */
    static int scaleBowTimeLeft(int useDuration, int timeLeft, int drawTicks, float drawSpeedMult) {
        float effMult = drawSpeedMult > 0.0f ? drawSpeedMult : 1.0f;
        if (drawTicks > 0 && drawTicks != BowItem.MAX_DRAW_DURATION) {
            effMult *= (float) BowItem.MAX_DRAW_DURATION / (float) drawTicks;
        }
        if (effMult == 1.0f) return timeLeft;
        int elapsed = Math.max(0, useDuration - timeLeft);
        return useDuration - Math.round((float) elapsed * effMult);
    }

    /** {@code redirectInvoke} for {@code ItemStack.is(Object)} in {@code FishingHook.shouldStopFishing}. */
    public static boolean isFishingRodOrItem(ItemStack stack, Object target) {
        if (stack == null) return false;
        if (target instanceof Item item && stack.is(item)) return true;
        return target == Items.FISHING_ROD && stack.getItem() instanceof FishingRodItem;
    }

    /** {@code redirectInvoke} for {@code ItemStack.is(Object)} in vanilla shearable entities and blocks. */
    public static boolean isShearsOrItem(ItemStack stack, Object target) {
        if (stack == null) return false;
        if (target instanceof Item item && stack.is(item)) return true;
        return target == Items.SHEARS && stack.getItem() instanceof ShearsItem;
    }

    /** {@code redirectInvoke} for {@code ItemPredicate.test(ItemInstance)} in {@code MatchTool.test}. */
    public static boolean testMatchToolPredicate(ItemPredicate pred, ItemInstance inst) {
        if (pred == null || inst == null) return false;
        if (pred.test(inst)) return true;
        if (inst.typeHolder().value() instanceof ShearsItem && pred.items().isPresent()) {
            HolderSet<Item> set = pred.items().get();
            if (set.contains(BuiltInRegistries.ITEM.wrapAsHolder(Items.SHEARS))) {
                return pred.count().matches(inst.count()) && pred.components().test(inst);
            }
        }
        return false;
    }

    private static void applyBonusDamage(Projectile proj, float bonusDamage) {
        if (bonusDamage > 0.0f && proj instanceof AbstractArrow arrow) {
            double base = (arrow instanceof MarrowArrowEntity mae)
                ? mae.trackedBaseDamage()
                : VANILLA_ARROW_BASE_DAMAGE;
            arrow.setBaseDamage(base + (double) bonusDamage);
        }
    }

    private static boolean barVisible(ItemStack stack, ItemDisplay.BarDef barDef, boolean fallback) {
        if (Mc264ItemComponents.readCustomBar(stack) >= 0) return true;
        if (barDef != null && barDef.visMode() != ItemDisplay.BAR_VIS_NONE) {
            return Mc264ItemDisplay.isBarVisible(stack, barDef);
        }
        return fallback;
    }

    private static int barWidth(ItemStack stack, ItemDisplay.BarDef barDef, int fallback) {
        int bar = Mc264ItemComponents.readCustomBar(stack);
        if (bar >= 0) return bar >>> 24;
        if (barDef != null && barDef.visMode() != ItemDisplay.BAR_VIS_NONE) {
            return Mc264ItemDisplay.getBarWidth(stack, barDef);
        }
        return fallback;
    }

    private static int barColor(ItemStack stack, ItemDisplay.BarDef barDef, int fallback) {
        int bar = Mc264ItemComponents.readCustomBar(stack);
        if (bar >= 0) return bar & 0x00FF_FFFF;
        if (barDef != null && barDef.visMode() != ItemDisplay.BAR_VIS_NONE) {
            return Mc264ItemDisplay.getBarColor(stack, barDef);
        }
        return fallback;
    }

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

    /** {@link BowItem} subclass with custom ammo tag, range, draw scaling, bonus damage, velocity, and hook dispatch. */
    public static final class MarrowBowItem extends BowItem implements HashedMarrowItem {
        private final long itemHash;
        private final int itemFlags;
        private final int range;
        private final int drawTicks;
        private final float velocityMult;
        private final float drawSpeedMult;
        private final float bonusDamage;
        private final boolean explicitStartUse;
        private final boolean canSweep;
        private final ItemDisplay.BarDef barDef;
        private final Predicate<ItemStack> ammo;
        private final HostCoreRuntime runtime;

        public MarrowBowItem(
            long itemHash,
            int itemFlags,
            McntExtDir.ItemExt2Def ext2,
            boolean explicitStartUse,
            boolean canSweep,
            ItemDisplay.BarDef barDef,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.itemFlags = itemFlags;
            this.range = ext2.projRange() > 0 ? ext2.projRange() : BowItem.DEFAULT_RANGE;
            this.drawTicks = ext2.drawTicks() > 0 ? ext2.drawTicks() : BowItem.MAX_DRAW_DURATION;
            this.velocityMult = ext2.velocityMult() > 0.0f ? ext2.velocityMult() : 1.0f;
            this.drawSpeedMult = ext2.drawSpeedMult() > 0.0f ? ext2.drawSpeedMult() : 1.0f;
            this.bonusDamage = ext2.bonusDamage() > 0.0f ? ext2.bonusDamage() : 0.0f;
            this.explicitStartUse = explicitStartUse;
            this.canSweep = canSweep;
            this.barDef = barDef;
            this.ammo = ammoPredicate(ext2.refId(), ARROW_ONLY);
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return canSweep; }
        public int drawTicks() { return drawTicks; }
        public float velocityMult() { return velocityMult; }
        public float drawSpeedMult() { return drawSpeedMult; }
        public float bonusDamage() { return bonusDamage; }

        @Override public Predicate<ItemStack> getAllSupportedProjectiles() { return ammo; }
        @Override public int getDefaultProjectileRange() { return range; }

        @Override
        protected Projectile createProjectile(
            Level level, LivingEntity shooter, ItemStack weapon, ItemStack ammoStack, boolean isCrit
        ) {
            Projectile proj = super.createProjectile(level, shooter, weapon, ammoStack, isCrit);
            applyBonusDamage(proj, bonusDamage);
            return proj;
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
            int scaled = scaleBowTimeLeft(this.getUseDuration(stack, entity), timeLeft, drawTicks, drawSpeedMult);
            return super.releaseUsing(stack, level, entity, scaled);
        }

        @Override
        public Component getName(ItemStack stack) {
            Component dyn = Mc264ItemComponents.resolveDynamicName(runtime, stack, itemHash);
            return dyn != null ? dyn : super.getName(stack);
        }

        @Override public boolean isBarVisible(ItemStack s) { return barVisible(s, barDef, super.isBarVisible(s)); }
        @Override public int getBarWidth(ItemStack s) { return barWidth(s, barDef, super.getBarWidth(s)); }
        @Override public int getBarColor(ItemStack s) { return barColor(s, barDef, super.getBarColor(s)); }

        @Override
        public boolean overrideOtherStackedOnMe(ItemStack self, ItemStack other, Slot slot, ClickAction action, Player player, SlotAccess access) {
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, access, itemHash, true);
        }

        @Override
        public boolean overrideStackedOnOther(ItemStack self, Slot slot, ClickAction action, Player player) {
            ItemStack other = slot != null ? slot.getItem() : ItemStack.EMPTY;
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, null, itemHash, false);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }

    /** {@link CrossbowItem} subclass with custom ammo tag, range, charge scaling, bonus damage, velocity, and hook dispatch. */
    public static final class MarrowCrossbowItem extends CrossbowItem implements HashedMarrowItem {
        private final long itemHash;
        private final int itemFlags;
        private final int range;
        private final int drawTicks;
        private final float velocityMult;
        private final float drawSpeedMult;
        private final float bonusDamage;
        private final boolean explicitStartUse;
        private final boolean canSweep;
        private final ItemDisplay.BarDef barDef;
        private final Predicate<ItemStack> allAmmo;
        private final Predicate<ItemStack> heldAmmo;
        private final HostCoreRuntime runtime;

        public MarrowCrossbowItem(
            long itemHash,
            int itemFlags,
            McntExtDir.ItemExt2Def ext2,
            boolean explicitStartUse,
            boolean canSweep,
            ItemDisplay.BarDef barDef,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.itemFlags = itemFlags;
            this.range = ext2.projRange() > 0 ? ext2.projRange() : CrossbowItem.DEFAULT_RANGE;
            this.drawTicks = ext2.drawTicks() > 0 ? ext2.drawTicks() : VANILLA_CROSSBOW_CHARGE_TICKS;
            this.velocityMult = ext2.velocityMult() > 0.0f ? ext2.velocityMult() : 1.0f;
            this.drawSpeedMult = ext2.drawSpeedMult() > 0.0f ? ext2.drawSpeedMult() : 1.0f;
            this.bonusDamage = ext2.bonusDamage() > 0.0f ? ext2.bonusDamage() : 0.0f;
            this.explicitStartUse = explicitStartUse;
            this.canSweep = canSweep;
            this.barDef = barDef;
            this.allAmmo = ammoPredicate(ext2.refId(), ARROW_ONLY);
            this.heldAmmo = ext2.allowFireworks()
                ? this.allAmmo.or(s -> s != null && s.is(Items.FIREWORK_ROCKET))
                : this.allAmmo;
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return canSweep; }
        public int drawTicks() { return drawTicks; }
        public float drawSpeedMult() { return drawSpeedMult; }
        public float bonusDamage() { return bonusDamage; }

        @Override public Predicate<ItemStack> getAllSupportedProjectiles() { return allAmmo; }
        @Override public Predicate<ItemStack> getSupportedHeldProjectiles() { return heldAmmo; }
        @Override public int getDefaultProjectileRange() { return range; }

        @Override
        public ItemUseAnimation getUseAnimation(ItemStack stack) {
            return CrossbowItem.isCharged(stack) ? ItemUseAnimation.NONE : ItemUseAnimation.CROSSBOW;
        }

        @Override
        protected Projectile createProjectile(
            Level level, LivingEntity shooter, ItemStack weapon, ItemStack ammoStack, boolean isCrit
        ) {
            Projectile proj = super.createProjectile(level, shooter, weapon, ammoStack, isCrit);
            applyBonusDamage(proj, bonusDamage);
            return proj;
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
        public Component getName(ItemStack stack) {
            Component dyn = Mc264ItemComponents.resolveDynamicName(runtime, stack, itemHash);
            return dyn != null ? dyn : super.getName(stack);
        }

        @Override public boolean isBarVisible(ItemStack s) { return barVisible(s, barDef, super.isBarVisible(s)); }
        @Override public int getBarWidth(ItemStack s) { return barWidth(s, barDef, super.getBarWidth(s)); }
        @Override public int getBarColor(ItemStack s) { return barColor(s, barDef, super.getBarColor(s)); }

        @Override
        public boolean overrideOtherStackedOnMe(ItemStack self, ItemStack other, Slot slot, ClickAction action, Player player, SlotAccess access) {
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, access, itemHash, true);
        }

        @Override
        public boolean overrideStackedOnOther(ItemStack self, Slot slot, ClickAction action, Player player) {
            ItemStack other = slot != null ? slot.getItem() : ItemStack.EMPTY;
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, null, itemHash, false);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }

    /** {@link FishingRodItem} subclass registered via {@code ITEM_BASE_FISHING_ROD}. */
    public static final class MarrowFishingRodItem extends FishingRodItem implements HashedMarrowItem {
        private final long itemHash;
        private final ItemDisplay.BarDef barDef;
        private final HostCoreRuntime runtime;

        public MarrowFishingRodItem(
            long itemHash,
            ItemDisplay.BarDef barDef,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.barDef = barDef;
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return false; }

        @Override
        public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (runtime != null && player != null && !level.isClientSide()
                && (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
                Mc264Adapter.refreshActingPlayer(player);
                BlockPos pos = player.blockPosition();
                ItemStack stack = player.getItemInHand(hand);
                boolean handled = runtime.dispatchItemAction(
                    player.getId(), Mc264Adapter.dimensionId(level),
                    pos.getX(), pos.getY(), pos.getZ(), -1, 0,
                    hand.ordinal(), player.isShiftKeyDown(), itemHash,
                    stack.getCount(), stack, true, player.isCreative());
                if (handled) {
                    return InteractionResult.SUCCESS_SERVER;
                }
            }
            return super.use(level, player, hand);
        }

        @Override
        public Component getName(ItemStack stack) {
            Component dyn = Mc264ItemComponents.resolveDynamicName(runtime, stack, itemHash);
            return dyn != null ? dyn : super.getName(stack);
        }

        @Override public boolean isBarVisible(ItemStack s) { return barVisible(s, barDef, super.isBarVisible(s)); }
        @Override public int getBarWidth(ItemStack s) { return barWidth(s, barDef, super.getBarWidth(s)); }
        @Override public int getBarColor(ItemStack s) { return barColor(s, barDef, super.getBarColor(s)); }

        @Override
        public boolean overrideOtherStackedOnMe(ItemStack self, ItemStack other, Slot slot, ClickAction action, Player player, SlotAccess access) {
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, access, itemHash, true);
        }

        @Override
        public boolean overrideStackedOnOther(ItemStack self, Slot slot, ClickAction action, Player player) {
            ItemStack other = slot != null ? slot.getItem() : ItemStack.EMPTY;
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, null, itemHash, false);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }

    /** {@link ShearsItem} subclass registered via {@code ITEM_BASE_SHEARS}. */
    public static final class MarrowShearsItem extends ShearsItem implements HashedMarrowItem {
        private final long itemHash;
        private final int itemFlags;
        private final ItemDisplay.BarDef barDef;
        private final HostCoreRuntime runtime;

        public MarrowShearsItem(
            long itemHash,
            int itemFlags,
            ItemDisplay.BarDef barDef,
            Item.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            this.itemHash = itemHash;
            this.itemFlags = itemFlags;
            this.barDef = barDef;
            this.runtime = runtime;
        }

        @Override public long marrowItemHash() { return itemHash; }
        @Override public boolean marrowCanSweep() { return false; }

        @Override
        public InteractionResult useOn(UseOnContext ctx) {
            if (runtime == null) return super.useOn(ctx);
            Level level = ctx.getLevel();
            if (level.isClientSide()) {
                return (itemFlags & ItemDef88.ITEM_CONSUME_USE_ON_CLIENT) != 0
                    ? InteractionResult.CONSUME : super.useOn(ctx);
            }
            if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
                Player player = ctx.getPlayer();
                BlockPos pos = ctx.getClickedPos();
                ItemStack stack = ctx.getItemInHand();
                BlockState state = level.getBlockState(pos);
                Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
                Mc264Adapter.refreshActingPlayer(player);
                HostCoreRuntime.EventHitSnapshot prevHit =
                    Mc264BlockOps.stageHit(runtime, pos, ctx.getClickLocation(), ctx.isInside());
                boolean handled;
                try {
                    handled = runtime.dispatchItemAction(
                        player != null ? player.getId() : 0L,
                        Mc264Adapter.dimensionId(level),
                        pos.getX(), pos.getY(), pos.getZ(),
                        ctx.getClickedFace().get3DDataValue(),
                        Block.getId(state),
                        ctx.getHand().ordinal(),
                        player != null && player.isShiftKeyDown(),
                        itemHash,
                        stack != null ? stack.getCount() : 0,
                        stack,
                        false,
                        player != null && player.isCreative(),
                        blockHash);
                } finally {
                    runtime.popEventHit(prevHit);
                }
                if (handled) return InteractionResult.SUCCESS_SERVER;
            }
            return super.useOn(ctx);
        }

        @Override
        public InteractionResult use(Level level, Player player, InteractionHand hand) {
            if (runtime != null && player != null && !level.isClientSide()
                && (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
                Mc264Adapter.refreshActingPlayer(player);
                BlockPos pos = player.blockPosition();
                ItemStack stack = player.getItemInHand(hand);
                boolean handled = runtime.dispatchItemAction(
                    player.getId(), Mc264Adapter.dimensionId(level),
                    pos.getX(), pos.getY(), pos.getZ(), -1, 0,
                    hand.ordinal(), player.isShiftKeyDown(), itemHash,
                    stack.getCount(), stack, true, player.isCreative());
                if (handled) return InteractionResult.SUCCESS_SERVER;
            }
            return super.use(level, player, hand);
        }

        @Override
        public Component getName(ItemStack stack) {
            Component dyn = Mc264ItemComponents.resolveDynamicName(runtime, stack, itemHash);
            return dyn != null ? dyn : super.getName(stack);
        }

        @Override public boolean isBarVisible(ItemStack s) { return barVisible(s, barDef, super.isBarVisible(s)); }
        @Override public int getBarWidth(ItemStack s) { return barWidth(s, barDef, super.getBarWidth(s)); }
        @Override public int getBarColor(ItemStack s) { return barColor(s, barDef, super.getBarColor(s)); }

        @Override
        public boolean overrideOtherStackedOnMe(ItemStack self, ItemStack other, Slot slot, ClickAction action, Player player, SlotAccess access) {
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, access, itemHash, true);
        }

        @Override
        public boolean overrideStackedOnOther(ItemStack self, Slot slot, ClickAction action, Player player) {
            ItemStack other = slot != null ? slot.getItem() : ItemStack.EMPTY;
            return Mc264ItemComponents.dispatchStackClick(runtime, self, other, slot, action, player, null, itemHash, false);
        }

        @Override
        public void onCraftedBy(ItemStack stack, Player player) {
            super.onCraftedBy(stack, player);
            if (runtime != null) Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash);
        }
    }
}