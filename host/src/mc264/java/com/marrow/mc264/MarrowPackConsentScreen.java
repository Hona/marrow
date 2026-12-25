package com.marrow.mc264;

import com.marrow.hostcore.PackSyncCodec;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Native Minecraft {@code 26.4.1} pre-world consent and progress {@link Screen} for
 * {@code marrow:pack_sync}.
 *
 * <p>Follows {@code DESIGN_BIBLE.md}: neutral deepslate palette, {@code 0px} corners with stepped
 * 1-pixel notched outer corners, 2-pixel raised panel bevel, a single recessed scrollable
 * {@link ObjectSelectionList} well with flat borderless rows (no rounded cards), native beveled
 * vanilla {@link Button} and {@link Checkbox} controls, and hard 1-pixel drop shadows.
 *
 * <p>Client-only: registered in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class MarrowPackConsentScreen extends Screen {
    // Neutral deepslate palette (site/docs/specs/DESIGN_BIBLE.md).
    private static final int COL_OUTLINE = 0xFF060606;
    private static final int COL_PANEL = 0xFF222222;
    private static final int COL_PANEL_TL = 0xFF3E3E3E;
    private static final int COL_PANEL_BR = 0xFF121212;
    private static final int COL_WELL = 0xFF141414;
    private static final int COL_WELL_TL = 0xFF090909;
    private static final int COL_WELL_BR = 0xFF383838;
    private static final int COL_ROW_ALT = 0xFF181818;
    private static final int COL_ROW_HOVER = 0xFF282828;
    private static final int COL_ROW_SEL = 0xFF303030;
    private static final int COL_BORDER_IDLE = 0xFF4A4A4A;
    private static final int COL_CRIMSON = 0xFFB81D34;
    private static final int COL_CRIMSON_HI = 0xFFD9364E;
    private static final int COL_INK = 0xFFF2F2EF;
    private static final int COL_INK_SEC = 0xFFB5B5B0;
    private static final int COL_INK_MUTED = 0xFF80807C;
    private static final int COL_OK = 0xFF6BD586;
    private static final int COL_WARN = 0xFFF2CF76;
    private static final int COL_WARN_BG = 0xFF2B2312;
    private static final int COL_ERR = 0xFFF17471;
    private static final int COL_ERR_BG = 0xFF2B1416;

    private static final int PAD = 10;
    private static final int ROW_HEIGHT = 26;
    private static final int BTN_HEIGHT = 20;
    private static final int BTN_GAP = 6;
    private static final int PROGRESS_BAR_H = 12;
    private static final String ALWAYS_TRUST_TOOLTIP_TEXT =
        "Auto-join this server when the exact registry pack and permissions match.";
    static final String SOURCE_WARNING_LINE_1 =
        "WARNING: Server-sent source compiles and runs native code on this PC.";
    static final String SOURCE_WARNING_LINE_2 =
        "Pre-alpha Blood is NOT a hard sandbox. Join only if you trust this server.";
    static final String SOURCE_CONSENT_LABEL =
        "I trust this server to compile and run native code (this join only)";

    /** Screen lifecycle mode. */
    public enum Mode {
        PLANNING,
        PROMPT,
        SYNCING,
        ERROR;

        /**
         * Returns {@code true} when the screen's custom progress bar should be drawn.
         * Hidden while a vanilla overlay (such as {@code LoadingOverlay}) is active so
         * only one progress bar appears during resource-pack reload.
         */
        boolean showsProgressBar(boolean overlayActive) {
            return !overlayActive && (this == PLANNING || this == SYNCING);
        }

        /**
         * Returns {@code true} when interactive button tooltips may be shown.
         * Suppressed while an overlay is active or after leaving the actionable prompt so
         * lingering tooltips do not overlap the progress bar or {@code LoadingOverlay}.
         */
        boolean showsButtonTooltips(boolean actionDispatched, boolean overlayActive) {
            return !overlayActive && this == PROMPT && !actionDispatched;
        }

        /** Returns {@code true} when the Join button may be enabled for the current consent state. */
        boolean canJoin(
            boolean actionDispatched,
            boolean hasSensitive,
            boolean sensitiveConsented,
            boolean hasSource,
            boolean sourceConsented
        ) {
            return this == PROMPT
                && !actionDispatched
                && (!hasSensitive || sensitiveConsented)
                && (!hasSource || sourceConsented);
        }

        /** Returns {@code true} when {@code Always Trust} may be shown (never for sensitive or source offers). */
        boolean canShowAlwaysTrust(boolean allowAlwaysTrust, boolean hasSensitive, boolean hasSource) {
            return this != ERROR && allowAlwaysTrust && !hasSensitive && !hasSource;
        }

        /** Returns {@code true} when {@code Always Trust} may be clicked (never for sensitive or source offers). */
        boolean canAlwaysTrust(
            boolean actionDispatched,
            boolean allowAlwaysTrust,
            boolean hasSensitive,
            boolean hasSource
        ) {
            return this == PROMPT && !actionDispatched && allowAlwaysTrust && !hasSensitive && !hasSource;
        }
    }

    /** User-action callbacks dispatched on the client main thread. */
    public interface Callbacks {
        void onJoin(boolean keepClientOnlyMods, boolean sensitiveConsented, boolean sourceConsented, boolean alwaysTrust);
        void onCancel();
    }

    private final Callbacks callbacks;
    private String serverLabel;
    private String serverAddress;
    private Mode mode = Mode.PLANNING;
    private List<Mc264PackSync.SyncModReport> mods = List.of();
    private List<String> sensitiveCaps = List.of();
    private long totalDownloadBytes;
    private long totalSizeBytes;
    private boolean allowAlwaysTrust;
    private int retainableClientOnlyCount;
    private boolean keepClientOnlyMods = true;
    private boolean hasSourceMods;
    private boolean sourceConsented;
    private boolean sensitiveConsented;
    private String statusText = "Checking server modpack...";
    private int progressPct;
    private boolean progressIndeterminate = true;
    private String errorText = "";
    private int animTicks;
    private boolean actionDispatched;
    private boolean cancelDispatched;

    // Computed layout bounds (integer GUI pixels).
    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int wellX;
    private int wellY;
    private int wellW;
    private int wellH;
    private int warnY;
    private int warnH;
    private int progressY;

    private ModList modList;
    private Checkbox keepClientCheckbox;
    private Checkbox sourceCheckbox;
    private Checkbox sensitiveCheckbox;
    private Button joinButton;
    private Button alwaysTrustButton;
    private Tooltip alwaysTrustTooltip;
    private Button cancelButton;

    public MarrowPackConsentScreen(String serverLabel, String serverAddress, Callbacks callbacks) {
        super(Component.literal("Server Modpack"));
        this.serverLabel = cleanLabel(serverLabel, "Marrow Server");
        this.serverAddress = cleanLabel(serverAddress, "");
        this.callbacks = Objects.requireNonNull(callbacks, "callbacks");
    }

    public Mode mode() {
        return mode;
    }

    /** Transitions the screen to {@link Mode#PROMPT} with the validated {@code --plan} result. */
    public void showPlan(
        Mc264PackSync.SyncResult plan,
        boolean allowAlwaysTrust,
        int retainableClientOnlyCount
    ) {
        Objects.requireNonNull(plan, "plan");
        if (!plan.serverName().isEmpty()) {
            this.serverLabel = cleanLabel(plan.serverName(), this.serverLabel);
        }
        this.mods = plan.mods();
        this.sensitiveCaps = plan.allSensitiveCaps();
        this.totalDownloadBytes = plan.totalDownloadBytes();
        this.totalSizeBytes = plan.totalSizeBytes();
        this.hasSourceMods = plan.hasSourceMods();
        this.allowAlwaysTrust = allowAlwaysTrust && this.sensitiveCaps.isEmpty() && !this.hasSourceMods;
        this.retainableClientOnlyCount = Math.max(0, retainableClientOnlyCount);
        this.sourceConsented = false;
        this.sensitiveConsented = false;
        this.actionDispatched = false;
        this.errorText = "";
        this.mode = Mode.PROMPT;
        this.statusText = "";
        this.progressPct = 0;
        this.progressIndeterminate = false;
        if (this.isInitialized()) {
            this.rebuildWidgets();
        }
    }

    /** Updates the live download, verify, swap, or reload progress indicator. */
    public void showProgress(String label, int pct, boolean indeterminate) {
        this.mode = Mode.SYNCING;
        this.statusText = cleanLabel(label, "Syncing modpack...");
        this.progressPct = Math.max(0, Math.min(100, pct));
        this.progressIndeterminate = indeterminate;
        this.errorText = "";
        syncWidgetStates();
    }

    /** Displays a terminal error inside the screen before the user clicks Close/Cancel. */
    public void showError(String message) {
        this.mode = Mode.ERROR;
        this.errorText = cleanLabel(message, "Modpack sync failed.");
        this.progressIndeterminate = false;
        if (this.isInitialized()) {
            this.rebuildWidgets();
        }
    }

    @Override
    protected void init() {
        this.panelW = Math.max(260, Math.min(420, this.width - 24));
        int maxPanelH = this.hasSourceMods ? 344 : 310;
        this.panelH = Math.max(190, Math.min(maxPanelH, this.height - 20));
        this.panelX = (this.width - this.panelW) / 2;
        this.panelY = (this.height - this.panelH) / 2;

        int innerX = panelX + PAD;
        int innerW = panelW - PAD * 2;
        int headerH = 34;

        boolean hasSensitive = !sensitiveCaps.isEmpty();
        boolean hasSource = this.hasSourceMods;
        if (mode == Mode.ERROR) {
            this.warnH = 26;
        } else if (hasSource && hasSensitive) {
            this.warnH = 26 + 3 + 18;
        } else if (hasSource) {
            this.warnH = 26;
        } else if (hasSensitive) {
            this.warnH = 22;
        } else {
            this.warnH = 0;
        }
        int checkboxH = Checkbox.getBoxSize(this.font);
        int checkboxRowH = Math.max(16, checkboxH + 2);
        int checkboxesH = checkboxRowH
            + (hasSource ? checkboxRowH + 2 : 0)
            + (hasSensitive ? checkboxRowH + 2 : 0);
        int progressBlockH = 24;
        int footerH = BTN_HEIGHT + 4;

        int bottomReserved = PAD + footerH + progressBlockH + checkboxesH + (warnH > 0 ? warnH + 4 : 0) + 6;
        this.wellX = innerX;
        this.wellY = panelY + headerH;
        this.wellW = innerW;
        this.wellH = Math.max(52, panelH - headerH - bottomReserved);

        int cursorY = wellY + wellH + 5;
        if (warnH > 0) {
            this.warnY = cursorY;
            cursorY += warnH + 4;
        } else {
            this.warnY = 0;
        }

        // Scrollable single recessed mod list well.
        this.modList = new ModList(this.minecraft, wellW - 2, wellH - 2, wellY + 1, ROW_HEIGHT);
        this.modList.setX(wellX + 1);
        for (int i = 0; i < mods.size(); i++) {
            this.modList.addMod(mods.get(i), i);
        }
        this.addRenderableWidget(this.modList);

        // Explicit per-join remote source-mod native-code consent checkbox (default OFF).
        this.sourceCheckbox = null;
        if (hasSource) {
            this.sourceCheckbox = Checkbox.builder(
                    Component.literal(SOURCE_CONSENT_LABEL),
                    this.font
                )
                .pos(innerX, cursorY)
                .maxWidth(innerW)
                .selected(this.sourceConsented)
                .onValueChange((cb, selected) -> {
                    this.sourceConsented = selected;
                    syncWidgetStates();
                })
                .build();
            this.addRenderableWidget(this.sourceCheckbox);
            cursorY += checkboxRowH + 2;
        }

        // Explicit per-join sensitive capability consent checkbox (default OFF).
        this.sensitiveCheckbox = null;
        if (hasSensitive) {
            this.sensitiveCheckbox = Checkbox.builder(
                    Component.literal("Allow sensitive permissions for this join"),
                    this.font
                )
                .pos(innerX, cursorY)
                .maxWidth(innerW)
                .selected(this.sensitiveConsented)
                .onValueChange((cb, selected) -> {
                    this.sensitiveConsented = selected;
                    syncWidgetStates();
                })
                .build();
            this.addRenderableWidget(this.sensitiveCheckbox);
            cursorY += checkboxRowH + 2;
        }

        // Keep local client-only mods toggle (default ON).
        String keepLabel = retainableClientOnlyCount > 0
            ? ("Keep local client-only mods (" + retainableClientOnlyCount + ")")
            : "Keep local client-only mods";
        this.keepClientCheckbox = Checkbox.builder(Component.literal(keepLabel), this.font)
            .pos(innerX, cursorY)
            .maxWidth(innerW)
            .selected(this.keepClientOnlyMods)
            .onValueChange((cb, selected) -> this.keepClientOnlyMods = selected)
            .build();
        this.addRenderableWidget(this.keepClientCheckbox);
        cursorY += checkboxRowH + 4;

        this.progressY = cursorY;

        // Footer buttons (native beveled vanilla buttons).
        int btnY = panelY + panelH - PAD - BTN_HEIGHT;
        this.joinButton = null;
        this.alwaysTrustButton = null;
        if (mode == Mode.ERROR) {
            int closeW = Math.min(200, innerW);
            int closeX = innerX + (innerW - closeW) / 2;
            this.cancelButton = Button.builder(Component.literal("Close"), btn -> triggerCancel())
                .bounds(closeX, btnY, closeW, BTN_HEIGHT)
                .build();
            this.addRenderableWidget(this.cancelButton);
        } else {
            boolean showTrust = mode.canShowAlwaysTrust(this.allowAlwaysTrust, hasSensitive, hasSource);
            int btnCount = showTrust ? 3 : 2;
            int btnW = (innerW - BTN_GAP * (btnCount - 1)) / btnCount;
            int bx = innerX;

            String joinLabel = hasSource ? "Compile & Join" : "Join";
            this.joinButton = Button.builder(Component.literal(joinLabel), btn -> triggerJoin(false))
                .bounds(bx, btnY, btnW, BTN_HEIGHT)
                .build();
            this.addRenderableWidget(this.joinButton);
            bx += btnW + BTN_GAP;

            if (showTrust) {
                if (this.alwaysTrustTooltip == null) {
                    this.alwaysTrustTooltip = Tooltip.create(Component.literal(ALWAYS_TRUST_TOOLTIP_TEXT));
                }
                this.alwaysTrustButton = Button.builder(Component.literal("Always Trust"), btn -> triggerJoin(true))
                    .bounds(bx, btnY, btnW, BTN_HEIGHT)
                    .build();
                this.addRenderableWidget(this.alwaysTrustButton);
                bx += btnW + BTN_GAP;
            }

            this.cancelButton = Button.builder(Component.literal("Cancel"), btn -> triggerCancel())
                .bounds(bx, btnY, innerX + innerW - bx, BTN_HEIGHT)
                .build();
            this.addRenderableWidget(this.cancelButton);
        }

        syncWidgetStates();
    }

    private void syncWidgetStates() {
        boolean isPrompt = mode == Mode.PROMPT && !actionDispatched;
        boolean hasSensitive = !sensitiveCaps.isEmpty();
        boolean hasSource = this.hasSourceMods;
        if (joinButton != null) {
            joinButton.active = mode.canJoin(actionDispatched, hasSensitive, sensitiveConsented, hasSource, sourceConsented);
            joinButton.setVisible(mode != Mode.ERROR);
        }
        if (alwaysTrustButton != null) {
            alwaysTrustButton.active = mode.canAlwaysTrust(actionDispatched, allowAlwaysTrust, hasSensitive, hasSource);
            alwaysTrustButton.setVisible(mode.canShowAlwaysTrust(allowAlwaysTrust, hasSensitive, hasSource));
        }
        if (keepClientCheckbox != null) {
            keepClientCheckbox.active = isPrompt;
        }
        if (sourceCheckbox != null) {
            sourceCheckbox.active = isPrompt;
        }
        if (sensitiveCheckbox != null) {
            sensitiveCheckbox.active = isPrompt;
        }
        if (cancelButton != null) {
            cancelButton.active = !cancelDispatched;
        }
        syncButtonTooltips(hasActiveOverlay(this.minecraft));
    }

    private void syncButtonTooltips(boolean overlayActive) {
        if (alwaysTrustButton != null) {
            alwaysTrustButton.setTooltip(
                mode.showsButtonTooltips(actionDispatched, overlayActive) ? alwaysTrustTooltip : null
            );
        }
    }

    /** Returns {@code true} while a vanilla overlay (such as {@code LoadingOverlay}) is active. */
    static boolean hasActiveOverlay(Minecraft mc) {
        return mc != null && mc.gui != null && mc.gui.overlay() != null;
    }

    private void triggerJoin(boolean alwaysTrust) {
        if (cancelDispatched) {
            return;
        }
        boolean hasSensitive = !sensitiveCaps.isEmpty();
        boolean hasSource = this.hasSourceMods;
        if (!mode.canJoin(actionDispatched, hasSensitive, sensitiveConsented, hasSource, sourceConsented)) {
            return;
        }
        if (alwaysTrust && !mode.canAlwaysTrust(actionDispatched, allowAlwaysTrust, hasSensitive, hasSource)) {
            return;
        }
        actionDispatched = true;
        syncWidgetStates();
        callbacks.onJoin(
            keepClientOnlyMods,
            hasSensitive && sensitiveConsented,
            hasSource && sourceConsented,
            alwaysTrust
        );
    }

    private void triggerCancel() {
        if (cancelDispatched) {
            return;
        }
        cancelDispatched = true;
        syncWidgetStates();
        callbacks.onCancel();
    }

    @Override
    public void tick() {
        animTicks++;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public void onClose() {
        triggerCancel();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        // 1. Raised neutral-deepslate panel with stepped 1px notched corners and 2px bevel.
        drawRaisedPanel(g, panelX, panelY, panelW, panelH);

        // 2. Header title and compact summary line.
        int cx = panelX + panelW / 2;
        g.centeredText(this.font, "Server Modpack", cx, panelY + 8, COL_INK);
        String subtitle = buildSubtitle();
        String fittedSub = ellipsize(subtitle, panelW - PAD * 2);
        g.centeredText(this.font, fittedSub, cx, panelY + 20, COL_INK_SEC);

        // 3. Recessed well outer 1px bevel (ModList draws inside [wellX+1, wellY+1, wellW-2, wellH-2]).
        drawRecessedBox(g, wellX, wellY, wellW, wellH, COL_WELL);

        // 4. Error banner, remote source-mod native-code warning, and/or sensitive-capability strip.
        if (mode == Mode.ERROR && warnH > 0) {
            drawBorderedStrip(g, wellX, warnY, wellW, warnH, COL_ERR_BG, COL_ERR);
            String msg = ellipsize(errorText, wellW - 10);
            g.text(this.font, msg, wellX + 5, warnY + (warnH - this.font.lineHeight) / 2, COL_ERR, true);
        } else if (warnH > 0) {
            int wy = warnY;
            if (hasSourceMods) {
                int srcH = 26;
                drawBorderedStrip(g, wellX, wy, wellW, srcH, COL_ERR_BG, COL_ERR);
                g.text(this.font, ellipsize(SOURCE_WARNING_LINE_1, wellW - 10), wellX + 5, wy + 3, COL_ERR, true);
                g.text(this.font, ellipsize(SOURCE_WARNING_LINE_2, wellW - 10), wellX + 5, wy + 14, COL_WARN, true);
                wy += srcH + 3;
            }
            if (!sensitiveCaps.isEmpty()) {
                int sensH = hasSourceMods ? 18 : warnH;
                drawBorderedStrip(g, wellX, wy, wellW, sensH, COL_WARN_BG, COL_WARN);
                String warn = "Sensitive access requested: " + String.join(", ", sensitiveCaps);
                g.text(this.font, ellipsize(warn, wellW - 10), wellX + 5,
                    wy + (sensH - this.font.lineHeight) / 2, COL_WARN, true);
            }
        }

        boolean overlayActive = hasActiveOverlay(this.minecraft);

        // 5. Progress bar during PLANNING / SYNCING (hidden while an overlay such as
        // LoadingOverlay is active to avoid a double-bar overlap), or readiness note in PROMPT.
        if (mode.showsProgressBar(overlayActive)) {
            String right = progressIndeterminate ? "" : (progressPct + "%");
            int rightW = right.isEmpty() ? 0 : this.font.width(right) + 6;
            g.text(this.font, ellipsize(statusText, wellW - rightW), wellX, progressY, COL_INK_SEC, true);
            if (!right.isEmpty()) {
                g.text(this.font, right, wellX + wellW - this.font.width(right), progressY, COL_INK, true);
            }
            int barY = progressY + 10;
            drawRecessedBox(g, wellX, barY, wellW, PROGRESS_BAR_H, COL_WELL);
            int fillMax = Math.max(0, wellW - 2);
            if (progressIndeterminate && fillMax > 0) {
                int segW = Math.max(24, fillMax / 4);
                int span = fillMax + segW;
                int start = ((animTicks * 8) % span) - segW;
                int x0 = wellX + 1 + Math.max(0, start);
                int x1 = wellX + 1 + Math.min(fillMax, start + segW);
                if (x1 > x0) {
                    g.fill(x0, barY + 1, x1, barY + PROGRESS_BAR_H - 1, COL_CRIMSON);
                    g.fill(x0, barY + 1, x1, barY + 2, COL_CRIMSON_HI);
                }
            } else if (progressPct > 0 && fillMax > 0) {
                int fillW = (fillMax * progressPct) / 100;
                if (fillW > 0) {
                    g.fill(wellX + 1, barY + 1, wellX + 1 + fillW, barY + PROGRESS_BAR_H - 1, COL_CRIMSON);
                    g.fill(wellX + 1, barY + 1, wellX + 1 + fillW, barY + 2, COL_CRIMSON_HI);
                }
            }
        } else if (mode == Mode.PROMPT) {
            final String note;
            final int noteColor;
            if (hasSourceMods && !sourceConsented) {
                note = "Check the box above to approve compiling and running server source.";
                noteColor = COL_ERR;
            } else if (!sensitiveCaps.isEmpty() && !sensitiveConsented) {
                note = "Check the box above to approve sensitive permissions before joining.";
                noteColor = COL_WARN;
            } else if (hasSourceMods) {
                note = "Source mods require approval every join and cannot use Always Trust.";
                noteColor = COL_WARN;
            } else {
                note = "Mods swap in memory with no restart and revert when you disconnect.";
                noteColor = COL_INK_MUTED;
            }
            g.text(this.font, ellipsize(note, wellW), wellX, progressY + 6, noteColor, true);
        }

        // 6. Render child widgets (ModList, Checkboxes, Buttons).
        // LoadingOverlay does not suppress the mouse during fade-in, so clear button tooltips
        // (covering both hover and keyboard focus) and suppress hover while an overlay is active.
        syncButtonTooltips(overlayActive);
        if (overlayActive) {
            g.extractWithoutMouse(() -> super.extractRenderState(g));
        } else {
            super.extractRenderState(g);
        }

        // 7. Empty-well placeholder during PLANNING.
        if (mods.isEmpty()) {
            String emptyMsg = mode == Mode.PLANNING
                ? "Resolving manifest against registry..."
                : "No remote mods listed.";
            g.centeredText(this.font, emptyMsg, wellX + wellW / 2, wellY + (wellH - this.font.lineHeight) / 2, COL_INK_MUTED);
        }
    }

    private String buildSubtitle() {
        String host = serverAddress.isEmpty() || serverLabel.equals(serverAddress)
            ? serverLabel
            : (serverLabel + " (" + serverAddress + ")");
        if (mode == Mode.PLANNING) {
            return host;
        }
        String count = mods.size() == 1 ? "1 mod" : (mods.size() + " mods");
        String dl = totalDownloadBytes > 0L
            ? (Mc264PackSync.formatBytes(totalDownloadBytes) + " download")
            : "all cached";
        return host + " | " + count + ", " + dl + " (" + Mc264PackSync.formatBytes(totalSizeBytes) + " total)";
    }

    private String ellipsize(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        String dots = "...";
        int dotsW = this.font.width(dots);
        if (maxWidth <= dotsW) {
            return this.font.plainSubstrByWidth(text, maxWidth);
        }
        return this.font.plainSubstrByWidth(text, maxWidth - dotsW) + dots;
    }

    private static void drawRaisedPanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        int x1 = x + w;
        int y1 = y + h;
        // Stepped 1px notched outer outline.
        g.fill(x + 1, y, x1 - 1, y + 1, COL_OUTLINE);
        g.fill(x + 1, y1 - 1, x1 - 1, y1, COL_OUTLINE);
        g.fill(x, y + 1, x + 1, y1 - 1, COL_OUTLINE);
        g.fill(x1 - 1, y + 1, x1, y1 - 1, COL_OUTLINE);
        // Panel face.
        g.fill(x + 1, y + 1, x1 - 1, y1 - 1, COL_PANEL);
        // Crisp 2px top-left light bevel and bottom-right dark bevel.
        g.fill(x + 1, y + 1, x1 - 2, y + 3, COL_PANEL_TL);
        g.fill(x + 1, y + 1, x + 3, y1 - 2, COL_PANEL_TL);
        g.fill(x + 2, y1 - 3, x1 - 1, y1 - 1, COL_PANEL_BR);
        g.fill(x1 - 3, y + 2, x1 - 1, y1 - 1, COL_PANEL_BR);
    }

    private static void drawRecessedBox(GuiGraphicsExtractor g, int x, int y, int w, int h, int fill) {
        int x1 = x + w;
        int y1 = y + h;
        g.fill(x, y, x1, y1, fill);
        g.fill(x, y, x1, y + 1, COL_WELL_TL);
        g.fill(x, y, x + 1, y1, COL_WELL_TL);
        g.fill(x, y1 - 1, x1, y1, COL_WELL_BR);
        g.fill(x1 - 1, y, x1, y1, COL_WELL_BR);
    }

    private static void drawBorderedStrip(GuiGraphicsExtractor g, int x, int y, int w, int h, int bg, int border) {
        int x1 = x + w;
        int y1 = y + h;
        g.fill(x, y, x1, y1, bg);
        g.fill(x, y, x1, y + 1, border);
        g.fill(x, y1 - 1, x1, y1, border);
        g.fill(x, y, x + 1, y1, border);
        g.fill(x1 - 1, y, x1, y1, border);
    }

    private static String cleanLabel(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = MarrowPackSyncTask.sanitizeReason(raw);
        return s.isEmpty() ? fallback : s;
    }

    private final class ModList extends ObjectSelectionList<ModEntry> {
        ModList(Minecraft mc, int width, int height, int y, int itemHeight) {
            super(mc, width, height, y, itemHeight);
            this.centerListVertically = false;
        }

        void addMod(Mc264PackSync.SyncModReport mod, int index) {
            this.addEntry(new ModEntry(mod, index));
        }

        @Override
        public int getRowWidth() {
            return Math.max(40, this.getWidth() - 12);
        }

        @Override
        protected int scrollBarX() {
            return this.getX() + this.getWidth() - 6;
        }

        @Override
        protected void extractListBackground(GuiGraphicsExtractor g) {
            g.fill(this.getX(), this.getY(), this.getX() + this.getWidth(), this.getY() + this.getHeight(), COL_WELL);
        }

        @Override
        protected void extractListSeparators(GuiGraphicsExtractor g) {
            // Outer recessed 1px bevel is drawn by MarrowPackConsentScreen.
        }

        @Override
        protected void extractSelection(GuiGraphicsExtractor g, ModEntry entry, int outlineColor) {
            drawBorderedStrip(g, entry.getX(), entry.getY(), entry.getWidth(), entry.getHeight(),
                COL_ROW_SEL, COL_BORDER_IDLE);
        }
    }

    private final class ModEntry extends ObjectSelectionList.Entry<ModEntry> {
        private final Mc264PackSync.SyncModReport mod;
        private final int index;

        ModEntry(Mc264PackSync.SyncModReport mod, int index) {
            this.mod = mod;
            this.index = index;
        }

        @Override
        public Component getNarration() {
            return Component.literal(mod.name() + " " + mod.version() + ", " + mod.kind());
        }

        @Override
        public void extractContent(GuiGraphicsExtractor g, boolean hovered) {
            int rx = this.getContentX();
            int ry = this.getContentY();
            int rw = this.getContentWidth();
            int rh = this.getContentHeight();
            if (hovered) {
                g.fill(rx - 2, ry - 1, rx + rw + 2, ry + rh + 1, COL_ROW_HOVER);
            } else if ((index & 1) == 1) {
                g.fill(rx - 2, ry - 1, rx + rw + 2, ry + rh + 1, COL_ROW_ALT);
            }

            boolean isSource = PackSyncCodec.ENTRY_KIND_SOURCE.equals(mod.kind());
            String kindTag = switch (mod.kind()) {
                case PackSyncCodec.ENTRY_KIND_REGISTRY -> "[REGISTRY]";
                case PackSyncCodec.ENTRY_KIND_DATA_ONLY -> "[DATA ONLY]";
                case PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY -> "[LOCAL]";
                case PackSyncCodec.ENTRY_KIND_SOURCE -> "[SOURCE]";
                default -> "[" + mod.kind() + "]";
            };
            String sizeTag = mod.cached() ? "cached" : Mc264PackSync.formatBytes(mod.size());
            int sizeColor = mod.cached() ? COL_OK : COL_INK_SEC;
            int kindColor = isSource ? COL_ERR : COL_INK_MUTED;
            int sizeW = font.width(sizeTag);
            int kindW = font.width(kindTag);
            int rightX = rx + rw - 2;
            g.text(font, sizeTag, rightX - sizeW, ry + 1, sizeColor, true);
            g.text(font, kindTag, rightX - sizeW - 6 - kindW, ry + 1, kindColor, true);

            int leftMax = Math.max(24, rw - sizeW - kindW - 14);
            String title = mod.name() + " v" + mod.version();
            if (font.width(title) <= leftMax) {
                g.text(font, mod.name(), rx + 2, ry + 1, COL_INK, true);
                g.text(font, " v" + mod.version(), rx + 2 + font.width(mod.name()), ry + 1, COL_INK_MUTED, true);
            } else {
                g.text(font, ellipsize(title, leftMax), rx + 2, ry + 1, COL_INK, true);
            }

            // Line 2: capability summary with highlighted sensitive capabilities.
            int line2Y = ry + 12;
            int line2Max = Math.max(24, rw - 4);
            if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(mod.kind())) {
                g.text(font, ellipsize("No code (assets and content only)", line2Max),
                    rx + 2, line2Y, COL_OK, true);
            } else if (!mod.sensitiveCaps().isEmpty()) {
                String sensPrefix = "SENSITIVE: " + String.join(", ", mod.sensitiveCaps());
                int sw = font.width(sensPrefix);
                if (sw >= line2Max) {
                    g.text(font, ellipsize(sensPrefix, line2Max), rx + 2, line2Y, COL_WARN, true);
                } else {
                    g.text(font, sensPrefix, rx + 2, line2Y, COL_WARN, true);
                    String rest = buildNonSensitiveCaps(mod);
                    if (!rest.isEmpty() && line2Max - sw > 12) {
                        g.text(font, ellipsize(" | " + rest, line2Max - sw), rx + 2 + sw, line2Y, COL_INK_MUTED, true);
                    }
                }
            } else if (isSource) {
                String srcLine = mod.caps().isEmpty()
                    ? "Compiles native code locally (server-sent source)"
                    : ("Compiles native code | Caps: " + String.join(", ", mod.caps()));
                g.text(font, ellipsize(srcLine, line2Max), rx + 2, line2Y, COL_WARN, true);
            } else if (mod.caps().isEmpty()) {
                g.text(font, "Caps: none", rx + 2, line2Y, COL_INK_MUTED, true);
            } else {
                g.text(font, ellipsize("Caps: " + String.join(", ", mod.caps()), line2Max),
                    rx + 2, line2Y, COL_INK_MUTED, true);
            }
        }

        private static String buildNonSensitiveCaps(Mc264PackSync.SyncModReport mod) {
            StringBuilder sb = new StringBuilder();
            for (String c : mod.caps()) {
                if (!TrustedServersStore.isSensitiveCapName(c)) {
                    if (sb.length() > 0) {
                        sb.append(", ");
                    }
                    sb.append(c);
                }
            }
            return sb.toString();
        }
    }
}