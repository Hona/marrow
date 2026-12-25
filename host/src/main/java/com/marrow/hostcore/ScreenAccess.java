package com.marrow.hostcore;

/**
 * Zero-reflection accessor injected onto {@code net.minecraft.client.gui.screens.Screen}
 * by {@link Mc264Hooks} for declarative vanilla menu widget injection and rebuilds.
 */
public interface ScreenAccess {
    /** Calls {@code Screen.addRenderableWidget((GuiEventListener) widget)}. */
    void marrow$addRenderableWidget(Object widget);

    /** Calls {@code Screen.removeWidget((GuiEventListener) widget)}. */
    void marrow$removeWidget(Object widget);

    /** Calls {@code Screen.rebuildWidgets()}. */
    void marrow$rebuildWidgets();
}