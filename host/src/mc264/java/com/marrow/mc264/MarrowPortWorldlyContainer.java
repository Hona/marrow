package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PortMirrorContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;

/**
 * Lightweight, short-lived {@link WorldlyContainer} adapter exposing a server-side
 * {@link MarrowBlock}'s registered {@code PORT_DOMAIN_ITEM} {@code PortBus} endpoint
 * (static single-bucket or {@code PORT_FLAG_DYNAMIC} {@code .PortIo} multi-slot) to
 * vanilla hoppers, hopper minecarts, and droppers with exact item conservation.
 *
 * <p>Slot {@code 0} is a virtual empty insert-only slot so bulk endpoints holding
 * {@code >= 64} items keep accepting hopper/dropper pushes without modifying
 * {@code HopperBlockEntity} bytecode. Slots {@code 1..=N} are extract-only views
 * returning {@code count = 1} from {@link #getItem(int)} so vanilla {@code 26.4.1}
 * {@code HopperBlockEntity.tryTakeInItemFromSlot} always invokes {@link #setItem} on
 * rollback if {@code addItem} fails, paired with a pre-check in {@link #canTakeItem}
 * that rejects pulls when the destination container has no room for one item.
 */
final class MarrowPortWorldlyContainer implements WorldlyContainer {
    private static final int[] EMPTY_SLOTS = new int[0];
    private static final int[] INSERT_ONLY_SLOTS = new int[] { 0 };
    private static final int MAX_VISIBLE_EXTRACT_SLOTS = 256;
    private static final int PAGE_SIZE = HostCallCodec.PORT_IO_MAX_SLOTS;

    private final Mc264Adapter adapter;
    private final HostCoreRuntime runtime;
    private final ServerLevel level;
    private final int dim;
    private final BlockPos pos;

    private int cachedFace = -1;
    private int cachedPageStart = -1;
    private int cachedAccess;
    private int cachedTotalSlots;
    private HostCallCodec.PortSlotSnapshot[] cachedPage;
    private int lastInsertFace = PortMirrorContainer.FACE_NONE;
    private int lastExtractFace = PortMirrorContainer.FACE_NONE;

    private MarrowPortWorldlyContainer(
        Mc264Adapter adapter,
        HostCoreRuntime runtime,
        ServerLevel level,
        int dim,
        BlockPos pos
    ) {
        this.adapter = adapter;
        this.runtime = runtime;
        this.level = level;
        this.dim = dim;
        this.pos = pos;
    }

    static WorldlyContainer forBlock(HostCoreRuntime runtime, LevelAccessor level, BlockPos pos) {
        if (runtime == null || !(level instanceof ServerLevel sl) || pos == null || runtime.isInHostCall()) {
            return null;
        }
        if (sl.getServer() == null || !sl.getServer().isSameThread()) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return null;
        }
        int dim = Mc264Adapter.dimensionId(sl);
        if (!runtime.hasModItemPort(dim, pos.getX(), pos.getY(), pos.getZ())) {
            return null;
        }
        return new MarrowPortWorldlyContainer(ad, runtime, sl, dim, pos.immutable());
    }

    private void ensurePage(int face, int pageStart) {
        if (cachedFace == face && cachedPageStart == pageStart && cachedPage != null) {
            return;
        }
        HostCallCodec.PortIoQueryResult res = runtime.invokePortIoQuery(
            dim, pos.getX(), pos.getY(), pos.getZ(), face, pageStart, PAGE_SIZE
        );
        cachedFace = face;
        cachedPageStart = pageStart;
        if (res == null || res.status() != HostCallCodec.PORT_IO_STATUS_OK) {
            cachedAccess = 0;
            cachedTotalSlots = 0;
            cachedPage = HostCallCodec.EMPTY_PORT_SLOTS;
            return;
        }
        cachedAccess = res.access();
        cachedTotalSlots = Math.min(MAX_VISIBLE_EXTRACT_SLOTS, Math.max(0, res.totalSlots()));
        cachedPage = res.slots();
    }

    private HostCallCodec.PortSlotSnapshot slotSnapshot(int face, int portSlotIdx) {
        if (portSlotIdx < 0 || portSlotIdx >= MAX_VISIBLE_EXTRACT_SLOTS) {
            return null;
        }
        int pageStart = (portSlotIdx / PAGE_SIZE) * PAGE_SIZE;
        ensurePage(face, pageStart);
        int rel = portSlotIdx - pageStart;
        if (cachedPage == null || rel < 0 || rel >= cachedPage.length) {
            return null;
        }
        return cachedPage[rel];
    }

    private int activeQueryFace() {
        if (cachedFace >= 0) return cachedFace;
        return PortMirrorContainer.FACE_NONE;
    }

    private void invalidate() {
        cachedPage = null;
        cachedPageStart = -1;
    }

    @Override
    public int[] getSlotsForFace(Direction side) {
        int face = side != null ? side.get3DDataValue() : PortMirrorContainer.FACE_NONE;
        lastInsertFace = face;
        lastExtractFace = face;
        ensurePage(face, 0);
        boolean canIn = (cachedAccess & HostCallCodec.PORT_ACCESS_INSERT) != 0;
        boolean canOut = (cachedAccess & HostCallCodec.PORT_ACCESS_EXTRACT) != 0 && cachedTotalSlots > 0;
        if (!canIn && !canOut) {
            return EMPTY_SLOTS;
        }
        if (canIn && !canOut) {
            return INSERT_ONLY_SLOTS;
        }
        int n = cachedTotalSlots;
        int[] out = new int[canIn ? n + 1 : n];
        int idx = 0;
        if (canIn) {
            out[idx++] = 0;
        }
        for (int i = 1; i <= n; i++) {
            out[idx++] = i;
        }
        return out;
    }

    @Override
    public int getContainerSize() {
        ensurePage(activeQueryFace(), 0);
        return 1 + cachedTotalSlots;
    }

    @Override
    public boolean isEmpty() {
        int face = activeQueryFace();
        ensurePage(face, 0);
        for (int i = 0; i < cachedTotalSlots; i++) {
            HostCallCodec.PortSlotSnapshot s = slotSnapshot(face, i);
            if (s != null && s.amount() > 0L && s.resourceHash() != 0L) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        if (slot <= 0) {
            return ItemStack.EMPTY;
        }
        HostCallCodec.PortSlotSnapshot s = slotSnapshot(activeQueryFace(), slot - 1);
        if (s == null || s.amount() <= 0L || s.resourceHash() == 0L
            || s.metaId() == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        Item item = adapter.resolveItemByHash(s.resourceHash());
        if (item == null || item == Items.AIR) {
            return ItemStack.EMPTY;
        }
        // Return count=1 so HopperBlockEntity.tryTakeInItemFromSlot always invokes setItem on rollback.
        ItemStack stack = adapter.buildItemStack(item, s.resourceHash(), 1, s.metaId(), "PORT_HOPPER_GET_META");
        return stack != null ? stack : ItemStack.EMPTY;
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        return slot == 0 && stack != null && !stack.isEmpty();
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, Direction dir) {
        if (slot != 0 || stack == null || stack.isEmpty()) {
            return false;
        }
        long hash = Mc264PortBeOps.itemHashOf(stack.getItem());
        if (hash == 0L) {
            return false;
        }
        int metaId = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : adapter.internItemStackMeta(stack);
        if (metaId == ComponentInternBridge.META_ID_INVALID) {
            return false;
        }
        int face = dir != null ? dir.get3DDataValue() : PortMirrorContainer.FACE_NONE;
        lastInsertFace = face;
        long accepted = runtime.invokePortIoTransfer(
            HostCallCodec.PORT_IO_OP_INSERT,
            dim, pos.getX(), pos.getY(), pos.getZ(),
            face, HostCallCodec.PORT_IO_SLOT_ANY, hash, metaId, stack.getCount(), true
        );
        return accepted >= stack.getCount();
    }

    @Override
    public boolean canTakeItem(Container into, int slot, ItemStack stack) {
        if (slot <= 0 || stack == null || stack.isEmpty()) {
            return false;
        }
        return into == null || containerHasRoomForOne(into, stack);
    }

    private static boolean containerHasRoomForOne(Container into, ItemStack stack) {
        int n = into.getContainerSize();
        for (int i = 0; i < n; i++) {
            if (!into.canPlaceItem(i, stack)) {
                continue;
            }
            ItemStack cur = into.getItem(i);
            if (cur.isEmpty()) {
                return true;
            }
            if (ItemStack.isSameItemSameComponents(cur, stack)) {
                int cap = Math.min(into.getMaxStackSize(cur), cur.getMaxStackSize());
                if (cur.getCount() < cap) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction dir) {
        if (slot <= 0 || stack == null || stack.isEmpty()) {
            return false;
        }
        int face = dir != null ? dir.get3DDataValue() : PortMirrorContainer.FACE_NONE;
        lastExtractFace = face;
        HostCallCodec.PortSlotSnapshot s = slotSnapshot(face, slot - 1);
        if (s == null || s.amount() <= 0L || s.resourceHash() == 0L
            || s.metaId() == ComponentInternBridge.META_ID_INVALID) {
            return false;
        }
        long taken = runtime.invokePortIoTransfer(
            HostCallCodec.PORT_IO_OP_EXTRACT,
            dim, pos.getX(), pos.getY(), pos.getZ(),
            face, slot - 1, s.resourceHash(), s.metaId(), 1L, true
        );
        return taken >= 1L;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        int face = slot == 0 ? lastInsertFace : lastExtractFace;
        int targetSlot = slot == 0 ? HostCallCodec.PORT_IO_SLOT_ANY : (slot - 1);
        long hash = Mc264PortBeOps.itemHashOf(stack.getItem());
        int metaId = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : adapter.internItemStackMeta(stack);
        long accepted = 0L;
        if (hash != 0L && metaId != ComponentInternBridge.META_ID_INVALID) {
            accepted = runtime.invokePortIoTransfer(
                HostCallCodec.PORT_IO_OP_INSERT,
                dim, pos.getX(), pos.getY(), pos.getZ(),
                face, targetSlot, hash, metaId, stack.getCount(), false
            );
            if (accepted < 0L) accepted = 0L;
        }
        invalidate();
        if (accepted < stack.getCount()) {
            int rem = (int) Math.min(stack.getCount(), stack.getCount() - accepted);
            if (rem > 0) {
                Block.popResource(level, pos, stack.copyWithCount(rem));
            }
        }
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        if (slot <= 0 || amount <= 0) {
            return ItemStack.EMPTY;
        }
        int face = lastExtractFace;
        HostCallCodec.PortSlotSnapshot s = slotSnapshot(face, slot - 1);
        if (s == null || s.amount() <= 0L || s.resourceHash() == 0L
            || s.metaId() == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        Item item = adapter.resolveItemByHash(s.resourceHash());
        if (item == null || item == Items.AIR) {
            return ItemStack.EMPTY;
        }
        ItemStack template = adapter.buildItemStack(item, s.resourceHash(), 1, s.metaId(), "PORT_HOPPER_TAKE_META");
        if (template == null || template.isEmpty()) {
            return ItemStack.EMPTY;
        }
        int want = Math.min(amount, template.getMaxStackSize());
        long taken = runtime.invokePortIoTransfer(
            HostCallCodec.PORT_IO_OP_EXTRACT,
            dim, pos.getX(), pos.getY(), pos.getZ(),
            face, slot - 1, s.resourceHash(), s.metaId(), want, false
        );
        invalidate();
        if (taken <= 0L) {
            return ItemStack.EMPTY;
        }
        return template.copyWithCount((int) Math.min(want, taken));
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return removeItem(slot, 1);
    }

    @Override
    public void setChanged() {
        invalidate();
    }

    @Override
    public boolean stillValid(Player player) {
        return false;
    }

    @Override
    public void clearContent() {
        // Never wipe a mod's authoritative storage network via Clearable.
    }
}