package com.marrow.mc264;

import com.marrow.hostcore.AudioBridgeCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALC11;
import org.lwjgl.openal.ALCapabilities;
import org.lwjgl.openal.ALUtil;
import org.lwjgl.openal.EXTDisconnect;
import org.lwjgl.openal.EXTSourceRadius;

/**
 * Direct-typed OpenAL/ALC11 host bridge for client-only {@code marrow.Audio} and
 * {@code marrow.Mic} on Minecraft 26.4.1. Zero reflection, zero extra native libraries.
 *
 * <p>In headless mode (or on a dedicated server), this class never calls into OpenAL or ALC11,
 * never opens a real microphone, and never plays audio through speakers. An optional
 * {@code -Dmarrow.mic.wav=<file>} property feeds a 48 kHz mono PCM16 WAV file in headless runs.
 */
final class MarrowOpenAlAudio {
    private static final long DEVICE_POLL_INTERVAL_NANOS = 2_000_000_000L;
    private static final int MAX_CMDS_PER_DRAIN = 256;
    private static final int CAPTURE_RING_SAMPLES = AudioBridgeCodec.SAMPLE_RATE;
    private static final int CAPTURE_CHUNK_SAMPLES = 1024;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final int ALL_CATEGORIES_MASK = (1 << AudioBridgeCodec.AUDIO_CAT_COUNT) - 1;
    private static final SoundSource[] CATEGORY_SOURCES = {
        SoundSource.VOICE,   // 0: AUDIO_CAT_VOICE (default)
        SoundSource.MUSIC,   // 1: AUDIO_CAT_MUSIC
        SoundSource.RECORDS, // 2: AUDIO_CAT_RECORDS
        SoundSource.WEATHER, // 3: AUDIO_CAT_WEATHER
        SoundSource.BLOCKS,  // 4: AUDIO_CAT_BLOCKS
        SoundSource.HOSTILE, // 5: AUDIO_CAT_HOSTILE
        SoundSource.NEUTRAL, // 6: AUDIO_CAT_NEUTRAL
        SoundSource.PLAYERS, // 7: AUDIO_CAT_PLAYERS
        SoundSource.AMBIENT, // 8: AUDIO_CAT_AMBIENT
        SoundSource.UI,      // 9: AUDIO_CAT_UI
    };

    private static final class QueuedBuf {
        final int alBuffer;
        final int samples;

        QueuedBuf(int alBuffer, int samples) {
            this.alBuffer = alBuffer;
            this.samples = samples;
        }
    }

    private static final class StreamState {
        final int id;
        int alSource;
        double x;
        double y;
        double z;
        float gain = 1.0f;
        boolean relative = true;
        float spread;
        float radius;
        int category = AudioBridgeCodec.AUDIO_CAT_VOICE;
        float lastAppliedCategoryVol = -1.0f;
        long receivedTotal;
        long retiredTotal;
        long lastReportedPlayed;
        long silentLastNanos;
        final ArrayDeque<QueuedBuf> queued = new ArrayDeque<>();

        StreamState(int id) {
            this.id = id;
        }
    }

    private final HostCoreRuntime runtime;
    private final Object audioLock = new Object();
    private final HashMap<Integer, StreamState> streams = new HashMap<>();
    private final float[] cachedCategoryVols = new float[AudioBridgeCodec.AUDIO_CAT_COUNT];
    private final byte[] cmdBuf = new byte[AudioBridgeCodec.MAU1_MAX_RECORD_BYTES];
    private final byte[] mirrorBuf = new byte[AudioBridgeCodec.MAM1_MAX_RECORD_BYTES];
    private final short[] captureScratch = new short[CAPTURE_CHUNK_SAMPLES];
    private final float[] listener = new float[3];

    private Object boundAlContext;
    private int drainReadMask;
    private boolean hadWorld;
    private boolean bridgeActive;
    private boolean pendingResetAll;
    private long lastDevicePollNanos;
    private List<String> lastDevices = Collections.emptyList();
    private boolean devicesPublished;

    private long captureDevice;
    private boolean captureCanDisconnect;
    private String captureDeviceLabel = "";
    private int micState = AudioBridgeCodec.MIC_CLOSED;

    private short[] wavFixture;
    private int wavCursor;
    private long wavLastNanos;
    private long wavCarryNanos;

    MarrowOpenAlAudio(HostCoreRuntime runtime) {
        this.runtime = runtime;
        Arrays.fill(this.cachedCategoryVols, 1.0f);
    }

    /** Maps an {@code AUDIO_CAT_*} constant ({@code 0..=9}) to its vanilla {@link SoundSource}, or {@code null}. */
    static SoundSource soundSourceForCategory(int category) {
        return AudioBridgeCodec.isValidCategory(category) ? CATEGORY_SOURCES[category] : null;
    }

    /** Returns the active {@code AUDIO_CAT_*} value for {@code streamId}, or {@code -1} when not open. */
    int streamCategory(int streamId) {
        synchronized (audioLock) {
            StreamState st = streams.get(streamId);
            return st != null ? st.category : -1;
        }
    }

    /** Returns the bitmask of {@code AUDIO_CAT_*} categories currently used by open streams. */
    int usedCategoryMask() {
        synchronized (audioLock) {
            return usedCategoryMaskLocked();
        }
    }

    /** Returns {@code true} while a {@code MAM1_OP_RESET_ALL} record is waiting for mirror ring space. */
    boolean hasPendingReset() {
        synchronized (audioLock) {
            return pendingResetAll;
        }
    }

    /** Returns {@code true} when the bridge last observed a non-null client world. */
    boolean hadWorld() {
        synchronized (audioLock) {
            return hadWorld;
        }
    }

    /** Sets {@code hadWorld} in unit tests that cannot construct a live {@link Minecraft}. */
    void setHadWorldForTest(boolean value) {
        synchronized (audioLock) {
            hadWorld = value;
        }
    }

    /** Returns {@code true} when the capture device list has been published since the last reset. */
    boolean isDevicesPublished() {
        synchronized (audioLock) {
            return devicesPublished;
        }
    }

    /** Sets {@code devicesPublished} in unit tests that cannot construct a live {@link Minecraft}. */
    void setDevicesPublishedForTest(boolean value) {
        synchronized (audioLock) {
            devicesPublished = value;
        }
    }

    private int usedCategoryMaskLocked() {
        int mask = 0;
        for (StreamState st : streams.values()) {
            mask |= 1 << st.category;
        }
        return mask;
    }

    private boolean allowRealAudio() {
        return AudioBridgeCodec.canUseRealAudioDevice(runtime.isHeadless(), runtime.isDedicatedServer());
    }

    private boolean audioBridgeActive() {
        return (runtime.activeCapsMask() & (HostAbi.CAP_AUDIO | HostAbi.CAP_MIC)) != 0L;
    }

    /**
     * Runs on the client thread before {@code runtime.onClientTick} and {@code runtime.onFrameBegin}:
     * ensures the sideband rings are published, detects world close, refreshes capture devices, polls
     * microphone samples, and publishes monotonic stream playback progress. Running every frame keeps
     * microphone samples and playback progress a frame old at most, instead of a whole 50 ms tick.
     */
    void syncBeforeHooks(Minecraft mc) {
        if (mc == null || !runtime.isInitialized() || runtime.isDedicatedServer()) {
            return;
        }
        boolean inWorld = mc.level != null;
        if (!audioBridgeActive()) {
            synchronized (audioLock) {
                if (bridgeActive) {
                    onWorldClosedLocked();
                    hadWorld = inWorld;
                    bridgeActive = false;
                } else if (pendingResetAll) {
                    flushPendingResetLocked(true);
                }
            }
            return;
        }
        // Ensure and publish sideband rings outside audioLock so setConfig never nests under it.
        runtime.audioCmdRing();
        runtime.audioMirrorRing();
        boolean real = allowRealAudio();
        boolean audioTick = real && runtime.hasActiveAudioTick();

        synchronized (audioLock) {
            bridgeActive = true;
            if (hadWorld && !inWorld) {
                onWorldClosedLocked();
            }
            hadWorld = inWorld;
            if (real) {
                refreshCategoryVolumesLocked(mc, audioTick);
            } else {
                Arrays.fill(cachedCategoryVols, 0.0f);
            }
            pollLocked(real, true);
        }
    }

    /**
     * Runs on the background {@code marrow-audio-pump} thread while {@code .AudioTick} is active.
     *
     * <p>Never touches {@link Minecraft} state; uses the last render-thread snapshot of vanilla
     * category volumes and skips periodic capture-device enumeration so OS audio queries stay on
     * the render thread. OpenAL Soft exposes a process-current context initialized by
     * {@code Library.init} via {@code alcMakeContextCurrent} and {@code AL.setCurrentProcess}.
     */
    void pumpOffThread() {
        if (!runtime.isInitialized() || runtime.isDedicatedServer() || !audioBridgeActive()) {
            return;
        }
        if (runtime.audioCmdRingAddress() == 0L || runtime.audioMirrorRingAddress() == 0L) {
            return;
        }
        boolean real = allowRealAudio();
        synchronized (audioLock) {
            if (!bridgeActive) {
                return;
            }
            pollLocked(real, false);
            drainReadMask = 0;
            drainLocked(real, null);
        }
    }

    private void pollLocked(boolean real, boolean allowDeviceEnum) {
        if (pendingResetAll && !flushPendingResetLocked(allowDeviceEnum)) {
            return;
        }
        if (!real) {
            if (!devicesPublished) {
                publishDevices(Collections.emptyList());
                devicesPublished = true;
            }
            pollWavFixture();
            advanceSilentStreams();
            return;
        }

        Object ctx = currentAlContext();
        handleContextChange(ctx);
        if (ctx != null) {
            if (allowDeviceEnum) {
                long now = System.nanoTime();
                if (!devicesPublished || now - lastDevicePollNanos >= DEVICE_POLL_INTERVAL_NANOS) {
                    lastDevicePollNanos = now;
                    refreshCaptureDevices();
                }
            }
            pollOpenAlStreams(ctx);
        }
        pollOpenAlCapture();
    }

    /**
     * Runs on the client thread after {@code runtime.onClientTick} (and on frame end) to drain
     * queued {@code MAU1} commands from the native runtime.
     */
    void drainAfterTick(Minecraft mc) {
        if (mc == null || !runtime.isInitialized() || runtime.isDedicatedServer() || !audioBridgeActive()) {
            return;
        }
        if (runtime.audioCmdRingAddress() == 0L) {
            return;
        }
        boolean real = allowRealAudio();
        boolean audioTick = real && runtime.hasActiveAudioTick();
        synchronized (audioLock) {
            drainReadMask = 0;
            if (audioTick) {
                refreshCategoryVolumesLocked(mc, true);
                drainReadMask = ALL_CATEGORIES_MASK;
            }
            drainLocked(real, mc);
        }
    }

    private void drainLocked(boolean real, Minecraft mc) {
        if (pendingResetAll && !flushPendingResetLocked(mc != null)) {
            return;
        }
        Object ctx = null;
        boolean ctxChecked = false;
        boolean canSpread = false;
        boolean listenerLoaded = false;

        for (int i = 0; i < MAX_CMDS_PER_DRAIN; i++) {
            int n = runtime.pollAudioCommand(cmdBuf);
            if (n < 0) {
                break;
            }
            AudioBridgeCodec.Command cmd = AudioBridgeCodec.decodeCommand(cmdBuf, n);
            if (cmd == null) {
                runtime.diagnostics().warn("AUDIO_CMD_BAD", "Dropped malformed MAU1 record len=" + n);
                continue;
            }
            if (real && !ctxChecked) {
                ctx = currentAlContext();
                handleContextChange(ctx);
                canSpread = supportsSourceRadius(ctx);
                ctxChecked = true;
            }
            switch (cmd.op()) {
                case AudioBridgeCodec.MAU1_OP_STREAM_OPEN -> handleStreamOpen(cmd.streamId(), real && ctx != null, mc);
                case AudioBridgeCodec.MAU1_OP_STREAM_WRITE -> listenerLoaded = handleStreamWrite(cmd.streamId(), cmd.pcm(), real, ctx != null, mc, canSpread, listenerLoaded);
                case AudioBridgeCodec.MAU1_OP_STREAM_PLACE -> listenerLoaded = handleStreamPlace(cmd, real && ctx != null, mc, canSpread, listenerLoaded);
                case AudioBridgeCodec.MAU1_OP_STREAM_SPREAD -> listenerLoaded = handleStreamSpread(cmd, real && ctx != null, canSpread, listenerLoaded);
                case AudioBridgeCodec.MAU1_OP_STREAM_CATEGORY -> handleStreamCategory(cmd, real && ctx != null, mc);
                case AudioBridgeCodec.MAU1_OP_STREAM_CLOSE -> handleStreamClose(cmd.streamId(), real && ctx != null);
                case AudioBridgeCodec.MAU1_OP_MIC_OPEN -> handleMicOpen(cmd.device(), real);
                case AudioBridgeCodec.MAU1_OP_MIC_CLOSE -> closeCapture("mod release");
                case AudioBridgeCodec.MAU1_OP_CLOSE_ALL -> closeAll(real && ctx != null, "runtime close_all");
                default -> runtime.diagnostics().warn("AUDIO_CMD_BAD", "Unknown MAU1 op=" + cmd.op());
            }
        }
    }

    /** Closes all playback streams and microphone capture when the client leaves a world. */
    void onWorldClosed() {
        synchronized (audioLock) {
            onWorldClosedLocked();
        }
    }

    private void onWorldClosedLocked() {
        Object ctx = allowRealAudio() ? currentAlContext() : null;
        boolean hasCtx = ctx != null && ctx == boundAlContext;
        closeAll(hasCtx, "world closed");
        boundAlContext = ctx;
        hadWorld = false;
        // Clearing audioMirror drops any unread MAM1_OP_MIC_DEVICES; republish on the next poll.
        devicesPublished = false;
        flushPendingResetLocked(true);
    }

    private boolean flushPendingResetLocked(boolean allowClearMirror) {
        if (runtime.clearAudioRings(allowClearMirror)) {
            pendingResetAll = false;
            return true;
        }
        pendingResetAll = true;
        return false;
    }

    /** Closes all playback streams and microphone capture on adapter teardown or client shutdown. */
    void shutdown() {
        synchronized (audioLock) {
            Object ctx = allowRealAudio() ? currentAlContext() : null;
            boolean hasCtx = ctx != null && ctx == boundAlContext;
            closeAll(hasCtx, "shutdown");
            runtime.clearAudioCmdRing();
            boundAlContext = null;
            hadWorld = false;
            bridgeActive = false;
            pendingResetAll = false;
            devicesPublished = false;
            lastDevices = Collections.emptyList();
        }
    }

    /**
     * Returns an object identifying the current OpenAL context, or {@code null} when there is none.
     *
     * <p>The game creates new {@link ALCapabilities} with every context. The context address is no
     * identity: a new context often gets the address of the one just destroyed.
     */
    private static Object currentAlContext() {
        try {
            return ALC10.alcGetCurrentContext() != 0L ? AL.getCapabilities() : null;
        } catch (Throwable t) {
            // OpenAL native library may not be loaded yet during early boot.
            return null;
        }
    }

    private static float readVanillaCategoryVolume(Minecraft mc, int category) {
        if (mc == null || mc.options == null) {
            return 0.0f;
        }
        SoundSource source = soundSourceForCategory(category);
        return source != null ? mc.options.getFinalSoundSourceVolume(source) : 0.0f;
    }

    /**
     * Snapshots vanilla {@code getFinalSoundSourceVolume} on the render thread for each category
     * currently in use (or all 10 categories while {@code .AudioTick} is active so
     * {@link #pumpOffThread()} has a fresh volume if a stream changes category during a stall).
     */
    private void refreshCategoryVolumesLocked(Minecraft mc, boolean allCategories) {
        int mask = allCategories ? ALL_CATEGORIES_MASK : usedCategoryMaskLocked();
        while (mask != 0) {
            int cat = Integer.numberOfTrailingZeros(mask);
            cachedCategoryVols[cat] = readVanillaCategoryVolume(mc, cat);
            mask &= mask - 1;
        }
    }

    private float resolveCategoryVolumeLocked(Minecraft mc, int category) {
        if (mc != null) {
            int bit = 1 << category;
            if ((drainReadMask & bit) == 0) {
                cachedCategoryVols[category] = readVanillaCategoryVolume(mc, category);
                drainReadMask |= bit;
            }
        }
        return cachedCategoryVols[category];
    }

    private void handleContextChange(Object ctx) {
        if (ctx == boundAlContext) {
            return;
        }
        // Previous OpenAL context was destroyed/replaced (for example SoundEngine.reload);
        // discard stale source and buffer names without calling alDelete* on the dead context.
        for (StreamState st : streams.values()) {
            st.alSource = 0;
            st.radius = 0.0f;
            st.lastAppliedCategoryVol = -1.0f;
            for (QueuedBuf qb : st.queued) {
                st.retiredTotal += qb.samples;
            }
            st.queued.clear();
            reportProgressIfChanged(st, st.retiredTotal);
        }
        boundAlContext = ctx;
    }

    void handleStreamOpen(int streamId, boolean hasCtx, Minecraft mc) {
        if (streams.containsKey(streamId) || streams.size() >= AudioBridgeCodec.MAX_STREAMS) {
            return;
        }
        StreamState st = new StreamState(streamId);
        st.silentLastNanos = System.nanoTime();
        if (hasCtx) {
            ensureAlSource(st, resolveCategoryVolumeLocked(mc, st.category));
        }
        streams.put(streamId, st);
    }

    private void ensureAlSource(StreamState st, float categoryVol) {
        if (st.alSource != 0) {
            return;
        }
        AL10.alGetError();
        int src = AL10.alGenSources();
        if (src == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
            return;
        }
        st.alSource = src;
        st.radius = 0.0f;
        st.lastAppliedCategoryVol = -1.0f;
        AL10.alSourcei(src, AL10.AL_LOOPING, AL10.AL_FALSE);
        AL10.alSourcef(src, AL10.AL_PITCH, 1.0f);
        // Distance falloff is controlled by the mod through gain; OpenAL still pans via Listener.
        AL10.alSourcef(src, AL10.AL_ROLLOFF_FACTOR, 0.0f);
        // OpenAL caps a source at gain 1 unless told otherwise.
        AL10.alSourcef(src, AL10.AL_MAX_GAIN, AudioBridgeCodec.MAX_GAIN);
        applyPlacement(st, categoryVol);
    }

    private static void applyPlacement(StreamState st, float categoryVol) {
        if (st.alSource == 0) {
            return;
        }
        AL10.alSourcei(st.alSource, AL10.AL_SOURCE_RELATIVE, st.relative ? AL10.AL_TRUE : AL10.AL_FALSE);
        AL10.alSource3f(st.alSource, AL10.AL_POSITION, (float) st.x, (float) st.y, (float) st.z);
        st.lastAppliedCategoryVol = categoryVol;
        AL10.alSourcef(st.alSource, AL10.AL_GAIN, AudioBridgeCodec.effectiveGain(st.gain, categoryVol));
    }

    private static boolean supportsSourceRadius(Object ctx) {
        return ctx instanceof ALCapabilities caps && caps.AL_EXT_SOURCE_RADIUS;
    }

    private boolean handleStreamPlace(
        AudioBridgeCodec.Command cmd,
        boolean hasCtx,
        Minecraft mc,
        boolean canSpread,
        boolean listenerLoaded
    ) {
        StreamState st = streams.get(cmd.streamId());
        if (st == null) {
            return listenerLoaded;
        }
        st.x = cmd.x();
        st.y = cmd.y();
        st.z = cmd.z();
        st.gain = cmd.gain();
        st.relative = cmd.relative();
        if (hasCtx) {
            float catVol = resolveCategoryVolumeLocked(mc, st.category);
            ensureAlSource(st, catVol);
            applyPlacement(st, catVol);
            return applySpread(st, canSpread, listenerLoaded);
        }
        return listenerLoaded;
    }

    void handleStreamCategory(AudioBridgeCodec.Command cmd, boolean hasCtx, Minecraft mc) {
        StreamState st = streams.get(cmd.streamId());
        if (st == null || !AudioBridgeCodec.isValidCategory(cmd.category())) {
            return;
        }
        st.category = cmd.category();
        if (hasCtx && st.alSource != 0) {
            float catVol = resolveCategoryVolumeLocked(mc, st.category);
            st.lastAppliedCategoryVol = catVol;
            AL10.alSourcef(st.alSource, AL10.AL_GAIN, AudioBridgeCodec.effectiveGain(st.gain, catVol));
        }
    }

    private boolean handleStreamSpread(
        AudioBridgeCodec.Command cmd,
        boolean hasCtx,
        boolean canSpread,
        boolean listenerLoaded
    ) {
        StreamState st = streams.get(cmd.streamId());
        if (st == null) {
            return listenerLoaded;
        }
        st.spread = cmd.spread();
        if (hasCtx) {
            return applySpread(st, canSpread, listenerLoaded);
        }
        return listenerLoaded;
    }

    /**
     * Keeps the width of {@code st} as the listener and the source move: OpenAL takes a radius in
     * blocks, so the same radius is wide up close and a point far away. Reads the listener position
     * lazily once per pass so streams without spread perform no extra OpenAL calls.
     */
    private boolean applySpread(StreamState st, boolean supported, boolean listenerLoaded) {
        if (!supported || st.alSource == 0 || (st.spread <= 0.0f && st.radius == 0.0f)) {
            return listenerLoaded;
        }
        float radius = 0.0f;
        if (st.spread > 0.0f) {
            if (!st.relative && !listenerLoaded) {
                AL10.alGetListenerfv(AL10.AL_POSITION, listener);
                listenerLoaded = true;
            }
            double dx = st.x - (st.relative ? 0.0 : listener[0]);
            double dy = st.y - (st.relative ? 0.0 : listener[1]);
            double dz = st.z - (st.relative ? 0.0 : listener[2]);
            radius = AudioBridgeCodec.spreadRadius(st.spread, Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
        if (radius != st.radius) {
            st.radius = radius;
            AL10.alSourcef(st.alSource, EXTSourceRadius.AL_SOURCE_RADIUS, radius);
        }
        return listenerLoaded;
    }

    private boolean handleStreamWrite(
        int streamId,
        short[] pcm,
        boolean real,
        boolean hasCtx,
        Minecraft mc,
        boolean canSpread,
        boolean listenerLoaded
    ) {
        if (pcm == null || pcm.length == 0) {
            return listenerLoaded;
        }
        StreamState st = streams.get(streamId);
        if (st == null) {
            return listenerLoaded;
        }
        st.receivedTotal += pcm.length;
        if (!real) {
            if (st.silentLastNanos == 0L) {
                st.silentLastNanos = System.nanoTime();
            }
            return listenerLoaded;
        }
        if (!hasCtx) {
            // No current OpenAL context yet; retire silently so mod queues do not deadlock.
            st.retiredTotal = st.receivedTotal;
            reportProgressIfChanged(st, st.retiredTotal);
            return listenerLoaded;
        }
        boolean created = st.alSource == 0;
        if (created) {
            ensureAlSource(st, resolveCategoryVolumeLocked(mc, st.category));
        }
        if (st.alSource == 0) {
            st.retiredTotal = st.receivedTotal;
            reportProgressIfChanged(st, st.retiredTotal);
            return listenerLoaded;
        }
        if (created) {
            listenerLoaded = applySpread(st, canSpread, listenerLoaded);
        }
        unqueueProcessed(st);
        AL10.alGetError();
        int buf = AL10.alGenBuffers();
        if (buf == 0 || AL10.alGetError() != AL10.AL_NO_ERROR) {
            st.retiredTotal += pcm.length;
            reportProgressIfChanged(st, st.retiredTotal);
            return listenerLoaded;
        }
        AL10.alBufferData(buf, AL10.AL_FORMAT_MONO16, pcm, AudioBridgeCodec.SAMPLE_RATE);
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            AL10.alDeleteBuffers(buf);
            st.retiredTotal += pcm.length;
            reportProgressIfChanged(st, st.retiredTotal);
            return listenerLoaded;
        }
        AL10.alSourceQueueBuffers(st.alSource, buf);
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            AL10.alDeleteBuffers(buf);
            st.retiredTotal += pcm.length;
            reportProgressIfChanged(st, st.retiredTotal);
            return listenerLoaded;
        }
        st.queued.addLast(new QueuedBuf(buf, pcm.length));
        int state = AL10.alGetSourcei(st.alSource, AL10.AL_SOURCE_STATE);
        if (state != AL10.AL_PLAYING) {
            AL10.alSourcePlay(st.alSource);
        }
        return listenerLoaded;
    }

    void handleStreamClose(int streamId, boolean hasCtx) {
        StreamState st = streams.remove(streamId);
        if (st != null) {
            destroyStreamAl(st, hasCtx);
        }
    }

    private static void destroyStreamAl(StreamState st, boolean hasCtx) {
        if (hasCtx && st.alSource != 0) {
            AL10.alSourceStop(st.alSource);
            int queuedCount = AL10.alGetSourcei(st.alSource, AL10.AL_BUFFERS_QUEUED);
            for (int i = 0; i < queuedCount; i++) {
                AL10.alSourceUnqueueBuffers(st.alSource);
            }
            AL10.alSourcei(st.alSource, AL10.AL_BUFFER, 0);
            AL10.alDeleteSources(st.alSource);
            for (QueuedBuf qb : st.queued) {
                AL10.alDeleteBuffers(qb.alBuffer);
            }
        }
        st.alSource = 0;
        st.radius = 0.0f;
        st.category = AudioBridgeCodec.AUDIO_CAT_VOICE;
        st.lastAppliedCategoryVol = -1.0f;
        st.queued.clear();
    }

    private static void unqueueProcessed(StreamState st) {
        if (st.alSource == 0 || st.queued.isEmpty()) {
            return;
        }
        int processed = AL10.alGetSourcei(st.alSource, AL10.AL_BUFFERS_PROCESSED);
        while (processed-- > 0 && !st.queued.isEmpty()) {
            int buf = AL10.alSourceUnqueueBuffers(st.alSource);
            QueuedBuf head = st.queued.pollFirst();
            if (head != null) {
                st.retiredTotal += head.samples;
                AL10.alDeleteBuffers(buf != 0 ? buf : head.alBuffer);
            } else if (buf != 0) {
                AL10.alDeleteBuffers(buf);
            }
        }
    }

    private void pollOpenAlStreams(Object ctx) {
        if (streams.isEmpty()) {
            return;
        }
        boolean canSpread = supportsSourceRadius(ctx);
        boolean listenerLoaded = false;
        for (StreamState st : streams.values()) {
            if (st.alSource == 0) {
                continue;
            }
            listenerLoaded = applySpread(st, canSpread, listenerLoaded);
            float catVol = cachedCategoryVols[st.category];
            if (Math.abs(catVol - st.lastAppliedCategoryVol) > 1.0e-4f) {
                st.lastAppliedCategoryVol = catVol;
                AL10.alSourcef(st.alSource, AL10.AL_GAIN, AudioBridgeCodec.effectiveGain(st.gain, catVol));
            }
            unqueueProcessed(st);
            long played = st.retiredTotal;
            QueuedBuf head = st.queued.peekFirst();
            if (head != null && AL10.alGetSourcei(st.alSource, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING) {
                int sampleOff = AL10.alGetSourcei(st.alSource, AL11.AL_SAMPLE_OFFSET);
                if (sampleOff > 0) {
                    played += Math.min(sampleOff, head.samples);
                }
            }
            reportProgressIfChanged(st, Math.min(played, st.receivedTotal));
        }
    }

    private void advanceSilentStreams() {
        if (streams.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        for (StreamState st : streams.values()) {
            if (st.retiredTotal >= st.receivedTotal) {
                st.silentLastNanos = now;
                continue;
            }
            long dt = Math.max(0L, now - st.silentLastNanos);
            long step = (dt * AudioBridgeCodec.SAMPLE_RATE) / NANOS_PER_SECOND;
            if (step > 0L) {
                st.retiredTotal = Math.min(st.receivedTotal, st.retiredTotal + step);
                st.silentLastNanos = now;
                reportProgressIfChanged(st, st.retiredTotal);
            }
        }
    }

    private void reportProgressIfChanged(StreamState st, long played) {
        if (played <= st.lastReportedPlayed) {
            return;
        }
        int len = AudioBridgeCodec.encodeStreamProgress(mirrorBuf, st.id, played);
        if (len > 0 && runtime.publishAudioMirrorRecord(mirrorBuf, 0, len)) {
            st.lastReportedPlayed = played;
        }
    }

    private void refreshCaptureDevices() {
        List<String> raw;
        try {
            raw = ALUtil.getStringList(0L, ALC11.ALC_CAPTURE_DEVICE_SPECIFIER);
        } catch (Throwable t) {
            runtime.diagnostics().warn("MIC_ENUM_FAIL", "Failed to enumerate capture devices: " + t.getMessage());
            return;
        }
        List<String> clean = new ArrayList<>();
        if (raw != null) {
            for (String s : raw) {
                if (s != null && !s.isEmpty() && clean.size() < AudioBridgeCodec.MAX_DEVICES) {
                    clean.add(s);
                }
            }
        }
        if (!devicesPublished || !clean.equals(lastDevices)) {
            if (publishDevices(clean)) {
                lastDevices = clean;
                devicesPublished = true;
            }
        }
    }

    private boolean publishDevices(List<String> devices) {
        int len = AudioBridgeCodec.encodeMicDevices(mirrorBuf, devices);
        return len > 0 && runtime.publishAudioMirrorRecord(mirrorBuf, 0, len);
    }

    private void handleMicOpen(String device, boolean real) {
        closeCapture("reopen");
        if (!real) {
            String wavProp = System.getProperty(AudioBridgeCodec.PROP_MIC_WAV, "").trim();
            if (wavProp.isEmpty()) {
                setMicState(AudioBridgeCodec.MIC_FAILED);
                return;
            }
            try {
                wavFixture = AudioBridgeCodec.readWavMono16At48k(Path.of(wavProp));
                wavCursor = 0;
                wavLastNanos = System.nanoTime();
                wavCarryNanos = 0L;
                captureDeviceLabel = "wav-fixture";
                runtime.diagnostics().info("MIC_OPEN", "Microphone opened (headless WAV fixture, " + wavFixture.length + " samples)");
                setMicState(AudioBridgeCodec.MIC_LIVE);
            } catch (IOException e) {
                wavFixture = null;
                runtime.diagnostics().warn("MIC_OPEN_FAIL", "Failed to open headless WAV fixture: " + e.getMessage());
                setMicState(AudioBridgeCodec.MIC_FAILED);
            }
            return;
        }
        String label = (device == null || device.isEmpty()) ? "<default>" : device;
        long dev;
        try {
            dev = ALC11.alcCaptureOpenDevice(
                (device == null || device.isEmpty()) ? null : device,
                AudioBridgeCodec.SAMPLE_RATE,
                AL10.AL_FORMAT_MONO16,
                CAPTURE_RING_SAMPLES
            );
        } catch (Throwable t) {
            runtime.diagnostics().warn("MIC_OPEN_FAIL", "Microphone open failed for " + label + ": " + t.getMessage());
            setMicState(AudioBridgeCodec.MIC_FAILED);
            return;
        }
        if (dev == 0L) {
            runtime.diagnostics().warn("MIC_OPEN_FAIL", "Microphone open returned null device for " + label);
            setMicState(AudioBridgeCodec.MIC_FAILED);
            return;
        }
        ALC11.alcCaptureStart(dev);
        captureDevice = dev;
        captureCanDisconnect = ALC10.alcIsExtensionPresent(dev, "ALC_EXT_disconnect");
        captureDeviceLabel = label;
        runtime.diagnostics().info("MIC_OPEN", "Microphone opened: " + label + " (48000 Hz mono PCM16)");
        setMicState(AudioBridgeCodec.MIC_LIVE);
    }

    private void pollOpenAlCapture() {
        if (captureDevice == 0L) {
            return;
        }
        int avail = ALC10.alcGetInteger(captureDevice, ALC11.ALC_CAPTURE_SAMPLES);
        int loops = 0;
        while (avail > 0 && loops < 16) {
            int take = Math.min(avail, captureScratch.length);
            ALC11.alcCaptureSamples(captureDevice, captureScratch, take);
            int len = AudioBridgeCodec.encodeMicPcm(mirrorBuf, captureScratch, 0, take);
            if (len > 0) {
                runtime.publishAudioMirrorRecord(mirrorBuf, 0, len);
            }
            avail -= take;
            loops++;
        }
        if (captureCanDisconnect
            && ALC10.alcGetInteger(captureDevice, EXTDisconnect.ALC_CONNECTED) == ALC10.ALC_FALSE) {
            runtime.diagnostics().warn("MIC_LOST", "Microphone disconnected: " + captureDeviceLabel);
            closeCapture("device lost");
            setMicState(AudioBridgeCodec.MIC_FAILED);
        }
    }

    private void pollWavFixture() {
        if (wavFixture == null || wavFixture.length == 0) {
            return;
        }
        long now = System.nanoTime();
        long dt = Math.max(0L, now - wavLastNanos) + wavCarryNanos;
        wavLastNanos = now;
        long totalSamples = (dt * AudioBridgeCodec.SAMPLE_RATE) / NANOS_PER_SECOND;
        if (totalSamples <= 0L) {
            wavCarryNanos = dt;
            return;
        }
        wavCarryNanos = dt - (totalSamples * NANOS_PER_SECOND) / AudioBridgeCodec.SAMPLE_RATE;
        int want = (int) Math.min(totalSamples, CAPTURE_CHUNK_SAMPLES * 8L);
        while (want > 0) {
            int take = Math.min(want, captureScratch.length);
            for (int i = 0; i < take; i++) {
                captureScratch[i] = wavFixture[wavCursor];
                wavCursor = (wavCursor + 1) % wavFixture.length;
            }
            int len = AudioBridgeCodec.encodeMicPcm(mirrorBuf, captureScratch, 0, take);
            if (len > 0 && !runtime.publishAudioMirrorRecord(mirrorBuf, 0, len)) {
                break;
            }
            want -= take;
        }
    }

    private void closeCapture(String reason) {
        if (captureDevice != 0L) {
            long dev = captureDevice;
            String label = captureDeviceLabel;
            captureDevice = 0L;
            captureDeviceLabel = "";
            try {
                ALC11.alcCaptureStop(dev);
                ALC11.alcCaptureCloseDevice(dev);
            } catch (Throwable t) {
                runtime.diagnostics().warn("MIC_CLOSE_WARN", "Error closing microphone " + label + ": " + t.getMessage());
            }
            runtime.diagnostics().info("MIC_CLOSE", "Microphone closed: " + label + " (" + reason + ")");
        } else if (wavFixture != null) {
            wavFixture = null;
            wavCursor = 0;
            wavCarryNanos = 0L;
            captureDeviceLabel = "";
            runtime.diagnostics().info("MIC_CLOSE", "Microphone closed: wav-fixture (" + reason + ")");
        }
        if (micState != AudioBridgeCodec.MIC_CLOSED) {
            setMicState(AudioBridgeCodec.MIC_CLOSED);
        }
    }

    private void setMicState(int state) {
        micState = state;
        int len = AudioBridgeCodec.encodeMicState(mirrorBuf, state);
        if (len > 0) {
            runtime.publishAudioMirrorRecord(mirrorBuf, 0, len);
        }
    }

    private void closeAll(boolean hasCtx, String reason) {
        for (StreamState st : streams.values()) {
            destroyStreamAl(st, hasCtx);
        }
        streams.clear();
        closeCapture(reason);
    }
}
