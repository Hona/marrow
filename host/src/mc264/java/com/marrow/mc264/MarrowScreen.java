package com.marrow.mc264;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Transparent, non-pausing vanilla {@link Screen} installed while a Marrow mod screen is open.
 *
 * <p>Keeping a real {@code Screen} active on {@code Minecraft.gui} prevents vanilla
 * {@code MouseHandler} from re-grabbing the cursor on click, keeps camera look and world
 * attack/use/movement keybinds suppressed, releases held keys on open, and still lets global
 * shortcuts (such as screenshot and fullscreen) work. All rendering happens in Marrow's
 * {@code MRHI} {@code PIPE_UI48} pass, and Escape is handled by the active mod / runtime.
 */
final class MarrowScreen extends Screen {
    private final Mc264Adapter adapter;

    MarrowScreen(Mc264Adapter adapter) {
        super(Component.empty());
        this.adapter = adapter;
    }

    /** Installs a {@code MarrowScreen} inside this client-only class so dedicated servers can verify {@link Mc264Adapter}. */
    static void open(Minecraft mc, Mc264Adapter adapter) {
        mc.gui.setScreen(new MarrowScreen(adapter));
    }

    static void close(Minecraft mc) {
        mc.gui.setScreen(null);
    }

    static boolean isInstance(Object screen) {
        return screen instanceof MarrowScreen;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean isInGameUi() {
        return true;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        // Marrow mod screens draw their own backdrop in PIPE_UI48.
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        // Marrow mod screens render through MRHI in onGuiExtract.
    }

    @Override
    public void removed() {
        super.removed();
        adapter.onMarrowScreenRemoved();
    }
}
