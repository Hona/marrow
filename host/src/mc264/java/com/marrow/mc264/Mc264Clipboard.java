package com.marrow.mc264;

import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;

/**
 * Client-only chunked clipboard bridge for {@code Ui.get_clipboard} ({@code 211}) and
 * {@code Ui.set_clipboard_large} ({@code 212}), supporting up to 2 MiB UTF-8 payloads.
 *
 * <p>Reads are strictly gated on the render thread while a mod-owned {@code MarrowScreen}
 * is active, and reuse a snapshot across sequential {@code offset > 0} chunks (refreshed
 * whenever {@code offset == 0} or after a write) so multi-chunk reads stay consistent.
 */
final class Mc264Clipboard {
    private static final int SYNC_CHUNK_MAX = 262_144;
    private static final long ERR_DENIED = -1L;
    private static final long ERR_TOO_LARGE = -2L;

    private static byte[] readSnap;
    private static byte[] writeBuf;
    private static int writeOff;
    private static int writeTotal;

    private Mc264Clipboard() {}

    static void reset() {
        readSnap = null;
        clearWrite();
    }

    private static void clearWrite() {
        writeBuf = null;
        writeOff = 0;
        writeTotal = 0;
    }

    static int handleSyncCall(Mc264Adapter ad, Minecraft mc, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case DebugScreenCodec.SYNC_OP_CLIPBOARD_GET -> handleGet(ad, mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_CLIPBOARD_SET -> handleSet(mc, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int replyI64(byte[] out, long v) {
        HostCallCodec.putLe64(out, 0, v);
        return 8;
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) return -1;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Strictly decodes UTF-8 bytes without replacement, returning {@code null} on malformed input. */
    static String decodeStrictUtf8(byte[] bytes, int off, int len) {
        if (bytes == null || off < 0 || len < 0 || len > bytes.length - off) return null;
        if (len == 0) return "";
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return dec.decode(ByteBuffer.wrap(bytes, off, len)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static int handleGet(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8 || out == null || outCap < 8) return -1;
        if (ad == null || mc == null || !mc.isSameThread() || mc.keyboardHandler == null || !ad.isMarrowScreenOpen()) {
            return replyI64(out, ERR_DENIED);
        }
        int offset = HostCallCodec.getLe32(in, 0);
        int want = HostCallCodec.getLe32(in, 4);
        if (offset < 0 || want < 0) return replyI64(out, ERR_DENIED);
        byte[] snap = readSnap;
        if (offset == 0 || snap == null) {
            String text = mc.keyboardHandler.getClipboard();
            if (text == null || text.isEmpty()) {
                snap = new byte[0];
            } else if (text.length() > DebugScreenCodec.CLIPBOARD_LARGE_MAX_BYTES) {
                readSnap = null;
                return replyI64(out, ERR_TOO_LARGE);
            } else {
                snap = text.getBytes(StandardCharsets.UTF_8);
                if (snap.length > DebugScreenCodec.CLIPBOARD_LARGE_MAX_BYTES) {
                    readSnap = null;
                    return replyI64(out, ERR_TOO_LARGE);
                }
            }
            readSnap = snap;
        }
        int total = snap.length;
        int avail = offset < total ? total - offset : 0;
        int maxCopy = Math.min(Math.min(want, SYNC_CHUNK_MAX), outCap - 8);
        int n = Math.min(avail, maxCopy);
        HostCallCodec.putLe64(out, 0, total);
        if (n > 0) {
            System.arraycopy(snap, offset, out, 8, n);
        }
        return 8 + n;
    }

    private static int handleSet(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8) return -1;
        if (mc == null || !mc.isSameThread() || mc.keyboardHandler == null) {
            return replyBool(out, outCap, false);
        }
        int offset = HostCallCodec.getLe32(in, 0);
        int total = HostCallCodec.getLe32(in, 4);
        int chunk = inLen - 8;
        if (total == 0 && offset == 0 && chunk == 0) {
            clearWrite();
            readSnap = null;
            mc.keyboardHandler.setClipboard("");
            return replyBool(out, outCap, true);
        }
        if (total <= 0 || total > DebugScreenCodec.CLIPBOARD_LARGE_MAX_BYTES
            || offset < 0 || chunk <= 0 || chunk > SYNC_CHUNK_MAX || offset > total - chunk) {
            clearWrite();
            return replyBool(out, outCap, false);
        }
        String decoded;
        if (offset == 0 && chunk == total) {
            clearWrite();
            decoded = decodeStrictUtf8(in, 8, chunk);
        } else {
            if (offset == 0) {
                writeBuf = new byte[total];
                writeOff = 0;
                writeTotal = total;
            } else if (writeBuf == null || offset != writeOff || total != writeTotal) {
                clearWrite();
                return replyBool(out, outCap, false);
            }
            System.arraycopy(in, 8, writeBuf, offset, chunk);
            writeOff = offset + chunk;
            if (writeOff < total) {
                return replyBool(out, outCap, true);
            }
            byte[] full = writeBuf;
            clearWrite();
            decoded = decodeStrictUtf8(full, 0, full.length);
        }
        if (decoded == null) {
            return replyBool(out, outCap, false);
        }
        readSnap = null;
        mc.keyboardHandler.setClipboard(decoded);
        return replyBool(out, outCap, true);
    }
}