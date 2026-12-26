package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.ModExportWriter;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.font.GlyphInfo;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EffectGlyph;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.CustomData;

/**
 * Unit tests for Pillar N PR 3 (GAP-EXP-04, GAP-EXP-06, GAP-EXP-07, GAP-EXP-08, and GAP-EMI-02):
 * {@link ModExportWriter}, {@link ScreenMetaCodec#FOLDER_MOD_EXPORTS}, {@link ClientMediaCodec}
 * {@code 607..609}/{@code 650..651}, {@code CAPTURE_STAGE_POST_GUI} + explicit crop rect,
 * {@link Mc264HeldCanvas}, {@link Mc264Lectern}, {@link Mc264ItemDisplay} anvil rename limit and
 * base {@link PotionContents} color overrides, {@link ItemExtras#FLAG_LECTERN_BOOK}, and
 * {@link McntExtDir} {@code MIT2} {@code max_anvil_name_len}.
 */
public final class Mc264PillarNPr3Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class",
        "io/netty/handler/codec/EncoderException.class"
    };

    private static final byte[] VALID_PNG = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x00
    };

    private static int checks;

    private Mc264PillarNPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarNPr3Test] FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("[Mc264PillarNPr3Test] FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarNPr3Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        testCodecAndCaptureRect();
        testModExportWriter();
        testScreenMetaModExports();
        testHeldAndItemFrameCanvas();
        testPotionColorOverridesAndAnvil();
        testLecternCodecAndConstants();
        if (hasBootstrapRuntimeDeps()) {
            testBootstrapDependent();
        } else {
            System.out.println("[Mc264PillarNPr3Test] NOTE: skipped Bootstrap-dependent checks (compile-only CP)");
        }
        System.out.println("[Mc264PillarNPr3Test] PASS (" + checks + " checks)");
    }

    private static void testCodecAndCaptureRect() {
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_HELD_CANVAS), "607 client");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_ITEM_FRAME_CANVAS), "608 client");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_POTION_COLOR_OVERRIDE), "609 client");
        check(!ClientMediaCodec.isClientSyncOp(612), "612 not client");
        check(!ClientMediaCodec.isClientSyncOp(650), "650 not client");
        check(ClientMediaCodec.isCommonSyncOp(ClientMediaCodec.SYNC_OP_LECTERN_GET), "650 common");
        check(ClientMediaCodec.isCommonSyncOp(ClientMediaCodec.SYNC_OP_LECTERN_SET), "651 common");
        check(!ClientMediaCodec.isCommonSyncOp(652), "652 not common");
        checkEq(39, HostQueryCodec.OP_FILES_WRITE_EXPORT, "OP_FILES_WRITE_EXPORT");

        check(ClientMediaCodec.isValidCaptureRectRequest(1, 0, 0, 0, 0, 256, 256, 0), "0,0,0,0 full rect");
        check(ClientMediaCodec.isValidCaptureRectRequest(1, 10, 20, 100, 50, 256, 256,
            ClientMediaCodec.CAPTURE_FLAG_RECT_GUI_SPACE), "gui-space rect");
        check(!ClientMediaCodec.isValidCaptureRectRequest(1, 10, 0, 0, 50, 256, 256, 0), "zero w non-zero x rejected");
        check(!ClientMediaCodec.isValidCaptureRectRequest(2, 0, 0, 0, 0, 256, 256, 0), "bad stage rejected");
        check(!ClientMediaCodec.isValidCaptureRectRequest(1, 0, 0, 20000, 10, 256, 256, 0), "huge rect rejected");

        // Top-left (10, 20, 100, 50) at guiScale=2 in 1280x720 -> fb (20, 40..140) -> bottom-up y = 720 - 140 = 580.
        int[] r1 = Mc264FrameReadback.computeCropRect(1280, 720, ClientMediaCodec.CAPTURE_CROP_RECT,
            10, 20, 100, 50, true, 2.0d);
        check(Arrays.equals(new int[] { 20, 580, 200, 100 }, r1), "gui-space bottom-up crop rect");

        // Clamped right/bottom edge in framebuffer space.
        int[] r2 = Mc264FrameReadback.computeCropRect(100, 80, ClientMediaCodec.CAPTURE_CROP_RECT,
            60, 50, 100, 100, false, 2.0d);
        check(Arrays.equals(new int[] { 60, 0, 40, 30 }, r2), "clamped fb-space crop rect");

        // (0,0,0,0) selects full framebuffer.
        int[] r3 = Mc264FrameReadback.computeCropRect(100, 80, ClientMediaCodec.CAPTURE_CROP_RECT,
            0, 0, 0, 0, true, 2.0d);
        check(Arrays.equals(new int[] { 0, 0, 100, 80 }, r3), "0,0,0,0 full");

        // Completely outside returns null.
        check(Mc264FrameReadback.computeCropRect(100, 80, ClientMediaCodec.CAPTURE_CROP_RECT,
            200, 0, 10, 10, false, 1.0d) == null, "outside rect null");
    }

    private static void testModExportWriter() throws Exception {
        ModExportWriter.resetRateLimits();
        Path tmp = Files.createTempDirectory("marrow-pn3-export-");
        Path outside = Files.createTempDirectory("marrow-pn3-outside-");
        try {
            byte[] json = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExport(tmp, "exposure", "sub/photo.png", VALID_PNG, 0, VALID_PNG.length),
                "valid png write");
            check(Arrays.equals(VALID_PNG, Files.readAllBytes(tmp.resolve("exports/exposure/sub/photo.png"))),
                "png bytes round-trip");
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExport(tmp, "exposure", "palette.json", json, 0, json.length),
                "valid json write");
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExport(tmp, "exposure", "notes.TXT", json, 0, json.length),
                "valid txt write (case-insensitive ext)");
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExport(tmp, "exposure", "table.csv", json, 0, json.length),
                "valid csv write");
            // Atomic overwrite of existing file.
            byte[] json2 = "{\"ok\":2}".getBytes(StandardCharsets.UTF_8);
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExport(tmp, "exposure", "palette.json", json2, 0, json2.length),
                "overwrite json");
            check(Arrays.equals(json2, Files.readAllBytes(tmp.resolve("exports/exposure/palette.json"))),
                "overwritten json matches");

            // Invalid paths & mod IDs.
            String[] badPaths = {
                "", "/abs.png", "a/", "../evil.png", "sub/../../evil.png", "sub/./a.png",
                "sub//a.png", "C:\\evil.png", "sub\\a.png", "a.png:stream", "a\0b.png",
                "a\nb.png", "CON.png", "prn.json", "sub/AUX/a.txt", "nul.csv", "COM1.png",
                "lpt9.txt", "conin$.txt", "sub /a.png", "sub./a.png", "a?.png", "a*.png"
            };
            for (String bp : badPaths) {
                checkEq(ModExportWriter.ERR_BAD_PATH,
                    ModExportWriter.writeExport(tmp, "exposure", bp, VALID_PNG, 0, VALID_PNG.length),
                    "reject bad path: " + bp);
            }
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeExport(tmp, "marrow", "a.json", json, 0, json.length), "reject marrow mod_id");
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeExport(tmp, "../evil", "a.json", json, 0, json.length), "reject traversal mod_id");
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeExport(tmp, "-bad", "a.json", json, 0, json.length), "reject leading dash mod_id");
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeExport(tmp, "con", "a.json", json, 0, json.length), "reject reserved mod_id");

            // Disallowed extensions & missing stem.
            for (String badExt : new String[] { "evil.jar", "evil.exe", "evil.dll", "evil.bat", "evil.ps1", "evil.html", ".png", "noext" }) {
                checkEq(ModExportWriter.ERR_BAD_EXT,
                    ModExportWriter.writeExport(tmp, "exposure", badExt, VALID_PNG, 0, VALID_PNG.length),
                    "reject bad ext: " + badExt);
            }

            // PNG magic check.
            checkEq(ModExportWriter.ERR_BAD_MAGIC,
                ModExportWriter.writeExport(tmp, "exposure", "fake.png", json, 0, json.length),
                "reject fake png");

            // 4 MiB limit (exact 4 MiB OK, 4 MiB + 1 rejected).
            byte[] over = new byte[ModExportWriter.MAX_FILE_BYTES + 1];
            checkEq(ModExportWriter.ERR_TOO_LARGE,
                ModExportWriter.writeExport(tmp, "exposure", "big.txt", over, 0, over.length),
                "reject > 4 MiB");

            // HostQueryCodec encoding + dedicated server allows .json and rejects .png.
            byte[] mBytes = "exposure".getBytes(StandardCharsets.UTF_8);
            byte[] pBytes = "hq.json".getBytes(StandardCharsets.UTF_8);
            ByteBuffer req = ByteBuffer.allocate(12 + mBytes.length + pBytes.length + json.length).order(ByteOrder.LITTLE_ENDIAN);
            req.putInt(mBytes.length).putInt(pBytes.length).putInt(json.length);
            req.put(mBytes).put(pBytes).put(json);
            byte[] out = new byte[4];
            byte[] pngPath = "hq.png".getBytes(StandardCharsets.UTF_8);
            ByteBuffer pngReq = ByteBuffer.allocate(12 + mBytes.length + pngPath.length + VALID_PNG.length).order(ByteOrder.LITTLE_ENDIAN);
            pngReq.putInt(mBytes.length).putInt(pngPath.length).putInt(VALID_PNG.length);
            pngReq.put(mBytes).put(pngPath).put(VALID_PNG);
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, pngReq.array(), out), "dedi png returns 4B");
            checkEq(ModExportWriter.ERR_BAD_EXT, PlayerOpsCodec.le32(out, 0), "dedi png denied");
            check(!Files.exists(tmp.resolve("exports/exposure/hq.png")), "dedi png wrote nothing");
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, req.array(), out), "dedi json returns 4B");
            checkEq(ModExportWriter.OK, PlayerOpsCodec.le32(out, 0), "dedi json ok");
            check(Files.exists(tmp.resolve("exports/exposure/hq.json")), "dedi wrote hq.json");
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, false, req.array(), out), "client returns 4B");
            checkEq(ModExportWriter.OK, PlayerOpsCodec.le32(out, 0), "client ok");

            // Quota & rate limit (deterministic clock).
            ModExportWriter.resetRateLimits();
            long t0 = 1_000_000_000L;
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExportWithLimits(tmp, "qmod", "a.txt", new byte[10], 0, 10, 15L, 2, 16, t0), "q1");
            checkEq(ModExportWriter.ERR_QUOTA,
                ModExportWriter.writeExportWithLimits(tmp, "qmod", "b.txt", new byte[6], 0, 6, 15L, 2, 16, t0), "byte quota");
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExportWithLimits(tmp, "qmod", "b.txt", new byte[5], 0, 5, 15L, 2, 16, t0), "q2");
            checkEq(ModExportWriter.ERR_QUOTA,
                ModExportWriter.writeExportWithLimits(tmp, "qmod", "c.txt", new byte[0], 0, 0, 15L, 2, 16, t0), "file quota");
            // Overwrite within quota still succeeds.
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExportWithLimits(tmp, "qmod", "a.txt", new byte[10], 0, 10, 15L, 2, 16, t0), "overwrite within quota");

            ModExportWriter.resetRateLimits();
            for (int i = 0; i < 16; i++) {
                checkEq(ModExportWriter.OK,
                    ModExportWriter.writeExportWithLimits(tmp, "rmod", "f.txt", new byte[1], 0, 1, 1024L, 10, 16, t0 + i),
                    "rate " + i);
            }
            checkEq(ModExportWriter.ERR_RATE_LIMIT,
                ModExportWriter.writeExportWithLimits(tmp, "rmod", "f.txt", new byte[1], 0, 1, 1024L, 10, 16, t0 + 100),
                "17th write rate-limited");
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeExportWithLimits(tmp, "rmod", "f.txt", new byte[1], 0, 1, 1024L, 10, 16, t0 + 1_000_000_001L),
                "rate window resets after 1s");

            // Symlink / junction escape refusal (try symlink first; on Windows without symlink privilege, try NTFS junction).
            Path linkDir = tmp.resolve("exports/exposure/escape");
            boolean linked = tryCreateDirLink(linkDir, outside);
            if (linked) {
                ModExportWriter.resetRateLimits();
                checkEq(ModExportWriter.ERR_SYMLINK,
                    ModExportWriter.writeExport(tmp, "exposure", "escape/pwn.json", json, 0, json.length),
                    "symlink/junction escape rejected");
                check(!Files.exists(outside.resolve("pwn.json")), "no file written outside sandbox");
                Files.deleteIfExists(linkDir);
            }
            check(!Files.exists(tmp.resolve("evil.png")), "no traversal file created");
            check(!Files.exists(tmp.resolve("exports/evil.png")), "no exports-root escape file created");
        } finally {
            ModExportWriter.resetRateLimits();
            deleteTree(tmp);
            deleteTree(outside);
        }
    }

    private static boolean tryCreateDirLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // Fall through to Windows NTFS junction check when symlink privilege is absent.
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            try {
                Process p = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true)
                    .start();
                p.getInputStream().readAllBytes();
                return p.waitFor() == 0 && Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (IOException | InterruptedException ignored) {
                // Junction unavailable in this environment.
            }
        }
        return false;
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> s = Files.walk(root)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    private static void testScreenMetaModExports() {
        checkEq("exports", ScreenMetaCodec.knownFolderName(ScreenMetaCodec.FOLDER_MOD_EXPORTS), "FOLDER_MOD_EXPORTS name");
        checkEq("config", ScreenMetaCodec.knownFolderName(ScreenMetaCodec.FOLDER_MOD_CONFIG), "FOLDER_MOD_CONFIG name");
        check(ScreenMetaCodec.knownFolderName(7) == null, "folder 7 null");
        // Encode MSA1 header: magic(4) + ver(u16=1) + kind(u16=7) + ownerSlot(u32=2) + payloadLen(u32) + payload
        byte[] mod = "exposure".getBytes(StandardCharsets.UTF_8);
        byte[] ok = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_EXPORTS, mod);
        ScreenMetaCodec.ScreenAction act = ScreenMetaCodec.decodeAction(ok, ok.length);
        check(act != null && act.byteArg() == ScreenMetaCodec.FOLDER_MOD_EXPORTS && "exposure".equals(act.text()),
            "decode FOLDER_MOD_EXPORTS with modId");
        byte[] noMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_EXPORTS, null);
        check(ScreenMetaCodec.decodeAction(noMod, noMod.length) == null,
            "reject FOLDER_MOD_EXPORTS without modId");
        byte[] badMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_EXPORTS, "../x".getBytes(StandardCharsets.UTF_8));
        check(ScreenMetaCodec.decodeAction(badMod, badMod.length) == null,
            "reject FOLDER_MOD_EXPORTS bad modId");
        byte[] extraShot = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_SCREENSHOTS, mod);
        check(ScreenMetaCodec.decodeAction(extraShot, extraShot.length) == null,
            "reject trailing modId on FOLDER_SCREENSHOTS");
        byte[] shotBuf = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_SCREENSHOTS, null);
        ScreenMetaCodec.ScreenAction shot = ScreenMetaCodec.decodeAction(shotBuf, shotBuf.length);
        check(shot != null && shot.byteArg() == ScreenMetaCodec.FOLDER_SCREENSHOTS, "decode FOLDER_SCREENSHOTS");
    }

    private static byte[] encodeMsa1OpenFolder(int folderKind, byte[] modId) {
        int payloadLen = 4 + (modId != null ? 4 + modId.length : 0);
        ByteBuffer bb = ByteBuffer.allocate(ScreenMetaCodec.MSA1_HEADER_BYTES + payloadLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(ScreenMetaCodec.MSA1_MAGIC);
        bb.putShort((short) ScreenMetaCodec.MSA1_VERSION);
        bb.putShort((short) ScreenMetaCodec.ACT_OPEN_KNOWN_FOLDER);
        bb.putInt(2);
        bb.put((byte) folderKind).put((byte) 0).putShort((short) 0);
        if (modId != null) {
            bb.putInt(modId.length).put(modId);
        }
        return bb.array();
    }

    private static void testHeldAndItemFrameCanvas() {
        Mc264HeldCanvas.reset();
        try {
            check(Mc264HeldCanvas.setHeldCanvas(1, 0, 10, 11, 2, 1.0f, 3), "slot 1 held main");
            check(Mc264HeldCanvas.setHeldCanvas(2, 0, 20, 0, 1, 1.5f, 1), "slot 2 overrides main");
            checkEq(20, Mc264HeldCanvas.activeHeld(0).texId(), "last writer wins");
            Mc264HeldCanvas.clearSlot(2);
            checkEq(10, Mc264HeldCanvas.activeHeld(0).texId(), "clearing slot 2 restores slot 1");
            checkEq(3, Mc264HeldCanvas.activeHeld(0).stackCount(), "stackCount preserved");
            check(!Mc264HeldCanvas.setHeldCanvas(1, 0, 10, 0, 1, 0.1f, 1), "scale too small rejected");
            check(!Mc264HeldCanvas.setHeldCanvas(1, 0, 10, 0, 1, 1.0f, 4), "stack 4 rejected");
            check(!Mc264HeldCanvas.setHeldCanvas(1, 0, 0, 0, 1, 1.0f, 1), "zero tex rejected when active");
            check(Mc264HeldCanvas.setHeldCanvas(1, 0, 0, 0, 0, 0.0f, 0), "mode OFF clears");
            check(Mc264HeldCanvas.activeHeld(0) == null, "main cleared");

            // 64-entry per-slot cap on item-frame canvas bindings.
            for (int i = 0; i < 64; i++) {
                check(Mc264HeldCanvas.setItemFrameCanvas(1, 0x100L, i, 5 + i, 0, 0), "frame bind " + i);
            }
            check(!Mc264HeldCanvas.setItemFrameCanvas(1, 0x100L, 64, 99, 0, 0), "65th frame bind rejected");
            check(Mc264HeldCanvas.setItemFrameCanvas(1, 0x100L, 0, 77, 0, ClientMediaCodec.ITEM_FRAME_CANVAS_FLAG_INSET),
                "updating existing key at cap succeeds");
            check(Mc264HeldCanvas.setItemFrameCanvas(2, 0x100L, 0, 88, 0, 0), "slot 2 independent cap");
            checkEq(88, Mc264HeldCanvas.lookupFrameBinding(0x100L, 0).texId(), "slot 2 wins");
            Mc264HeldCanvas.clearSlot(2);
            checkEq(77, Mc264HeldCanvas.lookupFrameBinding(0x100L, 0).texId(), "slot 1 restored");
            check(Mc264HeldCanvas.setItemFrameCanvas(1, 0x100L, 0, 0, 0, 0), "remove single");
            checkEq(63, Mc264HeldCanvas.slotFrameBindingCount(1), "63 remain");
            check(Mc264HeldCanvas.setItemFrameCanvas(1, 0L, 0, 0, 0, 0), "clear all slot 1");
            checkEq(0, Mc264HeldCanvas.effectiveFrameBindingCount(), "0 remain");
        } finally {
            Mc264HeldCanvas.reset();
        }

        // #849: reset anvil EditBox cursor/displayPos before shrinking maxLength below current length.
        check(Mc264HeldCanvas.shouldResetAnvilCursor(113, 50), "113 -> 50 resets cursor");
        check(Mc264HeldCanvas.shouldResetAnvilCursor(51, 50), "51 -> 50 resets cursor");
        check(!Mc264HeldCanvas.shouldResetAnvilCursor(50, 50), "50 -> 50 keeps cursor");
        check(!Mc264HeldCanvas.shouldResetAnvilCursor(12, 128), "12 -> 128 keeps cursor");
        check(!Mc264HeldCanvas.shouldResetAnvilCursor(0, 50), "0 -> 50 keeps cursor");
    }

    private static void testPotionColorOverridesAndAnvil() {
        Mc264ItemDisplay.resetPotionColors();
        try {
            long mundane = Xxh64.hash("minecraft:mundane");
            check(Mc264ItemDisplay.setPotionColorOverride(1, mundane, 0xFF424D8F), "slot 1 mundane");
            check(Mc264ItemDisplay.setPotionColorOverride(2, mundane, 0xFF112233), "slot 2 mundane");
            checkEq(0xFF112233, Mc264ItemDisplay.lookupPotionColorOverride(mundane), "last writer wins");
            Mc264ItemDisplay.clearPotionColorsForSlot(2);
            checkEq(0xFF424D8F, Mc264ItemDisplay.lookupPotionColorOverride(mundane), "slot 1 restored");
            check(!Mc264ItemDisplay.setPotionColorOverride(1, 0L, 0xFF000000), "zero hash non-zero argb rejected");
            for (int i = 1; i < 64; i++) {
                check(Mc264ItemDisplay.setPotionColorOverride(1, 1000L + i, 0xFF000000 | i), "potion " + i);
            }
            check(!Mc264ItemDisplay.setPotionColorOverride(1, 9999L, 0xFFABCDEF), "65th potion rejected");
            check(Mc264ItemDisplay.setPotionColorOverride(1, 0L, 0), "clear all slot 1");
            checkEq(0, Mc264ItemDisplay.lookupPotionColorOverride(mundane), "cleared");
        } finally {
            Mc264ItemDisplay.resetPotionColors();
        }
        checkEq(50, McntExtDir.MIT2_MIN_ANVIL_NAME_LEN, "MIT2 min anvil len");
        checkEq(200, McntExtDir.MIT2_MAX_ANVIL_NAME_LEN, "MIT2 max anvil len");

        // Null screen and non-zero slot guards work without a live Minecraft client.
        Mc264HeldCanvas.onAnvilSlotChanged(null, 0, null);
        Mc264HeldCanvas.onAnvilSlotChanged(null, 1, null);

        // UTF-16 code-point-safe truncation for EditBox shrink (compile-only CP safe).
        checkEq("", Mc264HeldCanvas.truncateUtf16CodePointSafe(null, 50), "utf16 null");
        checkEq("", Mc264HeldCanvas.truncateUtf16CodePointSafe("", 50), "utf16 empty");
        checkEq("", Mc264HeldCanvas.truncateUtf16CodePointSafe("abc", 0), "utf16 zero max");
        checkEq("", Mc264HeldCanvas.truncateUtf16CodePointSafe("abc", -5), "utf16 neg max");
        checkEq("Excalibur", Mc264HeldCanvas.truncateUtf16CodePointSafe("Excalibur", 50), "utf16 normal");
        checkEq("a".repeat(50), Mc264HeldCanvas.truncateUtf16CodePointSafe("a".repeat(50), 50), "utf16 exact 50");
        checkEq("a".repeat(50), Mc264HeldCanvas.truncateUtf16CodePointSafe("a".repeat(113), 50), "utf16 ascii 113");
        checkEq("a".repeat(49) + "\u00E9",
            Mc264HeldCanvas.truncateUtf16CodePointSafe("a".repeat(49) + "\u00E9b", 50), "utf16 2-byte utf8 bmp");
        checkEq("a".repeat(49) + "\u5199",
            Mc264HeldCanvas.truncateUtf16CodePointSafe("a".repeat(49) + "\u5199b", 50), "utf16 3-byte utf8 bmp");
        checkEq("a".repeat(49),
            Mc264HeldCanvas.truncateUtf16CodePointSafe("a".repeat(49) + "\uD83D\uDE00b", 50), "utf16 emoji split");
        checkEq("a".repeat(48) + "\uD83D\uDE00",
            Mc264HeldCanvas.truncateUtf16CodePointSafe("a".repeat(48) + "\uD83D\uDE00b", 50), "utf16 emoji aligned");
        checkEq("", Mc264HeldCanvas.truncateUtf16CodePointSafe("\uD83D\uDE00", 1), "utf16 emoji max 1");
        checkEq("\uD83D\uDE00", Mc264HeldCanvas.truncateUtf16CodePointSafe("\uD83D\uDE00", 2), "utf16 emoji max 2");

        // MAV1 (.AnvilEval) 128-byte UTF-8 truncation stays on code-point boundaries.
        int cap = HostCoreRuntime.ANVIL_RENAME_MAX_BYTES;
        checkEq(128, cap, "ANVIL_RENAME_MAX_BYTES");
        checkEq(0, HostCoreRuntime.truncateUtf8Len(new byte[0], cap), "utf8 empty");
        byte[] normalUtf8 = "Excalibur".getBytes(StandardCharsets.UTF_8);
        checkEq(normalUtf8.length, HostCoreRuntime.truncateUtf8Len(normalUtf8, cap), "utf8 normal");
        byte[] ascii200 = "a".repeat(200).getBytes(StandardCharsets.UTF_8);
        checkEq(128, HostCoreRuntime.truncateUtf8Len(ascii200, cap), "utf8 ascii 200");
        byte[] twoByte = ("a".repeat(127) + "\u00E9z").getBytes(StandardCharsets.UTF_8);
        int twoLen = HostCoreRuntime.truncateUtf8Len(twoByte, cap);
        checkEq(127, twoLen, "utf8 2-byte straddling 128");
        checkEq("a".repeat(127), HudBridgeCodec.decodeStrictUtf8(twoByte, 0, twoLen), "utf8 2-byte valid");
        byte[] threeByte = ("a".repeat(126) + "\u5199z").getBytes(StandardCharsets.UTF_8);
        int threeLen = HostCoreRuntime.truncateUtf8Len(threeByte, cap);
        checkEq(126, threeLen, "utf8 3-byte straddling 128");
        checkEq("a".repeat(126), HudBridgeCodec.decodeStrictUtf8(threeByte, 0, threeLen), "utf8 3-byte valid");
        byte[] fourByte = ("a".repeat(125) + "\uD83D\uDE00z").getBytes(StandardCharsets.UTF_8);
        int fourLen = HostCoreRuntime.truncateUtf8Len(fourByte, cap);
        checkEq(125, fourLen, "utf8 4-byte emoji straddling 128");
        checkEq("a".repeat(125), HudBridgeCodec.decodeStrictUtf8(fourByte, 0, fourLen), "utf8 4-byte valid");
        byte[] fourByteFit = ("a".repeat(124) + "\uD83D\uDE00z").getBytes(StandardCharsets.UTF_8);
        int fourFitLen = HostCoreRuntime.truncateUtf8Len(fourByteFit, cap);
        checkEq(128, fourFitLen, "utf8 4-byte emoji fitting 128");
        checkEq("a".repeat(124) + "\uD83D\uDE00",
            HudBridgeCodec.decodeStrictUtf8(fourByteFit, 0, fourFitLen), "utf8 4-byte fit valid");
    }

    private static void testLecternCodecAndConstants() {
        checkEq(1 << 17, ItemExtras.FLAG_LECTERN_BOOK, "FLAG_LECTERN_BOOK bit 17");
        checkEq(ItemExtras.FLAG_LECTERN_BOOK, ItemExtras.FLAGS_MASK & ItemExtras.FLAG_LECTERN_BOOK, "in FLAGS_MASK");
        checkEq("marrow:page_count", ComponentInternBridge.KEY_PAGE_COUNT, "KEY_PAGE_COUNT");
        checkEq(2, ComponentInternBridge.PAGE_COUNT_PAYLOAD_BYTES, "PAGE_COUNT_PAYLOAD_BYTES");
        checkEq(1, Mc264Lectern.computeRedstoneSignal(0, 4), "page 0/4 -> 1");
        checkEq(15, Mc264Lectern.computeRedstoneSignal(3, 4), "page 3/4 -> 15");
        checkEq(15, Mc264Lectern.computeRedstoneSignal(0, 1), "page 0/1 -> 15");
        checkEq(0, Mc264Lectern.computeRedstoneSignal(0, 0), "empty -> 0");

        // Reject malformed sync payloads cleanly.
        byte[] out = new byte[24];
        checkEq(-1, Mc264Lectern.handleSyncCall(null, null, ClientMediaCodec.SYNC_OP_LECTERN_GET, new byte[8], 8, out, 24), "short get");
        checkEq(0, Mc264Lectern.handleSyncCall(null, null, ClientMediaCodec.SYNC_OP_LECTERN_GET, new byte[16], 16, out, 24), "null server get");
        byte[] setReq = new byte[28];
        setReq[16] = 9;
        checkEq(-1, Mc264Lectern.handleSyncCall(null, null, ClientMediaCodec.SYNC_OP_LECTERN_SET, setReq, 28, out, 1), "bad lectern op");
    }

    private static void testBootstrapDependent() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        net.minecraft.core.HolderLookup.Provider worldLookup =
            net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
        net.minecraft.core.HolderLookup.Provider reloadable =
            net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
        for (DataComponentInitializers.PendingComponents<?> p
            : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
            p.apply();
        }
        try {
            // Anvil rename length check.
            Mc264ItemDisplay.registerMaxAnvilNameLen(Items.PAPER, 150);
            checkEq(150, Mc264ItemDisplay.maxAnvilNameLen(new ItemStack(Items.PAPER)), "paper max 150");
            checkEq(50, Mc264ItemDisplay.maxAnvilNameLen(new ItemStack(Items.STICK)), "stick stays 50");
            String s50 = "a".repeat(50);
            String s51 = "a".repeat(51);
            checkEq(s50, Mc264ItemDisplay.validateAnvilName(s50, null), "50 ok default");
            check(Mc264ItemDisplay.validateAnvilName(s51, null) == null, "51 rejected default");
            testAnvilSlotChangedEditBoxShrink();

            // PotionContents override respects customColor and customEffects.
            long awkwardHash = Xxh64.hash("minecraft:awkward");
            Mc264ItemDisplay.setPotionColorOverride(0, awkwardHash, 0xFF653594);
            PotionContents base = new PotionContents(Potions.AWKWARD);
            checkEq(0xFF653594, Mc264ItemDisplay.filterPotionColor(0xFF385DC6, base), "awkward tinted");
            PotionContents customCol = new PotionContents(Optional.of(Potions.AWKWARD), Optional.of(0xFF00FF00), List.of(), Optional.empty());
            checkEq(0xFF00FF00, Mc264ItemDisplay.filterPotionColor(0xFF00FF00, customCol), "customColor untouched");
            PotionContents customEff = new PotionContents(Optional.of(Potions.AWKWARD), Optional.empty(),
                List.of(new MobEffectInstance(MobEffects.SPEED, 20)), Optional.empty());
            checkEq(0xFF123456, Mc264ItemDisplay.filterPotionColor(0xFF123456, customEff), "customEffects untouched");

            // Lectern book flag + MCP1 marrow:page_count read & clamping.
            Mc264Lectern.registerLecternBook(Items.PAPER);
            ItemStack bare = new ItemStack(Items.PAPER);
            check(Mc264Lectern.isLecternBook(bare), "paper is lectern book");
            check(!Mc264Lectern.isLecternBook(new ItemStack(Items.STICK)), "stick not lectern book");
            checkEq(1, Mc264Lectern.filterGetPageCount(0, bare), "default page count 1");

            ItemStack four = makePageCountStack(4);
            checkEq(4, Mc264Lectern.filterGetPageCount(0, four), "page count 4");
            ItemStack huge = makePageCountStack(5000);
            checkEq(1024, Mc264Lectern.filterGetPageCount(0, huge), "page count clamped to 1024");
        } finally {
            Mc264ItemDisplay.clearMaxAnvilNameLenForTest();
            Mc264ItemDisplay.resetPotionColors();
            Mc264Lectern.clearRegisteredForTest();
        }
    }

    private static ItemStack makePageCountStack(int pages) {
        byte[] payload = new byte[] { (byte) (pages & 0xFF), (byte) ((pages >>> 8) & 0xFF) };
        byte[] mcp1 = ComponentInternBridge.encodePatchChecked(List.of(
            ComponentInternBridge.ComponentEntry.present(ComponentInternBridge.KEY_PAGE_COUNT, payload)));
        CompoundTag tag = new CompoundTag();
        tag.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, mcp1);
        ItemStack st = new ItemStack(Items.PAPER);
        st.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return st;
    }

    /**
     * Regression test for #849: shrinking {@code AnvilScreen}'s {@link EditBox} from an extended
     * {@code MIT2} {@code max_anvil_name_len} back to {@code 50} (or a smaller limit) while
     * scrolled past the new limit must not throw {@link StringIndexOutOfBoundsException} in
     * {@code EditBox.updateTextPosition}, emit the old item's truncated name, or split a UTF-16
     * surrogate pair.
     */
    private static void testAnvilSlotChangedEditBoxShrink() throws Exception {
        Mc264ItemDisplay.registerMaxAnvilNameLen(Items.BOOK, 80);
        Font font = makeMonospaceFont(6.0f);
        Field displayPosField = EditBox.class.getDeclaredField("displayPos");
        displayPosField.setAccessible(true);
        Field nameField = AnvilScreen.class.getDeclaredField("name");
        nameField.setAccessible(true);
        Field isEditableField = EditBox.class.getDeclaredField("isEditable");
        isEditableField.setAccessible(true);

        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field uf = unsafeCls.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        StubAnvilScreen screen = (StubAnvilScreen) unsafeCls
            .getMethod("allocateInstance", Class.class)
            .invoke(unsafe, StubAnvilScreen.class);

        // Null name box before subInit() is a safe no-op.
        screen.box = null;
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, ItemStack.EMPTY);

        // Match AnvilScreen.subInit(): 103x12 borderless EditBox (17 visible 6px glyphs).
        EditBox box = new EditBox(font, 0, 0, 103, 12, Component.literal("container.repair"));
        box.setBordered(false);
        box.setMaxLength(50);
        List<String> seen = new ArrayList<>();
        box.setResponder(seen::add);
        screen.box = box;
        nameField.set(screen, box);

        // 1. Exact 113-char ASCII name from #849: place 150-cap item, scroll to end, clear slot 0.
        String longAscii =
            "cozy_cottage_garden_golden_hour_captured_live_on_standalone_marrow_minecraft_26_4_1_with_real_renderpearl_gpu.png";
        checkEq(113, longAscii.length(), "113-char repro name");
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
        box.setValue(longAscii);
        checkEq(longAscii, box.getValue(), "150-cap keeps 113-char name");
        check(displayPosField.getInt(box) > 50, "113-char name scrolls displayPos past 50");

        // Non-zero slot indices must leave slot 0's EditBox untouched.
        seen.clear();
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 1, ItemStack.EMPTY);
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 2, ItemStack.EMPTY);
        checkEq(longAscii, box.getValue(), "slot 1/2 change keeps 113-char name");
        check(seen.isEmpty(), "slot 1/2 change does not fire responder");

        // Taking the item clears slot 0 (HEAD hook followed by vanilla AnvilScreen.slotChanged).
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, ItemStack.EMPTY);
        checkEq("", box.getValue(), "113-char cleared to empty");
        checkEq(0, displayPosField.getInt(box), "113-char displayPos reset to 0");
        checkEq(0, box.getCursorPosition(), "113-char cursorPos reset to 0");
        checkEq("", box.getHighlighted(), "113-char selection cleared");
        checkEq(List.of(""), seen, "113-char clear does not emit truncated prefix");
        screen.slotChanged(null, 0, ItemStack.EMPTY);
        checkEq("", box.getValue(), "vanilla slotChanged keeps empty");
        check(!isEditableField.getBoolean(box), "vanilla slotChanged disables box");
        box.setValue("z".repeat(80));
        checkEq(50, box.getValue().length(), "maxLength shrunk back to 50");

        // 2. 69-char ASCII (just above ~68 threshold) and null stack.
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
        box.setValue("x".repeat(69));
        check(displayPosField.getInt(box) > 50, "69-char name scrolls displayPos past 50");
        seen.clear();
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, null);
        checkEq("", box.getValue(), "69-char cleared on null stack");
        checkEq(0, displayPosField.getInt(box), "69-char displayPos reset");
        checkEq(List.of(""), seen, "69-char clear emits only empty");

        // 3. 55-char ASCII with selection spanning past 50 (cursorPos/highlightPos > 50).
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
        box.setValue("m".repeat(55));
        box.moveCursorTo(10, true);
        checkEq(45, box.getHighlighted().length(), "55-char selection active");
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, ItemStack.EMPTY);
        checkEq("", box.getValue(), "55-char cleared");
        checkEq(0, box.getCursorPosition(), "55-char cursor reset");
        checkEq("", box.getHighlighted(), "55-char highlight reset");

        // 4. Empty, normal, and exact 50-char names shrink without firing responder.
        for (String shortName : List.of("", "Excalibur", "a".repeat(50))) {
            Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
            box.setValue(shortName);
            seen.clear();
            Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, ItemStack.EMPTY);
            checkEq(shortName, box.getValue(), "len<=50 untouched before vanilla setValue: " + shortName.length());
            check(seen.isEmpty(), "len<=50 does not fire extra responder: " + shortName.length());
            box.setValue("z".repeat(60));
            checkEq(50, box.getValue().length(), "len<=50 maxLength is 50: " + shortName.length());
        }

        // 5. Multi-byte UTF-8 (2-byte, 3-byte) and 4-byte emoji (surrogate pairs) cleared while scrolled.
        String oldSplitEmoji = "a".repeat(49) + "\uD83D\uDE00" + "b".repeat(40);
        List<String> unicodeNames = List.of(
            "\u00E9".repeat(90),
            "\u5199".repeat(90),
            oldSplitEmoji,
            "\uD83D\uDE00".repeat(45)
        );
        for (String uName : unicodeNames) {
            Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
            box.setValue(uName);
            check(displayPosField.getInt(box) > 50, "unicode name scrolls displayPos past 50: len=" + uName.length());
            seen.clear();
            Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, ItemStack.EMPTY);
            checkEq("", box.getValue(), "unicode cleared: len=" + uName.length());
            checkEq(0, displayPosField.getInt(box), "unicode displayPos reset: len=" + uName.length());
            checkEq(List.of(""), seen, "unicode clear emits only empty: len=" + uName.length());
            for (String cb : seen) {
                check(!hasUnpairedSurrogate(cb), "no unpaired surrogate in responder");
            }
        }

        // 6. Direct swap from 150-cap (113-char ASCII and emoji-straddling text) to unnamed 50-cap stick.
        ItemStack stick = new ItemStack(Items.STICK);
        String stickName = stick.getHoverName().getString();
        for (String prev : List.of(longAscii, oldSplitEmoji)) {
            Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
            box.setValue(prev);
            seen.clear();
            Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, stick);
            checkEq(stickName, box.getValue(), "swap to stick uses stick hover name");
            checkEq(List.of(stickName), seen, "swap to stick skips old item truncated prefix");
            check(!hasUnpairedSurrogate(seen.get(0)), "swap to stick emits no unpaired surrogate");
            check(displayPosField.getInt(box) <= stickName.length(), "swap to stick displayPos in bounds");
            box.setValue("z".repeat(80));
            checkEq(50, box.getValue().length(), "swap to stick maxLength is 50");
        }

        // 7. Direct swap to 50-cap stick with emoji straddling and aligned on index 50.
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
        box.setValue(longAscii);
        ItemStack splitEmojiStick = new ItemStack(Items.STICK);
        splitEmojiStick.set(DataComponents.CUSTOM_NAME,
            Component.literal("a".repeat(49) + "\uD83D\uDE00" + "b".repeat(25)));
        seen.clear();
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, splitEmojiStick);
        checkEq("a".repeat(49), box.getValue(), "swap drops split trailing high surrogate");
        check(!hasUnpairedSurrogate(box.getValue()), "swap value has no unpaired surrogate");
        checkEq(List.of("a".repeat(49)), seen, "swap responder gets code-point-safe prefix");
        check(displayPosField.getInt(box) <= 49, "swap split emoji displayPos in bounds");

        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
        box.setValue(longAscii);
        ItemStack alignedEmojiStick = new ItemStack(Items.STICK);
        alignedEmojiStick.set(DataComponents.CUSTOM_NAME, Component.literal("\uD83D\uDE00".repeat(40)));
        seen.clear();
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, alignedEmojiStick);
        checkEq("\uD83D\uDE00".repeat(25), box.getValue(), "swap keeps 25 aligned emoji (50 UTF-16)");
        check(!hasUnpairedSurrogate(box.getValue()), "aligned emoji has no unpaired surrogate");
        checkEq(List.of("\uD83D\uDE00".repeat(25)), seen, "aligned emoji responder intact");

        // 8. Direct swap from 150-cap (113-char text) to 80-cap book named 75 chars.
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, new ItemStack(Items.PAPER));
        box.setValue(longAscii);
        ItemStack book = new ItemStack(Items.BOOK);
        String name75 = "b".repeat(75);
        book.set(DataComponents.CUSTOM_NAME, Component.literal(name75));
        seen.clear();
        Mc264HeldCanvas.onAnvilSlotChanged(screen, 0, book);
        checkEq(name75, box.getValue(), "swap to 80-cap book preserves 75-char name");
        checkEq(List.of(name75), seen, "swap to 80-cap book emits 75-char name");
        box.setValue("z".repeat(120));
        checkEq(80, box.getValue().length(), "swap to 80-cap book sets maxLength 80");
    }

    private static boolean hasUnpairedSurrogate(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    private static Font makeMonospaceFont(float advance) {
        GlyphInfo info = GlyphInfo.simple(advance);
        BakedGlyph glyph = new BakedGlyph() {
            @Override
            public GlyphInfo info() {
                return info;
            }

            @Override
            public TextRenderable.Styled createGlyph(
                float x, float y, int color, int shadowColor, Style style, float boldOffset, float shadowOffset
            ) {
                return null;
            }
        };
        GlyphSource source = new GlyphSource() {
            @Override
            public BakedGlyph getGlyph(int codePoint) {
                return glyph;
            }

            @Override
            public BakedGlyph getRandomGlyph(RandomSource random, int width) {
                return glyph;
            }
        };
        return new Font(new Font.Provider() {
            @Override
            public GlyphSource glyphs(FontDescription desc) {
                return source;
            }

            @Override
            public EffectGlyph effect() {
                return null;
            }
        });
    }

    private static final class StubAnvilScreen extends AnvilScreen implements AnvilScreenAccess {
        EditBox box;

        private StubAnvilScreen() {
            super(null, null, Component.empty());
        }

        @Override
        public EditBox marrow$getNameBox() {
            return box;
        }
    }
}
