package com.marrow.hostcore;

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
    /** {@code MHD1} opcode: clear messages, boss bars, and sidebar ({@code 8 B}). */
    public static final int MHD1_OP_CLEAR = 0;
    /** {@code MHD1} opcode: append one displayed client message ({@code 40 + text_len B}). */
    public static final int MHD1_OP_MESSAGE = 1;
    /** {@code MHD1} opcode: replace active boss bar snapshot ({@code 12 + sum(8 + name_len) B}). */
    public static final int MHD1_OP_BOSS_BARS = 2;
    /** {@code MHD1} opcode: replace active sidebar snapshot ({@code 12 + sum(8 + text_len) B}). */
    public static final int MHD1_OP_SIDEBAR = 3;
    /** {@code MHD1} opcode: replace connected remote server address ({@code 12 + addr_len B}). */
    public static final int MHD1_OP_SERVER_ADDRESS = 4;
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
    /** Maximum byte size of any {@code MHD1} record ({@code 16652 B}). */
    public static final int MHD1_MAX_RECORD_BYTES = MHD1_BOSS_BARS_MAX_BYTES;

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
