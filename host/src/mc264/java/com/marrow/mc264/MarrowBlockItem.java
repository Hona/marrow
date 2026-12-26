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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Typed Minecraft {@code 26.4.1} {@link BlockItem} subclass for a Marrow-registered block. */
public class MarrowBlockItem extends BlockItem {
    private static final ThreadLocal<Integer> PENDING_CLICKED_FACE = new ThreadLocal<>();
    private static final ThreadLocal<Integer> PLACE_DEPTH = new ThreadLocal<>();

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

    boolean isNoBlockTransform() { return this.noBlockTransform; }
    boolean isUprightSpearHold() { return this.uprightSpearHold; }
    boolean isIndestructibleAtOne() {
        int ov = this.indestructibleOverride;
        return ov >= 0 ? ov != 0 : this.defaultIndestructibleAtOne;
    }

    public MarrowBlockItem(int defId, Block block, Item.Properties properties) {
        this(defId, 0, block, properties, null);
    }

    public MarrowBlockItem(
        int defId,
        int itemFlags,
        Block block,
        Item.Properties properties,
        HostCoreRuntime runtime
    ) {
        this(defId, itemFlags, block, properties, runtime,
            (itemFlags & ItemDef88.ITEM_NO_CONTAINER_NEST) == 0
                && !(block instanceof net.minecraft.world.level.block.ShulkerBoxBlock),
            0, null);
    }

    public MarrowBlockItem(
        int defId,
        int itemFlags,
        Block block,
        Item.Properties properties,
        HostCoreRuntime runtime,
        boolean canNestInContainers,
        int continuousUseTicks,
        ItemUseAnimation useAnimOverride
    ) {
        this(defId, itemFlags, block, properties, runtime, canNestInContainers, continuousUseTicks, useAnimOverride, null);
    }

    public MarrowBlockItem(
        int defId,
        int itemFlags,
        Block block,
        Item.Properties properties,
        HostCoreRuntime runtime,
        boolean canNestInContainers,
        int continuousUseTicks,
        ItemUseAnimation useAnimOverride,
        ItemDisplay.BarDef barDef
    ) {
        super(block, properties);
        this.defId = defId;
        this.itemFlags = itemFlags;
        this.runtime = runtime;
        this.canNestInContainers = canNestInContainers;
        this.continuousUseTicks = Math.max(0, continuousUseTicks);
        this.useAnimOverride = useAnimOverride;
        this.barDef = barDef;
    }

    /** Zero-based Marrow item definition ID. */
    public int defId() {
        return defId;
    }

    /** {@code MCNT} {@link ItemDef88#flags} bitmask declared by this block item. */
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
        return useAnimOverride != null ? useAnimOverride : super.getUseAnimation(stack);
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
            if (useTicks > 0 && player != null) {
                player.startUsingItem(hand);
                return InteractionResult.CONSUME;
            }
            if ((itemFlags & ItemDef88.ITEM_CONSUME_USE_CLIENT) != 0) {
                return InteractionResult.CONSUME;
            }
            return super.use(level, player, hand);
        }
        if (player == null) {
            return super.use(level, null, hand);
        }
        if (runtime.consumeHandledItemUseOn(player.getId(), hand.ordinal(), level.getGameTime())) {
            return InteractionResult.PASS;
        }
        boolean handled = false;
        if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
            BlockPos pos = player.blockPosition();
            ItemStack stack = player.getItemInHand(hand);
            Mc264Adapter.refreshActingPlayer(player);
            handled = runtime.dispatchItemAction(
                player.getId(),
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                -1, 0, hand.ordinal(),
                player.isShiftKeyDown(),
                itemHash(),
                stack != null ? stack.getCount() : 0,
                stack,
                true,
                player.isCreative()
            );
        }
        if (handled) {
            if (hand == InteractionHand.MAIN_HAND) {
                runtime.recordSuppressedOffhandUse(player.getId(), level.getGameTime());
            }
            if (player instanceof ServerPlayer sp) {
                sp.inventoryMenu.sendAllDataToRemote();
            }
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

    /**
     * Dispatches {@link HostAbi#HOOK_ITEM_ACTION} before placement when clicking a Marrow block
     * (for example sneak-right-clicking a drawer with a trim or drawer block item) or when
     * {@link ItemDef88#ITEM_USE_ON_HOOK} is set. Cancelling the event skips placement and resyncs
     * the client's predicted block and inventory.
     */
    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (ctx == null || runtime == null) {
            return super.useOn(ctx);
        }
        Level level = ctx.getLevel();
        if (level.isClientSide()) {
            if ((itemFlags & ItemDef88.ITEM_CONSUME_USE_ON_CLIENT) != 0) {
                return InteractionResult.CONSUME;
            }
            return super.useOn(ctx);
        }
        if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) != 0L) {
            BlockPos pos = ctx.getClickedPos();
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef
                || (itemFlags & ItemDef88.ITEM_USE_ON_HOOK) != 0) {
                Player player = ctx.getPlayer();
                ItemStack stack = ctx.getItemInHand();
                Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
                int handOrdinal = ctx.getHand().ordinal();
                Mc264Adapter.refreshActingPlayer(player);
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
                if (handled) {
                    if (player != null) {
                        long gt = level.getGameTime();
                        runtime.recordHandledItemUseOn(player.getId(), handOrdinal, gt);
                        if (ctx.getHand() == InteractionHand.MAIN_HAND) {
                            runtime.recordSuppressedOffhandUse(player.getId(), gt);
                        }
                        if (player instanceof ServerPlayer sp && level instanceof ServerLevel sl) {
                            Mc264Adapter.resendInteractState(sp, sl, pos, ctx.getClickedFace());
                        }
                    }
                    return InteractionResult.SUCCESS_SERVER;
                }
            }
        }
        return super.useOn(ctx);
    }

    /**
     * Captures the clicked face across {@link BlockItem#place(BlockPlaceContext)} so synchronous
     * {@code Block.setPlacedBy} receives the real placement face instead of a hardcoded {@code 0}.
     */
    @Override
    public InteractionResult place(BlockPlaceContext ctx) {
        Integer prev = PENDING_CLICKED_FACE.get();
        Integer prevDepth = PLACE_DEPTH.get();
        PLACE_DEPTH.set(prevDepth == null ? 1 : prevDepth.intValue() + 1);
        if (ctx != null && ctx.getClickedFace() != null) {
            PENDING_CLICKED_FACE.set(ctx.getClickedFace().get3DDataValue());
        } else {
            PENDING_CLICKED_FACE.remove();
        }
        try {
            return super.place(ctx);
        } finally {
            if (prevDepth != null && prevDepth.intValue() > 0) {
                PLACE_DEPTH.set(prevDepth);
            } else {
                PLACE_DEPTH.remove();
            }
            if (prev != null) {
                PENDING_CLICKED_FACE.set(prev);
            } else {
                PENDING_CLICKED_FACE.remove();
            }
        }
    }

    /** Returns {@code true} while the current thread is executing {@link #place(BlockPlaceContext)}. */
    static boolean isInsideBlockItemPlace() {
        Integer d = PLACE_DEPTH.get();
        return d != null && d.intValue() > 0;
    }

    /** Consumes and returns the pending clicked face ({@code 0..5}) on this thread, or {@code -1}. */
    static int consumePendingClickedFace() {
        Integer face = PENDING_CLICKED_FACE.get();
        if (face == null) {
            return -1;
        }
        PENDING_CLICKED_FACE.remove();
        return face.intValue();
    }
}
