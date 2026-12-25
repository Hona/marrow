package com.marrow.mc264;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.Mc264RenderAccelHooks;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Capability-gated activation flags, static ablation kill-switches, and lightweight counters
 * for Renderpearl backend, frontend, and frame-graph acceleration on Minecraft 26.4.1.
 *
 * <p>All acceleration is disabled by default on bare Marrow. It turns on only when
 * {@link HostAbi#HOOK_STATE_DEDUP} (bit 44) is active in the runtime hook mask, or when
 * {@code -Dmarrow.accel.force=true} is passed for standalone testing.
 */
public final class RenderAccelState {

    /** Hook bit enabling Renderpearl state deduplication and frame acceleration (bit 44). */
    public static final long HOOK_STATE_DEDUP = HostAbi.HOOK_STATE_DEDUP;

    /** Standalone override for smoke and ablation runs (default {@code false}). */
    public static final boolean FORCE = Boolean.getBoolean("marrow.accel.force");

    /** Prints {@link #statsSummary()} on shutdown when {@code true}. */
    public static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Keeps Vulkan debug labels and diagnostic checkpoints enabled when {@code true}. */
    public static final boolean VK_DEBUG = Boolean.getBoolean("marrow.vk.debug");

    // Per-feature ablation kill-switches, parsed once from -Dmarrow.accel.disable=...
    public static final boolean DISABLE_BARRIERS;
    public static final boolean DISABLE_FB_CACHE;
    public static final boolean DISABLE_BV_CACHE;
    public static final boolean DISABLE_PERSIST_MAP;
    public static final boolean DISABLE_NO_DEBUG;
    public static final boolean DISABLE_EMPTY_TRANSIENT;
    public static final boolean DISABLE_CLEAR_LAYOUT;
    public static final boolean DISABLE_UNIFIED_LAYOUTS;
    public static final boolean DISABLE_PIPE_CACHE;
    public static final boolean DISABLE_FE_DEDUP;
    public static final boolean DISABLE_VK_DEDUP;
    public static final boolean DISABLE_ASYNC_PRESENT;
    public static final boolean DISABLE_ASYNC_DXGI_PRESENT;
    public static final boolean DISABLE_FAST_FENCE_POLL;
    public static final boolean DISABLE_IN_FLIGHT_3;
    public static final boolean DISABLE_DEAD_CLEARS;
    public static final boolean DISABLE_SKY_CACHE;
    public static final boolean DISABLE_UBO_DEDUP;
    public static final boolean DISABLE_LIGHTMAP_DEDUP;
    public static final boolean DISABLE_SDL_EVENT;
    public static final boolean DISABLE_CLOUD_UBO;
    public static final boolean DISABLE_BLIT_SKY_DEPTH;
    public static final boolean DISABLE_MOVING_BLOCK;
    public static final boolean DISABLE_DEBUG_OVERLAY;
    public static final boolean DISABLE_MAIN_LOAD_STORE;
    /** Spin-wait iterations for async-present worker threads (0 on <= 2 CPUs). */
    public static final int ASYNC_PRESENT_WORKER_SPINS;
    /** Spin-wait iterations when draining an async present (0 on <= 2 CPUs). */
    public static final int ASYNC_PRESENT_WAIT_SPINS;

    /** Dynamic activation gate; {@code false} by default on bare Marrow. */
    public static volatile boolean stateDedup = FORCE;

    /** Set by {@link RenderpearlWorldBridge} while pre-translucent opaque-depth capture is armed so main depth is stored. */
    public static volatile boolean opaqueDepthCaptureArmed;

    /** Set from {@code GpuDebugOptions.useValidationLayers()} during Vulkan device creation. */
    public static volatile boolean validationLayersEnabled;

    /** Set when {@code VK_KHR_unified_image_layouts} is enabled on the created Vulkan device. */
    public static volatile boolean unifiedLayoutsActive;

    /** Set when a disk-backed {@code VkPipelineCache} was created on the Vulkan device. */
    public static volatile boolean pipelineCacheActive;

    /** Number of bytes loaded from the disk {@code VkPipelineCache} (0 on cold start). */
    public static volatile long pipelineCacheLoadedBytes;

    /** Number of bytes saved to the disk {@code VkPipelineCache} on device close. */
    public static volatile long pipelineCacheSavedBytes;

    // Lightweight counters (updated on the single Render thread).
    public static long barriersSkipped;
    public static long barriersEmitted;
    public static long fbCacheHits;
    public static long fbCacheMisses;
    public static long bvCacheHits;
    public static long bvCacheMisses;
    public static long persistMapHits;
    public static long persistMapMisses;
    public static long emptyTransientSkipped;
    public static long clearsSkipped;
    public static long mainColorClearsSkipped;
    public static long mainDepthStoresSkipped;
    public static long skyCacheHits;
    public static long skyCacheMisses;
    public static long uboWritesSkipped;
    public static long lightmapSkipped;
    public static long cloudRotatesSkipped;
    public static long fePipelineSkipped;
    public static long feUniformSkipped;
    public static long descUpdatesSkipped;
    public static long vkStateSkipped;
    public static long debugCallsSkipped;
    public static long asyncPresents;
    public static long asyncPresentWaits;
    public static long asyncDxgiPresents;
    public static long asyncDxgiPresentWaits;
    public static long fastFencePolls;
    public static long fastFencePollHits;
    public static long feUniformRepushFast;
    public static long movingBlockHits;
    public static long movingBlockMisses;
    public static long debugOverlaySkipped;
    public static long sdlEventReuses;

    private static final int CLOT_HEADER_BYTES = 64;
    private static final int CLOT_HEADER_AND_DIR_BYTES = 320;
    private static final int CLOT_MOD_ENTRY_BYTES = 32;
    private static final int CLOT_MAX_MODS_SCAN = 4096;
    private static final byte[] CLOT_MAGIC = { 'C', 'L', 'O', 'T', 'I', 'M', 'G', '1' };

    private static volatile long lastBridgeMask;
    private static volatile int earlyClotCheck = -1; // -1 unchecked, 0 false, 1 true
    private static final AtomicBoolean STATS_PRINTED = new AtomicBoolean(false);
    private static volatile Runnable preStatsShutdownCallback;

    static {
        Set<String> disabled = parseDisableSet(System.getProperty("marrow.accel.disable", ""));
        boolean all = disabled.contains("all");
        DISABLE_BARRIERS = all || disabled.contains("barriers");
        DISABLE_FB_CACHE = all || disabled.contains("fb_cache");
        DISABLE_BV_CACHE = all || disabled.contains("bv_cache");
        DISABLE_PERSIST_MAP = all || disabled.contains("persist_map");
        DISABLE_NO_DEBUG = all || disabled.contains("no_debug");
        DISABLE_EMPTY_TRANSIENT = all || disabled.contains("empty_transient");
        DISABLE_CLEAR_LAYOUT = all || disabled.contains("clear_layout");
        DISABLE_UNIFIED_LAYOUTS = all || disabled.contains("unified_layouts");
        DISABLE_PIPE_CACHE = all || disabled.contains("pipe_cache");
        DISABLE_FE_DEDUP = all || disabled.contains("fe_dedup");
        DISABLE_VK_DEDUP = all || disabled.contains("vk_dedup");
        int procs = Runtime.getRuntime().availableProcessors();
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        boolean optInAsyncPresent = Boolean.getBoolean("marrow.accel.async_present");
        boolean optInAsyncDxgi = Boolean.getBoolean("marrow.accel.async_dxgi_present");
        ASYNC_PRESENT_WORKER_SPINS = procs <= 2 ? 0 : 256;
        ASYNC_PRESENT_WAIT_SPINS = procs <= 2 ? 0 : 512;
        // Default-off on Windows (avoids timer quantization and hybrid P+E-core wakeup spikes);
        // auto-enabled on POSIX when >= 2 CPUs are available, with 0 spin-wait on <= 2 CPUs.
        DISABLE_ASYNC_PRESENT = all || disabled.contains("async_present")
            || ((isWindows || procs < 2) && !optInAsyncPresent);
        DISABLE_ASYNC_DXGI_PRESENT = all || disabled.contains("async_dxgi_present")
            || disabled.contains("async_present") || !optInAsyncDxgi;
        DISABLE_FAST_FENCE_POLL = all || disabled.contains("fast_fence_poll");
        DISABLE_IN_FLIGHT_3 = all || disabled.contains("in_flight_3");
        DISABLE_DEAD_CLEARS = all || disabled.contains("dead_clears");
        DISABLE_SKY_CACHE = all || disabled.contains("sky_cache");
        DISABLE_UBO_DEDUP = all || disabled.contains("ubo_dedup");
        DISABLE_LIGHTMAP_DEDUP = all || disabled.contains("lightmap_dedup");
        DISABLE_SDL_EVENT = all || disabled.contains("sdl_event");
        DISABLE_CLOUD_UBO = all || disabled.contains("cloud_ubo");
        DISABLE_BLIT_SKY_DEPTH = all || disabled.contains("blit_sky_depth");
        DISABLE_MOVING_BLOCK = all || disabled.contains("moving_block");
        DISABLE_DEBUG_OVERLAY = all || disabled.contains("debug_overlay");
        DISABLE_MAIN_LOAD_STORE = all || disabled.contains("main_load_store");

        if (STATS) {
            Thread hook = new Thread(RenderAccelState::printStatsOnce, "marrow-accel-stats");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down.
            }
        }
    }

    private RenderAccelState() {}

    static Set<String> parseDisableSet(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new HashSet<>();
        for (String part : raw.split(",")) {
            String tok = part.trim().toLowerCase(Locale.ROOT);
            if (!tok.isEmpty()) {
                out.add(tok);
            }
        }
        return out;
    }

    /** Updates {@link #stateDedup} from a runtime {@code activeHooksMask}. */
    public static void syncFromHooksMask(long activeHooksMask) {
        stateDedup = FORCE || (activeHooksMask & HOOK_STATE_DEDUP) != 0L;
    }

    /** Polls {@link MarrowBridge#activeHooksMask} once per frame and syncs on change. */
    public static void pollBridgeMask() {
        long mask = MarrowBridge.activeHooksMask;
        if (mask != lastBridgeMask) {
            lastBridgeMask = mask;
            syncFromHooksMask(mask);
        }
    }

    /**
     * Returns {@code true} when device-creation-time features may enable because either
     * {@link #stateDedup} is already active, {@code -Dmarrow.accel.force=true} is set,
     * {@link MarrowBridge#activeHooksMask} has bit 44, or a mounted {@code .clot} mod table
     * declares {@link #HOOK_STATE_DEDUP}.
     */
    public static boolean isEarlyStateDedupRequested() {
        if (stateDedup || FORCE) {
            return true;
        }
        if ((MarrowBridge.activeHooksMask & HOOK_STATE_DEDUP) != 0L) {
            return true;
        }
        int cached = earlyClotCheck;
        if (cached >= 0) {
            return cached == 1;
        }
        boolean found = scanClotProp(System.getProperty("marrow.clot"), HOOK_STATE_DEDUP)
            || scanClotProp(Mc264RenderAccelHooks.clotPaths(), HOOK_STATE_DEDUP);
        earlyClotCheck = found ? 1 : 0;
        return found;
    }

    /**
     * Returns {@code true} when {@code -Dmarrow.accel.force=true} is set (for perf hook bits
     * {@code 40..44}), {@link MarrowBridge#activeHooksMask} contains {@code hookBit}, or any
     * mounted {@code .clot} mod table declares {@code hookBit} before native init completes.
     */
    public static boolean isEarlyHookRequested(long hookBit) {
        if (hookBit == 0L) {
            return false;
        }
        long perfMask = HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW
            | HostAbi.HOOK_ENTITY_CULL | HostAbi.HOOK_HUD_CACHE | HostAbi.HOOK_STATE_DEDUP;
        if (FORCE && (hookBit & perfMask) != 0L) {
            return true;
        }
        if ((MarrowBridge.activeHooksMask & hookBit) != 0L) {
            return true;
        }
        return scanClotProp(System.getProperty("marrow.clot"), hookBit)
            || scanClotProp(Mc264RenderAccelHooks.clotPaths(), hookBit);
    }

    private static boolean scanClotProp(String prop, long hookBit) {
        if (prop == null || prop.isBlank()) {
            return false;
        }
        String sep = File.pathSeparator;
        int len = prop.length();
        for (int i = 0, j; i <= len; i = j + sep.length()) {
            j = prop.indexOf(sep, i);
            if (j < 0) {
                j = len;
            }
            String seg = prop.substring(i, j).trim();
            if (!seg.isEmpty() && clotDeclaresHook(Path.of(seg), hookBit)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads only the {@code CLOTIMG1} header and {@code SECT_MOD_TABLE} (section 0) to check
     * whether any mod entry declares {@code hookBit}.
     */
    public static boolean clotDeclaresHook(Path path, long hookBit) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < CLOT_HEADER_AND_DIR_BYTES) {
                return false;
            }
            ByteBuffer hdr = ByteBuffer.allocate(CLOT_HEADER_BYTES + 16).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, 0L, hdr)) {
                return false;
            }
            hdr.flip();
            for (int i = 0; i < CLOT_MAGIC.length; i++) {
                if (hdr.get(i) != CLOT_MAGIC[i]) {
                    return false;
                }
            }
            int version = hdr.getInt(8);
            if (version != 1) {
                return false;
            }
            long total = hdr.getLong(16);
            int sectCount = hdr.getInt(28);
            if (sectCount < 10 || sectCount > 16 || total < CLOT_HEADER_AND_DIR_BYTES || (total & 63L) != 0L) {
                return false;
            }
            long limit = Math.min(total, fileSize);
            long offGranules = Integer.toUnsignedLong(hdr.getInt(CLOT_HEADER_BYTES));
            long elemCount = Integer.toUnsignedLong(hdr.getInt(CLOT_HEADER_BYTES + 4));
            long byteLen = hdr.getLong(CLOT_HEADER_BYTES + 8);
            if (elemCount == 0L || elemCount > CLOT_MAX_MODS_SCAN || byteLen != elemCount * CLOT_MOD_ENTRY_BYTES) {
                return false;
            }
            long off = offGranules << 6;
            if (off < CLOT_HEADER_AND_DIR_BYTES || off > limit || byteLen > limit - off) {
                return false;
            }
            ByteBuffer mods = ByteBuffer.allocate((int) byteLen).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, off, mods)) {
                return false;
            }
            mods.flip();
            for (int i = 0; i < (int) elemCount; i++) {
                long hooksMask = mods.getLong(i * CLOT_MOD_ENTRY_BYTES + 24);
                if ((hooksMask & hookBit) != 0L) {
                    return true;
                }
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static boolean readFully(FileChannel ch, long pos, ByteBuffer dst) throws IOException {
        long cur = pos;
        while (dst.hasRemaining()) {
            int n = ch.read(dst, cur);
            if (n < 0) {
                return false;
            }
            cur += n;
        }
        return true;
    }

    /** Registers a callback executed before printing shutdown stats (e.g. flushing VkPipelineCache). */
    public static void setPreStatsShutdownCallback(Runnable callback) {
        preStatsShutdownCallback = callback;
    }

    /**
     * Prints {@link #statsSummary()} directly to stdout (fd 1) at most once when {@link #STATS}
     * is enabled, bypassing Log4j's redirected {@code System.out} so it still prints after Log4j
     * stops during {@code System.exit}.
     */
    public static void printStatsOnce() {
        if (!STATS || !STATS_PRINTED.compareAndSet(false, true)) {
            return;
        }
        Runnable cb = preStatsShutdownCallback;
        if (cb != null) {
            try {
                cb.run();
            } catch (RuntimeException ignored) {
                // Best-effort flush during shutdown.
            }
        }
        byte[] line = ("[MarrowAccel] " + statsSummary() + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        try {
            // Do not close FileDescriptor.out; just write and flush.
            FileOutputStream rawOut = new FileOutputStream(FileDescriptor.out);
            rawOut.write(line);
            rawOut.flush();
        } catch (IOException e) {
            System.out.println("[MarrowAccel] " + statsSummary());
        }
    }

    /** Returns a compact single-line summary of acceleration counters and active device features. */
    public static String statsSummary() {
        return "active=" + stateDedup
            + " unifiedLayouts=" + unifiedLayoutsActive
            + " pipeCache=" + pipelineCacheActive
            + "(" + pipelineCacheLoadedBytes + "->" + pipelineCacheSavedBytes + "B)"
            + " barriers(skip=" + barriersSkipped + ",emit=" + barriersEmitted + ")"
            + " fb(hit=" + fbCacheHits + ",miss=" + fbCacheMisses + ")"
            + " bv(hit=" + bvCacheHits + ",miss=" + bvCacheMisses + ")"
            + " map(hit=" + persistMapHits + ",miss=" + persistMapMisses + ")"
            + " emptyTransient=" + emptyTransientSkipped
            + " clearsSkip=" + clearsSkipped
            + " mainLS(clr=" + mainColorClearsSkipped + ",depth=" + mainDepthStoresSkipped + ")"
            + " sky(hit=" + skyCacheHits + ",miss=" + skyCacheMisses + ")"
            + " uboSkip=" + uboWritesSkipped
            + " lmSkip=" + lightmapSkipped
            + " cloudSkip=" + cloudRotatesSkipped
            + " fePipeSkip=" + fePipelineSkipped
            + " feUniSkip=" + feUniformSkipped
            + " descSkip=" + descUpdatesSkipped
            + " vkStateSkip=" + vkStateSkipped
            + " dbgSkip=" + debugCallsSkipped
            + " feRepush=" + feUniformRepushFast
            + " movBlk(hit=" + movingBlockHits + ",miss=" + movingBlockMisses + ")"
            + " dbgOvSkip=" + debugOverlaySkipped
            + " fencePoll(n=" + fastFencePolls + ",hit=" + fastFencePollHits + ")"
            + " sdlReuse=" + sdlEventReuses
            + " asyncPresent(n=" + asyncPresents + ",waits=" + asyncPresentWaits + ")"
            + " asyncDxgiPresent(n=" + asyncDxgiPresents + ",waits=" + asyncDxgiPresentWaits + ")";
    }
}
