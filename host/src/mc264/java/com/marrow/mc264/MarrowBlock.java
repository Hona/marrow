package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.WorldEventGate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Typed Minecraft {@code 26.4.1} block subclass backing a Marrow-registered block definition.
 *
 * <p>Compiled directly against unobfuscated {@code 26.4.1} on JDK 25: zero runtime bytecode
 * emission, zero {@code MVMAP}, and zero reflection.
 */
public final class MarrowBlock extends Block implements WorldlyContainerHolder {
    /** Custom {@code active} boolean property backing {@link McntDefs#STATE_ACTIVE}. */
    public static final BooleanProperty ACTIVE = BooleanProperty.create("active");
    /** Custom {@code tier} integer property ({@code 0..3}) backing {@link McntDefs#STATE_TIER}. */
    public static final IntegerProperty TIER = IntegerProperty.create("tier", 0, 3);

    private final int defId;
    private final int wireDefId;
    private final int stateBits;
    private final boolean signalSource;
    private volatile boolean dynamicSignalSource;
    private final VoxelShape outlineShape;
    private final VoxelShape collisionShape;
    private final HostCoreRuntime runtime;

    public MarrowBlock(
        int defId,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        HostCoreRuntime runtime
    ) {
        this(defId, 0, properties, signalSource, outlineShape, collisionShape, runtime);
    }

    public MarrowBlock(
        int defId,
        int stateBits,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        HostCoreRuntime runtime
    ) {
        // Assign before super() (JDK 25 JEP 513) because Block.<init> invokes createBlockStateDefinition.
        this.stateBits = stateBits;
        super(properties);
        this.defId = defId;
        this.wireDefId = defId + 1;
        this.signalSource = signalSource;
        this.outlineShape = outlineShape != null ? outlineShape : Shapes.block();
        this.collisionShape = collisionShape != null ? collisionShape : this.outlineShape;
        this.runtime = runtime;
        if (stateBits != 0) {
            BlockState def = this.stateDefinition.any();
            if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
                def = def.setValue(BlockStateProperties.FACING, Direction.NORTH);
            } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
                def = def.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
            }
            if ((stateBits & McntDefs.STATE_LIT) != 0) {
                def = def.setValue(BlockStateProperties.LIT, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_TIER) != 0) {
                def = def.setValue(TIER, 0);
            }
            if ((stateBits & McntDefs.STATE_AXIS) != 0) {
                def = def.setValue(BlockStateProperties.AXIS, Direction.Axis.Y);
            }
            if ((stateBits & McntDefs.STATE_OPEN) != 0) {
                def = def.setValue(BlockStateProperties.OPEN, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_POWERED) != 0) {
                def = def.setValue(BlockStateProperties.POWERED, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_WATERLOGGED) != 0) {
                def = def.setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_ACTIVE) != 0) {
                def = def.setValue(ACTIVE, Boolean.FALSE);
            }
            this.registerDefaultState(def);
        }
    }

    /** {@code MCNT} {@code BlockDef.stateBits} bitmask declared by this block. */
    public int stateBits() {
        return stateBits;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            builder.add(BlockStateProperties.FACING);
        } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
            builder.add(BlockStateProperties.HORIZONTAL_FACING);
        }
        if ((stateBits & McntDefs.STATE_LIT) != 0) {
            builder.add(BlockStateProperties.LIT);
        }
        if ((stateBits & McntDefs.STATE_TIER) != 0) {
            builder.add(TIER);
        }
        if ((stateBits & McntDefs.STATE_AXIS) != 0) {
            builder.add(BlockStateProperties.AXIS);
        }
        if ((stateBits & McntDefs.STATE_OPEN) != 0) {
            builder.add(BlockStateProperties.OPEN);
        }
        if ((stateBits & McntDefs.STATE_POWERED) != 0) {
            builder.add(BlockStateProperties.POWERED);
        }
        if ((stateBits & McntDefs.STATE_WATERLOGGED) != 0) {
            builder.add(BlockStateProperties.WATERLOGGED);
        }
        if ((stateBits & McntDefs.STATE_ACTIVE) != 0) {
            builder.add(ACTIVE);
        }
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        BlockState state = this.defaultBlockState();
        if (ctx == null || stateBits == 0) {
            return state;
        }
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            state = state.setValue(BlockStateProperties.FACING, ctx.getNearestLookingDirection().getOpposite());
        } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
            state = state.setValue(BlockStateProperties.HORIZONTAL_FACING, ctx.getHorizontalDirection().getOpposite());
        }
        if ((stateBits & McntDefs.STATE_AXIS) != 0) {
            state = state.setValue(BlockStateProperties.AXIS, ctx.getClickedFace().getAxis());
        }
        return state;
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
    }

    /** One-based wire definition ID carried in {@code EventRecord} payloads. */
    public int wireDefId() {
        return wireDefId;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return outlineShape;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return collisionShape;
    }

    /** Marks this block type as a redstone signal source after a live {@code redstone_set} call. */
    public void markDynamicSignalSource() {
        this.dynamicSignalSource = true;
    }

    private int emittedSignal(BlockGetter level, BlockPos pos) {
        if (runtime == null || !(level instanceof Level lvl) || pos == null) {
            return 0;
        }
        return runtime.getEmittedRedstone(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    protected boolean isSignalSource(BlockState state) {
        return signalSource || dynamicSignalSource;
    }

    @Override
    protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        return emittedSignal(level, pos);
    }

    @Override
    protected int getDirectSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        return emittedSignal(level, pos);
    }

    @Override
    protected int ownSignal(BlockState state, BlockGetter level, BlockPos pos) {
        return emittedSignal(level, pos);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        if (runtime != null && !level.isClientSide()) {
            runtime.publishRedstoneSignal(
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                level.getBestOwnOrNeighbourSignal(pos)
            );
        }
    }

    @Override
    protected InteractionResult useWithoutItem(
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        BlockHitResult hit
    ) {
        if (runtime == null) {
            return InteractionResult.PASS;
        }
        int rc = runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_INTERACT,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            hit.getDirection().get3DDataValue(),
            this,
            0,
            player != null && player.isShiftKeyDown(),
            ItemStack.EMPTY
        );
        return rc != 0 ? InteractionResult.SUCCESS : InteractionResult.PASS;
    }

    @Override
    protected InteractionResult useItemOn(
        ItemStack stack,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        InteractionHand hand,
        BlockHitResult hit
    ) {
        if (runtime == null) {
            return InteractionResult.TRY_WITH_EMPTY_HAND;
        }
        int rc = runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_INTERACT,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            hit.getDirection().get3DDataValue(),
            this,
            hand.ordinal(),
            player != null && player.isShiftKeyDown(),
            stack
        );
        return rc != 0 ? InteractionResult.SUCCESS : InteractionResult.TRY_WITH_EMPTY_HAND;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (runtime == null) {
            return;
        }
        runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_PLACE,
            placer != null ? placer.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            this,
            0,
            placer != null && placer.isShiftKeyDown(),
            stack
        );
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (runtime != null) {
            int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
            runtime.onBlockEvent(
                level.isClientSide(),
                false,
                HostAbi.EV_BLOCK_BREAK,
                player != null ? player.getId() : 0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                this,
                0,
                player != null && player.isShiftKeyDown(),
                ItemStack.EMPTY,
                flags
            );
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
        super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
        if (runtime != null) {
            int dim = Mc264Adapter.dimensionId(level);
            if (runtime.setEmittedRedstone(dim, pos.getX(), pos.getY(), pos.getZ(), 0) != 0) {
                level.updateNeighborsAt(pos, this, null);
                for (Direction dir : Direction.values()) {
                    BlockPos nb = pos.relative(dir);
                    if (level.hasChunk(nb.getX() >> 4, nb.getZ() >> 4)) {
                        level.updateNeighborsAt(nb, this, null);
                    }
                }
            }
            runtime.publishRedstoneSignal(dim, pos.getX(), pos.getY(), pos.getZ(), 0);
            runtime.onBlockEvent(
                false,
                true,
                HostAbi.EV_BLOCK_BREAK,
                0L,
                dim,
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                this,
                0,
                false,
                ItemStack.EMPTY
            );
        }
    }

    @Override
    protected void neighborChanged(
        BlockState state,
        Level level,
        BlockPos pos,
        Block neighborBlock,
        Orientation orientation,
        boolean movedByPiston
    ) {
        super.neighborChanged(state, level, pos, neighborBlock, orientation, movedByPiston);
        if (runtime != null && !level.isClientSide()) {
            int dim = Mc264Adapter.dimensionId(level);
            int neighborSig = level.getBestNeighborSignal(pos);
            runtime.publishRedstoneSignal(
                dim, pos.getX(), pos.getY(), pos.getZ(), level.getBestOwnOrNeighbourSignal(pos)
            );
            runtime.onBlockEvent(
                false,
                false,
                HostAbi.EV_NEIGHBOR_CHANGED,
                0L,
                dim,
                WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()),
                0,
                this.wireDefId,
                neighborSig & 0x0F,
                0,
                false,
                ItemStack.EMPTY
            );
        }
    }

    @Override
    public WorldlyContainer getContainer(BlockState state, LevelAccessor level, BlockPos pos) {
        return null;
    }
}
