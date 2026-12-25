package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ContainerScreenAccess;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

/**
 * Client-only static ({@code MTTP}) and dynamic ({@code Ui.hovered_tooltip} /
 * {@code Ui.add_tooltip_line}) item tooltip bridge for Minecraft {@code 26.4.1}.
 *
 * <p>Never mutates {@link DataComponents#LORE}, so annotated items keep stacking with freshly
 * crafted stacks. Static lines are pre-built once at registration/hot-swap time and are safe to
 * read from background creative search-tree threads. Dynamic lines are strictly scoped to the
 * client render thread inside {@code Gui.extractRenderState} and are only appended when the
 * rendered stack matches the exact item, components, and count of the published target.
 */
public final class Mc264ItemTooltips {
    private static final Component[] EMPTY_COMPONENTS = new Component[0];
    private static final int MENU_MAX_SLOTS = 256;
    private static final Object STATIC_LOCK = new Object();

    // Copy-on-write identity map so ItemStack.addDetailsToTooltip reads lock-free with zero alloc.
    private static volatile boolean hasStaticTooltips;
    private static volatile Map<Item, Component[]> staticTooltips = Map.of();

    // Render-thread-only dynamic tooltip capture and injection state.
    private static volatile boolean inGuiExtract;
    private static volatile boolean dynamicCaptureEnabled;
    private static volatile Thread renderThread;
    private static ItemStack frameStack;
    private static boolean frameAdvanced;
    private static boolean frameCreative;

    private static long nextSeq;
    private static long lastPublishedSeq;
    private static ItemStack lastPublishedStack;
    private static int lastPublishedCount;
    private static int lastPublishedSlot = -1;
    private static int lastPublishedFlags;
    private static WeakReference<Screen> lastPublishedScreen;

    private static volatile Component[] activeDynamicLines = EMPTY_COMPONENTS;
    private static ItemStack activeDynamicStack;
    private static int activeDynamicCount;
    private static long activeDynamicSeq;
    private static int lastQueryLen;
    private static long lastQueryHash;

    private static byte[] targetBuf;
    private static byte[] queryBuf;

    private Mc264ItemTooltips() {}

    /** Builds a styled {@link Component} for a static {@code MTTP} or dynamic {@code MTL1} tooltip line. */
    static Component buildComponent(String text, int colorRgb, int flags, boolean translatable) {
        if (text == null || (!translatable && text.isEmpty())) {
            return CommonComponents.EMPTY;
        }
        Style style = Style.EMPTY;
        if ((flags & HudBridgeCodec.TOOLTIP_LINE_HAS_COLOR) != 0 || colorRgb != 0) {
            style = style.withColor(colorRgb & HudBridgeCodec.TOOLTIP_COLOR_MAX);
        } else {
            style = style.withColor(ChatFormatting.GRAY);
        }
        if ((flags & HudBridgeCodec.TOOLTIP_LINE_ITALIC) != 0) {
            style = style.withItalic(Boolean.TRUE);
        }
        if ((flags & HudBridgeCodec.TOOLTIP_LINE_BOLD) != 0) {
            style = style.withBold(Boolean.TRUE);
        }
        if ((flags & HudBridgeCodec.TOOLTIP_LINE_UNDERLINED) != 0) {
            style = style.withUnderlined(Boolean.TRUE);
        }
        if ((flags & HudBridgeCodec.TOOLTIP_LINE_STRIKETHROUGH) != 0) {
            style = style.withStrikethrough(Boolean.TRUE);
        }
        MutableComponent comp = translatable ? Component.translatable(text) : Component.literal(text);
        return comp.setStyle(style);
    }

    /** Installs or removes pre-built static {@code MTTP} tooltip lines for {@code item}. */
    static void setStaticTooltips(Item item, List<McntDefs.ItemTooltipLine> lines) {
        if (item == null) {
            return;
        }
        boolean empty = lines == null || lines.isEmpty();
        Component[] built = null;
        if (!empty) {
            int n = Math.min(lines.size(), McntDefs.MAX_ITEM_TOOLTIP_LINES);
            built = new Component[n];
            for (int i = 0; i < n; i++) {
                McntDefs.ItemTooltipLine ln = lines.get(i);
                built[i] = buildComponent(ln.key(), ln.colorRgb(), ln.flags(), true);
            }
        }
        synchronized (STATIC_LOCK) {
            Map<Item, Component[]> cur = staticTooltips;
            if (empty && !cur.containsKey(item)) {
                return;
            }
            IdentityHashMap<Item, Component[]> next = new IdentityHashMap<>(cur.size() + 1);
            next.putAll(cur);
            if (empty) {
                next.remove(item);
            } else {
                next.put(item, built);
            }
            if (next.isEmpty()) {
                staticTooltips = Map.of();
                hasStaticTooltips = false;
            } else {
                staticTooltips = Collections.unmodifiableMap(next);
                hasStaticTooltips = true;
            }
        }
    }

    /** Clears all registered static {@code MTTP} tooltip lines (used on full registry rebuild). */
    static void clearStaticTooltips() {
        synchronized (STATIC_LOCK) {
            staticTooltips = Map.of();
            hasStaticTooltips = false;
        }
    }

    /** Returns an immutable snapshot of the current static tooltip map for append-swap rollback. */
    static Map<Item, Component[]> snapshotStaticTooltips() {
        return staticTooltips;
    }

    /** Restores a snapshot previously returned by {@link #snapshotStaticTooltips()}. */
    static void restoreStaticTooltips(Map<Item, Component[]> snapshot) {
        synchronized (STATIC_LOCK) {
            if (snapshot == null || snapshot.isEmpty()) {
                staticTooltips = Map.of();
                hasStaticTooltips = false;
            } else {
                IdentityHashMap<Item, Component[]> copy = new IdentityHashMap<>(snapshot.size());
                copy.putAll(snapshot);
                staticTooltips = Collections.unmodifiableMap(copy);
                hasStaticTooltips = true;
            }
        }
    }

    /** Head hook on {@code Gui.extractRenderState(DeltaTracker, boolean, boolean)}. */
    public static void onGuiExtractHead() {
        renderThread = Thread.currentThread();
        frameStack = null;
        frameAdvanced = false;
        frameCreative = false;
        inGuiExtract = true;
    }

    /** Marks the end of {@code Gui.extractRenderState} before dispatching {@code HOOK_HUD_2D}. */
    static void endGuiExtract() {
        inGuiExtract = false;
    }

    /**
     * Hook right after {@code Item.appendHoverText} inside {@code ItemStack.addDetailsToTooltip}.
     * Appends pre-built static {@code MTTP} translation-key lines in lock-free, zero-allocation
     * fashion (including on background creative search-tree threads).
     */
    public static void onAfterAppendHoverText(
        ItemStack stack,
        TooltipDisplay display,
        TooltipFlag flag,
        Consumer<Component> builder
    ) {
        if (!hasStaticTooltips || stack == null || stack.isEmpty() || builder == null) {
            return;
        }
        if (display != null && display.hideTooltip() && (flag == null || !flag.isCreative())) {
            return;
        }
        Component[] lines = staticTooltips.get(stack.getItem());
        if (lines == null) {
            return;
        }
        for (int i = 0; i < lines.length; i++) {
            builder.accept(lines[i]);
        }
    }

    /**
     * Hook right before {@code TooltipFlag.isAdvanced()} inside {@code ItemStack.addDetailsToTooltip}.
     * Records the hovered stack for {@code Ui.hovered_tooltip} and injects active per-frame dynamic
     * lines for the matching stack on the client render thread only.
     */
    public static void onBeforeAdvancedTooltip(
        ItemStack stack,
        TooltipDisplay display,
        TooltipFlag flag,
        Consumer<Component> builder
    ) {
        if (!inGuiExtract) {
            return;
        }
        Component[] dyn = activeDynamicLines;
        boolean capture = dynamicCaptureEnabled;
        if (!capture && dyn.length == 0) {
            return;
        }
        if (Thread.currentThread() != renderThread || stack == null || stack.isEmpty() || builder == null) {
            return;
        }
        if (display != null && display.hideTooltip() && (flag == null || !flag.isCreative())) {
            return;
        }
        if (capture) {
            frameStack = stack;
            frameAdvanced = flag != null && flag.isAdvanced();
            frameCreative = flag != null && flag.isCreative();
        }
        if (dyn.length == 0) {
            return;
        }
        ItemStack bound = activeDynamicStack;
        if (bound != null
            && activeDynamicCount == stack.getCount()
            && ItemStack.isSameItemSameComponents(bound, stack)) {
            for (int i = 0; i < dyn.length; i++) {
                builder.accept(dyn[i]);
            }
        }
    }

    /**
     * Publishes the hovered tooltip target captured during {@code Gui.extractRenderState} to the
     * {@code MHD1} HUD mirror ring when it changes. Returns {@code true} when an active target is
     * currently synced for the upcoming {@code HOOK_HUD_2D} dispatch.
     */
    static boolean syncTargetBeforeHud(Mc264Adapter adapter, Minecraft mc, HostCoreRuntime runtime) {
        inGuiExtract = false;
        ItemStack hovered = frameStack;
        boolean adv = frameAdvanced;
        boolean creative = frameCreative;
        frameStack = null;
        frameAdvanced = false;
        frameCreative = false;

        boolean active = runtime != null
            && runtime.isHudMirrorActive()
            && (runtime.activeHooksMask() & HostAbi.HOOK_HUD_2D) != 0L;
        dynamicCaptureEnabled = active;
        Screen screen = (mc != null && mc.gui != null) ? mc.gui.screen() : null;
        if (!active || screen == null || hovered == null || hovered.isEmpty()) {
            clearAndPublish(runtime);
            return false;
        }

        int slot = resolveHoveredSlot(mc, screen, hovered);
        int flags = 0;
        if (mc.hasShiftDown()) {
            flags |= HudBridgeCodec.TOOLTIP_CTX_SHIFT;
        }
        if (mc.hasControlDown()) {
            flags |= HudBridgeCodec.TOOLTIP_CTX_CTRL;
        }
        if (mc.hasAltDown()) {
            flags |= HudBridgeCodec.TOOLTIP_CTX_ALT;
        }
        if (adv) {
            flags |= HudBridgeCodec.TOOLTIP_CTX_ADVANCED;
        }
        if (creative) {
            flags |= HudBridgeCodec.TOOLTIP_CTX_CREATIVE;
        }
        if (hovered.has(DataComponents.CUSTOM_DATA)) {
            flags |= HudBridgeCodec.TOOLTIP_CTX_HAS_CUSTOM_DATA;
        }

        int count = hovered.getCount();
        Screen prevScreen = lastPublishedScreen != null ? lastPublishedScreen.get() : null;
        if (lastPublishedSeq != 0L
            && prevScreen == screen
            && lastPublishedSlot == slot
            && lastPublishedFlags == flags
            && lastPublishedCount == count
            && lastPublishedStack != null
            && ItemStack.isSameItemSameComponents(lastPublishedStack, hovered)) {
            return true;
        }

        Identifier id = BuiltInRegistries.ITEM.getKey(hovered.getItem());
        if (id == null) {
            clearAndPublish(runtime);
            return false;
        }
        long itemHash = Xxh64.hash(id.toString());
        long nsHash = Xxh64.hash(id.getNamespace());
        if (itemHash == 0L) {
            clearAndPublish(runtime);
            return false;
        }
        int maxDamage = Math.max(0, hovered.getMaxDamage());
        int damage = maxDamage > 0 ? Math.max(0, hovered.getDamageValue()) : 0;
        int metaId = adapter != null
            ? adapter.internItemStackMeta(hovered)
            : ComponentInternBridge.META_ID_EMPTY;

        long seq = ++nextSeq;
        if (seq == 0L) {
            seq = ++nextSeq;
        }
        byte[] buf = ensureTargetBuf();
        int len = HudBridgeCodec.encodeTooltipTarget(
            buf, 0, seq, itemHash, nsHash, count, damage, maxDamage, metaId, slot, flags
        );
        if (len != HudBridgeCodec.MHD1_TOOLTIP_TARGET_BYTES || !runtime.publishHudMirrorRecord(buf, 0, len)) {
            clearActiveDynamic();
            return false;
        }
        lastPublishedSeq = seq;
        lastPublishedStack = hovered.copy();
        lastPublishedCount = count;
        lastPublishedSlot = slot;
        lastPublishedFlags = flags;
        lastPublishedScreen = new WeakReference<>(screen);
        return true;
    }

    /**
     * Pulls the packed {@code MTL1} dynamic tooltip lines produced during the just-completed
     * {@code HOOK_HUD_2D} dispatch via {@link HostCoreRuntime#QUERY_TOOLTIP_LINES}.
     */
    static void pullLinesAfterHud(HostCoreRuntime runtime, boolean hadTarget) {
        if (!hadTarget || runtime == null || lastPublishedSeq == 0L || lastPublishedStack == null) {
            clearActiveDynamic();
            return;
        }
        if (queryBuf == null) {
            queryBuf = new byte[HudBridgeCodec.MTL1_MAX_BYTES];
        }
        int len = runtime.queryInto(HostCoreRuntime.QUERY_TOOLTIP_LINES, 0L, queryBuf);
        if (len <= 0) {
            clearActiveDynamic();
            return;
        }
        long hash = Xxh64.hash(queryBuf, 0, len, 0L);
        if (len == lastQueryLen
            && hash == lastQueryHash
            && activeDynamicSeq == lastPublishedSeq
            && activeDynamicLines.length > 0) {
            return;
        }
        applyDecodedPacket(queryBuf, len, hash, lastPublishedSeq, lastPublishedStack, lastPublishedCount);
    }

    /** Decodes and installs an {@code MTL1} payload bound to {@code (expectedSeq, boundStack, boundCount)}. */
    static boolean applyDecodedPacket(
        byte[] raw,
        int len,
        long hash,
        long expectedSeq,
        ItemStack boundStack,
        int boundCount
    ) {
        HudBridgeCodec.TooltipLinesPacket pkt = HudBridgeCodec.decodeTooltipLines(raw, 0, len);
        if (pkt == null || pkt.targetSeq() != expectedSeq || pkt.lines().isEmpty() || boundStack == null || boundStack.isEmpty()) {
            clearActiveDynamic();
            return false;
        }
        List<HudBridgeCodec.TooltipLine> src = pkt.lines();
        Component[] built = new Component[src.size()];
        for (int i = 0; i < src.size(); i++) {
            HudBridgeCodec.TooltipLine ln = src.get(i);
            built[i] = buildComponent(ln.text(), ln.colorRgb(), ln.flags(), ln.isTranslatable());
        }
        activeDynamicStack = boundStack;
        activeDynamicCount = boundCount;
        activeDynamicSeq = expectedSeq;
        lastQueryLen = len;
        lastQueryHash = hash;
        activeDynamicLines = built;
        return true;
    }

    /** Clears dynamic tooltip state when {@code HOOK_HUD_2D} is skipped (for example F1 HUD hide). */
    static void onHudSkipped(HostCoreRuntime runtime) {
        inGuiExtract = false;
        frameStack = null;
        frameAdvanced = false;
        frameCreative = false;
        dynamicCaptureEnabled = false;
        clearAndPublish(runtime);
    }

    /** Resets all dynamic tooltip state on disconnect without touching registered static {@code MTTP} lines. */
    static void reset() {
        inGuiExtract = false;
        dynamicCaptureEnabled = false;
        frameStack = null;
        frameAdvanced = false;
        frameCreative = false;
        clearPublishedLocal();
        clearActiveDynamic();
    }

    private static int resolveHoveredSlot(Minecraft mc, Screen screen, ItemStack hovered) {
        if (!(screen instanceof AbstractContainerScreen<?> acs) || !(screen instanceof ContainerScreenAccess access)) {
            return -1;
        }
        AbstractContainerMenu menu = acs.getMenu();
        if (menu == null || menu.slots == null) {
            return -1;
        }
        int sc = Math.min(menu.slots.size(), MENU_MAX_SLOTS);
        int idx = matchSlotWidget(menu, sc, access.marrow$hoveredSlot(), hovered);
        if (idx >= 0) {
            return idx;
        }
        InputType lastInput = mc.getLastInputType();
        if (lastInput != null && lastInput.isKeyboard()) {
            return matchSlotWidget(menu, sc, access.marrow$focusedSlot(), hovered);
        }
        return -1;
    }

    private static int matchSlotWidget(AbstractContainerMenu menu, int slotCount, Object widgetObj, ItemStack hovered) {
        if (!(widgetObj instanceof SlotWidget sw)) {
            return -1;
        }
        Slot slot = sw.slot();
        if (slot == null) {
            return -1;
        }
        int idx = slot.index;
        if (idx < 0 || idx >= slotCount || menu.slots.get(idx) != slot) {
            return -1;
        }
        ItemStack slotStack = slot.getItem();
        if (slotStack == hovered) {
            return idx;
        }
        if (slotStack != null && !slotStack.isEmpty()
            && slotStack.getCount() == hovered.getCount()
            && ItemStack.isSameItemSameComponents(slotStack, hovered)) {
            return idx;
        }
        return -1;
    }

    private static void clearAndPublish(HostCoreRuntime runtime) {
        clearActiveDynamic();
        if (lastPublishedSeq != 0L) {
            if (runtime != null && runtime.isHudMirrorActive()) {
                byte[] buf = ensureTargetBuf();
                int len = HudBridgeCodec.encodeTooltipTargetClear(buf, 0);
                if (len == HudBridgeCodec.MHD1_TOOLTIP_TARGET_BYTES && !runtime.publishHudMirrorRecord(buf, 0, len)) {
                    // Keep lastPublishedSeq non-zero so the next frame retries publishing the clear sentinel.
                    lastPublishedStack = null;
                    lastPublishedScreen = null;
                    return;
                }
            }
            clearPublishedLocal();
        }
    }

    private static void clearPublishedLocal() {
        lastPublishedSeq = 0L;
        lastPublishedStack = null;
        lastPublishedCount = 0;
        lastPublishedSlot = -1;
        lastPublishedFlags = 0;
        lastPublishedScreen = null;
    }

    private static void clearActiveDynamic() {
        activeDynamicLines = EMPTY_COMPONENTS;
        activeDynamicStack = null;
        activeDynamicCount = 0;
        activeDynamicSeq = 0L;
        lastQueryLen = 0;
        lastQueryHash = 0L;
    }

    private static byte[] ensureTargetBuf() {
        if (targetBuf == null) {
            targetBuf = new byte[HudBridgeCodec.MHD1_TOOLTIP_TARGET_BYTES];
        }
        return targetBuf;
    }
}
