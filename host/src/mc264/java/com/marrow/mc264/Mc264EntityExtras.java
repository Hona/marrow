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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Change-tracking {@code EEX1} v1 publisher for mirrored entity UUIDs, plain custom names,
 * held or dropped item stacks (plus {@code ItemDetails} summaries), and server-only mob
 * attack targets ({@link Mob#getTarget()}).
 *
 * <p>Uses only common (dedicated-server-safe), public Minecraft {@code 26.4.1} APIs with
 * zero reflection. Reuses {@link Mc264Adapter#putMirrorStack} so {@code StackHandle} encoding
 * matches {@code WorldRead.player_slot_get}, and {@link Mc264ItemDetails#encodeSummary} so
 * {@code ItemDetails} matches {@code WorldRead.player_item_details} without duplication.
 *
 * <p>Unchanged entities produce zero ring traffic. Failed ring pushes leave the tracked
 * snapshot untouched so the next tick retries automatically.
 */
final class Mc264EntityExtras {
    /** Matches {@code world_mirror.MAX_ENTITIES}. */
    private static final int MAX_TRACKED = 131_072;
    /** Caps per-tick {@code EEX1} output to at most 4 x 60 KiB so {@code MEM1} is not starved. */
    private static final int MAX_BATCHES_PER_TICK = 4;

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

    private record TrackedItem(ItemStack snap, int count, byte[] summary) {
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

    /** Single-threaded tracker; keep separate instances for the server and remote-client threads. */
    static final class Tracker {
        private final boolean includeTargets;
        private final HashMap<Long, Tracked> tracked = new HashMap<>();
        private final ArrayList<Tracked> pendingSets = new ArrayList<>();
        private final Mc264ItemDetails.EncodeScratch itemScratch = new Mc264ItemDetails.EncodeScratch();
        private final byte[] clearBuf = new byte[EntityExtrasCodec.HEADER_BYTES];
        private final ItemStack[] stacks = new ItemStack[ITEM_SLOTS];
        private final byte[][] stackBufs = new byte[ITEM_SLOTS][PlayerInvSync.PLAYER_SLOT_BYTES];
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
        private long lastComponentEpoch = -1L;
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

        private void resetBatch() {
            batchPos = EntityExtrasCodec.HEADER_BYTES;
            batchRecords = 0;
            pendingSets.clear();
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
                tracked.put(Long.valueOf(t.entityId), t);
            }
            for (int i = 0; i < pendingRemoveCount; i++) {
                tracked.remove(Long.valueOf(pendingRemoves[i]));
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
            long epoch = runtime.componentBridgeEpoch();
            if (lastComponentEpoch != epoch) {
                if (lastComponentEpoch != -1L && !tracked.isEmpty()) {
                    tracked.clear();
                    pendingClearAll = true;
                }
                lastComponentEpoch = epoch;
            }
            Language lang = Language.getInstance();
            if (lastLanguage != lang) {
                if (lastLanguage != null && !tracked.isEmpty()) {
                    tracked.clear();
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
            }
        }

        private TrackedItem encodeItem(Mc264Adapter adapter, int slot, TrackedItem prev) {
            ItemStack stack = stacks[slot];
            if (stack.isEmpty()) {
                return null;
            }
            adapter.putMirrorStack(stackBufs[slot], 0, stack);
            if (!EntityExtrasCodec.isEncodedStackNonEmpty(stackBufs[slot])) {
                return null;
            }
            if (TrackedItem.sameDetails(prev, stack)) {
                return new TrackedItem(prev.snap, stack.getCount(), prev.summary);
            }
            byte[] summary = new byte[ItemDetailsCodec.SUMMARY_BYTES];
            return Mc264ItemDetails.encodeSummary(itemScratch, stack, summary, 0)
                ? new TrackedItem(stack.copyWithCount(1), stack.getCount(), summary)
                : null;
        }

        private TrackedItem[] encodeItems(Mc264Adapter adapter, TrackedItem[] prev) {
            TrackedItem[] items = NO_ITEMS;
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
        }

        void sync(List<Entity> entities, Mc264Adapter adapter, HostCoreRuntime runtime, int tick) {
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
            ComponentInternBridge components = runtime.componentBridge();
            long maxComponentBytes = components.liveBytes() + MAX_NEW_COMPONENT_BYTES_PER_TICK;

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
                if (components.liveBytes() >= maxComponentBytes) {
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
                if (!ensureRoom(runtime, tick, need)) {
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

            if (!aborted && visited < initialTracked) {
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
        }

        /** Forces {@code entityId} to be re-sent on the next {@link #sync} call. */
        void invalidate(long entityId) {
            if (entityId != 0L) {
                tracked.remove(Long.valueOf(entityId));
            }
        }

        /** Clears local tracking and schedules an {@code EEX1_FLAG_CLEAR_ALL} frame on the next sync. */
        void requestResync() {
            if (!tracked.isEmpty()) {
                tracked.clear();
            }
            pendingClearAll = true;
            resetBatch();
        }

        /** Drops tracked state and emits {@code EEX1_FLAG_CLEAR_ALL} when {@code CAP_WORLD_READ} turns off. */
        void onInactive(HostCoreRuntime runtime) {
            if (!tracked.isEmpty()) {
                tracked.clear();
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

        /** Resets local state after the runtime has already cleared native entity mirrors. */
        void resetLocal() {
            tracked.clear();
            resetBatch();
            pendingClearAll = false;
            lastLanguage = null;
            lastComponentEpoch = -1L;
        }
    }
}
