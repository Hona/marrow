package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Dedicated-server-safe helpers and {@link com.marrow.hostcore.Mc264Hooks} callbacks for Pillar H
 * PR 3: {@code HC_SET_BLOCK_FLAGS}, {@code HC_LEVEL_EVENT}, {@code HC_SET_BLOCK_IMITATE},
 * {@link ItemEntity#hurtServer} forwarding to {@code HOOK_COMBAT_DAMAGE}, spurious
 * {@code build.tooHigh} suppression, {@code NodeEvaluator.isBurningBlock},
 * {@link AbstractThrownPotion} fire dousing, water-extinguish, burning-projectile relight, and
 * 4-way {@code north/east/south/west} rotation/mirroring.
 */
public final class Mc264BlockExtras {
    private static final int MAX_IMITATE_ENTRIES = 65_536;

    /** Allowlisted {@code WorldWrite.set_block_flags} bits: UPDATE_NEIGHBORS(1), UPDATE_CLIENTS(2), UPDATE_KNOWN_SHAPE(16), UPDATE_SUPPRESS_DROPS(32). */
    public static final int SET_BLOCK_FLAGS_MASK = 1 | 2 | 16 | 32 | 256 | 512;

    /** {@code WorldWrite.set_block_imitate} flag bits. */
    public static final int IMITATE_CLONE_ITEM = 1 << 0;
    public static final int IMITATE_DESTROY_PROGRESS = 1 << 1;
    public static final int IMITATE_SHAPE = 1 << 2;
    public static final int IMITATE_COLLISION_SHAPE = 1 << 3;
    public static final int IMITATE_EMPTY_OUTLINE = 1 << 4;
    public static final int IMITATE_EXPLOSION_RESISTANCE = 1 << 5;
    public static final int IMITATE_REDSTONE = 1 << 6;
    public static final int IMITATE_CLONE_GHOST_SUFFIX = 1 << 7;
    public static final int IMITATE_FLAGS_MASK =
        IMITATE_CLONE_ITEM | IMITATE_DESTROY_PROGRESS | IMITATE_SHAPE | IMITATE_COLLISION_SHAPE
            | IMITATE_EMPTY_OUTLINE | IMITATE_EXPLOSION_RESISTANCE | IMITATE_REDSTONE
            | IMITATE_CLONE_GHOST_SUFFIX;

    record DimPos(int dim, long posLong) {}
    record ImitateEntry(BlockState state, float maxDestroyProgress, int flags, int ownerSlot, boolean largeCollision) {}
    record ImitateSnapshot(int dim, long posLong, BlockState state, float maxDestroyProgress, int flags, int ownerSlot) {}

    private static final Set<Block> BURNING_PATH_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<Block> WATER_EXTINGUISH_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final ConcurrentHashMap<DimPos, ImitateEntry> IMITATES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, ImitateEntry> REMOTE_IMITATES = new ConcurrentHashMap<>();
    private static final Object IMITATE_LOCK = new Object();
    private static final Object REMOTE_IMITATE_LOCK = new Object();
    private static final ThreadLocal<Boolean> IN_IMITATE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile int burningCount;
    private static final java.util.concurrent.ConcurrentHashMap<Block, Integer> STICKY_BLOCKS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile int extinguishCount;
    private static volatile int stickyCount;
    private static volatile int imitateCount;
    private static volatile int remoteImitateCount;
    private static volatile int largeImitateCount;
    private static volatile int remoteLargeImitateCount;
    private static volatile boolean hasPlainEntities;

    private Mc264BlockExtras() {}

    static void markPlainEntityRegistered() {
        hasPlainEntities = true;
    }

    static boolean hasPlainEntities() {
        return hasPlainEntities;
    }

    static boolean hasAnyImitates() {
        return imitateCount != 0 || remoteImitateCount != 0;
    }

    static boolean hasAnyLargeImitates() {
        return largeImitateCount != 0 || remoteLargeImitateCount != 0;
    }

    static int largeImitateCount() {
        return largeImitateCount;
    }

    static int remoteImitateCount() {
        return remoteImitateCount;
    }

    static int remoteLargeImitateCount() {
        return remoteLargeImitateCount;
    }

    private static boolean isLargeCollision(BlockState state, int flags) {
        return state != null && (flags & IMITATE_COLLISION_SHAPE) != 0 && state.hasLargeCollisionShape();
    }

    static void reset() {
        synchronized (IMITATE_LOCK) {
            IMITATES.clear();
            imitateCount = 0;
            largeImitateCount = 0;
        }
        Mc264CollisionPolicy.reset();
        Mc264FakePlayer.reset();
        Mc264VirtualRedstone.reset();
        Mc264BlockLifecycle.reset();
        Mc264CreakingHeart.reset();
    }

    static void resetRemoteClient() {
        synchronized (REMOTE_IMITATE_LOCK) {
            REMOTE_IMITATES.clear();
            remoteImitateCount = 0;
            remoteLargeImitateCount = 0;
        }
    }

    static boolean clearImitatesBySlot(int slot) {
        if (imitateCount == 0 || slot < 0) return false;
        synchronized (IMITATE_LOCK) {
            boolean removed = false;
            int largeRemoved = 0;
            var it = IMITATES.entrySet().iterator();
            while (it.hasNext()) {
                ImitateEntry v = it.next().getValue();
                if (v.ownerSlot() == slot) {
                    it.remove();
                    removed = true;
                    if (v.largeCollision()) largeRemoved++;
                }
            }
            if (removed) {
                imitateCount = IMITATES.size();
                if (largeRemoved != 0) largeImitateCount -= largeRemoved;
            }
            return removed;
        }
    }

    static void clearRemoteImitatesBySlot(int slot) {
        if (remoteImitateCount == 0 || slot < 0) return;
        synchronized (REMOTE_IMITATE_LOCK) {
            boolean removed = false;
            int largeRemoved = 0;
            var it = REMOTE_IMITATES.entrySet().iterator();
            while (it.hasNext()) {
                ImitateEntry v = it.next().getValue();
                if (v.ownerSlot() == slot) {
                    it.remove();
                    removed = true;
                    if (v.largeCollision()) largeRemoved++;
                }
            }
            if (removed) {
                remoteImitateCount = REMOTE_IMITATES.size();
                if (largeRemoved != 0) remoteLargeImitateCount -= largeRemoved;
            }
        }
    }

    static List<ImitateSnapshot> snapshotImitates() {
        if (imitateCount == 0) return List.of();
        ArrayList<ImitateSnapshot> out = new ArrayList<>(IMITATES.size());
        for (Map.Entry<DimPos, ImitateEntry> e : IMITATES.entrySet()) {
            ImitateEntry v = e.getValue();
            out.add(new ImitateSnapshot(e.getKey().dim(), e.getKey().posLong(),
                v.state(), v.maxDestroyProgress(), v.flags(), v.ownerSlot()));
        }
        return out;
    }

    static void applyRemoteImitate(Mc264Adapter ad, int dim, long posLong, int stateId, float maxProg, int flags, int ownerSlot) {
        if (!Float.isFinite(maxProg) || maxProg < 0.0f || (flags & ~IMITATE_FLAGS_MASK) != 0) return;
        DimPos key = new DimPos(dim, posLong);
        if (flags == 0 || (stateId == 0 && flags != IMITATE_EMPTY_OUTLINE)) {
            synchronized (REMOTE_IMITATE_LOCK) {
                ImitateEntry prev = REMOTE_IMITATES.remove(key);
                if (prev != null) {
                    remoteImitateCount = REMOTE_IMITATES.size();
                    if (prev.largeCollision()) remoteLargeImitateCount--;
                }
            }
            return;
        }
        BlockState target = null;
        if (stateId != 0) {
            target = ad != null ? ad.resolveBlockState(stateId, "remote_block_imitate") : null;
            if (target == null || target.isAir()) return;
        }
        ImitateEntry next = new ImitateEntry(target, maxProg, flags, ownerSlot, isLargeCollision(target, flags));
        synchronized (REMOTE_IMITATE_LOCK) {
            if (!REMOTE_IMITATES.containsKey(key) && REMOTE_IMITATES.size() >= MAX_IMITATE_ENTRIES) return;
            ImitateEntry prev = REMOTE_IMITATES.put(key, next);
            remoteImitateCount = REMOTE_IMITATES.size();
            int delta = (next.largeCollision() ? 1 : 0) - (prev != null && prev.largeCollision() ? 1 : 0);
            if (delta != 0) remoteLargeImitateCount += delta;
        }
    }

    private static ImitateEntry lookupImitate(Level lvl, int dim, long posLong) {
        DimPos key = new DimPos(dim, posLong);
        if (lvl.isClientSide() && remoteImitateCount > 0) {
            return REMOTE_IMITATES.get(key);
        }
        return imitateCount > 0 ? IMITATES.get(key) : null;
    }

    static void registerBlockFlags(Block blk, McntDefs.BlockExtras ex) {
        if (blk == null || ex == null) return;
        if (ex.hasFlag(McntDefs.MBLX_BURNING_PATH)) {
            BURNING_PATH_BLOCKS.add(blk);
        } else {
            BURNING_PATH_BLOCKS.remove(blk);
        }
        if (ex.hasFlag(McntDefs.MBLX_WATER_EXTINGUISHES)) {
            WATER_EXTINGUISH_BLOCKS.add(blk);
        } else {
            WATER_EXTINGUISH_BLOCKS.remove(blk);
        }
        burningCount = BURNING_PATH_BLOCKS.size();
        extinguishCount = WATER_EXTINGUISH_BLOCKS.size();
        Mc264BlockLifecycle.registerBlockFlags(blk, ex);
        Mc264CreakingHeart.registerBlockFlags(blk, ex);
    }

    /** Registers or clears a block's {@code MEXT}/{@code MBX2} piston stickiness mode ({@code STICKY_*}). */
    static void registerBlockSticky(Block blk, int stickyMode) {
        if (blk == null) return;
        if (stickyMode > com.marrow.hostcore.McntExtDir.STICKY_NONE
            && stickyMode <= com.marrow.hostcore.McntExtDir.STICKY_MODE_MAX) {
            STICKY_BLOCKS.put(blk, Integer.valueOf(stickyMode));
        } else {
            STICKY_BLOCKS.remove(blk);
        }
        stickyCount = STICKY_BLOCKS.size();
    }

    /** {@code PistonStructureResolver.isSticky(BlockState)} tailFilterReturn for {@code MBX2 STICKY_*}. */
    public static boolean filterPistonIsSticky(boolean orig, BlockState state) {
        if (orig || state == null) return orig;
        if (stickyCount != 0 && STICKY_BLOCKS.containsKey(state.getBlock())) return true;
        return Mc264IndustryOps.filterPistonIsSticky(false, state);
    }

    /** {@code PistonStructureResolver.canStickToEachOther(BlockState, BlockState)} tailFilterReturn. */
    public static boolean filterPistonCanStick(boolean orig, BlockState a, BlockState b) {
        if (a == null || b == null) return orig;
        if (stickyCount == 0) return Mc264IndustryOps.filterPistonCanStick(orig, a, b);
        Block ba = a.getBlock();
        Block bb = b.getBlock();
        Integer maObj = STICKY_BLOCKS.get(ba);
        Integer mbObj = STICKY_BLOCKS.get(bb);
        if (maObj == null && mbObj == null) return Mc264IndustryOps.filterPistonCanStick(orig, a, b);
        int ma = maObj != null ? maObj.intValue() : com.marrow.hostcore.McntExtDir.STICKY_NONE;
        int mb = mbObj != null ? mbObj.intValue() : com.marrow.hostcore.McntExtDir.STICKY_NONE;
        return canStickModes(
            ma, mb, ba == bb,
            a.is(net.minecraft.world.level.block.Blocks.SLIME_BLOCK) || Mc264IndustryOps.isStickySlime(a),
            a.is(net.minecraft.world.level.block.Blocks.HONEY_BLOCK),
            b.is(net.minecraft.world.level.block.Blocks.SLIME_BLOCK) || Mc264IndustryOps.isStickySlime(b),
            b.is(net.minecraft.world.level.block.Blocks.HONEY_BLOCK)
        );
    }

    /** Symmetric pure-Java stickiness evaluation for {@code MBX2 STICKY_*} and vanilla slime/honey. */
    public static boolean canStickModes(
        int modeA, int modeB, boolean sameBlock,
        boolean aSlime, boolean aHoney, boolean bSlime, boolean bHoney
    ) {
        boolean aSticky = modeA != 0 || aSlime || aHoney;
        boolean bSticky = modeB != 0 || bSlime || bHoney;
        if (!aSticky && !bSticky) return false;
        return acceptsStick(modeA, aSlime, aHoney, modeB, bSticky, bSlime, bHoney, sameBlock)
            && acceptsStick(modeB, bSlime, bHoney, modeA, aSticky, aSlime, aHoney, sameBlock);
    }

    private static boolean acceptsStick(
        int selfMode, boolean selfSlime, boolean selfHoney,
        int otherMode, boolean otherSticky, boolean otherSlime, boolean otherHoney,
        boolean sameBlock
    ) {
        if (selfMode == com.marrow.hostcore.McntExtDir.STICKY_NONE) {
            if (selfSlime) return !otherHoney;
            if (selfHoney) return !otherSlime;
            return true;
        }
        return switch (selfMode) {
            case com.marrow.hostcore.McntExtDir.STICKY_ALL -> true;
            case com.marrow.hostcore.McntExtDir.STICKY_SELF_ONLY -> sameBlock;
            case com.marrow.hostcore.McntExtDir.STICKY_NOT_SELF -> !sameBlock;
            case com.marrow.hostcore.McntExtDir.STICKY_GROUP_A,
                 com.marrow.hostcore.McntExtDir.STICKY_GROUP_B,
                 com.marrow.hostcore.McntExtDir.STICKY_GROUP_C,
                 com.marrow.hostcore.McntExtDir.STICKY_GROUP_D ->
                !otherSticky || otherMode == selfMode || otherMode == com.marrow.hostcore.McntExtDir.STICKY_ALL;
            default -> false;
        };
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_SET_BLOCK_FLAGS -> hcSetBlockFlags(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_LEVEL_EVENT -> hcLevelEvent(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_LID_SET -> hcBlockLidSet(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_IMITATE -> hcSetBlockImitate(ad, in, inLen, out, outCap);
            default -> Mc264RedstoneWire.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int hcSetBlockFlags(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        int flags = HostCallCodec.getLe32(in, 20);
        if ((flags & ~SET_BLOCK_FLAGS_MASK) != 0) return replyBool(out, outCap, false);
        if (Mc264CustomFeatures.hasActiveScope()) {
            return replyBool(out, outCap, Mc264CustomFeatures.setBlockInActiveScope(ad, dim, x, y, z, stateId, flags));
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos) || !lvl.hasChunk(x >> 4, z >> 4)) return replyBool(out, outCap, false);
        BlockState state = ad.resolveBlockState(stateId, "set_block_flags");
        if (state == null) return replyBool(out, outCap, false);
        boolean ok = lvl.setBlock(pos, state, flags, 512);
        return replyBool(out, outCap, ok);
    }

    /** Returns {@code true} when {@code eventId} is in the safe {@code WorldWrite.level_event} allowlist. */
    static boolean isAllowedLevelEvent(int eventId) {
        return (eventId >= 1000 && eventId <= 1004)
            || eventId == 1009
            || eventId == 1010
            || eventId == 1500
            || eventId == 1505
            || eventId == 2000
            || eventId == 2001
            || eventId == 2004
            || eventId == 2009
            || eventId == 2011
            || (eventId >= 3003 && eventId <= 3005);
    }

    private static int hcLevelEvent(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        int dim = HostCallCodec.getLe32(in, 0);
        int eventId = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int data = HostCallCodec.getLe32(in, 20);
        if (!isAllowedLevelEvent(eventId)) return replyBool(out, outCap, false);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return replyBool(out, outCap, false);
        int resolvedData = data;
        if (eventId == 2001) {
            BlockState bs = ad.resolveBlockState(data, "level_event_2001");
            if (bs == null || bs.isAir()) return replyBool(out, outCap, false);
            resolvedData = Block.getId(bs);
        }
        lvl.levelEvent(null, eventId, pos, resolvedData);
        return replyBool(out, outCap, true);
    }

    /**
     * Handles {@link HostCallCodec#HC_BLOCK_LID_SET} ({@code 17 B -> 1 B} bool):
     * {@code dim: i32, x: i32, y: i32, z: i32, open: u8 (0|1)}.
     */
    static int hcBlockLidSet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.BLOCK_LID_SET_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int openByte = in[16] & 0xFF;
        if (openByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return replyBool(out, outCap, false);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return replyBool(out, outCap, false);
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        ServerLevel lvl = ad.levelForDim(dim);
        return replyBool(out, outCap, setBlockLid(lvl, new BlockPos(x, y, z), openByte == 1));
    }

    /** Returns {@code true} when {@code be} supports vanilla {@code EVENT_SET_OPEN_COUNT = 1} lid control. */
    static boolean supportsBlockLid(net.minecraft.world.level.block.entity.BlockEntity be) {
        return be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity
            || be instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
            || be instanceof net.minecraft.world.level.block.entity.EnderChestBlockEntity;
    }

    /**
     * Broadcasts vanilla lid-open block event {@code 1} ({@code open ? 1 : 0}) for a loaded chest,
     * shulker box, or ender chest at {@code pos}. For a joined double chest, also updates its
     * connected partner half when loaded and matching block, facing, and opposite {@code ChestType}.
     */
    static boolean setBlockLid(ServerLevel lvl, BlockPos pos, boolean open) {
        if (lvl == null || pos == null || !lvl.isInValidBounds(pos)
            || !lvl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        BlockState state = lvl.getBlockState(pos);
        net.minecraft.world.level.block.entity.BlockEntity be = lvl.getBlockEntity(pos);
        if (!supportsBlockLid(be)) {
            return false;
        }
        int param = open ? 1 : 0;
        Block block = state.getBlock();
        lvl.blockEvent(pos, block, net.minecraft.world.level.block.ChestBlock.EVENT_SET_OPEN_COUNT, param);
        if (block instanceof net.minecraft.world.level.block.ChestBlock
            && !(block instanceof MarrowBlockBases.MarrowChestRef mcr && !mcr.allowsDouble())
            && state.hasProperty(net.minecraft.world.level.block.ChestBlock.TYPE)
            && state.hasProperty(net.minecraft.world.level.block.ChestBlock.FACING)) {
            net.minecraft.world.level.block.state.properties.ChestType type =
                state.getValue(net.minecraft.world.level.block.ChestBlock.TYPE);
            if (type != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                BlockPos partnerPos = net.minecraft.world.level.block.ChestBlock.getConnectedBlockPos(pos, state);
                if (lvl.isInValidBounds(partnerPos)
                    && lvl.hasChunk(partnerPos.getX() >> 4, partnerPos.getZ() >> 4)) {
                    BlockState partner = lvl.getBlockState(partnerPos);
                    if (partner.is(block)
                        && partner.getValue(net.minecraft.world.level.block.ChestBlock.TYPE) == type.getOpposite()
                        && partner.getValue(net.minecraft.world.level.block.ChestBlock.FACING)
                            == state.getValue(net.minecraft.world.level.block.ChestBlock.FACING)
                        && lvl.getBlockEntity(partnerPos) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity) {
                        lvl.blockEvent(partnerPos, block,
                            net.minecraft.world.level.block.ChestBlock.EVENT_SET_OPEN_COUNT, param);
                    }
                }
            }
        }
        return true;
    }

    private static int hcSetBlockImitate(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28 && inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        float maxProg = Float.intBitsToFloat(HostCallCodec.getLe32(in, 20));
        int flags = HostCallCodec.getLe32(in, 24);
        int ownerSlot = inLen == 32 ? HostCallCodec.getLe32(in, 28) : -1;
        if (!Float.isFinite(maxProg) || maxProg < 0.0f || (flags & ~IMITATE_FLAGS_MASK) != 0) {
            return replyBool(out, outCap, false);
        }
        long posLong = BlockPos.asLong(x, y, z);
        DimPos key = new DimPos(dim, posLong);
        if (flags == 0 || (stateId == 0 && flags != IMITATE_EMPTY_OUTLINE)) {
            ImitateEntry prev;
            synchronized (IMITATE_LOCK) {
                prev = IMITATES.remove(key);
                if (prev != null) {
                    imitateCount = IMITATES.size();
                    if (prev.largeCollision()) largeImitateCount--;
                }
            }
            if (prev != null) {
                if ((prev.flags & IMITATE_REDSTONE) != 0) {
                    notifyImitateRedstone(ad, dim, x, y, z);
                }
                Mc264CollisionPolicy.broadcastImitateDelta(ad, dim, posLong, 0, 0.0f, 0, ownerSlot);
            }
            return replyBool(out, outCap, true);
        }
        BlockState target = null;
        if (stateId != 0) {
            target = ad.resolveBlockState(stateId, "set_block_imitate");
            if (target == null || target.isAir()) {
                return replyBool(out, outCap, false);
            }
        }
        ImitateEntry next = new ImitateEntry(target, maxProg, flags, ownerSlot, isLargeCollision(target, flags));
        ImitateEntry prev;
        synchronized (IMITATE_LOCK) {
            if (!IMITATES.containsKey(key) && IMITATES.size() >= MAX_IMITATE_ENTRIES) {
                return replyBool(out, outCap, false);
            }
            prev = IMITATES.put(key, next);
            imitateCount = IMITATES.size();
            int delta = (next.largeCollision() ? 1 : 0) - (prev != null && prev.largeCollision() ? 1 : 0);
            if (delta != 0) largeImitateCount += delta;
        }
        if (((flags & IMITATE_REDSTONE) != 0) || (prev != null && (prev.flags & IMITATE_REDSTONE) != 0)) {
            notifyImitateRedstone(ad, dim, x, y, z);
        }
        int wireSid = target != null ? Block.getId(target) : 0;
        Mc264CollisionPolicy.broadcastImitateDelta(ad, dim, posLong, wireSid, maxProg, flags, ownerSlot);
        return replyBool(out, outCap, true);
    }

    private static void notifyImitateRedstone(Mc264Adapter ad, int dim, int x, int y, int z) {
        if (ad == null) return;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return;
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null || !sl.hasChunk(x >> 4, z >> 4)) return;
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos)) return;
        Block blk = sl.getBlockState(pos).getBlock();
        sl.updateNeighborsAt(pos, blk, null);
    }

    static void clearImitate(int dim, BlockPos pos) {
        if (imitateCount == 0 || pos == null) return;
        long pl = pos.asLong();
        ImitateEntry prev;
        synchronized (IMITATE_LOCK) {
            prev = IMITATES.remove(new DimPos(dim, pl));
            if (prev != null) {
                imitateCount = IMITATES.size();
                if (prev.largeCollision()) largeImitateCount--;
            }
        }
        if (prev != null) {
            Mc264CollisionPolicy.broadcastImitateDelta(Mc264Adapter.activeAdapter(), dim, pl, 0, 0.0f, 0, prev.ownerSlot());
        }
    }

    static ItemStack resolveImitateClone(LevelReader level, BlockPos pos, boolean includeData) {
        if (!hasAnyImitates() || pos == null || !(level instanceof Level lvl) || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return null;
        }
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || e.state == null || (e.flags & IMITATE_CLONE_ITEM) == 0) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            ItemStack stack = e.state.getCloneItemStack(level, pos, includeData);
            if (stack != null && !stack.isEmpty() && (e.flags & IMITATE_CLONE_GHOST_SUFFIX) != 0) {
                stack = stack.copy();
                Component base = stack.getItemName();
                stack.set(DataComponents.ITEM_NAME, base.copy().append("..?"));
            }
            return stack;
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static float applyImitateDestroyProgress(BlockGetter level, BlockPos pos, Player player, float fallback) {
        if (!hasAnyImitates() || pos == null || player == null || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return fallback;
        }
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return fallback;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || e.state == null || (e.flags & IMITATE_DESTROY_PROGRESS) == 0) return fallback;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            float p = e.state.getDestroyProgress(player, level, pos);
            if (e.maxDestroyProgress > 0.0f && p > e.maxDestroyProgress) {
                p = e.maxDestroyProgress;
            }
            return p;
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static VoxelShape resolveImitateShape(Block self, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null) return null;
        if ((e.flags & IMITATE_EMPTY_OUTLINE) != 0) return Shapes.empty();
        if ((e.flags & IMITATE_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getShape(level, pos, ctx);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static VoxelShape resolveImitateInteractionShape(Block self, BlockGetter level, BlockPos pos) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null) return null;
        if ((e.flags & IMITATE_EMPTY_OUTLINE) != 0) return Shapes.empty();
        if ((e.flags & IMITATE_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getInteractionShape(level, pos);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static VoxelShape resolveImitateVisualShape(Block self, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null) return null;
        if ((e.flags & IMITATE_EMPTY_OUTLINE) != 0) return Shapes.empty();
        if ((e.flags & IMITATE_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) return null;
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getVisualShape(level, pos, ctx);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    /**
     * {@code redirectInvoke} hook replacing {@code BlockState.hasLargeCollisionShape()} inside
     * {@code BlockCollisions.computeNext()}.
     *
     * <p>Minecraft computes {@code BlockStateBase.Cache.largeCollisionShape} once at registration
     * from the base {@link MarrowBlock} shape, so {@code BlockCollisions} skips the 1-block outer
     * cursor shell for a {@link MarrowBlock} imitating a fence, wall, or closed fence gate via
     * {@link #IMITATE_COLLISION_SHAPE}. Returning {@code true} for those positions lets entities
     * collide with shapes extending past the unit cube without disabling static shape caching on
     * unrelated blocks.
     */
    public static boolean hasLargeCollisionShape(BlockState state, CollisionGetter level, BlockPos pos) {
        if (state.hasLargeCollisionShape()) return true;
        if (largeImitateCount == 0 && remoteLargeImitateCount == 0) return false;
        if (pos == null || !(state.getBlock() instanceof MarrowBlock)) return false;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return false;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        return e != null && e.largeCollision() && e.state.getBlock() != state.getBlock();
    }

    static VoxelShape resolveImitateCollisionShape(Block self, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (!hasAnyImitates() || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) return null;
        Level lvl = Mc264CollisionPolicy.levelOf(level);
        if (lvl == null) return null;
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || (e.flags & IMITATE_COLLISION_SHAPE) == 0 || e.state == null || e.state.getBlock() == self) {
            return null;
        }
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getCollisionShape(level, pos, ctx);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static float resolveImitateExplosionResistance(Level lvl, int dim, long posLong, Block self) {
        if (!hasAnyImitates() || lvl == null) return -1.0f;
        ImitateEntry e = lookupImitate(lvl, dim, posLong);
        if (e == null || (e.flags & IMITATE_EXPLOSION_RESISTANCE) == 0 || e.state == null || e.state.getBlock() == self) {
            return -1.0f;
        }
        return e.state.getBlock().getExplosionResistance();
    }

    static int resolveImitateOwnSignal(Block self, Level lvl, BlockPos pos) {
        if (!hasAnyImitates() || lvl == null || pos == null || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return 0;
        }
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || (e.flags & IMITATE_REDSTONE) == 0 || e.state == null || e.state.getBlock() == self) {
            return 0;
        }
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return e.state.getOwnSignal(lvl, pos);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    static int resolveImitateSignal(Block self, Level lvl, BlockPos pos, Direction direction, boolean direct) {
        if (!hasAnyImitates() || lvl == null || pos == null || direction == null || Boolean.TRUE.equals(IN_IMITATE.get())) {
            return 0;
        }
        ImitateEntry e = lookupImitate(lvl, Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (e == null || (e.flags & IMITATE_REDSTONE) == 0 || e.state == null || e.state.getBlock() == self) {
            return 0;
        }
        IN_IMITATE.set(Boolean.TRUE);
        try {
            return direct ? e.state.getDirectSignal(lvl, pos, direction) : e.state.getSignal(lvl, pos, direction);
        } finally {
            IN_IMITATE.set(Boolean.FALSE);
        }
    }

    /** Returns {@code true} when {@code entity} is a {@link LivingEntity} wearing {@code minecraft:frost_walker}. */
    static boolean hasFrostWalker(Entity entity) {
        if (!(entity instanceof LivingEntity le) || le.level() == null) return false;
        Optional<Holder.Reference<Enchantment>> fw =
            le.level().registryAccess().lookup(Registries.ENCHANTMENT).flatMap(r -> r.get(Enchantments.FROST_WALKER));
        return fw.isPresent() && EnchantmentHelper.getEnchantmentLevel(fw.get(), le) > 0;
    }

    /**
     * {@code headFilterFloatOrVeto} hook on {@code ItemEntity.hurtServer(ServerLevel, DamageSource, float)}.
     * Reuses {@code HOOK_COMBAT_DAMAGE} with {@link HostCoreRuntime#COMBAT_FLAG_ITEM_ENTITY}.
     */
    public static float onItemEntityHurt(ItemEntity victim, ServerLevel level, DamageSource source, float amount) {
        float safeAmount = Float.isFinite(amount) && amount > 0.0f ? amount : 0.0f;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || victim == null || level == null) return safeAmount;
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_COMBAT_DAMAGE) == 0L) return safeAmount;
        Entity attacker = source != null ? source.getEntity() : null;
        long dtHash = 0L;
        int flags = HostCoreRuntime.COMBAT_FLAG_ITEM_ENTITY;
        if (source != null) {
            Optional<ResourceKey<DamageType>> dtKey = source.typeHolder().unwrapKey();
            if (dtKey.isPresent()) {
                dtHash = Xxh64.hash(dtKey.get().identifier().toString());
            }
            flags |= Mc264Adapter.combatFlagsFor(source, attacker);
        }
        ItemStack stack = victim.getItem();
        long itemHash = 0L;
        if (stack != null && !stack.isEmpty()) {
            Identifier iid = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (iid != null) itemHash = Xxh64.hash(iid.toString());
        }
        BlockPos bp = victim.blockPosition();
        return rt.dispatchItemEntityHurt(
            attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L,
            Mc264Adapter.liveEntityId(victim.getId()),
            dtHash,
            itemHash,
            Mc264Adapter.dimensionId(level),
            bp.getX(), bp.getY(), bp.getZ(),
            safeAmount,
            flags
        );
    }

    /**
     * Redirects {@code ServerPlayer.sendBuildLimitMessage(boolean, int)} inside
     * {@code ServerGamePacketListenerImpl.handleUseItemOn}.
     *
     * <p>Vanilla {@code 26.4.1} unconditionally calls {@code sendBuildLimitMessage(true, maxY)} in
     * the {@code awaitingPositionFromClient != null} branch even when the clicked block is far
     * below {@code maxY} (for example, a back-to-back client-predicted {@code OFF_HAND} packet
     * right after {@code MAIN_HAND} mounts a player onto a seat).
     */
    public static void onSendBuildLimitMessage(
        ServerPlayer player, boolean tooHigh, int limit, ServerboundUseItemOnPacket packet
    ) {
        if (player == null) return;
        if (tooHigh && packet != null && packet.hitResult() != null) {
            int y = packet.hitResult().getBlockPos().getY();
            if (y < limit) {
                return;
            }
            if (player.isPassenger() && packet.hand() == InteractionHand.OFF_HAND) {
                return;
            }
        }
        player.sendBuildLimitMessage(tooHigh, limit);
    }

    /** {@code tailFilterReturn} hook on {@code NodeEvaluator.isBurningBlock(BlockState)}. */
    public static boolean filterIsBurningBlock(boolean orig, BlockState state) {
        if (orig || burningCount == 0 || state == null) return orig;
        if (!BURNING_PATH_BLOCKS.contains(state.getBlock())) return false;
        if (state.hasProperty(BlockStateProperties.LIT)) {
            return Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT));
        }
        return true;
    }

    /** {@code tail} hook on {@code AbstractThrownPotion.douseFire(BlockPos)}. */
    public static void onPotionDouseFire(AbstractThrownPotion potion, BlockPos pos) {
        if (extinguishCount == 0 || potion == null || pos == null) return;
        Level level = potion.level();
        if (level == null || level.isClientSide()) return;
        BlockState state = level.getBlockState(pos);
        if (!WATER_EXTINGUISH_BLOCKS.contains(state.getBlock())) return;
        if (state.hasProperty(BlockStateProperties.LIT)) {
            if (Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT))) {
                level.setBlock(pos, state.setValue(BlockStateProperties.LIT, Boolean.FALSE), 3);
                level.playSound(null, pos, SoundEvents.GENERIC_EXTINGUISH_FIRE, SoundSource.BLOCKS, 0.8f, 1.0f);
            }
        } else {
            extinguishUnlitToAir(level, pos);
        }
    }

    /** Extinguishes a non-waterloggable {@code MBLX_WATER_EXTINGUISHES} block (such as a bonfire) to air. */
    static void extinguishUnlitToAir(LevelAccessor level, BlockPos pos) {
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 1.2f, 0.6f);
        if (level instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.CLOUD, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 5, 0.25, 0.2, 0.25, 0.02);
            sl.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 2, 0.2, 0.2, 0.2, 0.01);
        }
    }

    /** Relights an unlit, non-waterlogged {@code LIT} block when hit by a burning projectile. */
    static void tryProjectileRelight(ServerLevel level, BlockPos pos, BlockState state, Projectile projectile) {
        if (projectile == null || !projectile.isOnFire() || !projectile.mayInteract(level, pos)) return;
        if (!state.hasProperty(BlockStateProperties.LIT) || Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT))) return;
        if (state.hasProperty(BlockStateProperties.WATERLOGGED) && Boolean.TRUE.equals(state.getValue(BlockStateProperties.WATERLOGGED))) return;
        level.setBlock(pos, state.setValue(BlockStateProperties.LIT, Boolean.TRUE), 11);
    }

    /** Rotates 4-way boolean {@code north/east/south/west} properties when all four exist on {@code state}. */
    static BlockState rotateFourWay(BlockState state, Rotation rotation) {
        if (rotation == Rotation.NONE) return state;
        BooleanProperty n = findBool(state, "north");
        BooleanProperty e = findBool(state, "east");
        BooleanProperty s = findBool(state, "south");
        BooleanProperty w = findBool(state, "west");
        if (n == null || e == null || s == null || w == null) return state;
        boolean vn = state.getValue(n);
        boolean ve = state.getValue(e);
        boolean vs = state.getValue(s);
        boolean vw = state.getValue(w);
        return switch (rotation) {
            case CLOCKWISE_90 -> state.setValue(n, vw).setValue(e, vn).setValue(s, ve).setValue(w, vs);
            case CLOCKWISE_180 -> state.setValue(n, vs).setValue(e, vw).setValue(s, vn).setValue(w, ve);
            case COUNTERCLOCKWISE_90 -> state.setValue(n, ve).setValue(e, vs).setValue(s, vw).setValue(w, vn);
            default -> state;
        };
    }

    /** Mirrors 4-way boolean {@code north/east/south/west} properties when the mirrored pair exists. */
    static BlockState mirrorFourWay(BlockState state, Mirror mirror) {
        if (mirror == Mirror.LEFT_RIGHT) {
            BooleanProperty n = findBool(state, "north");
            BooleanProperty s = findBool(state, "south");
            if (n != null && s != null) {
                boolean vn = state.getValue(n);
                return state.setValue(n, state.getValue(s)).setValue(s, vn);
            }
        } else if (mirror == Mirror.FRONT_BACK) {
            BooleanProperty e = findBool(state, "east");
            BooleanProperty w = findBool(state, "west");
            if (e != null && w != null) {
                boolean ve = state.getValue(e);
                return state.setValue(e, state.getValue(w)).setValue(w, ve);
            }
        }
        return state;
    }

    private static BooleanProperty findBool(BlockState state, String name) {
        Property<?> p = state.getBlock().getStateDefinition().getProperty(name);
        return p instanceof BooleanProperty bp ? bp : null;
    }
}