package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Pure-data little-endian codecs for client keybind mirroring and mutation:
 * <ul>
 *   <li>{@code MKB1} v1: retained catalog snapshot ({@code Options.keyMappings} + {@code InputConstants.Key.NAME_MAP})</li>
 *   <li>{@code MKS1} v1: live down/pressed bitset record (JVM to native SPSC ring)</li>
 *   <li>{@code MKA1} v1: fixed 24-byte mutation action record (native to JVM SPSC ring)</li>
 * </ul>
 * Zero Minecraft imports and zero reflection.
 */
public final class KeybindCodec {
    public static final int MKB1_MAGIC = 0x31424B4D; // "MKB1" LE
    public static final int MKB1_VERSION = 1;
    public static final int MKB1_HEADER_BYTES = 32;
    public static final int MKB1_MAX_BYTES = 4 * 1024 * 1024;
    public static final int MKB1_MAX_KEYBINDS = 4096;
    public static final int MKB1_MAX_KNOWN_KEYS = 2048;

    public static final int KEYBIND_INFO_BYTES = 48;
    public static final int KEYBIND_TEXT_KINDS = 8;
    public static final int KEYBIND_SPANS_BYTES = KEYBIND_TEXT_KINDS * 8;
    public static final int KNOWN_KEY_INFO_BYTES = 16;
    public static final int KNOWN_KEY_TEXT_KINDS = 2;
    public static final int KNOWN_KEY_SPANS_BYTES = KNOWN_KEY_TEXT_KINDS * 8;
    public static final int MAX_TEXT_BYTES = 1024;

    public static final int MKS1_MAGIC = 0x31534B4D; // "MKS1" LE
    public static final int MKS1_VERSION = 1;
    public static final int MKS1_HEADER_BYTES = 24;
    public static final int MKS1_MAX_RECORD_BYTES = MKS1_HEADER_BYTES + 2 * ((MKB1_MAX_KEYBINDS + 7) / 8);

    public static final int MKA1_MAGIC = 0x31414B4D; // "MKA1" LE
    public static final int MKA1_VERSION = 1;
    public static final int MKA1_RECORD_BYTES = 24;
    public static final int MKA1_OP_SET = 1;
    public static final int MKA1_OP_RESET = 2;
    public static final int MKA1_OP_RESET_ALL = 3;
    public static final int MKA1_OP_SAVE = 4;

    public static final int KEY_TYPE_KEYBOARD = 0;
    public static final int KEY_TYPE_MOUSE = 1;
    public static final int MAX_KEYBOARD_CODE = 512;
    public static final int MIN_MOUSE_CODE = 1;
    public static final int MAX_MOUSE_CODE = 32;

    public static final int FLAG_DEFAULT = 1 << 0;
    public static final int FLAG_UNBOUND = 1 << 1;
    public static final int FLAG_MOD = 1 << 2;
    public static final int FLAG_TOGGLE = 1 << 3;
    public static final int FLAG_SUPPORTS_MODS = 1 << 4;
    public static final int FLAG_CONFLICT = 1 << 5;

    public static final int KNOWN_KEY_FLAG_UNKNOWN = 1 << 0;

    private KeybindCodec() {}

    /** One sorted {@code Options.keyMappings} entry to serialize into {@code MKB1} v1. */
    public record KeybindEntry(
        long idHash,
        long defIdHash,
        long categoryHash,
        int flags,
        int categoryOrder,
        int order,
        int keyCode,
        int defaultKeyCode,
        int modMask,
        int defaultModMask,
        int keyType,
        int defaultKeyType,
        int context,
        String nameKey,
        String displayName,
        String categoryKey,
        String categoryLabel,
        String keyName,
        String keyLabel,
        String defaultKeyName,
        String defaultKeyLabel
    ) {}

    /** One sorted {@code InputConstants.Key.NAME_MAP} entry to serialize into {@code MKB1} v1. */
    public record KnownKeyEntry(
        long nameHash,
        int code,
        int keyType,
        int flags,
        String name,
        String displayName
    ) {}

    /** Decoded {@code MKA1} v1 keybind mutation action. */
    public record Action(int op, long idHash, int keyType, int keyCode, int modMask) {}

    /** Returns {@code true} when {@code (keyType, keyCode, modMask)} is a valid rebind target. */
    public static boolean isValidTarget(int keyType, int keyCode, int modMask) {
        if ((modMask & ~McntDefs.KEYMOD_MASK) != 0) {
            return false;
        }
        if (keyType == KEY_TYPE_KEYBOARD) {
            return keyCode >= 0 && keyCode <= MAX_KEYBOARD_CODE;
        }
        if (keyType == KEY_TYPE_MOUSE) {
            return keyCode >= MIN_MOUSE_CODE && keyCode <= MAX_MOUSE_CODE;
        }
        return false;
    }

    /** Returns {@code true} when two {@code KEYCTX_*} contexts can be active simultaneously. */
    public static boolean contextsOverlap(int a, int b) {
        if (a == McntDefs.KEYCTX_INGAME && b == McntDefs.KEYCTX_GUI) {
            return false;
        }
        return !(a == McntDefs.KEYCTX_GUI && b == McntDefs.KEYCTX_INGAME);
    }

    /** Validates the 32-byte header and exact section layout of an {@code MKB1} v1 snapshot. */
    public static boolean hasValidMkb1Header(byte[] raw) {
        if (raw == null || raw.length < MKB1_HEADER_BYTES || raw.length > MKB1_MAX_BYTES) {
            return false;
        }
        if (getIntLe(raw, 0) != MKB1_MAGIC) {
            return false;
        }
        if (getShortU(raw, 4) != MKB1_VERSION || getShortU(raw, 6) != 0) {
            return false;
        }
        if (getLongLe(raw, 8) == 0L) {
            return false;
        }
        int kbCnt = getIntLe(raw, 16);
        int kkCnt = getIntLe(raw, 20);
        int poolOff = getIntLe(raw, 24);
        int poolLen = getIntLe(raw, 28);
        if (kbCnt < 0 || kbCnt > MKB1_MAX_KEYBINDS || kkCnt < 0 || kkCnt > MKB1_MAX_KNOWN_KEYS) {
            return false;
        }
        long expectedPoolOff = (long) MKB1_HEADER_BYTES
            + (long) kbCnt * (KEYBIND_INFO_BYTES + 8 + KEYBIND_SPANS_BYTES)
            + (long) kkCnt * (KNOWN_KEY_INFO_BYTES + KNOWN_KEY_SPANS_BYTES);
        return poolOff >= 0 && poolLen >= 0
            && (long) poolOff == expectedPoolOff
            && (long) poolOff + (long) poolLen == raw.length;
    }

    /**
     * Encodes an {@code MKB1} v1 catalog snapshot, or returns {@code null} if {@code revision == 0}
     * or the encoded size exceeds {@link #MKB1_MAX_BYTES}.
     */
    public static byte[] encodeMkb1(long revision, List<KeybindEntry> keybinds, List<KnownKeyEntry> knownKeys) {
        if (revision == 0L) {
            return null;
        }
        int kbCnt = keybinds == null ? 0 : Math.min(keybinds.size(), MKB1_MAX_KEYBINDS);
        int kkCnt = knownKeys == null ? 0 : Math.min(knownKeys.size(), MKB1_MAX_KNOWN_KEYS);
        int defOff = MKB1_HEADER_BYTES + kbCnt * KEYBIND_INFO_BYTES;
        int kbSpOff = defOff + kbCnt * 8;
        int kkOff = kbSpOff + kbCnt * KEYBIND_SPANS_BYTES;
        int kkSpOff = kkOff + kkCnt * KNOWN_KEY_INFO_BYTES;
        int poolOff = kkSpOff + kkCnt * KNOWN_KEY_SPANS_BYTES;
        if (poolOff > MKB1_MAX_BYTES) {
            return null;
        }
        ByteArrayOutputStream pool = new ByteArrayOutputStream(Math.max(256, kbCnt * 96 + kkCnt * 32));
        int[] kbSpans = new int[kbCnt * KEYBIND_TEXT_KINDS * 2];
        for (int i = 0; i < kbCnt; i++) {
            KeybindEntry e = keybinds.get(i);
            int base = i * KEYBIND_TEXT_KINDS * 2;
            appendStr(pool, e.nameKey(), kbSpans, base);
            appendStr(pool, e.displayName(), kbSpans, base + 2);
            appendStr(pool, e.categoryKey(), kbSpans, base + 4);
            appendStr(pool, e.categoryLabel(), kbSpans, base + 6);
            appendStr(pool, e.keyName(), kbSpans, base + 8);
            appendStr(pool, e.keyLabel(), kbSpans, base + 10);
            appendStr(pool, e.defaultKeyName(), kbSpans, base + 12);
            appendStr(pool, e.defaultKeyLabel(), kbSpans, base + 14);
        }
        int[] kkSpans = new int[kkCnt * KNOWN_KEY_TEXT_KINDS * 2];
        for (int i = 0; i < kkCnt; i++) {
            KnownKeyEntry e = knownKeys.get(i);
            int base = i * KNOWN_KEY_TEXT_KINDS * 2;
            appendStr(pool, e.name(), kkSpans, base);
            appendStr(pool, e.displayName(), kkSpans, base + 2);
        }
        byte[] poolBytes = pool.toByteArray();
        if ((long) poolOff + poolBytes.length > MKB1_MAX_BYTES) {
            return null;
        }
        byte[] out = new byte[poolOff + poolBytes.length];
        putIntLe(out, 0, MKB1_MAGIC);
        putShortLe(out, 4, MKB1_VERSION);
        putShortLe(out, 6, 0);
        putLongLe(out, 8, revision);
        putIntLe(out, 16, kbCnt);
        putIntLe(out, 20, kkCnt);
        putIntLe(out, 24, poolOff);
        putIntLe(out, 28, poolBytes.length);

        for (int i = 0; i < kbCnt; i++) {
            KeybindEntry e = keybinds.get(i);
            int at = MKB1_HEADER_BYTES + i * KEYBIND_INFO_BYTES;
            putLongLe(out, at, e.idHash());
            putLongLe(out, at + 8, e.categoryHash());
            putIntLe(out, at + 16, e.flags());
            putIntLe(out, at + 20, e.categoryOrder());
            putIntLe(out, at + 24, e.order());
            putIntLe(out, at + 28, e.keyCode());
            putIntLe(out, at + 32, e.defaultKeyCode());
            putShortLe(out, at + 36, e.modMask() & 0xFFFF);
            putShortLe(out, at + 38, e.defaultModMask() & 0xFFFF);
            out[at + 40] = (byte) (e.keyType() == KEY_TYPE_MOUSE ? KEY_TYPE_MOUSE : KEY_TYPE_KEYBOARD);
            out[at + 41] = (byte) (e.defaultKeyType() == KEY_TYPE_MOUSE ? KEY_TYPE_MOUSE : KEY_TYPE_KEYBOARD);
            out[at + 42] = (byte) (e.context() & 0xFF);
            out[at + 43] = 0;
            putIntLe(out, at + 44, 0);

            putLongLe(out, defOff + i * 8, e.defIdHash());
            int spAt = kbSpOff + i * KEYBIND_SPANS_BYTES;
            int base = i * KEYBIND_TEXT_KINDS * 2;
            for (int k = 0; k < KEYBIND_TEXT_KINDS; k++) {
                putIntLe(out, spAt + k * 8, kbSpans[base + k * 2]);
                putIntLe(out, spAt + k * 8 + 4, kbSpans[base + k * 2 + 1]);
            }
        }
        for (int i = 0; i < kkCnt; i++) {
            KnownKeyEntry e = knownKeys.get(i);
            int at = kkOff + i * KNOWN_KEY_INFO_BYTES;
            putLongLe(out, at, e.nameHash());
            putIntLe(out, at + 8, e.code());
            out[at + 12] = (byte) (e.keyType() == KEY_TYPE_MOUSE ? KEY_TYPE_MOUSE : KEY_TYPE_KEYBOARD);
            out[at + 13] = (byte) (e.flags() & 0xFF);
            putShortLe(out, at + 14, 0);

            int spAt = kkSpOff + i * KNOWN_KEY_SPANS_BYTES;
            int base = i * KNOWN_KEY_TEXT_KINDS * 2;
            for (int k = 0; k < KNOWN_KEY_TEXT_KINDS; k++) {
                putIntLe(out, spAt + k * 8, kkSpans[base + k * 2]);
                putIntLe(out, spAt + k * 8 + 4, kkSpans[base + k * 2 + 1]);
            }
        }
        System.arraycopy(poolBytes, 0, out, poolOff, poolBytes.length);
        return out;
    }

    /**
     * Encodes an {@code MKS1} v1 live state record into {@code dst}, returning the byte length
     * written or {@code 0} on invalid arguments or insufficient buffer capacity.
     */
    public static int encodeMks1(long revision, int count, byte[] downBits, byte[] pressedBits, byte[] dst) {
        if (revision == 0L || count < 0 || count > MKB1_MAX_KEYBINDS || downBits == null || pressedBits == null || dst == null) {
            return 0;
        }
        int bitBytes = (count + 7) / 8;
        int total = MKS1_HEADER_BYTES + bitBytes * 2;
        if (downBits.length < bitBytes || pressedBits.length < bitBytes || dst.length < total) {
            return 0;
        }
        putIntLe(dst, 0, MKS1_MAGIC);
        putShortLe(dst, 4, MKS1_VERSION);
        putShortLe(dst, 6, 0);
        putLongLe(dst, 8, revision);
        putIntLe(dst, 16, count);
        putIntLe(dst, 20, 0);
        System.arraycopy(downBits, 0, dst, MKS1_HEADER_BYTES, bitBytes);
        System.arraycopy(pressedBits, 0, dst, MKS1_HEADER_BYTES + bitBytes, bitBytes);
        return total;
    }

    /** Validates an {@code MKS1} v1 record slice. */
    public static boolean hasValidMks1(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < MKS1_HEADER_BYTES || len > MKS1_MAX_RECORD_BYTES || off > buf.length - len) {
            return false;
        }
        if (getIntLe(buf, off) != MKS1_MAGIC || getShortU(buf, off + 4) != MKS1_VERSION || getShortU(buf, off + 6) != 0) {
            return false;
        }
        if (getLongLe(buf, off + 8) == 0L) {
            return false;
        }
        int count = getIntLe(buf, off + 16);
        if (count < 0 || count > MKB1_MAX_KEYBINDS) {
            return false;
        }
        int bitBytes = (count + 7) / 8;
        return len == MKS1_HEADER_BYTES + bitBytes * 2;
    }

    /** Decodes and validates a 24-byte {@code MKA1} v1 action record, or returns {@code null}. */
    public static Action decodeMka1(byte[] buf, int len) {
        if (buf == null || len != MKA1_RECORD_BYTES || buf.length < MKA1_RECORD_BYTES) {
            return null;
        }
        if (getIntLe(buf, 0) != MKA1_MAGIC || getShortU(buf, 4) != MKA1_VERSION) {
            return null;
        }
        int op = buf[6] & 0xFF;
        int keyType = buf[7] & 0xFF;
        long idHash = getLongLe(buf, 8);
        int keyCode = getIntLe(buf, 16);
        int modMask = getShortU(buf, 20);
        if (op == MKA1_OP_SET) {
            if (idHash == 0L || !isValidTarget(keyType, keyCode, modMask)) {
                return null;
            }
        } else if (op == MKA1_OP_RESET) {
            if (idHash == 0L) {
                return null;
            }
        } else if (op != MKA1_OP_RESET_ALL && op != MKA1_OP_SAVE) {
            return null;
        }
        return new Action(op, idHash, keyType, keyCode, modMask);
    }

    /** Encodes a 24-byte {@code MKA1} v1 action record (primarily for host-core unit tests). */
    public static byte[] encodeMka1(int op, long idHash, int keyType, int keyCode, int modMask) {
        byte[] out = new byte[MKA1_RECORD_BYTES];
        putIntLe(out, 0, MKA1_MAGIC);
        putShortLe(out, 4, MKA1_VERSION);
        out[6] = (byte) op;
        out[7] = (byte) keyType;
        putLongLe(out, 8, idHash);
        putIntLe(out, 16, keyCode);
        putShortLe(out, 20, modMask);
        putShortLe(out, 22, 0);
        return out;
    }

    private static void appendStr(ByteArrayOutputStream pool, String s, int[] spans, int idx) {
        if (s == null || s.isEmpty()) {
            spans[idx] = pool.size();
            spans[idx + 1] = 0;
            return;
        }
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        int len = raw.length;
        if (len > MAX_TEXT_BYTES) {
            len = MAX_TEXT_BYTES;
            while (len > 0 && (raw[len] & 0xC0) == 0x80) {
                len--;
            }
        }
        spans[idx] = pool.size();
        spans[idx + 1] = len;
        pool.write(raw, 0, len);
    }

    private static void putShortLe(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    private static void putIntLe(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private static void putLongLe(byte[] b, int off, long v) {
        putIntLe(b, off, (int) v);
        putIntLe(b, off + 4, (int) (v >>> 32));
    }

    private static int getShortU(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int getIntLe(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    private static long getLongLe(byte[] b, int off) {
        return (getIntLe(b, off) & 0xFFFF_FFFFL) | ((getIntLe(b, off + 4) & 0xFFFF_FFFFL) << 32);
    }
}
