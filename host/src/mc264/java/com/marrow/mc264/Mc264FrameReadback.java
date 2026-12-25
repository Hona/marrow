package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;

/**
 * Client-only, async, fence-polled, pre-HUD {@code Renderpearl} world framebuffer RGBA8 readback
 * ({@code Gpu.capture_world_request} / {@code Gpu.capture_world_poll}) plus per-mod-slot
 * {@code Gpu.set_look_sensitivity_scale} ownership and composition.
 *
 * <p>Zero OpenGL and zero main-thread GPU stalls: {@link #onWorldPost} issues
 * {@link CommandEncoder#copyTextureToBuffer} and {@link CommandEncoder#createFence()} right after
 * {@code LevelRenderer.render}, {@code MRHI_RES_WORLD_ITEMS}, and {@code HOOK_WORLD_POST}
 * {@code post_pass} (strictly before {@code renderItemInHand}, {@code Hud}, chat, and GUI screens),
 * letting {@code Minecraft.renderFrame()} submit the frame's encoder. Subsequent frames poll
 * {@code fence.awaitCompletion(0L)} without blocking, flip bottom-up {@code RGBA8_UNORM} rows to
 * top-down with aspect-preserving box downsampling into {@code <= maxW x maxH}, and close the
 * staging {@link GpuBuffer} and {@link GpuFence} immediately.
 *
 * <p>Every pending/completed capture and look-sensitivity override is owned per {@code modSlot}
 * and automatically cancelled/closed/reset on disable, quarantine, unload, world swap, disconnect,
 * and shutdown.
 */
final class Mc264FrameReadback {
    private static final int STATE_QUEUED = 0;
    private static final int STATE_IN_FLIGHT = 1;
    private static final int STATE_READY = 2;
    private static final int STATE_FAILED = 3;
    private static final int STATE_EXPIRED = 4;

    private static final long MAX_SRC_BYTES = 64L * 1024L * 1024L;
    private static final long EXPIRE_NS = 10_000_000_000L;
    private static final long RATE_WINDOW_NS = 1_000_000_000L;
    private static final int RATE_LIMIT_PER_SEC = 16;

    private record PendingGpuClose(GpuBuffer buffer, GpuFence fence) {}

    private static final class CaptureEntry {
        final long reqId;
        final int ownerSlot;
        final int stage;
        final int cropMode;
        final int rectX;
        final int rectY;
        final int rectW;
        final int rectH;
        final int maxW;
        final int maxH;
        final int flags;
        final long createdNs;
        int state = STATE_QUEUED;
        long issuedFrame;
        long readyNs;
        int cropW;
        int cropH;
        GpuBuffer buffer;
        GpuFence fence;
        byte[] payload; // 8-byte (w:u32, h:u32) LE header + w*h*4 top-down RGBA8 bytes

        CaptureEntry(
            long reqId, int ownerSlot, int stage, int cropMode,
            int rectX, int rectY, int rectW, int rectH,
            int maxW, int maxH, int flags, long createdNs
        ) {
            this.reqId = reqId;
            this.ownerSlot = ownerSlot;
            this.stage = stage;
            this.cropMode = cropMode;
            this.rectX = rectX;
            this.rectY = rectY;
            this.rectW = rectW;
            this.rectH = rectH;
            this.maxW = maxW;
            this.maxH = maxH;
            this.flags = flags;
            this.createdNs = createdNs;
        }

        PendingGpuClose detachGpu() {
            GpuBuffer b = this.buffer;
            GpuFence f = this.fence;
            this.buffer = null;
            this.fence = null;
            return (b != null || f != null) ? new PendingGpuClose(b, f) : null;
        }
    }

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<Long, CaptureEntry> ENTRIES = new LinkedHashMap<>();
    private static final HashMap<Integer, ArrayDeque<Long>> RATE_BY_SLOT = new HashMap<>();
    private static final ConcurrentLinkedQueue<PendingGpuClose> PENDING_CLOSE = new ConcurrentLinkedQueue<>();
    private static final AtomicLong NEXT_REQ_ID = new AtomicLong(1L);
    private static volatile boolean hasWork;
    private static volatile boolean queuedHideOutline;
    private static volatile boolean hideHandThisFrame;
    private static long frameSeq;

    // Per-mod-slot look sensitivity scale (multiplicative, clamped to [0.01, 4.0]).
    private static final HashMap<Integer, Float> SENS_BY_SLOT = new HashMap<>();
    private static volatile float effectiveLookSensitivity = 1.0f;

    private Mc264FrameReadback() {}

    /** Returns the composed look-sensitivity multiplier across all active mod slots ({@code 1.0f} default). */
    static float lookSensitivityScale() {
        return effectiveLookSensitivity;
    }

    /** Returns {@code true} when a queued capture requests hiding the block outline on this frame. */
    static boolean shouldHideBlockOutline() {
        return queuedHideOutline;
    }

    /** Returns {@code true} when a capture issued on this frame requested hiding the first-person hand. */
    static boolean shouldHideHand() {
        return hideHandThisFrame;
    }

    /** Returns {@code true} when any capture is queued/in-flight or GPU handles await render-thread close. */
    static boolean hasPendingWork() {
        return hasWork || !PENDING_CLOSE.isEmpty();
    }

    /** Sets or clears ({@code scale == 1.0f}) one mod slot's look-sensitivity multiplier. */
    static boolean setLookSensitivity(int modSlot, float scale) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidLookSensitivity(scale)) {
            return false;
        }
        synchronized (LOCK) {
            if (scale == 1.0f) {
                SENS_BY_SLOT.remove(Integer.valueOf(modSlot));
            } else {
                SENS_BY_SLOT.put(Integer.valueOf(modSlot), Float.valueOf(scale));
            }
            recomputeSensitivityLocked();
        }
        return true;
    }

    private static void recomputeSensitivityLocked() {
        if (SENS_BY_SLOT.isEmpty()) {
            effectiveLookSensitivity = 1.0f;
            return;
        }
        double prod = 1.0d;
        for (Float f : SENS_BY_SLOT.values()) {
            prod *= f.doubleValue();
        }
        if (!Double.isFinite(prod)) {
            effectiveLookSensitivity = 1.0f;
        } else if (prod < ClientMediaCodec.LOOK_SENS_MIN) {
            effectiveLookSensitivity = ClientMediaCodec.LOOK_SENS_MIN;
        } else if (prod > ClientMediaCodec.LOOK_SENS_MAX) {
            effectiveLookSensitivity = ClientMediaCodec.LOOK_SENS_MAX;
        } else {
            effectiveLookSensitivity = (float) prod;
        }
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_SET_LOOK_SENSITIVITY}. */
    static int handleSyncSetLookSensitivity(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.LOOK_SENS_SYNC_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        float scale = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidLookSensitivity(scale)) {
            return -1;
        }
        out[0] = setLookSensitivity(modSlot, scale) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_CAPTURE_WORLD_REQUEST} (24 B standard or 40 B explicit-rect). */
    static int handleSyncCaptureRequest(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || outCap < 8
            || (inLen != ClientMediaCodec.CAPTURE_REQ_SYNC_BYTES
                && inLen != ClientMediaCodec.CAPTURE_REQ_RECT_SYNC_BYTES)) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        int stage = PlayerOpsCodec.le32(in, 4);
        int cropMode = PlayerOpsCodec.le32(in, 8);
        int maxW = PlayerOpsCodec.le32(in, 12);
        int maxH = PlayerOpsCodec.le32(in, 16);
        int flags = PlayerOpsCodec.le32(in, 20);
        int rx = 0;
        int ry = 0;
        int rw = 0;
        int rh = 0;
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return -1;
        }
        if (inLen == ClientMediaCodec.CAPTURE_REQ_RECT_SYNC_BYTES) {
            rx = PlayerOpsCodec.le32(in, 24);
            ry = PlayerOpsCodec.le32(in, 28);
            rw = PlayerOpsCodec.le32(in, 32);
            rh = PlayerOpsCodec.le32(in, 36);
            if (cropMode != ClientMediaCodec.CAPTURE_CROP_RECT
                || !ClientMediaCodec.isValidCaptureRectRequest(stage, rx, ry, rw, rh, maxW, maxH, flags)) {
                return -1;
            }
        } else if (!ClientMediaCodec.isValidCaptureRequest(stage, cropMode, maxW, maxH, flags)) {
            return -1;
        }
        boolean ready = mc != null && (stage == ClientMediaCodec.CAPTURE_STAGE_POST_GUI || mc.level != null);
        long reqId = ready
            ? enqueueRequest(modSlot, stage, cropMode, rx, ry, rw, rh, maxW, maxH, flags, System.nanoTime())
            : 0L;
        putLe64(out, 0, reqId);
        return 8;
    }

    /** Enqueues a validated pre-HUD capture request (package-private for deterministic unit tests). */
    static long enqueueRequest(int modSlot, int cropMode, int maxW, int maxH, int flags, long nowNs) {
        return enqueueRequest(
            modSlot, ClientMediaCodec.CAPTURE_STAGE_WORLD_POST, cropMode,
            0, 0, 0, 0, maxW, maxH, flags, nowNs
        );
    }

    /** Enqueues a validated capture request with explicit stage and optional crop rect. */
    static long enqueueRequest(
        int modSlot, int stage, int cropMode,
        int rectX, int rectY, int rectW, int rectH,
        int maxW, int maxH, int flags, long nowNs
    ) {
        synchronized (LOCK) {
            pruneExpiredLocked(nowNs);
            if (ENTRIES.size() >= ClientMediaCodec.CAPTURE_MAX_IN_FLIGHT_TOTAL) {
                return 0L;
            }
            int slotActive = 0;
            for (CaptureEntry e : ENTRIES.values()) {
                if (e.ownerSlot == modSlot && e.state != STATE_FAILED && e.state != STATE_EXPIRED) {
                    slotActive++;
                }
            }
            if (slotActive >= ClientMediaCodec.CAPTURE_MAX_IN_FLIGHT_PER_SLOT) {
                return 0L;
            }
            ArrayDeque<Long> win = RATE_BY_SLOT.computeIfAbsent(Integer.valueOf(modSlot), k -> new ArrayDeque<>());
            while (!win.isEmpty() && nowNs - win.peekFirst().longValue() >= RATE_WINDOW_NS) {
                win.pollFirst();
            }
            if (win.size() >= RATE_LIMIT_PER_SEC) {
                return 0L;
            }
            win.addLast(Long.valueOf(nowNs));
            long id = NEXT_REQ_ID.getAndIncrement();
            if (id == 0L) {
                id = NEXT_REQ_ID.getAndIncrement();
            }
            ENTRIES.put(Long.valueOf(id), new CaptureEntry(
                id, modSlot, stage, cropMode, rectX, rectY, rectW, rectH, maxW, maxH, flags, nowNs));
            refreshFlagsLocked();
            return id;
        }
    }

    /**
     * Handles {@link ClientMediaCodec#SYNC_OP_CAPTURE_WORLD_POLL}.
     * Request (24 B): {@code mod_slot:u32, flags:u32, req_id:u64, offset:u32, max_chunk:u32}.
     * Response: {@code status_or_total:i64, chunk_len:u32, chunk_bytes[chunk_len]}.
     */
    static int handleSyncCapturePoll(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.CAPTURE_POLL_SYNC_REQ_BYTES
            || out == null || outCap < ClientMediaCodec.CAPTURE_POLL_SYNC_RESP_HDR_BYTES) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        int flags = PlayerOpsCodec.le32(in, 4);
        long reqId = PlayerOpsCodec.le64(in, 8);
        int offset = PlayerOpsCodec.le32(in, 16);
        int maxChunk = PlayerOpsCodec.le32(in, 20);
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (flags & ~ClientMediaCodec.CAPTURE_POLL_FLAG_CONSUME) != 0
            || offset < 0 || maxChunk < 0
            || maxChunk > ClientMediaCodec.CAPTURE_POLL_MAX_CHUNK_BYTES) {
            return -1;
        }
        int availOut = outCap - ClientMediaCodec.CAPTURE_POLL_SYNC_RESP_HDR_BYTES;
        int want = Math.min(maxChunk, availOut);
        boolean consume = (flags & ClientMediaCodec.CAPTURE_POLL_FLAG_CONSUME) != 0;
        long nowNs = System.nanoTime();
        synchronized (LOCK) {
            pruneExpiredLocked(nowNs);
            CaptureEntry e = ENTRIES.get(Long.valueOf(reqId));
            if (e == null || e.ownerSlot != modSlot) {
                return writePollHdr(out, ClientMediaCodec.CAPTURE_ERR_NOT_FOUND, 0);
            }
            if (e.state == STATE_QUEUED || e.state == STATE_IN_FLIGHT) {
                return writePollHdr(out, 0L, 0);
            }
            if (e.state == STATE_FAILED) {
                ENTRIES.remove(Long.valueOf(reqId));
                refreshFlagsLocked();
                return writePollHdr(out, ClientMediaCodec.CAPTURE_ERR_FAILED, 0);
            }
            if (e.state == STATE_EXPIRED) {
                ENTRIES.remove(Long.valueOf(reqId));
                refreshFlagsLocked();
                return writePollHdr(out, ClientMediaCodec.CAPTURE_ERR_EXPIRED, 0);
            }
            byte[] data = e.payload;
            if (data == null) {
                ENTRIES.remove(Long.valueOf(reqId));
                refreshFlagsLocked();
                return writePollHdr(out, ClientMediaCodec.CAPTURE_ERR_FAILED, 0);
            }
            int total = data.length;
            if (want == 0) {
                if (consume && offset >= total) {
                    ENTRIES.remove(Long.valueOf(reqId));
                    refreshFlagsLocked();
                }
                return writePollHdr(out, total, 0);
            }
            if (offset > total) {
                return writePollHdr(out, ClientMediaCodec.CAPTURE_ERR_FAILED, 0);
            }
            int n = Math.min(want, total - offset);
            if (n > 0) {
                System.arraycopy(data, offset, out, ClientMediaCodec.CAPTURE_POLL_SYNC_RESP_HDR_BYTES, n);
            }
            if (consume && offset + n >= total) {
                ENTRIES.remove(Long.valueOf(reqId));
                refreshFlagsLocked();
            }
            return writePollHdr(out, total, n);
        }
    }

    private static int writePollHdr(byte[] out, long statusOrTotal, int chunkLen) {
        putLe64(out, 0, statusOrTotal);
        putLe32(out, 8, chunkLen);
        return ClientMediaCodec.CAPTURE_POLL_SYNC_RESP_HDR_BYTES + chunkLen;
    }

    /** Called on the render thread at the end of {@code Mc264Adapter.onWorldPost} (pre-hand, pre-HUD). */
    static void onWorldPost(Minecraft mc, HostCoreRuntime runtime) {
        hideHandThisFrame = false;
        if (!hasWork && PENDING_CLOSE.isEmpty()) {
            return;
        }
        long curFrame = frameSeq;
        drainPendingCloses();
        if (!hasWork || mc == null || mc.level == null) {
            return;
        }
        pollInFlight(curFrame, runtime);
        issueQueued(mc, curFrame, runtime, ClientMediaCodec.CAPTURE_STAGE_WORLD_POST);
    }

    /** Called on the render thread at the end of {@code RenderpearlWorldBridge.flushPostGui} (post-GUI). */
    static void onPostGui(Minecraft mc, HostCoreRuntime runtime) {
        if (!hasWork && PENDING_CLOSE.isEmpty()) {
            return;
        }
        long curFrame = frameSeq;
        drainPendingCloses();
        if (hasWork && mc != null) {
            pollInFlight(curFrame, runtime);
            issueQueued(mc, curFrame, runtime, ClientMediaCodec.CAPTURE_STAGE_POST_GUI);
        }
        // Advance once per rendered frame after both WORLD_POST and POST_GUI have recorded into the encoder.
        frameSeq = curFrame + 1L;
    }

    /** Called on the render thread from {@code Mc264ClientVoices.onClientTick} to drain closes/fences while paused. */
    static void onClientTick(Minecraft mc) {
        if (!hasWork && PENDING_CLOSE.isEmpty()) {
            return;
        }
        drainPendingCloses();
        if (hasWork && mc != null && mc.isSameThread()) {
            // Only poll fences from frames already submitted (frameSeq + 1 if renderFrame ran since).
            pollInFlight(frameSeq + 1L, null);
        }
    }

    private static void pollInFlight(long curFrame, HostCoreRuntime runtime) {
        ArrayList<CaptureEntry> toPoll = null;
        long nowNs = System.nanoTime();
        synchronized (LOCK) {
            pruneExpiredLocked(nowNs);
            for (CaptureEntry e : ENTRIES.values()) {
                if (e.state == STATE_IN_FLIGHT && e.issuedFrame < curFrame && e.fence != null && e.buffer != null) {
                    if (toPoll == null) {
                        toPoll = new ArrayList<>(4);
                    }
                    toPoll.add(e);
                }
            }
        }
        drainPendingCloses();
        if (toPoll == null) {
            return;
        }
        for (CaptureEntry e : toPoll) {
            GpuFence fence;
            GpuBuffer buf;
            int cw;
            int ch;
            synchronized (LOCK) {
                if (e.state != STATE_IN_FLIGHT || e.fence == null || e.buffer == null) {
                    continue;
                }
                fence = e.fence;
                buf = e.buffer;
                cw = e.cropW;
                ch = e.cropH;
            }
            boolean done;
            try {
                done = fence.awaitCompletion(0L);
            } catch (Throwable t) {
                failEntry(e, runtime, "Fence poll failed: " + t.getMessage());
                continue;
            }
            if (!done) {
                continue;
            }
            byte[] payload = null;
            try (var mv = buf.slice().map(true, false)) {
                payload = convertBottomUpRgba8(mv.data(), cw, ch, e.maxW, e.maxH);
            } catch (Throwable t) {
                failEntry(e, runtime, "Readback map failed: " + t.getMessage());
                continue;
            }
            PendingGpuClose close;
            synchronized (LOCK) {
                close = e.detachGpu();
                if (ENTRIES.get(Long.valueOf(e.reqId)) == e && e.state == STATE_IN_FLIGHT) {
                    e.payload = payload;
                    e.readyNs = System.nanoTime();
                    e.state = payload != null ? STATE_READY : STATE_FAILED;
                }
                refreshFlagsLocked();
            }
            closeNow(close);
        }
    }

    private static void issueQueued(Minecraft mc, long curFrame, HostCoreRuntime runtime, int stage) {
        ArrayList<CaptureEntry> queued = null;
        synchronized (LOCK) {
            for (CaptureEntry e : ENTRIES.values()) {
                if (e.state == STATE_QUEUED && e.stage == stage) {
                    if (queued == null) {
                        queued = new ArrayList<>(4);
                    }
                    queued.add(e);
                }
            }
        }
        if (queued == null) {
            return;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        RenderTarget rt = mc.gameRenderer != null ? mc.gameRenderer.mainRenderTarget() : null;
        GpuTexture colorTex = (rt != null && rt.getColorTextureView() != null)
            ? rt.getColorTextureView().texture()
            : null;
        if (device == null || rt == null || colorTex == null || rt.width <= 0 || rt.height <= 0
            || colorTex.getFormat() != GpuFormat.RGBA8_UNORM) {
            for (CaptureEntry e : queued) {
                failEntry(e, runtime, "Unsupported or missing mainRenderTarget RGBA8_UNORM texture");
            }
            return;
        }
        int fbW = rt.width;
        int fbH = rt.height;
        CommandEncoder enc = device.createCommandEncoder();
        boolean anyHideHand = false;
        double guiScale = (mc.getWindow() != null) ? mc.getWindow().getGuiScale() : 1.0d;
        for (CaptureEntry e : queued) {
            boolean guiSpace = (e.flags & ClientMediaCodec.CAPTURE_FLAG_RECT_GUI_SPACE) != 0;
            int[] rect = computeCropRect(fbW, fbH, e.cropMode, e.rectX, e.rectY, e.rectW, e.rectH, guiSpace, guiScale);
            if (rect == null) {
                failEntry(e, runtime, "Capture crop rect lies outside framebuffer");
                continue;
            }
            int rx = rect[0];
            int ry = rect[1];
            int rw = rect[2];
            int rh = rect[3];
            long bytes = (long) rw * (long) rh * 4L;
            if (rw <= 0 || rh <= 0 || bytes > MAX_SRC_BYTES) {
                failEntry(e, runtime, "Capture source exceeds 64 MiB limit");
                continue;
            }
            GpuBuffer rb = null;
            GpuFence fence = null;
            try {
                rb = device.createBuffer(
                    () -> "marrow_world_cap_" + e.reqId,
                    GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ,
                    bytes
                );
                enc.copyTextureToBuffer(colorTex, rb, 0L, 0, rx, ry, rw, rh);
                fence = enc.createFence();
            } catch (Throwable t) {
                closeNow(new PendingGpuClose(rb, fence));
                failEntry(e, runtime, "copyTextureToBuffer failed: " + t.getMessage());
                continue;
            }
            boolean kept = false;
            synchronized (LOCK) {
                if (ENTRIES.get(Long.valueOf(e.reqId)) == e && e.state == STATE_QUEUED) {
                    e.buffer = rb;
                    e.fence = fence;
                    e.cropW = rw;
                    e.cropH = rh;
                    e.issuedFrame = curFrame;
                    e.state = STATE_IN_FLIGHT;
                    kept = true;
                    if ((e.flags & ClientMediaCodec.CAPTURE_FLAG_HIDE_HAND) != 0) {
                        anyHideHand = true;
                    }
                }
                refreshFlagsLocked();
            }
            if (!kept) {
                closeNow(new PendingGpuClose(rb, fence));
            }
        }
        if (stage == ClientMediaCodec.CAPTURE_STAGE_WORLD_POST) {
            hideHandThisFrame = anyHideHand;
        }
    }

    private static void failEntry(CaptureEntry e, HostCoreRuntime runtime, String reason) {
        PendingGpuClose close;
        synchronized (LOCK) {
            close = e.detachGpu();
            e.payload = null;
            e.state = STATE_FAILED;
            refreshFlagsLocked();
        }
        closeNow(close);
        if (runtime != null) {
            runtime.diagnostics().warn("WORLD_CAPTURE_FAIL", reason);
        }
    }

    /** Computes bottom-up {@code [rx, ry, rw, rh]} for {@code cropMode} inside {@code fbW x fbH}. */
    static int[] computeCropRect(int fbW, int fbH, int cropMode) {
        return computeCropRect(fbW, fbH, cropMode, 0, 0, 0, 0, false, 1.0d);
    }

    /**
     * Computes bottom-up {@code [rx, ry, rw, rh]} for {@code copyTextureToBuffer} inside
     * {@code fbW x fbH}. For {@link ClientMediaCodec#CAPTURE_CROP_RECT}, {@code (x, y, w, h)} is
     * top-left (in logical GUI pixels when {@code guiSpace} is {@code true}, else framebuffer
     * pixels; {@code 0,0,0,0} selects the full framebuffer), clamped to the framebuffer and
     * returning {@code null} when completely outside.
     */
    static int[] computeCropRect(
        int fbW, int fbH, int cropMode,
        int x, int y, int w, int h, boolean guiSpace, double guiScale
    ) {
        if (cropMode == ClientMediaCodec.CAPTURE_CROP_CENTER_SQUARE) {
            int side = Math.min(fbW, fbH);
            int rx = (fbW - side) / 2;
            int ry = (fbH - side) / 2;
            return new int[] { rx, ry, side, side };
        }
        if (cropMode == ClientMediaCodec.CAPTURE_CROP_RECT && !(x == 0 && y == 0 && w == 0 && h == 0)) {
            double s = (guiSpace && Double.isFinite(guiScale) && guiScale > 0.0d) ? guiScale : 1.0d;
            long x0 = Math.round(x * s);
            long y0 = Math.round(y * s);
            long x1 = Math.round((x + (long) w) * s);
            long y1 = Math.round((y + (long) h) * s);
            if (x0 < 0L) x0 = 0L;
            if (y0 < 0L) y0 = 0L;
            if (x1 > fbW) x1 = fbW;
            if (y1 > fbH) y1 = fbH;
            if (x1 <= x0 || y1 <= y0) {
                return null;
            }
            int rw = (int) (x1 - x0);
            int rh = (int) (y1 - y0);
            int bottomY = fbH - (int) y1;
            return new int[] { (int) x0, bottomY, rw, rh };
        }
        return new int[] { 0, 0, fbW, fbH };
    }

    /** Computes aspect-preserving output dimensions {@code [outW, outH]} fitting inside {@code maxW x maxH}. */
    static int[] computeOutputDims(int srcW, int srcH, int maxW, int maxH) {
        if (srcW <= maxW && srcH <= maxH) {
            return new int[] { srcW, srcH };
        }
        double scale = Math.min((double) maxW / (double) srcW, (double) maxH / (double) srcH);
        int outW = Math.max(1, Math.min(maxW, (int) Math.round(srcW * scale)));
        int outH = Math.max(1, Math.min(maxH, (int) Math.round(srcH * scale)));
        return new int[] { outW, outH };
    }

    /**
     * Converts a bottom-up {@code RGBA8_UNORM} {@link ByteBuffer} of size {@code srcW x srcH} into
     * a top-down payload prefixed by an 8-byte LE {@code (outW:u32, outH:u32)} header, using
     * exact row-flip when no downsampling is needed and integer box averaging otherwise.
     */
    static byte[] convertBottomUpRgba8(ByteBuffer src, int srcW, int srcH, int maxW, int maxH) {
        if (src == null || srcW <= 0 || srcH <= 0 || maxW <= 0 || maxH <= 0) {
            return null;
        }
        long need = (long) srcW * (long) srcH * 4L;
        if (src.remaining() < need) {
            return null;
        }
        int base = src.position();
        int[] dims = computeOutputDims(srcW, srcH, maxW, maxH);
        int outW = dims[0];
        int outH = dims[1];
        int hdr = ClientMediaCodec.CAPTURE_HDR_BYTES;
        byte[] out = new byte[hdr + outW * outH * 4];
        ByteBuffer.wrap(out, 0, hdr).order(ByteOrder.LITTLE_ENDIAN).putInt(outW).putInt(outH);
        int srcStride = srcW * 4;
        if (outW == srcW && outH == srcH) {
            ByteBuffer dup = src.duplicate();
            for (int y = 0; y < outH; y++) {
                int srcY = srcH - 1 - y;
                dup.position(base + srcY * srcStride);
                dup.get(out, hdr + y * srcStride, srcStride);
            }
            return out;
        }
        // Box-filter downsample in top-down coordinates (reading bottom-up source rows).
        int dstOff = hdr;
        for (int dy = 0; dy < outH; dy++) {
            int sy0 = (int) (((long) dy * srcH) / outH);
            int sy1 = Math.max(sy0 + 1, (int) (((long) (dy + 1) * srcH) / outH));
            for (int dx = 0; dx < outW; dx++) {
                int sx0 = (int) (((long) dx * srcW) / outW);
                int sx1 = Math.max(sx0 + 1, (int) (((long) (dx + 1) * srcW) / outW));
                long r = 0L;
                long g = 0L;
                long b = 0L;
                long a = 0L;
                int cnt = 0;
                for (int sy = sy0; sy < sy1; sy++) {
                    int rowOff = base + (srcH - 1 - sy) * srcStride;
                    for (int sx = sx0; sx < sx1; sx++) {
                        int p = rowOff + sx * 4;
                        r += src.get(p) & 0xFF;
                        g += src.get(p + 1) & 0xFF;
                        b += src.get(p + 2) & 0xFF;
                        a += src.get(p + 3) & 0xFF;
                        cnt++;
                    }
                }
                int half = cnt >>> 1;
                out[dstOff] = (byte) ((r + half) / cnt);
                out[dstOff + 1] = (byte) ((g + half) / cnt);
                out[dstOff + 2] = (byte) ((b + half) / cnt);
                out[dstOff + 3] = (byte) ((a + half) / cnt);
                dstOff += 4;
            }
        }
        return out;
    }

    private static void pruneExpiredLocked(long nowNs) {
        if (ENTRIES.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Long, CaptureEntry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            CaptureEntry e = it.next().getValue();
            long refNs = e.state == STATE_READY ? e.readyNs : e.createdNs;
            long age = nowNs - refNs;
            if ((e.state == STATE_FAILED || e.state == STATE_EXPIRED) && age > EXPIRE_NS) {
                it.remove();
            } else if ((e.state == STATE_QUEUED || e.state == STATE_IN_FLIGHT || e.state == STATE_READY) && age > EXPIRE_NS) {
                PendingGpuClose c = e.detachGpu();
                if (c != null) {
                    PENDING_CLOSE.add(c);
                }
                e.payload = null;
                e.state = STATE_EXPIRED;
            }
        }
        refreshFlagsLocked();
    }

    private static void refreshFlagsLocked() {
        boolean anyWork = false;
        boolean anyOutline = false;
        for (CaptureEntry e : ENTRIES.values()) {
            if (e.state == STATE_QUEUED || e.state == STATE_IN_FLIGHT) {
                anyWork = true;
                if (e.state == STATE_QUEUED && e.stage == ClientMediaCodec.CAPTURE_STAGE_WORLD_POST
                    && (e.flags & ClientMediaCodec.CAPTURE_FLAG_HIDE_OUTLINE) != 0) {
                    anyOutline = true;
                }
            }
        }
        hasWork = anyWork;
        queuedHideOutline = anyOutline;
    }

    private static void drainPendingCloses() {
        PendingGpuClose c;
        while ((c = PENDING_CLOSE.poll()) != null) {
            closeNow(c);
        }
    }

    private static void closeNow(PendingGpuClose c) {
        if (c == null) {
            return;
        }
        if (c.fence() != null) {
            try {
                c.fence().close();
            } catch (Throwable ignored) {
                // Best-effort GPU fence teardown during shutdown or error recovery.
            }
        }
        if (c.buffer() != null) {
            try {
                c.buffer().close();
            } catch (Throwable ignored) {
                // Best-effort staging buffer teardown during shutdown or error recovery.
            }
        }
    }

    /** Thread-safely cancels all captures and clears look-sensitivity override owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        ArrayList<PendingGpuClose> toClose = null;
        synchronized (LOCK) {
            if (SENS_BY_SLOT.remove(Integer.valueOf(modSlot)) != null) {
                recomputeSensitivityLocked();
            }
            RATE_BY_SLOT.remove(Integer.valueOf(modSlot));
            Iterator<Map.Entry<Long, CaptureEntry>> it = ENTRIES.entrySet().iterator();
            while (it.hasNext()) {
                CaptureEntry e = it.next().getValue();
                if (e.ownerSlot == modSlot) {
                    PendingGpuClose c = e.detachGpu();
                    if (c != null) {
                        if (toClose == null) toClose = new ArrayList<>(2);
                        toClose.add(c);
                    }
                    e.payload = null;
                    it.remove();
                }
            }
            refreshFlagsLocked();
        }
        if (toClose != null) {
            closeOrQueue(toClose);
        }
    }

    /** Cancels all captures and clears all look-sensitivity overrides (world swap, disconnect, shutdown). */
    static void reset() {
        ArrayList<PendingGpuClose> toClose = new ArrayList<>();
        synchronized (LOCK) {
            for (CaptureEntry e : ENTRIES.values()) {
                PendingGpuClose c = e.detachGpu();
                if (c != null) {
                    toClose.add(c);
                }
                e.payload = null;
            }
            ENTRIES.clear();
            RATE_BY_SLOT.clear();
            SENS_BY_SLOT.clear();
            effectiveLookSensitivity = 1.0f;
            hasWork = false;
            queuedHideOutline = false;
            hideHandThisFrame = false;
        }
        closeOrQueue(toClose);
    }

    private static void closeOrQueue(ArrayList<PendingGpuClose> list) {
        if (list.isEmpty() && PENDING_CLOSE.isEmpty()) {
            return;
        }
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            // Unit-test JVM without an initialized Minecraft singleton.
        }
        if (mc != null && mc.isSameThread()) {
            for (PendingGpuClose c : list) {
                closeNow(c);
            }
            drainPendingCloses();
        } else if (mc == null) {
            for (PendingGpuClose c : list) {
                closeNow(c);
            }
            drainPendingCloses();
        } else {
            PENDING_CLOSE.addAll(list);
        }
    }

    /** Injects a completed payload for a queued request (for unit tests without a GPU). */
    static boolean completeForTest(long reqId, byte[] payload) {
        synchronized (LOCK) {
            CaptureEntry e = ENTRIES.get(Long.valueOf(reqId));
            if (e == null) {
                return false;
            }
            e.payload = payload;
            e.readyNs = System.nanoTime();
            e.state = STATE_READY;
            refreshFlagsLocked();
            return true;
        }
    }

    /** Returns the number of tracked capture entries (for tests). */
    static int entryCount() {
        synchronized (LOCK) {
            return ENTRIES.size();
        }
    }

    private static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }
}
