package com.marrow.hostcore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure {@code java.base}, client-only, symlink-refusing sandboxed file writer for
 * {@code Files.write_export} ({@link HostQueryCodec#OP_FILES_WRITE_EXPORT}) and
 * {@link ScreenMetaCodec#FOLDER_MOD_EXPORTS}.
 *
 * <p>Every write is strictly confined to {@code <gameDir>/exports/<mod_id>/}. Rejects traversal,
 * backslashes, absolute paths, colons/NTFS alternate data streams, NUL/control bytes, trailing
 * dots/spaces, Windows reserved device names, non-allowlisted extensions (only {@code .png},
 * {@code .json}, {@code .txt}, {@code .csv}), {@code .png} files missing the 8-byte PNG signature,
 * and symlinks, junctions, or Windows reparse points on {@code exports}, {@code <mod_id>}, any
 * intermediate directory, or an existing target leaf.
 *
 * <p>Enforces {@code 4 MiB} per file, {@code 256 MiB} total and {@code 4,096} regular files per
 * {@code <mod_id>}, and {@code 16} writes per second per {@code <mod_id>}. Writes to a unique
 * sibling temporary file and atomically renames it into place.
 */
public final class ModExportWriter {
    /** Fixed subdirectory under {@code <gameDir>} holding per-mod export folders. */
    public static final String EXPORTS_DIR_NAME = "exports";

    /** Maximum UTF-8 byte length of a relative export path (matches {@code FILES_MAX_PATH_BYTES}). */
    public static final int MAX_PATH_BYTES = 1024;
    /** Maximum UTF-8 byte length of a mod identifier. */
    public static final int MAX_MOD_ID_BYTES = 64;
    /** Maximum byte length of a single exported file ({@code 4 MiB}). */
    public static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    /** Maximum cumulative regular-file bytes under {@code <gameDir>/exports/<mod_id>/} ({@code 256 MiB}). */
    public static final long MAX_TOTAL_BYTES = 256L * 1024L * 1024L;
    /** Maximum regular files under {@code <gameDir>/exports/<mod_id>/}. */
    public static final int MAX_FILES_PER_MOD = 4096;
    /** Maximum export writes per {@code <mod_id>} within a rolling 1-second window. */
    public static final int RATE_LIMIT_PER_SEC = 16;

    /** Result code: export succeeded. */
    public static final int OK = 0;
    /** Result code: {@code gameDir} is unset or missing. */
    public static final int ERR_NOT_FOUND = -1;
    /** Result code: invalid {@code mod_id} or relative path. */
    public static final int ERR_BAD_PATH = -2;
    /** Result code: payload exceeds {@link #MAX_FILE_BYTES}. */
    public static final int ERR_TOO_LARGE = -3;
    /** Result code: symlink, junction, or reparse point encountered. */
    public static final int ERR_SYMLINK = -4;
    /** Result code: OS I/O error. */
    public static final int ERR_IO = -5;
    /** Result code: an intermediate path component exists and is not a directory. */
    public static final int ERR_NOT_DIR = -6;
    /** Result code: the target leaf exists and is not a regular file. */
    public static final int ERR_NOT_FILE = -7;
    /** Result code: extension is not in the {@code .png/.json/.txt/.csv} allowlist. */
    public static final int ERR_BAD_EXT = -8;
    /** Result code: {@code .png} payload does not begin with the 8-byte PNG signature. */
    public static final int ERR_BAD_MAGIC = -9;
    /** Result code: per-mod total byte or file-count quota exceeded. */
    public static final int ERR_QUOTA = -10;
    /** Result code: per-mod rolling 1-second write rate limit exceeded. */
    public static final int ERR_RATE_LIMIT = -11;

    private static final int FILE_ATTRIBUTE_REPARSE_POINT = 0x0400;
    private static final long RATE_WINDOW_NS = 1_000_000_000L;
    private static final int MAX_DIR_DEPTH = 32;
    private static final byte[] PNG_MAGIC = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private static final Object LOCK = new Object();
    private static final HashMap<String, ArrayDeque<Long>> RATE_BY_MOD = new HashMap<>();
    private static final AtomicLong TMP_SEQ = new AtomicLong(1L);

    private ModExportWriter() {}

    /**
     * Returns {@code true} when {@code modId} matches {@code marrow.files_is_valid_mod_id}:
     * {@code 1..=64} ASCII bytes in {@code [a-z0-9_-]}, no leading {@code -}, not {@code "marrow"},
     * and not a Windows reserved device name.
     */
    public static boolean isValidModId(String modId) {
        if (modId == null || modId.isEmpty() || modId.length() > MAX_MOD_ID_BYTES) {
            return false;
        }
        if (modId.charAt(0) == '-' || "marrow".equals(modId)) {
            return false;
        }
        for (int i = 0; i < modId.length(); i++) {
            char c = modId.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
            if (!ok) {
                return false;
            }
        }
        return !isWindowsReservedSegment(modId);
    }

    /** Returns {@code true} when {@code seg} is a Windows reserved device name (with or without extension). */
    public static boolean isWindowsReservedSegment(String seg) {
        if (seg == null || seg.isEmpty()) {
            return false;
        }
        int dot = seg.indexOf('.');
        String stem = dot >= 0 ? seg.substring(0, dot) : seg;
        int end = stem.length();
        while (end > 0 && stem.charAt(end - 1) == ' ') {
            end--;
        }
        if (end == 0) {
            return false;
        }
        String lower = stem.substring(0, end).toLowerCase(Locale.ROOT);
        if ("con".equals(lower) || "prn".equals(lower) || "aux".equals(lower) || "nul".equals(lower)
            || "conin$".equals(lower) || "conout$".equals(lower)) {
            return true;
        }
        if (lower.length() == 4 && (lower.startsWith("com") || lower.startsWith("lpt"))) {
            char d = lower.charAt(3);
            return d >= '1' && d <= '9';
        }
        return false;
    }

    /**
     * Validates a slash-separated relative export path and its extension.
     * Returns {@link #OK}, {@link #ERR_BAD_PATH}, or {@link #ERR_BAD_EXT}.
     */
    public static int validateExportRelPath(String relPath) {
        if (relPath == null || relPath.isEmpty()) {
            return ERR_BAD_PATH;
        }
        byte[] utf8 = relPath.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_PATH_BYTES) {
            return ERR_BAD_PATH;
        }
        if (relPath.charAt(0) == '/' || relPath.charAt(relPath.length() - 1) == '/') {
            return ERR_BAD_PATH;
        }
        for (int i = 0; i < relPath.length(); i++) {
            char c = relPath.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '\\' || c == ':'
                || c == '<' || c == '>' || c == '"' || c == '|' || c == '?' || c == '*') {
                return ERR_BAD_PATH;
            }
            if (Character.isSurrogate(c)) {
                if (!Character.isHighSurrogate(c) || i + 1 >= relPath.length()
                    || !Character.isLowSurrogate(relPath.charAt(i + 1))) {
                    return ERR_BAD_PATH;
                }
                i++;
            }
        }
        String[] parts = relPath.split("/", -1);
        if (parts.length == 0 || parts.length > MAX_DIR_DEPTH) {
            return ERR_BAD_PATH;
        }
        for (String seg : parts) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                return ERR_BAD_PATH;
            }
            char last = seg.charAt(seg.length() - 1);
            if (last == '.' || last == ' ') {
                return ERR_BAD_PATH;
            }
            if (isWindowsReservedSegment(seg)) {
                return ERR_BAD_PATH;
            }
        }
        String leaf = parts[parts.length - 1];
        if (!hasAllowedExtension(leaf)) {
            return ERR_BAD_EXT;
        }
        return OK;
    }

    /** Returns {@code true} when {@code leaf} has a non-empty stem and an allowlisted extension. */
    public static boolean hasAllowedExtension(String leaf) {
        if (leaf == null) {
            return false;
        }
        int dot = leaf.lastIndexOf('.');
        if (dot <= 0 || dot == leaf.length() - 1) {
            return false;
        }
        String ext = leaf.substring(dot).toLowerCase(Locale.ROOT);
        return ".png".equals(ext) || ".json".equals(ext) || ".txt".equals(ext) || ".csv".equals(ext);
    }

    /** Returns {@code true} when {@code data[off..off+len)} starts with the 8-byte PNG signature. */
    public static boolean hasPngMagic(byte[] data, int off, int len) {
        if (data == null || len < PNG_MAGIC.length || off < 0 || off > data.length - len) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (data[off + i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Handles a {@link HostQueryCodec#OP_FILES_WRITE_EXPORT} request:
     * {@code [mod_id_len:u32][path_len:u32][data_len:u32][mod_id UTF-8][path UTF-8][data]}.
     * Writes a 4-byte LE {@code i32} result code into {@code out} and returns {@code 4L}.
     */
    public static long handleHostQuery(Path gameDir, boolean dedicatedServer, byte[] in, byte[] out) {
        if (out == null || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (dedicatedServer) {
            return writeI32(out, ERR_IO);
        }
        if (in == null || in.length < 12) {
            return writeI32(out, ERR_BAD_PATH);
        }
        int modLen = Xxh64.le32(in, 0);
        int pathLen = Xxh64.le32(in, 4);
        int dataLen = Xxh64.le32(in, 8);
        if (modLen <= 0 || modLen > MAX_MOD_ID_BYTES
            || pathLen <= 0 || pathLen > MAX_PATH_BYTES
            || dataLen < 0) {
            return writeI32(out, ERR_BAD_PATH);
        }
        if (dataLen > MAX_FILE_BYTES) {
            return writeI32(out, ERR_TOO_LARGE);
        }
        long total = 12L + modLen + pathLen + dataLen;
        if (total != in.length) {
            return writeI32(out, ERR_BAD_PATH);
        }
        String modId = new String(in, 12, modLen, StandardCharsets.UTF_8);
        String relPath = new String(in, 12 + modLen, pathLen, StandardCharsets.UTF_8);
        int rc = writeExport(gameDir, modId, relPath, in, 12 + modLen + pathLen, dataLen);
        return writeI32(out, rc);
    }

    /**
     * Ensures {@code <gameDir>/exports/<modId>} exists without following symlinks or reparse points.
     * Returns the normalized directory path, or {@code null} when invalid or unsafe.
     */
    public static Path ensureModExportDir(Path gameDir, String modId) throws IOException {
        if (gameDir == null || !isValidModId(modId)) {
            return null;
        }
        Path base = gameDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(base)) {
            return null;
        }
        Path baseReal = base.toRealPath();
        Path exportsDir = base.resolve(EXPORTS_DIR_NAME);
        if (ensureSafeDir(exportsDir, baseReal) != OK) {
            return null;
        }
        Path modDir = exportsDir.resolve(modId);
        if (ensureSafeDir(modDir, exportsDir.toRealPath()) != OK) {
            return null;
        }
        return modDir;
    }

    /** Writes {@code data[off..off+len)} atomically to {@code <gameDir>/exports/<modId>/<relPath>}. */
    public static int writeExport(Path gameDir, String modId, String relPath, byte[] data, int off, int len) {
        return writeExportWithLimits(
            gameDir, modId, relPath, data, off, len,
            MAX_TOTAL_BYTES, MAX_FILES_PER_MOD, RATE_LIMIT_PER_SEC, System.nanoTime()
        );
    }

    /** Package-private/testable overload with explicit quota and clock parameters. */
    public static int writeExportWithLimits(
        Path gameDir,
        String modId,
        String relPath,
        byte[] data,
        int off,
        int len,
        long maxTotalBytes,
        int maxFiles,
        int rateLimitPerSec,
        long nowNs
    ) {
        if (!isValidModId(modId)) {
            return ERR_BAD_PATH;
        }
        int pathRc = validateExportRelPath(relPath);
        if (pathRc != OK) {
            return pathRc;
        }
        if (data == null || off < 0 || len < 0 || off > data.length - len) {
            return ERR_BAD_PATH;
        }
        if (len > MAX_FILE_BYTES) {
            return ERR_TOO_LARGE;
        }
        if (relPath.toLowerCase(Locale.ROOT).endsWith(".png") && !hasPngMagic(data, off, len)) {
            return ERR_BAD_MAGIC;
        }
        if (gameDir == null) {
            return ERR_NOT_FOUND;
        }
        Path base = gameDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(base)) {
            return ERR_NOT_FOUND;
        }
        synchronized (LOCK) {
            if (!consumeRateLocked(modId, rateLimitPerSec, nowNs)) {
                return ERR_RATE_LIMIT;
            }
            try {
                Path baseReal = base.toRealPath();
                Path exportsDir = base.resolve(EXPORTS_DIR_NAME);
                int rc = ensureSafeDir(exportsDir, baseReal);
                if (rc != OK) {
                    return rc;
                }
                Path exportsReal = exportsDir.toRealPath();
                Path modDir = exportsDir.resolve(modId);
                rc = ensureSafeDir(modDir, exportsReal);
                if (rc != OK) {
                    return rc;
                }
                Path modReal = modDir.toRealPath();

                String[] parts = relPath.split("/", -1);
                Path cur = modDir;
                Path curReal = modReal;
                for (int i = 0; i < parts.length - 1; i++) {
                    Path next = cur.resolve(parts[i]);
                    rc = ensureSafeDir(next, curReal);
                    if (rc != OK) {
                        return rc;
                    }
                    cur = next;
                    curReal = next.toRealPath();
                    if (!curReal.startsWith(modReal)) {
                        return ERR_SYMLINK;
                    }
                }

                Path dst = cur.resolve(parts[parts.length - 1]);
                long existingBytes = 0L;
                boolean existed = false;
                if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) {
                    if (isSymlinkOrReparse(dst)) {
                        return ERR_SYMLINK;
                    }
                    BasicFileAttributes attrs = Files.readAttributes(dst, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!attrs.isRegularFile()) {
                        return ERR_NOT_FILE;
                    }
                    if (!dst.toRealPath().startsWith(modReal)) {
                        return ERR_SYMLINK;
                    }
                    existed = true;
                    existingBytes = Math.max(0L, attrs.size());
                }

                long[] usage = scanUsage(modDir, maxFiles + 1);
                long curFiles = usage[0];
                long curBytes = usage[1];
                long newFiles = existed ? curFiles : (curFiles + 1L);
                long newBytes = Math.max(0L, curBytes - existingBytes) + (long) len;
                if (newFiles > maxFiles || newBytes > maxTotalBytes) {
                    return ERR_QUOTA;
                }

                Path tmp = null;
                boolean moved = false;
                try {
                    for (int attempt = 0; attempt < 8; attempt++) {
                        String tmpName = ".marrow-tmp-" + System.nanoTime() + "-" + TMP_SEQ.getAndIncrement() + ".part";
                        Path cand = cur.resolve(tmpName);
                        try (FileChannel ch = FileChannel.open(
                            cand,
                            StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE
                        )) {
                            tmp = cand;
                            ByteBuffer bb = ByteBuffer.wrap(data, off, len);
                            while (bb.hasRemaining()) {
                                ch.write(bb);
                            }
                            ch.force(false);
                            break;
                        } catch (FileAlreadyExistsException ignored) {
                            // Retry with a fresh sequence number.
                        }
                    }
                    if (tmp == null) {
                        return ERR_IO;
                    }
                    if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) {
                        if (isSymlinkOrReparse(dst)) {
                            return ERR_SYMLINK;
                        }
                        if (!Files.isRegularFile(dst, LinkOption.NOFOLLOW_LINKS)) {
                            return ERR_NOT_FILE;
                        }
                    }
                    Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    moved = true;
                    return OK;
                } finally {
                    if (tmp != null && !moved) {
                        try {
                            Files.deleteIfExists(tmp);
                        } catch (IOException ignored) {
                            // Best-effort cleanup of uncommitted temporary export file.
                        }
                    }
                }
            } catch (IOException | SecurityException e) {
                return ERR_IO;
            }
        }
    }

    /** Clears in-memory rate-limit buckets (for deterministic tests and shutdown). */
    public static void resetRateLimits() {
        synchronized (LOCK) {
            RATE_BY_MOD.clear();
        }
    }

    private static boolean consumeRateLocked(String modId, int limit, long nowNs) {
        if (limit <= 0) {
            return false;
        }
        ArrayDeque<Long> win = RATE_BY_MOD.computeIfAbsent(modId, k -> new ArrayDeque<>());
        while (!win.isEmpty() && nowNs - win.peekFirst().longValue() >= RATE_WINDOW_NS) {
            win.pollFirst();
        }
        if (win.size() >= limit) {
            return false;
        }
        win.addLast(Long.valueOf(nowNs));
        return true;
    }

    private static int ensureSafeDir(Path dir, Path expectedParentReal) throws IOException {
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            if (isSymlinkOrReparse(dir)) {
                return ERR_SYMLINK;
            }
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                return ERR_NOT_DIR;
            }
        } else {
            try {
                Files.createDirectory(dir);
            } catch (FileAlreadyExistsException e) {
                if (isSymlinkOrReparse(dir)) {
                    return ERR_SYMLINK;
                }
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    return ERR_NOT_DIR;
                }
            }
        }
        Path real = dir.toRealPath();
        if (!real.startsWith(expectedParentReal) || real.equals(expectedParentReal)) {
            return ERR_SYMLINK;
        }
        return OK;
    }

    /** Returns {@code true} for POSIX symlinks, Windows symlinks, and NTFS junctions/reparse points. */
    public static boolean isSymlinkOrReparse(Path p) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther()) {
            return true;
        }
        try {
            Object dos = Files.getAttribute(p, "dos:attributes", LinkOption.NOFOLLOW_LINKS);
            if (dos instanceof Integer bits && (bits.intValue() & FILE_ATTRIBUTE_REPARSE_POINT) != 0) {
                return true;
            }
        } catch (UnsupportedOperationException | IllegalArgumentException ignored) {
            // Non-DOS filesystem (Linux/macOS); BasicFileAttributes.isSymbolicLink/isOther suffices.
        }
        return false;
    }

    private static long[] scanUsage(Path modDir, int stopAfterFiles) throws IOException {
        long files = 0L;
        long bytes = 0L;
        ArrayDeque<Path> stack = new ArrayDeque<>();
        stack.push(modDir);
        while (!stack.isEmpty()) {
            Path d = stack.pop();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d)) {
                for (Path child : ds) {
                    if (isSymlinkOrReparse(child)) {
                        continue;
                    }
                    BasicFileAttributes a = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (a.isDirectory()) {
                        stack.push(child);
                    } else if (a.isRegularFile()) {
                        files++;
                        bytes += Math.max(0L, a.size());
                        if (files > stopAfterFiles) {
                            return new long[] { files, bytes };
                        }
                    }
                }
            }
        }
        return new long[] { files, bytes };
    }

    private static long writeI32(byte[] out, int v) {
        out[0] = (byte) v;
        out[1] = (byte) (v >>> 8);
        out[2] = (byte) (v >>> 16);
        out[3] = (byte) (v >>> 24);
        return 4L;
    }
}
