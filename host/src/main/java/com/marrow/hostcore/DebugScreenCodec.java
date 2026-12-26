package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Pure {@code java.base} wire codec, constants, and fair-play redaction helpers for F3 debug
 * screen sync upcalls ({@code SYNC_OP_DEBUG_*}), {@code MDK1} ({@link HostAbi#HOOK_DEBUG_KEY}),
 * {@code DebugOverlayState}, {@code MDE1} ({@code DEBUG_SCREEN_ENTRY} snapshots), {@code MDT1}
 * (lazy telemetry), and {@code MDG1} (targeted block/fluid/entity pick).
 *
 * <p>All multi-byte fields are little-endian. Mirrors {@code packages/sdk/debug_screen.blood}
 * and {@code packages/runtime/debug_screen_bridge.blood}.
 */
public final class DebugScreenCodec {
    private DebugScreenCodec() {}

    // ---- MDK1 (HOOK_DEBUG_KEY mailbox) ----

    /** Little-endian magic {@code "MDK1"} ({@code 0x314B444D}). */
    public static final int MDK1_MAGIC = 0x314B_444D;
    /** Exact byte size of {@code marrow.debug_key_region}. */
    public static final int DEBUG_KEY_MAILBOX_BYTES = 24;

    // ---- CFG_HOST_SYNC_CALL opcodes (reserved 200..299; canonical table in HostCallCodec) ----
    public static final int DEBUG_SYNC_OP_BASE = 200;
    public static final int DEBUG_SYNC_OP_END = 299;

    public static final int SYNC_OP_DEBUG_OVERLAY_STATE = 200;
    public static final int SYNC_OP_DEBUG_OVERLAY_CONTROL = 201;
    public static final int SYNC_OP_DEBUG_REGISTER_ENTRY = 202;
    public static final int SYNC_OP_DEBUG_SET_FACT = 203;
    public static final int SYNC_OP_DEBUG_CLEAR_ENTRY = 204;
    public static final int SYNC_OP_DEBUG_CLEAR_SLOT = 205;
    public static final int SYNC_OP_DEBUG_ENTRIES_SNAPSHOT = 206;
    public static final int SYNC_OP_DEBUG_TELEMETRY = 207;
    public static final int SYNC_OP_DEBUG_TARGET = 208;
    public static final int SYNC_OP_CLIENT_OPTION_INT_GET = 209;
    public static final int SYNC_OP_CLIENT_OPTION_INT_SET = 210;
    public static final int SYNC_OP_CLIPBOARD_GET = 211;
    public static final int SYNC_OP_CLIPBOARD_SET = 212;
    public static final int SYNC_OP_CHAT_INPUT_GET = 213;
    public static final int SYNC_OP_CHAT_INPUT_SET = 214;

    /** Maximum UTF-8 byte length for {@code Ui.get_clipboard} and {@code Ui.set_clipboard_large} (2 MiB). */
    public static final int CLIPBOARD_LARGE_MAX_BYTES = 2_097_152;

    /** Returns {@code true} when {@code op} belongs to the client-only debug-screen/clipboard/chat-input sync range. */
    public static boolean isDebugSyncOp(int op) {
        return op >= SYNC_OP_DEBUG_OVERLAY_STATE && op <= SYNC_OP_CHAT_INPUT_SET;
    }

    // ---- DebugOverlayState (32 B) & control bits ----

    public static final int OVERLAY_STATE_BYTES = 32;
    public static final int STATE_OVERLAY_VISIBLE = 1;
    public static final int STATE_SHOW_DEBUG_SCREEN = 1 << 1;
    public static final int STATE_REDUCED_DEBUG_INFO = 1 << 2;
    public static final int STATE_PROFILER_CHART = 1 << 3;
    public static final int STATE_FPS_CHARTS = 1 << 4;
    public static final int STATE_NETWORK_CHARTS = 1 << 5;
    public static final int STATE_LIGHTMAP_TEXTURE = 1 << 6;
    public static final int STATE_HUD_HIDDEN = 1 << 7;
    public static final int STATE_CHAT_OPEN = 1 << 8;
    public static final int STATE_OVERLAY_OPEN = 1 << 9;
    public static final int STATE_IN_LEVEL = 1 << 10;
    public static final int STATE_LOCAL_SERVER = 1 << 11;
    public static final int STATE_GAME_LOAD_FINISHED = 1 << 12;

    public static final int CTRL_OVERLAY_VISIBLE = 1;
    public static final int CTRL_PROFILER_CHART = 1 << 1;
    public static final int CTRL_FPS_CHARTS = 1 << 2;
    public static final int CTRL_NETWORK_CHARTS = 1 << 3;
    public static final int CTRL_MASK = 0x0F;

    // ---- DEBUG_SCREEN_ENTRY registration & MDE1 ----

    public static final int ENTRY_FLAG_DEFAULT_IN_OVERLAY = 1;
    public static final int ENTRY_FLAG_ALLOW_REDUCED = 1 << 1;
    public static final int ENTRY_FLAG_PREFER_LEFT = 1 << 2;
    public static final int ENTRY_FLAG_PREFER_RIGHT = 1 << 3;
    public static final int ENTRY_FLAG_MASK = 0x0F;

    public static final int ENTRY_MAX_ID_BYTES = 128;
    public static final int ENTRY_MAX_TITLE_BYTES = 128;
    public static final int FACT_MAX_LABEL_BYTES = 128;
    public static final int FACT_MAX_VALUE_BYTES = 256;
    public static final int ENTRY_MAX_FACTS = 16;
    public static final int ENTRY_MAX_COUNT = 64;

    public static final int MDE1_MAGIC = 0x3145_444D;
    public static final int MDE1_VERSION = 1;
    public static final int MDE1_MAX_BYTES = 16_384;
    public static final int MDE1_HDR_REDUCED_DEBUG = 1;
    public static final int MDE1_HDR_TRUNCATED = 1 << 1;

    public static final int SIDE_LEFT = 0;
    public static final int SIDE_RIGHT = 1;
    public static final int SIDE_AUTO = 2;

    public static final int REC_ALLOWED_IN_REDUCED = 1;
    public static final int REC_IS_VANILLA = 1 << 1;
    public static final int REC_PRIORITY = 1 << 2;

    // ---- MDT1 telemetry ----

    public static final int MDT1_MAGIC = 0x3154_444D;
    public static final int MDT1_VERSION = 1;
    public static final int MDT1_FIXED_BYTES = 376;
    public static final int MDT1_STRING_COUNT = 15;
    public static final int MDT1_MAX_BYTES = 16_384;
    public static final int MDT1_MAX_STR_BYTES = 1024;

    public static final int MDT1_REDUCED_DEBUG = 1;
    public static final int MDT1_IN_LEVEL = 1 << 1;
    public static final int MDT1_HAS_CAMERA = 1 << 2;
    public static final int MDT1_HAS_VEHICLE = 1 << 3;
    public static final int MDT1_HAS_INTEGRATED_SERVER = 1 << 4;
    public static final int MDT1_HAS_CONNECTION = 1 << 5;
    public static final int MDT1_VSYNC = 1 << 6;
    public static final int MDT1_SMART_CULL = 1 << 7;
    public static final int MDT1_TICK_FROZEN = 1 << 8;
    public static final int MDT1_TICK_STEPPING = 1 << 9;
    public static final int MDT1_TICK_SPRINTING = 1 << 10;
    public static final int MDT1_CHUNK_EMPTY = 1 << 11;
    public static final int MDT1_HAS_SERVER_CHUNK = 1 << 12;
    public static final int MDT1_HAS_LOCAL_DIFFICULTY = 1 << 13;
    public static final int MDT1_HAS_SPAWN_STATE = 1 << 14;
    public static final int MDT1_HAS_SOUND_CHANNELS = 1 << 15;
    public static final int MDT1_WORLD_REDACTED = 1 << 16;
    public static final int MDT1_INSIDE_BUILD_HEIGHT = 1 << 17;

    public static final int SLIME_UNKNOWN = 0;
    public static final int SLIME_NO = 1;
    public static final int SLIME_YES = 2;

    // ---- MDG1 target pick ----

    public static final int MDG1_MAGIC = 0x3147_444D;
    public static final int MDG1_VERSION = 1;
    public static final int MDG1_MAX_BYTES = 8_192;
    public static final float TARGET_MAX_DIST = 64.0f;
    public static final int MDG1_HAS_BLOCK = 1;
    public static final int MDG1_HAS_FLUID = 1 << 1;
    public static final int MDG1_HAS_ENTITY = 1 << 2;
    public static final int MDG1_TRUNCATED = 1 << 3;

    public static final int PROP_OTHER = 0;
    public static final int PROP_FALSE = 1;
    public static final int PROP_TRUE = 2;

    // ---- Bounded client integer options ----

    public static final int OPT_RENDER_DISTANCE = 1;
    public static final int OPT_SIMULATION_DISTANCE = 2;
    public static final int OPT_PARTICLES = 3;
    public static final int OPT_BIOME_BLEND_RADIUS = 4;
    /** Read-only {@code Options.hideLightningFlash()} ({@code 0} = off, {@code 1} = on). */
    public static final int OPT_HIDE_LIGHTNING_FLASHES = 5;
    /** Read-only {@code Options.weatherRadius()} ({@code 3..=10}, default {@code 10}). */
    public static final int OPT_WEATHER_RADIUS = 6;

    /** Returns {@code true} when {@code optId} is a supported {@code OPT_*} client integer option. */
    public static boolean isKnownClientOption(int optId) {
        return optId >= OPT_RENDER_DISTANCE && optId <= OPT_WEATHER_RADIUS;
    }

    /**
     * Returns {@code true} when {@code optId} may be modified via
     * {@link #SYNC_OP_CLIENT_OPTION_INT_SET}. Read-only accessibility options such as
     * {@link #OPT_HIDE_LIGHTNING_FLASHES} always return {@code false}.
     */
    public static boolean isWritableClientOption(int optId) {
        return optId == OPT_RENDER_DISTANCE
            || optId == OPT_SIMULATION_DISTANCE
            || optId == OPT_PARTICLES
            || optId == OPT_BIOME_BLEND_RADIUS;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code ENTRY_FLAG_*} combination. */
    public static boolean isValidEntryFlags(int flags) {
        if ((flags & ~ENTRY_FLAG_MASK) != 0) {
            return false;
        }
        int both = ENTRY_FLAG_PREFER_LEFT | ENTRY_FLAG_PREFER_RIGHT;
        return (flags & both) != both;
    }

    /** Encodes a 24-byte {@code MDK1} mailbox record into {@code dst}. */
    public static boolean encodeDebugKeyMailbox(byte[] dst, int key, int scancode, int mods) {
        if (dst == null || dst.length < DEBUG_KEY_MAILBOX_BYTES || key < 0) {
            return false;
        }
        Arrays.fill(dst, 0, DEBUG_KEY_MAILBOX_BYTES, (byte) 0);
        putLe32(dst, 0, MDK1_MAGIC);
        putLe32(dst, 4, 0);
        putLe32(dst, 8, key);
        putLe32(dst, 12, scancode);
        dst[16] = (byte) (mods & 0xFF);
        dst[17] = 0;
        return true;
    }

    /** Encodes a 32-byte {@code DebugOverlayState} into {@code out[0..32)}. */
    public static int encodeOverlayState(
        byte[] out,
        int outCap,
        int flags,
        int guiScale,
        int debugGuiScale,
        int debugWidth,
        int debugHeight,
        int windowW,
        int windowH,
        int resetSeq
    ) {
        if (out == null || outCap < OVERLAY_STATE_BYTES || out.length < OVERLAY_STATE_BYTES) {
            return -1;
        }
        putLe32(out, 0, flags);
        putLe32(out, 4, Math.max(1, guiScale));
        putLe32(out, 8, Math.max(1, debugGuiScale));
        putLe32(out, 12, Math.max(0, debugWidth));
        putLe32(out, 16, Math.max(0, debugHeight));
        putLe32(out, 20, Math.max(0, windowW));
        putLe32(out, 24, Math.max(0, windowH));
        putLe32(out, 28, resetSeq);
        return OVERLAY_STATE_BYTES;
    }

    /**
     * Parses Minecraft {@code 26.4.1}'s {@code Library.getChannelDebugString} text
     * ({@code "<u1>/<m1> static + <u2>/<m2> streaming"}) into {@code out4 = [u1, m1, u2, m2]}.
     */
    public static boolean parseSoundChannels(String text, int[] out4) {
        if (text == null || out4 == null || out4.length < 4) {
            return false;
        }
        int s1 = text.indexOf('/');
        if (s1 <= 0) return false;
        int stIdx = text.indexOf("static", s1 + 1);
        if (stIdx < 0) return false;
        int plus = text.indexOf('+', stIdx);
        if (plus < 0) return false;
        int s2 = text.indexOf('/', plus + 1);
        if (s2 < 0) return false;
        int srIdx = text.indexOf("streaming", s2 + 1);
        if (srIdx < 0) return false;
        try {
            int u1 = Integer.parseInt(text.substring(0, s1).trim());
            int m1 = Integer.parseInt(text.substring(s1 + 1, stIdx).trim());
            int u2 = Integer.parseInt(text.substring(plus + 1, s2).trim());
            int m2 = Integer.parseInt(text.substring(s2 + 1, srIdx).trim());
            if (u1 < 0 || m1 < 0 || u2 < 0 || m2 < 0) return false;
            out4[0] = u1;
            out4[1] = m1;
            out4[2] = u2;
            out4[3] = m2;
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** Mutable telemetry record serialized into {@code MDT1}. */
    public static final class Telemetry {
        public int flags;
        public int fps;
        public int fpsLimit;
        public int unlimitedFpsCutoff = 260;
        public int biomeBlendRadius;
        public int cloudStatus;
        public int graphicsPresetOrd;
        public int slimeChunk;
        public double lastViewDistance;
        public float avgSentPackets;
        public float avgRecvPackets;
        public float serverTickMs;
        public float tickRate = 20.0f;
        public double camX;
        public double camY;
        public double camZ;
        public double vehX;
        public double vehY;
        public double vehZ;
        public float camYaw;
        public float camPitch;
        public int chunkRelX;
        public int chunkRelY;
        public int chunkRelZ;
        public int viewAreaSize;
        public int renderedSections;
        public int compileQueueSize;
        public int freeBufferCount;
        public int clientChunksMax;
        public int clientChunksLoaded;
        public int serverChunksLoaded;
        public int forceloadedChunks;
        public int spawnableChunks;
        public int rawBrightness;
        public int clientSkyLight;
        public int clientBlockLight;
        public int serverSkyLight;
        public int serverBlockLight;
        public int clientHeightmapMask;
        public int serverHeightmapMask;
        public final int[] clientHeightmaps = new int[6];
        public final int[] serverHeightmaps = new int[6];
        public float localDifficulty;
        public float clampedDifficulty;
        public long overworldClockTime;
        public int renderedEntities;
        public int totalEntities;
        public final int[] mobCounts = new int[8];
        public int soundStaticUsed;
        public int soundStaticMax;
        public int soundStreamUsed;
        public int soundStreamMax;
        public float mood;
        public long memMax;
        public long memTotal;
        public long memFree;
        public long gcCount;
        public long allocRateBps;
        public int windowW;
        public int windowH;
        public double gpuUtilPct;
        public int clockYear;
        public int clockMonth;
        public int clockDay;
        public int clockHour;
        public int clockMinute;
        public int clockSecond;
        public int clockDayOfWeek;
        public int clockMillis;
        public String mcVersion = "";
        public String launchedVersion = "";
        public String clientBrand = "";
        public String graphicsPreset = "";
        public String postEffects = "";
        public String serverBrand = "";
        public String dimensionId = "";
        public String biomeId = "";
        public String particles = "";
        public String javaVersion = "";
        public String cpuInfo = "";
        public String gpuVendor = "";
        public String gpuName = "";
        public String graphicsApi = "";
        public String gpuDriver = "";

        /**
         * Enforces strict fair-play {@code reducedDebugInfo} redaction in place, preserving only
         * {@code chunkRelX/Y/Z} ({@code bx & 15, by & 15, bz & 15}) and non-sensitive stats.
         */
        public void redactForReducedInfo() {
            flags |= MDT1_REDUCED_DEBUG;
            flags &= ~(MDT1_HAS_VEHICLE | MDT1_SMART_CULL | MDT1_CHUNK_EMPTY
                | MDT1_HAS_SERVER_CHUNK | MDT1_HAS_LOCAL_DIFFICULTY
                | MDT1_HAS_SPAWN_STATE | MDT1_HAS_SOUND_CHANNELS | MDT1_INSIDE_BUILD_HEIGHT);
            camX = 0.0d;
            camY = 0.0d;
            camZ = 0.0d;
            vehX = 0.0d;
            vehY = 0.0d;
            vehZ = 0.0d;
            camYaw = 0.0f;
            camPitch = 0.0f;
            chunkRelX &= 15;
            chunkRelY &= 15;
            chunkRelZ &= 15;
            cloudStatus = 0;
            graphicsPresetOrd = 0;
            slimeChunk = SLIME_UNKNOWN;
            clientChunksMax = 0;
            clientChunksLoaded = 0;
            serverChunksLoaded = 0;
            forceloadedChunks = 0;
            spawnableChunks = 0;
            rawBrightness = 0;
            clientSkyLight = 0;
            clientBlockLight = 0;
            serverSkyLight = 0;
            serverBlockLight = 0;
            clientHeightmapMask = 0;
            serverHeightmapMask = 0;
            Arrays.fill(clientHeightmaps, 0);
            Arrays.fill(serverHeightmaps, 0);
            localDifficulty = 0.0f;
            clampedDifficulty = 0.0f;
            overworldClockTime = 0L;
            Arrays.fill(mobCounts, 0);
            soundStaticUsed = 0;
            soundStaticMax = 0;
            soundStreamUsed = 0;
            soundStreamMax = 0;
            mood = 0.0f;
            graphicsPreset = "";
            postEffects = "";
            dimensionId = "";
            biomeId = "";
        }

        /**
         * Redacts world/camera/location/entity fields when the caller holds {@code CAP_HUD}
         * without {@code CAP_WORLD_READ}.
         */
        public void redactWithoutWorldRead() {
            flags |= MDT1_WORLD_REDACTED;
            flags &= ~(MDT1_HAS_CAMERA | MDT1_HAS_VEHICLE | MDT1_CHUNK_EMPTY
                | MDT1_HAS_SERVER_CHUNK | MDT1_HAS_LOCAL_DIFFICULTY
                | MDT1_HAS_SPAWN_STATE | MDT1_INSIDE_BUILD_HEIGHT);
            camX = 0.0d;
            camY = 0.0d;
            camZ = 0.0d;
            vehX = 0.0d;
            vehY = 0.0d;
            vehZ = 0.0d;
            camYaw = 0.0f;
            camPitch = 0.0f;
            chunkRelX = 0;
            chunkRelY = 0;
            chunkRelZ = 0;
            slimeChunk = SLIME_UNKNOWN;
            clientChunksMax = 0;
            clientChunksLoaded = 0;
            serverChunksLoaded = 0;
            forceloadedChunks = 0;
            spawnableChunks = 0;
            rawBrightness = 0;
            clientSkyLight = 0;
            clientBlockLight = 0;
            serverSkyLight = 0;
            serverBlockLight = 0;
            clientHeightmapMask = 0;
            serverHeightmapMask = 0;
            Arrays.fill(clientHeightmaps, 0);
            Arrays.fill(serverHeightmaps, 0);
            localDifficulty = 0.0f;
            clampedDifficulty = 0.0f;
            overworldClockTime = 0L;
            renderedEntities = 0;
            totalEntities = 0;
            Arrays.fill(mobCounts, 0);
            mood = 0.0f;
            dimensionId = "";
            biomeId = "";
        }
    }

    /** Encodes {@code t} into {@code out[0..outCap)}, applying redaction when requested. */
    public static int encodeTelemetry(Telemetry t, boolean reducedDebug, boolean hasWorldRead, byte[] out, int outCap) {
        if (t == null || out == null || outCap < MDT1_FIXED_BYTES + MDT1_STRING_COUNT * 2) {
            return -1;
        }
        int cap = Math.min(Math.min(outCap, out.length), MDT1_MAX_BYTES);
        if (reducedDebug) {
            t.redactForReducedInfo();
        }
        if (!hasWorldRead) {
            t.redactWithoutWorldRead();
        }
        Arrays.fill(out, 0, MDT1_FIXED_BYTES, (byte) 0);
        putLe32(out, 0, MDT1_MAGIC);
        putLe16(out, 4, MDT1_VERSION);
        putLe16(out, 6, MDT1_FIXED_BYTES);
        putLe32(out, 8, t.flags);
        putLe32(out, 12, t.fps);
        putLe32(out, 16, t.fpsLimit);
        putLe32(out, 20, t.unlimitedFpsCutoff);
        putLe32(out, 24, t.biomeBlendRadius);
        out[28] = (byte) (t.cloudStatus & 0xFF);
        out[29] = (byte) (t.graphicsPresetOrd & 0xFF);
        out[30] = (byte) (t.slimeChunk & 0xFF);
        out[31] = (byte) MDT1_STRING_COUNT;
        putF64(out, 32, t.lastViewDistance);
        putF32(out, 40, t.avgSentPackets);
        putF32(out, 44, t.avgRecvPackets);
        putF32(out, 48, t.serverTickMs);
        putF32(out, 52, t.tickRate);
        putF64(out, 56, t.camX);
        putF64(out, 64, t.camY);
        putF64(out, 72, t.camZ);
        putF64(out, 80, t.vehX);
        putF64(out, 88, t.vehY);
        putF64(out, 96, t.vehZ);
        putF32(out, 104, t.camYaw);
        putF32(out, 108, t.camPitch);
        out[112] = (byte) (t.chunkRelX & 15);
        out[113] = (byte) (t.chunkRelY & 15);
        out[114] = (byte) (t.chunkRelZ & 15);
        putLe32(out, 116, t.viewAreaSize);
        putLe32(out, 120, t.renderedSections);
        putLe32(out, 124, t.compileQueueSize);
        putLe32(out, 128, t.freeBufferCount);
        putLe32(out, 132, t.clientChunksMax);
        putLe32(out, 136, t.clientChunksLoaded);
        putLe32(out, 140, t.serverChunksLoaded);
        putLe32(out, 144, t.forceloadedChunks);
        putLe32(out, 148, t.spawnableChunks);
        putLe32(out, 152, t.rawBrightness);
        putLe32(out, 156, t.clientSkyLight);
        putLe32(out, 160, t.clientBlockLight);
        putLe32(out, 164, t.serverSkyLight);
        putLe32(out, 168, t.serverBlockLight);
        out[172] = (byte) (t.clientHeightmapMask & 0x3F);
        out[173] = (byte) (t.serverHeightmapMask & 0x3F);
        for (int i = 0; i < 6; i++) {
            putLe32(out, 176 + i * 4, t.clientHeightmaps[i]);
            putLe32(out, 200 + i * 4, t.serverHeightmaps[i]);
        }
        putF32(out, 224, t.localDifficulty);
        putF32(out, 228, t.clampedDifficulty);
        putLe64(out, 232, t.overworldClockTime);
        putLe32(out, 240, t.renderedEntities);
        putLe32(out, 244, t.totalEntities);
        for (int i = 0; i < 8; i++) {
            putLe32(out, 248 + i * 4, t.mobCounts[i]);
        }
        putLe32(out, 280, t.soundStaticUsed);
        putLe32(out, 284, t.soundStaticMax);
        putLe32(out, 288, t.soundStreamUsed);
        putLe32(out, 292, t.soundStreamMax);
        putF32(out, 296, t.mood);
        putLe64(out, 304, Math.max(0L, t.memMax));
        putLe64(out, 312, Math.max(0L, t.memTotal));
        putLe64(out, 320, Math.max(0L, t.memFree));
        putLe64(out, 328, Math.max(0L, t.gcCount));
        putLe64(out, 336, Math.max(0L, t.allocRateBps));
        putLe32(out, 344, t.windowW);
        putLe32(out, 348, t.windowH);
        putF64(out, 352, t.gpuUtilPct);
        putLe32(out, 360, t.clockYear);
        out[364] = (byte) t.clockMonth;
        out[365] = (byte) t.clockDay;
        out[366] = (byte) t.clockHour;
        out[367] = (byte) t.clockMinute;
        out[368] = (byte) t.clockSecond;
        out[369] = (byte) t.clockDayOfWeek;
        putLe16(out, 370, t.clockMillis);

        String[] strs = new String[] {
            t.mcVersion, t.launchedVersion, t.clientBrand, t.graphicsPreset, t.postEffects,
            t.serverBrand, t.dimensionId, t.biomeId, t.particles, t.javaVersion,
            t.cpuInfo, t.gpuVendor, t.gpuName, t.graphicsApi, t.gpuDriver
        };
        int pos = MDT1_FIXED_BYTES;
        for (int i = 0; i < strs.length; i++) {
            int reserve = (strs.length - 1 - i) * 2;
            int budget = Math.min(MDT1_MAX_STR_BYTES, Math.max(0, cap - pos - 2 - reserve));
            byte[] raw = strs[i] == null || strs[i].isEmpty()
                ? new byte[0]
                : strs[i].getBytes(StandardCharsets.UTF_8);
            int len = raw.length <= budget ? raw.length : HudBridgeCodec.utf8TruncateLen(raw, budget);
            if (pos + 2 + len > cap) {
                return -1;
            }
            putLe16(out, pos, len);
            if (len > 0) {
                System.arraycopy(raw, 0, out, pos + 2, len);
            }
            pos += 2 + len;
        }
        return pos;
    }

    /** One {@code MDE1} fact pair. */
    public record Fact(String label, String value) {}

    /** One {@code MDE1} captured group record. */
    public record EntryGroup(
        int side,
        int flags,
        String entryId,
        String groupTitle,
        List<String> lines,
        List<Fact> facts
    ) {}

    /** Encodes captured {@code DEBUG_SCREEN_ENTRY} groups into {@code MDE1} (bounded by {@code 64} groups and {@code 16 KiB}). */
    public static int encodeEntriesSnapshot(List<EntryGroup> groups, boolean reducedDebug, byte[] out, int outCap) {
        if (out == null || outCap < 12) {
            return -1;
        }
        int cap = Math.min(Math.min(outCap, out.length), MDE1_MAX_BYTES);
        int hdrFlags = reducedDebug ? MDE1_HDR_REDUCED_DEBUG : 0;
        int pos = 12;
        int written = 0;
        ByteArrayOutputStream rec = new ByteArrayOutputStream(256);
        if (groups != null) {
            for (EntryGroup g : groups) {
                if (written >= ENTRY_MAX_COUNT) {
                    hdrFlags |= MDE1_HDR_TRUNCATED;
                    break;
                }
                if (reducedDebug && (g.flags() & REC_ALLOWED_IN_REDUCED) == 0) {
                    continue;
                }
                rec.reset();
                List<String> lines = g.lines() != null ? g.lines() : List.of();
                List<Fact> facts = g.facts() != null ? g.facts() : List.of();
                int lc = Math.min(lines.size(), 64);
                int fc = Math.min(facts.size(), 64);
                rec.write(g.side() >= 0 && g.side() <= SIDE_AUTO ? g.side() : SIDE_AUTO);
                rec.write(g.flags() & 0xFF);
                writeLe16(rec, lc);
                writeLe16(rec, fc);
                writeStr(rec, g.entryId(), ENTRY_MAX_ID_BYTES);
                writeStr(rec, g.groupTitle(), ENTRY_MAX_TITLE_BYTES);
                for (int i = 0; i < lc; i++) {
                    writeStr(rec, lines.get(i), 512);
                }
                for (int i = 0; i < fc; i++) {
                    Fact f = facts.get(i);
                    writeStr(rec, f.label(), FACT_MAX_LABEL_BYTES);
                    writeStr(rec, f.value(), FACT_MAX_VALUE_BYTES);
                }
                byte[] rb = rec.toByteArray();
                if (pos + rb.length > cap) {
                    hdrFlags |= MDE1_HDR_TRUNCATED;
                    break;
                }
                System.arraycopy(rb, 0, out, pos, rb.length);
                pos += rb.length;
                written++;
            }
        }
        putLe32(out, 0, MDE1_MAGIC);
        putLe16(out, 4, MDE1_VERSION);
        putLe16(out, 6, hdrFlags);
        putLe32(out, 8, written);
        return pos;
    }

    /** One {@code MDG1} state property. */
    public record StateProp(String name, String value, int boolKind) {}

    /** One {@code MDG1} targeted block or fluid state. */
    public record TargetState(int x, int y, int z, String id, List<StateProp> props, List<String> tags) {}

    /** One {@code MDG1} targeted entity. */
    public record TargetEntity(String id, List<String> tags) {}

    /**
     * Encodes an {@code MDG1} target snapshot into {@code out[0..outCap)}.
     * Returns {@code 0} immediately when {@code reducedDebug} is {@code true} or all targets are {@code null}.
     */
    public static int encodeTarget(
        boolean reducedDebug,
        TargetState block,
        TargetState fluid,
        TargetEntity entity,
        byte[] out,
        int outCap
    ) {
        if (reducedDebug || (block == null && fluid == null && entity == null)) {
            return 0;
        }
        if (out == null || outCap < 8) {
            return -1;
        }
        int cap = Math.min(Math.min(outCap, out.length), MDG1_MAX_BYTES);
        int flags = 0;
        boolean[] trunc = new boolean[1];
        int pos = 8;
        if (block != null) {
            int next = writeTargetState(out, pos, cap, block, trunc);
            if (next > pos) {
                flags |= MDG1_HAS_BLOCK;
                pos = next;
            } else {
                trunc[0] = true;
            }
        }
        if (fluid != null) {
            int next = writeTargetState(out, pos, cap, fluid, trunc);
            if (next > pos) {
                flags |= MDG1_HAS_FLUID;
                pos = next;
            } else {
                trunc[0] = true;
            }
        }
        if (entity != null) {
            int next = writeTargetEntity(out, pos, cap, entity, trunc);
            if (next > pos) {
                flags |= MDG1_HAS_ENTITY;
                pos = next;
            } else {
                trunc[0] = true;
            }
        }
        if ((flags & (MDG1_HAS_BLOCK | MDG1_HAS_FLUID | MDG1_HAS_ENTITY)) == 0) {
            return 0;
        }
        if (trunc[0]) {
            flags |= MDG1_TRUNCATED;
        }
        putLe32(out, 0, MDG1_MAGIC);
        putLe16(out, 4, MDG1_VERSION);
        putLe16(out, 6, flags);
        return pos;
    }

    private static int writeTargetState(byte[] out, int start, int cap, TargetState s, boolean[] trunc) {
        byte[] idB = truncUtf8(s.id(), 256);
        if (start + 12 + 2 + idB.length + 4 > cap) {
            return start;
        }
        int pos = start;
        putLe32(out, pos, s.x());
        putLe32(out, pos + 4, s.y());
        putLe32(out, pos + 8, s.z());
        pos += 12;
        pos = putBytes16(out, pos, idB);
        int pcOff = pos;
        pos += 2;
        int pc = 0;
        if (s.props() != null) {
            for (StateProp p : s.props()) {
                byte[] nb = truncUtf8(p.name(), 128);
                byte[] vb = truncUtf8(p.value(), 128);
                if (pos + 2 + nb.length + 2 + vb.length + 1 + 2 > cap || pc >= 256) {
                    trunc[0] = true;
                    break;
                }
                pos = putBytes16(out, pos, nb);
                pos = putBytes16(out, pos, vb);
                out[pos++] = (byte) (p.boolKind() >= 0 && p.boolKind() <= PROP_TRUE ? p.boolKind() : PROP_OTHER);
                pc++;
            }
        }
        putLe16(out, pcOff, pc);
        int tcOff = pos;
        pos += 2;
        int tc = 0;
        if (s.tags() != null) {
            for (String tag : s.tags()) {
                byte[] tb = truncUtf8(tag, 256);
                if (pos + 2 + tb.length > cap || tc >= 512) {
                    trunc[0] = true;
                    break;
                }
                pos = putBytes16(out, pos, tb);
                tc++;
            }
        }
        putLe16(out, tcOff, tc);
        return pos;
    }

    private static int writeTargetEntity(byte[] out, int start, int cap, TargetEntity e, boolean[] trunc) {
        byte[] idB = truncUtf8(e.id(), 256);
        if (start + 2 + idB.length + 2 > cap) {
            return start;
        }
        int pos = putBytes16(out, start, idB);
        int tcOff = pos;
        pos += 2;
        int tc = 0;
        if (e.tags() != null) {
            for (String tag : e.tags()) {
                byte[] tb = truncUtf8(tag, 256);
                if (pos + 2 + tb.length > cap || tc >= 512) {
                    trunc[0] = true;
                    break;
                }
                pos = putBytes16(out, pos, tb);
                tc++;
            }
        }
        putLe16(out, tcOff, tc);
        return pos;
    }

    private static byte[] truncUtf8(String s, int maxBytes) {
        if (s == null || s.isEmpty()) {
            return new byte[0];
        }
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= maxBytes) {
            return raw;
        }
        int n = HudBridgeCodec.utf8TruncateLen(raw, maxBytes);
        return Arrays.copyOf(raw, n);
    }

    private static void writeStr(ByteArrayOutputStream baos, String s, int maxBytes) {
        byte[] b = truncUtf8(s, maxBytes);
        writeLe16(baos, b.length);
        baos.write(b, 0, b.length);
    }

    private static void writeLe16(ByteArrayOutputStream baos, int v) {
        baos.write(v & 0xFF);
        baos.write((v >>> 8) & 0xFF);
    }

    private static int putBytes16(byte[] dst, int off, byte[] b) {
        putLe16(dst, off, b.length);
        if (b.length > 0) {
            System.arraycopy(b, 0, dst, off + 2, b.length);
        }
        return off + 2 + b.length;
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

    private static void putF32(byte[] dst, int off, float v) {
        putLe32(dst, off, Float.floatToRawIntBits(Float.isFinite(v) ? v : 0.0f));
    }

    private static void putF64(byte[] dst, int off, double v) {
        putLe64(dst, off, Double.doubleToRawLongBits(Double.isFinite(v) ? v : 0.0d));
    }
}
