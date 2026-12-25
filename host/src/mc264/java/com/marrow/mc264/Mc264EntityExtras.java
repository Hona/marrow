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

    private static final class Tracked {
        final long entityId;
        final boolean hasUuid;
        final long uuidHi;
        final long uuidLo;
        final String customName;
        final ItemStack mainSnap;
        final int mainCount;
        final byte[] mainSummary;
        final int mainMetaId;
        final long mainMetaEpoch;
        final ItemStack offSnap;
        final int offCount;
        final byte[] offSummary;
        final int offMetaId;
        final long offMetaEpoch;
        final long targetId;
        long seenStamp;

        Tracked(
            long entityId,
            boolean hasUuid,
            long uuidHi,
            long uuidLo,
            String customName,
            ItemStack mainSnap,
            int mainCount,
            byte[] mainSummary,
            int mainMetaId,
            long mainMetaEpoch,
            ItemStack offSnap,
            int offCount,
            byte[] offSummary,
            int offMetaId,
            long offMetaEpoch,
            long targetId,
            long seenStamp
        ) {
            this.entityId = entityId;
            this.hasUuid = hasUuid;
            this.uuidHi = uuidHi;
            this.uuidLo = uuidLo;
            this.customName = customName;
            this.mainSnap = mainSnap;
            this.mainCount = mainCount;
            this.mainSummary = mainSummary;
            this.mainMetaId = mainMetaId;
            this.mainMetaEpoch = mainMetaEpoch;
            this.offSnap = offSnap;
            this.offCount = offCount;
            this.offSummary = offSummary;
            this.offMetaId = offMetaId;
            this.offMetaEpoch = offMetaEpoch;
            this.targetId = targetId;
            this.seenStamp = seenStamp;
        }
    }

    /** Single-threaded tracker; keep separate instances for the server and remote-client threads. */
    static final class Tracker {
        private final boolean includeTargets;
        private final HashMap<Long, Tracked> tracked = new HashMap<>();
        private final ArrayList<Tracked> pendingSets = new ArrayList<>();
        private final Mc264ItemDetails.EncodeScratch itemScratch = new Mc264ItemDetails.EncodeScratch();
        private final byte[] clearBuf = new byte[EntityExtrasCodec.HEADER_BYTES];
        private final byte[] mainStackBuf = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
        private final byte[] offStackBuf = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
        private final byte[] mainSummaryBuf = new byte[ItemDetailsCodec.SUMMARY_BYTES];
        private final byte[] offSummaryBuf = new byte[ItemDetailsCodec.SUMMARY_BYTES];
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

        private void releaseMeta(int metaId, long epoch) {
            ComponentInternBridge bridge = lastBridge;
            if (bridge != null
                && metaId != ComponentInternBridge.META_ID_EMPTY
                && metaId != ComponentInternBridge.META_ID_INVALID) {
                bridge.releaseAtEpoch(metaId, epoch);
            }
        }

        private void releaseTracked(Tracked t) {
            if (t == null) {
                return;
            }
            releaseMeta(t.mainMetaId, t.mainMetaEpoch);
            releaseMeta(t.offMetaId, t.offMetaEpoch);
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

        private void sync(List<Entity> entities, Mc264Adapter adapter, HostCoreRuntime runtime, int tick, boolean pruneStale) {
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

                ItemStack main = ItemStack.EMPTY;
                ItemStack off = ItemStack.EMPTY;
                if (e instanceof LivingEntity le) {
                    ItemStack mh = le.getMainHandItem();
                    ItemStack oh = le.getOffhandItem();
                    main = mh != null ? mh : ItemStack.EMPTY;
                    off = oh != null ? oh : ItemStack.EMPTY;
                } else if (e instanceof ItemEntity ie) {
                    ItemStack dropped = ie.getItem();
                    main = dropped != null ? dropped : ItemStack.EMPTY;
                }
                boolean mainEmpty = main.isEmpty();
                boolean offEmpty = off.isEmpty();
                int mainCount = mainEmpty ? 0 : main.getCount();
                int offCount = offEmpty ? 0 : off.getCount();

                long targetId = includeTargets ? resolveServerTargetId(e) : 0L;

                boolean sameMainComp = prev != null && Mc264ItemDetails.sameStackDetails(prev.mainSnap, main);
                boolean sameOffComp = prev != null && Mc264ItemDetails.sameStackDetails(prev.offSnap, off);
                if (prev != null
                    && prev.hasUuid == hasUuid
                    && prev.uuidHi == uuidHi
                    && prev.uuidLo == uuidLo
                    && prev.targetId == targetId
                    && Objects.equals(prev.customName, plainName)
                    && sameMainComp && prev.mainCount == mainCount
                    && sameOffComp && prev.offCount == offCount) {
                    continue;
                }

                byte[] nameBytes = EntityExtrasCodec.encodeCustomName(plainName);
                byte[] mainStack = null;
                byte[] mainSum = null;
                ItemStack nextMainSnap = null;
                int mainMetaId = ComponentInternBridge.META_ID_EMPTY;
                long mainMetaEpoch = 0L;
                if (!mainEmpty) {
                    mainMetaId = adapter.putOwnedMirrorStack(mainStackBuf, 0, main, epochScratch);
                    mainMetaEpoch = epochScratch[0];
                    if (EntityExtrasCodec.isEncodedStackNonEmpty(mainStackBuf)) {
                        if (sameMainComp && prev.mainSummary != null) {
                            mainSum = prev.mainSummary;
                            nextMainSnap = prev.mainSnap;
                            mainStack = mainStackBuf;
                        } else if (Mc264ItemDetails.encodeSummary(itemScratch, main, mainSummaryBuf, 0)) {
                            mainSum = Arrays.copyOf(mainSummaryBuf, ItemDetailsCodec.SUMMARY_BYTES);
                            nextMainSnap = main.copyWithCount(1);
                            mainStack = mainStackBuf;
                        }
                    }
                    if (mainStack == null) {
                        releaseMeta(mainMetaId, mainMetaEpoch);
                        mainMetaId = ComponentInternBridge.META_ID_EMPTY;
                        mainMetaEpoch = 0L;
                    }
                }
                byte[] offStack = null;
                byte[] offSum = null;
                ItemStack nextOffSnap = null;
                int offMetaId = ComponentInternBridge.META_ID_EMPTY;
                long offMetaEpoch = 0L;
                if (!offEmpty) {
                    offMetaId = adapter.putOwnedMirrorStack(offStackBuf, 0, off, epochScratch);
                    offMetaEpoch = epochScratch[0];
                    if (EntityExtrasCodec.isEncodedStackNonEmpty(offStackBuf)) {
                        if (sameOffComp && prev.offSummary != null) {
                            offSum = prev.offSummary;
                            nextOffSnap = prev.offSnap;
                            offStack = offStackBuf;
                        } else if (Mc264ItemDetails.encodeSummary(itemScratch, off, offSummaryBuf, 0)) {
                            offSum = Arrays.copyOf(offSummaryBuf, ItemDetailsCodec.SUMMARY_BYTES);
                            nextOffSnap = off.copyWithCount(1);
                            offStack = offStackBuf;
                        }
                    }
                    if (offStack == null) {
                        releaseMeta(offMetaId, offMetaEpoch);
                        offMetaId = ComponentInternBridge.META_ID_EMPTY;
                        offMetaEpoch = 0L;
                    }
                }

                int need = EntityExtrasCodec.setRecordSize(
                    hasUuid,
                    nameBytes != null ? nameBytes.length : -1,
                    mainStack != null,
                    offStack != null,
                    targetId != 0L
                );
                if (!ensureRoom(runtime, tick, need)) {
                    releaseMeta(mainMetaId, mainMetaEpoch);
                    releaseMeta(offMetaId, offMetaEpoch);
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
                    mainStack,
                    mainSum,
                    offStack,
                    offSum,
                    targetId
                );
                if (written <= 0) {
                    releaseMeta(mainMetaId, mainMetaEpoch);
                    releaseMeta(offMetaId, offMetaEpoch);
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
                    nextMainSnap,
                    nextMainSnap != null ? mainCount : 0,
                    mainSum,
                    mainMetaId,
                    mainMetaEpoch,
                    nextOffSnap,
                    nextOffSnap != null ? offCount : 0,
                    offSum,
                    offMetaId,
                    offMetaEpoch,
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
            pendingClearAll = false;
            lastLanguage = null;
            lastComponentEpoch = -1L;
            lastBridge = null;
        }
    }
}
