package com.marrow.hostcore;

/**
 * Lock-free, cache-line-isolated single-producer / single-consumer (SPSC) ring buffer for
 * variable-length byte records over an {@link OffHeapRegion}.
 *
 * <p>Uses the exact 192-byte {@code DualRingHeader} layout from {@code packages/core/wire/abi_schema.blood}
 * (three 64-byte cache lines separating producer {@code head}, consumer {@code tail}, and metadata):
 * <ul>
 *   <li>{@code 0x00} ({@link #RING_OFF_HEAD}): monotonic unsigned 64-bit write cursor (bytes), producer-owned.</li>
 *   <li>{@code 0x40} ({@link #RING_OFF_TAIL}): monotonic unsigned 64-bit read cursor (bytes), consumer-owned.</li>
 *   <li>{@code 0x80} ({@link #RING_OFF_CAP}): power-of-two payload byte capacity, init-once.</li>
 *   <li>{@code 0x88} ({@link #RING_OFF_DROPPED}): monotonic unsigned 64-bit overflow drop count, producer-owned.</li>
 *   <li>{@code 0xC0} ({@link #HEADER_BYTES}): circular data region start (length {@code capacity}).</li>
 * </ul>
 *
 * <p>Each record is framed as a 4-byte little-endian unsigned length followed by {@code len} raw bytes,
 * wrapping seamlessly across the power-of-two boundary (both header and payload may wrap). Acquire/release
 * ordering pairs producer {@code storeLongRelease(HEAD)} with consumer {@code loadLongAcquire(HEAD)}, and
 * consumer {@code storeLongRelease(TAIL)} with producer {@code loadLongAcquire(TAIL)}, fixing {@code HJ-19}
 * on ARM64 and integrated-singleplayer dual-thread workloads.
 */
public final class DualSpscRing {
    public static final long RING_OFF_HEAD = HostAbi.RING_OFF_HEAD;
    public static final long RING_OFF_TAIL = HostAbi.RING_OFF_TAIL;
    public static final long RING_OFF_CAP = HostAbi.RING_OFF_CAP;
    public static final long RING_OFF_DROPPED = HostAbi.RING_OFF_DROPPED;
    public static final long HEADER_BYTES = HostAbi.RING_HEADER_BYTES;
    public static final int RECORD_PREFIX_BYTES = 4;
    public static final long MIN_CAPACITY = 8L;
    public static final long MAX_CAPACITY = 1L << 30;

    private static final byte[] EMPTY = new byte[0];

    private final OffHeapRegion region;
    private final long capacity;
    private final long mask;

    private DualSpscRing(OffHeapRegion region, long capacity) {
        this.region = region;
        this.capacity = capacity;
        this.mask = capacity - 1L;
    }

    /** Returns {@code true} if {@code capacity} is a supported power-of-two payload byte size. */
    public static boolean isValidCapacity(long capacity) {
        return capacity >= MIN_CAPACITY
            && capacity <= MAX_CAPACITY
            && (capacity & (capacity - 1L)) == 0L;
    }

    /** Returns the total off-heap byte size ({@code 192 + dataCapacity}) for one ring. */
    public static long totalBytesForCapacity(long dataCapacity) {
        validateCapacity(dataCapacity);
        return HEADER_BYTES + dataCapacity;
    }

    /** Allocates and initializes a 128-byte-aligned {@link DualSpscRing} via {@code backend}. */
    public static DualSpscRing allocate(NativeBackend backend, long dataCapacity) {
        if (backend == null) {
            throw new IllegalArgumentException("backend must not be null");
        }
        validateCapacity(dataCapacity);
        OffHeapRegion region = backend.allocAligned(HEADER_BYTES + dataCapacity, HostAbi.ALIGNMENT);
        return initialize(region, dataCapacity);
    }

    /** Initializes a freshly allocated {@link OffHeapRegion} with a 192-byte {@code DualRingHeader}. */
    public static DualSpscRing initialize(OffHeapRegion region, long dataCapacity) {
        if (region == null) {
            throw new IllegalArgumentException("region must not be null");
        }
        validateAlignment(region);
        validateCapacity(dataCapacity);
        long required = HEADER_BYTES + dataCapacity;
        if (region.byteSize() < required) {
            throw new IllegalArgumentException(
                "Region too small for DualSpscRing: need " + required + " B, got " + region.byteSize() + " B"
            );
        }
        region.fillZero(0L, HEADER_BYTES);
        region.storeLongRelease(RING_OFF_DROPPED, 0L);
        region.storeLongRelease(RING_OFF_TAIL, 0L);
        region.storeLongRelease(RING_OFF_HEAD, 0L);
        // Publish capacity last with release ordering so attach() acquire-loading CAP observes zeroed header fields.
        region.storeLongRelease(RING_OFF_CAP, dataCapacity);
        return new DualSpscRing(region, dataCapacity);
    }

    /** Attaches to an already-initialized {@link OffHeapRegion}, reading capacity from {@link #RING_OFF_CAP}. */
    public static DualSpscRing attach(OffHeapRegion region) {
        if (region == null || region.byteSize() < HEADER_BYTES + MIN_CAPACITY) {
            throw new IllegalArgumentException("Region too small to attach DualSpscRing");
        }
        validateAlignment(region);
        long cap = region.loadLongAcquire(RING_OFF_CAP);
        validateCapacity(cap);
        if (region.byteSize() < HEADER_BYTES + cap) {
            throw new IllegalArgumentException(
                "Region size " + region.byteSize() + " is smaller than header + cap " + (HEADER_BYTES + cap)
            );
        }
        return new DualSpscRing(region, cap);
    }

    private static void validateAlignment(OffHeapRegion region) {
        long addr = region.address();
        if (addr != 0L && (addr & 7L) != 0L) {
            throw new IllegalArgumentException(
                "DualSpscRing base address must be 8-byte aligned: 0x" + Long.toHexString(addr)
            );
        }
    }

    private static void validateCapacity(long capacity) {
        if (!isValidCapacity(capacity)) {
            throw new IllegalArgumentException(
                "DualSpscRing capacity must be a power of two in ["
                    + MIN_CAPACITY + ", " + MAX_CAPACITY + "], got " + capacity
            );
        }
    }

    public OffHeapRegion region() {
        return region;
    }

    public long address() {
        return region.address();
    }

    public long capacity() {
        return capacity;
    }

    public long head() {
        return region.loadLongAcquire(RING_OFF_HEAD);
    }

    public long tail() {
        return region.loadLongAcquire(RING_OFF_TAIL);
    }

    public long dropped() {
        return region.loadLongAcquire(RING_OFF_DROPPED);
    }

    public long usedBytes() {
        long h = region.loadLongAcquire(RING_OFF_HEAD);
        long t = region.loadLongAcquire(RING_OFF_TAIL);
        return h - t;
    }

    public long freeBytes() {
        long used = usedBytes();
        return Long.compareUnsigned(used, capacity) >= 0 ? 0L : (capacity - used);
    }

    public boolean isEmpty() {
        return region.loadLongAcquire(RING_OFF_HEAD) == region.loadLongAcquire(RING_OFF_TAIL);
    }

    /** Single-threaded reset of cursors and drop counter while no producer/consumer is active. */
    public void reset() {
        region.storeLongRelease(RING_OFF_DROPPED, 0L);
        region.storeLongRelease(RING_OFF_TAIL, 0L);
        region.storeLongRelease(RING_OFF_HEAD, 0L);
    }

    /** Convenience overload pushing the full {@code src} byte array. */
    public boolean tryPush(byte[] src) {
        if (src == null) {
            throw new IllegalArgumentException("src must not be null");
        }
        return tryPush(src, 0, src.length);
    }

    /**
     * Attempts to enqueue one variable-length record without blocking (producer thread only).
     *
     * <p>Returns {@code false} and increments {@link #RING_OFF_DROPPED} if free space is
     * insufficient or if {@code 4 + len > capacity}.
     */
    public boolean tryPush(byte[] src, int srcOff, int len) {
        if (len < 0 || srcOff < 0 || (src == null ? len > 0 || srcOff > 0 : srcOff > src.length - len)) {
            throw new IndexOutOfBoundsException("Invalid push slice: off=" + srcOff + " len=" + len);
        }
        long total = (long) RECORD_PREFIX_BYTES + (long) len;
        if (total > capacity) {
            incrementDropped();
            return false;
        }

        // Plain load own head; acquire-load peer tail so recycled slots are visible.
        long head = region.getLong(RING_OFF_HEAD);
        long tail = region.loadLongAcquire(RING_OFF_TAIL);
        long used = head - tail;
        if (Long.compareUnsigned(used, capacity) > 0 || Long.compareUnsigned(capacity - used, total) < 0) {
            incrementDropped();
            return false;
        }

        long pos = head & mask;
        writeIntLEWrap(pos, len);
        if (len > 0) {
            writeBytesWrap((pos + RECORD_PREFIX_BYTES) & mask, src, srcOff, len);
        }

        // Release-store head so length prefix and payload are visible before the consumer observes head + total.
        region.storeLongRelease(RING_OFF_HEAD, head + total);
        return true;
    }

    /** Returns the next queued record length without consuming it, or {@code -1} if empty (consumer thread only). */
    public int peekLength() {
        long tail = region.getLong(RING_OFF_TAIL);
        long head = region.loadLongAcquire(RING_OFF_HEAD);
        long avail = head - tail;
        if (avail == 0L) {
            return -1;
        }
        if (Long.compareUnsigned(avail, capacity) > 0 || Long.compareUnsigned(avail, RECORD_PREFIX_BYTES) < 0) {
            throw new IllegalStateException(
                "Corrupt DualSpscRing cursors: head=" + head + " tail=" + tail + " cap=" + capacity
            );
        }
        int len = readIntLEWrap(tail & mask);
        if (len < 0 || Long.compareUnsigned((long) RECORD_PREFIX_BYTES + (long) len, avail) > 0) {
            throw new IllegalStateException(
                "Corrupt DualSpscRing record length: len=" + len + " avail=" + avail
            );
        }
        return len;
    }

    /** Convenience overload popping into {@code dst[0 .. dst.length)}. */
    public int tryPop(byte[] dst) {
        if (dst == null) {
            throw new IllegalArgumentException("dst must not be null");
        }
        return tryPop(dst, 0, dst.length);
    }

    /**
     * Attempts to dequeue one variable-length record without blocking (consumer thread only).
     *
     * <p>Copies {@code min(len, maxLen)} bytes into {@code dst[dstOff ..)}, advances {@code tail}
     * past the full record to prevent head-of-line deadlock, and returns the exact original record
     * length {@code len} (callers detect truncation via {@code len > maxLen}). Returns {@code -1}
     * when the ring is empty.
     */
    public int tryPop(byte[] dst, int dstOff, int maxLen) {
        if (maxLen < 0 || dstOff < 0 || (dst == null ? maxLen > 0 || dstOff > 0 : dstOff > dst.length - maxLen)) {
            throw new IndexOutOfBoundsException("Invalid pop slice: off=" + dstOff + " maxLen=" + maxLen);
        }

        // Plain load own tail; acquire-load peer head so all payload bytes written by producer are visible.
        long tail = region.getLong(RING_OFF_TAIL);
        long head = region.loadLongAcquire(RING_OFF_HEAD);
        long avail = head - tail;
        if (avail == 0L) {
            return -1;
        }
        if (Long.compareUnsigned(avail, capacity) > 0 || Long.compareUnsigned(avail, RECORD_PREFIX_BYTES) < 0) {
            throw new IllegalStateException(
                "Corrupt DualSpscRing cursors: head=" + head + " tail=" + tail + " cap=" + capacity
            );
        }

        long pos = tail & mask;
        int len = readIntLEWrap(pos);
        long total = (long) RECORD_PREFIX_BYTES + (long) len;
        if (len < 0 || Long.compareUnsigned(total, avail) > 0) {
            throw new IllegalStateException(
                "Corrupt DualSpscRing record length: len=" + len + " avail=" + avail
            );
        }

        int toCopy = Math.min(len, maxLen);
        if (toCopy > 0) {
            readBytesWrap((pos + RECORD_PREFIX_BYTES) & mask, dst, dstOff, toCopy);
        }

        // Release-store tail so all payload reads complete before the producer can overwrite these bytes.
        region.storeLongRelease(RING_OFF_TAIL, tail + total);
        return len;
    }

    /** Allocates an exact-sized array for the next record and dequeues it, or returns {@code null} if empty. */
    public byte[] tryPop() {
        int len = peekLength();
        if (len < 0) {
            return null;
        }
        byte[] out = len == 0 ? EMPTY : new byte[len];
        int got = tryPop(out, 0, len);
        if (got != len) {
            throw new IllegalStateException("Concurrent consumer detected: peek=" + len + " pop=" + got);
        }
        return out;
    }

    @FunctionalInterface
    interface UnreadRecordVisitor {
        void visit(DualSpscRing ring, long payloadPos, int len);
    }

    /**
     * Visits every unread record in {@code [tail, head)} in FIFO order without advancing
     * {@code tail} or copying payloads (consumer thread only).
     */
    void forEachUnread(UnreadRecordVisitor visitor) {
        if (visitor == null) {
            throw new IllegalArgumentException("visitor must not be null");
        }
        long tail = region.getLong(RING_OFF_TAIL);
        long head = region.loadLongAcquire(RING_OFF_HEAD);
        long avail = head - tail;
        if (avail == 0L) {
            return;
        }
        if (Long.compareUnsigned(avail, capacity) > 0) {
            throw new IllegalStateException(
                "Corrupt DualSpscRing cursors: head=" + head + " tail=" + tail + " cap=" + capacity
            );
        }
        long cur = tail;
        while (cur != head) {
            long rem = head - cur;
            if (Long.compareUnsigned(rem, RECORD_PREFIX_BYTES) < 0) {
                throw new IllegalStateException(
                    "Corrupt DualSpscRing cursors: head=" + head + " cur=" + cur + " cap=" + capacity
                );
            }
            long pos = cur & mask;
            int len = readIntLEWrap(pos);
            long total = (long) RECORD_PREFIX_BYTES + (long) len;
            if (len < 0 || Long.compareUnsigned(total, rem) > 0) {
                throw new IllegalStateException(
                    "Corrupt DualSpscRing record length: len=" + len + " rem=" + rem
                );
            }
            visitor.visit(this, (pos + RECORD_PREFIX_BYTES) & mask, len);
            cur += total;
        }
    }

    int readU16LEAt(long ringPos) {
        long p = ringPos & mask;
        int b0 = region.getByte(HEADER_BYTES + p) & 0xFF;
        int b1 = region.getByte(HEADER_BYTES + ((p + 1L) & mask)) & 0xFF;
        return b0 | (b1 << 8);
    }

    int readIntLEAt(long ringPos) {
        return readIntLEWrap(ringPos & mask);
    }

    long readLongLEAt(long ringPos) {
        long p = ringPos & mask;
        long lo = Integer.toUnsignedLong(readIntLEWrap(p));
        long hi = Integer.toUnsignedLong(readIntLEWrap((p + 4L) & mask));
        return lo | (hi << 32);
    }

    private void incrementDropped() {
        long cur = region.getLong(RING_OFF_DROPPED);
        region.storeLongRelease(RING_OFF_DROPPED, cur + 1L);
    }

    private void writeIntLEWrap(long pos, int value) {
        if (pos + RECORD_PREFIX_BYTES <= capacity) {
            region.putInt(HEADER_BYTES + pos, value);
            return;
        }
        region.putByte(HEADER_BYTES + (pos & mask), (byte) value);
        region.putByte(HEADER_BYTES + ((pos + 1L) & mask), (byte) (value >>> 8));
        region.putByte(HEADER_BYTES + ((pos + 2L) & mask), (byte) (value >>> 16));
        region.putByte(HEADER_BYTES + ((pos + 3L) & mask), (byte) (value >>> 24));
    }

    private int readIntLEWrap(long pos) {
        if (pos + RECORD_PREFIX_BYTES <= capacity) {
            return region.getInt(HEADER_BYTES + pos);
        }
        int b0 = region.getByte(HEADER_BYTES + (pos & mask)) & 0xFF;
        int b1 = region.getByte(HEADER_BYTES + ((pos + 1L) & mask)) & 0xFF;
        int b2 = region.getByte(HEADER_BYTES + ((pos + 2L) & mask)) & 0xFF;
        int b3 = region.getByte(HEADER_BYTES + ((pos + 3L) & mask)) & 0xFF;
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    private void writeBytesWrap(long pos, byte[] src, int srcOff, int len) {
        int first = (int) Math.min((long) len, capacity - pos);
        region.putBytes(HEADER_BYTES + pos, src, srcOff, first);
        int rem = len - first;
        if (rem > 0) {
            region.putBytes(HEADER_BYTES, src, srcOff + first, rem);
        }
    }

    private void readBytesWrap(long pos, byte[] dst, int dstOff, int len) {
        int first = (int) Math.min((long) len, capacity - pos);
        region.getBytes(HEADER_BYTES + pos, dst, dstOff, first);
        int rem = len - first;
        if (rem > 0) {
            region.getBytes(HEADER_BYTES, dst, dstOff + first, rem);
        }
    }

    /**
     * Holds all five disjoint v2 SPSC rings so the Client/Render thread and Integrated Server thread
     * never contend on the same ring or share a cache line.
     */
    public static final class DualDomainRings {
        public static final long DEFAULT_EVENT_CAP = 65536L;
        public static final long DEFAULT_CMD_CAP = 65536L;
        /** Room for the largest {@code fill_box} ({@code 262,144} blocks take about 4 MiB) and as much again for the rest. */
        public static final long DEFAULT_SERVER_CMD_CAP = 8L * 1024L * 1024L;
        public static final long DEFAULT_DIAG_CAP = 16384L;

        public final DualSpscRing clientEvent;
        public final DualSpscRing serverEvent;
        public final DualSpscRing clientCmd;
        public final DualSpscRing serverCmd;
        public final DualSpscRing diag;

        public DualDomainRings(
            DualSpscRing clientEvent,
            DualSpscRing serverEvent,
            DualSpscRing clientCmd,
            DualSpscRing serverCmd,
            DualSpscRing diag
        ) {
            if (clientEvent == null || serverEvent == null || clientCmd == null || serverCmd == null || diag == null) {
                throw new IllegalArgumentException("All five DualDomainRings instances must be non-null");
            }
            this.clientEvent = clientEvent;
            this.serverEvent = serverEvent;
            this.clientCmd = clientCmd;
            this.serverCmd = serverCmd;
            this.diag = diag;
        }

        /** Allocates all five rings with default power-of-two capacities (64 KiB event/client cmd, 8 MiB server cmd, 16 KiB diag). */
        public static DualDomainRings allocate(NativeBackend backend) {
            return allocate(backend, DEFAULT_EVENT_CAP, DEFAULT_CMD_CAP, DEFAULT_SERVER_CMD_CAP, DEFAULT_DIAG_CAP);
        }

        /** Allocates all five rings with caller-specified power-of-two capacities, {@code cmdCap} for both command rings. */
        public static DualDomainRings allocate(
            NativeBackend backend, long eventCap, long cmdCap, long diagCap
        ) {
            return allocate(backend, eventCap, cmdCap, cmdCap, diagCap);
        }

        /** Allocates all five rings with caller-specified power-of-two capacities. */
        public static DualDomainRings allocate(
            NativeBackend backend, long eventCap, long cmdCap, long serverCmdCap, long diagCap
        ) {
            return new DualDomainRings(
                DualSpscRing.allocate(backend, eventCap),
                DualSpscRing.allocate(backend, eventCap),
                DualSpscRing.allocate(backend, cmdCap),
                DualSpscRing.allocate(backend, serverCmdCap),
                DualSpscRing.allocate(backend, diagCap)
            );
        }

        /**
         * Writes all five dual-domain ring base addresses into {@code frame} ({@code 0x3D0..0x3F0})
         * and explicitly clears the legacy v1 256-byte ring slots ({@code 0x068} and {@code 0x070})
         * to {@code 0L} so a legacy reader cannot interpret a 192-byte {@code DualRingHeader}
         * capacity field at {@code 0x80} as a read cursor.
         */
        public void bindToHostFrame(OffHeapRegion frame) {
            if (frame == null || frame.byteSize() < HostAbi.HOST_FRAME_BYTES) {
                throw new IllegalArgumentException(
                    "HostFrame region must be at least " + HostAbi.HOST_FRAME_BYTES + " bytes"
                );
            }
            long ce = clientEvent.address();
            long se = serverEvent.address();
            long cc = clientCmd.address();
            long sc = serverCmd.address();
            long dg = diag.address();

            frame.putLong(HostAbi.HF_EVENT_RING_ADDR, 0L);
            frame.putLong(HostAbi.HF_CMD_RING_ADDR, 0L);
            frame.putLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR, ce);
            frame.putLong(HostAbi.HF_SERVER_EVENT_RING_ADDR, se);
            frame.putLong(HostAbi.HF_CLIENT_CMD_RING_ADDR, cc);
            frame.putLong(HostAbi.HF_SERVER_CMD_RING_ADDR, sc);
            frame.putLong(HostAbi.HF_DIAG_RING_ADDR, dg);
        }
    }
}
