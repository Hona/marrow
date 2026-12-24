package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Xxh64;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Typed Minecraft {@code 26.4.1} {@link BlockItem} subclass for a Marrow-registered block. */
public class MarrowBlockItem extends BlockItem {
    private static final ThreadLocal<Integer> PENDING_CLICKED_FACE = new ThreadLocal<>();

    private final int defId;
    private final int itemFlags;
    private final HostCoreRuntime runtime;
    private long cachedItemHash;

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
        super(block, properties);
        this.defId = defId;
        this.itemFlags = itemFlags;
        this.runtime = runtime;
    }

    /** Zero-based Marrow item definition ID. */
    public int defId() {
        return defId;
    }

    /** {@code MCNT} {@link ItemDef88#flags} bitmask declared by this block item. */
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
        if (ctx != null && ctx.getClickedFace() != null) {
            PENDING_CLICKED_FACE.set(ctx.getClickedFace().get3DDataValue());
        } else {
            PENDING_CLICKED_FACE.remove();
        }
        try {
            return super.place(ctx);
        } finally {
            if (prev != null) {
                PENDING_CLICKED_FACE.set(prev);
            } else {
                PENDING_CLICKED_FACE.remove();
            }
        }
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
