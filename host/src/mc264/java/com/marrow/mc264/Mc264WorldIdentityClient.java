package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldIdentity;
import java.net.SocketAddress;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Client-only {@code 26.4.1} packet hooks feeding {@link Mc264WorldIdentity}.
 *
 * <p>Kept separate from {@link Mc264WorldIdentity} and listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never load or verify
 * {@code net.minecraft.client.*} types.
 */
public final class Mc264WorldIdentityClient {
    private Mc264WorldIdentityClient() {}

    /**
     * Tail hook on {@code ClientPacketListener.handleLogin(ClientboundLoginPacket)}. Runs on the
     * client main thread after {@code Minecraft.setLevel} and before chunk ingest or
     * {@code HOOK_CLIENT_TICK}.
     */
    public static void onClientLogin(ClientPacketListener listener, ClientboundLoginPacket packet) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || listener == null || packet == null) {
            return;
        }
        CommonPlayerSpawnInfo spawn = packet.commonPlayerSpawnInfo();
        String dimKey = spawn != null ? Mc264WorldIdentity.dimKeyName(spawn.dimension()) : WorldIdentity.DIM_OVERWORLD;
        String dimType = spawn != null ? Mc264WorldIdentity.dimTypeName(spawn.dimensionType()) : "";
        boolean isFlat = spawn != null && spawn.isFlat();
        int seaLevel = spawn != null ? spawn.seaLevel() : 0;
        boolean hardcore = packet.hardcore();
        List<String> allDims = Mc264WorldIdentity.dimKeyNames(packet.levels());
        Object clientLevel = listener.getLevel();

        Minecraft mc = Minecraft.getInstance();
        Connection conn = listener.getConnection();
        MinecraftServer localSrv = ad.activeServer();
        if (localSrv == null && mc != null) {
            localSrv = mc.getSingleplayerServer();
        }
        boolean isLocal = localSrv != null
            || (mc != null && (mc.isLocalServer() || mc.hasSingleplayerServer()))
            || (conn != null && conn.isMemoryConnection());

        HostCoreRuntime rt = ad.hostRuntime();
        WorldIdentity.Tracker tracker = ad.worldIdentity.tracker();
        if (isLocal) {
            UUID fallback = null;
            if (tracker.localServerUuid() == null && localSrv != null) {
                fallback = WorldIdentity.loadOrCreateLocalId(
                    localSrv.getWorldPath(LevelResource.ROOT), rt.diagnostics()
                );
            }
            tracker.onLocalClientLogin(listener, clientLevel, fallback, dimKey, dimType, allDims, isFlat, hardcore);
        } else {
            ServerData sd = listener.getServerData();
            if (sd == null && mc != null) {
                sd = mc.getCurrentServer();
            }
            Mc264PackSyncClient psc = ad.packSyncClient();
            String rawAddr = psc != null ? psc.resolveServerAddress(sd, conn) : (sd != null ? sd.ip : null);
            String fallbackName = sd != null ? sd.name : null;
            if ((rawAddr == null || rawAddr.isBlank()) && conn != null) {
                SocketAddress remote = conn.getRemoteAddress();
                if (remote != null) {
                    rawAddr = remote.toString();
                }
            }
            boolean isLan = sd != null && sd.isLan();
            boolean isRealm = sd != null && sd.isRealm();
            String serverKey = HostCoreRuntime.remoteServerDirKey(rawAddr, fallbackName, isLan, isRealm);
            tracker.onRemoteClientLogin(
                listener, clientLevel, serverKey, isLan, isRealm,
                dimKey, dimType, allDims, hardcore, isFlat, seaLevel
            );
        }
        tracker.flush(rt);
    }

    /**
     * Tail hook on {@code ClientPacketListener.handleRespawn(ClientboundRespawnPacket)}. Runs on
     * the client main thread after {@code Minecraft.setLevel} (on cross-dimension respawn) and
     * before chunk ingest or {@code HOOK_CLIENT_TICK}.
     */
    public static void onClientRespawn(ClientPacketListener listener, ClientboundRespawnPacket packet) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || listener == null || packet == null) {
            return;
        }
        CommonPlayerSpawnInfo spawn = packet.commonPlayerSpawnInfo();
        if (spawn == null) {
            return;
        }
        String dimKey = Mc264WorldIdentity.dimKeyName(spawn.dimension());
        String dimType = Mc264WorldIdentity.dimTypeName(spawn.dimensionType());
        WorldIdentity.Tracker tracker = ad.worldIdentity.tracker();
        tracker.onClientRespawn(listener.getLevel(), dimKey, dimType, spawn.isFlat());
        tracker.flush(ad.hostRuntime());
        ad.onClientRespawnCamera();
    }

    /**
     * Intercepts an inbound {@code marrow:world_id} ({@code MWI1}) custom payload.
     *
     * <p>When invoked on the Netty thread, returns {@code false} so vanilla's
     * {@code PacketUtils.ensureRunningOnSameThread} schedules the packet onto
     * {@code Minecraft.packetProcessor()} in strict FIFO order after {@code handleLogin}; when
     * re-entered on the client main thread, applies the frame and returns {@code true} to veto
     * vanilla handling and keep the packet away from mod {@code Net} queues.
     */
    static boolean onClientWorldIdPayload(
        Mc264Adapter ad,
        ClientCommonPacketListenerImpl listener,
        byte[] data
    ) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.packetProcessor() != null && !mc.packetProcessor().isSameThread()) {
            return false;
        }
        if (ad.activeServer() != null || (mc != null && (mc.isLocalServer() || mc.hasSingleplayerServer()))) {
            return true;
        }
        if (WorldIdentity.decodeMwi1(data) == null) {
            ad.hostRuntime().diagnostics().warn(
                "WORLD_ID_BAD_FRAME",
                "Rejected malformed inbound marrow:world_id frame len=" + (data != null ? data.length : -1)
            );
            return true;
        }
        WorldIdentity.Tracker tracker = ad.worldIdentity.tracker();
        if (tracker.onClientMwi1(listener, data)) {
            tracker.flush(ad.hostRuntime());
        }
        return true;
    }
}