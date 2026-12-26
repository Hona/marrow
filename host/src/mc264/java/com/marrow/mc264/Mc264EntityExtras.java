package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.EntityExtrasCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.PlayerInvSync;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Change-tracking {@code EEX1} v1 publisher for mirrored entity UUIDs, plain custom names,
 * held, dropped, framed, displayed, or worn item stacks (plus {@code ItemDetails} summaries), and
 * server-only mob attack targets ({@link Mob#getTarget()}).
 *
 * <p>Uses only common (dedicated-server-safe) Minecraft {@code 26.4.1} APIs and the woven
 * {@link ItemDisplayAccess} accessor with zero reflection. Reuses {@link Mc264Adapter#putOwnedMirrorStack} so {@code StackHandle}
 * encoding matches {@code WorldRead.player_slot_get} with balanced {@code clearEpoch}-guarded
 * {@link ComponentInternBridge} ownership, and {@link Mc264ItemDetails#encodeSummary} so
 * {@code ItemDetails} matches {@code WorldRead.player_item_details} without duplication.
 *
 * <p>Unchanged entities produce zero ring traffic. Failed ring pushes leave the tracked
 * snapshot untouched and release newly acquired component references so the next tick retries
 * automatically.
 */
final class Mc264EntityExtras {
    /** Matches {@code world_mirror.MAX_ENTITIES}. */
    private static final int MAX_TRACKED = 131_072;
    /** Caps per-tick {@code EEX1} output to at most 4 x 60 KiB so {@code MEM1} is not starved. */
    private static final int MAX_BATCHES_PER_TICK = 4;
    /** Caps per-tick {@code MCD1} delta bytes emitted while mirroring newly seen entity items. */
    private static final long MAX_NEW_COMPONENT_BYTES_PER_TICK = HostCoreRuntime.COMPONENT_DELTA_RING_CAPACITY / 4;
    private static final int ITEM_SLOTS = EntityExtrasCodec.ITEM_SLOTS;
    private static final TrackedItem[] NO_ITEMS = new TrackedItem[ITEM_SLOTS];

    private Mc264EntityExtras() {}

    /**
     * Resolves a living server-side mob's current attack target as a live Marrow entity ID,
     * or {@code 0L} when absent, dead, removed, self, or in another dimension.
     *
     * <p>In Minecraft {@code 26.4.1}, {@link Mob#getTarget()} is overridden by most brain-based
     * mobs (warden, breeze, piglins, hoglin, zoglin, axolotl, frog, and creaking) to read
     * {@code ATTACK_TARGET} through {@code asValidTarget}. When {@code getTarget()} returns
     * {@code null}, this also checks {@code MemoryModuleType.ATTACK_TARGET} with the same
     * creative/spectator and {@code canAttack} guard for brain mobs such as {@code Nautilus}
     * that do not override {@code getTarget()}.
     */
    static long resolveServerTargetId(Entity e) {
        if (!(e instanceof Mob mob) || !mob.isAlive()) {
            return 0L;
        }
        LivingEntity target = mob.getTarget();
        if (target == null) {
            Brain<?> brain = mob.getBrain();
            if (brain != null && brain.hasMemoryValue(MemoryModuleType.ATTACK_TARGET)) {
                LivingEntity brainTarget = brain.getMemory(MemoryModuleType.ATTACK_TARGET).orElse(null);
                if (brainTarget != null
                    && !(brainTarget instanceof Player p && (p.isCreative() || p.isSpectator()))
                    && mob.canAttack(brainTarget)) {
                    target = brainTarget;
                }
            }
        }
        if (target == null || target == mob || target.isRemoved() || !target.isAlive()
            || target.level() != mob.level()) {
            return 0L;
        }
        return Mc264Adapter.liveEntityId(target.getId());
    }

    private static EquipmentSlot equipmentSlot(int slot) {
        return switch (slot) {
            case 0 -> EquipmentSlot.MAINHAND;
            case 1 -> EquipmentSlot.OFFHAND;
            case 2 -> EquipmentSlot.FEET;
            case 3 -> EquipmentSlot.LEGS;
            case 4 -> EquipmentSlot.CHEST;
            case 5 -> EquipmentSlot.HEAD;
            case 6 -> EquipmentSlot.BODY;
            default -> EquipmentSlot.SADDLE;
        };
    }

    private record TrackedItem(ItemStack snap, int count, byte[] summary, int metaId, long metaEpoch) {
        static boolean sameDetails(TrackedItem prev, ItemStack stack) {
            return Mc264ItemDetails.sameStackDetails(prev != null ? prev.snap : null, stack);
        }

        static boolean same(TrackedItem prev, ItemStack stack) {
            return sameDetails(prev, stack) && (prev == null || prev.count == stack.getCount());
        }
    }

    private static final class Tracked {
        final long entityId;
        final boolean hasUuid;
        final long uuidHi;
        final long uuidLo;
        final String customName;
        final TrackedItem[] items;
        final long targetId;
        long seenStamp;

        Tracked(
            long entityId,
            boolean hasUuid,
            long uuidHi,
            long uuidLo,
            String customName,
            TrackedItem[] items,
            long targetId,
            long seenStamp
        ) {
            this.entityId = entityId;
            this.hasUuid = hasUuid;
            this.uuidHi = uuidHi;
            this.uuidLo = uuidLo;
            this.customName = customName;
            this.items = items;
            this.targetId = targetId;
            this.seenStamp = seenStamp;
        }

        boolean sameItems(ItemStack[] current) {
            for (int slot = 0; slot < current.length; slot++) {
                if (!TrackedItem.same(items[slot], current[slot])) {
                    return false;
                }
            }
            return true;
        }
    }

    private static boolean hasNewItemDetails(Tracked prev, ItemStack[] current) {
        TrackedItem[] prevItems = prev != null ? prev.items : NO_ITEMS;
        for (int slot = 0; slot < current.length; slot++) {
            ItemStack stack = current[slot];
            if (!stack.isEmpty() && !TrackedItem.sameDetails(prevItems[slot], stack)) {
                return true;
            }
        }
        return false;
    }

    /** Single-threaded tracker; keep separate instances for the server and remote-client threads. */
    static final class Tracker {
        private final boolean includeTargets;
        private final HashMap<Long, Tracked> tracked = new HashMap<>();
        private final ArrayList<Tracked> pendingSets = new ArrayList<>();
        private final Mc264ItemDetails.EncodeScratch itemScratch = new Mc264ItemDetails.EncodeScratch();
        private final byte[] clearBuf = new byte[EntityExtrasCodec.HEADER_BYTES];
        private final ItemStack[] stacks = new ItemStack[ITEM_SLOTS];
        private final byte[][] stackBufs = new byte[ITEM_SLOTS][PlayerInvSync.PLAYER_SLOT_BYTES];
        private final byte[] summaryBuf = new byte[ItemDetailsCodec.SUMMARY_BYTES];
        private final byte[][] encodedStacks = new byte[ITEM_SLOTS][];
        private final byte[][] encodedSummaries = new byte[ITEM_SLOTS][];
        private byte[] batchBuf;
        private long[] pendingRemoves;
        private int pendingRemoveCount;
        private long[] staleIds;
        private int batchPos = EntityExtrasCodec.HEADER_BYTES;
        private int batchRecords;
        private int batchesSent;
        private long scanStamp;
        private final long[] epochScratch = new long[1];
        private ComponentInternBridge lastBridge;
        private long lastComponentEpoch = -1L;
        private boolean hasDeltaBudgetTick;
        private int lastDeltaBudgetTick;
        private long tickStartDeltaBytes;
        private Language lastLanguage;
        private boolean pendingClearAll;

        Tracker(boolean includeTargets) {
            this.includeTargets = includeTargets;
        }

        private byte[] ensureBatchBuf() {
            if (batchBuf == null) {
                batchBuf = new byte[EntityExtrasCodec.TARGET_BATCH_BYTES];
            }
            return batchBuf;
        }

        private void pushPendingRemove(long entityId) {
            if (pendingRemoves == null) {
                pendingRemoves = new long[64];
            } else if (pendingRemoveCount == pendingRemoves.length) {
                pendingRemoves = Arrays.copyOf(pendingRemoves, pendingRemoves.length * 2);
            }
            pendingRemoves[pendingRemoveCount++] = entityId;
        }

        private void clearScratchRefs() {
            // Use null instead of ItemStack.EMPTY so resetLocal() never triggers ItemStack.<clinit> before Bootstrap.
            Arrays.fill(stacks, null);
            Arrays.fill(encodedStacks, null);
            Arrays.fill(encodedSummaries, null);
        }

        private void releaseMeta(int metaId, long epoch) {
            ComponentInternBridge bridge = lastBridge;
            if (bridge != null
                && metaId != ComponentInternBridge.META_ID_EMPTY
                && metaId != ComponentInternBridge.META_ID_INVALID) {
                bridge.releaseAtEpoch(metaId, epoch);
            }
        }

        private void releaseItems(TrackedItem[] items) {
            if (items == null || items == NO_ITEMS) {
                return;
            }
            for (int slot = 0; slot < items.length; slot++) {
                TrackedItem item = items[slot];
                if (item != null) {
                    releaseMeta(item.metaId, item.metaEpoch);
                }
            }
        }

        private void releaseTracked(Tracked t) {
            if (t != null) {
                releaseItems(t.items);
            }
        }

        private void releaseAllTracked() {
            if (tracked.isEmpty()) {
                return;
            }
            for (Tracked t : tracked.values()) {
                releaseTracked(t);
            }
            tracked.clear();
        }

        private void resetBatch() {
            batchPos = EntityExtrasCodec.HEADER_BYTES;
            batchRecords = 0;
            if (!pendingSets.isEmpty()) {
                for (int i = 0; i < pendingSets.size(); i++) {
                    releaseTracked(pendingSets.get(i));
                }
                pendingSets.clear();
            }
            pendingRemoveCount = 0;
        }

        private boolean flushBatch(HostCoreRuntime runtime, int tick) {
            if (batchRecords == 0 && !pendingClearAll) {
                return true;
            }
            if (batchesSent >= MAX_BATCHES_PER_TICK) {
                resetBatch();
                return false;
            }
            int flags = pendingClearAll ? EntityExtrasCodec.FLAG_CLEAR_ALL : 0;
            byte[] buf = batchRecords == 0 ? clearBuf : ensureBatchBuf();
            int len = batchRecords == 0 ? EntityExtrasCodec.HEADER_BYTES : batchPos;
            int hdr = EntityExtrasCodec.encodeHeader(buf, 0, flags, batchRecords, tick);
            if (hdr == 0 || !runtime.publishEntityMirrorBatch(buf, 0, len)) {
                resetBatch();
                return false;
            }
            batchesSent++;
            if (pendingClearAll) {
                pendingClearAll = false;
            }
            for (int i = 0; i < pendingSets.size(); i++) {
                Tracked t = pendingSets.get(i);
                Tracked old = tracked.put(Long.valueOf(t.entityId), t);
                if (old != null) {
                    releaseTracked(old);
                }
            }
            pendingSets.clear();
            for (int i = 0; i < pendingRemoveCount; i++) {
                Tracked old = tracked.remove(Long.valueOf(pendingRemoves[i]));
                if (old != null) {
                    releaseTracked(old);
                }
            }
            resetBatch();
            return true;
        }

        private boolean ensureRoom(HostCoreRuntime runtime, int tick, int needBytes) {
            if (batchRecords > 0
                && (batchRecords >= EntityExtrasCodec.MAX_RECORDS_PER_BATCH
                    || batchPos + needBytes > EntityExtrasCodec.TARGET_BATCH_BYTES)) {
                if (!flushBatch(runtime, tick)) {
                    return false;
                }
            }
            return batchesSent < MAX_BATCHES_PER_TICK;
        }

        private void checkEpochAndLanguage(HostCoreRuntime runtime) {
            ComponentInternBridge bridge = runtime.componentBridge();
            if (lastBridge != null && lastBridge != bridge) {
                releaseAllTracked();
                resetBatch();
                hasDeltaBudgetTick = false;
            }
            lastBridge = bridge;
            long epoch = runtime.componentBridgeEpoch();
            if (lastComponentEpoch != epoch) {
                if (lastComponentEpoch != -1L && !tracked.isEmpty()) {
                    releaseAllTracked();
                    pendingClearAll = true;
                }
                lastComponentEpoch = epoch;
            }
            Language lang = Language.getInstance();
            if (lastLanguage != lang) {
                if (lastLanguage != null && !tracked.isEmpty()) {
                    releaseAllTracked();
                    pendingClearAll = true;
                }
                lastLanguage = lang;
            }
        }

        private void readStacks(Entity e) {
            Arrays.fill(stacks, ItemStack.EMPTY);
            if (e instanceof LivingEntity le) {
                for (int slot = 0; slot < ITEM_SLOTS; slot++) {
                    ItemStack stack = le.getItemBySlot(equipmentSlot(slot));
                    stacks[slot] = stack != null ? stack : ItemStack.EMPTY;
                }
            } else if (e instanceof ItemEntity ie) {
                ItemStack dropped = ie.getItem();
                stacks[0] = dropped != null ? dropped : ItemStack.EMPTY;
            } else if (e instanceof ItemFrame frame) {
                ItemStack framed = frame.getItem();
                stacks[0] = framed != null ? framed : ItemStack.EMPTY;
            } else if (e instanceof Display.ItemDisplay && e instanceof ItemDisplayAccess display) {
                ItemStack displayed = display.marrow$getItemStack();
                stacks[0] = displayed != null ? displayed : ItemStack.EMPTY;
            }
        }

        private TrackedItem encodeItem(Mc264Adapter adapter, int slot, TrackedItem prev) {
            ItemStack stack = stacks[slot];
            if (stack.isEmpty()) {
                return null;
            }
            int metaId = adapter.putOwnedMirrorStack(stackBufs[slot], 0, stack, epochScratch);
            long metaEpoch = epochScratch[0];
            if (!EntityExtrasCodec.isEncodedStackNonEmpty(stackBufs[slot])) {
                releaseMeta(metaId, metaEpoch);
                return null;
            }
            if (prev != null && TrackedItem.sameDetails(prev, stack)) {
                return new TrackedItem(prev.snap, stack.getCount(), prev.summary, metaId, metaEpoch);
            }
            if (!Mc264ItemDetails.encodeSummary(itemScratch, stack, summaryBuf, 0)) {
                releaseMeta(metaId, metaEpoch);
                return null;
            }
            byte[] summary = Arrays.copyOf(summaryBuf, ItemDetailsCodec.SUMMARY_BYTES);
            return new TrackedItem(stack.copyWithCount(1), stack.getCount(), summary, metaId, metaEpoch);
        }

        private TrackedItem[] encodeItems(Mc264Adapter adapter, TrackedItem[] prev) {
            TrackedItem[] items = NO_ITEMS;
            try {
                for (int slot = 0; slot < ITEM_SLOTS; slot++) {
                    TrackedItem item = encodeItem(adapter, slot, prev[slot]);
                    encodedStacks[slot] = item != null ? stackBufs[slot] : null;
                    encodedSummaries[slot] = item != null ? item.summary : null;
                    if (item != null) {
                        if (items == NO_ITEMS) {
                            items = new TrackedItem[ITEM_SLOTS];
                        }
                        items[slot] = item;
                    }
                }
                return items;
            } catch (RuntimeException | Error ex) {
                releaseItems(items);
                throw ex;
            }
        }

        /** Publishes {@code EEX1} extras for one newly tracked entity without pruning others. */
        void syncSingle(Entity entity, Mc264Adapter adapter, HostCoreRuntime runtime, int tick) {
            if (entity == null || entity.isRemoved()) {
                return;
            }
            sync(List.of(entity), adapter, runtime, tick, false);
        }

        void sync(List<Entity> entities, Mc264Adapter adapter, HostCoreRuntime runtime, int tick) {
            sync(entities, adapter, runtime, tick, true);
        }

        private void sync(
            List<Entity> entities, Mc264Adapter adapter, HostCoreRuntime runtime, int tick, boolean pruneStale
        ) {
            if (runtime == null || adapter == null || !runtime.isInitialized()) {
                return;
            }
            checkEpochAndLanguage(runtime);
            resetBatch();
            batchesSent = 0;
            long stamp = ++scanStamp;
            int initialTracked = tracked.size();
            int visited = 0;
            boolean aborted = false;
            ComponentInternBridge components = lastBridge;
            if (components != null && (!hasDeltaBudgetTick || lastDeltaBudgetTick != tick)) {
                hasDeltaBudgetTick = true;
                lastDeltaBudgetTick = tick;
                tickStartDeltaBytes = components.emittedDeltaBytes();
            }
            long startDeltaBytes = tickStartDeltaBytes;

            try {
                int count = entities != null ? entities.size() : 0;
                for (int i = 0; i < count; i++) {
                    Entity e = entities.get(i);
                    if (e == null || e.isRemoved()) {
                        continue;
                    }
                    long eid = Mc264Adapter.liveEntityId(e.getId());
                    if (eid == 0L) {
                        continue;
                    }
                    Tracked prev = tracked.get(Long.valueOf(eid));
                    if (prev != null) {
                        if (prev.seenStamp == stamp) {
                            continue;
                        }
                        prev.seenStamp = stamp;
                        visited++;
                    } else if (tracked.size() + pendingSets.size() >= MAX_TRACKED) {
                        continue;
                    }

                    UUID uuid = e.getUUID();
                    boolean hasUuid = uuid != null;
                    long uuidHi = hasUuid ? uuid.getMostSignificantBits() : 0L;
                    long uuidLo = hasUuid ? uuid.getLeastSignificantBits() : 0L;

                    Component nameComp = e.hasCustomName() ? e.getCustomName() : null;
                    String plainName = nameComp != null
                        ? Mc264ItemDetails.componentPlain(nameComp, EntityExtrasCodec.MAX_CUSTOM_NAME_BYTES)
                        : null;

                    readStacks(e);
                    long targetId = includeTargets ? resolveServerTargetId(e) : 0L;
                    if (prev != null
                        && prev.hasUuid == hasUuid
                        && prev.uuidHi == uuidHi
                        && prev.uuidLo == uuidLo
                        && prev.targetId == targetId
                        && Objects.equals(prev.customName, plainName)
                        && prev.sameItems(stacks)) {
                        continue;
                    }
                    if (components != null
                        && components.emittedDeltaBytes() - startDeltaBytes >= MAX_NEW_COMPONENT_BYTES_PER_TICK
                        && hasNewItemDetails(prev, stacks)) {
                        continue;
                    }

                    byte[] nameBytes = EntityExtrasCodec.encodeCustomName(plainName);
                    TrackedItem[] items = encodeItems(adapter, prev != null ? prev.items : NO_ITEMS);
                    int need = EntityExtrasCodec.setRecordSize(
                        hasUuid,
                        nameBytes != null ? nameBytes.length : -1,
                        encodedStacks,
                        targetId != 0L
                    );
                    if (need <= 0) {
                        releaseItems(items);
                        continue;
                    }
                    if (!ensureRoom(runtime, tick, need)) {
                        releaseItems(items);
                        aborted = true;
                        break;
                    }
                    byte[] buf = ensureBatchBuf();
                    int written = EntityExtrasCodec.encodeSet(
                        buf,
                        batchPos,
                        eid,
                        hasUuid,
                        uuidHi,
                        uuidLo,
                        nameBytes,
                        encodedStacks,
                        encodedSummaries,
                        targetId
                    );
                    if (written <= 0) {
                        releaseItems(items);
                        continue;
                    }
                    batchPos += written;
                    batchRecords++;
                    pendingSets.add(new Tracked(
                        eid,
                        hasUuid,
                        uuidHi,
                        uuidLo,
                        plainName,
                        items,
                        targetId,
                        stamp
                    ));
                }

                if (pruneStale && !aborted && visited < initialTracked) {
                    int staleCount = 0;
                    for (Tracked t : tracked.values()) {
                        if (t.seenStamp != stamp) {
                            if (staleIds == null) {
                                staleIds = new long[64];
                            } else if (staleCount == staleIds.length) {
                                staleIds = Arrays.copyOf(staleIds, staleIds.length * 2);
                            }
                            staleIds[staleCount++] = t.entityId;
                        }
                    }
                    for (int i = 0; i < staleCount; i++) {
                        if (!ensureRoom(runtime, tick, EntityExtrasCodec.RECORD_HEADER_BYTES)) {
                            aborted = true;
                            break;
                        }
                        byte[] buf = ensureBatchBuf();
                        int written = EntityExtrasCodec.encodeRemove(buf, batchPos, staleIds[i]);
                        if (written > 0) {
                            batchPos += written;
                            batchRecords++;
                            pushPendingRemove(staleIds[i]);
                        }
                    }
                }

                if (!aborted) {
                    flushBatch(runtime, tick);
                } else {
                    resetBatch();
                }
            } finally {
                clearScratchRefs();
                if (!pendingSets.isEmpty()) {
                    resetBatch();
                }
            }
        }

        /** Forces {@code entityId} to be re-sent on the next {@link #sync} call. */
        void invalidate(long entityId) {
            if (entityId != 0L) {
                releaseTracked(tracked.remove(Long.valueOf(entityId)));
            }
        }

        /** Clears local tracking and schedules an {@code EEX1_FLAG_CLEAR_ALL} frame on the next sync. */
        void requestResync() {
            releaseAllTracked();
            pendingClearAll = true;
            resetBatch();
        }

        /** Drops tracked state and emits {@code EEX1_FLAG_CLEAR_ALL} when {@code CAP_WORLD_READ} turns off. */
        void onInactive(HostCoreRuntime runtime) {
            if (!tracked.isEmpty()) {
                releaseAllTracked();
                pendingClearAll = true;
            }
            resetBatch();
            if (!pendingClearAll) {
                return;
            }
            if (runtime == null || runtime.entityMirrorRingAddress() == 0L) {
                pendingClearAll = false;
                return;
            }
            int hdr = EntityExtrasCodec.encodeHeader(clearBuf, 0, EntityExtrasCodec.FLAG_CLEAR_ALL, 0, 0);
            if (hdr > 0 && runtime.publishEntityMirrorBatch(clearBuf, 0, hdr)) {
                pendingClearAll = false;
            }
        }

        /** Resets local state and releases any still-current mirror references. */
        void resetLocal() {
            releaseAllTracked();
            resetBatch();
            clearScratchRefs();
            pendingClearAll = false;
            lastLanguage = null;
            lastComponentEpoch = -1L;
            hasDeltaBudgetTick = false;
            lastDeltaBudgetTick = 0;
            tickStartDeltaBytes = 0L;
            lastBridge = null;
        }
    }
}
