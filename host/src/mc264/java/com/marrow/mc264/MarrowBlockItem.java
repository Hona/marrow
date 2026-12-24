package com.marrow.mc264;

import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;

/** Typed Minecraft {@code 26.4.1} {@link BlockItem} subclass for a Marrow-registered block. */
public class MarrowBlockItem extends BlockItem {
    private static final ThreadLocal<Integer> PENDING_CLICKED_FACE = new ThreadLocal<>();

    private final int defId;

    public MarrowBlockItem(int defId, Block block, Item.Properties properties) {
        super(block, properties);
        this.defId = defId;
    }

    /** Zero-based Marrow item definition ID. */
    public int defId() {
        return defId;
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
