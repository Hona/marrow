package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.function.IntSupplier;

/**
 * Normalizes viewport dimensions, integer GUI scale, mouse coordinates, scroll
 * deltas, character input events, modifier masks, and single-press Escape
 * handling to Marrow's physical-framebuffer-pixel contract.
 *
 * <p>Pure Java 8 with zero external dependencies. Wire offsets, event IDs, and
 * modifier bits match {@code packages/core/wire/abi_schema.blood} and
 * {@code packages/sdk/lib.blood}.
 */
public final class InputDpiNormalizer {

    // HostFrame offsets (packages/core/wire/abi_schema.blood).
    public static final int HF_FB_WIDTH = 0x040;
    public static final int HF_FB_HEIGHT = 0x044;
    public static final int HF_WIN_WIDTH = 0x048;
    public static final int HF_WIN_HEIGHT = 0x04C;
    public static final int HF_GUI_SCALE = 0x050;
    public static final int HF_MOUSE_X = 0x170;
    public static final int HF_MOUSE_Y = 0x174;
    public static final int HF_SCROLL_DX = 0x178;
    public static final int HF_SCROLL_DY = 0x17C;
    public static final int HF_KEY_MODS_MASK = 0x1F1;
    public static final int MIN_HOST_FRAME_BYTES = 0x1F2;

    // EventRecord layout: u16 kind, u16 mods, i32 a, i32 b, u32 c (16 bytes LE).
    public static final int EVENT_RECORD_BYTES = 16;
    public static final int EV_KEY = 1;
    public static final int EV_CHAR = 2;
    public static final int EV_MOUSE_BTN = 3;
    public static final int EV_SCROLL = 4;

    // GLFW-compatible key actions and Escape key code.
    public static final int KEY_ACTION_RELEASE = 0;
    public static final int KEY_ACTION_PRESS = 1;
    public static final int KEY_ACTION_REPEAT = 2;
    public static final int KEY_ESCAPE = 256;

    // Active modifier mask bits stored in HF_KEY_MODS_MASK (0x1F1) and EventRecord.mods.
    public static final int MOD_NONE = 0;
    public static final int MOD_SHIFT = 1 << 0;
    public static final int MOD_CTRL = 1 << 1;
    public static final int MOD_ALT = 1 << 2;
    public static final int MOD_SUPER = 1 << 3;
    public static final int MOD_MASK = MOD_SHIFT | MOD_CTRL | MOD_ALT | MOD_SUPER;

    /** SDL uses USB scancodes. The SDK and agent use GLFW key numbers, not typed characters. */
    public static int sdlKey(int scan) {
        if (scan >= 4 && scan <= 29) return 'A' + scan - 4;
        if (scan >= 30 && scan <= 38) return '1' + scan - 30;
        if (scan >= 58 && scan <= 69) return 290 + scan - 58;    // F1..F12
        if (scan >= 89 && scan <= 97) return 321 + scan - 89;    // keypad 1..9
        if (scan >= 104 && scan <= 115) return 302 + scan - 104; // F13..F24
        return switch (scan) {
            case 39 -> '0';
            case 40 -> 257; // Return
            case 41 -> KEY_ESCAPE;
            case 42 -> 259; // Backspace
            case 43 -> 258; // Tab
            case 44 -> ' ';
            case 45 -> '-';
            case 46 -> '=';
            case 47 -> '[';
            case 48 -> ']';
            case 49 -> '\\';
            case 51 -> ';';
            case 52 -> '\'';
            case 53 -> '`';
            case 54 -> ',';
            case 55 -> '.';
            case 56 -> '/';
            case 57 -> 280; // Caps Lock
            case 70 -> 283; // Print Screen
            case 71 -> 281; // Scroll Lock
            case 72 -> 284; // Pause
            case 73 -> 260; // Insert
            case 74 -> 268; // Home
            case 75 -> 266; // Page Up
            case 76 -> 261; // Delete
            case 77 -> 269; // End
            case 78 -> 267; // Page Down
            case 79, 80, 81, 82 -> 262 + scan - 79; // right, left, down, up
            case 83 -> 282; // Num Lock
            case 84, 85, 86, 87, 88 -> 331 + scan - 84; // keypad operators and Enter
            case 98 -> 320;
            case 99 -> 330;
            case 101 -> 348; // Menu
            case 103 -> 336;
            case 224, 228 -> 341 + scan - 224; // Control
            case 225, 229 -> 340 + scan - 225; // Shift
            case 226, 227, 230, 231 -> 342 + scan - 226; // Alt and Super
            default -> -1;
        };
    }

    /** Collapse SDL's separate left/right bits into the SDK's four modifier flags. */
    public static int sdlMods(int mods) {
        return ((mods & 0x003) != 0 ? MOD_SHIFT : 0)
            | ((mods & 0x0c0) != 0 ? MOD_CTRL : 0)
            | ((mods & 0x300) != 0 ? MOD_ALT : 0)
            | ((mods & 0xc00) != 0 ? MOD_SUPER : 0);
    }

    /** SDL buttons start at one and order middle before right. */
    public static int sdlButton(int button) {
        return switch (button) {
            case 2 -> 2;
            case 3 -> 1;
            default -> button >= 1 && button <= 32 ? button - 1 : -1;
        };
    }

    /** Exact inverse of {@link #sdlKey(int)}: maps a GLFW key number to its SDL3 USB scancode, or {@code -1}. */
    public static int glfwToSdlScancode(int key) {
        if (key >= 'A' && key <= 'Z') return 4 + key - 'A';
        if (key >= '1' && key <= '9') return 30 + key - '1';
        if (key >= 290 && key <= 301) return 58 + key - 290;   // F1..F12
        if (key >= 302 && key <= 313) return 104 + key - 302;  // F13..F24
        if (key >= 321 && key <= 329) return 89 + key - 321;   // keypad 1..9
        return switch (key) {
            case '0' -> 39;
            case 257 -> 40; // Return
            case KEY_ESCAPE -> 41;
            case 259 -> 42; // Backspace
            case 258 -> 43; // Tab
            case ' ' -> 44;
            case '-' -> 45;
            case '=' -> 46;
            case '[' -> 47;
            case ']' -> 48;
            case '\\' -> 49;
            case ';' -> 51;
            case '\'' -> 52;
            case '`' -> 53;
            case ',' -> 54;
            case '.' -> 55;
            case '/' -> 56;
            case 280 -> 57; // Caps Lock
            case 283 -> 70; // Print Screen
            case 281 -> 71; // Scroll Lock
            case 284 -> 72; // Pause
            case 260 -> 73; // Insert
            case 268 -> 74; // Home
            case 266 -> 75; // Page Up
            case 261 -> 76; // Delete
            case 269 -> 77; // End
            case 267 -> 78; // Page Down
            case 262, 263, 264, 265 -> 79 + key - 262; // right, left, down, up
            case 282 -> 83; // Num Lock
            case 331, 332, 333, 334, 335 -> 84 + key - 331; // keypad operators and Enter
            case 320 -> 98;
            case 330 -> 99;
            case 348 -> 101; // Menu
            case 336 -> 103;
            case 341, 345 -> 224 + key - 341; // Control
            case 340, 344 -> 225 + key - 340; // Shift
            case 342, 343, 346, 347 -> 226 + key - 342; // Alt and Super
            default -> -1;
        };
    }

    /** Maps the SDK's four GLFW modifier flags to SDL3 left-side {@code SDL_Keymod} bits. */
    public static int glfwToSdlMods(int mods) {
        return ((mods & MOD_SHIFT) != 0 ? 0x0001 : 0)
            | ((mods & MOD_CTRL) != 0 ? 0x0040 : 0)
            | ((mods & MOD_ALT) != 0 ? 0x0100 : 0)
            | ((mods & MOD_SUPER) != 0 ? 0x0400 : 0);
    }

    /** Exact inverse of {@link #sdlButton(int)}: maps a GLFW mouse button ({@code 0..31}) to SDL3, or {@code -1}. */
    public static int glfwToSdlButton(int button) {
        return switch (button) {
            case 0 -> 1;
            case 1 -> 3;
            case 2 -> 2;
            default -> button >= 3 && button <= 31 ? button + 1 : -1;
        };
    }

    // Minecraft GUI scale bounds and minimum logical viewport (0 = Auto, 1..6 explicit).
    public static final int GUI_SCALE_AUTO = 0;
    public static final int MIN_GUI_SCALE = 1;
    public static final int MAX_GUI_SCALE = 6;
    public static final int MIN_LOGICAL_WIDTH = 320;
    public static final int MIN_LOGICAL_HEIGHT = 240;

    // LWJGL 2 reports 120 raw wheel units per discrete scroll notch.
    public static final float LWJGL2_WHEEL_NOTCH = 120.0f;

    // Unicode scalar boundaries accepted by EV_CHAR.
    public static final int MIN_PRINTABLE_CODEPOINT = 0x20;
    public static final int ASCII_DEL = 0x7F;
    public static final int SURROGATE_START = 0xD800;
    public static final int SURROGATE_END = 0xDFFF;
    public static final int MAX_CODEPOINT = 0x10FFFF;

    /**
     * Immutable normalized viewport snapshot. {@link #winWidth} and
     * {@link #winHeight} always equal physical framebuffer dimensions so the
     * native runtime divides by {@link #guiScale} exactly once.
     */
    public static final class Viewport {
        /** Physical OpenGL framebuffer width in pixels ({@code >= 1}). */
        public final int fbWidth;
        /** Physical OpenGL framebuffer height in pixels ({@code >= 1}). */
        public final int fbHeight;
        /** Physical window width written to {@code HF_WIN_WIDTH} (equals {@link #fbWidth}). */
        public final int winWidth;
        /** Physical window height written to {@code HF_WIN_HEIGHT} (equals {@link #fbHeight}). */
        public final int winHeight;
        /** Raw OS window width in screen points before DPI scaling ({@code >= 1}). */
        public final int rawWindowWidth;
        /** Raw OS window height in screen points before DPI scaling ({@code >= 1}). */
        public final int rawWindowHeight;
        /** Logical GUI width computed as {@code ceil(fbWidth / intGuiScale)}. */
        public final int logicalWidth;
        /** Logical GUI height computed as {@code ceil(fbHeight / intGuiScale)}. */
        public final int logicalHeight;
        /** Effective integer GUI scale in {@code [1, 6]}. */
        public final int intGuiScale;
        /** Floating-point view of {@link #intGuiScale} written to {@code HF_GUI_SCALE}. */
        public final float guiScale;
        /** Horizontal framebuffer-to-window DPI scale ({@code fbWidth / rawWindowWidth}). */
        public final float dpiScaleX;
        /** Vertical framebuffer-to-window DPI scale ({@code fbHeight / rawWindowHeight}). */
        public final float dpiScaleY;

        /** Creates a normalized viewport value. */
        public Viewport(
                int fbWidth,
                int fbHeight,
                int rawWindowWidth,
                int rawWindowHeight,
                int logicalWidth,
                int logicalHeight,
                int intGuiScale) {
            this.fbWidth = Math.max(1, fbWidth);
            this.fbHeight = Math.max(1, fbHeight);
            this.winWidth = this.fbWidth;
            this.winHeight = this.fbHeight;
            this.rawWindowWidth = rawWindowWidth > 0 ? rawWindowWidth : this.fbWidth;
            this.rawWindowHeight = rawWindowHeight > 0 ? rawWindowHeight : this.fbHeight;
            this.intGuiScale = Math.max(MIN_GUI_SCALE, Math.min(MAX_GUI_SCALE, intGuiScale));
            this.guiScale = (float) this.intGuiScale;
            this.logicalWidth = Math.max(1, logicalWidth);
            this.logicalHeight = Math.max(1, logicalHeight);
            this.dpiScaleX = (float) ((double) this.fbWidth / (double) this.rawWindowWidth);
            this.dpiScaleY = (float) ((double) this.fbHeight / (double) this.rawWindowHeight);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Viewport)) {
                return false;
            }
            Viewport other = (Viewport) obj;
            return fbWidth == other.fbWidth
                    && fbHeight == other.fbHeight
                    && rawWindowWidth == other.rawWindowWidth
                    && rawWindowHeight == other.rawWindowHeight
                    && logicalWidth == other.logicalWidth
                    && logicalHeight == other.logicalHeight
                    && intGuiScale == other.intGuiScale;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(fbWidth),
                    Integer.valueOf(fbHeight),
                    Integer.valueOf(rawWindowWidth),
                    Integer.valueOf(rawWindowHeight),
                    Integer.valueOf(logicalWidth),
                    Integer.valueOf(logicalHeight),
                    Integer.valueOf(intGuiScale));
        }

        @Override
        public String toString() {
            return "Viewport{fb=" + fbWidth + "x" + fbHeight
                    + ", rawWin=" + rawWindowWidth + "x" + rawWindowHeight
                    + ", logical=" + logicalWidth + "x" + logicalHeight
                    + ", scale=" + intGuiScale
                    + ", dpi=" + dpiScaleX + "x" + dpiScaleY + "}";
        }
    }

    /** Immutable top-down cursor coordinates in physical framebuffer pixels. */
    public static final class MousePos {
        /** Cursor X in {@code [0, fbWidth - 1]}. */
        public final float x;
        /** Cursor Y in {@code [0, fbHeight - 1]} (top-down). */
        public final float y;

        /** Creates a cursor position value. */
        public MousePos(float x, float y) {
            this.x = x;
            this.y = y;
        }

        /** Divides physical cursor coordinates once by {@code intGuiScale}. */
        public MousePos toLogical(int intGuiScale) {
            float scale = (float) Math.max(MIN_GUI_SCALE, intGuiScale);
            return new MousePos(x / scale, y / scale);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof MousePos)) {
                return false;
            }
            MousePos other = (MousePos) obj;
            return Float.floatToIntBits(x) == Float.floatToIntBits(other.x)
                    && Float.floatToIntBits(y) == Float.floatToIntBits(other.y);
        }

        @Override
        public int hashCode() {
            return 31 * Float.floatToIntBits(x) + Float.floatToIntBits(y);
        }

        @Override
        public String toString() {
            return "MousePos{x=" + x + ", y=" + y + "}";
        }
    }

    private static final int MOUSE_SOURCE_NONE = 0;
    private static final int MOUSE_SOURCE_GLFW = 1;
    private static final int MOUSE_SOURCE_LWJGL2 = 2;

    private static volatile Viewport lastNormalizedViewport;

    private Viewport currentViewport = normalizeGlfwViewport(1, 1, 1, 1, MIN_GUI_SCALE, false);
    private boolean hasLastGlfwViewport = true;
    private int lastGlfwFbW = 1;
    private int lastGlfwFbH = 1;
    private int lastGlfwWinW = 1;
    private int lastGlfwWinH = 1;
    private int lastGlfwRawGuiScale = MIN_GUI_SCALE;
    private MousePos currentMouse = new MousePos(0.0f, 0.0f);
    private int mouseSource = MOUSE_SOURCE_NONE;
    private double lastGlfwMouseX;
    private double lastGlfwMouseY;
    private int lastLwjgl2MouseX;
    private int lastLwjgl2MouseY;
    private int keyModsMask;
    private boolean escapeConsumedThisPress;
    private boolean wheelSampledThisFrame;

    /** Creates a normalizer with default 1x1 viewport and cleared input latches. */
    public InputDpiNormalizer() {
    }

    /**
     * Resets per-frame latches at frame start. Does not clear
     * {@code escapeConsumedThisPress}, which clears only on key release or
     * {@link #resetEscapeState()}.
     */
    public void beginFrame() {
        wheelSampledThisFrame = false;
    }

    /** Resets all state including viewport, cursor, modifiers, and Escape latch. */
    public void reset() {
        currentViewport = normalizeGlfwViewport(1, 1, 1, 1, MIN_GUI_SCALE, false);
        hasLastGlfwViewport = true;
        lastGlfwFbW = 1;
        lastGlfwFbH = 1;
        lastGlfwWinW = 1;
        lastGlfwWinH = 1;
        lastGlfwRawGuiScale = MIN_GUI_SCALE;
        currentMouse = new MousePos(0.0f, 0.0f);
        mouseSource = MOUSE_SOURCE_NONE;
        lastGlfwMouseX = 0.0;
        lastGlfwMouseY = 0.0;
        lastLwjgl2MouseX = 0;
        lastLwjgl2MouseY = 0;
        keyModsMask = MOD_NONE;
        escapeConsumedThisPress = false;
        wheelSampledThisFrame = false;
    }

    /** Returns the most recently stored normalized viewport. */
    public Viewport getCurrentViewport() {
        return currentViewport;
    }

    /** Returns the most recently stored physical-pixel mouse position. */
    public MousePos getCurrentMouse() {
        return currentMouse;
    }

    /** Returns the active modifier mask masked to {@link #MOD_MASK}. */
    public int getKeyModsMask() {
        return keyModsMask;
    }

    /** Replaces the active modifier mask, ignoring bits outside {@link #MOD_MASK}. */
    public void setKeyModsMask(int rawMods) {
        this.keyModsMask = maskKeyMods(rawMods);
    }

    /** Replaces the active modifier mask from individual modifier key states. */
    public void setKeyMods(boolean shift, boolean ctrl, boolean alt, boolean superKey) {
        this.keyModsMask = packKeyMods(shift, ctrl, alt, superKey);
    }

    /** Sets or clears one modifier bit within {@link #MOD_MASK}. */
    public void updateModifierKey(int modBit, boolean down) {
        int bit = modBit & MOD_MASK;
        if (down) {
            keyModsMask |= bit;
        } else {
            keyModsMask &= ~bit;
        }
    }

    /** Updates and returns the stored viewport from GLFW dimensions, recomputing any stored cursor. */
    public Viewport updateGlfwViewport(int fbW, int fbH, int winW, int winH, int rawGuiScale) {
        if (hasLastGlfwViewport
                && fbW == lastGlfwFbW
                && fbH == lastGlfwFbH
                && winW == lastGlfwWinW
                && winH == lastGlfwWinH
                && rawGuiScale == lastGlfwRawGuiScale) {
            return currentViewport;
        }
        hasLastGlfwViewport = true;
        lastGlfwFbW = fbW;
        lastGlfwFbH = fbH;
        lastGlfwWinW = winW;
        lastGlfwWinH = winH;
        lastGlfwRawGuiScale = rawGuiScale;
        return applyViewport(normalizeGlfwViewport(fbW, fbH, winW, winH, rawGuiScale, false));
    }

    /** Updates and returns the stored viewport from LWJGL 2 display dimensions, recomputing any stored cursor. */
    public Viewport updateLwjgl2Viewport(int displayW, int displayH, float pixelScale, int rawGuiScale) {
        hasLastGlfwViewport = false;
        return applyViewport(normalizeLwjgl2Viewport(displayW, displayH, pixelScale, rawGuiScale, false));
    }

    /** Updates and returns the stored cursor from GLFW logical window coordinates. */
    public MousePos updateGlfwMouse(double cursorX, double cursorY) {
        if (mouseSource == MOUSE_SOURCE_GLFW
                && Double.doubleToRawLongBits(cursorX) == Double.doubleToRawLongBits(lastGlfwMouseX)
                && Double.doubleToRawLongBits(cursorY) == Double.doubleToRawLongBits(lastGlfwMouseY)) {
            return currentMouse;
        }
        mouseSource = MOUSE_SOURCE_GLFW;
        lastGlfwMouseX = cursorX;
        lastGlfwMouseY = cursorY;
        currentMouse = normalizeGlfwMouse(cursorX, cursorY, currentViewport);
        return currentMouse;
    }

    /** Updates and returns the stored cursor from LWJGL 2 bottom-up coordinates. */
    public MousePos updateLwjgl2Mouse(int mouseX, int mouseYBottomUp) {
        mouseSource = MOUSE_SOURCE_LWJGL2;
        lastLwjgl2MouseX = mouseX;
        lastLwjgl2MouseY = mouseYBottomUp;
        currentMouse = normalizeLwjgl2Mouse(mouseX, mouseYBottomUp, currentViewport);
        return currentMouse;
    }

    private Viewport applyViewport(Viewport next) {
        Viewport prev = currentViewport;
        currentViewport = next;
        if (mouseSource != MOUSE_SOURCE_NONE
                && (prev.fbWidth != next.fbWidth
                        || prev.fbHeight != next.fbHeight
                        || prev.rawWindowWidth != next.rawWindowWidth
                        || prev.rawWindowHeight != next.rawWindowHeight)) {
            if (mouseSource == MOUSE_SOURCE_GLFW) {
                currentMouse = normalizeGlfwMouse(lastGlfwMouseX, lastGlfwMouseY, next);
            } else if (mouseSource == MOUSE_SOURCE_LWJGL2) {
                currentMouse = normalizeLwjgl2Mouse(lastLwjgl2MouseX, lastLwjgl2MouseY, next);
            }
        }
        return next;
    }

    /**
     * Reads an LWJGL 2 destructive wheel counter ({@code Mouse.getDWheel()}) at
     * most once per frame and returns normalized scroll notches. Subsequent
     * calls before {@link #beginFrame()} do not invoke {@code dwheelSupplier}
     * and return {@code 0.0f}.
     */
    public float sampleLwjgl2WheelOnce(IntSupplier dwheelSupplier) {
        if (dwheelSupplier == null) {
            throw new IllegalArgumentException("dwheelSupplier must not be null");
        }
        if (wheelSampledThisFrame) {
            return 0.0f;
        }
        wheelSampledThisFrame = true;
        return normalizeLwjgl2Wheel(dwheelSupplier.getAsInt());
    }

    /** Returns {@code true} if the wheel has already been sampled this frame. */
    public boolean isWheelSampledThisFrame() {
        return wheelSampledThisFrame;
    }

    /**
     * Returns {@code true} while the current Escape key press has already been
     * consumed to close a Marrow screen and has not yet been released.
     */
    public boolean isEscapeConsumedThisPress() {
        return escapeConsumedThisPress;
    }

    /**
     * Consumes the current Escape press once. Returns {@code true} only on the
     * first call until {@link #onEscapeReleased()} or {@link #resetEscapeState()}.
     */
    public boolean tryConsumeEscapePress() {
        if (escapeConsumedThisPress) {
            return false;
        }
        escapeConsumedThisPress = true;
        return true;
    }

    /** Clears the Escape consume latch on key release. */
    public void onEscapeReleased() {
        escapeConsumedThisPress = false;
    }

    /** Clears the Escape consume latch (for example on window focus loss). */
    public void resetEscapeState() {
        escapeConsumedThisPress = false;
    }

    /**
     * Processes one Escape key event using GLFW action semantics
     * ({@code 0 = release, 1 = press, 2 = repeat}). Returns {@code true} only on
     * the first unconsumed press edge so a Marrow screen closes exactly once.
     */
    public boolean onEscapeKeyEvent(int action) {
        if (action == KEY_ACTION_RELEASE) {
            escapeConsumedThisPress = false;
            return false;
        }
        if (action == KEY_ACTION_PRESS) {
            return tryConsumeEscapePress();
        }
        return false;
    }

    /**
     * Returns {@code true} when vanilla Escape handling (such as opening the
     * pause menu) should be suppressed because this press already closed a
     * Marrow screen.
     */
    public boolean shouldSuppressVanillaEscape(int action) {
        return escapeConsumedThisPress && action != KEY_ACTION_RELEASE;
    }

    /**
     * Writes the stored viewport, physical cursor, zeroed scroll deltas, and
     * modifier mask into a little-endian {@code HostFrame} buffer without
     * modifying its position, limit, or byte order.
     */
    public void writeToHostFrame(ByteBuffer frame, int baseOffset) {
        writeToHostFrame(frame, baseOffset, currentViewport, currentMouse, keyModsMask);
    }

    /**
     * Writes viewport, physical cursor, zeroed scroll deltas (because scroll is
     * transported exclusively via {@code EV_SCROLL}), and modifier mask into a
     * {@code HostFrame} buffer in little-endian byte order.
     */
    public static void writeToHostFrame(
            ByteBuffer frame,
            int baseOffset,
            Viewport viewport,
            MousePos mouse,
            int rawKeyMods) {
        if (frame == null) {
            throw new IllegalArgumentException("frame must not be null");
        }
        if (viewport == null) {
            throw new IllegalArgumentException("viewport must not be null");
        }
        if (mouse == null) {
            throw new IllegalArgumentException("mouse must not be null");
        }
        if (baseOffset < 0 || baseOffset > frame.limit() - MIN_HOST_FRAME_BYTES) {
            throw new IllegalArgumentException("frame buffer too small for HostFrame input fields");
        }
        putIntLe(frame, baseOffset + HF_FB_WIDTH, viewport.fbWidth);
        putIntLe(frame, baseOffset + HF_FB_HEIGHT, viewport.fbHeight);
        putIntLe(frame, baseOffset + HF_WIN_WIDTH, viewport.winWidth);
        putIntLe(frame, baseOffset + HF_WIN_HEIGHT, viewport.winHeight);
        putFloatLe(frame, baseOffset + HF_GUI_SCALE, viewport.guiScale);
        putFloatLe(frame, baseOffset + HF_MOUSE_X, mouse.x);
        putFloatLe(frame, baseOffset + HF_MOUSE_Y, mouse.y);
        putFloatLe(frame, baseOffset + HF_SCROLL_DX, 0.0f);
        putFloatLe(frame, baseOffset + HF_SCROLL_DY, 0.0f);
        frame.put(baseOffset + HF_KEY_MODS_MASK, (byte) maskKeyMods(rawKeyMods));
    }

    /** Computes Minecraft-compatible integer GUI scale in {@code [1, 6]} ({@code 0 = Auto}). */
    public static int computeIntGuiScale(int fbW, int fbH, int rawGuiScale) {
        return computeIntGuiScale(fbW, fbH, rawGuiScale, false);
    }

    /**
     * Computes Minecraft-compatible integer GUI scale in {@code [1, 6]} from
     * physical framebuffer dimensions and the user's {@code guiScale} setting
     * ({@code 0 = Auto, 1..6 = explicit}), optionally forcing an even scale for
     * bitmap Unicode fonts.
     */
    public static int computeIntGuiScale(int fbW, int fbH, int rawGuiScale, boolean forceUnicode) {
        int safeW = Math.max(1, fbW);
        int safeH = Math.max(1, fbH);
        int target = (rawGuiScale <= GUI_SCALE_AUTO)
                ? MAX_GUI_SCALE
                : Math.min(rawGuiScale, MAX_GUI_SCALE);
        int scale = MIN_GUI_SCALE;
        while (scale < target
                && (safeW / (scale + 1)) >= MIN_LOGICAL_WIDTH
                && (safeH / (scale + 1)) >= MIN_LOGICAL_HEIGHT) {
            scale++;
        }
        if (forceUnicode && (scale & 1) != 0 && scale > MIN_GUI_SCALE) {
            scale--;
        }
        return scale;
    }

    /** Normalizes a GLFW viewport to physical framebuffer pixels. */
    public static Viewport normalizeGlfwViewport(int fbW, int fbH, int winW, int winH, int rawGuiScale) {
        return normalizeGlfwViewport(fbW, fbH, winW, winH, rawGuiScale, false);
    }

    /**
     * Normalizes a GLFW viewport (for example macOS Retina {@code 2560x1600}
     * framebuffer with {@code 1280x800} window points) to physical framebuffer
     * pixels so the runtime never divides logical points by framebuffer scale.
     */
    public static Viewport normalizeGlfwViewport(
            int fbW,
            int fbH,
            int winW,
            int winH,
            int rawGuiScale,
            boolean forceUnicode) {
        int physW = Math.max(1, fbW);
        int physH = Math.max(1, fbH);
        int rawW = winW > 0 ? winW : physW;
        int rawH = winH > 0 ? winH : physH;
        int scale = computeIntGuiScale(physW, physH, rawGuiScale, forceUnicode);
        Viewport cached = lastNormalizedViewport;
        if (cached != null
                && cached.fbWidth == physW
                && cached.fbHeight == physH
                && cached.rawWindowWidth == rawW
                && cached.rawWindowHeight == rawH
                && cached.intGuiScale == scale) {
            return cached;
        }
        int logW = ceilDiv(physW, scale);
        int logH = ceilDiv(physH, scale);
        Viewport vp = new Viewport(physW, physH, rawW, rawH, logW, logH, scale);
        lastNormalizedViewport = vp;
        return vp;
    }

    /** Normalizes an LWJGL 2 viewport with default {@code pixelScale = 1.0f}. */
    public static Viewport normalizeLwjgl2Viewport(int displayW, int displayH, int rawGuiScale) {
        return normalizeLwjgl2Viewport(displayW, displayH, 1.0f, rawGuiScale, false);
    }

    /** Normalizes an LWJGL 2 viewport using {@code Display} size and DPI pixel scale. */
    public static Viewport normalizeLwjgl2Viewport(
            int displayW,
            int displayH,
            float pixelScale,
            int rawGuiScale) {
        return normalizeLwjgl2Viewport(displayW, displayH, pixelScale, rawGuiScale, false);
    }

    /**
     * Normalizes an LWJGL 2 viewport directly from raw {@code Display} pixel
     * dimensions instead of pre-divided {@code ScaledResolution} dimensions,
     * preventing double-division by {@code guiScale}.
     */
    public static Viewport normalizeLwjgl2Viewport(
            int displayW,
            int displayH,
            float pixelScale,
            int rawGuiScale,
            boolean forceUnicode) {
        int safeDispW = Math.max(1, displayW);
        int safeDispH = Math.max(1, displayH);
        double safeScale = (Float.isFinite(pixelScale) && pixelScale > 0.0f)
                ? (double) pixelScale
                : 1.0;
        int physW = scaleDim(safeDispW, safeScale);
        int physH = scaleDim(safeDispH, safeScale);
        return normalizeGlfwViewport(physW, physH, safeDispW, safeDispH, rawGuiScale, forceUnicode);
    }

    /** Scales GLFW cursor coordinates into clamped physical framebuffer pixels. */
    public static MousePos normalizeGlfwMouse(double cursorX, double cursorY, Viewport viewport) {
        if (viewport == null) {
            throw new IllegalArgumentException("viewport must not be null");
        }
        return normalizeGlfwMouse(
                cursorX,
                cursorY,
                viewport.fbWidth,
                viewport.fbHeight,
                viewport.rawWindowWidth,
                viewport.rawWindowHeight);
    }

    /**
     * Scales GLFW logical window cursor coordinates by {@code fb / win} and
     * clamps them to {@code [0, fbW - 1]} and {@code [0, fbH - 1]}. Non-finite
     * inputs fail closed to {@code 0.0f}.
     */
    public static MousePos normalizeGlfwMouse(
            double cursorX,
            double cursorY,
            int fbW,
            int fbH,
            int winW,
            int winH) {
        int safeFbW = Math.max(1, fbW);
        int safeFbH = Math.max(1, fbH);
        int safeWinW = winW > 0 ? winW : safeFbW;
        int safeWinH = winH > 0 ? winH : safeFbH;
        float px = scaleAndClampCoord(cursorX, (double) safeFbW / (double) safeWinW, safeFbW - 1);
        float py = scaleAndClampCoord(cursorY, (double) safeFbH / (double) safeWinH, safeFbH - 1);
        return new MousePos(px, py);
    }

    /** Converts LWJGL 2 bottom-up cursor coordinates to top-down physical pixels. */
    public static MousePos normalizeLwjgl2Mouse(int mouseX, int mouseYBottomUp, int fbW, int fbH) {
        int safeFbW = Math.max(1, fbW);
        int safeFbH = Math.max(1, fbH);
        float px = clampCoord((double) mouseX, safeFbW - 1);
        float py = clampCoord((double) (safeFbH - 1) - (double) mouseYBottomUp, safeFbH - 1);
        return new MousePos(px, py);
    }

    /**
     * Converts LWJGL 2 bottom-up cursor coordinates to top-down physical pixels
     * using the viewport's raw display size and DPI scale.
     */
    public static MousePos normalizeLwjgl2Mouse(int mouseX, int mouseYBottomUp, Viewport viewport) {
        if (viewport == null) {
            throw new IllegalArgumentException("viewport must not be null");
        }
        double topDownY = (double) (viewport.rawWindowHeight - 1) - (double) mouseYBottomUp;
        return normalizeGlfwMouse((double) mouseX, topDownY, viewport);
    }

    /**
     * Converts a raw LWJGL 2 wheel delta ({@code 120} per notch) into floating
     * notch units ({@code 120 -> +1.0f}, {@code -240 -> -2.0f}).
     */
    public static float normalizeLwjgl2Wheel(int dwheel) {
        if (dwheel == 0) {
            return 0.0f;
        }
        return (float) dwheel / LWJGL2_WHEEL_NOTCH;
    }

    /** Packs four modifier booleans into the 4-bit {@code HF_KEY_MODS_MASK} layout. */
    public static int packKeyMods(boolean shift, boolean ctrl, boolean alt, boolean superKey) {
        int mask = MOD_NONE;
        if (shift) {
            mask |= MOD_SHIFT;
        }
        if (ctrl) {
            mask |= MOD_CTRL;
        }
        if (alt) {
            mask |= MOD_ALT;
        }
        if (superKey) {
            mask |= MOD_SUPER;
        }
        return mask;
    }

    /** Masks a raw modifier bitmask down to {@link #MOD_MASK} (Shift/Ctrl/Alt/Super). */
    public static int maskKeyMods(int rawMods) {
        return rawMods & MOD_MASK;
    }

    /**
     * Returns {@code true} when {@code codepoint} is a printable Unicode scalar
     * accepted by {@code EV_CHAR} (rejecting control characters {@code < 0x20},
     * ASCII DEL {@code 0x7F}, UTF-16 surrogates {@code 0xD800..0xDFFF}, and
     * values {@code > 0x10FFFF}).
     */
    public static boolean isValidCharCodepoint(int codepoint) {
        return codepoint >= MIN_PRINTABLE_CODEPOINT
                && codepoint != ASCII_DEL
                && (codepoint < SURROGATE_START || codepoint > SURROGATE_END)
                && codepoint <= MAX_CODEPOINT;
    }

    /**
     * Encodes an {@code EV_SCROLL} 16-byte little-endian {@code EventRecord}
     * ({@code a = dx_f32} bits, {@code b = dy_f32} bits, {@code c = 0}).
     * Returns {@code false} without writing when either delta is non-finite or
     * both deltas are zero.
     */
    public static boolean encodeScrollEvent(float dx, float dy, int mods, byte[] out, int offset) {
        checkEventBuffer(out, offset);
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) {
            return false;
        }
        float cleanDx = (dx == 0.0f) ? 0.0f : dx;
        float cleanDy = (dy == 0.0f) ? 0.0f : dy;
        if (cleanDx == 0.0f && cleanDy == 0.0f) {
            return false;
        }
        writeEventRecord(
                out,
                offset,
                EV_SCROLL,
                maskKeyMods(mods),
                Float.floatToIntBits(cleanDx),
                Float.floatToIntBits(cleanDy),
                0);
        return true;
    }

    /** Convenience overload returning a new 16-byte {@code EV_SCROLL} payload or {@code null}. */
    public static byte[] encodeScrollEvent(float dx, float dy, int mods) {
        byte[] out = new byte[EVENT_RECORD_BYTES];
        return encodeScrollEvent(dx, dy, mods, out, 0) ? out : null;
    }

    /**
     * Encodes an {@code EV_CHAR} 16-byte little-endian {@code EventRecord}
     * ({@code a = codepoint}, {@code b = 0}, {@code c = 0}). Returns
     * {@code false} without writing when {@code codepoint} is rejected by
     * {@link #isValidCharCodepoint(int)}.
     */
    public static boolean encodeCharEvent(int codepoint, int mods, byte[] out, int offset) {
        checkEventBuffer(out, offset);
        if (!isValidCharCodepoint(codepoint)) {
            return false;
        }
        writeEventRecord(out, offset, EV_CHAR, maskKeyMods(mods), codepoint, 0, 0);
        return true;
    }

    /** Convenience overload returning a new 16-byte {@code EV_CHAR} payload or {@code null}. */
    public static byte[] encodeCharEvent(int codepoint, int mods) {
        byte[] out = new byte[EVENT_RECORD_BYTES];
        return encodeCharEvent(codepoint, mods, out, 0) ? out : null;
    }

    /**
     * Packs an {@code EV_KEY} or {@code EV_MOUSE_BTN} action code ({@code 0..2}) into bits
     * {@code 0..1} and a bound {@code ACTION_*} bitmask (masked to {@link HostAbi#ACTION_VALID_MASK})
     * into bits {@code 2..31} of {@code EventRecord.b}.
     */
    public static int packInputEventAction(int action, int actionMask) {
        return (action & HostAbi.EV_INPUT_ACTION_CODE_MASK)
                | ((actionMask & HostAbi.ACTION_VALID_MASK) << HostAbi.EV_INPUT_ACTION_MASK_SHIFT);
    }

    /** Extracts the {@code EV_KEY} or {@code EV_MOUSE_BTN} action code from {@code EventRecord.b} bits {@code 0..1}. */
    public static int unpackInputEventAction(int packedB) {
        return packedB & HostAbi.EV_INPUT_ACTION_CODE_MASK;
    }

    /** Extracts the bound {@code ACTION_*} bitmask from {@code EventRecord.b} bits {@code 2..31}. */
    public static int unpackInputEventActionMask(int packedB) {
        return (packedB >>> HostAbi.EV_INPUT_ACTION_MASK_SHIFT) & HostAbi.ACTION_VALID_MASK;
    }

    /**
     * Encodes an {@code EV_KEY} 16-byte little-endian {@code EventRecord}
     * ({@code a = keyCode}, {@code b = action}, {@code c = scancode}) with {@code actionMask = 0}.
     * Returns {@code false} if {@code action} is outside {@code 0..2}.
     */
    public static boolean encodeKeyEvent(
            int keyCode,
            int action,
            int scancode,
            int mods,
            byte[] out,
            int offset) {
        return encodeKeyEvent(keyCode, action, scancode, mods, 0, out, offset);
    }

    /**
     * Encodes an {@code EV_KEY} 16-byte little-endian {@code EventRecord} with a packed bound
     * {@code ACTION_*} bitmask in {@code b} bits {@code 2..31}. Returns {@code false} if
     * {@code action} is outside {@code 0..2}.
     */
    public static boolean encodeKeyEvent(
            int keyCode,
            int action,
            int scancode,
            int mods,
            int actionMask,
            byte[] out,
            int offset) {
        checkEventBuffer(out, offset);
        if (action < KEY_ACTION_RELEASE || action > KEY_ACTION_REPEAT) {
            return false;
        }
        writeEventRecord(out, offset, EV_KEY, maskKeyMods(mods), keyCode,
                packInputEventAction(action, actionMask), scancode);
        return true;
    }

    /**
     * Encodes an {@code EV_MOUSE_BTN} 16-byte little-endian {@code EventRecord}
     * ({@code a = button}, {@code b = action}, {@code c = 0}) with {@code actionMask = 0}.
     * Returns {@code false} if {@code button < 0} or {@code action} is outside {@code 0..1}.
     */
    public static boolean encodeMouseButtonEvent(
            int button,
            int action,
            int mods,
            byte[] out,
            int offset) {
        return encodeMouseButtonEvent(button, action, mods, 0, out, offset);
    }

    /**
     * Encodes an {@code EV_MOUSE_BTN} 16-byte little-endian {@code EventRecord} with a packed bound
     * {@code ACTION_*} bitmask in {@code b} bits {@code 2..31}. Returns {@code false} if
     * {@code button < 0} or {@code action} is outside {@code 0..1}.
     */
    public static boolean encodeMouseButtonEvent(
            int button,
            int action,
            int mods,
            int actionMask,
            byte[] out,
            int offset) {
        checkEventBuffer(out, offset);
        if (button < 0 || (action != KEY_ACTION_RELEASE && action != KEY_ACTION_PRESS)) {
            return false;
        }
        writeEventRecord(out, offset, EV_MOUSE_BTN, maskKeyMods(mods), button,
                packInputEventAction(action, actionMask), 0);
        return true;
    }

    private static int ceilDiv(int value, int divisor) {
        return (int) (((long) value + (long) divisor - 1L) / (long) divisor);
    }

    private static int scaleDim(int dim, double scale) {
        double scaled = Math.rint((double) dim * scale);
        if (!Double.isFinite(scaled) || scaled <= 1.0) {
            return 1;
        }
        if (scaled >= (double) Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) scaled;
    }

    private static float scaleAndClampCoord(double value, double scale, int maxInclusive) {
        if (!Double.isFinite(value) || !Double.isFinite(scale)) {
            return 0.0f;
        }
        return clampCoord(value * scale, maxInclusive);
    }

    private static float clampCoord(double value, int maxInclusive) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return 0.0f;
        }
        double max = (double) Math.max(0, maxInclusive);
        if (value >= max) {
            return (float) max;
        }
        float result = (float) value;
        return result > (float) max ? (float) max : result;
    }

    private static void checkEventBuffer(byte[] out, int offset) {
        if (out == null) {
            throw new IllegalArgumentException("out must not be null");
        }
        if (offset < 0 || offset > out.length - EVENT_RECORD_BYTES) {
            throw new IllegalArgumentException("out buffer must hold at least 16 bytes at offset");
        }
    }

    private static void writeEventRecord(
            byte[] out,
            int offset,
            int kind,
            int mods,
            int a,
            int b,
            int c) {
        putShortLe(out, offset, kind);
        putShortLe(out, offset + 2, mods);
        putIntLe(out, offset + 4, a);
        putIntLe(out, offset + 8, b);
        putIntLe(out, offset + 12, c);
    }

    private static void putShortLe(byte[] out, int offset, int value) {
        out[offset] = (byte) (value & 0xFF);
        out[offset + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    private static void putIntLe(byte[] out, int offset, int value) {
        out[offset] = (byte) (value & 0xFF);
        out[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        out[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        out[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    private static void putIntLe(ByteBuffer buf, int offset, int value) {
        buf.putInt(offset, buf.order() == ByteOrder.LITTLE_ENDIAN ? value : Integer.reverseBytes(value));
    }

    private static void putFloatLe(ByteBuffer buf, int offset, float value) {
        if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
            buf.putFloat(offset, value);
        } else {
            buf.putInt(offset, Integer.reverseBytes(Float.floatToIntBits(value)));
        }
    }
}
