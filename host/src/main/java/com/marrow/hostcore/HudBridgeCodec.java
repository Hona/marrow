package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Pure {@code java.base} wire codec for the off-heap {@code MHD1} (client HUD mirror,
 * host-to-native) and {@code MBC1} (mirrored block changes, host-to-native)
 * {@link DualSpscRing} sideband channels.
 *
 * <p>All multi-byte fields are little-endian. Using sideband rings keeps
 * {@link HostAbi#ABI_SCHEMA_HASH} unchanged.
 */
public final class HudBridgeCodec {
    /** Little-endian magic {@code "MHD1"} ({@code 0x3144484D}) for client HUD mirror records. */
    public static final int MHD1_MAGIC = 0x3144_484D;
    /** Common {@code MHD1} header size ({@code magic: u32, op: u32}). */
    public static final int MHD1_HEADER_BYTES = 8;
    /** {@code MHD1} opcode: clear messages, boss bars, sidebar, and player tab ({@code 8 B}). */
    public static final int MHD1_OP_CLEAR = 0;
    /** {@code MHD1} opcode: append one displayed client message ({@code 40 + text_len B}). */
    public static final int MHD1_OP_MESSAGE = 1;
    /** {@code MHD1} opcode: replace active boss bar snapshot ({@code 12 + sum(8 + name_len) B}). */
    public static final int MHD1_OP_BOSS_BARS = 2;
    /** {@code MHD1} opcode: replace active sidebar snapshot ({@code 12 + sum(8 + text_len) B}). */
    public static final int MHD1_OP_SIDEBAR = 3;
    /** {@code MHD1} opcode: replace connected remote server address ({@code 12 + addr_len B}). */
    public static final int MHD1_OP_SERVER_ADDRESS = 4;
    /** {@code MHD1} opcode: replace active vanilla sign/book editor screen state ({@code 32 B}). */
    public static final int MHD1_OP_SCREEN_EDITOR = 5;
    /** {@code MHD1} opcode: replace the player tab list snapshot ({@code 12 + sum(24 + text_len) B}). */
    public static final int MHD1_OP_PLAYER_TAB = 6;
    /** {@code MHD1} opcode: replace the player tab header and footer ({@code 16 + header_len + footer_len B}). */
    public static final int MHD1_OP_PLAYER_TAB_TEXT = 7;
    /** {@code MHD1} opcode: replace or clear the active hovered item tooltip target ({@code 56 B}; {@code seq == 0} clears). */
    public static final int MHD1_OP_TOOLTIP_TARGET = 8;
    /** Fixed wire size of one encoded {@code HoveredTooltip} payload ({@code 48 B}). */
    public static final int HOVERED_TOOLTIP_WIRE_BYTES = 48;
    /** Exact byte size of one {@link #MHD1_OP_TOOLTIP_TARGET} record ({@code 8 + 48 = 56 B}). */
    public static final int MHD1_TOOLTIP_TARGET_BYTES = MHD1_HEADER_BYTES + HOVERED_TOOLTIP_WIRE_BYTES;
    /** {@code HoveredTooltip.flags} bit 0: Shift is held. */
    public static final int TOOLTIP_CTX_SHIFT = 1 << 0;
    /** {@code HoveredTooltip.flags} bit 1: Ctrl (or Command on macOS) is held. */
    public static final int TOOLTIP_CTX_CTRL = 1 << 1;
    /** {@code HoveredTooltip.flags} bit 2: Alt is held. */
    public static final int TOOLTIP_CTX_ALT = 1 << 2;
    /** {@code HoveredTooltip.flags} bit 3: advanced item tooltips ({@code F3+H}) are active. */
    public static final int TOOLTIP_CTX_ADVANCED = 1 << 3;
    /** {@code HoveredTooltip.flags} bit 4: creative tooltip flag is active. */
    public static final int TOOLTIP_CTX_CREATIVE = 1 << 4;
    /** {@code HoveredTooltip.flags} bit 5: hovered stack carries {@code minecraft:custom_data}. */
    public static final int TOOLTIP_CTX_HAS_CUSTOM_DATA = 1 << 5;
    /** Bitmask of all defined {@code TOOLTIP_CTX_*} bits. */
    public static final int TOOLTIP_CTX_FLAG_MASK = 0x3F;
    /** Dynamic tooltip line flag bit 0: italic. */
    public static final int TOOLTIP_LINE_ITALIC = 1 << 0;
    /** Dynamic tooltip line flag bit 1: bold. */
    public static final int TOOLTIP_LINE_BOLD = 1 << 1;
    /** Dynamic tooltip line flag bit 2: underlined. */
    public static final int TOOLTIP_LINE_UNDERLINED = 1 << 2;
    /** Dynamic tooltip line flag bit 3: strikethrough. */
    public static final int TOOLTIP_LINE_STRIKETHROUGH = 1 << 3;
    /** Dynamic tooltip line flag bit 4: explicit 24-bit RGB color (allows {@code 0x000000} black). */
    public static final int TOOLTIP_LINE_HAS_COLOR = 1 << 4;
    /** Dynamic tooltip line flag bit 5: interpret {@code text} as a translation key. */
    public static final int TOOLTIP_LINE_TRANSLATABLE = 1 << 5;
    /** Bitmask of all defined {@code TOOLTIP_LINE_*} bits. */
    public static final int TOOLTIP_LINE_FLAG_MASK = 0x3F;
    /** Maximum valid 24-bit RGB color value ({@code 0x00FFFFFF}). */
    public static final int TOOLTIP_COLOR_MAX = 0x00FF_FFFF;
    /** Maximum dynamic tooltip lines accepted across all mods in one frame ({@code 32}). */
    public static final int TOOLTIP_MAX_LINES = 32;
    /** Maximum dynamic tooltip lines accepted from one mod slot in one frame ({@code 16}). */
    public static final int TOOLTIP_MAX_LINES_PER_MOD = 16;
    /** Maximum UTF-8 byte length of one dynamic tooltip line or translation key ({@code 256}). */
    public static final int TOOLTIP_MAX_LINE_BYTES = 256;
    /** Maximum combined UTF-8 bytes of all dynamic tooltip lines in one frame ({@code 4096}). */
    public static final int TOOLTIP_MAX_TOTAL_BYTES = 4096;
    /** Little-endian magic {@code "MTL1"} ({@code 0x314C544D}) for {@code QUERY_TOOLTIP_LINES} payloads. */
    public static final int MTL1_MAGIC = 0x314C_544D;
    /** Fixed header byte size of one {@code MTL1} payload ({@code magic: u32, line_count: u32, target_seq: u64}). */
    public static final int MTL1_HEADER_BYTES = 16;
    /** Fixed per-line header byte size inside {@code MTL1} ({@code color_rgb: u32, flags: u32, text_len: u32}). */
    public static final int MTL1_LINE_HEADER_BYTES = 12;
    /** Maximum byte size of one {@code MTL1} payload ({@code 16 + 32 * 12 + 4096 = 4496}). */
    public static final int MTL1_MAX_BYTES =
        MTL1_HEADER_BYTES + TOOLTIP_MAX_LINES * MTL1_LINE_HEADER_BYTES + TOOLTIP_MAX_TOTAL_BYTES;

    /** One decoded dynamic tooltip line from an {@code MTL1} payload. */
    public record TooltipLine(String text, int colorRgb, int flags) {
        /** Returns {@code true} when {@link #text()} is a translation key rather than literal text. */
        public boolean isTranslatable() {
            return (flags & TOOLTIP_LINE_TRANSLATABLE) != 0;
        }
    }

    /** Decoded {@code MTL1} payload returned by {@link HostCoreRuntime#QUERY_TOOLTIP_LINES}. */
    public record TooltipLinesPacket(long targetSeq, List<TooltipLine> lines) {}
    /** Exact byte size of one {@link #MHD1_OP_SCREEN_EDITOR} record. */
    public static final int MHD1_SCREEN_EDITOR_BYTES = 32;
    /** {@link #MHD1_OP_SCREEN_EDITOR} kind: no vanilla sign or book editor screen is open. */
    public static final int SCREEN_EDITOR_NONE = 0;
    /** {@link #MHD1_OP_SCREEN_EDITOR} kind: {@code AbstractSignEditScreen} is open. */
    public static final int SCREEN_EDITOR_SIGN = 1;
    /** {@link #MHD1_OP_SCREEN_EDITOR} kind: {@code BookEditScreen} is open. */
    public static final int SCREEN_EDITOR_BOOK = 2;
    /** {@link #MHD1_OP_SCREEN_EDITOR} flag bit 0: editing the front face of a sign. */
    public static final int SCREEN_EDITOR_FLAG_FRONT = 1;

    /** Fixed header byte size of a {@code CMD_OPEN_SCREEN} screen-text action payload. */
    public static final int SCREEN_TEXT_HDR_BYTES = 16;
    /** Screen-text action opcode for {@code InputWrite.sign_set_line}. */
    public static final int SCREEN_TEXT_OP_SIGN_SET_LINE = 1;
    /** Screen-text action opcode for {@code InputWrite.sign_done}. */
    public static final int SCREEN_TEXT_OP_SIGN_DONE = 2;
    /** Screen-text action opcode for {@code InputWrite.book_set_page}. */
    public static final int SCREEN_TEXT_OP_BOOK_SET_PAGE = 3;
    /** Screen-text action opcode for {@code InputWrite.book_done}. */
    public static final int SCREEN_TEXT_OP_BOOK_DONE = 4;
    /** Maximum queued screen-text actions retained on the client host. */
    public static final int SCREEN_TEXT_MAX_PENDING = 128;

    /** Maximum UTF-16 code units in an anvil rename ({@code AnvilMenu.MAX_NAME_LENGTH}). */
    public static final int ANVIL_NAME_MAX_CHARS = 50;
    /** Maximum UTF-8 bytes of any valid anvil rename ({@code ANVIL_NAME_MAX_CHARS * 3}). */
    public static final int ANVIL_NAME_MAX_BYTES = ANVIL_NAME_MAX_CHARS * 3;
    /** Number of editable text lines per sign face ({@code AbstractSignEditScreen.LINE_COUNT}). */
    public static final int SIGN_LINES = 4;
    /** Maximum UTF-16 code units on one sign line ({@code ServerboundSignUpdatePacket.MAX_STRING_LENGTH}). */
    public static final int SIGN_LINE_MAX_CHARS = 384;
    /** Maximum UTF-8 bytes of any valid sign editor line ({@code SIGN_LINE_MAX_CHARS * 3}). */
    public static final int SIGN_EDIT_LINE_MAX_BYTES = SIGN_LINE_MAX_CHARS * 3;
    /** Maximum pages in a writable book ({@code WritableBookContent.MAX_PAGES}). */
    public static final int BOOK_MAX_PAGES = 100;
    /** Maximum UTF-16 code units on one editable book page ({@code WritableBookContent.PAGE_EDIT_LENGTH}). */
    public static final int BOOK_PAGE_MAX_CHARS = 1024;
    /** Maximum UTF-8 bytes of any valid editable book page ({@code BOOK_PAGE_MAX_CHARS * 3}). */
    public static final int BOOK_PAGE_MAX_BYTES = BOOK_PAGE_MAX_CHARS * 3;
    /** Maximum wrapped lines on one {@code BookEditScreen} page ({@code TEXT_HEIGHT / 9 = 14}). */
    public static final int BOOK_PAGE_MAX_LINES = 14;
    /** Maximum UTF-16 code units when signing a book ({@code BookSignScreen} title box limit). */
    public static final int BOOK_TITLE_MAX_CHARS = 15;
    /** Maximum UTF-8 bytes of any valid book signing title ({@code BOOK_TITLE_MAX_CHARS * 3}). */
    public static final int BOOK_TITLE_MAX_BYTES = BOOK_TITLE_MAX_CHARS * 3;
    /** Maximum UTF-16 code units in the vanilla chat box ({@code SharedConstants.MAX_CHAT_LENGTH}). */
    public static final int CHAT_INPUT_MAX_CHARS = 256;
    /** Maximum UTF-8 bytes of any valid chat box draft ({@code CHAT_INPUT_MAX_CHARS * 3}). */
    public static final int CHAT_INPUT_MAX_BYTES = CHAT_INPUT_MAX_CHARS * 3;
    /** Fixed header byte size of a {@code SYNC_OP_CHAT_INPUT_GET} / {@code OP_INPUT_CHAT_INPUT} response. */
    public static final int CHAT_INPUT_HDR_BYTES = 12;
    /** Maximum wire byte size of a {@code SYNC_OP_CHAT_INPUT_GET} / {@code OP_INPUT_CHAT_INPUT} response. */
    public static final int CHAT_INPUT_MAX_WIRE_BYTES = CHAT_INPUT_HDR_BYTES + CHAT_INPUT_MAX_BYTES;
    /** Fixed header byte size of a {@code SYNC_OP_CHAT_INPUT_SET} request ({@code cursor:u32, text_len:u32}). */
    public static final int CHAT_INPUT_SET_HDR_BYTES = 8;

    /** Decoded {@code CMD_OPEN_SCREEN} ({@code OPEN_SCREEN_FLAG_TEXT}) action. */
    public record ScreenTextAction(int op, int index, long screenGen, String text) {}
    /** Fixed header byte size of {@link #MHD1_OP_MESSAGE}. */
    public static final int MHD1_MSG_HEADER_BYTES = 40;
    /** Fixed header byte size of {@link #MHD1_OP_BOSS_BARS} and {@link #MHD1_OP_SIDEBAR}. */
    public static final int MHD1_LIST_HEADER_BYTES = 12;
    /** Fixed per-entry header byte size in boss bar and sidebar snapshots. */
    public static final int MHD1_ENTRY_HEADER_BYTES = 8;

    /** {@code ClientMessage.kind}: player chat (including disguised chat with zero sender UUID). */
    public static final int MSG_KIND_CHAT = 0;
    /** {@code ClientMessage.kind}: server or client system chat line. */
    public static final int MSG_KIND_SYSTEM = 1;
    /** {@code ClientMessage.kind}: actionbar overlay message. */
    public static final int MSG_KIND_ACTIONBAR = 2;
    /** {@code ClientMessage.kind}: main title message. */
    public static final int MSG_KIND_TITLE = 3;
    /** {@code ClientMessage.kind}: subtitle message. */
    public static final int MSG_KIND_SUBTITLE = 4;
    /** Total number of valid {@code MSG_KIND_*} discriminants. */
    public static final int MSG_KIND_COUNT = 5;

    /** Total number of valid {@code BossEvent.BossBarColor} ordinals ({@code 0..6}). */
    public static final int BOSS_BAR_COLOR_COUNT = 7;

    /** Maximum plain UTF-8 bytes retained per displayed client message. */
    public static final int CLIENT_MESSAGE_MAX_BYTES = 4_096;
    /** Maximum active boss bars encoded in one {@link #MHD1_OP_BOSS_BARS} snapshot. */
    public static final int BOSS_BAR_MAX_COUNT = 32;
    /** Maximum plain UTF-8 bytes retained per boss bar name. */
    public static final int BOSS_BAR_MAX_NAME_BYTES = 512;
    /** Maximum sidebar lines encoded in one {@link #MHD1_OP_SIDEBAR} snapshot (title + 15 entries). */
    public static final int SIDEBAR_MAX_LINES = 16;
    /** Maximum plain UTF-8 bytes retained per sidebar line. */
    public static final int SIDEBAR_MAX_LINE_BYTES = 512;
    /** Maximum entries encoded in one {@link #MHD1_OP_PLAYER_TAB} snapshot ({@code PlayerTabOverlay} shows 80). */
    public static final int PLAYER_TAB_MAX_ENTRIES = 80;
    /** Maximum plain UTF-8 bytes retained per player tab entry. */
    public static final int PLAYER_TAB_MAX_ENTRY_BYTES = 512;
    /** Maximum plain UTF-8 bytes retained for the player tab header, and for the footer. */
    public static final int PLAYER_TAB_MAX_TEXT_BYTES = 4_096;
    /** Fixed per-entry header byte size in {@link #MHD1_OP_PLAYER_TAB} snapshots. */
    public static final int MHD1_PLAYER_TAB_ENTRY_HEADER_BYTES = 24;
    /** Fixed header byte size of {@link #MHD1_OP_PLAYER_TAB_TEXT}. */
    public static final int MHD1_PLAYER_TAB_TEXT_HEADER_BYTES = 16;
    /** Maximum UTF-8 bytes retained for the connected remote server address. */
    public static final int SERVER_ADDRESS_MAX_BYTES = 512;
    /** Maximum byte size of one {@link #MHD1_OP_SERVER_ADDRESS} record ({@code 12 + 512}). */
    public static final int MHD1_SERVER_ADDRESS_MAX_BYTES = MHD1_LIST_HEADER_BYTES + SERVER_ADDRESS_MAX_BYTES;

    /** Maximum byte size of one {@link #MHD1_OP_MESSAGE} record ({@code 40 + 4096}). */
    public static final int MHD1_MSG_MAX_BYTES = MHD1_MSG_HEADER_BYTES + CLIENT_MESSAGE_MAX_BYTES;
    /** Maximum byte size of one {@link #MHD1_OP_BOSS_BARS} record ({@code 12 + 32 * 520}). */
    public static final int MHD1_BOSS_BARS_MAX_BYTES =
        MHD1_LIST_HEADER_BYTES + BOSS_BAR_MAX_COUNT * (MHD1_ENTRY_HEADER_BYTES + BOSS_BAR_MAX_NAME_BYTES);
    /** Maximum byte size of one {@link #MHD1_OP_SIDEBAR} record ({@code 12 + 16 * 520}). */
    public static final int MHD1_SIDEBAR_MAX_BYTES =
        MHD1_LIST_HEADER_BYTES + SIDEBAR_MAX_LINES * (MHD1_ENTRY_HEADER_BYTES + SIDEBAR_MAX_LINE_BYTES);
    /** Maximum byte size of one {@link #MHD1_OP_PLAYER_TAB} record ({@code 12 + 80 * 536}). */
    public static final int MHD1_PLAYER_TAB_MAX_BYTES = MHD1_LIST_HEADER_BYTES
        + PLAYER_TAB_MAX_ENTRIES * (MHD1_PLAYER_TAB_ENTRY_HEADER_BYTES + PLAYER_TAB_MAX_ENTRY_BYTES);
    /** Maximum byte size of any {@code MHD1} record ({@code 42892 B}). */
    public static final int MHD1_MAX_RECORD_BYTES = MHD1_PLAYER_TAB_MAX_BYTES;

    /** Little-endian magic {@code "MBC1"} ({@code 0x3143424D}) for block-change mirror records. */
    public static final int MBC1_MAGIC = 0x3143_424D;
    /** Common {@code MBC1} header size ({@code magic: u32, op: u32}). */
    public static final int MBC1_HEADER_BYTES = 8;
    /** {@code MBC1} opcode: clear all retained block changes ({@code 8 B}). */
    public static final int MBC1_OP_CLEAR = 0;
    /** {@code MBC1} opcode: append one mirrored block change ({@code 36 B}). */
    public static final int MBC1_OP_CHANGE = 1;
    /** Exact byte size of one {@link #MBC1_OP_CHANGE} record. */
    public static final int MBC1_CHANGE_BYTES = 36;

    /** One boss bar entry passed to {@link #encodeBossBars}. */
    public record BossBarEntry(String name, float progress, int color) {}

    /** One scoreboard sidebar line passed to {@link #encodeSidebar}. */
    public record SidebarEntry(String text, int score) {}

    /** One player tab entry passed to {@link #encodePlayerTab}. */
    public record PlayerTabEntry(long uuidHi, long uuidLo, int ping, String text) {}

    private HudBridgeCodec() {}

    /** Returns {@code true} when {@code kind} is a valid {@code MSG_KIND_*} value. */
    public static boolean isValidMsgKind(int kind) {
        return kind >= 0 && kind < MSG_KIND_COUNT;
    }

    /** Returns {@code true} when {@code color} is a valid boss bar color ordinal ({@code 0..6}). */
    public static boolean isValidBossBarColor(int color) {
        return color >= 0 && color < BOSS_BAR_COLOR_COUNT;
    }

    /** Clamps {@code progress} into {@code [0.0f, 1.0f]}, mapping NaN and negative infinity to {@code 0.0f}. */
    public static float clampProgress(float progress) {
        if (!Float.isFinite(progress) || progress < 0.0f) {
            return 0.0f;
        }
        return Math.min(progress, 1.0f);
    }

    /**
     * Returns the largest byte count {@code <= min(utf8.length, maxBytes)} that does not split
     * a multi-byte UTF-8 sequence.
     */
    public static int utf8TruncateLen(byte[] utf8, int maxBytes) {
        if (utf8 == null || maxBytes <= 0) {
            return 0;
        }
        if (utf8.length <= maxBytes) {
            return utf8.length;
        }
        int cut = maxBytes;
        while (cut > 0 && (utf8[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return cut;
    }

    /** Encodes an 8-byte {@link #MHD1_OP_CLEAR} record into {@code dst} at {@code off}. */
    public static int encodeHudClear(byte[] dst, int off) {
        if (dst == null || off < 0 || dst.length - off < MHD1_HEADER_BYTES) {
            return 0;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_CLEAR);
        return MHD1_HEADER_BYTES;
    }

    /**
     * Encodes one {@link #MHD1_OP_MESSAGE} record into {@code dst} at {@code off}, clamping
     * {@code text} to {@link #CLIENT_MESSAGE_MAX_BYTES} on a UTF-8 boundary and zeroing sender
     * UUID fields when {@code kind != MSG_KIND_CHAT}. Returns bytes written, or {@code 0} on
     * invalid arguments or insufficient capacity.
     */
    public static int encodeMessage(
        byte[] dst,
        int off,
        long seq,
        int kind,
        long senderHi,
        long senderLo,
        String text
    ) {
        if (dst == null || off < 0 || seq == 0L || !isValidMsgKind(kind)) {
            return 0;
        }
        byte[] raw = (text == null || text.isEmpty()) ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        int textLen = utf8TruncateLen(raw, CLIENT_MESSAGE_MAX_BYTES);
        int total = MHD1_MSG_HEADER_BYTES + textLen;
        if (dst.length - off < total) {
            return 0;
        }
        long sh = (kind == MSG_KIND_CHAT) ? senderHi : 0L;
        long sl = (kind == MSG_KIND_CHAT) ? senderLo : 0L;
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_MESSAGE);
        putLe64(dst, off + 8, seq);
        putLe64(dst, off + 16, sh);
        putLe64(dst, off + 24, sl);
        putLe32(dst, off + 32, textLen);
        dst[off + 36] = (byte) kind;
        dst[off + 37] = 0;
        dst[off + 38] = 0;
        dst[off + 39] = 0;
        if (textLen > 0) {
            System.arraycopy(raw, 0, dst, off + MHD1_MSG_HEADER_BYTES, textLen);
        }
        return total;
    }

    /**
     * Encodes an {@link #MHD1_OP_BOSS_BARS} snapshot (up to {@link #BOSS_BAR_MAX_COUNT} entries)
     * into {@code dst} at {@code off}. Returns bytes written, or {@code 0} if {@code dst} is too small.
     */
    public static int encodeBossBars(byte[] dst, int off, List<BossBarEntry> bars) {
        if (dst == null || off < 0 || dst.length - off < MHD1_LIST_HEADER_BYTES) {
            return 0;
        }
        int count = bars == null ? 0 : Math.min(bars.size(), BOSS_BAR_MAX_COUNT);
        int pos = off + MHD1_LIST_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            BossBarEntry b = bars.get(i);
            String name = (b != null && b.name() != null) ? b.name() : "";
            byte[] raw = name.isEmpty() ? new byte[0] : name.getBytes(StandardCharsets.UTF_8);
            int nlen = utf8TruncateLen(raw, BOSS_BAR_MAX_NAME_BYTES);
            if (dst.length - pos < MHD1_ENTRY_HEADER_BYTES + nlen) {
                return 0;
            }
            float prog = b != null ? clampProgress(b.progress()) : 0.0f;
            int color = (b != null && isValidBossBarColor(b.color())) ? b.color() : 0;
            putLe32(dst, pos, Float.floatToRawIntBits(prog));
            dst[pos + 4] = (byte) color;
            dst[pos + 5] = 0;
            putLe16(dst, pos + 6, nlen);
            if (nlen > 0) {
                System.arraycopy(raw, 0, dst, pos + MHD1_ENTRY_HEADER_BYTES, nlen);
            }
            pos += MHD1_ENTRY_HEADER_BYTES + nlen;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_BOSS_BARS);
        putLe32(dst, off + 8, count);
        return pos - off;
    }

    /**
     * Encodes an {@link #MHD1_OP_SIDEBAR} snapshot (up to {@link #SIDEBAR_MAX_LINES} lines;
     * index {@code 0} is the title) into {@code dst} at {@code off}. Returns bytes written, or
     * {@code 0} if {@code dst} is too small.
     */
    public static int encodeSidebar(byte[] dst, int off, List<SidebarEntry> lines) {
        if (dst == null || off < 0 || dst.length - off < MHD1_LIST_HEADER_BYTES) {
            return 0;
        }
        int count = lines == null ? 0 : Math.min(lines.size(), SIDEBAR_MAX_LINES);
        int pos = off + MHD1_LIST_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            SidebarEntry line = lines.get(i);
            String text = (line != null && line.text() != null) ? line.text() : "";
            byte[] raw = text.isEmpty() ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
            int tlen = utf8TruncateLen(raw, SIDEBAR_MAX_LINE_BYTES);
            if (dst.length - pos < MHD1_ENTRY_HEADER_BYTES + tlen) {
                return 0;
            }
            int score = line != null ? line.score() : 0;
            putLe32(dst, pos, score);
            putLe16(dst, pos + 4, tlen);
            putLe16(dst, pos + 6, 0);
            if (tlen > 0) {
                System.arraycopy(raw, 0, dst, pos + MHD1_ENTRY_HEADER_BYTES, tlen);
            }
            pos += MHD1_ENTRY_HEADER_BYTES + tlen;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_SIDEBAR);
        putLe32(dst, off + 8, count);
        return pos - off;
    }

    /**
     * Encodes an {@link #MHD1_OP_PLAYER_TAB} snapshot (up to {@link #PLAYER_TAB_MAX_ENTRIES} entries)
     * into {@code dst} at {@code off}, clamping each entry's text to {@link #PLAYER_TAB_MAX_ENTRY_BYTES}
     * on a UTF-8 boundary. Returns bytes written, or {@code 0} if {@code dst} is too small.
     */
    public static int encodePlayerTab(byte[] dst, int off, List<PlayerTabEntry> entries) {
        if (dst == null || off < 0 || dst.length - off < MHD1_LIST_HEADER_BYTES) {
            return 0;
        }
        int count = entries == null ? 0 : Math.min(entries.size(), PLAYER_TAB_MAX_ENTRIES);
        int pos = off + MHD1_LIST_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            PlayerTabEntry e = entries.get(i);
            String text = (e != null && e.text() != null) ? e.text() : "";
            byte[] raw = text.isEmpty() ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
            int tlen = utf8TruncateLen(raw, PLAYER_TAB_MAX_ENTRY_BYTES);
            if (dst.length - pos < MHD1_PLAYER_TAB_ENTRY_HEADER_BYTES + tlen) {
                return 0;
            }
            putLe64(dst, pos, e != null ? e.uuidHi() : 0L);
            putLe64(dst, pos + 8, e != null ? e.uuidLo() : 0L);
            putLe32(dst, pos + 16, e != null ? e.ping() : 0);
            putLe32(dst, pos + 20, tlen);
            if (tlen > 0) {
                System.arraycopy(raw, 0, dst, pos + MHD1_PLAYER_TAB_ENTRY_HEADER_BYTES, tlen);
            }
            pos += MHD1_PLAYER_TAB_ENTRY_HEADER_BYTES + tlen;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_PLAYER_TAB);
        putLe32(dst, off + 8, count);
        return pos - off;
    }

    /**
     * Encodes an {@link #MHD1_OP_PLAYER_TAB_TEXT} record into {@code dst} at {@code off}, clamping
     * {@code header} and {@code footer} to {@link #PLAYER_TAB_MAX_TEXT_BYTES} each on a UTF-8 boundary.
     * Returns bytes written, or {@code 0} if {@code dst} is too small.
     */
    public static int encodePlayerTabText(byte[] dst, int off, String header, String footer) {
        if (dst == null || off < 0 || dst.length - off < MHD1_PLAYER_TAB_TEXT_HEADER_BYTES) {
            return 0;
        }
        byte[] head = (header == null || header.isEmpty()) ? new byte[0] : header.getBytes(StandardCharsets.UTF_8);
        byte[] foot = (footer == null || footer.isEmpty()) ? new byte[0] : footer.getBytes(StandardCharsets.UTF_8);
        int hlen = utf8TruncateLen(head, PLAYER_TAB_MAX_TEXT_BYTES);
        int flen = utf8TruncateLen(foot, PLAYER_TAB_MAX_TEXT_BYTES);
        int total = MHD1_PLAYER_TAB_TEXT_HEADER_BYTES + hlen + flen;
        if (dst.length - off < total) {
            return 0;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_PLAYER_TAB_TEXT);
        putLe32(dst, off + 8, hlen);
        putLe32(dst, off + 12, flen);
        if (hlen > 0) {
            System.arraycopy(head, 0, dst, off + MHD1_PLAYER_TAB_TEXT_HEADER_BYTES, hlen);
        }
        if (flen > 0) {
            System.arraycopy(foot, 0, dst, off + MHD1_PLAYER_TAB_TEXT_HEADER_BYTES + hlen, flen);
        }
        return total;
    }

    /**
     * Encodes a 56-byte {@link #MHD1_OP_TOOLTIP_TARGET} clear sentinel ({@code seq = 0},
     * {@code slot = -1}) into {@code dst} at {@code off}. Returns {@link #MHD1_TOOLTIP_TARGET_BYTES}
     * or {@code 0} when {@code dst} is too small.
     */
    public static int encodeTooltipTargetClear(byte[] dst, int off) {
        if (dst == null || off < 0 || dst.length - off < MHD1_TOOLTIP_TARGET_BYTES) {
            return 0;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_TOOLTIP_TARGET);
        putLe64(dst, off + 8, 0L);
        putLe64(dst, off + 16, 0L);
        putLe64(dst, off + 24, 0L);
        putLe32(dst, off + 32, 0);
        putLe32(dst, off + 36, 0);
        putLe32(dst, off + 40, 0);
        putLe32(dst, off + 44, 0);
        putLe32(dst, off + 48, -1);
        putLe32(dst, off + 52, 0);
        return MHD1_TOOLTIP_TARGET_BYTES;
    }

    /**
     * Encodes a 56-byte {@link #MHD1_OP_TOOLTIP_TARGET} snapshot into {@code dst} at {@code off}.
     * Returns {@link #MHD1_TOOLTIP_TARGET_BYTES}, or {@code 0} when {@code dst} is too small or any
     * field is invalid ({@code seq == 0}, {@code itemHash == 0}, {@code count <= 0}, {@code slot < -1},
     * or unknown {@code flags}).
     */
    public static int encodeTooltipTarget(
        byte[] dst,
        int off,
        long seq,
        long itemHash,
        long nsHash,
        int count,
        int damage,
        int maxDamage,
        int metaId,
        int slot,
        int flags
    ) {
        if (dst == null || off < 0 || dst.length - off < MHD1_TOOLTIP_TARGET_BYTES
            || seq == 0L || itemHash == 0L || count <= 0 || slot < -1
            || (flags & ~TOOLTIP_CTX_FLAG_MASK) != 0) {
            return 0;
        }
        int safeMaxDmg = Math.max(0, maxDamage);
        int safeDmg = safeMaxDmg > 0 ? Math.max(0, damage) : 0;
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_TOOLTIP_TARGET);
        putLe64(dst, off + 8, seq);
        putLe64(dst, off + 16, itemHash);
        putLe64(dst, off + 24, nsHash);
        putLe32(dst, off + 32, count);
        putLe32(dst, off + 36, safeDmg);
        putLe32(dst, off + 40, safeMaxDmg);
        putLe32(dst, off + 44, metaId);
        putLe32(dst, off + 48, slot);
        putLe32(dst, off + 52, flags);
        return MHD1_TOOLTIP_TARGET_BYTES;
    }

    /**
     * Strictly decodes one {@code MTL1} payload from {@code src[off..off+len)}.
     * Returns {@code null} when malformed, truncated, over bounds, containing trailing bytes,
     * invalid UTF-8, ISO control characters, an empty translation key, or unknown flags/colors.
     */
    public static TooltipLinesPacket decodeTooltipLines(byte[] src, int off, int len) {
        if (src == null || off < 0 || len < MTL1_HEADER_BYTES || len > MTL1_MAX_BYTES || off > src.length - len) {
            return null;
        }
        if (Xxh64.le32(src, off) != MTL1_MAGIC) {
            return null;
        }
        long countU = Integer.toUnsignedLong(Xxh64.le32(src, off + 4));
        long targetSeq = Xxh64.le64(src, off + 8);
        if (countU == 0L || countU > TOOLTIP_MAX_LINES || targetSeq == 0L) {
            return null;
        }
        int count = (int) countU;
        int end = off + len;
        int pos = off + MTL1_HEADER_BYTES;
        int totalText = 0;
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        TooltipLine[] lines = new TooltipLine[count];
        for (int i = 0; i < count; i++) {
            if (end - pos < MTL1_LINE_HEADER_BYTES) {
                return null;
            }
            int colorRgb = Xxh64.le32(src, pos);
            int flags = Xxh64.le32(src, pos + 4);
            long tlenU = Integer.toUnsignedLong(Xxh64.le32(src, pos + 8));
            pos += MTL1_LINE_HEADER_BYTES;
            if ((colorRgb & ~TOOLTIP_COLOR_MAX) != 0 || (flags & ~TOOLTIP_LINE_FLAG_MASK) != 0) {
                return null;
            }
            if (tlenU > TOOLTIP_MAX_LINE_BYTES || tlenU > end - pos) {
                return null;
            }
            int tlen = (int) tlenU;
            if (tlen == 0 && (flags & TOOLTIP_LINE_TRANSLATABLE) != 0) {
                return null;
            }
            if (tlen > TOOLTIP_MAX_TOTAL_BYTES - totalText) {
                return null;
            }
            String text;
            if (tlen == 0) {
                text = "";
            } else {
                decoder.reset();
                try {
                    text = decoder.decode(ByteBuffer.wrap(src, pos, tlen)).toString();
                } catch (CharacterCodingException e) {
                    return null;
                }
                if (hasIsoControl(text)) {
                    return null;
                }
            }
            lines[i] = new TooltipLine(text, colorRgb, flags);
            pos += tlen;
            totalText += tlen;
        }
        if (pos != end) {
            return null;
        }
        return new TooltipLinesPacket(targetSeq, List.of(lines));
    }

    /** Returns {@code true} when {@code s} contains any ISO control character ({@code U+0000..U+001F} or {@code U+007F..U+009F}). */
    public static boolean hasIsoControl(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (Character.isISOControl(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Encodes an {@link #MHD1_OP_SERVER_ADDRESS} record into {@code dst} at {@code off}.
     * Passing {@code null}, {@code ""}, or a string containing any ISO control character encodes a
     * 12-byte empty record that clears the mirrored server address. Longer addresses are clamped to
     * {@link #SERVER_ADDRESS_MAX_BYTES} on a UTF-8 boundary. Returns bytes written, or {@code 0} if
     * {@code dst} is too small.
     */
    public static int encodeServerAddress(byte[] dst, int off, String address) {
        if (dst == null || off < 0 || dst.length - off < MHD1_LIST_HEADER_BYTES) {
            return 0;
        }
        byte[] raw = null;
        int len = 0;
        if (address != null && !address.isEmpty() && !hasIsoControl(address)) {
            raw = address.getBytes(StandardCharsets.UTF_8);
            len = utf8TruncateLen(raw, SERVER_ADDRESS_MAX_BYTES);
        }
        if (dst.length - off < MHD1_LIST_HEADER_BYTES + len) {
            return 0;
        }
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_SERVER_ADDRESS);
        putLe32(dst, off + 8, len);
        if (len > 0) {
            System.arraycopy(raw, 0, dst, off + MHD1_LIST_HEADER_BYTES, len);
        }
        return MHD1_LIST_HEADER_BYTES + len;
    }

    /**
     * Encodes a 32-byte {@link #MHD1_OP_SCREEN_EDITOR} record into {@code dst} at {@code off}.
     * Layout: {@code magic:u32 @ 0, op:u32 @ 4, gen:u64 @ 8, x:i32 @ 16, y:i32 @ 20, z:i32 @ 24,
     * kind:u8 @ 28, flags:u8 @ 29, pad:u16 @ 30}. Returns {@code 32}, or {@code 0} on invalid
     * arguments or insufficient capacity.
     */
    public static int encodeScreenEditor(
        byte[] dst, int off, int kind, long gen, int x, int y, int z, boolean front
    ) {
        if (dst == null || off < 0 || dst.length - off < MHD1_SCREEN_EDITOR_BYTES) {
            return 0;
        }
        if (kind < SCREEN_EDITOR_NONE || kind > SCREEN_EDITOR_BOOK) {
            return 0;
        }
        if ((kind == SCREEN_EDITOR_NONE) != (gen == 0L)) {
            return 0;
        }
        boolean isSign = kind == SCREEN_EDITOR_SIGN;
        putLe32(dst, off, MHD1_MAGIC);
        putLe32(dst, off + 4, MHD1_OP_SCREEN_EDITOR);
        putLe64(dst, off + 8, gen);
        putLe32(dst, off + 16, isSign ? x : 0);
        putLe32(dst, off + 20, isSign ? y : 0);
        putLe32(dst, off + 24, isSign ? z : 0);
        dst[off + 28] = (byte) kind;
        dst[off + 29] = (byte) (isSign && front ? SCREEN_EDITOR_FLAG_FRONT : 0);
        dst[off + 30] = 0;
        dst[off + 31] = 0;
        return MHD1_SCREEN_EDITOR_BYTES;
    }

    /** Matches Minecraft {@code StringUtil.isAllowedChatCharacter(int)}. */
    public static boolean isAllowedChatChar(char c) {
        return c != '\u00a7' && c >= ' ' && c != 127;
    }

    /**
     * Returns {@code true} when {@code s} has at most {@code maxChars} UTF-16 code units, only
     * allowed chat characters (plus {@code '\n'} when {@code allowNewline} is {@code true}), and
     * at most {@code maxLines} explicit newline-separated lines.
     */
    public static boolean isAllowedScreenText(String s, int maxChars, boolean allowNewline, int maxLines) {
        if (s == null || s.length() > maxChars) {
            return false;
        }
        int lines = 1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') {
                if (!allowNewline || ++lines > maxLines) {
                    return false;
                }
            } else if (!isAllowedChatChar(c)) {
                return false;
            }
        }
        return true;
    }

    /** Returns {@code true} when {@code name} is valid for {@code MenuWrite.menu_rename}. */
    public static boolean isValidAnvilName(String name) {
        return isAllowedScreenText(name, ANVIL_NAME_MAX_CHARS, false, 1);
    }

    /** Returns {@code true} when {@code s} contains an unpaired UTF-16 surrogate code unit. */
    public static boolean hasUnpairedSurrogate(String s) {
        if (s == null) {
            return false;
        }
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= n || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} when {@code text} is valid for {@code InputWrite.chat_input_set}:
     * well-formed UTF-16 of at most {@link #CHAT_INPUT_MAX_CHARS} code units containing only
     * {@link #isAllowedChatChar(char)} characters (no line breaks, control chars, DEL, or section sign).
     */
    public static boolean isValidChatInput(String text) {
        return isAllowedScreenText(text, CHAT_INPUT_MAX_CHARS, false, 1) && !hasUnpairedSurrogate(text);
    }

    /**
     * Strictly decodes and validates a UTF-8 draft for {@code InputWrite.chat_input_set}.
     * Returns {@code null} on malformed UTF-8, length over {@link #CHAT_INPUT_MAX_CHARS} UTF-16
     * code units, or disallowed chat characters.
     */
    public static String decodeChatInputText(byte[] buf, int off, int len) {
        if (len < 0 || len > CHAT_INPUT_MAX_BYTES) {
            return null;
        }
        String text = decodeStrictUtf8(buf, off, len);
        return isValidChatInput(text) ? text : null;
    }

    /**
     * Converts a UTF-16 {@code EditBox} cursor index in well-formed {@code text} to a UTF-8 byte
     * offset, clamping to {@code [0, text.length()]} and stepping back to the start of a surrogate
     * pair if {@code utf16Cursor} lands between a high and low surrogate.
     */
    public static int utf16ToUtf8Cursor(String text, int utf16Cursor) {
        if (text == null || text.isEmpty() || utf16Cursor <= 0) {
            return 0;
        }
        int n = text.length();
        int pos = Math.min(utf16Cursor, n);
        if (pos < n && Character.isHighSurrogate(text.charAt(pos - 1)) && Character.isLowSurrogate(text.charAt(pos))) {
            pos--;
        }
        int bytes = 0;
        for (int i = 0; i < pos; i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < pos && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    /**
     * Converts an unsigned UTF-8 byte offset inside already-validated UTF-8 {@code utf8[off..off+len)}
     * to a UTF-16 {@code EditBox} cursor index, clamping to the nearest valid UTF-8 boundary at or
     * before {@code min(utf8CursorUnsigned, len)}.
     */
    public static int utf8ToUtf16Cursor(byte[] utf8, int off, int len, long utf8CursorUnsigned) {
        if (utf8 == null || len <= 0 || utf8CursorUnsigned <= 0L) {
            return 0;
        }
        int target = utf8CursorUnsigned >= (long) len ? len : (int) utf8CursorUnsigned;
        if (target < len) {
            while (target > 0 && (utf8[off + target] & 0xC0) == 0x80) {
                target--;
            }
        }
        int u16 = 0;
        int i = 0;
        while (i < target) {
            int b0 = utf8[off + i] & 0xFF;
            if (b0 < 0x80) {
                i += 1;
                u16 += 1;
            } else if ((b0 & 0xE0) == 0xC0) {
                i += 2;
                u16 += 1;
            } else if ((b0 & 0xF0) == 0xE0) {
                i += 3;
                u16 += 1;
            } else {
                i += 4;
                u16 += 2;
            }
        }
        return u16;
    }

    /**
     * Encodes a {@code SYNC_OP_CHAT_INPUT_GET} / {@code OP_INPUT_CHAT_INPUT} response
     * ({@code present:u8 @ 0, pad:[u8;3] @ 1, cursor:u32 @ 4, text_len:u32 @ 8, utf8 @ 12}).
     * Encodes a closed {@code 12}-byte record when {@code !present}, {@code text == null},
     * {@code text} exceeds {@link #CHAT_INPUT_MAX_CHARS} UTF-16 code units, or {@code text}
     * contains unpaired surrogates. Returns {@code -1} when {@code out} is too small.
     */
    public static int encodeChatInput(byte[] out, int outCap, boolean present, String text, int utf16Cursor) {
        int cap = out == null ? 0 : Math.min(outCap, out.length);
        if (cap < CHAT_INPUT_HDR_BYTES) {
            return -1;
        }
        if (!present || text == null || text.length() > CHAT_INPUT_MAX_CHARS || hasUnpairedSurrogate(text)) {
            putLe32(out, 0, 0);
            putLe32(out, 4, 0);
            putLe32(out, 8, 0);
            return CHAT_INPUT_HDR_BYTES;
        }
        byte[] raw = text.isEmpty() ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        if (raw.length > CHAT_INPUT_MAX_BYTES) {
            putLe32(out, 0, 0);
            putLe32(out, 4, 0);
            putLe32(out, 8, 0);
            return CHAT_INPUT_HDR_BYTES;
        }
        int total = CHAT_INPUT_HDR_BYTES + raw.length;
        if (cap < total) {
            return -1;
        }
        int utf8Cursor = utf16ToUtf8Cursor(text, utf16Cursor);
        out[0] = 1;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        putLe32(out, 4, utf8Cursor);
        putLe32(out, 8, raw.length);
        if (raw.length > 0) {
            System.arraycopy(raw, 0, out, CHAT_INPUT_HDR_BYTES, raw.length);
        }
        return total;
    }

    /**
     * Returns {@code true} when {@code title} is valid for {@code InputWrite.book_done}: either
     * empty (save without signing) or non-blank with at most {@link #BOOK_TITLE_MAX_CHARS} UTF-16
     * code units of allowed chat characters.
     */
    public static boolean isValidBookTitle(String title) {
        if (title == null) {
            return false;
        }
        if (title.isEmpty()) {
            return true;
        }
        if (!isAllowedScreenText(title, BOOK_TITLE_MAX_CHARS, false, 1)) {
            return false;
        }
        for (int i = 0; i < title.length(); i++) {
            if (!Character.isWhitespace(title.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** Strictly decodes {@code buf[off..off+len)} as UTF-8, returning {@code null} on malformed bytes. */
    public static String decodeStrictUtf8(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || off > buf.length - len) {
            return null;
        }
        if (len == 0) {
            return "";
        }
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return dec.decode(ByteBuffer.wrap(buf, off, len)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    /**
     * Strictly decodes and validates the UTF-8 name slice of an {@code MMA1_OP_RENAME} record.
     * Returns {@code null} when malformed UTF-8, too long, or containing disallowed characters.
     */
    public static String decodeAnvilRename(byte[] buf, int off, int len) {
        if (len < 0 || len > ANVIL_NAME_MAX_BYTES) {
            return null;
        }
        String name = decodeStrictUtf8(buf, off, len);
        return isValidAnvilName(name) ? name : null;
    }

    /**
     * Encodes one {@code CMD_OPEN_SCREEN} ({@code OPEN_SCREEN_FLAG_TEXT}) payload
     * ({@code 16 + text_len} bytes). Returns {@code null} if {@code screenGen == 0} or invalid.
     */
    public static byte[] encodeScreenTextAction(int op, int index, long screenGen, String text) {
        if (screenGen == 0L || index < 0 || index > 0xFFFF) {
            return null;
        }
        String s = text == null ? "" : text;
        byte[] raw = s.isEmpty() ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
        if (raw.length > BOOK_PAGE_MAX_BYTES) {
            return null;
        }
        byte[] out = new byte[SCREEN_TEXT_HDR_BYTES + raw.length];
        putLe16(out, 0, op);
        putLe16(out, 2, index);
        putLe32(out, 4, raw.length);
        putLe64(out, 8, screenGen);
        if (raw.length > 0) {
            System.arraycopy(raw, 0, out, SCREEN_TEXT_HDR_BYTES, raw.length);
        }
        return decodeScreenTextAction(out, 0, out.length) != null ? out : null;
    }

    /**
     * Strictly decodes and validates one {@code CMD_OPEN_SCREEN} ({@code OPEN_SCREEN_FLAG_TEXT})
     * payload ({@code op:u16 @ 0, index:u16 @ 2, text_len:u32 @ 4, screen_gen:u64 @ 8, utf8 @ 16}).
     * Returns {@code null} on malformed framing, invalid UTF-8, or out-of-range arguments.
     */
    public static ScreenTextAction decodeScreenTextAction(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < SCREEN_TEXT_HDR_BYTES || off > buf.length - len) {
            return null;
        }
        int op = (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
        int index = (buf[off + 2] & 0xFF) | ((buf[off + 3] & 0xFF) << 8);
        long textLenLong = Integer.toUnsignedLong(Xxh64.le32(buf, off + 4));
        long screenGen = Xxh64.le64(buf, off + 8);
        if (screenGen == 0L || textLenLong != (long) (len - SCREEN_TEXT_HDR_BYTES)) {
            return null;
        }
        int textLen = (int) textLenLong;
        int textOff = off + SCREEN_TEXT_HDR_BYTES;
        return switch (op) {
            case SCREEN_TEXT_OP_SIGN_SET_LINE -> {
                if (index >= SIGN_LINES || textLen > SIGN_EDIT_LINE_MAX_BYTES) {
                    yield null;
                }
                String text = decodeStrictUtf8(buf, textOff, textLen);
                yield isAllowedScreenText(text, SIGN_LINE_MAX_CHARS, false, 1)
                    ? new ScreenTextAction(op, index, screenGen, text)
                    : null;
            }
            case SCREEN_TEXT_OP_SIGN_DONE -> (index == 0 && textLen == 0)
                ? new ScreenTextAction(op, 0, screenGen, "")
                : null;
            case SCREEN_TEXT_OP_BOOK_SET_PAGE -> {
                if (index >= BOOK_MAX_PAGES || textLen > BOOK_PAGE_MAX_BYTES) {
                    yield null;
                }
                String text = decodeStrictUtf8(buf, textOff, textLen);
                yield isAllowedScreenText(text, BOOK_PAGE_MAX_CHARS, true, BOOK_PAGE_MAX_LINES)
                    ? new ScreenTextAction(op, index, screenGen, text)
                    : null;
            }
            case SCREEN_TEXT_OP_BOOK_DONE -> {
                if (index != 0 || textLen > BOOK_TITLE_MAX_BYTES) {
                    yield null;
                }
                String title = decodeStrictUtf8(buf, textOff, textLen);
                yield isValidBookTitle(title)
                    ? new ScreenTextAction(op, 0, screenGen, title)
                    : null;
            }
            default -> null;
        };
    }

    /** Encodes an 8-byte {@link #MBC1_OP_CLEAR} record into {@code dst} at {@code off}. */
    public static int encodeBlockChangeClear(byte[] dst, int off) {
        if (dst == null || off < 0 || dst.length - off < MBC1_HEADER_BYTES) {
            return 0;
        }
        putLe32(dst, off, MBC1_MAGIC);
        putLe32(dst, off + 4, MBC1_OP_CLEAR);
        return MBC1_HEADER_BYTES;
    }

    /** Encodes a 36-byte {@link #MBC1_OP_CHANGE} record into {@code dst} at {@code off}. */
    public static int encodeBlockChange(
        byte[] dst,
        int off,
        long seq,
        int dim,
        int x,
        int y,
        int z,
        int state
    ) {
        if (dst == null || off < 0 || seq == 0L || dst.length - off < MBC1_CHANGE_BYTES) {
            return 0;
        }
        putLe32(dst, off, MBC1_MAGIC);
        putLe32(dst, off + 4, MBC1_OP_CHANGE);
        putLe64(dst, off + 8, seq);
        putLe32(dst, off + 16, dim);
        putLe32(dst, off + 20, x);
        putLe32(dst, off + 24, y);
        putLe32(dst, off + 28, z);
        putLe32(dst, off + 32, state);
        return MBC1_CHANGE_BYTES;
    }

    private static void putLe16(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }
}
