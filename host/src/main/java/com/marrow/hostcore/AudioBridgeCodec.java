package com.marrow.hostcore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Pure {@code java.base} wire codec and headless guard helpers for the off-heap
 * {@code MAU1} (native-to-host) and {@code MAM1} (host-to-native) audio/microphone
 * {@link DualSpscRing} sideband channels.
 *
 * <p>Format is fixed at 48 kHz mono signed 16-bit little-endian PCM.
 */
public final class AudioBridgeCodec {
    /** Fixed PCM sample rate in Hz for {@code marrow.Audio} and {@code marrow.Mic}. */
    public static final int SAMPLE_RATE = 48_000;
    /** Maximum simultaneously open playback streams across all mods. */
    public static final int MAX_STREAMS = 32;
    /** Maximum unplayed samples buffered per playback stream (2 seconds at 48 kHz). */
    public static final int MAX_QUEUED_SAMPLES = 96_000;
    /** Upper clamp bound for stream linear gain. */
    public static final float MAX_GAIN = 4.0f;
    /** Upper clamp bound for stream width in degrees. */
    public static final float MAX_SPREAD = 180.0f;

    /** {@code Audio.stream_category}: vanilla Voice/Speech slider (default). */
    public static final int AUDIO_CAT_VOICE = 0;
    /** {@code Audio.stream_category}: vanilla Music slider. */
    public static final int AUDIO_CAT_MUSIC = 1;
    /** {@code Audio.stream_category}: vanilla Jukebox/Note Blocks slider. */
    public static final int AUDIO_CAT_RECORDS = 2;
    /** {@code Audio.stream_category}: vanilla Weather slider. */
    public static final int AUDIO_CAT_WEATHER = 3;
    /** {@code Audio.stream_category}: vanilla Blocks slider. */
    public static final int AUDIO_CAT_BLOCKS = 4;
    /** {@code Audio.stream_category}: vanilla Hostile Creatures slider. */
    public static final int AUDIO_CAT_HOSTILE = 5;
    /** {@code Audio.stream_category}: vanilla Friendly Creatures slider. */
    public static final int AUDIO_CAT_NEUTRAL = 6;
    /** {@code Audio.stream_category}: vanilla Players slider. */
    public static final int AUDIO_CAT_PLAYERS = 7;
    /** {@code Audio.stream_category}: vanilla Ambient/Environment slider. */
    public static final int AUDIO_CAT_AMBIENT = 8;
    /** {@code Audio.stream_category}: vanilla UI slider. */
    public static final int AUDIO_CAT_UI = 9;
    /** Total number of {@code AUDIO_CAT_*} values ({@code 0..=9}). */
    public static final int AUDIO_CAT_COUNT = 10;
    /** Maximum PCM16 samples carried in a single {@code MAU1} or {@code MAM1} record. */
    public static final int MAX_PCM_SAMPLES = 4_096;
    /** Maximum enumerated capture device names in one {@code MAM1_OP_MIC_DEVICES} record. */
    public static final int MAX_DEVICES = 32;
    /** Maximum UTF-8 byte length of a single capture device name. */
    public static final int MAX_DEVICE_NAME_BYTES = 256;
    /** Maximum byte size accepted when loading a headless {@code -Dmarrow.mic.wav} fixture (32 MiB). */
    public static final long MAX_WAV_FILE_BYTES = 32L * 1024L * 1024L;

    /** System property feeding a 48 kHz mono PCM16 WAV file to {@code marrow.Mic} in headless runs. */
    public static final String PROP_MIC_WAV = "marrow.mic.wav";

    /** {@code Mic.mic_state}: closed. */
    public static final int MIC_CLOSED = 0;
    /** {@code Mic.mic_state}: opening. */
    public static final int MIC_OPENING = 1;
    /** {@code Mic.mic_state}: live. */
    public static final int MIC_LIVE = 2;
    /** {@code Mic.mic_state}: failed (including headless without a valid WAV fixture). */
    public static final int MIC_FAILED = 3;

    /** Little-endian magic {@code "MAU1"} ({@code 0x3155414D}) for native-to-host commands. */
    public static final int MAU1_MAGIC = 0x3155_414D;
    /** {@code MAU1} opcode: open playback stream ({@code 12 B}). */
    public static final int MAU1_OP_STREAM_OPEN = 1;
    /** {@code MAU1} opcode: write PCM16 samples ({@code 16 + count * 2 B}). */
    public static final int MAU1_OP_STREAM_WRITE = 2;
    /** {@code MAU1} opcode: place playback stream ({@code 44 B}). */
    public static final int MAU1_OP_STREAM_PLACE = 3;
    /** {@code MAU1} opcode: close playback stream ({@code 12 B}). */
    public static final int MAU1_OP_STREAM_CLOSE = 4;
    /** {@code MAU1} opcode: open microphone capture ({@code 12 + name_len B}). */
    public static final int MAU1_OP_MIC_OPEN = 5;
    /** {@code MAU1} opcode: close microphone capture ({@code 8 B}). */
    public static final int MAU1_OP_MIC_CLOSE = 6;
    /** {@code MAU1} opcode: close all streams and microphone capture ({@code 8 B}). */
    public static final int MAU1_OP_CLOSE_ALL = 7;
    /** {@code MAU1} opcode: set playback stream width in degrees ({@code 16 B}). */
    public static final int MAU1_OP_STREAM_SPREAD = 8;
    /** {@code MAU1} opcode: set playback stream vanilla volume category ({@code 16 B}). */
    public static final int MAU1_OP_STREAM_CATEGORY = 9;
    /** Maximum byte size of one {@code MAU1} command record ({@code 16 + 4096 * 2}). */
    public static final int MAU1_MAX_RECORD_BYTES = 16 + MAX_PCM_SAMPLES * 2;

    /** Little-endian magic {@code "MAM1"} ({@code 0x314D414D}) for host-to-native mirror records. */
    public static final int MAM1_MAGIC = 0x314D_414D;
    /** {@code MAM1} opcode: monotonic played sample count ({@code 20 B}). */
    public static final int MAM1_OP_STREAM_PROGRESS = 1;
    /** {@code MAM1} opcode: microphone state ({@code 12 B}). */
    public static final int MAM1_OP_MIC_STATE = 2;
    /** {@code MAM1} opcode: captured PCM16 samples ({@code 12 + count * 2 B}). */
    public static final int MAM1_OP_MIC_PCM = 3;
    /** {@code MAM1} opcode: enumerated capture device names ({@code 12 + sum(2 + len) B}). */
    public static final int MAM1_OP_MIC_DEVICES = 4;
    /** {@code MAM1} opcode: host closed all streams and microphone capture ({@code 8 B}). */
    public static final int MAM1_OP_RESET_ALL = 5;
    /** Maximum byte size of one {@code MAM1} mirror record ({@code 12 + 32 * 258}). */
    public static final int MAM1_MAX_RECORD_BYTES = 12 + MAX_DEVICES * (2 + MAX_DEVICE_NAME_BYTES);

    /** Decoded {@code MAU1} command header and payload. */
    public record Command(
        int op,
        int streamId,
        double x,
        double y,
        double z,
        float gain,
        boolean relative,
        float spread,
        int category,
        short[] pcm,
        String device
    ) {
        private Command(int op, int streamId, short[] pcm, String device) {
            this(op, streamId, 0.0, 0.0, 0.0, 1.0f, true, 0.0f, AUDIO_CAT_VOICE, pcm, device);
        }
    }

    private AudioBridgeCodec() {}

    /**
     * Returns {@code true} only when a real OpenAL capture or playback device is permitted.
     * Headless runs and dedicated servers must never touch real audio hardware.
     */
    public static boolean canUseRealAudioDevice(boolean headless, boolean dedicatedServer) {
        return !headless && !dedicatedServer;
    }

    /** Clamps a finite stream gain to {@code [0.0, MAX_GAIN]}; returns {@code 0.0f} if non-finite. */
    public static float clampGain(float gain) {
        if (!Float.isFinite(gain) || gain <= 0.0f) {
            return 0.0f;
        }
        return Math.min(gain, MAX_GAIN);
    }

    /**
     * Computes the effective OpenAL {@code AL_GAIN} from a stream's gain and vanilla's combined
     * {@code MASTER * category} slider value ({@code Options.getFinalSoundSourceVolume(source)}).
     */
    public static float effectiveGain(float streamGain, float vanillaCategoryFinalVolume) {
        float vol = Float.isFinite(vanillaCategoryFinalVolume)
            ? Math.max(0.0f, Math.min(1.0f, vanillaCategoryFinalVolume))
            : 0.0f;
        return clampGain(streamGain) * vol;
    }

    /** Returns {@code true} when {@code category} is a valid {@code AUDIO_CAT_*} value ({@code 0..=9}). */
    public static boolean isValidCategory(int category) {
        return category >= 0 && category < AUDIO_CAT_COUNT;
    }

    /** Clamps a finite stream spread to {@code [0.0, MAX_SPREAD]}; returns {@code 0.0f} if non-finite. */
    public static float clampSpread(float spread) {
        if (!Float.isFinite(spread) || spread <= 0.0f) {
            return 0.0f;
        }
        return Math.min(spread, MAX_SPREAD);
    }

    /**
     * Computes the {@code AL_SOURCE_RADIUS} that makes a source {@code distance} away span
     * {@code spread} degrees. OpenAL Soft spreads a source over {@code 2 * asin(radius / distance)}.
     * Always returns a finite, non-negative {@code float}.
     */
    public static float spreadRadius(float spread, double distance) {
        float clamped = clampSpread(spread);
        if (clamped <= 0.0f || !Double.isFinite(distance) || distance <= 0.0) {
            return 0.0f;
        }
        double radius = distance * Math.sin(Math.toRadians(clamped * 0.5));
        if (!Double.isFinite(radius) || radius <= 0.0) {
            return 0.0f;
        }
        return radius >= Float.MAX_VALUE ? Float.MAX_VALUE : (float) radius;
    }

    /** Encodes a {@code MAM1_OP_STREAM_PROGRESS} record ({@code 20 B}) into {@code dst}. */
    public static int encodeStreamProgress(byte[] dst, int streamId, long playedTotal) {
        if (dst == null || dst.length < 20) {
            return 0;
        }
        putLe32(dst, 0, MAM1_MAGIC);
        putLe32(dst, 4, MAM1_OP_STREAM_PROGRESS);
        putLe32(dst, 8, streamId);
        putLe64(dst, 12, Math.max(0L, playedTotal));
        return 20;
    }

    /** Encodes a {@code MAM1_OP_MIC_STATE} record ({@code 12 B}) into {@code dst}. */
    public static int encodeMicState(byte[] dst, int state) {
        if (dst == null || dst.length < 12 || state < MIC_CLOSED || state > MIC_FAILED) {
            return 0;
        }
        putLe32(dst, 0, MAM1_MAGIC);
        putLe32(dst, 4, MAM1_OP_MIC_STATE);
        putLe32(dst, 8, state);
        return 12;
    }

    /** Encodes a {@code MAM1_OP_MIC_PCM} record ({@code 12 + count * 2 B}) into {@code dst}. */
    public static int encodeMicPcm(byte[] dst, short[] pcm, int off, int count) {
        if (dst == null || pcm == null || off < 0 || count <= 0 || count > MAX_PCM_SAMPLES
            || off + count > pcm.length) {
            return 0;
        }
        int total = 12 + count * 2;
        if (dst.length < total) {
            return 0;
        }
        putLe32(dst, 0, MAM1_MAGIC);
        putLe32(dst, 4, MAM1_OP_MIC_PCM);
        putLe32(dst, 8, count);
        int p = 12;
        for (int i = 0; i < count; i++) {
            short s = pcm[off + i];
            dst[p] = (byte) (s & 0xFF);
            dst[p + 1] = (byte) ((s >>> 8) & 0xFF);
            p += 2;
        }
        return total;
    }

    /** Encodes a {@code MAM1_OP_MIC_DEVICES} record into {@code dst}. */
    public static int encodeMicDevices(byte[] dst, List<String> devices) {
        if (dst == null || dst.length < 12) {
            return 0;
        }
        int count = devices == null ? 0 : Math.min(devices.size(), MAX_DEVICES);
        int p = 12;
        int written = 0;
        for (int i = 0; i < count; i++) {
            String name = devices.get(i);
            if (name == null || name.isEmpty()) {
                continue;
            }
            byte[] utf8 = name.getBytes(StandardCharsets.UTF_8);
            int nlen = truncateUtf8(utf8, MAX_DEVICE_NAME_BYTES);
            if (p + 2 + nlen > dst.length) {
                break;
            }
            dst[p] = (byte) (nlen & 0xFF);
            dst[p + 1] = (byte) ((nlen >>> 8) & 0xFF);
            System.arraycopy(utf8, 0, dst, p + 2, nlen);
            p += 2 + nlen;
            written++;
        }
        putLe32(dst, 0, MAM1_MAGIC);
        putLe32(dst, 4, MAM1_OP_MIC_DEVICES);
        putLe32(dst, 8, written);
        return p;
    }

    /** Encodes a {@code MAM1_OP_RESET_ALL} record ({@code 8 B}) into {@code dst}. */
    public static int encodeResetAll(byte[] dst) {
        if (dst == null || dst.length < 8) {
            return 0;
        }
        putLe32(dst, 0, MAM1_MAGIC);
        putLe32(dst, 4, MAM1_OP_RESET_ALL);
        return 8;
    }

    /**
     * Decodes and validates one {@code MAU1} command record from {@code src[0..len)}.
     * Returns {@code null} when malformed, truncated, or containing non-finite placement values.
     */
    public static Command decodeCommand(byte[] src, int len) {
        if (src == null || len < 8 || len > src.length || len > MAU1_MAX_RECORD_BYTES) {
            return null;
        }
        if (getLe32(src, 0) != MAU1_MAGIC) {
            return null;
        }
        int op = getLe32(src, 4);
        return switch (op) {
            case MAU1_OP_STREAM_OPEN, MAU1_OP_STREAM_CLOSE -> {
                if (len != 12) {
                    yield null;
                }
                int sid = getLe32(src, 8);
                yield sid == 0 ? null : new Command(op, sid, null, "");
            }
            case MAU1_OP_STREAM_SPREAD -> {
                if (len != 16) {
                    yield null;
                }
                int sid = getLe32(src, 8);
                float spread = Float.intBitsToFloat(getLe32(src, 12));
                if (sid == 0 || !Float.isFinite(spread)) {
                    yield null;
                }
                yield new Command(op, sid, 0.0, 0.0, 0.0, 1.0f, true,
                    clampSpread(spread), AUDIO_CAT_VOICE, null, "");
            }
            case MAU1_OP_STREAM_CATEGORY -> {
                if (len != 16) {
                    yield null;
                }
                int sid = getLe32(src, 8);
                int cat = getLe32(src, 12);
                if (sid == 0 || !isValidCategory(cat)) {
                    yield null;
                }
                yield new Command(op, sid, 0.0, 0.0, 0.0, 1.0f, true,
                    0.0f, cat, null, "");
            }
            case MAU1_OP_STREAM_WRITE -> {
                if (len < 16) {
                    yield null;
                }
                int sid = getLe32(src, 8);
                int count = getLe32(src, 12);
                if (sid == 0 || count < 0 || count > MAX_PCM_SAMPLES || 16 + count * 2 != len) {
                    yield null;
                }
                short[] pcm = new short[count];
                int p = 16;
                for (int i = 0; i < count; i++) {
                    pcm[i] = (short) ((src[p] & 0xFF) | ((src[p + 1] & 0xFF) << 8));
                    p += 2;
                }
                yield new Command(op, sid, pcm, "");
            }
            case MAU1_OP_STREAM_PLACE -> {
                if (len != 44) {
                    yield null;
                }
                int sid = getLe32(src, 8);
                double x = Double.longBitsToDouble(getLe64(src, 12));
                double y = Double.longBitsToDouble(getLe64(src, 20));
                double z = Double.longBitsToDouble(getLe64(src, 28));
                float gain = Float.intBitsToFloat(getLe32(src, 36));
                int rel = getLe32(src, 40);
                if (sid == 0 || (rel != 0 && rel != 1)
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(gain)) {
                    yield null;
                }
                yield new Command(op, sid, x, y, z, clampGain(gain), rel == 1, 0.0f, AUDIO_CAT_VOICE, null, "");
            }
            case MAU1_OP_MIC_OPEN -> {
                if (len < 12) {
                    yield null;
                }
                int nlen = getLe32(src, 8);
                if (nlen < 0 || nlen > MAX_DEVICE_NAME_BYTES || 12 + nlen != len) {
                    yield null;
                }
                String dev = nlen == 0 ? "" : new String(src, 12, nlen, StandardCharsets.UTF_8);
                yield new Command(op, 0, null, dev);
            }
            case MAU1_OP_MIC_CLOSE, MAU1_OP_CLOSE_ALL ->
                len == 8 ? new Command(op, 0, null, "") : null;
            default -> null;
        };
    }

    /**
     * Loads an uncompressed RIFF/WAVE 48 kHz mono signed 16-bit PCM file for headless
     * {@code -Dmarrow.mic.wav} testing. Throws {@link IOException} on invalid format or size.
     */
    public static short[] readWavMono16At48k(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            throw new IOException("WAV fixture not found");
        }
        long size = Files.size(path);
        if (size < 44L || size > MAX_WAV_FILE_BYTES) {
            throw new IOException("WAV fixture size out of range: " + size);
        }
        byte[] raw = Files.readAllBytes(path);
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != 0x4646_4952 || bb.getInt(8) != 0x4556_4157) {
            throw new IOException("Not a RIFF/WAVE file");
        }
        boolean sawFmt = false;
        int dataOff = -1;
        int dataLen = 0;
        int pos = 12;
        while (pos + 8 <= raw.length) {
            int chunkId = bb.getInt(pos);
            int chunkSize = bb.getInt(pos + 4);
            if (chunkSize < 0 || pos + 8L + chunkSize > raw.length) {
                throw new IOException("Truncated WAV chunk");
            }
            int body = pos + 8;
            if (chunkId == 0x2074_6D66) { // "fmt "
                if (chunkSize < 16) {
                    throw new IOException("Short WAV fmt chunk");
                }
                int audioFmt = bb.getShort(body) & 0xFFFF;
                int channels = bb.getShort(body + 2) & 0xFFFF;
                int sampleRate = bb.getInt(body + 4);
                int bitsPerSample = bb.getShort(body + 14) & 0xFFFF;
                if (audioFmt != 1 || channels != 1 || sampleRate != SAMPLE_RATE || bitsPerSample != 16) {
                    throw new IOException("Expected 48000 Hz mono 16-bit PCM WAV");
                }
                sawFmt = true;
            } else if (chunkId == 0x6174_6164) { // "data"
                dataOff = body;
                dataLen = chunkSize & ~1;
                break;
            }
            pos = body + chunkSize + (chunkSize & 1);
        }
        if (!sawFmt || dataOff < 0) {
            throw new IOException("Missing WAV fmt or data chunk");
        }
        int samples = dataLen / 2;
        short[] out = new short[samples];
        for (int i = 0; i < samples; i++) {
            out[i] = bb.getShort(dataOff + i * 2);
        }
        return out;
    }

    private static int truncateUtf8(byte[] utf8, int maxBytes) {
        if (utf8.length <= maxBytes) {
            return utf8.length;
        }
        int end = maxBytes;
        while (end > 0 && (utf8[end] & 0xC0) == 0x80) {
            end--;
        }
        return end;
    }

    /** Writes a little-endian 32-bit integer into {@code dst[off..off+4)}. */
    public static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((v >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    /** Writes a little-endian 64-bit integer into {@code dst[off..off+8)}. */
    public static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }

    /** Reads a little-endian 32-bit integer from {@code src[off..off+4)}. */
    public static int getLe32(byte[] src, int off) {
        return (src[off] & 0xFF)
            | ((src[off + 1] & 0xFF) << 8)
            | ((src[off + 2] & 0xFF) << 16)
            | ((src[off + 3] & 0xFF) << 24);
    }

    /** Reads a little-endian 64-bit integer from {@code src[off..off+8)}. */
    public static long getLe64(byte[] src, int off) {
        return (getLe32(src, off) & 0xFFFF_FFFFL)
            | ((getLe32(src, off + 4) & 0xFFFF_FFFFL) << 32);
    }
}
