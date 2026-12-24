package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Xxh64;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Typed Minecraft {@code 26.4.1} item subclass backing a Marrow-registered item definition. */
public class MarrowItem extends Item {
    private final int defId;
    private final int itemFlags;
    private final HostCoreRuntime runtime;
    private long cachedItemHash;

    public MarrowItem(int defId, Item.Properties properties, HostCoreRuntime runtime) {
        this(defId, 0, properties, runtime);
    }

    public MarrowItem(int defId, int itemFlags, Item.Properties properties, HostCoreRuntime runtime) {
        super(properties);
        this.defId = defId;
        this.itemFlags = itemFlags;
        this.runtime = runtime;
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
    }

    /** {@code MCNT} {@link ItemDef88#flags} bitmask declared by this item. */
    public int itemFlags() {
        return itemFlags;
    }

    private long itemHash() {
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
                : InteractionResult.PASS;
        }
        Player player = ctx.getPlayer();
        BlockPos pos = ctx.getClickedPos();
        ItemStack stack = ctx.getItemInHand();
        BlockState state = level.getBlockState(pos);
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        int handOrdinal = ctx.getHand().ordinal();
        boolean handled = runtime.dispatchItemAction(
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
        if (handled && player != null) {
            long gt = level.getGameTime();
            runtime.recordHandledItemUseOn(player.getId(), handOrdinal, gt);
            if (ctx.getHand() == InteractionHand.MAIN_HAND) {
                runtime.recordSuppressedOffhandUse(player.getId(), gt);
            }
        }
        return handled ? InteractionResult.SUCCESS_SERVER : InteractionResult.PASS;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (runtime == null) {
            return super.use(level, player, hand);
        }
        if (level.isClientSide()) {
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
            return InteractionResult.SUCCESS_SERVER;
        }
        return super.use(level, player, hand);
    }
}
