package com.marrow.hostcore;

import java.util.List;
import java.util.Set;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.screens.inventory.AbstractContainerScreen} by
 * {@link Mc264Hooks} via {@code java.lang.classfile}.
 *
 * <p>Uses only JDK types so {@code host-core} and offline {@code ClassFile.verify}
 * remain free of {@code net.minecraft.*} dependencies and safe on dedicated servers.
 */
public interface ContainerScreenAccess {
    /** Returns {@code AbstractContainerScreen.leftPos} in logical GUI pixels. */
    int marrow$leftPos();

    /** Returns {@code AbstractContainerScreen.topPos} in logical GUI pixels. */
    int marrow$topPos();

    /** Returns {@code AbstractContainerScreen.imageWidth} in logical GUI pixels. */
    int marrow$imageWidth();

    /** Returns {@code AbstractContainerScreen.imageHeight} in logical GUI pixels. */
    int marrow$imageHeight();

    /** Returns {@code AbstractContainerScreen.slotGroups} ({@code List<SlotGroup>}). */
    List<?> marrow$slotGroups();

    /** Invokes {@code AbstractContainerScreen.getHoveredSlot()} ({@code SlotWidget} or {@code null}). */
    Object marrow$hoveredSlot();

    /** Invokes {@code AbstractContainerScreen.getFocusedSlotWidget()} ({@code SlotWidget} or {@code null}). */
    Object marrow$focusedSlot();

    /** Returns {@code AbstractContainerScreen.isQuickCrafting}. */
    boolean marrow$isQuickCrafting();

    /** Returns {@code AbstractContainerScreen.quickCraftingButton} ({@code 0} LMB, {@code 1} RMB, {@code 2} MMB). */
    int marrow$quickCraftingButton();

    /** Returns {@code AbstractContainerScreen.quickCraftSlots} ({@code Set<SlotWidget>}). */
    Set<?> marrow$quickCraftSlots();

    /** Invokes {@code AbstractContainerScreen.setQuickCrafting(boolean)}. */
    void marrow$setQuickCrafting(boolean value);

    /** Sets {@code AbstractContainerScreen.skipNextRelease}. */
    void marrow$setSkipNextRelease(boolean value);

    /**
     * Invokes {@code AbstractContainerScreen.slotClicked(SlotWidget, int, int, ContainerInput)}
     * virtually so subclass overrides such as {@code CreativeModeInventoryScreen.slotClicked} run.
     */
    void marrow$slotClicked(Object slotWidget, int slotId, int button, Object containerInput);

    /** Returns {@code AbstractContainerScreen.playerInventoryTitle} ({@code Component} or {@code null}). */
    Object marrow$playerInventoryTitle();
}
