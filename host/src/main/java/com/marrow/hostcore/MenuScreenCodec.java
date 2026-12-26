package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Pure-Java little-endian wire codec for {@code MMS1} container screen metadata snapshots
 * (published on {@link HostCoreRuntime#CFG_MENU_MIRROR_RING} alongside {@code MMN1}) and
 * {@code MSM1} {@link HostAbi#HOOK_SCREEN_MOUSE} mailbox records.
 *
 * <p>Byte layouts match {@code packages/sdk/menu_screen.blood} and
 * {@code packages/runtime/menu_bridge.blood} verbatim.
 */
public final class MenuScreenCodec {

    // --- MSM1 screen-mouse mailbox (48 bytes LE) ---
    public static final int MSM1_MAGIC = 0x314D_534D; // "MSM1"
    public static final int MSM1_HEADER_BYTES = 8;
    public static final int SCREEN_MOUSE_EVENT_BYTES = 40;
    public static final int MSM1_MAILBOX_BYTES = MSM1_HEADER_BYTES + SCREEN_MOUSE_EVENT_BYTES;

    public static final int KIND_PRESS_PRE = 0;
    public static final int KIND_RELEASE_PRE = 1;
    public static final int KIND_DRAG_PRE = 2;
    public static final int KIND_SCROLL_PRE = 3;
    public static final int KIND_SCROLL_POST = 4;
    public static final int KIND_MENU_CONTINUE = 5;
    public static final int KIND_COUNT = 6;

    public static final int EVENT_FLAG_DOUBLE_CLICK = 1 << 0;
    public static final int EVENT_FLAG_CONSUMED = 1 << 1;
    public static final int EVENT_FLAG_MASK = EVENT_FLAG_DOUBLE_CLICK | EVENT_FLAG_CONSUMED;

    // --- MMS1 container screen metadata record (companion to MMN1) ---
    public static final int MMS1_MAGIC = 0x3153_4D4D; // "MMS1"
    public static final int MMS1_FLAG_OPEN = 1 << 0;
    public static final int MMS1_HEADER_BYTES = 16;
    public static final int MENU_SCREEN_INFO_BYTES = 64;
    public static final int MMS1_OPEN_PREFIX_BYTES = MMS1_HEADER_BYTES + MENU_SCREEN_INFO_BYTES;
    public static final int MENU_SLOT_META_BYTES = 32;
    public static final int MENU_MAX_SLOTS = 512;
    public static final int MENU_TITLE_MAX_BYTES = 256;
    public static final int MMS1_MAX_RECORD_BYTES =
        MMS1_OPEN_PREFIX_BYTES + MENU_MAX_SLOTS * MENU_SLOT_META_BYTES + MENU_TITLE_MAX_BYTES * 2;

    // --- MenuScreenInfo.flags ---
    public static final int SCREEN_FLAG_CREATIVE = 1 << 0;
    public static final int SCREEN_FLAG_CREATIVE_INV_TAB = 1 << 1;
    public static final int SCREEN_FLAG_QUICK_CRAFTING = 1 << 2;
    public static final int SCREEN_FLAG_QUICK_CRAFT_RMB = 1 << 3;
    public static final int SCREEN_FLAG_MARROW_SCREEN = 1 << 4;
    public static final int SCREEN_FLAG_DISABLE_TWEAKS = 1 << 5;
    public static final int SCREEN_FLAG_DISABLE_WHEEL = 1 << 6;
    public static final int SCREEN_FLAG_HOVER_DESTROY_ITEM = 1 << 7;
    public static final int SCREEN_FLAG_KEYBOARD_FOCUS = 1 << 8;
    public static final int SCREEN_FLAG_QUICK_CRAFT_MMB = 1 << 9;
    public static final int SCREEN_FLAG_INVENTORY_SCREEN = 1 << 10;
    public static final int SCREEN_FLAG_MOUNT = 1 << 11;
    public static final int SCREEN_FLAG_RECIPE_BOOK_OPEN = 1 << 12;
    public static final int SCREEN_FLAG_EFFECTS_VISIBLE = 1 << 13;
    public static final int SCREEN_FLAG_PAUSES = 1 << 14;
    public static final int SCREEN_FLAG_NON_CONTAINER = 1 << 15;
    public static final int SCREEN_FLAG_DISABLE_OVERLAYS = 1 << 16;
    public static final int SCREEN_FLAG_TEXT_FOCUSED = 1 << 17;
    public static final int SCREEN_META_OPT_MASK =
        SCREEN_FLAG_DISABLE_TWEAKS | SCREEN_FLAG_DISABLE_WHEEL | SCREEN_FLAG_DISABLE_OVERLAYS;

    // --- MMX1 companion vanilla container-screen exclusion rects (on CFG_MENU_MIRROR_RING) ---
    public static final int MMX1_MAGIC = 0x3158_4D4D; // "MMX1"
    public static final int MMX1_HEADER_BYTES = 16;
    public static final int MMX1_RECT_BYTES = 16;
    public static final int MMX1_MAX_RECTS = 8;
    public static final int MMX1_MAX_RECORD_BYTES = MMX1_HEADER_BYTES + MMX1_MAX_RECTS * MMX1_RECT_BYTES;

    // --- MenuScreenInfo.carried_flags ---
    public static final int STACK_FLAG_BUNDLE = 1 << 0;

    // --- MenuSlotMeta.flags ---
    public static final int SLOT_FLAG_PLAYER_INV = 1 << 0;
    public static final int SLOT_FLAG_ACTIVE = 1 << 1;
    public static final int SLOT_FLAG_FAKE = 1 << 2;
    public static final int SLOT_FLAG_RESULT = 1 << 3;
    public static final int SLOT_FLAG_NON_INTERACTIVE = 1 << 4;
    public static final int SLOT_FLAG_MAY_PICKUP = 1 << 5;
    public static final int SLOT_FLAG_MAY_PLACE_CARRIED = 1 << 6;
    public static final int SLOT_FLAG_MAY_PLACE_HOVERED = 1 << 7;
    public static final int SLOT_FLAG_IGNORED = 1 << 8;
    public static final int SLOT_FLAG_DESTROY_ITEM = 1 << 9;
    public static final int SLOT_FLAG_CREATIVE_PICKER = 1 << 10;
    public static final int SLOT_FLAG_HIGHLIGHTABLE = 1 << 11;
    public static final int SLOT_FLAG_IS_BUNDLE = 1 << 12;

    // --- Continuation loop caps ---
    public static final int MENU_MAX_CONTINUE_ITERS = 128;
    public static final int MENU_MAX_IDLE_CONTINUE_ITERS = 4;

    private MenuScreenCodec() {}

    /** Returns {@code true} when {@code kind} is a valid {@code KIND_*} screen-mouse event kind. */
    public static boolean isValidKind(int kind) {
        return kind >= 0 && kind < KIND_COUNT;
    }

    /**
     * Returns {@code true} when external container and recipe-viewer overlays may draw over a
     * screen carrying {@code screenFlags} (neither {@link #SCREEN_FLAG_NON_CONTAINER} nor
     * {@link #SCREEN_FLAG_DISABLE_OVERLAYS} is set).
     */
    public static boolean allowsOverlays(int screenFlags) {
        return (screenFlags & (SCREEN_FLAG_NON_CONTAINER | SCREEN_FLAG_DISABLE_OVERLAYS)) == 0;
    }

    /**
     * Returns {@code true} when an input-accepting text box holds focus on a screen carrying
     * {@code screenFlags} ({@link #SCREEN_FLAG_TEXT_FOCUSED} is set).
     */
    public static boolean isTextFocused(int screenFlags) {
        return (screenFlags & SCREEN_FLAG_TEXT_FOCUSED) != 0;
    }

    /** Encodes a 48-byte {@code MSM1} mailbox record into {@code dst[0..48)}. */
    public static boolean encodeScreenMouseMailbox(
        byte[] dst,
        int kind,
        int button,
        int mods,
        int flags,
        double x,
        double y,
        double dx,
        double dy
    ) {
        if (dst == null || dst.length < MSM1_MAILBOX_BYTES || !isValidKind(kind)) {
            return false;
        }
        if (button < -1 || button > 31) {
            return false;
        }
        double sx = Double.isFinite(x) ? x : 0.0;
        double sy = Double.isFinite(y) ? y : 0.0;
        double sdx = Double.isFinite(dx) ? dx : 0.0;
        double sdy = Double.isFinite(dy) ? dy : 0.0;
        Xxh64.putLe32(dst, 0, MSM1_MAGIC);
        Xxh64.putLe32(dst, 4, 0);
        dst[8] = (byte) kind;
        dst[9] = (byte) (mods & InputDpiNormalizer.MOD_MASK);
        dst[10] = (byte) (flags & EVENT_FLAG_MASK);
        dst[11] = 0;
        Xxh64.putLe32(dst, 12, button);
        putLe64(dst, 16, Double.doubleToRawLongBits(sx));
        putLe64(dst, 24, Double.doubleToRawLongBits(sy));
        putLe64(dst, 32, Double.doubleToRawLongBits(sdx));
        putLe64(dst, 40, Double.doubleToRawLongBits(sdy));
        return true;
    }

    /** Writes a 16-byte {@code MMS1} clear record into {@code dst[0..16)}. */
    public static int encodeClear(byte[] dst) {
        if (dst == null || dst.length < MMS1_HEADER_BYTES) {
            return 0;
        }
        Arrays.fill(dst, 0, MMS1_HEADER_BYTES, (byte) 0);
        Xxh64.putLe32(dst, 0, MMS1_MAGIC);
        return MMS1_HEADER_BYTES;
    }

    /**
     * Encodes an {@code MMX1} companion exclusion-rect record ({@code 16 + count * 16} bytes) into
     * {@code dst}. {@code rects} stores {@code (x, y, w, h)} float quads in logical GUI pixels.
     * Returns the encoded byte length, or {@code 0} when arguments are invalid.
     */
    public static int encodeExclusions(byte[] dst, int containerId, float[] rects, int count) {
        if (dst == null || count < 0 || count > MMX1_MAX_RECTS) {
            return 0;
        }
        int total = MMX1_HEADER_BYTES + count * MMX1_RECT_BYTES;
        if (dst.length < total || (count > 0 && (rects == null || rects.length < count * 4))) {
            return 0;
        }
        Xxh64.putLe32(dst, 0, MMX1_MAGIC);
        Xxh64.putLe32(dst, 4, count);
        Xxh64.putLe32(dst, 8, containerId);
        Xxh64.putLe32(dst, 12, 0);
        for (int i = 0; i < count; i++) {
            int r = i * 4;
            float x = rects[r];
            float y = rects[r + 1];
            float w = rects[r + 2];
            float h = rects[r + 3];
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(w) || !Float.isFinite(h)
                || w <= 0.0f || h <= 0.0f) {
                return 0;
            }
            int off = MMX1_HEADER_BYTES + i * MMX1_RECT_BYTES;
            Xxh64.putLe32(dst, off, Float.floatToRawIntBits(x));
            Xxh64.putLe32(dst, off + 4, Float.floatToRawIntBits(y));
            Xxh64.putLe32(dst, off + 8, Float.floatToRawIntBits(w));
            Xxh64.putLe32(dst, off + 12, Float.floatToRawIntBits(h));
        }
        return total;
    }

    /** Writes the 16-byte {@code MMS1} open header into {@code dst[0..16)}. */
    public static void putOpenHeader(byte[] dst, int slotCount, int titleLen, int titleKeyLen) {
        Xxh64.putLe32(dst, 0, MMS1_MAGIC);
        Xxh64.putLe32(dst, 4, MMS1_FLAG_OPEN);
        Xxh64.putLe32(dst, 8, slotCount);
        putLe16(dst, 12, titleLen);
        putLe16(dst, 14, titleKeyLen);
    }

    /** Writes a 64-byte {@code MenuScreenInfo} payload at {@code dst[off..off+64)}. */
    public static void putScreenInfo(
        byte[] dst,
        int off,
        long screenGen,
        int containerId,
        int leftPos,
        int topPos,
        int imageWidth,
        int imageHeight,
        int hoveredSlot,
        int focusedSlot,
        int flags,
        long carriedEqId,
        int carriedMaxStack,
        int carriedFlags,
        int hoveredMetaId,
        int focusedMetaId
    ) {
        putLe64(dst, off, screenGen);
        Xxh64.putLe32(dst, off + 8, containerId);
        Xxh64.putLe32(dst, off + 12, leftPos);
        Xxh64.putLe32(dst, off + 16, topPos);
        Xxh64.putLe32(dst, off + 20, imageWidth);
        Xxh64.putLe32(dst, off + 24, imageHeight);
        Xxh64.putLe32(dst, off + 28, hoveredSlot);
        Xxh64.putLe32(dst, off + 32, focusedSlot);
        Xxh64.putLe32(dst, off + 36, flags);
        putLe64(dst, off + 40, carriedEqId);
        Xxh64.putLe32(dst, off + 48, Math.max(0, carriedMaxStack));
        Xxh64.putLe32(dst, off + 52, carriedFlags);
        Xxh64.putLe32(dst, off + 56, hoveredMetaId);
        Xxh64.putLe32(dst, off + 60, focusedMetaId);
    }

    /** Writes a 32-byte {@code MenuSlotMeta} entry at {@code dst[off..off+32)}. */
    public static void putSlotMeta(
        byte[] dst,
        int off,
        int x,
        int y,
        int w,
        int h,
        int section,
        int containerSlot,
        int flags,
        int maxStack,
        int maxStackCarried,
        int maxStackHovered,
        int stackMaxStack,
        long eqId
    ) {
        putLe16(dst, off, clampI16(x));
        putLe16(dst, off + 2, clampI16(y));
        putLe16(dst, off + 4, clampU16(w));
        putLe16(dst, off + 6, clampU16(h));
        dst[off + 8] = (byte) (section & 0xFF);
        dst[off + 9] = 0;
        putLe16(dst, off + 10, clampU16(containerSlot));
        Xxh64.putLe32(dst, off + 12, flags);
        putLe16(dst, off + 16, clampU16(maxStack));
        putLe16(dst, off + 18, clampU16(maxStackCarried));
        putLe16(dst, off + 20, clampU16(maxStackHovered));
        putLe16(dst, off + 22, clampU16(stackMaxStack));
        putLe64(dst, off + 24, eqId);
    }

    /** Encodes {@code text} as UTF-8 into {@code dst[off..]}, clamped cleanly on a UTF-8 boundary to {@code maxBytes}. */
    public static int putClampedUtf8(byte[] dst, int off, String text, int maxBytes) {
        if (text == null || text.isEmpty() || maxBytes <= 0) {
            return 0;
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int n = clampUtf8Boundary(raw, Math.min(maxBytes, dst.length - off));
        if (n > 0) {
            System.arraycopy(raw, 0, dst, off, n);
        }
        return n;
    }

    /** Returns the largest valid UTF-8 prefix length of {@code utf8} not exceeding {@code maxBytes}. */
    public static int clampUtf8Boundary(byte[] utf8, int maxBytes) {
        if (utf8 == null || maxBytes <= 0) {
            return 0;
        }
        if (utf8.length <= maxBytes) {
            return utf8.length;
        }
        int end = maxBytes;
        while (end > 0 && (utf8[end] & 0xC0) == 0x80) {
            end--;
        }
        return end;
    }

    public static int clampI16(int v) {
        return v < Short.MIN_VALUE ? Short.MIN_VALUE : Math.min(v, Short.MAX_VALUE);
    }

    public static int clampU16(int v) {
        return v < 0 ? 0 : Math.min(v, 0xFFFF);
    }

    public static void putLe16(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    public static void putLe64(byte[] dst, int off, long v) {
        Xxh64.putLe32(dst, off, (int) v);
        Xxh64.putLe32(dst, off + 4, (int) (v >>> 32));
    }
}
