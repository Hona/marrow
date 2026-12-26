package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Unit tests for {@link DebugScreenCodec}: {@code MDK1}, {@code DebugOverlayState},
 * {@code parseSoundChannels}, {@code MDT1} encoding + strict {@code reducedDebugInfo} and
 * {@code !hasWorldRead} redaction, {@code MDE1} filtering/truncation, and {@code MDG1}
 * encoding + empty return under {@code reducedDebugInfo}.
 */
public final class DebugScreenCodecTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long exp, long act, String msg) {
        checks++;
        if (exp != act) throw new AssertionError("FAIL: " + msg + " (expected=" + exp + ", actual=" + act + ")");
    }

    private static String readStr16(ByteBuffer bb) {
        int n = bb.getShort() & 0xFFFF;
        byte[] b = new byte[n];
        bb.get(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    public static void main(String[] args) {
        testFlagsAndSoundParser();
        testTelemetryAndRedaction();
        testEntriesSnapshot();
        testTargetAndRedaction();
        testChatInputCodec();
        System.out.println("[DebugScreenCodecTest] PASS (" + checks + " checks)");
    }

    private static void testFlagsAndSoundParser() {
        check(DebugScreenCodec.isDebugSyncOp(200) && DebugScreenCodec.isDebugSyncOp(214), "sync op range");
        check(!DebugScreenCodec.isDebugSyncOp(199) && !DebugScreenCodec.isDebugSyncOp(215) && !DebugScreenCodec.isDebugSyncOp(HostCallCodec.HC_BLOCK_OPS_BASE) && !DebugScreenCodec.isDebugSyncOp(HostCallCodec.HC_BLOCK_TOOL_CHECK), "sync op outside");
        check(DebugScreenCodec.isValidEntryFlags(DebugScreenCodec.ENTRY_FLAG_DEFAULT_IN_OVERLAY | DebugScreenCodec.ENTRY_FLAG_PREFER_LEFT), "valid left");
        check(!DebugScreenCodec.isValidEntryFlags(DebugScreenCodec.ENTRY_FLAG_PREFER_LEFT | DebugScreenCodec.ENTRY_FLAG_PREFER_RIGHT), "both sides rejected");
        check(!DebugScreenCodec.isValidEntryFlags(0x10), "reserved flag rejected");

        checkEq(1, DebugScreenCodec.OPT_RENDER_DISTANCE, "OPT_RENDER_DISTANCE");
        checkEq(2, DebugScreenCodec.OPT_SIMULATION_DISTANCE, "OPT_SIMULATION_DISTANCE");
        checkEq(3, DebugScreenCodec.OPT_PARTICLES, "OPT_PARTICLES");
        checkEq(4, DebugScreenCodec.OPT_BIOME_BLEND_RADIUS, "OPT_BIOME_BLEND_RADIUS");
        checkEq(5, DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, "OPT_HIDE_LIGHTNING_FLASHES");
        checkEq(6, DebugScreenCodec.OPT_WEATHER_RADIUS, "OPT_WEATHER_RADIUS");
        for (int id = 1; id <= 6; id++) {
            check(DebugScreenCodec.isKnownClientOption(id), "known client opt " + id);
        }
        check(!DebugScreenCodec.isKnownClientOption(0), "opt 0 unknown");
        check(!DebugScreenCodec.isKnownClientOption(7), "opt 7 unknown");
        check(!DebugScreenCodec.isKnownClientOption(-1), "opt -1 unknown");
        check(!DebugScreenCodec.isKnownClientOption(99), "opt 99 unknown");
        for (int id = 1; id <= 4; id++) {
            check(DebugScreenCodec.isWritableClientOption(id), "writable client opt " + id);
        }
        check(!DebugScreenCodec.isWritableClientOption(DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES),
            "OPT_HIDE_LIGHTNING_FLASHES is read-only");
        check(!DebugScreenCodec.isWritableClientOption(0), "opt 0 not writable");
        check(!DebugScreenCodec.isWritableClientOption(6), "opt 6 not writable");
        check(!DebugScreenCodec.isWritableClientOption(-1), "opt -1 not writable");
        check(!DebugScreenCodec.isWritableClientOption(99), "opt 99 not writable");

        int[] ch = new int[4];
        check(DebugScreenCodec.parseSoundChannels("3/247 static + 1/8 streaming", ch), "parse sound");
        checkEq(3, ch[0], "u1");
        checkEq(247, ch[1], "m1");
        checkEq(1, ch[2], "u2");
        checkEq(8, ch[3], "m2");
        check(!DebugScreenCodec.parseSoundChannels("muted", ch), "reject bad sound");
        check(!DebugScreenCodec.parseSoundChannels("-1/10 static + 0/8 streaming", ch), "reject neg sound");

        byte[] mdk = new byte[DebugScreenCodec.DEBUG_KEY_MAILBOX_BYTES];
        check(DebugScreenCodec.encodeDebugKeyMailbox(mdk, 77, 16, InputDpiNormalizer.MOD_SHIFT), "encode MDK1");
        ByteBuffer bb = ByteBuffer.wrap(mdk).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDK1_MAGIC, bb.getInt(0), "MDK1 magic");
        checkEq(77, bb.getInt(8), "MDK1 key");
        checkEq(16, bb.getInt(12), "MDK1 scancode");
        checkEq(InputDpiNormalizer.MOD_SHIFT, bb.get(16) & 0xFF, "MDK1 mods");
        check(!DebugScreenCodec.encodeDebugKeyMailbox(mdk, -1, 0, 0), "MDK1 neg key rejected");
    }

    private static DebugScreenCodec.Telemetry sampleTelemetry() {
        DebugScreenCodec.Telemetry t = new DebugScreenCodec.Telemetry();
        t.flags = DebugScreenCodec.MDT1_IN_LEVEL | DebugScreenCodec.MDT1_HAS_CAMERA
            | DebugScreenCodec.MDT1_HAS_VEHICLE | DebugScreenCodec.MDT1_SMART_CULL
            | DebugScreenCodec.MDT1_HAS_SERVER_CHUNK | DebugScreenCodec.MDT1_HAS_LOCAL_DIFFICULTY
            | DebugScreenCodec.MDT1_HAS_SPAWN_STATE | DebugScreenCodec.MDT1_HAS_SOUND_CHANNELS
            | DebugScreenCodec.MDT1_INSIDE_BUILD_HEIGHT | DebugScreenCodec.MDT1_VSYNC;
        t.fps = 144;
        t.fpsLimit = 260;
        t.cloudStatus = 2;
        t.graphicsPresetOrd = 1;
        t.slimeChunk = DebugScreenCodec.SLIME_YES;
        t.camX = 1234.5; t.camY = 64.0; t.camZ = -987.25;
        t.vehX = 1230.0; t.vehY = 63.0; t.vehZ = -980.0;
        t.camYaw = 45.0f; t.camPitch = -12.5f;
        t.chunkRelX = 2; t.chunkRelY = 0; t.chunkRelZ = 4;
        t.clientChunksMax = 729; t.clientChunksLoaded = 441;
        t.serverChunksLoaded = 500; t.forceloadedChunks = 4; t.spawnableChunks = 289;
        t.rawBrightness = 15; t.clientSkyLight = 15; t.clientBlockLight = 7;
        t.serverSkyLight = 15; t.serverBlockLight = 7;
        t.clientHeightmapMask = 0x3A; t.serverHeightmapMask = 0x3A;
        t.clientHeightmaps[1] = 64; t.serverHeightmaps[1] = 64;
        t.localDifficulty = 2.25f; t.clampedDifficulty = 0.125f;
        t.overworldClockTime = 6000L;
        t.renderedEntities = 12; t.totalEntities = 40;
        t.mobCounts[0] = 9; t.mobCounts[1] = 5;
        t.soundStaticUsed = 2; t.soundStaticMax = 247; t.soundStreamUsed = 1; t.soundStreamMax = 8;
        t.mood = 0.42f;
        t.memMax = 4096L; t.memTotal = 2048L; t.memFree = 1024L; t.gcCount = 7L; t.allocRateBps = 512L;
        t.windowW = 1280; t.windowH = 720; t.gpuUtilPct = 33.5;
        t.clockYear = 2026; t.clockMonth = 12; t.clockDay = 25;
        t.clockHour = 11; t.clockMinute = 30; t.clockSecond = 15; t.clockDayOfWeek = 5; t.clockMillis = 123;
        t.mcVersion = "26.4.1"; t.launchedVersion = "26.4.1"; t.clientBrand = "vanilla";
        t.graphicsPreset = "fancy"; t.postEffects = "minecraft:blur"; t.serverBrand = "vanilla";
        t.dimensionId = "minecraft:overworld"; t.biomeId = "minecraft:plains"; t.particles = "10";
        t.javaVersion = "25"; t.cpuInfo = "16x CPU"; t.gpuVendor = "NVIDIA"; t.gpuName = "GPU";
        t.graphicsApi = "Vulkan"; t.gpuDriver = "570.0";
        return t;
    }

    private static void testTelemetryAndRedaction() {
        byte[] out = new byte[DebugScreenCodec.MDT1_MAX_BYTES];
        // 1. Full (not reduced, hasWorldRead=true)
        int nFull = DebugScreenCodec.encodeTelemetry(sampleTelemetry(), false, true, out, out.length);
        check(nFull > DebugScreenCodec.MDT1_FIXED_BYTES, "full MDT1 encoded");
        ByteBuffer bf = ByteBuffer.wrap(out, 0, nFull).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDT1_MAGIC, bf.getInt(0), "magic");
        checkEq(DebugScreenCodec.MDT1_FIXED_BYTES, bf.getShort(6) & 0xFFFF, "fixed bytes");
        check(bf.getDouble(56) == 1234.5, "full camX");
        checkEq(DebugScreenCodec.SLIME_YES, bf.get(30) & 0xFF, "full slime");
        checkEq(2026, bf.getInt(360), "clock year");
        checkEq(123, bf.getShort(370) & 0xFFFF, "clock millis");

        // 2. Strict reducedDebugInfo redaction
        int nRed = DebugScreenCodec.encodeTelemetry(sampleTelemetry(), true, true, out, out.length);
        check(nRed > DebugScreenCodec.MDT1_FIXED_BYTES, "reduced MDT1 encoded");
        ByteBuffer br = ByteBuffer.wrap(out, 0, nRed).order(ByteOrder.LITTLE_ENDIAN);
        int rFlags = br.getInt(8);
        check((rFlags & DebugScreenCodec.MDT1_REDUCED_DEBUG) != 0, "REDUCED_DEBUG set");
        check((rFlags & (DebugScreenCodec.MDT1_HAS_VEHICLE | DebugScreenCodec.MDT1_SMART_CULL
            | DebugScreenCodec.MDT1_HAS_SERVER_CHUNK | DebugScreenCodec.MDT1_HAS_LOCAL_DIFFICULTY
            | DebugScreenCodec.MDT1_HAS_SPAWN_STATE | DebugScreenCodec.MDT1_HAS_SOUND_CHANNELS)) == 0,
            "sensitive flags cleared");
        checkEq(144, br.getInt(12), "fps preserved");
        checkEq(0, br.get(28) & 0xFF, "clouds redacted");
        checkEq(0, br.get(29) & 0xFF, "graphics preset ord redacted");
        checkEq(DebugScreenCodec.SLIME_UNKNOWN, br.get(30) & 0xFF, "slime redacted");
        check(br.getDouble(56) == 0.0 && br.getDouble(64) == 0.0 && br.getDouble(72) == 0.0, "cam xyz redacted");
        check(br.getDouble(80) == 0.0 && br.getDouble(88) == 0.0 && br.getDouble(96) == 0.0, "veh xyz redacted");
        check(br.getFloat(104) == 0.0f && br.getFloat(108) == 0.0f, "yaw/pitch redacted");
        checkEq(2, br.get(112) & 0xFF, "chunkRelX kept");
        checkEq(0, br.get(113) & 0xFF, "chunkRelY kept");
        checkEq(4, br.get(114) & 0xFF, "chunkRelZ kept");
        for (int off = 132; off <= 168; off += 4) {
            checkEq(0, br.getInt(off), "chunks/light redacted @" + off);
        }
        checkEq(0, br.get(172) & 0xFF, "client hm mask redacted");
        checkEq(0, br.get(173) & 0xFF, "server hm mask redacted");
        checkEq(0, br.getInt(180), "client hm[1] redacted");
        checkEq(0, br.getInt(204), "server hm[1] redacted");
        check(br.getFloat(224) == 0.0f && br.getFloat(228) == 0.0f, "difficulty redacted");
        checkEq(0L, br.getLong(232), "overworldClockTime redacted");
        checkEq(0, br.getInt(248), "mobCounts[0] redacted");
        checkEq(0, br.getInt(280), "sound static redacted");
        check(br.getFloat(296) == 0.0f, "mood redacted");
        checkEq(4096L, br.getLong(304), "memMax preserved");
        br.position(DebugScreenCodec.MDT1_FIXED_BYTES);
        String[] rs = new String[15];
        for (int i = 0; i < 15; i++) rs[i] = readStr16(br);
        check("26.4.1".equals(rs[0]), "mcVersion preserved");
        check(rs[3].isEmpty(), "graphicsPreset redacted");
        check(rs[4].isEmpty(), "postEffects redacted");
        check(rs[6].isEmpty(), "dimensionId redacted");
        check(rs[7].isEmpty(), "biomeId redacted");
        check("Vulkan".equals(rs[13]), "graphicsApi preserved");

        // 3. !hasWorldRead redaction also clears chunkRel and entity counts
        int nNoWr = DebugScreenCodec.encodeTelemetry(sampleTelemetry(), false, false, out, out.length);
        ByteBuffer bw = ByteBuffer.wrap(out, 0, nNoWr).order(ByteOrder.LITTLE_ENDIAN);
        check((bw.getInt(8) & DebugScreenCodec.MDT1_WORLD_REDACTED) != 0, "WORLD_REDACTED set");
        checkEq(0, bw.get(112) & 0xFF, "chunkRelX cleared without WorldRead");
        checkEq(0, bw.getInt(244), "totalEntities cleared without WorldRead");
        check(bw.getDouble(56) == 0.0, "camX cleared without WorldRead");
    }

    private static void testEntriesSnapshot() {
        List<DebugScreenCodec.EntryGroup> list = new ArrayList<>();
        list.add(new DebugScreenCodec.EntryGroup(
            DebugScreenCodec.SIDE_LEFT, 0, "appleskin:food_stats", "Food Stats",
            List.of(), List.of(new DebugScreenCodec.Fact("Hunger", "20"))));
        list.add(new DebugScreenCodec.EntryGroup(
            DebugScreenCodec.SIDE_RIGHT, DebugScreenCodec.REC_ALLOWED_IN_REDUCED, "demo:safe", "Safe",
            List.of("ok"), List.of()));
        byte[] out = new byte[DebugScreenCodec.MDE1_MAX_BYTES];
        int n1 = DebugScreenCodec.encodeEntriesSnapshot(list, false, out, out.length);
        ByteBuffer b1 = ByteBuffer.wrap(out, 0, n1).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDE1_MAGIC, b1.getInt(0), "MDE1 magic");
        checkEq(2, b1.getInt(8), "both entries when not reduced");

        int n2 = DebugScreenCodec.encodeEntriesSnapshot(list, true, out, out.length);
        ByteBuffer b2 = ByteBuffer.wrap(out, 0, n2).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDE1_HDR_REDUCED_DEBUG, b2.getShort(6) & 0xFFFF, "MDE1 reduced flag");
        checkEq(1, b2.getInt(8), "only ALLOWED_IN_REDUCED kept");
    }

    private static void testTargetAndRedaction() {
        DebugScreenCodec.TargetState blk = new DebugScreenCodec.TargetState(
            1, 63, -2, "minecraft:grass_block",
            List.of(new DebugScreenCodec.StateProp("snowy", "false", DebugScreenCodec.PROP_FALSE)),
            List.of("minecraft:dirt", "minecraft:mineable/shovel"));
        DebugScreenCodec.TargetEntity ent = new DebugScreenCodec.TargetEntity("minecraft:cow", List.of());
        byte[] out = new byte[DebugScreenCodec.MDG1_MAX_BYTES];
        // Strict invariant: returns 0 under reducedDebugInfo!
        checkEq(0, DebugScreenCodec.encodeTarget(true, blk, null, ent, out, out.length), "MDG1 empty under reduced");
        checkEq(0, DebugScreenCodec.encodeTarget(false, null, null, null, out, out.length), "MDG1 empty when miss");
        int n = DebugScreenCodec.encodeTarget(false, blk, null, ent, out, out.length);
        check(n > 8, "MDG1 encoded");
        ByteBuffer bb = ByteBuffer.wrap(out, 0, n).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(DebugScreenCodec.MDG1_MAGIC, bb.getInt(0), "MDG1 magic");
        checkEq(DebugScreenCodec.MDG1_HAS_BLOCK | DebugScreenCodec.MDG1_HAS_ENTITY, bb.getShort(6) & 0xFFFF, "MDG1 flags");
    }

    private static void testChatInputCodec() {
        checkEq(213, DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, "SYNC_OP_CHAT_INPUT_GET");
        checkEq(214, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET, "SYNC_OP_CHAT_INPUT_SET");
        checkEq(256, HudBridgeCodec.CHAT_INPUT_MAX_CHARS, "CHAT_INPUT_MAX_CHARS");
        checkEq(768, HudBridgeCodec.CHAT_INPUT_MAX_BYTES, "CHAT_INPUT_MAX_BYTES");
        checkEq(12, HudBridgeCodec.CHAT_INPUT_HDR_BYTES, "CHAT_INPUT_HDR_BYTES");
        checkEq(780, HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES, "CHAT_INPUT_MAX_WIRE_BYTES");

        // Validation: ASCII, BMP 3-byte, surrogate pairs, disallowed chars, unpaired surrogates.
        check(HudBridgeCodec.isValidChatInput(""), "empty valid");
        check(HudBridgeCodec.isValidChatInput("a".repeat(256)), "256 ascii valid");
        check(!HudBridgeCodec.isValidChatInput("a".repeat(257)), "257 ascii rejected");
        String bmp256 = "\u4E2D".repeat(256);
        check(HudBridgeCodec.isValidChatInput(bmp256), "256 bmp valid");
        check(!HudBridgeCodec.isValidChatInput(bmp256 + "a"), "257 bmp rejected");
        String emoji128 = "\uD83D\uDE00".repeat(128);
        check(HudBridgeCodec.isValidChatInput(emoji128), "128 emoji (256 utf16) valid");
        check(!HudBridgeCodec.isValidChatInput(emoji128 + "!"), "128 emoji + 1 rejected");
        check(!HudBridgeCodec.isValidChatInput(null), "null rejected");
        check(!HudBridgeCodec.isValidChatInput("a\nb"), "newline rejected");
        check(!HudBridgeCodec.isValidChatInput("a\rb"), "cr rejected");
        check(!HudBridgeCodec.isValidChatInput("a\tb"), "tab rejected");
        check(!HudBridgeCodec.isValidChatInput("a\0b"), "nul rejected");
        check(!HudBridgeCodec.isValidChatInput("a\u007Fb"), "del rejected");
        check(!HudBridgeCodec.isValidChatInput("a\u00A7b"), "section sign rejected");
        check(!HudBridgeCodec.isValidChatInput("a\uD83Db"), "lone high surrogate rejected");
        check(!HudBridgeCodec.isValidChatInput("a\uDE00b"), "lone low surrogate rejected");

        byte[] badUtf8 = new byte[] { (byte) 0xC3, (byte) 0x28 };
        check(HudBridgeCodec.decodeChatInputText(badUtf8, 0, badUtf8.length) == null, "malformed utf8 rejected");
        byte[] bmpBytes = bmp256.getBytes(StandardCharsets.UTF_8);
        checkEq(768, bmpBytes.length, "bmp256 768 bytes");
        check(bmp256.equals(HudBridgeCodec.decodeChatInputText(bmpBytes, 0, bmpBytes.length)), "bmp256 decode");
        check(HudBridgeCodec.decodeChatInputText(new byte[769], 0, 769) == null, "769 bytes rejected");

        // UTF-16 <-> UTF-8 cursor conversions on "a" + U+00E9 + U+4E2D + U+1F600 + "z".
        // UTF-16 indices: a=0, e=1, cjk=2, hi=3, lo=4, z=5, end=6
        // UTF-8 offsets:  a=0, e=1..3, cjk=3..6, emoji=6..10, z=10..11, end=11
        String mixed = "a\u00E9\u4E2D\uD83D\uDE00z";
        byte[] mb = mixed.getBytes(StandardCharsets.UTF_8);
        checkEq(11, mb.length, "mixed utf8 len");
        checkEq(0, HudBridgeCodec.utf16ToUtf8Cursor(mixed, -5), "u16 -5 -> 0");
        checkEq(0, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 0), "u16 0 -> 0");
        checkEq(1, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 1), "u16 1 -> 1");
        checkEq(3, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 2), "u16 2 -> 3");
        checkEq(6, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 3), "u16 3 -> 6");
        checkEq(6, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 4), "u16 4 mid-surrogate -> 6");
        checkEq(10, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 5), "u16 5 -> 10");
        checkEq(11, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 6), "u16 6 -> 11");
        checkEq(11, HudBridgeCodec.utf16ToUtf8Cursor(mixed, 99), "u16 99 -> 11");

        checkEq(0, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 0L), "u8 0 -> 0");
        checkEq(1, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 1L), "u8 1 -> 1");
        checkEq(1, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 2L), "u8 2 mid -> 1");
        checkEq(2, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 3L), "u8 3 -> 2");
        checkEq(2, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 5L), "u8 5 mid -> 2");
        checkEq(3, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 6L), "u8 6 -> 3");
        checkEq(3, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 9L), "u8 9 mid -> 3");
        checkEq(5, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 10L), "u8 10 -> 5");
        checkEq(6, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 11L), "u8 11 -> 6");
        checkEq(6, HudBridgeCodec.utf8ToUtf16Cursor(mb, 0, mb.length, 0xFFFF_FFFFL), "u8 max -> 6");

        // Wire encoding.
        byte[] out = new byte[HudBridgeCodec.CHAT_INPUT_MAX_WIRE_BYTES];
        checkEq(-1, HudBridgeCodec.encodeChatInput(out, 11, false, null, 0), "short closed buf");
        checkEq(12, HudBridgeCodec.encodeChatInput(out, out.length, false, "x", 1), "closed len");
        checkEq(0, out[0], "closed present=0");
        checkEq(23, HudBridgeCodec.encodeChatInput(out, out.length, true, mixed, 4), "open mixed len");
        ByteBuffer bb = ByteBuffer.wrap(out, 0, 23).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(1, out[0], "open present=1");
        checkEq(0, out[1] | out[2] | out[3], "open pad=0");
        checkEq(6, bb.getInt(4), "open cursor=6");
        checkEq(11, bb.getInt(8), "open text_len=11");
        check(mixed.equals(new String(out, 12, 11, StandardCharsets.UTF_8)), "open text");
        checkEq(-1, HudBridgeCodec.encodeChatInput(out, 22, true, mixed, 4), "short open buf");
        checkEq(12, HudBridgeCodec.encodeChatInput(out, out.length, true, "a\uD83D", 1), "unpaired surrogate -> closed");
        checkEq(0, out[0], "unpaired surrogate present=0");
        checkEq(12, HudBridgeCodec.encodeChatInput(out, out.length, true, "a".repeat(257), 0), "over 256 -> closed");
        checkEq(0, out[0], "over 256 present=0");
        checkEq(780, HudBridgeCodec.encodeChatInput(out, out.length, true, bmp256, 256), "max 780 B");
    }
}
