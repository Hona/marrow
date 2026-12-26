package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.PublishedSlotTable;
import com.marrow.hostcore.PublishedSlotTable.PosKey;
import com.marrow.hostcore.PublishedSlotTable.PublishResult;
import com.marrow.hostcore.PublishedSlotTable.SlotSnapshot;
import com.marrow.hostcore.PublishedSlotTable.SlotSpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Direct-typed Minecraft {@code 26.4.1} {@link WorldlyContainer} bridge over
 * {@link PublishedSlotTable} (server thread only, zero reflection).
 *
 * <p>Vanilla {@code HopperBlockEntity} mutates the {@link ItemStack} returned by
 * {@link Container#getItem(int)} in place in two places:
 * <ul>
 *   <li>{@code tryMoveInItem} calls {@code existing.grow(move)} followed by {@code setChanged()}
 *       without calling {@code setItem}.</li>
 *   <li>{@code tryTakeInItemFromSlot} calls {@code removeItem(slot, 1)}, and when the destination
 *       hopper refuses the item it rolls back via {@code existing.setCount(origCount)} (calling
 *       {@code setItem} only when {@code origCount == 1}, and never calling {@code setChanged()}).</li>
 * </ul>
 * Each {@link MarrowWorldlyContainer} keeps the exact live {@link ItemStack} reference returned by
 * {@code getItem} alongside its last committed {@code (seq, epoch, itemHash, metaId, count)} and
 * reconciles on {@code setChanged()}, subsequent container accesses, and {@link #flushAll()}
 * (called before every server tick, world save, sync upcall, block eviction, chunk unload, and
 * owner unload). A rolled-back hopper extraction therefore reconciles to a zero delta.
 */
final class Mc264PublishedContainers {
    /** Minimal item/component bridge allowing direct testing against bootstrapped {@code 26.4.1}. */
    interface StackBridge {
        long itemHash(Item item);
        Item resolveItem(long itemHash);
        int internMeta(ItemStack stack);
        ItemStack buildStack(Item item, long itemHash, int count, int metaId);
        boolean hasJvmMeta(int metaId);
        void warn(String code, String message);
    }

    private final PublishedSlotTable table;
    private final StackBridge bridge;
    private final HashMap<PosKey, MarrowWorldlyContainer> views = new HashMap<>();
    private final LinkedHashSet<MarrowWorldlyContainer> touchedViews = new LinkedHashSet<>();
    private final Set<Long> pendingOwnerUnloads = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean pendingUnloadAll = new AtomicBoolean(false);
    private boolean warnedDirectReject;

    Mc264PublishedContainers(HostCoreRuntime runtime, Mc264Adapter adapter) {
        this(runtime.publishedSlots(), new AdapterStackBridge(runtime, adapter));
    }

    Mc264PublishedContainers(PublishedSlotTable table, StackBridge bridge) {
        this.table = table;
        this.bridge = bridge;
    }

    private static final class AdapterStackBridge implements StackBridge {
        private final HostCoreRuntime runtime;
        private final Mc264Adapter adapter;

        AdapterStackBridge(HostCoreRuntime runtime, Mc264Adapter adapter) {
            this.runtime = runtime;
            this.adapter = adapter;
        }

        @Override
        public long itemHash(Item item) {
            return adapter.itemHash(item);
        }

        @Override
        public Item resolveItem(long itemHash) {
            return adapter.resolveItemByHash(itemHash);
        }

        @Override
        public int internMeta(ItemStack stack) {
            return adapter.internItemStackMeta(stack);
        }

        @Override
        public ItemStack buildStack(Item item, long itemHash, int count, int metaId) {
            return adapter.buildPublishedItemStack(item, itemHash, count, metaId);
        }

        @Override
        public boolean hasJvmMeta(int metaId) {
            ComponentInternBridge cb = runtime.componentBridge();
            return cb != null && cb.contains(metaId);
        }

        @Override
        public void warn(String code, String message) {
            HostDiagRing diag = runtime.diagnostics();
            if (diag != null) {
                diag.warn(code, message);
            }
        }
    }

    /**
     * Wraps a plain {@link Container} (such as a single or double {@code ChestBlock} container)
     * as an all-faces {@link WorldlyContainer} so {@link MarrowBlockBases.MarrowChestBlock} can
     * prioritize {@code container_publish_slot} and {@code PortBus} while preserving vanilla
     * hopper access when no mod slots are published.
     */
    static WorldlyContainer wrapAsWorldly(Container delegate) {
        if (delegate == null) return null;
        if (delegate instanceof WorldlyContainer wc) return wc;
        return new DelegatingWorldlyContainer(delegate);
    }

    private static final int[] SLOTS_27 = buildSlotRange(27);
    private static final int[] SLOTS_54 = buildSlotRange(54);

    private static int[] buildSlotRange(int n) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = i;
        return out;
    }

    private static final class DelegatingWorldlyContainer implements WorldlyContainer {
        private final Container delegate;

        DelegatingWorldlyContainer(Container delegate) {
            this.delegate = delegate;
        }

        @Override public int[] getSlotsForFace(Direction side) {
            int n = delegate.getContainerSize();
            if (n == 27) return SLOTS_27;
            if (n == 54) return SLOTS_54;
            return buildSlotRange(Math.max(0, n));
        }
        @Override public boolean canPlaceItemThroughFace(int slot, ItemStack stack, Direction dir) {
            return delegate.canPlaceItem(slot, stack);
        }
        @Override public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction dir) {
            return true;
        }
        @Override public int getContainerSize() { return delegate.getContainerSize(); }
        @Override public boolean isEmpty() { return delegate.isEmpty(); }
        @Override public ItemStack getItem(int slot) { return delegate.getItem(slot); }
        @Override public ItemStack removeItem(int slot, int amount) { return delegate.removeItem(slot, amount); }
        @Override public ItemStack removeItemNoUpdate(int slot) { return delegate.removeItemNoUpdate(slot); }
        @Override public void setItem(int slot, ItemStack stack) { delegate.setItem(slot, stack); }
        @Override public int getMaxStackSize() { return delegate.getMaxStackSize(); }
        @Override public int getMaxStackSize(ItemStack stack) { return delegate.getMaxStackSize(stack); }
        @Override public void setChanged() { delegate.setChanged(); }
        @Override public boolean stillValid(Player player) { return delegate.stillValid(player); }
        @Override public boolean canPlaceItem(int slot, ItemStack stack) { return delegate.canPlaceItem(slot, stack); }
        @Override public boolean canTakeItem(Container target, int slot, ItemStack stack) {
            return delegate.canTakeItem(target, slot, stack);
        }
        @Override public void clearContent() { delegate.clearContent(); }
    }

    /** Returns the live {@link WorldlyContainer} at {@code (dim, x, y, z)}, or {@code null}. */
    WorldlyContainer getContainer(ServerLevel level, int dim, int x, int y, int z) {
        drainPendingUnloads();
        if (!table.isActive(dim, x, y, z)) {
            return null;
        }
        PosKey pk = new PosKey(dim, x, y, z);
        MarrowWorldlyContainer view = views.get(pk);
        if (view == null) {
            view = new MarrowWorldlyContainer(this, level, pk);
            views.put(pk, view);
        } else {
            view.level = level;
            view.reconcileAll(false);
        }
        return view;
    }

    /** Reconciles any live {@link ItemStack} mutations at {@code (dim, x, y, z)} without evicting. */
    void flushPosition(int dim, int x, int y, int z) {
        if (touchedViews.isEmpty()) {
            return;
        }
        MarrowWorldlyContainer view = views.get(new PosKey(dim, x, y, z));
        if (view != null) {
            view.reconcileAll(true);
            touchedViews.remove(view);
        }
    }

    /** Reconciles and detaches every live {@link ItemStack} view touched since the last flush. */
    void flushAll() {
        if (!touchedViews.isEmpty()) {
            MarrowWorldlyContainer[] snap = touchedViews.toArray(new MarrowWorldlyContainer[0]);
            touchedViews.clear();
            for (MarrowWorldlyContainer view : snap) {
                view.reconcileAll(true);
            }
        }
        drainPendingUnloads();
    }

    void onServerTickBefore() {
        flushAll();
    }

    void onServerTickAfter() {
        flushAll();
    }

    /** Flushes and evicts {@code (dim, x, y, z)}, retaining undrained deltas for its owner. */
    void evictPosition(int dim, int x, int y, int z) {
        PosKey pk = new PosKey(dim, x, y, z);
        MarrowWorldlyContainer view = views.remove(pk);
        if (view != null) {
            touchedViews.remove(view);
            view.reconcileAll(true);
            view.level = null;
        }
        table.evictPosition(dim, x, y, z);
    }

    /** Flushes and evicts every active position in chunk {@code (dim, cx, cz)}. */
    void evictChunk(int dim, int cx, int cz) {
        if (!table.hasAnyActive() && views.isEmpty()) {
            return;
        }
        List<PosKey> keys = table.positionsInChunk(dim, cx, cz);
        for (PosKey pk : keys) {
            MarrowWorldlyContainer view = views.remove(pk);
            if (view != null) {
                touchedViews.remove(view);
                view.reconcileAll(true);
                view.level = null;
            }
        }
        table.evictChunk(dim, cx, cz);
    }

    /** Flushes and unloads every active position owned by {@code ownerKey}, keeping deltas. */
    void unloadOwnerNow(long ownerKey) {
        if (ownerKey == 0L) {
            return;
        }
        List<PosKey> keys = table.positionsForOwner(ownerKey);
        for (PosKey pk : keys) {
            MarrowWorldlyContainer view = views.remove(pk);
            if (view != null) {
                touchedViews.remove(view);
                view.reconcileAll(true);
                view.level = null;
            }
        }
        table.unloadOwner(ownerKey);
    }

    /** Flushes and unloads every active position across all owners, keeping deltas. */
    void unloadAllNow() {
        if (!touchedViews.isEmpty()) {
            MarrowWorldlyContainer[] snap = touchedViews.toArray(new MarrowWorldlyContainer[0]);
            touchedViews.clear();
            for (MarrowWorldlyContainer view : snap) {
                view.reconcileAll(true);
            }
        }
        for (MarrowWorldlyContainer view : views.values()) {
            view.level = null;
        }
        views.clear();
        table.unloadAll();
    }

    /** Clears all cached views, queued unloads, and table state on server stop or detach. */
    void onServerStop() {
        touchedViews.clear();
        for (MarrowWorldlyContainer view : views.values()) {
            view.level = null;
        }
        views.clear();
        pendingOwnerUnloads.clear();
        pendingUnloadAll.set(false);
        warnedDirectReject = false;
        table.clearAll();
    }

    private void drainPendingUnloads() {
        if (pendingUnloadAll.compareAndSet(true, false)) {
            pendingOwnerUnloads.clear();
            unloadAllNow();
            return;
        }
        if (pendingOwnerUnloads.isEmpty()) {
            return;
        }
        Long[] owners = pendingOwnerUnloads.toArray(new Long[0]);
        for (Long owner : owners) {
            if (pendingOwnerUnloads.remove(owner)) {
                unloadOwnerNow(owner.longValue());
            }
        }
    }

    /** Handles synchronous native-to-host container upcalls ({@code op 7..11}). */
    int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (op == PublishedSlotTable.SYNC_OP_UNLOAD_OWNER) {
            if (inLen != PublishedSlotTable.SYNC_UNLOAD_OWNER_REQ_BYTES) {
                return -1;
            }
            long ownerKey = PublishedSlotTable.getLe64(in, 0);
            if (ownerKey == 0L) {
                return 0;
            }
            if (srv != null && srv.isSameThread()) {
                unloadOwnerNow(ownerKey);
            } else {
                pendingOwnerUnloads.add(Long.valueOf(ownerKey));
            }
            return 0;
        }
        if (op == PublishedSlotTable.SYNC_OP_UNLOAD_ALL) {
            if (inLen != 0) {
                return -1;
            }
            if (srv != null && srv.isSameThread()) {
                unloadAllNow();
            } else {
                pendingUnloadAll.set(true);
            }
            return 0;
        }
        if (srv == null || !srv.isSameThread()) {
            return -1;
        }
        flushAll();
        return switch (op) {
            case PublishedSlotTable.SYNC_OP_PUBLISH_SLOT ->
                handlePublish(adapter, in, inLen, out, outCap);
            case PublishedSlotTable.SYNC_OP_UNPUBLISH ->
                handleUnpublish(in, inLen, out, outCap);
            case PublishedSlotTable.SYNC_OP_DRAIN_DELTAS ->
                handleDrain(in, inLen, out, outCap);
            default -> -1;
        };
    }

    private int handlePublish(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != PublishedSlotTable.SYNC_PUBLISH_REQ_BYTES || outCap < PublishedSlotTable.RESULT_WIRE_BYTES) {
            return -1;
        }
        long ownerKey = PublishedSlotTable.getLe64(in, 0);
        int dim = PublishedSlotTable.getLe32(in, 8);
        int x = PublishedSlotTable.getLe32(in, 12);
        int y = PublishedSlotTable.getLe32(in, 16);
        int z = PublishedSlotTable.getLe32(in, 20);
        SlotSpec spec = PublishedSlotTable.decodeSpec(in, 24, inLen - 24);
        if (ownerKey == 0L || !PublishedSlotTable.isValidSpec(spec)) {
            return PublishedSlotTable.encodeResult(out, 0, PublishResult.ofStatus(PublishedSlotTable.STATUS_INVALID));
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null || !lvl.hasChunk(x >> 4, z >> 4)) {
            return PublishedSlotTable.encodeResult(out, 0, PublishResult.ofStatus(PublishedSlotTable.STATUS_INVALID));
        }
        BlockState bs = lvl.getBlockState(new BlockPos(x, y, z));
        int blockDefId;
        if (bs.getBlock() instanceof MarrowBlock mb) {
            blockDefId = mb.defId();
        } else if (bs.getBlock() instanceof MarrowBlockBases.MarrowContainerBaseRef cb) {
            blockDefId = cb.defId();
        } else {
            return PublishedSlotTable.encodeResult(out, 0, PublishResult.ofStatus(PublishedSlotTable.STATUS_INVALID));
        }
        if (spec.count() > 0) {
            Item item = bridge.resolveItem(spec.itemHash());
            if (item == null || item == Items.AIR) {
                return PublishedSlotTable.encodeResult(out, 0, PublishResult.ofStatus(PublishedSlotTable.STATUS_INVALID));
            }
            int metaId = spec.metaId();
            // JVM-range meta IDs (1..0x7FFFFFFF) must already exist on the host; Blood-range IDs
            // (0x80000000..0xFFFFFFFE) may still be queued in the same tick's CMD_COMPONENT_INTERN
            // and are checked before exposing the slot to any hopper.
            if (metaId > 0 && !bridge.hasJvmMeta(metaId)) {
                return PublishedSlotTable.encodeResult(out, 0, PublishResult.ofStatus(PublishedSlotTable.STATUS_INVALID));
            }
        }
        PublishResult res = table.publishSlot(ownerKey, dim, x, y, z, blockDefId, spec);
        return PublishedSlotTable.encodeResult(out, 0, res);
    }

    private int handleUnpublish(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != PublishedSlotTable.SYNC_UNPUBLISH_REQ_BYTES || outCap < 1) {
            return -1;
        }
        long ownerKey = PublishedSlotTable.getLe64(in, 0);
        int dim = PublishedSlotTable.getLe32(in, 8);
        int x = PublishedSlotTable.getLe32(in, 12);
        int y = PublishedSlotTable.getLe32(in, 16);
        int z = PublishedSlotTable.getLe32(in, 20);
        int slot = PublishedSlotTable.getLe16(in, 24);
        boolean removed = table.unpublish(ownerKey, dim, x, y, z, slot);
        if (removed && !table.isActive(dim, x, y, z)) {
            MarrowWorldlyContainer view = views.remove(new PosKey(dim, x, y, z));
            if (view != null) {
                touchedViews.remove(view);
                view.level = null;
            }
        }
        out[0] = (byte) (removed ? 1 : 0);
        return 1;
    }

    private int handleDrain(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != PublishedSlotTable.SYNC_DRAIN_REQ_BYTES) {
            return -1;
        }
        long ownerKey = PublishedSlotTable.getLe64(in, 0);
        int maxCount = PublishedSlotTable.getLe32(in, 8);
        return table.drainDeltasEncoded(ownerKey, maxCount, out, outCap);
    }

    private void markTouched(MarrowWorldlyContainer view) {
        touchedViews.add(view);
    }

    private void dropRejectedDirectSet(ServerLevel level, PosKey pk, ItemStack stack, String reason) {
        if (!warnedDirectReject) {
            warnedDirectReject = true;
            bridge.warn(
                "PUBLISHED_SLOT_DIRECT_SET_REJECTED",
                "Rejected direct setItem at (" + pk.dim() + "," + pk.x() + "," + pk.y() + "," + pk.z()
                    + "): " + reason
            );
        }
        if (level != null && stack != null && !stack.isEmpty()) {
            Containers.dropItemStack(level, pk.x() + 0.5, pk.y() + 0.5, pk.z() + 0.5, stack.copy());
        }
    }

    /** Server-thread {@link WorldlyContainer} view backed by one {@link PublishedSlotTable} position. */
    static final class MarrowWorldlyContainer implements WorldlyContainer {
        private final Mc264PublishedContainers owner;
        private final PosKey pk;
        ServerLevel level;

        private ItemStack[] liveStacks = new ItemStack[0];
        private boolean[] liveBound = new boolean[0];
        private long[] committedSeq = new long[0];
        private long[] committedEpoch = new long[0];
        private long[] committedItem = new long[0];
        private int[] committedMeta = new int[0];
        private int[] committedCount = new int[0];

        MarrowWorldlyContainer(Mc264PublishedContainers owner, ServerLevel level, PosKey pk) {
            this.owner = owner;
            this.level = level;
            this.pk = pk;
        }

        private void ensureCap(int slot) {
            if (slot < liveStacks.length) {
                return;
            }
            int next = Math.max(4, liveStacks.length);
            while (next <= slot && next < PublishedSlotTable.MAX_SLOTS_PER_POS) {
                next = Math.min(PublishedSlotTable.MAX_SLOTS_PER_POS, next << 1);
            }
            int old = liveStacks.length;
            liveStacks = Arrays.copyOf(liveStacks, next);
            Arrays.fill(liveStacks, old, next, ItemStack.EMPTY);
            liveBound = Arrays.copyOf(liveBound, next);
            committedSeq = Arrays.copyOf(committedSeq, next);
            committedEpoch = Arrays.copyOf(committedEpoch, next);
            committedItem = Arrays.copyOf(committedItem, next);
            committedMeta = Arrays.copyOf(committedMeta, next);
            committedCount = Arrays.copyOf(committedCount, next);
        }

        private void clearBinding(int slot) {
            if (slot >= 0 && slot < liveStacks.length) {
                liveStacks[slot] = ItemStack.EMPTY;
                liveBound[slot] = false;
                committedSeq[slot] = 0L;
                committedEpoch[slot] = 0L;
                committedItem[slot] = 0L;
                committedMeta[slot] = PublishedSlotTable.META_ID_EMPTY;
                committedCount[slot] = 0;
            }
        }

        private void bind(int slot, ItemStack stack, SlotSnapshot snap) {
            ensureCap(slot);
            liveStacks[slot] = stack;
            liveBound[slot] = true;
            committedSeq[slot] = snap.seq();
            committedEpoch[slot] = snap.epoch();
            committedItem[slot] = snap.itemHash();
            committedMeta[slot] = snap.metaId();
            committedCount[slot] = snap.count();
            owner.markTouched(this);
        }

        private void reconcileSlot(int slot, boolean detach) {
            if (slot < 0 || slot >= liveStacks.length || !liveBound[slot]) {
                return;
            }
            ItemStack live = liveStacks[slot];
            int nowCount = (live == null || live.isEmpty()) ? 0 : live.getCount();
            long nowItem = nowCount == 0 ? 0L : committedItem[slot];
            int nowMeta = nowCount == 0 ? PublishedSlotTable.META_ID_EMPTY : committedMeta[slot];
            if (nowCount != committedCount[slot] || nowItem != committedItem[slot] || nowMeta != committedMeta[slot]) {
                SlotSnapshot updated = owner.table.reconcileHostSlot(
                    pk.dim(), pk.x(), pk.y(), pk.z(), slot, committedEpoch[slot], nowItem, nowMeta, nowCount
                );
                if (updated != null && !detach && updated.count() > 0) {
                    committedSeq[slot] = updated.seq();
                    committedEpoch[slot] = updated.epoch();
                    committedItem[slot] = updated.itemHash();
                    committedMeta[slot] = updated.metaId();
                    committedCount[slot] = updated.count();
                    return;
                }
                clearBinding(slot);
                return;
            }
            if (detach || nowCount == 0) {
                clearBinding(slot);
            }
        }

        void reconcileAll(boolean detach) {
            for (int i = 0; i < liveStacks.length; i++) {
                if (liveBound[i]) {
                    reconcileSlot(i, detach);
                }
            }
        }

        private ItemStack materialize(SlotSnapshot snap) {
            if (snap == null || snap.count() <= 0 || snap.itemHash() == 0L) {
                return ItemStack.EMPTY;
            }
            Item item = owner.bridge.resolveItem(snap.itemHash());
            if (item == null || item == Items.AIR) {
                return null;
            }
            ItemStack built = owner.bridge.buildStack(item, snap.itemHash(), snap.count(), snap.metaId());
            return (built != null && !built.isEmpty()) ? built : null;
        }

        private boolean canPlaceWithFace(int slot, ItemStack stack, int face) {
            if (stack == null || stack.isEmpty() || slot < 0 || slot >= PublishedSlotTable.MAX_SLOTS_PER_POS) {
                return false;
            }
            reconcileSlot(slot, false);
            SlotSnapshot snap = owner.table.snapshotSlot(pk.dim(), pk.x(), pk.y(), pk.z(), slot);
            if (snap == null) {
                return false;
            }
            // Reject non-plain stacks before interning when the slot is plain-only.
            boolean hasPatch = !stack.getComponentsPatch().isEmpty();
            if (hasPatch && (snap.flags() & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) == 0) {
                return false;
            }
            if (snap.count() > 0 && !(slot < liveBound.length && liveBound[slot] && committedSeq[slot] == snap.seq())) {
                if (materialize(snap) == null) {
                    return false;
                }
            }
            long itemHash = owner.bridge.itemHash(stack.getItem());
            if (itemHash == 0L) {
                return false;
            }
            int metaId = hasPatch ? owner.bridge.internMeta(stack) : PublishedSlotTable.META_ID_EMPTY;
            if (metaId == PublishedSlotTable.META_ID_INVALID) {
                return false;
            }
            return owner.table.canPlace(
                pk.dim(), pk.x(), pk.y(), pk.z(), slot, face,
                itemHash, metaId, stack.getCount(), stack.getMaxStackSize()
            );
        }

        private boolean canTakeWithFace(int slot, ItemStack stack, int face) {
            if (slot < 0 || slot >= PublishedSlotTable.MAX_SLOTS_PER_POS) {
                return false;
            }
            reconcileSlot(slot, false);
            SlotSnapshot snap = owner.table.snapshotSlot(pk.dim(), pk.x(), pk.y(), pk.z(), slot);
            if (snap == null || snap.count() <= 0) {
                return false;
            }
            if (!(slot < liveBound.length && liveBound[slot] && committedSeq[slot] == snap.seq())) {
                if (materialize(snap) == null) {
                    return false;
                }
            }
            long itemHash = 0L;
            int metaId = PublishedSlotTable.META_ID_EMPTY;
            if (stack != null && !stack.isEmpty()) {
                itemHash = owner.bridge.itemHash(stack.getItem());
                if (itemHash == 0L) {
                    return false;
                }
                if (!stack.getComponentsPatch().isEmpty()) {
                    if ((snap.flags() & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) == 0) {
                        return false;
                    }
                    metaId = (slot < liveStacks.length && liveBound[slot] && liveStacks[slot] == stack)
                        ? committedMeta[slot]
                        : owner.bridge.internMeta(stack);
                    if (metaId == PublishedSlotTable.META_ID_INVALID) {
                        return false;
                    }
                }
            }
            return owner.table.canTake(pk.dim(), pk.x(), pk.y(), pk.z(), slot, face, itemHash, metaId);
        }

        @Override
        public int[] getSlotsForFace(Direction side) {
            if (side == null) {
                return PublishedSlotTable.EMPTY_SLOTS;
            }
            reconcileAll(false);
            return owner.table.slotsForFace(pk.dim(), pk.x(), pk.y(), pk.z(), side.get3DDataValue());
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return canPlaceWithFace(slot, stack, PublishedSlotTable.FACE_ANY);
        }

        @Override
        public boolean canPlaceItemThroughFace(int slot, ItemStack stack, Direction side) {
            int face = side != null ? side.get3DDataValue() : PublishedSlotTable.FACE_UNSIDED;
            return canPlaceWithFace(slot, stack, face);
        }

        @Override
        public boolean canTakeItem(Container target, int slot, ItemStack stack) {
            return canTakeWithFace(slot, stack, PublishedSlotTable.FACE_ANY);
        }

        @Override
        public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction side) {
            int face = side != null ? side.get3DDataValue() : PublishedSlotTable.FACE_UNSIDED;
            return canTakeWithFace(slot, stack, face);
        }

        @Override
        public int getContainerSize() {
            return owner.table.containerSize(pk.dim(), pk.x(), pk.y(), pk.z());
        }

        @Override
        public boolean isEmpty() {
            reconcileAll(false);
            return owner.table.isEmpty(pk.dim(), pk.x(), pk.y(), pk.z());
        }

        @Override
        public ItemStack getItem(int slot) {
            if (slot < 0 || slot >= PublishedSlotTable.MAX_SLOTS_PER_POS) {
                return ItemStack.EMPTY;
            }
            reconcileSlot(slot, false);
            SlotSnapshot snap = owner.table.snapshotSlot(pk.dim(), pk.x(), pk.y(), pk.z(), slot);
            if (snap == null || snap.count() <= 0) {
                clearBinding(slot);
                return ItemStack.EMPTY;
            }
            if (slot < liveBound.length && liveBound[slot]
                && committedSeq[slot] == snap.seq() && committedEpoch[slot] == snap.epoch()) {
                return liveStacks[slot];
            }
            ItemStack built = materialize(snap);
            if (built == null) {
                // Leave unbound so reconcileSlot never treats an unresolvable stack as emptied.
                clearBinding(slot);
                return ItemStack.EMPTY;
            }
            bind(slot, built, snap);
            return built;
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            if (amount <= 0 || slot < 0 || slot >= PublishedSlotTable.MAX_SLOTS_PER_POS) {
                return ItemStack.EMPTY;
            }
            ItemStack live = getItem(slot);
            if (live.isEmpty()) {
                return ItemStack.EMPTY;
            }
            if (!owner.table.canAcceptDeltaAt(pk.dim(), pk.x(), pk.y(), pk.z(), 1)) {
                return ItemStack.EMPTY;
            }
            // Mutate the tracked live stack in place and defer delta commit until setChanged() or
            // the next reconcile/flush so HopperBlockEntity.tryTakeInItemFromSlot's silent
            // itemStack.setCount(origCount) rollback yields a zero net delta.
            ItemStack taken = live.split(amount);
            if (!taken.isEmpty()) {
                owner.markTouched(this);
            }
            return taken;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            if (slot < 0 || slot >= PublishedSlotTable.MAX_SLOTS_PER_POS) {
                return ItemStack.EMPTY;
            }
            ItemStack live = getItem(slot);
            if (live.isEmpty()) {
                return ItemStack.EMPTY;
            }
            if (!owner.table.canAcceptDeltaAt(pk.dim(), pk.x(), pk.y(), pk.z(), 1)) {
                return ItemStack.EMPTY;
            }
            long epoch = committedEpoch[slot];
            ItemStack taken = live.copy();
            clearBinding(slot);
            owner.table.reconcileHostSlot(
                pk.dim(), pk.x(), pk.y(), pk.z(), slot, epoch, 0L, PublishedSlotTable.META_ID_EMPTY, 0
            );
            return taken;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot < 0 || slot >= PublishedSlotTable.MAX_SLOTS_PER_POS) {
                owner.dropRejectedDirectSet(level, pk, stack, "slot out of range: " + slot);
                return;
            }
            // HopperBlockEntity.tryTakeInItemFromSlot rollback when origCount == 1 passes back the
            // exact live ItemStack reference after restoring its count to 1.
            if (slot < liveBound.length && liveBound[slot] && liveStacks[slot] == stack) {
                reconcileSlot(slot, false);
                return;
            }
            reconcileSlot(slot, false);
            SlotSnapshot snap = owner.table.snapshotSlot(pk.dim(), pk.x(), pk.y(), pk.z(), slot);
            if (snap == null) {
                clearBinding(slot);
                owner.dropRejectedDirectSet(level, pk, stack, "slot is unpublished or owner unloaded");
                return;
            }
            if (stack == null || stack.isEmpty()) {
                clearBinding(slot);
                owner.table.reconcileHostSlot(
                    pk.dim(), pk.x(), pk.y(), pk.z(), slot, snap.epoch(), 0L, PublishedSlotTable.META_ID_EMPTY, 0
                );
                return;
            }
            long itemHash = owner.bridge.itemHash(stack.getItem());
            if (itemHash == 0L) {
                owner.dropRejectedDirectSet(level, pk, stack, "unregistered item");
                return;
            }
            boolean hasPatch = !stack.getComponentsPatch().isEmpty();
            if (hasPatch && (snap.flags() & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) == 0) {
                owner.dropRejectedDirectSet(level, pk, stack, "non-plain stack on plain-only slot");
                return;
            }
            int metaId = hasPatch ? owner.bridge.internMeta(stack) : PublishedSlotTable.META_ID_EMPTY;
            if (metaId == PublishedSlotTable.META_ID_INVALID) {
                owner.dropRejectedDirectSet(level, pk, stack, "unserializable item components");
                return;
            }
            SlotSnapshot updated = owner.table.reconcileHostSlot(
                pk.dim(), pk.x(), pk.y(), pk.z(), slot, snap.epoch(), itemHash, metaId, stack.getCount()
            );
            if (updated == null) {
                clearBinding(slot);
                owner.dropRejectedDirectSet(level, pk, stack, "slot epoch changed concurrently");
                return;
            }
            bind(slot, stack, updated);
        }

        @Override
        public int getMaxStackSize() {
            return PublishedSlotTable.MAX_SLOT_LIMIT;
        }

        @Override
        public void setChanged() {
            reconcileAll(false);
        }

        @Override
        public boolean stillValid(Player player) {
            return false;
        }

        @Override
        public void clearContent() {
            reconcileAll(true);
            int size = getContainerSize();
            for (int i = 0; i < size; i++) {
                SlotSnapshot snap = owner.table.snapshotSlot(pk.dim(), pk.x(), pk.y(), pk.z(), i);
                if (snap != null && snap.count() > 0) {
                    owner.table.reconcileHostSlot(
                        pk.dim(), pk.x(), pk.y(), pk.z(), i, snap.epoch(), 0L, PublishedSlotTable.META_ID_EMPTY, 0
                    );
                }
            }
        }
    }
}
