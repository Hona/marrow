package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.WorldEventGate;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Minimal typed Minecraft {@code 26.4.1} subclasses of vanilla block classes backing {@code MBLB}
 * {@link McntDefs.BlockBase} entries. Each subclass preserves vanilla placement, connections,
 * waterlogging, collision, and redstone behaviour while forwarding Marrow's block event hooks.
 */
public final class MarrowBlockBases {
    /** Common identity interface implemented by {@link MarrowBlock} and all vanilla-base subclasses. */
    public interface MarrowBlockRef {
        /** Zero-based Marrow content definition ID. */
        int defId();

        /** One-based wire definition ID carried in {@code EventRecord} payloads. */
        int wireDefId();
    }

    private MarrowBlockBases() {}

    /** Applies vanilla-expected {@link BlockBehaviour.Properties} defaults for {@code kind}. */
    static void applyBaseProperties(int kind, BlockBehaviour.Properties props) {
        switch (kind) {
            case McntDefs.BLOCK_BASE_WALL, McntDefs.BLOCK_BASE_FENCE_GATE -> props.forceSolidOn();
            case McntDefs.BLOCK_BASE_PANE, McntDefs.BLOCK_BASE_TRAPDOOR -> props.noOcclusion();
            case McntDefs.BLOCK_BASE_DOOR -> props.noOcclusion().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_BUTTON, McntDefs.BLOCK_BASE_PRESSURE_PLATE ->
                props.noCollision().pushReaction(PushReaction.POPPED);
            default -> {}
        }
    }

    /** Picks a vanilla {@link BlockSetType} from the block's tool mask and minimum tool tier. */
    static BlockSetType blockSetTypeFor(McntDefs.BlockDef bd) {
        if (bd.isWoodLike()) {
            return BlockSetType.DEFAULT_WOOD;
        }
        int kind = bd.base().kind();
        if ((kind == McntDefs.BLOCK_BASE_DOOR || kind == McntDefs.BLOCK_BASE_TRAPDOOR)
            && (bd.toolKindMask() & McntDefs.TOOL_PICKAXE) != 0
            && bd.minToolTier() >= 2) {
            return BlockSetType.IRON;
        }
        return BlockSetType.STONE;
    }

    /** Picks a vanilla {@link WoodType} for {@link FenceGateBlock}. */
    static WoodType woodTypeFor(McntDefs.BlockDef bd) {
        return WoodType.OAK;
    }

    /** Instantiates the vanilla-base {@link Block} subclass for {@code bd}. */
    static Block create(
        McntDefs.BlockDef bd,
        BlockBehaviour.Properties props,
        BlockState stairBaseState,
        HostCoreRuntime runtime
    ) {
        int defId = bd.defId();
        int kind = bd.base().kind();
        // Door, trapdoor, button, pressure plate, and fence gate constructors overwrite props.sound(...)
        // with their BlockSetType/WoodType sound set. Keep an explicit non-default BlockSound instead,
        // while leaving default (STONE = 0) blocks on their existing BlockSetType/WoodType sound.
        Optional<ResourceKey<BlockSoundSet>> soundOverride = bd.sound() != McntDefs.BLOCK_SOUND_STONE
            ? Optional.of(Mc264Adapter.resolveBlockSound(bd.sound()))
            : null;
        return switch (kind) {
            case McntDefs.BLOCK_BASE_STAIRS -> {
                if (stairBaseState == null) {
                    throw new IllegalStateException("Stairs block '" + bd.id() + "' missing resolved base state");
                }
                yield new MarrowStairBlock(defId, stairBaseState, props, runtime);
            }
            case McntDefs.BLOCK_BASE_SLAB -> new MarrowSlabBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_WALL -> new MarrowWallBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_FENCE -> new MarrowFenceBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_FENCE_GATE ->
                new MarrowFenceGateBlock(defId, woodTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_PANE -> new MarrowPaneBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_DOOR ->
                new MarrowDoorBlock(defId, blockSetTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_TRAPDOOR ->
                new MarrowTrapDoorBlock(defId, blockSetTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_BUTTON -> {
                BlockSetType setType = blockSetTypeFor(bd);
                int ticks = setType == BlockSetType.DEFAULT_WOOD ? 30 : 20;
                yield new MarrowButtonBlock(defId, setType, ticks, props, runtime, soundOverride);
            }
            case McntDefs.BLOCK_BASE_PRESSURE_PLATE ->
                new MarrowPressurePlateBlock(defId, blockSetTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_PILLAR -> new MarrowPillarBlock(defId, props, runtime);
            default -> throw new IllegalArgumentException("Unsupported MBLB block base kind " + kind + " for '" + bd.id() + "'");
        };
    }

    static boolean fireInteract(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        BlockHitResult hit,
        int hand,
        ItemStack stack
    ) {
        if (runtime == null) {
            return false;
        }
        int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        HostCoreRuntime.EventHitSnapshot prevHit = level.isClientSide() ? null : Mc264BlockOps.stageHit(runtime, pos, hit);
        int rc;
        try {
            rc = runtime.onBlockEvent(
                level.isClientSide(),
                false,
                HostAbi.EV_BLOCK_INTERACT,
                player != null ? player.getId() : 0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                hit.getDirection().get3DDataValue(),
                state != null ? state : self,
                hand,
                player != null && player.isShiftKeyDown(),
                stack,
                flags
            );
        } finally {
            if (!level.isClientSide()) {
                runtime.popEventHit(prevHit);
            }
        }
        if ((rc & MarrowBlock.INTERACT_CANCEL_MASK) != 0) {
            if (!level.isClientSide() && player != null) {
                long gt = level.getGameTime();
                if (stack != null && !stack.isEmpty()) {
                    runtime.recordHandledItemUseOn(player.getId(), hand, gt);
                }
                if (hand == 0) {
                    runtime.recordSuppressedOffhandUse(player.getId(), gt);
                }
            }
            return true;
        }
        return false;
    }

    static void firePlaced(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        LivingEntity placer,
        ItemStack stack
    ) {
        int face = MarrowBlock.resolvePlacedFace(state);
        if (runtime == null) {
            return;
        }
        int flags = (placer instanceof Player p && p.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_PLACE,
            placer != null ? placer.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            face,
            state != null ? state : self,
            0,
            placer != null && placer.isShiftKeyDown(),
            stack,
            flags
        );
    }

    static void firePlayerBreak(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player
    ) {
        if (runtime == null) {
            return;
        }
        int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        if (player != null && state != null && player.hasCorrectToolForDrops(state)) {
            flags |= WorldEventGate.EV_FLAG_CAN_HARVEST;
        }
        runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_BREAK,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            state != null ? state : self,
            0,
            player != null && player.isShiftKeyDown(),
            player != null ? player.getMainHandItem() : ItemStack.EMPTY,
            flags
        );
    }

    static boolean suppressPlayerDestroy(
        HostCoreRuntime runtime,
        Block self,
        ServerLevel level,
        ServerPlayer player,
        BlockPos pos
    ) {
        if (runtime != null && pos != null
            && runtime.shouldSuppressPlayerDestroyDrops(
                level, WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()))) {
            if (player != null) {
                player.awardStat(Stats.BLOCK_MINED.get(self));
                player.causeFoodExhaustion(0.005f);
            }
            return true;
        }
        return false;
    }

    static void fireRemoved(HostCoreRuntime runtime, Block self, ServerLevel level, BlockPos pos) {
        if (runtime == null) {
            return;
        }
        runtime.onBlockEvent(
            false, true, HostAbi.EV_BLOCK_BREAK, 0L,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            0, self, 0, false, ItemStack.EMPTY
        );
    }

    static void fireNeighbor(HostCoreRuntime runtime, Block self, Level level, BlockPos pos) {
        if (runtime == null || level.isClientSide()) {
            return;
        }
        runtime.onBlockEvent(
            false, false, HostAbi.EV_NEIGHBOR_CHANGED, 0L,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            0, self, 0, false, ItemStack.EMPTY
        );
    }

    static final class MarrowStairBlock extends StairBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        MarrowStairBlock(int defId, BlockState baseState, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(baseState, props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowSlabBlock extends SlabBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        MarrowSlabBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowWallBlock extends WallBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        MarrowWallBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowFenceBlock extends FenceBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        MarrowFenceBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowFenceGateBlock extends FenceGateBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowFenceGateBlock(int defId, WoodType woodType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(woodType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowPaneBlock extends IronBarsBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        MarrowPaneBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowDoorBlock extends DoorBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowDoorBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowTrapDoorBlock extends TrapDoorBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowTrapDoorBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowButtonBlock extends ButtonBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowButtonBlock(int defId, BlockSetType setType, int ticks, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, ticks, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowPressurePlateBlock extends PressurePlateBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowPressurePlateBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }

    static final class MarrowPillarBlock extends RotatedPillarBlock implements MarrowBlockRef {
        private final int defId;
        private final HostCoreRuntime runtime;
        MarrowPillarBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
    }
}
