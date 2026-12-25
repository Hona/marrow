package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe registration and runtime classes for {@code MCNT} {@code TBL_FLUID} and
 * optional {@code MFLX} v1 fluid extras on Minecraft {@code 26.4.1}.
 *
 * <p>Minecraft {@code 26.4.1} unifies source and flowing states into one {@link FlowingFluid}
 * ({@code SOURCE} + {@code LEVEL}). Each registered fluid also populates
 * {@link Fluid#FLUID_STATE_REGISTRY} and (unless {@link McntDefs#MFLX_NO_BLOCK} is set) registers
 * a paired {@link MarrowLiquidBlock} and its {@link Block#BLOCK_STATE_REGISTRY} entries.
 */
public final class Mc264Fluids {
    private static final CopyOnWriteArrayList<MarrowFlowingFluid> REGISTERED = new CopyOnWriteArrayList<>();
    private static volatile boolean hasFogFluids;
    private static volatile boolean hasInvertedFluids;

    private Mc264Fluids() {}

    /** Returns {@code true} when at least one registered mod fluid defines custom submerged fog. */
    public static boolean hasFogFluids() {
        return hasFogFluids;
    }

    /** Returns {@code true} when at least one registered mod fluid sets {@link McntDefs#MFLX_INVERTED_FLOW}. */
    public static boolean hasInvertedFluids() {
        return hasInvertedFluids;
    }

    /** Returns a snapshot list of all registered {@link MarrowFlowingFluid} instances. */
    static List<MarrowFlowingFluid> registeredFluids() {
        return REGISTERED.isEmpty() ? List.of() : new ArrayList<>(REGISTERED);
    }

    /** Unified {@code 26.4.1} {@link FlowingFluid} driven by {@link McntDefs.FluidDef} and {@link McntDefs.FluidExtras}. */
    public static final class MarrowFlowingFluid extends FlowingFluid {
        private final Identifier id;
        private final McntDefs.FluidDef def;
        private final McntDefs.FluidExtras extras;
        private volatile Block liquidBlock;

        MarrowFlowingFluid(Identifier id, McntDefs.FluidDef def, McntDefs.FluidExtras extras, Fluid.Properties props) {
            super(props);
            this.id = id;
            this.def = def;
            this.extras = extras;
        }

        void bindBlock(Block block) {
            this.liquidBlock = block;
        }

        /** Canonical fluid {@link Identifier}. */
        public Identifier id() {
            return id;
        }

        /** Decoded {@code TBL_FLUID} definition. */
        public McntDefs.FluidDef def() {
            return def;
        }

        /** Decoded {@code MFLX} extras (or {@link McntDefs.FluidExtras#DEFAULT}). */
        public McntDefs.FluidExtras extras() {
            return extras;
        }

        /** Returns {@code true} when this fluid carries {@link McntDefs#MFLX_INVERTED_FLOW} (flows upward). */
        public boolean isInverted() {
            return extras.hasFlag(McntDefs.MFLX_INVERTED_FLOW);
        }

        @Override
        public float getHeight(FluidState state, BlockGetter level, BlockPos pos) {
            if (isInverted()) {
                return level.getFluidState(pos.below()).getType() == this ? 1.0f : state.getOwnHeight();
            }
            return super.getHeight(state, level, pos);
        }

        @Override
        public net.minecraft.world.phys.shapes.VoxelShape getShape(FluidState state, BlockGetter level, BlockPos pos) {
            if (isInverted()) {
                if (state.getAmount() == 9 && level.getFluidState(pos.below()).getType() == this) {
                    return net.minecraft.world.phys.shapes.Shapes.block();
                }
                double h = Math.clamp(getHeight(state, level, pos), 0.0, 1.0);
                return h >= 1.0
                    ? net.minecraft.world.phys.shapes.Shapes.block()
                    : net.minecraft.world.phys.shapes.Shapes.box(0.0, 1.0 - h, 0.0, 1.0, 1.0, 1.0);
            }
            return super.getShape(state, level, pos);
        }

        @Override
        protected void spread(ServerLevel level, BlockPos pos, BlockState state, FluidState fluidState) {
            if (!isInverted()) {
                super.spread(level, pos, state, fluidState);
                return;
            }
            if (fluidState.isEmpty()) return;
            BlockPos abovePos = pos.above();
            if (abovePos.getY() <= level.getMaxY()) {
                BlockState aboveState = level.getBlockState(abovePos);
                FluidState aboveFluid = aboveState.getFluidState();
                if (canMaybePassInverted(level, pos, state, Direction.UP, abovePos, aboveState, aboveFluid)) {
                    FluidState next = getNewLiquid(level, abovePos, aboveState);
                    if (aboveFluid.canBeReplacedWith(level, abovePos, next, Direction.UP)
                        && canHoldSpecificInverted(level, abovePos, aboveState, next)) {
                        spreadTo(level, abovePos, aboveState, Direction.UP, next);
                        if (countSourceNeighbors(level, pos) >= 3) {
                            spreadToSidesInverted(level, pos, fluidState, state);
                        }
                        return;
                    }
                }
                if (fluidState.isSource() || !isHoleAbove(level, pos, state, abovePos, aboveState)) {
                    spreadToSidesInverted(level, pos, fluidState, state);
                }
            } else {
                spreadToSidesInverted(level, pos, fluidState, state);
            }
        }

        private void spreadToSidesInverted(ServerLevel level, BlockPos pos, FluidState fluidState, BlockState state) {
            int nextAmt = fluidState.getAmount() - getDropOff(level);
            if (isFalling(fluidState)) {
                nextAmt = 7;
            }
            if (nextAmt <= 0) return;
            Map<Direction, FluidState> dirs = getSpread(level, pos, state);
            for (Map.Entry<Direction, FluidState> e : dirs.entrySet()) {
                Direction d = e.getKey();
                FluidState fs = e.getValue();
                BlockPos np = pos.relative(d);
                BlockState ns = level.getBlockState(np);
                if (canPassInverted(level, pos, state, d, np, ns, fs)) {
                    spreadTo(level, np, ns, d, fs);
                }
            }
        }

        @Override
        protected FluidState getNewLiquid(ServerLevel level, BlockPos pos, BlockState state) {
            if (!isInverted()) {
                return super.getNewLiquid(level, pos, state);
            }
            int highest = 0;
            int sources = 0;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos np = pos.relative(d);
                BlockState ns = level.getBlockState(np);
                FluidState nf = ns.getFluidState();
                if (nf.getType() == this && canPassWallInverted(d, level, pos, state, np, ns)) {
                    if (nf.isSource()) sources++;
                    highest = Math.max(highest, nf.getAmount());
                }
            }
            if (sources >= 2 && canConvertToSource(level)) {
                BlockPos abovePos = pos.above();
                if (abovePos.getY() <= level.getMaxY()) {
                    BlockState aboveState = level.getBlockState(abovePos);
                    if (aboveState.isSolidRender() || aboveState.getFluidState().isSourceOfType(this)) {
                        return getSource();
                    }
                }
            }
            BlockPos belowPos = pos.below();
            if (belowPos.getY() >= level.getMinY()) {
                BlockState belowState = level.getBlockState(belowPos);
                FluidState belowFluid = belowState.getFluidState();
                if (!belowFluid.isEmpty() && belowFluid.getType() == this
                    && canPassWallInverted(Direction.DOWN, level, pos, state, belowPos, belowState)) {
                    return getFlowing(8);
                }
            }
            int amt = highest - getDropOff(level);
            return amt <= 0 ? net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState() : getFlowing(amt);
        }

        @Override
        protected Map<Direction, FluidState> getSpread(ServerLevel level, BlockPos pos, BlockState state) {
            if (!isInverted()) {
                return super.getSpread(level, pos, state);
            }
            int best = 1000;
            java.util.EnumMap<Direction, FluidState> out = new java.util.EnumMap<>(Direction.class);
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos np = pos.relative(d);
                BlockState ns = level.getBlockState(np);
                FluidState nf = ns.getFluidState();
                if (!canMaybePassInverted(level, pos, state, d, np, ns, nf)) continue;
                FluidState next = getNewLiquid(level, np, ns);
                if (next.isEmpty() || !canHoldSpecificInverted(level, np, ns, next)) continue;
                BlockPos na = np.above();
                int dist;
                if (na.getY() <= level.getMaxY() && isHoleAbove(level, np, ns, na, level.getBlockState(na))) {
                    dist = 0;
                } else {
                    dist = slopeDistInverted(level, np, 1, d.getOpposite(), ns);
                }
                if (dist < best) out.clear();
                if (dist <= best) {
                    if (nf.canBeReplacedWith(level, np, next, d)) {
                        out.put(d, next);
                    }
                    best = dist;
                }
            }
            return out;
        }

        private int slopeDistInverted(LevelReader level, BlockPos pos, int depth, Direction from, BlockState state) {
            int best = 1000;
            int maxDist = getSlopeFindDistance(level);
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (d == from) continue;
                BlockPos np = pos.relative(d);
                BlockState ns = level.getBlockState(np);
                FluidState nf = ns.getFluidState();
                if (!canPassInverted(level, pos, state, d, np, ns, getFlowing(1))) continue;
                if (nf.isSourceOfType(this)) continue;
                BlockPos na = np.above();
                if (na.getY() <= level.getMaxY() && isHoleAbove(level, np, ns, na, level.getBlockState(na))) {
                    return depth;
                }
                if (depth < maxDist) {
                    int sub = slopeDistInverted(level, np, depth + 1, d.getOpposite(), ns);
                    if (sub < best) best = sub;
                }
            }
            return best;
        }

        private int countSourceNeighbors(LevelReader level, BlockPos pos) {
            int c = 0;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (level.getFluidState(pos.relative(d)).isSourceOfType(this)) c++;
            }
            return c;
        }

        private boolean isHoleAbove(BlockGetter level, BlockPos pos, BlockState state, BlockPos abovePos, BlockState aboveState) {
            if (!canPassWallInverted(Direction.UP, level, pos, state, abovePos, aboveState)) return false;
            if (aboveState.getFluidState().getType() == this) return true;
            return canHoldAnyInverted(aboveState) && canHoldSpecificInverted(level, abovePos, aboveState, getFlowing(1));
        }

        private boolean canMaybePassInverted(
            BlockGetter level, BlockPos fromPos, BlockState fromState, Direction dir,
            BlockPos toPos, BlockState toState, FluidState toFluid
        ) {
            return !toFluid.isSourceOfType(this)
                && canHoldAnyInverted(toState)
                && canPassWallInverted(dir, level, fromPos, fromState, toPos, toState);
        }

        private boolean canPassInverted(
            BlockGetter level, BlockPos fromPos, BlockState fromState, Direction dir,
            BlockPos toPos, BlockState toState, FluidState incoming
        ) {
            FluidState toFluid = toState.getFluidState();
            return canMaybePassInverted(level, fromPos, fromState, dir, toPos, toState, toFluid)
                && canHoldSpecificInverted(level, toPos, toState, incoming)
                && toFluid.canBeReplacedWith(level, toPos, incoming, dir);
        }

        private static boolean canPassWallInverted(
            Direction dir, BlockGetter level, BlockPos fromPos, BlockState fromState,
            BlockPos toPos, BlockState toState
        ) {
            net.minecraft.world.phys.shapes.VoxelShape s1 = fromState.getCollisionShape(level, fromPos);
            net.minecraft.world.phys.shapes.VoxelShape s2 = toState.getCollisionShape(level, toPos);
            if (s1.isEmpty() && s2.isEmpty()) return true;
            return !net.minecraft.world.phys.shapes.Shapes.mergedFaceOccludes(s1, s2, dir);
        }

        private static boolean canHoldAnyInverted(BlockState state) {
            if (state.isAir()) return true;
            Block b = state.getBlock();
            if (b instanceof net.minecraft.world.level.block.LiquidBlockContainer) return true;
            if (b instanceof LiquidBlock) return true;
            if (b instanceof net.minecraft.world.level.block.DoorBlock
                || state.is(Blocks.LADDER) || state.is(Blocks.SUGAR_CANE)
                || state.is(Blocks.BUBBLE_COLUMN) || state.is(Blocks.NETHER_PORTAL)
                || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY)
                || state.is(Blocks.STRUCTURE_VOID)) {
                return false;
            }
            return state.canBeReplaced();
        }

        private static boolean canHoldSpecificInverted(
            BlockGetter level, BlockPos pos, BlockState state, FluidState incoming
        ) {
            if (state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlockContainer lbc) {
                return lbc.canPlaceLiquid(null, level, pos, state, incoming);
            }
            return true;
        }

        @Override
        protected boolean canConvertToSource(ServerLevel level) {
            return extras.hasFlag(McntDefs.MFLX_CAN_CONVERT_SOURCE);
        }

        @Override
        protected int getSlopeFindDistance(LevelReader level) {
            return extras.slopeFindDist();
        }

        @Override
        protected int getDropOff(LevelReader level) {
            return extras.dropOff();
        }

        @Override
        public int getTickDelay(LevelReader level) {
            return extras.tickDelay();
        }

        @Override
        protected boolean canBeReplacedWith(
            FluidState state, BlockGetter level, BlockPos pos, FluidState incoming, Direction dir
        ) {
            return extras.hasFlag(McntDefs.MFLX_REPLACEABLE) && incoming.getType() != this;
        }

        @Override
        public Vec3 getFlow(BlockGetter level, BlockPos pos, FluidState state) {
            if (extras.hasFlag(McntDefs.MFLX_NO_PUSH)) {
                return Vec3.ZERO;
            }
            Vec3 v = super.getFlow(level, pos, state);
            return isInverted() ? new Vec3(v.x, -v.y, v.z) : v;
        }

        @Override
        public double getFlowScale(Level level) {
            return extras.hasFlag(McntDefs.MFLX_NO_PUSH) ? 0.0 : 0.014;
        }

        @Override
        protected void spreadTo(
            LevelAccessor level, BlockPos pos, BlockState state, Direction dir, FluidState fluidState
        ) {
            if (dir == Direction.DOWN && extras.hasFlag(McntDefs.MFLX_DRAPE_DOWN_ONLY)) {
                boolean supported = false;
                for (Direction h : Direction.Plane.HORIZONTAL) {
                    BlockPos nPos = pos.relative(h);
                    if (level.getBlockState(nPos).isFaceSturdy(level, nPos, h.getOpposite())
                        && !level.getFluidState(nPos.above()).isEmpty()) {
                        supported = true;
                        break;
                    }
                }
                if (!supported) {
                    return;
                }
            }
            super.spreadTo(level, pos, state, dir, fluidState);
        }

        @Override
        protected BlockState createLegacyBlock(FluidState state) {
            Block b = this.liquidBlock;
            if (b == null) {
                return Blocks.AIR.defaultBlockState();
            }
            return b.defaultBlockState().setValue(LiquidBlock.LEVEL, Integer.valueOf(getLegacyLevel(state)));
        }
    }

    /** {@link LiquidBlock} paired with a {@link MarrowFlowingFluid}. */
    public static final class MarrowLiquidBlock extends LiquidBlock {
        private final McntDefs.FluidExtras extras;
        private final long blockHash;
        private final int fluidDefId;
        private final HostCoreRuntime runtime;
        private final boolean allowBucket;

        MarrowLiquidBlock(
            MarrowFlowingFluid fluid,
            BlockBehaviour.Properties props,
            McntDefs.FluidExtras extras,
            long blockHash,
            int fluidDefId,
            HostCoreRuntime runtime,
            boolean allowBucket
        ) {
            super(fluid, props);
            this.extras = extras;
            this.blockHash = blockHash;
            this.fluidDefId = fluidDefId;
            this.runtime = runtime;
            this.allowBucket = allowBucket;
        }

        @Override
        public ItemStack pickupBlock(LivingEntity entity, LevelAccessor level, BlockPos pos, BlockState state) {
            if (!allowBucket) {
                return ItemStack.EMPTY;
            }
            return super.pickupBlock(entity, level, pos, state);
        }

        @Override
        protected void entityInside(
            BlockState state, Level level, BlockPos pos, Entity entity,
            InsideBlockEffectApplier applier, boolean intersects
        ) {
            super.entityInside(state, level, pos, entity, applier, intersects);
            if (runtime != null && entity != null && extras.hasFlag(McntDefs.MFLX_ENTITY_INSIDE_EVENT)
                && level instanceof ServerLevel sl && runtime.hasActiveExtHooks()) {
                runtime.invokeBlockEvent(
                    HostCallCodec.BEV_ENTITY_INSIDE, 255, 0, 0,
                    Mc264CraftBlockOps.entityFlags(entity),
                    Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                    pos.getX(), pos.getY(), pos.getZ(),
                    this.fluidDefId, Block.getId(state), this.blockHash,
                    Mc264Adapter.liveEntityId(entity.getId()), 0L, 0, 0
                );
            }
        }
    }

    /** Registers all loaded {@code TBL_FLUID} definitions (and paired {@link MarrowLiquidBlock}s) before registry freeze. */
    static int registerLoadedFluids(
        HostCoreRuntime runtime,
        McntDefs.FluidDef[] fluids,
        McntDefs.BlockDef[] blocks,
        com.marrow.hostcore.ItemDef88[] items,
        Map<String, Block> byId,
        Map<Long, Block> registeredBlocksByHash
    ) {
        if (fluids == null || fluids.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntDefs.FluidDef fd : fluids) {
            Identifier parsed = Identifier.tryParse(fd.id());
            if (parsed == null) {
                runtime.diagnostics().warn("MCNT_FLUID_ID", "Skipping invalid fluid ID: " + fd.id());
                continue;
            }
            McntDefs.FluidExtras ex = fd.extras() != null ? fd.extras() : McntDefs.FluidExtras.DEFAULT;
            ResourceKey<Item> bucketKey = resolveBucketKey(ex.bucketHash(), items);
            boolean allowBucket = !ex.hasFlag(McntDefs.MFLX_NO_BUCKET_PICKUP) && bucketKey != null;

            MarrowFlowingFluid fluid;
            if (BuiltInRegistries.FLUID.containsKey(parsed)) {
                Fluid existing = BuiltInRegistries.FLUID.getValue(parsed);
                if (!(existing instanceof MarrowFlowingFluid mff)) {
                    continue;
                }
                fluid = mff;
            } else {
                Fluid.Properties fp = Fluid.Properties.of()
                    .explosionResistance(ex.explosionRes())
                    .fallDistanceMultiplier(ex.fallDistMult());
                if (ex.hasFlag(McntDefs.MFLX_RANDOM_TICK)) {
                    fp.randomTicking();
                }
                if (ex.hasFlag(McntDefs.MFLX_PATHFINDABLE)) {
                    fp.pathfindable();
                }
                if (allowBucket) {
                    fp.bucketItem(bucketKey);
                }
                ResourceKey<Fluid> fKey = ResourceKey.create(Registries.FLUID, parsed);
                fluid = Registry.register(BuiltInRegistries.FLUID, fKey, new MarrowFlowingFluid(parsed, fd, ex, fp));
                for (FluidState fs : fluid.getStateDefinition().getPossibleStates()) {
                    if (Fluid.FLUID_STATE_REGISTRY.getId(fs) == -1) {
                        Fluid.FLUID_STATE_REGISTRY.add(fs);
                    }
                }
                REGISTERED.add(fluid);
                if ((ex.fogRgba() & 0xFF) != 0) {
                    hasFogFluids = true;
                }
                if (ex.hasFlag(McntDefs.MFLX_INVERTED_FLOW)) {
                    hasInvertedFluids = true;
                }
                count++;
            }

            if (!ex.hasFlag(McntDefs.MFLX_NO_BLOCK)) {
                Identifier blockId = resolveBlockId(parsed, ex.blockHash(), blocks);
                long bHash = Mc264RegistrySwap.effectiveHash(ex.blockHash() != 0L ? ex.blockHash() : fd.idHash(), blockId.toString());
                if (BuiltInRegistries.BLOCK.containsKey(blockId)) {
                    Block existing = BuiltInRegistries.BLOCK.getValue(blockId);
                    if (existing instanceof LiquidBlock) {
                        fluid.bindBlock(existing);
                    }
                } else {
                    ResourceKey<Block> bKey = ResourceKey.create(Registries.BLOCK, blockId);
                    int lum = Math.clamp(fd.luminosity(), 0, 15);
                    BlockBehaviour.Properties bp = BlockBehaviour.Properties.of()
                        .setId(bKey)
                        .mapColor(MapColor.WATER)
                        .replaceable()
                        .noCollision()
                        .strength(100.0f, ex.explosionRes())
                        .pushReaction(PushReaction.POPPED)
                        .noLootTable()
                        .liquid();
                    if (lum > 0) {
                        bp.lightLevel(s -> lum);
                    }
                    if (ex.hasFlag(McntDefs.MFLX_RANDOM_TICK)) {
                        bp.randomTicks();
                    }
                    MarrowLiquidBlock lb = new MarrowLiquidBlock(fluid, bp, ex, bHash, fd.defId(), runtime, allowBucket);
                    Registry.register(BuiltInRegistries.BLOCK, bKey, lb);
                    for (BlockState bs : lb.getStateDefinition().getPossibleStates()) {
                        if (Block.BLOCK_STATE_REGISTRY.getId(bs) == -1) {
                            Block.BLOCK_STATE_REGISTRY.add(bs);
                        }
                        bs.initCache();
                    }
                    fluid.bindBlock(lb);
                    if (ex.fireIgnite() > 0 || ex.fireBurn() > 0) {
                        Mc264CraftBlockOps.registerFireOdds(lb, ex.fireIgnite(), ex.fireBurn());
                    }
                    byId.put(blockId.toString(), lb);
                    registeredBlocksByHash.putIfAbsent(Long.valueOf(bHash), lb);
                    count++;
                }
            }
        }
        return count;
    }

    private static Identifier resolveBlockId(Identifier fluidId, long blockHash, McntDefs.BlockDef[] blocks) {
        if (blockHash != 0L && blocks != null) {
            for (McntDefs.BlockDef bd : blocks) {
                if (Mc264RegistrySwap.effectiveHash(bd.idHash(), bd.id()) == blockHash) {
                    Identifier p = Identifier.tryParse(bd.id());
                    if (p != null) return p;
                }
            }
        }
        return fluidId;
    }

    private static ResourceKey<Item> resolveBucketKey(long bucketHash, com.marrow.hostcore.ItemDef88[] items) {
        if (bucketHash == 0L) return null;
        if (items != null) {
            for (com.marrow.hostcore.ItemDef88 it : items) {
                if (Mc264RegistrySwap.effectiveHash(it.idHash, it.id) == bucketHash) {
                    Identifier p = Identifier.tryParse(it.id);
                    if (p != null) return ResourceKey.create(Registries.ITEM, p);
                }
            }
        }
        for (Identifier key : BuiltInRegistries.ITEM.keySet()) {
            if (com.marrow.hostcore.Xxh64.hash(key.toString()) == bucketHash) {
                return ResourceKey.create(Registries.ITEM, key);
            }
        }
        return null;
    }
}