package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Xxh64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.PowderSnowBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Dedicated-server-safe in-world fluid helpers: {@code HC_FLUID_TO_BLOCK},
 * {@code HC_FLUID_PICKUP_BLOCK} ({@link BucketPickup}), and {@code HC_FLUID_PLACE_BLOCK}
 * ({@link LiquidBlockContainer}, {@link EnvironmentAttributes#WATER_EVAPORATES}, and
 * {@link FluidState#createLegacyBlock()}).
 */
public final class Mc264FluidWorldOps {
    private static final int BUCKET_MB = 1000;
    private static final long POWDER_SNOW_BUCKET_HASH = Xxh64.hash("minecraft:powder_snow_bucket");
    private static volatile Map<Long, Fluid> fluidByHash = Collections.emptyMap();
    private static volatile int indexedFluidCount = -1;

    private Mc264FluidWorldOps() {}

    static void reset() {
        fluidByHash = Collections.emptyMap();
        indexedFluidCount = -1;
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_FLUID_TO_BLOCK -> hcFluidToBlock(in, inLen, out, outCap);
            case HostCallCodec.HC_FLUID_PICKUP_BLOCK -> hcFluidPickupBlock(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_FLUID_PLACE_BLOCK -> hcFluidPlaceBlock(ad, in, inLen, out, outCap);
            default -> Mc264CropQueryOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    /** Resolves a {@link Fluid} from {@link BuiltInRegistries#FLUID} by {@code xxh64("ns:path", 0)}. */
    static Fluid resolveFluid(long fluidHash) {
        if (fluidHash == 0L) return null;
        int curSize = BuiltInRegistries.FLUID.size();
        Map<Long, Fluid> map = fluidByHash;
        if (indexedFluidCount != curSize) {
            HashMap<Long, Fluid> next = new HashMap<>(curSize * 2);
            for (Fluid f : BuiltInRegistries.FLUID) {
                Identifier id = BuiltInRegistries.FLUID.getKey(f);
                if (id != null) {
                    next.put(Long.valueOf(Xxh64.hash(id.toString())), f);
                }
            }
            map = Collections.unmodifiableMap(next);
            fluidByHash = map;
            indexedFluidCount = curSize;
        }
        return map.get(Long.valueOf(fluidHash));
    }

    private static long bucketHashFor(Fluid fluid) {
        if (fluid == null || fluid == Fluids.EMPTY) return 0L;
        ResourceKey<Item> key = fluid.getBucket();
        if (key == null || key.identifier() == null) return 0L;
        if ("minecraft:air".equals(key.identifier().toString())) return 0L;
        return Xxh64.hash(key.identifier().toString());
    }

    private static int hcFluidToBlock(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        long hash = HostCallCodec.getLe64(in, 0);
        Fluid f = resolveFluid(hash);
        if (f == null || f == Fluids.EMPTY) return 8;
        FluidState fs = f instanceof FlowingFluid ff ? ff.getSource() : f.defaultFluidState();
        if (fs == null || fs.isEmpty()) return 8;
        BlockState bs = fs.createLegacyBlock();
        if (bs == null || bs.isAir()) return 8;
        int sid = Block.getId(bs);
        if (sid <= 0) return 8;
        HostCallCodec.putLe32(out, 0, 1);
        HostCallCodec.putLe32(out, 4, sid);
        return 8;
    }

    private static int hcFluidPickupBlock(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 24) return HostCallCodec.HC_ERR_TOO_SMALL;
        java.util.Arrays.fill(out, 0, 24, (byte) 0);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 24;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        boolean simulate = in[16] != 0;
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null) return 24;
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos) || !sl.hasChunk(x >> 4, z >> 4) || !sl.getWorldBorder().isWithinBounds(pos)) {
            return 24;
        }
        BlockState state = sl.getBlockState(pos);
        if (!(state.getBlock() instanceof BucketPickup bp)) return 24;
        FluidState fs = state.getFluidState();
        boolean isPowderSnow = state.getBlock() instanceof PowderSnowBlock;
        if (!isPowderSnow && (fs.isEmpty() || !fs.isSource())) {
            return 24;
        }
        long fluidHash = 0L;
        long bucketHash = 0L;
        if (!fs.isEmpty() && fs.isSource()) {
            Fluid f = fs.getType();
            Identifier fid = BuiltInRegistries.FLUID.getKey(f);
            if (fid != null) fluidHash = Xxh64.hash(fid.toString());
            bucketHash = bucketHashFor(f);
        } else if (isPowderSnow) {
            bucketHash = POWDER_SNOW_BUCKET_HASH;
        }
        if (!simulate) {
            ItemStack picked = bp.pickupBlock(null, sl, pos, state);
            if (picked == null || picked.isEmpty()) return 24;
            Identifier bid = BuiltInRegistries.ITEM.getKey(picked.getItem());
            if (bid != null && picked.getItem() != Items.AIR) {
                bucketHash = Xxh64.hash(bid.toString());
            }
        }
        HostCallCodec.putLe32(out, 0, 1);
        HostCallCodec.putLe32(out, 4, BUCKET_MB);
        HostCallCodec.putLe64(out, 8, fluidHash);
        HostCallCodec.putLe64(out, 16, bucketHash);
        return 24;
    }

    private static int replyStatus(byte[] out, int outCap, int status) {
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) status;
        return 1;
    }

    @SuppressWarnings("deprecation")
    private static int hcFluidPlaceBlock(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 28) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        long fluidHash = HostCallCodec.getLe64(in, 16);
        int flags = HostCallCodec.getLe32(in, 24);
        if (fluidHash == 0L || (flags & ~HostCallCodec.FLUID_PLACE_FLAGS_MASK) != 0) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null) return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos) || !sl.hasChunk(x >> 4, z >> 4) || !sl.getWorldBorder().isWithinBounds(pos)) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }
        Fluid fluid = resolveFluid(fluidHash);
        if (fluid == null || fluid == Fluids.EMPTY) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }
        FluidState srcState = fluid instanceof FlowingFluid ff ? ff.getSource() : fluid.defaultFluidState();
        if (srcState == null || srcState.isEmpty()) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }
        boolean force = (flags & HostCallCodec.FLUID_PLACE_FORCE_REPLACE) != 0;
        boolean simulate = (flags & HostCallCodec.FLUID_PLACE_SIMULATE) != 0;
        boolean dropReplaced = (flags & HostCallCodec.FLUID_PLACE_DROP_REPLACED) != 0;

        BlockState existing = sl.getBlockState(pos);
        if (Mc264FakePlayer.isOperatorOnlyBlock(sl, pos, existing)) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }
        boolean canContainer = existing.getBlock() instanceof LiquidBlockContainer lbc
            && lbc.canPlaceLiquid(null, sl, pos, existing, srcState);
        boolean canReplace = existing.isAir() || existing.canBeReplaced(fluid);
        if (!canReplace && !canContainer && force) {
            float hardness = existing.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (Float.isFinite(hardness) && hardness >= 0.0f) {
                canReplace = true;
            }
        }
        if (!canContainer && !canReplace) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }

        // Check 26.4.1 EnvironmentAttributes.WATER_EVAPORATES for water-tagged fluids.
        if (srcState.is(FluidTags.WATER)) {
            boolean evap = false;
            try {
                evap = Boolean.TRUE.equals(sl.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos));
            } catch (RuntimeException ignored) {
                evap = false;
            }
            if (evap) {
                if (!simulate) {
                    sl.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.5f,
                        2.6f + (sl.getRandom().nextFloat() - sl.getRandom().nextFloat()) * 0.8f);
                    sl.sendParticles(ParticleTypes.LARGE_SMOKE, x + 0.5, y + 0.5, z + 0.5, 8, 0.25, 0.25, 0.25, 0.0);
                }
                return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_EVAPORATED);
            }
        }

        if (canContainer) {
            if (simulate) return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_WATERLOGGED);
            LiquidBlockContainer lbc = (LiquidBlockContainer) existing.getBlock();
            boolean ok = lbc.placeLiquid(sl, pos, existing, srcState);
            return replyStatus(out, outCap, ok ? HostCallCodec.FLUID_PLACE_WATERLOGGED : HostCallCodec.FLUID_PLACE_FAILED);
        }

        BlockState legacy = srcState.createLegacyBlock();
        if (legacy == null || legacy.isAir()) {
            return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_FAILED);
        }
        if (simulate) return replyStatus(out, outCap, HostCallCodec.FLUID_PLACE_PLACED);
        if (!existing.isAir() && dropReplaced) {
            sl.destroyBlock(pos, true);
        }
        boolean placed = sl.setBlock(pos, legacy, 11) || sl.getBlockState(pos).getFluidState().isSource();
        return replyStatus(out, outCap, placed ? HostCallCodec.FLUID_PLACE_PLACED : HostCallCodec.FLUID_PLACE_FAILED);
    }
}
