package com.marrow.mc264.bloodstream;

import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.GpuDevice;
import java.util.Arrays;
import java.util.OptionalLong;

/**
 * 4-frame ring-buffered GPU timestamp profiler publishing {@code bloodstream.gpu_stats} at ~10 Hz.
 *
 * <p>Uses non-blocking {@link GpuQueryPool#getValues(int, int)} readback and never overwrites a
 * slot whose previous queries are still in flight (required because Vulkan's
 * {@code writeTimestamp} calls {@code vkResetQueryPool} on the host before recording).
 * Gracefully outputs {@code -1} when timestamps are unavailable (for example Metal 3).
 */
final class BloodstreamProfiler implements AutoCloseable {
    static final String CFG_GPU_STATS = "bloodstream.gpu_stats";

    static final int TS_START = 0;
    static final int TS_AFTER_SHADOW = 1;
    static final int TS_AFTER_GBUF = 2;
    static final int TS_AFTER_SKY = 3;
    static final int TS_AFTER_GI = 4;
    static final int TS_AFTER_VOL = 5;
    static final int TS_AFTER_DEFERRED = 6;
    static final int TS_AFTER_TRANS = 7;
    static final int TS_AFTER_TAA = 8;
    static final int TS_AFTER_BLOOM = 9;
    static final int TS_AFTER_STYLE = 10;
    static final int TS_AFTER_FINAL = 11;
    static final int TS_END = 12;
    static final int TS_COUNT = 13;

    private static final int RING_SIZE = 4;
    private static final long SAMPLE_INTERVAL_NS = 50_000_000L; // 50 ms (~20 Hz; avoids 13 ALL_COMMANDS timestamps/frame)
    private static final long PUBLISH_INTERVAL_NS = 100_000_000L; // 100 ms (~10 Hz)

    private GpuQueryPool pool;
    private boolean initAttempted;
    private boolean supported;
    private double periodNs;

    private final boolean[] slotPending = new boolean[RING_SIZE];
    private final boolean[] slotTotalOnly = new boolean[RING_SIZE];
    private final long[] lastUs = new long[12]; // total, shadow, gbuf, sky, gi, vol, deferred, trans, taa, bloom, style, final
    private final StringBuilder sb = new StringBuilder(160);

    private int ringCursor;
    private int activeSlot = -1;
    private long lastSampleNs;
    private long lastPublishNs;
    private long lastSwapUs;
    private long frameSeq;

    BloodstreamProfiler() {
        Arrays.fill(lastUs, -1L);
    }

    void beginFrame(GpuDevice device, CommandEncoder encoder) {
        frameSeq++;
        activeSlot = -1;
        if (!initAttempted) {
            initAttempted = true;
            float period = device.getDeviceInfo().timestampPeriod();
            if (period > 0.0f && Float.isFinite(period)) {
                try {
                    pool = device.createTimestampQueryPool(RING_SIZE * TS_COUNT);
                    periodNs = period;
                    supported = pool != null;
                } catch (RuntimeException ex) {
                    supported = false;
                    pool = null;
                    System.err.println("[bloodstream] GPU timestamp queries unavailable: " + ex.getMessage());
                }
            } else {
                supported = false;
            }
        }
        if (!supported || pool == null) {
            return;
        }

        long now = System.nanoTime();
        if (lastSampleNs != 0L && now - lastSampleNs < SAMPLE_INTERVAL_NS) {
            return;
        }
        lastSampleNs = now;
        // Drain any completed pending slots before opening a new timestamped frame.
        for (int i = 0; i < RING_SIZE; i++) {
            int s = (ringCursor + i) & (RING_SIZE - 1);
            if (slotPending[s] && tryReadSlot(s)) {
                slotPending[s] = false;
            }
            if (!supported) {
                return;
            }
        }
        int slot = ringCursor;
        if (slotPending[slot]) {
            // Slot is still in flight on the GPU (or backend is a no-op like Metal 3); skip reusing it.
            return;
        }
        ringCursor = (ringCursor + 1) & (RING_SIZE - 1);
        activeSlot = slot;
        mark(encoder, TS_START);
    }

    void mark(CommandEncoder encoder, int index) {
        if (!supported || activeSlot < 0 || pool == null || index < 0 || index >= TS_COUNT) {
            return;
        }
        try {
            encoder.writeTimestamp(pool, activeSlot * TS_COUNT + index);
        } catch (RuntimeException ex) {
            supported = false;
            activeSlot = -1;
            Arrays.fill(lastUs, -1L);
            System.err.println("[bloodstream] Disabling GPU timestamp queries after error: " + ex.getMessage());
        }
    }

    void recordSwapUs(long swapUs) {
        if (swapUs >= 0L) {
            this.lastSwapUs = swapUs;
        }
    }

    void endFrame(
        CommandEncoder encoder,
        HostCoreRuntime runtime,
        int shadowSections,
        int shadowDraws,
        int emitters
    ) {
        if (activeSlot >= 0) {
            mark(encoder, TS_END);
            if (activeSlot >= 0) {
                slotTotalOnly[activeSlot] = false;
                slotPending[activeSlot] = true;
            }
            activeSlot = -1;
        }
        long now = System.nanoTime();
        if (runtime != null && now - lastPublishNs >= PUBLISH_INTERVAL_NS) {
            lastPublishNs = now;
            publish(runtime, shadowSections, shadowDraws, emitters);
        }
    }

    /** Ends a 2-timestamp (start/end total-only) external {@code .zip} shaderpack frame. */
    void endZipFrame(
        CommandEncoder encoder,
        HostCoreRuntime runtime,
        int shadowSections,
        int shadowDraws,
        boolean forcePublish
    ) {
        if (activeSlot >= 0) {
            mark(encoder, TS_AFTER_SHADOW);
            if (activeSlot >= 0) {
                slotTotalOnly[activeSlot] = true;
                slotPending[activeSlot] = true;
            }
            activeSlot = -1;
        }
        long now = System.nanoTime();
        if (runtime != null && (forcePublish || now - lastPublishNs >= PUBLISH_INTERVAL_NS)) {
            lastPublishNs = now;
            publish(runtime, shadowSections, shadowDraws, 0);
        }
    }

    void publishError(HostCoreRuntime runtime) {
        if (runtime == null) {
            return;
        }
        Arrays.fill(lastUs, -1L);
        publish(runtime, 0, 0, 0);
    }

    private boolean tryReadSlot(int slot) {
        try {
            if (slotTotalOnly[slot]) {
                OptionalLong[] pair = pool.getValues(slot * TS_COUNT, 2);
                if (pair == null || pair.length < 2 || pair[0] == null || pair[0].isEmpty()
                    || pair[1] == null || pair[1].isEmpty()) {
                    return false;
                }
                Arrays.fill(lastUs, -1L);
                lastUs[0] = deltaUs(pair[0].getAsLong(), pair[1].getAsLong());
                return true;
            }
            OptionalLong[] vals = pool.getValues(slot * TS_COUNT, TS_COUNT);
            if (vals == null || vals.length < TS_COUNT) {
                return false;
            }
            for (int i = 0; i < TS_COUNT; i++) {
                if (vals[i] == null || vals[i].isEmpty()) {
                    return false;
                }
            }
            long t0 = vals[TS_START].getAsLong();
            long tEnd = vals[TS_END].getAsLong();
            lastUs[0] = deltaUs(t0, tEnd);
            lastUs[1] = deltaUs(t0, vals[TS_AFTER_SHADOW].getAsLong());
            lastUs[2] = deltaUs(vals[TS_AFTER_SHADOW].getAsLong(), vals[TS_AFTER_GBUF].getAsLong());
            lastUs[3] = deltaUs(vals[TS_AFTER_GBUF].getAsLong(), vals[TS_AFTER_SKY].getAsLong());
            lastUs[4] = deltaUs(vals[TS_AFTER_SKY].getAsLong(), vals[TS_AFTER_GI].getAsLong());
            lastUs[5] = deltaUs(vals[TS_AFTER_GI].getAsLong(), vals[TS_AFTER_VOL].getAsLong());
            lastUs[6] = deltaUs(vals[TS_AFTER_VOL].getAsLong(), vals[TS_AFTER_DEFERRED].getAsLong());
            lastUs[7] = deltaUs(vals[TS_AFTER_DEFERRED].getAsLong(), vals[TS_AFTER_TRANS].getAsLong());
            lastUs[8] = deltaUs(vals[TS_AFTER_TRANS].getAsLong(), vals[TS_AFTER_TAA].getAsLong());
            lastUs[9] = deltaUs(vals[TS_AFTER_TAA].getAsLong(), vals[TS_AFTER_BLOOM].getAsLong());
            lastUs[10] = deltaUs(vals[TS_AFTER_BLOOM].getAsLong(), vals[TS_AFTER_STYLE].getAsLong());
            lastUs[11] = deltaUs(vals[TS_AFTER_STYLE].getAsLong(), vals[TS_AFTER_FINAL].getAsLong());
            return true;
        } catch (RuntimeException ex) {
            supported = false;
            Arrays.fill(lastUs, -1L);
            System.err.println("[bloodstream] Failed reading GPU timestamp queries: " + ex.getMessage());
            return false;
        }
    }

    private long deltaUs(long a, long b) {
        if (Long.compareUnsigned(b, a) < 0) {
            return 0L;
        }
        long diff = b - a;
        if (diff < 0L) {
            return 0L;
        }
        double ns = (double) diff * periodNs;
        if (!Double.isFinite(ns) || ns < 0.0) {
            return -1L;
        }
        return Math.round(ns * 0.001);
    }

    private void publish(HostCoreRuntime runtime, int shadowSections, int shadowDraws, int emitters) {
        sb.setLength(0);
        for (int i = 0; i < 12; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(lastUs[i]);
        }
        sb.append(',').append(shadowSections);
        sb.append(',').append(shadowDraws);
        sb.append(',').append(emitters);
        sb.append(',').append(lastSwapUs);
        sb.append(',').append(frameSeq);
        runtime.setConfig(CFG_GPU_STATS, sb.toString());
    }

    @Override
    public void close() {
        if (pool != null) {
            pool.close();
            pool = null;
        }
        supported = false;
        initAttempted = false;
        ringCursor = 0;
        activeSlot = -1;
        lastSampleNs = 0L;
        lastPublishNs = 0L;
        Arrays.fill(slotPending, false);
        Arrays.fill(slotTotalOnly, false);
        Arrays.fill(lastUs, -1L);
    }
}