package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ContainerScreenAccess;
import com.marrow.hostcore.CreativeScreenAccess;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.InputDpiNormalizer;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.inventory.SlotGroup;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.NonInteractiveResultSlot;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;

/**
 * Client-only container screen introspection ({@code MMS1}), zero-reflection
 * {@link AbstractContainerScreen} action routing, and {@link HostAbi#HOOK_SCREEN_MOUSE}
 * dispatch driver for Minecraft {@code 26.4.1}.
 *
 * <p>Uses {@link ContainerScreenAccess} and {@link CreativeScreenAccess} injected by
 * {@link com.marrow.hostcore.Mc264Hooks} with zero reflection. Listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never load it.
 */
public final class Mc264ContainerScreen {

    private static final int EQ_TABLE_PRUNE_THRESHOLD = 4096;
    private static final int AGENT_MENU_JSON_BUDGET = 48_000;
    private static final long DOUBLE_CLICK_MS = 250L;

    private static final int SDL_SCANCODE_LCTRL = 224;
    private static final int SDL_SCANCODE_LSHIFT = 225;
    private static final int SDL_SCANCODE_LALT = 226;
    private static final int SDL_SCANCODE_LSUPER = 227;
    private static final int SDL_SCANCODE_RCTRL = 228;
    private static final int SDL_SCANCODE_RSHIFT = 229;
    private static final int SDL_SCANCODE_RALT = 230;
    private static final int SDL_SCANCODE_RSUPER = 231;

    /** Collision-free key backed by {@link ItemStack#isSameItemSameComponents(ItemStack, ItemStack)}. */
    private static final class StackEqKey {
        ItemStack stack;
        int hash;

        StackEqKey(ItemStack stack, int hash) {
            this.stack = stack;
            this.hash = hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof StackEqKey other)) {
                return false;
            }
            if (this.hash != other.hash || this.stack == null || other.stack == null) {
                return false;
            }
            return ItemStack.isSameItemSameComponents(this.stack, other.stack);
        }
    }

    private static final class EqEntry {
        final long id;
        long lastSeenEpoch;

        EqEntry(long id, long epoch) {
            this.id = id;
            this.lastSeenEpoch = epoch;
        }
    }

    private static WeakReference<AbstractContainerScreen<?>> lastScreenRef = new WeakReference<>(null);
    // Monotonic across reset() so stale generations never collide after disconnect.
    private static long nextScreenGen;
    private static long activeScreenGen;

    private static final HashMap<StackEqKey, EqEntry> EQ_TABLE = new HashMap<>();
    private static final StackEqKey EQ_PROBE = new StackEqKey(null, 0);
    private static long nextEqId = 1L;
    private static long eqEpoch;

    private static final byte[] META_BUF = new byte[MenuScreenCodec.MMS1_MAX_RECORD_BYTES];
    private static final byte[] EXCL_BUF = new byte[MenuScreenCodec.MMX1_MAX_RECORD_BYTES];
    private static final float[] EXCL_RECTS = new float[MenuScreenCodec.MMX1_MAX_RECTS * 4];
    private static final int[] EXCL_COUNT = new int[1];
    private static final SlotWidget[] WIDGETS_BY_INDEX = new SlotWidget[MenuScreenCodec.MENU_MAX_SLOTS];
    private static boolean lastMetaOpen;
    private static boolean lastMetaTextFocused;
    private static int lastMetaLen;
    private static long lastMetaHash;
    private static int lastExclLen;
    private static long lastExclHash;
    private static WeakReference<ComponentInternBridge> ownedMetaBridgeRef = new WeakReference<>(null);
    private static int ownedHoveredMeta = ComponentInternBridge.META_ID_EMPTY;
    private static long ownedHoveredEpoch;
    private static int ownedFocusedMeta = ComponentInternBridge.META_ID_EMPTY;
    private static long ownedFocusedEpoch;
    private static final long[] META_EPOCH_SCRATCH = new long[1];

    private static boolean inScreenMouseDispatch;
    private static boolean warnedMissingAccess;

    // Lightweight drag/double-click tracking for MarrowScreen (whose raw MouseHandler calls are head-vetoed).
    private static int marrowDragButton = -1;
    private static double marrowLastGuiX;
    private static double marrowLastGuiY;
    private static boolean marrowHasLastPos;
    private static int marrowLastClickButton = -1;
    private static long marrowLastClickNanos;

    private Mc264ContainerScreen() {}

    /** Resets per-session screen tracking and drag state on disconnect (preserving monotonic {@code nextScreenGen}). */
    static void reset() {
        lastScreenRef = new WeakReference<>(null);
        activeScreenGen = 0L;
        EQ_TABLE.clear();
        EQ_PROBE.stack = null;
        nextEqId = 1L;
        eqEpoch = 0L;
        lastMetaOpen = false;
        lastMetaTextFocused = false;
        lastMetaLen = 0;
        lastMetaHash = 0L;
        lastExclLen = 0;
        lastExclHash = 0L;
        releaseOwnedMeta();
        Arrays.fill(WIDGETS_BY_INDEX, null);
        resetMarrowScreenDrag();
        Mc264ClientMenuEx.reset();
    }

    /** Clears synthetic drag tracking when a {@link MarrowScreen} closes. */
    static void resetMarrowScreenDrag() {
        marrowDragButton = -1;
        marrowHasLastPos = false;
        marrowLastClickButton = -1;
        marrowLastClickNanos = 0L;
    }

    /** Called when no vanilla {@link AbstractContainerScreen} is open, or when menu-meta mirroring is inactive. */
    static void onClosedOrInactive(HostCoreRuntime runtime, boolean keepScreenIdentity, boolean sendClear) {
        if (!keepScreenIdentity) {
            lastScreenRef = new WeakReference<>(null);
            activeScreenGen = 0L;
            EQ_TABLE.clear();
            EQ_PROBE.stack = null;
            nextEqId = 1L;
            eqEpoch = 0L;
        }
        if (lastMetaOpen) {
            if (sendClear && runtime != null) {
                int n = MenuScreenCodec.encodeClear(META_BUF);
                if (!runtime.publishMenuMirrorSnapshot(META_BUF, 0, n)) {
                    return;
                }
            }
            lastMetaOpen = false;
            lastMetaTextFocused = false;
            lastMetaLen = 0;
            lastMetaHash = 0L;
            lastExclLen = 0;
            lastExclHash = 0L;
        }
        releaseOwnedMeta();
    }

    private static void releaseOwnedMeta() {
        ComponentInternBridge bridge = ownedMetaBridgeRef.get();
        if (bridge != null) {
            if (ownedHoveredMeta != ComponentInternBridge.META_ID_EMPTY) {
                bridge.releaseAtEpoch(ownedHoveredMeta, ownedHoveredEpoch);
            }
            if (ownedFocusedMeta != ComponentInternBridge.META_ID_EMPTY) {
                bridge.releaseAtEpoch(ownedFocusedMeta, ownedFocusedEpoch);
            }
        }
        ownedHoveredMeta = ComponentInternBridge.META_ID_EMPTY;
        ownedHoveredEpoch = 0L;
        ownedFocusedMeta = ComponentInternBridge.META_ID_EMPTY;
        ownedFocusedEpoch = 0L;
        if (bridge != null) {
            ownedMetaBridgeRef = new WeakReference<>(null);
        }
    }

    private static long ensureScreenTracked(AbstractContainerScreen<?> screen, HostCoreRuntime runtime) {
        AbstractContainerScreen<?> prev = lastScreenRef.get();
        if (prev != screen) {
            lastScreenRef = new WeakReference<>(screen);
            nextScreenGen++;
            if (nextScreenGen == 0L || (nextScreenGen & 0x4000_0000_0000_0000L) != 0L) {
                nextScreenGen = 1L;
            }
            activeScreenGen = nextScreenGen;
            EQ_TABLE.clear();
            EQ_PROBE.stack = null;
            nextEqId = 1L;
            eqEpoch = 0L;
            lastMetaOpen = false;
            lastMetaTextFocused = false;
            lastMetaLen = 0;
            lastMetaHash = 0L;
            lastExclLen = 0;
            lastExclHash = 0L;
            if (prev != null && runtime != null) {
                // Covers closing and reopening InventoryScreen within one tick (same containerId == 0).
                runtime.clearMenuActionRing();
            }
        }
        return activeScreenGen;
    }

    private static long internEqId(ItemStack stack, long epoch) {
        if (stack == null || stack.isEmpty()) {
            return 0L;
        }
        int h = ItemStack.hashItemAndComponents(stack);
        EQ_PROBE.stack = stack;
        EQ_PROBE.hash = h;
        EqEntry existing;
        try {
            existing = EQ_TABLE.get(EQ_PROBE);
        } finally {
            EQ_PROBE.stack = null;
        }
        if (existing != null) {
            existing.lastSeenEpoch = epoch;
            return existing.id;
        }
        if (EQ_TABLE.size() >= EQ_TABLE_PRUNE_THRESHOLD) {
            long minKeep = epoch - 1L;
            Iterator<Map.Entry<StackEqKey, EqEntry>> it = EQ_TABLE.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue().lastSeenEpoch < minKeep) {
                    it.remove();
                }
            }
        }
        long id = nextEqId++;
        if (id == 0L) {
            id = nextEqId++;
        }
        EQ_TABLE.put(new StackEqKey(stack.copyWithCount(1), h), new EqEntry(id, epoch));
        return id;
    }

    private static boolean isBundleStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return stack.getItem() instanceof BundleItem || stack.has(DataComponents.BUNDLE_CONTENTS);
    }

    private static boolean isResultSlot(Slot slot, Slot.Section section) {
        return slot instanceof ResultSlot
            || slot instanceof FurnaceResultSlot
            || slot instanceof MerchantResultSlot
            || section == Slot.Section.RESULT
            || slot.container instanceof ResultContainer;
    }

    private static int resolveSlotIndex(AbstractContainerMenu menu, int slotCount, SlotWidget widget) {
        if (widget == null) {
            return -1;
        }
        Slot s = widget.slot();
        if (s == null) {
            return -1;
        }
        int idx = s.index;
        if (idx >= 0 && idx < slotCount && menu.slots.get(idx) == s) {
            return idx;
        }
        return -1;
    }

    private static void indexSlotWidgets(ContainerScreenAccess access, AbstractContainerMenu menu, int slotCount) {
        Arrays.fill(WIDGETS_BY_INDEX, 0, slotCount, null);
        List<?> groups = access.marrow$slotGroups();
        if (groups == null) {
            return;
        }
        for (int gi = 0, gn = groups.size(); gi < gn; gi++) {
            if (!(groups.get(gi) instanceof SlotGroup group)) {
                continue;
            }
            List<SlotWidget> children = group.children();
            if (children == null) {
                continue;
            }
            for (int wi = 0, wn = children.size(); wi < wn; wi++) {
                SlotWidget w = children.get(wi);
                int idx = resolveSlotIndex(menu, slotCount, w);
                if (idx >= 0 && WIDGETS_BY_INDEX[idx] == null) {
                    WIDGETS_BY_INDEX[idx] = w;
                }
            }
        }
    }

    private static int computeSlotFlags(
        Slot slot,
        SlotWidget widget,
        Slot.Section section,
        ItemStack stack,
        ItemStack carried,
        ItemStack hoveredStack,
        LocalPlayer player,
        Inventory playerInv,
        boolean isCreative,
        Slot destroySlot
    ) {
        int flags = 0;
        boolean isPlayerInv = slot.container == playerInv;
        if (isPlayerInv) {
            flags |= MenuScreenCodec.SLOT_FLAG_PLAYER_INV;
        }
        if (slot.isActive() && widget != null && widget.isActive()) {
            flags |= MenuScreenCodec.SLOT_FLAG_ACTIVE;
        }
        if (slot.isFake()) {
            flags |= MenuScreenCodec.SLOT_FLAG_FAKE;
        }
        if (isResultSlot(slot, section)) {
            flags |= MenuScreenCodec.SLOT_FLAG_RESULT;
        }
        if (slot instanceof NonInteractiveResultSlot) {
            flags |= MenuScreenCodec.SLOT_FLAG_NON_INTERACTIVE;
        }
        if (player != null && slot.mayPickup(player)) {
            flags |= MenuScreenCodec.SLOT_FLAG_MAY_PICKUP;
        }
        if (!carried.isEmpty() && slot.mayPlace(carried)) {
            flags |= MenuScreenCodec.SLOT_FLAG_MAY_PLACE_CARRIED;
        }
        if (!hoveredStack.isEmpty() && slot.mayPlace(hoveredStack)) {
            flags |= MenuScreenCodec.SLOT_FLAG_MAY_PLACE_HOVERED;
        }
        if (section == Slot.Section.DESTROY_ITEM || (destroySlot != null && slot == destroySlot)) {
            flags |= MenuScreenCodec.SLOT_FLAG_DESTROY_ITEM;
        }
        if (isCreative && !isPlayerInv) {
            flags |= MenuScreenCodec.SLOT_FLAG_CREATIVE_PICKER;
        }
        if (slot.isHighlightable()) {
            flags |= MenuScreenCodec.SLOT_FLAG_HIGHLIGHTABLE;
        }
        if (isBundleStack(stack)) {
            flags |= MenuScreenCodec.SLOT_FLAG_IS_BUNDLE;
        }
        return flags;
    }

    private static String extractTitle(Screen screen) {
        Component title = screen.getTitle();
        if (title == null) {
            return "";
        }
        String s = title.getString();
        return s != null ? s : "";
    }

    private static String extractTitleKey(Screen screen) {
        Component title = screen.getTitle();
        if (title != null && title.getContents() instanceof TranslatableContents tc) {
            String key = tc.getKey();
            return key != null ? key : "";
        }
        return "";
    }

    /** Returns {@code true} when {@code mc.gui.screen()} is currently an {@link AbstractContainerScreen}. */
    static boolean isContainerScreenOpen(Minecraft mc) {
        return mc != null && mc.gui != null && mc.gui.screen() instanceof AbstractContainerScreen<?>;
    }

    /**
     * Returns {@code true} when an open vanilla container screen's focused text-input state
     * differs from the last published {@code MMS1} snapshot.
     */
    static boolean isTextFocusStale(Minecraft mc) {
        if (!lastMetaOpen || mc == null || mc.gui == null) {
            return false;
        }
        Screen screen = mc.gui.screen();
        return screen instanceof AbstractContainerScreen<?>
            && Mc264ScreenFlags.hasFocusedTextInput(screen) != lastMetaTextFocused;
    }

    /**
     * Publishes a deduplicated {@code MMS1} companion record for the open {@link AbstractContainerScreen}
     * onto {@link HostCoreRuntime#CFG_MENU_MIRROR_RING}.
     */
    static void syncMeta(Mc264Adapter adapter, Minecraft mc, AbstractContainerMenu menu, int slotCount, HostCoreRuntime runtime) {
        if (mc == null || mc.player == null || mc.gui == null || menu == null || runtime == null) {
            return;
        }
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> screen) || screen.getMenu() != menu) {
            onClosedOrInactive(runtime, false, false);
            return;
        }
        if (!(screen instanceof ContainerScreenAccess access)) {
            if (!warnedMissingAccess) {
                warnedMissingAccess = true;
                runtime.diagnostics().warn("MENU_SCREEN_ACCESS_MISSING",
                    "AbstractContainerScreen is missing ContainerScreenAccess bridge; MMS1 skipped");
            }
            return;
        }
        long screenGen = ensureScreenTracked(screen, runtime);
        long epoch = ++eqEpoch;
        LocalPlayer player = mc.player;
        Inventory playerInv = player.getInventory();
        int sc = Math.min(slotCount, MenuScreenCodec.MENU_MAX_SLOTS);

        int leftPos = access.marrow$leftPos();
        int topPos = access.marrow$topPos();
        int imageWidth = access.marrow$imageWidth();
        int imageHeight = access.marrow$imageHeight();

        boolean isCreative = screen instanceof CreativeModeInventoryScreen;
        Slot destroySlot = null;
        int screenFlags = 0;
        if (screen instanceof InventoryScreen) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_INVENTORY_SCREEN;
        }
        if (screen instanceof CreativeModeInventoryScreen cs) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_CREATIVE;
            if (cs.isInventoryOpen()) {
                screenFlags |= MenuScreenCodec.SCREEN_FLAG_CREATIVE_INV_TAB;
            }
            if (cs instanceof CreativeScreenAccess csa && csa.marrow$destroyItemSlot() instanceof Slot ds) {
                destroySlot = ds;
            }
        }
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen<?>) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_MOUNT;
        }
        EXCL_COUNT[0] = 0;
        screenFlags |= Mc264EmiMenu.computeScreenFlagsAndExclusions(
            mc, runtime, screen, leftPos, topPos, imageWidth, EXCL_RECTS, EXCL_COUNT
        );
        if (access.marrow$isQuickCrafting()) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_QUICK_CRAFTING;
            int qcb = access.marrow$quickCraftingButton();
            if (qcb == 1) {
                screenFlags |= MenuScreenCodec.SCREEN_FLAG_QUICK_CRAFT_RMB;
            } else if (qcb == 2) {
                screenFlags |= MenuScreenCodec.SCREEN_FLAG_QUICK_CRAFT_MMB;
            }
        }
        InputType lastInput = mc.getLastInputType();
        if (lastInput != null && lastInput.isKeyboard()) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_KEYBOARD_FOCUS;
        }
        if (Mc264ScreenFlags.hasFocusedTextInput(screen)) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED;
        }

        indexSlotWidgets(access, menu, sc);
        try {
            SlotWidget hoveredWidget = access.marrow$hoveredSlot() instanceof SlotWidget hw ? hw : null;
            SlotWidget focusedWidget = access.marrow$focusedSlot() instanceof SlotWidget fw ? fw : null;
            if (hoveredWidget != null) {
                Slot hs = hoveredWidget.slot();
                if (hs != null && (hs == destroySlot || hs.getSection() == Slot.Section.DESTROY_ITEM)) {
                    screenFlags |= MenuScreenCodec.SCREEN_FLAG_HOVER_DESTROY_ITEM;
                }
            }
            int hoveredIdx = resolveSlotIndex(menu, sc, hoveredWidget);
            int focusedIdx = resolveSlotIndex(menu, sc, focusedWidget);

            ItemStack carried = menu.getCarried();
            if (carried == null) {
                carried = ItemStack.EMPTY;
            }
            ItemStack hoveredStack = ItemStack.EMPTY;
            if (hoveredIdx >= 0) {
                Slot hs = menu.slots.get(hoveredIdx);
                if (hs != null && hs.getItem() != null) {
                    hoveredStack = hs.getItem();
                }
            }
            ItemStack focusedStack = ItemStack.EMPTY;
            if (focusedIdx >= 0) {
                Slot fs = menu.slots.get(focusedIdx);
                if (fs != null && fs.getItem() != null) {
                    focusedStack = fs.getItem();
                }
            }

            long carriedEqId = internEqId(carried, epoch);
            int carriedMaxStack = carried.isEmpty() ? 0 : carried.getMaxStackSize();
            int carriedFlags = isBundleStack(carried) ? MenuScreenCodec.STACK_FLAG_BUNDLE : 0;
            // Lazily intern meta_id only for the single hovered and focused stacks (zero cost for unhovered slots).
            ComponentInternBridge bridge = runtime != null
                ? runtime.componentBridge()
                : (adapter != null && adapter.runtime() != null ? adapter.runtime().componentBridge() : null);
            if (ownedMetaBridgeRef.get() != bridge) {
                releaseOwnedMeta();
                if (bridge != null) {
                    ownedMetaBridgeRef = new WeakReference<>(bridge);
                }
            }
            int hoveredMetaId = ComponentInternBridge.META_ID_EMPTY;
            long newHoveredEpoch = 0L;
            if (adapter != null && !hoveredStack.isEmpty()) {
                hoveredMetaId = adapter.acquireItemStackMeta(hoveredStack, META_EPOCH_SCRATCH);
                newHoveredEpoch = META_EPOCH_SCRATCH[0];
            }
            int focusedMetaId;
            int newFocusedOwned = ComponentInternBridge.META_ID_EMPTY;
            long newFocusedEpoch = 0L;
            if (focusedIdx == hoveredIdx) {
                focusedMetaId = hoveredMetaId;
            } else if (adapter != null && !focusedStack.isEmpty()) {
                focusedMetaId = adapter.acquireItemStackMeta(focusedStack, META_EPOCH_SCRATCH);
                newFocusedEpoch = META_EPOCH_SCRATCH[0];
                if (focusedMetaId != ComponentInternBridge.META_ID_INVALID) {
                    newFocusedOwned = focusedMetaId;
                }
            } else {
                focusedMetaId = ComponentInternBridge.META_ID_EMPTY;
            }
            int newHoveredOwned = hoveredMetaId == ComponentInternBridge.META_ID_INVALID
                ? ComponentInternBridge.META_ID_EMPTY : hoveredMetaId;
            if (bridge != null) {
                if (ownedHoveredMeta != ComponentInternBridge.META_ID_EMPTY) {
                    bridge.releaseAtEpoch(ownedHoveredMeta, ownedHoveredEpoch);
                }
                if (ownedFocusedMeta != ComponentInternBridge.META_ID_EMPTY) {
                    bridge.releaseAtEpoch(ownedFocusedMeta, ownedFocusedEpoch);
                }
            }
            ownedHoveredMeta = newHoveredOwned;
            ownedHoveredEpoch = newHoveredOwned != ComponentInternBridge.META_ID_EMPTY ? newHoveredEpoch : 0L;
            ownedFocusedMeta = newFocusedOwned;
            ownedFocusedEpoch = newFocusedOwned != ComponentInternBridge.META_ID_EMPTY ? newFocusedEpoch : 0L;

            byte[] buf = META_BUF;
            MenuScreenCodec.putScreenInfo(
                buf,
                MenuScreenCodec.MMS1_HEADER_BYTES,
                screenGen,
                menu.containerId,
                leftPos,
                topPos,
                imageWidth,
                imageHeight,
                hoveredIdx,
                focusedIdx,
                screenFlags,
                carriedEqId,
                carriedMaxStack,
                carriedFlags,
                hoveredMetaId,
                focusedMetaId
            );

            for (int i = 0; i < sc; i++) {
                int off = MenuScreenCodec.MMS1_OPEN_PREFIX_BYTES + i * MenuScreenCodec.MENU_SLOT_META_BYTES;
                Slot slot = menu.slots.get(i);
                if (slot == null) {
                    Arrays.fill(buf, off, off + MenuScreenCodec.MENU_SLOT_META_BYTES, (byte) 0);
                    continue;
                }
                SlotWidget w = WIDGETS_BY_INDEX[i];
                int sx = w != null ? w.getX() : (leftPos + slot.x);
                int sy = w != null ? w.getY() : (topPos + slot.y);
                int sw = w != null ? w.getWidth() : 16;
                int sh = w != null ? w.getHeight() : 16;
                Slot.Section sec = slot.getSection();
                int secOrd = sec != null ? sec.ordinal() : 1;
                ItemStack stack = slot.getItem();
                if (stack == null) {
                    stack = ItemStack.EMPTY;
                }
                int sFlags = computeSlotFlags(slot, w, sec, stack, carried, hoveredStack, player, playerInv, isCreative, destroySlot);
                int maxStack = !stack.isEmpty() ? slot.getMaxStackSize(stack) : slot.getMaxStackSize();
                int maxCarried = carried.isEmpty() ? 0 : slot.getMaxStackSize(carried);
                int maxHovered = hoveredStack.isEmpty() ? 0 : slot.getMaxStackSize(hoveredStack);
                int stackMax = stack.isEmpty() ? 0 : stack.getMaxStackSize();
                long eqId = internEqId(stack, epoch);
                MenuScreenCodec.putSlotMeta(
                    buf, off, sx, sy, sw, sh, secOrd, slot.getContainerSlot(),
                    sFlags, maxStack, maxCarried, maxHovered, stackMax, eqId
                );
            }

            int titleOff = MenuScreenCodec.MMS1_OPEN_PREFIX_BYTES + sc * MenuScreenCodec.MENU_SLOT_META_BYTES;
            int titleLen = MenuScreenCodec.putClampedUtf8(buf, titleOff, extractTitle(screen), MenuScreenCodec.MENU_TITLE_MAX_BYTES);
            int keyLen = MenuScreenCodec.putClampedUtf8(buf, titleOff + titleLen, extractTitleKey(screen), MenuScreenCodec.MENU_TITLE_MAX_BYTES);
            int total = titleOff + titleLen + keyLen;
            MenuScreenCodec.putOpenHeader(buf, sc, titleLen, keyLen);

            long hash = Xxh64.hash(buf, 0, total, 0L);
            if (!lastMetaOpen || total != lastMetaLen || hash != lastMetaHash) {
                if (runtime.publishMenuMirrorSnapshot(buf, 0, total)) {
                    lastMetaOpen = true;
                    lastMetaTextFocused = (screenFlags & MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED) != 0;
                    lastMetaLen = total;
                    lastMetaHash = hash;
                }
            }
            int exclLen = MenuScreenCodec.encodeExclusions(EXCL_BUF, menu.containerId, EXCL_RECTS, EXCL_COUNT[0]);
            if (exclLen > 0) {
                long exclHash = Xxh64.hash(EXCL_BUF, 0, exclLen, 0L);
                if (exclLen != lastExclLen || exclHash != lastExclHash) {
                    if (runtime.publishMenuMirrorSnapshot(EXCL_BUF, 0, exclLen)) {
                        lastExclLen = exclLen;
                        lastExclHash = exclHash;
                    }
                }
            }
        } finally {
            Arrays.fill(WIDGETS_BY_INDEX, 0, sc, null);
        }
    }

    /**
     * Routes an {@code MMA1_OP_CLICK} through {@code AbstractContainerScreen.slotClicked} when a
     * matching {@link SlotWidget} exists on the active screen. Returns {@code false} when the
     * caller should fall back to {@code MultiPlayerGameMode.handleContainerInput}.
     */
    static boolean trySlotClicked(Minecraft mc, AbstractContainerMenu menu, int slotIndex, int button, ContainerInput input) {
        if (mc == null || mc.gui == null || menu == null || slotIndex < 0 || slotIndex >= menu.slots.size()) {
            return false;
        }
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> screen)
            || screen.getMenu() != menu
            || !(screen instanceof ContainerScreenAccess access)) {
            return false;
        }
        Slot target = menu.slots.get(slotIndex);
        List<?> groups = access.marrow$slotGroups();
        if (groups == null || target == null) {
            return false;
        }
        for (int gi = 0, gn = groups.size(); gi < gn; gi++) {
            if (!(groups.get(gi) instanceof SlotGroup group)) {
                continue;
            }
            List<SlotWidget> children = group.children();
            if (children == null) {
                continue;
            }
            for (int wi = 0, wn = children.size(); wi < wn; wi++) {
                SlotWidget w = children.get(wi);
                if (w != null && w.slot() == target) {
                    access.marrow$slotClicked(w, slotIndex, button, input);
                    return true;
                }
            }
        }
        return false;
    }

    /** Applies an {@code MMA1_OP_CANCEL_QUICK_CRAFT} action against the active {@link AbstractContainerScreen}. */
    static boolean cancelQuickCraft(Minecraft mc, AbstractContainerMenu menu, int button, boolean skipNextRelease) {
        if (mc == null || mc.gui == null || menu == null || button < -1 || button > 2) {
            return false;
        }
        if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> screen)
            || screen.getMenu() != menu
            || !(screen instanceof ContainerScreenAccess access)) {
            return false;
        }
        boolean changed = false;
        if (skipNextRelease) {
            access.marrow$setSkipNextRelease(true);
            changed = true;
        }
        if (access.marrow$isQuickCrafting() && (button == -1 || access.marrow$quickCraftingButton() == button)) {
            access.marrow$setQuickCrafting(false);
            Set<?> slots = access.marrow$quickCraftSlots();
            if (slots != null && !slots.isEmpty()) {
                for (Object o : slots) {
                    if (o instanceof SlotWidget sw) {
                        sw.overrideItemToRender(null, null);
                    }
                }
                slots.clear();
            }
            changed = true;
        }
        return changed;
    }

    /** Appends the {@code client.menu} JSON object (or {@code null}) for {@code GET /state}. */
    static void appendAgentMenuJson(StringBuilder sb, Minecraft mc, Screen rawScreen) {
        if (mc == null || mc.player == null || !(rawScreen instanceof AbstractContainerScreen<?> screen)
            || !(screen instanceof ContainerScreenAccess access)) {
            sb.append("null");
            return;
        }
        AbstractContainerMenu menu = screen.getMenu();
        if (menu == null) {
            sb.append("null");
            return;
        }
        long screenGen = ensureScreenTracked(screen, null);
        long epoch = ++eqEpoch;
        LocalPlayer player = mc.player;
        Inventory playerInv = player.getInventory();
        int sc = Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        int leftPos = access.marrow$leftPos();
        int topPos = access.marrow$topPos();
        int imageWidth = access.marrow$imageWidth();
        int imageHeight = access.marrow$imageHeight();

        boolean isCreative = screen instanceof CreativeModeInventoryScreen;
        Slot destroySlot = null;
        int screenFlags = 0;
        if (screen instanceof InventoryScreen) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_INVENTORY_SCREEN;
        }
        if (screen instanceof CreativeModeInventoryScreen cs) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_CREATIVE;
            if (cs.isInventoryOpen()) {
                screenFlags |= MenuScreenCodec.SCREEN_FLAG_CREATIVE_INV_TAB;
            }
            if (cs instanceof CreativeScreenAccess csa && csa.marrow$destroyItemSlot() instanceof Slot ds) {
                destroySlot = ds;
            }
        }
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen<?>) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_MOUNT;
        }
        if (access.marrow$isQuickCrafting()) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_QUICK_CRAFTING;
            int qcb = access.marrow$quickCraftingButton();
            if (qcb == 1) {
                screenFlags |= MenuScreenCodec.SCREEN_FLAG_QUICK_CRAFT_RMB;
            } else if (qcb == 2) {
                screenFlags |= MenuScreenCodec.SCREEN_FLAG_QUICK_CRAFT_MMB;
            }
        }
        InputType lastInput = mc.getLastInputType();
        if (lastInput != null && lastInput.isKeyboard()) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_KEYBOARD_FOCUS;
        }
        if (Mc264ScreenFlags.hasFocusedTextInput(screen)) {
            screenFlags |= MenuScreenCodec.SCREEN_FLAG_TEXT_FOCUSED;
        }

        indexSlotWidgets(access, menu, sc);
        try {
            SlotWidget hoveredWidget = access.marrow$hoveredSlot() instanceof SlotWidget hw ? hw : null;
            SlotWidget focusedWidget = access.marrow$focusedSlot() instanceof SlotWidget fw ? fw : null;
            if (hoveredWidget != null) {
                Slot hs = hoveredWidget.slot();
                if (hs != null && (hs == destroySlot || hs.getSection() == Slot.Section.DESTROY_ITEM)) {
                    screenFlags |= MenuScreenCodec.SCREEN_FLAG_HOVER_DESTROY_ITEM;
                }
            }
            Mc264Adapter adDbg = Mc264Adapter.activeAdapter();
            screenFlags |= Mc264EmiMenu.computeScreenFlagsAndExclusions(
                mc, adDbg != null ? adDbg.hostRuntime() : null, screen, leftPos, topPos, imageWidth, null, null
            );
            int hoveredIdx = resolveSlotIndex(menu, sc, hoveredWidget);
            int focusedIdx = resolveSlotIndex(menu, sc, focusedWidget);
            ItemStack carried = menu.getCarried() != null ? menu.getCarried() : ItemStack.EMPTY;
            ItemStack hoveredStack = ItemStack.EMPTY;
            if (hoveredIdx >= 0) {
                Slot hs = menu.slots.get(hoveredIdx);
                if (hs != null && hs.getItem() != null) {
                    hoveredStack = hs.getItem();
                }
            }
            long carriedEqId = internEqId(carried, epoch);

            int startLen = sb.length();
            sb.append("{\"screen_gen\":").append(screenGen);
            sb.append(",\"container_id\":").append(menu.containerId);
            sb.append(",\"state_id\":").append(menu.getStateId());
            sb.append(",\"title\":");
            HostCoreRuntime.appendJsonString(sb, extractTitle(screen));
            sb.append(",\"title_key\":");
            HostCoreRuntime.appendJsonString(sb, extractTitleKey(screen));
            sb.append(",\"left_pos\":").append(leftPos);
            sb.append(",\"top_pos\":").append(topPos);
            sb.append(",\"image_width\":").append(imageWidth);
            sb.append(",\"image_height\":").append(imageHeight);
            sb.append(",\"hovered_slot\":").append(hoveredIdx);
            sb.append(",\"focused_slot\":").append(focusedIdx);
            sb.append(",\"flags\":").append(screenFlags);
            sb.append(",\"carried\":{\"id\":");
            HostCoreRuntime.appendJsonString(sb, carried.isEmpty() ? "minecraft:air" : Mc264ServerState.itemId(carried));
            sb.append(",\"count\":").append(carried.isEmpty() ? 0 : carried.getCount());
            sb.append(",\"eq_id\":").append(carriedEqId).append('}');
            sb.append(",\"slot_count\":").append(sc);
            sb.append(",\"slots\":[");
            boolean truncated = false;
            int emitted = 0;
            for (int i = 0; i < sc; i++) {
                if (sb.length() - startLen > AGENT_MENU_JSON_BUDGET) {
                    truncated = true;
                    break;
                }
                Slot slot = menu.slots.get(i);
                if (slot == null) {
                    continue;
                }
                SlotWidget w = WIDGETS_BY_INDEX[i];
                int sx = w != null ? w.getX() : (leftPos + slot.x);
                int sy = w != null ? w.getY() : (topPos + slot.y);
                int sw = w != null ? w.getWidth() : 16;
                int sh = w != null ? w.getHeight() : 16;
                Slot.Section sec = slot.getSection();
                int secOrd = sec != null ? sec.ordinal() : 1;
                ItemStack stack = slot.getItem() != null ? slot.getItem() : ItemStack.EMPTY;
                int sFlags = computeSlotFlags(slot, w, sec, stack, carried, hoveredStack, player, playerInv, isCreative, destroySlot);
                int maxStack = !stack.isEmpty() ? slot.getMaxStackSize(stack) : slot.getMaxStackSize();
                long eqId = internEqId(stack, epoch);
                if (emitted > 0) {
                    sb.append(',');
                }
                emitted++;
                sb.append("{\"index\":").append(i);
                sb.append(",\"x\":").append(sx);
                sb.append(",\"y\":").append(sy);
                sb.append(",\"w\":").append(sw);
                sb.append(",\"h\":").append(sh);
                sb.append(",\"item\":");
                HostCoreRuntime.appendJsonString(sb, stack.isEmpty() ? "minecraft:air" : Mc264ServerState.itemId(stack));
                sb.append(",\"count\":").append(stack.isEmpty() ? 0 : stack.getCount());
                sb.append(",\"section\":").append(secOrd);
                sb.append(",\"container_slot\":").append(slot.getContainerSlot());
                sb.append(",\"flags\":").append(sFlags);
                sb.append(",\"max_stack\":").append(maxStack);
                sb.append(",\"eq_id\":").append(eqId);
                BundleContents bc = stack.isEmpty() ? null : stack.get(DataComponents.BUNDLE_CONTENTS);
                if (bc != null) {
                    sb.append(",\"bundle_size\":").append(bc.size());
                    sb.append(",\"bundle_selected\":").append(bc.getSelectedItemIndex());
                }
                sb.append('}');
            }
            sb.append(']');
            if (truncated) {
                sb.append(",\"slots_truncated\":true");
            }
            sb.append('}');
        } finally {
            Arrays.fill(WIDGETS_BY_INDEX, 0, sc, null);
        }
    }

    // -----------------------------------------------------------------------
    // MouseHandler Screen.mouse* redirect hooks (zero-tax when unsubscribed)
    // -----------------------------------------------------------------------

    /** Redirect target for {@code Screen.mouseClicked(MouseButtonEvent, boolean)} inside {@code MouseHandler.onButton}. */
    public static boolean onScreenMouseClicked(Screen screen, MouseButtonEvent event, boolean doubleClick) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.isScreenMouseHookActive() || event == null) {
            return screen.mouseClicked(event, doubleClick);
        }
        int button = InputDpiNormalizer.sdlButton(event.button());
        if (button < 0) {
            return screen.mouseClicked(event, doubleClick);
        }
        int mods = InputDpiNormalizer.sdlMods(event.modifiers());
        int flags = doubleClick ? MenuScreenCodec.EVENT_FLAG_DOUBLE_CLICK : 0;
        Minecraft mc = ad.clientInstance();
        boolean cancelled = dispatchLoop(
            ad, mc, screen, MenuScreenCodec.KIND_PRESS_PRE, button, mods, flags,
            event.x(), event.y(), 0.0, 0.0
        );
        if (cancelled || isScreenReplaced(mc, screen)) {
            return true;
        }
        return screen.mouseClicked(event, doubleClick);
    }

    /** Redirect target for {@code Screen.mouseReleased(MouseButtonEvent)} inside {@code MouseHandler.onButton}. */
    public static boolean onScreenMouseReleased(Screen screen, MouseButtonEvent event) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.isScreenMouseHookActive() || event == null) {
            return screen.mouseReleased(event);
        }
        int button = InputDpiNormalizer.sdlButton(event.button());
        if (button < 0) {
            return screen.mouseReleased(event);
        }
        int mods = InputDpiNormalizer.sdlMods(event.modifiers());
        Minecraft mc = ad.clientInstance();
        boolean cancelled = dispatchLoop(
            ad, mc, screen, MenuScreenCodec.KIND_RELEASE_PRE, button, mods, 0,
            event.x(), event.y(), 0.0, 0.0
        );
        if (cancelled || isScreenReplaced(mc, screen)) {
            return true;
        }
        return screen.mouseReleased(event);
    }

    /** Redirect target for {@code Screen.mouseDragged(MouseButtonEvent, double, double)} inside {@code MouseHandler.handleAccumulatedMovement}. */
    public static boolean onScreenMouseDragged(Screen screen, MouseButtonEvent event, double dx, double dy) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.isScreenMouseHookActive() || event == null) {
            return screen.mouseDragged(event, dx, dy);
        }
        int button = InputDpiNormalizer.sdlButton(event.button());
        if (button < 0) {
            return screen.mouseDragged(event, dx, dy);
        }
        Minecraft mc = ad.clientInstance();
        int mods = currentLiveMods(ad);
        boolean cancelled = dispatchLoop(
            ad, mc, screen, MenuScreenCodec.KIND_DRAG_PRE, button, mods, 0,
            event.x(), event.y(), dx, dy
        );
        if (cancelled || isScreenReplaced(mc, screen)) {
            return true;
        }
        return screen.mouseDragged(event, dx, dy);
    }

    /** Redirect target for {@code Screen.mouseScrolled(double, double, double, double)} inside {@code MouseHandler.onScroll}. */
    public static boolean onScreenMouseScrolled(Screen screen, double x, double y, double dx, double dy) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.isScreenMouseHookActive()) {
            return screen.mouseScrolled(x, y, dx, dy);
        }
        Minecraft mc = ad.clientInstance();
        int mods = currentLiveMods(ad);
        boolean preCancelled = dispatchLoop(
            ad, mc, screen, MenuScreenCodec.KIND_SCROLL_PRE, -1, mods, 0,
            x, y, dx, dy
        );
        if (preCancelled || isScreenReplaced(mc, screen)) {
            return true;
        }
        boolean handled = screen.mouseScrolled(x, y, dx, dy);
        if (isScreenReplaced(mc, screen)) {
            return handled;
        }
        int postFlags = handled ? MenuScreenCodec.EVENT_FLAG_CONSUMED : 0;
        boolean postCancelled = dispatchLoop(
            ad, mc, screen, MenuScreenCodec.KIND_SCROLL_POST, -1, currentLiveMods(ad), postFlags,
            x, y, dx, dy
        );
        return handled || postCancelled;
    }

    // -----------------------------------------------------------------------
    // MarrowScreen mouse event forwarding (when MouseHandler is head-vetoed)
    // -----------------------------------------------------------------------

    /** Dispatches {@code PRESS_PRE} or {@code RELEASE_PRE} while a {@link MarrowScreen} is active. */
    static boolean onMarrowScreenButton(Mc264Adapter ad, Minecraft mc, int button, int mods, boolean press) {
        if (ad == null || mc == null || mc.gui == null || mc.gui.overlay() != null) {
            return false;
        }
        Screen screen = mc.gui.screen();
        if (!MarrowScreen.isInstance(screen)) {
            return false;
        }
        Window win = mc.getWindow();
        double gx = (mc.mouseHandler != null && win != null) ? mc.mouseHandler.getScaledXPos(win) : 0.0;
        double gy = (mc.mouseHandler != null && win != null) ? mc.mouseHandler.getScaledYPos(win) : 0.0;
        marrowLastGuiX = gx;
        marrowLastGuiY = gy;
        marrowHasLastPos = true;
        int flags = 0;
        if (press) {
            long now = System.nanoTime();
            if (marrowLastClickButton == button && (now - marrowLastClickNanos) <= DOUBLE_CLICK_MS * 1_000_000L) {
                flags |= MenuScreenCodec.EVENT_FLAG_DOUBLE_CLICK;
            }
            marrowLastClickButton = button;
            marrowLastClickNanos = now;
            if (marrowDragButton < 0) {
                marrowDragButton = button;
            }
        } else if (marrowDragButton == button) {
            marrowDragButton = -1;
        }
        int kind = press ? MenuScreenCodec.KIND_PRESS_PRE : MenuScreenCodec.KIND_RELEASE_PRE;
        return dispatchLoop(ad, mc, screen, kind, button, mods, flags, gx, gy, 0.0, 0.0);
    }

    /** Dispatches {@code DRAG_PRE} when the cursor moves with a button held over a {@link MarrowScreen}. */
    static void onMarrowScreenMove(Mc264Adapter ad, Minecraft mc, double winX, double winY) {
        if (marrowDragButton < 0 || ad == null || mc == null || mc.gui == null || mc.gui.overlay() != null) {
            return;
        }
        Screen screen = mc.gui.screen();
        if (!MarrowScreen.isInstance(screen)) {
            resetMarrowScreenDrag();
            return;
        }
        Window win = mc.getWindow();
        if (win == null || win.getScreenWidth() <= 0 || win.getScreenHeight() <= 0) {
            return;
        }
        double gx = winX * (double) win.getGuiScaledWidth() / (double) win.getScreenWidth();
        double gy = winY * (double) win.getGuiScaledHeight() / (double) win.getScreenHeight();
        double dx = marrowHasLastPos ? (gx - marrowLastGuiX) : 0.0;
        double dy = marrowHasLastPos ? (gy - marrowLastGuiY) : 0.0;
        marrowLastGuiX = gx;
        marrowLastGuiY = gy;
        marrowHasLastPos = true;
        if (dx == 0.0 && dy == 0.0) {
            return;
        }
        dispatchLoop(ad, mc, screen, MenuScreenCodec.KIND_DRAG_PRE, marrowDragButton, currentLiveMods(ad), 0, gx, gy, dx, dy);
    }

    /** Dispatches {@code SCROLL_PRE} (or {@code SCROLL_POST} when {@code post == true}) over a {@link MarrowScreen}. */
    static boolean onMarrowScreenScroll(Mc264Adapter ad, Minecraft mc, double rawDx, double rawDy, boolean post, boolean consumed) {
        if (ad == null || mc == null || mc.gui == null || mc.gui.overlay() != null) {
            return false;
        }
        Screen screen = mc.gui.screen();
        if (!MarrowScreen.isInstance(screen)) {
            return false;
        }
        boolean discrete = mc.options != null && mc.options.discreteMouseScroll() != null
            && Boolean.TRUE.equals(mc.options.discreteMouseScroll().get());
        double sens = (mc.options != null && mc.options.mouseWheelSensitivity() != null)
            ? mc.options.mouseWheelSensitivity().get().doubleValue()
            : 1.0;
        double sdx = (discrete ? Math.signum(rawDx) : rawDx) * sens;
        double sdy = (discrete ? Math.signum(rawDy) : rawDy) * sens;
        Window win = mc.getWindow();
        double gx = (mc.mouseHandler != null && win != null) ? mc.mouseHandler.getScaledXPos(win) : 0.0;
        double gy = (mc.mouseHandler != null && win != null) ? mc.mouseHandler.getScaledYPos(win) : 0.0;
        int kind = post ? MenuScreenCodec.KIND_SCROLL_POST : MenuScreenCodec.KIND_SCROLL_PRE;
        int flags = (post && consumed) ? MenuScreenCodec.EVENT_FLAG_CONSUMED : 0;
        return dispatchLoop(ad, mc, screen, kind, -1, currentLiveMods(ad), flags, gx, gy, sdx, sdy);
    }

    private static boolean isScreenReplaced(Minecraft mc, Screen expected) {
        return mc != null && mc.gui != null && mc.gui.screen() != expected;
    }

    private static int currentLiveMods(Mc264Adapter ad) {
        int mods = ad.runtimeInstance().inputNormalizer().getKeyModsMask();
        if (InputConstants.isKeyDown(SDL_SCANCODE_LSHIFT) || InputConstants.isKeyDown(SDL_SCANCODE_RSHIFT)) {
            mods |= InputDpiNormalizer.MOD_SHIFT;
        }
        if (InputConstants.isKeyDown(SDL_SCANCODE_LCTRL) || InputConstants.isKeyDown(SDL_SCANCODE_RCTRL)) {
            mods |= InputDpiNormalizer.MOD_CTRL;
        }
        if (InputConstants.isKeyDown(SDL_SCANCODE_LALT) || InputConstants.isKeyDown(SDL_SCANCODE_RALT)) {
            mods |= InputDpiNormalizer.MOD_ALT;
        }
        if (InputConstants.isKeyDown(SDL_SCANCODE_LSUPER) || InputConstants.isKeyDown(SDL_SCANCODE_RSUPER)) {
            mods |= InputDpiNormalizer.MOD_SUPER;
        }
        return mods & InputDpiNormalizer.MOD_MASK;
    }

    private static void syncHostFrameForScreenMouse(Mc264Adapter ad, Minecraft mc, int mods, double gx, double gy) {
        ad.syncScreenAndInputForEvent(mc);
        OffHeapRegion frame = ad.runtimeInstance().hostFrame();
        if (frame == null || frame.address() == 0L) {
            return;
        }
        frame.putByte(InputDpiNormalizer.HF_KEY_MODS_MASK, (byte) InputDpiNormalizer.maskKeyMods(mods));
        if (mc != null && Double.isFinite(gx) && Double.isFinite(gy)) {
            Window win = mc.getWindow();
            if (win != null && win.getGuiScaledWidth() > 0 && win.getGuiScaledHeight() > 0) {
                float fx = (float) (gx * (double) win.getWidth() / (double) win.getGuiScaledWidth());
                float fy = (float) (gy * (double) win.getHeight() / (double) win.getGuiScaledHeight());
                frame.putFloat(HostAbi.HF_MOUSE_X, fx);
                frame.putFloat(HostAbi.HF_MOUSE_Y, fy);
            }
        }
    }

    private static boolean dispatchLoop(
        Mc264Adapter ad,
        Minecraft mc,
        Screen initialScreen,
        int kind,
        int button,
        int mods,
        int flags,
        double x,
        double y,
        double dx,
        double dy
    ) {
        if (inScreenMouseDispatch) {
            return false;
        }
        HostCoreRuntime rt = ad.runtimeInstance();
        boolean isContainer = initialScreen instanceof AbstractContainerScreen<?>;
        int initialCid = Integer.MIN_VALUE;
        if (initialScreen instanceof AbstractContainerScreen<?> acs && acs.getMenu() != null) {
            initialCid = acs.getMenu().containerId;
        }
        inScreenMouseDispatch = true;
        try {
            syncHostFrameForScreenMouse(ad, mc, mods, x, y);
            if (isContainer && mc != null) {
                ad.syncMenuMirrorNow(mc);
            }
            int out = rt.dispatchScreenMouse(kind, button, mods, flags, x, y, dx, dy);
            boolean cancelled = out > 0 && (out & HostAbi.OUT_CANCEL_EVENT) != 0;
            if (out >= 0) {
                rt.syncClientOutputs(out);
            }
            rt.drainClientCommands();
            int totalActions = 0;
            int executed = (isContainer && mc != null)
                ? ad.drainMenuActionsBounded(mc, Mc264Adapter.MENU_MAX_ACTIONS_PER_TICK)
                : 0;
            totalActions += executed;

            int iter = 0;
            int idleIters = 0;
            while (isContainer
                && mc != null
                && out > 0
                && (out & HostAbi.OUT_MENU_CONTINUE) != 0
                && iter < MenuScreenCodec.MENU_MAX_CONTINUE_ITERS
                && totalActions < Mc264Adapter.MENU_MAX_ACTIONS_PER_TICK) {
                if (isScreenReplaced(mc, initialScreen)) {
                    break;
                }
                AbstractContainerMenu curMenu = ((AbstractContainerScreen<?>) initialScreen).getMenu();
                if (curMenu == null || curMenu.containerId != initialCid) {
                    break;
                }
                if (executed == 0) {
                    idleIters++;
                    if (idleIters > MenuScreenCodec.MENU_MAX_IDLE_CONTINUE_ITERS) {
                        break;
                    }
                } else {
                    idleIters = 0;
                }
                iter++;
                ad.syncMenuMirrorNow(mc);
                int contFlags = (flags & MenuScreenCodec.EVENT_FLAG_DOUBLE_CLICK)
                    | (cancelled ? MenuScreenCodec.EVENT_FLAG_CONSUMED : 0);
                out = rt.dispatchScreenMouse(
                    MenuScreenCodec.KIND_MENU_CONTINUE, button, mods, contFlags, x, y, dx, dy
                );
                if (out > 0 && (out & HostAbi.OUT_CANCEL_EVENT) != 0) {
                    cancelled = true;
                }
                if (out >= 0) {
                    rt.syncClientOutputs(out);
                }
                rt.drainClientCommands();
                int rem = Mc264Adapter.MENU_MAX_ACTIONS_PER_TICK - totalActions;
                executed = rem > 0 ? ad.drainMenuActionsBounded(mc, rem) : 0;
                totalActions += executed;
            }
            return cancelled;
        } finally {
            inScreenMouseDispatch = false;
        }
    }
}
