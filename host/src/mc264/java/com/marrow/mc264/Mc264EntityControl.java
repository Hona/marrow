package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.WorldEventGate;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueOutput;

/**
 * Dedicated-server-safe handlers and zero-tax hook callbacks for entity SNBT snapshots,
 * {@link BlockEntityTicker} acceleration, per-slot entity control flags ({@code NO_AI},
 * {@code NO_GRAVITY}, {@code SILENT}, {@code HIDE_BOSS_BAR}, {@code INVISIBLE}), general {@link Mob#setTarget}
 * control/veto, air supply, per-player per-position break-speed multipliers,
 * {@code MITX_FLAG_DYNAMIC_FUEL}, and {@code MITX_FLAG_ITEM_ENTITY_FLUID_EVENT}.
 *
 * <p>All hot-path hooks gate on a single volatile count/boolean check. Retained per-slot state
 * is cleared via {@link Mc264Attributes#clearSlot}, {@link Mc264Attributes#reset},
 * {@link Mc264Attributes#onServerEntityTrackingEnd}, and {@link Mc264EntityTraits#resetRemoteClient}.
 */
public final class Mc264EntityControl {
    private static final int FURNACE_SLOT_FUEL = 1;
    private static final int ITEM_FLUID_TICK_PERIOD = 5;
    private static final int MAX_TRACKED_FLAG_ENTITIES = 16_384;
    private static final int MAX_TRACKED_BREAK_PLAYERS = 4_096;

    // --- Dynamic fuel & ItemEntity fluid-event item registries (populated on item registration) ---
    private static final Set<Item> DYNAMIC_FUEL_ITEMS = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyDynamicFuel;
    private static final Set<Item> FLUID_EVENT_ITEMS = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyFluidEventItem;

    // --- WitherBoss.bossEvent map populated by WitherBoss.<init> tail hook (zero reflection).
    // Uses identity-keyed weak map (Guava MapMaker) because MC 26.4.1 Entity.hashCode() calls
    // getId(), which throws before ID assignment during <init>. ---
    private static final Map<WitherBoss, ServerBossEvent> WITHER_BOSS_EVENTS =
        new com.google.common.collect.MapMaker().weakKeys().makeMap();

    // --- BlockEntityTicker acceleration re-entrancy guard & per-server-tick budget ---
    private static final ThreadLocal<Boolean> IN_EXTRA_TICK = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static int extraTickBudgetTick = Integer.MIN_VALUE;
    private static int extraTickBudgetUsed;

    // --- Per-entity, per-mod-slot ENT_CTRL_* flags with baseline restoration ---
    private static final class EntityFlagState {
        final HashMap<Integer, Integer> byMod = new HashMap<>();
        int baselineKnown;
        int baselineBits;
        int merged;

        void rebuild() {
            int m = 0;
            for (Integer v : byMod.values()) {
                m |= v.intValue();
            }
            this.merged = m;
        }
    }

    private static final ConcurrentHashMap<Integer, EntityFlagState> ENTITY_FLAGS = new ConcurrentHashMap<>();
    private static volatile int activeFlagEntityCount;

    // --- Per-mob setTarget ignore entries (STUPEFY) ---
    record IgnoreRule(int modSlot, int ignoredEntityId, long expireTick) {}

    private static final ConcurrentHashMap<Integer, List<IgnoreRule>> TARGET_IGNORES = new ConcurrentHashMap<>();
    private static volatile int activeIgnoreCount;
    private static final ThreadLocal<Boolean> IN_EXPLICIT_SET_TARGET = ThreadLocal.withInitial(() -> Boolean.FALSE);

    // --- Per-player, per-position break-speed multiplier overrides (server + remote client) ---
    record BreakPosEntry(int dim, int x, int y, int z, float mult) {}

    private static final class PlayerBreakPosState {
        final HashMap<Integer, BreakPosEntry> byMod = new HashMap<>();
        volatile BreakPosEntry[] snapshot = new BreakPosEntry[0];

        void rebuild() {
            this.snapshot = byMod.values().toArray(new BreakPosEntry[0]);
        }
    }

    private static final ConcurrentHashMap<Integer, PlayerBreakPosState> BREAK_POS_SERVER = new ConcurrentHashMap<>();
    private static volatile int activeBreakPosCount;
    // Remote client stores (playerId -> (modSlot -> BreakPosEntry)) replicated over MTR1_FLAG_BREAK_POS.
    private static final ConcurrentHashMap<Integer, PlayerBreakPosState> BREAK_POS_REMOTE = new ConcurrentHashMap<>();
    private static volatile int activeRemoteBreakPosCount;

    private Mc264EntityControl() {}

    // -----------------------------------------------------------------------
    // Registration & lifecycle cleanup
    // -----------------------------------------------------------------------

    /** Registers an item flagged with {@code MITX_FLAG_DYNAMIC_FUEL}. */
    static void registerDynamicFuelItem(Item item) {
        if (item == null) return;
        DYNAMIC_FUEL_ITEMS.add(item);
        hasAnyDynamicFuel = true;
    }

    /** Returns {@code true} when {@code stack}'s item carries {@code MITX_FLAG_DYNAMIC_FUEL}. */
    static boolean isDynamicFuel(ItemStack stack) {
        return hasAnyDynamicFuel && stack != null && !stack.isEmpty() && DYNAMIC_FUEL_ITEMS.contains(stack.getItem());
    }

    /** Registers an item flagged with {@code MITX_FLAG_ITEM_ENTITY_FLUID_EVENT}. */
    static void registerFluidEventItem(Item item) {
        if (item == null) return;
        FLUID_EVENT_ITEMS.add(item);
        hasAnyFluidEventItem = true;
    }

    /** Clears all server-side retained entity-control state (shutdown / server stop). */
    static void resetServer() {
        WITHER_BOSS_EVENTS.clear();
        ENTITY_FLAGS.clear();
        activeFlagEntityCount = 0;
        TARGET_IGNORES.clear();
        activeIgnoreCount = 0;
        BREAK_POS_SERVER.clear();
        activeBreakPosCount = 0;
        extraTickBudgetTick = Integer.MIN_VALUE;
        extraTickBudgetUsed = 0;
    }

    /** Clears remote-client replicated per-position break-speed overrides (disconnect / world swap). */
    static void resetRemoteClient() {
        BREAK_POS_REMOTE.clear();
        activeRemoteBreakPosCount = 0;
    }

    /** Evicts retained overrides for a removed server entity. */
    static void removeEntity(int entityId) {
        Integer key = Integer.valueOf(entityId);
        if (activeFlagEntityCount != 0 && ENTITY_FLAGS.remove(key) != null) {
            activeFlagEntityCount = ENTITY_FLAGS.size();
        }
        if (activeIgnoreCount != 0 && TARGET_IGNORES.remove(key) != null) {
            activeIgnoreCount = TARGET_IGNORES.size();
        }
        if (activeBreakPosCount != 0 && BREAK_POS_SERVER.remove(key) != null) {
            activeBreakPosCount = BREAK_POS_SERVER.size();
        }
    }

    /**
     * Clears and restores all entity control flags, {@code setTarget} ignore rules, and
     * per-position break-speed multipliers owned by {@code modSlot}.
     */
    static void clearSlot(MinecraftServer srv, Mc264Adapter adapter, int modSlot) {
        Integer mKey = Integer.valueOf(modSlot);
        if (activeFlagEntityCount != 0) {
            for (Map.Entry<Integer, EntityFlagState> entry : ENTITY_FLAGS.entrySet()) {
                int eid = entry.getKey().intValue();
                EntityFlagState st = entry.getValue();
                int released;
                int restoreBits;
                synchronized (st) {
                    if (st.byMod.remove(mKey) == null) continue;
                    int prev = st.merged;
                    st.rebuild();
                    released = prev & ~st.merged;
                    restoreBits = st.baselineBits & released;
                    st.baselineKnown &= ~released;
                    st.baselineBits &= ~released;
                    if (st.byMod.isEmpty()) {
                        ENTITY_FLAGS.remove(entry.getKey(), st);
                    }
                }
                if (released != 0 && srv != null && adapter != null) {
                    Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(eid), eid);
                    if (e != null && !e.isRemoved()) {
                        applyFlagBits(e, released, restoreBits);
                    }
                }
            }
            activeFlagEntityCount = ENTITY_FLAGS.size();
        }
        if (activeIgnoreCount != 0) {
            for (Map.Entry<Integer, List<IgnoreRule>> entry : TARGET_IGNORES.entrySet()) {
                List<IgnoreRule> list = entry.getValue();
                synchronized (list) {
                    list.removeIf(r -> r.modSlot() == modSlot);
                    if (list.isEmpty()) {
                        TARGET_IGNORES.remove(entry.getKey(), list);
                    }
                }
            }
            activeIgnoreCount = TARGET_IGNORES.size();
        }
        if (activeBreakPosCount != 0) {
            for (Map.Entry<Integer, PlayerBreakPosState> entry : BREAK_POS_SERVER.entrySet()) {
                int pid = entry.getKey().intValue();
                PlayerBreakPosState st = entry.getValue();
                boolean removed;
                synchronized (st) {
                    removed = st.byMod.remove(mKey) != null;
                    if (removed) {
                        st.rebuild();
                        if (st.byMod.isEmpty()) {
                            BREAK_POS_SERVER.remove(entry.getKey(), st);
                        }
                    }
                }
                if (removed && srv != null && adapter != null) {
                    Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(pid), pid);
                    if (e instanceof ServerPlayer sp) {
                        sendBreakPosToRemote(srv, adapter, sp, modSlot, 0, 0, 0, 0, 1.0f);
                    }
                }
            }
            activeBreakPosCount = BREAK_POS_SERVER.size();
        }
    }

    // -----------------------------------------------------------------------
    // Sync-call dispatch (CombatEntityCodec 511..516)
    // -----------------------------------------------------------------------

    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case CombatEntityCodec.SYNC_OP_ENTITY_SAVE_NBT -> syncEntitySaveNbt(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_TICK_BLOCK_ENTITY -> syncTickBlockEntity(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_FLAGS -> syncEntitySetFlags(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_TARGET -> syncEntitySetTarget(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_AIR_SUPPLY -> syncEntitySetAirSupply(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT -> syncPlayerSetBreakSpeedMult(srv, adapter, in, inLen, out, outCap);
            default -> -3;
        };
    }

    // --- 511: WorldRead.entity_save_nbt (16 B: entity:u64, flags:u32, want:u32 -> 8 B total:i64 + bytes) ---
    static int syncEntitySaveNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 8 || out.length < 8) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int flags = PlayerOpsCodec.le32(in, 8);
        int want = PlayerOpsCodec.le32(in, 12);
        if (entityBits == 0L || (flags & ~CombatEntityCodec.ENTITY_SAVE_FLAGS_MASK) != 0 || want < 0) {
            return replyI64(out, -1L);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyI64(out, -1L);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || e instanceof Player || !(e.level() instanceof ServerLevel sl)) {
            return replyI64(out, -1L);
        }
        if (!e.getType().canSerialize()) {
            return replyI64(out, -1L);
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
        if (typeKey == null || Mc264WorldOps.isForbiddenEntityId(typeKey.toString())) {
            return replyI64(out, -1L);
        }
        CompoundTag tag;
        try {
            TagValueOutput tagOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, sl.registryAccess());
            if (!e.saveAsPassenger(tagOut)) {
                return replyI64(out, -1L);
            }
            tag = tagOut.buildResult();
        } catch (RuntimeException ex) {
            return replyI64(out, -1L);
        }
        if (tag == null) {
            return replyI64(out, -1L);
        }
        stripEntitySaveTag(tag, flags);
        byte[] utf8 = tag.toString().getBytes(StandardCharsets.UTF_8);
        if (utf8.length > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES) {
            return replyI64(out, -1L);
        }
        HostCallCodec.putLe64(out, 0, utf8.length);
        int cap = Math.min(want, Math.min(outCap, out.length) - 8);
        int copy = Math.min(utf8.length, Math.max(0, cap));
        if (copy > 0) {
            System.arraycopy(utf8, 0, out, 8, copy);
        }
        return 8 + copy;
    }

    /** Applies {@code ENTITY_SAVE_STRIP_*} flags to {@code tag} in place (package-private for tests). */
    static void stripEntitySaveTag(CompoundTag tag, int flags) {
        if (tag == null || flags == 0) return;
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_UUID) != 0) {
            tag.remove("UUID");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_POS) != 0) {
            tag.remove("Pos");
            tag.remove("Motion");
            tag.remove("Rotation");
            tag.remove("fall_distance");
            tag.remove("PortalCooldown");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_PASSENGERS) != 0) {
            tag.remove("Passengers");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_INVENTORY) != 0) {
            tag.remove("Inventory");
            tag.remove("Items");
            tag.remove("equipment");
            tag.remove("HandItems");
            tag.remove("ArmorItems");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_EFFECTS) != 0) {
            tag.remove("active_effects");
            tag.remove("ActiveEffects");
        }
    }

    // --- 512: WorldWrite.tick_block_entity (20 B: dim,x,y,z:i32, extra:u16, pad:u16 -> 2 B executed:u16) ---
    @SuppressWarnings({"rawtypes", "unchecked"})
    static int syncTickBlockEntity(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 20 || in.length < 20 || outCap < 2 || out.length < 2) {
            return -2;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int reqTicks = WearablesCodec.le16u(in, 16);
        int pad = WearablesCodec.le16u(in, 18);
        if (pad != 0) return -2;
        if (reqTicks <= 0 || srv == null || adapter == null || !srv.isSameThread() || IN_EXTRA_TICK.get()) {
            return replyU16(out, 0);
        }
        int curTick = srv.getTickCount();
        if (curTick != extraTickBudgetTick) {
            extraTickBudgetTick = curTick;
            extraTickBudgetUsed = 0;
        }
        int remBudget = CombatEntityCodec.TICK_BE_MAX_PER_SERVER_TICK - extraTickBudgetUsed;
        int limit = Math.min(Math.min(reqTicks, CombatEntityCodec.TICK_BE_MAX_PER_CALL), remBudget);
        if (limit <= 0) {
            return replyU16(out, 0);
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyU16(out, 0);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos)) return replyU16(out, 0);
        LevelChunk chunk = sl.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) return replyU16(out, 0);
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null || be.isRemoved()) return replyU16(out, 0);
        BlockEntityType type = be.getType();
        Identifier typeKey = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        if (typeKey != null && Mc264WorldOps.isForbiddenBlockEntityId(typeKey.toString())) {
            return replyU16(out, 0);
        }
        // Avoid invoking AbstractFurnaceBlockEntity.consumeFuel for a MITX_FLAG_DYNAMIC_FUEL item
        // while inside native dispatch (where .CraftEval cannot re-enter), preventing canister loss.
        if (hasAnyDynamicFuel && be instanceof AbstractFurnaceBlockEntity fn
            && isDynamicFuel(fn.getItem(FURNACE_SLOT_FUEL))) {
            int litRem = fn.saveCustomOnly(sl.registryAccess()).getIntOr("lit_time_remaining", 0);
            limit = Math.min(limit, Math.max(0, litRem - 1));
            if (limit <= 0) return replyU16(out, 0);
        }
        int executed = 0;
        IN_EXTRA_TICK.set(Boolean.TRUE);
        try {
            for (int i = 0; i < limit; i++) {
                if (be.isRemoved() || chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK) != be) {
                    break;
                }
                BlockState state = be.getBlockState();
                BlockEntityTicker ticker = state.getTicker(sl, type);
                if (ticker == null) {
                    break;
                }
                try {
                    ticker.tick(sl, pos, state, be);
                } catch (RuntimeException ex) {
                    break;
                }
                executed++;
            }
        } finally {
            IN_EXTRA_TICK.set(Boolean.FALSE);
        }
        extraTickBudgetUsed += executed;
        return replyU16(out, executed);
    }

    /** Returns {@code true} when {@code be} has a non-null server {@link BlockEntityTicker}. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean hasServerTicker(ServerLevel sl, BlockEntity be) {
        if (sl == null || be == null || be.isRemoved()) return false;
        BlockEntityType type = be.getType();
        return be.getBlockState().getTicker(sl, type) != null;
    }

    // --- 513: WorldWrite.entity_set_flags (20 B: slot:u32, entity:u64, set:u32, clear:u32 -> 1 B bool) ---
    static int syncEntitySetFlags(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 20 || in.length < 20 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long entityBits = PlayerOpsCodec.le64(in, 4);
        int setMask = PlayerOpsCodec.le32(in, 12);
        int clearMask = PlayerOpsCodec.le32(in, 16);
        if (entityBits == 0L
            || (setMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (clearMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (setMask & clearMask) != 0) {
            return replyBool(out, false);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        return replyBool(out, applyEntityFlags(modSlot, e, setMask, clearMask));
    }

    /** Applies validated per-slot {@code ENT_CTRL_*} masks to a live non-player entity. */
    static boolean applyEntityFlags(int modSlot, Entity e, int setMask, int clearMask) {
        if ((setMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (clearMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (setMask & clearMask) != 0) {
            return false;
        }
        if (e == null || e.isRemoved() || e instanceof Player) {
            return false;
        }
        if (setMask == 0 && clearMask == 0) {
            return true;
        }
        int eid = e.getId();
        Integer eKey = Integer.valueOf(eid);
        Integer mKey = Integer.valueOf(modSlot);
        int currentLive = readFlagBits(e);
        int applyMask;
        int applyValues;
        if (setMask == 0 && !ENTITY_FLAGS.containsKey(eKey)) {
            // Explicit clear on an untracked entity (e.g. NoAI:1b or a reloaded Invisible:1b frame).
            applyFlagBits(e, clearMask, 0);
            return true;
        }
        if (!ENTITY_FLAGS.containsKey(eKey) && ENTITY_FLAGS.size() >= MAX_TRACKED_FLAG_ENTITIES) {
            return false;
        }
        EntityFlagState st = ENTITY_FLAGS.computeIfAbsent(eKey, k -> new EntityFlagState());
        synchronized (st) {
            int prevMerged = st.merged;
            int newlyClaimed = setMask & ~st.baselineKnown;
            if (newlyClaimed != 0) {
                st.baselineKnown |= newlyClaimed;
                st.baselineBits = (st.baselineBits & ~newlyClaimed) | (currentLive & newlyClaimed);
            }
            int prevMod = st.byMod.getOrDefault(mKey, 0);
            int nextMod = (prevMod & ~clearMask) | setMask;
            if (nextMod == 0) {
                st.byMod.remove(mKey);
            } else {
                st.byMod.put(mKey, Integer.valueOf(nextMod));
            }
            st.rebuild();
            int released = (prevMerged & ~st.merged) | (clearMask & ~st.merged);
            // Explicitly cleared bits that are no longer claimed by any mod go to false;
            // bits claimed by at least one mod stay true.
            applyMask = setMask | released;
            applyValues = st.merged & applyMask;
            int unowned = prevMerged & ~st.merged;
            st.baselineKnown &= ~unowned;
            st.baselineBits &= ~unowned;
            if (st.byMod.isEmpty()) {
                ENTITY_FLAGS.remove(eKey, st);
            }
        }
        activeFlagEntityCount = ENTITY_FLAGS.size();
        applyFlagBits(e, applyMask, applyValues);
        return true;
    }

    /** Pure per-slot merge helper for unit tests (without live MC entities). */
    static int setFlagsForTest(int modSlot, int entityId, int setMask, int clearMask, int liveBaseline) {
        if ((setMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (clearMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (setMask & clearMask) != 0) {
            return -1;
        }
        Integer eKey = Integer.valueOf(entityId);
        Integer mKey = Integer.valueOf(modSlot);
        EntityFlagState st = ENTITY_FLAGS.computeIfAbsent(eKey, k -> new EntityFlagState());
        int merged;
        synchronized (st) {
            int newlyClaimed = setMask & ~st.baselineKnown;
            st.baselineKnown |= newlyClaimed;
            st.baselineBits = (st.baselineBits & ~newlyClaimed) | (liveBaseline & newlyClaimed);
            int next = (st.byMod.getOrDefault(mKey, 0) & ~clearMask) | setMask;
            if (next == 0) st.byMod.remove(mKey);
            else st.byMod.put(mKey, Integer.valueOf(next));
            st.rebuild();
            merged = st.merged;
            if (st.byMod.isEmpty()) ENTITY_FLAGS.remove(eKey, st);
        }
        activeFlagEntityCount = ENTITY_FLAGS.size();
        return merged;
    }

    static int mergedFlagsForTest(int entityId) {
        EntityFlagState st = ENTITY_FLAGS.get(Integer.valueOf(entityId));
        return st != null ? st.merged : 0;
    }

    static int baselineBitsForTest(int entityId) {
        EntityFlagState st = ENTITY_FLAGS.get(Integer.valueOf(entityId));
        return st != null ? st.baselineBits : 0;
    }

    static int readFlagBits(Entity e) {
        int bits = 0;
        if (e instanceof Mob mob && mob.isNoAi()) bits |= CombatEntityCodec.ENT_CTRL_NO_AI;
        if (e.isNoGravity()) bits |= CombatEntityCodec.ENT_CTRL_NO_GRAVITY;
        if (e.isSilent()) bits |= CombatEntityCodec.ENT_CTRL_SILENT;
        if (e instanceof WitherBoss wb) {
            ServerBossEvent ev = WITHER_BOSS_EVENTS.get(wb);
            if (ev != null && !ev.isVisible()) bits |= CombatEntityCodec.ENT_CTRL_HIDE_BOSS_BAR;
        }
        if (e.isInvisible()) bits |= CombatEntityCodec.ENT_CTRL_INVISIBLE;
        return bits;
    }

    static void applyFlagBits(Entity e, int mask, int values) {
        if ((mask & CombatEntityCodec.ENT_CTRL_NO_AI) != 0 && e instanceof Mob mob) {
            mob.setNoAi((values & CombatEntityCodec.ENT_CTRL_NO_AI) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_NO_GRAVITY) != 0) {
            e.setNoGravity((values & CombatEntityCodec.ENT_CTRL_NO_GRAVITY) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_SILENT) != 0) {
            e.setSilent((values & CombatEntityCodec.ENT_CTRL_SILENT) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_HIDE_BOSS_BAR) != 0 && e instanceof WitherBoss wb) {
            ServerBossEvent ev = WITHER_BOSS_EVENTS.get(wb);
            if (ev != null) {
                ev.setVisible((values & CombatEntityCodec.ENT_CTRL_HIDE_BOSS_BAR) == 0);
            }
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_INVISIBLE) != 0) {
            e.setInvisible((values & CombatEntityCodec.ENT_CTRL_INVISIBLE) != 0);
        }
    }

    // --- 514: WorldWrite.entity_set_target (32 B: slot:u32, mob:u64, target:u64, ignore:u64, ticks:u32 -> 1 B) ---
    static int syncEntitySetTarget(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 32 || in.length < 32 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long mobBits = PlayerOpsCodec.le64(in, 4);
        long targetBits = PlayerOpsCodec.le64(in, 12);
        long ignoreBits = PlayerOpsCodec.le64(in, 20);
        long rawTicks = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 28));
        if (mobBits == 0L || srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity me = adapter.resolveTargetEntity(srv, mobBits, (int) mobBits);
        if (!(me instanceof Mob mob) || mob.isRemoved() || !(mob.level() instanceof ServerLevel sl)) {
            return replyBool(out, false);
        }
        LivingEntity resolvedTarget = null;
        if (targetBits != 0L) {
            Entity te = adapter.resolveTargetEntity(srv, targetBits, (int) targetBits);
            if (!(te instanceof LivingEntity le) || le.isRemoved() || le == mob || le.level() != sl) {
                return replyBool(out, false);
            }
            resolvedTarget = le;
        }
        int ignoredId = 0;
        if (ignoreBits != 0L) {
            Entity ie = adapter.resolveTargetEntity(srv, ignoreBits, (int) ignoreBits);
            ignoredId = ie != null ? ie.getId() : (int) ignoreBits;
        }
        long clampedTicks = Math.min(rawTicks, CombatEntityCodec.ENTITY_TARGET_IGNORE_MAX_TICKS);
        if (clampedTicks > 0L) {
            long expire = Integer.toUnsignedLong(srv.getTickCount()) + clampedTicks;
            if (!putIgnoreRule(modSlot, mob.getId(), ignoredId, expire)) {
                return replyBool(out, false);
            }
        } else if (ignoreBits != 0L) {
            removeIgnoreRule(modSlot, mob.getId(), ignoredId);
        }
        IN_EXPLICIT_SET_TARGET.set(Boolean.TRUE);
        try {
            mob.setTarget(resolvedTarget);
        } finally {
            IN_EXPLICIT_SET_TARGET.set(Boolean.FALSE);
        }
        return replyBool(out, true);
    }

    static boolean putIgnoreRule(int modSlot, int mobId, int ignoredId, long expireTick) {
        Integer key = Integer.valueOf(mobId);
        if (!TARGET_IGNORES.containsKey(key) && TARGET_IGNORES.size() >= CombatEntityCodec.ENTITY_TARGET_IGNORE_MAX_ENTRIES) {
            return false;
        }
        List<IgnoreRule> list = TARGET_IGNORES.computeIfAbsent(key, k -> new ArrayList<>(2));
        synchronized (list) {
            list.removeIf(r -> r.modSlot() == modSlot && r.ignoredEntityId() == ignoredId);
            if (list.size() >= 32) {
                list.remove(0);
            }
            list.add(new IgnoreRule(modSlot, ignoredId, expireTick));
        }
        activeIgnoreCount = TARGET_IGNORES.size();
        return true;
    }

    static void removeIgnoreRule(int modSlot, int mobId, int ignoredId) {
        if (activeIgnoreCount == 0) return;
        Integer key = Integer.valueOf(mobId);
        List<IgnoreRule> list = TARGET_IGNORES.get(key);
        if (list == null) return;
        synchronized (list) {
            list.removeIf(r -> r.modSlot() == modSlot && r.ignoredEntityId() == ignoredId);
            if (list.isEmpty()) TARGET_IGNORES.remove(key, list);
        }
        activeIgnoreCount = TARGET_IGNORES.size();
    }

    static boolean isTargetIgnored(int mobId, int targetId, long nowTick) {
        if (activeIgnoreCount == 0) return false;
        Integer key = Integer.valueOf(mobId);
        List<IgnoreRule> list = TARGET_IGNORES.get(key);
        if (list == null) return false;
        boolean ignored = false;
        synchronized (list) {
            Iterator<IgnoreRule> it = list.iterator();
            while (it.hasNext()) {
                IgnoreRule r = it.next();
                if (nowTick >= r.expireTick()) {
                    it.remove();
                    continue;
                }
                if (r.ignoredEntityId() == 0 || r.ignoredEntityId() == targetId) {
                    ignored = true;
                }
            }
            if (list.isEmpty()) {
                TARGET_IGNORES.remove(key, list);
            }
        }
        activeIgnoreCount = TARGET_IGNORES.size();
        return ignored;
    }

    /** Pure distance check for {@code TRAIT_STAT_MOB_DETECT_RANGE_MULT} (package-private for tests). */
    static boolean isBeyondDetectRange(double distSqr, double followRange, float mult) {
        if (mult >= 1.0f || !Float.isFinite(mult)) return false;
        if (mult <= 0.0f) return true;
        double eff = Math.max(0.0, followRange) * (double) mult;
        return distSqr > eff * eff;
    }

    // --- 515: WorldWrite.entity_set_air_supply (12 B: entity:u64, air:i32 -> 1 B bool) ---
    static int syncEntitySetAirSupply(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 12 || in.length < 12 || outCap < 1 || out.length < 1) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int airTicks = PlayerOpsCodec.le32(in, 8);
        if (entityBits == 0L || srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved()) {
            return replyBool(out, false);
        }
        int maxAir = Math.max(0, e.getMaxAirSupply());
        e.setAirSupply(Math.clamp(airTicks, 0, maxAir));
        return replyBool(out, true);
    }

    // --- 516: WorldWrite.player_set_break_speed_mult (32 B: slot:u32, player:u64, dim,x,y,z:i32, mult:f32 -> 1 B) ---
    static int syncPlayerSetBreakSpeedMult(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 32 || in.length < 32 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long playerBits = PlayerOpsCodec.le64(in, 4);
        int dim = PlayerOpsCodec.le32(in, 12);
        int x = PlayerOpsCodec.le32(in, 16);
        int y = PlayerOpsCodec.le32(in, 20);
        int z = PlayerOpsCodec.le32(in, 24);
        float rawMult = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 28));
        if (playerBits == 0L || !Float.isFinite(rawMult) || rawMult < 0.0f) {
            return replyBool(out, false);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, playerBits, (int) playerBits);
        if (!(e instanceof ServerPlayer sp) || sp.isRemoved()) {
            return replyBool(out, false);
        }
        float mult = Math.min(rawMult, CombatEntityCodec.BREAK_SPEED_MULT_MAX);
        if (!setBreakPos(BREAK_POS_SERVER, true, modSlot, sp.getId(), dim, x, y, z, mult)) {
            return replyBool(out, false);
        }
        sendBreakPosToRemote(srv, adapter, sp, modSlot, dim, x, y, z, mult);
        return replyBool(out, true);
    }

    static boolean setBreakPosForTest(int modSlot, int playerId, int dim, int x, int y, int z, float mult) {
        if (!Float.isFinite(mult) || mult < 0.0f) return false;
        return setBreakPos(BREAK_POS_SERVER, true, modSlot, playerId, dim, x, y, z,
            Math.min(mult, CombatEntityCodec.BREAK_SPEED_MULT_MAX));
    }

    private static boolean setBreakPos(
        ConcurrentHashMap<Integer, PlayerBreakPosState> map,
        boolean isServer,
        int modSlot,
        int playerId,
        int dim,
        int x,
        int y,
        int z,
        float mult
    ) {
        Integer pKey = Integer.valueOf(playerId);
        Integer mKey = Integer.valueOf(modSlot);
        boolean clear = mult == 1.0f;
        PlayerBreakPosState st = clear ? map.get(pKey) : null;
        if (!clear) {
            if (!map.containsKey(pKey) && map.size() >= MAX_TRACKED_BREAK_PLAYERS) {
                return false;
            }
            st = map.computeIfAbsent(pKey, k -> new PlayerBreakPosState());
        }
        if (st != null) {
            synchronized (st) {
                if (clear) {
                    st.byMod.remove(mKey);
                } else {
                    if (!st.byMod.containsKey(mKey) && st.byMod.size() >= 64) {
                        return false;
                    }
                    st.byMod.put(mKey, new BreakPosEntry(dim, x, y, z, mult));
                }
                st.rebuild();
                if (st.byMod.isEmpty()) {
                    map.remove(pKey, st);
                }
            }
        }
        if (isServer) {
            activeBreakPosCount = map.size();
        } else {
            activeRemoteBreakPosCount = map.size();
        }
        return true;
    }

    static float lookupBreakPosMult(int playerId, boolean isClient, int dim, int x, int y, int z) {
        PlayerBreakPosState st = activeBreakPosCount != 0 ? BREAK_POS_SERVER.get(Integer.valueOf(playerId)) : null;
        if (st == null && isClient && activeRemoteBreakPosCount != 0) {
            st = BREAK_POS_REMOTE.get(Integer.valueOf(playerId));
        }
        if (st == null) return 1.0f;
        BreakPosEntry[] snap = st.snapshot;
        float prod = 1.0f;
        for (int i = 0; i < snap.length; i++) {
            BreakPosEntry be = snap[i];
            if (be.dim() == dim && be.x() == x && be.y() == y && be.z() == z) {
                prod *= be.mult();
            }
        }
        return Float.isFinite(prod) ? Math.clamp(prod, 0.0f, CombatEntityCodec.BREAK_SPEED_MULT_MAX) : CombatEntityCodec.BREAK_SPEED_MULT_MAX;
    }

    /** Encodes a 36-byte {@code MTR1_FLAG_BREAK_POS} S2C frame on {@code marrow:traits}. */
    static byte[] encodeBreakPosMtr1(int playerId, int modSlot, int dim, int x, int y, int z, float mult) {
        byte[] b = new byte[WearablesCodec.MTR1_BREAK_POS_BYTES];
        WearablesCodec.putLe32(b, 0, WearablesCodec.MTR1_MAGIC);
        b[4] = (byte) WearablesCodec.MTR1_VERSION;
        b[6] = (byte) WearablesCodec.MTR1_FLAG_BREAK_POS;
        WearablesCodec.putLe32(b, 8, playerId);
        WearablesCodec.putLe32(b, 12, modSlot);
        WearablesCodec.putLe32(b, 16, dim);
        WearablesCodec.putLe32(b, 20, x);
        WearablesCodec.putLe32(b, 24, y);
        WearablesCodec.putLe32(b, 28, z);
        WearablesCodec.putLe32(b, 32, Float.floatToRawIntBits(mult));
        return b;
    }

    /** Applies an inbound {@code MTR1_FLAG_BREAK_POS} S2C frame on a remote client. */
    static boolean onClientBreakPosPayload(byte[] data) {
        if (data == null || data.length != WearablesCodec.MTR1_BREAK_POS_BYTES) return false;
        int playerId = WearablesCodec.le32(data, 8);
        int modSlot = WearablesCodec.le32(data, 12);
        int dim = WearablesCodec.le32(data, 16);
        int x = WearablesCodec.le32(data, 20);
        int y = WearablesCodec.le32(data, 24);
        int z = WearablesCodec.le32(data, 28);
        float mult = Float.intBitsToFloat(WearablesCodec.le32(data, 32));
        if (playerId == 0 || modSlot < 0 || !Float.isFinite(mult) || mult < 0.0f) return false;
        return setBreakPos(BREAK_POS_REMOTE, false, modSlot, playerId, dim, x, y, z,
            Math.min(mult, CombatEntityCodec.BREAK_SPEED_MULT_MAX));
    }

    private static void sendBreakPosToRemote(
        MinecraftServer srv, Mc264Adapter adapter, ServerPlayer sp,
        int modSlot, int dim, int x, int y, int z, float mult
    ) {
        if (sp.connection == null) return;
        if (!adapter.runtime().isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            return;
        }
        byte[] payload = encodeBreakPosMtr1(sp.getId(), modSlot, dim, x, y, z, mult);
        sp.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(WearablesCodec.CHANNEL_TRAITS), payload)));
    }

    // -----------------------------------------------------------------------
    // Zero-tax ClassFileHooker callbacks (common: server + client)
    // -----------------------------------------------------------------------

    /** {@code WitherBoss.<init>} tail hook capturing {@code bossEvent} without reflection. */
    public static void onWitherBossInit(WitherBoss wither, ServerBossEvent bossEvent) {
        if (wither != null && bossEvent != null && wither.level() instanceof ServerLevel) {
            WITHER_BOSS_EVENTS.put(wither, bossEvent);
        }
    }

    /** {@code Mob.setTarget(LivingEntity)} HEAD veto hook (returns {@code true} to suppress). */
    public static boolean shouldVetoMobSetTarget(Mob mob, LivingEntity target) {
        if (target == null || mob == null) return false;
        if (activeIgnoreCount == 0 && Mc264EntityTraits.activeScalarCount() == 0) return false;
        if (IN_EXPLICIT_SET_TARGET.get()) return false;
        if (!(mob.level() instanceof ServerLevel sl)) return false;
        MinecraftServer srv = sl.getServer();
        long nowTick = srv != null ? Integer.toUnsignedLong(srv.getTickCount()) : 0L;
        if (activeIgnoreCount != 0 && isTargetIgnored(mob.getId(), target.getId(), nowTick)) {
            return true;
        }
        if (Mc264EntityTraits.activeScalarCount() != 0) {
            Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.serverScalarsOf(target.getId());
            float mult = sc.mobDetectRangeMult();
            if (mult < 1.0f) {
                double follow = mob.getAttributeValue(Attributes.FOLLOW_RANGE);
                if (isBeyondDetectRange(mob.distanceToSqr(target), follow, mult)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** {@code BlockStateBase.getDestroyProgress(Player, BlockGetter, BlockPos)} tailFilterReturn. */
    public static float filterDestroyProgress(float orig, Player player, BlockGetter getter, BlockPos pos) {
        if (orig <= 0.0f || (activeBreakPosCount == 0 && activeRemoteBreakPosCount == 0)
            || player == null || pos == null) {
            return orig;
        }
        Level lvl = player.level();
        if (lvl == null) return orig;
        int dim = Mc264Adapter.dimensionId(lvl);
        float mult = lookupBreakPosMult(player.getId(), lvl.isClientSide(), dim, pos.getX(), pos.getY(), pos.getZ());
        if (mult == 1.0f) return orig;
        float scaled = orig * mult;
        return Float.isFinite(scaled) ? Math.max(0.0f, scaled) : CombatEntityCodec.BREAK_SPEED_MULT_MAX;
    }

    /**
     * {@code AbstractFurnaceBlockEntity.consumeFuel(ServerLevel, BlockPos, NonNullList, ItemStack)}
     * HEAD veto hook for {@code MITX_FLAG_DYNAMIC_FUEL}. Dispatches {@code .CraftEval} with
     * {@link HostCallCodec#CRAFT_KIND_FUEL_CONSUME} ({@code 1x1}, {@code [fuel]},
     * {@code recipe_hash = item_hash}). When a mod supplies a non-empty remainder via
     * {@code WorldWrite.set_craft_output}, writes it into slot {@code 1} (or shrinks and drops if
     * {@code fuel.getCount() > 1}) and vetoes vanilla consumption.
     */
    public static boolean onFurnaceConsumeFuel(
        ServerLevel level, BlockPos pos, NonNullList<ItemStack> items, ItemStack fuel
    ) {
        if (!hasAnyDynamicFuel || level == null || items == null || fuel == null || fuel.isEmpty()
            || items.size() <= FURNACE_SLOT_FUEL || !DYNAMIC_FUEL_ITEMS.contains(fuel.getItem())) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return false;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return false;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        long itemHash = Mc264PortBeOps.itemHashOf(fuel.getItem());
        int metaId = fuel.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(fuel);
        if (itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return false;
        }
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[] {
            new HostCallCodec.CraftStack(itemHash, fuel.getCount(), metaId),
        };
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(
            itemHash, 1, 1, slots, HostCallCodec.CRAFT_KIND_FUEL_CONSUME, 0);
        if (!res.matched() || res.result().isEmpty()) {
            return false;
        }
        ItemStack remainder = MarrowCustomRecipe.buildCraftStack(ad, res.result(), "FUEL_CONSUME_OUT_META");
        if (remainder == null || remainder.isEmpty()) {
            return false;
        }
        if (fuel.getCount() <= 1) {
            items.set(FURNACE_SLOT_FUEL, remainder);
        } else {
            fuel.shrink(1);
            items.set(FURNACE_SLOT_FUEL, fuel);
            if (pos != null) {
                Containers.dropItemStack(level, pos.getX(), pos.getY(), pos.getZ(), remainder);
            }
        }
        return true;
    }

    /**
     * {@code ItemEntity.tick()} tail hook for {@code MITX_FLAG_ITEM_ENTITY_FLUID_EVENT}.
     * Server-only, throttled to every 5 ticks, zero cost when no flagged item is registered.
     */
    public static void onItemEntityTick(ItemEntity entity) {
        if (!hasAnyFluidEventItem || entity == null || entity.isRemoved()
            || (entity.tickCount % ITEM_FLUID_TICK_PERIOD) != 0) {
            return;
        }
        if (!(entity.level() instanceof ServerLevel sl)) return;
        ItemStack stack = entity.getItem();
        if (stack == null || stack.isEmpty() || !FLUID_EVENT_ITEMS.contains(stack.getItem())) {
            return;
        }
        boolean inWater = entity.isInWater();
        boolean inLava = entity.isInLava();
        if (!inWater && !inLava) return;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return;
        }
        BlockPos pos = entity.blockPosition();
        int fluidFlags = (inWater ? HostCoreRuntime.ITEM_FLUID_FLAG_WATER : 0)
            | (inLava ? HostCoreRuntime.ITEM_FLUID_FLAG_LAVA : 0);
        if (sl.getFluidState(pos).isSource()) {
            fluidFlags |= HostCoreRuntime.ITEM_FLUID_FLAG_SOURCE;
        }
        if (rt.isEntityMirrorActive()) {
            ad.streamSingleEntity(entity);
        }
        long itemHash = Mc264PortBeOps.itemHashOf(stack.getItem());
        rt.dispatchEntityEvent(
            HostCoreRuntime.ENTITY_EVENT_ITEM_IN_FLUID,
            Mc264Adapter.liveEntityId(entity.getId()),
            fluidFlags,
            Mc264Adapter.dimensionId(sl),
            WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()),
            0L,
            0,
            itemHash,
            0.0f,
            0
        );
    }

    private static int replyBool(byte[] out, boolean ok) {
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    private static int replyU16(byte[] out, int val) {
        HostCallCodec.putLe16(out, 0, val & 0xFFFF);
        return 2;
    }

    private static int replyI64(byte[] out, long val) {
        HostCallCodec.putLe64(out, 0, val);
        return 8;
    }
}