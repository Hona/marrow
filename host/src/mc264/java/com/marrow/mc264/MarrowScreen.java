package com.marrow.mc264;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

/**
 * Vanilla {@link Screen} installed while a Marrow mod screen is open (both in-world and on
 * {@code TitleScreen} when {@code mc.level == null}).
 *
 * <p>Keeping a real {@code Screen} active on {@code Minecraft.gui} prevents vanilla
 * {@code MouseHandler} from re-grabbing the cursor on click, keeps camera look and world
 * attack/use/movement keybinds suppressed, releases held keys on open, preserves an optional
 * {@code parentScreen} for clean return-to-menu, supports pausing and vanilla menu backgrounds,
 * and suspends/resumes cleanly across vanilla child screens ({@code OptionsScreen},
 * {@code ConfirmLinkScreen}, {@code CreditsAndAttributionScreen}).
 */
final class MarrowScreen extends Screen {
    private final Mc264Adapter adapter;
    private Screen parentScreen;
    private final boolean pausesGame;
    private final boolean menuBackground;

    MarrowScreen(Mc264Adapter adapter) {
        this(adapter, null, false, false);
    }

    MarrowScreen(Mc264Adapter adapter, Screen parentScreen, boolean pausesGame, boolean menuBackground) {
        super(Component.empty());
        this.adapter = adapter;
        this.parentScreen = parentScreen instanceof MarrowScreen ? null : parentScreen;
        this.pausesGame = pausesGame;
        this.menuBackground = menuBackground;
    }

    /** Installs a {@code MarrowScreen} inside this client-only class so dedicated servers can verify {@link Mc264Adapter}. */
    static void open(Minecraft mc, Mc264Adapter adapter) {
        open(mc, adapter, null, false, false);
    }

    static void open(Minecraft mc, Mc264Adapter adapter, Screen parent, boolean pausesGame, boolean menuBackground) {
        Mc264Wearables.captureParentScreen(parent != null ? parent : mc.gui.screen());
        mc.gui.setScreen(new MarrowScreen(adapter, parent, pausesGame, menuBackground));
    }

    /** Closes the active {@code MarrowScreen}, restoring {@code parentScreen} (or a fresh {@link TitleScreen} when offline). */
    static boolean close(Minecraft mc) {
        Screen cur = mc.gui.screen();
        Screen parent = cur instanceof MarrowScreen ms ? ms.parentScreen : null;
        if (cur instanceof MarrowScreen ms) {
            ms.parentScreen = null;
        }
        if (parent != null) {
            mc.gui.setScreen(parent);
            return true;
        }
        if (mc.level == null) {
            mc.gui.setScreen(new TitleScreen());
            return true;
        }
        mc.gui.setScreen(null);
        return false;
    }

    /** Clears any retained {@code parentScreen} on disconnect/world unload so stale screens never leak. */
    static void clearParent(Minecraft mc) {
        if (mc != null && mc.gui != null && mc.gui.screen() instanceof MarrowScreen ms) {
            ms.parentScreen = null;
        }
    }

    static boolean isInstance(Object screen) {
        return screen instanceof MarrowScreen;
    }

    static boolean hasParent(Object screen) {
        return screen instanceof MarrowScreen ms && ms.parentScreen != null;
    }

    Screen parentScreen() {
        return parentScreen;
    }

    @Override
    public boolean isPauseScreen() {
        return pausesGame || (parentScreen != null && parentScreen.isPauseScreen());
    }

    @Override
    public boolean isInGameUi() {
        return this.minecraft != null && this.minecraft.level != null && !menuBackground;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        if (menuBackground || (this.minecraft != null && this.minecraft.level == null)) {
            super.extractBackground(graphics);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        Mc264ScreenHooks.applyRequestedCursor(graphics);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        Mc264ScreenHooks.onMarrowScreenFilesDrop(this.minecraft, adapter, this, paths);
    }

    @Override
    public void added() {
        super.added();
        adapter.onMarrowScreenAdded();
    }

    @Override
    public void removed() {
        super.removed();
        adapter.onMarrowScreenRemoved();
    }
}