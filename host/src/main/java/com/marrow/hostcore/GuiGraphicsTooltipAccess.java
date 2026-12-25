package com.marrow.hostcore;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.GuiGraphicsExtractor} by {@link Mc264Hooks} via
 * {@link ClassFileHooker#implementFieldAccessors} to inspect and clear {@code deferredTooltip}.
 */
public interface GuiGraphicsTooltipAccess {
    /** Returns the currently queued {@code GuiGraphicsExtractor.deferredTooltip} runnable, or {@code null}. */
    Runnable marrow$getDeferredTooltip();

    /** Replaces or clears ({@code null}) {@code GuiGraphicsExtractor.deferredTooltip}. */
    void marrow$setDeferredTooltip(Runnable runnable);
}
