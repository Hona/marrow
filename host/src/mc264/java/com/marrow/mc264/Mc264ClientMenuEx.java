package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.hostcore.ContainerScreenAccess;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.SlotWrapperAccess;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.ticks.ContainerSingleItem;

/**
 * Client-only {@link HostQueryCodec.Handler} for extended open-container-screen metadata
 * ({@code MenuSlotMetaEx} including {@code DYED_COLOR}), pairwise {@code Slot.mayPlace},
 * screen/menu/container class text, cached creative search-tab sort order, and atomic
 * creative-mode inventory slot writes (ops 28..31 and 37).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never referenced on
 * dedicated servers and uses zero reflection.
 */
public final class Mc264ClientMenuEx implements HostQueryCodec.Handler {
    /** Immutable component-aware creative search-tab order lookup table. */
    static final class CreativeOrderIndex {
        private final Map<Mc264ServerMenu.StackKey, Integer> exact;
        private final IdentityHashMap<Item, Integer> byItem;

        CreativeOrderIndex(Collection<ItemStack> displayItems) {
            int cap = displayItems != null ? Math.max(16, displayItems.size()) : 16;
            this.exact = new HashMap<>(cap * 2);
            this.byItem = new IdentityHashMap<>(cap);
            if (displayItems == null) {
                return;
            }
            int idx = 0;
            for (ItemStack st : displayItems) {
                if (st != null && !st.isEmpty()) {
                    Integer boxed = Integer.valueOf(idx);
                    exact.putIfAbsent(new Mc264ServerMenu.StackKey(st.copyWithCount(1)), boxed);
                    byItem.putIfAbsent(st.getItem(), boxed);
                }
                idx++;
            }
        }

        int indexOf(ItemStack stack) {
            if (stack == null || stack.isEmpty()) {
                return HostQueryCodec.CREATIVE_ORDER_ABSENT;
            }
            Integer hit = exact.get(new Mc264ServerMenu.StackKey(stack));
            if (hit != null) {
                return hit.intValue();
            }
            Integer fb = byItem.get(stack.getItem());
            return fb != null ? fb.intValue() : HostQueryCodec.CREATIVE_ORDER_ABSENT;
        }
    }

    private static FeatureFlagSet cachedFeatures;
    private static WeakReference<HolderLookup.Provider> cachedHolders = new WeakReference<>(null);
    private static long cachedResetEpoch = -1L;
    private static boolean cachedHasOp;
    private static CreativeOrderIndex cachedOrder;

    /** Clears the lazily cached creative search-tab sort order on disconnect, reload, or swap. */
    static void reset() {
        cachedFeatures = null;
        cachedHolders = new WeakReference<>(null);
        cachedResetEpoch = -1L;
        cachedHasOp = false;
        cachedOrder = null;
        Mc264EmiMenu.reset();
    }

    @Override
    public long handle(int op, byte[] in, byte[] out) {
        return switch (op) {
            case HostQueryCodec.OP_MENU_SLOT_META_EX -> handleSlotMetaEx(in, out);
            case HostQueryCodec.OP_MENU_SLOT_MAY_PLACE -> handleSlotMayPlace(in, out);
            case HostQueryCodec.OP_MENU_SCREEN_TEXT -> handleScreenText(in, out);
            case HostQueryCodec.OP_MENU_ITEM_CREATIVE_ORDER -> handleCreativeOrder(in, out);
            case HostQueryCodec.OP_MENU_CREATIVE_APPLY -> handleCreativeApply(in, out);
            case HostQueryCodec.OP_CREATIVE_TAB_STACKS -> Mc264EmiMenu.handleCreativeTabStacks(in, out);
            case HostQueryCodec.OP_COMPONENT_INTERN_SNBT_CLIENT -> Mc264EmiMenu.handleComponentInternSnbtClient(in, out);
            case HostQueryCodec.OP_MENU_SELECTABLE_RECIPES -> Mc264EmiMenu.handleMenuSelectableRecipes(in, out);
            default -> HostQueryCodec.ERR_NOT_FOUND;
        };
    }

    private static AbstractContainerScreen<?> openScreenOnRenderThread(Minecraft mc) {
        if (mc == null || !mc.isSameThread() || mc.gui == null) {
            return null;
        }
        Screen s = mc.gui.screen();
        return s instanceof AbstractContainerScreen<?> acs ? acs : null;
    }

    private static long handleSlotMetaEx(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int want = Mc264ServerMenu.le32(in, 0);
        if (want < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        AbstractContainerScreen<?> acs = openScreenOnRenderThread(Minecraft.getInstance());
        if (acs == null || acs.getMenu() == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        return encodeSlotMetaEx(acs.getMenu(), want, out);
    }

    static long encodeSlotMetaEx(AbstractContainerMenu menu, int want, byte[] out) {
        int total = Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        int maxFit = (out.length - 4) / HostQueryCodec.MENU_SLOT_META_EX_BYTES;
        int n = Math.min(total, Math.min(want, maxFit));
        PlayerOpsCodec.putLe32(out, 0, total);
        if (n <= 0) {
            return 4L;
        }
        IdentityHashMap<Container, Integer> groups = new IdentityHashMap<>();
        int nextGroup = 1;
        ItemStack light = Items.LIGHT.getDefaultInstance();
        for (int i = 0; i < n; i++) {
            int off = 4 + i * HostQueryCodec.MENU_SLOT_META_EX_BYTES;
            Slot slot = menu.slots.get(i);
            if (slot == null) {
                Arrays.fill(out, off, off + HostQueryCodec.MENU_SLOT_META_EX_BYTES, (byte) 0);
                Mc264ServerMenu.putLe16(out, off + 2, 0xFFFF);
                Mc264ServerMenu.putLe16(out, off + 4, 0xFFFF);
                continue;
            }
            boolean wrapped = false;
            Slot unwrapped = slot;
            if (slot instanceof SlotWrapperAccess swa && swa.marrow$targetSlot() instanceof Slot target) {
                unwrapped = target;
                wrapped = true;
            }
            Container c = unwrapped.container;
            int group = 0;
            if (c != null) {
                Integer g = groups.get(c);
                if (g == null) {
                    g = Integer.valueOf(nextGroup++);
                    groups.put(c, g);
                }
                group = g.intValue();
            }
            int targetIdx = unwrapped.index;
            int cSlot = unwrapped.getContainerSlot();
            int slotCap = slot.getMaxStackSize();
            int flagsEx = 0;
            if (c instanceof ContainerSingleItem) {
                flagsEx |= HostQueryCodec.MENU_SLOT_EX_SINGLE_ITEM;
            }
            if (Mc264ServerMenu.mayPlaceGeneric(slot, c, cSlot, light)) {
                flagsEx |= HostQueryCodec.MENU_SLOT_EX_MAY_PLACE_GENERIC;
            }
            if (wrapped) {
                flagsEx |= HostQueryCodec.MENU_SLOT_EX_WRAPPED;
            }
            ItemStack stack = slot.getItem();
            int dyeRgb = 0;
            if (stack != null && !stack.isEmpty()) {
                boolean dyeable = stack.getItem().getDefaultInstance().has(DataComponents.DYED_COLOR)
                    || stack.is(net.minecraft.tags.ItemTags.CAULDRON_CAN_REMOVE_DYE);
                boolean hasDye = stack.has(DataComponents.DYED_COLOR);
                if (dyeable) {
                    flagsEx |= HostQueryCodec.MENU_SLOT_EX_DYEABLE;
                }
                if (hasDye) {
                    flagsEx |= HostQueryCodec.MENU_SLOT_EX_HAS_DYE;
                }
                if (dyeable || hasDye) {
                    dyeRgb = DyedItemColor.getOrDefault(stack, DyedItemColor.LEATHER_COLOR) & 0x00FF_FFFF;
                }
            }
            Mc264ServerMenu.putLe16(out, off, Mc264ServerMenu.clampU16(group));
            Mc264ServerMenu.putLe16(out, off + 2, targetIdx >= 0 && targetIdx <= 0xFFFF ? targetIdx : 0xFFFF);
            Mc264ServerMenu.putLe16(out, off + 4, cSlot >= 0 && cSlot <= 0xFFFF ? cSlot : 0xFFFF);
            Mc264ServerMenu.putLe16(out, off + 6, Mc264ServerMenu.clampU16(slotCap));
            Mc264ServerMenu.putLe16(out, off + 8, flagsEx);
            Mc264ServerMenu.putLe16(out, off + 10, 0);
            PlayerOpsCodec.putLe32(out, off + 12, dyeRgb);
        }
        return 4L + (long) n * HostQueryCodec.MENU_SLOT_META_EX_BYTES;
    }

    private static long handleSlotMayPlace(byte[] in, byte[] out) {
        if (in.length != 8 || out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int dstIdx = Mc264ServerMenu.le32(in, 0);
        int srcIdx = Mc264ServerMenu.le32(in, 4);
        AbstractContainerScreen<?> acs = openScreenOnRenderThread(Minecraft.getInstance());
        if (acs == null || acs.getMenu() == null) {
            out[0] = 0;
            return 1L;
        }
        AbstractContainerMenu menu = acs.getMenu();
        int sc = menu.slots.size();
        if (dstIdx < 0 || dstIdx >= sc || srcIdx < 0 || srcIdx >= sc) {
            out[0] = 0;
            return 1L;
        }
        Slot dst = menu.slots.get(dstIdx);
        Slot src = menu.slots.get(srcIdx);
        if (dst == null || src == null) {
            out[0] = 0;
            return 1L;
        }
        ItemStack srcItem = src.getItem();
        out[0] = (byte) (srcItem != null && !srcItem.isEmpty() && dst.mayPlace(srcItem) ? 1 : 0);
        return 1L;
    }

    private static long handleScreenText(byte[] in, byte[] out) {
        if (in.length != 8 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int kind = in[0] & 0xFF;
        if (in[1] != 0 || in[2] != 0 || in[3] != 0 || kind >= HostQueryCodec.MENU_SCREEN_TEXT_KIND_COUNT) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int want = Mc264ServerMenu.le32(in, 4);
        if (want < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        AbstractContainerScreen<?> acs = openScreenOnRenderThread(mc);
        if (acs == null || acs.getMenu() == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        AbstractContainerMenu menu = acs.getMenu();
        Inventory playerInv = mc.player != null ? mc.player.getInventory() : null;
        String text = switch (kind) {
            case HostQueryCodec.MENU_SCREEN_TEXT_PLAYER_INV_TITLE -> {
                if (acs instanceof ContainerScreenAccess csa
                    && csa.marrow$playerInventoryTitle() instanceof Component comp) {
                    yield comp.getString();
                }
                yield "";
            }
            case HostQueryCodec.MENU_SCREEN_TEXT_SCREEN_CLASS -> acs.getClass().getName();
            case HostQueryCodec.MENU_SCREEN_TEXT_MENU_CLASS -> menu.getClass().getName();
            case HostQueryCodec.MENU_SCREEN_TEXT_CONTAINER_CLASS ->
                Mc264ServerMenu.resolveContainerRefClass(menu, playerInv).getName();
            case HostQueryCodec.MENU_SCREEN_TEXT_CONTAINER_SUPERS ->
                Mc264ServerMenu.formatSuperclasses(
                    Mc264ServerMenu.resolveContainerRefClass(menu, playerInv),
                    HostQueryCodec.MENU_TEXT_MAX_BYTES);
            default -> "";
        };
        return Mc264ServerMenu.encodeTextResponse(text, want, out);
    }

    private static long handleCreativeOrder(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int want = Mc264ServerMenu.le32(in, 0);
        if (want < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        AbstractContainerScreen<?> acs = openScreenOnRenderThread(mc);
        if (acs == null || acs.getMenu() == null || mc.level == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        AbstractContainerMenu menu = acs.getMenu();
        int total = Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        int maxFit = (out.length - 4) / 4;
        int n = Math.min(total, Math.min(want, maxFit));
        PlayerOpsCodec.putLe32(out, 0, total);
        if (n <= 0) {
            return 4L;
        }
        CreativeOrderIndex idx = ensureCreativeOrder(mc);
        for (int i = 0; i < n; i++) {
            Slot slot = menu.slots.get(i);
            ItemStack stack = slot != null ? slot.getItem() : ItemStack.EMPTY;
            PlayerOpsCodec.putLe32(out, 4 + i * 4, idx.indexOf(stack));
        }
        return 4L + (long) n * 4L;
    }

    private static CreativeOrderIndex ensureCreativeOrder(Minecraft mc) {
        FeatureFlagSet features = mc.level.enabledFeatures();
        HolderLookup.Provider holders = mc.level.registryAccess();
        long epoch = MarrowCreativeReset.tabsResetEpoch();
        boolean playerHasOp = mc.player != null
            && mc.player.canUseGameMasterBlocks()
            && mc.options != null
            && Boolean.TRUE.equals(mc.options.operatorItemsTab().get());
        if (cachedOrder != null
            && cachedResetEpoch == epoch
            && cachedHasOp == playerHasOp
            && cachedHolders.get() == holders
            && Objects.equals(cachedFeatures, features)) {
            return cachedOrder;
        }
        boolean rebuilt = false;
        boolean rebuildFailed = false;
        CreativeOrderIndex built;
        try {
            try {
                rebuilt = CreativeModeTabs.tryRebuildTabContents(features, true, holders);
            } catch (RuntimeException ex) {
                rebuildFailed = true;
                throw ex;
            }
            CreativeModeTab search = CreativeModeTabs.searchTab();
            Collection<ItemStack> items = search.getDisplayItems();
            if (items == null || items.isEmpty()) {
                items = search.getSearchTabDisplayItems();
            }
            built = new CreativeOrderIndex(items);
        } finally {
            Mc264EmiMenu.finishCreativeTabRebuild(
                Mc264EmiMenu.searchTreesOf(mc), features, playerHasOp, holders,
                rebuilt, rebuildFailed, epoch);
        }
        cachedFeatures = features;
        cachedHolders = new WeakReference<>(holders);
        cachedResetEpoch = epoch;
        cachedHasOp = playerHasOp;
        cachedOrder = built;
        return built;
    }

    private static long handleCreativeApply(byte[] in, byte[] out) {
        if (out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (in.length < 4) {
            out[0] = 0;
            return 1L;
        }
        int count = Mc264ServerMenu.le32(in, 0);
        if (count < 0 || count > HostQueryCodec.CREATIVE_SLOT_OP_MAX
            || in.length != 4 + count * HostQueryCodec.CREATIVE_SLOT_OP_BYTES) {
            out[0] = 0;
            return 1L;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread() || mc.gui == null) {
            out[0] = 0;
            return 1L;
        }
        LocalPlayer player = mc.player;
        MultiPlayerGameMode gm = mc.gameMode;
        if (player == null || gm == null || !player.isCreative() || !player.hasInfiniteMaterials()
            || !(mc.gui.screen() instanceof CreativeModeInventoryScreen)
            || player.inventoryMenu == null) {
            out[0] = 0;
            return 1L;
        }
        ItemStack[] planned = planCreativeOps(player.inventoryMenu, in, 4, count);
        if (planned == null) {
            out[0] = 0;
            return 1L;
        }
        for (int i = 0; i < count; i++) {
            int dst = Mc264ServerMenu.le16u(in, 4 + i * HostQueryCodec.CREATIVE_SLOT_OP_BYTES + 2);
            ItemStack next = planned[i];
            player.inventoryMenu.getSlot(dst).set(next.copy());
            gm.handleCreativeModeItemAdd(next, dst);
        }
        if (count > 0) {
            player.inventoryMenu.broadcastChanges();
        }
        out[0] = 1;
        return 1L;
    }

    /**
     * Validates and snapshots {@code count} {@code CreativeSlotOp} records against {@code invMenu}
     * before any slot is mutated. Returns {@code null} on any invalid or duplicate destination.
     */
    static ItemStack[] planCreativeOps(AbstractContainerMenu invMenu, byte[] in, int baseOff, int count) {
        if (invMenu == null || count < 0 || count > HostQueryCodec.CREATIVE_SLOT_OP_MAX) {
            return null;
        }
        int sc = invMenu.slots.size();
        // Vanilla ServerGamePacketListenerImpl.handleSetCreativeModeSlot accepts slots 1..45.
        int maxDst = Math.min(sc - 1, 45);
        boolean[] seenDst = new boolean[sc];
        ItemStack[] planned = new ItemStack[count];
        for (int i = 0; i < count; i++) {
            int off = baseOff + i * HostQueryCodec.CREATIVE_SLOT_OP_BYTES;
            int src = Mc264ServerMenu.le16u(in, off);
            int dst = Mc264ServerMenu.le16u(in, off + 2);
            int qty = Mc264ServerMenu.le16u(in, off + 4);
            if (dst < 1 || dst > maxDst || seenDst[dst]) {
                return null;
            }
            Slot dstSlot = invMenu.slots.get(dst);
            if (Mc264ServerMenu.isForbiddenSlot(dstSlot)) {
                return null;
            }
            seenDst[dst] = true;
            if (qty == 0) {
                if (src >= sc) {
                    return null;
                }
                planned[i] = ItemStack.EMPTY;
            } else {
                if (src < 0 || src >= sc || qty > 99) {
                    return null;
                }
                Slot srcSlot = invMenu.slots.get(src);
                if (srcSlot == null) {
                    return null;
                }
                ItemStack snap = srcSlot.getItem();
                if (snap == null || snap.isEmpty() || qty > snap.getMaxStackSize()) {
                    return null;
                }
                planned[i] = snap.copyWithCount(qty);
            }
        }
        return planned;
    }
}
