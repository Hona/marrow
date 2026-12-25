package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.Xxh64;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Typed Minecraft {@code 26.4.1} item subclass backing a Marrow-registered item definition. */
public class MarrowItem extends Item {
    private final int defId;
    private final int itemFlags;
    private final HostCoreRuntime runtime;
    private final boolean canNestInContainers;
    private final int continuousUseTicks;
    private final ItemUseAnimation useAnimOverride;
    private final ItemDisplay.BarDef barDef;
    private volatile int useDurationOverride = -1;
    private volatile boolean runtimeEnabled = true;
    /** 0 = static default, 1 = force allow, 2 = force deny. */
    private volatile byte containerNestOverride;
    private volatile boolean noReequipAnim;
    private volatile boolean noBreakReset;
    private volatile boolean noBlockTransform;
    private volatile boolean uprightSpearHold;
    private volatile boolean defaultIndestructibleAtOne;
    private volatile int indestructibleOverride = -1;
    private volatile boolean canSweep;
    private volatile boolean explicitStartUse;
    private long cachedItemHash;

    void setNoReequipAnim(boolean noReequipAnim) {
        this.noReequipAnim = noReequipAnim;
    }

    /** Returns {@code true} when {@code MITX_FLAG_NO_REEQUIP_ANIM} suppresses same-item re-equip bob. */
    public boolean isNoReequipAnim() {
        return this.noReequipAnim;
    }

    void setNoBreakReset(boolean noBreakReset) {
        this.noBreakReset = noBreakReset;
    }

    /** Returns {@code true} when {@code MITX_FLAG_NO_BREAK_RESET} keeps mining progress across component updates. */
    public boolean isNoBreakReset() {
        return this.noBreakReset;
    }

    void setExtraRenderAndDurabilityFlags(boolean noBlockTransform, boolean uprightSpearHold, boolean indestructibleAtOne) {
        this.noBlockTransform = noBlockTransform;
        this.uprightSpearHold = uprightSpearHold;
        this.defaultIndestructibleAtOne = indestructibleAtOne;
        if (indestructibleAtOne) {
            Mc264EntityTraits.noteIndestructibleItemRegistered();
        }
    }

    void setCombatFlags(boolean canSweep, boolean explicitStartUse) {
        this.canSweep = canSweep;
        this.explicitStartUse = explicitStartUse;
    }
    boolean isCanSweep() { return this.canSweep; }
    boolean isExplicitStartUse() { return this.explicitStartUse; }
    boolean isNoBlockTransform() { return this.noBlockTransform; }
    boolean isUprightSpearHold() { return this.uprightSpearHold; }
    boolean isIndestructibleAtOne() {
        int ov = this.indestructibleOverride;
        return ov >= 0 ? ov != 0 : this.defaultIndestructibleAtOne;
    }

    public MarrowItem(int defId, Item.Properties properties, HostCoreRuntime runtime) {
        this(defId, 0, properties, runtime);
    }

    public MarrowItem(int defId, int itemFlags, Item.Properties properties, HostCoreRuntime runtime) {
        this(defId, itemFlags, properties, runtime, (itemFlags & ItemDef88.ITEM_NO_CONTAINER_NEST) == 0, 0, null);
    }

    public MarrowItem(
        int defId,
        int itemFlags,
        Item.Properties properties,
        HostCoreRuntime runtime,
        boolean canNestInContainers,
        int continuousUseTicks,
        ItemUseAnimation useAnimOverride
    ) {
        this(defId, itemFlags, properties, runtime, canNestInContainers, continuousUseTicks, useAnimOverride, null);
    }

    public MarrowItem(
        int defId,
        int itemFlags,
        Item.Properties properties,
        HostCoreRuntime runtime,
        boolean canNestInContainers,
        int continuousUseTicks,
        ItemUseAnimation useAnimOverride,
        ItemDisplay.BarDef barDef
    ) {
        super(properties);
        this.defId = defId;
        this.itemFlags = itemFlags;
        this.runtime = runtime;
        this.canNestInContainers = canNestInContainers;
        this.continuousUseTicks = Math.max(0, continuousUseTicks);
        this.useAnimOverride = useAnimOverride;
        this.barDef = barDef;
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
    }

    /** {@code MCNT} {@link ItemDef88#flags} bitmask declared by this item. */
    public int itemFlags() {
        return itemFlags;
    }

    long itemHash() {
        long h = cachedItemHash;
        if (h == 0L) {
            Identifier id = BuiltInRegistries.ITEM.getKey(this);
            if (id != null) {
                h = Xxh64.hash(id.toString());
                cachedItemHash = h;
            }
        }
        return h;
    }

    @Override
    public boolean canFitInsideContainerItems() {
        byte ov = this.containerNestOverride;
        if (ov == 1) return true;
        if (ov == 2) return false;
        return canNestInContainers;
    }

    byte containerNestOverride() {
        return this.containerNestOverride;
    }

    @Override
    public Component getName(ItemStack stack) {
        Component dyn = Mc264ItemComponents.resolveDynamicName(runtime, stack, itemHash());
        return dyn != null ? dyn : super.getName(stack);
    }

    @Override
    public boolean overrideOtherStackedOnMe(
        ItemStack self,
        ItemStack other,
        Slot slot,
        ClickAction action,
        Player player,
        SlotAccess carriedAccess
    ) {
        return Mc264ItemComponents.dispatchStackClick(
            runtime, self, other, slot, action, player, carriedAccess, itemHash(), true);
    }

    @Override
    public boolean overrideStackedOnOther(
        ItemStack self,
        Slot slot,
        ClickAction action,
        Player player
    ) {
        ItemStack other = slot != null ? slot.getItem() : ItemStack.EMPTY;
        return Mc264ItemComponents.dispatchStackClick(
            runtime, self, other, slot, action, player, null, itemHash(), false);
    }

    @Override
    public boolean isBarVisible(ItemStack stack) {
        if (Mc264ItemComponents.readCustomBar(stack) >= 0) {
            return true;
        }
        if (barDef != null && barDef.visMode() != ItemDisplay.BAR_VIS_NONE) {
            return Mc264ItemDisplay.isBarVisible(stack, barDef);
        }
        return super.isBarVisible(stack);
    }

    @Override
    public int getBarWidth(ItemStack stack) {
        int bar = Mc264ItemComponents.readCustomBar(stack);
        if (bar >= 0) {
            return bar >>> 24;
        }
        if (barDef != null && barDef.visMode() != ItemDisplay.BAR_VIS_NONE) {
            return Mc264ItemDisplay.getBarWidth(stack, barDef);
        }
        return super.getBarWidth(stack);
    }

    @Override
    public int getBarColor(ItemStack stack) {
        int bar = Mc264ItemComponents.readCustomBar(stack);
        if (bar >= 0) {
            return bar & 0x00FF_FFFF;
        }
        if (barDef != null && barDef.visMode() != ItemDisplay.BAR_VIS_NONE) {
            return Mc264ItemDisplay.getBarColor(stack, barDef);
        }
        return super.getBarColor(stack);
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return Mc264ItemDisplay.isFoil(stack, barDef) || super.isFoil(stack);
    }

    private int effectiveUseTicks() {
        int ov = this.useDurationOverride;
        return ov >= 0 ? ov : continuousUseTicks;
    }

    void setRuntimeProps(int mask, int useTicks, boolean enabled) {
        if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_USE_DURATION) != 0) {
            this.useDurationOverride = useTicks < 0 ? -1 : useTicks;
        }
        if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_ENABLED) != 0) {
            this.runtimeEnabled = enabled;
        }
        if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_ALLOW_CONTAINER_NEST) != 0) {
            this.containerNestOverride = 1;
        } else if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_DENY_CONTAINER_NEST) != 0) {
            this.containerNestOverride = 2;
        } else if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_RESET_CONTAINER_NEST) != 0) {
            this.containerNestOverride = 0;
        }
        if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_ON) != 0) {
            this.indestructibleOverride = 1;
            Mc264EntityTraits.noteIndestructibleItemRegistered();
        } else if ((mask & com.marrow.hostcore.PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_OFF) != 0) {
            this.indestructibleOverride = 0;
        }
    }

    void resetRuntimeProps() {
        this.useDurationOverride = -1;
        this.runtimeEnabled = true;
        this.containerNestOverride = 0;
        this.indestructibleOverride = -1;
    }

    @Override
    public boolean isEnabled(net.minecraft.world.flag.FeatureFlagSet enabledFeatures) {
        return runtimeEnabled && super.isEnabled(enabledFeatures);
    }

    @Override
    public void onCraftedBy(ItemStack stack, Player player) {
        super.onCraftedBy(stack, player);
        Mc264WorldOps.onItemCraftedBy(runtime, stack, player, itemHash());
    }

    @Override
    public int getUseDuration(ItemStack stack, LivingEntity entity) {
        int ov = this.useDurationOverride;
        if (ov >= 0) {
            return ov;
        }
        return continuousUseTicks > 0 ? continuousUseTicks : super.getUseDuration(stack, entity);
    }

    @Override
    public ItemUseAnimation getUseAnimation(ItemStack stack) {
        if (useAnimOverride == ItemUseAnimation.CROSSBOW && stack != null
            && net.minecraft.world.item.CrossbowItem.isCharged(stack)) {
            return ItemUseAnimation.NONE;
        }
        return useAnimOverride != null ? useAnimOverride : super.getUseAnimation(stack);
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseDuration) {
        super.onUseTick(level, entity, stack, remainingUseDuration);
        Mc264ItemComponents.dispatchUseLifecycle(
            runtime, level, entity, stack, itemHash(),
            HostCoreRuntime.EV_FLAG_ITEM_USE_TICK, remainingUseDuration);
    }

    @Override
    public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
        boolean handled = Mc264ItemComponents.dispatchUseLifecycle(
            runtime, level, entity, stack, itemHash(),
            HostCoreRuntime.EV_FLAG_ITEM_RELEASE_USE, timeLeft);
        return handled || super.releaseUsing(stack, level, entity, timeLeft);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (runtime == null) {
            return InteractionResult.PASS;
        }
        Level level = ctx.getLevel();
        if (level.isClientSide()) {
            // CONSUME is InteractionResult.Success(SwingSource.NONE): MultiPlayerGameMode.useItemOn
            // still transmits ServerboundUseItemOnPacket, while Minecraft.startUseItem stops before
            // swinging prematurely, calling useItem(MAIN_HAND), or falling through to OFF_HAND.
            return (itemFlags & ItemDef88.ITEM_CONSUME_USE_ON_CLIENT) != 0
                ? InteractionResult.CONSUME
                : super.useOn(ctx);
        }
        Player player = ctx.getPlayer();
        BlockPos pos = ctx.getClickedPos();
        ItemStack stack = ctx.getItemInHand();
        BlockState state = level.getBlockState(pos);
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        int handOrdinal = ctx.getHand().ordinal();
        if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
            Mc264Adapter.refreshActingPlayer(player);
        }
        HostCoreRuntime.EventHitSnapshot prevHit = Mc264BlockOps.stageHit(runtime, pos, ctx.getClickLocation(), ctx.isInside());
        boolean handled;
        try {
            handled = runtime.dispatchItemAction(
                player != null ? player.getId() : 0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                ctx.getClickedFace().get3DDataValue(),
                Block.getId(state),
                handOrdinal,
                player != null && player.isShiftKeyDown(),
                itemHash(),
                stack != null ? stack.getCount() : 0,
                stack,
                false,
                player != null && player.isCreative(),
                blockHash
            );
        } finally {
            runtime.popEventHit(prevHit);
        }
        if (handled && player != null) {
            long gt = level.getGameTime();
            runtime.recordHandledItemUseOn(player.getId(), handOrdinal, gt);
            if (ctx.getHand() == InteractionHand.MAIN_HAND) {
                runtime.recordSuppressedOffhandUse(player.getId(), gt);
            }
            syncInventory(player);
        }
        return handled ? InteractionResult.SUCCESS_SERVER : super.useOn(ctx);
    }

    @Override
    public InteractionResult interactLivingEntity(
        ItemStack stack,
        Player player,
        LivingEntity target,
        InteractionHand hand
    ) {
        if (runtime != null && player != null && !player.level().isClientSide()) {
            InteractionResult res = Mc264EntityInspect.onItemInteractLivingEntity(stack, player, target, hand);
            if (res != null) {
                return res;
            }
        }
        return super.interactLivingEntity(stack, player, target, hand);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        int useTicks = effectiveUseTicks();
        if (runtime == null) {
            if (useTicks > 0 && player != null) {
                player.startUsingItem(hand);
                return InteractionResult.CONSUME;
            }
            return super.use(level, player, hand);
        }
        if (level.isClientSide()) {
            if (useTicks > 0 && !explicitStartUse && player != null) {
                player.startUsingItem(hand);
                return InteractionResult.CONSUME;
            }
            if ((itemFlags & ItemDef88.ITEM_CONSUME_USE_CLIENT) != 0) {
                return InteractionResult.CONSUME;
            }
            return super.use(level, player, hand);
        }
        if (player != null && runtime.consumeHandledItemUseOn(player.getId(), hand.ordinal(), level.getGameTime())) {
            return InteractionResult.PASS;
        }
        if (player == null) {
            return super.use(level, null, hand);
        }
        BlockPos pos = player.blockPosition();
        ItemStack stack = player.getItemInHand(hand);
        if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
            Mc264Adapter.refreshActingPlayer(player);
        }
        boolean handled = runtime.dispatchItemAction(
            player.getId(),
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            -1,
            0,
            hand.ordinal(),
            player.isShiftKeyDown(),
            itemHash(),
            stack != null ? stack.getCount() : 0,
            stack,
            true,
            player.isCreative()
        );
        if (handled) {
            if (hand == InteractionHand.MAIN_HAND) {
                runtime.recordSuppressedOffhandUse(player.getId(), level.getGameTime());
            }
            syncInventory(player);
        }
        if (explicitStartUse) {
            if (player.isUsingItem()) {
                return InteractionResult.CONSUME;
            }
            return handled ? InteractionResult.SUCCESS_SERVER : super.use(level, player, hand);
        }
        if (handled) {
            if (useTicks > 0) {
                player.startUsingItem(hand);
                return InteractionResult.CONSUME;
            }
            return InteractionResult.SUCCESS_SERVER;
        }
        if (useTicks > 0) {
            player.startUsingItem(hand);
            return InteractionResult.CONSUME;
        }
        return super.use(level, player, hand);
    }

    /**
     * Resyncs a server player's full inventory menu after a handled {@link HostAbi#HOOK_ITEM_ACTION}
     * so client-predicted {@code Equippable} swaps or suppressed fallthrough uses are discarded,
     * matching {@link MarrowBlockItem#use} and {@link Mc264Adapter#onBeforeUseItem}.
     */
    private static void syncInventory(Player player) {
        if (player instanceof ServerPlayer sp && sp.inventoryMenu != null) {
            sp.inventoryMenu.sendAllDataToRemote();
        }
    }
}
