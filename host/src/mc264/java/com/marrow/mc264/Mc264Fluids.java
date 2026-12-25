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

    private Mc264Fluids() {}

    /** Returns {@code true} when at least one registered mod fluid defines custom submerged fog. */
    public static boolean hasFogFluids() {
        return hasFogFluids;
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
            return super.getFlow(level, pos, state);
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