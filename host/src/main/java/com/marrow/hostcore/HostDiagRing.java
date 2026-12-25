package com.marrow.hostcore;

import java.io.PrintStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Bounded, synchronized, rate-limited diagnostic ring buffer for the Marrow host.
 *
 * <p>Holds at most {@link #DEFAULT_CAPACITY} entries by default and deduplicates
 * repeated {@code (code, message)} pairs within a monotonic time window so a
 * failing tick cannot flood logs or evict earlier diagnostics.
 */
public final class HostDiagRing {
    /** Default ring capacity (256 entries). */
    public static final int DEFAULT_CAPACITY = 256;

    /** Default per-{@code (code, message)} deduplication window in milliseconds (5 s). */
    public static final long DEFAULT_WINDOW_MS = 5_000L;

    /** Sentinel {@code modSlot} for host-level diagnostics not tied to a mod slot. */
    public static final int NO_MOD_SLOT = -1;

    /** System property controlling mod log and host warning output ({@code info|warn|error|off}). */
    static final String PROP_LOG_LEVEL = "marrow.log.level";
    /** Numeric threshold returned by {@link #parseLogLevel(String)} for {@code off}. */
    static final int LOG_LEVEL_OFF = 3;
    /** Maximum {@link Severity#WARN} lines echoed to {@code System.err} per code per window. */
    static final int WARN_ECHO_MAX_PER_WINDOW = 5;
    /** Duration of each per-code {@link Severity#WARN} echo rate-limit window (10 s). */
    static final long WARN_ECHO_WINDOW_NS = TimeUnit.SECONDS.toNanos(10L);
    /** Maximum distinct diagnostic codes tracked in the warning echo rate-limit map. */
    static final int MAX_WARN_ECHO_CODES = 512;
    /** Maximum {@code MOD_LOG} and echoed {@link Severity#WARN} lines buffered before {@code Bootstrap.wrapStreams()}. */
    static final int MAX_PRE_BOOTSTRAP_LOG_LINES = 256;

    private static final int MAX_MESSAGE_CHARS = 4096;
    private static final int MAX_ECHO_CODE_CHARS = 128;
    static final int MAX_ECHO_WARN_CHARS = 1024;
    private static final int FINGERPRINT_CHUNK_CHARS = 1024;
    private static final int MAX_ECHOED_ERROR_CODES = 4096;
    static final int MAX_INITIAL_JSON_CAPACITY = 1_048_576;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** Diagnostic severity level. */
    public enum Severity {
        INFO(0),
        WARN(1),
        ERROR(2);

        private final int level;

        Severity(int level) {
            this.level = level;
        }

        /** Numeric level matching Marrow runtime logs ({@code 0=INFO, 1=WARN, 2=ERROR}). */
        public int level() {
            return level;
        }
    }

    /** Immutable snapshot of a single diagnostic entry in the ring. */
    public static final class Entry {
        private final long seq;
        private final long timestampMs;
        private final Severity severity;
        private final String code;
        private final int modSlot;
        private final String message;
        private final long suppressed;

        Entry(long seq, long timestampMs, Severity severity, String code, int modSlot, String message, long suppressed) {
            this.seq = seq;
            this.timestampMs = timestampMs;
            this.severity = severity;
            this.code = code;
            this.modSlot = modSlot;
            this.message = message;
            this.suppressed = suppressed;
        }

        /** Monotonic 1-based sequence number assigned when the entry was recorded. */
        public long seq() {
            return seq;
        }

        /** Wall-clock Unix timestamp in milliseconds. */
        public long timestampMs() {
            return timestampMs;
        }

        /** Entry severity level. */
        public Severity severity() {
            return severity;
        }

        /** Short machine-readable diagnostic code. */
        public String code() {
            return code;
        }

        /** Mod slot index, or {@link #NO_MOD_SLOT} ({@code -1}) for host-level entries. */
        public int modSlot() {
            return modSlot;
        }

        /** Human-readable diagnostic message. */
        public String message() {
            return message;
        }

        /** Number of duplicate {@code (code, message)} events suppressed in this entry's window. */
        public long suppressed() {
            return suppressed;
        }

        @Override
        public String toString() {
            return "Entry{seq=" + seq + ", severity=" + severity + ", code=" + code
                + ", modSlot=" + modSlot + ", suppressed=" + suppressed + ", message=" + message + "}";
        }
    }

    private static final class Slot {
        long seq;
        long timestampMs;
        Severity severity;
        String code;
        int modSlot;
        String message;
        long suppressed;
    }

    private static final class DedupeKey {
        final String code;
        final int codeLength;
        final byte[] codeTailDigest;
        final String message;
        final int messageLength;
        final byte[] messageTailDigest;
        final int hash;

        DedupeKey(
            String code,
            int codeLength,
            byte[] codeTailDigest,
            String message,
            int messageLength,
            byte[] messageTailDigest
        ) {
            this.code = code;
            this.codeLength = codeLength;
            this.codeTailDigest = codeTailDigest;
            this.message = message;
            this.messageLength = messageLength;
            this.messageTailDigest = messageTailDigest;
            int h = code.hashCode();
            h = 31 * h + codeLength;
            h = 31 * h + Arrays.hashCode(codeTailDigest);
            h = 31 * h + message.hashCode();
            h = 31 * h + messageLength;
            h = 31 * h + Arrays.hashCode(messageTailDigest);
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof DedupeKey)) {
                return false;
            }
            DedupeKey other = (DedupeKey) o;
            return hash == other.hash
                && codeLength == other.codeLength
                && messageLength == other.messageLength
                && code.equals(other.code)
                && message.equals(other.message)
                && Arrays.equals(codeTailDigest, other.codeTailDigest)
                && Arrays.equals(messageTailDigest, other.messageTailDigest);
        }
    }

    private static final class DedupeState {
        long windowStartNs;
        int ringIdx;
        long ringSeq;
    }

    private static final class WarnEchoState {
        long windowStartNs;
        int emitted;
        long suppressed;
    }

    private record BufferedLogLine(boolean toStderr, String line) {}

    private final Slot[] slots;
    private final long dedupeWindowNs;
    private final LongSupplier wallClockMs;
    private final LongSupplier monoClockNs;
    private final LinkedHashMap<DedupeKey, DedupeState> dedupe;
    private final LinkedHashMap<String, WarnEchoState> warnEchoStates;
    private final Set<String> echoedErrorCodes = new HashSet<String>();
    private final Object logBufferLock = new Object();
    private volatile boolean deferLogsUntilStreamsWrapped;
    private volatile boolean preBootstrapFlushed;
    private PrintStream preWrapOut;
    private PrintStream preWrapErr;
    private ArrayDeque<BufferedLogLine> preBootstrapLogs;
    private long preBootstrapDropped;
    private int head;
    private int count;
    private long lastSeq;
    private long totalRecorded;
    private long totalSuppressed;
    private long totalDropped;

    /** Creates a ring with {@link #DEFAULT_CAPACITY} (256) and {@link #DEFAULT_WINDOW_MS} (5000 ms). */
    public HostDiagRing() {
        this(DEFAULT_CAPACITY, DEFAULT_WINDOW_MS, System::currentTimeMillis, System::nanoTime);
    }

    /** Creates a ring with the given capacity and deduplication window in milliseconds. */
    public HostDiagRing(int capacity, long dedupeWindowMs) {
        this(capacity, dedupeWindowMs, System::currentTimeMillis, System::nanoTime);
    }

    /** Creates a ring with explicit wall and monotonic clock sources (for deterministic testing). */
    public HostDiagRing(int capacity, long dedupeWindowMs, LongSupplier wallClockMs, LongSupplier monoClockNs) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        if (dedupeWindowMs < 0L) {
            throw new IllegalArgumentException("dedupeWindowMs must be non-negative: " + dedupeWindowMs);
        }
        this.slots = new Slot[capacity];
        for (int i = 0; i < capacity; i++) {
            this.slots[i] = new Slot();
        }
        this.dedupeWindowNs = TimeUnit.MILLISECONDS.toNanos(dedupeWindowMs);
        this.wallClockMs = Objects.requireNonNull(wallClockMs, "wallClockMs");
        this.monoClockNs = Objects.requireNonNull(monoClockNs, "monoClockNs");
        final int maxKeys = (int) Math.min(Integer.MAX_VALUE, Math.max((long) capacity * 4L, 1024L));
        this.dedupe = new LinkedHashMap<DedupeKey, DedupeState>(64, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<DedupeKey, DedupeState> eldest) {
                return size() > maxKeys;
            }
        };
        this.warnEchoStates = new LinkedHashMap<String, WarnEchoState>(32, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, WarnEchoState> eldest) {
                return size() > MAX_WARN_ECHO_CODES;
            }
        };
    }

    /** Records an {@link Severity#INFO} diagnostic for the host ({@code modSlot = -1}). */
    public boolean info(String code, String message) {
        return record(Severity.INFO, code, NO_MOD_SLOT, message);
    }

    /** Records an {@link Severity#INFO} diagnostic for {@code modSlot}. */
    public boolean info(String code, int modSlot, String message) {
        return record(Severity.INFO, code, modSlot, message);
    }

    /** Records a {@link Severity#WARN} diagnostic for the host ({@code modSlot = -1}). */
    public boolean warn(String code, String message) {
        return record(Severity.WARN, code, NO_MOD_SLOT, message);
    }

    /** Records a {@link Severity#WARN} diagnostic for {@code modSlot}. */
    public boolean warn(String code, int modSlot, String message) {
        return record(Severity.WARN, code, modSlot, message);
    }

    /** Records an {@link Severity#ERROR} diagnostic for the host ({@code modSlot = -1}). */
    public boolean error(String code, String message) {
        return record(Severity.ERROR, code, NO_MOD_SLOT, message);
    }

    /** Records an {@link Severity#ERROR} diagnostic for {@code modSlot}. */
    public boolean error(String code, int modSlot, String message) {
        return record(Severity.ERROR, code, modSlot, message);
    }

    /**
     * Records a diagnostic entry unless the same {@code (code, message)} was already
     * recorded within the active deduplication window.
     *
     * @return {@code true} if a new entry was inserted, {@code false} if rate-limited.
     */
    public boolean record(Severity severity, String code, int modSlot, String message) {
        return record(severity, code, modSlot, message, false);
    }

    /**
     * Records a diagnostic entry with optional per-insertion stderr echoing for {@link Severity#ERROR}.
     *
     * <p>When {@code echoEachInserted} is {@code true}, every newly inserted (non-deduplicated)
     * error is echoed to {@code System.err} once, instead of only the first error sharing {@code code}.
     */
    boolean record(Severity severity, String code, int modSlot, String message, boolean echoEachInserted) {
        return record(severity, code, modSlot, message, echoEachInserted, true);
    }

    /**
     * Records a diagnostic entry without printing the default {@code [Marrow WARN]} or
     * {@code [Marrow ERROR]} line to {@code System.err}, for callers that emit their own
     * formatted stderr line.
     */
    boolean recordWithoutEcho(Severity severity, String code, int modSlot, String message) {
        return record(severity, code, modSlot, message, false, false);
    }

    private boolean record(
        Severity severity,
        String code,
        int modSlot,
        String message,
        boolean echoEachInserted,
        boolean allowStderrEcho
    ) {
        Objects.requireNonNull(severity, "severity");
        String rawCode = code == null ? "" : code;
        String rawMsg = message == null ? "" : message;
        String safeCode = truncateMessage(rawCode);
        String safeMsg = truncateMessage(rawMsg);
        DedupeKey key = null;
        if (dedupeWindowNs > 0L) {
            byte[] codeDigest = rawCode.length() > MAX_MESSAGE_CHARS
                ? fingerprintOversizedTail(rawCode, safeCode.length() - 3)
                : null;
            byte[] msgDigest = rawMsg.length() > MAX_MESSAGE_CHARS
                ? fingerprintOversizedTail(rawMsg, safeMsg.length() - 3)
                : null;
            key = new DedupeKey(safeCode, rawCode.length(), codeDigest, safeMsg, rawMsg.length(), msgDigest);
        }

        boolean warnLevelEnabled = allowStderrEcho
            && severity == Severity.WARN
            && configuredLogLevel() <= Severity.WARN.level();
        String warnCodeKey = warnLevelEnabled
            ? sanitizeLogLine(safeCode, MAX_ECHO_CODE_CHARS, "UNKNOWN")
            : null;

        boolean inserted;
        boolean echoError = false;
        boolean echoWarn = false;
        long echoWarnSuppressed = 0L;
        synchronized (this) {
            long nowNs = monoClockNs.getAsLong();
            long nowMs = wallClockMs.getAsLong();
            DedupeState st = key != null ? dedupe.get(key) : null;
            if (st != null && (nowNs - st.windowStartNs) < dedupeWindowNs) {
                totalSuppressed++;
                Slot existing = slots[st.ringIdx];
                if (existing.seq == st.ringSeq) {
                    existing.suppressed++;
                }
                inserted = false;
            } else {
                if (count == slots.length) {
                    totalDropped++;
                } else {
                    count++;
                }
                long seq = ++lastSeq;
                int idx = head;
                Slot slot = slots[idx];
                slot.seq = seq;
                slot.timestampMs = nowMs;
                slot.severity = severity;
                slot.code = safeCode;
                slot.modSlot = modSlot;
                slot.message = safeMsg;
                slot.suppressed = 0L;
                head = (idx + 1) % slots.length;
                totalRecorded++;

                if (key != null) {
                    if (st == null) {
                        st = new DedupeState();
                        dedupe.put(key, st);
                    }
                    st.windowStartNs = nowNs;
                    st.ringIdx = idx;
                    st.ringSeq = seq;
                }
                inserted = true;
            }
            if (allowStderrEcho && severity == Severity.ERROR) {
                boolean firstForCode = !echoedErrorCodes.contains(safeCode)
                    && echoedErrorCodes.size() < MAX_ECHOED_ERROR_CODES
                    && echoedErrorCodes.add(safeCode);
                if (firstForCode || (echoEachInserted && inserted)) {
                    echoError = true;
                }
            } else if (warnLevelEnabled) {
                WarnEchoState ws = warnEchoStates.get(warnCodeKey);
                if (ws == null) {
                    if (inserted) {
                        ws = new WarnEchoState();
                        ws.windowStartNs = nowNs;
                        ws.emitted = 1;
                        warnEchoStates.put(warnCodeKey, ws);
                        echoWarn = true;
                    }
                } else if (inserted) {
                    if ((nowNs - ws.windowStartNs) >= WARN_ECHO_WINDOW_NS) {
                        echoWarnSuppressed = ws.suppressed;
                        ws.windowStartNs = nowNs;
                        ws.emitted = 1;
                        ws.suppressed = 0L;
                        echoWarn = true;
                    } else if (ws.emitted < WARN_ECHO_MAX_PER_WINDOW) {
                        ws.emitted++;
                        echoWarn = true;
                    } else {
                        ws.suppressed++;
                    }
                } else {
                    ws.suppressed++;
                }
            }
        }
        if (echoError) {
            PrintStream err = System.err;
            if (err != null) {
                err.println("[Marrow ERROR] "
                    + sanitizeLogLine(safeCode, MAX_ECHO_CODE_CHARS, "UNKNOWN")
                    + ": " + sanitizeLogLine(safeMsg, MAX_MESSAGE_CHARS, ""));
            }
        } else if (echoWarn) {
            if (echoWarnSuppressed > 0L) {
                String noun = echoWarnSuppressed == 1L ? " warning" : " warnings";
                emitLogLine(true, "[Marrow WARN] " + warnCodeKey
                    + ": (suppressed " + echoWarnSuppressed + noun + " in the last 10s)");
            }
            emitLogLine(true, "[Marrow WARN] " + warnCodeKey
                + ": " + sanitizeLogLine(safeMsg, MAX_ECHO_WARN_CHARS, ""));
        }
        return inserted;
    }

    /**
     * Buffers {@code MOD_LOG} and echoed {@link Severity#WARN} lines in a bounded FIFO queue
     * ({@value #MAX_PRE_BOOTSTRAP_LOG_LINES} lines) until Minecraft replaces {@code System.out}
     * and {@code System.err} in {@code Bootstrap.wrapStreams()}, or until
     * {@link #flushPreBootstrapLogs()} is called (including on shutdown).
     *
     * <p>Idempotent; a no-op once {@link #flushPreBootstrapLogs()} has already completed.
     */
    public void beginPreBootstrapLogBuffering() {
        synchronized (logBufferLock) {
            if (deferLogsUntilStreamsWrapped || preBootstrapFlushed) {
                return;
            }
            preWrapOut = System.out;
            preWrapErr = System.err;
            if (preBootstrapLogs == null) {
                preBootstrapLogs = new ArrayDeque<BufferedLogLine>();
            }
            deferLogsUntilStreamsWrapped = true;
        }
    }

    /**
     * Flushes any buffered pre-bootstrap log lines in FIFO order to the current
     * {@code System.out}/{@code System.err} and disables further buffering.
     */
    public void flushPreBootstrapLogs() {
        if (preBootstrapFlushed && !deferLogsUntilStreamsWrapped) {
            return;
        }
        List<BufferedLogLine> toFlush;
        long dropped;
        synchronized (logBufferLock) {
            preBootstrapFlushed = true;
            if (!deferLogsUntilStreamsWrapped) {
                return;
            }
            toFlush = takeBufferedLogsLocked();
            dropped = preBootstrapDropped;
            preBootstrapDropped = 0L;
            deferLogsUntilStreamsWrapped = false;
            preWrapOut = null;
            preWrapErr = null;
        }
        writeBufferedLogs(toFlush, dropped);
    }

    /**
     * Flushes buffered pre-bootstrap log lines if both {@code System.out} and {@code System.err}
     * have been replaced since {@link #beginPreBootstrapLogBuffering()} was called.
     */
    void flushPreBootstrapLogsIfStreamsWrapped() {
        if (!deferLogsUntilStreamsWrapped) {
            return;
        }
        List<BufferedLogLine> toFlush;
        long dropped;
        synchronized (logBufferLock) {
            if (!deferLogsUntilStreamsWrapped || !streamsReplacedLocked()) {
                return;
            }
            preBootstrapFlushed = true;
            toFlush = takeBufferedLogsLocked();
            dropped = preBootstrapDropped;
            preBootstrapDropped = 0L;
            deferLogsUntilStreamsWrapped = false;
            preWrapOut = null;
            preWrapErr = null;
        }
        writeBufferedLogs(toFlush, dropped);
    }

    /**
     * Writes one already-sanitized log line to {@code System.out} or {@code System.err}, or
     * appends it to the bounded pre-bootstrap buffer while awaiting {@code Bootstrap.wrapStreams()}.
     */
    void emitLogLine(boolean toStderr, String line) {
        if (deferLogsUntilStreamsWrapped) {
            List<BufferedLogLine> toFlush = null;
            long dropped = 0L;
            boolean buffered = false;
            synchronized (logBufferLock) {
                if (deferLogsUntilStreamsWrapped) {
                    if (streamsReplacedLocked()) {
                        preBootstrapFlushed = true;
                        toFlush = takeBufferedLogsLocked();
                        dropped = preBootstrapDropped;
                        preBootstrapDropped = 0L;
                        deferLogsUntilStreamsWrapped = false;
                        preWrapOut = null;
                        preWrapErr = null;
                    } else {
                        if (preBootstrapLogs.size() < MAX_PRE_BOOTSTRAP_LOG_LINES) {
                            preBootstrapLogs.addLast(new BufferedLogLine(toStderr, line));
                        } else {
                            preBootstrapDropped++;
                        }
                        buffered = true;
                    }
                }
            }
            if (buffered) {
                return;
            }
            if (toFlush != null) {
                writeBufferedLogs(toFlush, dropped);
            }
        }
        printLogLine(toStderr, line);
    }

    /** Returns the number of lines currently queued in the pre-bootstrap log buffer. */
    int bufferedPreBootstrapLogCount() {
        synchronized (logBufferLock) {
            return preBootstrapLogs == null ? 0 : preBootstrapLogs.size();
        }
    }

    private boolean streamsReplacedLocked() {
        PrintStream out = System.out;
        PrintStream err = System.err;
        return out != null && err != null && out != preWrapOut && err != preWrapErr;
    }

    private List<BufferedLogLine> takeBufferedLogsLocked() {
        if (preBootstrapLogs == null || preBootstrapLogs.isEmpty()) {
            preBootstrapLogs = null;
            return Collections.emptyList();
        }
        List<BufferedLogLine> out = new ArrayList<BufferedLogLine>(preBootstrapLogs);
        preBootstrapLogs = null;
        return out;
    }

    private static void writeBufferedLogs(List<BufferedLogLine> lines, long dropped) {
        if (lines != null) {
            for (int i = 0; i < lines.size(); i++) {
                BufferedLogLine entry = lines.get(i);
                printLogLine(entry.toStderr(), entry.line());
            }
        }
        if (dropped > 0L) {
            String noun = dropped == 1L ? " line" : " lines";
            printLogLine(true, "[Marrow WARN] PRE_BOOTSTRAP_LOG_OVERFLOW: (dropped "
                + dropped + " pre-bootstrap log" + noun + ")");
        }
    }

    private static void printLogLine(boolean toStderr, String line) {
        PrintStream target = toStderr ? System.err : System.out;
        if (target != null) {
            target.println(line);
        }
    }

    /** Returns the number of warning codes currently tracked by the per-code echo limiter. */
    synchronized int trackedWarnEchoCodeCount() {
        return warnEchoStates.size();
    }

    /** Returns the fixed maximum number of entries retained by this ring. */
    public int capacity() {
        return slots.length;
    }

    /** Returns the current number of entries retained in this ring. */
    public synchronized int size() {
        return count;
    }

    /** Returns the next sequence number that will be assigned (starts at {@code 1}). */
    public synchronized long nextSeq() {
        return lastSeq + 1L;
    }

    /** Returns the total number of emitted entries since creation or last {@link #clear()}. */
    public synchronized long totalRecorded() {
        return totalRecorded;
    }

    /** Returns the total number of duplicate entries suppressed by rate limiting. */
    public synchronized long totalSuppressed() {
        return totalSuppressed;
    }

    /** Returns the total number of oldest entries evicted because the ring was full. */
    public synchronized long totalDropped() {
        return totalDropped;
    }

    /** Removes all retained entries, deduplication state, and counters. */
    public synchronized void clear() {
        for (Slot s : slots) {
            s.seq = 0L;
            s.code = null;
            s.message = null;
            s.severity = null;
            s.suppressed = 0L;
        }
        dedupe.clear();
        warnEchoStates.clear();
        echoedErrorCodes.clear();
        head = 0;
        count = 0;
        lastSeq = 0L;
        totalRecorded = 0L;
        totalSuppressed = 0L;
        totalDropped = 0L;
    }

    /** Returns an immutable snapshot of all retained entries, oldest to newest. */
    public List<Entry> snapshot() {
        return snapshotSince(0L);
    }

    /** Returns an immutable snapshot of retained entries with {@code seq >= sinceSeq}, oldest to newest. */
    public synchronized List<Entry> snapshotSince(long sinceSeq) {
        if (count == 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<Entry>(count);
        int cap = slots.length;
        int idx = count < cap ? 0 : head;
        for (int i = 0; i < count; i++) {
            Slot s = slots[idx];
            idx = nextIndex(idx, cap);
            if (s.seq >= sinceSeq) {
                out.add(new Entry(s.seq, s.timestampMs, s.severity, s.code, s.modSlot, s.message, s.suppressed));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Serializes the full ring state and retained entries as an RFC 8259 JSON object. */
    public String toJson() {
        return toJsonSince(0L);
    }

    /** Serializes the ring metadata and entries with {@code seq >= sinceSeq} as JSON. */
    public synchronized String toJsonSince(long sinceSeq) {
        StringBuilder sb = new StringBuilder(estimateJsonCapacity(count));
        sb.append("{\"capacity\":").append(slots.length)
            .append(",\"size\":").append(count)
            .append(",\"nextSeq\":").append(lastSeq + 1L)
            .append(",\"recorded\":").append(totalRecorded)
            .append(",\"suppressed\":").append(totalSuppressed)
            .append(",\"dropped\":").append(totalDropped)
            .append(",\"entries\":[");
        int cap = slots.length;
        int idx = count < cap ? 0 : head;
        int emitted = 0;
        for (int i = 0; i < count; i++) {
            Slot s = slots[idx];
            idx = nextIndex(idx, cap);
            if (s.seq < sinceSeq) {
                continue;
            }
            if (emitted > 0) {
                sb.append(',');
            }
            sb.append("{\"seq\":").append(s.seq)
                .append(",\"timestampMs\":").append(s.timestampMs)
                .append(",\"severity\":\"").append(s.severity.name()).append('"')
                .append(",\"code\":");
            appendJsonString(sb, s.code);
            sb.append(",\"modSlot\":").append(s.modSlot)
                .append(",\"message\":");
            appendJsonString(sb, s.message);
            sb.append(",\"suppressed\":").append(s.suppressed)
                .append('}');
            emitted++;
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Serializes the newest warning or error of each code, most recent first, as a JSON array
     * of at most {@code maxCodes} entries.
     */
    synchronized String problemsJson(int maxCodes) {
        StringBuilder sb = new StringBuilder("[");
        Set<String> seen = new HashSet<String>();
        int idx = head;
        for (int i = 0; i < count && seen.size() < maxCodes; i++) {
            idx = (idx == 0 ? slots.length : idx) - 1;
            Slot s = slots[idx];
            if (s.severity == Severity.INFO || !seen.add(s.code)) {
                continue;
            }
            if (seen.size() > 1) {
                sb.append(',');
            }
            sb.append("{\"severity\":\"").append(s.severity.name()).append("\",\"code\":");
            appendJsonString(sb, s.code);
            sb.append(",\"mod_slot\":").append(s.modSlot).append(",\"message\":");
            appendJsonString(sb, s.message);
            sb.append('}');
        }
        return sb.append(']').toString();
    }

    static int nextIndex(int idx, int cap) {
        if (++idx == cap) {
            idx = 0;
        }
        return idx;
    }

    static int estimateJsonCapacity(int entryCount) {
        long est = 128L + (long) Math.max(0, entryCount) * 96L;
        return (int) Math.min(est, MAX_INITIAL_JSON_CAPACITY);
    }

    private static String truncateMessage(String s) {
        if (s.length() <= MAX_MESSAGE_CHARS) {
            return s;
        }
        int cut = MAX_MESSAGE_CHARS - 3;
        if (Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        return s.substring(0, cut) + "...";
    }

    private static byte[] fingerprintOversizedTail(String raw, int start) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 unavailable", e);
        }
        int len = raw.length();
        byte[] buf = new byte[Math.min(FINGERPRINT_CHUNK_CHARS, len - start) << 1];
        int pos = start;
        while (pos < len) {
            int chunk = Math.min(FINGERPRINT_CHUNK_CHARS, len - pos);
            for (int i = 0; i < chunk; i++) {
                char c = raw.charAt(pos + i);
                int off = i << 1;
                buf[off] = (byte) c;
                buf[off + 1] = (byte) (c >>> 8);
            }
            md.update(buf, 0, chunk << 1);
            pos += chunk;
        }
        return md.digest();
    }

    /** Reads and parses {@value #PROP_LOG_LEVEL} (defaults to {@link Severity#INFO}). */
    static int configuredLogLevel() {
        return parseLogLevel(System.getProperty(PROP_LOG_LEVEL));
    }

    /**
     * Parses a {@value #PROP_LOG_LEVEL} value ({@code info}, {@code warn}, {@code error}, or
     * {@code off}, case-insensitive). Null, blank, or unknown values default to {@code 0} (INFO).
     */
    static int parseLogLevel(String raw) {
        if (raw == null) {
            return Severity.INFO.level();
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "warn" -> Severity.WARN.level();
            case "error" -> Severity.ERROR.level();
            case "off" -> LOG_LEVEL_OFF;
            default -> Severity.INFO.level();
        };
    }

    /** Returns the canonical lowercase {@value #PROP_LOG_LEVEL} token ({@code info|warn|error|off}). */
    static String canonicalLogLevelName(String raw) {
        return switch (parseLogLevel(raw)) {
            case 1 -> "warn";
            case 2 -> "error";
            case LOG_LEVEL_OFF -> "off";
            default -> "info";
        };
    }

    private static boolean isLogControlCodePoint(int cp) {
        return cp < 0x20
            || cp == 0x7F
            || (cp >= 0x80 && cp <= 0x9F)
            || cp == 0x2028
            || cp == 0x2029
            || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE);
    }

    /**
     * Sanitizes {@code raw} into one bounded, control-free line of at most {@code maxChars}
     * UTF-16 code units, replacing C0/DEL/C1/U+2028/U+2029/unpaired-surrogate runs with a single
     * space and truncating on a surrogate-safe boundary with {@code "..."}.
     */
    static String sanitizeLogLine(String raw, int maxChars, String emptyFallback) {
        if (raw == null || raw.isEmpty() || maxChars <= 0) {
            return emptyFallback;
        }
        int len = raw.length();
        StringBuilder sb = new StringBuilder(Math.min(len, maxChars));
        boolean pendingSpace = false;
        boolean lastSpace = true;
        boolean truncated = false;
        for (int i = 0; i < len; ) {
            int cp = raw.codePointAt(i);
            int charCount = Character.charCount(cp);
            i += charCount;
            if (isLogControlCodePoint(cp)) {
                if (sb.length() > 0) {
                    pendingSpace = true;
                }
                continue;
            }
            if (cp == ' ') {
                if (sb.length() == 0 || pendingSpace) {
                    continue;
                }
                if (sb.length() + 1 > maxChars) {
                    pendingSpace = true;
                    continue;
                }
                sb.append(' ');
                lastSpace = true;
                continue;
            }
            boolean needSpace = pendingSpace && !lastSpace;
            int needed = (needSpace ? 1 : 0) + charCount;
            if (sb.length() + needed > maxChars) {
                truncated = true;
                break;
            }
            if (needSpace) {
                sb.append(' ');
            }
            pendingSpace = false;
            sb.appendCodePoint(cp);
            lastSpace = false;
        }
        if (truncated) {
            if (maxChars <= 3) {
                int cut = Math.min(sb.length(), maxChars);
                if (cut > 0 && Character.isHighSurrogate(sb.charAt(cut - 1))) {
                    cut--;
                }
                return cut == 0 ? emptyFallback : sb.substring(0, cut);
            }
            int cut = Math.min(sb.length(), maxChars - 3);
            if (cut > 0 && Character.isHighSurrogate(sb.charAt(cut - 1))) {
                cut--;
            }
            sb.setLength(cut);
            sb.append("...");
            return sb.toString();
        }
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == ' ') {
            end--;
        }
        return end == 0 ? emptyFallback : sb.substring(0, end);
    }

    static String toSingleLine(String s) {
        if (s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
            return s;
        }
        int len = s.length();
        StringBuilder sb = new StringBuilder(len);
        boolean lastSpace = false;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n') {
                if (!lastSpace) {
                    sb.append(' ');
                    lastSpace = true;
                }
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        return sb.toString();
    }

    static void appendJsonString(StringBuilder sb, String s) {
        if (s == null) {
            sb.append("null");
            return;
        }
        sb.append('"');
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append("\\u00").append(HEX[(c >>> 4) & 0xF]).append(HEX[c & 0xF]);
                    } else if (Character.isHighSurrogate(c)) {
                        if (i + 1 < len && Character.isLowSurrogate(s.charAt(i + 1))) {
                            sb.append(c).append(s.charAt(i + 1));
                            i++;
                        } else {
                            sb.append("\\ufffd");
                        }
                    } else if (Character.isLowSurrogate(c)) {
                        sb.append("\\ufffd");
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }
}