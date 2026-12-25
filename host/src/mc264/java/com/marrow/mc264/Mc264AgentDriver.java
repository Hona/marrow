package com.marrow.mc264;

import com.marrow.hostcore.CreativeTabPageLayout;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreAgent;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.InputDpiNormalizer;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.ToLongFunction;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLMouse;

/**
 * Client-only real-input driver and {@code agent.client_state_json} publisher for Minecraft {@code 26.4.1}.
 *
 * <p>Commands decoded during {@code onClientCommand} are strictly buffered into a bounded queue and
 * flushed at the end of {@code onClientTick}, after {@code drainClientCommands()} has returned and
 * outside {@code GameRenderer.render()}, so synthetic events never re-enter command-ring draining.
 * Every event is injected through vanilla {@link MouseHandler} and {@link KeyboardHandler} so
 * {@code Mc264Hooks} head-vetoes, {@link MarrowScreen}, {@code TextInputManager}, and vanilla
 * screens/keybinds are genuinely exercised.
 */
final class Mc264AgentDriver {

    private static final int MAX_QUEUE_LEN = 4096;
    private static final int MAX_SCANCODES = 512;
    private static final int MAX_INACTIVE_TEXT_WARNINGS = 8;
    private static final int MAX_QUEUE_FULL_WARNINGS = 8;
    private static final int MAX_HOLD_TICKS = 1_000_000;
    /** Upper bound for holding a queued world mouse press while awaiting join/teleport readiness (5 s). */
    static final long WORLD_CLICK_WAIT_TIMEOUT_NS = 5_000_000_000L;

    private static final int SDL_SCANCODE_LCTRL = 224;
    private static final int SDL_SCANCODE_LSHIFT = 225;
    private static final int SDL_SCANCODE_LALT = 226;
    private static final int SDL_SCANCODE_LSUPER = 227;
    private static final int SDL_SCANCODE_RCTRL = 228;
    private static final int SDL_SCANCODE_RSHIFT = 229;
    private static final int SDL_SCANCODE_RALT = 230;
    private static final int SDL_SCANCODE_RSUPER = 231;

    private sealed interface SynthEvent {}
    private record MouseEv(float x, float y, int button, int action, int flags) implements SynthEvent {}
    private record KeyEv(int glfwKey, int action, int glfwMods, int holdTicks) implements SynthEvent {}
    private record WaitEv(int ticks) implements SynthEvent {}
    private record TypeTextEv(String text) implements SynthEvent {}

    private static final ArrayDeque<SynthEvent> QUEUE = new ArrayDeque<>();
    private static final boolean[] SYNTH_KEY_DOWN = new boolean[MAX_SCANCODES];

    private static volatile boolean simFocusAllowed;
    private static volatile boolean simFocused;
    private static volatile boolean textInputActive;
    private static volatile int transientGlfwMods;

    private static int heldSdlMods;
    private static int waitTicksRemaining;
    private static long droppedTextInputChars;
    private static long droppedWorldClicks;
    private static long worldClickBlockedSinceNs;
    private static int inactiveTextWarnings;
    private static int queueFullWarnings;
    private static boolean relMovePrimed;
    private static boolean flushing;
    private static long resetGen;

    private Mc264AgentDriver() {}

    /**
     * Enables host-driven synthetic input and, on headless agent runs, eagerly loads {@link SDLMouse}
     * and fails closed unless headless {@code SDLMouse} patching succeeded before enabling simulated focus.
     */
    static void init(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isAgentEnabled() || runtime.isDedicatedServer()) {
            return;
        }
        simFocusAllowed = false;
        simFocused = false;
        if (runtime.isHeadless()) {
            // Resolve SDLMouse via class literal (zero reflection) so CoreClassTransformer patches it now.
            Objects.requireNonNull(SDLMouse.class.getName());
            HostCoreAgent.Boot.requireHeadlessMousePatched(true, false);
            simFocusAllowed = true;
            String prop = System.getProperty("marrow.agent.sim_focus", "true");
            simFocused = !"false".equalsIgnoreCase(prop);
        }
        if (runtime.isInitialized()) {
            runtime.setConfig(HostCoreRuntime.CFG_AGENT_HOST_SYNTH_INPUT, "true");
        }
    }

    static boolean isSimFocused() {
        return simFocusAllowed && simFocused;
    }

    static boolean isSynthKeyDown(int scancode) {
        if (scancode < 0 || scancode >= MAX_SCANCODES) {
            return false;
        }
        if (SYNTH_KEY_DOWN[scancode]) {
            return true;
        }
        int tm = transientGlfwMods;
        if (tm == 0) {
            return false;
        }
        return switch (scancode) {
            case SDL_SCANCODE_LSHIFT -> (tm & InputDpiNormalizer.MOD_SHIFT) != 0;
            case SDL_SCANCODE_LCTRL -> (tm & InputDpiNormalizer.MOD_CTRL) != 0;
            case SDL_SCANCODE_LALT -> (tm & InputDpiNormalizer.MOD_ALT) != 0;
            case SDL_SCANCODE_LSUPER -> (tm & InputDpiNormalizer.MOD_SUPER) != 0;
            default -> false;
        };
    }

    static void onTextInputStarted() {
        textInputActive = true;
    }

    static void onTextInputStopped() {
        textInputActive = false;
    }

    static void enqueueMouse(HostCoreRuntime runtime, byte[] payload, int offset, int length) {
        if (payload == null || length != HostAbi.CMD_SYNTH_MOUSE_BYTES
            || offset < 0 || offset > payload.length - length) {
            runtime.diagnostics().warn("SYNTH_MOUSE_BAD", "Dropped malformed CMD_SYNTH_MOUSE len=" + length);
            return;
        }
        float x = Float.intBitsToFloat(le32(payload, offset + HostAbi.CMD_SYNTH_MOUSE_OFF_X));
        float y = Float.intBitsToFloat(le32(payload, offset + HostAbi.CMD_SYNTH_MOUSE_OFF_Y));
        int button = payload[offset + HostAbi.CMD_SYNTH_MOUSE_OFF_BUTTON] & 0xFF;
        int action = payload[offset + HostAbi.CMD_SYNTH_MOUSE_OFF_ACTION] & 0xFF;
        int flags = le32(payload, offset + HostAbi.CMD_SYNTH_MOUSE_OFF_FLAGS);
        if (action == HostAbi.SYNTH_MOUSE_ACTION_WAIT_TICKS) {
            int ticks = flags < 0 ? MAX_HOLD_TICKS : Math.min(flags, MAX_HOLD_TICKS);
            if (ticks > 0) {
                offer(runtime, new WaitEv(ticks));
            }
            return;
        }
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            runtime.diagnostics().warn("SYNTH_MOUSE_BAD", "Dropped non-finite CMD_SYNTH_MOUSE coordinates");
            return;
        }
        if (action > HostAbi.SYNTH_MOUSE_ACTION_SCROLL) {
            runtime.diagnostics().warn("SYNTH_MOUSE_BAD", "Dropped unknown CMD_SYNTH_MOUSE action=" + action);
            return;
        }
        offer(runtime, new MouseEv(x, y, button, action, flags));
    }

    static void enqueueKey(HostCoreRuntime runtime, byte[] payload, int offset, int length) {
        if (payload == null || length != HostAbi.CMD_SYNTH_KEY_BYTES
            || offset < 0 || offset > payload.length - length) {
            runtime.diagnostics().warn("SYNTH_KEY_BAD", "Dropped malformed CMD_SYNTH_KEY len=" + length);
            return;
        }
        int key = le32(payload, offset + HostAbi.CMD_SYNTH_KEY_OFF_KEY);
        int action = payload[offset + HostAbi.CMD_SYNTH_KEY_OFF_ACTION] & 0xFF;
        int mods = payload[offset + HostAbi.CMD_SYNTH_KEY_OFF_MODS] & 0xFF;
        int rawHold = le32(payload, offset + HostAbi.CMD_SYNTH_KEY_OFF_HOLD_TICKS);
        if (action > HostAbi.SYNTH_KEY_ACTION_REPEAT || (mods & ~HostAbi.SYNTH_KEY_MODS_MASK) != 0) {
            runtime.diagnostics().warn("SYNTH_KEY_BAD",
                "Dropped invalid CMD_SYNTH_KEY action=" + action + " mods=" + mods);
            return;
        }
        int holdTicks = rawHold < 0 ? MAX_HOLD_TICKS : Math.min(rawHold, MAX_HOLD_TICKS);
        offer(runtime, new KeyEv(key, action, mods, holdTicks));
    }

    static void enqueueTypeText(HostCoreRuntime runtime, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        offer(runtime, new TypeTextEv(text));
    }

    private static void offer(HostCoreRuntime runtime, SynthEvent ev) {
        if (QUEUE.size() >= MAX_QUEUE_LEN) {
            if (queueFullWarnings < MAX_QUEUE_FULL_WARNINGS) {
                queueFullWarnings++;
                runtime.diagnostics().warn("SYNTH_QUEUE_FULL",
                    "Synthetic agent input queue full (" + MAX_QUEUE_LEN + "); dropping event");
            }
            return;
        }
        QUEUE.addLast(ev);
    }

    /** Clears queued synthetic events and held synthetic keys/modifiers. */
    static void reset(boolean fullShutdown) {
        resetGen++;
        QUEUE.clear();
        Arrays.fill(SYNTH_KEY_DOWN, false);
        heldSdlMods = 0;
        transientGlfwMods = 0;
        waitTicksRemaining = 0;
        worldClickBlockedSinceNs = 0L;
        relMovePrimed = false;
        inactiveTextWarnings = 0;
        queueFullWarnings = 0;
        if (fullShutdown) {
            simFocused = false;
            simFocusAllowed = false;
            textInputActive = false;
            droppedTextInputChars = 0L;
            droppedWorldClicks = 0L;
        }
    }

    /**
     * Pure predicate deciding whether a queued mouse event is an in-world button press that must
     * wait for client/server load and teleport confirmation so the server does not silently drop it.
     * Interactive screens (including {@code DeathScreen}, {@code PauseScreen}, and Marrow screens)
     * and button releases are never deferred.
     */
    static boolean shouldDeferWorldMousePress(
        int action,
        boolean inWorld,
        boolean hasOverlay,
        boolean marrowScreenOpen,
        boolean hasInteractiveScreen,
        boolean loadingScreen,
        boolean clientLoaded,
        boolean hasSingleplayerServer,
        boolean serverPlayerReady
    ) {
        if (action != HostAbi.SYNTH_MOUSE_ACTION_DOWN
            || !inWorld
            || hasOverlay
            || marrowScreenOpen
            || hasInteractiveScreen) {
            return false;
        }
        return loadingScreen || !clientLoaded || (hasSingleplayerServer && !serverPlayerReady);
    }

    /** Pure predicate computing {@code client.ready} in {@code agent.client_state_json}. */
    static boolean isClientWorldReady(
        boolean hasLevel,
        boolean hasPlayer,
        boolean hasGui,
        boolean hasOverlay,
        boolean gameLoadFinished,
        boolean clientLoaded,
        boolean hasSingleplayerServer,
        boolean serverPlayerReady
    ) {
        return hasLevel
            && hasPlayer
            && hasGui
            && !hasOverlay
            && gameLoadFinished
            && clientLoaded
            && (!hasSingleplayerServer || serverPlayerReady);
    }

    /** Pure check for whether a deferred world mouse press exceeded {@code timeoutNs}. */
    static boolean isWorldClickWaitExpired(long blockedSinceNs, long nowNs, long timeoutNs) {
        return blockedSinceNs != 0L && (nowNs - blockedSinceNs) >= timeoutNs;
    }

    private static void dropTrailingTapRelease(int button) {
        SynthEvent next = QUEUE.peekFirst();
        if (next instanceof MouseEv up
            && up.action() == HostAbi.SYNTH_MOUSE_ACTION_UP
            && up.button() == button) {
            QUEUE.pollFirst();
            return;
        }
        if (next instanceof WaitEv) {
            SynthEvent wait = QUEUE.pollFirst();
            SynthEvent after = QUEUE.peekFirst();
            if (after instanceof MouseEv up
                && up.action() == HostAbi.SYNTH_MOUSE_ACTION_UP
                && up.button() == button) {
                QUEUE.pollFirst();
            } else {
                QUEUE.addFirst(wait);
            }
        }
    }

    /**
     * Drains queued synthetic events for one client tick, pausing when a {@code hold_ticks} or
     * {@code WAIT_TICKS} barrier is encountered so presses span real ticks and rendered frames,
     * and deferring in-world mouse presses while join load or teleport confirmation is pending.
     */
    static void flush(Minecraft mc, HostCoreRuntime runtime, boolean marrowScreenOpen) {
        if (flushing || mc == null || runtime == null) {
            return;
        }
        if (waitTicksRemaining > 0) {
            waitTicksRemaining--;
            if (waitTicksRemaining > 0) {
                return;
            }
        }
        if (QUEUE.isEmpty()) {
            worldClickBlockedSinceNs = 0L;
            return;
        }
        Window win = mc.getWindow();
        long wh = win != null ? win.handle() : 0L;
        if (wh == 0L) {
            return;
        }
        flushing = true;
        final long gen = resetGen;
        try {
            int budget = MAX_QUEUE_LEN;
            while (resetGen == gen && !QUEUE.isEmpty() && budget-- > 0) {
                SynthEvent head = QUEUE.peekFirst();
                if (head instanceof MouseEv m && m.action() == HostAbi.SYNTH_MOUSE_ACTION_DOWN) {
                    Screen screen = mc.gui != null ? mc.gui.screen() : null;
                    Overlay overlay = mc.gui != null ? mc.gui.overlay() : null;
                    boolean loadingScreen = screen instanceof LevelLoadingScreen;
                    boolean hasInteractiveScreen = screen != null && !loadingScreen;
                    ClientPacketListener conn = mc.getConnection();
                    boolean clientLoaded = conn != null && conn.hasClientLoaded();
                    boolean hasSp = mc.hasSingleplayerServer();
                    boolean serverReady = !hasSp || Mc264ServerState.isPrimaryPlayerReadyForInput();
                    if (shouldDeferWorldMousePress(
                        m.action(),
                        mc.level != null && mc.player != null && mc.gui != null,
                        overlay != null,
                        marrowScreenOpen,
                        hasInteractiveScreen,
                        loadingScreen,
                        clientLoaded,
                        hasSp,
                        serverReady
                    )) {
                        long nowNs = System.nanoTime();
                        if (worldClickBlockedSinceNs == 0L) {
                            worldClickBlockedSinceNs = nowNs == 0L ? 1L : nowNs;
                            return;
                        }
                        if (!isWorldClickWaitExpired(worldClickBlockedSinceNs, nowNs, WORLD_CLICK_WAIT_TIMEOUT_NS)) {
                            return;
                        }
                        QUEUE.pollFirst();
                        dropTrailingTapRelease(m.button());
                        worldClickBlockedSinceNs = 0L;
                        droppedWorldClicks++;
                        runtime.diagnostics().warn(
                            "SYNTH_CLICK_DROPPED",
                            "Dropped synthetic world mouse press (button=" + m.button()
                                + ") after waiting " + (WORLD_CLICK_WAIT_TIMEOUT_NS / 1_000_000L)
                                + " ms for player readiness (client_loaded=" + clientLoaded
                                + ", loading_screen=" + loadingScreen
                                + ", server_readiness=" + Mc264ServerState.primaryReadinessBits() + ")"
                        );
                        continue;
                    }
                }
                worldClickBlockedSinceNs = 0L;
                SynthEvent ev = QUEUE.pollFirst();
                switch (ev) {
                    case WaitEv(int ticks) -> {
                        if (ticks > 0) {
                            waitTicksRemaining = ticks;
                            return;
                        }
                    }
                    case MouseEv m -> dispatchMouse(mc, win, wh, runtime, m, gen);
                    case KeyEv k -> {
                        dispatchKey(mc, wh, runtime, k.glfwKey(), k.action(), k.glfwMods());
                        if (resetGen != gen) {
                            return;
                        }
                        if (k.holdTicks() > 0) {
                            waitTicksRemaining = k.holdTicks();
                            return;
                        }
                    }
                    case TypeTextEv(String text) -> dispatchTypeText(mc, wh, runtime, text, gen);
                }
            }
        } finally {
            transientGlfwMods = 0;
            flushing = false;
        }
    }

    private static void dispatchMouse(
        Minecraft mc,
        Window win,
        long wh,
        HostCoreRuntime runtime,
        MouseEv ev,
        long gen
    ) {
        MouseHandler mh = mc.mouseHandler;
        if (mh == null) {
            return;
        }
        boolean fbSpace = (ev.flags() & HostAbi.SYNTH_MOUSE_FLAG_FRAMEBUFFER) != 0;
        boolean relative = (ev.flags() & HostAbi.SYNTH_MOUSE_FLAG_RELATIVE) != 0;
        int glfwMods = (ev.flags() & HostAbi.SYNTH_MOUSE_MODS_MASK) >>> HostAbi.SYNTH_MOUSE_MODS_SHIFT;

        if (ev.action() == HostAbi.SYNTH_MOUSE_ACTION_SCROLL) {
            int effSdlMods = heldSdlMods | InputDpiNormalizer.glfwToSdlMods(glfwMods);
            int prevMods = runtime.inputNormalizer().getKeyModsMask();
            int prevTransient = transientGlfwMods;
            transientGlfwMods = glfwMods;
            runtime.inputNormalizer().setKeyModsMask(InputDpiNormalizer.sdlMods(effSdlMods));
            try {
                mh.onScroll(wh, ev.x(), ev.y());
            } finally {
                if (resetGen == gen) {
                    transientGlfwMods = prevTransient;
                    runtime.inputNormalizer().setKeyModsMask(
                        glfwMods != 0 ? InputDpiNormalizer.sdlMods(heldSdlMods) : prevMods);
                } else {
                    transientGlfwMods = 0;
                }
            }
            return;
        }

        double sx = toScreenX(win, ev.x(), fbSpace);
        double sy = toScreenY(win, ev.y(), fbSpace);

        if (ev.action() == HostAbi.SYNTH_MOUSE_ACTION_MOVE) {
            if (relative) {
                double curX = currentScreenX(mh, win);
                double curY = currentScreenY(mh, win);
                if (!relMovePrimed || mh.isMouseGrabbed()) {
                    // Clear MouseHandler.ignoreFirstMove without injecting any turn delta.
                    mh.onMove(wh, curX, curY, 0.0, 0.0);
                    if (resetGen != gen) {
                        return;
                    }
                    relMovePrimed = true;
                }
                mh.onMove(wh, curX + sx, curY + sy, sx, sy);
            } else {
                mh.onMove(wh, sx, sy, 0.0, 0.0);
                if (resetGen == gen) {
                    relMovePrimed = true;
                }
            }
            // Flush accumulated movement immediately while a screen is open so queued drag
            // waypoints inside the same tick never coalesce and skip intermediate slots.
            if (resetGen == gen && mc.gui != null && mc.gui.screen() != null && !mh.isMouseGrabbed()) {
                int prevTransient = transientGlfwMods;
                int prevMods = runtime.inputNormalizer().getKeyModsMask();
                if (glfwMods != 0) {
                    transientGlfwMods = glfwMods;
                    int effSdl = heldSdlMods | InputDpiNormalizer.glfwToSdlMods(glfwMods);
                    runtime.inputNormalizer().setKeyModsMask(InputDpiNormalizer.sdlMods(effSdl));
                }
                try {
                    mh.handleAccumulatedMovement();
                } finally {
                    if (resetGen == gen) {
                        transientGlfwMods = prevTransient;
                        if (glfwMods != 0) {
                            runtime.inputNormalizer().setKeyModsMask(prevMods);
                        }
                    } else {
                        transientGlfwMods = 0;
                    }
                }
            }
            return;
        }

        int sdlButton = InputDpiNormalizer.glfwToSdlButton(ev.button());
        if (sdlButton < 0) {
            runtime.diagnostics().warn("SYNTH_MOUSE_BAD", "Dropped unmapped mouse button=" + ev.button());
            return;
        }
        if (!relative) {
            Screen screen = mc.gui != null ? mc.gui.screen() : null;
            if (screen == null && !mh.isMouseGrabbed()) {
                // Avoid turning the camera from a stale (0, 0) cursor before the click grabs the mouse.
                mh.setIgnoreFirstMove();
            }
            mh.onMove(wh, sx, sy, 0.0, 0.0);
            if (resetGen != gen) {
                return;
            }
            relMovePrimed = true;
        }
        int sdlMods = heldSdlMods | InputDpiNormalizer.glfwToSdlMods(glfwMods);
        int mcAction = ev.action() == HostAbi.SYNTH_MOUSE_ACTION_DOWN
            ? InputConstants.PRESS
            : InputConstants.RELEASE;
        int prevTransient = transientGlfwMods;
        transientGlfwMods = glfwMods;
        try {
            mh.onButton(wh, new MouseButtonInfo(sdlButton, sdlMods), mcAction);
        } finally {
            if (resetGen == gen) {
                transientGlfwMods = prevTransient;
                if (glfwMods != 0 && mcAction == InputConstants.RELEASE) {
                    runtime.inputNormalizer().setKeyModsMask(InputDpiNormalizer.sdlMods(heldSdlMods));
                }
            } else {
                transientGlfwMods = 0;
            }
        }
    }

    private static void dispatchKey(
        Minecraft mc,
        long wh,
        HostCoreRuntime runtime,
        int glfwKey,
        int action,
        int extraGlfwMods
    ) {
        KeyboardHandler kh = mc.keyboardHandler;
        if (kh == null) {
            return;
        }
        int scan = InputDpiNormalizer.glfwToSdlScancode(glfwKey);
        if (scan < 0 || scan >= MAX_SCANCODES) {
            runtime.diagnostics().warn("SYNTH_KEY_BAD", "Dropped unmapped GLFW key=" + glfwKey);
            return;
        }
        dispatchScancode(kh, wh, runtime, scan, action, extraGlfwMods);
    }

    private static void dispatchScancode(
        KeyboardHandler kh,
        long wh,
        HostCoreRuntime runtime,
        int scan,
        int action,
        int extraGlfwMods
    ) {
        boolean down = action != HostAbi.SYNTH_KEY_ACTION_UP;
        boolean repeat = action == HostAbi.SYNTH_KEY_ACTION_REPEAT;
        SYNTH_KEY_DOWN[scan] = down;
        int modBit = scancodeToSdlModBit(scan);
        if (modBit != 0) {
            if (down) {
                heldSdlMods |= modBit;
            } else {
                heldSdlMods &= ~modBit;
            }
        }
        int sdlMods = heldSdlMods | InputDpiNormalizer.glfwToSdlMods(extraGlfwMods);
        int keycode = SDLKeyboard.SDL_GetKeyFromScancode(scan, (short) sdlMods, false);
        int mcAction = repeat
            ? InputConstants.REPEAT
            : (down ? InputConstants.PRESS : InputConstants.RELEASE);
        final long gen = resetGen;
        int prevTransient = transientGlfwMods;
        transientGlfwMods = extraGlfwMods;
        try {
            kh.keyPress(wh, mcAction, new KeyEvent(scan, keycode, sdlMods, repeat));
        } finally {
            if (resetGen == gen) {
                transientGlfwMods = prevTransient;
                if (extraGlfwMods != 0 && !down) {
                    runtime.inputNormalizer().setKeyModsMask(InputDpiNormalizer.sdlMods(heldSdlMods));
                }
            } else {
                transientGlfwMods = 0;
            }
        }
    }

    private static void dispatchTypeText(Minecraft mc, long wh, HostCoreRuntime runtime, String text, long gen) {
        KeyboardHandler kh = mc.keyboardHandler;
        if (kh == null) {
            return;
        }
        int i = 0;
        while (i < text.length() && resetGen == gen) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp >= 0x20 && cp <= 0x7E) {
                int packed = asciiToGlfwKeyAndShift(cp);
                int glfwKey = packed & 0xFFFF;
                int extraMods = (packed >>> 16) != 0 ? InputDpiNormalizer.MOD_SHIFT : 0;
                int scan = InputDpiNormalizer.glfwToSdlScancode(glfwKey);
                if (scan >= 0 && scan < MAX_SCANCODES) {
                    dispatchScancode(kh, wh, runtime, scan, HostAbi.SYNTH_KEY_ACTION_DOWN, extraMods);
                    if (resetGen != gen) {
                        return;
                    }
                }
                emitGatedTextInput(kh, wh, runtime, String.valueOf((char) cp));
                if (resetGen != gen) {
                    return;
                }
                if (scan >= 0 && scan < MAX_SCANCODES) {
                    dispatchScancode(kh, wh, runtime, scan, HostAbi.SYNTH_KEY_ACTION_UP, extraMods);
                    if (resetGen != gen) {
                        return;
                    }
                }
            } else if (cp >= 0x80 && !(cp >= 0xD800 && cp <= 0xDFFF)) {
                emitGatedTextInput(kh, wh, runtime, new String(Character.toChars(cp)));
            }
        }
    }

    private static void emitGatedTextInput(KeyboardHandler kh, long wh, HostCoreRuntime runtime, String ch) {
        if (textInputActive) {
            kh.textInput(wh, ch);
            return;
        }
        droppedTextInputChars++;
        if (inactiveTextWarnings < MAX_INACTIVE_TEXT_WARNINGS) {
            inactiveTextWarnings++;
            runtime.diagnostics().warn(
                "SYNTH_TEXT_INPUT_INACTIVE",
                "Dropped synthetic textInput because TextInputManager is inactive (total="
                    + droppedTextInputChars + ")");
        }
    }

    /** Packs {@code glfwKey | (needShift ? (1 << 16) : 0)} for printable US-QWERTY ASCII {@code 0x20..0x7E}. */
    private static int asciiToGlfwKeyAndShift(int cp) {
        if (cp >= 'a' && cp <= 'z') return 'A' + (cp - 'a');
        if (cp >= 'A' && cp <= 'Z') return cp | (1 << 16);
        if (cp >= '0' && cp <= '9') return cp;
        return switch (cp) {
            case ' ', '-', '=', '[', ']', '\\', ';', '\'', '`', ',', '.', '/' -> cp;
            case '!' -> '1' | (1 << 16);
            case '@' -> '2' | (1 << 16);
            case '#' -> '3' | (1 << 16);
            case '$' -> '4' | (1 << 16);
            case '%' -> '5' | (1 << 16);
            case '^' -> '6' | (1 << 16);
            case '&' -> '7' | (1 << 16);
            case '*' -> '8' | (1 << 16);
            case '(' -> '9' | (1 << 16);
            case ')' -> '0' | (1 << 16);
            case '_' -> '-' | (1 << 16);
            case '+' -> '=' | (1 << 16);
            case '{' -> '[' | (1 << 16);
            case '}' -> ']' | (1 << 16);
            case '|' -> '\\' | (1 << 16);
            case ':' -> ';' | (1 << 16);
            case '"' -> '\'' | (1 << 16);
            case '~' -> '`' | (1 << 16);
            case '<' -> ',' | (1 << 16);
            case '>' -> '.' | (1 << 16);
            case '?' -> '/' | (1 << 16);
            default -> 0;
        };
    }

    private static int scancodeToSdlModBit(int scan) {
        return switch (scan) {
            case SDL_SCANCODE_LSHIFT -> 0x0001;
            case SDL_SCANCODE_RSHIFT -> 0x0002;
            case SDL_SCANCODE_LCTRL -> 0x0040;
            case SDL_SCANCODE_RCTRL -> 0x0080;
            case SDL_SCANCODE_LALT -> 0x0100;
            case SDL_SCANCODE_RALT -> 0x0200;
            case SDL_SCANCODE_LSUPER -> 0x0400;
            case SDL_SCANCODE_RSUPER -> 0x0800;
            default -> 0;
        };
    }

    private static double toScreenX(Window win, float x, boolean fbSpace) {
        int screenW = win.getScreenWidth();
        int denom = fbSpace ? win.getWidth() : win.getGuiScaledWidth();
        if (screenW <= 0 || denom <= 0) {
            return x;
        }
        return (double) x * (double) screenW / (double) denom;
    }

    private static double toScreenY(Window win, float y, boolean fbSpace) {
        int screenH = win.getScreenHeight();
        int denom = fbSpace ? win.getHeight() : win.getGuiScaledHeight();
        if (screenH <= 0 || denom <= 0) {
            return y;
        }
        return (double) y * (double) screenH / (double) denom;
    }

    private static double currentScreenX(MouseHandler mh, Window win) {
        int screenW = win.getScreenWidth();
        int guiW = win.getGuiScaledWidth();
        if (screenW <= 0 || guiW <= 0) {
            return 0.0;
        }
        return mh.getScaledXPos(win) * (double) screenW / (double) guiW;
    }

    private static double currentScreenY(MouseHandler mh, Window win) {
        int screenH = win.getScreenHeight();
        int guiH = win.getGuiScaledHeight();
        if (screenH <= 0 || guiH <= 0) {
            return 0.0;
        }
        return mh.getScaledYPos(win) * (double) screenH / (double) guiH;
    }

    static void publishClientState(
        Minecraft mc,
        HostCoreRuntime runtime,
        boolean marrowScreenOpen,
        ToLongFunction<ItemStack> metaLookup
    ) {
        if (mc == null || runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        Window win = mc.getWindow();
        long wh = win != null ? win.handle() : 0L;
        MouseHandler mh = mc.mouseHandler;
        Screen screen = mc.gui != null ? mc.gui.screen() : null;
        Overlay overlay = mc.gui != null ? mc.gui.overlay() : null;
        ClientPacketListener conn = mc.getConnection();
        boolean clientLoaded = conn != null && conn.hasClientLoaded();
        boolean hasSp = mc.hasSingleplayerServer();
        boolean serverReady = !hasSp || Mc264ServerState.isPrimaryPlayerReadyForInput();
        boolean ready = isClientWorldReady(
            mc.level != null,
            mc.player != null,
            mc.gui != null,
            overlay != null,
            mc.isGameLoadFinished(),
            clientLoaded,
            hasSp,
            serverReady
        );
        boolean sdlTextActive = wh != 0L && SDLKeyboard.SDL_TextInputActive(wh);
        boolean keyAttack = mc.options != null && mc.options.keyAttack != null && mc.options.keyAttack.isDown();
        boolean keyUse = mc.options != null && mc.options.keyUse != null && mc.options.keyUse.isDown();
        boolean keyShift = mc.options != null && mc.options.keyShift != null && mc.options.keyShift.isDown();
        double mouseGuiX = (mh != null && win != null) ? mh.getScaledXPos(win) : 0.0;
        double mouseGuiY = (mh != null && win != null) ? mh.getScaledYPos(win) : 0.0;
        int winW = win != null ? win.getScreenWidth() : 0;
        int winH = win != null ? win.getScreenHeight() : 0;
        int fbW = win != null ? win.getWidth() : 0;
        int fbH = win != null ? win.getHeight() : 0;
        int guiW = win != null ? win.getGuiScaledWidth() : 0;
        int guiH = win != null ? win.getGuiScaledHeight() : 0;
        int guiScale = win != null ? win.getGuiScale() : 0;
        int queueLen = QUEUE.size() + (waitTicksRemaining > 0 ? 1 : 0);

        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ready\":").append(ready);
        sb.append(",\"client_loaded\":").append(clientLoaded);
        sb.append(",\"screen_class\":");
        if (screen != null) {
            HostCoreRuntime.appendJsonString(sb, screen.getClass().getName());
        } else {
            sb.append("null");
        }
        sb.append(",\"overlay_class\":");
        if (overlay != null) {
            HostCoreRuntime.appendJsonString(sb, overlay.getClass().getName());
        } else {
            sb.append("null");
        }
        sb.append(",\"marrow_screen_open\":").append(marrowScreenOpen);
        sb.append(",\"window_focused\":").append(win != null && win.isFocused());
        sb.append(",\"mouse_grabbed\":").append(mh != null && mh.isMouseGrabbed());
        sb.append(",\"text_input_active\":").append(textInputActive);
        sb.append(",\"sdl_text_input_active\":").append(sdlTextActive);
        sb.append(",\"key_attack_down\":").append(keyAttack);
        sb.append(",\"key_use_down\":").append(keyUse);
        sb.append(",\"key_shift_down\":").append(keyShift);
        sb.append(",\"mouse_gui\":[");
        Mc264ServerState.appendFinite(sb, mouseGuiX);
        sb.append(',');
        Mc264ServerState.appendFinite(sb, mouseGuiY);
        sb.append("],\"window_size\":[").append(winW).append(',').append(winH);
        sb.append("],\"fb_size\":[").append(fbW).append(',').append(fbH);
        sb.append("],\"gui_size\":[").append(guiW).append(',').append(guiH);
        sb.append("],\"gui_scale\":").append(guiScale);
        sb.append(",\"dropped_text_input_chars\":").append(droppedTextInputChars);
        sb.append(",\"dropped_world_clicks\":").append(droppedWorldClicks);
        sb.append(",\"synth_queue_len\":").append(queueLen);
        net.minecraft.client.Camera mainCam = mc.gameRenderer != null ? mc.gameRenderer.mainCamera() : null;
        sb.append(",\"smooth_camera\":").append(mc.options != null && mc.options.smoothCamera);
        sb.append(",\"fov_option\":").append(mc.options != null && mc.options.fov() != null ? mc.options.fov().get().intValue() : 70);
        sb.append(",\"camera_fov_deg\":");
        Mc264ServerState.appendFinite(sb, (mainCam != null && mainCam.isInitialized()) ? mainCam.getFov() : 0.0);
        sb.append(",\"fov_scale\":");
        Mc264ServerState.appendFinite(sb, runtime.renderFrameSync().getFovScale());
        sb.append(",\"hand_hidden\":").append(Mc264Adapter.shouldHideFirstPersonHand());
        sb.append(",\"block_outline_hidden\":").append(Mc264Adapter.shouldSuppressBlockOutline());
        sb.append(",\"camera_type\":");
        HostCoreRuntime.appendJsonString(sb,
            (mc.options != null && mc.options.getCameraType() != null) ? mc.options.getCameraType().name() : "FIRST_PERSON");
        boolean camInit = mainCam != null && mainCam.isInitialized() && mainCam.position() != null;
        sb.append(",\"camera_pos\":[");
        Mc264ServerState.appendFinite(sb, camInit ? mainCam.position().x : 0.0);
        sb.append(',');
        Mc264ServerState.appendFinite(sb, camInit ? mainCam.position().y : 0.0);
        sb.append(',');
        Mc264ServerState.appendFinite(sb, camInit ? mainCam.position().z : 0.0);
        sb.append("],\"camera_yaw\":");
        Mc264ServerState.appendFinite(sb, camInit ? mainCam.yRot() : 0.0);
        sb.append(",\"camera_pitch\":");
        Mc264ServerState.appendFinite(sb, camInit ? mainCam.xRot() : 0.0);
        sb.append(",\"camera_detached\":").append(mainCam != null && mainCam.isDetached());
        sb.append(",\"camera_override_active\":").append(Mc264DetachedCamera.isActive());
        sb.append(",\"smart_cull\":").append(mc.smartCull);
        sb.append(",\"crosshair\":");
        appendCrosshair(sb, mc);
        sb.append(",\"creative\":");
        if (screen instanceof CreativeModeInventoryScreen) {
            CreativeTabPageLayout.appendCreativeJson(
                sb,
                BuiltInRegistries.CREATIVE_MODE_TAB.size(),
                CreativeTabPages.selectedTabId(),
                CreativeTabPages.selectedTabItemCount(),
                CreativeTabPages.currentPage(),
                CreativeTabPages.pageCount(),
                CreativeTabPages.prevButtonBounds(),
                CreativeTabPages.nextButtonBounds()
            );
        } else {
            sb.append("null");
        }
        sb.append(",\"menu\":");
        Mc264ContainerScreen.appendAgentMenuJson(sb, mc, screen);
        sb.append(",\"screen_widgets\":");
        appendScreenWidgets(sb, screen, marrowScreenOpen);
        sb.append(",\"player\":");
        LocalPlayer p = mc.player;
        if (p == null) {
            sb.append("null");
        } else {
            ItemStack carried = p.containerMenu != null ? p.containerMenu.getCarried() : ItemStack.EMPTY;
            sb.append("{\"pos\":[");
            Mc264ServerState.appendFinite(sb, p.getX());
            sb.append(',');
            Mc264ServerState.appendFinite(sb, p.getY());
            sb.append(',');
            Mc264ServerState.appendFinite(sb, p.getZ());
            sb.append("],\"eye_height\":");
            double eyeHeight = p.getEyeHeight();
            Mc264ServerState.appendFinite(sb, eyeHeight > 0.0 ? eyeHeight : 0.0);
            sb.append(",\"yaw\":");
            Mc264ServerState.appendFinite(sb, p.getYRot());
            sb.append(",\"pitch\":");
            Mc264ServerState.appendFinite(sb, p.getXRot());
            sb.append(",\"selected_slot\":").append(p.getInventory() != null ? p.getInventory().getSelectedSlot() : 0);
            sb.append(",\"carried\":");
            Mc264ServerState.appendStack(sb, carried, metaLookup);
            sb.append('}');
        }
        sb.append('}');
        runtime.publishClientStateJson(sb.toString());
    }

    private static final int MAX_SCREEN_WIDGETS = 64;
    private static final int MAX_WIDGET_LABEL_CHARS = 128;

    private static void appendScreenWidgets(StringBuilder sb, Screen screen, boolean marrowScreenOpen) {
        if (screen == null || marrowScreenOpen) {
            sb.append("[]");
            return;
        }
        sb.append('[');
        int[] count = new int[1];
        collectScreenWidgets(sb, screen.children(), 0, count);
        sb.append(']');
    }

    private static void collectScreenWidgets(
        StringBuilder sb,
        java.util.List<? extends GuiEventListener> children,
        int depth,
        int[] count
    ) {
        if (children == null || depth > 3) {
            return;
        }
        for (GuiEventListener child : children) {
            if (count[0] >= MAX_SCREEN_WIDGETS) {
                return;
            }
            if (child instanceof AbstractWidget w) {
                if (!w.isVisible()) {
                    continue;
                }
                if (child instanceof ContainerEventHandler ceh && !ceh.children().isEmpty()) {
                    collectScreenWidgets(sb, ceh.children(), depth + 1, count);
                    continue;
                }
                if (count[0] > 0) {
                    sb.append(',');
                }
                count[0]++;
                String key = null;
                String label = "";
                if (w.getMessage() != null) {
                    if (w.getMessage().getContents() instanceof TranslatableContents tc) {
                        key = tc.getKey();
                    }
                    String s = w.getMessage().getString();
                    if (s != null) {
                        label = s.length() > MAX_WIDGET_LABEL_CHARS ? s.substring(0, MAX_WIDGET_LABEL_CHARS) : s;
                    }
                }
                sb.append("{\"key\":");
                if (key != null) {
                    HostCoreRuntime.appendJsonString(sb, key);
                } else {
                    sb.append("null");
                }
                sb.append(",\"label\":");
                HostCoreRuntime.appendJsonString(sb, label);
                sb.append(",\"x\":").append(w.getX());
                sb.append(",\"y\":").append(w.getY());
                sb.append(",\"w\":").append(w.getWidth());
                sb.append(",\"h\":").append(w.getHeight());
                sb.append(",\"active\":").append(w.isActive());
                sb.append(",\"visible\":").append(w.isVisible());
                sb.append('}');
            } else if (child instanceof ContainerEventHandler ceh) {
                collectScreenWidgets(sb, ceh.children(), depth + 1, count);
            }
        }
    }

    private static void appendCrosshair(StringBuilder sb, Minecraft mc) {
        HitResult hr = mc.hitResult;
        if (hr == null || mc.level == null || hr.getType() == HitResult.Type.MISS) {
            sb.append("{\"type\":\"miss\"}");
            return;
        }
        if (hr.getType() == HitResult.Type.BLOCK && hr instanceof BlockHitResult bhr) {
            BlockPos bp = bhr.getBlockPos();
            if (bp == null) {
                sb.append("{\"type\":\"miss\"}");
                return;
            }
            Direction dir = bhr.getDirection();
            BlockState st = mc.level.getBlockState(bp);
            Identifier key = BuiltInRegistries.BLOCK.getKey(st.getBlock());
            sb.append("{\"type\":\"block\",\"pos\":[")
                .append(bp.getX()).append(',').append(bp.getY()).append(',').append(bp.getZ())
                .append("],\"face\":");
            HostCoreRuntime.appendJsonString(sb, dir != null ? dir.getName() : "up");
            sb.append(",\"id\":");
            HostCoreRuntime.appendJsonString(sb, key != null ? key.toString() : "minecraft:air");
            sb.append('}');
            return;
        }
        if (hr.getType() == HitResult.Type.ENTITY && hr instanceof EntityHitResult ehr) {
            Entity ent = ehr.getEntity();
            if (ent == null) {
                sb.append("{\"type\":\"miss\"}");
                return;
            }
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(ent.getType());
            sb.append("{\"type\":\"entity\",\"id\":");
            HostCoreRuntime.appendJsonString(sb, key != null ? key.toString() : "minecraft:unknown");
            sb.append('}');
            return;
        }
        sb.append("{\"type\":\"miss\"}");
    }

    private static int le32(byte[] b, int i) {
        return (b[i] & 0xFF)
            | ((b[i + 1] & 0xFF) << 8)
            | ((b[i + 2] & 0xFF) << 16)
            | ((b[i + 3] & 0xFF) << 24);
    }
}
