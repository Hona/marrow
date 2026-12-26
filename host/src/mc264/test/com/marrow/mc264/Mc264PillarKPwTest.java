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

    private static void testPlayerUseBlock() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK == 35, "SYNC_OP_PLAYER_USE_BLOCK == 35");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES == 21, "PLAYER_USE_BLOCK_REQ_BYTES == 21");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES == 1, "PLAYER_USE_BLOCK_RESP_BYTES == 1");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH == 4, "PLAYER_USE_BLOCK_MAX_DEPTH == 4");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK), "in player sync op range");

        // Direction.<clinit> loads commons-lang3 (absent on the 18-jar compile-only CP).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            net.minecraft.core.Direction[] expected = {
                net.minecraft.core.Direction.DOWN,
                net.minecraft.core.Direction.UP,
                net.minecraft.core.Direction.NORTH,
                net.minecraft.core.Direction.SOUTH,
                net.minecraft.core.Direction.WEST,
                net.minecraft.core.Direction.EAST,
            };
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(-12, 64, 105);
            for (int f = 0; f < expected.length; f++) {
                net.minecraft.core.Direction d = Mc264PlayerOps.directionForFace(f);
                check(d == expected[f], "face " + f + " -> " + expected[f]);
                check(d.get3DDataValue() == f, "3D data value " + f);
                net.minecraft.world.phys.BlockHitResult hit = Mc264PlayerOps.faceCenterHit(pos, d);
                check(hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK, "hit type BLOCK " + f);
                check(hit.getDirection() == d, "hit dir " + f);
                check(hit.getBlockPos().equals(pos), "hit pos " + f);
                check(!hit.isInside(), "hit not inside " + f);
                net.minecraft.world.phys.Vec3 loc = hit.getLocation();
                check(loc.x == pos.getX() + 0.5d + d.getStepX() * 0.5d, "hit x " + f);
                check(loc.y == pos.getY() + 0.5d + d.getStepY() * 0.5d, "hit y " + f);
                check(loc.z == pos.getZ() + 0.5d + d.getStepZ() * 0.5d, "hit z " + f);
            }
            check(!Mc264PlayerOps.applyPlayerUseBlock(null, null, null, null, pos, net.minecraft.core.Direction.UP),
                "applyPlayerUseBlock rejects null player/level");
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 6, 7, 127, 255, Integer.MAX_VALUE }) {
            check(Mc264PlayerOps.directionForFace(bad) == null, "invalid face rejected: " + bad);
        }

        byte[] req = new byte[PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        PlayerOpsCodec.putLe32(req, 4, -1);
        PlayerOpsCodec.putLe32(req, 8, -12);
        PlayerOpsCodec.putLe32(req, 12, 64);
        PlayerOpsCodec.putLe32(req, 16, 105);
        req[20] = 2;
        byte[] out = new byte[4];
        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, null, 21, out, 1) == -1, "null in rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 20, out, 1) == -1, "short inLen rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, new byte[22], 22, out, 1) == -1, "long inLen rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, new byte[20], 21, out, 1) == -1, "short backing in rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, null, 1) == -1, "null out rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, out, 0) == -1, "zero outCap rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, new byte[0], 1) == -1, "empty out rejected");

        out[0] = 9;
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, out, 1) == 1, "null server returns 1B");
        check(out[0] == 0, "null server returns false");
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK, req, 21, out, 1) == -1,
            "handleSyncCall rejects null server");
        check(!Mc264PlayerOps.applyPlayerUseBlock(null, ops, null, null, null, null),
            "applyPlayerUseBlock rejects all-null args");
        check(!Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, null),
            "runGuardedPlayerUseBlock rejects null action");

        // Bounded re-entrancy guard (depth 4) + pendingUseItemOn save/restore + exception safety.
        int[] entered = new int[1];
        int[] maxSeen = new int[1];
        boolean[] overflowBlocked = new boolean[1];
        java.util.function.BooleanSupplier[] rec = new java.util.function.BooleanSupplier[1];
        rec[0] = () -> {
            entered[0]++;
            int d = Mc264PlayerOps.localUseBlockDepth();
            if (d > maxSeen[0]) {
                maxSeen[0] = d;
            }
            ops.beginUseItemOn(100 + d, d, d, 64, d);
            boolean inner = Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, rec[0]);
            if (d == PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH) {
                overflowBlocked[0] = !inner;
            }
            ops.endUseItemOn();
            return true;
        };
        ops.beginUseItemOn(7, 0, 1, 64, 2);
        check(Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, rec[0]), "outer guarded call succeeds");
        check(entered[0] == PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH, "entered exactly MAX_DEPTH times");
        check(maxSeen[0] == PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH, "max depth == MAX_DEPTH");
        check(overflowBlocked[0], "5th nested call returns false without entering");
        check(Mc264PlayerOps.localUseBlockDepth() == 0, "depth restored to 0");
        check(ops.hasPendingUseItemOn(7, 0, 1, 64, 2), "outer pendingUseItemOn restored after nested endUseItemOn");

        // Sibling call succeeds after return, and thrown exception still restores depth and hint.
        check(Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> true), "sibling call succeeds");
        boolean threw = false;
        try {
            Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> {
                ops.beginUseItemOn(99, 1, 9, 9, 9);
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expectedEx) {
            threw = true;
        }
        check(threw, "exception propagates");
        check(Mc264PlayerOps.localUseBlockDepth() == 0, "depth restored after exception");
        check(ops.hasPendingUseItemOn(7, 0, 1, 64, 2), "outer pendingUseItemOn restored after exception");
        ops.endUseItemOn();
        check(!ops.isPendingUseItemOnValid(), "pendingUseItemOn cleared");
        check(Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> {
            ops.beginUseItemOn(8, 0, 3, 4, 5);
            return true;
        }), "guarded call with no outer hint succeeds");
        check(!ops.isPendingUseItemOnValid(), "no outer hint stays cleared after return");

        // Bytecode contract against Mc264PlayerOps and real Minecraft 26.4.1 classes.
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerUseBlock"),
            "handleSyncCall routes SYNC_OP_PLAYER_USE_BLOCK on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerUseBlock",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen",
            "directionForFace", "levelForDim", "applyPlayerUseBlock"),
            "syncPlayerUseBlock enforces thread, stop, chunkgen, face, and dim guards");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "directionForFace",
            "DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST"),
            "directionForFace maps all six Direction constants");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerUseBlock",
            "isRemoved", "isAlive", "connection", "hasDisconnected", "isSyntheticPlayer",
            "level", "isInWorldBounds", "getWorldBorder", "isWithinBounds", "hasChunk",
            "mayInteract", "isWithinBlockInteractionRange", "isSpectator",
            "net/minecraft/world/level/block/Portal", "getMenuProvider", "runGuardedPlayerUseBlock"),
            "applyPlayerUseBlock enforces all player, dim, bounds, border, chunk, reach, spectator, and guard checks");
        check(hasMethod("net/minecraft/server/level/ServerPlayerGameMode.class", "useItemOn",
            "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"),
            "26.4.1 ServerPlayerGameMode.useItemOn descriptor present");
        check(hasMethod("net/minecraft/world/entity/player/Player.class", "isWithinBlockInteractionRange",
            "(Lnet/minecraft/core/BlockPos;D)Z"),
            "26.4.1 Player.isWithinBlockInteractionRange(BlockPos, double)Z present");
        check(hasMethod("net/minecraft/server/level/ServerLevel.class", "mayInteract",
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)Z"),
            "26.4.1 ServerLevel.mayInteract(Entity, BlockPos)Z present");
        check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "hasDisconnected", "()Z"),
            "26.4.1 ServerPlayer.hasDisconnected()Z present");
        check(hasMethod("net/minecraft/world/InteractionResult.class", "consumesAction", "()Z"),
            "26.4.1 InteractionResult.consumesAction()Z present");
        check(hasMethod("net/minecraft/world/level/Level.class", "isInWorldBounds",
            "(Lnet/minecraft/core/BlockPos;)Z"),
            "26.4.1 Level.isInWorldBounds(BlockPos)Z present");
        check(hasMethod("net/minecraft/world/level/border/WorldBorder.class", "isWithinBounds",
            "(Lnet/minecraft/core/BlockPos;)Z"),
            "26.4.1 WorldBorder.isWithinBounds(BlockPos)Z present");
    }

    private static void testPlayerRespawn() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN == 36, "SYNC_OP_PLAYER_RESPAWN == 36");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN), "respawn in player sync op range");

        byte[] req = new byte[PlayerOpsCodec.PLAYER_RESPAWN_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        byte[] out = new byte[PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES];
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, null, 4, out, 25) == -1, "respawn null in rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 3, out, 25) == -1, "respawn short inLen rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, new byte[5], 5, out, 25) == -1, "respawn long inLen rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, new byte[3], 4, out, 25) == -1, "respawn short backing in rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, null, 25) == -1, "respawn null out rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, out, 24) == -1, "respawn short outCap rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, new byte[24], 25) == -1, "respawn short backing out rejected");

        out[0] = 0x77;
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, out, 25) == 0, "respawn null server returns 0");
        check(out[0] == 0x77, "respawn null server leaves out untouched");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN, req, 4, out, 25) == -1,
            "handleSyncCall rejects null server for respawn");

        check(Mc264PlayerOps.encodePlayerRespawnConfig(null, out, 25) == 0, "null RespawnConfig returns 0");
        check(Mc264PlayerOps.encodePlayerRespawnConfig(null, null, 25) == 0, "null RespawnConfig and out returns 0");

        // Level.<clinit> touches ExtraCodecs (StringEscapeUtils) and BuiltInRegistries (requires Bootstrap + slf4j).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && Mc264PillarKPwTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") != null) {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            // Direct encoding against real Minecraft 26.4.1 RespawnConfig / RespawnData / Level keys.
            net.minecraft.world.level.storage.LevelData.RespawnData rdNether =
                net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.NETHER,
                    new net.minecraft.core.BlockPos(10, 64, -20),
                    90.5f,
                    -15.25f
                );
            net.minecraft.server.level.ServerPlayer.RespawnConfig cfgNether =
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdNether, true);
            check(Mc264PlayerOps.encodePlayerRespawnConfig(cfgNether, out, 25) == 25, "encode nether respawn");
            check(PlayerOpsCodec.le32(out, 0) == -1, "nether dim == -1");
            check(PlayerOpsCodec.le32(out, 4) == 10, "respawn x == 10");
            check(PlayerOpsCodec.le32(out, 8) == 64, "respawn y == 64");
            check(PlayerOpsCodec.le32(out, 12) == -20, "respawn z == -20");
            check(Float.intBitsToFloat(PlayerOpsCodec.le32(out, 16)) == 90.5f, "respawn yaw == 90.5");
            check(Float.intBitsToFloat(PlayerOpsCodec.le32(out, 20)) == -15.25f, "respawn pitch == -15.25");
            check(out[24] == 1, "respawn forced == 1");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(cfgNether, out, 24) == 0, "encode short outCap returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(cfgNether, out, 64) == 25, "encode clamps outCap to out.length");

            net.minecraft.world.level.storage.LevelData.RespawnData rdOw =
                net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.OVERWORLD,
                    new net.minecraft.core.BlockPos(-5, 70, 12),
                    0.0f,
                    0.0f
                );
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdOw, false), out, 25) == 25,
                "encode overworld respawn");
            check(PlayerOpsCodec.le32(out, 0) == 0, "overworld dim == 0");
            check(out[24] == 0, "respawn forced == 0");

            net.minecraft.world.level.storage.LevelData.RespawnData rdEnd =
                net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.END,
                    new net.minecraft.core.BlockPos(0, 50, 0),
                    180.0f,
                    45.0f
                );
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdEnd, true), out, 25) == 25,
                "encode end respawn");
            check(PlayerOpsCodec.le32(out, 0) == 1, "end dim == 1");

            // Null nested fields and non-finite angles return 0 (no silent Overworld fallback).
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(null, false), out, 25) == 0,
                "null respawnData returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(null, 0f, 0f), false), out, 25) == 0,
                "null globalPos returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        new net.minecraft.core.GlobalPos(null, new net.minecraft.core.BlockPos(1, 2, 3)), 0f, 0f),
                    false), out, 25) == 0,
                "null dimension returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        new net.minecraft.core.GlobalPos(net.minecraft.world.level.Level.OVERWORLD, null), 0f, 0f),
                    false), out, 25) == 0,
                "null pos returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        net.minecraft.core.GlobalPos.of(net.minecraft.world.level.Level.OVERWORLD,
                            new net.minecraft.core.BlockPos(1, 2, 3)), Float.NaN, 0f),
                    false), out, 25) == 0,
                "NaN yaw returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        net.minecraft.core.GlobalPos.of(net.minecraft.world.level.Level.OVERWORLD,
                            new net.minecraft.core.BlockPos(1, 2, 3)), 0f, Float.POSITIVE_INFINITY),
                    false), out, 25) == 0,
                "Inf pitch returns 0");
        }

        // Bytecode contract against Mc264PlayerOps and real Minecraft 26.4.1 classes (no chunk loading).
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerRespawn"),
            "handleSyncCall routes SYNC_OP_PLAYER_RESPAWN on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerRespawn",
            "isSameThread", "isServerStoppingOrStopped", "getPlayerList", "findPlayerByMcId",
            "isRemoved", "isSyntheticPlayer", "getRespawnConfig", "respawnData", "globalPos",
            "dimension", "identifier", "getLevel", "encodePlayerRespawnConfig"),
            "syncPlayerRespawn enforces thread/stop/player/dimension guards");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "encodePlayerRespawnConfig",
            "respawnData", "globalPos", "dimension", "identifier", "pos", "yaw", "pitch",
            "isFinite", "dimensionId", "forced", "encodePlayerRespawn"),
            "encodePlayerRespawnConfig reads all RespawnConfig fields");
        for (String forbidden : new String[] {
            "findRespawnPositionAndUseSpawnBlock", "findRespawnAndUseSpawnBlock",
            "getChunk", "getChunkNow", "getBlockState"
        }) {
            check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerRespawn", forbidden),
                "syncPlayerRespawn must not call " + forbidden);
            check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "encodePlayerRespawnConfig", forbidden),
                "encodePlayerRespawnConfig must not call " + forbidden);
        }
        check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "getRespawnConfig",
            "()Lnet/minecraft/server/level/ServerPlayer$RespawnConfig;"),
            "26.4.1 ServerPlayer.getRespawnConfig present");
        check(hasMethod("net/minecraft/server/level/ServerPlayer$RespawnConfig.class", "respawnData",
            "()Lnet/minecraft/world/level/storage/LevelData$RespawnData;"),
            "26.4.1 RespawnConfig.respawnData present");
        check(hasMethod("net/minecraft/server/level/ServerPlayer$RespawnConfig.class", "forced", "()Z"),
            "26.4.1 RespawnConfig.forced present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "globalPos",
            "()Lnet/minecraft/core/GlobalPos;"),
            "26.4.1 RespawnData.globalPos present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "dimension",
            "()Lnet/minecraft/resources/ResourceKey;"),
            "26.4.1 RespawnData.dimension present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "pos",
            "()Lnet/minecraft/core/BlockPos;"),
            "26.4.1 RespawnData.pos present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "yaw", "()F"),
            "26.4.1 RespawnData.yaw present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "pitch", "()F"),
            "26.4.1 RespawnData.pitch present");
        check(hasMethod("net/minecraft/server/MinecraftServer.class", "getLevel",
            "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;"),
            "26.4.1 MinecraftServer.getLevel present");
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

    private static String nestedArrayJson(int depth) {
        return "[".repeat(depth) + "\"x\"" + "]".repeat(depth);
    }

    private static String flatArrayJson(int elems) {
        StringBuilder sb = new StringBuilder(elems * 3 + 2);
        sb.append('[');
        for (int i = 0; i < elems; i++) {
            if (i > 0) sb.append(',');
            sb.append("\"\"");
        }
        sb.append(']');
        return sb.toString();
    }

    private static boolean hasDiagCode(com.marrow.hostcore.HostDiagRing diag, String code) {
        for (var e : diag.snapshot()) {
            if (code.equals(e.code())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasClientJsonBootstrapDeps() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void testClientJsonMessages() {
        // Depth pre-scan handles extreme nesting without StackOverflowError and ignores brackets in strings.
        check(Mc264PlayerOps.withinJsonNestingDepth(nestedArrayJson(16), 16), "depth pre-scan allows 16");
        check(Mc264PlayerOps.withinJsonNestingDepth("[".repeat(17) + "]".repeat(17), 16), "depth pre-scan allows 17 open");
        check(!Mc264PlayerOps.withinJsonNestingDepth("[".repeat(18) + "]".repeat(18), 16), "depth pre-scan rejects 18 open");
        check(!Mc264PlayerOps.withinJsonNestingDepth("[".repeat(2048) + "]".repeat(2048), 16), "depth pre-scan rejects 2048");
        check(Mc264PlayerOps.withinJsonNestingDepth("{\"text\":\"\\\"\\\\\\\\" + "[".repeat(64) + "\"}", 16),
            "depth pre-scan ignores brackets inside escaped strings");
        check(!Mc264PlayerOps.withinJsonNestingDepth(null, 16), "depth pre-scan rejects null");

        // Server path still rejects ALL click_event/clickEvent and enforces depth/node bounds.
        String calc = "{\"text\":\"42\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"42\"}}";
        check(!Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(calc), 0),
            "server rejects copy_to_clipboard");
        check(!Mc264PlayerOps.isSafeJsonComponent(
            net.minecraft.util.StrictJsonParser.parse("{\"text\":\"42\",\"clickEvent\":{\"action\":\"copy_to_clipboard\",\"value\":\"42\"}}"), 0),
            "server rejects legacy clickEvent");
        check(Mc264PlayerOps.isSafeJsonComponent(
            net.minecraft.util.StrictJsonParser.parse("{\"text\":\"ok\",\"color\":\"green\"}"), 0),
            "server allows plain styled component");
        check(Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(nestedArrayJson(16)), 0),
            "server allows depth 16");
        check(!Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(nestedArrayJson(17)), 0),
            "server rejects depth 17");
        check(Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(flatArrayJson(255)), 0),
            "server allows 256 nodes");
        check(!Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(flatArrayJson(256)), 0),
            "server rejects 257 nodes");

        // Client pre-codec JSON validator (runs on compile-only CP in CI).
        String[] allowed = {
            calc,
            "\"hello\"",
            "[\"a\",{\"text\":\"b\"}]",
            "{\"type\":\"translatable\",\"translate\":\"calc.res\",\"fallback\":\"= %s\",\"with\":[\"x\",1,true,{\"text\":\"y\"}]}",
            "{\"translate\":\"k\",\"with\":[]}",
            "{\"type\":\"keybind\",\"keybind\":\"key.jump\"}",
            "{\"text\":\"s\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/calc 2+2\"}}",
            "{\"text\":\"p\",\"click_event\":{\"action\":\"change_page\",\"page\":1}}",
            "{\"text\":\"p\",\"click_event\":{\"action\":\"change_page\",\"page\":2147483647}}",
            "{\"text\":\"u\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://marrowmc.com/docs\"}}",
            "{\"text\":\"u\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://example.com:8080/a?b=1#c\"}}",
            "{\"text\":\"h\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"tip\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}}}",
            "{\"text\":\"e\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"name\":\"Pig\"}}",
            "{\"text\":\"e\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\",\"uuid\":[0,0,0,1]}}",
            "{\"text\":\"i\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"count\":2,\"components\":{\"minecraft:custom_data\":{\"score\":1}}}}",
            nestedArrayJson(16),
            flatArrayJson(255),
        };
        for (String ok : allowed) {
            check(Mc264PlayerOps.isSafeClientJsonComponent(net.minecraft.util.StrictJsonParser.parse(ok)),
                "client JSON allowed: " + ok);
        }

        String[] rejected = {
            "null",
            "42",
            "true",
            "[]",
            "{}",
            "{\"color\":\"red\"}",
            "{\"text\":42}",
            "{\"text\":\"a\",\"extra\":[]}",
            "{\"type\":\"text\",\"translate\":\"k\"}",
            "{\"translate\":\"k\",\"with\":[null]}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op evil\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"minecraft:notice\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"custom\",\"id\":\"minecraft:test\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\",\"extra\":\"2\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"value\":\"/hi\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/a\\nb\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/a\\u00a7cb\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":0}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":-1}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":1.5}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":1e2}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":2147483648}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"file:///etc/passwd\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"javascript:alert(1)\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"mailto:dev@example.com\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://user@example.com\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://example.com\\\\x\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://:80\"}}",
            "{\"text\":\"x\",\"clickEvent\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}",
            "{\"text\":\"x\",\"hoverEvent\":{\"action\":\"show_text\",\"value\":\"hi\"}}",
            "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_text\",\"contents\":\"hi\"}}",
            "{\"text\":\"x\",\"\\u0063lick_event\":{\"action\":\"\\u0072un_command\",\"command\":\"/op\"}}",
            "{\"text\":\"a\",\"extra\":[{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}]}",
            "[\"a\",{\"text\":\"b\",\"click_event\":{\"action\":\"open_file\",\"path\":\"x\"}}]",
            "{\"translate\":\"%s\",\"with\":[{\"text\":\"b\",\"click_event\":{\"action\":\"custom\",\"id\":\"a:b\"}}]}",
            "{\"text\":\"a\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}}}",
            "{\"text\":\"a\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"name\":{\"text\":\"b\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"a:b\"}}}}",
            "{\"text\":\"a\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"components\":{\"minecraft:custom_name\":{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}}}}",
            "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
            "{\"selector\":\"@a\"}",
            "{\"score\":{\"name\":\"@p\",\"objective\":\"kills\"}}",
            "{\"type\":\"object\",\"object\":\"player\",\"player\":\"Notch\"}",
            "{\"player\":\"Notch\"}",
            "{\"sprite\":\"minecraft:block/stone\"}",
            "{\"text\":\"a\",\"extra\":[{\"selector\":\"@e\"}]}",
            nestedArrayJson(17),
            flatArrayJson(256),
        };
        for (String bad : rejected) {
            check(!Mc264PlayerOps.isSafeClientJsonComponent(net.minecraft.util.StrictJsonParser.parse(bad)),
                "client JSON rejected: " + bad);
        }

        // handleLocalClientMessage flag/length guards with mc == null.
        int localPlain = com.marrow.hostcore.HostAbi.CHAT_FLAG_LOCAL;
        int localJson = localPlain | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON;
        byte[] sample = calc.getBytes(StandardCharsets.UTF_8);
        var diag0 = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(!Mc264HudPhases.handleLocalClientMessage(null, 0, sample, 0, sample.length, diag0),
            "flags=0 not handled as local");
        check(!Mc264HudPhases.handleLocalClientMessage(null, HudPhaseCodec.CHAT_FLAG_LOCAL_JSON, sample, 0, sample.length, diag0),
            "JSON bit without CHAT_FLAG_LOCAL not handled as local");
        check(Mc264HudPhases.handleLocalClientMessage(null, localJson, new byte[4096], 0, 4096, diag0),
            "local JSON 4096 B consumed");
        check(diag0.size() == 0, "local JSON 4096 B emits no CMD_LOCAL_MSG_BAD");

        var diagOverJson = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(Mc264HudPhases.handleLocalClientMessage(null, localJson, new byte[4097], 0, 4097, diagOverJson),
            "local JSON 4097 B consumed");
        check(hasDiagCode(diagOverJson, "CMD_LOCAL_MSG_BAD"), "local JSON 4097 B warns CMD_LOCAL_MSG_BAD");

        var diagOverPlain = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(Mc264HudPhases.handleLocalClientMessage(null, localPlain, new byte[1025], 0, 1025, diagOverPlain),
            "local plain 1025 B consumed");
        check(hasDiagCode(diagOverPlain, "CMD_LOCAL_MSG_BAD"), "local plain 1025 B warns CMD_LOCAL_MSG_BAD");

        var diagBadFlag = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(Mc264HudPhases.handleLocalClientMessage(null, localPlain | 0x80, sample, 0, sample.length, diagBadFlag),
            "local 0x80 consumed");
        check(hasDiagCode(diagBadFlag, "CMD_LOCAL_MSG_BAD"), "local 0x80 warns CMD_LOCAL_MSG_BAD");

        // Bytecode contract: shared StrictJsonParser + ComponentSerialization.CODEC, never resolves contents.
        check(methodReferences("com/marrow/mc264/Mc264HudPhases.class", "handleLocalClientMessage",
            "maxLocalChatBytes", "isLocalChatJson", "parseClientJsonComponent"),
            "handleLocalClientMessage routes JSON via parseClientJsonComponent");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseJsonComponent",
            "withinJsonNestingDepth", "parse", "isSafeClientJsonComponent", "isSafeJsonComponent",
            "CODEC", "isSafeClientComponent"),
            "parseJsonComponent enforces pre-scan, strict parse, codec, and post-codec check");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseJsonComponent", "resolve"),
            "parseJsonComponent never calls ComponentContents.resolve");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseJsonComponent", "updateForEntity"),
            "parseJsonComponent never calls ComponentUtils.updateForEntity");
        check(!methodReferences("com/marrow/mc264/Mc264HudPhases.class", "handleLocalClientMessage", "updateForEntity"),
            "handleLocalClientMessage never calls ComponentUtils.updateForEntity");
    }

    /** Isolated so compile-only MARROW_MC264_CP never initializes ComponentSerialization or Bootstrap. */
    private static final class ClientJsonBootstrapChecks {
        private ClientJsonBootstrapChecks() {}

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var regs = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            var regOps = regs.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
            var plainOps = com.mojang.serialization.JsonOps.INSTANCE;

            // Guard against new ClickEvent.Action variants landing in future MC releases.
            check(net.minecraft.network.chat.ClickEvent.Action.values().length == 8,
                "26.4.1 ClickEvent.Action has 8 variants");

            // Exact issue #1073 example on both plain JsonOps and RegistryOps.
            String calc = "{\"text\":\"42\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"42\"}}";
            for (var ops : java.util.List.of(plainOps, regOps)) {
                Component c = Mc264PlayerOps.parseClientJsonComponent(ops, calc, null);
                check(c != null && "42".equals(c.getString()), "calc example parses to 42");
                check(c != null && c.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.CopyToClipboard cp
                    && "42".equals(cp.value()), "calc example carries CopyToClipboard(42)");
            }

            // Other allowlisted click_event variants.
            Component sug = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"s\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/calc 2+2\"}}", null);
            check(sug != null && sug.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.SuggestCommand sc
                && "/calc 2+2".equals(sc.command()), "suggest_command parses");

            Component pg = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"p\",\"click_event\":{\"action\":\"change_page\",\"page\":3}}", null);
            check(pg != null && pg.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.ChangePage cp
                && cp.page() == 3, "change_page parses");

            Component url = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"docs\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://marrowmc.com/docs\"}}", null);
            check(url != null && url.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.OpenUrl ou
                && "https://marrowmc.com/docs".equals(ou.uri().toString()), "https open_url parses");

            Component httpUrl = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"docs\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://example.com:8080/x\"}}", null);
            check(httpUrl != null && httpUrl.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.OpenUrl,
                "http open_url parses");

            // Hover events, styling, translatable, keybind, extra, array, and string forms.
            Component rich = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"2+2 = \",\"color\":\"#55FF55\",\"shadow_color\":-16777216,\"extra\":["
                    + "{\"text\":\"4\",\"bold\":true,\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"4\"},"
                    + "\"hover_event\":{\"action\":\"show_text\",\"value\":\"Click to copy\"}}]}", null);
            check(rich != null && "2+2 = 4".equals(rich.getString()), "rich extra+hover parses");
            check(rich != null && rich.getSiblings().size() == 1
                && rich.getSiblings().get(0).getStyle().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowText,
                "show_text preserved");

            Component tr = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"translate\":\"calc.missing\",\"fallback\":\"ans=%s\",\"with\":[42]}", null);
            check(tr != null && "ans=42".equals(tr.getString()), "translatable fallback+with parses");

            Component kb = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"keybind\":\"key.jump\"}", null);
            check(kb != null && kb.getContents() instanceof net.minecraft.network.chat.contents.KeybindContents,
                "keybind parses");

            Component showEnt = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"pig\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\","
                    + "\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"name\":\"Pig\"}}", null);
            check(showEnt != null && showEnt.getStyle().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowEntity,
                "show_entity parses");

            Component showItem = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"gem\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"count\":2}}", null);
            check(showItem != null && showItem.getStyle().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowItem,
                "show_item parses");

            // Strict JSON & codec rejections (with diagnostics).
            String[] badInputs = {
                "",
                "{text:\"42\"}",
                "{'text':'42'}",
                "{\"text\":\"42\",}",
                "{\"text\":\"42\"} /*comment*/",
                "null",
                "null garbage",
                "{\"text\":\"x\",\"color\":\"not_a_color\"}",
                "{\"text\":\"x\",\"font\":\"BAD FONT!\"}",
                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:does_not_exist\"}}",
                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:does_not_exist\",\"uuid\":\"00000000-0000-0000-0000-000000000001\"}}",
            };
            for (String bad : badInputs) {
                var d = new com.marrow.hostcore.HostDiagRing(8, 0L);
                check(Mc264PlayerOps.parseClientJsonComponent(regOps, bad, d) == null, "parse rejects bad: " + bad);
                check(hasDiagCode(d, "CMD_LOCAL_MSG_JSON_BAD"), "bad emits CMD_LOCAL_MSG_JSON_BAD: " + bad);
            }

            String[] deniedInputs = {
                "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op evil\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"minecraft:notice\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"custom\",\"id\":\"minecraft:test\"}}",
                "{\"text\":\"x\",\"extra\":[{\"text\":\"y\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}]}",
                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"y\",\"click_event\":{\"action\":\"open_file\",\"path\":\"x\"}}}}",
                "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
                "{\"selector\":\"@a\"}",
                "{\"score\":{\"name\":\"@p\",\"objective\":\"kills\"}}",
                "{\"sprite\":\"minecraft:block/stone\"}",
                "{\"player\":\"Notch\"}",
                "[".repeat(2048) + "]".repeat(2048),
            };
            for (String denied : deniedInputs) {
                var d = new com.marrow.hostcore.HostDiagRing(8, 0L);
                check(Mc264PlayerOps.parseClientJsonComponent(regOps, denied, d) == null, "parse rejects denied");
                check(hasDiagCode(d, "CMD_LOCAL_MSG_JSON_REJECTED"), "denied emits CMD_LOCAL_MSG_JSON_REJECTED");
            }

            // Server path via shared parseJsonComponent still rejects copy_to_clipboard, allows styled text.
            check(Mc264PlayerOps.parseJsonComponent(regOps, calc, false, null, "R", "B") == null,
                "server parseJsonComponent rejects copy_to_clipboard");
            Component srvOk = Mc264PlayerOps.parseJsonComponent(regOps, "{\"text\":\"hello\",\"color\":\"green\"}", false, null, "R", "B");
            check(srvOk != null && "hello".equals(srvOk.getString()), "server parseJsonComponent allows styled text");

            // Direct post-codec isSafeClientComponent defense-in-depth checks.
            check(Mc264PlayerOps.isSafeClientComponent(
                Component.literal("ok").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.CopyToClipboard("42")))),
                "post-codec allows CopyToClipboard");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile("/etc/passwd")))),
                "post-codec rejects OpenFile");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/op")))),
                "post-codec rejects RunCommand");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.ShowDialog(null)))),
                "post-codec rejects ShowDialog");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.Custom(
                    net.minecraft.resources.Identifier.withDefaultNamespace("test"), java.util.Optional.empty())))),
                "post-codec rejects Custom");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(
                    java.net.URI.create("file:///etc/passwd"))))),
                "post-codec rejects file: OpenUrl");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(
                    java.net.URI.create("https://user@example.com"))))),
                "post-codec rejects userinfo OpenUrl");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.ChangePage(0)))),
                "post-codec rejects ChangePage(0)");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(
                    Component.literal("y").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/op"))))))),
                "post-codec rejects RunCommand inside ShowText");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.translatable("%s",
                    Component.literal("y").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile("x"))))),
                "post-codec rejects OpenFile inside TranslatableContents arg");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("a").append(
                    Component.literal("b").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.Custom(
                        net.minecraft.resources.Identifier.withDefaultNamespace("q"), java.util.Optional.empty()))))),
                "post-codec rejects Custom inside sibling");

            for (String raw : new String[] {
                "{\"score\":{\"name\":\"Steve\",\"objective\":\"kills\"}}",
                "{\"selector\":\"@a\"}",
                "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
                "{\"sprite\":\"minecraft:block/stone\"}",
            }) {
                Component decoded = net.minecraft.network.chat.ComponentSerialization.CODEC
                    .parse(regOps, net.minecraft.util.StrictJsonParser.parse(raw)).getOrThrow();
                check(!Mc264PlayerOps.isSafeClientComponent(decoded), "post-codec rejects content: " + raw);
            }
        }
    }

    public static void main(String[] args) {
        testPlayerTeamCodecAndFormatting();
        testCameraMatricesAndEffects();
        testMouseKeybindAndVisualFlags();
        testPlayerOpenMenuTracker();
        testPlayerSetGameMode();
        testPlayerUseBlock();
        testPlayerRespawn();
        testClientJsonMessages();
        boolean ranBoot = false;
        if (hasClientJsonBootstrapDeps()) {
            ClientJsonBootstrapChecks.run();
            ranBoot = true;
        }
        System.out.println("[Mc264PillarKPwTest] PASS (" + checks + " checks, clientJsonBootstrap=" + ranBoot + ")");
    }
}