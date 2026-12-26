package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraMatricesSnapshot;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ScreenMetaCodec.ScreenFrame;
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

    private static void testPlayerOpenMenuTracker() {
        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        byte[] out = new byte[PlayerOpsCodec.PLAYER_OPEN_MENU_RESP_BYTES];

        // Unknown player with no vanilla menu returns closed (menuSeq = 0).
        check(ops.encodeTrackedOpenMenu(10, false, 0, 0, out, out.length) == 28, "initial closed len");
        check(PlayerOpsCodec.le16(out, 0) == 0 && PlayerOpsCodec.le32(out, 8) == 0, "initial closed seq=0");

        // Two players track independent vanilla menus, positions, gens, and menuSeqs.
        ops.recordVanillaMenuOpen(10, 3, true, -1, 12, 64, -8);
        ops.recordVanillaMenuOpen(20, 4, false, 0, 99, 99, 99);
        check(ops.encodeTrackedOpenMenu(10, true, 3, 0, out, out.length) == 28, "p10 open len");
        check(PlayerOpsCodec.le16(out, 0) == 3, "p10 vanilla+has_pos");
        check(PlayerOpsCodec.le16(out, 2) == 3, "p10 cid");
        check(PlayerOpsCodec.le32(out, 4) == 1, "p10 gen=1");
        check(PlayerOpsCodec.le32(out, 8) == 1, "p10 seq=1");
        check(PlayerOpsCodec.le32(out, 12) == -1 && PlayerOpsCodec.le32(out, 16) == 12
            && PlayerOpsCodec.le32(out, 20) == 64 && PlayerOpsCodec.le32(out, 24) == -8, "p10 pos");

        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 open len");
        check(PlayerOpsCodec.le16(out, 0) == PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN, "p20 no pos");
        check(PlayerOpsCodec.le32(out, 16) == 0 && PlayerOpsCodec.le32(out, 20) == 0, "p20 pos zeroed");

        // Closing p10 clears vanillaOpen and bumps menuSeq without affecting p20.
        ops.recordMenuClosed(10);
        check(ops.encodeTrackedOpenMenu(10, false, 0, 0, out, out.length) == 28, "p10 closed len");
        check(PlayerOpsCodec.le16(out, 0) == 0 && PlayerOpsCodec.le32(out, 8) == 2, "p10 closed seq=2");
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 still open");
        check(PlayerOpsCodec.le16(out, 0) == 1 && PlayerOpsCodec.le32(out, 8) == 1, "p20 seq untouched");

        // Re-opening p10 increments vanillaGen and menuSeq; untracked live container falls back cleanly.
        ops.recordVanillaMenuOpen(10, 3, true, 0, 1, 2, 3);
        check(ops.encodeTrackedOpenMenu(10, true, 3, 0, out, out.length) == 28, "p10 reopen len");
        check(PlayerOpsCodec.le32(out, 4) == 2 && PlayerOpsCodec.le32(out, 8) == 3, "p10 gen=2 seq=3");
        check(ops.encodeTrackedOpenMenu(10, true, 99, 1, out, out.length) == 28, "untracked cid len");
        check(PlayerOpsCodec.le16(out, 0) == 1 && PlayerOpsCodec.le16(out, 2) == 99
            && PlayerOpsCodec.le32(out, 12) == 1, "untracked cid fallback");

        // Closing a mod screen counts on once, and a late answer about an older screen changes nothing.
        int first = ops.recordScreenOpened(20);
        int second = ops.recordScreenOpened(20);
        check(first != 0 && second != 0 && first != second, "screen tokens differ");
        ops.onScreenClosed(20, first);
        ops.onScreenClosed(20, 0);
        ops.onScreenClosed(99, second);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 after stale close len");
        check(PlayerOpsCodec.le32(out, 8) == 1, "stale screen close ignored");
        ops.onScreenClosed(20, second);
        ops.onScreenClosed(20, second);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 after close len");
        check(PlayerOpsCodec.le16(out, 0) == 1 && PlayerOpsCodec.le32(out, 8) == 2, "screen close counts on once and keeps the container");

        // Expired screen-handshake encoding reports the next sequence without mutating OpenMenuEntry.
        int third = ops.recordScreenOpened(20);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, true, out, out.length) == 28, "p20 expired preview len");
        check(PlayerOpsCodec.le32(out, 8) == 3, "expired screen preview bumps seq");
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, false, out, out.length) == 28, "p20 still unmutated len");
        check(PlayerOpsCodec.le32(out, 8) == 2, "expired screen preview is strictly read-only");
        ops.onScreenClosed(20, third);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, false, out, out.length) == 28, "p20 after third close len");
        check(PlayerOpsCodec.le32(out, 8) == 3, "token preserved after read-only preview");

        long ownerHash = Xxh64.hash("extendeddrawers");
        ScreenFrame open = new ScreenFrame(true, second, 0xFEFF, -1, 0x1234_5678_9ABCL, ownerHash);
        byte[] openBytes = open.encode();
        check(openBytes.length == 36 && open.equals(ScreenFrame.decode(openBytes)), "MSC1 v2 open round-trips");
        ScreenFrame openZero = new ScreenFrame(true, second, 0, 0, 0L, 0L);
        check(openZero.equals(ScreenFrame.decode(openZero.encode())), "MSC1 v2 open screenId 0 round-trips");
        ScreenFrame closed = new ScreenFrame(false, second, 0, 0, 0L, 0L);
        check(closed.equals(ScreenFrame.decode(closed.encode())), "MSC1 v2 close round-trips");
        ScreenFrame hello = new ScreenFrame(false, 0, 0, 0, 0L, 0L);
        check(hello.equals(ScreenFrame.decode(hello.encode())), "MSC1 v2 hello round-trips");
        check(ScreenFrame.decode(null) == null && ScreenFrame.decode(new byte[36]) == null, "MSC1 needs its magic");
        byte[] legacyV1 = java.util.Arrays.copyOf(openBytes, 28);
        legacyV1[4] = 1;
        check(ScreenFrame.decode(legacyV1) == null, "MSC1 legacy 28B v1 frame rejected");
        check(ScreenFrame.decode(java.util.Arrays.copyOf(openBytes, 35)) == null, "MSC1 short frame rejected");
        check(ScreenFrame.decode(java.util.Arrays.copyOf(openBytes, 37)) == null, "MSC1 long frame rejected");
        check(ScreenFrame.decode(new ScreenFrame(true, 0, 5, 0, 0L, ownerHash).encode()) == null, "MSC1 open needs a token");
        for (int reserved : new int[] {0xFF00, 0xFF01, 0xFF02, 0xFFFF}) {
            check(ScreenFrame.decode(new ScreenFrame(true, second, reserved, 0, 0L, ownerHash).encode()) == null,
                "MSC1 reserved screenId " + reserved + " rejected");
        }
        check(ScreenFrame.decode(new ScreenFrame(false, second, 1, 0, 0L, 0L).encode()) == null, "MSC1 close screenId rejected");
        check(ScreenFrame.decode(new ScreenFrame(false, second, 0, 1, 0L, 0L).encode()) == null, "MSC1 close dim rejected");
        check(ScreenFrame.decode(new ScreenFrame(false, second, 0, 0, 1L, 0L).encode()) == null, "MSC1 close pos rejected");
        check(ScreenFrame.decode(new ScreenFrame(false, second, 0, 0, 0L, ownerHash).encode()) == null, "MSC1 close ownerModHash rejected");
        for (int at : new int[] {4, 5, 6, 14, 15}) {
            byte[] bad = open.encode();
            bad[at] = 3;
            check(ScreenFrame.decode(bad) == null, "MSC1 bad byte " + at + " rejected");
        }
        byte[] badV1 = open.encode();
        badV1[4] = 1;
        check(ScreenFrame.decode(badV1) == null, "MSC1 36B v1 version rejected");

        // SUB_SCREEN 32-byte command decoding and validation (including owner_mod_hash).
        byte[] subCmd = new byte[PlayerOpsCodec.SCREEN_CMD_BYTES];
        PlayerOpsCodec.putLe16(subCmd, 0, PlayerOpsCodec.SUB_SCREEN);
        PlayerOpsCodec.putLe16(subCmd, 2, 1);
        PlayerOpsCodec.putLe32(subCmd, 4, 70_008);
        PlayerOpsCodec.putLe16(subCmd, 8, 0x4501);
        PlayerOpsCodec.putLe32(subCmd, 12, -1);
        PlayerOpsCodec.putLe64(subCmd, 16, 0x1234_5678_9ABCL);
        PlayerOpsCodec.putLe64(subCmd, 24, ownerHash);
        check(new ScreenFrame(true, second, 0x4501, -1, 0x1234_5678_9ABCL, ownerHash)
            .equals(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, subCmd.length, second)), "SUB_SCREEN open decodes ownerModHash");
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, 24, second) == null, "SUB_SCREEN 24B rejected");
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 1, subCmd.length, second) == null, "SUB_SCREEN oob offset rejected");
        check(Mc264PlayerOps.decodeScreenCommand(2, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN bad flags rejected");
        PlayerOpsCodec.putLe16(subCmd, 10, 1);
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN non-zero pad rejected");
        PlayerOpsCodec.putLe16(subCmd, 10, 0);
        PlayerOpsCodec.putLe16(subCmd, 8, 0xFF01);
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN 0xFF01 rejected");
        byte[] subClose = new byte[PlayerOpsCodec.SCREEN_CMD_BYTES];
        check(new ScreenFrame(false, 0, 0, 0, 0L, 0L)
            .equals(Mc264PlayerOps.decodeScreenCommand(0, subClose, 0, subClose.length, second)), "SUB_SCREEN close decodes");
        PlayerOpsCodec.putLe64(subClose, 24, ownerHash);
        check(Mc264PlayerOps.decodeScreenCommand(0, subClose, 0, subClose.length, 0) == null, "SUB_SCREEN close ownerModHash rejected");
        // Bytecode contract (avoids Mc264ScreenHooks.<clinit> on compile-only MARROW_MC264_CP).
        check(methodReferences("com/marrow/mc264/Mc264ScreenHooks.class", "isBlockedForServerScreen",
            "com/marrow/mc264/MarrowPackConsentScreen",
            "net/minecraft/client/gui/screens/DisconnectedScreen",
            "isProtectedScreen",
            "isAllowOverMenuScreen"), "isBlockedForServerScreen guards consent, disconnect, protected, and menu screens");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "applyServerScreen",
            "isBlockedForServerScreen", "hasParent"), "applyServerScreen checks blocked and parented screens");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "applyOpenScreen",
            "isBlockedForServerScreen"), "applyOpenScreen re-checks blocked screens");

        // onWorldLoad clears all tracked entries; handleSyncCall rejects null server.
        ops.onWorldLoad();
        check(ops.encodeTrackedOpenMenu(10, false, 0, 0, out, out.length) == 28, "post worldLoad len");
        check(PlayerOpsCodec.le32(out, 8) == 0, "post worldLoad seq=0");
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_OPEN_MENU, new byte[4], 4, out, out.length) == -1,
            "null server rejected");
    }

    private static boolean methodReferences(String resource, String methodName, String... expected) {
        try (java.io.InputStream in = Mc264PillarKPwTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().equalsString(methodName)) {
                    continue;
                }
                mm.code().ifPresent(code -> {
                    for (java.lang.classfile.CodeElement el : code) {
                        if (el instanceof java.lang.classfile.instruction.TypeCheckInstruction tc) {
                            seen.add(tc.type().asInternalName());
                        } else if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            seen.add(inv.name().stringValue());
                        } else if (el instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                            seen.add(fi.name().stringValue());
                        }
                    }
                });
            }
            for (String want : expected) {
                if (!seen.contains(want)) {
                    return false;
                }
            }
            return true;
        } catch (java.io.IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    private static void testPlayerSetGameMode() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE == 33, "SYNC_OP_PLAYER_SET_GAME_MODE == 33");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE), "in player sync op range");
        // GameType.<clinit> touches Component.translatable -> ExtraCodecs -> StringEscapeUtils (runtime CP).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            check(Mc264PlayerOps.gameTypeForCode(0) == net.minecraft.world.level.GameType.SURVIVAL, "mode 0 -> SURVIVAL");
            check(Mc264PlayerOps.gameTypeForCode(1) == net.minecraft.world.level.GameType.CREATIVE, "mode 1 -> CREATIVE");
            check(Mc264PlayerOps.gameTypeForCode(2) == net.minecraft.world.level.GameType.ADVENTURE, "mode 2 -> ADVENTURE");
            check(Mc264PlayerOps.gameTypeForCode(3) == net.minecraft.world.level.GameType.SPECTATOR, "mode 3 -> SPECTATOR");
            check(net.minecraft.world.level.GameType.SURVIVAL.getId() == 0, "SURVIVAL id 0");
            check(net.minecraft.world.level.GameType.CREATIVE.getId() == 1, "CREATIVE id 1");
            check(net.minecraft.world.level.GameType.ADVENTURE.getId() == 2, "ADVENTURE id 2");
            check(net.minecraft.world.level.GameType.SPECTATOR.getId() == 3, "SPECTATOR id 3");
            check(!Mc264PlayerOps.applyPlayerSetGameMode(null, net.minecraft.world.level.GameType.ADVENTURE),
                "applyPlayerSetGameMode rejects null player");
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 4, 5, 127, 255, Integer.MAX_VALUE }) {
            check(Mc264PlayerOps.gameTypeForCode(bad) == null, "invalid mode rejected: " + bad);
        }

        byte[] req = new byte[PlayerOpsCodec.PLAYER_SET_GAME_MODE_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        req[4] = 2;
        byte[] out = new byte[4];
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, null, 5, out, 1) == -1, "null in rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 4, out, 1) == -1, "short inLen rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, new byte[6], 6, out, 1) == -1, "long inLen rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, new byte[4], 5, out, 1) == -1, "short backing in rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, null, 1) == -1, "null out rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, out, 0) == -1, "zero outCap rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, new byte[0], 1) == -1, "empty out rejected");

        out[0] = 9;
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, out, 1) == 1, "null server returns 1B");
        check(out[0] == 0, "null server returns false");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE, req, 5, out, 1) == -1,
            "handleSyncCall rejects null server");

        check(!Mc264PlayerOps.applyPlayerSetGameMode(null, null),
            "applyPlayerSetGameMode rejects null player and mode");

        // Bytecode contract against Mc264PlayerOps and real Minecraft 26.4.1 ServerPlayer.
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerSetGameMode"),
            "handleSyncCall routes SYNC_OP_PLAYER_SET_GAME_MODE on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerSetGameMode",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen",
            "gameTypeForCode", "applyPlayerSetGameMode", "publishServerPlayerVitals"),
            "syncPlayerSetGameMode enforces thread, stop, chunkgen guards and republishes vitals");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "gameTypeForCode",
            "SURVIVAL", "CREATIVE", "ADVENTURE", "SPECTATOR"),
            "gameTypeForCode maps all four GameType constants");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerSetGameMode",
            "isRemoved", "connection", "isSyntheticPlayer", "getGameModeForPlayer", "setGameMode"),
            "applyPlayerSetGameMode checks removed/synthetic/current mode and calls ServerPlayer.setGameMode");
        check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "setGameMode",
            "(Lnet/minecraft/world/level/GameType;)Z"),
            "26.4.1 ServerPlayer.setGameMode(GameType)Z present");
        check(hasMethod("net/minecraft/server/level/ServerPlayerGameMode.class", "getGameModeForPlayer",
            "()Lnet/minecraft/world/level/GameType;"),
            "26.4.1 ServerPlayerGameMode.getGameModeForPlayer()GameType present");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "publishServerPlayerVitals",
            "isSyntheticPlayer", "isEntityMirrorActive", "publishPlayerVitals"),
            "publishServerPlayerVitals guards synthetic/mirror-active and delegates to publishPlayerVitals");
    }

    private static boolean hasMethod(String resource, String methodName, String descriptor) {
        try (java.io.InputStream in = Mc264PillarKPwTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.methodName().equalsString(methodName) && mm.methodType().equalsString(descriptor)) {
                    return true;
                }
            }
            return false;
        } catch (java.io.IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    public static void main(String[] args) {
        testPlayerTeamCodecAndFormatting();
        testCameraMatricesAndEffects();
        testMouseKeybindAndVisualFlags();
        testPlayerOpenMenuTracker();
        testPlayerSetGameMode();
        System.out.println("[Mc264PillarKPwTest] PASS (" + checks + " checks)");
    }
}