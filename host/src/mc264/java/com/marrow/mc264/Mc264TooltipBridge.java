package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.GuiGraphicsTooltipAccess;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToIntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.BelowOrAboveWidgetTooltipPositioner;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import org.joml.Matrix3x2fStack;

/**
 * Client-only bridge for {@link HostAbi#HOOK_ITEM_TOOLTIP}, dynamic Marrow item display names,
 * embedded {@link ClientTooltipComponent} replay, same-frame {@code TooltipPlacement} capture,
 * container slot tooltip locking, {@code Ui.item_tooltip_lines}, and {@code Ui.tooltip_show_item}.
 *
 * <p>Never referenced from dedicated-server classes ({@code Mc264ItemComponents},
 * {@code MarrowItem}, {@code MarrowBlockItem}); listed in {@code DedicatedServerTest}'s
 * {@code CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264TooltipBridge implements HostQueryCodec.Handler, Mc264ItemComponents.DynamicNameResolver {
    private static final int MAX_NAME_CACHE = 256;
    private static final int MAX_PLACEMENTS = 64;
    private static final Component NO_NAME_OVERRIDE = Component.empty();
    private static final int[] LEGACY_RGB = {
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA,
        0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
        0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    };
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static volatile Mc264TooltipBridge activeInstance;

    private final ToIntFunction<ItemStack> metaInterner;
    private final HostCoreRuntime runtime;
    private final Mc264ItemComponents itemComponents;

    // Render-thread-only tooltip extraction state.
    private int screenExtractDepth;
    private int suppressHookDepth;
    private boolean inGetTooltipLines;
    private int activeMouseX;
    private int activeMouseY;
    private SlotScope activeSlot;
    private boolean emittingShowItem;
    private boolean emittingLockedTooltip;
    private boolean lockActiveAtFrameStart;
    private boolean lockedSlotEmittedThisFrame;

    private TooltipSession activeSession;
    private TooltipSession pendingSession;
    private int nextSlotTag = 1;

    private int curTooltipX;
    private int curTooltipY;
    private int curTooltipW;
    private int curTooltipH;
    private final Map<Integer, int[]> placements = new HashMap<>();
    private final IdentityHashMap<List<?>, int[]> zeroTrackers = new IdentityHashMap<>();

    // Slot tooltip lock state (render thread).
    private volatile boolean resetPending;
    private volatile boolean lockActive;
    private int lockContainerId = -1;
    private int lockSlotIndex = -1;
    private int lockAnchorX;
    private int lockAnchorY;
    private boolean lockUseSlotRect;
    private WeakReference<Screen> lockScreen;

    // One-shot Ui.tooltip_show_item request for the next screen extraction pass (or post-GUI over MarrowScreen).
    private ShowItemReq pendingShowItem;
    private boolean inPostGuiFlush;
    private GuiRenderState postGuiState;
    private GuiRenderer postGuiRenderer;
    private FeatureRenderDispatcher postGuiBoundFrd;

    // Per-frame dynamic item-name cache (cleared in endGuiFrame and reset).
    private final LinkedHashMap<NameKey, Component> nameCache =
        new LinkedHashMap<>(64, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override
            protected boolean removeEldestEntry(Map.Entry<NameKey, Component> eldest) {
                return size() > MAX_NAME_CACHE;
            }
        };

    private record NameKey(long itemHash, int metaId, int modBits) {}
    private record SlotScope(
        int containerId, int slotIndex, int x, int y, int w, int h,
        boolean keyboardFocus, boolean locked
    ) {}
    private record ShowItemReq(long itemHash, int metaId, int count, int x, int y) {}

    @FunctionalInterface
    interface PostGuiEmitter {
        void emit(ItemStack stack, int x, int y);
    }

    private static final class TooltipSession {
        final ItemStack stack;
        final long itemHash;
        final int metaId;
        final int count;
        final int flags;
        final int containerId;
        final int slotIndex;
        final int slotX;
        final int slotY;
        final int slotW;
        final int slotH;
        final int mouseX;
        final int mouseY;
        final byte kind;

        int suppressMask;
        final List<Component> afterTitleLines = new ArrayList<>();
        final List<Component> addedLines = new ArrayList<>();
        int totalLineBytes;
        final List<MarrowClientTooltipComponent> addedComponents = new ArrayList<>();
        final List<Integer> trackerTags = new ArrayList<>();
        int totalCompBytes;
        Component overrideName;

        TooltipSession(
            ItemStack stack, long itemHash, int metaId, int count, int flags,
            int containerId, int slotIndex, int slotX, int slotY, int slotW, int slotH,
            int mouseX, int mouseY, byte kind
        ) {
            this.stack = stack;
            this.itemHash = itemHash;
            this.metaId = metaId;
            this.count = count;
            this.flags = flags;
            this.containerId = containerId;
            this.slotIndex = slotIndex;
            this.slotX = slotX;
            this.slotY = slotY;
            this.slotW = slotW;
            this.slotH = slotH;
            this.mouseX = mouseX;
            this.mouseY = mouseY;
            this.kind = kind;
        }

        boolean isUnchanged() {
            return suppressMask == 0
                && afterTitleLines.isEmpty()
                && addedLines.isEmpty()
                && addedComponents.isEmpty()
                && trackerTags.isEmpty()
                && overrideName == null;
        }

        int componentCount() {
            return addedComponents.size() + trackerTags.size();
        }
    }

    Mc264TooltipBridge(Mc264Adapter adapter, HostCoreRuntime runtime, Mc264ItemComponents itemComponents) {
        this(adapter::internItemStackMeta, runtime, itemComponents);
    }

    Mc264TooltipBridge(
        ToIntFunction<ItemStack> metaInterner,
        HostCoreRuntime runtime,
        Mc264ItemComponents itemComponents
    ) {
        this.metaInterner = metaInterner;
        this.runtime = runtime;
        this.itemComponents = itemComponents;
    }

    /** Installs this bridge as the active client hook receiver and wires it into {@code itemComponents}. */
    void install() {
        activeInstance = this;
        itemComponents.setClientTooltipHandler(this);
        itemComponents.setDynamicNameResolver(this);
    }

    /** Clears all transient tooltip state, caches, and any active slot lock (for example on disconnect). */
    void reset() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getRunningThread() != null && Thread.currentThread() != mc.getRunningThread()) {
            lockActive = false;
            resetPending = true;
            return;
        }
        resetPending = false;
        clearLock();
        pendingSession = null;
        activeSession = null;
        activeSlot = null;
        pendingShowItem = null;
        placements.clear();
        zeroTrackers.clear();
        nameCache.clear();
        nextSlotTag = 1;
    }

    /** Called at the tail of {@code Mc264Adapter.onGuiExtract} after {@code onHud2d} completes. */
    static void endGuiFrame() {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        b.placements.clear();
        b.zeroTrackers.clear();
        b.pendingSession = null;
        b.nameCache.clear();
        b.nextSlotTag = 1;
    }

    private void clearLock() {
        lockActive = false;
        lockContainerId = -1;
        lockSlotIndex = -1;
        lockAnchorX = 0;
        lockAnchorY = 0;
        lockUseSlotRect = false;
        lockScreen = null;
    }

    private static boolean isClientRenderThread(Minecraft mc) {
        if (mc == null) {
            return false;
        }
        Thread rt = mc.getRunningThread();
        return rt != null && Thread.currentThread() == rt;
    }

    private static int modifierFlags(Minecraft mc) {
        int f = 0;
        if (mc.hasShiftDown()) {
            f |= HostQueryCodec.TT_FLAG_SHIFT;
        }
        if (mc.hasControlDown()) {
            f |= HostQueryCodec.TT_FLAG_CTRL;
        }
        if (mc.hasAltDown()) {
            f |= HostQueryCodec.TT_FLAG_ALT;
        }
        return f;
    }

    private void validateLock(Minecraft mc) {
        if (!lockActive) {
            return;
        }
        if (mc == null || mc.player == null || mc.gui == null) {
            clearLock();
            return;
        }
        Screen cur = mc.gui.screen();
        Screen expected = lockScreen != null ? lockScreen.get() : null;
        if (cur == null || cur != expected) {
            clearLock();
            return;
        }
        AbstractContainerMenu menu = mc.player.containerMenu;
        if (menu == null || menu.containerId != lockContainerId
            || lockSlotIndex < 0 || lockSlotIndex >= menu.slots.size()) {
            clearLock();
        }
    }

    // -----------------------------------------------------------------------
    // Bytecode hook entry points (Mc264Hooks, CLIENT_HOOKS only)
    // -----------------------------------------------------------------------

    /** Head hook on {@code Screen.init(int, int)}. Clears any active slot tooltip lock. */
    public static void onScreenInit(Screen screen) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        b.clearLock();
        b.pendingShowItem = null;
    }

    /** Head hook on {@code Screen.removed()} and {@code AbstractContainerScreen.removed()}. */
    public static void onScreenRemoved(Screen screen) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        b.clearLock();
        b.pendingShowItem = null;
    }

    /** Head hook on {@code Screen.extractRenderStateWithTooltipAndSubtitles(GuiGraphicsExtractor)}. */
    public static void onScreenExtractHead(Screen screen, GuiGraphicsExtractor gge) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        if (b.resetPending) {
            b.reset();
        }
        if (b.screenExtractDepth == 0) {
            b.placements.clear();
            b.zeroTrackers.clear();
            b.pendingSession = null;
            b.activeSlot = null;
            b.nextSlotTag = 1;
            b.lockedSlotEmittedThisFrame = false;
            b.validateLock(Minecraft.getInstance());
            b.lockActiveAtFrameStart = b.lockActive;
        }
        b.screenExtractDepth++;
        if (gge != null) {
            b.activeMouseX = gge.mouseX();
            b.activeMouseY = gge.mouseY();
        }
    }

    /** Exit (finally) hook on {@code Screen.extractRenderStateWithTooltipAndSubtitles}. */
    public static void onScreenExtractExit() {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        if (b.screenExtractDepth > 0) {
            b.screenExtractDepth--;
        }
        if (b.screenExtractDepth == 0) {
            b.pendingSession = null;
            b.activeSlot = null;
            b.emittingLockedTooltip = false;
            b.emittingShowItem = false;
        }
    }

    /**
     * Head-veto hook on {@code SlotWidget.extractTooltipForNextRenderPass(GuiGraphicsExtractor)}.
     * Returns {@code true} to skip vanilla's body (either suppressing a competing slot while locked,
     * or after emitting the pinned locked slot's tooltip directly).
     */
    public static boolean onSlotWidgetTooltipHead(SlotWidget widget, GuiGraphicsExtractor gge) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null || widget == null || gge == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        b.validateLock(mc);
        Slot slot = widget.slot();
        AbstractContainerMenu menu = mc != null && mc.player != null ? mc.player.containerMenu : null;
        int cid = menu != null ? menu.containerId : -1;
        int sidx = slot != null ? slot.index : -1;

        if (b.lockActive) {
            if (cid != b.lockContainerId || sidx != b.lockSlotIndex) {
                return true;
            }
            if (b.lockedSlotEmittedThisFrame) {
                return true;
            }
            if (slot == null || !slot.isActive() || !slot.hasItem()) {
                b.clearLock();
                b.activeSlot = new SlotScope(
                    cid, sidx, widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight(),
                    !widget.isHovered() && widget.isFocused(), false);
                return false;
            }
            if (gge instanceof GuiGraphicsTooltipAccess acc) {
                acc.marrow$setDeferredTooltip(null);
            }
            ItemStack stack = slot.getItem();
            SlotScope prev = b.activeSlot;
            b.activeSlot = new SlotScope(
                cid, sidx, widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight(),
                b.lockUseSlotRect, true);
            b.emittingLockedTooltip = true;
            try {
                List<Component> lines = Screen.getTooltipFromItem(mc, stack);
                Tooltip tip = Tooltip.createForItem(lines, stack);
                ClientTooltipPositioner pos = b.lockUseSlotRect
                    ? new BelowOrAboveWidgetTooltipPositioner(widget.getRectangle())
                    : DefaultTooltipPositioner.INSTANCE;
                gge.setTooltipForNextFrame(
                    mc.font,
                    tip.toCharSequence(mc),
                    tip.component(),
                    pos,
                    b.lockAnchorX,
                    b.lockAnchorY,
                    true,
                    tip.style(),
                    tip.linesBeforeExtraSpace(mc)
                );
                b.lockedSlotEmittedThisFrame = true;
            } finally {
                b.emittingLockedTooltip = false;
                b.activeSlot = prev;
                b.pendingSession = null;
            }
            return true;
        }

        b.activeSlot = new SlotScope(
            cid, sidx, widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight(),
            !widget.isHovered() && widget.isFocused(), false);
        b.activeMouseX = gge.mouseX();
        b.activeMouseY = gge.mouseY();
        return false;
    }

    /** Exit (finally) hook on {@code SlotWidget.extractTooltipForNextRenderPass}. */
    public static void onSlotWidgetTooltipExit() {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        b.activeSlot = null;
        b.pendingSession = null;
    }

    private boolean isRuntimeDispatchActive() {
        return runtime != null && (runtime.isInNativeDispatch() || runtime.isInHostCall());
    }

    int screenExtractDepth() {
        return screenExtractDepth;
    }

    boolean canDispatchTooltipLines() {
        return screenExtractDepth > 0
            && suppressHookDepth <= 0
            && !inGetTooltipLines
            && runtime != null
            && (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_TOOLTIP) != 0L
            && !isRuntimeDispatchActive();
    }

    /**
     * Head-override hook on {@code ItemStack.getTooltipLines(Item.TooltipContext, Player, TooltipFlag)}.
     * Returns {@code null} to let vanilla execute unchanged when inactive, off-thread, or unmodified.
     */
    public static List<Component> onGetTooltipLines(
        ItemStack stack,
        Item.TooltipContext ctx,
        Player player,
        TooltipFlag flag
    ) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null || !b.canDispatchTooltipLines()
            || stack == null || stack.isEmpty() || player == null || flag == null) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!isClientRenderThread(mc)) {
            return null;
        }
        return b.dispatchTooltipLines(stack, ctx, player, flag, modifierFlags(mc));
    }

    List<Component> dispatchTooltipLines(
        ItemStack stack,
        Item.TooltipContext ctx,
        Player player,
        TooltipFlag flag,
        int baseModFlags
    ) {
        if (!canDispatchTooltipLines() || stack == null || stack.isEmpty() || flag == null) {
            return null;
        }
        pendingSession = null;
        long itemHash = Mc264ItemComponents.hashOfItem(stack.getItem());
        if (itemHash == 0L) {
            return null;
        }
        int metaId = metaInterner.applyAsInt(stack);
        itemComponents.noteBundleSelection(metaId, stack);

        TooltipDisplay display = stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT);
        int flags = baseModFlags;
        if (flag.isAdvanced()) {
            flags |= HostQueryCodec.TT_FLAG_ADVANCED;
        }
        if (flag.isCreative()) {
            flags |= HostQueryCodec.TT_FLAG_CREATIVE;
        }
        if (display.hideTooltip()) {
            flags |= HostQueryCodec.TT_FLAG_HIDE_TOOLTIP;
        }
        SlotScope sc = activeSlot;
        int cid = -1;
        int sidx = -1;
        int sx = 0;
        int sy = 0;
        int sw = 0;
        int sh = 0;
        if (sc != null) {
            flags |= HostQueryCodec.TT_FLAG_FROM_SLOT_WIDGET;
            if (sc.keyboardFocus()) {
                flags |= HostQueryCodec.TT_FLAG_KEYBOARD_FOCUS;
            }
            if (sc.locked()) {
                flags |= HostQueryCodec.TT_FLAG_LOCKED;
            }
            cid = sc.containerId();
            sidx = sc.slotIndex();
            sx = sc.x();
            sy = sc.y();
            sw = sc.w();
            sh = sc.h();
        }
        if (emittingShowItem) {
            flags |= HostQueryCodec.TT_FLAG_SHOW_ITEM;
        }

        TooltipSession session = new TooltipSession(
            stack, itemHash, metaId, stack.getCount(), flags,
            cid, sidx, sx, sy, sw, sh,
            activeMouseX, activeMouseY,
            HostQueryCodec.TT_KIND_LINES
        );
        TooltipSession prev = activeSession;
        activeSession = session;
        suppressHookDepth++;
        try {
            runtime.dispatchItemTooltip(itemHash, stack.getCount(), metaId, flags);
        } finally {
            suppressHookDepth--;
            activeSession = prev;
        }

        if (session.isUnchanged()) {
            return null;
        }
        if ((session.suppressMask & HostQueryCodec.TT_SUPPRESS_ALL) != 0) {
            pendingSession = session;
            return new ArrayList<>();
        }

        List<Component> list;
        inGetTooltipLines = true;
        try {
            if (!flag.isCreative() && display.hideTooltip()) {
                list = new ArrayList<>(stack.getTooltipLines(ctx, player, flag));
            } else {
                TooltipDisplay eff = display;
                if ((session.suppressMask & HostQueryCodec.TT_SUPPRESS_CONTAINER) != 0) {
                    eff = eff.withHidden(DataComponents.CONTAINER, true);
                }
                if ((session.suppressMask & HostQueryCodec.TT_SUPPRESS_CONTAINER_LOOT) != 0) {
                    eff = eff.withHidden(DataComponents.CONTAINER_LOOT, true);
                }
                if ((session.suppressMask & HostQueryCodec.TT_SUPPRESS_LORE) != 0) {
                    eff = eff.withHidden(DataComponents.LORE, true);
                }
                list = new ArrayList<>();
                list.add(session.overrideName != null ? session.overrideName : stack.getStyledHoverName());
                stack.addDetailsToTooltip(ctx, eff, player, flag, list::add);
            }
        } finally {
            inGetTooltipLines = false;
        }

        if (!session.afterTitleLines.isEmpty()) {
            int ins = Math.min(1, list.size());
            list.addAll(ins, session.afterTitleLines);
        }
        if (!session.addedLines.isEmpty()) {
            list.addAll(session.addedLines);
        }
        if ((session.suppressMask & HostQueryCodec.TT_SUPPRESS_IMAGE) != 0
            || !session.addedComponents.isEmpty()
            || !session.trackerTags.isEmpty()) {
            pendingSession = session;
        }
        return list;
    }

    /** Head-override hook on {@code ItemStack.getTooltipImage()}. */
    public static Optional<TooltipComponent> onGetTooltipImage(ItemStack stack) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null || stack == null) {
            return null;
        }
        TooltipSession s = b.pendingSession;
        if (s != null && s.stack == stack
            && (s.suppressMask & (HostQueryCodec.TT_SUPPRESS_IMAGE | HostQueryCodec.TT_SUPPRESS_ALL)) != 0) {
            return Optional.empty();
        }
        return null;
    }

    /**
     * Head-veto hook on {@code GuiGraphicsExtractor.setTooltipForNextFrameInternal} (8-arg).
     * Blocks competing tooltips while a slot lock is active and attaches pending embedded
     * {@link MarrowClientTooltipComponent}s and zero-size trackers.
     */
    public static boolean onSetTooltipForNextFrameInternal(
        GuiGraphicsExtractor gge,
        Font font,
        List<ClientTooltipComponent> components,
        int x,
        int y,
        ClientTooltipPositioner positioner,
        Identifier style,
        boolean replace,
        int linesBeforeExtraSpace
    ) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null || gge == null || components == null) {
            return false;
        }
        TooltipSession s = b.pendingSession;
        b.pendingSession = null;

        if (b.lockActive && !b.emittingLockedTooltip && b.lockActiveAtFrameStart) {
            return true;
        }
        if (s == null) {
            return false;
        }
        if ((s.suppressMask & HostQueryCodec.TT_SUPPRESS_ALL) != 0) {
            return true;
        }
        List<ClientTooltipComponent> target = components;
        if (!s.addedComponents.isEmpty()) {
            try {
                target.addAll(s.addedComponents);
            } catch (UnsupportedOperationException ex) {
                if (gge instanceof GuiGraphicsTooltipAccess acc) {
                    if (acc.marrow$getDeferredTooltip() == null || replace) {
                        List<ClientTooltipComponent> copy = new ArrayList<>(components.size() + s.addedComponents.size());
                        copy.addAll(components);
                        copy.addAll(s.addedComponents);
                        b.recordZeroTrackers(copy, s);
                        acc.marrow$setDeferredTooltip(
                            () -> gge.tooltip(font, copy, x, y, positioner, style, linesBeforeExtraSpace));
                    }
                    return true;
                }
            }
        }
        if (!s.trackerTags.isEmpty()) {
            b.recordZeroTrackers(target, s);
        }
        return false;
    }

    private void recordZeroTrackers(List<?> list, TooltipSession s) {
        if (s.trackerTags.isEmpty()) {
            return;
        }
        int[] tags = new int[s.trackerTags.size()];
        for (int i = 0; i < tags.length; i++) {
            tags[i] = s.trackerTags.get(i).intValue();
        }
        zeroTrackers.put(list, tags);
    }

    /** Head hook on {@code GuiGraphicsExtractor.extractDeferredElements()}. */
    public static void onBeforeExtractDeferredElements(GuiGraphicsExtractor gge) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null || gge == null || b.inPostGuiFlush) {
            return;
        }
        if (b.lockActive && b.lockActiveAtFrameStart && !b.lockedSlotEmittedThisFrame) {
            if (gge instanceof GuiGraphicsTooltipAccess acc) {
                acc.marrow$setDeferredTooltip(null);
            }
            b.clearLock();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gui != null && MarrowScreen.isInstance(mc.gui.screen())) {
            // Defer to flushPostGuiShowItem so the tooltip renders above MRHI MarrowScreen panels.
            return;
        }
        ShowItemReq req = b.pendingShowItem;
        b.pendingShowItem = null;
        if (req != null && !b.lockActive) {
            boolean hasDeferred = (gge instanceof GuiGraphicsTooltipAccess acc)
                && acc.marrow$getDeferredTooltip() != null;
            if (!hasDeferred) {
                ItemStack stack = b.itemComponents.resolveStack(req.itemHash(), req.metaId());
                if (mc != null && mc.font != null && stack != null && !stack.isEmpty()) {
                    stack.setCount(Math.max(1, Math.min(req.count(), stack.getMaxStackSize())));
                    b.emittingShowItem = true;
                    try {
                        gge.setTooltipForNextFrame(mc.font, stack, req.x(), req.y());
                    } finally {
                        b.emittingShowItem = false;
                        b.pendingSession = null;
                    }
                }
            }
        }
    }

    boolean canFlushPostGuiShowItem() {
        return pendingShowItem != null
            && !lockActive
            && !resetPending
            && !inPostGuiFlush
            && !emittingShowItem
            && !isRuntimeDispatchActive();
    }

    /** Returns {@code true} when a {@code Ui.tooltip_show_item} request awaits post-GUI rendering over {@link MarrowScreen}. */
    static boolean hasPendingPostGuiShowItem(Minecraft mc) {
        Mc264TooltipBridge b = activeInstance;
        return b != null && b.canFlushPostGuiShowItem()
            && mc != null && mc.gui != null && MarrowScreen.isInstance(mc.gui.screen());
    }

    /**
     * Renders a queued {@code Ui.tooltip_show_item} tooltip after MRHI {@link MarrowScreen} UI
     * streams (and before {@code /screenshot} readback) so it draws on top of active mod screens.
     * Skips without consuming the queued request while re-entering or while a native dispatch is active.
     */
    static void flushPostGuiShowItem(Minecraft mc) {
        Mc264TooltipBridge b = activeInstance;
        if (b == null || mc == null || mc.gui == null || !MarrowScreen.isInstance(mc.gui.screen())
            || !isClientRenderThread(mc)) {
            return;
        }
        if (b.inPostGuiFlush || b.emittingShowItem || b.isRuntimeDispatchActive()) {
            return;
        }
        if (b.resetPending) {
            b.reset();
            return;
        }
        if (b.pendingShowItem == null) {
            return;
        }
        if (b.lockActive || mc.font == null || mc.gameRenderer == null) {
            b.pendingShowItem = null;
            return;
        }
        FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
        if (frd == null) {
            b.pendingShowItem = null;
            return;
        }
        b.flushPendingPostGuiShowItem((stack, x, y) -> {
            if (b.postGuiRenderer == null || b.postGuiBoundFrd != frd) {
                if (b.postGuiRenderer != null) {
                    b.postGuiRenderer.close();
                }
                b.postGuiState = new GuiRenderState();
                b.postGuiRenderer = new GuiRenderer(b.postGuiState, frd, List.of());
                b.postGuiBoundFrd = frd;
            }
            RenderSystem.backupProjectionMatrix();
            try {
                b.postGuiState.reset();
                GuiGraphicsExtractor gge = new GuiGraphicsExtractor(mc, b.postGuiState, x, y);
                gge.setTooltipForNextFrame(mc.font, stack, x, y);
                gge.extractDeferredElements();
                b.postGuiRenderer.render();
                b.postGuiRenderer.endFrame();
            } catch (RuntimeException ex) {
                if (b.postGuiState != null) {
                    b.postGuiState.reset();
                }
            } finally {
                RenderSystem.restoreProjectionMatrix();
            }
        });
    }

    /**
     * Pops and emits one queued {@code Ui.tooltip_show_item} request inside a scoped extraction
     * depth so {@link #onGetTooltipLines} dispatches {@link HostAbi#HOOK_ITEM_TOOLTIP} with
     * {@link HostQueryCodec#TT_FLAG_SHOW_ITEM} after {@code Screen.extractRenderState} has exited.
     */
    boolean flushPendingPostGuiShowItem(PostGuiEmitter emitter) {
        if (inPostGuiFlush || emittingShowItem || isRuntimeDispatchActive()) {
            return false;
        }
        if (resetPending) {
            reset();
            return false;
        }
        ShowItemReq req = pendingShowItem;
        pendingShowItem = null;
        if (req == null || lockActive || emitter == null) {
            return false;
        }
        ItemStack stack = itemComponents.resolveStack(req.itemHash(), req.metaId());
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        stack.setCount(Math.max(1, Math.min(req.count(), stack.getMaxStackSize())));
        int prevDepth = screenExtractDepth;
        int prevMouseX = activeMouseX;
        int prevMouseY = activeMouseY;
        SlotScope prevSlot = activeSlot;
        inPostGuiFlush = true;
        emittingShowItem = true;
        screenExtractDepth = prevDepth + 1;
        activeMouseX = req.x();
        activeMouseY = req.y();
        activeSlot = null;
        pendingSession = null;
        try {
            emitter.emit(stack, req.x(), req.y());
            return true;
        } finally {
            screenExtractDepth = prevDepth;
            activeMouseX = prevMouseX;
            activeMouseY = prevMouseY;
            activeSlot = prevSlot;
            emittingShowItem = false;
            inPostGuiFlush = false;
            pendingSession = null;
            if (prevDepth == 0) {
                zeroTrackers.clear();
            }
        }
    }

    /** Releases the lazily allocated post-GUI tooltip {@link GuiRenderer} on shutdown. */
    static void closePostGuiRenderer() {
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        if (b.postGuiRenderer != null) {
            b.postGuiRenderer.close();
            b.postGuiRenderer = null;
        }
        b.postGuiState = null;
        b.postGuiBoundFrd = null;
    }

    /**
     * Redirect hook replacing {@code TooltipRenderUtil.extractTooltipBackground} inside
     * {@code GuiGraphicsExtractor.tooltip} to capture the exact positioned content rectangle.
     */
    public static void onExtractTooltipBackground(
        GuiGraphicsExtractor gge,
        int x,
        int y,
        int w,
        int h,
        Identifier style,
        List<ClientTooltipComponent> components
    ) {
        TooltipRenderUtil.extractTooltipBackground(gge, x, y, w, h, style);
        Mc264TooltipBridge b = activeInstance;
        if (b == null) {
            return;
        }
        b.curTooltipX = x;
        b.curTooltipY = y;
        b.curTooltipW = w;
        b.curTooltipH = h;
        b.putPlacement(0, x, y, w, h, x, y, 0, 0);
        if (components != null) {
            int[] tags = b.zeroTrackers.remove(components);
            if (tags != null) {
                for (int tag : tags) {
                    b.putPlacement(tag, x, y, w, h, x, y, 0, 0);
                }
            }
        }
    }

    private void putPlacement(int tag, int tx, int ty, int tw, int th, int ix, int iy, int iw, int ih) {
        if (placements.size() >= MAX_PLACEMENTS && !placements.containsKey(Integer.valueOf(tag))) {
            return;
        }
        placements.put(Integer.valueOf(tag), new int[] { tx, ty, tw, th, ix, iy, iw, ih });
    }

    // -----------------------------------------------------------------------
    // Dynamic MarrowItem / MarrowBlockItem getName()
    // -----------------------------------------------------------------------

    @Override
    public Component resolve(ItemStack stack, long itemHash) {
        if (stack == null || stack.isEmpty() || itemHash == 0L) {
            return null;
        }
        if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_TOOLTIP) == 0L) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!isClientRenderThread(mc) || mc.player == null || mc.level == null) {
            return null;
        }
        if (resetPending) {
            reset();
        }
        int metaId = metaInterner.applyAsInt(stack);
        int mods = modifierFlags(mc);
        NameKey key = new NameKey(itemHash, metaId, mods);
        Component cached = nameCache.get(key);
        if (cached != null) {
            return cached == NO_NAME_OVERRIDE ? null : cached;
        }
        if (suppressHookDepth > 0) {
            return null;
        }
        TooltipSession session = new TooltipSession(
            stack, itemHash, metaId, stack.getCount(), mods,
            -1, -1, 0, 0, 0, 0,
            activeMouseX, activeMouseY,
            HostQueryCodec.TT_KIND_NAME
        );
        TooltipSession prev = activeSession;
        activeSession = session;
        suppressHookDepth++;
        try {
            runtime.dispatchItemTooltip(itemHash, stack.getCount(), metaId, mods);
        } finally {
            suppressHookDepth--;
            activeSession = prev;
        }
        Component out = session.overrideName;
        nameCache.put(key, out != null ? out : NO_NAME_OVERRIDE);
        return out;
    }

    // -----------------------------------------------------------------------
    // HostQueryCodec.Handler (ops 14..22)
    // -----------------------------------------------------------------------

    @Override
    public long handle(int op, byte[] in, byte[] out) {
        return switch (op) {
            case HostQueryCodec.OP_TOOLTIP_CONTEXT -> handleContext(in, out);
            case HostQueryCodec.OP_TOOLTIP_SUPPRESS -> handleSuppress(in, out);
            case HostQueryCodec.OP_TOOLTIP_ADD_LINE -> handleAddLine(in, out);
            case HostQueryCodec.OP_TOOLTIP_ADD_COMPONENT -> handleAddComponent(in, out);
            case HostQueryCodec.OP_TOOLTIP_SET_NAME -> handleSetName(in, out);
            case HostQueryCodec.OP_TOOLTIP_PLACED_RECT -> handlePlacedRect(in, out);
            case HostQueryCodec.OP_TOOLTIP_LOCK_SLOT -> handleLockSlot(in, out);
            case HostQueryCodec.OP_ITEM_TOOLTIP_LINES -> handleItemTooltipLines(in, out);
            case HostQueryCodec.OP_TOOLTIP_SHOW_ITEM -> handleShowItem(in, out);
            default -> HostQueryCodec.ERR_NOT_FOUND;
        };
    }

    private long handleContext(byte[] in, byte[] out) {
        TooltipSession s = activeSession;
        if (s == null || in.length != 0 || out.length < HostQueryCodec.TOOLTIP_CONTEXT_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        putLe64(out, 0, s.itemHash);
        putLe32(out, 8, s.metaId);
        putLe32(out, 12, s.count);
        putLe32(out, 16, s.flags & HostQueryCodec.TT_FLAG_MASK);
        putLe32(out, 20, s.containerId);
        putLe32(out, 24, s.slotIndex);
        putLe32(out, 28, s.slotX);
        putLe32(out, 32, s.slotY);
        putLe32(out, 36, s.slotW);
        putLe32(out, 40, s.slotH);
        putLe32(out, 44, s.mouseX);
        putLe32(out, 48, s.mouseY);
        out[52] = s.kind;
        out[53] = 0;
        putLe16(out, 54, 0);
        return HostQueryCodec.TOOLTIP_CONTEXT_BYTES;
    }

    private long handleSuppress(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        TooltipSession s = activeSession;
        int mask = le32(in, 0);
        if (s == null || s.kind != HostQueryCodec.TT_KIND_LINES
            || (mask & ~HostQueryCodec.TT_SUPPRESS_MASK) != 0) {
            out[0] = 0;
            return 1L;
        }
        s.suppressMask |= mask;
        out[0] = 1;
        return 1L;
    }

    private long handleAddLine(byte[] in, byte[] out) {
        if (in.length < 8 || out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        TooltipSession s = activeSession;
        int rgba = le32(in, 0);
        int flags = in[4] & 0xFF;
        int tlen = le16u(in, 6);
        if (s == null || s.kind != HostQueryCodec.TT_KIND_LINES
            || 8 + tlen != in.length
            || (flags & ~HostQueryCodec.TT_LINE_FLAG_MASK) != 0
            || tlen > HostQueryCodec.TOOLTIP_MAX_LINE_BYTES
            || (s.addedLines.size() + s.afterTitleLines.size()) >= HostQueryCodec.TOOLTIP_MAX_LINES
            || s.totalLineBytes + tlen > HostQueryCodec.TOOLTIP_MAX_TOTAL_LINE_BYTES) {
            out[0] = 0;
            return 1L;
        }
        String text = decodeUtf8Strict(in, 8, tlen);
        if (text == null) {
            out[0] = 0;
            return 1L;
        }
        Component comp = parseRichComponent(text, rgba, flags);
        if ((flags & HostQueryCodec.TT_LINE_AFTER_TITLE) != 0) {
            s.afterTitleLines.add(comp);
        } else {
            s.addedLines.add(comp);
        }
        s.totalLineBytes += tlen;
        out[0] = 1;
        return 1L;
    }

    private long handleAddComponent(byte[] in, byte[] out) {
        if (in.length < 8 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        TooltipSession s = activeSession;
        int w = le16u(in, 0);
        int h = le16u(in, 2);
        long clenL = Integer.toUnsignedLong(le32(in, 4));
        if (s == null || s.kind != HostQueryCodec.TT_KIND_LINES
            || 8L + clenL != in.length
            || w > HostQueryCodec.TOOLTIP_MAX_COMP_DIM
            || h > HostQueryCodec.TOOLTIP_MAX_COMP_DIM
            || clenL > HostQueryCodec.TOOLTIP_MAX_COMP_BYTES
            || s.componentCount() >= HostQueryCodec.TOOLTIP_MAX_COMPONENTS
            || s.totalCompBytes + clenL > HostQueryCodec.TOOLTIP_MAX_TOTAL_COMP_BYTES) {
            putLe32(out, 0, 0);
            return 4L;
        }
        int clen = (int) clenL;
        if (!validateTooltipCmds(in, 8, clen)) {
            putLe32(out, 0, 0);
            return 4L;
        }
        int tag = nextSlotTag;
        if (tag <= 0) {
            tag = 1;
        }
        nextSlotTag = tag + 1;
        if (w == 0 && h == 0 && clen == 0) {
            s.trackerTags.add(Integer.valueOf(tag));
        } else {
            byte[] copy = clen == 0 ? new byte[0] : Arrays.copyOfRange(in, 8, 8 + clen);
            s.addedComponents.add(new MarrowClientTooltipComponent(this, tag, w, h, copy));
            s.totalCompBytes += clen;
        }
        putLe32(out, 0, tag);
        return 4L;
    }

    private long handleSetName(byte[] in, byte[] out) {
        if (in.length < 8 || out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        TooltipSession s = activeSession;
        int rgba = le32(in, 0);
        int flags = in[4] & 0xFF;
        int tlen = le16u(in, 6);
        if (s == null || 8 + tlen != in.length
            || (flags & ~HostQueryCodec.TT_NAME_FLAG_MASK) != 0
            || tlen == 0 || tlen > HostQueryCodec.TOOLTIP_MAX_NAME_BYTES) {
            out[0] = 0;
            return 1L;
        }
        String text = decodeUtf8Strict(in, 8, tlen);
        if (text == null) {
            out[0] = 0;
            return 1L;
        }
        s.overrideName = parseRichComponent(text, rgba, flags);
        out[0] = 1;
        return 1L;
    }

    private long handlePlacedRect(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < HostQueryCodec.TOOLTIP_PLACEMENT_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int tag = le32(in, 0);
        int[] r = placements.get(Integer.valueOf(tag));
        if (r == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        for (int i = 0; i < 8; i++) {
            putLe32(out, i * 4, r[i]);
        }
        return HostQueryCodec.TOOLTIP_PLACEMENT_BYTES;
    }

    private long handleLockSlot(byte[] in, byte[] out) {
        if (in.length != HostQueryCodec.TOOLTIP_LOCK_REQ_BYTES || out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int cid = le32(in, 0);
        int sidx = le32(in, 4);
        int ax = le32(in, 8);
        int ay = le32(in, 12);
        boolean useRect = le32(in, 16) != 0;
        if (sidx < 0) {
            clearLock();
            out[0] = 1;
            return 1L;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!isClientRenderThread(mc) || mc.player == null || mc.gui == null || cid < 0) {
            out[0] = 0;
            return 1L;
        }
        Screen screen = mc.gui.screen();
        AbstractContainerMenu menu = mc.player.containerMenu;
        if (screen == null || menu == null || menu.containerId != cid || sidx >= menu.slots.size()) {
            out[0] = 0;
            return 1L;
        }
        lockActive = true;
        lockContainerId = cid;
        lockSlotIndex = sidx;
        lockAnchorX = ax;
        lockAnchorY = ay;
        lockUseSlotRect = useRect;
        lockScreen = new WeakReference<>(screen);
        out[0] = 1;
        return 1L;
    }

    private long handleItemTooltipLines(byte[] in, byte[] out) {
        if (in.length != 16 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long itemHash = le64(in, 0);
        int metaId = le32(in, 8);
        int reqMax = le32(in, 12);
        if (itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID || reqMax < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!isClientRenderThread(mc) || mc.options == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ItemStack stack = itemComponents.resolveStack(itemHash, metaId);
        if (stack == null || stack.isEmpty()) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        List<Component> lines;
        suppressHookDepth++;
        try {
            List<Component> raw = Screen.getTooltipFromItem(mc, stack);
            if (raw.isEmpty()) {
                lines = List.of(stack.getStyledHoverName());
            } else {
                lines = raw;
            }
        } finally {
            suppressHookDepth--;
        }
        int maxOut = Math.min(Math.min(reqMax, out.length - 4), HostQueryCodec.TOOLTIP_MAX_QUERY_BYTES);
        return encodeTooltipLinesResponse(lines, out, maxOut);
    }

    private long handleShowItem(byte[] in, byte[] out) {
        if (in.length != HostQueryCodec.TOOLTIP_SHOW_REQ_BYTES || out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long itemHash = le64(in, 0);
        int metaId = le32(in, 8);
        int count = le32(in, 12);
        int x = le32(in, 16);
        int y = le32(in, 20);
        // Reject re-entrant requests while emitting a show_item tooltip so a HOOK_ITEM_TOOLTIP
        // handler calling Ui.tooltip_show_item cannot loop within or across frames.
        if (itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID || count <= 0
            || emittingShowItem || inPostGuiFlush) {
            out[0] = 0;
            return 1L;
        }
        pendingShowItem = new ShowItemReq(itemHash, metaId, count, x, y);
        out[0] = 1;
        return 1L;
    }

    // -----------------------------------------------------------------------
    // Embedded ClientTooltipComponent with bounded command replay
    // -----------------------------------------------------------------------

    static final class MarrowClientTooltipComponent implements ClientTooltipComponent {
        private final Mc264TooltipBridge owner;
        private final int slotTag;
        private final int width;
        private final int height;
        private final byte[] cmds;

        MarrowClientTooltipComponent(Mc264TooltipBridge owner, int slotTag, int width, int height, byte[] cmds) {
            this.owner = owner;
            this.slotTag = slotTag;
            this.width = width;
            this.height = height;
            this.cmds = cmds;
        }

        @Override
        public int getWidth(Font font) {
            return width;
        }

        @Override
        public int getHeight(Font font) {
            return height;
        }

        @Override
        public void extractImage(Font font, int x, int y, int tooltipWidth, int tooltipHeight, GuiGraphicsExtractor gge) {
            if (owner != null) {
                owner.putPlacement(
                    slotTag,
                    owner.curTooltipX, owner.curTooltipY,
                    owner.curTooltipW > 0 ? owner.curTooltipW : tooltipWidth,
                    owner.curTooltipH > 0 ? owner.curTooltipH : tooltipHeight,
                    x, y, width, height
                );
            }
            if (cmds.length == 0 || gge == null) {
                return;
            }
            replayCmds(owner != null ? owner.itemComponents : null, font, gge, x, y, cmds);
        }
    }

    static void replayCmds(
        Mc264ItemComponents itemComponents,
        Font font,
        GuiGraphicsExtractor gge,
        int ox,
        int oy,
        byte[] cmds
    ) {
        int off = 0;
        int len = cmds.length;
        while (off < len) {
            int op = cmds[off] & 0xFF;
            switch (op) {
                case HostQueryCodec.TT_CMD_FILL -> {
                    int x = ox + le16s(cmds, off + 1);
                    int y = oy + le16s(cmds, off + 3);
                    int w = le16u(cmds, off + 5);
                    int h = le16u(cmds, off + 7);
                    int argb = rgbaToArgb(le32(cmds, off + 9));
                    if (w > 0 && h > 0) {
                        gge.fill(x, y, x + w, y + h, argb);
                    }
                    off += 13;
                }
                case HostQueryCodec.TT_CMD_BLIT_TEX -> {
                    int x = ox + le16s(cmds, off + 1);
                    int y = oy + le16s(cmds, off + 3);
                    int w = le16u(cmds, off + 5);
                    int h = le16u(cmds, off + 7);
                    float u = Float.intBitsToFloat(le32(cmds, off + 9));
                    float v = Float.intBitsToFloat(le32(cmds, off + 13));
                    int srcW = le16u(cmds, off + 17);
                    int srcH = le16u(cmds, off + 19);
                    int texW = le16u(cmds, off + 21);
                    int texH = le16u(cmds, off + 23);
                    int argb = rgbaToArgb(le32(cmds, off + 25));
                    int idLen = le16u(cmds, off + 29);
                    Identifier id = Identifier.tryParse(new String(cmds, off + 31, idLen, StandardCharsets.UTF_8));
                    if (id != null && w > 0 && h > 0 && texW > 0 && texH > 0) {
                        gge.blit(
                            GuiPipeline.TEXTURED, id, x, y, u, v, w, h,
                            srcW > 0 ? srcW : w, srcH > 0 ? srcH : h,
                            texW, texH, argb
                        );
                    }
                    off += 31 + idLen;
                }
                case HostQueryCodec.TT_CMD_BLIT_GPU_TEX -> {
                    int flags = cmds[off + 1] & 0xFF;
                    int x = ox + le16s(cmds, off + 2);
                    int y = oy + le16s(cmds, off + 4);
                    int w = le16u(cmds, off + 6);
                    int h = le16u(cmds, off + 8);
                    int texId = le32(cmds, off + 10);
                    float u0 = Float.intBitsToFloat(le32(cmds, off + 14));
                    float v0 = Float.intBitsToFloat(le32(cmds, off + 18));
                    float u1 = Float.intBitsToFloat(le32(cmds, off + 22));
                    float v1 = Float.intBitsToFloat(le32(cmds, off + 26));
                    int argb = rgbaToArgb(le32(cmds, off + 30));
                    if (w > 0 && h > 0 && texId > 0 && texId <= HostQueryCodec.GPU_STREAM_MAX_HANDLE) {
                        Mc264Adapter ad = Mc264Adapter.activeAdapter();
                        if (ad != null && ad.worldBridge() != null) {
                            long handle = HostQueryCodec.MRHI_NS_TEXTURE | Integer.toUnsignedLong(texId);
                            boolean linear = (flags & HostQueryCodec.TT_GPU_TEX_FLAG_LINEAR) != 0;
                            ad.worldBridge().blitGpuTex(
                                ad.clientInstance(), ad.hostRuntime(), gge, handle,
                                x, y, x + w, y + h, u0, v0, u1, v1, argb, linear
                            );
                        }
                    }
                    off += HostQueryCodec.TT_CMD_BLIT_GPU_TEX_BYTES;
                }
                case HostQueryCodec.TT_CMD_BLIT_SPRITE -> {
                    int x = ox + le16s(cmds, off + 1);
                    int y = oy + le16s(cmds, off + 3);
                    int w = le16u(cmds, off + 5);
                    int h = le16u(cmds, off + 7);
                    int argb = rgbaToArgb(le32(cmds, off + 9));
                    int idLen = le16u(cmds, off + 13);
                    Identifier id = Identifier.tryParse(new String(cmds, off + 15, idLen, StandardCharsets.UTF_8));
                    if (id != null && w > 0 && h > 0) {
                        gge.blitSprite(GuiPipeline.TEXTURED, id, x, y, w, h, argb);
                    }
                    off += 15 + idLen;
                }
                case HostQueryCodec.TT_CMD_ITEM -> {
                    int flags = cmds[off + 1] & 0xFF;
                    int x = ox + le16s(cmds, off + 2);
                    int y = oy + le16s(cmds, off + 4);
                    long itemHash = le64(cmds, off + 6);
                    int metaId = le32(cmds, off + 14);
                    int count = le32(cmds, off + 18);
                    int lblLen = le16u(cmds, off + 22);
                    if (itemComponents != null) {
                        ItemStack stack = itemComponents.resolveStack(itemHash, metaId);
                        if (stack != null && !stack.isEmpty()) {
                            int max = Math.max(1, stack.getMaxStackSize());
                            long ucount = Integer.toUnsignedLong(count);
                            stack.setCount((int) Math.max(1L, Math.min(ucount, max)));
                            gge.fakeItem(stack, x, y);
                            if ((flags & HostQueryCodec.TT_ITEM_DECORATIONS) != 0 && font != null) {
                                String lbl = null;
                                if (lblLen > 0) {
                                    lbl = new String(cmds, off + 24, lblLen, StandardCharsets.UTF_8);
                                } else if (ucount > max) {
                                    lbl = Long.toString(ucount);
                                }
                                gge.itemDecorations(font, stack, x, y, lbl);
                            }
                        }
                    }
                    off += 24 + lblLen;
                }
                case HostQueryCodec.TT_CMD_TEXT -> {
                    int flags = cmds[off + 1] & 0xFF;
                    int x = ox + le16s(cmds, off + 2);
                    int y = oy + le16s(cmds, off + 4);
                    float scale = Float.intBitsToFloat(le32(cmds, off + 6));
                    int rgba = le32(cmds, off + 10);
                    int tlen = le16u(cmds, off + 14);
                    if (font != null && tlen > 0) {
                        String raw = new String(cmds, off + 16, tlen, StandardCharsets.UTF_8);
                        int parseFlags = (flags & HostQueryCodec.TT_TEXT_TRANSLATABLE) != 0
                            ? HostQueryCodec.TT_LINE_TRANSLATABLE : 0;
                        Component comp = parseRichComponent(raw, 0, parseFlags);
                        int argb = rgba == 0 ? 0xFFFF_FFFF : rgbaToArgb(rgba);
                        boolean shadow = (flags & HostQueryCodec.TT_TEXT_SHADOW) != 0;
                        boolean centered = (flags & HostQueryCodec.TT_TEXT_CENTERED) != 0;
                        int dx = centered ? -(font.width(comp) / 2) : 0;
                        if (scale == 1.0f) {
                            gge.text(font, comp, x + dx, y, argb, shadow);
                        } else {
                            Matrix3x2fStack pose = gge.pose();
                            pose.pushMatrix();
                            pose.translate((float) x, (float) y);
                            pose.scale(scale, scale);
                            gge.text(font, comp, dx, 0, argb, shadow);
                            pose.popMatrix();
                        }
                    }
                    off += 16 + tlen;
                }
                default -> {
                    return;
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Pure validation, rich-text parsing, and tooltip-line encoding helpers
    // -----------------------------------------------------------------------

    /** Validates an encoded {@code Ui.tooltip_add_component} command slice. */
    static boolean validateTooltipCmds(byte[] buf, int start, int length) {
        if (buf == null || start < 0 || length < 0 || start + length > buf.length
            || length > HostQueryCodec.TOOLTIP_MAX_COMP_BYTES) {
            return false;
        }
        int off = start;
        int end = start + length;
        int count = 0;
        while (off < end) {
            if (count >= HostQueryCodec.TOOLTIP_MAX_COMP_CMDS) {
                return false;
            }
            int rem = end - off;
            int op = buf[off] & 0xFF;
            switch (op) {
                case HostQueryCodec.TT_CMD_FILL -> {
                    if (rem < 13) {
                        return false;
                    }
                    int w = le16u(buf, off + 5);
                    int h = le16u(buf, off + 7);
                    if (w > HostQueryCodec.TOOLTIP_MAX_COMP_DIM || h > HostQueryCodec.TOOLTIP_MAX_COMP_DIM) {
                        return false;
                    }
                    off += 13;
                }
                case HostQueryCodec.TT_CMD_BLIT_TEX -> {
                    if (rem < 31) {
                        return false;
                    }
                    int w = le16u(buf, off + 5);
                    int h = le16u(buf, off + 7);
                    float u = Float.intBitsToFloat(le32(buf, off + 9));
                    float v = Float.intBitsToFloat(le32(buf, off + 13));
                    int texW = le16u(buf, off + 21);
                    int texH = le16u(buf, off + 23);
                    int idLen = le16u(buf, off + 29);
                    if (w > HostQueryCodec.TOOLTIP_MAX_COMP_DIM || h > HostQueryCodec.TOOLTIP_MAX_COMP_DIM
                        || texW == 0 || texH == 0 || !Float.isFinite(u) || !Float.isFinite(v)
                        || idLen == 0 || idLen > HostQueryCodec.TOOLTIP_MAX_ID_BYTES || idLen > rem - 31) {
                        return false;
                    }
                    String id = decodeUtf8Strict(buf, off + 31, idLen);
                    if (id == null || Identifier.tryParse(id) == null) {
                        return false;
                    }
                    off += 31 + idLen;
                }
                case HostQueryCodec.TT_CMD_BLIT_SPRITE -> {
                    if (rem < 15) {
                        return false;
                    }
                    int w = le16u(buf, off + 5);
                    int h = le16u(buf, off + 7);
                    int idLen = le16u(buf, off + 13);
                    if (w > HostQueryCodec.TOOLTIP_MAX_COMP_DIM || h > HostQueryCodec.TOOLTIP_MAX_COMP_DIM
                        || idLen == 0 || idLen > HostQueryCodec.TOOLTIP_MAX_ID_BYTES || idLen > rem - 15) {
                        return false;
                    }
                    String id = decodeUtf8Strict(buf, off + 15, idLen);
                    if (id == null || Identifier.tryParse(id) == null) {
                        return false;
                    }
                    off += 15 + idLen;
                }
                case HostQueryCodec.TT_CMD_ITEM -> {
                    if (rem < 24) {
                        return false;
                    }
                    int flags = buf[off + 1] & 0xFF;
                    long itemHash = le64(buf, off + 6);
                    int metaId = le32(buf, off + 14);
                    int cnt = le32(buf, off + 18);
                    int lblLen = le16u(buf, off + 22);
                    if ((flags & ~HostQueryCodec.TT_ITEM_FLAG_MASK) != 0
                        || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID || cnt == 0
                        || lblLen > HostQueryCodec.TOOLTIP_MAX_ITEM_LABEL_BYTES || lblLen > rem - 24) {
                        return false;
                    }
                    if (lblLen > 0 && decodeUtf8Strict(buf, off + 24, lblLen) == null) {
                        return false;
                    }
                    off += 24 + lblLen;
                }
                case HostQueryCodec.TT_CMD_TEXT -> {
                    if (rem < 16) {
                        return false;
                    }
                    int flags = buf[off + 1] & 0xFF;
                    float scale = Float.intBitsToFloat(le32(buf, off + 6));
                    int tlen = le16u(buf, off + 14);
                    if ((flags & ~HostQueryCodec.TT_TEXT_FLAG_MASK) != 0
                        || !Float.isFinite(scale)
                        || scale < HostQueryCodec.TOOLTIP_TEXT_SCALE_MIN
                        || scale > HostQueryCodec.TOOLTIP_TEXT_SCALE_MAX
                        || tlen > HostQueryCodec.TOOLTIP_MAX_LINE_BYTES || tlen > rem - 16) {
                        return false;
                    }
                    if (tlen > 0 && decodeUtf8Strict(buf, off + 16, tlen) == null) {
                        return false;
                    }
                    off += 16 + tlen;
                }
                case HostQueryCodec.TT_CMD_BLIT_GPU_TEX -> {
                    if (rem < HostQueryCodec.TT_CMD_BLIT_GPU_TEX_BYTES) {
                        return false;
                    }
                    int flags = buf[off + 1] & 0xFF;
                    int w = le16u(buf, off + 6);
                    int h = le16u(buf, off + 8);
                    int texId = le32(buf, off + 10);
                    float u0 = Float.intBitsToFloat(le32(buf, off + 14));
                    float v0 = Float.intBitsToFloat(le32(buf, off + 18));
                    float u1 = Float.intBitsToFloat(le32(buf, off + 22));
                    float v1 = Float.intBitsToFloat(le32(buf, off + 26));
                    if ((flags & ~HostQueryCodec.TT_GPU_TEX_FLAG_MASK) != 0
                        || w > HostQueryCodec.TOOLTIP_MAX_COMP_DIM
                        || h > HostQueryCodec.TOOLTIP_MAX_COMP_DIM
                        || texId <= 0 || texId > HostQueryCodec.GPU_STREAM_MAX_HANDLE
                        || !Float.isFinite(u0) || u0 < 0.0f || u0 > 1.0f
                        || !Float.isFinite(v0) || v0 < 0.0f || v0 > 1.0f
                        || !Float.isFinite(u1) || u1 < 0.0f || u1 > 1.0f
                        || !Float.isFinite(v1) || v1 < 0.0f || v1 > 1.0f) {
                        return false;
                    }
                    off += HostQueryCodec.TT_CMD_BLIT_GPU_TEX_BYTES;
                }
                default -> {
                    return false;
                }
            }
            count++;
        }
        return true;
    }

    /**
     * Parses a tooltip line or dynamic name with optional {@code 0xRRGGBBAA} base color
     * ({@code 0} inherits default), {@code TT_STYLE_*} flags, {@code TT_LINE_TRANSLATABLE},
     * legacy {@code §0..§f} / {@code §k..§o} / {@code §r} codes, and {@code §#RRGGBB} hex colors.
     */
    static Component parseRichComponent(String text, int rgba, int flags) {
        Style base = Style.EMPTY;
        if (rgba != 0) {
            base = base.withColor((rgba >>> 8) & 0x00FF_FFFF);
        }
        if ((flags & HostQueryCodec.TT_STYLE_BOLD) != 0) {
            base = base.withBold(Boolean.TRUE);
        }
        if ((flags & HostQueryCodec.TT_STYLE_ITALIC) != 0) {
            base = base.withItalic(Boolean.TRUE);
        }
        if ((flags & HostQueryCodec.TT_STYLE_UNDERLINE) != 0) {
            base = base.withUnderlined(Boolean.TRUE);
        }
        if ((flags & HostQueryCodec.TT_STYLE_STRIKETHROUGH) != 0) {
            base = base.withStrikethrough(Boolean.TRUE);
        }
        if ((flags & HostQueryCodec.TT_STYLE_OBFUSCATED) != 0) {
            base = base.withObfuscated(Boolean.TRUE);
        }
        if ((flags & HostQueryCodec.TT_LINE_TRANSLATABLE) != 0) {
            return Component.translatable(text).withStyle(base);
        }
        if (text.isEmpty()) {
            return Component.empty();
        }
        if (text.indexOf('\u00A7') < 0) {
            return Component.literal(text).withStyle(base);
        }
        MutableComponent root = Component.empty();
        Style cur = base;
        StringBuilder sb = new StringBuilder(text.length());
        int n = text.length();
        int i = 0;
        while (i < n) {
            char ch = text.charAt(i);
            if (ch == '\u00A7' && i + 1 < n) {
                char code = Character.toLowerCase(text.charAt(i + 1));
                if (code == '#' && i + 8 <= n) {
                    int rgb = parseHex6(text, i + 2);
                    if (rgb >= 0) {
                        flushSpan(root, sb, cur);
                        cur = Style.EMPTY.withColor(rgb);
                        i += 8;
                        continue;
                    }
                }
                int colorIdx = hexDigit(code);
                if (colorIdx >= 0) {
                    flushSpan(root, sb, cur);
                    cur = Style.EMPTY.withColor(LEGACY_RGB[colorIdx]);
                    i += 2;
                    continue;
                }
                Style next = switch (code) {
                    case 'k' -> cur.withObfuscated(Boolean.TRUE);
                    case 'l' -> cur.withBold(Boolean.TRUE);
                    case 'm' -> cur.withStrikethrough(Boolean.TRUE);
                    case 'n' -> cur.withUnderlined(Boolean.TRUE);
                    case 'o' -> cur.withItalic(Boolean.TRUE);
                    case 'r' -> base;
                    default -> null;
                };
                if (next != null) {
                    flushSpan(root, sb, cur);
                    cur = next;
                    i += 2;
                    continue;
                }
            }
            sb.append(ch);
            i++;
        }
        flushSpan(root, sb, cur);
        return root;
    }

    private static void flushSpan(MutableComponent root, StringBuilder sb, Style style) {
        if (sb.length() == 0) {
            return;
        }
        root.append(Component.literal(sb.toString()).withStyle(style));
        sb.setLength(0);
    }

    /**
     * Encodes {@code lines} into {@code out} as {@code full_len: u32} followed by up to
     * {@code maxOut} bytes of the {@code Ui.item_tooltip_lines} stream (4-byte header + complete
     * line records). Returns {@code 4 + copied}.
     */
    static long encodeTooltipLinesResponse(List<Component> lines, byte[] out, int maxOut) {
        byte[] full = new byte[HostQueryCodec.TOOLTIP_MAX_QUERY_BYTES];
        int fullPos = 4;
        int fullCount = 0;
        int fullFlags = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (fullCount >= HostQueryCodec.TOOLTIP_MAX_QUERY_LINES) {
                fullFlags |= HostQueryCodec.TT_LINES_TRUNCATED;
                break;
            }
            Component line = lines.get(i);
            int[] primary = new int[] { -1, 0 };
            String encoded = flattenComponent(line, primary);
            byte[] utf8 = truncateUtf8(encoded.getBytes(StandardCharsets.UTF_8), HostQueryCodec.TOOLTIP_MAX_LINE_BYTES);
            if (fullPos + 8 + utf8.length > full.length) {
                fullFlags |= HostQueryCodec.TT_LINES_TRUNCATED;
                break;
            }
            int rgba = primary[0] >= 0 ? ((primary[0] & 0x00FF_FFFF) << 8) | 0xFF : 0;
            putLe32(full, fullPos, rgba);
            full[fullPos + 4] = (byte) (primary[1] & HostQueryCodec.TT_STYLE_MASK);
            full[fullPos + 5] = 0;
            putLe16(full, fullPos + 6, utf8.length);
            System.arraycopy(utf8, 0, full, fullPos + 8, utf8.length);
            fullPos += 8 + utf8.length;
            fullCount++;
        }
        putLe16(full, 0, fullCount);
        putLe16(full, 2, fullFlags);

        putLe32(out, 0, fullPos);
        if (maxOut < 4) {
            return 4L;
        }
        if (maxOut >= fullPos) {
            System.arraycopy(full, 0, out, 4, fullPos);
            return 4L + fullPos;
        }
        int off = 4;
        int kept = 0;
        int flags = fullFlags;
        while (kept < fullCount) {
            int tlen = le16u(full, off + 6);
            int next = off + 8 + tlen;
            if (next > maxOut) {
                flags |= HostQueryCodec.TT_LINES_TRUNCATED;
                break;
            }
            System.arraycopy(full, off, out, 4 + off, next - off);
            off = next;
            kept++;
        }
        putLe16(out, 4, kept);
        putLe16(out, 6, flags);
        return 4L + off;
    }

    private static String flattenComponent(Component comp, int[] primaryOut) {
        if (comp == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean[] seenFirst = new boolean[1];
        int[] prevColor = new int[] { -1 };
        int[] prevStyle = new int[] { 0 };
        comp.visitWithoutResult((style, text) -> {
            if (text == null || text.isEmpty()) {
                return Optional.empty();
            }
            TextColor tc = style.getColor();
            int rgb = tc != null ? (tc.getValue() & 0x00FF_FFFF) : -1;
            int sf = styleBits(style);
            if (!seenFirst[0]) {
                seenFirst[0] = true;
                primaryOut[0] = rgb;
                primaryOut[1] = sf;
                prevColor[0] = rgb;
                prevStyle[0] = sf;
            } else if (rgb != prevColor[0] || sf != prevStyle[0]) {
                if (rgb != prevColor[0] || (prevStyle[0] & ~sf) != 0) {
                    if (rgb < 0) {
                        sb.append("\u00A7r");
                    } else {
                        appendColorCode(sb, rgb);
                    }
                    appendStyleCodes(sb, sf);
                } else {
                    appendStyleCodes(sb, sf & ~prevStyle[0]);
                }
                prevColor[0] = rgb;
                prevStyle[0] = sf;
            }
            sb.append(text);
            return sb.length() >= HostQueryCodec.TOOLTIP_MAX_LINE_BYTES
                ? Optional.of(Unit.INSTANCE) : Optional.empty();
        }, Style.EMPTY);
        if (!seenFirst[0]) {
            Style st = comp.getStyle();
            TextColor tc = st.getColor();
            primaryOut[0] = tc != null ? (tc.getValue() & 0x00FF_FFFF) : -1;
            primaryOut[1] = styleBits(st);
        }
        return sb.toString();
    }

    private static int styleBits(Style s) {
        int f = 0;
        if (s.isBold()) {
            f |= HostQueryCodec.TT_STYLE_BOLD;
        }
        if (s.isItalic()) {
            f |= HostQueryCodec.TT_STYLE_ITALIC;
        }
        if (s.isUnderlined()) {
            f |= HostQueryCodec.TT_STYLE_UNDERLINE;
        }
        if (s.isStrikethrough()) {
            f |= HostQueryCodec.TT_STYLE_STRIKETHROUGH;
        }
        if (s.isObfuscated()) {
            f |= HostQueryCodec.TT_STYLE_OBFUSCATED;
        }
        return f;
    }

    private static void appendColorCode(StringBuilder sb, int rgb) {
        for (int i = 0; i < LEGACY_RGB.length; i++) {
            if (LEGACY_RGB[i] == rgb) {
                sb.append('\u00A7').append(Character.toLowerCase(HEX[i]));
                return;
            }
        }
        sb.append("\u00A7#");
        for (int shift = 20; shift >= 0; shift -= 4) {
            sb.append(HEX[(rgb >>> shift) & 0xF]);
        }
    }

    private static void appendStyleCodes(StringBuilder sb, int sf) {
        if ((sf & HostQueryCodec.TT_STYLE_OBFUSCATED) != 0) {
            sb.append("\u00A7k");
        }
        if ((sf & HostQueryCodec.TT_STYLE_BOLD) != 0) {
            sb.append("\u00A7l");
        }
        if ((sf & HostQueryCodec.TT_STYLE_STRIKETHROUGH) != 0) {
            sb.append("\u00A7m");
        }
        if ((sf & HostQueryCodec.TT_STYLE_UNDERLINE) != 0) {
            sb.append("\u00A7n");
        }
        if ((sf & HostQueryCodec.TT_STYLE_ITALIC) != 0) {
            sb.append("\u00A7o");
        }
    }

    private static byte[] truncateUtf8(byte[] utf8, int maxBytes) {
        if (utf8.length <= maxBytes) {
            return utf8;
        }
        int end = maxBytes;
        while (end > 0 && (utf8[end] & 0xC0) == 0x80) {
            end--;
        }
        return Arrays.copyOf(utf8, end);
    }

    private static String decodeUtf8Strict(byte[] buf, int off, int len) {
        if (len == 0) {
            return "";
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, off, len))
                .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | (rgba >>> 8);
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return 10 + (c - 'a');
        }
        if (c >= 'A' && c <= 'F') {
            return 10 + (c - 'A');
        }
        return -1;
    }

    private static int parseHex6(String s, int off) {
        int v = 0;
        for (int i = 0; i < 6; i++) {
            int d = hexDigit(s.charAt(off + i));
            if (d < 0) {
                return -1;
            }
            v = (v << 4) | d;
        }
        return v;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static int le16s(byte[] d, int i) {
        return (short) le16u(d, i);
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFF_FFFFL) | ((le32(d, i + 4) & 0xFFFF_FFFFL) << 32);
    }

    private static void putLe16(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putLe32(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
        d[i + 2] = (byte) ((v >>> 16) & 0xFF);
        d[i + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putLe64(byte[] d, int i, long v) {
        putLe32(d, i, (int) v);
        putLe32(d, i + 4, (int) (v >>> 32));
    }
}
