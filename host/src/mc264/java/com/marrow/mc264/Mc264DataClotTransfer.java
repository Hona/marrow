package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PackSyncCodec;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Bounded, server-safe chunked transfer and CLI verification helpers for Path A.5
 * {@code data_only} {@code .clot} entries over {@code marrow:pack_sync} ({@code DATA_REQ} /
 * {@code DATA_CHUNK}), plus the shared argv-only bounded {@code marrow} CLI subprocess runner.
 *
 * <p>Enforces {@code 512 KiB} chunks, {@code <= 32 MiB} per entry, {@code <= 64 MiB} total,
 * strict chunk-aligned sequential offsets, per-connection and global server rate/concurrency caps,
 * and strict temp-file cleanup on failure, cancel, or promotion into the shared store.
 */
public final class Mc264DataClotTransfer {
    public static final int CHUNK_BYTES = PackSyncCodec.MPS1_MAX_DATA_CHUNK_BYTES;
    public static final int MAX_ENTRY_BYTES = PackSyncCodec.MPS1_MAX_DATA_ENTRY_BYTES;
    public static final long MAX_TOTAL_BYTES = PackSyncCodec.MPS1_MAX_DATA_TOTAL_BYTES;

    /** Maximum {@code DATA_CHUNK} frames served per connection per server tick (2 MiB/tick). */
    public static final int MAX_CHUNKS_PER_TICK = 4;
    /** Maximum queued {@code DATA_REQ} frames buffered per connection while rate-limited. */
    public static final int MAX_PENDING_REQS_PER_CONN = 8;
    /** Maximum total {@code DATA_REQ} frames accepted per connection across its lifetime. */
    public static final int MAX_TOTAL_REQUESTS_PER_CONN = 512;
    /** Maximum total payload bytes served per connection (2x the 64 MiB manifest cap). */
    public static final long MAX_TOTAL_BYTES_SENT_PER_CONN = MAX_TOTAL_BYTES * 2L;
    /** Maximum {@code DATA_CHUNK} frames served globally across all connections per 50 ms window. */
    public static final int MAX_GLOBAL_CHUNKS_PER_WINDOW = 16;
    /** Maximum payload bytes served globally across all connections per 50 ms window (8 MiB). */
    public static final long MAX_GLOBAL_BYTES_PER_WINDOW = 8L * 1024L * 1024L;
    /** Global server-side rate-limit window duration (50 ms, one server tick at 20 TPS). */
    public static final long GLOBAL_WINDOW_NANOS = 50_000_000L;

    public static final int DEFAULT_VERIFY_MAX_STDOUT_BYTES = 262_144;
    public static final int DEFAULT_VERIFY_MAX_STDERR_BYTES = 65_536;
    private static final int MAX_NDJSON_LINE_BYTES = 1_048_576;

    private static final GlobalBudget DEFAULT_GLOBAL_BUDGET = new GlobalBudget();

    /**
     * Shared global chunk and byte budget across all concurrent configuring connections within a
     * fixed 50 ms (1-tick) window. When exhausted, callers defer requests to the next tick without
     * dropping valid downloads.
     */
    public static final class GlobalBudget {
        private final int maxChunks;
        private final long maxBytes;
        private final long windowNanos;
        private final LongSupplier nanoClock;
        private long windowStartNanos;
        private boolean initialized;
        private int chunksUsed;
        private long bytesUsed;

        public GlobalBudget() {
            this(MAX_GLOBAL_CHUNKS_PER_WINDOW, MAX_GLOBAL_BYTES_PER_WINDOW, GLOBAL_WINDOW_NANOS, System::nanoTime);
        }

        GlobalBudget(int maxChunks, long maxBytes, long windowNanos, LongSupplier nanoClock) {
            this.maxChunks = Math.max(1, maxChunks);
            this.maxBytes = Math.max(1L, maxBytes);
            this.windowNanos = Math.max(1L, windowNanos);
            this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        }

        /** Attempts to reserve {@code chunkBytes} in the current window; returns {@code false} to defer. */
        public synchronized boolean tryConsume(int chunkBytes) {
            if (chunkBytes <= 0) {
                return false;
            }
            long now = nanoClock.getAsLong();
            if (!initialized || now - windowStartNanos >= windowNanos) {
                initialized = true;
                windowStartNanos = now;
                chunksUsed = 0;
                bytesUsed = 0L;
            }
            if (chunksUsed >= maxChunks || (bytesUsed > 0L && chunkBytes > maxBytes - bytesUsed)) {
                return false;
            }
            if (chunkBytes > maxBytes && chunksUsed == 0) {
                return false;
            }
            chunksUsed++;
            bytesUsed += chunkBytes;
            return true;
        }
    }

    private Mc264DataClotTransfer() {}

    /** Server-side descriptor for one mounted, verified {@code data_only} {@code .clot}. */
    public record ServerDataEntry(int entryIdx, String id, Path path, String blake3Hex, int size) {
        public ServerDataEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(blake3Hex, "blake3Hex");
            if (entryIdx < 0 || entryIdx >= PackSyncCodec.MPS1_MAX_DATA_SLOTS) {
                throw new IllegalArgumentException("entryIdx out of range: " + entryIdx);
            }
            if (size <= 0 || size > MAX_ENTRY_BYTES) {
                throw new IllegalArgumentException("data_only size out of range: " + size);
            }
            if (!isLowerHex64(blake3Hex)) {
                throw new IllegalArgumentException("invalid 64-hex blake3 digest");
            }
            path = path.toAbsolutePath().normalize();
        }
    }

    /** Status returned by {@link ServerLimiter#submit} and {@link ServerLimiter#drain}. */
    public enum ServeStatus {
        SENT,
        QUEUED,
        INVALID,
        ABUSE,
        IO_ERROR
    }

    /**
     * Result of handling one server-side {@code DATA_REQ}. {@code error} is safe to send to the
     * client (never contains filesystem paths); {@code internalDetail} is for server-side logs only.
     */
    public record ServeResult(ServeStatus status, byte[] encodedChunk, String error, String internalDetail) {
        static ServeResult sent(byte[] frame) { return new ServeResult(ServeStatus.SENT, frame, null, null); }
        static ServeResult queued() { return new ServeResult(ServeStatus.QUEUED, null, null, null); }
        static ServeResult invalid(String err) { return new ServeResult(ServeStatus.INVALID, null, err, null); }
        static ServeResult abuse(String err) { return new ServeResult(ServeStatus.ABUSE, null, err, null); }
        static ServeResult ioError(String clientErr, String detail) {
            return new ServeResult(ServeStatus.IO_ERROR, null, clientErr, detail);
        }
    }

    /**
     * Per-connection server-side rate limiter and bounded queue for {@code DATA_REQ} handling.
     * Callers invoke all methods on the server thread.
     */
    public static final class ServerLimiter {
        private record QueuedReq(PackSyncCodec.DataReq req, ServerDataEntry entry) {}

        private final int maxChunksPerTick;
        private final int maxPending;
        private final int maxTotalRequests;
        private final long maxTotalBytes;
        private final GlobalBudget globalBudget;
        private final ArrayDeque<QueuedReq> pending = new ArrayDeque<>();
        private int chunksThisTick;
        private int totalRequests;
        private long totalBytesSent;

        public ServerLimiter() {
            this(DEFAULT_GLOBAL_BUDGET);
        }

        public ServerLimiter(GlobalBudget globalBudget) {
            this(MAX_CHUNKS_PER_TICK, MAX_PENDING_REQS_PER_CONN,
                MAX_TOTAL_REQUESTS_PER_CONN, MAX_TOTAL_BYTES_SENT_PER_CONN,
                globalBudget != null ? globalBudget : DEFAULT_GLOBAL_BUDGET);
        }

        ServerLimiter(int maxChunksPerTick, int maxPending, int maxTotalRequests, long maxTotalBytes) {
            this(maxChunksPerTick, maxPending, maxTotalRequests, maxTotalBytes, new GlobalBudget());
        }

        ServerLimiter(
            int maxChunksPerTick,
            int maxPending,
            int maxTotalRequests,
            long maxTotalBytes,
            GlobalBudget globalBudget
        ) {
            this.maxChunksPerTick = Math.max(1, maxChunksPerTick);
            this.maxPending = Math.max(0, maxPending);
            this.maxTotalRequests = Math.max(1, maxTotalRequests);
            this.maxTotalBytes = Math.max(1L, maxTotalBytes);
            this.globalBudget = Objects.requireNonNull(globalBudget, "globalBudget");
        }

        /** Resets the per-tick chunk budget. */
        public void onTick() {
            this.chunksThisTick = 0;
        }

        /** Returns the number of queued requests awaiting the next tick. */
        public int pendingCount() {
            return pending.size();
        }

        /** Clears any queued requests on disconnect or completion. */
        public void clear() {
            pending.clear();
        }

        /** Validates and either serves immediately or queues {@code req}. */
        public ServeResult submit(int nonce, PackSyncCodec.DataReq req, ServerDataEntry entry) {
            if (req == null || entry == null || req.entryIdx() != entry.entryIdx()) {
                return ServeResult.invalid("Unknown data_only entry index.");
            }
            int offset = req.offset();
            if (offset < 0 || offset >= entry.size()) {
                return ServeResult.invalid("data_only chunk offset out of range.");
            }
            if ((offset % CHUNK_BYTES) != 0) {
                return ServeResult.invalid("data_only chunk offset is not 512 KiB aligned.");
            }
            if (totalRequests >= maxTotalRequests) {
                return ServeResult.abuse("Too many data_only chunk requests.");
            }
            int chunkLen = Math.min(CHUNK_BYTES, entry.size() - offset);
            if (totalBytesSent > maxTotalBytes - chunkLen) {
                return ServeResult.abuse("Exceeded per-connection data_only transfer limit.");
            }
            totalRequests++;
            if (pending.isEmpty() && chunksThisTick < maxChunksPerTick) {
                return readAndEncode(nonce, entry, offset, chunkLen, req);
            }
            if (pending.size() >= maxPending) {
                return ServeResult.abuse("Too many concurrent data_only chunk requests.");
            }
            pending.addLast(new QueuedReq(req, entry));
            return ServeResult.queued();
        }

        /**
         * Drains up to the remaining per-tick chunk budget. Returns any terminal error encountered
         * (or {@code null} when draining succeeded cleanly).
         */
        public ServeResult drain(int nonce, Consumer<byte[]> chunkSender) {
            Objects.requireNonNull(chunkSender, "chunkSender");
            while (!pending.isEmpty() && chunksThisTick < maxChunksPerTick) {
                QueuedReq q = pending.peekFirst();
                int offset = q.req().offset();
                int chunkLen = Math.min(CHUNK_BYTES, q.entry().size() - offset);
                if (totalBytesSent > maxTotalBytes - chunkLen) {
                    pending.clear();
                    return ServeResult.abuse("Exceeded per-connection data_only transfer limit.");
                }
                if (!globalBudget.tryConsume(chunkLen)) {
                    return null;
                }
                pending.removeFirst();
                ServeResult res = readAndEncodeAcquired(nonce, q.entry(), offset, chunkLen);
                if (res.status() == ServeStatus.SENT) {
                    chunkSender.accept(res.encodedChunk());
                } else {
                    pending.clear();
                    return res;
                }
            }
            return null;
        }

        private ServeResult readAndEncode(
            int nonce,
            ServerDataEntry entry,
            int offset,
            int chunkLen,
            PackSyncCodec.DataReq req
        ) {
            if (!globalBudget.tryConsume(chunkLen)) {
                if (pending.size() >= maxPending) {
                    return ServeResult.abuse("Server data_only transfer queue is full.");
                }
                pending.addLast(new QueuedReq(req, entry));
                return ServeResult.queued();
            }
            return readAndEncodeAcquired(nonce, entry, offset, chunkLen);
        }

        private ServeResult readAndEncodeAcquired(int nonce, ServerDataEntry entry, int offset, int chunkLen) {
            Path path = entry.path();
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return ServeResult.ioError(
                    "Server data_only pack is no longer available.",
                    "data_only entry '" + entry.id() + "' missing or non-regular: " + path
                );
            }
            byte[] buf = new byte[chunkLen];
            try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
                long actual = ch.size();
                if (actual != entry.size()) {
                    return ServeResult.ioError(
                        "Server data_only pack changed on disk.",
                        "data_only entry '" + entry.id() + "' size changed (" + entry.size() + " -> " + actual + ")"
                    );
                }
                ByteBuffer bb = ByteBuffer.wrap(buf);
                long pos = offset;
                while (bb.hasRemaining()) {
                    int n = ch.read(bb, pos);
                    if (n <= 0) {
                        return ServeResult.ioError(
                            "Failed reading server data_only pack.",
                            "Unexpected EOF reading data_only entry '" + entry.id() + "' at offset " + pos
                        );
                    }
                    pos += n;
                }
            } catch (IOException e) {
                return ServeResult.ioError(
                    "Failed reading server data_only pack.",
                    "IOException reading data_only entry '" + entry.id() + "' (" + path + "): " + e.getMessage()
                );
            }
            byte[] frame = PackSyncCodec.encodeDataChunk(nonce, entry.entryIdx(), offset, entry.size(), buf, 0, chunkLen);
            chunksThisTick++;
            totalBytesSent += chunkLen;
            return ServeResult.sent(frame);
        }
    }

    /** Role of one streamed {@code DATA_REQ}/{@code DATA_CHUNK} payload. */
    public enum EntryRole {
        DATA_ONLY,
        SOURCE_CODE,
        SOURCE_ASSETS
    }

    /** One uncached Path A.5 {@code data_only} or Path B {@code source} archive queued for client download. */
    public record PendingEntry(int entryIdx, String id, String version, String blake3Hex, int expectedSize, EntryRole role) {
        public PendingEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(blake3Hex, "blake3Hex");
            role = role != null ? role : EntryRole.DATA_ONLY;
            if (entryIdx < 0 || entryIdx >= PackSyncCodec.MPS1_MAX_DATA_SLOTS) {
                throw new IllegalArgumentException("entryIdx out of range: " + entryIdx);
            }
            if (expectedSize <= 0 || expectedSize > MAX_ENTRY_BYTES) {
                throw new IllegalArgumentException("streamed entry exceeds 32 MiB limit: " + expectedSize);
            }
            String norm = blake3Hex.toLowerCase(Locale.ROOT);
            if (!isLowerHex64(norm)) {
                throw new IllegalArgumentException("invalid blake3 digest for " + id);
            }
            blake3Hex = norm;
        }

        public PendingEntry(int entryIdx, String id, String version, String blake3Hex, int expectedSize) {
            this(entryIdx, id, version, blake3Hex, expectedSize, EntryRole.DATA_ONLY);
        }
    }

    /** Next {@code DATA_REQ} coordinates to send to the server. */
    public record NextRequest(int entryIdx, int offset) {}

    /** Outcome of {@link ClientDownload#acceptChunk}. */
    public enum ChunkStatus {
        NEED_MORE,
        ENTRY_COMPLETE,
        ERROR
    }

    /** Result of feeding one {@code DATA_CHUNK} to {@link ClientDownload}. */
    public record ChunkOutcome(
        ChunkStatus status,
        PendingEntry completedEntry,
        Path tempFile,
        NextRequest nextRequest,
        String error
    ) {}

    /**
     * Client-side sequential downloader for Path A.5 {@code data_only} {@code .clot} entries.
     * Writes strictly validated chunks to a temporary file and removes all temporary files on
     * error or {@link #close()}.
     */
    public static final class ClientDownload implements Closeable {
        private final Path tempDir;
        private final List<PendingEntry> entries;
        private final long totalExpectedBytes;
        private final Set<Path> trackedTempFiles = new HashSet<>();
        private int cursor;
        private int currentReceived;
        private long totalReceivedBytes;
        private boolean awaitingVerify;
        private boolean closed;
        private Path currentTempFile;
        private FileChannel currentChannel;

        public ClientDownload(Path tempDir, List<PendingEntry> entries) {
            this.tempDir = Objects.requireNonNull(tempDir, "tempDir").toAbsolutePath().normalize();
            Objects.requireNonNull(entries, "entries");
            long sum = 0L;
            HashSet<Integer> seenIdx = new HashSet<>();
            for (PendingEntry e : entries) {
                Objects.requireNonNull(e, "entry");
                if (!seenIdx.add(Integer.valueOf(e.entryIdx()))) {
                    throw new IllegalArgumentException("Duplicate data_only entryIdx: " + e.entryIdx());
                }
                if (e.expectedSize() > MAX_TOTAL_BYTES - sum) {
                    throw new IllegalArgumentException("Total data_only download exceeds 64 MiB limit");
                }
                sum += e.expectedSize();
            }
            this.entries = List.copyOf(entries);
            this.totalExpectedBytes = sum;
        }

        public synchronized long totalExpectedBytes() {
            return totalExpectedBytes;
        }

        public synchronized long totalReceivedBytes() {
            return totalReceivedBytes;
        }

        public synchronized boolean isDone() {
            return cursor >= entries.size() && !awaitingVerify;
        }

        public synchronized PendingEntry currentEntry() {
            return cursor < entries.size() ? entries.get(cursor) : null;
        }

        /** Returns the next {@code DATA_REQ} to send, or {@code null} if finished or awaiting verify. */
        public synchronized NextRequest nextRequest() {
            if (closed || awaitingVerify || cursor >= entries.size()) {
                return null;
            }
            return new NextRequest(entries.get(cursor).entryIdx(), currentReceived);
        }

        /**
         * Validates and appends one {@code DATA_CHUNK}. On any mismatch or IO error, closes and
         * deletes all tracked temp files immediately.
         */
        public synchronized ChunkOutcome acceptChunk(PackSyncCodec.DataChunk chunk) {
            if (closed) {
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null, "Download is closed.");
            }
            if (awaitingVerify || cursor >= entries.size() || chunk == null) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null, "Unexpected DATA_CHUNK frame.");
            }
            PendingEntry cur = entries.get(cursor);
            if (chunk.entryIdx() != cur.entryIdx()) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null,
                    "DATA_CHUNK entry index mismatch (expected " + cur.entryIdx() + ", got " + chunk.entryIdx() + ").");
            }
            if (chunk.totalSize() != cur.expectedSize()) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null,
                    "DATA_CHUNK total size mismatch for " + cur.id() + ".");
            }
            if (chunk.offset() != currentReceived) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null,
                    "DATA_CHUNK offset mismatch for " + cur.id()
                        + " (expected " + currentReceived + ", got " + chunk.offset() + ").");
            }
            int expectedLen = Math.min(CHUNK_BYTES, cur.expectedSize() - currentReceived);
            byte[] bytes = chunk.bytes();
            if (bytes.length != expectedLen) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null,
                    "DATA_CHUNK length mismatch for " + cur.id()
                        + " (expected " + expectedLen + ", got " + bytes.length + ").");
            }
            try {
                if (currentChannel == null) {
                    Files.createDirectories(tempDir);
                    String suffix = switch (cur.role()) {
                        case DATA_ONLY -> ".clot.part";
                        case SOURCE_CODE -> ".marrow.part";
                        case SOURCE_ASSETS -> ".zip.part";
                    };
                    currentTempFile = Files.createTempFile(tempDir, "marrow-data-", suffix);
                    trackedTempFiles.add(currentTempFile);
                    currentChannel = FileChannel.open(
                        currentTempFile,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING
                    );
                }
                ByteBuffer bb = ByteBuffer.wrap(bytes);
                while (bb.hasRemaining()) {
                    currentChannel.write(bb);
                }
            } catch (IOException e) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null,
                    "Failed writing temporary data_only pack for " + cur.id() + ": " + e.getMessage());
            }
            currentReceived += bytes.length;
            totalReceivedBytes += bytes.length;
            if (currentReceived < cur.expectedSize()) {
                return new ChunkOutcome(
                    ChunkStatus.NEED_MORE,
                    null,
                    null,
                    new NextRequest(cur.entryIdx(), currentReceived),
                    null
                );
            }
            Path finishedFile = currentTempFile;
            try {
                currentChannel.force(false);
                currentChannel.close();
            } catch (IOException e) {
                close();
                return new ChunkOutcome(ChunkStatus.ERROR, null, null, null,
                    "Failed closing temporary data_only pack for " + cur.id() + ": " + e.getMessage());
            } finally {
                currentChannel = null;
            }
            currentTempFile = null;
            awaitingVerify = true;
            return new ChunkOutcome(ChunkStatus.ENTRY_COMPLETE, cur, finishedFile, null, null);
        }

        /**
         * Marks the currently completed entry as verified, deletes its temp file if still present,
         * and advances to the next entry.
         */
        public synchronized NextRequest markEntryVerified(int entryIdx, Path tempFile) {
            releaseTempFile(tempFile);
            return markEntryStaged(entryIdx);
        }

        /**
         * Advances past a completed entry while retaining its temporary file in
         * {@link #trackedTempFiles} until {@link #releaseTempFile(Path)} or {@link #close()}
         * (used while fetching a {@code source} mod's companion {@code assets.zip}).
         */
        public synchronized NextRequest markEntryStaged(int entryIdx) {
            if (closed || !awaitingVerify || cursor >= entries.size()) {
                return null;
            }
            if (entries.get(cursor).entryIdx() != entryIdx) {
                return null;
            }
            awaitingVerify = false;
            cursor++;
            currentReceived = 0;
            return nextRequest();
        }

        /** Removes {@code tempFile} from tracking and deletes it if still present. */
        public synchronized void releaseTempFile(Path tempFile) {
            if (tempFile != null) {
                trackedTempFiles.remove(tempFile);
                deleteQuietly(tempFile);
            }
        }

        @Override
        public synchronized void close() {
            closed = true;
            awaitingVerify = false;
            if (currentChannel != null) {
                try {
                    currentChannel.close();
                } catch (IOException ignored) {
                    // Best-effort close before deleting temp file.
                } finally {
                    currentChannel = null;
                }
            }
            currentTempFile = null;
            for (Path p : trackedTempFiles) {
                deleteQuietly(p);
            }
            trackedTempFiles.clear();
        }
    }

    /** Result of running {@code marrow sync --verify-data-clot ... --store --json}. */
    public record VerifyResult(boolean ok, Path storePath, String blake3, long size, String error) {
        static VerifyResult fail(String error) {
            return new VerifyResult(false, null, "", 0L, error);
        }
    }

    /** Result of one bounded, argv-only CLI subprocess invocation. */
    public record CliRunResult(
        int exitCode,
        boolean timedOut,
        boolean cancelled,
        boolean stdoutTruncated,
        String stdout,
        String stderr,
        String ioError
    ) {}

    /** Builds the argv-only command for {@code marrow sync --verify-data-clot}. */
    public static List<String> buildVerifyCommand(Path cliExe, Path tempFile, String blake3Hex) {
        Objects.requireNonNull(cliExe, "cliExe");
        Objects.requireNonNull(tempFile, "tempFile");
        String norm = Objects.requireNonNull(blake3Hex, "blake3Hex").toLowerCase(Locale.ROOT);
        if (!isLowerHex64(norm)) {
            throw new IllegalArgumentException("Invalid 64-hex blake3 digest");
        }
        List<String> argv = new ArrayList<>(8);
        argv.add(cliExe.toAbsolutePath().normalize().toString());
        argv.add("sync");
        argv.add("--verify-data-clot");
        argv.add(tempFile.toAbsolutePath().normalize().toString());
        argv.add("--blake3");
        argv.add(norm);
        argv.add("--store");
        argv.add("--json");
        return List.copyOf(argv);
    }

    /** Parses the final NDJSON {@code result} line emitted by {@code marrow sync --verify-data-clot --store --json}. */
    public static VerifyResult parseVerifyOutput(
        String stdout,
        int exitCode,
        String expectedBlake3,
        long expectedSize
    ) {
        String wantB3 = expectedBlake3 == null ? "" : expectedBlake3.toLowerCase(Locale.ROOT);
        if (!isLowerHex64(wantB3) || expectedSize <= 0L || expectedSize > MAX_ENTRY_BYTES) {
            return VerifyResult.fail("Invalid expected data_only digest or size.");
        }
        JsonObject resultObj = findLastResultEvent(stdout);
        if (resultObj == null) {
            return VerifyResult.fail("marrow sync --verify-data-clot returned no JSON result (exit " + exitCode + ").");
        }
        boolean ok = getBool(resultObj, "ok", false);
        if (exitCode != 0 || !ok) {
            String err = joinErrors(resultObj);
            return VerifyResult.fail(err.isEmpty()
                ? ("data_only .clot verification failed (exit " + exitCode + ").")
                : err);
        }
        String mode = getStr(resultObj, "mode");
        if (!"verify_data_clot".equals(mode)) {
            return VerifyResult.fail("Unexpected verifier mode: " + mode);
        }
        boolean stored = getBool(resultObj, "stored", false);
        String gotB3 = getStr(resultObj, "blake3").toLowerCase(Locale.ROOT);
        long gotSize = getLong(resultObj, "size", -1L);
        String storePathStr = getStr(resultObj, "store_path");
        if (!stored || storePathStr.isEmpty()) {
            return VerifyResult.fail("Verifier did not store the data_only .clot.");
        }
        if (!wantB3.equals(gotB3)) {
            return VerifyResult.fail("Verified data_only BLAKE3 mismatch.");
        }
        if (gotSize != expectedSize) {
            return VerifyResult.fail("Verified data_only size mismatch.");
        }
        try {
            Path sp = Path.of(storePathStr);
            if (!sp.isAbsolute()) {
                return VerifyResult.fail("Verifier returned a non-absolute store_path.");
            }
            return new VerifyResult(true, sp.normalize(), gotB3, gotSize, null);
        } catch (InvalidPathException e) {
            return VerifyResult.fail("Verifier returned an invalid store_path.");
        }
    }

    /**
     * Verifies and promotes {@code tempFile} into the shared Marrow data store via
     * {@code marrow sync --verify-data-clot <file> --blake3 <hex> --store --json}.
     * Always deletes {@code tempFile} before returning (on both success and failure).
     */
    public static VerifyResult verifyAndStore(
        Path cliExe,
        Path tempFile,
        String expectedBlake3,
        int expectedSize,
        Duration timeout,
        AtomicReference<Process> activeProc,
        BooleanSupplier cancelled
    ) {
        try {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return VerifyResult.fail("Cancelled.");
            }
            if (tempFile == null || !Files.isRegularFile(tempFile, LinkOption.NOFOLLOW_LINKS)) {
                return VerifyResult.fail("Temporary data_only file is missing.");
            }
            long actualSize;
            try {
                actualSize = Files.size(tempFile);
            } catch (IOException e) {
                return VerifyResult.fail("Could not stat temporary data_only file: " + e.getMessage());
            }
            if (actualSize != expectedSize) {
                return VerifyResult.fail("Downloaded data_only file size mismatch (expected "
                    + expectedSize + ", got " + actualSize + ").");
            }
            List<String> argv = buildVerifyCommand(cliExe, tempFile, expectedBlake3);
            CliRunResult run = runBoundedCli(
                argv,
                timeout,
                DEFAULT_VERIFY_MAX_STDOUT_BYTES,
                DEFAULT_VERIFY_MAX_STDERR_BYTES,
                null,
                activeProc,
                cancelled
            );
            if (run.cancelled()) {
                return VerifyResult.fail("Cancelled.");
            }
            if (run.timedOut()) {
                return VerifyResult.fail("Timed out verifying data_only .clot.");
            }
            if (run.ioError() != null) {
                return VerifyResult.fail("Failed running marrow CLI verifier: " + run.ioError());
            }
            if (run.stdoutTruncated()) {
                return VerifyResult.fail("marrow CLI verifier output exceeded size limit.");
            }
            VerifyResult parsed = parseVerifyOutput(run.stdout(), run.exitCode(), expectedBlake3, expectedSize);
            if (!parsed.ok()) {
                return parsed;
            }
            if (!Files.isRegularFile(parsed.storePath(), LinkOption.NOFOLLOW_LINKS)) {
                return VerifyResult.fail("Verified data_only .clot missing from store.");
            }
            try {
                if (Files.size(parsed.storePath()) != expectedSize) {
                    return VerifyResult.fail("Stored data_only .clot size mismatch.");
                }
            } catch (IOException e) {
                return VerifyResult.fail("Could not stat stored data_only .clot: " + e.getMessage());
            }
            return parsed;
        } finally {
            deleteQuietly(tempFile);
        }
    }

    /** Result of running {@code marrow sync --compile-source ... --allow-source-mods --store --json}. */
    public record SourceCompileResult(
        boolean ok,
        String id,
        String version,
        Path storePath,
        String sourceBlake3,
        String assetsBlake3,
        String clotBlake3,
        long clotSize,
        boolean cached,
        long capsMask,
        long allowedSvcMask,
        long sensitiveSvcMask,
        List<String> caps,
        List<String> sensitiveCaps,
        String error
    ) {
        public SourceCompileResult {
            caps = caps != null ? List.copyOf(caps) : List.of();
            sensitiveCaps = sensitiveCaps != null ? List.copyOf(sensitiveCaps) : List.of();
        }

        static SourceCompileResult fail(String error) {
            return new SourceCompileResult(
                false, "", "", null, "", "", "", 0L, false, 0L, 0L, 0L, List.of(), List.of(), error
            );
        }
    }

    /**
     * Strips {@code MARROW_TOKEN} and {@code MARROW_*_TOKEN} (case-insensitive) from {@code env},
     * enforces offline local-toolchain and silent-audio settings ({@code BLOOD_OFFLINE=1},
     * {@code BLOOD_TOOLCHAIN_AUTO=0}, {@code BLOOD_TOOLCHAIN=local}, {@code ALSOFT_DRIVERS=null}),
     * and pins {@code MARROW_BLOOD} when {@code bloodExe} is non-null.
     */
    public static void sanitizeSandboxProcessEnv(Map<String, String> env, Path bloodExe) {
        Objects.requireNonNull(env, "env");
        env.keySet().removeIf(k -> {
            if (k == null) {
                return true;
            }
            String lo = k.toLowerCase(Locale.ROOT);
            return "marrow_token".equals(lo)
                || (lo.startsWith("marrow_") && lo.endsWith("_token"))
                || "blood_offline".equals(lo)
                || "blood_toolchain_auto".equals(lo)
                || "blood_toolchain".equals(lo)
                || "alsoft_drivers".equals(lo)
                || (bloodExe != null && "marrow_blood".equals(lo));
        });
        env.put("BLOOD_OFFLINE", "1");
        env.put("BLOOD_TOOLCHAIN_AUTO", "0");
        env.put("BLOOD_TOOLCHAIN", "local");
        env.put("ALSOFT_DRIVERS", "null");
        if (bloodExe != null) {
            env.put("MARROW_BLOOD", bloodExe.toAbsolutePath().normalize().toString());
        }
    }

    /** Builds the argv-only command for {@code marrow sync --compile-source}. */
    public static List<String> buildCompileSourceCommand(
        Path cliExe,
        Path sourceFile,
        String sourceBlake3,
        String id,
        String version,
        Path assetsFile,
        String assetsBlake3,
        Long declaredCapsMask,
        boolean allowInputWrite
    ) {
        Objects.requireNonNull(cliExe, "cliExe");
        Objects.requireNonNull(sourceFile, "sourceFile");
        String srcB3 = Objects.requireNonNull(sourceBlake3, "sourceBlake3").toLowerCase(Locale.ROOT);
        if (!isLowerHex64(srcB3)) {
            throw new IllegalArgumentException("Invalid 64-hex source blake3 digest");
        }
        if (!PackSyncCodec.isValidModId(id) || PackSyncCodec.isReservedRemoteModId(id)) {
            throw new IllegalArgumentException("Invalid or reserved source mod id");
        }
        if (!PackSyncCodec.isValidSemVer(version)) {
            throw new IllegalArgumentException("Invalid source mod SemVer version");
        }
        boolean hasAssets = assetsFile != null || (assetsBlake3 != null && !assetsBlake3.isEmpty());
        String ab3 = "";
        if (hasAssets) {
            if (assetsFile == null || assetsBlake3 == null) {
                throw new IllegalArgumentException("assetsFile and assetsBlake3 must be provided together");
            }
            ab3 = assetsBlake3.toLowerCase(Locale.ROOT);
            if (!isLowerHex64(ab3)) {
                throw new IllegalArgumentException("Invalid 64-hex assets blake3 digest");
            }
        }
        List<String> argv = new ArrayList<>(20);
        argv.add(cliExe.toAbsolutePath().normalize().toString());
        argv.add("sync");
        argv.add("--compile-source");
        argv.add(sourceFile.toAbsolutePath().normalize().toString());
        argv.add("--blake3");
        argv.add(srcB3);
        argv.add("--allow-source-mods");
        argv.add("--id");
        argv.add(id);
        argv.add("--version");
        argv.add(version);
        if (hasAssets) {
            argv.add("--assets");
            argv.add(assetsFile.toAbsolutePath().normalize().toString());
            argv.add("--assets-blake3");
            argv.add(ab3);
        }
        if (declaredCapsMask != null) {
            argv.add("--declared-caps");
            argv.add(TrustedServersStore.formatHexMask(declaredCapsMask.longValue()));
        }
        if (allowInputWrite) {
            argv.add("--allow-input-write");
        }
        argv.add("--store");
        argv.add("--json");
        return List.copyOf(argv);
    }

    /** Strictly parses and policy-checks the final NDJSON {@code result} from {@code marrow sync --compile-source}. */
    public static SourceCompileResult parseCompileSourceOutput(
        String stdout,
        int exitCode,
        String expectedId,
        String expectedVersion,
        String expectedSourceBlake3,
        String expectedAssetsBlake3,
        Long declaredCapsMask,
        boolean allowInputWrite
    ) {
        String wantSrc = expectedSourceBlake3 == null ? "" : expectedSourceBlake3.toLowerCase(Locale.ROOT);
        String wantAssets = expectedAssetsBlake3 == null ? "" : expectedAssetsBlake3.toLowerCase(Locale.ROOT);
        if (!isLowerHex64(wantSrc) || (!wantAssets.isEmpty() && !isLowerHex64(wantAssets))) {
            return SourceCompileResult.fail("Invalid expected source or assets BLAKE3 digest.");
        }
        JsonObject obj = findLastResultEvent(stdout);
        if (obj == null) {
            return SourceCompileResult.fail("marrow sync --compile-source returned no JSON result (exit " + exitCode + ").");
        }
        boolean ok = getBool(obj, "ok", false);
        if (exitCode != 0 || !ok) {
            String err = joinErrors(obj);
            return SourceCompileResult.fail(err.isEmpty()
                ? ("Source mod compilation failed (exit " + exitCode + ").")
                : err);
        }
        String mode = getStr(obj, "mode");
        if (!"compile_source".equals(mode)) {
            return SourceCompileResult.fail("Unexpected compiler mode: " + mode);
        }
        String gotId = getStr(obj, "id");
        String gotVer = getStr(obj, "version");
        if (!Objects.equals(expectedId, gotId) || !Objects.equals(expectedVersion, gotVer)) {
            return SourceCompileResult.fail("Compiled source mod identity mismatch.");
        }
        String gotSrc = getStr(obj, "blake3").toLowerCase(Locale.ROOT);
        String gotAssets = getStr(obj, "assets_blake3").toLowerCase(Locale.ROOT);
        if (!wantSrc.equals(gotSrc) || !wantAssets.equals(gotAssets)) {
            return SourceCompileResult.fail("Compiled source mod archive BLAKE3 mismatch.");
        }
        boolean stored = getBool(obj, "stored", false);
        boolean cached = getBool(obj, "cached", false);
        String clotB3 = getStr(obj, "clot_blake3").toLowerCase(Locale.ROOT);
        long clotSize = getLong(obj, "clot_size", -1L);
        String storePathStr = getStr(obj, "store_path");
        if (!stored || storePathStr.isEmpty()) {
            return SourceCompileResult.fail("Compiler did not store the compiled source .clot.");
        }
        if (!isLowerHex64(clotB3) || clotSize <= 0L || clotSize > PackSyncCodec.MPS1_MAX_PATH_A_LAYER_BYTES) {
            return SourceCompileResult.fail("Compiled source .clot digest or size is invalid.");
        }
        final long capsMask;
        final long allowedSvc;
        final long sensSvc;
        try {
            capsMask = TrustedServersStore.parseHexU64Strict(getStr(obj, "caps_mask_hex"));
            allowedSvc = TrustedServersStore.parseHexU64Strict(getStr(obj, "allowed_svc_mask_hex"));
            sensSvc = TrustedServersStore.parseHexU64Strict(getStr(obj, "sensitive_svc_mask_hex"));
        } catch (IllegalArgumentException e) {
            return SourceCompileResult.fail("Compiled source mod returned invalid capability mask.");
        }
        long forbiddenSourceCaps = TrustedServersStore.CAP_MIC | TrustedServersStore.CAP_FILES;
        if (TrustedServersStore.hasRemoteDeniedOrUnknownBits(capsMask) || (capsMask & forbiddenSourceCaps) != 0L) {
            return SourceCompileResult.fail("Compiled source mod declares forbidden capabilities.");
        }
        long inputWriteCaps = TrustedServersStore.CAP_INPUT_WRITE | TrustedServersStore.CAP_MENU_WRITE;
        if (!allowInputWrite && (capsMask & inputWriteCaps) != 0L) {
            return SourceCompileResult.fail("Compiled source mod declares unconsented sensitive capabilities.");
        }
        if (declaredCapsMask != null && (capsMask & ~declaredCapsMask.longValue()) != 0L) {
            return SourceCompileResult.fail("Compiled source mod escalated capabilities beyond server offer.");
        }
        if ((allowedSvc & TrustedServersStore.SVC_BIT_ADMIN) != 0L
            || (allowedSvc & ~HostCoreRuntime.SVC_ALL_MASK) != 0L
            || (allowedSvc & TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK) != 0L) {
            return SourceCompileResult.fail("Compiled source mod returned disallowed base service mask.");
        }
        long allowedSensSvc = allowInputWrite
            ? (TrustedServersStore.SVC_BIT_INPUT_WRITE | TrustedServersStore.SVC_BIT_MENU_WRITE)
            : 0L;
        if ((sensSvc & ~allowedSensSvc) != 0L) {
            return SourceCompileResult.fail("Compiled source mod returned disallowed sensitive service mask.");
        }
        List<String> caps = getStrList(obj.get("caps"));
        List<String> sensCaps = getStrList(obj.get("sensitive_caps"));
        try {
            Path sp = Path.of(storePathStr);
            if (!sp.isAbsolute()) {
                return SourceCompileResult.fail("Compiler returned a non-absolute store_path.");
            }
            return new SourceCompileResult(
                true, gotId, gotVer, sp.normalize(), gotSrc, gotAssets, clotB3, clotSize,
                cached, capsMask, allowedSvc, sensSvc, caps, sensCaps, null
            );
        } catch (InvalidPathException e) {
            return SourceCompileResult.fail("Compiler returned an invalid store_path.");
        }
    }

    /**
     * Verifies exact file size and outer BLAKE3-256 of {@code sourceFile} (and optional
     * {@code assetsFile}), then delegates strict archive validation, sandbox checking, isolated
     * compilation, and atomic store promotion to {@code marrow sync --compile-source}.
     * Always deletes {@code sourceFile} and {@code assetsFile} before returning.
     */
    public static SourceCompileResult compileAndStoreSource(
        Path cliExe,
        Path bloodExe,
        Path sourceFile,
        String expectedSourceBlake3,
        int expectedSourceSize,
        String id,
        String version,
        Path assetsFile,
        String expectedAssetsBlake3,
        int expectedAssetsSize,
        Long declaredCapsMask,
        boolean allowInputWrite,
        Duration timeout,
        Consumer<String> onStdoutLine,
        AtomicReference<Process> activeProc,
        BooleanSupplier cancelled
    ) {
        try {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return SourceCompileResult.fail("Cancelled.");
            }
            if (bloodExe == null || !Files.isRegularFile(bloodExe)) {
                return SourceCompileResult.fail("No local Blood toolchain is available.");
            }
            String srcErr = verifyTempArchiveDigest(sourceFile, expectedSourceBlake3, expectedSourceSize, "source .marrow");
            if (srcErr != null) {
                return SourceCompileResult.fail(srcErr);
            }
            boolean hasAssets = expectedAssetsBlake3 != null && !expectedAssetsBlake3.isEmpty();
            if (hasAssets) {
                String aErr = verifyTempArchiveDigest(assetsFile, expectedAssetsBlake3, expectedAssetsSize, "source assets.zip");
                if (aErr != null) {
                    return SourceCompileResult.fail(aErr);
                }
            } else if (assetsFile != null || expectedAssetsSize != 0) {
                return SourceCompileResult.fail("Unexpected companion assets archive for source mod.");
            }
            List<String> argv = buildCompileSourceCommand(
                cliExe, sourceFile, expectedSourceBlake3, id, version,
                hasAssets ? assetsFile : null, hasAssets ? expectedAssetsBlake3 : null,
                declaredCapsMask, allowInputWrite
            );
            CliRunResult run = runBoundedCli(
                argv,
                timeout,
                DEFAULT_VERIFY_MAX_STDOUT_BYTES,
                DEFAULT_VERIFY_MAX_STDERR_BYTES,
                onStdoutLine,
                activeProc,
                cancelled,
                env -> sanitizeSandboxProcessEnv(env, bloodExe)
            );
            if (run.cancelled()) {
                return SourceCompileResult.fail("Cancelled.");
            }
            if (run.timedOut()) {
                return SourceCompileResult.fail("Timed out checking or compiling remote source mod.");
            }
            if (run.ioError() != null) {
                return SourceCompileResult.fail("Failed running marrow CLI source compiler: " + run.ioError());
            }
            if (run.stdoutTruncated()) {
                return SourceCompileResult.fail("marrow CLI source compiler output exceeded size limit.");
            }
            SourceCompileResult parsed = parseCompileSourceOutput(
                run.stdout(), run.exitCode(), id, version,
                expectedSourceBlake3, hasAssets ? expectedAssetsBlake3 : "",
                declaredCapsMask, allowInputWrite
            );
            if (!parsed.ok()) {
                return parsed;
            }
            if (!Files.isRegularFile(parsed.storePath(), LinkOption.NOFOLLOW_LINKS)) {
                return SourceCompileResult.fail("Compiled source .clot missing from store.");
            }
            try {
                if (Files.size(parsed.storePath()) != parsed.clotSize()) {
                    return SourceCompileResult.fail("Stored compiled source .clot size mismatch.");
                }
            } catch (IOException e) {
                return SourceCompileResult.fail("Could not stat stored compiled source .clot: " + e.getMessage());
            }
            return parsed;
        } finally {
            deleteQuietly(sourceFile);
            deleteQuietly(assetsFile);
        }
    }

    private static String verifyTempArchiveDigest(Path file, String expectedBlake3, int expectedSize, String label) {
        String want = expectedBlake3 == null ? "" : expectedBlake3.toLowerCase(Locale.ROOT);
        if (!isLowerHex64(want) || expectedSize <= 0 || expectedSize > MAX_ENTRY_BYTES) {
            return "Invalid expected " + label + " digest or size.";
        }
        if (file == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return "Temporary " + label + " file is missing or not a regular file.";
        }
        try {
            long actual = Files.size(file);
            if (actual != expectedSize) {
                return "Downloaded " + label + " size mismatch (expected " + expectedSize + ", got " + actual + ").";
            }
            String got = Mc264PackSync.computeFileBlake3Hex(file, MAX_ENTRY_BYTES);
            if (!want.equals(got)) {
                return "Downloaded " + label + " BLAKE3 digest mismatch.";
            }
            return null;
        } catch (IOException e) {
            return "Could not verify temporary " + label + " file: " + e.getMessage();
        }
    }

    private static List<String> getStrList(JsonElement el) {
        if (el == null || !el.isJsonArray()) {
            return List.of();
        }
        JsonArray arr = el.getAsJsonArray();
        List<String> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                out.add(item.getAsString());
            }
        }
        return out;
    }

    /**
     * Runs a subprocess strictly via {@link ProcessBuilder} argv (never a shell) with bounded
     * stdout/stderr capture, optional streaming NDJSON line callback, hard timeout, and
     * {@link Process#destroyForcibly()} on timeout, cancellation, or interruption.
     */
    public static CliRunResult runBoundedCli(
        List<String> argv,
        Duration timeout,
        int maxStdoutBytes,
        int maxStderrBytes,
        Consumer<String> onStdoutLine,
        AtomicReference<Process> activeProc,
        BooleanSupplier cancelled
    ) {
        return runBoundedCli(argv, timeout, maxStdoutBytes, maxStderrBytes, onStdoutLine, activeProc, cancelled, null);
    }

    /**
     * Runs a subprocess strictly via {@link ProcessBuilder} argv (never a shell) with optional
     * environment customization, bounded stdout/stderr capture, hard timeout, and full
     * process-tree termination on timeout, cancellation, or interruption.
     */
    public static CliRunResult runBoundedCli(
        List<String> argv,
        Duration timeout,
        int maxStdoutBytes,
        int maxStderrBytes,
        Consumer<String> onStdoutLine,
        AtomicReference<Process> activeProc,
        BooleanSupplier cancelled,
        Consumer<Map<String, String>> envCustomizer
    ) {
        Objects.requireNonNull(argv, "argv");
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("argv must not be empty");
        }
        long timeoutMs = timeout != null ? Math.max(100L, timeout.toMillis()) : 120_000L;
        if (cancelled != null && cancelled.getAsBoolean()) {
            return new CliRunResult(-1, false, true, false, "", "", null);
        }
        ProcessBuilder pb = new ProcessBuilder(argv);
        if (envCustomizer != null) {
            envCustomizer.accept(pb.environment());
        }
        pb.redirectInput(ProcessBuilder.Redirect.PIPE);
        final Process proc;
        try {
            proc = pb.start();
        } catch (IOException e) {
            return new CliRunResult(-1, false, false, false, "", "", e.getMessage());
        }
        if (activeProc != null) {
            activeProc.set(proc);
        }
        try {
            proc.getOutputStream().close();
        } catch (IOException ignored) {
            // Child never reads stdin.
        }
        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream(Math.min(maxStdoutBytes, 4096));
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream(Math.min(maxStderrBytes, 1024));
        AtomicBoolean stdoutTrunc = new AtomicBoolean();
        AtomicBoolean stderrTrunc = new AtomicBoolean();

        Thread outThread = new Thread(
            () -> drainStream(proc.getInputStream(), stdoutBuf, maxStdoutBytes, stdoutTrunc, onStdoutLine),
            "marrow-cli-stdout"
        );
        outThread.setDaemon(true);
        Thread errThread = new Thread(
            () -> drainStream(proc.getErrorStream(), stderrBuf, maxStderrBytes, stderrTrunc, null),
            "marrow-cli-stderr"
        );
        errThread.setDaemon(true);
        outThread.start();
        errThread.start();

        boolean timedOut = false;
        boolean wasCancelled = false;
        int exitCode = -1;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            while (true) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    wasCancelled = true;
                    killProcessTreeAndWait(proc);
                    break;
                }
                long remNanos = deadlineNanos - System.nanoTime();
                if (remNanos <= 0L) {
                    timedOut = true;
                    killProcessTreeAndWait(proc);
                    break;
                }
                long waitMs = Math.min(100L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNanos)));
                if (proc.waitFor(waitMs, TimeUnit.MILLISECONDS)) {
                    exitCode = proc.exitValue();
                    break;
                }
            }
            outThread.join(2_000L);
            errThread.join(2_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            wasCancelled = true;
            killProcessTreeAndWait(proc);
        } finally {
            if (proc.isAlive()) {
                killProcessTreeAndWait(proc);
            }
            if (activeProc != null) {
                activeProc.compareAndSet(proc, null);
            }
        }
        String outStr;
        String errStr;
        synchronized (stdoutBuf) {
            outStr = stdoutBuf.toString(StandardCharsets.UTF_8);
        }
        synchronized (stderrBuf) {
            errStr = stderrBuf.toString(StandardCharsets.UTF_8);
        }
        return new CliRunResult(exitCode, timedOut, wasCancelled, stdoutTrunc.get(), outStr, errStr, null);
    }

    /** Force-kills {@code proc} and any spawned descendant processes (for example {@code curl}). */
    public static void killProcessTree(Process proc) {
        if (proc == null) {
            return;
        }
        try {
            proc.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (RuntimeException ignored) {
            // Best-effort descendant cleanup on restricted platforms.
        }
        proc.destroyForcibly();
    }

    /**
     * Force-kills {@code proc} and its descendants, then waits up to 2 seconds for exit so the OS
     * releases open temp-file handles before callers delete them. Intended for worker threads.
     */
    public static void killProcessTreeAndWait(Process proc) {
        if (proc == null) {
            return;
        }
        killProcessTree(proc);
        boolean wasInterrupted = Thread.interrupted();
        try {
            proc.waitFor(2L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            wasInterrupted = true;
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Finds the last NDJSON line with {@code "event": "result"} in {@code stdout}, or {@code null}. */
    static JsonObject findLastResultEvent(String stdout) {
        if (stdout == null || stdout.isEmpty()) {
            return null;
        }
        String[] lines = stdout.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (line.isEmpty() || !line.startsWith("{")) {
                continue;
            }
            try {
                JsonElement el = JsonParser.parseString(line);
                if (el.isJsonObject()) {
                    JsonObject obj = el.getAsJsonObject();
                    if ("result".equals(getStr(obj, "event"))) {
                        return obj;
                    }
                }
            } catch (JsonParseException ignored) {
                // Skip non-JSON line.
            }
        }
        return null;
    }

    static String joinErrors(JsonObject obj) {
        JsonElement el = obj.get("errors");
        if (el == null || !el.isJsonArray()) {
            return "";
        }
        JsonArray arr = el.getAsJsonArray();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                String msg = item.getAsString().trim();
                if (!msg.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append("; ");
                    }
                    sb.append(msg);
                }
            }
        }
        return sb.toString();
    }

    static String getStr(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return "";
        }
        return el.getAsString();
    }

    static boolean getBool(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            return fallback;
        }
        return el.getAsBoolean();
    }

    static long getLong(JsonObject obj, String key, long fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        try {
            return el.getAsLong();
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static boolean isLowerHex64(String s) {
        if (s == null || s.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    static void deleteQuietly(Path p) {
        if (p == null) {
            return;
        }
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // Best-effort temp file cleanup.
        }
    }

    private static void drainStream(
        InputStream in,
        ByteArrayOutputStream sink,
        int maxBytes,
        AtomicBoolean truncated,
        Consumer<String> onLine
    ) {
        byte[] buf = new byte[8192];
        ByteArrayOutputStream lineBuf = onLine != null ? new ByteArrayOutputStream(256) : null;
        boolean lineOverflow = false;
        try {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) {
                    continue;
                }
                synchronized (sink) {
                    int rem = maxBytes - sink.size();
                    if (rem > 0) {
                        int take = Math.min(rem, n);
                        sink.write(buf, 0, take);
                        if (take < n) {
                            truncated.set(true);
                        }
                    } else {
                        truncated.set(true);
                    }
                }
                if (lineBuf != null) {
                    for (int i = 0; i < n; i++) {
                        byte b = buf[i];
                        if (b == '\n') {
                            if (!lineOverflow && lineBuf.size() > 0) {
                                String line = lineBuf.toString(StandardCharsets.UTF_8).trim();
                                if (!line.isEmpty()) {
                                    try {
                                        onLine.accept(line);
                                    } catch (RuntimeException ignored) {
                                        // Keep draining stdout so the child process cannot block.
                                    }
                                }
                            }
                            lineBuf.reset();
                            lineOverflow = false;
                        } else if (b != '\r' && !lineOverflow) {
                            if (lineBuf.size() < MAX_NDJSON_LINE_BYTES) {
                                lineBuf.write(b);
                            } else {
                                lineBuf.reset();
                                lineOverflow = true;
                            }
                        }
                    }
                }
            }
            if (lineBuf != null && !lineOverflow && lineBuf.size() > 0) {
                String line = lineBuf.toString(StandardCharsets.UTF_8).trim();
                if (!line.isEmpty()) {
                    try {
                        onLine.accept(line);
                    } catch (RuntimeException ignored) {
                        // Keep draining stdout cleanly.
                    }
                }
            }
        } catch (IOException ignored) {
            // Stream closed when subprocess exits or is killed.
        }
    }
}