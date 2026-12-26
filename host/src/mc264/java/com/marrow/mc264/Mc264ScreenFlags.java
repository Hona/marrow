package com.marrow.mc264;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;

/**
 * Client-only {@link Screen} and {@link EditBox} inspection helpers for {@link Mc264Adapter}.
 *
 * <p>Kept in its own class (listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES})
 * so the JVM can verify {@link Mc264Adapter} on a dedicated server without loading client UI
 * widget subclasses.
 */
final class Mc264ScreenFlags {
    static final int FLAG_PAUSE = 1 << 0;
    static final int FLAG_CONTAINER = 1 << 1;
    static final int FLAG_CREATIVE = 1 << 2;
    static final int FLAG_CREATIVE_SEARCH = 1 << 3;

    private static final int MAX_FOCUS_DEPTH = 8;

    private Mc264ScreenFlags() {}

    /** Computes the screen classification bitmask for the active client screen. */
    static int compute(Object screenObj, boolean vanillaOpen) {
        if (!(screenObj instanceof Screen screen)) {
            return 0;
        }
        int flags = 0;
        if (shouldSetPauseFlag(vanillaOpen, MarrowScreen.isInstance(screen), screen.isPauseScreen())) {
            flags |= FLAG_PAUSE;
        }
        boolean container = screen instanceof MenuAccess<?>;
        if (container) {
            flags |= FLAG_CONTAINER;
            if (hasFocusedTextInput(screen)) {
                flags |= FLAG_CREATIVE_SEARCH;
            }
        }
        if (screen instanceof CreativeModeInventoryScreen) {
            flags |= FLAG_CREATIVE;
        }
        return flags;
    }

    /**
     * Returns {@code true} when {@link #FLAG_PAUSE} should be published for the active screen,
     * covering both pausing vanilla screens and pausing {@link MarrowScreen}s (such as Mod Menu).
     */
    static boolean shouldSetPauseFlag(boolean vanillaOpen, boolean marrowScreen, boolean pauses) {
        return (vanillaOpen || marrowScreen) && pauses;
    }

    /** Returns {@code true} when Marrow may own SDL3 text input over {@code screenObj}. */
    static boolean allowsTextInput(Object screenObj) {
        return screenObj == null || MarrowScreen.isInstance(screenObj) || screenObj instanceof MenuAccess<?>;
    }

    /**
     * Returns {@code true} for a plain {@link ChatScreen} (excluding {@link InBedChatScreen},
     * which stays open after submitting chat).
     */
    static boolean isPlainChatScreen(Class<?> screenClass) {
        return screenClass != null
            && ChatScreen.class.isAssignableFrom(screenClass)
            && !InBedChatScreen.class.isAssignableFrom(screenClass);
    }

    static boolean isPlainChatScreen(Object screenObj) {
        return screenObj != null && isPlainChatScreen(screenObj.getClass());
    }

    /**
     * Releases focus from a focused vanilla {@link EditBox} on a container screen before Marrow
     * takes SDL3 text input ownership.
     *
     * <p>{@link EditBox#setFocused(boolean)} is a no-op when {@code canLoseFocus} is {@code false};
     * the parent container's focused pointer is only cleared when the box actually lost focus so
     * {@link #restoreVanillaEditBoxTextInput} can hand text input back on blur.
     */
    static void blurVanillaEditBoxForMarrow(Object screenObj) {
        if (!(screenObj instanceof Screen screen) || !(screenObj instanceof MenuAccess<?>)) {
            return;
        }
        ContainerEventHandler parent = screen;
        GuiEventListener cur = parent.getFocused();
        for (int depth = 0; depth < MAX_FOCUS_DEPTH && cur != null; depth++) {
            if (cur instanceof EditBox eb) {
                eb.setFocused(false);
                if (!eb.isFocused()) {
                    parent.setFocused(null);
                }
                return;
            }
            if (cur instanceof ContainerEventHandler nested) {
                parent = nested;
                cur = nested.getFocused();
            } else {
                return;
            }
        }
    }

    /**
     * Restores SDL3 text input ownership to a still-focused, editable vanilla {@link EditBox}
     * on a container screen after Marrow releases its own text input session.
     */
    static void restoreVanillaEditBoxTextInput(Minecraft mc, Object screenObj) {
        if (mc == null || !(screenObj instanceof Screen screen) || !(screenObj instanceof MenuAccess<?>)) {
            return;
        }
        EditBox eb = findFocusedEditBox(screen);
        if (eb != null && eb.capturesInput()) {
            mc.onTextInputFocusChange(eb, true);
        }
    }

    /**
     * Returns {@code true} when {@code screenObj} is an active {@link ContainerEventHandler} whose
     * focused descendant chain (up to {@link #MAX_FOCUS_DEPTH}) reaches an active widget that
     * currently captures text input via {@link GuiEventListener#capturesInput()} (in 26.4.1, only
     * {@link EditBox}, {@code MultiLineEditBox}, and {@code RecipeBookComponent} override it).
     *
     * <p>Mirrors {@link Screen#isInputCaptured()} without allocating a {@code ComponentPath}, and
     * stops at hidden or inactive {@link AbstractWidget} ancestors (such as a closed
     * {@code RecipeBookComponent} still holding a stale focused {@code searchBox}).
     */
    static boolean hasFocusedTextInput(Object screenObj) {
        if (!(screenObj instanceof ContainerEventHandler root)) {
            return false;
        }
        if (root instanceof AbstractWidget aw && !aw.isActive()) {
            return false;
        }
        GuiEventListener cur = root.getFocused();
        for (int depth = 0; depth < MAX_FOCUS_DEPTH && cur != null; depth++) {
            if (cur instanceof AbstractWidget aw && !aw.isActive()) {
                return false;
            }
            if (cur.capturesInput()) {
                return true;
            }
            if (cur instanceof ContainerEventHandler nested) {
                cur = nested.getFocused();
            } else {
                return false;
            }
        }
        return false;
    }

    private static EditBox findFocusedEditBox(ContainerEventHandler root) {
        GuiEventListener cur = root.getFocused();
        for (int depth = 0; depth < MAX_FOCUS_DEPTH && cur != null; depth++) {
            // Skip hidden/inactive intermediate containers (for example a RecipeBookComponent
            // hidden via setVisible(false) while still holding a stale focused searchBox).
            if (cur instanceof AbstractWidget aw && !aw.isActive()) {
                return null;
            }
            if (cur instanceof EditBox eb) {
                return eb;
            }
            if (cur instanceof ContainerEventHandler nested) {
                cur = nested.getFocused();
            } else {
                return null;
            }
        }
        return null;
    }
}
