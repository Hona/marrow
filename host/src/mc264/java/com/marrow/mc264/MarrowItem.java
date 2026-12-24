package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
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
    private final HostCoreRuntime runtime;
    private long cachedItemHash;

    public MarrowItem(int defId, Item.Properties properties, HostCoreRuntime runtime) {
        super(properties);
        this.defId = defId;
        this.runtime = runtime;
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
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
            return InteractionResult.PASS;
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
            runtime.recordHandledItemUseOn(player.getId(), handOrdinal, level.getGameTime());
        }
        return handled ? InteractionResult.SUCCESS : InteractionResult.PASS;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (runtime == null || level.isClientSide()) {
            return super.use(level, player, hand);
        }
        if (player != null && runtime.consumeHandledItemUseOn(player.getId(), hand.ordinal(), level.getGameTime())) {
            return InteractionResult.PASS;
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
        return handled ? InteractionResult.SUCCESS : super.use(level, player, hand);
    }
}
