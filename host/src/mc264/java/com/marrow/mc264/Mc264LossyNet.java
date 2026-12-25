package com.marrow.mc264;

import com.marrow.hostcore.BulkNetScheduler;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LossyNetTransport;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-safe Minecraft {@code 26.4.1} bridge for optional lossy {@code marrow.Net} datagrams
 * ({@code marrow:udp}, {@code MUC1}/{@code MUD1}/{@code MLN1}).
 *
 * <p>Contains zero references to {@code net.minecraft.client.*} so it loads and verifies cleanly
 * on dedicated servers. Reuses {@link Mc264BulkNet}'s existing zero-reflection {@link Connection}
 * tracking and writability probe with no extra bytecode hooks.
 */
public final class Mc264LossyNet {

    private static final int MAX_TX_DRAIN_PER_CALL = 256;

    private static volatile CustomPacketPayload.Type<MarrowPayload> udpType;

    private final HostCoreRuntime runtime;
    private final Mc264BulkNet bulkNet;
    private final LossyNetTransport serverTransport;
    private final LossyNetTransport clientTransport;
    private final LossyNetTransport.RxSink rxSink;
    private final byte[] serverTxScratch = new byte[LossyNetTransport.MAX_MLN1_RECORD_BYTES];
    private final byte[] clientTxScratch = new byte[LossyNetTransport.MAX_MLN1_RECORD_BYTES];
    private final Object clientPumpLock = new Object();
    private final byte[] pumpTxScratch = new byte[LossyNetTransport.MAX_MLN1_RECORD_BYTES];
    private volatile long lastServerResetEpoch = -1L;
    private volatile long lastClientResetEpoch = -1L;
    private volatile LossyNetTransport.Policy lastAppliedServerPolicy;
    private volatile boolean serverBindFailedForPolicy;
    private volatile boolean pendingClientMarrowServer;

    public Mc264LossyNet(HostCoreRuntime runtime, Mc264BulkNet bulkNet) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.bulkNet = Objects.requireNonNull(bulkNet, "bulkNet");
        LossyNetTransport.Policy initial = runtime.lossyNetPolicy();
        this.lastAppliedServerPolicy = initial;
        this.serverTransport = new LossyNetTransport(
            true, initial, msg -> this.runtime.diagnostics().warn("LOSSY_NET", msg));
        this.clientTransport = runtime.isDedicatedServer()
            ? null
            : new LossyNetTransport(
                false,
                LossyNetTransport.Policy.defaults(),
                msg -> this.runtime.diagnostics().warn("LOSSY_NET", msg));
        this.rxSink = (rec, len, isData) -> this.runtime.tryPushLossyNetRx(rec, len, isData);
    }

    private static CustomPacketPayload.Type<MarrowPayload> payloadType() {
        CustomPacketPayload.Type<MarrowPayload> t = udpType;
        if (t == null) {
            t = MarrowPayload.typeFor(LossyNetTransport.CHANNEL);
            udpType = t;
        }
        return t;
    }

    public LossyNetTransport serverTransport() {
        return serverTransport;
    }

    public LossyNetTransport clientTransport() {
        return clientTransport;
    }

    /** Called when a client passes {@code marrow:handshake}. */
    void onServerSawMarrowClient(ServerPlayer player) {
        if (player == null) {
            return;
        }
        Connection conn = bulkNet.connectionFor(player);
        boolean mem = conn != null && conn.isMemoryConnection();
        serverTransport.onPeerReady(player.getId(), mem);
    }

    /** Called when a client receives {@code marrow:handshake} from a Marrow server. */
    void onClientSawMarrowServer(Connection clientConn) {
        if (clientTransport == null) {
            return;
        }
        if (clientConn != null) {
            pendingClientMarrowServer = false;
            clientTransport.onPeerReady(LossyNetTransport.SERVER_PEER_ID, clientConn.isMemoryConnection());
        } else {
            pendingClientMarrowServer = true;
        }
    }

    /** Handles an inbound C2S {@code marrow:udp} payload (intercepted before mod {@code Net}). */
    void onServerPayload(ServerPlayer player, byte[] data) {
        if (player == null || data == null) {
            return;
        }
        Connection conn = bulkNet.connectionFor(player);
        boolean mem = conn != null && conn.isMemoryConnection();
        serverTransport.onInboundTcp(player.getId(), data, mem, remoteInetAddress(conn));
    }

    /** Handles an inbound S2C {@code marrow:udp} payload (intercepted before mod {@code Net}). */
    void onClientPayload(Connection clientConn, byte[] data) {
        if (clientTransport == null || data == null) {
            return;
        }
        boolean mem = clientConn != null && clientConn.isMemoryConnection();
        try {
            clientTransport.onInboundTcp(
                LossyNetTransport.SERVER_PEER_ID, data, mem, remoteInetAddress(clientConn));
        } finally {
            // Wipe inbound MUC1_OFFER key bytes once consumed so they do not linger on the heap.
            if (data.length >= LossyNetTransport.MUC1_OFFER_FIXED_BYTES
                && data[0] == 'M' && data[1] == 'U' && data[2] == 'C' && data[3] == '1'
                && (data[5] & 0xFF) == LossyNetTransport.MUC1_OFFER) {
                Arrays.fill(data, 20, 20 + LossyNetTransport.KEY_BYTES, (byte) 0);
            }
        }
    }

    /** Called when a {@link ServerPlayer} leaves the server; wipes their UDP session key. */
    void onPlayerLeave(ServerPlayer player) {
        if (player == null) {
            return;
        }
        serverTransport.onPeerDisconnect(player.getId());
        if (runtime.isLossyNetAllocated()) {
            serverTransport.flushRx(rxSink);
        }
    }

    /** Runs on the server thread right before {@code runtime.onServerTick(srv)}. */
    void onServerTickBefore(MinecraftServer srv) {
        if (!runtime.isInitialized() || srv == null) {
            return;
        }
        boolean netActive = runtime.isNetActive();
        if (!netActive && !runtime.isLossyNetAllocated() && !serverTransport.hasAnyState()) {
            return;
        }
        syncServerPolicyAndSocket(srv, netActive);
        if (netActive) {
            runtime.ensureLossyNetRings();
        }
        if (runtime.isLossyNetAllocated()) {
            drainTxRing(serverTxScratch);
        }
        if (srv.getPlayerList() != null) {
            List<ServerPlayer> players = srv.getPlayerList().getPlayers();
            Set<Integer> live = new HashSet<>(Math.max(4, players.size() * 2));
            for (int i = 0; i < players.size(); i++) {
                ServerPlayer sp = players.get(i);
                if (sp != null && !sp.hasDisconnected()) {
                    live.add(Integer.valueOf(sp.getId()));
                }
            }
            serverTransport.pruneMissingPeers(live);
        }
        serverTransport.tick();
        if (runtime.isLossyNetAllocated()) {
            serverTransport.flushRx(rxSink);
        }
    }

    /** Runs on the server thread at the end of {@code onServerTick}. */
    void onServerTickAfter(MinecraftServer srv) {
        if (!runtime.isInitialized() || srv == null) {
            return;
        }
        if (!runtime.isNetActive() && !runtime.isLossyNetAllocated() && !serverTransport.hasAnyState()) {
            return;
        }
        if (runtime.isLossyNetAllocated()) {
            drainTxRing(serverTxScratch);
        }
        if (serverTransport.peerCount() > 0 && srv.getPlayerList() != null) {
            serverTransport.drainTcpOutbound(
                peerId -> {
                    ServerPlayer sp = findPlayerById(srv, peerId);
                    if (sp == null || sp.connection == null || sp.hasDisconnected()) {
                        return false;
                    }
                    BulkNetScheduler.LinkState ls = Mc264BulkNet.probeConnection(bulkNet.connectionFor(sp));
                    return ls.connected() && (ls.memoryLocal() || ls.writable());
                },
                (peerId, frame) -> {
                    ServerPlayer sp = findPlayerById(srv, peerId);
                    if (sp == null || sp.connection == null || sp.hasDisconnected()) {
                        return false;
                    }
                    if (frame.length > MarrowPayload.MAX_PAYLOAD_BYTES) {
                        return false;
                    }
                    sp.connection.send(new ClientboundCustomPayloadPacket(new MarrowPayload(payloadType(), frame)));
                    return true;
                }
            );
        }
        if (runtime.isLossyNetAllocated()) {
            serverTransport.flushRx(rxSink);
        }
    }

    /** Runs on the client thread right before {@code runtime.onClientTick}. */
    void onClientTickBefore(Connection clientConn, boolean inWorld) {
        if (clientTransport == null || !runtime.isInitialized()) {
            return;
        }
        boolean netActive = runtime.isNetActive();
        if (!netActive && !runtime.isLossyNetAllocated() && !clientTransport.hasAnyState()
            && !pendingClientMarrowServer) {
            return;
        }
        if (pendingClientMarrowServer && clientConn != null) {
            pendingClientMarrowServer = false;
            clientTransport.onPeerReady(LossyNetTransport.SERVER_PEER_ID, clientConn.isMemoryConnection());
        }
        long epoch = runtime.lossyNetResetEpoch();
        if (epoch != lastClientResetEpoch) {
            lastClientResetEpoch = epoch;
            clientTransport.markTransportsDirty();
        }
        if (netActive && inWorld) {
            runtime.ensureLossyNetRings();
        }
        if (runtime.isLossyNetAllocated()) {
            drainTxRing(clientTxScratch);
        }
        clientTransport.tick();
        if (runtime.isLossyNetAllocated()) {
            clientTransport.flushRx(rxSink);
        }
    }

    /** Runs on the client thread at the end of {@code onClientTick}. */
    void onClientTickAfter(Connection clientConn) {
        if (clientTransport == null || !runtime.isInitialized()) {
            return;
        }
        if (!runtime.isNetActive() && !runtime.isLossyNetAllocated() && !clientTransport.hasAnyState()) {
            return;
        }
        if (runtime.isLossyNetAllocated()) {
            drainTxRing(clientTxScratch);
        }
        if (clientConn != null && clientConn.isConnected() && clientTransport.peerCount() > 0) {
            clientTransport.drainTcpOutbound(
                peerId -> {
                    BulkNetScheduler.LinkState ls = Mc264BulkNet.probeConnection(clientConn);
                    return ls.connected() && (ls.memoryLocal() || ls.writable());
                },
                (peerId, frame) -> {
                    if (!clientConn.isConnected() || frame.length > MarrowPayload.MAX_C2S_PAYLOAD_BYTES) {
                        return false;
                    }
                    clientConn.send(new ServerboundCustomPayloadPacket(new MarrowPayload(payloadType(), frame)));
                    return true;
                }
            );
        }
        if (runtime.isLossyNetAllocated()) {
            clientTransport.flushRx(rxSink);
        }
    }

    /**
     * Pumps client-side {@code MLN1} TX/RX rings, UDP keepalives, and TCP-fallback frames from the
     * background {@code marrow-audio-pump} thread using a render-thread-snapshotted
     * {@link Connection}. Never allocates rings or touches {@code net.minecraft.client.*} state.
     */
    void pumpClientOffThread(Connection clientConn) {
        if (clientTransport == null || !runtime.isInitialized() || !runtime.isLossyNetAllocated()) {
            return;
        }
        synchronized (clientPumpLock) {
            drainTxRing(pumpTxScratch);
            clientTransport.tick();
            if (clientConn != null && clientConn.isConnected() && clientTransport.peerCount() > 0) {
                clientTransport.drainTcpOutbound(
                    peerId -> {
                        BulkNetScheduler.LinkState ls = Mc264BulkNet.probeConnection(clientConn);
                        return ls.connected() && (ls.memoryLocal() || ls.writable());
                    },
                    (peerId, frame) -> {
                        if (!clientConn.isConnected() || frame.length > MarrowPayload.MAX_C2S_PAYLOAD_BYTES) {
                            return false;
                        }
                        clientConn.send(new ServerboundCustomPayloadPacket(new MarrowPayload(payloadType(), frame)));
                        return true;
                    }
                );
            }
            clientTransport.flushRx(rxSink);
        }
    }

    /** Stops the server UDP listener and wipes all server-side sessions on server stop. */
    void onServerStop() {
        serverBindFailedForPolicy = false;
        serverTransport.resetWorld();
        if (runtime.isLossyNetAllocated()) {
            serverTransport.flushRx(rxSink);
        }
    }

    /** Closes the client UDP socket and wipes the client session key on disconnect. */
    void onClientDisconnect() {
        pendingClientMarrowServer = false;
        if (clientTransport == null) {
            return;
        }
        clientTransport.resetWorld();
        if (runtime.isLossyNetAllocated()) {
            clientTransport.flushRx(rxSink);
        }
    }

    /** Permanently closes both transports when {@link Mc264Adapter} uninstalls. */
    void shutdown() {
        pendingClientMarrowServer = false;
        serverBindFailedForPolicy = false;
        serverTransport.close();
        if (clientTransport != null) {
            clientTransport.close();
        }
    }

    private void syncServerPolicyAndSocket(MinecraftServer srv, boolean netActive) {
        LossyNetTransport.Policy cur = runtime.lossyNetPolicy();
        boolean policyChanged = !cur.equals(lastAppliedServerPolicy);
        if (policyChanged) {
            LossyNetTransport.Policy prev = lastAppliedServerPolicy;
            lastAppliedServerPolicy = cur;
            serverBindFailedForPolicy = false;
            serverTransport.setPolicy(cur);
            if (prev != null && (prev.port() != cur.port() || !prev.bindHost().equals(cur.bindHost()))) {
                serverTransport.stopUdp();
            }
        }
        long epoch = runtime.lossyNetResetEpoch();
        if (epoch != lastServerResetEpoch) {
            lastServerResetEpoch = epoch;
            serverTransport.markTransportsDirty();
        }
        // Keep pure singleplayer integrated servers off UDP; bind only for dedicated or published LAN servers.
        boolean allowUdp = netActive && cur.udpEnabled() && (srv.isDedicatedServer() || srv.isPublished());
        if (allowUdp) {
            if (!serverTransport.isSocketOpen() && !serverBindFailedForPolicy) {
                try {
                    serverTransport.startServerFromPolicy();
                } catch (IOException ex) {
                    serverBindFailedForPolicy = true;
                    runtime.diagnostics().warn(
                        "LOSSY_NET_BIND_FAIL",
                        "Could not bind UDP port " + cur.port() + "; using TCP fallback: " + ex.getMessage()
                    );
                }
            }
        } else if (serverTransport.isSocketOpen()) {
            serverTransport.stopUdp();
        }
    }

    private void drainTxRing(byte[] scratch) {
        for (int i = 0; i < MAX_TX_DRAIN_PER_CALL; i++) {
            int len = runtime.pollLossyNetTx(scratch);
            if (len < 0) {
                break;
            }
            int side = LossyNetTransport.peekMln1Side(scratch, len);
            if (side == LossyNetTransport.SIDE_SERVER) {
                serverTransport.applyTxRecord(scratch, len);
            } else if (side == LossyNetTransport.SIDE_CLIENT) {
                if (clientTransport != null) {
                    clientTransport.applyTxRecord(scratch, len);
                }
            } else {
                runtime.diagnostics().warn("LOSSY_NET_TX_BAD", "Dropped malformed MLN1 TX record len=" + len);
            }
        }
    }

    private static InetAddress remoteInetAddress(Connection conn) {
        if (conn == null) {
            return null;
        }
        SocketAddress addr = conn.getRemoteAddress();
        return (addr instanceof InetSocketAddress isa) ? isa.getAddress() : null;
    }

    private static ServerPlayer findPlayerById(MinecraftServer srv, int entityId) {
        List<ServerPlayer> players = srv.getPlayerList().getPlayers();
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer sp = players.get(i);
            if (sp != null && sp.getId() == entityId) {
                return sp;
            }
        }
        return null;
    }
}
