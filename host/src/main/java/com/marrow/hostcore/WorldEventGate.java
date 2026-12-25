package com.marrow.hostcore;

import java.util.Objects;

/**
 * Single-fire authoritative server-side block event gate ({@code HJ-11}).
 *
 * <p>Drops client-side ({@code isClientSide == true}) events immediately,
 * suppresses passive removal callbacks nested inside an active player destroy
 * call, and resolves the Marrow block
 * {@code defId} upfront on the first accepted interception point (non-zero for
 * proxy blocks, {@code 0} for vanilla blocks).
 *
 * <p>This class is confined to the authoritative server thread and is not
 * internally synchronized.
 */
public final class WorldEventGate {
    /** Fixed capacity of the zero-allocation deduplication ring buffer (power of two). */
    public static final int DEDUP_SLOTS = 256;
    private static final int ACQUIRE_UPGRADED_FLAG = 1 << 30;
    private static final int ACQUIRE_SLOT_MASK = ACQUIRE_UPGRADED_FLAG - 1;
    private static final int DEDUP_OFFHAND_BIT = 1 << 16;

    private static int dedupKindFor(int eventKind, int handOrdinal) {
        return (eventKind == EV_BLOCK_INTERACT && (handOrdinal & 1) != 0)
            ? (eventKind | DEDUP_OFFHAND_BIT)
            : eventKind;
    }

    /** Wire event kind for block break ({@code wire.EV_BLOCK_BREAK}). */
    public static final int EV_BLOCK_BREAK = 5;
    /** Wire event kind for block place ({@code wire.EV_BLOCK_PLACE}). */
    public static final int EV_BLOCK_PLACE = 6;
    /** Wire event kind for chunk load ({@code wire.EV_CHUNK_LOAD}). */
    public static final int EV_CHUNK_LOAD = 9;
    /** Wire event kind for chunk unload ({@code wire.EV_CHUNK_UNLOAD}). */
    public static final int EV_CHUNK_UNLOAD = 10;
    /** Wire event kind for block interact ({@code wire.EV_BLOCK_INTERACT}). */
    public static final int EV_BLOCK_INTERACT = 11;
    /** Wire event kind for neighbor block change ({@code wire.EV_NEIGHBOR_CHANGED}). */
    public static final int EV_NEIGHBOR_CHANGED = 12;
    /** Wire event kind for inventory delta doorbell ({@code wire.EV_INVENTORY_DELTA}). */
    public static final int EV_INVENTORY_DELTA = 13;
    /** Wire event kind for left-click block attack ({@code wire.EV_BLOCK_ATTACK}). */
    public static final int EV_BLOCK_ATTACK = 25;

    /** Hook bit for block placement ({@code wire.HOOK_BLOCK_PLACE}). */
    public static final long HOOK_BLOCK_PLACE = 1L << 20;
    /** Hook bit for block break ({@code wire.HOOK_BLOCK_BREAK}). */
    public static final long HOOK_BLOCK_BREAK = 1L << 21;
    /** Hook bit for block interaction ({@code wire.HOOK_BLOCK_INTERACT}). */
    public static final long HOOK_BLOCK_INTERACT = 1L << 22;
    /** Hook bit for chunk load ({@code wire.HOOK_CHUNK_LOAD}). */
    public static final long HOOK_CHUNK_LOAD = 1L << 23;
    /** Hook bit for chunk unload ({@code wire.HOOK_CHUNK_UNLOAD}). */
    public static final long HOOK_CHUNK_UNLOAD = 1L << 24;
    /** Hook bit for left-click block attack ({@code wire.HOOK_BLOCK_ATTACK}). */
    public static final long HOOK_BLOCK_ATTACK = 1L << 49;

    /** Bitmask for the 20-bit block {@code defId} field inside {@code EventRecord.c}. */
    public static final int DEF_ID_MASK = 0x000FFFFF;
    private static final int NEIGHBOR_DEF_ID_MASK = 0x00FFFFFF;
    /** Bitmask for the 12-bit {@code stateMeta} field inside {@code EventRecord.c}. */
    public static final int STATE_META_MASK = 0x0FFF;
    /** Bit shift of {@code stateMeta} inside {@code EventRecord.c}. */
    public static final int STATE_META_SHIFT = 20;

    /** Out flag requesting cancellation of the dispatched event ({@code wire.OUT_CANCEL_EVENT}). */
    public static final int OUT_CANCEL_EVENT = 1 << 0;
    /** Out flag requesting cancellation of block/item interaction ({@code wire.OUT_CANCEL_INTERACT}). */
    public static final int OUT_CANCEL_INTERACT = 1 << 11;

    /** Event flag indicating the acting player is sneaking (bit {@code 0}). */
    public static final int EV_FLAG_SNEAKING = 1 << 0;
    /** Event flag indicating the offhand was used (bit {@code 1}). */
    public static final int EV_FLAG_OFFHAND = 1 << 1;
    /**
     * Event flag indicating a Creative-mode player triggered the block event (bit {@code 2},
     * matching {@code LHK_EV_FLAG_CREATIVE} and {@code RHK_EV_FLAG_CREATIVE}).
     * Applied on {@link #EV_BLOCK_BREAK}, {@link #EV_BLOCK_PLACE}, and {@link #EV_BLOCK_INTERACT}.
     */
    public static final int EV_FLAG_CREATIVE = 1 << 2;
    /**
     * Event flag indicating a committed, non-cancellable block removal (bit {@code 3},
     * matching {@code LHK_EV_FLAG_COMMITTED}, such as {@code /setblock air} or passive
     * {@code onRemove} callbacks). Applied only on {@link #EV_BLOCK_BREAK}, and
     * automatically set when dispatched with {@code fromPassiveRemoval == true}.
     */
    public static final int EV_FLAG_COMMITTED = 1 << 3;
    /**
     * Event flag indicating the breaking player holds a valid tool for drops (bit {@code 6},
     * {@code Player.hasCorrectToolForDrops(state)}). Applied strictly on {@link #EV_BLOCK_BREAK}.
     */
    public static final int EV_FLAG_CAN_HARVEST = 1 << 6;
    /** Event flag indicating {@code HOOK_ITEM_ACTION} fired before the clicked block's use handler (bit {@code 7}). */
    public static final int EV_FLAG_USE_FIRST = 1 << 10;

    private final long[] ringTick = new long[DEDUP_SLOTS];
    private final int[] ringKind = new int[DEDUP_SLOTS];
    private final long[] ringPlayer = new long[DEDUP_SLOTS];
    private final int[] ringDim = new int[DEDUP_SLOTS];
    private final long[] ringPos = new long[DEDUP_SLOTS];
    private final int[] ringDefId = new int[DEDUP_SLOTS];
    private final long[] ringSeq = new long[DEDUP_SLOTS];
    private final long[] ringInsertSeq = new long[DEDUP_SLOTS];
    private final boolean[] ringOccupied = new boolean[DEDUP_SLOTS];
    private int filled;
    private int occupied;
    // Monotonic across reset() so re-populated slots never alias a prior reservation.
    private long nextSeq;
    private int activeDestroyDepth;

    private long dispatchedCount;
    private long droppedClientCount;
    private long droppedDedupCount;
    private long droppedPassiveCount;

    /**
     * Resolves a host {@code BlockState} or {@code Block} object to its Marrow
     * {@code defId} (non-zero for proxy blocks, {@code 0} for vanilla blocks).
     */
    public interface DefIdResolver {
        /** Returns the Marrow block {@code defId}, or {@code 0} for vanilla blocks. */
        int resolveDefId(Object blockStateOrBlock);

        /** Returns the Marrow block {@code stateMeta} ({@code 0..65535}), or {@code 0}. */
        default int resolveStateMeta(Object blockStateOrBlock) {
            return 0;
        }
    }

    /**
     * Receives accepted single-fire authoritative server block events with zero
     * intermediate wrapper allocation.
     */
    public interface EventSink {
        /**
         * Dispatches one accepted authoritative event and returns the runtime
         * {@code outFlags} bitmask.
         */
        int onEvent(
                long serverTick,
                int eventKind,
                long hookBit,
                long playerEntityId,
                int dimId,
                long blockPos64,
                int face,
                int handOrdinal,
                boolean sneaking,
                int defId,
                int stateMeta,
                Object heldStack);

        /**
         * Dispatches one accepted authoritative event with its normalized
         * {@code eventFlags} bitmask ({@link #EV_FLAG_SNEAKING}, {@link #EV_FLAG_OFFHAND},
         * {@link #EV_FLAG_CREATIVE} on {@link #EV_BLOCK_BREAK}, {@link #EV_BLOCK_PLACE}, and
         * {@link #EV_BLOCK_INTERACT}, and {@link #EV_FLAG_COMMITTED} strictly on
         * {@link #EV_BLOCK_BREAK}) and returns the runtime {@code outFlags} bitmask.
         *
         * <p>The default implementation delegates to the 12-argument {@link #onEvent}
         * overload so existing sinks remain source- and binary-compatible.
         */
        default int onEvent(
                long serverTick,
                int eventKind,
                long hookBit,
                long playerEntityId,
                int dimId,
                long blockPos64,
                int face,
                int handOrdinal,
                boolean sneaking,
                int defId,
                int stateMeta,
                Object heldStack,
                int eventFlags) {
            return onEvent(
                    serverTick,
                    eventKind,
                    hookBit,
                    playerEntityId,
                    dimId,
                    blockPos64,
                    face,
                    handOrdinal,
                    sneaking,
                    defId,
                    stateMeta,
                    heldStack);
        }
    }

    /** Creates an empty {@code WorldEventGate} with a 256-slot dedup ring. */
    public WorldEventGate() {
    }

    /**
     * Evaluates the client-side, passive-removal, and per-tick dedup guards.
     *
     * <p>When this returns {@code true}, the tuple
     * {@code (serverTick, eventKind, playerEntityId, blockPos64)} has been
     * recorded in the 256-slot ring buffer so subsequent duplicate triggers in
     * the same tick return {@code false}. Dropped client-side and passive
     * removal events are not inserted into the ring.
     */
    public boolean tryAcquire(
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            long blockPos64) {
        return tryAcquireWithDefId(
                isClientSide, fromPassiveRemoval, serverTick, eventKind, playerEntityId, 0, blockPos64, 0);
    }

    private int findDedupSlot(long serverTick, int eventKind, long playerEntityId, int dimId, long blockPos64) {
        int limit = filled;
        for (int i = 0; i < limit; i++) {
            if (ringOccupied[i]
                    && ringTick[i] == serverTick
                    && ringKind[i] == eventKind
                    && ringPlayer[i] == playerEntityId
                    && ringDim[i] == dimId
                    && ringPos[i] == blockPos64) {
                return i;
            }
        }
        return -1;
    }

    private boolean hasAnyDedupSlot(long serverTick, int eventKind, int dimId, long blockPos64) {
        int limit = filled;
        for (int i = 0; i < limit; i++) {
            if (ringOccupied[i]
                    && ringTick[i] == serverTick
                    && ringKind[i] == eventKind
                    && ringDim[i] == dimId
                    && ringPos[i] == blockPos64) {
                return true;
            }
        }
        return false;
    }

    // Reuses released slots before evicting live entries and evicts the oldest live key (FIFO)
    // when all 256 slots are occupied, keeping every other live slot index stable.
    private int insertDedupSlot(
            long serverTick, int eventKind, long playerEntityId, int dimId, long blockPos64, int defId) {
        int slot = -1;
        if (occupied < filled) {
            for (int i = 0; i < filled; i++) {
                if (!ringOccupied[i]) {
                    slot = i;
                    break;
                }
            }
            ringOccupied[slot] = true;
            occupied++;
        } else if (filled < DEDUP_SLOTS) {
            slot = filled++;
            ringOccupied[slot] = true;
            occupied++;
        } else {
            slot = 0;
            long oldestSeq = ringInsertSeq[0];
            for (int i = 1; i < DEDUP_SLOTS; i++) {
                if (ringInsertSeq[i] - oldestSeq < 0L) {
                    oldestSeq = ringInsertSeq[i];
                    slot = i;
                }
            }
        }
        long seq = ++nextSeq;
        ringTick[slot] = serverTick;
        ringKind[slot] = eventKind;
        ringPlayer[slot] = playerEntityId;
        ringDim[slot] = dimId;
        ringPos[slot] = blockPos64;
        ringDefId[slot] = defId;
        ringSeq[slot] = seq;
        ringInsertSeq[slot] = seq;
        return slot;
    }

    private static boolean canUpgradeSlot(int eventKind, int currentDefId) {
        return eventKind == EV_BLOCK_PLACE && currentDefId == 0;
    }

    private static boolean isValidDefId(int eventKind, int defId) {
        int mask = (eventKind == EV_NEIGHBOR_CHANGED) ? NEIGHBOR_DEF_ID_MASK : DEF_ID_MASK;
        return defId >= 0 && defId <= mask;
    }

    private int acquireSlotWithDefId(
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int defId) {
        if (isClientSide) {
            droppedClientCount++;
            return -1;
        }
        if (fromPassiveRemoval && activeDestroyDepth > 0) {
            droppedPassiveCount++;
            return -1;
        }
        if (!isValidDefId(eventKind, defId)) {
            return -1;
        }
        int slot = findDedupSlot(serverTick, eventKind, playerEntityId, dimId, blockPos64);
        if (slot >= 0) {
            // Allow one in-place upgrade strictly for EV_BLOCK_PLACE from defId == 0 (for example
            // BlockItem.place HEAD before ProxyBlock.setPlacedBy) to a valid non-zero defId; note
            // sorted MCNT index 0 (such as ember:forge) still collides with 0 until blockDefOffset
            // shifts to 1 with lib.blood.
            if (canUpgradeSlot(eventKind, ringDefId[slot]) && defId != 0) {
                ringDefId[slot] = defId;
                ringSeq[slot] = ++nextSeq;
                return slot | ACQUIRE_UPGRADED_FLAG;
            }
            droppedDedupCount++;
            return -1;
        }
        if (fromPassiveRemoval && playerEntityId == 0L
                && hasAnyDedupSlot(serverTick, eventKind, dimId, blockPos64)) {
            droppedDedupCount++;
            return -1;
        }
        return insertDedupSlot(serverTick, eventKind, playerEntityId, dimId, blockPos64, defId);
    }

    /**
     * Releases the per-tick dedup reservation for a cancelled and rolled-back
     * {@link #EV_BLOCK_PLACE} so a subsequent placement attempt at the same
     * {@code (serverTick, playerEntityId, dimId, blockPos64)} (for example a
     * same-tick double-click or off-hand packet) is dispatched and can be
     * vetoed again instead of silently returning {@code 0}.
     */
    public boolean releaseBlockPlaceDedup(long serverTick, long playerEntityId, int dimId, long blockPos64) {
        int slot = findDedupSlot(serverTick, EV_BLOCK_PLACE, playerEntityId, dimId, blockPos64);
        if (slot < 0) {
            return false;
        }
        releaseReservation(slot, ringSeq[slot], false);
        return true;
    }

    private void releaseReservation(int slot, long expectedSeq, boolean upgraded) {
        if (slot >= filled || !ringOccupied[slot] || ringSeq[slot] != expectedSeq) {
            return;
        }
        if (upgraded) {
            ringDefId[slot] = 0;
            ringSeq[slot] = ++nextSeq;
            return;
        }
        ringOccupied[slot] = false;
        ringSeq[slot] = ++nextSeq;
        occupied--;
        while (filled > 0 && !ringOccupied[filled - 1]) {
            filled--;
        }
    }

    private boolean tryAcquireWithDefId(
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int defId) {
        return acquireSlotWithDefId(
                isClientSide, fromPassiveRemoval, serverTick, eventKind, playerEntityId, dimId, blockPos64, defId) >= 0;
    }

    /**
     * Canonical single-fire server entry point resolving {@code defId} upfront
     * via {@code resolver} on the first accepted trigger. For
     * {@link #EV_BLOCK_PLACE}, a follow-up trigger whose recorded slot still
     * holds {@code defId == 0} resolves again and allows a single in-place
     * upgrade to a valid non-zero {@code defId}.
     *
     * <p>Re-checks the dedup ring after {@code resolver.resolveDefId} returns
     * so reentrant calls cannot insert duplicate slots or dispatch twice, and
     * keeps the acquired reservation intact across {@code resolver.resolveStateMeta}
     * (reacquiring through {@code tryAcquireWithDefId} only if a reentrant reset
     * or eviction invalidated that slot, and dropping passive removals if player
     * destroy scope was entered while invalidating a still-owned new reservation
     * or restoring a prior zero placement {@code defId}).
     * Out-of-range {@code defId} values (negative or wider than 20 bits, or
     * 24 bits for {@link #EV_NEIGHBOR_CHANGED}) are dropped without inserting
     * into or upgrading the ring.
     *
     * <p>Returns {@code 0} when the event is dropped, invalid, or deduplicated;
     * otherwise returns the {@code outFlags} produced by {@code sink}.
     */
    public int fire(
            EventSink sink,
            DefIdResolver resolver,
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int face,
            Object blockStateOrBlock,
            int handOrdinal,
            boolean sneaking,
            Object heldStack) {
        return fire(
                sink,
                resolver,
                isClientSide,
                fromPassiveRemoval,
                serverTick,
                eventKind,
                playerEntityId,
                dimId,
                blockPos64,
                face,
                blockStateOrBlock,
                handOrdinal,
                sneaking,
                heldStack,
                0);
    }

    /**
     * Overload of {@link #fire} accepting additional event flags
     * ({@link #EV_FLAG_CREATIVE} on {@link #EV_BLOCK_BREAK}, {@link #EV_BLOCK_PLACE}, and
     * {@link #EV_BLOCK_INTERACT}; {@link #EV_FLAG_COMMITTED} only on
     * {@link #EV_BLOCK_BREAK}). Automatically sets {@link #EV_FLAG_COMMITTED}
     * when {@code eventKind == EV_BLOCK_BREAK && fromPassiveRemoval}.
     * Normalized via {@link #packEventFlags(int, int, boolean, int)}.
     */
    public int fire(
            EventSink sink,
            DefIdResolver resolver,
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int face,
            Object blockStateOrBlock,
            int handOrdinal,
            boolean sneaking,
            Object heldStack,
            int extraFlags) {
        Objects.requireNonNull(sink, "sink");
        if (isClientSide) {
            droppedClientCount++;
            return 0;
        }
        if (fromPassiveRemoval && activeDestroyDepth > 0) {
            droppedPassiveCount++;
            return 0;
        }
        int dedupKind = dedupKindFor(eventKind, handOrdinal);
        int slot = findDedupSlot(serverTick, dedupKind, playerEntityId, dimId, blockPos64);
        if (slot >= 0 && !canUpgradeSlot(eventKind, ringDefId[slot])) {
            droppedDedupCount++;
            return 0;
        }
        if (slot < 0 && fromPassiveRemoval && playerEntityId == 0L
                && hasAnyDedupSlot(serverTick, dedupKind, dimId, blockPos64)) {
            droppedDedupCount++;
            return 0;
        }
        int defId = (resolver != null && blockStateOrBlock != null)
                ? resolver.resolveDefId(blockStateOrBlock)
                : 0;
        int acquireResult = acquireSlotWithDefId(
                isClientSide, fromPassiveRemoval, serverTick, dedupKind, playerEntityId, dimId, blockPos64, defId);
        if (acquireResult < 0) {
            return 0;
        }
        int acquiredSlot = acquireResult & ACQUIRE_SLOT_MASK;
        boolean upgraded = (acquireResult & ACQUIRE_UPGRADED_FLAG) != 0;
        int stateMeta = 0;
        if (resolver != null && blockStateOrBlock != null
                && (defId != 0 || eventKind == EV_NEIGHBOR_CHANGED)) {
            long acquiredSeq = ringSeq[acquiredSlot];
            stateMeta = resolver.resolveStateMeta(blockStateOrBlock) & 0xFFFF;
            boolean reservationIntact = acquiredSlot < filled
                    && ringOccupied[acquiredSlot]
                    && ringSeq[acquiredSlot] == acquiredSeq;
            if (!reservationIntact) {
                if (!tryAcquireWithDefId(
                        isClientSide, fromPassiveRemoval, serverTick, dedupKind, playerEntityId, dimId, blockPos64, defId)) {
                    return 0;
                }
            } else if (fromPassiveRemoval && activeDestroyDepth > 0) {
                releaseReservation(acquiredSlot, acquiredSeq, upgraded);
                droppedPassiveCount++;
                return 0;
            }
        }
        int effectiveExtraFlags = (eventKind == EV_BLOCK_BREAK && fromPassiveRemoval)
                ? (extraFlags | EV_FLAG_COMMITTED)
                : extraFlags;
        int eventFlags = packEventFlags(eventKind, handOrdinal, sneaking, effectiveExtraFlags);
        dispatchedCount++;
        return sink.onEvent(
                serverTick,
                eventKind,
                hookBitForEvent(eventKind),
                playerEntityId,
                dimId,
                blockPos64,
                face,
                handOrdinal,
                sneaking,
                defId,
                stateMeta,
                heldStack,
                eventFlags);
    }

    /**
     * Convenience overload of {@link #fire} that packs {@code (x, y, z)} using
     * {@link #packBlockPos(int, int, int)}.
     */
    public int fireAt(
            EventSink sink,
            DefIdResolver resolver,
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            int x,
            int y,
            int z,
            int face,
            Object blockStateOrBlock,
            int handOrdinal,
            boolean sneaking,
            Object heldStack) {
        return fireAt(
                sink,
                resolver,
                isClientSide,
                fromPassiveRemoval,
                serverTick,
                eventKind,
                playerEntityId,
                dimId,
                x,
                y,
                z,
                face,
                blockStateOrBlock,
                handOrdinal,
                sneaking,
                heldStack,
                0);
    }

    /**
     * Convenience overload of {@link #fireAt} accepting additional event flags
     * ({@link #EV_FLAG_CREATIVE} on {@link #EV_BLOCK_BREAK}, {@link #EV_BLOCK_PLACE}, and
     * {@link #EV_BLOCK_INTERACT}; {@link #EV_FLAG_COMMITTED} only on
     * {@link #EV_BLOCK_BREAK}, automatically
     * set when {@code fromPassiveRemoval} is {@code true}).
     */
    public int fireAt(
            EventSink sink,
            DefIdResolver resolver,
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            int x,
            int y,
            int z,
            int face,
            Object blockStateOrBlock,
            int handOrdinal,
            boolean sneaking,
            Object heldStack,
            int extraFlags) {
        return fire(
                sink,
                resolver,
                isClientSide,
                fromPassiveRemoval,
                serverTick,
                eventKind,
                playerEntityId,
                dimId,
                packBlockPos(x, y, z),
                face,
                blockStateOrBlock,
                handOrdinal,
                sneaking,
                heldStack,
                extraFlags);
    }

    /**
     * Single-fire server entry point for callers that already hold the upfront
     * {@code defId} (non-zero for proxy blocks, {@code 0} for vanilla; see
     * {@link #packStatePayload(int, int)} regarding sorted {@code MCNT} index {@code 0}) and
     * {@code stateMeta}. Out-of-range {@code defId} values (negative or wider than 20 bits, or
     * 24 bits for {@link #EV_NEIGHBOR_CHANGED}) are dropped and return {@code 0} without inserting
     * into or upgrading the dedup ring.
     */
    public int fireWithDefId(
            EventSink sink,
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int face,
            int defId,
            int stateMeta,
            int handOrdinal,
            boolean sneaking,
            Object heldStack) {
        return fireWithDefId(
                sink,
                isClientSide,
                fromPassiveRemoval,
                serverTick,
                eventKind,
                playerEntityId,
                dimId,
                blockPos64,
                face,
                defId,
                stateMeta,
                handOrdinal,
                sneaking,
                heldStack,
                0);
    }

    /**
     * Overload of {@link #fireWithDefId} accepting additional event flags
     * ({@link #EV_FLAG_CREATIVE} on {@link #EV_BLOCK_BREAK}, {@link #EV_BLOCK_PLACE}, and
     * {@link #EV_BLOCK_INTERACT}; {@link #EV_FLAG_COMMITTED} only on
     * {@link #EV_BLOCK_BREAK}). Automatically sets {@link #EV_FLAG_COMMITTED}
     * when {@code eventKind == EV_BLOCK_BREAK && fromPassiveRemoval}.
     * Normalized via {@link #packEventFlags(int, int, boolean, int)}.
     */
    public int fireWithDefId(
            EventSink sink,
            boolean isClientSide,
            boolean fromPassiveRemoval,
            long serverTick,
            int eventKind,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int face,
            int defId,
            int stateMeta,
            int handOrdinal,
            boolean sneaking,
            Object heldStack,
            int extraFlags) {
        Objects.requireNonNull(sink, "sink");
        if (!tryAcquireWithDefId(
                isClientSide, fromPassiveRemoval, serverTick, dedupKindFor(eventKind, handOrdinal), playerEntityId, dimId, blockPos64, defId)) {
            return 0;
        }
        int normalizedMeta = (defId == 0 && eventKind != EV_NEIGHBOR_CHANGED) ? 0 : (stateMeta & 0xFFFF);
        int effectiveExtraFlags = (eventKind == EV_BLOCK_BREAK && fromPassiveRemoval)
                ? (extraFlags | EV_FLAG_COMMITTED)
                : extraFlags;
        int eventFlags = packEventFlags(eventKind, handOrdinal, sneaking, effectiveExtraFlags);
        dispatchedCount++;
        return sink.onEvent(
                serverTick,
                eventKind,
                hookBitForEvent(eventKind),
                playerEntityId,
                dimId,
                blockPos64,
                face,
                handOrdinal,
                sneaking,
                defId,
                normalizedMeta,
                heldStack,
                eventFlags);
    }

    /** Marks entry into an authoritative player block-destroy call. */
    public void enterPlayerDestroy() {
        activeDestroyDepth++;
    }

    /** Marks exit from an authoritative player block-destroy call. */
    public void exitPlayerDestroy() {
        if (activeDestroyDepth > 0) {
            activeDestroyDepth--;
        }
    }

    /** Returns {@code true} while nested inside an active player destroy call. */
    public boolean isInPlayerDestroy() {
        return activeDestroyDepth > 0;
    }

    /** Returns the current player destroy nesting depth. */
    public int activeDestroyDepth() {
        return activeDestroyDepth;
    }

    /** Returns the number of occupied entries currently tracked in the dedup ring ({@code 0..256}). */
    public int ringCount() {
        return occupied;
    }

    /** Returns total events forwarded to a sink since construction or {@link #reset()}. */
    public long dispatchedCount() {
        return dispatchedCount;
    }

    /** Returns total events dropped because {@code isClientSide == true}. */
    public long droppedClientCount() {
        return droppedClientCount;
    }

    /** Returns total duplicate events suppressed by the 256-slot dedup ring. */
    public long droppedDedupCount() {
        return droppedDedupCount;
    }

    /** Returns total passive removal events suppressed while inside player destroy. */
    public long droppedPassiveCount() {
        return droppedPassiveCount;
    }

    /** Clears the dedup ring, passive-destroy nesting depth, and diagnostic counters. */
    public void reset() {
        for (int i = 0; i < filled; i++) {
            ringOccupied[i] = false;
        }
        filled = 0;
        occupied = 0;
        activeDestroyDepth = 0;
        dispatchedCount = 0L;
        droppedClientCount = 0L;
        droppedDedupCount = 0L;
        droppedPassiveCount = 0L;
    }

    /**
     * Packs integer block coordinates into the canonical 64-bit layout matching
     * Minecraft and {@code marrow.pack_block_pos} (26-bit X, 26-bit Z, 12-bit Y).
     */
    public static long packBlockPos(int x, int y, int z) {
        return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL);
    }

    /** Unpacks signed 26-bit X from a packed 64-bit block position. */
    public static int unpackX(long pos64) {
        return (int) (pos64 >> 38);
    }

    /** Unpacks signed 26-bit Z from a packed 64-bit block position. */
    public static int unpackZ(long pos64) {
        return (int) ((pos64 << 26) >> 38);
    }

    /** Unpacks signed 12-bit Y from a packed 64-bit block position. */
    public static int unpackY(long pos64) {
        return (int) ((pos64 << 52) >> 52);
    }

    /** Packs interaction modifiers {@code face:3 | hand:1 | sneaking:1}. */
    public static int packInteractMods(int face, int handOrdinal, boolean sneaking) {
        return (face & 7) | ((handOrdinal & 1) << 3) | (sneaking ? (1 << 4) : 0);
    }

    /**
     * Packs canonical {@code EventContext.flags} / {@code HF_INTERACT_FLAGS} bits:
     * {@link #EV_FLAG_SNEAKING} (bit {@code 0}), {@link #EV_FLAG_OFFHAND} (bit {@code 1}),
     * {@link #EV_FLAG_CREATIVE} (bit {@code 2}) on {@link #EV_BLOCK_BREAK},
     * {@link #EV_BLOCK_PLACE}, and {@link #EV_BLOCK_INTERACT}, and {@link #EV_FLAG_COMMITTED}
     * (bit {@code 3}) strictly when {@code eventKind == EV_BLOCK_BREAK}.
     *
     * <p>All other bits in {@code extraFlags} are masked off so {@link #EV_FLAG_COMMITTED}
     * cannot leak into {@link #EV_BLOCK_PLACE}, {@link #EV_BLOCK_INTERACT}, or other events,
     * and bits {@code 0..1} always match {@code sneaking} and {@code handOrdinal}.
     */
    public static int packEventFlags(int eventKind, int handOrdinal, boolean sneaking, int extraFlags) {
        int flags = (sneaking ? EV_FLAG_SNEAKING : 0) | ((handOrdinal & 1) != 0 ? EV_FLAG_OFFHAND : 0);
        if (eventKind == EV_BLOCK_BREAK) {
            flags |= extraFlags & (EV_FLAG_CREATIVE | EV_FLAG_COMMITTED | EV_FLAG_CAN_HARVEST);
        } else if (eventKind == EV_BLOCK_PLACE || eventKind == EV_BLOCK_INTERACT || eventKind == EV_BLOCK_ATTACK) {
            flags |= extraFlags & EV_FLAG_CREATIVE;
        }
        return flags;
    }

    /** Returns the low 32 bits of {@code pos64} stored in {@code EventRecord.a} (little-endian pair). */
    public static int packPosLo(long pos64) {
        return (int) pos64;
    }

    /** Returns the high 32 bits of {@code pos64} stored in {@code EventRecord.b} (little-endian pair). */
    public static int packPosHi(long pos64) {
        return (int) (pos64 >>> 32);
    }

    /** Reconstructs a 64-bit packed block position from {@code EventRecord.(a, b)} matching {@code rt_i32_pair_to_u64}. */
    public static long unpackPos64(int lo, int hi) {
        return Integer.toUnsignedLong(lo) | (Integer.toUnsignedLong(hi) << 32);
    }

    /**
     * Packs 1-based wire {@code (wireDefId, stateMeta)} into the 32-bit event payload slot
     * ({@code 0} reserved strictly for vanilla/unresolved), matching {@code rt_decode_server_event}
     * ({@code wireDefId:20 | stateMeta:12}, where {@code wireDefId = rawDefId + 1} for 0-based
     * {@code MCNT} indices {@code 0 .. count - 1}).
     */
    public static int packStatePayload(int defId, int stateMeta) {
        return defId == 0 ? 0 : ((defId & DEF_ID_MASK) | ((stateMeta & STATE_META_MASK) << STATE_META_SHIFT));
    }

    /**
     * Packs {@link #EV_NEIGHBOR_CHANGED} payload {@code redstone:4 | face:4 | neighborDefId:24}
     * matching {@code rt_decode_server_event}.
     */
    public static int packNeighborPayload(int redstone, int face, int neighborDefId) {
        return (redstone & 0x0F) | ((face & 0x0F) << 4) | ((neighborDefId & NEIGHBOR_DEF_ID_MASK) << 8);
    }

    /** Maps a server event kind to its corresponding server hook bit, or {@code 0L}. */
    public static long hookBitForEvent(int eventKind) {
        if (eventKind == EV_BLOCK_PLACE) {
            return HOOK_BLOCK_PLACE;
        }
        if (eventKind == EV_BLOCK_BREAK) {
            return HOOK_BLOCK_BREAK;
        }
        if (eventKind == EV_BLOCK_INTERACT) {
            return HOOK_BLOCK_INTERACT;
        }
        if (eventKind == EV_BLOCK_ATTACK) {
            return HOOK_BLOCK_ATTACK;
        }
        if (eventKind == EV_CHUNK_LOAD) {
            return HOOK_CHUNK_LOAD;
        }
        if (eventKind == EV_CHUNK_UNLOAD) {
            return HOOK_CHUNK_UNLOAD;
        }
        return 0L;
    }

    /** Returns {@code true} when {@code outFlags} vetoes the vanilla block action. */
    public static boolean isVetoed(int outFlags) {
        return (outFlags & (OUT_CANCEL_EVENT | OUT_CANCEL_INTERACT)) != 0;
    }
}