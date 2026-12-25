package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.OptionsSubScreenAccess;
import com.marrow.hostcore.ScreenAccess;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.ScreenMetaCodec.LifecycleResult;
import com.marrow.hostcore.ScreenMetaCodec.MenuButton;
import com.marrow.hostcore.ScreenMetaCodec.ScreenAction;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import com.mojang.realmsclient.gui.screens.RealmsNotificationsScreen;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ScaledWidgetSprites;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.WidgetSprites;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.tabs.GridLayoutTab;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.LayoutSettings;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.CreditsAndAttributionScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.options.LanguageSelectScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.screens.options.controls.ControlsScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.gui.screens.packs.PackSelectionScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;

/**
 * Client-only vanilla screen lifecycle, {@code TitleScreen}/{@code PauseScreen} widget injection,
 * version-line suffix, safe user-confirmed host actions, drag-and-drop mod install, and pointer
 * cursor bridge for Minecraft {@code 26.4.1}.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264ScreenHooks {
    private static final Identifier BADGE_SPRITE = Identifier.withDefaultNamespace("icon/trial_available");
    private static final int MAX_DRAIN_PER_CALL = 64;
    private static final int MAX_MENU_BUTTONS = 64;
    private static final long MAX_DROP_FILE_BYTES = 256L * 1024L * 1024L;

    private static final List<MenuButton> MENU_BUTTONS = new ArrayList<>();
    private static final byte[] ACTION_SCRATCH = new byte[ScreenMetaCodec.MSA1_MAX_RECORD_BYTES];
    private static volatile String titleSuffix = "";
    private static int titleSuffixOwner = -1;
    private static volatile boolean acceptModDrop;
    private static volatile int requestedCursor = ScreenMetaCodec.CURSOR_DEFAULT;
    private static boolean inSetScreenHook;
    private static boolean openingVanillaChild;

    private Mc264ScreenHooks() {}

    static void reset() {
        MENU_BUTTONS.clear();
        titleSuffix = "";
        titleSuffixOwner = -1;
        acceptModDrop = false;
        requestedCursor = ScreenMetaCodec.CURSOR_DEFAULT;
        inSetScreenHook = false;
        openingVanillaChild = false;
        Mc264ModMeta.reset();
    }

    static void resetForScreenClosed() {
        acceptModDrop = false;
        requestedCursor = ScreenMetaCodec.CURSOR_DEFAULT;
    }

    /** Returns {@code "marrow"} for {@code ClientBrandRetriever.getClientModName()}. */
    public static String getClientBrand() {
        return "marrow";
    }

    /** Returns {@code true} when {@code screen} is an eligible parent for {@code SCREEN_FLAG_ALLOW_OVER_MENU}. */
    static boolean isAllowOverMenuScreen(Object screen) {
        return screen instanceof TitleScreen
            || screen instanceof PauseScreen
            || screen instanceof OptionsScreen
            || screen instanceof ControlsScreen
            || screen instanceof CreateWorldScreen;
    }

    private static boolean isProtectedScreen(Screen screen) {
        return screen instanceof DeathScreen
            || screen instanceof ConfirmScreen
            || screen instanceof ChatScreen
            || screen instanceof InBedChatScreen;
    }

    /**
     * Returns {@code true} when a remote server's {@code marrow:screen} open request must not replace
     * {@code screen} (pack consent, disconnect, death, confirmation, chat, or local menu screens).
     */
    static boolean isBlockedForServerScreen(Object screen) {
        if (!(screen instanceof Screen s)) {
            return false;
        }
        return s instanceof MarrowPackConsentScreen
            || s instanceof DisconnectedScreen
            || isProtectedScreen(s)
            || isAllowOverMenuScreen(s);
    }

    /** Ensures {@code MSA1}/{@code MSN1} rings are published and drains any queued {@code on_init} actions. */
    static void onClientInit(Minecraft mc, Mc264Adapter ad) {
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtimeInstance();
        Mc264ModMeta.publishHostInfo(rt);
        Mc264ModMeta.syncPackOverlays(mc, rt);
        Mc264ModMeta.syncUpdateCache(mc, rt);
        rt.screenActionRing();
        rt.screenNotifyRing();
        drainActions(mc, ad, true);
    }

    /** Head hook on {@code Gui.setScreen(Screen)}: fires {@code CLOSE} / {@code OPEN_PRE} and supports synchronous replacement. */
    public static Screen onGuiSetScreen(Gui gui, Screen newScreen) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || gui == null || inSetScreenHook || ad.isClosingMarrowScreen() || openingVanillaChild) {
            return newScreen;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            mc = Minecraft.getInstance();
        }
        Screen prev = gui.screen();
        // If a suspended MarrowScreen is abandoned (e.g. DeathScreen, null, or TitleScreen), clear suspension.
        if (ad.isSuspendedForVanillaChild() && !MarrowScreen.isInstance(newScreen)) {
            if (newScreen == null || newScreen instanceof DeathScreen || newScreen instanceof TitleScreen) {
                ad.clearSuspendedMarrowScreen(mc);
            }
        }
        HostCoreRuntime rt = ad.runtimeInstance();
        if (rt == null || !rt.isInitialized() || (rt.activeHooksMask() & HostAbi.HOOK_SCREEN_LIFECYCLE) == 0L) {
            return newScreen;
        }
        inSetScreenHook = true;
        try {
            boolean inWorld = mc != null && mc.level != null;
            if (prev != null && prev != newScreen && !ad.isSuspendedForVanillaChild()) {
                int[] pk = classify(prev);
                int pFlags = (inWorld ? ScreenMetaCodec.EV_IN_WORLD : 0)
                    | (prev.isPauseScreen() ? ScreenMetaCodec.EV_PAUSES : 0)
                    | pk[1];
                rt.dispatchScreenLifecycle(
                    ScreenMetaCodec.EVENT_CLOSE, pk[0], pFlags, prev.width, prev.height,
                    hashClass(prev), 0L, 0L);
            }
            if (newScreen == null || MarrowScreen.isInstance(newScreen) || isProtectedScreen(newScreen)) {
                return newScreen;
            }
            Screen parent = resolveParent(newScreen, prev);
            int[] nk = classify(newScreen);
            int flags = (parent != null ? ScreenMetaCodec.EV_HAS_PARENT : 0)
                | (inWorld ? ScreenMetaCodec.EV_IN_WORLD : 0)
                | (newScreen.isPauseScreen() ? ScreenMetaCodec.EV_PAUSES : 0)
                | nk[1];
            LifecycleResult res = rt.dispatchScreenLifecycle(
                ScreenMetaCodec.EVENT_OPEN_PRE, nk[0], flags, 0, 0,
                hashClass(newScreen), hashClass(parent), 0L);
            if (res.replaced()) {
                boolean retParent = (res.replaceFlags() & ScreenMetaCodec.REPLACE_RETURN_TO_PARENT) != 0;
                boolean pauses = (res.replaceFlags() & ScreenMetaCodec.REPLACE_PAUSE) != 0;
                boolean menuBg = (res.replaceFlags() & ScreenMetaCodec.REPLACE_MENU_BG) != 0;
                MarrowScreen replacement = new MarrowScreen(ad, retParent ? parent : null, pauses, menuBg);
                ad.onMarrowScreenReplacedSync(mc);
                return replacement;
            }
            return newScreen;
        } finally {
            inSetScreenHook = false;
        }
    }

    /** Tail hook on {@code Screen.init(int, int)}: fires {@code SCREEN_EVENT_INIT_POST} for vanilla screens. */
    public static void onScreenInitPost(Screen screen, int width, int height) {
        if (screen == null || MarrowScreen.isInstance(screen)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtimeInstance();
        if (rt == null || !rt.isInitialized() || (rt.activeHooksMask() & HostAbi.HOOK_SCREEN_LIFECYCLE) == 0L) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        boolean inWorld = mc != null && mc.level != null;
        Screen parent = resolveParent(screen, null);
        int[] k = classify(screen);
        int flags = (parent != null ? ScreenMetaCodec.EV_HAS_PARENT : 0)
            | (inWorld ? ScreenMetaCodec.EV_IN_WORLD : 0)
            | (screen.isPauseScreen() ? ScreenMetaCodec.EV_PAUSES : 0)
            | k[1];
        rt.dispatchScreenLifecycle(
            ScreenMetaCodec.EVENT_INIT_POST, k[0], flags, width, height,
            hashClass(screen), hashClass(parent), 0L);
    }

    /** Tail hook on {@code TitleScreen.init()}: applies retained {@code MENU_TARGET_TITLE} button specs. */
    public static void onTitleScreenInit(TitleScreen screen) {
        if (!(screen instanceof ScreenAccess sa)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Minecraft mc = ad != null && ad.clientInstance() != null ? ad.clientInstance() : Minecraft.getInstance();
        if (ad != null) {
            drainActions(mc, ad, false);
        }
        if (MENU_BUTTONS.isEmpty()) {
            return;
        }
        List<MenuButton> iconSpecs = new ArrayList<>();
        for (MenuButton spec : MENU_BUTTONS) {
            if (spec.target() != ScreenMetaCodec.TARGET_TITLE) continue;
            switch (spec.placement()) {
                case ScreenMetaCodec.PLACE_ICON_ROW -> iconSpecs.add(spec);
                case ScreenMetaCodec.PLACE_CLASSIC_SHIFT_AFTER_KEY -> applyTitleClassicShift(screen, sa, mc, spec);
                case ScreenMetaCodec.PLACE_REPLACE_BY_KEY -> applyTitleReplace(screen, sa, mc, spec);
                case ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY -> applyTitleSplitRight(screen, sa, mc, spec);
                default -> {}
            }
        }
        if (!iconSpecs.isEmpty()) {
            applyTitleIconRow(screen, sa, mc, iconSpecs);
        }
    }

    /** Redirect hook on {@code RealmsNotificationsScreen.init(int, int)} inside {@code TitleScreen.init()}. */
    public static void onRealmsNotificationsInit(RealmsNotificationsScreen rns, int width, int height) {
        if (rns == null) return;
        int adj = height;
        for (MenuButton spec : MENU_BUTTONS) {
            if (spec.target() == ScreenMetaCodec.TARGET_TITLE
                && spec.placement() == ScreenMetaCodec.PLACE_CLASSIC_SHIFT_AFTER_KEY) {
                adj = Math.max(0, height - 51);
                break;
            }
        }
        rns.init(width, adj);
    }

    /** Return filter on {@code TitleScreen.realmsNotificationsEnabled()}. */
    public static boolean filterRealmsNotificationsEnabled(boolean original) {
        if (!original) return false;
        for (MenuButton spec : MENU_BUTTONS) {
            if (spec.target() == ScreenMetaCodec.TARGET_TITLE
                && (spec.placement() == ScreenMetaCodec.PLACE_REPLACE_BY_KEY
                    || spec.placement() == ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY)
                && "menu.online".equals(spec.anchorKey())) {
                return false;
            }
        }
        return true;
    }

    /** Redirect hook on {@code I18n.get} in {@code TitleScreen.extractRenderState} for {@code menu.modded}. */
    public static String onTitleModdedText(String key, Object[] args) {
        if ("menu.modded".equals(key)) {
            String s = titleSuffix;
            if (s != null && !s.isEmpty()) {
                return s;
            }
        }
        return I18n.get(key, args);
    }

    /** Redirect hook on {@code PauseScreen.createPauseMenu}'s {@code iconButtonRow} {@code RowHelper.addChild}. */
    public static LayoutElement onPauseAddIconRow(
        GridLayout.RowHelper helper,
        LayoutElement element,
        int cols,
        LayoutSettings settings
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Minecraft mc = ad != null && ad.clientInstance() != null ? ad.clientInstance() : Minecraft.getInstance();
        if (ad != null) {
            drainActions(mc, ad, false);
        }
        if (element instanceof LinearLayout row && !MENU_BUTTONS.isEmpty()) {
            for (MenuButton spec : MENU_BUTTONS) {
                if (spec.target() == ScreenMetaCodec.TARGET_PAUSE
                    && spec.placement() == ScreenMetaCodec.PLACE_ICON_ROW) {
                    row.addChild(createWidget(mc, spec, 0, 0, 20, 20, true));
                }
            }
        }
        LayoutElement ret = helper.addChild(element, cols, settings);
        if (element instanceof LinearLayout && !MENU_BUTTONS.isEmpty()) {
            for (MenuButton spec : MENU_BUTTONS) {
                if (spec.target() == ScreenMetaCodec.TARGET_PAUSE
                    && spec.placement() == ScreenMetaCodec.PLACE_FULL_ROW_AFTER_ICONS) {
                    helper.addChild(createWidget(mc, spec, 0, 0, 204, 20, false), 2);
                }
            }
        }
        return ret;
    }

    /** Tail hook on {@code CreateWorldScreen$MoreTab.<init>}: appends retained {@code MENU_TARGET_CREATE_WORLD_MORE} widgets. */
    public static void onCreateWorldMoreTabInit(GridLayoutTab tab, CreateWorldScreen screen) {
        if (tab == null || !(tab.getLayout() instanceof GridLayout grid)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Minecraft mc = ad != null && ad.clientInstance() != null ? ad.clientInstance() : Minecraft.getInstance();
        if (ad != null) {
            drainActions(mc, ad, false);
        }
        if (MENU_BUTTONS.isEmpty()) {
            return;
        }
        int[] existing = new int[1];
        tab.visitChildren(w -> existing[0]++);
        int row = existing[0];
        LinearLayout iconRow = null;
        for (MenuButton spec : MENU_BUTTONS) {
            if (spec.target() != ScreenMetaCodec.TARGET_CREATE_WORLD_MORE) {
                continue;
            }
            if (spec.placement() == ScreenMetaCodec.PLACE_FULL_ROW_AFTER_ICONS) {
                grid.addChild(createWidget(mc, spec, 0, 0, 210, 20, false), row++, 0);
            } else if (spec.placement() == ScreenMetaCodec.PLACE_ICON_ROW) {
                if (iconRow == null) {
                    iconRow = LinearLayout.horizontal().spacing(4);
                }
                iconRow.addChild(createWidget(mc, spec, 0, 0, 20, 20, true));
            }
        }
        if (iconRow != null) {
            grid.addChild(iconRow, row, 0, LayoutSettings.defaults().alignHorizontallyCenter());
        }
    }

    /** Applies the active {@code Ui.request_cursor} hint during {@code MarrowScreen.extractRenderState}. */
    static void applyRequestedCursor(GuiGraphicsExtractor graphics) {
        if (graphics == null) return;
        CursorType ct = switch (requestedCursor) {
            case ScreenMetaCodec.CURSOR_POINTING_HAND -> CursorTypes.POINTING_HAND;
            case ScreenMetaCodec.CURSOR_NOT_ALLOWED -> CursorTypes.NOT_ALLOWED;
            case ScreenMetaCodec.CURSOR_IBEAM -> CursorTypes.IBEAM;
            case ScreenMetaCodec.CURSOR_CROSSHAIR -> CursorTypes.CROSSHAIR;
            case ScreenMetaCodec.CURSOR_RESIZE_NS -> CursorTypes.RESIZE_NS;
            case ScreenMetaCodec.CURSOR_RESIZE_EW -> CursorTypes.RESIZE_EW;
            case ScreenMetaCodec.CURSOR_RESIZE_ALL -> CursorTypes.RESIZE_ALL;
            default -> null;
        };
        if (ct != null) {
            graphics.requestCursor(ct);
        }
    }

    /** Drains queued {@code MSA1} actions from {@code marrow.screen_action_ring} on the client thread. */
    static void drainActions(Minecraft mc, Mc264Adapter ad, boolean allowRebuild) {
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtimeInstance();
        if (rt == null || !rt.isInitialized()) return;
        if (rt.screenActionRingAddress() == 0L) {
            if ((rt.activeCapsMask() & HostAbi.CAP_HUD) != 0L) {
                rt.screenActionRing();
                rt.screenNotifyRing();
            } else {
                return;
            }
        }
        boolean menuDirty = false;
        for (int i = 0; i < MAX_DRAIN_PER_CALL; i++) {
            int len = rt.pollScreenAction(ACTION_SCRATCH);
            if (len <= 0) break;
            ScreenAction act = ScreenMetaCodec.decodeAction(ACTION_SCRATCH, len);
            if (act == null) {
                rt.diagnostics().warn("SCREEN_ACTION_BAD", "Dropped malformed MSA1 record len=" + len);
                continue;
            }
            switch (act.kind()) {
                case ScreenMetaCodec.ACT_SET_MENU_BUTTON -> {
                    upsertMenuButton(act.button());
                    menuDirty = true;
                }
                case ScreenMetaCodec.ACT_CLEAR_MENU_BUTTON -> {
                    if (MENU_BUTTONS.removeIf(b -> b.ownerSlot() == act.ownerSlot() && b.idHash() == act.idHash())) {
                        menuDirty = true;
                    }
                }
                case ScreenMetaCodec.ACT_CLEAR_SLOT_MENU -> {
                    if (MENU_BUTTONS.removeIf(b -> b.ownerSlot() == act.ownerSlot())) {
                        menuDirty = true;
                    }
                    if (titleSuffixOwner == act.ownerSlot()) {
                        titleSuffixOwner = -1;
                        titleSuffix = "";
                    }
                }
                case ScreenMetaCodec.ACT_CLEAR_ALL_MENU -> {
                    if (!MENU_BUTTONS.isEmpty()) {
                        MENU_BUTTONS.clear();
                        menuDirty = true;
                    }
                    titleSuffixOwner = -1;
                    titleSuffix = "";
                }
                case ScreenMetaCodec.ACT_SET_TITLE_SUFFIX -> {
                    if (act.text().isEmpty()) {
                        titleSuffixOwner = -1;
                        titleSuffix = "";
                    } else {
                        titleSuffixOwner = act.ownerSlot();
                        titleSuffix = act.text();
                    }
                }
                case ScreenMetaCodec.ACT_CONFIRM_OPEN_URL -> handleConfirmOpenUrl(mc, ad, rt, act.text());
                case ScreenMetaCodec.ACT_OPEN_KNOWN_FOLDER -> handleOpenKnownFolder(mc, rt, act.byteArg(), act.text());
                case ScreenMetaCodec.ACT_OPEN_VANILLA_SCREEN -> handleOpenVanillaScreen(mc, ad, act.byteArg());
                case ScreenMetaCodec.ACT_SET_ACCEPT_MOD_DROP -> acceptModDrop = act.byteArg() != 0;
                case ScreenMetaCodec.ACT_REQUEST_CURSOR -> {
                    if (act.byteArg() >= 0 && act.byteArg() <= ScreenMetaCodec.CURSOR_RESIZE_ALL) {
                        requestedCursor = act.byteArg();
                    }
                }
                default -> {}
            }
        }
        if (menuDirty && allowRebuild && mc != null && mc.gui != null) {
            Screen cur = mc.gui.screen();
            if ((cur instanceof TitleScreen || cur instanceof PauseScreen) && cur instanceof ScreenAccess sa) {
                sa.marrow$rebuildWidgets();
            }
        }
    }

    private static void upsertMenuButton(MenuButton spec) {
        if (spec == null) return;
        for (int i = 0; i < MENU_BUTTONS.size(); i++) {
            MenuButton cur = MENU_BUTTONS.get(i);
            if (cur.ownerSlot() == spec.ownerSlot() && cur.idHash() == spec.idHash()) {
                MENU_BUTTONS.set(i, spec);
                return;
            }
        }
        if (MENU_BUTTONS.size() < MAX_MENU_BUTTONS) {
            MENU_BUTTONS.add(spec);
        }
    }

    private static void applyTitleIconRow(TitleScreen screen, ScreenAccess sa, Minecraft mc, List<MenuButton> specs) {
        Map<Integer, List<AbstractWidget>> byY = new HashMap<>();
        for (GuiEventListener child : screen.children()) {
            if (child instanceof AbstractWidget w && w.isVisible() && w.getWidth() == 20 && w.getHeight() == 20) {
                byY.computeIfAbsent(w.getY(), k -> new ArrayList<>()).add(w);
            }
        }
        List<AbstractWidget> row = List.of();
        int rowY = screen.height / 4 + 48 + 72 + 12;
        for (Map.Entry<Integer, List<AbstractWidget>> e : byY.entrySet()) {
            if (e.getValue().size() > row.size()) {
                row = e.getValue();
                rowY = e.getKey();
            }
        }
        List<AbstractWidget> all = new ArrayList<>(row);
        all.sort(Comparator.comparingInt(AbstractWidget::getX));
        for (MenuButton spec : specs) {
            AbstractWidget btn = createWidget(mc, spec, 0, rowY, 20, 20, true);
            sa.marrow$addRenderableWidget(btn);
            all.add(btn);
        }
        int n = all.size();
        int total = n * 20 + (n - 1) * 4;
        int startX = screen.width / 2 - total / 2;
        for (int i = 0; i < n; i++) {
            all.get(i).setX(startX + i * 24);
            all.get(i).setY(rowY);
        }
    }

    private static void applyTitleClassicShift(TitleScreen screen, ScreenAccess sa, Minecraft mc, MenuButton spec) {
        AbstractWidget anchor = findByTranslationKey(screen, spec.anchorKey());
        if (anchor == null) return;
        int anchorY = anchor.getY();
        for (GuiEventListener child : screen.children()) {
            if (child instanceof AbstractWidget w && w.isVisible()) {
                if ("title.credits".equals(translationKeyOf(w))) continue;
                if (w.getY() <= anchorY) {
                    w.setY(w.getY() - 12);
                } else {
                    w.setY(w.getY() + 12);
                }
            }
        }
        sa.marrow$addRenderableWidget(createWidget(mc, spec, screen.width / 2 - 100, anchorY + 12, 200, 20, false));
    }

    private static void applyTitleReplace(TitleScreen screen, ScreenAccess sa, Minecraft mc, MenuButton spec) {
        AbstractWidget anchor = findByTranslationKey(screen, spec.anchorKey());
        if (anchor == null) return;
        int x = anchor.getX();
        int y = anchor.getY();
        int w = anchor.getWidth();
        int h = anchor.getHeight();
        sa.marrow$removeWidget(anchor);
        sa.marrow$addRenderableWidget(createWidget(mc, spec, x, y, w, h, false));
    }

    private static void applyTitleSplitRight(TitleScreen screen, ScreenAccess sa, Minecraft mc, MenuButton spec) {
        AbstractWidget anchor = findByTranslationKey(screen, spec.anchorKey());
        if (anchor == null) return;
        anchor.setWidth(98);
        sa.marrow$addRenderableWidget(createWidget(mc, spec, screen.width / 2 + 2, anchor.getY(), 98, 20, false));
    }

    private static AbstractWidget findByTranslationKey(Screen screen, String key) {
        if (key == null || key.isEmpty()) return null;
        for (GuiEventListener child : screen.children()) {
            if (child instanceof AbstractWidget w && key.equals(translationKeyOf(w))) {
                return w;
            }
        }
        return null;
    }

    private static String translationKeyOf(AbstractWidget w) {
        Component msg = w.getMessage();
        if (msg != null && msg.getContents() instanceof TranslatableContents tc) {
            return tc.getKey();
        }
        return null;
    }

    private static AbstractWidget createWidget(
        Minecraft mc,
        MenuButton spec,
        int x,
        int y,
        int w,
        int h,
        boolean iconOnly
    ) {
        Component label = Component.literal(spec.label() != null ? spec.label() : "");
        Tooltip tip = (spec.tooltip() != null && !spec.tooltip().isEmpty())
            ? Tooltip.create(Component.literal(spec.tooltip()))
            : (iconOnly && spec.label() != null && !spec.label().isEmpty() ? Tooltip.create(label) : null);
        Button.OnPress onPress = btn -> onMenuButtonPressed(mc, spec);
        Identifier en = tryParseId(spec.spriteEnabled());
        if (en != null && (iconOnly || spec.target() == ScreenMetaCodec.TARGET_CREATE_WORLD_MORE)) {
            Identifier dis = tryParseId(spec.spriteDisabled());
            Identifier foc = tryParseId(spec.spriteFocused());
            WidgetSprites ws = new WidgetSprites(en, dis != null ? dis : en, foc != null ? foc : en);
            SpriteIconButton.DisplayState displayState = iconOnly
                ? SpriteIconButton.DisplayState.ICON_ONLY
                : SpriteIconButton.DisplayState.TEXT_AND_ICON;
            return new BadgedSpriteButton(
                x, y, w, h, label, new ScaledWidgetSprites(ws, 16, 16),
                displayState, onPress, tip, spec.showBadge());
        }
        Component textLabel = (iconOnly && spec.label() != null && spec.label().length() > 2)
            ? Component.literal(spec.label().substring(0, 1))
            : label;
        BadgedButton btn = new BadgedButton(x, y, w, h, textLabel, onPress, spec.showBadge());
        if (tip != null) {
            btn.setTooltip(tip);
        }
        return btn;
    }

    private static Identifier tryParseId(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        return Identifier.tryParse(raw);
    }

    private static void onMenuButtonPressed(Minecraft mc, MenuButton spec) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtimeInstance();
        if (rt == null || !rt.isInitialized()) return;
        int screenFlags = ScreenMetaCodec.SCREEN_FLAG_ALLOW_OVER_MENU
            | ScreenMetaCodec.SCREEN_FLAG_PAUSE
            | ScreenMetaCodec.SCREEN_FLAG_MENU_BG;
        byte[] rec = ScreenMetaCodec.encodeMenuButtonClick(
            spec.ownerSlot(), spec.actionId(), spec.openScreenId(), screenFlags);
        rt.pushScreenNotify(rec, 0, rec.length);
        if (spec.openScreenId() > 0 && spec.openScreenId() < 0xFF00) {
            int cmdFlags = HostCoreRuntime.OPEN_SCREEN_FLAG_OPEN
                | HostCoreRuntime.OPEN_SCREEN_FLAG_ALLOW_OVER_MENU
                | HostCoreRuntime.OPEN_SCREEN_FLAG_PAUSE
                | HostCoreRuntime.OPEN_SCREEN_FLAG_MENU_BG;
            ad.openMarrowScreenFromMenuButton(mc, cmdFlags);
        }
    }

    private static void handleConfirmOpenUrl(Minecraft mc, Mc264Adapter ad, HostCoreRuntime rt, String rawUrl) {
        if (mc == null || mc.gui == null || !(mc.gui.screen() instanceof MarrowScreen ms)) {
            return;
        }
        URI uri = ScreenMetaCodec.parseSafeConfirmUri(rawUrl);
        if (uri == null) return;
        ConfirmLinkScreen confirm = new ConfirmLinkScreen(yes -> {
            if (yes) {
                if (isHeadless(rt)) {
                    rt.diagnostics().info("HOST_ACTION_HEADLESS", "confirm_open_url=" + uri);
                } else {
                    Blaze3D.openUri(uri);
                }
            }
            mc.gui.setScreen(ms);
        }, uri, false);
        openVanillaChild(mc, ad, confirm);
    }

    private static void handleOpenKnownFolder(Minecraft mc, HostCoreRuntime rt, int kind, String modId) {
        if (mc == null || mc.gameDirectory == null || mc.gui == null || !(mc.gui.screen() instanceof MarrowScreen)) {
            return;
        }
        String sub = ScreenMetaCodec.knownFolderName(kind);
        if (sub == null) return;
        Path dir;
        String label = sub;
        if (kind == ScreenMetaCodec.FOLDER_MOD_EXPORTS || kind == ScreenMetaCodec.FOLDER_MOD_CONFIG) {
            if (!com.marrow.hostcore.ModExportWriter.isValidModId(modId)) {
                return;
            }
            label = sub + "/" + modId;
            try {
                dir = kind == ScreenMetaCodec.FOLDER_MOD_EXPORTS
                    ? com.marrow.hostcore.ModExportWriter.ensureModExportDir(mc.gameDirectory.toPath(), modId)
                    : com.marrow.hostcore.ModExportWriter.ensureModConfigDir(mc.gameDirectory.toPath(), modId);
            } catch (IOException e) {
                rt.diagnostics().warn("OPEN_FOLDER_FAIL", "Could not create " + label + ": " + e.getMessage());
                return;
            }
            if (dir == null) {
                rt.diagnostics().warn("OPEN_FOLDER_FAIL", "Refused unsafe mod folder " + label);
                return;
            }
        } else {
            dir = mc.gameDirectory.toPath().toAbsolutePath().normalize().resolve(sub);
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                rt.diagnostics().warn("OPEN_FOLDER_FAIL", "Could not create " + sub + ": " + e.getMessage());
                return;
            }
        }
        if (isHeadless(rt)) {
            rt.diagnostics().info("HOST_ACTION_HEADLESS", "open_known_folder=" + label);
        } else {
            Blaze3D.openPath(dir);
        }
    }

    private static void handleOpenVanillaScreen(Minecraft mc, Mc264Adapter ad, int kind) {
        if (mc == null || mc.gui == null) {
            return;
        }
        if (kind == ScreenMetaCodec.VANILLA_INVENTORY
            || kind == ScreenMetaCodec.VANILLA_CREATIVE_OR_INVENTORY
            || kind == ScreenMetaCodec.VANILLA_RETURN_PARENT) {
            Mc264Wearables.openReplacingVanillaScreen(mc, ad, kind);
            return;
        }
        if (!(mc.gui.screen() instanceof MarrowScreen ms)) {
            return;
        }
        Screen child = switch (kind) {
            case ScreenMetaCodec.VANILLA_OPTIONS -> new OptionsScreen(ms, mc.options);
            case ScreenMetaCodec.VANILLA_CREDITS -> new CreditsAndAttributionScreen(ms);
            case ScreenMetaCodec.VANILLA_KEY_BINDS -> new KeyBindsScreen(ms, mc.options);
            case ScreenMetaCodec.VANILLA_CONTROLS ->
                new net.minecraft.client.gui.screens.options.controls.ControlsScreen(ms, mc.options);
            default -> null;
        };
        if (child != null) {
            openVanillaChild(mc, ad, child);
        }
    }

    static void onMarrowScreenFilesDrop(Minecraft mc, Mc264Adapter ad, MarrowScreen ms, List<Path> paths) {
        if (!acceptModDrop || mc == null || mc.gameDirectory == null || mc.gui == null
            || paths == null || paths.isEmpty()) {
            return;
        }
        Path modsDir = mc.gameDirectory.toPath().toAbsolutePath().normalize().resolve("mods");
        List<Path> valid = new ArrayList<>();
        byte[] hdr = new byte[8];
        for (Path p : paths) {
            if (p == null || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) continue;
            Path fn = p.getFileName();
            if (fn == null) continue;
            String name = fn.toString();
            if (name.contains("..") || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) continue;
            Path dst = modsDir.resolve(name).normalize();
            if (!dst.getParent().equals(modsDir) || Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) continue;
            try {
                long sz = Files.size(p);
                if (sz < 8 || sz > MAX_DROP_FILE_BYTES) continue;
                int read;
                try (InputStream in = Files.newInputStream(p)) {
                    read = in.read(hdr);
                }
                if (ScreenMetaCodec.isValidModDropMagic(name, hdr, read)) {
                    valid.add(p);
                }
            } catch (IOException ignored) {
                // Skip unreadable dropped file.
            }
        }
        if (valid.isEmpty()) {
            SystemToast.onFileDropFailure(mc, paths.size());
            return;
        }
        String names = valid.stream().map(p -> p.getFileName().toString()).collect(Collectors.joining(", "));
        ConfirmScreen confirm = new ConfirmScreen(yes -> {
            if (yes) {
                int copied = 0;
                try {
                    Files.createDirectories(modsDir);
                    for (Path src : valid) {
                        String name = src.getFileName().toString();
                        Path dst = modsDir.resolve(name).normalize();
                        if (!dst.getParent().equals(modsDir) || Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) {
                            continue;
                        }
                        try {
                            Files.copy(src, dst);
                            copied++;
                        } catch (IOException ex) {
                            SystemToast.onPackCopyFailure(mc, name);
                        }
                    }
                } catch (IOException ex) {
                    SystemToast.onPackCopyFailure(mc, "mods");
                }
                if (copied > 0) {
                    SystemToast.add(
                        mc.gui.toastManager(),
                        SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                        Component.translatable("modmenu.dropSuccessful.line1"),
                        Component.translatable("modmenu.dropSuccessful.line2"));
                }
            }
            mc.gui.setScreen(ms);
        }, Component.translatable("modmenu.dropConfirm"), Component.literal(names));
        openVanillaChild(mc, ad, confirm);
    }

    private static void openVanillaChild(Minecraft mc, Mc264Adapter ad, Screen child) {
        ad.beginSuspendForVanillaChild();
        openingVanillaChild = true;
        try {
            mc.gui.setScreen(child);
        } finally {
            openingVanillaChild = false;
        }
        ad.syncScreenOpenFlag(mc);
    }

    private static boolean isHeadless(HostCoreRuntime rt) {
        return Boolean.getBoolean("marrow.headless") || (rt != null && rt.isHeadless());
    }

    private static Screen resolveParent(Screen screen, Screen fallback) {
        if (screen instanceof OptionsSubScreenAccess osa && osa.marrow$getLastScreen() instanceof Screen ls) {
            return ls;
        }
        if (screen instanceof OptionsScreen os && os.getLastScreen() != null) {
            return os.getLastScreen();
        }
        return fallback;
    }

    private static long hashClass(Screen s) {
        if (s == null) return 0L;
        byte[] b = s.getClass().getName().getBytes(StandardCharsets.UTF_8);
        return Xxh64.hash(b, 0, b.length, 0L);
    }

    private static int[] classify(Screen s) {
        Class<?> c = s.getClass();
        if (s instanceof MarrowScreen) return new int[] { ScreenMetaCodec.KIND_MARROW, c == MarrowScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof TitleScreen) return new int[] { ScreenMetaCodec.KIND_TITLE, c == TitleScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof PauseScreen) return new int[] { ScreenMetaCodec.KIND_PAUSE, c == PauseScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof KeyBindsScreen) return new int[] { ScreenMetaCodec.KIND_KEY_BINDS, c == KeyBindsScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof ControlsScreen) return new int[] { ScreenMetaCodec.KIND_CONTROLS, c == ControlsScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof VideoSettingsScreen) return new int[] { ScreenMetaCodec.KIND_VIDEO_SETTINGS, c == VideoSettingsScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof LanguageSelectScreen) return new int[] { ScreenMetaCodec.KIND_LANGUAGE, c == LanguageSelectScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof OptionsScreen) return new int[] { ScreenMetaCodec.KIND_OPTIONS, c == OptionsScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof AdvancementsScreen) return new int[] { ScreenMetaCodec.KIND_ADVANCEMENTS, c == AdvancementsScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof SelectWorldScreen) return new int[] { ScreenMetaCodec.KIND_SELECT_WORLD, c == SelectWorldScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof CreateWorldScreen) return new int[] { ScreenMetaCodec.KIND_CREATE_WORLD, c == CreateWorldScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof JoinMultiplayerScreen) return new int[] { ScreenMetaCodec.KIND_MULTIPLAYER, c == JoinMultiplayerScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof PackSelectionScreen) return new int[] { ScreenMetaCodec.KIND_PACK_SELECTION, c == PackSelectionScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        if (s instanceof CreditsAndAttributionScreen) return new int[] { ScreenMetaCodec.KIND_CREDITS, c == CreditsAndAttributionScreen.class ? ScreenMetaCodec.EV_EXACT_CLASS : 0 };
        return new int[] { ScreenMetaCodec.KIND_OTHER, 0 };
    }

    private static final class BadgedButton extends Button.Plain {
        private final boolean showBadge;

        BadgedButton(int x, int y, int w, int h, Component msg, OnPress onPress, boolean showBadge) {
            super(x, y, w, h, msg, onPress, DEFAULT_NARRATION);
            this.showBadge = showBadge;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor graphics) {
            super.extractContents(graphics);
            if (showBadge && this.getAlpha() >= 1.0f) {
                graphics.blitSprite(GuiPipeline.TEXTURED, BADGE_SPRITE, getX() + getWidth() - 5, getY() - 3, 8, 8);
            }
        }
    }

    private static final class BadgedSpriteButton extends SpriteIconButton {
        private final boolean showBadge;

        BadgedSpriteButton(
            int x, int y, int w, int h,
            Component msg,
            ScaledWidgetSprites sprites,
            DisplayState displayState,
            OnPress onPress,
            Tooltip tooltip,
            boolean showBadge
        ) {
            super(x, y, w, h, msg, sprites, displayState, onPress, tooltip, DEFAULT_NARRATION, false);
            this.showBadge = showBadge;
        }

        @Override
        public void extractContents(GuiGraphicsExtractor graphics) {
            super.extractContents(graphics);
            if (showBadge && this.getAlpha() >= 1.0f) {
                graphics.blitSprite(GuiPipeline.TEXTURED, BADGE_SPRITE, getX() + getWidth() - 5, getY() - 3, 8, 8);
            }
        }
    }
}