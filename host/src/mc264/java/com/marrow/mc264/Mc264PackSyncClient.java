package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.VersionPolicy;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.ToIntBiFunction;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerReconfigScreen;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientConfigurationPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;

/**
 * Client-side {@code marrow:pack_sync} ({@code MPS1}) and {@code marrow:cfg_sync} ({@code MCS1})
 * driver: async {@code marrow sync --plan/--apply}, {@link TrustedServersStore} auto-trust,
 * {@link MarrowPackConsentScreen}, Path A.5 chunked {@code data_only} download + verification,
 * two-phase {@code FULL_REBUILD} with zero-copy {@code VirtualPackV2} lifetime ordering,
 * {@code isTransferring} deferral, {@code swappedFromBaseline} disconnect rollback, and
 * same-pack 0 ms skip.
 *
 * <p>Client-only: registered in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264PackSyncClient {
    public static final String CTL_SWAP_BEGIN = "marrow.ctl.pack.swap_begin";
    public static final String CTL_SWAP_COMMIT = "marrow.ctl.pack.swap_commit";
    public static final String CTL_SWAP_ABORT = "marrow.ctl.pack.swap_abort";
    public static final String CTL_CFG_SET_REMOTE_SCOPE = "marrow.ctl.cfg.set_remote_scope";

    private static final int PACK_SWAP_ERR_BUDGET = -10;
    private static final int PACK_SWAP_ERR_POLICY = -12;

    private static final Duration PLAN_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration APPLY_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration VERIFY_DATA_TIMEOUT = Duration.ofSeconds(120);
    /** Outer wall-clock cap for {@code marrow sync --compile-source} (CLI enforces 60 s build / 10 s exporter). */
    private static final Duration COMPILE_SOURCE_TIMEOUT = Duration.ofSeconds(150);
    private static final int MAX_SYNC_STDOUT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SYNC_STDERR_BYTES = 262_144;
    /** Heartbeat interval: 80 client ticks (4 s, strictly <= 5 s per MPS1 contract). */
    private static final int HEARTBEAT_INTERVAL_TICKS = 80;

    // Netty -> mc.execute S2C queue bounds (prevents OOM from a malicious server flooding frames).
    static final int MAX_QUEUED_S2C_OFFERS = 4;
    static final int MAX_QUEUED_S2C_DATA_CHUNKS = 4;
    static final int MAX_QUEUED_S2C_DATA_BYTES = 2 * 1024 * 1024;
    static final int MAX_QUEUED_S2C_CFG_FRAMES = 16;
    static final int MAX_QUEUED_S2C_CFG_BYTES = 2 * 1024 * 1024;

    private record ListenerMeta(Connection connection, ServerData serverData) {}

    private static final class ActiveSession {
        final long gen;
        final ClientConfigurationPacketListenerImpl listener;
        final Connection connection;
        final PackSyncCodec.Offer offer;
        final String rawAddress;
        final String fallbackName;
        final boolean isLan;
        final boolean isRealm;
        final String trustKey;
        final String serverDirKey;
        final Screen prevScreen;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicBoolean chunkViolationReported = new AtomicBoolean();
        final Map<Integer, Path> verifiedDataPaths = new HashMap<>();
        final Map<Integer, Path> stagedSourceFiles = new HashMap<>();
        final Map<Integer, Mc264DataClotTransfer.SourceCompileResult> compiledSources = new HashMap<>();

        Path cliExe;
        Path bloodExe;
        boolean allowSourceMods;
        Path manifestFile;
        MarrowPackConsentScreen screen;
        Mc264PackSync.SyncResult planResult;
        Mc264PackSync.SyncResult applyResult;
        volatile Mc264DataClotTransfer.ClientDownload dataDownload;
        boolean keepClientOnlyMods = true;
        boolean sensitiveConsented;
        boolean sourceConsented;
        boolean saveTrust;
        boolean waitingForReloadToSwap;
        boolean remoteCommitted;
        boolean samePackSkipped;
        byte[] pendingCfgSnapshot;
        int phase = PackSyncCodec.PHASE_PLANNING;
        int pct;
        int ticksSinceHeartbeat;

        ActiveSession(
            long gen,
            ClientConfigurationPacketListenerImpl listener,
            Connection connection,
            PackSyncCodec.Offer offer,
            String rawAddress,
            String fallbackName,
            boolean isLan,
            boolean isRealm,
            String trustKey,
            String serverDirKey,
            Screen prevScreen
        ) {
            this.gen = gen;
            this.listener = listener;
            this.connection = connection;
            this.offer = offer;
            this.rawAddress = rawAddress;
            this.fallbackName = fallbackName;
            this.isLan = isLan;
            this.isRealm = isRealm;
            this.trustKey = trustKey;
            this.serverDirKey = serverDirKey;
            this.prevScreen = prevScreen;
        }

        void cleanupFiles() {
            if (dataDownload != null) {
                dataDownload.close();
                dataDownload = null;
            }
            for (Path p : stagedSourceFiles.values()) {
                Mc264DataClotTransfer.deleteQuietly(p);
            }
            stagedSourceFiles.clear();
            if (manifestFile != null) {
                Mc264DataClotTransfer.deleteQuietly(manifestFile);
                manifestFile = null;
            }
        }
    }

    private final Mc264Adapter adapter;
    private final HostCoreRuntime runtime;
    private final TrustedServersStore trustedStore;
    private final ExecutorService worker;
    private final AtomicLong sessionGen = new AtomicLong();
    private final AtomicLong swapGen = new AtomicLong();
    private final AtomicReference<Process> activeProcess = new AtomicReference<>();
    private final Map<ClientCommonPacketListenerImpl, ListenerMeta> listenerMeta =
        Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<ClientCommonPacketListenerImpl> offerSeenListeners =
        Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<Connection> disconnectionHandled =
        Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    // Preserves the transferred host:port across later ClientboundStartConfigurationPacket reconfigs
    // on the same Connection (vanilla retains Server A's ServerData.ip on transfer).
    private final Map<Connection, String> transferredAddresses =
        Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicInteger queuedS2cOffers = new AtomicInteger();
    private final AtomicInteger queuedS2cDataChunks = new AtomicInteger();
    private final AtomicInteger queuedS2cDataBytes = new AtomicInteger();
    private final AtomicInteger queuedS2cCfgFrames = new AtomicInteger();
    private final AtomicInteger queuedS2cCfgBytes = new AtomicInteger();

    private volatile ActiveSession session;
    private volatile boolean swappedFromBaseline;
    private volatile boolean samePackRemoteActive;
    private volatile boolean activeRemoteHasServerModIds;
    private volatile String activeRemoteServerKey;
    private volatile Connection activeRemoteConnection;
    private volatile boolean pendingBaselineRestore;
    private volatile boolean transferDeferred;
    private volatile boolean suppressNextDisconnectRollback;
    private volatile boolean inTransferStartConnecting;
    private volatile String pendingTransferAddress;
    private volatile CompletableFuture<Void> activeReloadFuture;
    private volatile boolean closed;

    public Mc264PackSyncClient(Mc264Adapter adapter) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        this.runtime = adapter.runtime();
        this.trustedStore = new TrustedServersStore(this.runtime.gameDir(), this.runtime.diagnostics());
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "marrow-pack-sync");
            t.setDaemon(true);
            return t;
        });
    }

    // -------------------------------------------------------------------------
    // Static bytecode-hook entrypoints (called by Mc264Hooks CLIENT_HOOKS)
    // -------------------------------------------------------------------------

    public static void onClientListenerInit(
        ClientCommonPacketListenerImpl listener,
        Connection connection,
        ServerData serverData
    ) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || listener == null) {
            return;
        }
        Mc264PackSyncClient self = ad.packSyncClient();
        if (self != null) {
            self.listenerMeta.put(listener, new ListenerMeta(connection, serverData));
            String pendingAddr = self.pendingTransferAddress;
            if (pendingAddr != null && connection != null && !connection.isMemoryConnection()) {
                self.transferredAddresses.putIfAbsent(connection, pendingAddr);
            }
        }
    }

    public static void onClientListenerDisconnect(
        ClientCommonPacketListenerImpl listener,
        boolean isTransferring
    ) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        Mc264PackSyncClient self = ad.packSyncClient();
        if (self == null) {
            return;
        }
        if (listener != null) {
            ListenerMeta meta = self.listenerMeta.get(listener);
            if (meta != null && meta.connection() != null) {
                self.disconnectionHandled.add(meta.connection());
            }
        }
        if (isTransferring) {
            self.transferDeferred = true;
            self.suppressNextDisconnectRollback = true;
        } else {
            self.suppressNextDisconnectRollback = false;
            self.transferDeferred = false;
            self.pendingTransferAddress = null;
        }
    }

    public static void onClientTransferConnecting(ClientboundTransferPacket packet, boolean entering) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        Mc264PackSyncClient self = ad.packSyncClient();
        if (self == null) {
            return;
        }
        if (entering) {
            if (packet != null) {
                String norm = TrustedServersStore.normalizeServerKey(packet.host(), packet.port());
                self.pendingTransferAddress = norm != null ? norm : (packet.host() + ":" + packet.port());
            }
            self.inTransferStartConnecting = true;
        } else {
            self.inTransferStartConnecting = false;
        }
    }

    /**
     * Guards transfers from a modded Marrow server to a vanilla server (which never sends
     * {@code OFFER} before {@code ClientboundSelectKnownPacks}) so remote mods never stay loaded.
     */
    public static void onClientConfigSelectKnownPacks(ClientConfigurationPacketListenerImpl listener) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || listener == null) {
            return;
        }
        Mc264PackSyncClient self = ad.packSyncClient();
        Minecraft mc = ad.clientInstance();
        if (self == null || mc == null || !mc.isSameThread()) {
            return;
        }
        if (self.offerSeenListeners.contains(listener)) {
            return;
        }
        ListenerMeta cfgMeta = self.listenerMeta.get(listener);
        boolean isMemory = cfgMeta != null && cfgMeta.connection() != null && cfgMeta.connection().isMemoryConnection();
        if (!isMemory && !mc.isLocalServer() && !mc.hasSingleplayerServer()) {
            if (Mc264VanillaBlockLight.suppressForRemoteVanilla()) {
                ad.invalidateBlockExtraPublish();
            }
        }
        if (!self.transferDeferred && !self.samePackRemoteActive) {
            return;
        }
        boolean wasDeferred = self.transferDeferred;
        self.transferDeferred = false;
        self.pendingTransferAddress = null;
        if (!self.swappedFromBaseline) {
            if (self.samePackRemoteActive) {
                self.activeRemoteConnection = null;
                self.clearSamePackRemoteConfig();
            }
            return;
        }
        if (!wasDeferred) {
            return;
        }
        if (self.isSafeToSwap(mc)) {
            self.restoreBaselineNowOrDefer(mc, true);
        } else {
            self.pendingBaselineRestore = true;
            ListenerMeta meta = self.listenerMeta.get(listener);
            self.disconnectListener(
                mc,
                meta != null ? meta.connection() : null,
                "Restoring local modpack after server transfer. Please reconnect."
            );
        }
    }

    // -------------------------------------------------------------------------
    // Queries used by Mc264Adapter
    // -------------------------------------------------------------------------

    /**
     * Returns {@code true} while a remote server's pack or same-pack remote session is active,
     * including during {@code CONFIGURATION} ({@code mc.level == null}), transfers, and deferred
     * baseline restores.
     */
    public boolean isRemotePackActive() {
        ActiveSession s = this.session;
        return swappedFromBaseline || samePackRemoteActive || (s != null && s.remoteCommitted);
    }

    public boolean isSwappedFromBaseline() {
        return swappedFromBaseline;
    }

    /** Returns {@code true} when {@code listener} already received an {@code MPS1} {@code OFFER}. */
    public boolean hasSeenOffer(ClientCommonPacketListenerImpl listener) {
        return listener != null && offerSeenListeners.contains(listener);
    }

    // -------------------------------------------------------------------------
    // Netty-thread S2C payload handlers
    // -------------------------------------------------------------------------

    /** Handles an inbound S2C {@code marrow:pack_sync} frame on the Netty IO thread. */
    public void onClientPackSyncPayload(ClientCommonPacketListenerImpl listener, byte[] data) {
        if (closed || !(listener instanceof ClientConfigurationPacketListenerImpl cfgListener) || data == null) {
            return;
        }
        if (data.length > PackSyncCodec.MAX_S2C_FRAME_BYTES) {
            return;
        }
        Minecraft mc = adapter.clientInstance();
        if (mc == null) {
            return;
        }
        ListenerMeta meta = listenerMeta.get(cfgListener);
        if (meta != null && meta.connection() != null && meta.connection().isMemoryConnection()) {
            return;
        }
        final PackSyncCodec.Mps1Message msg;
        try {
            msg = PackSyncCodec.decodeMps1(data, false);
        } catch (IllegalArgumentException e) {
            runtime.diagnostics().warn("PACK_SYNC_S2C_INVALID",
                "Rejected malformed MPS1 S2C frame (" + data.length + " B): " + e.getMessage());
            // If a server sent a malformed or policy-violating OFFER (for example a spoofed URL key),
            // fail closed by declining and disconnecting cleanly.
            if (data.length >= 12
                && Mc264PackSync.le32(data, 0) == PackSyncCodec.MPS1_MAGIC
                && (data[6] & 0xFF) == PackSyncCodec.MPS1_MSG_OFFER
                && offerSeenListeners.add(cfgListener)) {
                int nonce = Mc264PackSync.le32(data, 8);
                String reason = "Rejected unsafe server modpack offer: "
                    + MarrowPackSyncTask.sanitizeReason(e.getMessage());
                sendPackSync(cfgListener, PackSyncCodec.encodeDecline(
                    nonce, PackSyncCodec.DECLINE_POLICY_REJECT,
                    Mc264PackSync.truncateUtf8(reason, PackSyncCodec.MPS1_MAX_DECLINE_MSG_BYTES)
                ));
                if (tryReserveCount(queuedS2cOffers, MAX_QUEUED_S2C_OFFERS)) {
                    executeBounded(mc,
                        () -> disconnectListener(mc, meta != null ? meta.connection() : null, reason),
                        () -> releaseCount(queuedS2cOffers));
                }
            }
            return;
        }
        if (msg instanceof PackSyncCodec.Offer offer) {
            if (!offerSeenListeners.add(cfgListener)) {
                runtime.diagnostics().warn("PACK_SYNC_DUP_OFFER",
                    "Ignored duplicate MPS1 OFFER on the same configuration listener.");
                return;
            }
            if (!tryReserveCount(queuedS2cOffers, MAX_QUEUED_S2C_OFFERS)) {
                runtime.diagnostics().warn("PACK_SYNC_S2C_BACKPRESSURE",
                    "Dropped MPS1 OFFER: client offer queue is full.");
                return;
            }
            // Fail closed on remote source-mod offers unless -Dmarrow.allow-source-mods=true
            // AND a local blood toolchain binary is available (no subprocess on the Netty thread).
            boolean allowSrc = runtime.isAllowSourceMods();
            Path bloodExe = allowSrc ? runtime.resolveBloodToolchain() : null;
            String srcGateErr = Mc264PackSync.checkSourceOfferGate(offer.manifest(), allowSrc, bloodExe);
            if (srcGateErr != null) {
                runtime.diagnostics().warn("PACK_SYNC_SOURCE_REJECTED", srcGateErr);
                sendPackSync(cfgListener, PackSyncCodec.encodeDecline(
                    offer.nonce(),
                    PackSyncCodec.DECLINE_POLICY_REJECT,
                    Mc264PackSync.truncateUtf8(srcGateErr, PackSyncCodec.MPS1_MAX_DECLINE_MSG_BYTES)
                ));
                executeBounded(mc,
                    () -> disconnectListener(mc, meta != null ? meta.connection() : null, srcGateErr),
                    () -> releaseCount(queuedS2cOffers));
                return;
            }
            // Send HELLO immediately on the Netty thread, strictly before handlePing runs on packetProcessor.
            byte[] hello = PackSyncCodec.encodeHello(
                offer.nonce(),
                runtime.mcVersion(),
                VersionPolicy.BMOD_ABI_VERSION,
                Mc264PackSync.computeClientHelloFlags(allowSrc, bloodExe),
                Mc264PackSync.detectHostTarget()
            );
            sendPackSync(cfgListener, hello);
            executeBounded(mc,
                () -> handleOfferOnMain(mc, cfgListener, meta, offer),
                () -> releaseCount(queuedS2cOffers));
        } else if (msg instanceof PackSyncCodec.DataChunk chunk) {
            ActiveSession cur = this.session;
            if (cur == null || cur.listener != cfgListener || cur.offer.nonce() != chunk.nonce()) {
                return;
            }
            long expectedGen = cur.gen;
            if (cur.dataDownload == null) {
                // Fail closed without retaining the unsolicited chunk payload in mc.execute's queue.
                if (cur.chunkViolationReported.compareAndSet(false, true)) {
                    mc.execute(() -> {
                        if (isCurrent(expectedGen)) {
                            declineAndDisconnect(mc, cur, PackSyncCodec.DECLINE_VERIFY_FAIL,
                                "Received unsolicited DATA_CHUNK from server.");
                        }
                    });
                }
                return;
            }
            int frameBytes = data.length;
            if (!tryReserveFramesAndBytes(
                queuedS2cDataChunks, queuedS2cDataBytes,
                MAX_QUEUED_S2C_DATA_CHUNKS, MAX_QUEUED_S2C_DATA_BYTES, frameBytes)) {
                runtime.diagnostics().warn("PACK_SYNC_S2C_BACKPRESSURE",
                    "Rejected excess queued MPS1 DATA_CHUNK (" + frameBytes + " B).");
                if (cur.chunkViolationReported.compareAndSet(false, true)) {
                    mc.execute(() -> {
                        if (isCurrent(expectedGen)) {
                            declineAndDisconnect(mc, cur, PackSyncCodec.DECLINE_VERIFY_FAIL,
                                "Server flooded DATA_CHUNK frames beyond the client queue limit.");
                        }
                    });
                }
                return;
            }
            executeBounded(mc,
                () -> handleDataChunkOnMain(mc, expectedGen, chunk),
                () -> releaseFramesAndBytes(queuedS2cDataChunks, queuedS2cDataBytes, frameBytes));
        }
    }

    /** Handles an inbound S2C {@code marrow:cfg_sync} frame on the Netty IO thread. */
    public void onClientCfgSyncPayload(ClientCommonPacketListenerImpl listener, byte[] data) {
        if (closed || listener == null || data == null || data.length > PackSyncCodec.MCS1_CFG_MAX_SNAPSHOT_BYTES) {
            return;
        }
        Minecraft mc = adapter.clientInstance();
        if (mc == null || adapter.currentServer() != null) {
            return;
        }
        ListenerMeta meta = listenerMeta.get(listener);
        if (meta != null && meta.connection() != null && meta.connection().isMemoryConnection()) {
            return;
        }
        boolean isConfig = listener instanceof ClientConfigurationPacketListenerImpl;
        boolean isPlay = listener instanceof ClientPacketListener;
        if (!isConfig && !isPlay) {
            return;
        }
        final PackSyncCodec.Mcs1Frame frame;
        try {
            frame = PackSyncCodec.decodeMcs1(data);
        } catch (IllegalArgumentException e) {
            runtime.diagnostics().warn("CFG_SYNC_S2C_INVALID",
                "Dropped malformed MCS1 S2C frame (" + data.length + " B): " + e.getMessage());
            return;
        }
        if (frame.msgType() == PackSyncCodec.MCS1_CFG_MSG_DELTA && !isPlay) {
            runtime.diagnostics().warn("CFG_SYNC_WRONG_PHASE", "Dropped MCS1 DELTA outside PLAY phase.");
            return;
        }
        if (frame.msgType() == PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT && !isConfig) {
            runtime.diagnostics().warn("CFG_SYNC_WRONG_PHASE", "Dropped MCS1 SNAPSHOT outside CONFIGURATION phase.");
            return;
        }
        int frameBytes = data.length;
        if (!tryReserveFramesAndBytes(
            queuedS2cCfgFrames, queuedS2cCfgBytes,
            MAX_QUEUED_S2C_CFG_FRAMES, MAX_QUEUED_S2C_CFG_BYTES, frameBytes)) {
            runtime.diagnostics().warn("CFG_SYNC_S2C_BACKPRESSURE",
                "Dropped MCS1 S2C frame (" + frameBytes + " B): client queue is full.");
            return;
        }
        byte[] raw = data.clone();
        executeBounded(mc,
            () -> handleCfgSyncOnMain(mc, listener, meta, frame, raw),
            () -> releaseFramesAndBytes(queuedS2cCfgFrames, queuedS2cCfgBytes, frameBytes));
    }

    // -------------------------------------------------------------------------
    // Main-thread lifecycle
    // -------------------------------------------------------------------------

    /** Runs periodic heartbeats, deferred swaps, transfer-abort detection, and deferred baseline restores. */
    public void onClientTick(Minecraft mc) {
        if (closed || mc == null) {
            return;
        }
        ActiveSession s = this.session;
        if (s != null) {
            if (s.connection != null) {
                if (!s.connection.isConnected()) {
                    handleDisconnectedSession(mc, s);
                    return;
                }
                // In 26.4.1, ConnectScreen$1 never sets Minecraft.pendingConnection; only
                // ConnectScreen.tick() and ServerReconfigScreen.tick() drive Connection.tick().
                // Gui.tick() already ticked those two screens, so tick here whenever another
                // screen (such as MarrowPackConsentScreen) is active, without double-ticking.
                Screen cur = mc.gui != null ? mc.gui.screen() : null;
                if (!(cur instanceof ConnectScreen) && !(cur instanceof ServerReconfigScreen)) {
                    s.connection.tick();
                    if (!isCurrent(s.gen)) {
                        return;
                    }
                    if (!s.connection.isConnected()) {
                        handleDisconnectedSession(mc, s);
                        return;
                    }
                }
            }
            s.ticksSinceHeartbeat++;
            if (s.ticksSinceHeartbeat >= HEARTBEAT_INTERVAL_TICKS) {
                sendProgress(s, s.phase, s.pct);
            }
            if (s.waitingForReloadToSwap && isSafeToSwap(mc)) {
                s.waitingForReloadToSwap = false;
                executeRemoteSwap(mc, s);
            }
            return;
        }
        // Keep a post-READY configuring connection pumped if prevScreen was absent.
        Connection activeConn = this.activeRemoteConnection;
        if (activeConn != null && mc.level == null && mc.getConnection() == null
            && activeConn.getPacketListener() instanceof ClientConfigurationPacketListenerImpl) {
            Screen cur = mc.gui != null ? mc.gui.screen() : null;
            if (!(cur instanceof ConnectScreen)
                && !(cur instanceof ServerReconfigScreen)
                && !(cur instanceof net.minecraft.client.gui.screens.multiplayer.CodeOfConductScreen)) {
                if (activeConn.isConnected()) {
                    activeConn.tick();
                } else {
                    handleDisconnectionOnce(activeConn);
                }
            }
        }
        if (transferDeferred && !inTransferStartConnecting && mc.level == null) {
            Screen scr = mc.gui != null ? mc.gui.screen() : null;
            boolean hasOverlay = mc.gui != null && mc.gui.overlay() != null;
            if (!isActiveConnectingScreen(scr, hasOverlay)) {
                transferDeferred = false;
                pendingTransferAddress = null;
                if (swappedFromBaseline) {
                    pendingBaselineRestore = true;
                } else if (samePackRemoteActive) {
                    clearSamePackRemoteConfig();
                }
            }
        }
        if (pendingBaselineRestore && isSafeToSwap(mc)) {
            restoreBaselineNowOrDefer(mc, true);
        }
    }

    /** Called from {@link Mc264Adapter#onClientDisconnect(Minecraft)} on the client main thread. */
    public void onClientDisconnect(Minecraft mc) {
        cancelActiveSession();
        this.activeRemoteConnection = null;
        // Minecraft.disconnect() calls dropAllTasks(), which discards queued mc.execute() runnables
        // without running their finally blocks; reset the S2C queue counters here.
        this.queuedS2cOffers.set(0);
        this.queuedS2cDataChunks.set(0);
        this.queuedS2cDataBytes.set(0);
        this.queuedS2cCfgFrames.set(0);
        this.queuedS2cCfgBytes.set(0);
        if (closed) {
            return;
        }
        if (suppressNextDisconnectRollback) {
            suppressNextDisconnectRollback = false;
            return;
        }
        if (inTransferStartConnecting) {
            return;
        }
        transferDeferred = false;
        pendingTransferAddress = null;
        boolean wasLightSuppressed = Mc264VanillaBlockLight.isSuppressedForRemoteVanilla();
        if (swappedFromBaseline) {
            Mc264VanillaBlockLight.setSuppressedForRemoteVanilla(false);
            // Never call marrow.ctl.cfg.server_clear while remote .bmods are still loaded;
            // swap_begin(baseline) flushes remote_cfg_dir and clears server_overlay during teardown.
            restoreBaselineNowOrDefer(mc, true);
        } else if (samePackRemoteActive) {
            clearSamePackRemoteConfig();
            if (wasLightSuppressed) {
                Mc264VanillaBlockLight.clearRemoteVanillaSuppression(
                    runtime.vanillaBlockLightDefs(), runtime.diagnostics());
                adapter.invalidateBlockExtraPublish();
            }
        } else if (Mc264RegistrySwap.isAppendModeDirty()) {
            Mc264VanillaBlockLight.setSuppressedForRemoteVanilla(false);
            restoreBaselineNowOrDefer(mc, true);
        } else if (wasLightSuppressed) {
            Mc264VanillaBlockLight.clearRemoteVanillaSuppression(
                runtime.vanillaBlockLightDefs(), runtime.diagnostics());
            adapter.invalidateBlockExtraPublish();
        }
    }

    /** Stops any running {@code marrow} CLI subprocess, cleans temp files, and shuts down the worker. */
    public void close() {
        closed = true;
        cancelActiveSession();
        activeRemoteConnection = null;
        worker.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // Main-thread OFFER -> plan -> consent -> apply -> data_only -> swap
    // -------------------------------------------------------------------------

    private void handleOfferOnMain(
        Minecraft mc,
        ClientConfigurationPacketListenerImpl listener,
        ListenerMeta meta,
        PackSyncCodec.Offer offer
    ) {
        if (closed || adapter.currentServer() != null || mc.hasSingleplayerServer()) {
            return;
        }
        Connection conn = meta != null ? meta.connection() : null;
        if (conn != null && (!conn.isConnected() || conn.isMemoryConnection())) {
            return;
        }
        // Duplicate OFFER on the same configuration listener is ignored regardless of nonce.
        ActiveSession existing = this.session;
        if (existing != null && existing.listener == listener) {
            return;
        }
        Screen carriedPrev = existing != null ? existing.prevScreen : null;
        cancelActiveSession();
        this.pendingBaselineRestore = false;
        this.transferDeferred = false;

        ServerData sd = meta != null ? meta.serverData() : null;
        if (sd == null) {
            sd = mc.getCurrentServer();
        }
        String transferredAddr = conn != null ? this.transferredAddresses.get(conn) : null;
        if (transferredAddr == null && this.pendingTransferAddress != null) {
            transferredAddr = this.pendingTransferAddress;
            if (conn != null) {
                this.transferredAddresses.put(conn, transferredAddr);
            }
        }
        this.pendingTransferAddress = null;
        String rawAddr = resolveRawAddress(transferredAddr, sd, conn);
        String fallbackName = sd != null ? sd.name : offer.manifest().serverName();
        boolean isLan = sd != null && sd.isLan();
        boolean isRealm = sd != null && sd.isRealm();
        String trustKey = (!isLan && !isRealm) ? TrustedServersStore.normalizeServerKey(rawAddr) : null;
        String serverDirKey = HostCoreRuntime.remoteServerDirKey(rawAddr, fallbackName, isLan, isRealm);
        Screen prevScreen = mc.gui != null ? mc.gui.screen() : null;
        if (prevScreen instanceof MarrowPackConsentScreen) {
            prevScreen = carriedPrev;
        }

        long gen = sessionGen.incrementAndGet();
        ActiveSession s = new ActiveSession(
            gen, listener, conn, offer, rawAddr, fallbackName, isLan, isRealm, trustKey, serverDirKey, prevScreen
        );
        this.session = s;

        // 1. Version / ABI / SDK compatibility check.
        if (offer.mcCode() != runtime.mcVersion()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_INCOMPATIBLE,
                "Incompatible Minecraft version: server is " + VersionPolicy.formatMc(offer.mcCode())
                    + ", client is " + VersionPolicy.formatMc(runtime.mcVersion()) + ".");
            return;
        }
        if (offer.bmodAbi() != VersionPolicy.BMOD_ABI_VERSION) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_INCOMPATIBLE,
                "Incompatible Marrow .bmod ABI: server is v" + offer.bmodAbi()
                    + ", client is v" + VersionPolicy.BMOD_ABI_VERSION + ".");
            return;
        }
        boolean hasBinaryEntries = false;
        boolean hasUnlistedBinary = false;
        boolean hasSourceEntries = false;
        for (PackSyncCodec.ManifestEntry e : offer.manifest().entries()) {
            if (!PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(e.kind())) {
                hasBinaryEntries = true;
            }
            if (PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(e.kind())) {
                hasUnlistedBinary = true;
            }
            if (PackSyncCodec.ENTRY_KIND_SOURCE.equals(e.kind())) {
                hasSourceEntries = true;
            }
        }
        if (hasSourceEntries) {
            boolean allowSrc = runtime.isAllowSourceMods();
            Path bloodExe = allowSrc ? runtime.resolveBloodToolchain() : null;
            String srcGateErr = Mc264PackSync.checkSourceOfferGate(offer.manifest(), allowSrc, bloodExe);
            if (srcGateErr != null) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT, srcGateErr);
                return;
            }
            s.allowSourceMods = true;
            s.bloodExe = bloodExe;
        }
        if (hasBinaryEntries && offer.sdkSchemaHash() != 0L
            && !VersionPolicy.isCompatibleSdkSchemaHash(offer.sdkSchemaHash())) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_INCOMPATIBLE,
                "Server Marrow SDK schema " + VersionPolicy.hex64(offer.sdkSchemaHash())
                    + " is incompatible with this client (" + VersionPolicy.hex64(VersionPolicy.SDK_SCHEMA_HASH) + ").");
            return;
        }

        // 2. Same-pack 0 ms skip (and empty-server fast path).
        long curReqHash = runtime.requiredPackHash();
        long curRegDigest = Mc264RegistrySwap.vanillaSnapshot() != null
            ? Mc264RegistrySwap.computeRegistryIdDigest()
            : 0L;
        long curCanonHash = computeCurrentCanonicalContentHash();
        boolean emptyOffer = offer.manifest().entries().isEmpty()
            && offer.requiredPackHash() == 0L
            && offer.registryIdDigest() == 0L
            && offer.canonicalContentHash() == 0L;

        if (!Mc264RegistrySwap.isAppendModeDirty()) {
            if (emptyOffer && !swappedFromBaseline && curReqHash == 0L && curRegDigest == 0L && curCanonHash == 0L) {
                completeSamePackSkip(mc, s, curReqHash, curCanonHash, curRegDigest);
                return;
            }
            if (!emptyOffer && canSkipSamePack(offer, serverDirKey, curReqHash, curCanonHash, curRegDigest)) {
                completeSamePackSkip(mc, s, curReqHash, curCanonHash, curRegDigest);
                return;
            }
        }

        // 3. Empty server when client currently has .Both / MCNT mods (or was swapped from Server A):
        //    swap straight to 0 server slots + retained client-only mods with no CLI or prompt.
        if (emptyOffer) {
            s.applyResult = new Mc264PackSync.SyncResult(
                true, "apply", offer.manifest().serverName(), "", "", 0L, 0L, 0L, List.of(), List.of(), false
            );
            s.keepClientOnlyMods = true;
            s.sensitiveConsented = false;
            s.saveTrust = false;
            beginSwapWhenSafe(mc, s);
            return;
        }

        // 4. Resolve trusted marrow CLI strictly via HostCoreRuntime.resolveMarrowCli().
        Path cli = runtime.resolveMarrowCli();
        if (cli == null) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_NO_CLI,
                "Marrow CLI binary was not found beside the runtime library. "
                    + "Reinstall Marrow from https://marrowmc.com (or pass -Dmarrow.cli=<path>) to auto-sync modpacks.");
            return;
        }
        s.cliExe = cli;

        // 5. Write validated manifest JSON to a private temp file under <gameDir>/.marrow/tmp.
        try {
            Path tmpDir = runtime.gameDir().toAbsolutePath().normalize().resolve(".marrow").resolve("tmp");
            Files.createDirectories(tmpDir);
            s.manifestFile = Files.createTempFile(tmpDir, "marrow-offer-" + gen + "-", ".json");
            Files.writeString(s.manifestFile, offer.manifestJson(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL,
                "Failed writing temporary server manifest: " + e.getMessage());
            return;
        }

        // 6. Open consent screen in PLANNING mode and run `marrow sync --plan` off the main thread.
        String label = !offer.manifest().serverName().isEmpty()
            ? offer.manifest().serverName()
            : (fallbackName != null ? fallbackName : "Marrow Server");
        MarrowPackConsentScreen screen = new MarrowPackConsentScreen(
            label,
            trustKey != null ? trustKey : rawAddr,
            new MarrowPackConsentScreen.Callbacks() {
                @Override
                public void onJoin(boolean keepClient, boolean sensOk, boolean srcOk, boolean alwaysTrust) {
                    if (!isCurrent(gen)) {
                        return;
                    }
                    beginApply(mc, s, keepClient, sensOk, srcOk, alwaysTrust);
                }

                @Override
                public void onCancel() {
                    if (!isCurrent(gen)) {
                        return;
                    }
                    declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_USER_CANCEL, "Modpack sync cancelled.");
                }
            }
        );
        s.screen = screen;
        if (mc.gui != null) {
            mc.gui.setScreen(screen);
        }
        sendProgress(s, PackSyncCodec.PHASE_PLANNING, 0);

        String regOverride = localRegistryOverride();
        List<Path> localClots = hasUnlistedBinary ? runtime.localBaselineClots() : List.of();
        final boolean passAllowSource = hasSourceEntries && s.allowSourceMods && s.bloodExe != null;
        final Path planBloodExe = s.bloodExe;
        List<String> argv = Mc264PackSync.buildSyncCommand(
            cli, s.manifestFile, false, regOverride, runtime.gameDir(), localClots, passAllowSource
        );
        final Path planManifestPath = s.manifestFile;
        submitWorker(() -> {
            final Mc264DataClotTransfer.CliRunResult run;
            try {
                run = Mc264DataClotTransfer.runBoundedCli(
                    argv, PLAN_TIMEOUT, MAX_SYNC_STDOUT_BYTES, MAX_SYNC_STDERR_BYTES,
                    null, activeProcess, () -> !isCurrent(gen) || s.cancelled.get(),
                    passAllowSource ? (env -> Mc264DataClotTransfer.sanitizeSandboxProcessEnv(env, planBloodExe)) : null
                );
            } finally {
                if (s.cancelled.get() || !isCurrent(gen)) {
                    Mc264DataClotTransfer.deleteQuietly(planManifestPath);
                }
            }
            mc.execute(() -> onPlanFinished(mc, s, run));
        }, () -> declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL, "Pack sync worker is unavailable."));
    }

    private void onPlanFinished(Minecraft mc, ActiveSession s, Mc264DataClotTransfer.CliRunResult run) {
        if (!isCurrent(s.gen) || run.cancelled()) {
            return;
        }
        if (run.timedOut()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL, "Timed out checking server modpack.");
            return;
        }
        if (run.ioError() != null) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL,
                "Failed running marrow sync --plan: " + run.ioError());
            return;
        }
        if (run.stdoutTruncated()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "marrow sync --plan output exceeded size limit.");
            return;
        }
        Mc264PackSync.SyncResult plan = Mc264PackSync.parseSyncResult(
            run.stdout(), run.exitCode(), "plan", s.allowSourceMods
        );
        if (!plan.ok()) {
            declineAndDisconnect(mc, s, plan.declineReasonCode(), plan.errorSummary());
            return;
        }
        List<PackSyncCodec.ManifestEntry> offerEntries = s.offer.manifest().entries();
        if (plan.mods().size() != offerEntries.size()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "marrow sync --plan entry count did not match server offer.");
            return;
        }
        for (int i = 0; i < offerEntries.size(); i++) {
            PackSyncCodec.ManifestEntry oe = offerEntries.get(i);
            Mc264PackSync.SyncModReport pm = plan.mods().get(i);
            if (!oe.id().equals(pm.id()) || !oe.version().equals(pm.version()) || !oe.kind().equals(pm.kind())) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                    "marrow sync --plan entry " + i + " did not match server offer.");
                return;
            }
            if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(oe.kind())
                && (!pm.blake3().equalsIgnoreCase(oe.blake3()) || pm.size() != oe.size())) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                    "marrow sync --plan data_only digest/size mismatch for '" + oe.id() + "'.");
                return;
            }
            if (PackSyncCodec.ENTRY_KIND_SOURCE.equals(oe.kind())
                && (!pm.blake3().equalsIgnoreCase(oe.blake3()) || pm.size() != oe.totalTransferBytes())) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                    "marrow sync --plan source digest/size mismatch for '" + oe.id() + "'.");
                return;
            }
        }
        s.planResult = plan;

        // Check TrustedServersStore auto-trust (Path A only, never source mods, zero sensitive/denied caps).
        List<TrustedServersStore.PlannedModCaps> plannedCaps = plan.toPlannedCaps();
        boolean canAlwaysTrust = s.trustKey != null
            && !plan.hasSourceMods()
            && TrustedServersStore.canOfferAlwaysTrust(plannedCaps);
        if (canAlwaysTrust) {
            TrustedServersStore.TrustDecision decision = trustedStore.evaluateAutoTrust(
                s.trustKey, s.offer.requiredPackHash(), s.offer.canonicalContentHash(), plannedCaps
            );
            if (decision.trusted()) {
                beginApply(mc, s, decision.keepClientOnlyMods(), false, false, false);
                return;
            }
        }

        // Compute retainable local client-only mod count for the checkbox label.
        HashSet<String> serverIds = new HashSet<>();
        for (Mc264PackSync.SyncModReport m : plan.mods()) {
            serverIds.add(m.id());
        }
        int retainable = Mc264PackSync.countRetainableClientOnly(runtime.localBaselineClots(), serverIds);
        if (s.screen != null) {
            s.screen.showPlan(plan, canAlwaysTrust, retainable);
        }
        sendProgress(s, PackSyncCodec.PHASE_PROMPT, 0);

        // Deterministic headless E2E hook (honored strictly when -Dmarrow.headless=true;
        // NEVER auto-accepts offers containing remote source mods).
        Mc264PackSync.AutoConsentAction autoAction = Mc264PackSync.resolveHeadlessAutoConsent(
            runtime.isHeadless(),
            System.getProperty(Mc264PackSync.PROP_AUTO_CONSENT, ""),
            plan.hasSensitiveCaps(),
            plan.hasSourceMods()
        );
        switch (autoAction) {
            case DECLINE -> declineAndDisconnect(
                mc, s, PackSyncCodec.DECLINE_USER_CANCEL, "Modpack sync declined (headless auto)."
            );
            case REFUSE_SOURCE -> declineAndDisconnect(
                mc, s, PackSyncCodec.DECLINE_POLICY_REJECT,
                "Remote source mods cannot be auto-accepted via -Dmarrow.packsync.auto; "
                    + "explicit interactive consent is required."
            );
            case ACCEPT -> beginApply(mc, s, true, false, false, false);
            case ACCEPT_SENSITIVE -> beginApply(mc, s, true, true, false, false);
            case PROMPT -> {
                // Wait for explicit interactive user consent on MarrowPackConsentScreen.
            }
        }
    }

    private void beginApply(
        Minecraft mc,
        ActiveSession s,
        boolean keepClientOnlyMods,
        boolean sensitiveConsented,
        boolean sourceConsented,
        boolean saveTrust
    ) {
        if (!isCurrent(s.gen) || s.planResult == null) {
            return;
        }
        if (s.planResult.hasSensitiveCaps() && !sensitiveConsented) {
            return;
        }
        boolean hasSource = s.planResult.hasSourceMods();
        if (hasSource && (!s.allowSourceMods || s.bloodExe == null || !sourceConsented)) {
            return;
        }
        s.keepClientOnlyMods = keepClientOnlyMods;
        s.sensitiveConsented = s.planResult.hasSensitiveCaps() && sensitiveConsented;
        s.sourceConsented = hasSource && sourceConsented;
        s.saveTrust = saveTrust
            && s.trustKey != null
            && !hasSource
            && !s.planResult.hasSensitiveCaps()
            && TrustedServersStore.canOfferAlwaysTrust(s.planResult.toPlannedCaps());

        updateProgress(s, PackSyncCodec.PHASE_DOWNLOADING, 5, "Downloading and verifying mods...", false);

        boolean hasUnlisted = false;
        for (PackSyncCodec.ManifestEntry e : s.offer.manifest().entries()) {
            if (PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(e.kind())) {
                hasUnlisted = true;
                break;
            }
        }
        String regOverride = localRegistryOverride();
        List<Path> localClots = hasUnlisted ? runtime.localBaselineClots() : List.of();
        final boolean passAllowSource = hasSource && s.allowSourceMods && s.sourceConsented && s.bloodExe != null;
        final Path applyBloodExe = s.bloodExe;
        List<String> argv = Mc264PackSync.buildSyncCommand(
            s.cliExe, s.manifestFile, true, regOverride, runtime.gameDir(), localClots, passAllowSource
        );
        long plannedTotal = Math.max(1L, s.planResult.totalSizeBytes());
        HashMap<String, Long> doneByMod = new HashMap<>();
        final Path applyManifestPath = s.manifestFile;
        submitWorker(() -> {
            final Mc264DataClotTransfer.CliRunResult run;
            try {
                run = Mc264DataClotTransfer.runBoundedCli(
                    argv,
                    APPLY_TIMEOUT,
                    MAX_SYNC_STDOUT_BYTES,
                    MAX_SYNC_STDERR_BYTES,
                    line -> {
                        Mc264PackSync.SyncProgressEvent ev = Mc264PackSync.parseProgressLine(line);
                        if (ev == null) {
                            return;
                        }
                        long sum;
                        synchronized (doneByMod) {
                            doneByMod.put(ev.id(), Long.valueOf(ev.doneBytes()));
                            sum = 0L;
                            for (Long v : doneByMod.values()) {
                                sum += v.longValue();
                            }
                        }
                        int pct = (int) Math.min(75L, Math.max(5L, (sum * 70L) / plannedTotal + 5L));
                        int phase = "verify".equals(ev.phase())
                            ? PackSyncCodec.PHASE_VERIFYING
                            : PackSyncCodec.PHASE_DOWNLOADING;
                        String text = ("verify".equals(ev.phase()) ? "Verifying " : "Downloading ") + ev.id() + "...";
                        mc.execute(() -> {
                            if (isCurrent(s.gen)) {
                                updateProgress(s, phase, pct, text, false);
                            }
                        });
                    },
                    activeProcess,
                    () -> !isCurrent(s.gen) || s.cancelled.get(),
                    passAllowSource ? (env -> Mc264DataClotTransfer.sanitizeSandboxProcessEnv(env, applyBloodExe)) : null
                );
            } finally {
                if (s.cancelled.get() || !isCurrent(s.gen)) {
                    Mc264DataClotTransfer.deleteQuietly(applyManifestPath);
                }
            }
            mc.execute(() -> onApplyFinished(mc, s, run));
        }, () -> declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL, "Pack sync worker is unavailable."));
    }

    private void onApplyFinished(Minecraft mc, ActiveSession s, Mc264DataClotTransfer.CliRunResult run) {
        if (!isCurrent(s.gen) || run.cancelled()) {
            return;
        }
        if (run.timedOut()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL, "Timed out downloading server modpack.");
            return;
        }
        if (run.ioError() != null) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL,
                "Failed running marrow sync --apply: " + run.ioError());
            return;
        }
        if (run.stdoutTruncated()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "marrow sync --apply output exceeded size limit.");
            return;
        }
        Mc264PackSync.SyncResult applied = Mc264PackSync.parseSyncResult(
            run.stdout(), run.exitCode(), "apply", s.allowSourceMods && s.sourceConsented
        );
        if (!applied.ok()) {
            declineAndDisconnect(mc, s, applied.declineReasonCode(), applied.errorSummary());
            return;
        }
        List<Mc264PackSync.SyncModReport> plannedMods = s.planResult.mods();
        List<Mc264PackSync.SyncModReport> appliedMods = applied.mods();
        if (appliedMods.size() != plannedMods.size()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "marrow sync --apply entry count changed from --plan.");
            return;
        }
        // Fail closed if any mod's identity, kind, or capabilities escalated between --plan and --apply.
        List<Mc264DataClotTransfer.PendingEntry> missingData = new ArrayList<>();
        for (int i = 0; i < appliedMods.size(); i++) {
            Mc264PackSync.SyncModReport pm = plannedMods.get(i);
            Mc264PackSync.SyncModReport am = appliedMods.get(i);
            if (!pm.id().equals(am.id()) || !pm.version().equals(am.version()) || !pm.kind().equals(am.kind())) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                    "Mod list changed between plan and apply for '" + pm.id() + "'.");
                return;
            }
            if ((am.capsMask() & ~pm.capsMask()) != 0L
                || (am.allowedSvcMask() & ~pm.allowedSvcMask()) != 0L
                || (am.sensitiveSvcMask() & ~pm.sensitiveSvcMask()) != 0L) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT,
                    "Mod '" + am.id() + "' escalated capabilities between plan and apply.");
                return;
            }
            if (!pm.blake3().isEmpty() && !pm.blake3().equalsIgnoreCase(am.blake3())) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                    "Mod '" + am.id() + "' BLAKE3 digest changed between plan and apply.");
                return;
            }
            if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(am.kind())) {
                PackSyncCodec.ManifestEntry oe = s.offer.manifest().entries().get(i);
                if (!am.blake3().equalsIgnoreCase(oe.blake3()) || am.size() != oe.size()) {
                    declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                        "data_only mod '" + am.id() + "' digest or size did not match server offer.");
                    return;
                }
                if (!am.cached()) {
                    missingData.add(new Mc264DataClotTransfer.PendingEntry(
                        i, am.id(), am.version(), am.blake3(), (int) am.size(),
                        Mc264DataClotTransfer.EntryRole.DATA_ONLY
                    ));
                }
            } else if (PackSyncCodec.ENTRY_KIND_SOURCE.equals(am.kind())) {
                if (!s.allowSourceMods || !s.sourceConsented || s.bloodExe == null) {
                    declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT,
                        "Remote source mod '" + am.id() + "' requires opt-in and explicit consent.");
                    return;
                }
                PackSyncCodec.ManifestEntry oe = s.offer.manifest().entries().get(i);
                if (!am.blake3().equalsIgnoreCase(oe.blake3()) || am.size() != oe.totalTransferBytes()) {
                    declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                        "source mod '" + am.id() + "' digest or size did not match server offer.");
                    return;
                }
                if (!am.cached()) {
                    missingData.add(new Mc264DataClotTransfer.PendingEntry(
                        i, am.id(), am.version(), oe.blake3(), oe.size(),
                        Mc264DataClotTransfer.EntryRole.SOURCE_CODE
                    ));
                    if (oe.hasAssets()) {
                        missingData.add(new Mc264DataClotTransfer.PendingEntry(
                            PackSyncCodec.sourceAssetsEntryIdx(i), am.id(), am.version(),
                            oe.assetsBlake3(), oe.assetsSize(),
                            Mc264DataClotTransfer.EntryRole.SOURCE_ASSETS
                        ));
                    }
                } else if (am.clotPath().isEmpty()) {
                    declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                        "Cached source mod '" + am.id() + "' is missing its store path.");
                    return;
                }
            } else if (!am.cached() || am.clotPath().isEmpty()) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_FETCH_FAIL,
                    "Mod '" + am.id() + "' was not downloaded or cached.");
                return;
            }
        }
        s.applyResult = applied;

        if (missingData.isEmpty()) {
            beginSwapWhenSafe(mc, s);
            return;
        }

        // Start Path A.5 chunked download for uncached data_only entries.
        Path tmpDir = runtime.gameDir().toAbsolutePath().normalize().resolve(".marrow").resolve("tmp");
        try {
            s.dataDownload = new Mc264DataClotTransfer.ClientDownload(tmpDir, missingData);
        } catch (IllegalArgumentException e) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT, e.getMessage());
            return;
        }
        Mc264DataClotTransfer.NextRequest first = s.dataDownload.nextRequest();
        if (first == null) {
            beginSwapWhenSafe(mc, s);
            return;
        }
        updateProgress(s, PackSyncCodec.PHASE_DOWNLOADING, 75,
            "Downloading data pack " + missingData.get(0).id() + "...", false);
        sendPackSync(s.listener, PackSyncCodec.encodeDataReq(s.offer.nonce(), first.entryIdx(), first.offset()));
    }

    private void handleDataChunkOnMain(Minecraft mc, long expectedGen, PackSyncCodec.DataChunk chunk) {
        if (!isCurrent(expectedGen)) {
            return;
        }
        ActiveSession s = this.session;
        if (s == null) {
            return;
        }
        if (s.dataDownload == null) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "Received unsolicited DATA_CHUNK from server.");
            return;
        }
        Mc264DataClotTransfer.ChunkOutcome out = s.dataDownload.acceptChunk(chunk);
        switch (out.status()) {
            case ERROR -> declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL, out.error());
            case NEED_MORE -> {
                long total = Math.max(1L, s.dataDownload.totalExpectedBytes());
                int pct = 75 + (int) Math.min(10L, (s.dataDownload.totalReceivedBytes() * 10L) / total);
                Mc264DataClotTransfer.PendingEntry cur = s.dataDownload.currentEntry();
                String label = "Downloading data pack " + (cur != null ? cur.id() : "") + "...";
                updateProgress(s, PackSyncCodec.PHASE_DOWNLOADING, pct, label, false);
                Mc264DataClotTransfer.NextRequest next = out.nextRequest();
                sendPackSync(s.listener, PackSyncCodec.encodeDataReq(s.offer.nonce(), next.entryIdx(), next.offset()));
            }
            case ENTRY_COMPLETE -> {
                Mc264DataClotTransfer.PendingEntry done = out.completedEntry();
                Path tempFile = out.tempFile();
                switch (done.role()) {
                    case DATA_ONLY -> {
                        updateProgress(s, PackSyncCodec.PHASE_VERIFYING, 85,
                            "Verifying data pack " + done.id() + "...", true);
                        submitWorker(() -> {
                            Mc264DataClotTransfer.VerifyResult vr = Mc264DataClotTransfer.verifyAndStore(
                                s.cliExe, tempFile, done.blake3Hex(), done.expectedSize(),
                                VERIFY_DATA_TIMEOUT, activeProcess, () -> !isCurrent(s.gen) || s.cancelled.get()
                            );
                            mc.execute(() -> onDataEntryVerified(mc, s, done, tempFile, vr));
                        }, () -> {
                            Mc264DataClotTransfer.deleteQuietly(tempFile);
                            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL, "Verifier worker is unavailable.");
                        });
                    }
                    case SOURCE_CODE -> {
                        PackSyncCodec.ManifestEntry oe = s.offer.manifest().entries().get(done.entryIdx());
                        if (oe.hasAssets()) {
                            s.stagedSourceFiles.put(Integer.valueOf(done.entryIdx()), tempFile);
                            Mc264DataClotTransfer.NextRequest next = s.dataDownload.markEntryStaged(done.entryIdx());
                            if (next == null) {
                                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                                    "Missing companion assets request for source mod '" + done.id() + "'.");
                                return;
                            }
                            updateProgress(s, PackSyncCodec.PHASE_DOWNLOADING, 80,
                                "Downloading assets for " + done.id() + "...", false);
                            sendPackSync(s.listener, PackSyncCodec.encodeDataReq(s.offer.nonce(), next.entryIdx(), next.offset()));
                        } else {
                            startSourceCompile(mc, s, done.entryIdx(), done.entryIdx(), tempFile, null);
                        }
                    }
                    case SOURCE_ASSETS -> {
                        int manifestIdx = done.entryIdx() - PackSyncCodec.MPS1_SOURCE_ASSETS_ENTRY_OFFSET;
                        Path srcFile = s.stagedSourceFiles.remove(Integer.valueOf(manifestIdx));
                        if (srcFile == null) {
                            Mc264DataClotTransfer.deleteQuietly(tempFile);
                            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                                "Missing staged .marrow archive for source mod '" + done.id() + "'.");
                            return;
                        }
                        startSourceCompile(mc, s, manifestIdx, done.entryIdx(), srcFile, tempFile);
                    }
                }
            }
        }
    }

    private void startSourceCompile(
        Minecraft mc,
        ActiveSession s,
        int manifestIdx,
        int completedDataIdx,
        Path sourceFile,
        Path assetsFile
    ) {
        if (!s.allowSourceMods || !s.sourceConsented || s.bloodExe == null) {
            Mc264DataClotTransfer.deleteQuietly(sourceFile);
            Mc264DataClotTransfer.deleteQuietly(assetsFile);
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT,
                "Remote source-mod compilation requires opt-in, a local Blood toolchain, and explicit consent.");
            return;
        }
        PackSyncCodec.ManifestEntry oe = s.offer.manifest().entries().get(manifestIdx);
        Mc264PackSync.SyncModReport pm = s.planResult.mods().get(manifestIdx);
        Long declaredCaps = oe.hasCaps() ? Long.valueOf(pm.capsMask()) : null;
        long iwMask = TrustedServersStore.CAP_INPUT_WRITE | TrustedServersStore.CAP_MENU_WRITE;
        boolean allowInputWrite = s.sensitiveConsented && oe.hasCaps() && (pm.capsMask() & iwMask) != 0L;
        updateProgress(s, PackSyncCodec.PHASE_COMPILING, 84,
            "Checking and compiling " + oe.id() + "...", true);
        final Path bloodExe = s.bloodExe;
        submitWorker(() -> {
            Mc264DataClotTransfer.SourceCompileResult cr = Mc264DataClotTransfer.compileAndStoreSource(
                s.cliExe,
                bloodExe,
                sourceFile,
                oe.blake3(),
                oe.size(),
                oe.id(),
                oe.version(),
                assetsFile,
                oe.hasAssets() ? oe.assetsBlake3() : null,
                oe.hasAssets() ? oe.assetsSize() : 0,
                declaredCaps,
                allowInputWrite,
                COMPILE_SOURCE_TIMEOUT,
                line -> {
                    Mc264PackSync.SyncProgressEvent ev = Mc264PackSync.parseProgressLine(line);
                    if (ev == null) {
                        return;
                    }
                    int phase = "verify".equals(ev.phase())
                        ? PackSyncCodec.PHASE_VERIFYING
                        : PackSyncCodec.PHASE_COMPILING;
                    String text = ("verify".equals(ev.phase()) ? "Verifying " : "Compiling ") + oe.id() + "...";
                    mc.execute(() -> {
                        if (isCurrent(s.gen)) {
                            updateProgress(s, phase, 85, text, true);
                        }
                    });
                },
                activeProcess,
                () -> !isCurrent(s.gen) || s.cancelled.get()
            );
            mc.execute(() -> onSourceEntryCompiled(mc, s, manifestIdx, completedDataIdx, oe.id(), sourceFile, assetsFile, cr));
        }, () -> {
            Mc264DataClotTransfer.deleteQuietly(sourceFile);
            Mc264DataClotTransfer.deleteQuietly(assetsFile);
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL, "Source compiler worker is unavailable.");
        });
    }

    private void onSourceEntryCompiled(
        Minecraft mc,
        ActiveSession s,
        int manifestIdx,
        int completedDataIdx,
        String modId,
        Path sourceFile,
        Path assetsFile,
        Mc264DataClotTransfer.SourceCompileResult cr
    ) {
        if (!isCurrent(s.gen) || s.dataDownload == null) {
            Mc264DataClotTransfer.deleteQuietly(sourceFile);
            Mc264DataClotTransfer.deleteQuietly(assetsFile);
            return;
        }
        s.dataDownload.releaseTempFile(sourceFile);
        s.dataDownload.releaseTempFile(assetsFile);
        if (!cr.ok()) {
            String err = cr.error() != null ? cr.error() : "source compilation failed";
            int code = Mc264PackSync.looksLikeVerifyError(err)
                ? PackSyncCodec.DECLINE_VERIFY_FAIL
                : PackSyncCodec.DECLINE_POLICY_REJECT;
            declineAndDisconnect(mc, s, code, "Rejected source mod '" + modId + "': " + err);
            return;
        }
        s.verifiedDataPaths.put(Integer.valueOf(manifestIdx), cr.storePath());
        s.compiledSources.put(Integer.valueOf(manifestIdx), cr);
        advanceDataDownload(mc, s, s.dataDownload.markEntryVerified(completedDataIdx, null));
    }

    private void onDataEntryVerified(
        Minecraft mc,
        ActiveSession s,
        Mc264DataClotTransfer.PendingEntry entry,
        Path tempFile,
        Mc264DataClotTransfer.VerifyResult vr
    ) {
        if (!isCurrent(s.gen) || s.dataDownload == null) {
            Mc264DataClotTransfer.deleteQuietly(tempFile);
            return;
        }
        if (!vr.ok()) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "Rejected data-only pack '" + entry.id() + "': " + vr.error());
            return;
        }
        s.verifiedDataPaths.put(Integer.valueOf(entry.entryIdx()), vr.storePath());
        advanceDataDownload(mc, s, s.dataDownload.markEntryVerified(entry.entryIdx(), tempFile));
    }

    private void advanceDataDownload(Minecraft mc, ActiveSession s, Mc264DataClotTransfer.NextRequest next) {
        if (next != null) {
            Mc264DataClotTransfer.PendingEntry cur = s.dataDownload.currentEntry();
            String prefix = (cur != null && cur.role() != Mc264DataClotTransfer.EntryRole.DATA_ONLY)
                ? "Downloading source mod "
                : "Downloading data pack ";
            updateProgress(s, PackSyncCodec.PHASE_DOWNLOADING, 80,
                prefix + (cur != null ? cur.id() : "") + "...", false);
            sendPackSync(s.listener, PackSyncCodec.encodeDataReq(s.offer.nonce(), next.entryIdx(), next.offset()));
        } else if (s.dataDownload.isDone()) {
            s.dataDownload.close();
            s.dataDownload = null;
            beginSwapWhenSafe(mc, s);
        }
    }

    private void beginSwapWhenSafe(Minecraft mc, ActiveSession s) {
        if (!isCurrent(s.gen)) {
            return;
        }
        if (!isSafeToSwap(mc)) {
            s.waitingForReloadToSwap = true;
            updateProgress(s, PackSyncCodec.PHASE_SWAPPING, 86, "Waiting for active resource reload...", true);
            return;
        }
        executeRemoteSwap(mc, s);
    }

    /** Executes the two-phase {@code FULL_REBUILD} on the client main/render thread. */
    private void executeRemoteSwap(Minecraft mc, ActiveSession s) {
        if (!isCurrent(s.gen)) {
            return;
        }
        if (s.connection != null && !s.connection.isConnected()) {
            handleDisconnectedSession(mc, s);
            return;
        }
        updateProgress(s, PackSyncCodec.PHASE_SWAPPING, 88, "Swapping modpack and registries...", true);

        final Mc264PackSync.RemoteSwapPlan plan;
        final Path remoteCfgDir;
        try {
            plan = Mc264PackSync.buildRemoteSwapPlan(
                s.applyResult.mods(),
                s.verifiedDataPaths,
                s.compiledSources,
                s.sensitiveConsented,
                s.keepClientOnlyMods,
                runtime.localBaselineClots(),
                s.allowSourceMods && s.sourceConsented
            );
            remoteCfgDir = runtime.remoteServerWorldDir(s.rawAddress, s.fallbackName, s.isLan, s.isRealm)
                .resolve("config");
            Files.createDirectories(remoteCfgDir);
        } catch (IOException | IllegalArgumentException e) {
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT, e.getMessage());
            return;
        }

        String beginJson = Mc264PackSync.buildSwapBeginJson(
            true, remoteCfgDir, plan.serverModIds(), plan.localModIds(), plan.slots());
        Mc264PackSync.SwapStatus preStatus = querySwapStatus();
        int preMappedClots = runtime.countMappedNativeClotSlots();

        // Keep remote_session=true while tearing down an earlier remote pack so flush_mod_configs
        // writes strictly to that server's remote_cfg_dir.
        if (swappedFromBaseline || samePackRemoteActive) {
            runtime.publishSessionState(false, true);
        }

        // CRITICAL: close all scoped off-heap VirtualPackV2 views BEFORE swap_begin unmaps native .clots.
        runtime.getVirtualPack().clear();
        int beginRc = runtime.setControl(CTL_SWAP_BEGIN, beginJson);
        if (beginRc != 0) {
            Mc264PackSync.SwapStatus postStatus = querySwapStatus();
            int postMappedClots = runtime.countMappedNativeClotSlots();
            String detail = postStatus.lastError().isEmpty() ? ("rc=" + beginRc) : postStatus.lastError();
            // Probe native .clot mmap spans directly: active_slots only counts non-quarantined .bmods,
            // so data_only and all-quarantined outgoing packs report active_slots == 0.
            boolean toreDown = (preStatus.activeSlots() > 0 && postStatus.activeSlots() == 0)
                || (preMappedClots > 0 && postMappedClots < preMappedClots)
                || postStatus.staging();
            if (toreDown) {
                resetGpuUserResources();
                this.swappedFromBaseline = true;
                restoreBaselineNowOrDefer(mc, true);
            } else {
                // Pre-teardown failure: existing native .clot mappings are still alive.
                runtime.remountVirtualPackViews();
            }
            int code = switch (beginRc) {
                case PACK_SWAP_ERR_BUDGET -> PackSyncCodec.DECLINE_CDYLIB_BUDGET;
                case PACK_SWAP_ERR_POLICY -> PackSyncCodec.DECLINE_POLICY_REJECT;
                default -> PackSyncCodec.DECLINE_VERIFY_FAIL;
            };
            String msg = beginRc == PACK_SWAP_ERR_BUDGET
                ? "Native module load budget reached. Restart Minecraft to join another modded server."
                : ("Failed to stage server modpack: " + detail);
            declineAndDisconnect(mc, s, code, msg);
            return;
        }

        // Outgoing pack is now torn down in native.
        this.swappedFromBaseline = true;
        this.samePackRemoteActive = false;
        this.activeRemoteHasServerModIds = false;

        // Lockstep render-thread GPU reset (also calls iconBaker.reset()).
        resetGpuUserResources();

        final Mc264RegistrySwap.FullRebuildResult rebuild;
        final long actualCanon;
        try {
            Mc264VanillaBlockLight.setSuppressedForRemoteVanilla(false);
            byte[] mergedMcnt = runtime.syncMountedClotsAfterPackSwap(plan.slotPaths());
            rebuild = Mc264ClientRegistrySwap.fullRebuild(adapter, mc);
            actualCanon = Mc264RegistrySwap.computeCanonicalContentHash(
                Mc264PackSync.collectBothMods(plan.serverSummaries()),
                mergedMcnt
            );
        } catch (RuntimeException e) {
            runtime.diagnostics().error("PACK_SYNC_REBUILD_FAIL", "Full registry rebuild failed: " + e.getMessage());
            abortStagingAndRestoreBaseline(mc);
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "Failed to rebuild registries for server modpack: " + e.getMessage());
            return;
        }

        // Verify registry_id_digest and canonical_content_hash strictly BEFORE swap_commit and READY.
        if (rebuild.registryIdDigest() != s.offer.registryIdDigest()) {
            String msg = "Registry ID digest mismatch (server "
                + VersionPolicy.hex64(s.offer.registryIdDigest())
                + ", client " + VersionPolicy.hex64(rebuild.registryIdDigest()) + ").";
            abortStagingAndRestoreBaseline(mc);
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_ID_MISMATCH, msg);
            return;
        }
        boolean canonOk = s.offer.canonicalContentHash() != 0L
            ? (actualCanon == s.offer.canonicalContentHash())
            : (actualCanon == 0L && runtime.requiredPackHash() == s.offer.requiredPackHash());
        if (!canonOk) {
            String msg = "Modpack content hash mismatch (server "
                + VersionPolicy.hex64(s.offer.canonicalContentHash())
                + ", client " + VersionPolicy.hex64(actualCanon) + ").";
            abortStagingAndRestoreBaseline(mc);
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_ID_MISMATCH, msg);
            return;
        }

        // Republish static MRG1 and MBF1 (never calls Item.components() or buildVcat() before mc.level != null).
        adapter.republishStaticRegistryMetadata();

        // Apply any early MCS1 SNAPSHOT before swap_commit initializes .bmods.
        if (s.pendingCfgSnapshot != null) {
            int cfgRc = runtime.setControlBytes(MarrowServerConfigSync.CTL_CFG_SERVER_APPLY, s.pendingCfgSnapshot);
            if (cfgRc < 0) {
                runtime.diagnostics().warn("CFG_SYNC_APPLY_REJECTED",
                    "Staged server config snapshot rejected (rc=" + cfgRc + ").");
            }
            s.pendingCfgSnapshot = null;
        }

        int commitRc = runtime.setControl(CTL_SWAP_COMMIT, "{\"pack_epoch\":" + rebuild.packEpoch() + "}");
        if (commitRc != 0) {
            Mc264PackSync.SwapStatus st = querySwapStatus();
            String detail = st.lastError().isEmpty() ? ("rc=" + commitRc) : st.lastError();
            restoreBaselineNowOrDefer(mc, true);
            declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                "Failed to load server modpack: " + detail);
            return;
        }

        runtime.invalidatePublishedSessionCaches();
        runtime.publishSessionState(false, true);
        runtime.publishHostServiceCapsMask(HostCoreRuntime.SVC_CLIENT_REMOTE_MASK);
        runtime.syncHooksMask();

        s.remoteCommitted = true;
        this.activeRemoteHasServerModIds = true;
        this.activeRemoteServerKey = s.serverDirKey;
        this.activeRemoteConnection = s.connection;

        if (s.saveTrust && s.trustKey != null && s.planResult != null) {
            try {
                trustedStore.putTrust(
                    s.trustKey,
                    s.offer.requiredPackHash(),
                    s.offer.canonicalContentHash(),
                    s.planResult.toPlannedCaps(),
                    s.keepClientOnlyMods
                );
            } catch (IOException | IllegalArgumentException e) {
                runtime.diagnostics().warn("TRUST_STORE_WRITE_FAIL",
                    "Could not save trusted-servers.json entry: " + e.getMessage());
            }
        }

        // Reload resource packs asynchronously (never .join() on the main thread).
        updateProgress(s, PackSyncCodec.PHASE_RELOADING, 92, "Reloading resource packs...", true);
        long mySwapGen = swapGen.incrementAndGet();
        long readyReqHash = runtime.requiredPackHash();
        long readyRegDigest = rebuild.registryIdDigest();
        CompletableFuture<Void> reload = mc.reloadResourcePacks();
        this.activeReloadFuture = reload;
        reload.whenComplete((v, err) -> mc.execute(() -> {
            if (swapGen.get() == mySwapGen) {
                this.activeReloadFuture = null;
            }
            if (!isCurrent(s.gen) || (s.connection != null && !s.connection.isConnected())) {
                if (pendingBaselineRestore && isSafeToSwap(mc)) {
                    restoreBaselineNowOrDefer(mc, true);
                }
                return;
            }
            if (err != null) {
                restoreBaselineNowOrDefer(mc, true);
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_VERIFY_FAIL,
                    "Resource pack reload failed: " + err.getMessage());
                return;
            }
            if (mc.gui != null && mc.gui.screen() == s.screen && s.prevScreen != null) {
                mc.gui.setScreen(s.prevScreen);
            }
            sendPackSync(s.listener, PackSyncCodec.encodeReady(
                s.offer.nonce(), readyReqHash, actualCanon, readyRegDigest
            ));
            s.cleanupFiles();
            if (this.session == s) {
                this.session = null;
            }
        }));
    }

    private void handleCfgSyncOnMain(
        Minecraft mc,
        ClientCommonPacketListenerImpl listener,
        ListenerMeta meta,
        PackSyncCodec.Mcs1Frame frame,
        byte[] raw
    ) {
        if (closed || adapter.currentServer() != null || mc.hasSingleplayerServer()) {
            return;
        }
        Connection conn = meta != null ? meta.connection() : null;
        if (conn == null || !conn.isConnected() || conn.isMemoryConnection()) {
            return;
        }
        ActiveSession s = this.session;
        if (s != null && s.listener == listener && !s.remoteCommitted && !s.samePackSkipped) {
            if (frame.msgType() == PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT) {
                s.pendingCfgSnapshot = raw;
            }
            return;
        }
        if (conn != this.activeRemoteConnection || !isRemotePackActive()) {
            runtime.diagnostics().warn("CFG_SYNC_STALE_DROP",
                "Dropped MCS1 frame not matching the active remote server connection.");
            return;
        }
        int rc = runtime.setControlBytes(MarrowServerConfigSync.CTL_CFG_SERVER_APPLY, raw);
        if (rc < 0) {
            String hint = (samePackRemoteActive && !activeRemoteHasServerModIds && rc == -3)
                ? " (same-pack baseline session has no server_mod_ids scope)"
                : "";
            runtime.diagnostics().warn("CFG_SYNC_APPLY_REJECTED",
                "Rejected MCS1 frame type=" + frame.msgType() + " gen=" + frame.gen() + " rc=" + rc + hint);
        }
    }

    // -------------------------------------------------------------------------
    // Same-pack skip & baseline rollback
    // -------------------------------------------------------------------------

    private boolean canSkipSamePack(
        PackSyncCodec.Offer offer,
        String serverDirKey,
        long curReqHash,
        long curCanonHash,
        long curRegDigest
    ) {
        return canSkipSamePack(
            offer,
            serverDirKey,
            curReqHash,
            curCanonHash,
            curRegDigest,
            swappedFromBaseline,
            activeRemoteHasServerModIds,
            activeRemoteServerKey,
            runtime.mountedClotPaths()
        );
    }

    static boolean canSkipSamePack(
        PackSyncCodec.Offer offer,
        String serverDirKey,
        long curReqHash,
        long curCanonHash,
        long curRegDigest,
        boolean swappedFromBaseline,
        boolean activeRemoteHasServerModIds,
        String activeRemoteServerKey,
        List<Path> mounted
    ) {
        // Remote source-mod offers always require explicit per-join consent and must never
        // enter local_mod_ids through the same-pack skip path.
        if (offer.manifest().hasSourceEntries()) {
            return false;
        }
        if (curRegDigest != offer.registryIdDigest()) {
            return false;
        }
        // Match executeRemoteSwap and MarrowPackSyncTask.onReady: a non-zero canonical content
        // hash equates split and fused .clot layouts, while 0L still requires exact equality on
        // both canonicalContentHash and requiredPackHash.
        boolean contentMatches = offer.canonicalContentHash() != 0L
            ? (curCanonHash == offer.canonicalContentHash())
            : (curCanonHash == 0L && curReqHash == offer.requiredPackHash());
        if (!contentMatches) {
            return false;
        }
        // When already swapped onto a remote server, only skip if it is the exact same server key
        // so remote_cfg_dir stays isolated per server, and still verify every advertised entry below.
        if (swappedFromBaseline && (!activeRemoteHasServerModIds || !serverDirKey.equals(activeRemoteServerKey))) {
            return false;
        }
        // Verify every advertised entry ID, version, and data_only BLAKE3 is mounted locally.
        if (mounted == null || mounted.isEmpty()) {
            return false;
        }
        HashMap<String, String> localMods = new HashMap<>();
        HashMap<Long, List<Mc264PackSync.ClotSummary>> bySize = new HashMap<>();
        HashSet<Long> localReqHashes = new HashSet<>();
        for (Path p : mounted) {
            try {
                Mc264PackSync.ClotSummary cs = Mc264PackSync.inspectClot(p);
                for (Mc264PackSync.ClotModEntry m : cs.mods()) {
                    localMods.put(m.id(), m.version());
                }
                if (cs.meta() != null) {
                    localReqHashes.add(Long.valueOf(cs.meta().requiredPackHash()));
                }
                bySize.computeIfAbsent(Long.valueOf(cs.fileSize()), k -> new ArrayList<>()).add(cs);
            } catch (IOException | IllegalArgumentException e) {
                return false;
            }
        }
        for (PackSyncCodec.ManifestEntry e : offer.manifest().entries()) {
            if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(e.kind())) {
                List<Mc264PackSync.ClotSummary> cands = bySize.get(Long.valueOf(e.size()));
                if (cands == null) {
                    return false;
                }
                boolean matched = false;
                for (Mc264PackSync.ClotSummary cs : cands) {
                    try {
                        String b3 = Mc264PackSync.computeFileBlake3Hex(cs.path(), Mc264DataClotTransfer.MAX_ENTRY_BYTES);
                        if (b3.equalsIgnoreCase(e.blake3())) {
                            matched = true;
                            break;
                        }
                    } catch (IOException ex) {
                        return false;
                    }
                }
                if (!matched) {
                    return false;
                }
            } else {
                String lv = localMods.get(e.id());
                if (lv == null || !lv.equals(e.version())) {
                    return false;
                }
                if (PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(e.kind())) {
                    long want = TrustedServersStore.parseHexU64Strict(e.requiredPackHash());
                    if (!localReqHashes.contains(Long.valueOf(want))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Collects the server's {@code SIDE_BOTH} non-{@code data_only} mod IDs for a same-pack
     * {@code 0 ms} skip by matching advertised manifest entries against locally mounted
     * {@code .clot}s. Excludes {@code SIDE_CLIENT}, {@code SIDE_SERVER}, {@code data_only},
     * invalid, and reserved overlay mod IDs.
     */
    static List<String> collectSamePackServerModIds(
        PackSyncCodec.OfferManifest manifest,
        List<Path> mountedClots
    ) throws IOException {
        if (manifest == null || manifest.entries().isEmpty() || mountedClots == null || mountedClots.isEmpty()) {
            return List.of();
        }
        HashSet<String> advertisedNonDataIds = new HashSet<>();
        HashSet<Long> advertisedUnlistedHashes = new HashSet<>();
        for (PackSyncCodec.ManifestEntry e : manifest.entries()) {
            if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(e.kind())) {
                continue;
            }
            advertisedNonDataIds.add(e.id());
            if (PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(e.kind()) && e.requiredPackHash() != null) {
                advertisedUnlistedHashes.add(Long.valueOf(TrustedServersStore.parseHexU64Strict(e.requiredPackHash())));
            }
        }
        if (advertisedNonDataIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (Path p : mountedClots) {
            if (p == null) {
                continue;
            }
            Mc264PackSync.ClotSummary cs = Mc264PackSync.inspectClot(p);
            if (cs.isEligibleDataOnly()) {
                continue;
            }
            boolean fusedUnlistedMatch = false;
            if (cs.meta() != null
                && advertisedUnlistedHashes.contains(Long.valueOf(cs.meta().requiredPackHash()))) {
                for (Mc264PackSync.ClotModEntry m : cs.mods()) {
                    if (advertisedNonDataIds.contains(m.id())) {
                        fusedUnlistedMatch = true;
                        break;
                    }
                }
            }
            for (Mc264PackSync.ClotModEntry m : cs.mods()) {
                if (m.side() != Mc264PackSync.SIDE_BOTH) {
                    continue;
                }
                if (!fusedUnlistedMatch && !advertisedNonDataIds.contains(m.id())) {
                    continue;
                }
                if (MarrowServerConfigSync.isValidModCfgId(m.id())
                    && !MarrowServerConfigSync.isDeniedOverlayModId(m.id())) {
                    out.add(m.id());
                    if (out.size() > Mc264PackSync.MAX_MOD_SLOTS) {
                        throw new IllegalArgumentException("Remote pack exceeds " + Mc264PackSync.MAX_MOD_SLOTS + " server_mod_ids.");
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /** Serializes a {@value #CTL_CFG_SET_REMOTE_SCOPE} UTF-8 JSON payload without {@code local_mod_ids}. */
    static String buildRemoteScopeJson(Path remoteCfgDir, Collection<String> serverModIds) {
        return buildRemoteScopeJson(remoteCfgDir, serverModIds, List.of());
    }

    /**
     * Serializes a {@value #CTL_CFG_SET_REMOTE_SCOPE} UTF-8 JSON payload, including
     * {@code local_mod_ids} when non-empty.
     */
    static String buildRemoteScopeJson(
        Path remoteCfgDir,
        Collection<String> serverModIds,
        Collection<String> localModIds
    ) {
        if (remoteCfgDir == null) {
            throw new IllegalArgumentException("remoteCfgDir is required");
        }
        String dirStr = remoteCfgDir.toAbsolutePath().normalize().toString();
        if (dirStr.isEmpty() || dirStr.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid remoteCfgDir");
        }
        StringBuilder sb = new StringBuilder(96 + dirStr.length());
        sb.append("{\"server_mod_ids\":[");
        appendJsonIdList(sb, serverModIds);
        if (localModIds != null && !localModIds.isEmpty()) {
            sb.append("],\"local_mod_ids\":[");
            appendJsonIdList(sb, localModIds);
        }
        sb.append("],\"remote_cfg_dir\":");
        HostCoreRuntime.appendJsonString(sb, dirStr);
        sb.append('}');
        return sb.toString();
    }

    private static void appendJsonIdList(StringBuilder sb, Collection<String> ids) {
        if (ids == null) {
            return;
        }
        boolean first = true;
        for (String id : ids) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            HostCoreRuntime.appendJsonString(sb, id);
        }
    }

    /**
     * Creates {@code remoteCfgDir}, computes the same-pack {@code server_mod_ids} from the
     * player's locally mounted baseline {@code .clot}s (marking them as {@code local_mod_ids} so
     * declared {@code client_config} keys stay in {@code config/<mod_id>.bcfg}), and sends
     * {@value #CTL_CFG_SET_REMOTE_SCOPE} before {@code READY}. Only call while
     * {@code !swappedFromBaseline}.
     */
    static int applySamePackRemoteScope(
        Path remoteCfgDir,
        PackSyncCodec.OfferManifest manifest,
        List<Path> mountedClots,
        ToIntBiFunction<String, String> setControl
    ) throws IOException {
        Objects.requireNonNull(setControl, "setControl");
        List<String> serverModIds = collectSamePackServerModIds(manifest, mountedClots);
        Path normalized = remoteCfgDir.toAbsolutePath().normalize();
        Files.createDirectories(normalized);
        String json = buildRemoteScopeJson(normalized, serverModIds, serverModIds);
        return setControl.applyAsInt(CTL_CFG_SET_REMOTE_SCOPE, json);
    }

    private void completeSamePackSkip(Minecraft mc, ActiveSession s, long reqHash, long canonHash, long regDigest) {
        if (!swappedFromBaseline) {
            // Keep remote_session=true while transferring between two same-pack servers so the
            // outgoing flush inside set_remote_scope writes to the previous server's remote_cfg_dir.
            if (samePackRemoteActive) {
                runtime.publishSessionState(false, true);
            }
            final int scopeRc;
            try {
                Path remoteCfgDir = runtime.remoteServerWorldDir(s.rawAddress, s.fallbackName, s.isLan, s.isRealm)
                    .resolve("config");
                scopeRc = applySamePackRemoteScope(
                    remoteCfgDir, s.offer.manifest(), runtime.mountedClotPaths(), runtime::setControl
                );
            } catch (IOException | IllegalArgumentException e) {
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT,
                    "Failed preparing remote config scope: " + e.getMessage());
                return;
            }
            if (scopeRc < 0) {
                runtime.diagnostics().warn("CFG_REMOTE_SCOPE_FAIL",
                    CTL_CFG_SET_REMOTE_SCOPE + " returned rc=" + scopeRc);
                declineAndDisconnect(mc, s, PackSyncCodec.DECLINE_POLICY_REJECT,
                    "Failed activating remote config scope (rc=" + scopeRc + ").");
                return;
            }
            runtime.invalidatePublishedSessionCaches();
            this.samePackRemoteActive = true;
            this.activeRemoteHasServerModIds = true;
            this.activeRemoteServerKey = s.serverDirKey;
        }
        if (Mc264VanillaBlockLight.isSuppressedForRemoteVanilla()) {
            Mc264VanillaBlockLight.clearRemoteVanillaSuppression(
                runtime.vanillaBlockLightDefs(), runtime.diagnostics());
            adapter.invalidateBlockExtraPublish();
        }
        s.samePackSkipped = true;
        this.activeRemoteConnection = s.connection;
        runtime.publishSessionState(false, true);
        runtime.publishHostServiceCapsMask(HostCoreRuntime.SVC_CLIENT_REMOTE_MASK);
        if (s.pendingCfgSnapshot != null) {
            int cfgRc = runtime.setControlBytes(MarrowServerConfigSync.CTL_CFG_SERVER_APPLY, s.pendingCfgSnapshot);
            if (cfgRc < 0) {
                runtime.diagnostics().warn("CFG_SYNC_APPLY_REJECTED",
                    "Rejected queued same-pack MCS1 SNAPSHOT rc=" + cfgRc);
            }
            s.pendingCfgSnapshot = null;
        }
        sendPackSync(s.listener, PackSyncCodec.encodeReady(s.offer.nonce(), reqHash, canonHash, regDigest));
        s.cleanupFiles();
        if (this.session == s) {
            this.session = null;
        }
    }

    private void clearSamePackRemoteConfig() {
        this.samePackRemoteActive = false;
        this.activeRemoteHasServerModIds = false;
        this.activeRemoteServerKey = null;
        if (!runtime.isInitialized() || runtime.isShutdown()) {
            return;
        }
        runtime.publishSessionState(false, true);
        runtime.setControl(MarrowServerConfigSync.CTL_CFG_SERVER_CLEAR, "");
        runtime.invalidatePublishedSessionCaches();
        runtime.publishSessionState(false, false);
        runtime.publishHostServiceCapsMask(HostCoreRuntime.computeHostServiceCapsMask(false, true));
    }

    private void abortStagingAndRestoreBaseline(Minecraft mc) {
        runtime.getVirtualPack().clear();
        runtime.setControl(CTL_SWAP_ABORT, "");
        restoreBaselineNowOrDefer(mc, true);
    }

    private void restoreBaselineNowOrDefer(Minecraft mc, boolean triggerReload) {
        if (closed || !runtime.isInitialized() || runtime.isShutdown()) {
            return;
        }
        if (mc != null && !mc.isRunning()) {
            // Client is exiting (after Minecraft.stop() / "Stopping!"): skip baseline swap,
            // registry rebuild, and async resource-pack reload so worker threads cannot race
            // VirtualPackV2.close(). Keep swappedFromBaseline and remote_session=true so
            // rt_shutdown flushes any dirty remote mod configs to remote_cfg_dir, never config/.
            this.pendingBaselineRestore = false;
            if (swappedFromBaseline) {
                runtime.publishSessionState(false, true);
            }
            return;
        }
        if (mc != null && !isSafeToSwap(mc)) {
            this.pendingBaselineRestore = true;
            if (swappedFromBaseline) {
                if (Mc264VanillaBlockLight.revertToVanilla() > 0) {
                    adapter.invalidateBlockExtraPublish();
                }
                runtime.publishSessionState(false, true);
            }
            return;
        }
        this.pendingBaselineRestore = false;
        if (swappedFromBaseline) {
            // Ensure outgoing flush_mod_configs inside swap_begin writes to remote_cfg_dir, never local config/.
            runtime.publishSessionState(false, true);
        }
        List<Path> baseline = runtime.localBaselineClots();
        List<Path> target = baseline;
        String beginJson = buildBaselineSwapJson(target);

        // CRITICAL: close all scoped off-heap VirtualPackV2 views BEFORE swap_begin unmaps native .clots.
        runtime.getVirtualPack().clear();
        int rc = runtime.setControl(CTL_SWAP_BEGIN, beginJson);
        if (rc != 0 && swappedFromBaseline && !target.isEmpty()) {
            // Never leave a remote server's .bmods loaded if restoring baseline fails for any
            // reason (cdylib budget exhaustion, missing/corrupt baseline .clot, or policy error).
            Mc264PackSync.SwapStatus firstErr = querySwapStatus();
            String code = rc == PACK_SWAP_ERR_BUDGET ? "PACK_SYNC_BASELINE_BUDGET" : "PACK_SYNC_BASELINE_FALLBACK_EMPTY";
            runtime.diagnostics().error(code,
                "Failed restoring local baseline (rc=" + rc + " err=" + firstErr.lastError()
                    + "); unloading to 0 mods. Restart Minecraft to reload local mods.");
            target = List.of();
            runtime.getVirtualPack().clear();
            rc = runtime.setControl(CTL_SWAP_BEGIN, buildBaselineSwapJson(target));
        }
        if (rc != 0) {
            Mc264PackSync.SwapStatus st = querySwapStatus();
            runtime.diagnostics().error("PACK_SYNC_BASELINE_RESTORE_FAIL",
                "swap_begin(baseline) failed rc=" + rc + " err=" + st.lastError());
            if (runtime.countMappedNativeClotSlots() > 0 || st.activeSlots() > 0) {
                runtime.remountVirtualPackViews();
            }
            return;
        }
        resetGpuUserResources();
        try {
            runtime.syncMountedClotsAfterPackSwap(target);
            Mc264RegistrySwap.FullRebuildResult res = Mc264ClientRegistrySwap.fullRebuild(adapter, mc);
            adapter.republishStaticRegistryMetadata();
            int commitRc = runtime.setControl(CTL_SWAP_COMMIT, "{\"pack_epoch\":" + res.packEpoch() + "}");
            if (commitRc != 0) {
                runtime.diagnostics().error("PACK_SYNC_BASELINE_COMMIT_FAIL",
                    "swap_commit(baseline) failed rc=" + commitRc);
            }
        } catch (RuntimeException e) {
            runtime.diagnostics().error("PACK_SYNC_BASELINE_REBUILD_FAIL",
                "Failed rebuilding baseline registries: " + e.getMessage());
            runtime.getVirtualPack().clear();
            runtime.setControl(CTL_SWAP_ABORT, "");
        }
        this.swappedFromBaseline = false;
        this.samePackRemoteActive = false;
        this.activeRemoteHasServerModIds = false;
        this.activeRemoteServerKey = null;
        runtime.invalidatePublishedSessionCaches();
        runtime.publishSessionState(false, false);
        runtime.publishHostServiceCapsMask(HostCoreRuntime.computeHostServiceCapsMask(false, true));
        runtime.syncHooksMask();

        if (triggerReload && mc != null && mc.isRunning()) {
            long mySwapGen = swapGen.incrementAndGet();
            CompletableFuture<Void> reload = mc.reloadResourcePacks();
            this.activeReloadFuture = reload;
            reload.whenComplete((v, err) -> mc.execute(() -> {
                if (swapGen.get() == mySwapGen) {
                    this.activeReloadFuture = null;
                }
            }));
        }
    }

    private static String buildBaselineSwapJson(List<Path> baseline) {
        List<Mc264PackSync.SwapSlotSpec> slots = new ArrayList<>(baseline.size());
        for (int i = 0; i < baseline.size() && i < Mc264PackSync.MAX_CLOT_SLOTS; i++) {
            slots.add(new Mc264PackSync.SwapSlotSpec(i, baseline.get(i), null, false, false));
        }
        return Mc264PackSync.buildSwapBeginJson(false, null, List.of(), slots);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private boolean isSafeToSwap(Minecraft mc) {
        CompletableFuture<Void> reload = this.activeReloadFuture;
        if (reload != null && !reload.isDone()) {
            return false;
        }
        return Mc264ClientRegistrySwap.canFullRebuild(mc);
    }

    private boolean isCurrent(long gen) {
        ActiveSession s = this.session;
        return !closed && s != null && s.gen == gen && sessionGen.get() == gen && !s.cancelled.get();
    }

    private void cancelActiveSession() {
        sessionGen.incrementAndGet();
        ActiveSession prev = this.session;
        this.session = null;
        if (prev != null) {
            prev.cancelled.set(true);
        }
        Process proc = activeProcess.getAndSet(null);
        if (proc != null) {
            Mc264DataClotTransfer.killProcessTree(proc);
        }
        if (prev != null) {
            prev.cleanupFiles();
        }
    }

    private void declineAndDisconnect(Minecraft mc, ActiveSession s, int reasonCode, String message) {
        String userMsg = (message == null || message.isBlank()) ? "Modpack sync failed." : message.trim();
        if (reasonCode != PackSyncCodec.DECLINE_USER_CANCEL) {
            runtime.diagnostics().warn("PACK_SYNC_DECLINE", "code=" + reasonCode + " " + userMsg);
        }
        if (s != null && s.listener != null && (s.connection == null || s.connection.isConnected())) {
            String wireMsg = Mc264PackSync.truncateUtf8(userMsg, PackSyncCodec.MPS1_MAX_DECLINE_MSG_BYTES);
            sendPackSync(s.listener, PackSyncCodec.encodeDecline(s.offer.nonce(), reasonCode, wireMsg));
            if (s.connection != null) {
                s.connection.flushChannel();
            }
        }
        Connection conn = s != null ? s.connection : null;
        cancelActiveSession();
        this.transferDeferred = false;
        this.pendingTransferAddress = null;
        this.activeRemoteConnection = null;
        if (swappedFromBaseline) {
            restoreBaselineNowOrDefer(mc, true);
        } else if (samePackRemoteActive) {
            clearSamePackRemoteConfig();
        }
        disconnectListener(mc, conn, userMsg);
    }

    private void handleDisconnectedSession(Minecraft mc, ActiveSession s) {
        Connection conn = s != null ? s.connection : null;
        cancelActiveSession();
        handleDisconnectionOnce(conn);
        if (!transferDeferred && swappedFromBaseline) {
            restoreBaselineNowOrDefer(mc, true);
        } else if (!transferDeferred && samePackRemoteActive) {
            clearSamePackRemoteConfig();
        }
        if (mc != null && mc.gui != null && mc.gui.screen() instanceof MarrowPackConsentScreen) {
            showFallbackDisconnected(mc, Component.literal("Connection lost during modpack sync."));
        }
    }

    private void handleDisconnectionOnce(Connection conn) {
        if (conn != null && disconnectionHandled.add(conn)) {
            conn.handleDisconnection();
        }
    }

    private void disconnectListener(Minecraft mc, Connection conn, String reason) {
        Component msg = Component.literal(reason);
        if (conn != null) {
            if (conn.isConnected()) {
                conn.disconnect(msg);
            }
            // Connection.disconnect() alone never invokes handleDisconnection() or leaves the screen.
            handleDisconnectionOnce(conn);
        }
        if (mc != null && mc.gui != null && (conn == null || mc.gui.screen() instanceof MarrowPackConsentScreen)) {
            showFallbackDisconnected(mc, msg);
        }
    }

    private static void showFallbackDisconnected(Minecraft mc, Component msg) {
        Screen parent = new JoinMultiplayerScreen(new TitleScreen());
        mc.gui.setScreen(new DisconnectedScreen(parent, Component.literal("Modpack Sync"), msg));
    }

    /** Returns {@code true} only while a transfer is still on an active connecting/loading screen. */
    static boolean isActiveConnectingScreen(Screen scr, boolean hasOverlay) {
        if (scr == null) {
            return hasOverlay;
        }
        return scr instanceof ConnectScreen
            || scr instanceof ServerReconfigScreen
            || scr instanceof MarrowPackConsentScreen
            || scr instanceof ProgressScreen
            || scr instanceof GenericMessageScreen;
    }

    static boolean tryReserveCount(AtomicInteger counter, int max) {
        while (true) {
            int cur = counter.get();
            if (cur >= max) {
                return false;
            }
            if (counter.compareAndSet(cur, cur + 1)) {
                return true;
            }
        }
    }

    static void releaseCount(AtomicInteger counter) {
        counter.updateAndGet(cur -> cur > 0 ? cur - 1 : 0);
    }

    static boolean tryReserveFramesAndBytes(
        AtomicInteger frames,
        AtomicInteger bytes,
        int maxFrames,
        int maxBytes,
        int addBytes
    ) {
        if (addBytes < 0 || addBytes > maxBytes) {
            return false;
        }
        if (!tryReserveCount(frames, maxFrames)) {
            return false;
        }
        while (true) {
            int cur = bytes.get();
            if (addBytes > maxBytes - cur) {
                releaseCount(frames);
                return false;
            }
            if (bytes.compareAndSet(cur, cur + addBytes)) {
                return true;
            }
        }
    }

    static void releaseFramesAndBytes(AtomicInteger frames, AtomicInteger bytes, int subBytes) {
        releaseCount(frames);
        bytes.updateAndGet(cur -> Math.max(0, cur - subBytes));
    }

    private static void executeBounded(Minecraft mc, Runnable task, Runnable onRelease) {
        try {
            mc.execute(() -> {
                try {
                    task.run();
                } finally {
                    onRelease.run();
                }
            });
        } catch (RuntimeException e) {
            onRelease.run();
        }
    }

    private void updateProgress(ActiveSession s, int phase, int pct, String label, boolean indeterminate) {
        boolean phaseChanged = s.phase != phase || Math.abs(s.pct - pct) >= 5;
        s.phase = phase;
        s.pct = Math.max(0, Math.min(100, pct));
        if (s.screen != null) {
            s.screen.showProgress(label, s.pct, indeterminate);
        }
        if (phaseChanged || s.ticksSinceHeartbeat >= HEARTBEAT_INTERVAL_TICKS) {
            sendProgress(s, s.phase, s.pct);
        }
    }

    private void sendProgress(ActiveSession s, int phase, int pct) {
        s.phase = phase;
        s.pct = Math.max(0, Math.min(100, pct));
        s.ticksSinceHeartbeat = 0;
        if (s.connection == null || s.connection.isConnected()) {
            sendPackSync(s.listener, PackSyncCodec.encodeProgress(s.offer.nonce(), s.phase, s.pct));
        }
    }

    private static void sendPackSync(ClientCommonPacketListenerImpl listener, byte[] payload) {
        if (listener == null || payload == null) {
            return;
        }
        listener.send(new ServerboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_PACK_SYNC), payload)
        ));
    }

    private void resetGpuUserResources() {
        Mc264WeatherControl.clearWeatherLean();
        Mc264WeatherControl.clearSkyOverride(adapter.clientInstance());
        Mc264HeldItemTint.reset();
        Mc264MimicModels.reset();
        RenderpearlWorldBridge wb = adapter.worldBridge();
        if (wb != null) {
            wb.resetUserResources();
        }
    }

    private Mc264PackSync.SwapStatus querySwapStatus() {
        return Mc264PackSync.parseSwapStatus(runtime.queryBytes(HostCoreRuntime.QUERY_PACK_SWAP_STATUS_JSON, 0L));
    }

    private long computeCurrentCanonicalContentHash() {
        List<Path> mounted = runtime.mountedClotPaths();
        if (mounted.isEmpty()) {
            return 0L;
        }
        List<Mc264PackSync.ClotSummary> summaries = new ArrayList<>(mounted.size());
        for (Path p : mounted) {
            try {
                summaries.add(Mc264PackSync.inspectClot(p));
            } catch (IOException | IllegalArgumentException e) {
                return Long.MIN_VALUE; // Force mismatch so caller does not falsely skip swap.
            }
        }
        byte[] mergedMcnt = runtime.queryBytes(HostAbi.QUERY_CLOT_SECTION, HostCoreRuntime.SECT_CONTENT_DEFS);
        return Mc264RegistrySwap.computeCanonicalContentHash(Mc264PackSync.collectBothMods(summaries), mergedMcnt);
    }

    private static String localRegistryOverride() {
        String prop = System.getProperty(Mc264PackSync.PROP_REGISTRY);
        return (prop == null || prop.trim().isEmpty()) ? null : prop.trim();
    }

    /**
     * Returns the recorded {@code /transfer} destination {@code host:port} for {@code conn},
     * or {@code null} when {@code conn} was not opened by a server transfer.
     */
    String transferredAddressFor(Connection conn) {
        return conn != null ? transferredAddresses.get(conn) : null;
    }

    /**
     * Resolves the effective remote server address for {@code sd} and {@code conn}, preferring
     * any recorded {@code /transfer} destination over vanilla's retained {@code ServerData.ip}.
     */
    String resolveServerAddress(ServerData sd, Connection conn) {
        return resolveRawAddress(transferredAddressFor(conn), sd, conn);
    }

    /**
     * Resolves the effective remote server address for {@code mc}'s active connection, or
     * {@code ""} when disconnected.
     */
    String resolveCurrentServerAddress(Minecraft mc) {
        if (mc == null) {
            return "";
        }
        ClientPacketListener listener = mc.getConnection();
        ServerData sd = mc.getCurrentServer();
        if (sd == null && listener != null) {
            sd = listener.getServerData();
        }
        Connection conn = listener != null ? listener.getConnection() : null;
        return resolveServerAddress(sd, conn);
    }

    static String resolveRawAddress(String transferredAddr, String serverDataIp, SocketAddress remoteAddr) {
        if (transferredAddr != null && !transferredAddr.isBlank()) {
            return transferredAddr.trim();
        }
        if (serverDataIp != null && !serverDataIp.isBlank()) {
            return serverDataIp.trim();
        }
        if (remoteAddr instanceof InetSocketAddress isa) {
            String norm = TrustedServersStore.normalizeServerKey(isa.getHostString(), isa.getPort());
            if (norm != null) {
                return norm;
            }
        }
        return "";
    }

    private static String resolveRawAddress(String transferredAddr, ServerData sd, Connection conn) {
        return resolveRawAddress(
            transferredAddr,
            sd != null ? sd.ip : null,
            conn != null ? conn.getRemoteAddress() : null
        );
    }

    private void submitWorker(Runnable task, Runnable onRejected) {
        if (closed) {
            return;
        }
        try {
            worker.execute(task);
        } catch (RejectedExecutionException e) {
            if (!closed && onRejected != null) {
                onRejected.run();
            }
        }
    }
}