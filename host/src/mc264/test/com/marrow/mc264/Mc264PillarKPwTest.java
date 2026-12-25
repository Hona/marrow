package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraMatricesSnapshot;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import net.minecraft.ChatFormatting;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraEntityRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.joml.Matrix4f;

/** Unit tests for Pillar K PR 1 (teams, MHP1 head/pose/item_ex, camera matrices, mouse keybind, visual raycast flags). */
public final class Mc264PillarKPwTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarKPwTest] FAIL: " + msg);
        }
    }

    private static void testPlayerTeamCodecAndFormatting() {
        MutableComponent comp = Component.literal("[A] ")
            .withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA).withBold(true))
            .append(Component.literal("Steve").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x123456)).withBold(false)));
        String encoded = Mc264Teams.encodeFormatted(comp, 256);
        check(encoded.startsWith("\u00A7b\u00A7l[A] "), "opening legacy color+bold emitted: " + encoded);
        check(encoded.contains("\u00A7#123456Steve"), "hex color emitted: " + encoded);
        Component reparsed = Mc264HudPhases.parseFormattedText(encoded, false, false);
        check("[A] Steve".equals(reparsed.getString()), "round-trip plain text matches: " + reparsed.getString());

        byte[] buf = new byte[PlayerOpsCodec.PLAYER_TEAM_MAX_BYTES];
        int flags = PlayerOpsCodec.PLAYER_TEAM_FLAG_ONLINE
            | PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_TEAM
            | PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_COLOR
            | PlayerOpsCodec.PLAYER_TEAM_FLAG_ALLOW_FRIENDLY_FIRE;
        long th = Xxh64.hash("aqua");
        int n = PlayerOpsCodec.encodePlayerTeam(buf, 0, buf.length, th, 0xFF55_FFFF, flags, "aqua", "\u00A7b[A] ", "", encoded);
        check(n > PlayerOpsCodec.PLAYER_TEAM_HDR_BYTES && n <= PlayerOpsCodec.PLAYER_TEAM_MAX_BYTES, "encoded len valid: " + n);
        check(PlayerOpsCodec.le64(buf, 0) == th, "team_name_hash");
        check(PlayerOpsCodec.le32(buf, 8) == 0x0055_FFFF, "color_rgb masked to 24-bit");
        check(PlayerOpsCodec.le32(buf, 12) == flags, "flags");

        // UTF-8 boundary-safe truncation on 3-byte codepoints (128 / 3 = 42 -> 126 bytes, not 128).
        String many = "\u2605".repeat(80);
        int nt = PlayerOpsCodec.encodePlayerTeam(buf, 0, buf.length, th, 0, PlayerOpsCodec.PLAYER_TEAM_FLAG_ONLINE | PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_TEAM, many, "", "", "");
        int nlen = (buf[16] & 0xFF) | ((buf[17] & 0xFF) << 8);
        check(nlen == 126 && nt == 24 + 126, "UTF-8 boundary clamp 126, got " + nlen);
        String decoded = new String(buf, 24, nlen, StandardCharsets.UTF_8);
        check(decoded.length() == 42 && decoded.indexOf('\uFFFD') < 0, "no split UTF-8 codepoint");

        // Unknown flags and undersized buffer rejected; nil UUID returns 0.
        check(PlayerOpsCodec.encodePlayerTeam(buf, 0, buf.length, 0, 0, 1 << 8, "", "", "", "") == -1, "bad flags rejected");
        check(PlayerOpsCodec.encodePlayerTeam(buf, 0, 16, 0, 0, 1, "", "", "", "") == -1, "short cap rejected");
        check(Mc264Teams.handleSyncCall(null, null, new byte[16], 16, buf, buf.length) == 0, "nil UUID returns 0");
    }

    private static void testCameraMatricesAndEffects() {
        float[] v = new float[16];
        float[] p = new float[16];
        v[0] = v[5] = v[10] = v[15] = 1.0f;
        p[0] = 1.5f;
        p[5] = 2.0f;
        p[10] = -1.0f;
        p[15] = 1.0f;
        byte[] buf = new byte[LodBridgeCodec.MGM1_CAMERA_MATRICES_BYTES];
        int flags = LodBridgeCodec.CAM_MAT_VALID | LodBridgeCodec.CAM_MAT_HAS_BOB | LodBridgeCodec.CAM_MAT_HAS_WARP;
        int n = LodBridgeCodec.encodeCameraMatrices(buf, 0, 12.5, 64.62, -9.25, v, p, 0.75f, flags);
        check(n == 168, "encodeCameraMatrices returns 168");
        CameraMatricesSnapshot snap = LodBridgeCodec.decodeCameraMatrices(buf, 0, 168);
        check(snap != null, "decodeCameraMatrices succeeds");
        check(snap.camX() == 12.5 && snap.camY() == 64.62 && snap.camZ() == -9.25, "camPos");
        check(snap.proj()[0] == 1.5f && snap.view()[5] == 1.0f, "matrices");
        check(snap.partialTick() == 0.75f && snap.flags() == flags, "pt and flags");

        p[2] = Float.NaN;
        check(LodBridgeCodec.encodeCameraMatrices(buf, 0, 0, 0, 0, v, p, 0, 1) == -1, "NaN rejected");
        p[2] = 0.0f;
        check(LodBridgeCodec.encodeCameraMatrices(buf, 0, 0, 0, 0, v, p, 0, 0x80) == -1, "bad flags rejected");

        // Bob & portal warp helpers report whether they mutated proj (requires runtime CP for OptionsRenderState).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            Matrix4f m = new Matrix4f();
            CameraEntityRenderState ent = new CameraEntityRenderState();
            OptionsRenderState opts = new OptionsRenderState();
            opts.bobView = true;
            ent.isPlayer = true;
            ent.bob = 0.1f;
            ent.backwardsInterpolatedWalkDistance = 0.25f;
            check(RenderpearlTerrainAccel.applyEntityCameraEffects(m, ent, opts), "bobView applied");
            PlayerRenderState prs = new PlayerRenderState();
            opts.screenEffectScale = 1.0f;
            prs.portalEffectIntensity = 0.5f;
            prs.spinningEffectAngle = 30.0f;
            check(RenderpearlTerrainAccel.applyPortalWarp(m, prs, opts), "portal warp applied");
            prs.portalEffectIntensity = 0.0f;
            prs.nauseaEffectIntensity = 0.0f;
            check(!RenderpearlTerrainAccel.applyPortalWarp(m, prs, opts), "zero warp skipped");
        }
    }

    private static void testMouseKeybindAndVisualFlags() {
        McntDefs.KeybindDef kb = new McntDefs.KeybindDef(0, "pingwheel:ping_location", 1L, "pingwheel", 5, 0, McntDefs.KEYCTX_INGAME, McntDefs.KEYTYPE_MOUSE);
        check(kb.keyType() == McntDefs.KEYTYPE_MOUSE && kb.defaultKey() == 5, "Mouse 5 KeybindDef");
        boolean threw0 = false;
        try { new McntDefs.KeybindDef(0, "a:b", 1L, "c", 0, 0, 0, McntDefs.KEYTYPE_MOUSE); } catch (IllegalArgumentException e) { threw0 = true; }
        check(threw0, "mouse button 0 rejected");
        boolean threw33 = false;
        try { new McntDefs.KeybindDef(0, "a:b", 1L, "c", 33, 0, 0, McntDefs.KEYTYPE_MOUSE); } catch (IllegalArgumentException e) { threw33 = true; }
        check(threw33, "mouse button 33 rejected");
        boolean threwType = false;
        try { new McntDefs.KeybindDef(0, "a:b", 1L, "c", 5, 0, 0, 2); } catch (IllegalArgumentException e) { threwType = true; }
        check(threwType, "keyType 2 rejected");

        // BlockFacts visual bits are strictly disjoint from BLOCK_SOLID_RENDER (24) and BLOCK_AIR (25).
        int vis = BlockFactsCodec.BLOCK_VISUAL_EMPTY | BlockFactsCodec.BLOCK_VISUAL_OUTLINE;
        int prev = BlockFactsCodec.BLOCK_SOLID_RENDER | BlockFactsCodec.BLOCK_AIR | BlockFactsCodec.BLOCK_CONNECT_EXCEPTION;
        check(BlockFactsCodec.BLOCK_VISUAL_EMPTY == (1 << 26), "BLOCK_VISUAL_EMPTY == 1<<26");
        check(BlockFactsCodec.BLOCK_VISUAL_OUTLINE == (1 << 27), "BLOCK_VISUAL_OUTLINE == 1<<27");
        check((vis & prev) == 0, "visual bits disjoint from existing bits");

        // Premultiplied alpha conversion.
        check(HudPhaseCodec.rgbaToPremultipliedArgb(0xFFFF_FFFF) == 0xFFFF_FFFF, "opaque white");
        check(HudPhaseCodec.rgbaToPremultipliedArgb(0xFF00_0000) == 0, "transparent");
        check(HudPhaseCodec.rgbaToPremultipliedArgb(0xFFFF_FF80) == 0x8080_8080, "half-alpha white premul");
        Mc264HudPhases.onGuiRenderStateReset();
    }

    public static void main(String[] args) {
        testPlayerTeamCodecAndFormatting();
        testCameraMatricesAndEffects();
        testMouseKeybindAndVisualFlags();
        System.out.println("[Mc264PillarKPwTest] PASS (" + checks + " checks)");
    }
}