package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.VersionPolicy;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ConfigurationTask;

/**
 * Minecraft {@code 26.4.1} {@link ConfigurationTask} inserted strictly before
 * {@code SynchronizeRegistriesTask} to negotiate {@code marrow:pack_sync} ({@code MPS1}).
 *
 * <p>Uses a 1-RTT probe: {@link #start} sends {@code OFFER} ({@code marrow:pack_sync}),
 * {@code MHS1} ({@code marrow:handshake}), and {@link ClientboundPingPacket}{@code (nonce)}.
 * <ul>
 *   <li>{@code MPS1} Marrow clients reply with {@code HELLO} on the Netty thread before
 *       {@code PONG(nonce)}, transitioning to {@link State#AWAITING_SYNC}.</li>
 *   <li>Pre-{@code MPS1} Marrow {@code 0.3.6} clients drop {@code OFFER}, reply with {@code MHS1},
 *       and are accepted only when compatible and no auto-sync is required.</li>
 *   <li>Vanilla clients send only {@code PONG(nonce)} and join immediately in 1 RTT when the server
 *       requires no mods, or disconnect cleanly before modded registry/tag packets are sent.</li>
 * </ul>
 *
 * <p>Completes via {@link #tick()} returning {@code true}, so no reflection or accessor is needed
 * for {@code ServerConfigurationPacketListenerImpl.finishCurrentTask}.
 *
 * <p>Server-safe: zero {@code net.minecraft.client.*} references.
 */
public final class MarrowPackSyncTask implements ConfigurationTask {
    public static final ConfigurationTask.Type TYPE = new ConfigurationTask.Type("marrow:pack_sync");

    /** Default {@code AWAITING_HELLO} timeout: 200 ticks (10 s at 20 TPS). */
    public static final int AWAITING_HELLO_TIMEOUT_TICKS = 200;
    /** Default {@code AWAITING_SYNC} idle timeout: 6,000 ticks (5 min, refreshed by {@code PROGRESS}). */
    public static final int AWAITING_SYNC_IDLE_TIMEOUT_TICKS = 6_000;
    /** Default {@code AWAITING_SYNC} hard ceiling: 36,000 ticks (30 min, never refreshed). */
    public static final int AWAITING_SYNC_HARD_CAP_TICKS = 36_000;

    /** Maximum unexecuted {@code DATA_REQ} tasks queued from the Netty thread onto {@code srv.execute}. */
    public static final int MAX_QUEUED_NETTY_DATA_REQS = 8;
    /** Maximum unexecuted control messages queued from the Netty thread onto {@code srv.execute}. */
    public static final int MAX_QUEUED_NETTY_CONTROL_MSGS = 32;

    /** Strict {@code MPS1} server-side task state machine. */
    public enum State {
        PENDING,
        AWAITING_HELLO,
        AWAITING_SYNC,
        DONE,
        FAILED
    }

    /** Outbound transport abstraction (lets unit tests run without Netty codec runtime JARs). */
    public interface Sink {
        void sendPackSync(byte[] payload);
        void sendHandshake(byte[] payload);
        void sendCfgSync(byte[] payload);
        void sendPing(int id);
        void disconnect(String reason);
    }

    private final MinecraftServer server;
    private final int nonce;
    private final Mc264PackSync.ServerOfferSpec offer;
    private final Supplier<byte[]> cfgSnapshotSupplier;
    private final LongConsumer onReadyPackHash;
    private final Consumer<String> disconnectCallback;
    private final Runnable onFinished;
    private final HostDiagRing diag;
    private final int helloTimeoutTicks;
    private final int syncIdleTimeoutTicks;
    private final int syncHardCapTicks;
    private final Mc264DataClotTransfer.ServerLimiter dataLimiter;

    private final AtomicInteger queuedNettyDataReqs = new AtomicInteger();
    private final AtomicInteger queuedNettyControlMsgs = new AtomicInteger();

    private Sink sink;
    private volatile State state = State.PENDING;
    private boolean finishedNotified;
    private int totalTicks;
    private int idleTicks;
    private boolean sawLegacyHandshake;
    private VersionPolicy.Handshake legacyHandshake;
    private int lastPhase;
    private int lastPct;
    private String clientTarget = "";
    private boolean clientAllowsSourceMods;
    private String failureReason;

    public MarrowPackSyncTask(
        MinecraftServer server,
        int nonce,
        Mc264PackSync.ServerOfferSpec offer,
        Supplier<byte[]> cfgSnapshotSupplier,
        Consumer<String> disconnectCallback,
        Runnable onFinished,
        HostDiagRing diag
    ) {
        this(
            server,
            nonce,
            offer,
            cfgSnapshotSupplier,
            null,
            disconnectCallback,
            onFinished,
            diag,
            AWAITING_HELLO_TIMEOUT_TICKS,
            AWAITING_SYNC_IDLE_TIMEOUT_TICKS,
            AWAITING_SYNC_HARD_CAP_TICKS,
            new Mc264DataClotTransfer.ServerLimiter()
        );
    }

    public MarrowPackSyncTask(
        MinecraftServer server,
        int nonce,
        Mc264PackSync.ServerOfferSpec offer,
        Supplier<byte[]> cfgSnapshotSupplier,
        LongConsumer onReadyPackHash,
        Consumer<String> disconnectCallback,
        Runnable onFinished,
        HostDiagRing diag,
        Mc264DataClotTransfer.GlobalBudget globalBudget
    ) {
        this(
            server,
            nonce,
            offer,
            cfgSnapshotSupplier,
            onReadyPackHash,
            disconnectCallback,
            onFinished,
            diag,
            AWAITING_HELLO_TIMEOUT_TICKS,
            AWAITING_SYNC_IDLE_TIMEOUT_TICKS,
            AWAITING_SYNC_HARD_CAP_TICKS,
            new Mc264DataClotTransfer.ServerLimiter(globalBudget)
        );
    }

    MarrowPackSyncTask(
        MinecraftServer server,
        int nonce,
        Mc264PackSync.ServerOfferSpec offer,
        Supplier<byte[]> cfgSnapshotSupplier,
        Consumer<String> disconnectCallback,
        Runnable onFinished,
        HostDiagRing diag,
        int helloTimeoutTicks,
        int syncIdleTimeoutTicks,
        int syncHardCapTicks,
        Mc264DataClotTransfer.ServerLimiter dataLimiter
    ) {
        this(
            server, nonce, offer, cfgSnapshotSupplier, null, disconnectCallback, onFinished, diag,
            helloTimeoutTicks, syncIdleTimeoutTicks, syncHardCapTicks, dataLimiter
        );
    }

    MarrowPackSyncTask(
        MinecraftServer server,
        int nonce,
        Mc264PackSync.ServerOfferSpec offer,
        Supplier<byte[]> cfgSnapshotSupplier,
        LongConsumer onReadyPackHash,
        Consumer<String> disconnectCallback,
        Runnable onFinished,
        HostDiagRing diag,
        int helloTimeoutTicks,
        int syncIdleTimeoutTicks,
        int syncHardCapTicks,
        Mc264DataClotTransfer.ServerLimiter dataLimiter
    ) {
        this.server = server;
        this.nonce = nonce;
        this.offer = Objects.requireNonNull(offer, "offer");
        this.cfgSnapshotSupplier = cfgSnapshotSupplier;
        this.onReadyPackHash = onReadyPackHash;
        this.disconnectCallback = disconnectCallback;
        this.onFinished = onFinished;
        this.diag = diag;
        this.helloTimeoutTicks = Math.max(1, helloTimeoutTicks);
        this.syncIdleTimeoutTicks = Math.max(1, syncIdleTimeoutTicks);
        this.syncHardCapTicks = Math.max(this.syncIdleTimeoutTicks, syncHardCapTicks);
        this.dataLimiter = Objects.requireNonNull(dataLimiter, "dataLimiter");
    }

    /** Creates a production {@link Sink} backed by a Minecraft {@link Packet} sender. */
    public static Sink packetSink(Consumer<Packet<?>> sender, Consumer<Component> disconnector) {
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(disconnector, "disconnector");
        var packType = MarrowPayload.typeFor(PackSyncCodec.CHANNEL_PACK_SYNC);
        var hsType = MarrowPayload.typeFor(VersionPolicy.HANDSHAKE_CHANNEL);
        var cfgType = MarrowPayload.typeFor(PackSyncCodec.CHANNEL_CFG_SYNC);
        return new Sink() {
            @Override
            public void sendPackSync(byte[] payload) {
                sender.accept(new ClientboundCustomPayloadPacket(new MarrowPayload(packType, payload)));
            }

            @Override
            public void sendHandshake(byte[] payload) {
                sender.accept(new ClientboundCustomPayloadPacket(new MarrowPayload(hsType, payload)));
            }

            @Override
            public void sendCfgSync(byte[] payload) {
                sender.accept(new ClientboundCustomPayloadPacket(new MarrowPayload(cfgType, payload)));
            }

            @Override
            public void sendPing(int id) {
                sender.accept(new ClientboundPingPacket(id));
            }

            @Override
            public void disconnect(String reason) {
                disconnector.accept(Component.literal(reason));
            }
        };
    }

    public MinecraftServer server() {
        return server;
    }

    public int nonce() {
        return nonce;
    }

    public State state() {
        return state;
    }

    public int lastPhase() {
        return lastPhase;
    }

    public int lastPct() {
        return lastPct;
    }

    public String clientTarget() {
        return clientTarget;
    }

    public String failureReason() {
        return failureReason;
    }

    public boolean isTerminal() {
        State s = this.state;
        return s == State.DONE || s == State.FAILED;
    }

    /** Netty-thread backpressure guard for {@code DATA_REQ} dispatches onto {@code srv.execute}. */
    public boolean tryReserveNettySlot(boolean isDataReq) {
        if (isTerminal()) {
            return false;
        }
        AtomicInteger counter = isDataReq ? queuedNettyDataReqs : queuedNettyControlMsgs;
        int limit = isDataReq ? MAX_QUEUED_NETTY_DATA_REQS : MAX_QUEUED_NETTY_CONTROL_MSGS;
        while (true) {
            int cur = counter.get();
            if (cur >= limit) {
                return false;
            }
            if (counter.compareAndSet(cur, cur + 1)) {
                return true;
            }
        }
    }

    /** Releases a slot previously reserved by {@link #tryReserveNettySlot(boolean)}. */
    public void releaseNettySlot(boolean isDataReq) {
        AtomicInteger counter = isDataReq ? queuedNettyDataReqs : queuedNettyControlMsgs;
        counter.updateAndGet(cur -> cur > 0 ? cur - 1 : 0);
    }

    @Override
    public ConfigurationTask.Type type() {
        return TYPE;
    }

    @Override
    public void start(Consumer<Packet<?>> sender) {
        Objects.requireNonNull(sender, "sender");
        Consumer<Component> disc = c -> {
            if (disconnectCallback != null) {
                disconnectCallback.accept(c.getString());
            }
        };
        startWithSink(packetSink(sender, disc));
    }

    /** Starts the 1-RTT probe using an explicit {@link Sink} (server thread). */
    void startWithSink(Sink targetSink) {
        Objects.requireNonNull(targetSink, "targetSink");
        if (state != State.PENDING) {
            return;
        }
        this.sink = targetSink;
        this.state = State.AWAITING_HELLO;
        this.totalTicks = 0;
        this.idleTicks = 0;
        byte[] offerFrame = PackSyncCodec.encodeOffer(
            nonce,
            offer.mcCode(),
            offer.bmodAbi(),
            offer.requiredPackHash(),
            offer.canonicalContentHash(),
            offer.registryIdDigest(),
            offer.sdkSchemaHash(),
            offer.manifestJson()
        );
        byte[] hsFrame = VersionPolicy.encodeHandshake(offer.mcCode(), offer.requiredPackHash());
        targetSink.sendPackSync(offerFrame);
        targetSink.sendHandshake(hsFrame);
        targetSink.sendPing(nonce);
    }

    /** Records an {@code MHS1} reply received during {@code CONFIGURATION} (server thread). */
    public void handleLegacyHandshake(VersionPolicy.Handshake hs) {
        if (state != State.AWAITING_HELLO) {
            // New MPS1 clients in AWAITING_SYNC may have sent a pre-swap MHS1; ignore it.
            return;
        }
        this.sawLegacyHandshake = true;
        this.legacyHandshake = hs;
    }

    /** Handles {@code ServerboundPongPacket} for 1-RTT vanilla / pre-{@code MPS1} detection (server thread). */
    public void handlePong(int pingId) {
        if (pingId != nonce || state != State.AWAITING_HELLO) {
            return;
        }
        resolveNonMps1Client();
    }

    /** Handles one decoded, nonce-checked C2S {@code MPS1} message (server thread). */
    public void handleMessage(PackSyncCodec.Mps1Message msg) {
        if (msg == null || msg.nonce() != nonce || state == State.PENDING || isTerminal()) {
            return;
        }
        switch (msg) {
            case PackSyncCodec.Hello h -> onHello(h);
            case PackSyncCodec.Progress p -> onProgress(p);
            case PackSyncCodec.DataReq r -> onDataReq(r);
            case PackSyncCodec.Ready r -> onReady(r);
            case PackSyncCodec.Decline d -> onDecline(d);
            case PackSyncCodec.Offer ignored -> {
                // S2C-only; ignored defensively.
            }
            case PackSyncCodec.DataChunk ignored -> {
                // S2C-only; ignored defensively.
            }
        }
    }

    @Override
    public boolean tick() {
        if (state == State.DONE) {
            notifyFinished();
            return true;
        }
        if (state == State.FAILED || state == State.PENDING) {
            return false;
        }
        totalTicks++;
        idleTicks++;
        if (state == State.AWAITING_HELLO) {
            if (idleTicks >= helloTimeoutTicks) {
                resolveNonMps1Client();
            }
            return state == State.DONE;
        }
        if (state == State.AWAITING_SYNC) {
            dataLimiter.onTick();
            if (dataLimiter.pendingCount() > 0 && sink != null) {
                boolean[] sentAny = new boolean[1];
                Mc264DataClotTransfer.ServeResult err = dataLimiter.drain(nonce, frame -> {
                    sentAny[0] = true;
                    sink.sendPackSync(frame);
                });
                if (err != null) {
                    if (diag != null && err.internalDetail() != null) {
                        diag.warn("PACK_SYNC_DATA_IO_DETAIL", err.internalDetail());
                    }
                    fail("PACK_SYNC_DATA_ERR", err.error() != null ? err.error() : "Data pack transfer failed.");
                    return false;
                }
                if (sentAny[0]) {
                    idleTicks = 0;
                }
            }
            if (totalTicks >= syncHardCapTicks) {
                fail("PACK_SYNC_HARD_TIMEOUT", "Modpack sync exceeded the maximum allowed time (30 minutes).");
                return false;
            }
            if (idleTicks >= syncIdleTimeoutTicks) {
                fail("PACK_SYNC_IDLE_TIMEOUT", "Modpack sync timed out waiting for client progress.");
                return false;
            }
        }
        return state == State.DONE;
    }

    /** Cleans up state when the configuring connection disconnects or the server stops. */
    public void onDisconnect() {
        if (state != State.DONE) {
            state = State.FAILED;
        }
        dataLimiter.clear();
        notifyFinished();
    }

    private void onHello(PackSyncCodec.Hello h) {
        if (state != State.AWAITING_HELLO) {
            // Duplicate HELLO is a protocol violation; drop it.
            return;
        }
        if (h.mcCode() != offer.mcCode()) {
            fail(
                "PACK_SYNC_MC_MISMATCH",
                "Incompatible Minecraft version: server is " + VersionPolicy.formatMc(offer.mcCode())
                    + ", client is " + VersionPolicy.formatMc(h.mcCode()) + "."
            );
            return;
        }
        if (h.bmodAbi() != offer.bmodAbi()) {
            fail(
                "PACK_SYNC_ABI_MISMATCH",
                "Incompatible Marrow .bmod ABI: server is v" + offer.bmodAbi()
                    + ", client is v" + h.bmodAbi() + ". Update Marrow at https://marrowmc.com."
            );
            return;
        }
        if (!offer.dataEntries().isEmpty() && !h.supportsDataOnly()) {
            fail(
                "PACK_SYNC_NO_DATA_ONLY",
                "This server requires data-only Marrow pack sync. Update Marrow at https://marrowmc.com."
            );
            return;
        }
        if (offer.hasSourceEntries() && !h.allowSourceMods()) {
            fail(
                "PACK_SYNC_NO_SOURCE_MODS",
                "This server offers remote source mods. Only for servers you trust, start Minecraft with "
                    + "-Dmarrow.allow-source-mods=true and a local Blood toolchain."
            );
            return;
        }
        this.clientAllowsSourceMods = h.allowSourceMods();
        this.clientTarget = h.target();
        this.state = State.AWAITING_SYNC;
        this.idleTicks = 0;
    }

    private void onProgress(PackSyncCodec.Progress p) {
        if (state != State.AWAITING_SYNC) {
            return;
        }
        this.lastPhase = p.phase();
        this.lastPct = p.pct();
        // Refresh idle timeout only; totalTicks continues advancing toward syncHardCapTicks.
        this.idleTicks = 0;
    }

    private void onDataReq(PackSyncCodec.DataReq r) {
        if (state != State.AWAITING_SYNC) {
            return;
        }
        Integer key = Integer.valueOf(r.entryIdx());
        Mc264DataClotTransfer.ServerDataEntry entry = offer.dataEntries().get(key);
        if (entry == null) {
            Mc264DataClotTransfer.ServerDataEntry srcEntry = offer.sourceEntries().get(key);
            if (srcEntry != null) {
                if (!clientAllowsSourceMods) {
                    fail("PACK_SYNC_NO_SOURCE_MODS", "Client did not opt in to remote source-mod sync.");
                    return;
                }
                entry = srcEntry;
            }
        }
        if (entry == null) {
            fail("PACK_SYNC_DATA_INVALID", "Requested unknown pack transfer entry " + r.entryIdx() + ".");
            return;
        }
        Mc264DataClotTransfer.ServeResult res = dataLimiter.submit(nonce, r, entry);
        switch (res.status()) {
            case SENT -> {
                this.idleTicks = 0;
                if (sink != null) {
                    sink.sendPackSync(res.encodedChunk());
                }
            }
            case QUEUED -> this.idleTicks = 0;
            case INVALID, ABUSE, IO_ERROR -> {
                if (diag != null && res.internalDetail() != null) {
                    diag.warn("PACK_SYNC_DATA_IO_DETAIL", res.internalDetail());
                }
                fail(
                    "PACK_SYNC_DATA_" + res.status().name(),
                    res.error() != null ? res.error() : "Data-only pack transfer failed."
                );
            }
        }
    }

    private void onReady(PackSyncCodec.Ready r) {
        if (state != State.AWAITING_SYNC) {
            return;
        }
        if (r.registryIdDigest() != offer.registryIdDigest()) {
            fail(
                "PACK_SYNC_REG_MISMATCH",
                "Registry ID digest mismatch after modpack sync (server "
                    + VersionPolicy.hex64(offer.registryIdDigest())
                    + ", client " + VersionPolicy.hex64(r.registryIdDigest()) + ")."
            );
            return;
        }
        boolean contentMatches;
        if (offer.canonicalContentHash() != 0L) {
            contentMatches = r.canonicalContentHash() == offer.canonicalContentHash();
        } else {
            contentMatches = r.canonicalContentHash() == 0L
                && r.requiredPackHash() == offer.requiredPackHash();
        }
        if (!contentMatches) {
            fail(
                "PACK_SYNC_CONTENT_MISMATCH",
                "Modpack content mismatch after sync (server "
                    + VersionPolicy.hex64(offer.canonicalContentHash())
                    + ", client " + VersionPolicy.hex64(r.canonicalContentHash()) + ")."
            );
            return;
        }
        if (onReadyPackHash != null) {
            onReadyPackHash.accept(r.requiredPackHash());
        }
        if (cfgSnapshotSupplier != null && sink != null) {
            byte[] snap = cfgSnapshotSupplier.get();
            if (snap != null && snap.length > 0) {
                sink.sendCfgSync(snap);
            }
        }
        complete();
    }

    private void onDecline(PackSyncCodec.Decline d) {
        if (state != State.AWAITING_HELLO && state != State.AWAITING_SYNC) {
            return;
        }
        if (d.reasonCode() == PackSyncCodec.DECLINE_USER_CANCEL) {
            fail("PACK_SYNC_CANCELLED", "Modpack sync cancelled.");
            return;
        }
        String clean = sanitizeReason(d.message());
        String msg = clean.isEmpty()
            ? ("Modpack sync declined (code " + d.reasonCode() + ").")
            : ("Modpack sync declined: " + clean);
        fail("PACK_SYNC_DECLINED", msg);
    }

    private void resolveNonMps1Client() {
        if (sawLegacyHandshake) {
            VersionPolicy.Verdict v = VersionPolicy.verifyHandshake(
                offer.mcCode(), offer.requiredPackHash(), legacyHandshake
            );
            if (!offer.requiresMarrow() && v.ok()) {
                complete();
                return;
            }
            // A pre-MPS1 client that already matches a non-zero requiredPackHash (with no
            // unverified data-only-only registry entries) can proceed.
            if (v.ok() && offer.requiredPackHash() != 0L && offer.dataEntries().isEmpty() && !offer.hasSourceEntries()) {
                complete();
                return;
            }
            if (!v.ok() && ("NET_HANDSHAKE_MC".equals(v.code()) || "NET_HANDSHAKE_ABI".equals(v.code()))) {
                fail(v.code(), v.message());
                return;
            }
            fail(
                "PACK_SYNC_LEGACY_CLIENT",
                "Update Marrow from 0.3.6 to the latest release (https://marrowmc.com) "
                    + "to auto-sync this server's modpack."
            );
            return;
        }
        // Vanilla (non-Marrow) client.
        if (!offer.requiresMarrow()) {
            complete();
            return;
        }
        if (offer.requiredPackHash() != 0L) {
            VersionPolicy.Verdict v = VersionPolicy.handshakeTimeoutVerdict(
                offer.mcCode(), offer.requiredPackHash()
            );
            fail(v.code(), v.message());
        } else {
            fail(
                "NET_HANDSHAKE_TIMEOUT",
                "This server requires Marrow " + VersionPolicy.MARROW_VERSION
                    + " (Minecraft " + VersionPolicy.formatMc(offer.mcCode())
                    + ") to load its required modpack. Install Marrow from https://marrowmc.com to join."
            );
        }
    }

    private void complete() {
        this.state = State.DONE;
        this.dataLimiter.clear();
        notifyFinished();
    }

    private void fail(String code, String message) {
        if (isTerminal()) {
            return;
        }
        this.state = State.FAILED;
        this.failureReason = message;
        this.dataLimiter.clear();
        if (diag != null) {
            diag.warn(code, message);
        }
        if (sink != null) {
            sink.disconnect(message);
        } else if (disconnectCallback != null) {
            disconnectCallback.accept(message);
        }
        notifyFinished();
    }

    private void notifyFinished() {
        if (!finishedNotified) {
            finishedNotified = true;
            if (onFinished != null) {
                onFinished.run();
            }
        }
    }

    static String sanitizeReason(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), 256));
        for (int i = 0; i < raw.length() && sb.length() < 256; i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '\u00A7') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }
}