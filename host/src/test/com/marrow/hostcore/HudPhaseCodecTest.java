package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Unit tests for {@link HudPhaseCodec} ({@code MHB1}, {@code MHC1}, {@code MHP1},
 * {@code SoundSource} flag decoding, local {@code CMD_CHAT} flags, RGBA-to-ARGB, and PNG IHDR).
 */
public final class HudPhaseCodecTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    public static void main(String[] args) {
        testColorAndFlags();
        testPhaseContextCodec();
        testHudBarsCodec();
        testStreamValidation();
        testPngDimensions();
        System.out.println("[HudPhaseCodecTest] PASS (" + checks + " checks)");
    }

    private static void testColorAndFlags() {
        checkEq(0xFF112233, HudPhaseCodec.rgbaToArgb(0x112233FF), "rgbaToArgb opaque");
        checkEq(0x80ABCDEF, HudPhaseCodec.rgbaToArgb(0xABCDEF80), "rgbaToArgb translucent");
        checkEq(0x00000000, HudPhaseCodec.rgbaToArgb(0x00000000), "rgbaToArgb zero");

        // Legacy CMD_SOUND flags preserved.
        checkEq(4, HudPhaseCodec.decodeSoundSourceOrdinal(0), "legacy default -> BLOCKS(4)");
        checkEq(10, HudPhaseCodec.decodeSoundSourceOrdinal(HostAbi.SOUND_UI_2D), "legacy UI_2D -> UI(10)");
        checkEq(7, HudPhaseCodec.decodeSoundSourceOrdinal(HostAbi.SOUND_SRC_PLAYERS), "legacy PLAYERS -> 7");

        // Explicit SOUND_HAS_SOURCE overrides SOUND_UI_2D so relative 2D sounds can use PLAYERS/MASTER/etc.
        for (int ord = 0; ord < HudPhaseCodec.SOUND_SOURCE_COUNT; ord++) {
            int fl = HostAbi.SOUND_HAS_SOURCE | HostAbi.SOUND_UI_2D | (ord << HostAbi.SOUND_SOURCE_SHIFT);
            checkEq(ord, HudPhaseCodec.decodeSoundSourceOrdinal(fl), "explicit source " + ord);
        }
        int badFl = HostAbi.SOUND_HAS_SOURCE | (11 << HostAbi.SOUND_SOURCE_SHIFT);
        checkEq(-1, HudPhaseCodec.decodeSoundSourceOrdinal(badFl), "source 11 rejected");
        int badFl15 = HostAbi.SOUND_HAS_SOURCE | (15 << HostAbi.SOUND_SOURCE_SHIFT);
        checkEq(-1, HudPhaseCodec.decodeSoundSourceOrdinal(badFl15), "source 15 rejected");

        // Local CMD_CHAT flags never collide with 0 (player chat) or 1 (server broadcast).
        check(!HudPhaseCodec.isLocalChatCommand(0), "flags=0 not local");
        check(!HudPhaseCodec.isLocalChatCommand(1), "flags=1 not local");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(0), "kind(0) = -1");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(1), "kind(1) = -1");
        checkEq(HudPhaseCodec.CLIENT_MSG_SYSTEM, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL), "system");
        checkEq(HudPhaseCodec.CLIENT_MSG_DEBUG, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | 1), "debug");
        checkEq(HudPhaseCodec.CLIENT_MSG_ACTIONBAR, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | 2), "actionbar");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | 3), "kind 3 rejected");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | 0x0100), "reserved bit rejected");

        // Local JSON CMD_CHAT flag (MSG_FLAG_JSON = 0x40) never collides with CHAT_FLAG_LOCAL or kind mask.
        checkEq(0x40, HudPhaseCodec.CHAT_FLAG_LOCAL_JSON, "CHAT_FLAG_LOCAL_JSON == 0x40");
        checkEq(0, HudPhaseCodec.CHAT_FLAG_LOCAL_JSON & HostAbi.CHAT_FLAG_LOCAL, "no collision with CHAT_FLAG_LOCAL");
        checkEq(0, HudPhaseCodec.CHAT_FLAG_LOCAL_JSON & HostAbi.CHAT_LOCAL_KIND_MASK, "no collision with kind mask");
        checkEq(PlayerOpsCodec.MSG_MAX_BYTES, HudPhaseCodec.CLIENT_MSG_JSON_MAX_BYTES, "JSON max matches server 4096");
        checkEq(4096, HudPhaseCodec.CLIENT_MSG_JSON_MAX_BYTES, "JSON max == 4096");
        checkEq(16, PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH, "JSON max depth == 16");
        checkEq(256, PlayerOpsCodec.JSON_COMPONENT_MAX_NODES, "JSON max nodes == 256");
        check(!HudPhaseCodec.isLocalChatCommand(HudPhaseCodec.CHAT_FLAG_LOCAL_JSON), "JSON bit alone not local");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HudPhaseCodec.CHAT_FLAG_LOCAL_JSON), "JSON bit alone rejected");
        check(!HudPhaseCodec.isLocalChatJson(HudPhaseCodec.CHAT_FLAG_LOCAL_JSON), "isLocalChatJson rejects missing local bit");
        check(!HudPhaseCodec.isLocalChatJson(HostAbi.CHAT_FLAG_LOCAL), "plain system is not JSON");
        checkEq(1024, HudPhaseCodec.maxLocalChatBytes(HostAbi.CHAT_FLAG_LOCAL), "plain max 1024");
        for (int k = 0; k < HudPhaseCodec.CLIENT_MSG_KIND_COUNT; k++) {
            int jfl = HostAbi.CHAT_FLAG_LOCAL | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON | k;
            check(HudPhaseCodec.isLocalChatCommand(jfl), "json local cmd kind " + k);
            checkEq(k, HudPhaseCodec.decodeLocalChatKind(jfl), "json decode kind " + k);
            check(HudPhaseCodec.isLocalChatJson(jfl), "isLocalChatJson kind " + k);
            checkEq(4096, HudPhaseCodec.maxLocalChatBytes(jfl), "json max 4096 kind " + k);
        }
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON | 3), "json kind 3 rejected");
        check(!HudPhaseCodec.isLocalChatJson(HostAbi.CHAT_FLAG_LOCAL | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON | 3), "isLocalChatJson kind 3 rejected");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | 0x20), "bit 5 rejected");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | 0x80), "MSG_FLAG_TRANSLATABLE rejected");
        checkEq(-1, HudPhaseCodec.decodeLocalChatKind(HostAbi.CHAT_FLAG_LOCAL | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON | 0x80), "JSON+TRANSLATABLE rejected");
        check(!HudPhaseCodec.isLocalChatJson(HostAbi.CHAT_FLAG_LOCAL | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON | 0x0100), "isLocalChatJson reserved bit rejected");

        // Inset clamping.
        checkEq(0, HudPhaseCodec.clampInset(-50), "clamp neg");
        checkEq(0, HudPhaseCodec.clampInset(0), "clamp 0");
        checkEq(24, HudPhaseCodec.clampInset(24), "clamp 24");
        checkEq(2048, HudPhaseCodec.clampInset(9999), "clamp max");

        // HUD_SUPPRESS_* bits 0..15 are pairwise disjoint and exactly fill SUPPRESS_VALID_MASK.
        int[] suppressBits = {
            HudPhaseCodec.SUPPRESS_DEBUG_TEXT,
            HudPhaseCodec.SUPPRESS_DEBUG_CROSSHAIR,
            HudPhaseCodec.SUPPRESS_BOSSBAR,
            HudPhaseCodec.SUPPRESS_SIDEBAR,
            HudPhaseCodec.SUPPRESS_TEXTURE_OVERLAY,
            HudPhaseCodec.SUPPRESS_CROSSHAIR,
            HudPhaseCodec.SUPPRESS_HOTBAR,
            HudPhaseCodec.SUPPRESS_ALL_VANILLA,
            HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS,
            HudPhaseCodec.SUPPRESS_HEALTH,
            HudPhaseCodec.SUPPRESS_ARMOR,
            HudPhaseCodec.SUPPRESS_FOOD,
            HudPhaseCodec.SUPPRESS_AIR,
            HudPhaseCodec.SUPPRESS_VEHICLE_HEALTH,
            HudPhaseCodec.SUPPRESS_XP,
            HudPhaseCodec.SUPPRESS_ATTACK_INDICATOR,
        };
        int combined = 0;
        for (int i = 0; i < suppressBits.length; i++) {
            checkEq(1 << i, suppressBits[i], "SUPPRESS bit " + i);
            checkEq(0, combined & suppressBits[i], "SUPPRESS bit " + i + " disjoint");
            combined |= suppressBits[i];
        }
        checkEq(0xFFFF, combined, "SUPPRESS bits 0..15 == 0xFFFF");
        checkEq(combined, HudPhaseCodec.SUPPRESS_VALID_MASK, "SUPPRESS_VALID_MASK exact");
        checkEq(0, HudPhaseCodec.SUPPRESS_VALID_MASK & (1 << 16), "bit 16 excluded");
    }

    private static void testPhaseContextCodec() {
        byte[] buf = new byte[HudPhaseCodec.HUD_PHASE_CONTEXT_BYTES];
        check(!HudPhaseCodec.encodePhaseContext(new byte[55], 0, 0, 0, 640, 360, 1, 0, 0, 0, -1, 20, 20, 0, 0, 20f, 0f),
            "short buf rejected");
        check(HudPhaseCodec.encodePhaseContext(buf, 0, HudPhaseCodec.PHASE_CONTAINER_WIDGETS, 0, 640, 360, 1, 100, 50, 0, -1, 20, 20, 0, 0, 20f, 0f),
            "PHASE_CONTAINER_WIDGETS accepted");
        check(!HudPhaseCodec.encodePhaseContext(buf, 0, HudPhaseCodec.PHASE_COUNT, 0, 640, 360, 1, 0, 0, 0, -1, 20, 20, 0, 0, 20f, 0f),
            "invalid phase rejected");
        check(!HudPhaseCodec.encodePhaseContext(buf, 0, 0, 0x04, 640, 360, 1, 0, 0, 0, -1, 20, 20, 0, 0, 20f, 0f),
            "invalid flag rejected");
        check(HudPhaseCodec.encodePhaseContext(
            buf, 0, HudPhaseCodec.PHASE_PRE_FOOD,
            HudPhaseCodec.PHASE_FLAG_BLINKING | HudPhaseCodec.PHASE_FLAG_HARDCORE,
            640, 360, 1234, 411, 321, 10, 3, 18, 20, 4, 0, 24.0f, 0.5f), "encode ok");
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(HudPhaseCodec.PHASE_PRE_FOOD, bb.get(0) & 0xFF, "phase");
        checkEq(3, bb.get(1) & 0xFF, "flags");
        checkEq(0, bb.getShort(2) & 0xFFFF, "reserved");
        checkEq(640, bb.getInt(4), "gw");
        checkEq(360, bb.getInt(8), "gh");
        checkEq(1234, bb.getInt(12), "guiTicks");
        checkEq(411, bb.getInt(16), "x");
        checkEq(321, bb.getInt(20), "y");
        checkEq(10, bb.getInt(24), "rowHeight");
        checkEq(3, bb.getInt(28), "regen");
        checkEq(18, bb.getInt(32), "health");
        checkEq(20, bb.getInt(36), "displayHealth");
        checkEq(4, bb.getInt(40), "absorption");
        checkEq(0, bb.getInt(44), "vehHearts");
        check(bb.getFloat(48) == 24.0f, "maxHealth");
        check(bb.getFloat(52) == 0.5f, "partialTick");
    }

    private static void testHudBarsCodec() {
        byte[] buf = new byte[HudPhaseCodec.HUD_BARS_INFO_BYTES];
        checkEq(1 << 14, HudPhaseCodec.BAR_FLAG_BELOW_NAME, "BAR_FLAG_BELOW_NAME bit 14");
        checkEq((1 << 15) - 1, HudPhaseCodec.BAR_FLAG_MASK, "BAR_FLAG_MASK 15 bits");
        check(!HudPhaseCodec.encodeHudBars(buf, 0, 1 << 15, 0, 640, 360, 2, 0, 0, 0, 0, 10, -1, 20, 20, 0, 20f, 0, 0, 0, 0, 0, 0, 0, 1f, 1, 1, 0L),
            "bit 15 flag rejected");
        check(!HudPhaseCodec.encodeHudBars(buf, 0, 1 << 20, 0, 640, 360, 2, 0, 0, 0, 0, 10, -1, 20, 20, 0, 20f, 0, 0, 0, 0, 0, 0, 0, 1f, 1, 1, 0L),
            "bad flags rejected");
        check(!HudPhaseCodec.encodeHudBars(buf, 0, 0, 0, 640, 360, 2, 0, 0, 0, 0, 10, -1, 20, 20, 0, 20f, 0, 0, 0, 0, 0, 0, 0, 1f, 2, 1, 0L),
            "bad mainArm rejected");
        check(!HudPhaseCodec.encodeHudBars(buf, 0, 0, 0, 640, 360, 2, 0, 0, 0, 0, 10, -1, 20, 20, 0, 20f, 0, 0, 0, 0, 0, 0, 0, 1f, 1, 3, 0L),
            "bad attackIndicator rejected");
        int flags = HudPhaseCodec.BAR_FLAG_HEALTH_VISIBLE | HudPhaseCodec.BAR_FLAG_CAMERA_IS_PLAYER
            | HudPhaseCodec.BAR_FLAG_CHAT_OPEN | HudPhaseCodec.BAR_FLAG_PAUSED | HudPhaseCodec.BAR_FLAG_BELOW_NAME;
        check(HudPhaseCodec.encodeHudBars(
            buf, 0, flags, 77, 1147, 480, 3, 482, 458, 482, 441, 10, -1,
            15, 19, 2, 20.0f, 482, 431, 12, 664, 441, 431, 10,
            2.5f, HudPhaseCodec.MAIN_ARM_LEFT, HudPhaseCodec.ATTACK_INDICATOR_HOTBAR, 42L), "encode bars ok");
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(flags, bb.getInt(0), "flags");
        checkEq(77, bb.getInt(4), "guiTicks");
        checkEq(1147, bb.getInt(8), "gw");
        checkEq(3, bb.getInt(16), "guiScale");
        checkEq(10, bb.getInt(84), "vehHearts");
        check(bb.getFloat(88) == 1.0f, "attackStrength clamped to 1.0");
        checkEq(HudPhaseCodec.MAIN_ARM_LEFT, bb.get(92) & 0xFF, "mainArm");
        checkEq(HudPhaseCodec.ATTACK_INDICATOR_HOTBAR, bb.get(93) & 0xFF, "attackIndicator");
        checkEq(0, bb.getShort(94) & 0xFFFF, "reserved");
        checkEq(42L, bb.getLong(96), "camEntityId");
    }

    private static void testStreamValidation() {
        byte[] text = "Hello".getBytes(StandardCharsets.UTF_8);
        byte[] id = "minecraft:diamond_helmet".getBytes(StandardCharsets.UTF_8);
        int total = HudPhaseCodec.CMD_FILL_BYTES
            + HudPhaseCodec.CMD_SPRITE_BYTES
            + (HudPhaseCodec.CMD_TEXT_HDR_BYTES + text.length)
            + (HudPhaseCodec.CMD_ITEM_HDR_BYTES + id.length)
            + HudPhaseCodec.CMD_PUSH_CLIP_BYTES
            + HudPhaseCodec.CMD_POP_CLIP_BYTES;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        int p = 0;
        bb.put(p, (byte) HudPhaseCodec.CMD_FILL); bb.putInt(p + 4, HudPhaseCodec.CMD_FILL_BYTES); p += HudPhaseCodec.CMD_FILL_BYTES;
        bb.put(p, (byte) HudPhaseCodec.CMD_SPRITE); bb.put(p + 1, (byte) 0x0F); bb.putInt(p + 4, HudPhaseCodec.CMD_SPRITE_BYTES); p += HudPhaseCodec.CMD_SPRITE_BYTES;
        bb.put(p, (byte) HudPhaseCodec.CMD_TEXT); bb.putInt(p + 4, HudPhaseCodec.CMD_TEXT_HDR_BYTES + text.length); bb.putInt(p + 24, text.length);
        System.arraycopy(text, 0, buf, p + 28, text.length); p += HudPhaseCodec.CMD_TEXT_HDR_BYTES + text.length;
        bb.put(p, (byte) HudPhaseCodec.CMD_ITEM); bb.putInt(p + 4, HudPhaseCodec.CMD_ITEM_HDR_BYTES + id.length); bb.putInt(p + 52, id.length);
        System.arraycopy(id, 0, buf, p + 56, id.length); p += HudPhaseCodec.CMD_ITEM_HDR_BYTES + id.length;
        bb.put(p, (byte) HudPhaseCodec.CMD_PUSH_CLIP); bb.putInt(p + 4, HudPhaseCodec.CMD_PUSH_CLIP_BYTES); p += HudPhaseCodec.CMD_PUSH_CLIP_BYTES;
        bb.put(p, (byte) HudPhaseCodec.CMD_POP_CLIP); bb.putInt(p + 4, HudPhaseCodec.CMD_POP_CLIP_BYTES); p += HudPhaseCodec.CMD_POP_CLIP_BYTES;

        checkEq(6, HudPhaseCodec.validateStream(buf, p, 6), "valid 6-cmd stream");
        checkEq(-1, HudPhaseCodec.validateStream(buf, p, 5), "count mismatch rejected");
        checkEq(-1, HudPhaseCodec.validateStream(buf, p - 1, 6), "truncated stream rejected");
        // Reserved sprite transform bit rejected.
        buf[HudPhaseCodec.CMD_FILL_BYTES + 1] = 0x10;
        checkEq(-1, HudPhaseCodec.validateStream(buf, p, 6), "bad sprite transform rejected");
        buf[HudPhaseCodec.CMD_FILL_BYTES + 1] = 0x01;
        // Non-zero header pad rejected.
        buf[2] = 1;
        checkEq(-1, HudPhaseCodec.validateStream(buf, p, 6), "non-zero pad rejected");
        buf[2] = 0;
        // Unknown kind rejected.
        buf[0] = 99;
        checkEq(-1, HudPhaseCodec.validateStream(buf, p, 6), "unknown kind rejected");

        // CMD_PLAYER_HEAD, CMD_PUSH_POSE, CMD_POP_POSE, CMD_ITEM_EX validation.
        byte[] ext = new byte[256];
        java.nio.ByteBuffer eb = java.nio.ByteBuffer.wrap(ext).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int ep = 0;
        eb.put(ep, (byte) HudPhaseCodec.CMD_PUSH_POSE); eb.putInt(ep + 4, HudPhaseCodec.CMD_PUSH_POSE_BYTES); ep += HudPhaseCodec.CMD_PUSH_POSE_BYTES;
        int headOff = ep;
        eb.put(ep, (byte) HudPhaseCodec.CMD_PLAYER_HEAD); eb.put(ep + 1, (byte) HudPhaseCodec.PLAYER_HEAD_FLAG_MASK); eb.putInt(ep + 4, HudPhaseCodec.CMD_PLAYER_HEAD_BYTES); ep += HudPhaseCodec.CMD_PLAYER_HEAD_BYTES;
        int itemOff = ep;
        eb.put(ep, (byte) HudPhaseCodec.CMD_ITEM_EX); eb.put(ep + 1, (byte) HudPhaseCodec.ITEM_EX_FLAG_MASK); eb.putInt(ep + 4, HudPhaseCodec.CMD_ITEM_EX_HDR_BYTES + id.length); eb.putInt(ep + 52, id.length); eb.putInt(ep + 56, 0xFFFF_FF80);
        System.arraycopy(id, 0, ext, ep + 60, id.length); ep += HudPhaseCodec.CMD_ITEM_EX_HDR_BYTES + id.length;
        eb.put(ep, (byte) HudPhaseCodec.CMD_POP_POSE); eb.putInt(ep + 4, HudPhaseCodec.CMD_POP_POSE_BYTES); ep += HudPhaseCodec.CMD_POP_POSE_BYTES;
        checkEq(4, HudPhaseCodec.validateStream(ext, ep, 4), "valid 4-cmd ext stream");
        ext[1] = 1;
        checkEq(-1, HudPhaseCodec.validateStream(ext, ep, 4), "push_pose non-zero flags rejected");
        ext[1] = 0;
        ext[headOff + 1] = 0x08;
        checkEq(-1, HudPhaseCodec.validateStream(ext, ep, 4), "player_head bad flag rejected");
        ext[headOff + 1] = 0x01;
        ext[itemOff + 1] = 0x20;
        checkEq(-1, HudPhaseCodec.validateStream(ext, ep, 4), "item_ex bad flag rejected");
        checkEq(0x8080_8080, HudPhaseCodec.rgbaToPremultipliedArgb(0xFFFF_FF80), "premul half white");
        checkEq(0x8080_0000, HudPhaseCodec.rgbaToPremultipliedArgb(0xFF00_0080), "premul half red");
    }

    private static void testPngDimensions() {
        byte[] hdr = new byte[] {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 'I', 'H', 'D', 'R',
            0, 0, 0, (byte) 182,
            0, 0, 0, 22
        };
        long dims = HudPhaseCodec.readPngDimensions(hdr, hdr.length);
        checkEq(182, dims >>> 32, "png width 182");
        checkEq(22, (int) dims, "png height 22");
        checkEq(0L, HudPhaseCodec.readPngDimensions(hdr, 23), "short png rejected");
        hdr[1] = 'X';
        checkEq(0L, HudPhaseCodec.readPngDimensions(hdr, 24), "bad sig rejected");
    }
}
