package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.ModExportWriter;
import com.marrow.hostcore.ScreenMetaCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for Pillar T PR 3:
 * <ul>
 *   <li>{@code GAP-LC-03}: {@link ScreenMetaCodec#TARGET_CREATE_WORLD_MORE},
 *       {@link ScreenMetaCodec#KIND_CREATE_WORLD}, {@link Mc264Hooks#CLS_CREATE_WORLD_MORE_TAB},
 *       and {@link Mc264ScreenHooks#onCreateWorldMoreTabInit}</li>
 *   <li>{@code GAP-LC-07}: {@link HostCallCodec#BEV_START_SLEEP} and
 *       {@link Mc264BlockLifecycle#isBedInRange} / {@link Mc264BlockLifecycle#onStartSleepInBed}</li>
 *   <li>{@code GAP-LC-08}: {@code Files} common-side mask ({@code 0x1879D}), server-side
 *       {@link ModExportWriter#handleHostQuery} ({@code .json/.txt/.csv} allowed, {@code .png}
 *       rejected), {@link HostQueryCodec#OP_FILES_WRITE_CONFIG} /
 *       {@link ModExportWriter#writeConfigJson} ({@code .json}-only, {@code <= 1 MiB}, strict
 *       UTF-8, symlink/traversal/quota guards), and {@link ScreenMetaCodec#FOLDER_MOD_CONFIG}</li>
 * </ul>
 */
public final class Mc264PillarTPr3Test {
    private static final byte[] VALID_PNG = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0
    };
    private static int checks;

    private Mc264PillarTPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        check(expected == null ? actual == null : expected.equals(actual),
            msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarTPr3Test.class.getClassLoader());
            Class.forName("org.slf4j.LoggerFactory", false, Mc264PillarTPr3Test.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        boolean runtimeCp = hasRuntimeCp();
        testConstantsAndHooks();
        testScreenMetaCreateWorldAndModConfig();
        testServerExportsAndConfigJson();
        if (runtimeCp) {
            testRuntimeScreenHooksAndBedInRange();
        }
        System.out.println("[Mc264PillarTPr3Test] PASS (" + checks + " checks, runtimeCp=" + runtimeCp + ")");
    }

    private static void testConstantsAndHooks() {
        checkEq(2, ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, "TARGET_CREATE_WORLD_MORE");
        checkEq(14, ScreenMetaCodec.KIND_CREATE_WORLD, "KIND_CREATE_WORLD");
        checkEq(6, ScreenMetaCodec.FOLDER_MOD_CONFIG, "FOLDER_MOD_CONFIG");
        checkEq(13, HostCallCodec.BEV_START_SLEEP, "BEV_START_SLEEP");
        checkEq(14, HostCallCodec.BEV_OPEN_CHANGED, "BEV_OPEN_CHANGED");
        checkEq(0, HostCallCodec.OPEN_CAUSE_REDSTONE, "OPEN_CAUSE_REDSTONE");
        checkEq(1, HostCallCodec.OPEN_CAUSE_ENTITY, "OPEN_CAUSE_ENTITY");
        checkEq(2, HostCallCodec.OPEN_CAUSE_EXPLOSION, "OPEN_CAUSE_EXPLOSION");
        checkEq(1 << 7, HostCallCodec.BEV_FLAG_OPEN, "BEV_FLAG_OPEN");
        checkEq(1L << 60, HostCoreRuntime.BLOCK_EVENT_ACTIVE_BIT, "BLOCK_EVENT_ACTIVE_BIT");
        checkEq(43, HostQueryCodec.OP_FILES_WRITE_CONFIG, "OP_FILES_WRITE_CONFIG");
        checkEq(1024 * 1024, ModExportWriter.MAX_CONFIG_FILE_BYTES, "MAX_CONFIG_FILE_BYTES");
        checkEq(-12, ModExportWriter.ERR_BAD_UTF8, "ERR_BAD_UTF8");
        checkEq(0x1879DL, HostCoreRuntime.SVC_DEDICATED_SERVER_MASK, "SVC_DEDICATED_SERVER_MASK");
        check((HostCoreRuntime.SVC_CLIENT_ONLY_BITS & (1L << 15)) == 0L, "Files not in SVC_CLIENT_ONLY_BITS");
        check((HostCoreRuntime.SVC_DEDICATED_SERVER_MASK & (1L << 15)) != 0L, "Files in SVC_DEDICATED_SERVER_MASK");
        check((HostCoreRuntime.SVC_CLIENT_REMOTE_MASK & (1L << 15)) != 0L, "Files in SVC_CLIENT_REMOTE_MASK");
        check((TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK & TrustedServersStore.SVC_BIT_FILES) != 0L,
            "Files stays sensitive in TrustedServersStore");

        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_WORLD_MORE_TAB, true),
            "dedicated server skips CreateWorldScreen$MoreTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_WORLD_MORE_TAB, false),
            "client targets CreateWorldScreen$MoreTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_PLAYER, true),
            "dedicated server targets ServerPlayer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DOOR_BLOCK, true),
            "dedicated server targets DoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TRAP_DOOR_BLOCK, true),
            "dedicated server targets TrapDoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FENCE_GATE_BLOCK, true),
            "dedicated server targets FenceGateBlock");
    }

    private static void testScreenMetaCreateWorldAndModConfig() {
        check(ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_FULL_ROW_AFTER_ICONS),
            "CREATE_WORLD_MORE allows FULL_ROW_AFTER_ICONS");
        check(ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_ICON_ROW),
            "CREATE_WORLD_MORE allows ICON_ROW");
        check(!ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_CLASSIC_SHIFT_AFTER_KEY),
            "CREATE_WORLD_MORE rejects CLASSIC_SHIFT_AFTER_KEY");
        check(!ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_REPLACE_BY_KEY),
            "CREATE_WORLD_MORE rejects REPLACE_BY_KEY");
        check(!ScreenMetaCodec.isValidTargetPlacement(
            ScreenMetaCodec.TARGET_CREATE_WORLD_MORE, ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY),
            "CREATE_WORLD_MORE rejects SPLIT_RIGHT_OF_KEY");
        check(!ScreenMetaCodec.isValidTargetPlacement(3, ScreenMetaCodec.PLACE_ICON_ROW),
            "unknown target 3 rejected");

        checkEq("config", ScreenMetaCodec.knownFolderName(ScreenMetaCodec.FOLDER_MOD_CONFIG), "FOLDER_MOD_CONFIG name");
        check(ScreenMetaCodec.knownFolderName(7) == null, "folder 7 null");

        byte[] mod = "lostcities".getBytes(StandardCharsets.UTF_8);
        byte[] ok = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, mod);
        ScreenMetaCodec.ScreenAction act = ScreenMetaCodec.decodeAction(ok, ok.length);
        check(act != null && act.byteArg() == ScreenMetaCodec.FOLDER_MOD_CONFIG && "lostcities".equals(act.text()),
            "decode FOLDER_MOD_CONFIG with modId");
        byte[] noMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, null);
        check(ScreenMetaCodec.decodeAction(noMod, noMod.length) == null,
            "reject FOLDER_MOD_CONFIG without modId");
        byte[] badMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, "../other".getBytes(StandardCharsets.UTF_8));
        check(ScreenMetaCodec.decodeAction(badMod, badMod.length) == null,
            "reject FOLDER_MOD_CONFIG traversal modId");
        byte[] marrowMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_MOD_CONFIG, "marrow".getBytes(StandardCharsets.UTF_8));
        check(ScreenMetaCodec.decodeAction(marrowMod, marrowMod.length) == null,
            "reject FOLDER_MOD_CONFIG reserved marrow modId");
        byte[] cfgNoMod = encodeMsa1OpenFolder(ScreenMetaCodec.FOLDER_CONFIG, null);
        ScreenMetaCodec.ScreenAction cfgAct = ScreenMetaCodec.decodeAction(cfgNoMod, cfgNoMod.length);
        check(cfgAct != null && cfgAct.byteArg() == ScreenMetaCodec.FOLDER_CONFIG && cfgAct.text().isEmpty(),
            "FOLDER_CONFIG still decodes without modId");

    }

    private static void testRuntimeScreenHooksAndBedInRange() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        // Null-safe guard on onCreateWorldMoreTabInit and isAllowOverMenuScreen.
        Mc264ScreenHooks.onCreateWorldMoreTabInit(null, null);
        check(!Mc264ScreenHooks.isAllowOverMenuScreen(null), "null not allowed over menu");
        check(!Mc264ScreenHooks.isAllowOverMenuScreen("not a screen"), "non-screen not allowed over menu");
        BlockPos head = new BlockPos(0, 64, -4);
        // Bottom center of head is (0.5, 64.0, -3.5); foot (facing=NORTH -> opposite=SOUTH) is (0, 64, -3) -> (0.5, 64.0, -2.5).
        check(Mc264BlockLifecycle.isBedInRange(0.5, 64.0, -3.5, head, Direction.NORTH), "on head");
        check(Mc264BlockLifecycle.isBedInRange(3.5, 66.0, -0.5, head, Direction.NORTH), "head exact boundary");
        check(Mc264BlockLifecycle.isBedInRange(0.5, 64.0, 0.5, head, Direction.NORTH), "reachable via foot only");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 64.0, 0.5, head, null), "no facing excludes foot");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 64.0, 0.51, head, Direction.NORTH), "beyond foot z");
        check(!Mc264BlockLifecycle.isBedInRange(3.51, 64.0, -3.5, head, Direction.NORTH), "beyond x");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 66.01, -3.5, head, Direction.NORTH), "beyond y");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 61.99, -3.5, head, Direction.NORTH), "below y");
        check(!Mc264BlockLifecycle.isBedInRange(0.5, 64.0, -3.5, null, Direction.NORTH), "null pos");
        check(Mc264BlockLifecycle.onStartSleepInBed(null, null, null, null, head) == null, "null player returns null");
    }

    private static void testServerExportsAndConfigJson() throws IOException {
        Path tmp = Files.createTempDirectory("marrow-pt3-");
        try {
            ModExportWriter.resetRateLimits();
            byte[] json = "{\"profile\":\"biosphere\"}\n".getBytes(StandardCharsets.UTF_8);
            byte[] txt = "hello\n".getBytes(StandardCharsets.UTF_8);
            byte[] csv = "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[4];

            // Dedicated server exports: .json, .txt, .csv allowed; .png rejected with ERR_BAD_EXT.
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "parts/wall.json", json), out), "dedi json len");
            checkEq(ModExportWriter.OK, le32(out), "dedi json ok");
            check(Arrays.equals(json, Files.readAllBytes(tmp.resolve("exports/lostcities/parts/wall.json"))), "dedi json bytes");

            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "note.txt", txt), out), "dedi txt len");
            checkEq(ModExportWriter.OK, le32(out), "dedi txt ok");

            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "stats.CSV", csv), out), "dedi csv len");
            checkEq(ModExportWriter.OK, le32(out), "dedi csv ok");

            checkEq(4L, ModExportWriter.handleHostQuery(tmp, true, encodeHq("lostcities", "shot.png", VALID_PNG), out), "dedi png len");
            checkEq(ModExportWriter.ERR_BAD_EXT, le32(out), "dedi png rejected");
            check(!Files.exists(tmp.resolve("exports/lostcities/shot.png")), "dedi png not written");

            // Client still allows .png.
            checkEq(4L, ModExportWriter.handleHostQuery(tmp, false, encodeHq("lostcities", "shot.png", VALID_PNG), out), "client png len");
            checkEq(ModExportWriter.OK, le32(out), "client png ok");

            // Config JSON writes strictly under <gameDir>/config/<mod_id>/.
            checkEq(4L, ModExportWriter.handleConfigHostQuery(tmp, encodeHq("lostcities", "profiles/custom.json", json), out), "cfg json len");
            checkEq(ModExportWriter.OK, le32(out), "cfg json ok");
            check(Arrays.equals(json, Files.readAllBytes(tmp.resolve("config/lostcities/profiles/custom.json"))), "cfg json bytes");

            // Overwrite existing config JSON.
            byte[] json2 = "{\"profile\":\"ancient\",\"name\":\"caf\u00e9 \uD83C\uDF06\"}\n".getBytes(StandardCharsets.UTF_8);
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "profiles/custom.json", json2, 0, json2.length),
                "cfg json overwrite utf8 multibyte");
            check(Arrays.equals(json2, Files.readAllBytes(tmp.resolve("config/lostcities/profiles/custom.json"))), "cfg json2 bytes");

            // Extension, path, mod_id, size, and strict UTF-8 rejections.
            for (String badExt : new String[] { "a.txt", "a.csv", "a.png", "a.toml", "a.jar", ".json", "noext" }) {
                checkEq(ModExportWriter.ERR_BAD_EXT,
                    ModExportWriter.writeConfigJson(tmp, "lostcities", badExt, json, 0, json.length),
                    "cfg reject ext " + badExt);
            }
            for (String badPath : new String[] { "", "/a.json", "a.json/", "../other/a.json", "a\\b.json", "a.json:ads", "CON.json", "sub/./a.json" }) {
                checkEq(ModExportWriter.ERR_BAD_PATH,
                    ModExportWriter.writeConfigJson(tmp, "lostcities", badPath, json, 0, json.length),
                    "cfg reject path " + badPath);
            }
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeConfigJson(tmp, "marrow", "a.json", json, 0, json.length), "cfg reject marrow");
            checkEq(ModExportWriter.ERR_BAD_PATH,
                ModExportWriter.writeConfigJson(tmp, "../evil", "a.json", json, 0, json.length), "cfg reject bad mod");

            byte[] exact1M = new byte[ModExportWriter.MAX_CONFIG_FILE_BYTES];
            Arrays.fill(exact1M, (byte) ' ');
            exact1M[0] = '{';
            exact1M[exact1M.length - 1] = '}';
            checkEq(ModExportWriter.OK,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "exact.json", exact1M, 0, exact1M.length),
                "cfg exact 1 MiB ok");
            byte[] over1M = new byte[ModExportWriter.MAX_CONFIG_FILE_BYTES + 1];
            Arrays.fill(over1M, (byte) ' ');
            checkEq(ModExportWriter.ERR_TOO_LARGE,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "over.json", over1M, 0, over1M.length),
                "cfg > 1 MiB rejected");

            // Invalid UTF-8: stray cont, truncated 2B, overlong 2B, UTF-16 surrogate, > U+10FFFF.
            byte[][] badUtf8 = new byte[][] {
                new byte[] { (byte) 0x80 },
                new byte[] { (byte) 0xC3 },
                new byte[] { (byte) 0xC0, (byte) 0xAF },
                new byte[] { (byte) 0xED, (byte) 0xA0, (byte) 0x80 },
                new byte[] { (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 },
                new byte[] { (byte) 0xE0, (byte) 0x80, (byte) 0xAF },
                new byte[] { (byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0xAF },
            };
            for (int i = 0; i < badUtf8.length; i++) {
                checkEq(ModExportWriter.ERR_BAD_UTF8,
                    ModExportWriter.writeConfigJson(tmp, "lostcities", "bad.json", badUtf8[i], 0, badUtf8[i].length),
                    "cfg reject bad utf8 #" + i);
            }
            check(!Files.exists(tmp.resolve("config/lostcities/bad.json")), "bad utf8 wrote nothing");

            // ensureModConfigDir creates config/<modId> and rejects invalid IDs.
            Path cfgDir = ModExportWriter.ensureModConfigDir(tmp, "lostcities");
            check(cfgDir != null && Files.isDirectory(cfgDir), "ensureModConfigDir ok");
            check(ModExportWriter.ensureModConfigDir(tmp, "../x") == null, "ensureModConfigDir rejects traversal");
            check(ModExportWriter.ensureModConfigDir(tmp, "marrow") == null, "ensureModConfigDir rejects marrow");

            // Invalid UTF-8 in host-query relPath is rejected.
            byte[] badPathHq = encodeHqRaw("lostcities".getBytes(StandardCharsets.UTF_8),
                new byte[] { (byte) 0xFF, '.', 'j', 's', 'o', 'n' }, json);
            checkEq(4L, ModExportWriter.handleConfigHostQuery(tmp, badPathHq, out), "bad path utf8 len");
            checkEq(ModExportWriter.ERR_BAD_PATH, le32(out), "bad path utf8 rejected");

            // Invalid mod_id / directory collision.
            Files.createDirectories(tmp.resolve("config/lostcities/dir.json"));
            checkEq(ModExportWriter.ERR_NOT_FILE,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "dir.json", json, 0, json.length),
                "cfg reject dir leaf");
            checkEq(ModExportWriter.ERR_NOT_DIR,
                ModExportWriter.writeConfigJson(tmp, "lostcities", "profiles/custom.json/child.json", json, 0, json.length),
                "cfg reject file ancestor");
        } finally {
            ModExportWriter.resetRateLimits();
            try (Stream<Path> s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
        }
    }

    private static byte[] encodeHq(String modId, String relPath, byte[] data) {
        return encodeHqRaw(
            modId.getBytes(StandardCharsets.UTF_8),
            relPath.getBytes(StandardCharsets.UTF_8),
            data
        );
    }

    private static byte[] encodeHqRaw(byte[] m, byte[] p, byte[] data) {
        ByteBuffer bb = ByteBuffer.allocate(12 + m.length + p.length + data.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(m.length).putInt(p.length).putInt(data.length);
        bb.put(m).put(p).put(data);
        return bb.array();
    }

    private static int le32(byte[] b) {
        return (b[0] & 0xFF) | ((b[1] & 0xFF) << 8) | ((b[2] & 0xFF) << 16) | ((b[3] & 0xFF) << 24);
    }

    private static byte[] encodeMsa1OpenFolder(int folderKind, byte[] modId) {
        int extra = modId == null ? 0 : (4 + modId.length);
        ByteBuffer bb = ByteBuffer.allocate(ScreenMetaCodec.MSA1_HEADER_BYTES + 4 + extra).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(ScreenMetaCodec.MSA1_MAGIC);
        bb.putShort((short) ScreenMetaCodec.MSA1_VERSION);
        bb.putShort((short) ScreenMetaCodec.ACT_OPEN_KNOWN_FOLDER);
        bb.putInt(2);
        bb.put((byte) folderKind);
        bb.put((byte) 0);
        bb.putShort((short) 0);
        if (modId != null) {
            bb.putInt(modId.length);
            bb.put(modId);
        }
        return bb.array();
    }
}