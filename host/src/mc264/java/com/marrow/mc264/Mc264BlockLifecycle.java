package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.Xxh64;
import com.mojang.datafixers.util.Either;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ParticleUtils;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Unit;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.phys.Vec3;

/**
 * Common, dedicated-server-safe Minecraft {@code 26.4.1} block lifecycle hooks and helpers:
 * <ul>
 *   <li>{@code BEV_NOTE_BLOCK_PLAY} ({@code NoteBlock.playNote})</li>
 *   <li>{@code BEV_OPEN_CHANGED} ({@code DoorBlock}, {@code TrapDoorBlock}, and
 *       {@code FenceGateBlock} non-click {@code OPEN} transitions)</li>
 *   <li>{@code BEV_FALL_ON} fall-distance preservation across {@code Entity.checkFallDamage}</li>
 *   <li>{@code MBLX_SUSTAIN_PLANT_WHEN_FULL} ({@code VegetationBlock.mayPlaceOn})</li>
 *   <li>{@code MBLX_CLIMBABLE_PLAYER_DRY} ({@code LivingEntity.onClimbable}) + per-slot runtime
 *       flag-disable overrides synced over {@code marrow:block_sync} ({@code MBS1_BLOCK_FLAG_SET})</li>
 *   <li>{@code MEXT}/{@code MBAP} declarative {@code MarrowBlock.animateTick} ambient particles</li>
 * </ul>
 */
public final class Mc264BlockLifecycle {
    private static final long NOTE_BLOCK_HASH = Xxh64.hash("minecraft:note_block");
    // Lazily populated so loading this class before Bootstrap never touches SoundEvents.
    private static volatile long[] instrumentHashes;

    private static final Set<Block> SUSTAIN_PLANT_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<Block> CLIMBABLE_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static volatile int sustainPlantCount;
    private static volatile int climbableCount;

    record SlotBlock(int slot, long blockHash) {}
    record FlagOverrideSnapshot(int slot, long blockHash, int disabledMask) {}

    private static final Object FLAG_LOCK = new Object();
    private static final HashMap<SlotBlock, Integer> DISABLED_BY_SLOT = new HashMap<>();
    private static final ConcurrentHashMap<Long, Integer> DISABLED_MERGED = new ConcurrentHashMap<>();
    private static volatile int disabledCount;

    private static final HashMap<SlotBlock, Integer> REMOTE_DISABLED_BY_SLOT = new HashMap<>();
    private static final ConcurrentHashMap<Long, Integer> REMOTE_DISABLED_MERGED = new ConcurrentHashMap<>();
    private static volatile int remoteDisabledCount;

    // Preserves reduced entity.fallDistance across Entity.checkFallDamage's trailing resetFallDistance().
    private static volatile int pendingFallEntityId = Integer.MIN_VALUE;
    private static volatile double pendingFallDist;
    private static volatile long pendingFallTick;

    // BEV_OPEN_CHANGED (#1089): carries the triggering Explosion across DoorBlock.onExplosionHit -> setOpen.
    private static final ThreadLocal<Explosion> ACTIVE_DOOR_EXPLOSION = new ThreadLocal<>();
    // [0] = active BEV_OPEN_CHANGED dispatch depth, [1] = nested events dispatched/deferred under the root.
    private static final ThreadLocal<int[]> OPEN_CHANGED_GUARD = ThreadLocal.withInitial(() -> new int[2]);
    static final int MAX_OPEN_CHANGED_DEPTH = 4;
    static final int MAX_OPEN_CHANGED_CHAIN = 16;

    // Zero-allocation same-tick ring preventing a DoorBlock from emitting BEV_OPEN_CHANGED twice when
    // redstone neighborChanged updates both the lower and upper halves in the same tick.
    private static final int DOOR_DEDUP_CAP = 64;
    private static final byte DOOR_DEDUP_OPEN = 1;
    private static final byte DOOR_DEDUP_UPPER = 2;
    private static final Object DOOR_DEDUP_LOCK = new Object();
    private static final long[] DOOR_DEDUP_TICK = new long[DOOR_DEDUP_CAP];
    private static final long[] DOOR_DEDUP_POS = new long[DOOR_DEDUP_CAP];
    private static final int[] DOOR_DEDUP_DIM = new int[DOOR_DEDUP_CAP];
    private static final byte[] DOOR_DEDUP_META = new byte[DOOR_DEDUP_CAP];
    private static int doorDedupCursor;
    private static int doorDedupCount;

    // Cached 64-bit particle hash -> ParticleType index for MBAP animateTick (rebuilt on registry/pack change).
    private static volatile Map<Long, ParticleType<?>> particleByHash64;
    private static volatile int particleIndexSize = -1;
    private static volatile long particleIndexEpoch = -1L;

    private Mc264BlockLifecycle() {}

    /** Returns the cached {@code xxh64(instrument.getSerializedName(), 0)} for {@code inst}. */
    static long instrumentHash(NoteBlockInstrument inst) {
        if (inst == null) return 0L;
        long[] table = instrumentHashes;
        if (table == null) {
            NoteBlockInstrument[] vals = NoteBlockInstrument.values();
            long[] built = new long[vals.length];
            for (int i = 0; i < vals.length; i++) {
                built[i] = Xxh64.hash(vals[i].getSerializedName());
            }
            table = built;
            instrumentHashes = built;
        }
        int ord = inst.ordinal();
        return ord >= 0 && ord < table.length ? table[ord] : Xxh64.hash(inst.getSerializedName());
    }

    /** Updates fast-path block-flag sets when a {@link MarrowBlock} is registered. */
    static void registerBlockFlags(Block blk, McntDefs.BlockExtras ex) {
        if (blk == null || ex == null) return;
        if (ex.hasFlag(McntDefs.MBLX_SUSTAIN_PLANT_WHEN_FULL)) {
            SUSTAIN_PLANT_BLOCKS.add(blk);
        } else {
            SUSTAIN_PLANT_BLOCKS.remove(blk);
        }
        if (ex.hasFlag(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY)) {
            CLIMBABLE_BLOCKS.add(blk);
        } else {
            CLIMBABLE_BLOCKS.remove(blk);
        }
        sustainPlantCount = SUSTAIN_PLANT_BLOCKS.size();
        climbableCount = CLIMBABLE_BLOCKS.size();
    }

    /** Clears all runtime flag overrides and transient fall-preserve state (server stop / shutdown). */
    public static void reset() {
        synchronized (FLAG_LOCK) {
            DISABLED_BY_SLOT.clear();
            DISABLED_MERGED.clear();
            disabledCount = 0;
        }
        pendingFallEntityId = Integer.MIN_VALUE;
        pendingFallDist = 0.0;
        pendingFallTick = 0L;
        ACTIVE_DOOR_EXPLOSION.remove();
        synchronized (DOOR_DEDUP_LOCK) {
            doorDedupCursor = 0;
            doorDedupCount = 0;
        }
        resetRemoteClient();
    }

    /** Clears remote-client S2C-mirrored block flag overrides on disconnect. */
    public static void resetRemoteClient() {
        synchronized (FLAG_LOCK) {
            REMOTE_DISABLED_BY_SLOT.clear();
            REMOTE_DISABLED_MERGED.clear();
            remoteDisabledCount = 0;
        }
    }

    /** Returns the number of distinct blocks with an active server-side flag-disable override. */
    static int disabledBlockCount() {
        return disabledCount;
    }

    /** Returns the number of distinct blocks with an active remote-client flag-disable override. */
    static int remoteDisabledBlockCount() {
        return remoteDisabledCount;
    }

    /** Handles {@link HostCallCodec#HC_SET_BLOCK_FLAG_OVERRIDE} (20 B request -> 1 B bool). */
    static int hcSetBlockFlagOverride(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int slot = HostCallCodec.getLe32(in, 0);
        long blockHash = HostCallCodec.getLe64(in, 4);
        int flagMask = HostCallCodec.getLe32(in, 12);
        int en = in[16] & 0xFF;
        if (slot < 0 || blockHash == 0L || flagMask == 0
            || (flagMask & ~HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK) != 0
            || en > 1 || in[17] != 0 || in[18] != 0 || in[19] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int newSlotMask = applyFlagOverride(slot, blockHash, flagMask, en == 1, false);
        if (newSlotMask < 0) {
            out[0] = 0;
            return 1;
        }
        Mc264CollisionPolicy.broadcastBlockFlagDelta(ad, slot, blockHash, newSlotMask);
        out[0] = 1;
        return 1;
    }

    /**
     * Applies a per-slot flag enable/disable toggle. Returns the resulting slot {@code disabledMask}
     * ({@code >= 0}), or {@code -1} when capacity is exceeded or arguments are invalid.
     */
    static int applyFlagOverride(int slot, long blockHash, int flagMask, boolean enabled, boolean remote) {
        if (slot < 0 || blockHash == 0L || flagMask == 0
            || (flagMask & ~HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK) != 0) {
            return -1;
        }
        synchronized (FLAG_LOCK) {
            HashMap<SlotBlock, Integer> bySlot = remote ? REMOTE_DISABLED_BY_SLOT : DISABLED_BY_SLOT;
            ConcurrentHashMap<Long, Integer> merged = remote ? REMOTE_DISABLED_MERGED : DISABLED_MERGED;
            SlotBlock key = new SlotBlock(slot, blockHash);
            Integer prevObj = bySlot.get(key);
            int prev = prevObj != null ? prevObj.intValue() : 0;
            int next = enabled ? (prev & ~flagMask) : (prev | flagMask);
            if (next == 0) {
                if (prevObj != null) bySlot.remove(key);
            } else {
                if (prevObj == null && bySlot.size() >= HostCallCodec.BLOCK_FLAG_OVERRIDE_MAX_ENTRIES) {
                    return -1;
                }
                bySlot.put(key, Integer.valueOf(next));
            }
            recomputeDisabledLocked(bySlot, merged, blockHash);
            if (remote) {
                remoteDisabledCount = merged.size();
            } else {
                disabledCount = merged.size();
            }
            return next;
        }
    }

    /** Sets the exact remote-client {@code disabledMask} for {@code (slot, blockHash)} from {@code MBS1}. */
    static boolean applyRemoteFlagMask(int slot, long blockHash, int disabledMask) {
        if (slot < 0 || blockHash == 0L || (disabledMask & ~HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK) != 0) {
            return false;
        }
        synchronized (FLAG_LOCK) {
            SlotBlock key = new SlotBlock(slot, blockHash);
            if (disabledMask == 0) {
                REMOTE_DISABLED_BY_SLOT.remove(key);
            } else {
                if (!REMOTE_DISABLED_BY_SLOT.containsKey(key)
                    && REMOTE_DISABLED_BY_SLOT.size() >= HostCallCodec.BLOCK_FLAG_OVERRIDE_MAX_ENTRIES) {
                    return false;
                }
                REMOTE_DISABLED_BY_SLOT.put(key, Integer.valueOf(disabledMask));
            }
            recomputeDisabledLocked(REMOTE_DISABLED_BY_SLOT, REMOTE_DISABLED_MERGED, blockHash);
            remoteDisabledCount = REMOTE_DISABLED_MERGED.size();
            return true;
        }
    }

    /** Clears all server-side flag-disable overrides owned by {@code slot}. */
    static boolean clearFlagOverridesBySlot(int slot) {
        return clearFlagsBySlot(slot, false);
    }

    /** Clears all remote-client flag-disable overrides owned by {@code slot}. */
    static void clearRemoteFlagOverridesBySlot(int slot) {
        clearFlagsBySlot(slot, true);
    }

    private static boolean clearFlagsBySlot(int slot, boolean remote) {
        if (slot < 0) return false;
        if ((remote ? remoteDisabledCount : disabledCount) == 0) return false;
        synchronized (FLAG_LOCK) {
            HashMap<SlotBlock, Integer> bySlot = remote ? REMOTE_DISABLED_BY_SLOT : DISABLED_BY_SLOT;
            ConcurrentHashMap<Long, Integer> merged = remote ? REMOTE_DISABLED_MERGED : DISABLED_MERGED;
            ArrayList<SlotBlock> victims = null;
            for (SlotBlock k : bySlot.keySet()) {
                if (k.slot() == slot) {
                    if (victims == null) victims = new ArrayList<>();
                    victims.add(k);
                }
            }
            if (victims == null) return false;
            for (int i = 0; i < victims.size(); i++) {
                SlotBlock k = victims.get(i);
                bySlot.remove(k);
                recomputeDisabledLocked(bySlot, merged, k.blockHash());
            }
            if (remote) {
                remoteDisabledCount = merged.size();
            } else {
                disabledCount = merged.size();
            }
            return true;
        }
    }

    static List<FlagOverrideSnapshot> snapshotFlagOverrides() {
        if (disabledCount == 0) return List.of();
        synchronized (FLAG_LOCK) {
            if (DISABLED_BY_SLOT.isEmpty()) return List.of();
            ArrayList<FlagOverrideSnapshot> out = new ArrayList<>(DISABLED_BY_SLOT.size());
            for (Map.Entry<SlotBlock, Integer> e : DISABLED_BY_SLOT.entrySet()) {
                out.add(new FlagOverrideSnapshot(e.getKey().slot(), e.getKey().blockHash(), e.getValue().intValue()));
            }
            return out;
        }
    }

    private static void recomputeDisabledLocked(
        HashMap<SlotBlock, Integer> bySlot,
        ConcurrentHashMap<Long, Integer> merged,
        long blockHash
    ) {
        int acc = 0;
        for (Map.Entry<SlotBlock, Integer> e : bySlot.entrySet()) {
            if (e.getKey().blockHash() == blockHash) {
                acc |= e.getValue().intValue();
            }
        }
        if (acc == 0) {
            merged.remove(Long.valueOf(blockHash));
        } else {
            merged.put(Long.valueOf(blockHash), Integer.valueOf(acc));
        }
    }

    /** Returns {@code true} when {@code flagBit} is currently disabled on {@code blockHash}. */
    static boolean isBlockFlagDisabled(boolean clientSide, long blockHash, int flagBit) {
        if (clientSide && remoteDisabledCount > 0) {
            Integer m = REMOTE_DISABLED_MERGED.get(Long.valueOf(blockHash));
            return m != null && (m.intValue() & flagBit) != 0;
        }
        if (disabledCount == 0) return false;
        Integer m = DISABLED_MERGED.get(Long.valueOf(blockHash));
        return m != null && (m.intValue() & flagBit) != 0;
    }

    /**
     * {@code afterInvoke} on {@code Level.blockEvent} inside {@code NoteBlock.playNote}.
     * Dispatches {@link HostCallCodec#BEV_NOTE_BLOCK_PLAY} on {@link ServerLevel} when the note
     * actually plays (not muffled by a block above).
     */
    public static void onNoteBlockPlay(Entity entity, BlockState state, Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel sl) || state == null || pos == null) return;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks()) return;
        if (!state.hasProperty(NoteBlock.INSTRUMENT) || !state.hasProperty(NoteBlock.NOTE)) return;
        NoteBlockInstrument inst = state.getValue(NoteBlock.INSTRUMENT);
        int note = Math.clamp(state.getValue(NoteBlock.NOTE).intValue(), 0, 24);
        int instOrd = inst.ordinal() & 0xFF;
        long instHash = instrumentHash(inst);
        int flags = entity != null ? Mc264CraftBlockOps.entityFlags(entity) : 0;
        long entityId = entity != null ? Mc264Adapter.liveEntityId(entity.getId()) : 0L;
        int dim = Mc264Adapter.dimensionId(sl);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        int stateId = Block.getId(state);
        if (rt.isInHostCall() || rt.isInNativeDispatch()) {
            rt.deferPostDispatch(() -> rt.invokeBlockEvent(
                HostCallCodec.BEV_NOTE_BLOCK_PLAY, 255, note, instOrd, flags,
                dim, x, y, z, x, y, z,
                0, stateId, NOTE_BLOCK_HASH, entityId, instHash, 1, 0
            ));
            return;
        }
        rt.invokeBlockEvent(
            HostCallCodec.BEV_NOTE_BLOCK_PLAY, 255, note, instOrd, flags,
            dim, x, y, z, x, y, z,
            0, stateId, NOTE_BLOCK_HASH, entityId, instHash, 1, 0
        );
    }

    private static HostCoreRuntime activeOpenChangedRuntime() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return null;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.isInitialized() || rt.isShutdown()
            || !rt.hasActiveBlockEvent() || !rt.hasActiveExtHooks()) {
            return null;
        }
        return rt;
    }

    /**
     * {@code redirectInvoke} on {@code Level.setBlock(BlockPos, BlockState, int)} inside
     * {@code DoorBlock.neighborChanged}, {@code TrapDoorBlock.neighborChanged}, and
     * {@code FenceGateBlock.neighborChanged}. Captures the live pre-write state before calling
     * {@code setBlock} (required because {@code TrapDoorBlock.neighborChanged} overwrites its
     * {@code state} parameter before calling {@code setBlock}) and emits
     * {@link HostCallCodec#BEV_OPEN_CHANGED} with {@link HostCallCodec#OPEN_CAUSE_REDSTONE} only
     * on the server when {@code .BlockEvent} is subscribed and {@code OPEN} actually flipped.
     */
    public static boolean onRedstoneOpenSetBlock(Level level, BlockPos pos, BlockState newState, int flags) {
        if (level == null) return false;
        if (!(level instanceof ServerLevel sl) || pos == null || newState == null) {
            return level.setBlock(pos, newState, flags);
        }
        HostCoreRuntime rt = activeOpenChangedRuntime();
        if (rt == null) {
            return sl.setBlock(pos, newState, flags);
        }
        BlockState oldState = sl.getBlockState(pos);
        boolean changed = sl.setBlock(pos, newState, flags);
        if (changed) {
            emitOpenChangedIfFlipped(
                rt, sl, pos, oldState, sl.getBlockState(pos), HostCallCodec.OPEN_CAUSE_REDSTONE, null
            );
        }
        return changed;
    }

    /**
     * {@code redirectInvoke} on {@code DoorBlock.setOpen} inside {@code DoorBlock.onExplosionHit}.
     * Scopes the triggering {@link Explosion} so {@link #onDoorSetOpen} reports
     * {@link HostCallCodec#OPEN_CAUSE_EXPLOSION} and the explosion's source entity without firing
     * twice.
     */
    public static void onDoorExplosionSetOpen(
        DoorBlock self,
        Entity entity,
        Level level,
        BlockState state,
        BlockPos pos,
        boolean open,
        Explosion explosion
    ) {
        if (self == null) return;
        if (!(level instanceof ServerLevel) || explosion == null || activeOpenChangedRuntime() == null) {
            self.setOpen(entity, level, state, pos, open);
            return;
        }
        Explosion prev = ACTIVE_DOOR_EXPLOSION.get();
        ACTIVE_DOOR_EXPLOSION.set(explosion);
        try {
            self.setOpen(entity, level, state, pos, open);
        } finally {
            if (prev == null) {
                ACTIVE_DOOR_EXPLOSION.remove();
            } else {
                ACTIVE_DOOR_EXPLOSION.set(prev);
            }
        }
    }

    /**
     * {@code afterInvoke} on {@code Level.gameEvent} inside {@code DoorBlock.setOpen}.
     * Emits {@link HostCallCodec#BEV_OPEN_CHANGED} with {@link HostCallCodec#OPEN_CAUSE_ENTITY}
     * (or {@link HostCallCodec#OPEN_CAUSE_EXPLOSION} when entered from
     * {@link #onDoorExplosionSetOpen}).
     */
    public static void onDoorSetOpen(Entity entity, Level level, BlockState oldState, BlockPos pos) {
        if (!(level instanceof ServerLevel sl) || oldState == null || pos == null) return;
        HostCoreRuntime rt = activeOpenChangedRuntime();
        if (rt == null) return;
        Explosion exp = entity == null ? ACTIVE_DOOR_EXPLOSION.get() : null;
        if (exp != null) {
            ACTIVE_DOOR_EXPLOSION.remove();
        }
        int cause = exp != null ? HostCallCodec.OPEN_CAUSE_EXPLOSION : HostCallCodec.OPEN_CAUSE_ENTITY;
        Entity actor = exp != null ? explosionSourceEntity(exp) : entity;
        emitOpenChangedIfFlipped(rt, sl, pos, oldState, sl.getBlockState(pos), cause, actor);
    }

    /**
     * {@code afterInvoke} on {@code TrapDoorBlock.toggle} in {@code TrapDoorBlock.onExplosionHit}
     * and on {@code ServerLevel.gameEvent} in {@code FenceGateBlock.onExplosionHit}.
     */
    public static void onExplosionOpenChanged(
        BlockState oldState,
        ServerLevel level,
        BlockPos pos,
        Explosion explosion
    ) {
        if (level == null || oldState == null || pos == null) return;
        HostCoreRuntime rt = activeOpenChangedRuntime();
        if (rt == null) return;
        emitOpenChangedIfFlipped(
            rt, level, pos, oldState, level.getBlockState(pos),
            HostCallCodec.OPEN_CAUSE_EXPLOSION, explosionSourceEntity(explosion)
        );
    }

    private static Entity explosionSourceEntity(Explosion explosion) {
        if (explosion == null) return null;
        LivingEntity indirect = explosion.getIndirectSourceEntity();
        return indirect != null ? indirect : explosion.getDirectSourceEntity();
    }

    private static boolean isDuplicateDoorRedstoneHalf(
        long tick, int dim, long lowerPos64, boolean newOpen, boolean isUpper
    ) {
        byte meta = (byte) ((newOpen ? DOOR_DEDUP_OPEN : 0) | (isUpper ? DOOR_DEDUP_UPPER : 0));
        synchronized (DOOR_DEDUP_LOCK) {
            for (int i = 0; i < doorDedupCount; i++) {
                int idx = (doorDedupCursor - 1 - i + DOOR_DEDUP_CAP) & (DOOR_DEDUP_CAP - 1);
                if (DOOR_DEDUP_TICK[idx] == tick
                    && DOOR_DEDUP_DIM[idx] == dim
                    && DOOR_DEDUP_POS[idx] == lowerPos64) {
                    byte prev = DOOR_DEDUP_META[idx];
                    boolean prevOpen = (prev & DOOR_DEDUP_OPEN) != 0;
                    boolean prevUpper = (prev & DOOR_DEDUP_UPPER) != 0;
                    if (prevOpen == newOpen && prevUpper != isUpper) {
                        return true;
                    }
                    DOOR_DEDUP_META[idx] = meta;
                    return false;
                }
            }
            int slot = doorDedupCursor;
            DOOR_DEDUP_TICK[slot] = tick;
            DOOR_DEDUP_DIM[slot] = dim;
            DOOR_DEDUP_POS[slot] = lowerPos64;
            DOOR_DEDUP_META[slot] = meta;
            doorDedupCursor = (slot + 1) & (DOOR_DEDUP_CAP - 1);
            if (doorDedupCount < DOOR_DEDUP_CAP) {
                doorDedupCount++;
            }
            return false;
        }
    }

    private static void emitOpenChangedIfFlipped(
        HostCoreRuntime rt,
        ServerLevel sl,
        BlockPos pos,
        BlockState oldState,
        BlockState newState,
        int cause,
        Entity actor
    ) {
        if (sl.isClientSide() || oldState == null || newState == null) return;
        if (!oldState.hasProperty(BlockStateProperties.OPEN) || !newState.hasProperty(BlockStateProperties.OPEN)) {
            return;
        }
        boolean oldOpen = oldState.getValue(BlockStateProperties.OPEN).booleanValue();
        boolean newOpen = newState.getValue(BlockStateProperties.OPEN).booleanValue();
        if (oldOpen == newOpen) return;

        int dim = Mc264Adapter.dimensionId(sl);
        Block blk = newState.getBlock();
        boolean isDoor = blk instanceof DoorBlock && newState.hasProperty(DoorBlock.HALF);
        BlockPos otherDoorPos = null;
        if (isDoor) {
            boolean isUpper = newState.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
            otherDoorPos = isUpper ? pos.below() : pos.above();
            if (cause == HostCallCodec.OPEN_CAUSE_REDSTONE) {
                BlockPos lower = isUpper ? otherDoorPos : pos;
                long lowerPos64 = WorldEventGate.packBlockPos(lower.getX(), lower.getY(), lower.getZ());
                if (isDuplicateDoorRedstoneHalf(sl.getGameTime(), dim, lowerPos64, newOpen, isUpper)) {
                    return;
                }
            }
        }

        int[] guard = OPEN_CHANGED_GUARD.get();
        if (guard[0] > 0 && (guard[0] >= MAX_OPEN_CHANGED_DEPTH || guard[1] >= MAX_OPEN_CHANGED_CHAIN)) {
            return;
        }

        int signal = 0;
        if (cause == HostCallCodec.OPEN_CAUSE_REDSTONE) {
            signal = sl.getBestNeighborSignal(pos);
            if (otherDoorPos != null) {
                signal = Math.max(signal, sl.getBestNeighborSignal(otherDoorPos));
            }
            signal = Math.clamp(signal, 0, 15);
        }
        int face = newState.hasProperty(HorizontalDirectionalBlock.FACING)
            ? newState.getValue(HorizontalDirectionalBlock.FACING).get3DDataValue()
            : 255;
        int flags = (actor != null ? Mc264CraftBlockOps.entityFlags(actor) : 0)
            | (newOpen ? HostCallCodec.BEV_FLAG_OPEN : 0);
        long entityId = actor != null ? Mc264Adapter.liveEntityId(actor.getId()) : 0L;
        int defId = blk instanceof MarrowBlockBases.MarrowBlockRef ref ? ref.defId() : 0;
        int stateId = Block.getId(newState);
        Identifier key = BuiltInRegistries.BLOCK.getKey(blk);
        long blockHash = key != null ? Xxh64.hash(key.toString()) : 0L;
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();

        // Mark the updated section (and a door's companion half if it crosses a 16-block Y section
        // boundary) dirty before invokeBlockEvent flushes the mirror (#948 / #957).
        Mc264Adapter.markServerSectionDirty(sl, pos);
        if (otherDoorPos != null && (otherDoorPos.getY() >> 4) != (y >> 4)) {
            Mc264Adapter.markServerSectionDirty(sl, otherDoorPos);
        }

        if (rt.isInHostCall() || rt.isInNativeDispatch()) {
            boolean counted = guard[0] > 0;
            if (counted) {
                guard[1]++;
            }
            final int sig = signal;
            rt.deferPostDispatch(() -> dispatchOpenChanged(
                rt, face, sig, cause, flags, dim, x, y, z, defId, stateId, blockHash, entityId, counted
            ));
            return;
        }
        dispatchOpenChanged(
            rt, face, signal, cause, flags, dim, x, y, z, defId, stateId, blockHash, entityId, false
        );
    }

    private static void dispatchOpenChanged(
        HostCoreRuntime rt,
        int face, int signal, int cause, int flags,
        int dim, int x, int y, int z,
        int defId, int stateId, long blockHash, long entityId,
        boolean alreadyCounted
    ) {
        int[] guard = OPEN_CHANGED_GUARD.get();
        if (guard[0] >= MAX_OPEN_CHANGED_DEPTH) {
            return;
        }
        if (guard[0] > 0 && !alreadyCounted) {
            if (guard[1] >= MAX_OPEN_CHANGED_CHAIN) {
                return;
            }
            guard[1]++;
        }
        guard[0]++;
        try {
            rt.invokeBlockEvent(
                HostCallCodec.BEV_OPEN_CHANGED, face, signal, cause, flags,
                dim, x, y, z, x, y, z,
                defId, stateId, blockHash, entityId, 0L, 0, 0
            );
        } finally {
            guard[0]--;
            if (guard[0] == 0) {
                guard[1] = 0;
            }
        }
    }

    /**
     * {@code headOverrideRef} on {@code ServerPlayer.startSleepInBed}. Dispatches cancellable
     * {@link HostCallCodec#BEV_START_SLEEP} after alive, not-sleeping, and vanilla bed-range checks,
     * and before {@code setRespawnPosition} or {@code BedRule} daytime rejection. Returns
     * {@code Either.left(Player.BedSleepingProblem.OTHER_PROBLEM)} when cancelled (silent deny),
     * or {@code null} to continue vanilla execution.
     */
    public static Either<Player.BedSleepingProblem, Unit> onStartSleepInBed(
        ServerPlayer player,
        AbstractBedBlock bed,
        BlockState state,
        BedRule rule,
        BlockPos pos
    ) {
        if (player == null || state == null || pos == null) return null;
        if (player.isSleeping() || !player.isAlive()) return null;
        ServerLevel sl = player.level();
        if (sl == null) return null;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return null;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return null;
        }
        Direction facing = state.hasProperty(HorizontalDirectionalBlock.FACING)
            ? state.getValue(HorizontalDirectionalBlock.FACING)
            : null;
        if (!isBedInRange(player.getX(), player.getY(), player.getZ(), pos, facing)) {
            return null;
        }
        int dim = Mc264Adapter.dimensionId(sl);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        int stateId = Block.getId(state);
        Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = key != null ? Xxh64.hash(key.toString()) : 0L;
        int face = facing != null ? facing.get3DDataValue() : 255;
        int aux = 0;
        if (rule != null) {
            if (rule.canSleep(sl)) aux |= 1;
            if (rule.canSetSpawn(sl)) aux |= 2;
        }
        int flags = Mc264CraftBlockOps.entityFlags(player);
        long entityId = Mc264Adapter.liveEntityId(player.getId());
        HostCallCodec.BlockEventReply rep = rt.invokeBlockEvent(
            HostCallCodec.BEV_START_SLEEP, face, 0, aux, flags,
            dim, x, y, z, x, y, z,
            0, stateId, blockHash, entityId, 0L, 0, 0
        );
        if (rep != null && rep.cancelled()) {
            return Either.left(Player.BedSleepingProblem.OTHER_PROBLEM);
        }
        return null;
    }

    /** Mirrors {@code ServerPlayer.bedInRange} against {@code pos} and {@code pos.relative(facing.getOpposite())}. */
    static boolean isBedInRange(double px, double py, double pz, BlockPos pos, Direction facing) {
        if (pos == null) return false;
        if (isReachableBedBlock(px, py, pz, pos)) return true;
        return facing != null && isReachableBedBlock(px, py, pz, pos.relative(facing.getOpposite()));
    }

    private static boolean isReachableBedBlock(double px, double py, double pz, BlockPos pos) {
        Vec3 c = Vec3.atBottomCenterOf(pos);
        return Math.abs(px - c.x()) <= 3.0 && Math.abs(py - c.y()) <= 2.0 && Math.abs(pz - c.z()) <= 3.0;
    }

    /** Records a reduced {@code fallDistance} to preserve across the enclosing {@code Entity.checkFallDamage}. */
    static void preserveFallDistance(Entity entity, double newDist) {
        if (entity == null || !Double.isFinite(newDist) || newDist <= 0.0) return;
        pendingFallDist = newDist;
        pendingFallTick = entity.level() != null ? entity.level().getGameTime() : 0L;
        pendingFallEntityId = entity.getId();
    }

    /** {@code redirectInvoke} on {@code Entity.resetFallDistance()} inside {@code Entity.checkFallDamage}. */
    public static void onCheckFallReset(Entity entity) {
        if (entity == null) return;
        int pid = pendingFallEntityId;
        if (pid != Integer.MIN_VALUE) {
            Level lvl = entity.level();
            if (lvl != null && !lvl.isClientSide() && entity.getId() == pid && lvl.getGameTime() == pendingFallTick) {
                double d = pendingFallDist;
                pendingFallEntityId = Integer.MIN_VALUE;
                entity.fallDistance = d;
                return;
            }
        }
        entity.resetFallDistance();
    }

    /** {@code tailFilterReturn} on {@code VegetationBlock.mayPlaceOn(BlockState, BlockGetter, BlockPos)}. */
    public static boolean filterVegetationMayPlaceOn(boolean orig, BlockState below, BlockGetter level, BlockPos pos) {
        if (orig || sustainPlantCount == 0 || below == null) return orig;
        if (below.getBlock() instanceof MarrowBlock mb
            && mb.hasExtrasFlag(McntDefs.MBLX_SUSTAIN_PLANT_WHEN_FULL)) {
            return mb.isFullCubeState(below);
        }
        return false;
    }

    /** {@code tailFilterReturn} on {@code LivingEntity.onClimbable()}. */
    public static boolean filterOnClimbable(boolean orig, LivingEntity self) {
        if (orig || climbableCount == 0 || !(self instanceof Player p) || p.isSpectator()) {
            return orig;
        }
        BlockState state = p.getInBlockState();
        if (state == null || !(state.getBlock() instanceof MarrowBlock mb)) {
            return false;
        }
        if (!mb.hasExtrasFlag(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY)) {
            return false;
        }
        if (Boolean.TRUE.equals(state.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE))) {
            return false;
        }
        if (p.isFallFlying() && state.is(BlockTags.CAN_GLIDE_THROUGH)) {
            return false;
        }
        Level lvl = p.level();
        boolean clientSide = lvl != null && lvl.isClientSide();
        return !isBlockFlagDisabled(clientSide, mb.blockHash(), McntDefs.MBLX_CLIMBABLE_PLAYER_DRY);
    }

    /**
     * Evaluates declarative {@code MEXT}/{@code MBAP} ambient particles for {@link MarrowBlock#animateTick}
     * with zero FFM calls and zero client-only class references.
     */
    static void onAnimateTick(HostCoreRuntime rt, long blockHash, Level level, BlockPos pos, RandomSource random) {
        if (rt == null || !rt.hasActiveBlockAnimParticles() || level == null || !level.isClientSide()
            || pos == null || random == null) {
            return;
        }
        McntExtDir.BlockAnimParticleDef def = rt.activeBlockAnimParticle(blockHash);
        if (def == null) return;
        int flags = def.flags();
        BlockPos belowPos = null;
        BlockState belowState = null;
        if ((flags & McntExtDir.BLOCK_ANIM_PARTICLE_RAIN_DRIP) != 0
            && level.isRainingAt(pos.above())
            && random.nextInt(15) == 1) {
            belowPos = pos.below();
            belowState = level.getBlockState(belowPos);
            if (!belowState.canOcclude() || !belowState.isFaceSturdy(level, belowPos, Direction.UP)) {
                ParticleUtils.spawnParticleBelow(level, pos, random, ParticleTypes.DRIPPING_WATER);
            }
        }
        if (random.nextFloat() >= def.chance()) {
            return;
        }
        boolean below = (flags & McntExtDir.BLOCK_ANIM_PARTICLE_BELOW) != 0;
        if (below) {
            if (belowPos == null) {
                belowPos = pos.below();
                belowState = level.getBlockState(belowPos);
            }
            if (Block.isFaceFull(belowState.getCollisionShape(level, belowPos), Direction.UP)) {
                return;
            }
        }
        ParticleType<?> type = resolveParticleByHash64(rt, def.particleHash());
        if (type == null) return;
        ParticleOptions opts;
        if ((flags & McntExtDir.BLOCK_ANIM_PARTICLE_TINT_LEAF) != 0 && type == ParticleTypes.TINTED_LEAVES) {
            opts = ColorParticleOption.create(ParticleTypes.TINTED_LEAVES, level.getClientLeafTintColor(pos));
        } else if ((flags & McntExtDir.BLOCK_ANIM_PARTICLE_TINT_LEAF) != 0) {
            int argb = level.getClientLeafTintColor(pos);
            int rgba = ((argb & 0x00FF_FFFF) << 8) | ((argb >>> 24) & 0xFF);
            opts = Mc264Adapter.toParticleOptions(type, rgba);
        } else {
            opts = Mc264Adapter.toParticleOptions(type, 0xFFFF_FFFF);
        }
        if (opts == null) return;
        if (below) {
            ParticleUtils.spawnParticleBelow(level, pos, random, opts);
        } else {
            level.addParticle(
                opts,
                pos.getX() + random.nextDouble(),
                pos.getY() + random.nextDouble(),
                pos.getZ() + random.nextDouble(),
                0.0, 0.0, 0.0
            );
        }
    }

    private static ParticleType<?> resolveParticleByHash64(HostCoreRuntime rt, long hash) {
        int size = BuiltInRegistries.PARTICLE_TYPE.size();
        long epoch = rt.packEpoch();
        Map<Long, ParticleType<?>> map = particleByHash64;
        if (map == null || particleIndexSize != size || particleIndexEpoch != epoch) {
            HashMap<Long, ParticleType<?>> built = new HashMap<>(Math.max(64, size * 2));
            for (ParticleType<?> type : BuiltInRegistries.PARTICLE_TYPE) {
                Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
                if (key != null) {
                    built.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), type);
                }
            }
            map = built;
            particleByHash64 = built;
            particleIndexSize = size;
            particleIndexEpoch = epoch;
        }
        return map.get(Long.valueOf(hash));
    }
}