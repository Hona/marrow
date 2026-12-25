package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable decoded {@code MITD} v1 item-display record (custom fill bar, dynamic foil rule, and
 * multi-tab creative-tab placements with optional {@code after} anchors) attached to an
 * {@link ItemDef88} from the optional trailing {@code MCNT} v1 table at
 * {@code TBL_CREATIVE_TAB + 12} ({@code 0x10C}).
 *
 * <p>Mirrors {@code packages/game/content/item_display.blood} and fails closed on any
 * out-of-bounds, unaligned, unsorted, reserved-bit, or malformed entry.
 */
public final class ItemDisplay {
    /** {@code MCNT} header flag bit indicating an optional trailing {@code MITD} table ({@code 1 << 9}). */
    public static final int CONTENT_FLAG_ITEM_DISPLAY = 1 << 9;
    /** Table directory index whose {@code +12} slot stores the {@code MITD} offset ({@code TBL_CREATIVE_TAB = 12}). */
    public static final int TBL_CREATIVE_TAB = 12;
    /** Byte offset of the {@code MITD} table pointer inside {@code MCNT} ({@code 0x10C}). */
    public static final int MCNT_MITD_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_CREATIVE_TAB * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** Little-endian {@code "MITD"} magic word ({@code 0x4454494D}). */
    public static final int MAGIC = 0x4454_494D;
    /** Base {@code MITD} format version ({@code 1}: at most one primary bar per item). */
    public static final int VERSION = 1;
    /** Extended {@code MITD} format version ({@code 2}: adds optional {@link #BAR_FLAG_SECONDARY_ROW} second bar per item). */
    public static final int VERSION_V2 = 2;
    /** Fixed {@code MITD} header size in bytes ({@code 16}). */
    public static final int HEADER_BYTES = 16;
    /** Fixed {@code MITD} item-bar entry stride in bytes ({@code 48}). */
    public static final int BAR_STRIDE = 48;
    /** Fixed {@code MITD} creative-tab placement stride in bytes ({@code 24}). */
    public static final int TAB_STRIDE = 24;
    /** Maximum creative-tab placements per item ({@code 64}). */
    public static final int MAX_TAB_PLACEMENTS_PER_ITEM = 64;
    /** Maximum total creative-tab placements per {@code MITD} table ({@code 65535}). */
    public static final int MAX_TOTAL_TAB_PLACEMENTS = 65_535;

    public static final int BAR_VIS_NONE = 0;
    public static final int BAR_VIS_ALWAYS = 1;
    public static final int BAR_VIS_NON_EMPTY = 2;
    public static final int BAR_VIS_PARTIAL = 3;
    public static final int BAR_VIS_NOT_FULL = 4;
    public static final int BAR_VIS_MAX = 4;

    public static final int BAR_COLOR_HSV_DURABILITY = 0;
    public static final int BAR_COLOR_FIXED_RGB = 1;
    public static final int BAR_COLOR_FROM_CUSTOM_DATA = 2;
    public static final int BAR_COLOR_MAX = 2;

    public static final int BAR_FLAG_FOIL_WHEN_POSITIVE = 1 << 0;
    public static final int BAR_FLAG_USE_DAMAGE_REMAINING = 1 << 1;
    public static final int BAR_FLAG_ROUND_WIDTH = 1 << 2;
    /** {@code MITD} v2: draw this bar on the secondary stacked row ({@code y + 11} when primary is visible, else {@code y + 13}). */
    public static final int BAR_FLAG_SECONDARY_ROW = 1 << 3;
    public static final int BAR_FLAGS_MASK = 15;

    public static final int TAB_PLACE_PARENT_ONLY = 1 << 0;
    public static final int TAB_PLACE_SEARCH_ONLY = 1 << 1;
    public static final int TAB_PLACE_FLAGS_MASK = 3;

    /** Shared empty instance for items without {@code MITD} entries. */
    public static final ItemDisplay NONE = new ItemDisplay(null, Collections.emptyList());

    /** One decoded {@code MITD} custom fill-bar and dynamic enchantment-glint rule. */
    public record BarDef(
        int visMode,
        int colorMode,
        int flags,
        long defaultMax,
        int fixedRgb,
        String valueKey,
        String maxKey,
        String colorKey
    ) {
        public BarDef {
            valueKey = valueKey == null ? "" : valueKey;
            maxKey = maxKey == null ? "" : maxKey;
            colorKey = colorKey == null ? "" : colorKey;
            fixedRgb &= 0x00FF_FFFF;
        }

        public boolean foilWhenPositive() { return (flags & BAR_FLAG_FOIL_WHEN_POSITIVE) != 0; }
        public boolean useDamageRemaining() { return (flags & BAR_FLAG_USE_DAMAGE_REMAINING) != 0; }
        public boolean roundWidth() { return (flags & BAR_FLAG_ROUND_WIDTH) != 0; }
        public boolean secondaryRow() { return (flags & BAR_FLAG_SECONDARY_ROW) != 0; }
        /** Returns unsigned {@link #defaultMax} saturated to {@code [0, Long.MAX_VALUE]}. */
        public long defaultMaxSigned() { return defaultMax < 0L ? Long.MAX_VALUE : defaultMax; }
    }

    /** One decoded {@code MITD} creative-tab placement with optional {@code afterItemId} anchor. */
    public record TabPlacement(String tabId, String afterItemId, int flags) {
        public TabPlacement {
            tabId = tabId == null ? "" : tabId;
            afterItemId = afterItemId == null ? "" : afterItemId;
        }

        public boolean inParentTab() { return (flags & TAB_PLACE_SEARCH_ONLY) == 0; }
        public boolean inSearchTab() { return (flags & TAB_PLACE_PARENT_ONLY) == 0; }
    }

    /** Optional primary custom fill-bar / dynamic-foil rule, or {@code null}. */
    public final BarDef bar;
    /** Optional {@code MITD} v2 secondary stacked fill-bar rule, or {@code null}. */
    public final BarDef secondaryBar;
    /** Immutable ordered list of extra creative-tab placements (never {@code null}). */
    public final List<TabPlacement> tabPlacements;

    public ItemDisplay(BarDef bar, List<TabPlacement> tabPlacements) {
        this(bar, null, tabPlacements);
    }

    public ItemDisplay(BarDef bar, BarDef secondaryBar, List<TabPlacement> tabPlacements) {
        this.bar = bar;
        this.secondaryBar = secondaryBar;
        this.tabPlacements = (tabPlacements == null || tabPlacements.isEmpty())
            ? Collections.emptyList()
            : List.copyOf(tabPlacements);
    }

    public boolean hasBar() { return bar != null; }
    public boolean hasSecondaryBar() { return secondaryBar != null; }
    public boolean hasTabPlacements() { return !tabPlacements.isEmpty(); }

    /**
     * Decodes and attaches any trailing {@code MITD} v1 entries onto {@code items} in place.
     * No-op when {@link #CONTENT_FLAG_ITEM_DISPLAY} is clear in {@code mcntRaw}'s header flags.
     */
    static void applyFromMcnt(byte[] mcntRaw, long total, int poolOff, int poolLen, ItemDef88[] items) {
        int headerFlags = Xxh64.le32(mcntRaw, 8);
        if ((headerFlags & CONTENT_FLAG_ITEM_DISPLAY) == 0) {
            return;
        }
        long maxEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        if (poolLen > 0) {
            maxEnd = Math.max(maxEnd, (long) poolOff + poolLen);
        }
        for (int t = 0; t < ItemDef88.MCNT_TABLE_COUNT; t++) {
            int db = ItemDef88.MCNT_HEADER_BYTES + t * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            long off = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, db));
            long cnt = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, db + 4));
            long str = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, db + 8));
            if (cnt > 0 && str > 0) {
                if (off > total || cnt > (total - off) / str) {
                    throw new IllegalArgumentException("invalid MCNT: table " + t + " out of bounds");
                }
                maxEnd = Math.max(maxEnd, off + cnt * str);
            }
        }
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, MCNT_MITD_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("invalid MCNT: MITD header out of bounds or unaligned: " + extOff);
        }
        int base = (int) extOff;
        if (Xxh64.le32(mcntRaw, base) != MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad MITD magic");
        }
        int version = le16u(mcntRaw, base + 4);
        if (version != VERSION && version != VERSION_V2) {
            throw new IllegalArgumentException("invalid MCNT: unsupported MITD version " + version);
        }
        if (le16u(mcntRaw, base + 6) != 0) {
            throw new IllegalArgumentException("invalid MCNT: non-zero MITD header reserved field");
        }
        long barCount = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, base + 8));
        long tabCount = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, base + 12));
        long maxBars = version == VERSION_V2 ? (long) items.length * 2L : (long) items.length;
        if (barCount > maxBars || tabCount > MAX_TOTAL_TAB_PLACEMENTS) {
            throw new IllegalArgumentException("invalid MCNT: MITD count out of bounds");
        }
        long rem = total - extOff - HEADER_BYTES;
        if (barCount > rem / BAR_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: MITD bar entries truncated");
        }
        long barBytes = barCount * BAR_STRIDE;
        if (tabCount > (rem - barBytes) / TAB_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: MITD tab placements truncated");
        }

        int barsOff = base + HEADER_BYTES;
        Map<Integer, BarDef> barsByIdx = barCount == 0 ? Collections.emptyMap() : new HashMap<>((int) barCount * 2);
        Map<Integer, BarDef> secBarsByIdx = (barCount == 0 || version < VERSION_V2) ? Collections.emptyMap() : new HashMap<>();
        long prevBarKey = -1L;
        for (int i = 0; i < (int) barCount; i++) {
            int rec = barsOff + i * BAR_STRIDE;
            long idxL = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, rec));
            int vis = mcntRaw[rec + 4] & 0xFF;
            int col = mcntRaw[rec + 5] & 0xFF;
            int flags = mcntRaw[rec + 6] & 0xFF;
            boolean isSec = (flags & BAR_FLAG_SECONDARY_ROW) != 0;
            if (isSec && version < VERSION_V2) {
                throw new IllegalArgumentException("invalid MCNT: BAR_FLAG_SECONDARY_ROW requires MITD v2");
            }
            long barKey = (idxL << 1) | (isSec ? 1L : 0L);
            if (idxL >= items.length || barKey <= prevBarKey) {
                throw new IllegalArgumentException("invalid MCNT: MITD bar item_idx/row out of bounds or unsorted: " + idxL);
            }
            prevBarKey = barKey;
            int rsv1 = mcntRaw[rec + 7] & 0xFF;
            long defMax = le64(mcntRaw, rec + 8);
            int rgb = Xxh64.le32(mcntRaw, rec + 16);
            int rsv2 = Xxh64.le32(mcntRaw, rec + 20);
            String valueKey = readOptPoolStr(mcntRaw, poolOff, poolLen, Xxh64.le32(mcntRaw, rec + 24), Xxh64.le32(mcntRaw, rec + 28));
            String maxKey = readOptPoolStr(mcntRaw, poolOff, poolLen, Xxh64.le32(mcntRaw, rec + 32), Xxh64.le32(mcntRaw, rec + 36));
            String colorKey = readOptPoolStr(mcntRaw, poolOff, poolLen, Xxh64.le32(mcntRaw, rec + 40), Xxh64.le32(mcntRaw, rec + 44));
            boolean useDmg = (flags & BAR_FLAG_USE_DAMAGE_REMAINING) != 0;
            boolean needsValue = vis != BAR_VIS_NONE || (flags & BAR_FLAG_FOIL_WHEN_POSITIVE) != 0;
            if (rsv1 != 0 || rsv2 != 0
                || vis > BAR_VIS_MAX
                || col > BAR_COLOR_MAX
                || (flags & ~BAR_FLAGS_MASK) != 0
                || (rgb & 0xFF00_0000) != 0
                || (!useDmg && valueKey.isEmpty() && needsValue)
                || (!valueKey.isEmpty() && !isValidKey(valueKey))
                || (!maxKey.isEmpty() && !isValidKey(maxKey))
                || (!colorKey.isEmpty() && !isValidKey(colorKey))) {
                throw new IllegalArgumentException("invalid MCNT: malformed MITD bar entry for item " + idxL);
            }
            BarDef def = new BarDef(vis, col, flags, defMax, rgb, valueKey, maxKey, colorKey);
            if (isSec) {
                secBarsByIdx.put((int) idxL, def);
            } else {
                barsByIdx.put((int) idxL, def);
            }
        }

        int tabsOff = barsOff + (int) barBytes;
        Map<Integer, List<TabPlacement>> tabsByIdx = tabCount == 0 ? Collections.emptyMap() : new HashMap<>();
        long prevTabIdx = -1L;
        int runCount = 0;
        for (int i = 0; i < (int) tabCount; i++) {
            int rec = tabsOff + i * TAB_STRIDE;
            long idxL = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, rec));
            if (idxL >= items.length || idxL < prevTabIdx) {
                throw new IllegalArgumentException("invalid MCNT: MITD tab item_idx out of bounds or unsorted: " + idxL);
            }
            if (idxL == prevTabIdx) {
                runCount++;
            } else {
                prevTabIdx = idxL;
                runCount = 1;
            }
            if (runCount > MAX_TAB_PLACEMENTS_PER_ITEM) {
                throw new IllegalArgumentException("invalid MCNT: too many MITD tab placements for item " + idxL);
            }
            int flags = Xxh64.le32(mcntRaw, rec + 4);
            int both = TAB_PLACE_PARENT_ONLY | TAB_PLACE_SEARCH_ONLY;
            if ((flags & ~TAB_PLACE_FLAGS_MASK) != 0 || (flags & both) == both) {
                throw new IllegalArgumentException("invalid MCNT: bad MITD tab placement flags for item " + idxL);
            }
            String tabId = readOptPoolStr(mcntRaw, poolOff, poolLen, Xxh64.le32(mcntRaw, rec + 8), Xxh64.le32(mcntRaw, rec + 12));
            String afterId = readOptPoolStr(mcntRaw, poolOff, poolLen, Xxh64.le32(mcntRaw, rec + 16), Xxh64.le32(mcntRaw, rec + 20));
            if (!isValidNsId(tabId) || (!afterId.isEmpty() && !isValidNsId(afterId))) {
                throw new IllegalArgumentException("invalid MCNT: bad MITD tab placement ID for item " + idxL);
            }
            tabsByIdx.computeIfAbsent((int) idxL, k -> new ArrayList<>()).add(new TabPlacement(tabId, afterId, flags));
        }

        if (barsByIdx.isEmpty() && secBarsByIdx.isEmpty() && tabsByIdx.isEmpty()) {
            return;
        }
        for (Map.Entry<Integer, BarDef> e : barsByIdx.entrySet()) {
            int idx = e.getKey();
            BarDef sec = secBarsByIdx.isEmpty() ? null : secBarsByIdx.remove(idx);
            List<TabPlacement> tps = tabsByIdx.remove(idx);
            items[idx] = items[idx].withDisplay(new ItemDisplay(e.getValue(), sec, tps));
        }
        for (Map.Entry<Integer, BarDef> e : secBarsByIdx.entrySet()) {
            int idx = e.getKey();
            List<TabPlacement> tps = tabsByIdx.remove(idx);
            items[idx] = items[idx].withDisplay(new ItemDisplay(null, e.getValue(), tps));
        }
        for (Map.Entry<Integer, List<TabPlacement>> e : tabsByIdx.entrySet()) {
            int idx = e.getKey();
            items[idx] = items[idx].withDisplay(new ItemDisplay(null, e.getValue()));
        }
    }

    private static String readOptPoolStr(byte[] raw, int poolOff, int poolLen, int sOff, int sLen) {
        if (sLen == 0) {
            if (sOff != 0) {
                throw new IllegalArgumentException("invalid MCNT: non-zero MITD offset for empty string");
            }
            return "";
        }
        long o = Integer.toUnsignedLong(sOff);
        long l = Integer.toUnsignedLong(sLen);
        if (o > poolLen || l > poolLen - o) {
            throw new IllegalArgumentException("invalid MCNT: MITD string out of pool bounds");
        }
        int start = poolOff + (int) o;
        int len = (int) l;
        if (!ComponentInternBridge.isValidUtf8(raw, start, len)) {
            throw new IllegalArgumentException("invalid MCNT: MITD string is not valid UTF-8");
        }
        return new String(raw, start, len, StandardCharsets.UTF_8);
    }

    private static boolean isValidKey(String s) {
        if (s.isEmpty() || s.getBytes(StandardCharsets.UTF_8).length > 256) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidNsId(String s) {
        int colon = s.indexOf(':');
        if (colon <= 0 || colon >= s.length() - 1 || s.indexOf(':', colon + 1) >= 0) {
            return false;
        }
        for (int i = 0; i < colon; i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        for (int i = colon + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return true;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static long le64(byte[] d, int i) {
        return (Xxh64.le32(d, i) & 0xFFFF_FFFFL) | ((Xxh64.le32(d, i + 4) & 0xFFFF_FFFFL) << 32);
    }
}
