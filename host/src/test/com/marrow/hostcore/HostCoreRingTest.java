package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Pure Java 8 verification suite for {@code com.marrow.hostcore} (runs on JDK 25 FFM,
 * JDK 25 forced JNI, and JRE 8 JNI).
 */
public final class HostCoreRingTest {
    private static final long EXPECTED_SCHEMA_HASH = 0xDDF946659267068CL;
    private static final int STRESS_RECORDS = 40_000;
    private static final int STRESS_MAX_PAYLOAD = 512;
    private static final long STRESS_RING_CAP = 4096L;
    /** Longest wait for one record. Only a stuck ring reaches it, however slowly the machine schedules the threads. */
    private static final long STRESS_RECORD_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(30L);

    private HostCoreRingTest() {}

    public static void main(String[] args) throws Exception {
        int feature = NativeBackend.javaFeatureVersion();
        String forced = System.getProperty(NativeBackend.BACKEND_PROPERTY, "").trim();
        NativeBackend backend = NativeBackend.create();
        OffHeapRegion probe = backend.allocAligned(128L, HostAbi.ALIGNMENT);
        System.out.println(
            "[HostCoreRingTest] java=" + feature
                + " forced='" + forced + "'"
                + " backend=" + backend.backendName()
                + " hasNativeAddr=" + (probe.address() != 0L)
                + " unsafe=" + JniNativeBackend.isUnsafeAvailable()
        );

        testAbiSchemaAndHeaderConstants();
        testBackendSelection(feature, forced, backend);
        testOffHeapRegionPrimitives(backend);
        testCapacityValidation(backend);
        testHeaderOffsetsAndAttach(backend);
        testRingBehavesLikeBoundedFifo(backend);
        testWrappedLengthPrefixIsLittleEndian(backend);
        testRingRefusesCorruptCursorsAndLengths(backend);
        testRingRefusesUnusableMemory(backend);
        testBothRingsPublishCursorsLast(backend);
        testIngestWriterCountsSkippedTailBytes(backend);
        testIngestWriterLeavesNoStaleBytes(backend);
        testIngestWriterRefusesInvalidHeaders(backend);
        testIngestReaderRefusesCorruptMemory(backend);
        testDualDomainRings(backend);
        testRuntimeHostFrameBindingsAndChunkIngest(backend);
        testChunkIngestUsedBytesConcurrentSnapshot(backend);
        testConcurrentStress(backend);
        testJniAllocationTrackingClearedOnShutdown();
        testJniAllocationPausedDuringShutdown();
        testJniPreloadAddressRefresh();
        testJniPreloadRelocationConcurrency();
        testRegionBoundsAndJniHardening(feature, backend);
        testFfmBackendHardening(feature, backend);
        testMarrowBridgeSmoke();
        testPlayerInvSyncInterruptedScanPreservesDelta();
        testPlayerInvSyncRejectsNestedScan();
        testPlayerInvSyncAbortsCommitWhenRemovedOrReplacedDuringScan();
        testCustomPayloadCodecMap();
        testPacketArenaSeamlessWrap(backend);

        backend.shutdown();
        System.out.println("[HostCoreRingTest] ALL PASS (" + backend.backendName() + ")");
    }

    private static void testAbiSchemaAndHeaderConstants() {
        checkEq(EXPECTED_SCHEMA_HASH, HostAbi.ABI_SCHEMA_HASH, "ABI_SCHEMA_HASH");
        checkEq(2, HostAbi.ABI_SCHEMA_VERSION, "ABI_SCHEMA_VERSION");
        checkEq(1, HostAbi.ABI_VERSION, "ABI_VERSION");
        HostAbi.verifySchemaHash(EXPECTED_SCHEMA_HASH);

        boolean threw = false;
        try {
            HostAbi.verifySchemaHash(EXPECTED_SCHEMA_HASH ^ 1L);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "verifySchemaHash must throw IllegalStateException on mismatch");

        checkEq(0L, HostAbi.RING_OFF_HEAD, "RING_OFF_HEAD");
        checkEq(64L, HostAbi.RING_OFF_TAIL, "RING_OFF_TAIL");
        checkEq(128L, HostAbi.RING_OFF_CAP, "RING_OFF_CAP");
        checkEq(136L, HostAbi.RING_OFF_DROPPED, "RING_OFF_DROPPED");
        checkEq(192L, HostAbi.RING_HEADER_BYTES, "RING_HEADER_BYTES");

        checkEq(0x068L, HostAbi.HF_EVENT_RING_ADDR, "HF_EVENT_RING_ADDR");
        checkEq(0x070L, HostAbi.HF_CMD_RING_ADDR, "HF_CMD_RING_ADDR");
        checkEq(0x0C8L, HostAbi.HF_MAIN_CHUNK_BUF_ADDR, "HF_MAIN_CHUNK_BUF_ADDR");
        checkEq(0x3D0L, HostAbi.HF_CLIENT_EVENT_RING_ADDR, "HF_CLIENT_EVENT_RING_ADDR");
        checkEq(0x3D8L, HostAbi.HF_SERVER_EVENT_RING_ADDR, "HF_SERVER_EVENT_RING_ADDR");
        checkEq(0x3E0L, HostAbi.HF_CLIENT_CMD_RING_ADDR, "HF_CLIENT_CMD_RING_ADDR");
        checkEq(0x3E8L, HostAbi.HF_SERVER_CMD_RING_ADDR, "HF_SERVER_CMD_RING_ADDR");
        checkEq(0x3F0L, HostAbi.HF_DIAG_RING_ADDR, "HF_DIAG_RING_ADDR");
    }

    private static void testBackendSelection(int feature, String forced, NativeBackend backend) {
        if ("jni".equalsIgnoreCase(forced)) {
            checkEq("jni-8", backend.backendName(), "forced JNI backend name");
            checkEq(HostAbi.HCAP_JNI_8, backend.hostCapBit(), "forced JNI cap bit");
        } else if (feature >= 25) {
            checkEq("ffm-25", backend.backendName(), "Java 25 default backend name");
            checkEq(HostAbi.HCAP_FFM_25, backend.hostCapBit(), "Java 25 cap bit");
        } else if (feature < NativeBackend.FFM_MIN_JAVA_FEATURE) {
            checkEq("jni-8", backend.backendName(), "Java 8..21 default backend name");
            checkEq(HostAbi.HCAP_JNI_8, backend.hostCapBit(), "Java 8..21 cap bit");
        }
        check(!backend.isBound(), "fresh backend must not be bound");
        checkEq(-1, backend.abiVersion(), "unbound abiVersion");
    }

    private static void testOffHeapRegionPrimitives(NativeBackend backend) {
        OffHeapRegion r = backend.allocAligned(256L, HostAbi.ALIGNMENT);
        checkEq(256L, r.byteSize(), "region byteSize");
        if (r.address() != 0L) {
            checkEq(0L, r.address() & (HostAbi.ALIGNMENT - 1L), "128-byte alignment");
        } else {
            check(!"ffm-25".equals(backend.backendName()), "FFM backend must always return non-zero address");
        }

        // Verify zero-initialized memory.
        for (int i = 0; i < 256; i++) {
            checkEq((byte) 0, r.getByte(i), "zero init byte " + i);
        }

        r.putByte(0L, (byte) 0xA5);
        r.putShort(2L, (short) 0x1234);
        r.putInt(4L, 0x78563412);
        r.putLong(8L, 0x0102030405060708L);
        r.putFloat(16L, 3.25f);
        r.putDouble(24L, -42.125d);
        byte[] msg = new byte[] { 10, 20, 30, 40, 50 };
        r.putBytes(32L, msg, 1, 3);

        checkEq((byte) 0xA5, r.getByte(0L), "getByte");
        checkEq((short) 0x1234, r.getShort(2L), "getShort");
        checkEq((byte) 0x34, r.getByte(2L), "little-endian short low byte");
        checkEq((byte) 0x12, r.getByte(3L), "little-endian short high byte");
        checkEq(0x78563412, r.getInt(4L), "getInt");
        checkEq(0x0102030405060708L, r.getLong(8L), "getLong");
        checkEq(Float.floatToRawIntBits(3.25f), Float.floatToRawIntBits(r.getFloat(16L)), "getFloat");
        checkEq(Double.doubleToRawLongBits(-42.125d), Double.doubleToRawLongBits(r.getDouble(24L)), "getDouble");

        byte[] out = new byte[5];
        r.getBytes(32L, out, 2, 3);
        checkEq((byte) 20, out[2], "getBytes[0]");
        checkEq((byte) 30, out[3], "getBytes[1]");
        checkEq((byte) 40, out[4], "getBytes[2]");

        r.storeLongRelease(64L, 0x1122334455667788L);
        checkEq(0x1122334455667788L, r.loadLongAcquire(64L), "loadLongAcquire/storeLongRelease");
        if (r.address() != 0L) {
            backend.storeLongRelease(r.address() + 72L, 0x8877665544332211L);
            checkEq(0x8877665544332211L, backend.loadLongAcquire(r.address() + 72L), "raw-addr acquire/release");
        }
        backend.releaseFence();
        backend.acquireFence();

        r.fillZero(0L, 64L);
        checkEq(0L, r.getLong(8L), "fillZero cleared long");
        checkEq(0x1122334455667788L, r.loadLongAcquire(64L), "fillZero preserved trailing bytes");

        boolean oob = false;
        try {
            r.getLong(252L);
        } catch (IndexOutOfBoundsException expected) {
            oob = true;
        }
        check(oob, "out-of-bounds getLong must throw");
    }

    private static void testCapacityValidation(NativeBackend backend) {
        long[] invalid = { 0L, 1L, 4L, 6L, 12L, 100L, 4084L, 65344L, -64L };
        for (long cap : invalid) {
            boolean threw = false;
            try {
                DualSpscRing.allocate(backend, cap);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "non-power-of-two capacity must be rejected: " + cap);
        }
        DualSpscRing ok = DualSpscRing.allocate(backend, 64L);
        checkEq(64L, ok.capacity(), "valid capacity");
        checkEq(192L + 64L, ok.region().byteSize(), "total allocated bytes");
    }

    private static void testHeaderOffsetsAndAttach(NativeBackend backend) {
        DualSpscRing ring = DualSpscRing.allocate(backend, 128L);
        OffHeapRegion raw = ring.region();
        checkEq(0L, raw.loadLongAcquire(0L), "raw head init");
        checkEq(0L, raw.loadLongAcquire(64L), "raw tail init");
        checkEq(128L, raw.getLong(128L), "raw cap init");
        checkEq(0L, raw.getLong(136L), "raw dropped init");

        byte[] payload = new byte[] { 7, 8, 9, 10, 11 };
        check(ring.tryPush(payload), "push succeeded");
        checkEq(9L, raw.loadLongAcquire(0L), "raw head after 5-byte record");
        checkEq(0L, raw.loadLongAcquire(64L), "raw tail before pop");

        DualSpscRing attached = DualSpscRing.attach(raw);
        checkEq(128L, attached.capacity(), "attached capacity");
        byte[] got = attached.tryPop();
        check(got != null && got.length == 5, "attached pop length");
        for (int i = 0; i < payload.length; i++) {
            checkEq(payload[i], got[i], "attached pop byte " + i);
        }
        checkEq(9L, raw.loadLongAcquire(64L), "raw tail after pop");
        check(ring.isEmpty(), "ring empty after pop");
    }

    /**
     * Invariant: for any record sizes and any cursor position, including past 2^64, the ring is a bounded FIFO. A push
     * is accepted exactly when 4 + length bytes are free, a refused push changes only the drop counter, records come
     * back whole and in order even after a truncated pop, and nothing outside the ring's own bytes is written.
     */
    private static void testRingBehavesLikeBoundedFifo(NativeBackend backend) {
        Random random = new Random(0x5EEDL);
        for (int cap : new int[] { 8, 16, 64, 4096 }) {
            for (long start : new long[] { 0L, cap - 3L, cap - 1L, -1L, -2L, -cap - 3L }) {
                OffHeapRegion region = backend.allocAligned(DualSpscRing.HEADER_BYTES + cap + 64L, HostAbi.ALIGNMENT);
                for (long i = 0L; i < region.byteSize(); i++) {
                    region.putByte(i, (byte) 0x5A);
                }
                DualSpscRing ring = DualSpscRing.initialize(region, cap);
                region.storeLongRelease(DualSpscRing.RING_OFF_TAIL, start);
                region.storeLongRelease(DualSpscRing.RING_OFF_HEAD, start);
                runRandomRingOperations(ring, random, "cap=" + cap + " start=" + start);
                for (long i = DualSpscRing.HEADER_BYTES + cap; i < region.byteSize(); i++) {
                    checkEq((byte) 0x5A, region.getByte(i), "byte past the ring end, cap=" + cap);
                }
                for (long i = 8L; i < DualSpscRing.HEADER_BYTES; i += 8L) {
                    if (i != DualSpscRing.RING_OFF_TAIL && i != DualSpscRing.RING_OFF_CAP && i != DualSpscRing.RING_OFF_DROPPED) {
                        checkEq(0L, region.getLong(i), "header padding at " + i);
                    }
                }
                ring.reset();
                check(ring.isEmpty() && ring.head() == 0L && ring.dropped() == 0L, "reset clears cursors and drop counter");
            }
        }
    }

    private static void runRandomRingOperations(DualSpscRing ring, Random random, String label) {
        int cap = (int) ring.capacity();
        Deque<byte[]> expected = new ArrayDeque<byte[]>();
        int used = 0;
        long dropped = 0L;
        for (int step = 0; step < 1500; step++) {
            String at = label + " step=" + step;
            if (random.nextInt(5) < 3) {
                // Half of the sizes land within one byte of exactly filling the ring.
                int len = Math.max(0, random.nextBoolean() ? cap - used - 5 + random.nextInt(3) : random.nextInt(cap + 2));
                byte[] src = new byte[len + 3];
                random.nextBytes(src);
                int srcOff = random.nextInt(4);
                boolean fits = 4 + len <= cap - used;
                checkEq(Boolean.valueOf(fits), Boolean.valueOf(ring.tryPush(src, srcOff, len)), at + " push accepted, len=" + len);
                if (fits) {
                    expected.add(Arrays.copyOfRange(src, srcOff, srcOff + len));
                    used += 4 + len;
                } else {
                    dropped++;
                }
            } else {
                byte[] want = expected.poll();
                checkEq(want == null ? -1 : want.length, ring.peekLength(), at + " peekLength");
                if (random.nextBoolean()) {
                    byte[] got = ring.tryPop();
                    check(Arrays.equals(want, got), at + " popped record equals the oldest pushed one");
                } else {
                    byte[] dst = new byte[cap + 2];
                    Arrays.fill(dst, (byte) 0x7E);
                    int maxLen = random.nextInt(cap + 1);
                    checkEq(want == null ? -1 : want.length, ring.tryPop(dst, 1, maxLen), at + " pop returns the full length");
                    byte[] wantDst = new byte[cap + 2];
                    Arrays.fill(wantDst, (byte) 0x7E);
                    if (want != null) {
                        System.arraycopy(want, 0, wantDst, 1, Math.min(maxLen, want.length));
                    }
                    check(Arrays.equals(wantDst, dst), at + " pop writes only the first min(length, maxLen) bytes");
                }
                used -= want == null ? 0 : 4 + want.length;
            }
            checkEq(used, ring.usedBytes(), at + " usedBytes");
            checkEq(cap - used, ring.freeBytes(), at + " freeBytes");
            checkEq(dropped, ring.dropped(), at + " dropped");
        }
    }

    private static void testWrappedLengthPrefixIsLittleEndian(NativeBackend backend) {
        int cap = 1 << 17;
        byte[] payload = new byte[0x12345];
        new Random(1L).nextBytes(payload);
        for (int bytesBeforeEnd = 1; bytesBeforeEnd <= 4; bytesBeforeEnd++) {
            DualSpscRing ring = DualSpscRing.allocate(backend, cap);
            ring.region().storeLongRelease(DualSpscRing.RING_OFF_TAIL, cap - bytesBeforeEnd);
            ring.region().storeLongRelease(DualSpscRing.RING_OFF_HEAD, cap - bytesBeforeEnd);
            check(ring.tryPush(payload), "push with " + bytesBeforeEnd + " bytes before the ring end");
            int[] prefix = { 0x45, 0x23, 0x01, 0x00 };
            for (int i = 0; i < 4; i++) {
                long at = DualSpscRing.HEADER_BYTES + ((cap - bytesBeforeEnd + i) & (cap - 1));
                checkEq(prefix[i], ring.region().getByte(at) & 0xFF, "length prefix byte " + i + ", split " + bytesBeforeEnd);
            }
            check(Arrays.equals(payload, ring.tryPop()), "record survives a prefix split " + bytesBeforeEnd + " bytes before the end");
        }
    }

    private static void testRingRefusesCorruptCursorsAndLengths(NativeBackend backend) {
        // tail, head, length prefix stored at tail
        long[][] corrupt = {
            { 0L, 65L, 4L },  // more unread bytes than the ring holds
            { 8L, 4L, 0L },   // head behind tail
            { 0L, 3L, 0L },   // unread bytes too few for a length prefix
            { 0L, 12L, 9L },  // record runs past head
            { 0L, 64L, -1L }, // negative length
        };
        for (long[] row : corrupt) {
            String label = "tail=" + row[0] + " head=" + row[1] + " len=" + row[2];
            DualSpscRing ring = DualSpscRing.allocate(backend, 64L);
            OffHeapRegion raw = ring.region();
            raw.putInt(DualSpscRing.HEADER_BYTES + row[0], (int) row[2]);
            raw.storeLongRelease(DualSpscRing.RING_OFF_TAIL, row[0]);
            raw.storeLongRelease(DualSpscRing.RING_OFF_HEAD, row[1]);
            byte[] dst = new byte[64];
            checkIse("tryPop " + label, () -> ring.tryPop(dst, 0, dst.length));
            checkIse("peekLength " + label, () -> ring.peekLength());
            checkEq(row[0], ring.tail(), "tail stays put, " + label);
            check(Arrays.equals(new byte[64], dst), "nothing is copied out, " + label);
            if (Long.compareUnsigned(row[1] - row[0], 64L) > 0) {
                checkEq(0L, ring.freeBytes(), "no free bytes, " + label);
                check(!ring.tryPush(new byte[1]), "push refused, " + label);
                checkEq(row[1], ring.head(), "head stays put, " + label);
            }
        }
    }

    private static void testRingRefusesUnusableMemory(NativeBackend backend) {
        OffHeapRegion small = backend.allocAligned(DualSpscRing.HEADER_BYTES + 63L, HostAbi.ALIGNMENT);
        checkIae("initialize a region one byte short", () -> DualSpscRing.initialize(small, 64L));
        small.putLong(DualSpscRing.RING_OFF_CAP, 64L);
        checkIae("attach when the stored capacity exceeds the region", () -> DualSpscRing.attach(small));
        small.putLong(DualSpscRing.RING_OFF_CAP, 24L);
        checkIae("attach when the stored capacity is not a power of two", () -> DualSpscRing.attach(small));

        InterceptingOffHeapRegion misaligned = new InterceptingOffHeapRegion(backend.allocAligned(256L, HostAbi.ALIGNMENT)) {
            @Override public long address() { return 0x1004L; }
        };
        misaligned.putLong(DualSpscRing.RING_OFF_CAP, 64L);
        checkIae("initialize at a misaligned address", () -> DualSpscRing.initialize(misaligned, 64L));
        checkIae("attach at a misaligned address", () -> DualSpscRing.attach(misaligned));

        DualSpscRing ring = DualSpscRing.allocate(backend, 64L);
        checkOob("push slice past the source end", () -> ring.tryPush(new byte[4], 1, 4));
        checkOob("pop slice past the destination end", () -> ring.tryPop(new byte[4], 1, 4));
        checkEq(0L, ring.head(), "a refused slice does not publish");
        OffHeapRegion shortFrame = backend.allocAligned(HostAbi.HOST_FRAME_BYTES - 8L, HostAbi.ALIGNMENT);
        checkIae("bind to a short HostFrame", () -> new DualSpscRing.DualDomainRings(ring, ring, ring, ring, ring).bindToHostFrame(shortFrame));
    }

    /** Without this order a consumer on ARM64 can see the new cursor before the bytes it covers. */
    private static void testBothRingsPublishCursorsLast(NativeBackend backend) {
        InterceptingOffHeapRegion spsc = new InterceptingOffHeapRegion(DualSpscRing.allocate(backend, 64L).region());
        DualSpscRing ring = DualSpscRing.attach(spsc);
        for (int lap = 0; lap < 4; lap++) {
            spsc.resetTrace();
            check(ring.tryPush(new byte[21]), "push lap " + lap);
            checkCursorOrder("DualSpscRing.tryPush", spsc.trace, DualSpscRing.RING_OFF_HEAD, DualSpscRing.RING_OFF_TAIL);
            spsc.resetTrace();
            checkEq(21, ring.tryPop(new byte[21]), "pop lap " + lap);
            checkCursorOrder("DualSpscRing.tryPop", spsc.trace, DualSpscRing.RING_OFF_TAIL, DualSpscRing.RING_OFF_HEAD);
        }
        spsc.resetTrace();
        DualSpscRing.initialize(spsc, 64L);
        checkEq("release " + DualSpscRing.RING_OFF_CAP, spsc.trace.get(spsc.trace.size() - 1), "capacity is published last");

        InterceptingOffHeapRegion ingest = new InterceptingOffHeapRegion(ChunkIngestBridge.allocateRing(backend, 128L));
        ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
        for (int lap = 0; lap < 4; lap++) {
            ingest.resetTrace();
            check(ChunkIngestBridge.writeUniform(ingest, 0, lap, 0, 0, 1, false, 7, 0, 0, null, null, null), "ingest write");
            checkCursorOrder("ingest write", ingest.trace, ChunkIngestBridge.RING_OFF_HEAD, ChunkIngestBridge.RING_OFF_TAIL);
            ingest.resetTrace();
            check(ChunkIngestBridge.readSection(ingest, rec), "ingest read");
            checkCursorOrder("ingest read", ingest.trace, ChunkIngestBridge.RING_OFF_TAIL, ChunkIngestBridge.RING_OFF_HEAD);
        }
    }

    private static void checkCursorOrder(String what, List<String> trace, long ownCursor, long peerCursor) {
        int peerLoaded = trace.indexOf("acquire " + peerCursor);
        check(peerLoaded >= 0 && !trace.contains("read " + peerCursor), what + " loads the peer cursor with acquire: " + trace);
        for (String access : trace.subList(0, peerLoaded)) {
            check(Long.parseLong(access.substring(access.indexOf(' ') + 1)) < DualSpscRing.HEADER_BYTES,
                what + " touches data before loading the peer cursor: " + trace);
        }
        checkEq(trace.size() - 1, trace.indexOf("release " + ownCursor), what + " releases its cursor once, as the last access");
        check(!trace.contains("write " + ownCursor), what + " never stores its cursor without release");
    }

    private static OffHeapRegion ingestRingAt(NativeBackend backend, long tail, long head) {
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 128L);
        for (long i = ChunkIngestBridge.RING_HEADER_BYTES; i < ring.byteSize(); i++) {
            ring.putByte(i, (byte) 0xAB);
        }
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, tail);
        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, head);
        return ring;
    }

    private static boolean writeUniform40Bytes(OffHeapRegion ring) {
        return ChunkIngestBridge.writeUniform(ring, 0, 1, 2, 3, 9, false, 0x1234, 0, 0, null, null, null);
    }

    private static byte[] ingestData(OffHeapRegion ring) {
        byte[] data = new byte[(int) (ring.byteSize() - ChunkIngestBridge.RING_HEADER_BYTES)];
        ring.getBytes(ChunkIngestBridge.RING_HEADER_BYTES, data, 0, data.length);
        return data;
    }

    private static void testIngestWriterCountsSkippedTailBytes(NativeBackend backend) {
        // 16 bytes are left before the end, so a 40 byte record costs 56. With 48 free it would overwrite unread data.
        OffHeapRegion tight = ingestRingAt(backend, 32L, 112L);
        byte[] before = ingestData(tight);
        check(!writeUniform40Bytes(tight), "record that only fits by overwriting unread bytes is refused");
        checkEq(112L, ChunkIngestBridge.head(tight), "refused record leaves head");
        checkEq(1L, ChunkIngestBridge.dropped(tight), "refused record is counted");
        check(Arrays.equals(before, ingestData(tight)), "refused record writes no wrap marker and no payload");

        OffHeapRegion exact = ingestRingAt(backend, 40L, 112L);
        check(writeUniform40Bytes(exact), "record costing exactly the free bytes is accepted");
        checkEq(168L, ChunkIngestBridge.head(exact), "head advances over the skipped tail");
        checkEq(ChunkIngestBridge.WRAP_MARKER, exact.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 112L), "wrap marker");

        OffHeapRegion flush = ingestRingAt(backend, 88L, 88L);
        check(writeUniform40Bytes(flush), "record ending exactly at the ring end");
        checkEq(128L, ChunkIngestBridge.head(flush), "a record that fits before the end does not wrap");

        for (long[] corrupt : new long[][] { { 0L, 136L }, { 8L, 0L }, { 4L, 4L } }) {
            OffHeapRegion ring = ingestRingAt(backend, corrupt[0], corrupt[1]);
            checkIse("write with tail=" + corrupt[0] + " head=" + corrupt[1], () -> writeUniform40Bytes(ring));
            checkEq(corrupt[1], ChunkIngestBridge.head(ring), "corrupt cursors are not advanced");
        }
    }

    private static void testIngestWriterLeavesNoStaleBytes(NativeBackend backend) {
        OffHeapRegion uniform = ingestRingAt(backend, 112L, 112L);
        check(writeUniform40Bytes(uniform), "uniform record after a wrap");
        checkEq(0L, uniform.getInt(ChunkIngestBridge.RING_HEADER_BYTES + 116L), "bytes after the wrap marker");
        checkEq(0x1234L, uniform.getLong(ChunkIngestBridge.RING_HEADER_BYTES + 32L), "uniform state, zero padded to 8 bytes");

        OffHeapRegion paletted = ChunkIngestBridge.allocateRing(backend, 8192L);
        for (long i = ChunkIngestBridge.RING_HEADER_BYTES; i < paletted.byteSize(); i++) {
            paletted.putByte(i, (byte) 0xAB);
        }
        check(ChunkIngestBridge.writeSection(paletted, ChunkIngestBridge.OP_INDIRECT_PALETTED, 1, 0, 0, 0, 0, 0, 1,
            new short[] { 5, 6 }, new long[64], null, null, null), "two entry palette");
        checkEq(0x0006_0005L, paletted.getLong(ChunkIngestBridge.RING_HEADER_BYTES + 32L), "palette, zero padded to 8 bytes");

        short[] fullPalette = new short[256];
        for (int i = 0; i < fullPalette.length; i++) {
            fullPalette[i] = (short) (i * 251 + 1);
        }
        ChunkIngestBridge.resetRing(paletted);
        check(ChunkIngestBridge.writeSection(paletted, ChunkIngestBridge.OP_INDIRECT_PALETTED, 8, 0, 0, 0, 0, 0, 1,
            fullPalette, new long[512], null, null, null), "palette of 256 entries, the 8 bit maximum");
        check(Arrays.equals(fullPalette, ChunkIngestBridge.readSection(paletted).palette), "all 256 palette entries come back");
    }

    private static void testIngestWriterRefusesInvalidHeaders(NativeBackend backend) {
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 8192L);
        checkIae("three palette entries in one bit", () -> ChunkIngestBridge.writeSection(ring,
            ChunkIngestBridge.OP_INDIRECT_PALETTED, 1, 0, 0, 0, 0, 0, 1, new short[3], new long[64], null, null, null));
        checkIae("unload carrying a light array", () -> ChunkIngestBridge.writeSection(ring,
            ChunkIngestBridge.OP_UNLOAD_SECTION, 0, ChunkIngestBridge.FLAG_HAS_SKY_ARRAY, 0, 0, 0, 0, 1,
            null, null, new byte[2048], null, null));
        checkEq(0L, ChunkIngestBridge.head(ring), "refused headers publish nothing");
    }

    private static void testIngestReaderRefusesCorruptMemory(NativeBackend backend) {
        final long data = ChunkIngestBridge.RING_HEADER_BYTES;
        Map<String, Consumer<OffHeapRegion>> faults = new LinkedHashMap<String, Consumer<OffHeapRegion>>();
        faults.put("more unread bytes than the ring holds", r -> r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 136L));
        faults.put("head inside the record header", r -> r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 8L));
        faults.put("record longer than the published bytes", r -> r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 32L));
        faults.put("total_bytes that disagrees with the header", r -> {
            r.putInt(data, 48);
            r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 48L);
        });
        faults.put("unknown op_mode", r -> r.putByte(data + ChunkIngestBridge.REC_OFF_OP_MODE, (byte) 7));
        faults.put("wrap marker that jumps past head onto an old record", r -> {
            r.putInt(data + 88L, ChunkIngestBridge.WRAP_MARKER);
            r.putLong(ChunkIngestBridge.RING_OFF_TAIL, 88L);
            r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 96L);
        });
        faults.put("wrap marker with nothing after it", r -> {
            r.putInt(data + 88L, ChunkIngestBridge.WRAP_MARKER);
            r.putLong(ChunkIngestBridge.RING_OFF_TAIL, 88L);
            r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 128L);
        });
        faults.put("record that runs over the ring end", r -> {
            byte[] header = new byte[32];
            r.getBytes(data, header, 0, 32);
            r.putBytes(data + 96L, header, 0, 32);
            r.putLong(ChunkIngestBridge.RING_OFF_TAIL, 96L);
            r.putLong(ChunkIngestBridge.RING_OFF_HEAD, 136L);
        });
        for (Map.Entry<String, Consumer<OffHeapRegion>> fault : faults.entrySet()) {
            OffHeapRegion ring = ingestRingAt(backend, 0L, 0L);
            check(writeUniform40Bytes(ring), "valid record");
            fault.getValue().accept(ring);
            long tail = ChunkIngestBridge.tail(ring);
            ChunkIngestBridge.SectionRecord out = new ChunkIngestBridge.SectionRecord();
            checkIse("read " + fault.getKey(), () -> ChunkIngestBridge.readSection(ring, out));
            checkEq(tail, ChunkIngestBridge.tail(ring), "tail stays put: " + fault.getKey());
            checkEq(0, out.totalBytes, "no record handed out: " + fault.getKey());
        }
    }

    private static void testDualDomainRings(NativeBackend backend) {
        DualSpscRing.DualDomainRings rings = DualSpscRing.DualDomainRings.allocate(backend);
        DualSpscRing[] all = {
            rings.clientEvent, rings.serverEvent, rings.clientCmd, rings.serverCmd, rings.diag
        };
        for (int i = 0; i < all.length; i++) {
            check(all[i] != null, "ring " + i + " non-null");
            for (int j = i + 1; j < all.length; j++) {
                check(all[i] != all[j], "ring " + i + " distinct from " + j);
                long ai = all[i].address();
                long aj = all[j].address();
                if (ai != 0L && aj != 0L) {
                    long si = all[i].region().byteSize();
                    long sj = all[j].region().byteSize();
                    boolean disjoint = (ai + si <= aj) || (aj + sj <= ai);
                    check(disjoint, "rings " + i + " and " + j + " must not overlap");
                }
            }
        }

        // Pushing into clientEvent must not affect any other ring.
        check(rings.clientEvent.tryPush(new byte[] { 1, 2, 3 }), "clientEvent push");
        check(rings.serverEvent.isEmpty(), "serverEvent unaffected");
        check(rings.clientCmd.isEmpty(), "clientCmd unaffected");
        check(rings.serverCmd.isEmpty(), "serverCmd unaffected");
        check(rings.diag.isEmpty(), "diag unaffected");
        checkEq(3, rings.clientEvent.tryPop().length, "clientEvent pop");

        OffHeapRegion frame = backend.allocAligned(HostAbi.HOST_FRAME_BYTES, HostAbi.ALIGNMENT);
        frame.putLong(HostAbi.HF_EVENT_RING_ADDR, 0xDEADBEEFCAFE0068L);
        frame.putLong(HostAbi.HF_CMD_RING_ADDR, 0xDEADBEEFCAFE0070L);
        rings.bindToHostFrame(frame);
        checkEq(0L, frame.getLong(HostAbi.HF_EVENT_RING_ADDR), "frame legacy event slot cleared");
        checkEq(0L, frame.getLong(HostAbi.HF_CMD_RING_ADDR), "frame legacy cmd slot cleared");
        checkEq(rings.clientEvent.address(), frame.getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR), "frame clientEvent");
        checkEq(rings.serverEvent.address(), frame.getLong(HostAbi.HF_SERVER_EVENT_RING_ADDR), "frame serverEvent");
        checkEq(rings.clientCmd.address(), frame.getLong(HostAbi.HF_CLIENT_CMD_RING_ADDR), "frame clientCmd");
        checkEq(rings.serverCmd.address(), frame.getLong(HostAbi.HF_SERVER_CMD_RING_ADDR), "frame serverCmd");
        checkEq(rings.diag.address(), frame.getLong(HostAbi.HF_DIAG_RING_ADDR), "frame diag");
    }

    private static void testRuntimeHostFrameBindingsAndChunkIngest(NativeBackend allocator) {
        Path gameDir = Paths.get(System.getProperty("java.io.tmpdir", ".")).resolve("marrow-ring-test");

        // Case 1: unallocated chunk ingest ring writes 0L on init, lazy alloc publishes address, shutdown clears it.
        StubBoundBackend b1 = new StubBoundBackend(allocator);
        HostCoreRuntime rt1 = new HostCoreRuntime(b1, gameDir, HostAbi.MC_26_1_2, true, false, false);
        try {
            OffHeapRegion f1 = rt1.hostFrame();
            checkEq(0L, f1.getLong(HostAbi.HF_EVENT_RING_ADDR), "rt1 ctor legacy event slot 0");
            checkEq(0L, f1.getLong(HostAbi.HF_CMD_RING_ADDR), "rt1 ctor legacy cmd slot 0");
            checkEq(0L, f1.getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt1 ctor chunk buf 0");

            f1.putLong(HostAbi.HF_EVENT_RING_ADDR, 0x1111L);
            f1.putLong(HostAbi.HF_CMD_RING_ADDR, 0x2222L);
            f1.putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0x3333L);
            b1.observedFrame = f1;
            check(rt1.init(0L), "rt1 init succeeds");
            checkEq(0L, b1.chunkBufAtInit, "rt1 init writes 0L when chunk ingest ring absent");
            checkEq(0L, f1.getLong(HostAbi.HF_EVENT_RING_ADDR), "rt1 init clears legacy event slot");
            checkEq(0L, f1.getLong(HostAbi.HF_CMD_RING_ADDR), "rt1 init clears legacy cmd slot");
            checkEq(rt1.rings().clientEvent.address(), f1.getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR), "rt1 ce");
            checkEq(rt1.rings().serverEvent.address(), f1.getLong(HostAbi.HF_SERVER_EVENT_RING_ADDR), "rt1 se");
            checkEq(rt1.rings().clientCmd.address(), f1.getLong(HostAbi.HF_CLIENT_CMD_RING_ADDR), "rt1 cc");
            checkEq(rt1.rings().serverCmd.address(), f1.getLong(HostAbi.HF_SERVER_CMD_RING_ADDR), "rt1 sc");
            checkEq(rt1.rings().diag.address(), f1.getLong(HostAbi.HF_DIAG_RING_ADDR), "rt1 dg");

            MarrowBridge.eventRingAddr = 0x4444L;
            MarrowBridge.cmdRingAddr = 0x5555L;
            rt1.installIntoBridge();
            checkEq(0L, MarrowBridge.eventRingAddr, "bridge legacy eventRingAddr cleared");
            checkEq(0L, MarrowBridge.cmdRingAddr, "bridge legacy cmdRingAddr cleared");
            checkEq(rt1.rings().clientEvent.address(), MarrowBridge.clientEventRingAddr, "bridge clientEventRingAddr");
            checkEq(rt1.rings().serverEvent.address(), MarrowBridge.serverEventRingAddr, "bridge serverEventRingAddr");
            checkEq(rt1.rings().clientCmd.address(), MarrowBridge.clientCmdRingAddr, "bridge clientCmdRingAddr");
            checkEq(rt1.rings().serverCmd.address(), MarrowBridge.serverCmdRingAddr, "bridge serverCmdRingAddr");
            checkEq(rt1.rings().diag.address(), MarrowBridge.diagRingAddr, "bridge diagRingAddr");

            OffHeapRegion ring1 = rt1.initChunkIngestRing(4096L);
            checkEq(ring1.address(), rt1.chunkIngestRingAddress(), "rt1 chunkIngestRingAddress");
            checkEq(ring1.address(), f1.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt1 lazy alloc published");
            if (f1.address() != 0L) {
                check(ring1.address() != 0L, "rt1 native chunk ingest ring address non-zero");
            }

            rt1.shutdown();
            checkEq(0L, f1.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt1 shutdown clears chunk buf");
            checkEq(0L, rt1.chunkIngestRingAddress(), "rt1 shutdown clears chunkIngestRingAddress");
        } finally {
            rt1.shutdown();
        }

        // Case 2: chunk ingest ring allocated before init is published into HostFrame before backend.init.
        StubBoundBackend b2 = new StubBoundBackend(allocator);
        HostCoreRuntime rt2 = new HostCoreRuntime(b2, gameDir, HostAbi.MC_1_21_1, true, false, false);
        try {
            OffHeapRegion f2 = rt2.hostFrame();
            OffHeapRegion ring2 = rt2.initChunkIngestRing(4096L);
            long expectedAddr = ring2.address();
            checkEq(expectedAddr, f2.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt2 pre-init alloc published");

            f2.putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0L);
            b2.observedFrame = f2;
            check(rt2.init(0L), "rt2 init succeeds");
            checkEq(expectedAddr, b2.chunkBufAtInit, "rt2 init publishes pre-allocated chunk ingest ring");
            checkEq(expectedAddr, f2.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt2 frame chunk buf matches");

            rt2.shutdown();
            checkEq(0L, f2.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt2 shutdown clears chunk buf");
        } finally {
            rt2.shutdown();
        }

        // Case 3: shutdown also clears HF_MAIN_CHUNK_BUF_ADDR even when chunk ingest ring was never allocated.
        StubBoundBackend b3 = new StubBoundBackend(allocator);
        HostCoreRuntime rt3 = new HostCoreRuntime(b3, gameDir, HostAbi.MC_1_7_10, true, false, false);
        try {
            OffHeapRegion f3 = rt3.hostFrame();
            f3.putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0x9999L);
            rt3.shutdown();
            checkEq(0L, f3.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt3 shutdown clears stale chunk buf");
        } finally {
            rt3.shutdown();
        }
    }

    private static final class StubBoundBackend implements NativeBackend {
        private final NativeBackend delegate;
        OffHeapRegion observedFrame;
        long chunkBufAtInit = -1L;

        StubBoundBackend(NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public OffHeapRegion allocAligned(long bytes, long align) { return delegate.allocAligned(bytes, align); }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) {
            if (observedFrame != null) {
                chunkBufAtInit = observedFrame.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR);
            }
            return 0;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { delegate.releaseFence(); }
        @Override public void acquireFence() { delegate.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
    }

    private static void testConcurrentStress(NativeBackend backend) throws Exception {
        final DualSpscRing ring = DualSpscRing.allocate(backend, STRESS_RING_CAP);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final AtomicLong retryCount = new AtomicLong();
        final AtomicLong totalBytes = new AtomicLong();

        Thread producer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] buf = new byte[STRESS_MAX_PAYLOAD];
                    long retries = 0L;
                    long bytes = 0L;
                    for (int seq = 0; seq < STRESS_RECORDS; seq++) {
                        int len = recordLengthFor(seq);
                        fillPattern(seq, len, buf);
                        long waitStartNs = System.nanoTime();
                        while (!ring.tryPush(buf, 0, len)) {
                            retries++;
                            if (failure.get() != null) {
                                return;
                            }
                            if (System.nanoTime() - waitStartNs > STRESS_RECORD_TIMEOUT_NS) {
                                throw new AssertionError("Producer stuck at seq=" + seq);
                            }
                            Thread.yield();
                        }
                        bytes += len;
                    }
                    retryCount.set(retries);
                    totalBytes.set(bytes);
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "marrow-ring-producer");

        Thread consumer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] buf = new byte[STRESS_MAX_PAYLOAD];
                    for (int seq = 0; seq < STRESS_RECORDS; seq++) {
                        int got;
                        long waitStartNs = System.nanoTime();
                        while ((got = ring.tryPop(buf, 0, buf.length)) < 0) {
                            if (failure.get() != null) {
                                return;
                            }
                            if (System.nanoTime() - waitStartNs > STRESS_RECORD_TIMEOUT_NS) {
                                throw new AssertionError("Consumer stuck at seq=" + seq);
                            }
                            Thread.yield();
                        }
                        int expectedLen = recordLengthFor(seq);
                        if (got != expectedLen) {
                            throw new AssertionError(
                                "Length mismatch at seq=" + seq + ": expected=" + expectedLen + " got=" + got
                            );
                        }
                        verifyPattern(seq, expectedLen, buf, got);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "marrow-ring-consumer");

        HostSuite.runThreads(producer, consumer);

        if (failure.get() != null) {
            throw new AssertionError("Concurrent SPSC stress failed", failure.get());
        }
        check(ring.isEmpty(), "ring must be empty after stress");
        checkEq(ring.head(), ring.tail(), "head == tail after stress");
        checkEq(retryCount.get(), ring.dropped(), "dropped must equal exact failed tryPush count");
        long expectedCursor = (long) STRESS_RECORDS * DualSpscRing.RECORD_PREFIX_BYTES + totalBytes.get();
        checkEq(expectedCursor, ring.head(), "monotonic head cursor matches total framed bytes");

        long wraps = expectedCursor / STRESS_RING_CAP;
        System.out.println(
            "[HostCoreRingTest] stress OK: " + STRESS_RECORDS + " records, "
                + totalBytes.get() + " payload B, "
                + wraps + " wraps, "
                + retryCount.get() + " backpressure drops"
        );
    }

    private static void testJniPreloadAddressRefresh() throws Exception {
        // 1. Eager refresh on bind() for pre-load regions (both unaligned and already-aligned raw bases),
        // preserving pre-bind contents across pad shifts and clearing the pending list with no leaks.
        final AtomicBoolean loaded = new AtomicBoolean(false);
        final AtomicInteger resolveCalls = new AtomicInteger(0);
        final JniNativeBackend jni = new JniNativeBackend();
        jni.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override
            public boolean load(String absDllPath) {
                if ("fail.dll".equals(absDllPath)) {
                    return false;
                }
                loaded.set(true);
                return true;
            }

            @Override
            public boolean isLoaded() {
                return loaded.get();
            }
        };
        jni.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override
            public long resolve(ByteBuffer buf) {
                if (!loaded.get()) {
                    return 0L;
                }
                int idx = resolveCalls.incrementAndGet();
                // First region gets an unaligned raw base (+0x10) so shiftPrefixRight runs;
                // second gets an already 128-byte-aligned raw base (pad == 0).
                if (idx == 1) {
                    return 0x1000_0010L;
                }
                return 0x2000_0080L;
            }
        };

        OffHeapRegion queryBuf = jni.allocAligned(4096L, HostAbi.ALIGNMENT);
        OffHeapRegion scratch = jni.allocAligned(256L, 128L);
        checkEq(0L, queryBuf.address(), "pre-load queryBuf address is 0 on Java 21 JNI path");
        checkEq(0L, scratch.address(), "pre-load scratch address is 0 on Java 21 JNI path");
        checkEq(2, jni.pendingAddressCount(), "2 pre-load regions queued before bind");

        // Write sentinel bytes across multiple 4096-byte shift boundaries and tail offsets.
        queryBuf.putLong(0L, 0x0123456789ABCDEFL);
        queryBuf.putLong(4088L, 0xFEDCBA9876543210L);
        for (int i = 8; i < 4088; i += 257) {
            queryBuf.putByte(i, (byte) (i & 0x7F));
        }
        scratch.putLong(16L, 0xCAFEBABE11223344L);

        // Failed bind keeps pending regions intact and addresses at 0.
        check(!jni.bind("fail.dll"), "failed bind returns false");
        checkEq(0L, queryBuf.address(), "queryBuf remains 0 after failed bind");
        checkEq(2, jni.pendingAddressCount(), "pending list retained after failed bind");

        // Successful bind eagerly refreshes all pre-load regions and clears pending list.
        check(jni.bind("ok.dll"), "bind succeeds");
        checkEq(0, jni.pendingAddressCount(), "pending list cleared after successful bind");
        checkEq(0x1000_0080L, queryBuf.address(), "unaligned queryBuf rounded up to 128-byte alignment");
        checkEq(0x2000_0080L, scratch.address(), "aligned scratch address preserved");
        checkEq(0x0123456789ABCDEFL, queryBuf.getLong(0L), "queryBuf head sentinel preserved after shift");
        checkEq(0xFEDCBA9876543210L, queryBuf.getLong(4088L), "queryBuf tail sentinel preserved after shift");
        for (int i = 8; i < 4088; i += 257) {
            checkEq((byte) (i & 0x7F), queryBuf.getByte(i), "queryBuf interior byte preserved at " + i);
        }
        checkEq(0xCAFEBABE11223344L, scratch.getLong(16L), "scratch sentinel preserved");
        jni.shutdown();

        // 2. Lazy refresh inside address() when another caller loads the native library,
        // and multi-chunk shift (> 4096 bytes) preserving payload.
        final AtomicBoolean lazyLoaded = new AtomicBoolean(false);
        JniNativeBackend lazy = new JniNativeBackend();
        lazy.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override public boolean load(String absDllPath) { return false; }
            @Override public boolean isLoaded() { return lazyLoaded.get(); }
        };
        lazy.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override public long resolve(ByteBuffer buf) { return lazyLoaded.get() ? 0x3000_0038L : 0L; }
        };
        OffHeapRegion big = lazy.allocAligned(9000L, 128L);
        checkEq(0L, big.address(), "lazy region starts at 0");
        big.putLong(0L, 0x1111222233334444L);
        big.putLong(4096L, 0x5555666677778888L);
        big.putLong(8992L, 0x9999AAAABBBBCCCCL);
        lazyLoaded.set(true);
        checkEq(0x3000_0080L, big.address(), "lazy address() refreshes once library is loaded");
        checkEq(0x1111222233334444L, big.getLong(0L), "big head preserved");
        checkEq(0x5555666677778888L, big.getLong(4096L), "big mid preserved");
        checkEq(0x9999AAAABBBBCCCCL, big.getLong(8992L), "big tail preserved");
        lazy.shutdown();
        checkEq(0, lazy.pendingAddressCount(), "pending list cleared on shutdown");

        // 3. Concurrent allocAligned paused before publish while bind() completes.
        final AtomicBoolean raceLoaded = new AtomicBoolean(false);
        final JniNativeBackend race = new JniNativeBackend();
        race.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override public boolean load(String absDllPath) { raceLoaded.set(true); return true; }
            @Override public boolean isLoaded() { return raceLoaded.get(); }
        };
        race.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override public long resolve(ByteBuffer buf) { return raceLoaded.get() ? 0x4000_0008L : 0L; }
        };
        final CountDownLatch paused = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicReference<OffHeapRegion> racedRegion = new AtomicReference<OffHeapRegion>();
        final AtomicReference<Throwable> raceErr = new AtomicReference<Throwable>();
        race.beforePublishHookForTest = new Runnable() {
            @Override
            public void run() {
                paused.countDown();
                try {
                    resume.await(5L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    racedRegion.set(race.allocAligned(128L, 64L));
                } catch (Throwable err) {
                    raceErr.set(err);
                }
            }
        }, "jni-bind-alloc-race-test");
        t.start();
        try {
            check(paused.await(5L, TimeUnit.SECONDS), "race allocator paused before publish");
            check(race.bind("race.dll"), "concurrent bind succeeds");
        } finally {
            resume.countDown();
        }
        t.join(5_000L);
        check(raceErr.get() == null, "race allocator threw no error: " + raceErr.get());
        check(racedRegion.get() != null, "race allocator returned region");
        checkEq(0x4000_0040L, racedRegion.get().address(), "concurrent pre-bind allocation refreshed on publish");
        checkEq(0, race.pendingAddressCount(), "pending list empty after concurrent bind/alloc");
        race.shutdown();

        // 4. Real native address resolution gated behind deferred load (exercises getBytes/putBytes/loadLongAcquire
        // safely against genuine native pointers on JRE 8 and JDK 22+).
        ByteBuffer probe = ByteBuffer.allocateDirect(64);
        if (JniNativeBackend.resolveDirectAddress(probe) != 0L) {
            final AtomicBoolean realLoaded = new AtomicBoolean(false);
            JniNativeBackend real = new JniNativeBackend();
            real.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
                @Override public boolean load(String absDllPath) { realLoaded.set(true); return true; }
                @Override public boolean isLoaded() { return realLoaded.get(); }
            };
            real.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
                @Override
                public long resolve(ByteBuffer buf) {
                    return realLoaded.get() ? JniNativeBackend.resolveDirectAddress(buf) : 0L;
                }
            };
            OffHeapRegion r = real.allocAligned(256L, HostAbi.ALIGNMENT);
            checkEq(0L, r.address(), "deferred real region starts at 0");
            byte[] pat = new byte[] { 10, 20, 30, 40, 50, 60, 70, 80 };
            r.putBytes(0L, pat, 0, pat.length);
            r.storeLongRelease(64L, 0x0BADF00D_13572468L);
            check(real.bind("real.dll"), "deferred real bind succeeds");
            long addr = r.address();
            check(addr != 0L, "deferred real region has non-zero native address");
            checkEq(0L, addr & (HostAbi.ALIGNMENT - 1L), "deferred real region matches alignment");
            byte[] got = new byte[pat.length];
            r.getBytes(0L, got, 0, got.length);
            check(Arrays.equals(pat, got), "deferred real region bulk bytes preserved");
            checkEq(0x0BADF00D_13572468L, real.loadLongAcquire(addr + 64L), "raw loadLongAcquire hits refreshed region");
            real.shutdown();
        }
    }

    private interface RegionOp {
        void run(OffHeapRegion region);
    }

    private static final class RelocFixture {
        final JniNativeBackend jni;
        final OffHeapRegion region;
        final ByteBuffer root;
        final int pad;
        final boolean usesRealAddr;

        RelocFixture(JniNativeBackend jni, OffHeapRegion region, ByteBuffer root, int pad, boolean usesRealAddr) {
            this.jni = jni;
            this.region = region;
            this.root = root;
            this.pad = pad;
            this.usesRealAddr = usesRealAddr;
        }
    }

    private static RelocFixture newRelocFixture(final boolean realAddr, final long fixedRawAddr, final long align) {
        final AtomicBoolean loaded = new AtomicBoolean(false);
        final AtomicReference<ByteBuffer> targetRoot = new AtomicReference<ByteBuffer>();
        final JniNativeBackend jni = new JniNativeBackend();
        jni.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override
            public boolean load(String absDllPath) {
                loaded.set(true);
                return true;
            }

            @Override
            public boolean isLoaded() {
                return loaded.get();
            }
        };
        jni.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override
            public long resolve(ByteBuffer buf) {
                targetRoot.set(buf);
                if (!loaded.get()) {
                    return 0L;
                }
                if (realAddr) {
                    return JniNativeBackend.resolveDirectAddress(buf);
                }
                return fixedRawAddr;
            }
        };
        if (!realAddr) {
            OffHeapRegion region = jni.allocAligned(256L, align);
            ByteBuffer root = targetRoot.get();
            check(root != null, "fixture captured backing root buffer");
            long aligned = (fixedRawAddr + (align - 1L)) & ~(align - 1L);
            int pad = (int) (aligned - fixedRawAddr);
            check(pad > 0, "fixture requires positive alignment padding");
            return new RelocFixture(jni, region, root, pad, false);
        }
        long[] aligns = new long[] { 64L, 128L, 256L, 512L, 1024L, 4096L };
        for (int ai = 0; ai < aligns.length; ai++) {
            long a = aligns[ai];
            int tries = (a == 64L) ? 32 : 8;
            for (int t = 0; t < tries; t++) {
                targetRoot.set(null);
                OffHeapRegion region = jni.allocAligned(256L, a);
                ByteBuffer root = targetRoot.get();
                long raw = root != null ? JniNativeBackend.resolveDirectAddress(root) : 0L;
                if (raw != 0L) {
                    long aligned = (raw + (a - 1L)) & ~(a - 1L);
                    int pad = (int) (aligned - raw);
                    if (aligned != 0L && pad > 0) {
                        return new RelocFixture(jni, region, root, pad, true);
                    }
                }
            }
        }
        jni.shutdown();
        return null;
    }

    private static void awaitBlocked(Thread thread, String label) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (thread.getState() != Thread.State.BLOCKED) {
            if (!thread.isAlive()) {
                throw new AssertionError("FAIL: expected thread to block on " + label + " but it exited");
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError(
                    "FAIL: timed out waiting for thread to block on " + label + " (state=" + thread.getState() + ")"
                );
            }
            Thread.sleep(1L);
        }
    }

    private static void runWriteBeforeRelocateCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        final RegionOp writer,
        byte expectedLogical0
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicBoolean bindDone = new AtomicBoolean(false);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforePreloadAccessHookForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        entered.countDown();
                        try {
                            release.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            Thread wt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        writer.run(fx.region);
                    } catch (Throwable t) {
                        err.set(t);
                    }
                }
            }, "jni-reloc-write-a-" + label);
            Thread bt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(fx.jni.bind("reloc.dll"), label + ": bind succeeds");
                        bindDone.set(true);
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "jni-reloc-bind-a-" + label);
            wt.start();
            try {
                check(entered.await(5L, TimeUnit.SECONDS), label + ": writer paused inside lock");
                bt.start();
                awaitBlocked(bt, label + " bind waiting on cursorLock");
                check(!bindDone.get(), label + ": bind cannot finish while preload write holds lock");
            } finally {
                release.countDown();
            }
            wt.join(5_000L);
            bt.join(5_000L);
            check(!wt.isAlive() && !bt.isAlive(), label + ": worker threads finished");
            check(err.get() == null, label + ": no error: " + err.get());
            check(bindDone.get(), label + ": bind completed");
            check(fx.region.address() != 0L, label + ": region address published");
            checkEq(expectedLogical0, fx.region.getByte(0L), label + ": logical offset 0 preserves write after shift");
            checkEq(expectedLogical0, fx.root.get(fx.pad), label + ": shifted raw offset holds write");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runWriteDuringRelocateCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        final RegionOp writer,
        byte expectedLogical0
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch relocEntered = new CountDownLatch(1);
            final CountDownLatch relocRelease = new CountDownLatch(1);
            final AtomicBoolean writeDone = new AtomicBoolean(false);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforeRelocateHookForTest = new Runnable() {
                @Override
                public void run() {
                    relocEntered.countDown();
                    try {
                        relocRelease.await(5L, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            Thread bt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(fx.jni.bind("reloc.dll"), label + ": bind succeeds");
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "jni-reloc-bind-b-" + label);
            Thread wt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        writer.run(fx.region);
                        writeDone.set(true);
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "jni-reloc-write-b-" + label);
            bt.start();
            try {
                check(relocEntered.await(5L, TimeUnit.SECONDS), label + ": bind paused before shift");
                wt.start();
                awaitBlocked(wt, label + " writer waiting on cursorLock");
                check(!writeDone.get(), label + ": writer cannot proceed while shift holds lock");
            } finally {
                relocRelease.countDown();
            }
            bt.join(5_000L);
            wt.join(5_000L);
            check(!wt.isAlive() && !bt.isAlive(), label + ": worker threads finished");
            check(err.get() == null, label + ": no error: " + err.get());
            check(writeDone.get(), label + ": writer completed");
            checkEq(expectedLogical0, fx.region.getByte(0L), label + ": logical offset 0 has post-shift write");
            checkEq(expectedLogical0, fx.root.get(fx.pad), label + ": shifted raw offset has post-shift write");
            checkEq(initial, fx.root.get(0), label + ": stale raw offset 0 was not written");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runOpPausedBeforeLockCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        final RegionOp op,
        byte expectedLogical0
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch beforeLock = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforePreloadLockHookForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        beforeLock.countDown();
                        try {
                            resume.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            Thread wt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        op.run(fx.region);
                    } catch (Throwable t) {
                        err.set(t);
                    }
                }
            }, "jni-reloc-write-c-" + label);
            wt.start();
            try {
                check(beforeLock.await(5L, TimeUnit.SECONDS), label + ": op paused before cursorLock");
                check(fx.jni.bind("reloc.dll"), label + ": bind completed while op waited before lock");
            } finally {
                resume.countDown();
            }
            wt.join(5_000L);
            check(!wt.isAlive(), label + ": worker thread finished");
            check(err.get() == null, label + ": no error: " + err.get());
            checkEq(expectedLogical0, fx.region.getByte(0L), label + ": logical offset 0 reflects refreshed view");
            checkEq(expectedLogical0, fx.root.get(fx.pad), label + ": shifted raw offset reflects refreshed view");
            checkEq(initial, fx.root.get(0), label + ": stale raw offset 0 was not written");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runReadPausedBeforeLockCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        byte updatedAfterBind,
        final RegionOp reader,
        final AtomicInteger observedByte
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch beforeLock = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforePreloadLockHookForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        beforeLock.countDown();
                        try {
                            resume.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            Thread rt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        reader.run(fx.region);
                    } catch (Throwable t) {
                        err.set(t);
                    }
                }
            }, "jni-reloc-read-c-" + label);
            rt.start();
            try {
                check(beforeLock.await(5L, TimeUnit.SECONDS), label + ": reader paused before cursorLock");
                check(fx.jni.bind("reloc.dll"), label + ": bind completed while reader waited");
                for (int i = 0; i < 8; i++) {
                    fx.region.putByte(i, updatedAfterBind);
                }
            } finally {
                resume.countDown();
            }
            rt.join(5_000L);
            check(!rt.isAlive(), label + ": reader thread finished");
            check(err.get() == null, label + ": no error: " + err.get());
            checkEq(updatedAfterBind & 0xFF, observedByte.get(), label + ": reader observed refreshed view");
            checkEq(initial, fx.root.get(0), label + ": raw offset 0 kept pre-shift byte");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runRelocMatrix(String prefix, boolean realAddr, long fixedRawAddr, long align, boolean includeBulkAndCursor)
        throws Exception {
        RegionOp putByteOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putByte(0L, (byte) 0x7A); }
        };
        RegionOp putShortOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putShort(0L, (short) 0x127B); }
        };
        RegionOp putIntOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putInt(0L, 0x1234567C); }
        };
        RegionOp putLongOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putLong(0L, 0x010203040506077DL); }
        };
        RegionOp putFloatOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putFloat(0L, Float.intBitsToFloat(0x3F80007E)); }
        };
        RegionOp putDoubleOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putDouble(0L, Double.longBitsToDouble(0x3FF000000000006FL)); }
        };

        String[] names = new String[] { "putByte", "putShort", "putInt", "putLong", "putFloat", "putDouble" };
        RegionOp[] ops = new RegionOp[] { putByteOp, putShortOp, putIntOp, putLongOp, putFloatOp, putDoubleOp };
        byte[] expected = new byte[] { 0x7A, 0x7B, 0x7C, 0x7D, 0x7E, 0x6F };
        for (int i = 0; i < ops.length; i++) {
            String tag = prefix + "-" + names[i];
            runWriteBeforeRelocateCase(tag, realAddr, fixedRawAddr, align, (byte) 0x11, ops[i], expected[i]);
            runWriteDuringRelocateCase(tag, realAddr, fixedRawAddr, align, (byte) 0x12, ops[i], expected[i]);
            runOpPausedBeforeLockCase(tag, realAddr, fixedRawAddr, align, (byte) 0x13, ops[i], expected[i]);
        }

        final AtomicInteger readByte = new AtomicInteger(-1);
        runReadPausedBeforeLockCase(prefix + "-getByte", realAddr, fixedRawAddr, align, (byte) 0x21, (byte) 0x51,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(r.getByte(0L) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getShort", realAddr, fixedRawAddr, align, (byte) 0x22, (byte) 0x52,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(r.getShort(0L) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getInt", realAddr, fixedRawAddr, align, (byte) 0x23, (byte) 0x53,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(r.getInt(0L) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getLong", realAddr, fixedRawAddr, align, (byte) 0x24, (byte) 0x54,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set((int) (r.getLong(0L) & 0xFFL)); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getFloat", realAddr, fixedRawAddr, align, (byte) 0x25, (byte) 0x55,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(Float.floatToRawIntBits(r.getFloat(0L)) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getDouble", realAddr, fixedRawAddr, align, (byte) 0x26, (byte) 0x56,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set((int) (Double.doubleToRawLongBits(r.getDouble(0L)) & 0xFFL)); } }, readByte);

        if (!includeBulkAndCursor) {
            return;
        }
        RegionOp putBytesOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putBytes(0L, new byte[] { 0x6A }, 0, 1); }
        };
        RegionOp storeRelOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.storeLongRelease(0L, 0x0A0B0C0D0E0F106BL); }
        };
        RegionOp fillZeroOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.fillZero(0L, 8L); }
        };
        runWriteBeforeRelocateCase(prefix + "-putBytes", realAddr, fixedRawAddr, align, (byte) 0x31, putBytesOp, (byte) 0x6A);
        runWriteDuringRelocateCase(prefix + "-putBytes", realAddr, fixedRawAddr, align, (byte) 0x32, putBytesOp, (byte) 0x6A);
        runOpPausedBeforeLockCase(prefix + "-putBytes", realAddr, fixedRawAddr, align, (byte) 0x33, putBytesOp, (byte) 0x6A);

        runWriteBeforeRelocateCase(prefix + "-storeLongRelease", realAddr, fixedRawAddr, align, (byte) 0x34, storeRelOp, (byte) 0x6B);
        runWriteDuringRelocateCase(prefix + "-storeLongRelease", realAddr, fixedRawAddr, align, (byte) 0x35, storeRelOp, (byte) 0x6B);
        runOpPausedBeforeLockCase(prefix + "-storeLongRelease", realAddr, fixedRawAddr, align, (byte) 0x36, storeRelOp, (byte) 0x6B);

        runWriteBeforeRelocateCase(prefix + "-fillZero", realAddr, fixedRawAddr, align, (byte) 0x37, fillZeroOp, (byte) 0x00);
        runWriteDuringRelocateCase(prefix + "-fillZero", realAddr, fixedRawAddr, align, (byte) 0x38, fillZeroOp, (byte) 0x00);
        runOpPausedBeforeLockCase(prefix + "-fillZero", realAddr, fixedRawAddr, align, (byte) 0x39, fillZeroOp, (byte) 0x00);

        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getBytes", realAddr, fixedRawAddr, align, (byte) 0x41, (byte) 0x61,
            new RegionOp() {
                @Override
                public void run(OffHeapRegion r) {
                    byte[] tmp = new byte[1];
                    r.getBytes(0L, tmp, 0, 1);
                    readByte.set(tmp[0] & 0xFF);
                }
            }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-loadLongAcquire", realAddr, fixedRawAddr, align, (byte) 0x42, (byte) 0x62,
            new RegionOp() {
                @Override
                public void run(OffHeapRegion r) {
                    readByte.set((int) (r.loadLongAcquire(0L) & 0xFFL));
                }
            }, readByte);

        // Verify the lock-free fast path never enters the preload hooks once alignedAddr is published.
        RelocFixture fast = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fast != null, prefix + "-fast: allocated fixture");
        try {
            check(fast.jni.bind("fast.dll"), prefix + "-fast: bind succeeds");
            Runnable forbid = new Runnable() {
                @Override
                public void run() {
                    throw new AssertionError("FAIL: post-bind access unexpectedly hit preload slow path");
                }
            };
            fast.jni.beforePreloadLockHookForTest = forbid;
            fast.jni.beforePreloadAccessHookForTest = forbid;
            fast.region.putByte(0L, (byte) 1);
            checkEq((byte) 1, fast.region.getByte(0L), prefix + "-fast getByte");
            fast.region.putShort(2L, (short) 2);
            checkEq((short) 2, fast.region.getShort(2L), prefix + "-fast getShort");
            fast.region.putInt(4L, 3);
            checkEq(3, fast.region.getInt(4L), prefix + "-fast getInt");
            fast.region.putLong(8L, 4L);
            checkEq(4L, fast.region.getLong(8L), prefix + "-fast getLong");
            fast.region.putFloat(16L, 5.0f);
            checkEq(5.0f, fast.region.getFloat(16L), prefix + "-fast getFloat");
            fast.region.putDouble(24L, 6.0d);
            checkEq(6.0d, fast.region.getDouble(24L), prefix + "-fast getDouble");
            byte[] src = new byte[] { 7, 8, 9 };
            byte[] dst = new byte[3];
            fast.region.putBytes(32L, src, 0, 3);
            fast.region.getBytes(32L, dst, 0, 3);
            check(Arrays.equals(src, dst), prefix + "-fast bulk bytes");
            fast.region.storeLongRelease(40L, 0x1122334455667788L);
            checkEq(0x1122334455667788L, fast.region.loadLongAcquire(40L), prefix + "-fast cursor");
            fast.region.fillZero(48L, 16L);
            checkEq(0L, fast.region.getLong(48L), prefix + "-fast fillZero");
        } finally {
            fast.jni.shutdown();
        }
    }

    private static void testJniPreloadRelocationConcurrency() throws Exception {
        // Exact 0x10000010 raw address with alignment 64 (pad 48). Avoid synthetic addresses on
        // bulk/cursor Unsafe paths (JRE 8), where Unsafe dereferences alignedAddr directly.
        runRelocMatrix("fixed-pad48", false, 0x1000_0010L, 64L, !JniNativeBackend.isUnsafeAvailable());

        // Real native address with guaranteed positive padding exercises bulk and cursor paths on
        // both JRE 8 (Unsafe) and JDK 22+ (VarHandle / ByteBuffer bulk handles).
        ByteBuffer probe = ByteBuffer.allocateDirect(64);
        if (JniNativeBackend.resolveDirectAddress(probe) != 0L) {
            runRelocMatrix("real-pad", true, 0L, 64L, true);
        }
    }

    private static void testJniAllocationTrackingClearedOnShutdown() {
        JniNativeBackend jni = new JniNativeBackend();
        checkEq(0, jni.trackedAllocationCount(), "initial tracked count");
        OffHeapRegion a = jni.allocAligned(256L, 64L);
        OffHeapRegion b = jni.allocAligned(512L, 128L);
        check(a != null && b != null, "allocations non-null");
        checkEq(2, jni.trackedAllocationCount(), "tracked count after 2 allocs");
        jni.shutdown();
        checkEq(0, jni.trackedAllocationCount(), "tracked count cleared on shutdown");
    }

    private static void testJniAllocationPausedDuringShutdown() throws Exception {
        final JniNativeBackend jni = new JniNativeBackend();
        OffHeapRegion pre = jni.allocAligned(128L, 64L);
        check(pre != null, "pre-shutdown allocation succeeded");
        checkEq(1, jni.trackedAllocationCount(), "pre-shutdown tracked count == 1");

        final CountDownLatch paused = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicReference<Throwable> thrown = new AtomicReference<Throwable>();
        jni.beforePublishHookForTest = new Runnable() {
            @Override
            public void run() {
                paused.countDown();
                try {
                    resume.await(5L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };

        Thread allocThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    jni.allocAligned(256L, 64L);
                } catch (Throwable t) {
                    thrown.set(t);
                }
            }
        }, "jni-alloc-race-test");
        allocThread.start();
        try {
            check(paused.await(5L, TimeUnit.SECONDS), "allocator paused before publish");
            jni.shutdown();
            checkEq(0, jni.trackedAllocationCount(), "shutdown cleared existing allocations");
        } finally {
            resume.countDown();
        }
        allocThread.join(5_000L);
        check(!allocThread.isAlive(), "allocator thread exited");
        check(thrown.get() instanceof IllegalStateException, "paused allocation rejected after shutdown");
        checkEq(0, jni.trackedAllocationCount(), "paused allocation never appended after shutdown");

        jni.beforePublishHookForTest = null;
        boolean postRejected = false;
        try {
            jni.allocAligned(64L, 64L);
        } catch (IllegalStateException expected) {
            postRejected = true;
        }
        check(postRejected, "post-shutdown allocation rejected");
        checkEq(0, jni.trackedAllocationCount(), "post-shutdown tracked count stays 0");
        check(!jni.bind("nonexistent-marrow-lib.dll"), "bind after shutdown returns false");
    }

    private static void testMarrowBridgeSmoke() {
        MarrowBridge.resetErrorsForTest();
        check(MarrowBridge.isInteractCancelled(MarrowBridge.OUT_CANCEL_EVENT), "OUT_CANCEL_EVENT");
        check(MarrowBridge.isInteractCancelled(MarrowBridge.OUT_CANCEL_INTERACT), "OUT_CANCEL_INTERACT");
        check(!MarrowBridge.isInteractCancelled(0), "not cancelled");

        final AtomicReference<String> seenHook = new AtomicReference<String>();
        MarrowBridge.errorSink = new MarrowBridge.ErrorSink() {
            @Override
            public void onHookError(String hook, Throwable error) {
                seenHook.set(hook);
            }
        };
        MarrowBridge.activeHooksMask = 1L << 16;
        MarrowBridge.hooks17 = new MarrowBridge.Hooks17() {
            @Override public void onReloadResources(Object rm, Object pl) {}
            @Override public void onRegisterBlocks(ClassLoader cl) {}
            @Override public void onRegisterItems(ClassLoader cl) {}
            @Override public void onWorldPre(Object er, float pt) {
                throw new RuntimeException("expected-test-boom");
            }
            @Override public void onFogColor(Object er, int rgba) {}
            @Override public void onBeforeDisplayCreate() {}
            @Override public void onChunkLoad(Object chunk) {}
            @Override public void onChunkUnload(Object chunk) {}
        };
        MarrowBridge.onWorldPre(null, 0.5f);
        checkEq(1L, MarrowBridge.errorCount(), "bridge errorCount incremented");
        checkEq("onWorldPre", seenHook.get(), "bridge errorSink notified");
        MarrowBridge.hooks17 = null;
        MarrowBridge.errorSink = null;
        MarrowBridge.activeHooksMask = 0L;
        MarrowBridge.resetErrorsForTest();
    }

    private static int recordLengthFor(int seq) {
        int m = seq & 31;
        if (m == 0) {
            return 0;
        }
        if (m == 1) {
            return 1;
        }
        if (m == 2) {
            return STRESS_MAX_PAYLOAD;
        }
        long x = mix64(seq + 0x9E3779B97F4A7C15L);
        return (int) (Long.remainderUnsigned(x, STRESS_MAX_PAYLOAD + 1L));
    }

    private static byte[] makePattern(int seq, int len) {
        byte[] out = new byte[len];
        fillPattern(seq, len, out);
        return out;
    }

    private static void fillPattern(int seq, int len, byte[] dst) {
        long s = mix64(((long) seq << 32) ^ (len & 0xFFFFFFFFL) ^ 0xA0761D6478BD642FL);
        int i = 0;
        while (i + 8 <= len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            dst[i] = (byte) s;
            dst[i + 1] = (byte) (s >>> 8);
            dst[i + 2] = (byte) (s >>> 16);
            dst[i + 3] = (byte) (s >>> 24);
            dst[i + 4] = (byte) (s >>> 32);
            dst[i + 5] = (byte) (s >>> 40);
            dst[i + 6] = (byte) (s >>> 48);
            dst[i + 7] = (byte) (s >>> 56);
            i += 8;
        }
        if (i < len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            for (int k = 0; i < len; i++, k += 8) {
                dst[i] = (byte) (s >>> k);
            }
        }
    }

    private static void verifyPattern(int seq, int len, byte[] buf, int gotLen) {
        if (buf == null) {
            throw new AssertionError("null buffer at seq=" + seq);
        }
        checkEq(len, gotLen, "pattern len seq=" + seq);
        long s = mix64(((long) seq << 32) ^ (len & 0xFFFFFFFFL) ^ 0xA0761D6478BD642FL);
        int i = 0;
        while (i + 8 <= len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            for (int k = 0; k < 8; k++) {
                byte exp = (byte) (s >>> (k * 8));
                if (buf[i + k] != exp) {
                    throw new AssertionError(
                        "Torn/corrupt byte at seq=" + seq + " len=" + len + " off=" + (i + k)
                            + " exp=" + (exp & 0xFF) + " got=" + (buf[i + k] & 0xFF)
                    );
                }
            }
            i += 8;
        }
        if (i < len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            for (int k = 0; i < len; i++, k += 8) {
                byte exp = (byte) (s >>> k);
                if (buf[i] != exp) {
                    throw new AssertionError(
                        "Torn/corrupt tail byte at seq=" + seq + " len=" + len + " off=" + i
                            + " exp=" + (exp & 0xFF) + " got=" + (buf[i] & 0xFF)
                    );
                }
            }
        }
    }

    private static long mix64(long z) {
        z ^= (z >>> 30);
        z *= 0xBF58476D1CE4E5B9L;
        z ^= (z >>> 27);
        z *= 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long exp, long got, String msg) {
        if (exp != got) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + exp + " got=" + got + ")");
        }
    }

    private static void testRegionBoundsAndJniHardening(int feature, NativeBackend backend) {
        // 1. OffHeapRegion int/long off+len wraparound checks.
        final OffHeapRegion r = backend.allocAligned(64L, HostAbi.ALIGNMENT);
        final byte[] buf = new byte[16];
        checkOob("getBytes off+len int wrap", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, Integer.MAX_VALUE, 1); }
        });
        checkOob("putBytes negative len", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, 0, -1); }
        });
        checkOob("getBytes region long wrap", new Runnable() {
            @Override public void run() { r.getBytes(Long.MAX_VALUE, buf, 0, 1); }
        });
        checkOob("fillZero region long wrap", new Runnable() {
            @Override public void run() { r.fillZero(Long.MAX_VALUE, 1L); }
        });

        // 2. JniNativeBackend Java 25 zero-Unsafe path + non-8-byte-aligned fallback + idempotent shutdown.
        JniNativeBackend jni = new JniNativeBackend();
        if (feature >= 9) {
            check(!JniNativeBackend.isUnsafeAvailable(), "Java 9+ skips sun.misc.Unsafe in JniNativeBackend");
        }
        OffHeapRegion aligned128 = jni.allocAligned(128L, 128L);
        if (feature >= NativeBackend.FFM_MIN_JAVA_FEATURE) {
            check(aligned128.address() != 0L, "Java 22+ JNI resolves direct buffer address via MemorySegment");
            checkEq(0L, aligned128.address() & 127L, "Java 22+ JNI 128-byte alignment");
            jni.storeLongRelease(aligned128.address() + 16L, 0xCAFEBABE12345678L);
            checkEq(0xCAFEBABE12345678L, jni.loadLongAcquire(aligned128.address() + 16L), "JNI tracked raw addr");
        }
        OffHeapRegion aligned4 = jni.allocAligned(32L, 4L);
        aligned4.storeLongRelease(0L, 0x0F1E2D3C4B5A6978L);
        checkEq(0x0F1E2D3C4B5A6978L, aligned4.loadLongAcquire(0L), "JNI 4-byte-aligned acquire/release");
        jni.shutdown();
        jni.shutdown();
        checkEq(0, jni.trackedAllocationCount(), "JNI shutdown idempotent");
    }

    private static void testFfmBackendHardening(int feature, final NativeBackend backend) throws Exception {
        // 1. Exhaustive bulk getBytes/putBytes/fillZero wraparound and alignment checks on active backend.
        final OffHeapRegion r = backend.allocAligned(64L, HostAbi.ALIGNMENT);
        final byte[] buf = new byte[16];
        checkOob("putBytes off+len int wrap", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, Integer.MAX_VALUE, 1); }
        });
        checkOob("putBytes max+max int wrap", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, Integer.MAX_VALUE, Integer.MAX_VALUE); }
        });
        checkOob("getBytes 1+max int wrap", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, 1, Integer.MAX_VALUE); }
        });
        checkOob("getBytes negative off", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, -1, 1); }
        });
        checkOob("getBytes negative len", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, 0, -1); }
        });
        checkOob("putBytes min int len", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, 0, Integer.MIN_VALUE); }
        });
        checkOob("getBytes null dst", new Runnable() {
            @Override public void run() { r.getBytes(0L, null, 0, 0); }
        });
        checkOob("putBytes null src", new Runnable() {
            @Override public void run() { r.putBytes(0L, null, 0, 0); }
        });
        checkOob("putBytes region long wrap", new Runnable() {
            @Override public void run() { r.putBytes(Long.MAX_VALUE, buf, 0, 1); }
        });
        checkOob("putBytes region negative off", new Runnable() {
            @Override public void run() { r.putBytes(-1L, buf, 0, 1); }
        });
        checkOob("getBytes region end+1", new Runnable() {
            @Override public void run() { r.getBytes(64L, buf, 0, 1); }
        });
        checkOob("fillZero negative len", new Runnable() {
            @Override public void run() { r.fillZero(0L, -1L); }
        });
        checkOob("fillZero 1+Long.MAX_VALUE wrap", new Runnable() {
            @Override public void run() { r.fillZero(1L, Long.MAX_VALUE); }
        });
        checkOob("loadLongAcquire region -8", new Runnable() {
            @Override public void run() { r.loadLongAcquire(-8L); }
        });
        checkOob("loadLongAcquire region end", new Runnable() {
            @Override public void run() { r.loadLongAcquire(64L); }
        });
        checkOob("storeLongRelease region partial tail", new Runnable() {
            @Override public void run() { r.storeLongRelease(60L, 1L); }
        });
        checkOob("storeLongRelease region long wrap", new Runnable() {
            @Override public void run() { r.storeLongRelease(Long.MAX_VALUE - 7L, 1L); }
        });
        // Zero-length copies at exact boundary must succeed without throwing.
        r.putBytes(64L, buf, buf.length, 0);
        r.getBytes(64L, buf, buf.length, 0);
        r.putLong(0L, 0x123456789ABCDEF0L);
        r.fillZero(64L, 0L);
        checkEq(0x123456789ABCDEF0L, r.getLong(0L), "fillZero(64, 0) leaves data untouched");
        r.fillZero(0L, 64L);
        checkEq(0L, r.getLong(0L), "fillZero(0, 64) clears whole region");

        checkIae("allocAligned bytes=0", new Runnable() {
            @Override public void run() { backend.allocAligned(0L, 8L); }
        });
        checkIae("allocAligned align=0", new Runnable() {
            @Override public void run() { backend.allocAligned(8L, 0L); }
        });
        checkIae("allocAligned non-pow2 align", new Runnable() {
            @Override public void run() { backend.allocAligned(8L, 24L); }
        });

        if (feature < NativeBackend.FFM_MIN_JAVA_FEATURE || !"ffm-25".equals(backend.backendName())) {
            return;
        }

        // 2. Raw-address cursor guard checks + stderr WARNING-free FFM verification on JDK 25.
        final PrintStream origErr = System.err;
        final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(errBuf, true, "UTF-8"));

            checkIae("region loadLongAcquire misaligned", new Runnable() {
                @Override public void run() { r.loadLongAcquire(4L); }
            });
            checkIae("region storeLongRelease misaligned", new Runnable() {
                @Override public void run() { r.storeLongRelease(4L, 1L); }
            });
            checkIae("raw loadLongAcquire 0", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(0L); }
            });
            checkIae("raw loadLongAcquire -8", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(-8L); }
            });
            checkIae("raw loadLongAcquire MIN_VALUE", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(Long.MIN_VALUE); }
            });
            checkIae("raw loadLongAcquire MAX_VALUE", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(Long.MAX_VALUE); }
            });
            checkIae("raw storeLongRelease MAX_VALUE-7 wrap", new Runnable() {
                @Override public void run() { backend.storeLongRelease(Long.MAX_VALUE - 7L, 1L); }
            });
            checkIae("raw loadLongAcquire +1", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(r.address() + 1L); }
            });
            checkIae("raw storeLongRelease +4", new Runnable() {
                @Override public void run() { backend.storeLongRelease(r.address() + 4L, 1L); }
            });
            backend.storeLongRelease(r.address() + 24L, 0x01020304FEDCBA98L);
            checkEq(0x01020304FEDCBA98L, backend.loadLongAcquire(r.address() + 24L), "FFM ALL_MEMORY round-trip");
            checkEq(0x01020304FEDCBA98L, r.loadLongAcquire(24L), "FFM region sees raw ALL_MEMORY store");

            // 3. FfmNativeBackend scratch vs >8 KiB spill, shader.msfu_hex 1,984 B, UTF-8, reentrancy,
            //    exact invokeExact handles, VirtualMachineError rethrow, and idempotent shutdown().
            final Class<?> ffmCls = backend.getClass();
            final Method copyNative = ffmCls.getDeclaredMethod("copyNativeForTest", long.class, int.class);
            final Method forTest = ffmCls.getDeclaredMethod(
                "forTest",
                MethodHandle.class, MethodHandle.class, MethodHandle.class,
                MethodHandle.class, MethodHandle.class, MethodHandle.class,
                MethodHandle.class, MethodHandle.class, MethodHandle.class
            );
            final int scratchBytes = ffmCls.getDeclaredField("SCRATCH_BYTES").getInt(null);
            checkEq(8192, scratchBytes, "FFM SCRATCH_BYTES is 8 KiB");

            final AtomicInteger cfgCalls = new AtomicInteger();
            final AtomicInteger mmapCalls = new AtomicInteger();
            final AtomicInteger shutdownCalls = new AtomicInteger();
            final AtomicLong lastFlags = new AtomicLong();
            final AtomicLong lastP1 = new AtomicLong();
            final AtomicLong lastP2 = new AtomicLong();
            final AtomicLong lastLen1 = new AtomicLong();
            final AtomicLong lastLen2 = new AtomicLong();
            final AtomicReference<byte[]> lastB1 = new AtomicReference<byte[]>();
            final AtomicReference<byte[]> lastB2 = new AtomicReference<byte[]>();
            final AtomicBoolean throwOomNext = new AtomicBoolean();
            final AtomicReference<Runnable> reentrantHook = new AtomicReference<Runnable>();

            MethodHandles.Lookup lk = MethodHandles.lookup();
            FfmTestRecorder rec = new FfmTestRecorder(
                copyNative, cfgCalls, mmapCalls, shutdownCalls,
                lastFlags, lastP1, lastP2, lastLen1, lastLen2, lastB1, lastB2,
                throwOomNext, reentrantHook
            );
            MethodHandle mhAbi = lk.findStatic(
                FfmTestRecorder.class, "abi", MethodType.methodType(int.class)
            );
            MethodHandle mhShutdown = lk.findVirtual(
                FfmTestRecorder.class, "shutdown", MethodType.methodType(void.class)
            ).bindTo(rec);
            MethodHandle mhDispatch = lk.findVirtual(
                FfmTestRecorder.class, "dispatch", MethodType.methodType(int.class, long.class, long.class)
            ).bindTo(rec);
            MethodHandle mhPoll = lk.findStatic(
                FfmTestRecorder.class, "poll", MethodType.methodType(int.class, long.class)
            );
            MethodHandle mhMmap = lk.findVirtual(
                FfmTestRecorder.class, "mmap", MethodType.methodType(long.class, long.class, long.class, long.class)
            ).bindTo(rec);
            MethodHandle mhQuery = lk.findStatic(
                FfmTestRecorder.class, "query",
                MethodType.methodType(long.class, long.class, long.class, long.class, long.class)
            );
            MethodHandle mhSetCfg = lk.findVirtual(
                FfmTestRecorder.class, "setCfg",
                MethodType.methodType(int.class, long.class, long.class, long.class, long.class, long.class)
            ).bindTo(rec);
            MethodHandle mhLastTrap = lk.findStatic(
                FfmTestRecorder.class, "lastTrap", MethodType.methodType(int.class)
            );

            final NativeBackend ffm = (NativeBackend) forTest.invoke(
                null, mhAbi, mhShutdown, mhDispatch, mhPoll, mhMmap, mhSetCfg, mhQuery, mhSetCfg, mhLastTrap
            );
            check(ffm.isBound(), "FFM test backend bound");
            checkEq(HostAbi.ABI_VERSION, ffm.abiVersion(), "FFM abiVersion");
            checkEq(7, ffm.dispatch(0x1000L, 0x20L), "FFM dispatch");
            checkEq(3, ffm.pollControl(0x1000L), "FFM pollControl");
            checkEq(42L, ffm.query(1L, 2L, 0L, 0L), "FFM query");
            checkEq(0, ffm.lastTrap(), "FFM lastTrap");

            // Invalid empty/null keys rejected without invoking native handle.
            checkEq(-1, ffm.setConfig(0L, null, "x"), "FFM setConfig null key");
            checkEq(-1, ffm.setConfig(0L, "", "x"), "FFM setConfig empty key");
            checkEq(0, cfgCalls.get(), "FFM invalid keys did not invoke downcall");

            // Small ASCII config -> thread-local scratch.
            checkEq(0, ffm.setConfig(0x5L, "hud.hidden", "1"), "FFM setConfig small");
            long scratchBase = lastP1.get();
            check(scratchBase != 0L, "FFM scratch address non-zero");
            checkEq(0x5L, lastFlags.get(), "FFM setConfig flags forwarded");
            checkEq(scratchBase + 10L, lastP2.get(), "FFM small val packed right after key");
            check(Arrays.equals("hud.hidden".getBytes(StandardCharsets.UTF_8), lastB1.get()), "FFM small key bytes");
            check(Arrays.equals("1".getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM small val bytes");

            // Empty and null values -> valPtr == 0, valLen == 0.
            checkEq(0, ffm.setConfig(0L, "hud.hidden", null), "FFM setConfig null val");
            checkEq(scratchBase, lastP1.get(), "FFM null val reuses scratch");
            checkEq(0L, lastP2.get(), "FFM null val passes 0 ptr");
            checkEq(0L, lastLen2.get(), "FFM null val passes 0 len");
            checkEq(0, ffm.setConfig(0L, "hud.hidden", ""), "FFM setConfig empty val");
            checkEq(0L, lastP2.get(), "FFM empty val passes 0 ptr");

            // shader.msfu_hex 1,984 B hot path -> reuses scratch, zero error.
            String msfuHex = repeatHex(1984);
            checkEq(0, ffm.setConfig(0L, NativeShaderBridge.CFG_SHADER_MSFU_HEX, msfuHex), "FFM shader.msfu_hex 1984 B");
            checkEq(scratchBase, lastP1.get(), "FFM shader.msfu_hex reuses scratch");
            checkEq(15L, lastLen1.get(), "FFM shader.msfu_hex key len");
            checkEq(1984L, lastLen2.get(), "FFM shader.msfu_hex val len");
            check(Arrays.equals(msfuHex.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM shader.msfu_hex bytes");

            // Exact 8,192 B boundary stays in scratch.
            String exactVal = repeatChar('a', scratchBytes - 1);
            checkEq(0, ffm.setConfig(0L, "k", exactVal), "FFM exact 8 KiB setConfig");
            checkEq(scratchBase, lastP1.get(), "FFM exact 8 KiB stays in scratch");
            check(Arrays.equals(exactVal.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM exact 8 KiB bytes");

            // 8,193 B and 16 KiB spill to Arena.ofConfined() (distinct native address).
            String spill1 = repeatChar('b', scratchBytes);
            checkEq(0, ffm.setConfig(0L, "k", spill1), "FFM 8193 B spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM 8193 B spilled off scratch");
            check(Arrays.equals(spill1.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM 8193 B bytes");

            String spill16k = repeatChar('c', 16384);
            checkEq(0, ffm.setConfig(1L, "k", spill16k), "FFM 16 KiB spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM 16 KiB spilled off scratch");
            checkEq(16384L, lastLen2.get(), "FFM 16 KiB len");
            check(Arrays.equals(spill16k.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM 16 KiB bytes");

            // Non-ASCII UTF-8 small stays in scratch; 5,000 'e-acute' (10,000 UTF-8 B) spills; lone surrogate matches UTF-8.
            String utf8Small = "h\u00E9llo\uD83C\uDF0D";
            checkEq(0, ffm.setConfig(0L, "k", utf8Small), "FFM UTF-8 small");
            checkEq(scratchBase, lastP1.get(), "FFM UTF-8 small stays in scratch");
            check(Arrays.equals(utf8Small.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM UTF-8 small bytes");

            String utf8Spill = repeatChar('\u00E9', 5000);
            checkEq(0, ffm.setConfig(0L, "k", utf8Spill), "FFM UTF-8 spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM UTF-8 10000 B spilled");
            check(Arrays.equals(utf8Spill.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM UTF-8 spill bytes");

            String loneSurrogate = "a\uD800b";
            checkEq(0, ffm.setConfig(0L, "k", loneSurrogate), "FFM lone surrogate");
            check(Arrays.equals(loneSurrogate.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM lone surrogate UTF-8");

            // Reentrant setConfig inside active callback spills inner call without corrupting outer scratch.
            final AtomicLong innerP1 = new AtomicLong();
            final AtomicReference<byte[]> outerAfterInner = new AtomicReference<byte[]>();
            final long expectedOuterP1 = scratchBase;
            reentrantHook.set(new Runnable() {
                @Override
                public void run() {
                    checkEq(0, ffm.setConfig(0L, "inner", "2"), "FFM reentrant inner setConfig");
                    innerP1.set(lastP1.get());
                    try {
                        outerAfterInner.set((byte[]) copyNative.invoke(null, expectedOuterP1, 10));
                    } catch (Throwable t) {
                        throw new AssertionError("copyNative failed", t);
                    }
                }
            });
            checkEq(0, ffm.setConfig(0L, "outer", "12345"), "FFM reentrant outer setConfig");
            check(innerP1.get() != 0L && innerP1.get() != expectedOuterP1, "FFM reentrant inner spilled off scratch");
            check(Arrays.equals("outer12345".getBytes(StandardCharsets.UTF_8), outerAfterInner.get()),
                "FFM reentrant inner preserved outer scratch");

            // Subsequent small call reuses the original scratch base address again.
            checkEq(0, ffm.setConfig(0L, "after", "ok"), "FFM post-reentrant setConfig");
            checkEq(scratchBase, lastP1.get(), "FFM scratch released and reused");

            // mmapClot and reloadMod scratch vs spill.
            checkEq(100L, ffm.mmapClot(2L, "pack.clot"), "FFM mmapClot small");
            checkEq(scratchBase, lastP1.get(), "FFM mmapClot small uses scratch");
            String bigPath = repeatChar('p', scratchBytes + 128);
            checkEq(100L, ffm.mmapClot(2L, bigPath), "FFM mmapClot spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM mmapClot spilled");
            check(Arrays.equals(bigPath.getBytes(StandardCharsets.UTF_8), lastB1.get()), "FFM mmapClot spill bytes");
            checkEq(2, mmapCalls.get(), "FFM mmapClot call count");
            checkEq(0, ffm.reloadMod(1L, "mod.dll", "shadow"), "FFM reloadMod small");
            checkEq(scratchBase, lastP1.get(), "FFM reloadMod small uses scratch");

            // VirtualMachineError must be rethrown rather than swallowed.
            throwOomNext.set(true);
            boolean sawVme = false;
            try {
                ffm.dispatch(0L, 0L);
            } catch (OutOfMemoryError expected) {
                sawVme = true;
            }
            check(sawVme, "FFM dispatch rethrows VirtualMachineError");

            // Concurrent and repeated shutdown() must invoke native shutdown exactly once.
            final int threads = 4;
            final CountDownLatch ready = new CountDownLatch(threads);
            final CountDownLatch go = new CountDownLatch(1);
            final AtomicReference<Throwable> sdFail = new AtomicReference<Throwable>();
            Thread[] workers = new Thread[threads];
            for (int i = 0; i < threads; i++) {
                workers[i] = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        ready.countDown();
                        try {
                            go.await(5L, TimeUnit.SECONDS);
                            ffm.shutdown();
                        } catch (Throwable t) {
                            sdFail.compareAndSet(null, t);
                        }
                    }
                }, "marrow-ffm-shutdown-" + i);
                workers[i].start();
            }
            check(ready.await(5L, TimeUnit.SECONDS), "shutdown workers ready");
            go.countDown();
            for (int i = 0; i < threads; i++) {
                workers[i].join(5000L);
                check(!workers[i].isAlive(), "shutdown worker finished");
            }
            if (sdFail.get() != null) {
                throw new AssertionError("concurrent FFM shutdown failed", sdFail.get());
            }
            ffm.shutdown();
            checkEq(1, shutdownCalls.get(), "FFM shutdown invoked exactly once across concurrent/repeat calls");
            check(!ffm.isBound(), "FFM unbound after shutdown");
            checkEq(-1, ffm.abiVersion(), "FFM abiVersion after shutdown");
            checkEq(0, ffm.dispatch(0L, 1L), "FFM dispatch after shutdown");
            checkEq(-1, ffm.setConfig(0L, "hud.hidden", "1"), "FFM setConfig after shutdown");
            checkEq(-1L, ffm.mmapClot(0L, "pack.clot"), "FFM mmapClot after shutdown");
        } finally {
            System.err.flush();
            System.setErr(origErr);
            String captured = errBuf.toString("UTF-8");
            if (!captured.isEmpty()) {
                origErr.print(captured);
            }
            check(!captured.contains("WARNING:"), "FFM backend must emit 0 WARNING: lines on JDK 25");
        }
    }

    private static final class FfmTestRecorder {
        private final Method copyNative;
        private final AtomicInteger cfgCalls;
        private final AtomicInteger mmapCalls;
        private final AtomicInteger shutdownCalls;
        private final AtomicLong lastFlags;
        private final AtomicLong lastP1;
        private final AtomicLong lastP2;
        private final AtomicLong lastLen1;
        private final AtomicLong lastLen2;
        private final AtomicReference<byte[]> lastB1;
        private final AtomicReference<byte[]> lastB2;
        private final AtomicBoolean throwOomNext;
        private final AtomicReference<Runnable> reentrantHook;

        FfmTestRecorder(
            Method copyNative,
            AtomicInteger cfgCalls,
            AtomicInteger mmapCalls,
            AtomicInteger shutdownCalls,
            AtomicLong lastFlags,
            AtomicLong lastP1,
            AtomicLong lastP2,
            AtomicLong lastLen1,
            AtomicLong lastLen2,
            AtomicReference<byte[]> lastB1,
            AtomicReference<byte[]> lastB2,
            AtomicBoolean throwOomNext,
            AtomicReference<Runnable> reentrantHook
        ) {
            this.copyNative = copyNative;
            this.cfgCalls = cfgCalls;
            this.mmapCalls = mmapCalls;
            this.shutdownCalls = shutdownCalls;
            this.lastFlags = lastFlags;
            this.lastP1 = lastP1;
            this.lastP2 = lastP2;
            this.lastLen1 = lastLen1;
            this.lastLen2 = lastLen2;
            this.lastB1 = lastB1;
            this.lastB2 = lastB2;
            this.throwOomNext = throwOomNext;
            this.reentrantHook = reentrantHook;
        }

        static int abi() {
            return HostAbi.ABI_VERSION;
        }

        static int poll(long frameAddr) {
            return frameAddr != 0L ? 3 : -1;
        }

        static long query(long kind, long arg, long outAddr, long outCap) {
            return (kind == 1L && arg == 2L && outAddr == 0L && outCap == 0L) ? 42L : -1L;
        }

        static int lastTrap() {
            return 0;
        }

        int dispatch(long frameAddr, long hookBit) {
            if (throwOomNext.compareAndSet(true, false)) {
                throw new OutOfMemoryError("synthetic-vme-test");
            }
            return (frameAddr == 0x1000L && hookBit == 0x20L) ? 7 : 0;
        }

        void shutdown() {
            shutdownCalls.incrementAndGet();
        }

        long mmap(long slot, long ptr, long len) throws Exception {
            mmapCalls.incrementAndGet();
            lastP1.set(ptr);
            lastLen1.set(len);
            lastB1.set((byte[]) copyNative.invoke(null, ptr, (int) len));
            return slot == 2L ? 100L : -1L;
        }

        int setCfg(long flags, long p1, long len1, long p2, long len2) throws Exception {
            cfgCalls.incrementAndGet();
            byte[] b1 = (byte[]) copyNative.invoke(null, p1, (int) len1);
            byte[] b2 = (byte[]) copyNative.invoke(null, p2, (int) len2);
            Runnable hook = reentrantHook.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
            lastFlags.set(flags);
            lastP1.set(p1);
            lastP2.set(p2);
            lastLen1.set(len1);
            lastLen2.set(len2);
            lastB1.set(b1);
            lastB2.set(b2);
            return 0;
        }
    }

    private static void testPlayerInvSyncInterruptedScanPreservesDelta() {
        PlayerInvSync sync = new PlayerInvSync();
        long pid = 4242L;
        check(sync.registerPlayer(pid), "register player for PlayerInvSync scan test");

        final long stone = 0x1122334455667788L;
        final long shield = 0x8877665544332211L;
        check(sync.syncSlot(pid, 0, stone, 10, 64, 0), "seed slot 0");
        sync.clearInvDirty(pid);
        int genBefore = sync.getInvGen(pid);
        check(genBefore != 0, "initial invGen is non-zero");

        final boolean[] failAtCursor = { true };
        final PlayerInvSync.MutableSlot[] savedRef = { null };
        PlayerInvSync.SlotReader reader = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    savedRef[0] = out;
                    out.set(stone, 25, 64, 7);
                } else if (slot == 40) {
                    out.set(shield, 1, 1, 3);
                } else if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT && failAtCursor[0]) {
                    throw new IllegalStateException("simulated cursor read failure");
                }
            }
        };

        boolean threw = false;
        try {
            sync.syncInventory(pid, reader);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "syncInventory propagates reader exception at slot 41");
        checkEq(PlayerInvSync.MirrorStack.of(stone, 10, 64, 0), sync.getSlot(pid, 0),
            "interrupted scan leaves slot 0 unchanged");
        checkEq(PlayerInvSync.MirrorStack.EMPTY, sync.getSlot(pid, 40),
            "interrupted scan leaves slot 40 unchanged");
        checkEq(genBefore, sync.getInvGen(pid), "interrupted scan leaves invGen unchanged");
        check(!sync.isInvDirty(pid), "interrupted scan leaves invDirty false");

        // Retry succeeds and observes the delta.
        failAtCursor[0] = false;
        check(sync.syncInventory(pid, reader), "retry after interrupted scan detects delta");
        check(savedRef[0] != null, "reader received reusable MutableSlot");
        checkEq(PlayerInvSync.MirrorStack.of(stone, 25, 64, 7), sync.getSlot(pid, 0),
            "retry commits updated slot 0");
        checkEq(PlayerInvSync.MirrorStack.of(shield, 1, 1, 3), sync.getSlot(pid, 40),
            "retry commits updated slot 40");
        checkEq(genBefore + 1, sync.getInvGen(pid), "retry bumps invGen once");
        check(sync.isInvDirty(pid), "retry sets invDirty");
        check(!sync.syncInventory(pid, reader), "identical rescan returns false");
        checkEq(genBefore + 1, sync.getInvGen(pid), "identical rescan leaves invGen unchanged");
    }

    private static void testPlayerInvSyncRejectsNestedScan() {
        final PlayerInvSync sync = new PlayerInvSync();
        final long playerA = 101L;
        final long playerB = 202L;
        check(sync.registerPlayer(playerA), "register player A");
        check(sync.registerPlayer(playerB), "register player B");

        final long stone = 0x1001L;
        final long dirt = 0x2002L;
        final long iron = 0x3003L;
        final long gold = 0x4004L;
        final long diamond = 0x5005L;

        check(sync.syncSlot(playerA, 0, stone, 1, 64, 0), "seed A slot 0");
        check(sync.syncSlot(playerB, 0, dirt, 2, 64, 0), "seed B slot 0");
        sync.clearInvDirty(playerA);
        sync.clearInvDirty(playerB);
        int genA = sync.getInvGen(playerA);
        int genB = sync.getInvGen(playerB);

        final int[] readerBCalls = { 0 };
        final PlayerInvSync.SlotReader readerB = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                readerBCalls[0]++;
                if (slot == 0) {
                    out.set(diamond, 64, 64, 9);
                }
            }
        };

        // 1. Nested call caught inside A's reader is rejected before touching scratch storage.
        final boolean[] nestedBRejected = { false };
        final boolean[] nestedUnknownRejected = { false };
        PlayerInvSync.SlotReader readerACatch = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 10, 64, 1);
                } else if (slot == 1) {
                    try {
                        sync.syncInventory(playerB, readerB);
                    } catch (IllegalStateException expected) {
                        nestedBRejected[0] = true;
                    }
                    try {
                        sync.syncInventory(999L, readerB);
                    } catch (IllegalStateException expected) {
                        nestedUnknownRejected[0] = true;
                    }
                    out.set(gold, 5, 64, 2);
                }
            }
        };

        check(sync.syncInventory(playerA, readerACatch), "outer A scan commits after rejecting nested call");
        check(nestedBRejected[0], "nested syncInventory for player B throws IllegalStateException");
        check(nestedUnknownRejected[0], "nested syncInventory for unknown player throws IllegalStateException");
        checkEq(0, readerBCalls[0], "nested reader is never invoked");
        checkEq(PlayerInvSync.MirrorStack.of(iron, 10, 64, 1), sync.getSlot(playerA, 0),
            "A slot 0 preserves A's staged iron");
        checkEq(PlayerInvSync.MirrorStack.of(gold, 5, 64, 2), sync.getSlot(playerA, 1),
            "A slot 1 commits A's gold");
        checkEq(genA + 1, sync.getInvGen(playerA), "A invGen bumped once");
        check(sync.isInvDirty(playerA), "A marked dirty");
        checkEq(PlayerInvSync.MirrorStack.of(dirt, 2, 64, 0), sync.getSlot(playerB, 0),
            "B slot 0 remains unchanged");
        checkEq(genB, sync.getInvGen(playerB), "B invGen remains unchanged");
        check(!sync.isInvDirty(playerB), "B remains clean");

        // 2. Uncaught nested call aborts A without committing and clears the guard in finally.
        sync.clearInvDirty(playerA);
        int genAAfter = sync.getInvGen(playerA);
        PlayerInvSync.SlotReader readerAThrow = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 20, 64, 3);
                } else if (slot == 1) {
                    sync.syncInventory(playerB, readerB);
                }
            }
        };
        boolean propagated = false;
        try {
            sync.syncInventory(playerA, readerAThrow);
        } catch (IllegalStateException expected) {
            propagated = true;
        }
        check(propagated, "uncaught nested syncInventory propagates IllegalStateException");
        checkEq(PlayerInvSync.MirrorStack.of(iron, 10, 64, 1), sync.getSlot(playerA, 0),
            "aborted outer scan leaves A slot 0 unchanged");
        checkEq(genAAfter, sync.getInvGen(playerA), "aborted outer scan leaves A invGen unchanged");
        check(!sync.isInvDirty(playerA), "aborted outer scan leaves A clean");

        // 3. Subsequent scan succeeds once the guard is cleared.
        check(sync.syncInventory(playerB, readerB), "scan for B succeeds after outer scan unwinds");
        checkEq(PlayerInvSync.MirrorStack.of(diamond, 64, 64, 9), sync.getSlot(playerB, 0),
            "B slot 0 updates to diamond on clean scan");
        checkEq(genB + 1, sync.getInvGen(playerB), "B invGen bumped once on clean scan");
    }

    private static void testPlayerInvSyncAbortsCommitWhenRemovedOrReplacedDuringScan() {
        final long iron = 0x1111L;
        final long gold = 0x2222L;
        final long emerald = 0x3333L;
        final long playerA = 101L;
        final long playerB = 202L;
        final long playerC = 303L;

        // 1. Only A registered: A's reader removes A and registers B (reusing A's PlayerEntry).
        final PlayerInvSync sync = new PlayerInvSync();
        check(sync.registerPlayer(playerA), "register A");
        PlayerInvSync.SlotReader replaceWithB = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 16, 64, 1);
                    check(sync.removePlayer(playerA), "remove A during scan");
                    check(sync.registerPlayer(playerB), "register B into freed entry during scan");
                } else if (slot == 41) {
                    out.set(gold, 4, 64, 2);
                }
            }
        };
        check(!sync.syncInventory(playerA, replaceWithB), "scan aborts when A is removed and replaced by B");
        check(!sync.hasPlayer(playerA), "A remains absent");
        check(sync.hasPlayer(playerB), "B remains registered");
        checkEq(0, sync.getInvGen(playerB), "B starts with invGen 0");
        check(!sync.isInvDirty(playerB), "B starts clean");
        for (int s = 0; s < PlayerInvSync.PLAYER_TOTAL_SLOTS; s++) {
            checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerB, s),
                "B slot " + s + " stays empty after aborted A scan");
        }

        // 2. Removing A without registering anyone discards staged slots and keeps subsequent C empty.
        sync.clearAll();
        check(sync.registerPlayer(playerA), "re-register A for remove-only case");
        PlayerInvSync.SlotReader removeOnly = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 8, 64, 0);
                    check(sync.removePlayer(playerA), "remove A alone during scan");
                }
            }
        };
        check(!sync.syncInventory(playerA, removeOnly), "scan aborts when A is removed alone");
        check(!sync.hasPlayer(playerA), "A is absent after remove-only scan");
        check(sync.registerPlayer(playerC), "register C after remove-only scan");
        checkEq(0, sync.getInvGen(playerC), "C starts with invGen 0");
        check(!sync.isInvDirty(playerC), "C starts clean");
        checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerC, 0),
            "C slot 0 stays empty");

        // 3. Removing A and re-registering the same entityId A still aborts the stale scan.
        sync.clearAll();
        check(sync.registerPlayer(playerA), "register A for remove-and-reregister case");
        PlayerInvSync.SlotReader reregisterA = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 32, 64, 5);
                    check(sync.removePlayer(playerA), "remove original A during scan");
                    check(sync.registerPlayer(playerA), "re-register fresh A during scan");
                    check(sync.syncSlot(playerA, 2, emerald, 3, 64, 0), "populate fresh A slot 2");
                }
            }
        };
        check(!sync.syncInventory(playerA, reregisterA), "scan aborts when A is removed and re-registered");
        checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerA, 0),
            "fresh A slot 0 does not receive stale scan data");
        checkEq(PlayerInvSync.MirrorStack.of(emerald, 3, 64, 0), sync.getSlot(playerA, 2),
            "fresh A slot 2 keeps its own data");
        checkEq(1, sync.getInvGen(playerA), "fresh A invGen reflects only its own syncSlot");

        // 4. clearAll() + registerPlayer(B) during scan also aborts cleanly.
        sync.clearAll();
        check(sync.registerPlayer(playerA), "register A for clearAll case");
        PlayerInvSync.SlotReader clearAndRegisterB = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(gold, 12, 64, 0);
                    sync.clearAll();
                    check(sync.registerPlayer(playerB), "register B after clearAll during scan");
                }
            }
        };
        check(!sync.syncInventory(playerA, clearAndRegisterB), "scan aborts after clearAll + register B");
        checkEq(0, sync.getInvGen(playerB), "B invGen stays 0 after clearAll during scan");
        check(!sync.isInvDirty(playerB), "B stays clean after clearAll during scan");
        checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerB, 0),
            "B slot 0 stays empty after clearAll during scan");

        // 5. Removing an unrelated player C (swap-removing A's entry to dense index 0) still commits A.
        sync.clearAll();
        check(sync.registerPlayer(playerC), "register C at dense 0");
        check(sync.registerPlayer(playerA), "register A at dense 1");
        PlayerInvSync.SlotReader removeUnrelatedC = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    check(sync.removePlayer(playerC), "remove unrelated C during A scan");
                    out.set(iron, 7, 64, 1);
                }
            }
        };
        check(sync.syncInventory(playerA, removeUnrelatedC), "A scan still commits after removing unrelated C");
        check(!sync.hasPlayer(playerC), "C is removed");
        checkEq(PlayerInvSync.MirrorStack.of(iron, 7, 64, 1), sync.getSlot(playerA, 0),
            "A slot 0 commits after swap-remove");
        checkEq(1, sync.getInvGen(playerA), "A invGen bumped once");
        check(sync.isInvDirty(playerA), "A marked dirty");
    }

    // -----------------------------------------------------------------------
    // CustomPayloadCodecMap & HostNetPayloadBridge.wrapVanillaCodecMap tests
    // -----------------------------------------------------------------------

    public static final class CpLoc21 {
        private final String ns;
        private final String path;

        private CpLoc21(String ns, String path) {
            this.ns = ns;
            this.path = path;
        }

        public static CpLoc21 ofPair(String ns, String path) {
            return new CpLoc21(ns, path);
        }

        public String nsPart() { return ns; }
        public String pathPart() { return path; }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof CpLoc21)) return false;
            CpLoc21 other = (CpLoc21) o;
            return ns.equals(other.ns) && path.equals(other.path);
        }

        @Override
        public int hashCode() { return 31 * ns.hashCode() + path.hashCode(); }

        @Override
        public String toString() { return ns + ":" + path; }
    }

    public static final class CpType21 {
        private final CpLoc21 loc;
        public CpType21(CpLoc21 loc) { this.loc = loc; }
        public CpLoc21 loc() { return loc; }
    }

    public interface CpPayload21 {
        CpType21 kind();
    }

    public interface CpCodec21 {
        Object decode(Object buf);
        void encode(Object buf, Object value);
    }

    public interface CpFallback21 {
        CpCodec21 create(CpLoc21 id);
    }

    public static final class CpBuf21 {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private byte[] in = new byte[0];
        private int rpos;

        void flip() {
            in = out.toByteArray();
            rpos = 0;
        }

        void writeId(CpLoc21 id) {
            byte[] utf = id.toString().getBytes(StandardCharsets.UTF_8);
            out.write((utf.length >>> 8) & 0xFF);
            out.write(utf.length & 0xFF);
            out.write(utf, 0, utf.length);
        }

        CpLoc21 readId() {
            int len = ((in[rpos++] & 0xFF) << 8) | (in[rpos++] & 0xFF);
            String s = new String(in, rpos, len, StandardCharsets.UTF_8);
            rpos += len;
            int c = s.indexOf(':');
            return CpLoc21.ofPair(s.substring(0, c), s.substring(c + 1));
        }

        public int readableBytes() { return in.length - rpos; }

        public CpBuf21 pull(byte[] dst) {
            System.arraycopy(in, rpos, dst, 0, dst.length);
            rpos += dst.length;
            return this;
        }

        public CpBuf21 push(byte[] src) {
            out.write(src, 0, src.length);
            return this;
        }
    }

    public interface CpPacket21 {}

    public static final class CpCb21 implements CpPacket21 {
        private final CpPayload21 inner;
        public CpCb21(CpPayload21 inner) { this.inner = inner; }
        public CpPayload21 body() { return inner; }
    }

    public static final class CpSb21 implements CpPacket21 {
        private final CpPayload21 inner;
        public CpSb21(CpPayload21 inner) { this.inner = inner; }
        public CpPayload21 body() { return inner; }
    }

    public static final class CpDiscarded21 implements CpPayload21 {
        private final CpType21 type;
        CpDiscarded21(CpLoc21 id) { this.type = new CpType21(id); }
        @Override public CpType21 kind() { return type; }
    }

    public static final class CpBrand21 implements CpPayload21 {
        private final CpType21 type;
        final String brand;
        CpBrand21(CpLoc21 id, String brand) {
            this.type = new CpType21(id);
            this.brand = brand;
        }
        @Override public CpType21 kind() { return type; }
    }

    public static final class CpId26 {
        private final String ns;
        private final String path;

        private CpId26(String ns, String path) {
            this.ns = ns;
            this.path = path;
        }

        public static CpId26 fromNamespaceAndPath(String ns, String path) {
            return new CpId26(ns, path);
        }

        public String getNamespace() { return ns; }
        public String getPath() { return path; }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof CpId26)) return false;
            CpId26 other = (CpId26) o;
            return ns.equals(other.ns) && path.equals(other.path);
        }

        @Override
        public int hashCode() { return 31 * ns.hashCode() + path.hashCode(); }

        @Override
        public String toString() { return ns + ":" + path; }
    }

    public static final class CpType26 {
        private final CpId26 id;
        public CpType26(CpId26 id) { this.id = id; }
        public CpId26 id() { return id; }
    }

    public interface CpPayload26 {
        CpType26 type();
    }

    public interface CpCodec26 {
        Object decode(Object buf);
        void encode(Object buf, Object value);
    }

    public interface CpFallback26 {
        CpCodec26 create(CpId26 id);
    }

    public static final class CpBuf26 {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private byte[] in = new byte[0];
        private int rpos;

        void flip() {
            in = out.toByteArray();
            rpos = 0;
        }

        void writeId(CpId26 id) {
            byte[] utf = id.toString().getBytes(StandardCharsets.UTF_8);
            out.write((utf.length >>> 8) & 0xFF);
            out.write(utf.length & 0xFF);
            out.write(utf, 0, utf.length);
        }

        CpId26 readId() {
            int len = ((in[rpos++] & 0xFF) << 8) | (in[rpos++] & 0xFF);
            String s = new String(in, rpos, len, StandardCharsets.UTF_8);
            rpos += len;
            int c = s.indexOf(':');
            return CpId26.fromNamespaceAndPath(s.substring(0, c), s.substring(c + 1));
        }

        public int readableBytes() { return in.length - rpos; }

        public CpBuf26 readBytes(byte[] dst) {
            System.arraycopy(in, rpos, dst, 0, dst.length);
            rpos += dst.length;
            return this;
        }

        public CpBuf26 writeBytes(byte[] src) {
            out.write(src, 0, src.length);
            return this;
        }
    }

    public interface CpPacket26 {}

    public static final class CpCb26 implements CpPacket26 {
        private final CpPayload26 payload;
        public CpCb26(CpPayload26 payload) { this.payload = payload; }
        public CpPayload26 payload() { return payload; }
    }

    public static final class CpSb26 implements CpPacket26 {
        private final CpPayload26 payload;
        public CpSb26(CpPayload26 payload) { this.payload = payload; }
        public CpPayload26 payload() { return payload; }
    }

    public static final class CpDiscarded26 implements CpPayload26 {
        private final CpType26 type;
        CpDiscarded26(CpId26 id) { this.type = new CpType26(id); }
        @Override public CpType26 type() { return type; }
    }

    /** Public probe instantiated inside a child ClassLoader for key-based loader resolution. */
    public static final class CpChildKeyProbe {
        public CpChildKeyProbe() {}
    }

    /** Public probe instantiated inside a child ClassLoader for stack-based loader resolution. */
    public static final class CpChildCallerProbe implements Callable<ClassLoader> {
        public CpChildCallerProbe() {}

        @Override
        public ClassLoader call() {
            return HostNetPayloadBridge.resolveCodecMapClassLoader(Collections.<Object, Object>emptyMap());
        }
    }

    private static final class CpChildFirstLoader extends ClassLoader {
        private final String targetBinary;

        CpChildFirstLoader(ClassLoader parent, Class<?> target) {
            super(parent);
            this.targetBinary = target.getName();
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (targetBinary.equals(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    String res = name.replace('.', '/') + ".class";
                    try (InputStream in = getParent().getResourceAsStream(res)) {
                        if (in == null) {
                            throw new ClassNotFoundException(name);
                        }
                        byte[] bytes = readAllStreamBytes(in);
                        loaded = defineClass(name, bytes, 0, bytes.length);
                    } catch (IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
            return super.loadClass(name, resolve);
        }
    }

    private static final class CpMvEntry {
        final long hash;
        final String key;
        final String obfName;
        final String obfDesc;
        final int flags;

        CpMvEntry(String key, String obfName, String obfDesc, int flags) {
            this.hash = Xxh64.hash(key);
            this.key = key;
            this.obfName = obfName;
            this.obfDesc = obfDesc;
            this.flags = flags;
        }
    }

    private static SymbolTable buildCpSymbols(boolean is26, boolean includeIdGetters) throws IOException {
        String idCls = (is26 ? CpId26.class : CpLoc21.class).getName().replace('.', '/');
        String typCls = (is26 ? CpType26.class : CpType21.class).getName().replace('.', '/');
        String payCls = (is26 ? CpPayload26.class : CpPayload21.class).getName().replace('.', '/');
        String codCls = (is26 ? CpCodec26.class : CpCodec21.class).getName().replace('.', '/');
        String bufCls = (is26 ? CpBuf26.class : CpBuf21.class).getName().replace('.', '/');
        String pktCls = (is26 ? CpPacket26.class : CpPacket21.class).getName().replace('.', '/');
        String cbCls = (is26 ? CpCb26.class : CpCb21.class).getName().replace('.', '/');
        String sbCls = (is26 ? CpSb26.class : CpSb21.class).getName().replace('.', '/');

        String mId = is26 ? HostNetPayloadBridge.MOJANG_IDENTIFIER : HostNetPayloadBridge.MOJANG_RESOURCE_LOCATION;
        String mPay = HostNetPayloadBridge.MOJANG_CUSTOM_PACKET_PAYLOAD;
        String mTyp = HostNetPayloadBridge.MOJANG_CUSTOM_PACKET_PAYLOAD_TYPE;
        String mCod = MarrowPayloadFactory.MOJANG_STREAM_CODEC;
        String mBuf = MarrowPayloadFactory.MOJANG_FRIENDLY_BYTE_BUF;
        String mPkt = HostNetPayloadBridge.MOJANG_PACKET;
        String mCb = HostNetPayloadBridge.MOJANG_CLIENTBOUND_CUSTOM_PAYLOAD_PACKET;
        String mSb = HostNetPayloadBridge.MOJANG_SERVERBOUND_CUSTOM_PAYLOAD_PACKET;

        List<CpMvEntry> e = new ArrayList<CpMvEntry>();
        e.add(new CpMvEntry("C\t" + mId, idCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mPay, payCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mTyp, typCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mCod, codCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mBuf, bufCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mPkt, pktCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mCb, cbCls, "", SymbolTable.KIND_CLASS));
        e.add(new CpMvEntry("C\t" + mSb, sbCls, "", SymbolTable.KIND_CLASS));

        e.add(new CpMvEntry("M\t" + mId + "\tfromNamespaceAndPath\t(Ljava/lang/String;Ljava/lang/String;)L" + mId + ";",
                is26 ? "fromNamespaceAndPath" : "ofPair",
                "(Ljava/lang/String;Ljava/lang/String;)L" + idCls + ";", SymbolTable.KIND_METHOD));
        if (includeIdGetters) {
            e.add(new CpMvEntry("M\t" + mId + "\tgetNamespace\t()Ljava/lang/String;",
                    is26 ? "getNamespace" : "nsPart", "()Ljava/lang/String;", SymbolTable.KIND_METHOD));
            e.add(new CpMvEntry("M\t" + mId + "\tgetPath\t()Ljava/lang/String;",
                    is26 ? "getPath" : "pathPart", "()Ljava/lang/String;", SymbolTable.KIND_METHOD));
        }
        e.add(new CpMvEntry("M\t" + mPay + "\ttype\t()L" + mTyp + ";",
                is26 ? "type" : "kind", "()L" + typCls + ";", SymbolTable.KIND_METHOD));
        e.add(new CpMvEntry("M\t" + mTyp + "\t<init>\t(L" + mId + ";)V",
                "<init>", "(L" + idCls + ";)V", SymbolTable.KIND_METHOD));
        e.add(new CpMvEntry("M\t" + mTyp + "\tid\t()L" + mId + ";",
                is26 ? "id" : "loc", "()L" + idCls + ";", SymbolTable.KIND_METHOD));
        e.add(new CpMvEntry("M\t" + mCb + "\t<init>\t(L" + mPay + ";)V",
                "<init>", "(L" + payCls + ";)V", SymbolTable.KIND_METHOD));
        e.add(new CpMvEntry("M\t" + mCb + "\tpayload\t()L" + mPay + ";",
                is26 ? "payload" : "body", "()L" + payCls + ";", SymbolTable.KIND_METHOD));
        e.add(new CpMvEntry("M\t" + mSb + "\t<init>\t(L" + mPay + ";)V",
                "<init>", "(L" + payCls + ";)V", SymbolTable.KIND_METHOD));
        e.add(new CpMvEntry("M\t" + mSb + "\tpayload\t()L" + mPay + ";",
                is26 ? "payload" : "body", "()L" + payCls + ";", SymbolTable.KIND_METHOD));
        if (!is26) {
            e.add(new CpMvEntry("M\t" + mBuf + "\treadBytes\t([B)L" + mBuf + ";",
                    "pull", "([B)L" + bufCls + ";", SymbolTable.KIND_METHOD));
            e.add(new CpMvEntry("M\t" + mBuf + "\twriteBytes\t([B)L" + mBuf + ";",
                    "push", "([B)L" + bufCls + ";", SymbolTable.KIND_METHOD));
        }

        Collections.sort(e, new Comparator<CpMvEntry>() {
            @Override
            public int compare(CpMvEntry a, CpMvEntry b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = e.size();
        int[] ko = new int[n], kl = new int[n], no = new int[n], nl = new int[n], doff = new int[n], dl = new int[n];
        int cc = 0, mc = 0;
        for (int i = 0; i < n; i++) {
            CpMvEntry item = e.get(i);
            byte[] kb = item.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = item.obfName.getBytes(StandardCharsets.UTF_8);
            byte[] db = item.obfDesc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size(); kl[i] = kb.length; pool.write(kb);
            no[i] = pool.size(); nl[i] = nb.length; pool.write(nb);
            if (db.length > 0) { doff[i] = pool.size(); dl[i] = db.length; pool.write(db); }
            if ((item.flags & SymbolTable.KIND_MASK) == SymbolTable.KIND_CLASS) cc++; else mc++;
        }
        byte[] poolBytes = pool.toByteArray();
        int bodyLen = SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES + poolBytes.length;
        byte[] out = new byte[bodyLen + SymbolTable.CHECKSUM_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, is26 ? HostAbi.MC_26_1_2 : HostAbi.MC_1_21_1);
        Xxh64.putLe32(out, 12, cc);
        Xxh64.putLe32(out, 16, 0);
        Xxh64.putLe32(out, 20, mc);
        Xxh64.putLe32(out, 24, poolBytes.length);
        for (int i = 0; i < n; i++) {
            CpMvEntry item = e.get(i);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            Xxh64.putLe32(out, off, (int) item.hash);
            Xxh64.putLe32(out, off + 4, (int) (item.hash >>> 32));
            Xxh64.putLe32(out, off + 8, ko[i]);
            Xxh64.putLe32(out, off + 12, kl[i]);
            Xxh64.putLe32(out, off + 16, no[i]);
            Xxh64.putLe32(out, off + 20, nl[i]);
            Xxh64.putLe32(out, off + 24, doff[i]);
            Xxh64.putLe32(out, off + 28, dl[i]);
            Xxh64.putLe32(out, off + 32, item.flags);
        }
        System.arraycopy(poolBytes, 0, out, SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES, poolBytes.length);
        byte[] digest = Blake3.hash(out, 0, bodyLen);
        System.arraycopy(digest, 0, out, bodyLen, SymbolTable.CHECKSUM_BYTES);
        return SymbolTable.parse(out);
    }

    /** Mirrors CustomPacketPayload$1.findCodec / encode / decode bytecode for 1.21.1 stubs. */
    private static CpCodec21 makeDispatcher21(final Map<Object, Object> idToType, final CpFallback21 fallback) {
        return new CpCodec21() {
            private CpCodec21 findCodec(CpLoc21 id) {
                CpCodec21 codec = (CpCodec21) idToType.get(id);
                return codec != null ? codec : fallback.create(id);
            }

            @Override
            public void encode(Object rawBuf, Object rawPayload) {
                CpBuf21 buf = (CpBuf21) rawBuf;
                CpPayload21 payload = (CpPayload21) rawPayload;
                CpLoc21 id = payload.kind().loc();
                buf.writeId(id);
                findCodec(id).encode(buf, payload);
            }

            @Override
            public Object decode(Object rawBuf) {
                CpBuf21 buf = (CpBuf21) rawBuf;
                CpLoc21 id = buf.readId();
                return findCodec(id).decode(buf);
            }
        };
    }

    /** Mirrors CustomPacketPayload$1.findCodec / encode / decode bytecode for 26.1.2 stubs. */
    private static CpCodec26 makeDispatcher26(final Map<Object, Object> idToType, final CpFallback26 fallback) {
        return new CpCodec26() {
            private CpCodec26 findCodec(CpId26 id) {
                CpCodec26 codec = (CpCodec26) idToType.get(id);
                return codec != null ? codec : fallback.create(id);
            }

            @Override
            public void encode(Object rawBuf, Object rawPayload) {
                CpBuf26 buf = (CpBuf26) rawBuf;
                CpPayload26 payload = (CpPayload26) rawPayload;
                CpId26 id = payload.type().id();
                buf.writeId(id);
                findCodec(id).encode(buf, payload);
            }

            @Override
            public Object decode(Object rawBuf) {
                CpBuf26 buf = (CpBuf26) rawBuf;
                CpId26 id = buf.readId();
                return findCodec(id).decode(buf);
            }
        };
    }

    private static boolean hasDiagCode(HostDiagRing diag, String code) {
        for (HostDiagRing.Entry entry : diag.snapshot()) {
            if (code.equals(entry.code())) {
                return true;
            }
        }
        return false;
    }

    private static long readLe64(byte[] b, int off) {
        return ((long) b[off] & 0xFFL)
                | (((long) b[off + 1] & 0xFFL) << 8)
                | (((long) b[off + 2] & 0xFFL) << 16)
                | (((long) b[off + 3] & 0xFFL) << 24)
                | (((long) b[off + 4] & 0xFFL) << 32)
                | (((long) b[off + 5] & 0xFFL) << 40)
                | (((long) b[off + 6] & 0xFFL) << 48)
                | (((long) b[off + 7] & 0xFFL) << 56);
    }

    private static int readLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static void testCustomPayloadCodecMap() throws Exception {
        ClassLoader cl = HostCoreRingTest.class.getClassLoader();
        SymbolTable sym21 = buildCpSymbols(false, true);
        SymbolTable sym26 = buildCpSymbols(true, true);
        SymbolTable sym26Str = buildCpSymbols(true, false);

        // 1. Default constants and null-bridge / null-map fail-closed behavior.
        checkEq("marrow:raw", HostNetPayloadBridge.CHANNEL_MARROW_RAW, "CHANNEL_MARROW_RAW value");
        checkEq(3L, HostNetPayloadBridge.DEFAULT_CHANNELS.size(), "DEFAULT_CHANNELS has 3 entries");
        check(HostNetPayloadBridge.DEFAULT_CHANNELS.contains("marrow:raw"), "default raw channel");
        check(HostNetPayloadBridge.DEFAULT_CHANNELS.contains("marrow:recipe_transfer"), "default recipe_transfer");
        check(HostNetPayloadBridge.DEFAULT_CHANNELS.contains("marrow:jei_utility"), "default jei_utility");

        final CpLoc21 brandId21 = CpLoc21.ofPair("minecraft", "brand");
        final CpCodec21 brandCodec21 = new CpCodec21() {
            @Override
            public void encode(Object rawBuf, Object rawPayload) {
                CpBrand21 bp = (CpBrand21) rawPayload;
                ((CpBuf21) rawBuf).push(bp.brand.getBytes(StandardCharsets.UTF_8));
            }
            @Override
            public Object decode(Object rawBuf) {
                CpBuf21 buf = (CpBuf21) rawBuf;
                byte[] bytes = new byte[buf.readableBytes()];
                buf.pull(bytes);
                return new CpBrand21(brandId21, new String(bytes, StandardCharsets.UTF_8));
            }
        };

        Map<Object, Object> nullBridgeMap = HostNetPayloadBridge.wrapVanillaCodecMap(
                Collections.singletonMap(brandId21, brandCodec21), null, new HostNetPayloadBridge.ChannelPredicate() {
                    @Override public boolean test(String channelId) { return true; }
                });
        check(nullBridgeMap instanceof HostNetPayloadBridge.CustomPayloadCodecMap, "returns CustomPayloadCodecMap");
        HostNetPayloadBridge.CustomPayloadCodecMap nullBridgeTyped =
                (HostNetPayloadBridge.CustomPayloadCodecMap) nullBridgeMap;
        checkEq(1L, nullBridgeTyped.vanillaChannelCount(), "null bridge keeps vanilla count");
        checkEq(0L, nullBridgeTyped.customChannelCount(), "null bridge has 0 custom channels");
        check(nullBridgeMap.get(brandId21) == brandCodec21, "null bridge returns vanilla codec");
        check(nullBridgeMap.get(CpLoc21.ofPair("marrow", "raw")) == null, "null bridge returns null for raw");
        check(nullBridgeMap.get(null) == null, "get(null) returns null");
        check(!nullBridgeMap.containsKey(null), "containsKey(null) is false");
        check(!nullBridgeMap.containsValue(null), "containsValue(null) is false");

        Map<Object, Object> nullBothMap = HostNetPayloadBridge.wrapVanillaCodecMap(null, null, null);
        check(nullBothMap.isEmpty(), "null vanilla + null bridge is empty");

        // 2. Eager defaults + staged channels + vanilla preservation + null entry skip + 1.21.1 round-trip.
        HostDiagRing diag21 = new HostDiagRing();
        HostNetPayloadBridge b21 = HostNetPayloadBridge.bind(HostAbi.MC_1_21_1, sym21, cl, diag21);
        check(b21 != null, "1.21.1 bridge bound");

        Map<Object, Object> vanilla21 = new LinkedHashMap<Object, Object>();
        vanilla21.put(brandId21, brandCodec21);
        vanilla21.put(null, brandCodec21);
        vanilla21.put(CpLoc21.ofPair("minecraft", "null_val"), null);
        final Set<String> dynamicAllowed = Collections.synchronizedSet(new HashSet<String>());
        final AtomicBoolean throwInPredicate = new AtomicBoolean(false);
        final AtomicInteger predicateCalls = new AtomicInteger();

        Map<Object, Object> wrapped21 = HostNetPayloadBridge.wrapVanillaCodecMap(
                vanilla21,
                b21,
                Arrays.asList("mymod:staged", "mymod:staged", null, "Bad:Chan"),
                new HostNetPayloadBridge.ChannelPredicate() {
                    @Override
                    public boolean test(String channelId) {
                        predicateCalls.incrementAndGet();
                        if (throwInPredicate.get()) {
                            throw new IllegalStateException("predicate boom");
                        }
                        return dynamicAllowed.contains(channelId);
                    }
                });
        HostNetPayloadBridge.CustomPayloadCodecMap cm21 = (HostNetPayloadBridge.CustomPayloadCodecMap) wrapped21;
        checkEq(1L, cm21.vanillaChannelCount(), "1.21.1 skipped null entries leaving 1 vanilla");
        checkEq(4L, cm21.customChannelCount(), "1.21.1 has 3 defaults + 1 staged");
        checkEq(5L, cm21.size(), "1.21.1 total size 5");
        checkEq(256L, cm21.maxCustomChannels(), "maxCustomChannels is 256");
        check(hasDiagCode(diag21, HostNetPayloadBridge.DIAG_CODEC_MAP_FAIL), "null vanilla entry logged");
        check(hasDiagCode(diag21, HostNetPayloadBridge.DIAG_INVALID_CHANNEL), "invalid staged channel logged");
        checkEq(0L, predicateCalls.get(), "eager channels do not call predicate");

        CpLoc21 rawId21 = CpLoc21.ofPair("marrow", "raw");
        CpLoc21 jeiTxId21 = CpLoc21.ofPair("marrow", "recipe_transfer");
        CpLoc21 jeiUtilId21 = CpLoc21.ofPair("marrow", "jei_utility");
        CpLoc21 stagedId21 = CpLoc21.ofPair("mymod", "staged");
        check(wrapped21.get(brandId21) == brandCodec21, "vanilla brand preserved");
        check(wrapped21.get(rawId21) instanceof CpCodec21, "marrow:raw eagerly registered");
        check(wrapped21.get(jeiTxId21) instanceof CpCodec21, "marrow:recipe_transfer eagerly registered");
        check(wrapped21.get(jeiUtilId21) instanceof CpCodec21, "marrow:jei_utility eagerly registered");
        check(wrapped21.get(stagedId21) instanceof CpCodec21, "mymod:staged eagerly registered");
        checkEq(0L, predicateCalls.get(), "O(1) hits never call predicate");

        // Vanilla key matching marrow:raw or staged must never be overwritten or consume a custom slot.
        HostNetPayloadBridge bPreserve = HostNetPayloadBridge.bind(HostAbi.MC_1_21_1, sym21, cl, null);
        check(bPreserve != null, "preserve bridge bound");
        CpCodec21 vanillaRawSentinel = new CpCodec21() {
            @Override public Object decode(Object buf) { return null; }
            @Override public void encode(Object buf, Object value) {}
        };
        Map<Object, Object> rawCollision = new HashMap<Object, Object>();
        rawCollision.put(rawId21, vanillaRawSentinel);
        rawCollision.put(stagedId21, vanillaRawSentinel);
        HostNetPayloadBridge.CustomPayloadCodecMap cmPreserve =
                (HostNetPayloadBridge.CustomPayloadCodecMap) HostNetPayloadBridge.wrapVanillaCodecMap(
                        rawCollision, bPreserve, Collections.singletonList("mymod:staged"), null);
        check(cmPreserve.get(rawId21) == vanillaRawSentinel, "vanilla marrow:raw key never overwritten");
        check(cmPreserve.get(stagedId21) == vanillaRawSentinel, "vanilla staged key never overwritten");
        checkEq(2L, cmPreserve.vanillaChannelCount(), "2 vanilla entries counted");
        checkEq(2L, cmPreserve.customChannelCount(), "only 2 non-colliding JEI channels added");
        checkEq(2L, bPreserve.cachedChannelCount(), "colliding vanilla keys consume zero bridge slots");

        // Double-wrapping preserves all existing entries without overwriting.
        Object rawCodecBefore = wrapped21.get(rawId21);
        Map<Object, Object> doubleWrapped = HostNetPayloadBridge.wrapVanillaCodecMap(wrapped21, b21, null);
        check(doubleWrapped.get(rawId21) == rawCodecBefore, "double-wrap preserves existing raw codec");
        check(doubleWrapped.get(brandId21) == brandCodec21, "double-wrap preserves vanilla brand codec");

        // 3. StreamCodec dispatcher round-trip + marrow:raw 16 B header (0 B, sample, max body).
        final AtomicInteger fallbackCount21 = new AtomicInteger();
        CpCodec21 dispatcher21 = makeDispatcher21(wrapped21, new CpFallback21() {
            @Override
            public CpCodec21 create(final CpLoc21 id) {
                fallbackCount21.incrementAndGet();
                return new CpCodec21() {
                    @Override public void encode(Object buf, Object value) {}
                    @Override public Object decode(Object rawBuf) {
                        CpBuf21 buf = (CpBuf21) rawBuf;
                        byte[] drop = new byte[buf.readableBytes()];
                        buf.pull(drop);
                        return new CpDiscarded21(id);
                    }
                };
            }
        });

        // Vanilla brand round-trip.
        CpBuf21 brandBuf = new CpBuf21();
        dispatcher21.encode(brandBuf, new CpBrand21(brandId21, "vanilla"));
        brandBuf.flip();
        CpBrand21 decodedBrand = (CpBrand21) dispatcher21.decode(brandBuf);
        checkEq("vanilla", decodedBrand.brand, "vanilla brand round-trips through dispatcher");
        checkEq(0L, fallbackCount21.get(), "brand does not hit fallback");

        // marrow:raw 16 B header round-trip (0 B, 137 B, max 130,800 B body).
        int maxBody = HostNetPayloadBridge.MAX_PAYLOAD_BYTES - (int) HostAbi.PACKET_HEADER_BYTES;
        checkEq(HostAbi.PACKET_MAX_PAYLOAD_BYTES, maxBody, "marrow:raw max body matches PACKET_MAX_PAYLOAD_BYTES");
        byte[] sampleBody = new byte[137];
        for (int i = 0; i < sampleBody.length; i++) {
            sampleBody[i] = (byte) ((i * 73 + 19) & 0xFF);
        }
        byte[] maxBodyBytes = new byte[maxBody];
        for (int i = 0; i < maxBodyBytes.length; i++) {
            maxBodyBytes[i] = (byte) ((i * 29 + 7) & 0xFF);
        }
        byte[][] bodies = { new byte[0], sampleBody, maxBodyBytes };
        long[] hashes = { 0L, 0x9E3779B97F4A7C15L, Xxh64.hash("mymod:sync/state") };
        int[] targets = { 0, HostCoreRuntime.NET_TARGET_BROADCAST, 0x12345678 };
        for (int i = 0; i < bodies.length; i++) {
            byte[] frame = HostCoreRuntime.encodeMarrowRawFrame(hashes[i], targets[i], bodies[i]);
            check(frame != null, "encodeMarrowRawFrame succeeds for len=" + bodies[i].length);
            checkEq(16L + bodies[i].length, frame.length, "marrow:raw frame length is 16 + bodyLen");
            CpCb21 pkt = (CpCb21) b21.wrapClientboundPacket("marrow:raw", frame);
            CpBuf21 wire = new CpBuf21();
            dispatcher21.encode(wire, pkt.body());
            wire.flip();
            CpPayload21 decPay = (CpPayload21) dispatcher21.decode(wire);
            HostNetPayloadBridge.DecodedPayload dec = b21.unwrapPacket(new CpSb21(decPay));
            check(dec != null, "marrow:raw decoded payload non-null for len=" + bodies[i].length);
            checkEq("marrow:raw", dec.channelId(), "marrow:raw channelId preserved");
            byte[] got = dec.data();
            checkEq(frame.length, got.length, "marrow:raw wire length preserved");
            checkEq(hashes[i], readLe64(got, 0), "marrow:raw chanHash LE64 preserved");
            checkEq(targets[i], readLe32(got, 8), "marrow:raw peerOrTarget LE32 preserved");
            checkEq(bodies[i].length, readLe32(got, 12), "marrow:raw bodyLen LE32 preserved");
            check(Arrays.equals(frame, got), "marrow:raw bytes exact for len=" + bodies[i].length);
        }
        checkEq(0L, fallbackCount21.get(), "marrow:raw never hits DiscardedPayload fallback");
        check(HostCoreRuntime.encodeMarrowRawFrame(1L, 0, new byte[maxBody + 1]) == null,
                "marrow:raw rejects body exceeding MAX_PAYLOAD_BYTES - 16");

        // 4. Lazy lookup, unknown channel fallback, hostile flood, throwing predicate, wrong key type.
        CpLoc21 lazyId21 = CpLoc21.ofPair("mymod", "lazy_after_clinit");
        check(!wrapped21.containsKey(lazyId21), "lazy channel absent before get");
        check(wrapped21.get(lazyId21) == null, "unauthorized lazy channel returns null");
        check(!wrapped21.containsKey(lazyId21), "unauthorized channel not inserted");

        // Simulate inbound unknown packet -> falls back to DiscardedPayload without storing anything.
        CpBuf21 unkWire = new CpBuf21();
        unkWire.writeId(CpLoc21.ofPair("evil", "unknown"));
        unkWire.push(new byte[] { 1, 2, 3, 4 });
        unkWire.flip();
        Object unkDecoded = dispatcher21.decode(unkWire);
        check(unkDecoded instanceof CpDiscarded21, "unknown channel falls back to DiscardedPayload");
        checkEq(1L, fallbackCount21.get(), "fallback invoked once for unknown channel");

        // Hostile flood of 500 unknown channels causes zero growth and zero diagnostic spam.
        int diagBeforeFlood = diag21.size();
        for (int i = 0; i < 500; i++) {
            check(wrapped21.get(CpLoc21.ofPair("flood", "k_" + i)) == null, "unknown flood returns null");
        }
        checkEq(4L, cm21.customChannelCount(), "unknown flood does not grow customChannelCount");
        checkEq(4L, b21.cachedChannelCount(), "unknown flood does not grow bridge cache");
        checkEq(diagBeforeFlood, diag21.size(), "unknown flood emits zero diagnostics");

        // Throwing predicate fails closed without crashing.
        throwInPredicate.set(true);
        check(wrapped21.get(CpLoc21.ofPair("mymod", "boom")) == null, "throwing predicate returns null");
        throwInPredicate.set(false);
        checkEq(4L, cm21.customChannelCount(), "throwing predicate consumes no slot");

        // Wrong key types (String / spoofed Object) never trigger lazy insertion or match ResourceLocation.
        dynamicAllowed.add("mymod:lazy_after_clinit");
        int predBeforeWrong = predicateCalls.get();
        check(wrapped21.get("marrow:raw") == null, "String key returns null");
        check(wrapped21.get("mymod:lazy_after_clinit") == null, "String lazy key returns null");
        check(wrapped21.get(new Object() {
            @Override public String toString() { return "mymod:lazy_after_clinit"; }
        }) == null, "non-ID Object key with matching toString returns null");
        checkEq(predBeforeWrong, predicateCalls.get(), "non-ID key never invokes predicate");
        check(!wrapped21.containsKey(lazyId21), "wrong key type does not materialize lazy channel");

        // Invalid channel string inside ID object rejected before predicate.
        check(wrapped21.get(CpLoc21.ofPair("Bad", "Upper")) == null, "invalid ID rejected");
        checkEq(predBeforeWrong, predicateCalls.get(), "invalid ID never invokes predicate");

        // Authorize and lazily materialize.
        Object lazyCodecA = wrapped21.get(lazyId21);
        check(lazyCodecA instanceof CpCodec21, "authorized lazy channel creates codec");
        check(wrapped21.containsKey(lazyId21), "lazy channel now cached");
        check(wrapped21.get(lazyId21) == lazyCodecA, "lazy channel returns identical cached codec");
        check(wrapped21.getOrDefault(lazyId21, "def") == lazyCodecA, "getOrDefault returns cached codec");
        checkEq("def", wrapped21.getOrDefault(CpLoc21.ofPair("nope", "x"), "def"), "getOrDefault returns default");
        checkEq(5L, cm21.customChannelCount(), "customChannelCount incremented to 5");

        // Round-trip over lazy channel via dispatcher.
        byte[] lazyData = "hello-lazy-channel".getBytes(StandardCharsets.UTF_8);
        CpSb21 lazyPkt = (CpSb21) b21.wrapServerboundPacket("mymod:lazy_after_clinit", lazyData);
        CpBuf21 lazyWire = new CpBuf21();
        dispatcher21.encode(lazyWire, lazyPkt.body());
        lazyWire.flip();
        CpPayload21 lazyDecPay = (CpPayload21) dispatcher21.decode(lazyWire);
        HostNetPayloadBridge.DecodedPayload lazyDec = b21.unwrapPacket(new CpCb21(lazyDecPay));
        check(lazyDec != null && Arrays.equals(lazyData, lazyDec.data()), "lazy channel round-trip exact");
        checkEq("mymod:lazy_after_clinit", lazyDec.channelId(), "lazy channelId exact");

        // 5. External unmodifiability across all Java 8 Map mutators and collection views.
        assertThrowsUoe("put", () -> wrapped21.put(brandId21, brandCodec21));
        assertThrowsUoe("putAll", () -> wrapped21.putAll(Collections.singletonMap(brandId21, brandCodec21)));
        assertThrowsUoe("remove(k)", () -> wrapped21.remove(brandId21));
        assertThrowsUoe("remove(k,v) present", () -> wrapped21.remove(brandId21, brandCodec21));
        assertThrowsUoe("remove(k,v) absent", () -> wrapped21.remove(CpLoc21.ofPair("x", "y"), brandCodec21));
        assertThrowsUoe("clear", () -> wrapped21.clear());
        assertThrowsUoe("putIfAbsent present", () -> wrapped21.putIfAbsent(brandId21, brandCodec21));
        assertThrowsUoe("putIfAbsent absent", () -> wrapped21.putIfAbsent(CpLoc21.ofPair("x", "y"), brandCodec21));
        assertThrowsUoe("replace(k,v)", () -> wrapped21.replace(brandId21, brandCodec21));
        assertThrowsUoe("replace(k,o,n)", () -> wrapped21.replace(brandId21, brandCodec21, brandCodec21));
        assertThrowsUoe("replaceAll", () -> wrapped21.replaceAll(new BiFunction<Object, Object, Object>() {
            @Override public Object apply(Object k, Object v) { return v; }
        }));
        assertThrowsUoe("computeIfAbsent present", () -> wrapped21.computeIfAbsent(brandId21, new Function<Object, Object>() {
            @Override public Object apply(Object k) { return brandCodec21; }
        }));
        assertThrowsUoe("computeIfPresent", () -> wrapped21.computeIfPresent(brandId21, new BiFunction<Object, Object, Object>() {
            @Override public Object apply(Object k, Object v) { return v; }
        }));
        assertThrowsUoe("compute", () -> wrapped21.compute(brandId21, new BiFunction<Object, Object, Object>() {
            @Override public Object apply(Object k, Object v) { return v; }
        }));
        assertThrowsUoe("merge", () -> wrapped21.merge(brandId21, brandCodec21, new BiFunction<Object, Object, Object>() {
            @Override public Object apply(Object a, Object b) { return a; }
        }));
        assertThrowsUoe("entrySet.clear", () -> wrapped21.entrySet().clear());
        assertThrowsUoe("entry.setValue", () -> wrapped21.entrySet().iterator().next().setValue(brandCodec21));
        assertThrowsUoe("keySet.remove", () -> wrapped21.keySet().remove(brandId21));
        assertThrowsUoe("values.clear", () -> wrapped21.values().clear());
        final AtomicInteger visited = new AtomicInteger();
        wrapped21.forEach(new BiConsumer<Object, Object>() {
            @Override public void accept(Object k, Object v) { visited.incrementAndGet(); }
        });
        checkEq(wrapped21.size(), visited.get(), "forEach visits all materialized entries");

        // 6. 26.1.2 Identifier round-trip (with and without getNamespace/getPath).
        for (int mode = 0; mode < 2; mode++) {
            HostNetPayloadBridge b26 = HostNetPayloadBridge.bind(
                    HostAbi.MC_26_1_2, mode == 0 ? sym26 : sym26Str, cl, null);
            check(b26 != null, "26.1.2 bridge bound mode=" + mode);
            Map<Object, Object> w26 = HostNetPayloadBridge.wrapVanillaCodecMap(
                    Collections.<Object, Object>emptyMap(), b26, new HostNetPayloadBridge.ChannelPredicate() {
                        @Override public boolean test(String channelId) { return "mymod:v26".equals(channelId); }
                    });
            CpCodec26 d26 = makeDispatcher26(w26, new CpFallback26() {
                @Override
                public CpCodec26 create(final CpId26 id) {
                    return new CpCodec26() {
                        @Override public void encode(Object buf, Object value) {}
                        @Override public Object decode(Object rawBuf) {
                            CpBuf26 buf = (CpBuf26) rawBuf;
                            buf.readBytes(new byte[buf.readableBytes()]);
                            return new CpDiscarded26(id);
                        }
                    };
                }
            });
            byte[] frame26 = HostCoreRuntime.encodeMarrowRawFrame(0xCAFEBABE12345678L, 42, sampleBody);
            CpCb26 p26 = (CpCb26) b26.wrapClientboundPacket("marrow:raw", frame26);
            CpBuf26 buf26 = new CpBuf26();
            d26.encode(buf26, p26.payload());
            buf26.flip();
            HostNetPayloadBridge.DecodedPayload dec26 = b26.unwrapPacket(new CpSb26((CpPayload26) d26.decode(buf26)));
            check(dec26 != null && Arrays.equals(frame26, dec26.data()), "26.1.2 raw round-trip mode=" + mode);

            CpSb26 p26Lazy = (CpSb26) b26.wrapServerboundPacket("mymod:v26", lazyData);
            CpBuf26 buf26Lazy = new CpBuf26();
            d26.encode(buf26Lazy, p26Lazy.payload());
            buf26Lazy.flip();
            HostNetPayloadBridge.DecodedPayload dec26Lazy =
                    b26.unwrapPacket(new CpCb26((CpPayload26) d26.decode(buf26Lazy)));
            check(dec26Lazy != null && Arrays.equals(lazyData, dec26Lazy.data()),
                    "26.1.2 lazy round-trip mode=" + mode);

            CpBuf26 buf26Unk = new CpBuf26();
            buf26Unk.writeId(CpId26.fromNamespaceAndPath("other", "drop"));
            buf26Unk.writeBytes(new byte[] { 9, 8, 7 });
            buf26Unk.flip();
            check(d26.decode(buf26Unk) instanceof CpDiscarded26, "26.1.2 unknown falls back to DiscardedPayload");
        }

        // 7. Bounded MAX_CHANNELS = 256 cap (vanilla entries excluded from cap; shared bridge across 2 maps).
        HostDiagRing capDiag = new HostDiagRing();
        HostNetPayloadBridge capBridge = HostNetPayloadBridge.bind(HostAbi.MC_1_21_1, sym21, cl, capDiag);
        check(capBridge != null, "cap bridge bound");
        Map<Object, Object> twentyVanilla = new LinkedHashMap<Object, Object>();
        for (int i = 0; i < 20; i++) {
            twentyVanilla.put(CpLoc21.ofPair("minecraft", "v_" + i), brandCodec21);
        }
        HostNetPayloadBridge.ChannelPredicate allowAll = new HostNetPayloadBridge.ChannelPredicate() {
            @Override public boolean test(String channelId) { return true; }
        };
        Map<Object, Object> capMap1 = HostNetPayloadBridge.wrapVanillaCodecMap(twentyVanilla, capBridge, allowAll);
        HostNetPayloadBridge.CustomPayloadCodecMap cmCap1 = (HostNetPayloadBridge.CustomPayloadCodecMap) capMap1;
        checkEq(20L, cmCap1.vanillaChannelCount(), "20 vanilla entries preserved");
        checkEq(3L, cmCap1.customChannelCount(), "3 eager custom channels");

        int remaining = HostNetPayloadBridge.MAX_CHANNELS - 3;
        Object firstLazy = null;
        Object lastLazy = null;
        for (int i = 0; i < remaining; i++) {
            Object c = capMap1.get(CpLoc21.ofPair("marrow", "cap_" + i));
            check(c instanceof CpCodec21, "cap channel " + i + " accepted");
            if (i == 0) firstLazy = c;
            if (i == remaining - 1) lastLazy = c;
        }
        checkEq(256L, cmCap1.customChannelCount(), "customChannelCount capped at 256");
        checkEq(276L, cmCap1.size(), "size is 20 vanilla + 256 custom");
        check(capMap1.get(CpLoc21.ofPair("marrow", "cap_overflow")) == null, "257th channel returns null");
        check(hasDiagCode(capDiag, HostNetPayloadBridge.DIAG_CHANNEL_LIMIT), "257th logs DIAG_CHANNEL_LIMIT");
        checkEq(256L, cmCap1.customChannelCount(), "customChannelCount stays 256 after overflow");
        check(capMap1.get(CpLoc21.ofPair("marrow", "cap_0")) == firstLazy, "cap_0 still intact at cap");
        check(capMap1.get(CpLoc21.ofPair("marrow", "cap_" + (remaining - 1))) == lastLazy, "last cap channel intact");
        check(capMap1.get(CpLoc21.ofPair("minecraft", "v_19")) == brandCodec21, "vanilla v_19 intact at cap");

        // Second map sharing the full bridge can still materialize already-cached channels, not a 257th.
        Map<Object, Object> capMap2 = HostNetPayloadBridge.wrapVanillaCodecMap(
                Collections.<Object, Object>emptyMap(), capBridge, allowAll);
        check(capMap2.get(CpLoc21.ofPair("marrow", "cap_0")) instanceof CpCodec21,
                "shared bridge exposes existing channel cap_0 in map2");
        check(capMap2.get(CpLoc21.ofPair("marrow", "cap_overflow_2")) == null,
                "shared bridge rejects 257th channel in map2");
        checkEq(256L, capBridge.cachedChannelCount(), "bridge cache stays 256 across shared maps");

        // Pre-staged overflow (> 256 staged channels) stops cleanly at 256.
        HostNetPayloadBridge stagedCapBridge = HostNetPayloadBridge.bind(HostAbi.MC_1_21_1, sym21, cl, null);
        check(stagedCapBridge != null, "staged cap bridge bound");
        List<String> manyStaged = new ArrayList<String>(300);
        for (int i = 0; i < 300; i++) {
            manyStaged.add("mymod:st_" + i);
        }
        HostNetPayloadBridge.CustomPayloadCodecMap cmStagedCap =
                (HostNetPayloadBridge.CustomPayloadCodecMap) HostNetPayloadBridge.wrapVanillaCodecMap(
                        Collections.<Object, Object>emptyMap(), stagedCapBridge, manyStaged, null);
        checkEq(256L, cmStagedCap.customChannelCount(), "staged overflow stops at 256");

        // 8. Concurrent thread-safety (same-channel race + 600-channel cap race, zero Thread.sleep).
        testCustomPayloadCodecMapConcurrency(sym21, cl);

        // 9. ClassLoader resolution (key-based and empty-map stack-based).
        CpChildFirstLoader keyLoader = new CpChildFirstLoader(cl, CpChildKeyProbe.class);
        Object childKey = keyLoader.loadClass(CpChildKeyProbe.class.getName()).getDeclaredConstructor().newInstance();
        check(HostNetPayloadBridge.resolveCodecMapClassLoader(
                Collections.singletonMap(childKey, new Object())) == keyLoader,
                "resolveCodecMapClassLoader returns first non-bootstrap key loader");
        HostNetPayloadBridge.CustomPayloadCodecMap cmLoader =
                (HostNetPayloadBridge.CustomPayloadCodecMap) HostNetPayloadBridge.wrapVanillaCodecMap(
                        Collections.singletonMap(childKey, new Object()), null, null);
        check(cmLoader.resolvedClassLoader() == keyLoader, "CustomPayloadCodecMap stores resolved loader");

        CpChildFirstLoader callerLoader = new CpChildFirstLoader(cl, CpChildCallerProbe.class);
        @SuppressWarnings("unchecked")
        Callable<ClassLoader> callerProbe = (Callable<ClassLoader>) callerLoader
                .loadClass(CpChildCallerProbe.class.getName()).getDeclaredConstructor().newInstance();
        check(callerProbe.call() == callerLoader,
                "resolveCodecMapClassLoader falls back to caller ClassLoader on empty map");
        check(HostNetPayloadBridge.resolveCodecMapClassLoader(null) != null,
                "resolveCodecMapClassLoader(null) returns non-null loader");

        // 10. Real local 1.21.1 and 26.1.2 CustomPacketPayload.codec signature & bytecode compatibility.
        testCustomPacketPayloadRealJarSignatures();
    }

    private static void testCustomPayloadCodecMapConcurrency(SymbolTable sym21, ClassLoader cl) throws Exception {
        final int threads = 8;
        final HostNetPayloadBridge raceBridge = HostNetPayloadBridge.bind(HostAbi.MC_1_21_1, sym21, cl, null);
        check(raceBridge != null, "race bridge bound");
        final Map<Object, Object> raceMap = HostNetPayloadBridge.wrapVanillaCodecMap(
                Collections.<Object, Object>emptyMap(), raceBridge, new HostNetPayloadBridge.ChannelPredicate() {
                    @Override public boolean test(String channelId) { return true; }
                });
        final HostNetPayloadBridge.CustomPayloadCodecMap cmRace =
                (HostNetPayloadBridge.CustomPayloadCodecMap) raceMap;

        // Same-channel race: all threads must observe the identical StreamCodec instance.
        final CpLoc21 sharedId = CpLoc21.ofPair("mymod", "shared_race");
        final Object[] observed = new Object[threads];
        final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
        final CountDownLatch ready1 = new CountDownLatch(threads);
        final CountDownLatch go1 = new CountDownLatch(1);
        final CountDownLatch done1 = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            final int idx = t;
            Thread th = new Thread(new Runnable() {
                @Override
                public void run() {
                    ready1.countDown();
                    try {
                        go1.await();
                        observed[idx] = raceMap.get(sharedId);
                    } catch (Throwable ex) {
                        err.compareAndSet(null, ex);
                    } finally {
                        done1.countDown();
                    }
                }
            }, "codec-map-same-" + t);
            th.setDaemon(true);
            th.start();
        }
        check(ready1.await(10L, TimeUnit.SECONDS), "same-channel threads ready");
        go1.countDown();
        check(done1.await(10L, TimeUnit.SECONDS), "same-channel threads done");
        check(err.get() == null, "same-channel race had no error: " + err.get());
        check(observed[0] instanceof CpCodec21, "same-channel race produced codec");
        for (int t = 1; t < threads; t++) {
            check(observed[t] == observed[0], "same-channel race returned identical codec to thread " + t);
        }
        checkEq(4L, cmRace.customChannelCount(), "same-channel race incremented count once");

        // 600-channel cap race across 8 threads.
        final int total = 600;
        final Object[] results = new Object[total];
        final CountDownLatch ready2 = new CountDownLatch(threads);
        final CountDownLatch go2 = new CountDownLatch(1);
        final CountDownLatch done2 = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            Thread th = new Thread(new Runnable() {
                @Override
                public void run() {
                    ready2.countDown();
                    try {
                        go2.await();
                        for (int i = tid; i < total; i += threads) {
                            results[i] = raceMap.get(CpLoc21.ofPair("race", "c_" + i));
                        }
                    } catch (Throwable ex) {
                        err.compareAndSet(null, ex);
                    } finally {
                        done2.countDown();
                    }
                }
            }, "codec-map-cap-" + t);
            th.setDaemon(true);
            th.start();
        }
        check(ready2.await(10L, TimeUnit.SECONDS), "cap-race threads ready");
        go2.countDown();
        check(done2.await(10L, TimeUnit.SECONDS), "cap-race threads done");
        check(err.get() == null, "cap race had no error: " + err.get());
        checkEq(256L, cmRace.customChannelCount(), "cap race customChannelCount is strictly 256");
        checkEq(256L, raceBridge.cachedChannelCount(), "cap race bridge cache is strictly 256");
        int nonNull = 0;
        for (int i = 0; i < total; i++) {
            Object now = raceMap.get(CpLoc21.ofPair("race", "c_" + i));
            check(results[i] == now, "cap race result consistent for race:c_" + i);
            if (results[i] != null) {
                nonNull++;
            }
        }
        checkEq(256 - 4, nonNull, "cap race accepted exactly 252 additional channels");
    }

    private static void assertThrowsUoe(String label, Runnable r) {
        try {
            r.run();
        } catch (UnsupportedOperationException expected) {
            return;
        }
        throw new AssertionError("FAIL: expected UnsupportedOperationException for " + label);
    }

    private static Path discoverPrismRoot() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isDirectory(p)) return p;
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            Path p = Paths.get(appData.trim(), "PrismLauncher");
            if (Files.isDirectory(p)) return p;
        }
        String home = System.getenv("HOME");
        if (home != null && !home.trim().isEmpty()) {
            Path h = Paths.get(home.trim());
            Path[] candidates = {
                h.resolve(".local").resolve("share").resolve("PrismLauncher"),
                h.resolve("Library").resolve("Application Support").resolve("PrismLauncher"),
                h.resolve("AppData").resolve("Roaming").resolve("PrismLauncher")
            };
            for (int i = 0; i < candidates.length; i++) {
                if (Files.isDirectory(candidates[i])) return candidates[i];
            }
        }
        return null;
    }

    private static void testCustomPacketPayloadRealJarSignatures() throws IOException {
        Path prism = discoverPrismRoot();
        if (prism == null) {
            System.out.println("[HostCoreRingTest] SKIP CustomPacketPayload real-JAR probe (PrismLauncher not found)");
            return;
        }
        Path libs = prism.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft");
        Path jar21 = libs.resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
        if (Files.isRegularFile(jar21)) {
            byte[] needle = "toUnmodifiableMap".getBytes(StandardCharsets.UTF_8);
            String foundIface = null;
            try (JarFile jf = new JarFile(jar21.toFile())) {
                Enumeration<JarEntry> entries = jf.entries();
                while (entries.hasMoreElements()) {
                    JarEntry je = entries.nextElement();
                    String name = je.getName();
                    if (!name.endsWith(".class") || name.indexOf('/') >= 0 || name.indexOf('$') >= 0
                            || je.getSize() <= 0 || je.getSize() > 8192) {
                        continue;
                    }
                    byte[] raw = readJarBytes(jf, je);
                    if (indexOfBytes(raw, needle) < 0) {
                        continue;
                    }
                    String candidate = name.substring(0, name.length() - 6);
                    if (verifyCustomPacketPayloadClass(jf, candidate, raw, false)) {
                        foundIface = candidate;
                        break;
                    }
                }
            }
            check(foundIface != null, "1.21.1 JAR contains CustomPacketPayload.codec matching expected bytecode");
            System.out.println("[HostCoreRingTest] verified 1.21.1 CustomPacketPayload.codec contract (" + foundIface + ")");
        }

        Path jar26 = libs.resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
        if (Files.isRegularFile(jar26)) {
            try (JarFile jf = new JarFile(jar26.toFile())) {
                String iface = HostNetPayloadBridge.MOJANG_CUSTOM_PACKET_PAYLOAD;
                JarEntry je = jf.getJarEntry(iface + ".class");
                check(je != null, "26.1.2 JAR contains CustomPacketPayload.class");
                byte[] raw = readJarBytes(jf, je);
                check(verifyCustomPacketPayloadClass(jf, iface, raw, true),
                        "26.1.2 JAR CustomPacketPayload.codec matches expected bytecode");
            }
            System.out.println("[HostCoreRingTest] verified 26.1.2 CustomPacketPayload.codec contract");
        }
    }

    private static boolean verifyCustomPacketPayloadClass(
            JarFile jf, String ifaceInternal, byte[] raw, boolean requireNamedCodec) throws IOException {
        MiniCp cp = MiniCp.parse(raw);
        // Require ACC_INTERFACE (0x0200).
        if ((cp.accessFlags & 0x0200) == 0) {
            return false;
        }
        String prefix = "(L" + ifaceInternal + "$";
        String mid = ";Ljava/util/List;)L";
        for (int i = 0; i < cp.methods.size(); i++) {
            MiniMethod m = cp.methods.get(i);
            // Require ACC_PUBLIC (0x0001) | ACC_STATIC (0x0008).
            if ((m.accessFlags & 0x0009) != 0x0009 || m.code == null) {
                continue;
            }
            if (requireNamedCodec && !"codec".equals(m.name)) {
                continue;
            }
            if (!m.desc.startsWith(prefix) || !m.desc.endsWith(";")) {
                continue;
            }
            int midIdx = m.desc.indexOf(mid);
            if (midIdx < 0) {
                continue;
            }
            String fbInternal = m.desc.substring(2, midIdx);
            String codecInternal = m.desc.substring(midIdx + mid.length(), m.desc.length() - 1);
            String innerInternal = ifaceInternal + "$1";
            if (!verifyCodecMethodBytecode(cp, m.code, fbInternal, innerInternal)) {
                continue;
            }
            JarEntry innerEntry = jf.getJarEntry(innerInternal + ".class");
            if (innerEntry == null) {
                return false;
            }
            MiniCp innerCp = MiniCp.parse(readJarBytes(jf, innerEntry));
            check(innerCp.interfaces.contains(codecInternal),
                    ifaceInternal + "$1 implements StreamCodec " + codecInternal);
            check(innerCp.hasFieldDesc("Ljava/util/Map;"),
                    ifaceInternal + "$1 stores java/util/Map field");
            String expectedCtorDesc = "(Ljava/util/Map;L" + fbInternal + ";)V";
            boolean hasCtor = false;
            for (int j = 0; j < innerCp.methods.size(); j++) {
                MiniMethod im = innerCp.methods.get(j);
                if ("<init>".equals(im.name) && expectedCtorDesc.equals(im.desc)) {
                    hasCtor = true;
                    break;
                }
            }
            check(hasCtor, ifaceInternal + "$1 has <init>" + expectedCtorDesc);
            check(innerCp.hasMemberRef(11, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;"),
                    ifaceInternal + "$1 invokes Map.get(Object)Object");
            check(innerCp.hasMemberRef(11, codecInternal, "encode", "(Ljava/lang/Object;Ljava/lang/Object;)V"),
                    ifaceInternal + "$1 invokes StreamCodec.encode");
            check(innerCp.hasMemberRef(11, codecInternal, "decode", "(Ljava/lang/Object;)Ljava/lang/Object;"),
                    ifaceInternal + "$1 invokes StreamCodec.decode");
            check(innerCp.hasFallbackCreateRef(fbInternal, codecInternal),
                    ifaceInternal + "$1 invokes FallbackProvider.create");
            return true;
        }
        return false;
    }

    private static boolean verifyCodecMethodBytecode(
            MiniCp cp, byte[] code, String fbInternal, String innerInternal) {
        boolean sawToUnmod = false;
        boolean sawCollectThenCheckcast = false;
        boolean sawInnerCtor = false;
        int pc = 0;
        while (pc < code.length) {
            int op = code[pc] & 0xFF;
            if (op == 0x2A || op == 0x2B || op == 0x2C || op == 0x4D || op == 0x59 || op == 0xB0) {
                pc += 1;
            } else if (op == 0xB8) { // invokestatic
                int idx = u2(code, pc + 1);
                if ("java/util/stream/Collectors.toUnmodifiableMap:(Ljava/util/function/Function;Ljava/util/function/Function;)Ljava/util/stream/Collector;"
                        .equals(cp.memberRef(10, idx))) {
                    sawToUnmod = true;
                }
                pc += 3;
            } else if (op == 0xB9) { // invokeinterface
                int idx = u2(code, pc + 1);
                if ("java/util/stream/Stream.collect:(Ljava/util/stream/Collector;)Ljava/lang/Object;"
                        .equals(cp.memberRef(11, idx))
                        && pc + 7 < code.length && (code[pc + 5] & 0xFF) == 0xC0) {
                    int castIdx = u2(code, pc + 6);
                    if ("java/util/Map".equals(cp.className(castIdx))) {
                        sawCollectThenCheckcast = true;
                    }
                }
                pc += 5;
            } else if (op == 0xBA) { // invokedynamic
                pc += 5;
            } else if (op == 0xBB || op == 0xC0) { // new, checkcast
                pc += 3;
            } else if (op == 0xB7) { // invokespecial
                int idx = u2(code, pc + 1);
                String expected = innerInternal + ".<init>:(Ljava/util/Map;L" + fbInternal + ";)V";
                if (expected.equals(cp.memberRef(10, idx))) {
                    sawInnerCtor = true;
                }
                pc += 3;
            } else {
                return false;
            }
        }
        return sawToUnmod && sawCollectThenCheckcast && sawInnerCtor;
    }

    private static int u2(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static final class MiniMethod {
        final int accessFlags;
        final String name;
        final String desc;
        final byte[] code;

        MiniMethod(int accessFlags, String name, String desc, byte[] code) {
            this.accessFlags = accessFlags;
            this.name = name;
            this.desc = desc;
            this.code = code;
        }
    }

    private static final class MiniCp {
        final int[] tags;
        final String[] utf8;
        final int[] refA;
        final int[] refB;
        int accessFlags;
        final List<String> interfaces = new ArrayList<String>();
        final List<String> fieldDescs = new ArrayList<String>();
        final List<MiniMethod> methods = new ArrayList<MiniMethod>();

        MiniCp(int count) {
            this.tags = new int[count];
            this.utf8 = new String[count];
            this.refA = new int[count];
            this.refB = new int[count];
        }

        String className(int idx) {
            return idx > 0 && idx < tags.length && tags[idx] == 7 ? utf8[refA[idx]] : null;
        }

        String memberRef(int expectedTag, int idx) {
            if (idx <= 0 || idx >= tags.length || tags[idx] != expectedTag) return null;
            String owner = className(refA[idx]);
            int nat = refB[idx];
            if (owner == null || nat <= 0 || nat >= tags.length || tags[nat] != 12) return null;
            return owner + "." + utf8[refA[nat]] + ":" + utf8[refB[nat]];
        }

        boolean hasFieldDesc(String desc) {
            return fieldDescs.contains(desc);
        }

        boolean hasMemberRef(int tag, String owner, String name, String desc) {
            String target = owner + "." + name + ":" + desc;
            for (int i = 1; i < tags.length; i++) {
                if (tags[i] == tag && target.equals(memberRef(tag, i))) return true;
            }
            return false;
        }

        boolean hasFallbackCreateRef(String fbOwner, String codecInternal) {
            String suffix = ")L" + codecInternal + ";";
            String head = fbOwner + ".create:(L";
            for (int i = 1; i < tags.length; i++) {
                if (tags[i] == 11) {
                    String s = memberRef(11, i);
                    if (s != null && s.startsWith(head) && s.endsWith(suffix)) return true;
                }
            }
            return false;
        }

        static MiniCp parse(byte[] raw) throws IOException {
            DataInputStream in = new DataInputStream(new BufferedInputStream(new ByteArrayInputStream(raw)));
            if (in.readInt() != 0xCAFEBABE) throw new IOException("bad classfile magic");
            in.readUnsignedShort();
            in.readUnsignedShort();
            int cpCount = in.readUnsignedShort();
            MiniCp cp = new MiniCp(cpCount);
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readUnsignedByte();
                cp.tags[i] = tag;
                switch (tag) {
                    case 1: cp.utf8[i] = in.readUTF(); break;
                    case 7: case 8: case 16: case 19: case 20:
                        cp.refA[i] = in.readUnsignedShort(); break;
                    case 9: case 10: case 11: case 12:
                        cp.refA[i] = in.readUnsignedShort();
                        cp.refB[i] = in.readUnsignedShort(); break;
                    case 3: case 4: case 17: case 18:
                        skipBytesFully(in, 4); break;
                    case 5: case 6:
                        skipBytesFully(in, 8); i++; break;
                    case 15:
                        skipBytesFully(in, 3); break;
                    default:
                        throw new IOException("unsupported cp tag " + tag);
                }
            }
            cp.accessFlags = in.readUnsignedShort();
            in.readUnsignedShort(); // this_class
            in.readUnsignedShort(); // super_class
            int ifCount = in.readUnsignedShort();
            for (int i = 0; i < ifCount; i++) {
                cp.interfaces.add(cp.className(in.readUnsignedShort()));
            }
            int fCount = in.readUnsignedShort();
            for (int i = 0; i < fCount; i++) {
                in.readUnsignedShort();
                in.readUnsignedShort();
                cp.fieldDescs.add(cp.utf8[in.readUnsignedShort()]);
                int ac = in.readUnsignedShort();
                for (int a = 0; a < ac; a++) {
                    in.readUnsignedShort();
                    skipBytesFully(in, in.readInt());
                }
            }
            int mCount = in.readUnsignedShort();
            for (int i = 0; i < mCount; i++) {
                int acc = in.readUnsignedShort();
                String name = cp.utf8[in.readUnsignedShort()];
                String desc = cp.utf8[in.readUnsignedShort()];
                int ac = in.readUnsignedShort();
                byte[] code = null;
                for (int a = 0; a < ac; a++) {
                    String aName = cp.utf8[in.readUnsignedShort()];
                    int aLen = in.readInt();
                    if ("Code".equals(aName)) {
                        in.readUnsignedShort(); // max_stack
                        in.readUnsignedShort(); // max_locals
                        int codeLen = in.readInt();
                        code = new byte[codeLen];
                        in.readFully(code);
                        skipBytesFully(in, aLen - 8 - codeLen);
                    } else {
                        skipBytesFully(in, aLen);
                    }
                }
                cp.methods.add(new MiniMethod(acc, name, desc, code));
            }
            return cp;
        }
    }

    private static void skipBytesFully(DataInputStream in, int n) throws IOException {
        int rem = n;
        while (rem > 0) {
            int s = in.skipBytes(rem);
            if (s <= 0) {
                if (in.read() < 0) throw new IOException("unexpected EOF");
                rem--;
            } else {
                rem -= s;
            }
        }
    }

    private static byte[] readJarBytes(JarFile jf, JarEntry je) throws IOException {
        try (InputStream in = jf.getInputStream(je)) {
            return readAllStreamBytes(in);
        }
    }

    private static byte[] readAllStreamBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static int indexOfBytes(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static String repeatChar(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static String repeatHex(int count) {
        final char[] hex = "0123456789abcdef".toCharArray();
        char[] chars = new char[count];
        for (int i = 0; i < count; i++) {
            chars[i] = hex[i & 15];
        }
        return new String(chars);
    }

    private static void checkIae(String label, Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("FAIL: expected IllegalArgumentException for " + label);
    }

    private static void checkIse(String label, Runnable r) {
        try {
            r.run();
        } catch (IllegalStateException expected) {
            return;
        } catch (RuntimeException other) {
            throw new AssertionError("FAIL: expected IllegalStateException for " + label + " but got " + other, other);
        }
        throw new AssertionError("FAIL: expected IllegalStateException for " + label);
    }

    private static void checkOob(String label, Runnable r) {
        try {
            r.run();
        } catch (IndexOutOfBoundsException expected) {
            return;
        }
        throw new AssertionError("FAIL: expected IndexOutOfBoundsException for " + label);
    }

    private static class InterceptingOffHeapRegion implements OffHeapRegion {
        /** Every access in order, as "acquire|release|read|write offset". */
        final List<String> trace = new ArrayList<String>();
        private final OffHeapRegion delegate;
        private final List<Long> acquireOffsets = new ArrayList<Long>();
        private final Map<Integer, Runnable> afterAcquireAtCall = new HashMap<Integer, Runnable>();
        private int acquireCount;

        InterceptingOffHeapRegion(OffHeapRegion delegate) {
            this.delegate = delegate;
        }

        void resetTrace() {
            trace.clear();
            acquireOffsets.clear();
            afterAcquireAtCall.clear();
            acquireCount = 0;
        }

        void afterAcquire(int callIndex, Runnable action) {
            afterAcquireAtCall.put(Integer.valueOf(callIndex), action);
        }

        List<Long> acquireOffsets() {
            return acquireOffsets;
        }

        @Override public long address() { return delegate.address(); }
        @Override public long byteSize() { return delegate.byteSize(); }
        @Override public byte getByte(long offset) { trace.add("read " + offset); return delegate.getByte(offset); }
        @Override public short getShort(long offset) { trace.add("read " + offset); return delegate.getShort(offset); }
        @Override public int getInt(long offset) { trace.add("read " + offset); return delegate.getInt(offset); }
        @Override public long getLong(long offset) { trace.add("read " + offset); return delegate.getLong(offset); }
        @Override public float getFloat(long offset) { trace.add("read " + offset); return delegate.getFloat(offset); }
        @Override public double getDouble(long offset) { trace.add("read " + offset); return delegate.getDouble(offset); }
        @Override public void putByte(long offset, byte value) { trace.add("write " + offset); delegate.putByte(offset, value); }
        @Override public void putShort(long offset, short value) { trace.add("write " + offset); delegate.putShort(offset, value); }
        @Override public void putInt(long offset, int value) { trace.add("write " + offset); delegate.putInt(offset, value); }
        @Override public void putLong(long offset, long value) { trace.add("write " + offset); delegate.putLong(offset, value); }
        @Override public void putFloat(long offset, float value) { trace.add("write " + offset); delegate.putFloat(offset, value); }
        @Override public void putDouble(long offset, double value) { trace.add("write " + offset); delegate.putDouble(offset, value); }
        @Override public void getBytes(long offset, byte[] dst, int dstOff, int len) { trace.add("read " + offset); delegate.getBytes(offset, dst, dstOff, len); }
        @Override public void putBytes(long offset, byte[] src, int srcOff, int len) { trace.add("write " + offset); delegate.putBytes(offset, src, srcOff, len); }
        @Override public void storeLongRelease(long offset, long value) { trace.add("release " + offset); delegate.storeLongRelease(offset, value); }
        @Override public void fillZero(long offset, long len) { trace.add("write " + offset); delegate.fillZero(offset, len); }

        @Override
        public long loadLongAcquire(long offset) {
            trace.add("acquire " + offset);
            int idx = acquireCount++;
            acquireOffsets.add(Long.valueOf(offset));
            long val = delegate.loadLongAcquire(offset);
            Runnable hook = afterAcquireAtCall.remove(Integer.valueOf(idx));
            if (hook != null) {
                hook.run();
            }
            return val;
        }
    }

    private static void testChunkIngestUsedBytesConcurrentSnapshot(NativeBackend backend) {
        boolean threwNpe = false;
        try {
            ChunkIngestBridge.usedBytes(null);
        } catch (NullPointerException expected) {
            threwNpe = true;
        }
        check(threwNpe, "ChunkIngestBridge.usedBytes(null) throws NullPointerException");

        final OffHeapRegion raw = ChunkIngestBridge.allocateRing(backend, 128L);
        final ChunkIngestBridge.SectionRecord scratch = ChunkIngestBridge.SectionRecord.preallocated();
        InterceptingOffHeapRegion spy = new InterceptingOffHeapRegion(raw);
        Long tailOff = Long.valueOf(ChunkIngestBridge.RING_OFF_TAIL);
        Long headOff = Long.valueOf(ChunkIngestBridge.RING_OFF_HEAD);

        // 1. Empty ring: single tail-head-tail pass returns 0.
        checkEq(0L, ChunkIngestBridge.usedBytes(spy), "usedBytes on empty ring == 0");
        checkEq(Arrays.asList(tailOff, headOff, tailOff), spy.acquireOffsets(),
            "usedBytes reads tail, head, tail with acquire ordering");

        // 2. Race between head load (0) and second tail load: publish + drain 32 B must retry and return 0, never -32.
        spy.resetTrace();
        spy.afterAcquire(1, new Runnable() {
            @Override
            public void run() {
                check(ChunkIngestBridge.writeUnloadSection(raw, 0, 1, 2, 3, 1), "inject publish 32 B");
                check(ChunkIngestBridge.readSection(raw, scratch), "inject drain 32 B");
            }
        });
        checkEq(0L, ChunkIngestBridge.usedBytes(spy), "usedBytes retries when tail advances and returns 0");
        checkEq(Arrays.asList(tailOff, headOff, tailOff, tailOff, headOff, tailOff), spy.acquireOffsets(),
            "usedBytes performs exactly one retry after single tail change");

        // 3. Producer publishes between first tail and head without consumer draining: consistent 32 B on first pass.
        spy.resetTrace();
        spy.afterAcquire(0, new Runnable() {
            @Override
            public void run() {
                check(ChunkIngestBridge.writeUnloadSection(raw, 0, 4, 5, 6, 2), "inject publish without drain");
            }
        });
        checkEq(32L, ChunkIngestBridge.usedBytes(spy), "usedBytes returns 32 B when head advances while tail is stable");
        checkEq(Arrays.asList(tailOff, headOff, tailOff), spy.acquireOffsets(),
            "usedBytes does not retry when only head advances");

        // 4. Multiple consecutive tail advances before stabilizing with 1 unread 32 B record remaining.
        check(ChunkIngestBridge.readSection(raw, scratch), "drain prior record before multi-race");
        spy.resetTrace();
        for (int attempt = 0; attempt < 3; attempt++) {
            final int gen = 10 + attempt;
            final boolean leaveQueued = (attempt == 2);
            spy.afterAcquire(attempt * 3 + 1, new Runnable() {
                @Override
                public void run() {
                    check(ChunkIngestBridge.writeUnloadSection(raw, 0, gen, 0, 0, gen), "multi-race publish");
                    check(ChunkIngestBridge.readSection(raw, scratch), "multi-race drain");
                    if (leaveQueued) {
                        check(ChunkIngestBridge.writeUnloadSection(raw, 0, gen, 1, 0, gen + 1), "multi-race trailing publish");
                    }
                }
            });
        }
        long usedMulti = ChunkIngestBridge.usedBytes(spy);
        checkEq(32L, usedMulti, "usedBytes retries across multiple tail advances and settles on 32 B");
        checkEq(12, spy.acquireOffsets().size(), "usedBytes executed 4 tail-head-tail passes (3 retries)");

        // 5. Unsigned 64-bit cursor wraparound across 0xFFFFFFFFFFFFFFFFL remains positive.
        ChunkIngestBridge.resetRing(raw);
        raw.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, -16L);
        raw.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 16L);
        checkEq(32L, ChunkIngestBridge.usedBytes(raw), "usedBytes across unsigned 64-bit wraparound == 32");
    }

    private static void testPacketArenaSeamlessWrap(NativeBackend allocator) {
        Path gameDir = Paths.get(System.getProperty("java.io.tmpdir", ".")).resolve("marrow-pkt-wrap-test");
        StubBoundBackend backend = new StubBoundBackend(allocator);
        HostCoreRuntime rt = new HostCoreRuntime(backend, gameDir, HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rt.init(0L), "pkt wrap runtime init");
            OffHeapRegion arena = rt.packetArena();
            check(arena != null, "packetArena allocated");
            final long dataBytes = HostAbi.PACKET_RING_DATA_BYTES;
            final int maxPayload = (int) HostAbi.PACKET_MAX_PAYLOAD_BYTES;

            byte[] p20k = new byte[20_000];
            Arrays.fill(p20k, (byte) 0x07);
            byte[] p100k = new byte[100_000];
            byte[] pMax = new byte[maxPayload];
            for (int i = 0; i < maxPayload; i++) {
                byte b = (byte) ((i * 53) ^ (i >>> 8) ^ 0xA5);
                pMax[i] = b;
                if (i < p100k.length) {
                    p100k[i] = (byte) (b ^ 0x3C);
                }
            }

            long[] meta = new long[3];
            long[] starts = new long[] { 8L, 40_032L, 65_408L, dataBytes - 8L, dataBytes * 2L + 8L };
            String chan = "ring_repro:x";
            long chanHash = Xxh64.hash(chan);

            // 1. Issue #27 repro on both C2S and S2C halves: 2 x 20,000 B -> w == r == 40,032, then 100 KB and max.
            for (int dir = 0; dir < 2; dir++) {
                boolean s2c = (dir == 1);
                long halfOff = s2c ? HostAbi.PACKET_S2C_OFF : HostAbi.PACKET_C2S_OFF;
                for (int k = 0; k < 2; k++) {
                    boolean pushed = s2c
                        ? rt.sendNetS2c(1L, chan, p20k)
                        : rt.pushNetC2s(1L, chan, p20k, 0, p20k.length);
                    check(pushed, "20k push k=" + k + " s2c=" + s2c);
                    byte[] got = rt.popAnyPacketArena(s2c, meta);
                    check(got != null && got.length == p20k.length, "20k pop k=" + k + " s2c=" + s2c);
                }
                checkEq(40_032L, arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF), "w after 2x20k s2c=" + s2c);
                checkEq(40_032L, arena.loadLongAcquire(halfOff + HostAbi.RING_READ_OFF), "r after 2x20k s2c=" + s2c);

                for (int rep = 0; rep < 4; rep++) {
                    boolean pushed = s2c
                        ? rt.sendNetS2c(rep, chan, p100k)
                        : rt.pushNetC2s(rep, chan, p100k, 0, p100k.length);
                    check(pushed, "100k push rep=" + rep + " s2c=" + s2c);
                    check(rt.peekPacketArenaMeta(s2c, meta), "100k peek rep=" + rep + " s2c=" + s2c);
                    checkEq(chanHash, meta[2], "100k peek hash");
                    checkEq(100_000L, meta[1], "100k peek len");
                    byte[] got = rt.popAnyPacketArena(s2c, meta);
                    check(Arrays.equals(p100k, got), "100k payload exact rep=" + rep + " s2c=" + s2c);
                }

                // 2. Exact 130,800 B max payload from non-zero drained cursors including split header at 130,808.
                for (int si = 0; si < starts.length; si++) {
                    long st = starts[si];
                    arena.storeLongRelease(halfOff + HostAbi.RING_WRITE_OFF, st);
                    arena.storeLongRelease(halfOff + HostAbi.RING_READ_OFF, st);
                    boolean pushed = s2c
                        ? rt.sendNetS2c(si + 10L, chan, pMax)
                        : rt.pushNetC2s(si + 10L, chan, pMax, 0, pMax.length);
                    check(pushed, "max push st=" + st + " s2c=" + s2c);
                    checkEq(st + dataBytes, arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF), "max w st=" + st);
                    boolean extra = s2c
                        ? rt.sendNetS2c(0L, chan, new byte[0])
                        : rt.pushNetC2s(0L, chan, new byte[0], 0, 0);
                    check(!extra, "full ring rejects empty packet st=" + st + " s2c=" + s2c);
                    byte[] got = rt.popAnyPacketArena(s2c, meta);
                    check(Arrays.equals(pMax, got), "max payload exact st=" + st + " s2c=" + s2c);
                    checkEq(st + dataBytes, arena.loadLongAcquire(halfOff + HostAbi.RING_READ_OFF), "max r st=" + st);
                }
            }

            // 3. Split 16-byte header at 130,808 raw layout and trailing zero-padding.
            long c2s = HostAbi.PACKET_C2S_OFF;
            long dataBase = c2s + HostAbi.RING_DATA_OFF;
            long tail8 = dataBytes - 8L;
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, tail8);
            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, tail8);
            arena.putLong(dataBase + 8L, 0xDDDD_DDDD_DDDD_DDDDL);
            byte[] five = new byte[] { 11, 22, 33, 44, 55 };
            check(rt.pushNetC2s(77L, chan, five, 0, five.length), "split header push");
            checkEq(chanHash, arena.getLong(dataBase + tail8), "split header chanHash at tail8");
            checkEq(77, arena.getInt(dataBase), "split header sender at 0");
            checkEq(5, arena.getInt(dataBase + 4L), "split header len at 4");
            checkEq((byte) 0, arena.getByte(dataBase + 13L), "split header pad byte 13 zeroed");
            checkEq((byte) 0, arena.getByte(dataBase + 15L), "split header pad byte 15 zeroed");
            checkEq(tail8 + 24L, arena.loadLongAcquire(c2s + HostAbi.RING_WRITE_OFF), "split header w");
            check(rt.peekPacketArenaMeta(false, meta), "split header peek");
            checkEq(77L, meta[0], "split header peek sender");
            checkEq(5L, meta[1], "split header peek len");
            checkEq(chanHash, meta[2], "split header peek chanHash");
            check(Arrays.equals(five, rt.popAnyPacketArena(false, meta)), "split header pop");

            // 4. Corrupt cursors, u64 overflow near -1L, and legacy PACKET_WRAP_LEN rejected without advancing r.
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, -16L);
            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, -16L);
            check(!rt.pushNetC2s(1L, chan, new byte[0], 0, 0), "u64 overflow rejected at -16L");
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, -24L);
            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, -24L);
            check(rt.pushNetC2s(1L, chan, new byte[0], 0, 0), "u64 exact push at -24L");
            checkEq(-8L, arena.loadLongAcquire(c2s + HostAbi.RING_WRITE_OFF), "u64 w == -8L");
            byte[] emptyGot = rt.popAnyPacketArena(false, meta);
            check(emptyGot != null && emptyGot.length == 0, "u64 pop at -24L");
            checkEq(-8L, arena.loadLongAcquire(c2s + HostAbi.RING_READ_OFF), "u64 r == -8L");

            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, 16L);
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, 8L);
            check(!rt.pushNetC2s(1L, chan, new byte[0], 0, 0), "reversed cursors reject push");
            check(!rt.peekPacketArenaMeta(false, meta), "reversed cursors reject peek");

            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, 1L);
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, 17L);
            check(!rt.pushNetC2s(1L, chan, new byte[0], 0, 0), "misaligned cursors reject push");
            check(!rt.peekPacketArenaMeta(false, meta), "misaligned cursors reject peek");

            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, 0L);
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, 16L);
            arena.putInt(dataBase + 12L, HostAbi.PACKET_WRAP_LEN);
            check(!rt.peekPacketArenaMeta(false, meta), "PACKET_WRAP_LEN rejected as oversized");
            checkEq(0L, arena.loadLongAcquire(c2s + HostAbi.RING_READ_OFF), "r unchanged on PACKET_WRAP_LEN");

            // 5. Full 130,800 B marrow:raw encode/decode frame (130,816 B wire) into wrapped ring.
            arena.storeLongRelease(c2s + HostAbi.RING_READ_OFF, 40_032L);
            arena.storeLongRelease(c2s + HostAbi.RING_WRITE_OFF, 40_032L);
            byte[] fullFrame = HostCoreRuntime.encodeMarrowRawFrame(chanHash, 99, pMax);
            check(fullFrame != null && fullFrame.length == maxPayload + (int) HostAbi.PACKET_HEADER_BYTES,
                "encodeMarrowRawFrame accepts full 130,800 B body");
            check(HostCoreRuntime.encodeMarrowRawFrame(chanHash, 99, new byte[maxPayload + 1]) == null,
                "encodeMarrowRawFrame rejects 130,801 B body");
            check(rt.decodeAndEnqueueRemotePayload(false, 42L, HostCoreRuntime.CHANNEL_MARROW_RAW, fullFrame),
                "decodeAndEnqueueRemotePayload accepts full 130,816 B marrow:raw frame at 40,032");
            byte[] decodedMax = rt.popAnyPacketArena(false, meta);
            check(Arrays.equals(pMax, decodedMax), "decoded max marrow:raw body exact across wrap");
            checkEq(42L, meta[0], "decoded max marrow:raw sender authoritative");
        } finally {
            rt.shutdown();
        }
    }

    private static void checkEq(Object exp, Object got, String msg) {
        if (exp == null ? got != null : !exp.equals(got)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + exp + " got=" + got + ")");
        }
    }
}
