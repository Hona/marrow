package com.marrow.mc264;

import com.marrow.hostcore.BulkNetScheduler;
import com.marrow.hostcore.HostCoreRuntime;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/**
 * Server-safe Minecraft {@code 26.4.1} bridge for {@code marrow:bulk} ({@code MBL1}).
 *
 * <p>Contains zero references to {@code net.minecraft.client.*} or other client-only packages so
 * it loads and verifies cleanly on dedicated servers. Client-side entrypoints receive the common
 * {@link Connection} extracted by {@link Mc264Adapter}.
 *
 * <p>Maps {@link Connection} to its Netty {@link Channel} using {@code Hook.tail} callbacks on
 * {@code Connection.channelActive} and {@code Connection.channelInactive} with a weak map (zero
 * reflection, since {@code Connection.channel} is {@code private}).
 */
public final class Mc264BulkNet {

    private static final int MAX_TX_DRAIN_PER_CALL = 256;

    /** Weak {@code Connection -> WeakReference<Channel>} table populated by {@code Mc264Hooks}. */
    private static final WeakHashMap<Connection, WeakReference<Channel>> CHANNELS = new WeakHashMap<>();

    private static volatile CustomPacketPayload.Type<MarrowPayload> bulkType;

    private final HostCoreRuntime runtime;
    private final BulkNetScheduler serverScheduler;
    private final BulkNetScheduler clientScheduler;
    private final ConcurrentHashMap<UUID, WeakReference<Connection>> playerConnections = new ConcurrentHashMap<>();
    private final BulkNetScheduler.RxSink rxSink;
    private volatile long lastServerResetEpoch = -1L;
    private volatile long lastClientResetEpoch = -1L;
    private volatile BulkNetScheduler.Policy lastAppliedServerPolicy;
    private volatile boolean pendingClientMarrowServer;

    public Mc264BulkNet(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        BulkNetScheduler.Policy initial = runtime.bulkNetPolicy();
        this.lastAppliedServerPolicy = initial;
        this.serverScheduler = new BulkNetScheduler(true, initial);
        this.clientScheduler = runtime.isDedicatedServer()
            ? null
            : new BulkNetScheduler(false, BulkNetScheduler.Policy.defaults());
        this.rxSink = new BulkNetScheduler.RxSink() {
            @Override
            public boolean pushControl(byte[] record) {
                return Mc264BulkNet.this.runtime.tryPushBulkNetRx(record, false);
            }

            @Override
            public boolean pushData(byte[] record) {
                return Mc264BulkNet.this.runtime.tryPushBulkNetRx(record, true);
            }
        };
    }

    /** Tail hook on {@code Connection.channelActive(ChannelHandlerContext)}. */
    public static void onChannelActive(Connection conn, ChannelHandlerContext ctx) {
        if (conn == null || ctx == null) {
            return;
        }
        Channel ch = ctx.channel();
        if (ch == null) {
            return;
        }
        synchronized (CHANNELS) {
            CHANNELS.put(conn, new WeakReference<>(ch));
        }
    }

    /** Tail hook on {@code Connection.channelInactive(ChannelHandlerContext)}. */
    public static void onChannelInactive(Connection conn, ChannelHandlerContext ctx) {
        if (conn == null) {
            return;
        }
        synchronized (CHANNELS) {
            CHANNELS.remove(conn);
        }
    }

    /** Tail hook on {@code PlayerList.placeNewPlayer(Connection, ServerPlayer, CommonListenerCookie)}. */
    public static void onPlaceNewPlayer(Connection conn, ServerPlayer player) {
        if (conn == null || player == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad != null) {
            ad.bulkNet().bindPlayerConnection(player, conn);
        }
    }

    /** Returns the mapped Netty {@link Channel} for {@code conn}, or {@code null} if inactive/absent. */
    public static Channel channelFor(Connection conn) {
        if (conn == null) {
            return null;
        }
        WeakReference<Channel> ref;
        synchronized (CHANNELS) {
            ref = CHANNELS.get(conn);
        }
        return ref != null ? ref.get() : null;
    }

    /** Probes live writability and memory-local status for {@code conn} with zero reflection. */
    public static BulkNetScheduler.LinkState probeConnection(Connection conn) {
        if (conn == null || !conn.isConnected()) {
            return BulkNetScheduler.LinkState.DISCONNECTED;
        }
        if (conn.isMemoryConnection()) {
            return new BulkNetScheduler.LinkState(
                true, true, BulkNetScheduler.MEMORY_LOCAL_TICK_BYTES, true
            );
        }
        Channel ch = channelFor(conn);
        if (ch == null || !ch.isActive()) {
            return new BulkNetScheduler.LinkState(true, false, 0L, false);
        }
        boolean writable = ch.isWritable();
        long beforeUnwritable = writable ? Math.max(0L, ch.bytesBeforeUnwritable()) : 0L;
        return new BulkNetScheduler.LinkState(true, writable, beforeUnwritable, false);
    }

    private static CustomPacketPayload.Type<MarrowPayload> payloadType() {
        CustomPacketPayload.Type<MarrowPayload> t = bulkType;
        if (t == null) {
            t = MarrowPayload.typeFor(BulkNetScheduler.CHANNEL);
            bulkType = t;
        }
        return t;
    }

    public BulkNetScheduler serverScheduler() {
        return serverScheduler;
    }

    public BulkNetScheduler clientScheduler() {
        return clientScheduler;
    }

    void bindPlayerConnection(ServerPlayer player, Connection conn) {
        if (player == null || conn == null) {
            return;
        }
        playerConnections.put(player.getUUID(), new WeakReference<>(conn));
    }

    private Connection connectionFor(ServerPlayer player) {
        if (player == null) {
            return null;
        }
        WeakReference<Connection> ref = playerConnections.get(player.getUUID());
        return ref != null ? ref.get() : null;
    }

    /** Called when a client passes {@code marrow:handshake}; queues {@code POLICY} + {@code HELLO}. */
    void onServerSawMarrowClient(ServerPlayer player) {
        if (player == null) {
            return;
        }
        Connection conn = connectionFor(player);
        boolean mem = conn != null && conn.isMemoryConnection();
        serverScheduler.onMarrowPeerReady(player.getId(), mem);
    }

    /** Called when a client receives {@code marrow:handshake} from a Marrow server. */
    void onClientSawMarrowServer(Connection clientConn) {
        if (clientScheduler == null) {
            return;
        }
        if (clientConn != null) {
            pendingClientMarrowServer = false;
            clientScheduler.onMarrowPeerReady(BulkNetScheduler.SERVER_PEER_ID, clientConn.isMemoryConnection());
        } else {
            pendingClientMarrowServer = true;
        }
    }

    /** Handles an inbound C2S {@code marrow:bulk} payload (intercepted before {@code EV_NET_*}). */
    void onServerPayload(ServerPlayer player, byte[] data) {
        if (player == null || data == null) {
            return;
        }
        Connection conn = connectionFor(player);
        boolean mem = conn != null && conn.isMemoryConnection();
        serverScheduler.onInboundFrame(player.getId(), data, System.nanoTime(), mem);
    }

    /** Handles an inbound S2C {@code marrow:bulk} payload (intercepted before {@code EV_NET_*}). */
    void onClientPayload(Connection clientConn, byte[] data) {
        if (clientScheduler == null || data == null) {
            return;
        }
        boolean mem = clientConn != null && clientConn.isMemoryConnection();
        clientScheduler.onInboundFrame(BulkNetScheduler.SERVER_PEER_ID, data, System.nanoTime(), mem);
    }

    /** Called when a {@link ServerPlayer} leaves the server. */
    void onPlayerLeave(ServerPlayer player) {
        if (player == null) {
            return;
        }
        playerConnections.remove(player.getUUID());
        serverScheduler.onPeerDisconnect(player.getId());
        if (runtime.isBulkNetAllocated()) {
            serverScheduler.flushRx(rxSink);
        }
    }

    /** Runs on the server thread right before {@code runtime.onServerTick(srv)}. */
    void onServerTickBefore(MinecraftServer srv) {
        if (!runtime.isInitialized() || srv == null) {
            return;
        }
        boolean netActive = runtime.isNetActive();
        if (!netActive && !runtime.isBulkNetAllocated() && !serverScheduler.hasAnyState()) {
            return;
        }
        syncServerPolicyAndEpoch();
        if (netActive) {
            runtime.ensureBulkNetRings();
        }
        if (runtime.isBulkNetAllocated()) {
            drainTxRing();
        }
        if (srv.getPlayerList() != null) {
            List<ServerPlayer> players = srv.getPlayerList().getPlayers();
            Set<Integer> live = new HashSet<>(Math.max(4, players.size() * 2));
            for (int i = 0; i < players.size(); i++) {
                ServerPlayer sp = players.get(i);
                if (sp == null || sp.hasDisconnected()) {
                    continue;
                }
                int pid = sp.getId();
                live.add(Integer.valueOf(pid));
                if (netActive) {
                    ChunkPos cp = sp.chunkPosition();
                    serverScheduler.updatePlayerPos(pid, Mc264Adapter.dimensionId(sp.level()), cp.x(), cp.z());
                }
            }
            serverScheduler.pruneMissingPeers(live);
        }
        if (runtime.isBulkNetAllocated()) {
            serverScheduler.flushRx(rxSink);
        }
    }

    /** Runs on the server thread at the end of {@code onServerTick}, draining paced S2C frames. */
    void onServerTickAfter(MinecraftServer srv) {
        if (!runtime.isInitialized() || srv == null) {
            return;
        }
        if (!runtime.isNetActive() && !runtime.isBulkNetAllocated() && !serverScheduler.hasAnyState()) {
            return;
        }
        if (runtime.isBulkNetAllocated()) {
            drainTxRing();
        }
        if (serverScheduler.peerCount() > 0 && srv.getPlayerList() != null) {
            double mspt = srv.getCurrentSmoothedTickTime();
            serverScheduler.drainTick(
                System.nanoTime(),
                mspt,
                peerId -> {
                    ServerPlayer sp = findPlayerById(srv, peerId);
                    if (sp == null || sp.connection == null || sp.hasDisconnected()) {
                        return BulkNetScheduler.LinkState.DISCONNECTED;
                    }
                    return probeConnection(connectionFor(sp));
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
        if (runtime.isBulkNetAllocated()) {
            serverScheduler.flushRx(rxSink);
        }
    }

    /** Runs on the client thread right before {@code runtime.onClientTick}. */
    void onClientTickBefore(Connection clientConn, boolean hasLevel, int clientDim) {
        if (clientScheduler == null || !runtime.isInitialized()) {
            return;
        }
        boolean netActive = runtime.isNetActive();
        if (!netActive && !runtime.isBulkNetAllocated() && !clientScheduler.hasAnyState()
            && !pendingClientMarrowServer) {
            return;
        }
        long epoch = runtime.bulkNetResetEpoch();
        if (epoch != lastClientResetEpoch) {
            lastClientResetEpoch = epoch;
            clientScheduler.markPolicyRxDirty();
        }
        if (pendingClientMarrowServer && clientConn != null && clientConn.isConnected()) {
            pendingClientMarrowServer = false;
            clientScheduler.onMarrowPeerReady(BulkNetScheduler.SERVER_PEER_ID, clientConn.isMemoryConnection());
        }
        if (netActive) {
            runtime.ensureBulkNetRings();
        }
        if (runtime.isBulkNetAllocated()) {
            drainTxRing();
        }
        if (hasLevel) {
            clientScheduler.updatePeerDimension(BulkNetScheduler.SERVER_PEER_ID, clientDim);
        }
        if (runtime.isBulkNetAllocated()) {
            clientScheduler.flushRx(rxSink);
        }
    }

    /** Runs on the client thread at the end of {@code onClientTick}, draining paced C2S frames. */
    void onClientTickAfter(Connection clientConn) {
        if (clientScheduler == null || !runtime.isInitialized()) {
            return;
        }
        if (!runtime.isNetActive() && !runtime.isBulkNetAllocated() && !clientScheduler.hasAnyState()) {
            return;
        }
        if (runtime.isBulkNetAllocated()) {
            drainTxRing();
        }
        if (clientScheduler.peerCount() > 0) {
            clientScheduler.drainTick(
                System.nanoTime(),
                0.0,
                peerId -> peerId == BulkNetScheduler.SERVER_PEER_ID
                    ? probeConnection(clientConn)
                    : BulkNetScheduler.LinkState.DISCONNECTED,
                (peerId, frame) -> {
                    if (peerId != BulkNetScheduler.SERVER_PEER_ID
                        || clientConn == null
                        || !clientConn.isConnected()
                        || frame.length > MarrowPayload.MAX_C2S_PAYLOAD_BYTES) {
                        return false;
                    }
                    clientConn.send(new ServerboundCustomPayloadPacket(new MarrowPayload(payloadType(), frame)));
                    return true;
                }
            );
        }
        if (runtime.isBulkNetAllocated()) {
            clientScheduler.flushRx(rxSink);
        }
    }

    /** Resets server-side bulk streams and player connection bindings on server stop. */
    void onServerStop() {
        playerConnections.clear();
        serverScheduler.resetWorld();
        if (runtime.isBulkNetAllocated()) {
            serverScheduler.flushRx(rxSink);
        }
    }

    /** Resets client-side bulk streams on client disconnect. */
    void onClientDisconnect() {
        pendingClientMarrowServer = false;
        if (clientScheduler == null) {
            return;
        }
        clientScheduler.setPolicy(BulkNetScheduler.Policy.defaults());
        clientScheduler.resetWorld();
        if (runtime.isBulkNetAllocated()) {
            clientScheduler.flushRx(rxSink);
        }
    }

    /** Clears all state when {@link Mc264Adapter} uninstalls. */
    void shutdown() {
        playerConnections.clear();
        pendingClientMarrowServer = false;
        serverScheduler.resetAll();
        if (clientScheduler != null) {
            clientScheduler.resetAll();
        }
    }

    private void syncServerPolicyAndEpoch() {
        BulkNetScheduler.Policy cur = runtime.bulkNetPolicy();
        if (cur != lastAppliedServerPolicy) {
            lastAppliedServerPolicy = cur;
            serverScheduler.setPolicy(cur);
        }
        long epoch = runtime.bulkNetResetEpoch();
        if (epoch != lastServerResetEpoch) {
            lastServerResetEpoch = epoch;
            serverScheduler.markPolicyRxDirty();
        }
    }

    private void drainTxRing() {
        for (int i = 0; i < MAX_TX_DRAIN_PER_CALL; i++) {
            byte[] rec = runtime.pollBulkNetTx();
            if (rec == null) {
                break;
            }
            int side = BulkNetScheduler.peekMbn1Side(rec);
            if (side == BulkNetScheduler.SIDE_SERVER) {
                serverScheduler.applyTxRecord(rec);
            } else if (side == BulkNetScheduler.SIDE_CLIENT) {
                if (clientScheduler != null) {
                    clientScheduler.applyTxRecord(rec);
                }
            } else if (side == BulkNetScheduler.SIDE_BOTH) {
                serverScheduler.applyTxRecord(rec);
                if (clientScheduler != null) {
                    clientScheduler.applyTxRecord(rec);
                }
            } else {
                runtime.diagnostics().warn("BULK_NET_TX_BAD", "Dropped malformed MBN1 TX record len=" + rec.length);
            }
        }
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
