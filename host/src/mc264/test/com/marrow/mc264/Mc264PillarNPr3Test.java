package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.ModExportWriter;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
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
        check(!ClientMediaCodec.isClientSyncOp(611), "611 not client");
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

            // HostQueryCodec encoding + dedicated server denial.
            byte[] mBytes = "exposure".getBytes(StandardCharsets.UTF_8);
            byte[] pBytes = "hq.json".getBytes(StandardCharsets.UTF_8);
            ByteBuffer req = ByteBuffer.allocate(12 + mBytes.length + pBytes.length + json.length).order(ByteOrder.LITTLE_ENDIAN);
            req.putInt(mBytes.length).putInt(pBytes.length).putInt(json.length);
            req.put(mBytes).put(pBytes).put(json);
            byte[] out = new byte[4];
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, req.array(), out), "dedi returns 4B");
            checkEq(ModExportWriter.ERR_IO, PlayerOpsCodec.le32(out, 0), "dedi denied");
            check(!Files.exists(tmp.resolve("exports/exposure/hq.json")), "dedi wrote nothing");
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
        check(ScreenMetaCodec.knownFolderName(6) == null, "folder 6 null");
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

    private static void testBootstrapDependent() {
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
}
