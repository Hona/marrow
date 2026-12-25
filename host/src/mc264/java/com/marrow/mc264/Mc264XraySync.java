package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PackSyncCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.Permissions;

/**
 * Server-safe Minecraft {@code 26.4.1} coordinator for {@code marrow:xray} ({@code MXR1})
 * 4 Hz snapshot sync and the client {@code F8} / {@code Shift+F8} toggle state.
 *
 * <p>Contains zero references to {@code net.minecraft.client.*} or any other client-only
 * package so it loads cleanly on dedicated servers without modifying {@code DedicatedServerTest}.
 * When no player is subscribed, {@link #onServerTick} returns in a single {@code isEmpty()}
 * check with zero allocations and zero native calls.
 */
public final class Mc264XraySync {

    /** Default GLFW key code for toggling Factory X-Ray ({@code KEY_F8}). */
    public static final int DEFAULT_KEY_CODE = 297;

    /** Lowest accepted GLFW key code for {@code marrow.xray.key}. */
    public static final int MIN_KEY_CODE = 32;

    /** Highest accepted GLFW key code for {@code marrow.xray.key}. */
    public static final int MAX_KEY_CODE = 348;

    /** Broadcast interval in server ticks (5 ticks = 4 Hz at 20 TPS). */
    public static final int BROADCAST_INTERVAL_TICKS = 5;

    /** Minimum operator permission level required when {@code marrow.xray.allow_all} is off. */
    public static final int REQUIRED_OP_LEVEL = 2;

    /** Hard upper bound on concurrent server-side {@code marrow:xray} subscribers. */
    public static final int MAX_SUBSCRIBERS = 64;

    /** Cache TTL for {@code marrow.xray.allow_all} queries (1.5 s) to prevent non-op query amplification. */
    public static final long ALLOW_ALL_CACHE_NS = 1_500_000_000L;

    /** Exact byte length of a {@code marrow.ctl.xray.snap_build} payload. */
    public static final int SNAP_BUILD_REQ_BYTES = 24;

    /** Host-only control key building a cached {@code MXR1} snapshot (empty clears/releases). */
    public static final String CTL_SNAP_BUILD = "marrow.ctl.xray.snap_build";

    /** Host-only control key applying or clearing the client's remote {@code MXR1} view. */
    public static final String CTL_REMOTE_APPLY = "marrow.ctl.xray.remote_apply";

    /** Public runtime config key toggling or cycling X-Ray. */
    public static final String CFG_XRAY = "marrow.xray";

    /** Public runtime config key (and JVM system property) allowing non-op X-Ray subscribers. */
    public static final String CFG_XRAY_ALLOW_ALL = "marrow.xray.allow_all";

    /** Public runtime config key (and JVM system property) overriding the toggle key code. */
    public static final String CFG_XRAY_KEY = "marrow.xray.key";

    private static final byte[] EMPTY_BYTES = new byte[0];

    /** Active server-side subscription for one authenticated player. */
    public record Subscription(int radius, int domainMask) {}

    /** Minimal server-side player snapshot used by {@link #tickSubscribers}. */
    public record PlayerPose(UUID id, int dim, int x, int y, int z, int permissionLevel) {}

    /** Top-level state fields parsed from {@link HostCoreRuntime#QUERY_XRAY_JSON}. */
    public record ClientState(boolean enabled, int radius, int domainMask, int keyCode, boolean allowAll) {}

    /** Result of processing an inbound C2S {@code MXR1} {@code SUBSCRIBE} frame. */
    public enum SubscribeOutcome {
        SUBSCRIBED,
        UNSUBSCRIBED,
        DENIED,
        CAPACITY_FULL,
        INVALID
    }

    /** Result of processing an inbound S2C {@code MXR1} frame on the client. */
    public enum ClientPayloadOutcome {
        APPLIED_SNAPSHOT,
        DENIED_REQUIRES_OP,
        IGNORED,
        INVALID
    }

    /** Builds or releases encoded {@code MXR1} {@code SNAPSHOT} frames for {@link #tickSubscribers}. */
    public interface SnapshotProvider {
        byte[] buildSnapshot(int dim, int x, int y, int z, int radius, int domainMask);

        void releaseSnapshots();
    }

    /** Delivers an encoded S2C {@code MXR1} frame to a subscriber. */
    @FunctionalInterface
    public interface PacketSink {
        void send(UUID playerId, byte[] mxr1Frame);
    }

    /** Serializes server-side subscriber mutations with snapshot build/release so telemetry never leaks on. */
    private final Object serverLock = new Object();
    private final ConcurrentHashMap<UUID, Subscription> subscribers = new ConcurrentHashMap<>();
    private volatile boolean allowAllCacheValid;
    private volatile boolean allowAllCached;
    private volatile long allowAllCachedAtNs;

    private volatile int keyCode = readInitialKeyCode();
    private volatile boolean clientSubscribedRemote;
    private volatile boolean clientHasRemoteView;

    private static int readInitialKeyCode() {
        String raw = System.getProperty(CFG_XRAY_KEY);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_KEY_CODE;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return (parsed >= MIN_KEY_CODE && parsed <= MAX_KEY_CODE) ? parsed : DEFAULT_KEY_CODE;
        } catch (NumberFormatException ex) {
            return DEFAULT_KEY_CODE;
        }
    }

    /** Returns the active GLFW key code for toggling Factory X-Ray (default {@code 297}). */
    public int keyCode() {
        return keyCode;
    }

    /** Updates the cached GLFW toggle key code if within {@code 32..348}. */
    public void setKeyCode(int glfwKey) {
        if (glfwKey >= MIN_KEY_CODE && glfwKey <= MAX_KEY_CODE) {
            this.keyCode = glfwKey;
        }
    }

    /** Returns {@code true} while this client holds an active remote {@code marrow:xray} subscription. */
    public boolean isClientSubscribedRemote() {
        return clientSubscribedRemote;
    }

    /** Package-private test hook for setting {@code clientSubscribedRemote}. */
    void setClientSubscribedRemoteForTest(boolean subscribed) {
        this.clientSubscribedRemote = subscribed;
    }

    /** Returns the number of currently active server-side subscribers. */
    public int subscriberCount() {
        return subscribers.size();
    }

    /** Returns the active subscription for {@code playerId}, or {@code null} if absent. */
    public Subscription subscriptionFor(UUID playerId) {
        return playerId == null ? null : subscribers.get(playerId);
    }

    /** Returns {@code true} when a player with {@code permissionLevel} may subscribe to X-Ray. */
    public static boolean isAllowed(int permissionLevel, boolean allowAll) {
        return allowAll || permissionLevel >= REQUIRED_OP_LEVEL;
    }

    /** Maps a Minecraft {@code 26.4.1} {@link PermissionSet} to the integer level {@code 0..4}. */
    public static int permissionLevel(PermissionSet permissions) {
        if (permissions == null) {
            return 0;
        }
        return permissions.hasPermission(Permissions.COMMANDS_OWNER) ? 4
            : permissions.hasPermission(Permissions.COMMANDS_ADMIN) ? 3
            : permissions.hasPermission(Permissions.COMMANDS_GAMEMASTER) ? 2
            : permissions.hasPermission(Permissions.COMMANDS_MODERATOR) ? 1
            : 0;
    }

    /**
     * Strictly decodes a 12-byte C2S {@code MXR1} {@code SUBSCRIBE} frame without touching
     * Minecraft server state or native runtime. Returns {@code null} if malformed.
     */
    public static PackSyncCodec.XraySubscribe decodeServerSubscribe(byte[] raw) {
        if (raw == null || raw.length != PackSyncCodec.MXR1_SUBSCRIBE_BYTES) {
            return null;
        }
        try {
            PackSyncCodec.Mxr1Message msg = PackSyncCodec.decodeMxr1(raw, true);
            return msg instanceof PackSyncCodec.XraySubscribe sub ? sub : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Strictly decodes an S2C {@code MXR1} frame ({@code SNAPSHOT} or {@code DENIED}) without
     * touching native runtime. Returns {@code null} if malformed or oversized.
     */
    public static PackSyncCodec.Mxr1Message decodeClientPayload(byte[] raw) {
        if (raw == null
            || raw.length < PackSyncCodec.MXR1_DENIED_BYTES
            || raw.length > PackSyncCodec.MXR1_MAX_SNAPSHOT_BYTES) {
            return null;
        }
        try {
            return PackSyncCodec.decodeMxr1(raw, false);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Encodes a 24-byte little-endian {@code marrow.ctl.xray.snap_build} request (clamping radius to {@code 8..48}). */
    public static byte[] encodeSnapBuildRequest(int dim, int x, int y, int z, int radius, int domainMask) {
        int clampedR = PackSyncCodec.clampServerRadius(radius);
        int mask = domainMask & PackSyncCodec.MXR1_DOMAIN_MASK_ALL;
        if (mask == 0) {
            mask = PackSyncCodec.MXR1_DOMAIN_MASK_ALL;
        }
        byte[] req = new byte[SNAP_BUILD_REQ_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, dim);
        bb.putInt(4, x);
        bb.putInt(8, y);
        bb.putInt(12, z);
        bb.putInt(16, clampedR);
        bb.putInt(20, mask);
        return req;
    }

    /**
     * Returns the cached {@code allow_all} policy, calling {@code loader} at most once per
     * {@link #ALLOW_ALL_CACHE_NS} nanoseconds.
     */
    public boolean isAllowAllCached(long nowNs, BooleanSupplier loader) {
        if (allowAllCacheValid && (nowNs - allowAllCachedAtNs) < ALLOW_ALL_CACHE_NS) {
            return allowAllCached;
        }
        synchronized (serverLock) {
            if (allowAllCacheValid && (nowNs - allowAllCachedAtNs) < ALLOW_ALL_CACHE_NS) {
                return allowAllCached;
            }
            boolean val = loader != null && loader.getAsBoolean();
            allowAllCached = val;
            allowAllCachedAtNs = nowNs;
            allowAllCacheValid = true;
            return val;
        }
    }

    /** Clears the cached {@code allow_all} policy value. */
    public void invalidateAllowAllCache() {
        allowAllCacheValid = false;
    }

    /**
     * Decodes and enforces policy for one inbound C2S {@code MXR1} {@code SUBSCRIBE} frame.
     * Pure of Minecraft entity types so unit tests can exercise it directly.
     */
    public SubscribeOutcome handleSubscribeBytes(
        UUID playerId,
        int permissionLevel,
        boolean allowAll,
        byte[] raw,
        Consumer<byte[]> replySink,
        Runnable onBecameEmpty
    ) {
        if (playerId == null) {
            return SubscribeOutcome.INVALID;
        }
        PackSyncCodec.XraySubscribe sub = decodeServerSubscribe(raw);
        if (sub == null) {
            return SubscribeOutcome.INVALID;
        }
        return handleSubscribe(playerId, permissionLevel, () -> allowAll, sub, replySink, onBecameEmpty);
    }

    /**
     * Applies an already-decoded {@code MXR1} {@code SUBSCRIBE} frame under {@code serverLock}.
     * Evaluates {@code allowAllSupplier} only when {@code sub.enabled()} and
     * {@code permissionLevel < REQUIRED_OP_LEVEL}.
     */
    public SubscribeOutcome handleSubscribe(
        UUID playerId,
        int permissionLevel,
        BooleanSupplier allowAllSupplier,
        PackSyncCodec.XraySubscribe sub,
        Consumer<byte[]> replySink,
        Runnable onBecameEmpty
    ) {
        if (playerId == null || sub == null) {
            return SubscribeOutcome.INVALID;
        }
        if (!sub.enabled()) {
            removeSubscriber(playerId, onBecameEmpty);
            return SubscribeOutcome.UNSUBSCRIBED;
        }
        boolean allowed = permissionLevel >= REQUIRED_OP_LEVEL
            || (allowAllSupplier != null && allowAllSupplier.getAsBoolean());
        if (!allowed) {
            removeSubscriber(playerId, onBecameEmpty);
            if (replySink != null) {
                replySink.accept(PackSyncCodec.encodeXrayDenied(PackSyncCodec.MXR1_DENIED_REQUIRES_OP));
            }
            return SubscribeOutcome.DENIED;
        }
        int radius = PackSyncCodec.clampServerRadius(sub.radius());
        int mask = sub.domainMask() == 0 ? PackSyncCodec.MXR1_DOMAIN_MASK_ALL : sub.domainMask();
        synchronized (serverLock) {
            if (!subscribers.containsKey(playerId) && subscribers.size() >= MAX_SUBSCRIBERS) {
                if (replySink != null) {
                    replySink.accept(PackSyncCodec.encodeXrayDenied(PackSyncCodec.MXR1_DENIED_REQUIRES_OP));
                }
                return SubscribeOutcome.CAPACITY_FULL;
            }
            subscribers.put(playerId, new Subscription(radius, mask));
            return SubscribeOutcome.SUBSCRIBED;
        }
    }

    /**
     * Broadcasts {@code MXR1} {@code SNAPSHOT} frames at 4 Hz (every 5 server ticks) when at
     * least one subscriber is active. Re-checks permissions so de-opped players are evicted and
     * sent {@code MXR1} {@code DENIED}. Returns the number of snapshots sent.
     */
    public int tickSubscribers(
        long serverTick,
        boolean allowAll,
        Function<UUID, PlayerPose> poseLookup,
        SnapshotProvider provider,
        PacketSink sink
    ) {
        return tickSubscribersLazy(serverTick, () -> allowAll, poseLookup, provider, sink);
    }

    /**
     * Same as {@link #tickSubscribers}, resolving {@code allowAllSupplier} lazily only when an
     * active subscriber has {@code permissionLevel < REQUIRED_OP_LEVEL}.
     */
    public int tickSubscribersLazy(
        long serverTick,
        BooleanSupplier allowAllSupplier,
        Function<UUID, PlayerPose> poseLookup,
        SnapshotProvider provider,
        PacketSink sink
    ) {
        if (subscribers.isEmpty()) {
            return 0;
        }
        if (Long.remainderUnsigned(serverTick, BROADCAST_INTERVAL_TICKS) != 0L) {
            return 0;
        }
        if (poseLookup == null || provider == null || sink == null) {
            return 0;
        }
        synchronized (serverLock) {
            if (subscribers.isEmpty()) {
                return 0;
            }
            int sent = 0;
            boolean removedAny = false;
            boolean allowAllChecked = false;
            boolean allowAll = false;
            for (Map.Entry<UUID, Subscription> entry : subscribers.entrySet()) {
                UUID id = entry.getKey();
                Subscription sub = entry.getValue();
                PlayerPose pose = poseLookup.apply(id);
                if (pose == null) {
                    if (subscribers.remove(id, sub)) {
                        removedAny = true;
                    }
                    continue;
                }
                boolean allowed = pose.permissionLevel() >= REQUIRED_OP_LEVEL;
                if (!allowed) {
                    if (!allowAllChecked) {
                        allowAll = allowAllSupplier != null && allowAllSupplier.getAsBoolean();
                        allowAllChecked = true;
                    }
                    allowed = allowAll;
                }
                if (!allowed) {
                    if (subscribers.remove(id, sub)) {
                        removedAny = true;
                    }
                    sink.send(id, PackSyncCodec.encodeXrayDenied(PackSyncCodec.MXR1_DENIED_REQUIRES_OP));
                    continue;
                }
                byte[] snap = provider.buildSnapshot(
                    pose.dim(), pose.x(), pose.y(), pose.z(), sub.radius(), sub.domainMask()
                );
                if (snap != null
                    && snap.length >= PackSyncCodec.MXR1_SNAPSHOT_HEADER_BYTES
                    && snap.length <= PackSyncCodec.MXR1_MAX_SNAPSHOT_BYTES) {
                    sink.send(id, snap);
                    sent++;
                }
            }
            if (removedAny && subscribers.isEmpty()) {
                provider.releaseSnapshots();
            }
            return sent;
        }
    }

    /** Removes one subscriber and invokes {@code onBecameEmpty} on a non-empty to empty transition. */
    public boolean removeSubscriber(UUID playerId, Runnable onBecameEmpty) {
        if (playerId == null || subscribers.isEmpty()) {
            return false;
        }
        synchronized (serverLock) {
            Subscription prev = subscribers.remove(playerId);
            if (prev == null) {
                return false;
            }
            if (subscribers.isEmpty() && onBecameEmpty != null) {
                onBecameEmpty.run();
            }
            return true;
        }
    }

    /** Clears all subscribers and invokes {@code onBecameEmpty} if any were present. */
    public void clearSubscribers(Runnable onBecameEmpty) {
        synchronized (serverLock) {
            if (subscribers.isEmpty()) {
                return;
            }
            subscribers.clear();
            if (onBecameEmpty != null) {
                onBecameEmpty.run();
            }
        }
    }

    /**
     * Handles an authenticated inbound C2S {@code marrow:xray} packet from the Netty IO thread.
     * Decodes and validates the 12-byte frame immediately (dropping malformed frames before
     * touching {@code player.permissions()} or native queries), then hops onto the server thread
     * via {@code srv.execute(...)}.
     */
    public boolean onServerPayload(MinecraftServer srv, ServerPlayer player, byte[] data, HostCoreRuntime runtime) {
        if (player == null || runtime == null || !runtime.isInitialized()) {
            return false;
        }
        final UUID playerId = player.getUUID();
        final PackSyncCodec.XraySubscribe sub = decodeServerSubscribe(data);
        if (sub == null) {
            runtime.diagnostics().warn(
                "XRAY_C2S_INVALID",
                "Dropped malformed MXR1 C2S frame from player=" + playerId
                    + " len=" + (data != null ? data.length : 0)
            );
            return false;
        }
        if (srv == null || !srv.isRunning() || srv.isStopped()) {
            return false;
        }
        srv.execute(() -> applyServerSubscribeOnThread(srv, playerId, sub, runtime));
        return true;
    }

    private void applyServerSubscribeOnThread(
        MinecraftServer srv,
        UUID playerId,
        PackSyncCodec.XraySubscribe sub,
        HostCoreRuntime runtime
    ) {
        if (srv.isStopped() || !runtime.isInitialized()) {
            return;
        }
        if (!sub.enabled()) {
            removeSubscriber(playerId, () -> releaseRuntimeSnapshots(runtime));
            return;
        }
        ServerPlayer live = srv.getPlayerList().getPlayer(playerId);
        if (live == null || live.connection == null) {
            return;
        }
        int perm = permissionLevel(live.permissions());
        SubscribeOutcome outcome = handleSubscribe(
            playerId,
            perm,
            () -> isAllowAllCached(System.nanoTime(), () -> queryAllowAll(runtime)),
            sub,
            reply -> sendS2c(live, reply),
            () -> releaseRuntimeSnapshots(runtime)
        );
        if (outcome == SubscribeOutcome.CAPACITY_FULL) {
            runtime.diagnostics().warn(
                "XRAY_SUBSCRIBERS_FULL",
                "Refused MXR1 SUBSCRIBE from player=" + playerId + " (cap " + MAX_SUBSCRIBERS + ")"
            );
        }
    }

    /** Server-tick hook: zero-tax when {@code subscribers} is empty, otherwise broadcasts at 4 Hz. */
    public void onServerTick(MinecraftServer srv, HostCoreRuntime runtime) {
        if (subscribers.isEmpty() || srv == null || runtime == null || !runtime.isInitialized()) {
            return;
        }
        long tick = Integer.toUnsignedLong(srv.getTickCount());
        if (Long.remainderUnsigned(tick, BROADCAST_INTERVAL_TICKS) != 0L) {
            return;
        }
        SnapshotProvider provider = new SnapshotProvider() {
            @Override
            public byte[] buildSnapshot(int dim, int x, int y, int z, int radius, int domainMask) {
                byte[] req = encodeSnapBuildRequest(dim, x, y, z, radius, domainMask);
                int len = runtime.setControlBytes(CTL_SNAP_BUILD, req);
                if (len < PackSyncCodec.MXR1_SNAPSHOT_HEADER_BYTES || len > PackSyncCodec.MXR1_MAX_SNAPSHOT_BYTES) {
                    return null;
                }
                return runtime.queryBytes(HostCoreRuntime.QUERY_XRAY_SNAP, 0L);
            }

            @Override
            public void releaseSnapshots() {
                releaseRuntimeSnapshots(runtime);
            }
        };
        tickSubscribersLazy(
            tick,
            () -> isAllowAllCached(System.nanoTime(), () -> queryAllowAll(runtime)),
            id -> {
                ServerPlayer sp = srv.getPlayerList().getPlayer(id);
                if (sp == null || sp.connection == null) {
                    return null;
                }
                BlockPos pos = sp.blockPosition();
                return new PlayerPose(
                    id,
                    Mc264Adapter.dimensionId(sp.level()),
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    permissionLevel(sp.permissions())
                );
            },
            provider,
            (id, frame) -> {
                ServerPlayer sp = srv.getPlayerList().getPlayer(id);
                if (sp != null) {
                    sendS2c(sp, frame);
                }
            }
        );
    }

    /** Removes a disconnecting player's subscription and releases server telemetry if last. */
    public void onPlayerLeave(UUID playerId, HostCoreRuntime runtime) {
        removeSubscriber(playerId, () -> releaseRuntimeSnapshots(runtime));
    }

    /** Clears all server subscriptions on server stop and releases server telemetry if active. */
    public void onServerStop(HostCoreRuntime runtime) {
        invalidateAllowAllCache();
        clearSubscribers(() -> releaseRuntimeSnapshots(runtime));
    }

    /**
     * Handles a client {@code F8} (toggle) or {@code Shift+F8} (cycle domain) press on the client thread.
     * On a remote server, pushes an updated {@code MXR1} {@code SUBSCRIBE} frame over {@code conn}.
     */
    public boolean onClientKeyToggle(HostCoreRuntime runtime, boolean shiftHeld, boolean isRemote, Connection conn) {
        if (runtime == null || !runtime.isInitialized()) {
            return false;
        }
        int rc = runtime.setConfig(CFG_XRAY, shiftHeld ? "cycle" : "toggle");
        if (rc < 0) {
            return false;
        }
        syncRemoteSubscription(runtime, isRemote, conn);
        return true;
    }

    /**
     * Refreshes the cached toggle key code and, when connected to a remote server, pushes an
     * updated {@code MXR1} {@code SUBSCRIBE} frame (or unsubscribes and clears the cached remote
     * view when disabled) after a client-side {@code marrow.xray*} config change.
     */
    public void syncRemoteSubscription(HostCoreRuntime runtime, boolean isRemote, Connection conn) {
        if (runtime == null || !runtime.isInitialized()) {
            return;
        }
        ClientState st = queryClientState(runtime);
        syncRemoteSubscriptionCore(
            st,
            isRemote,
            frame -> sendC2s(conn, frame),
            () -> runtime.setControlBytes(CTL_REMOTE_APPLY, EMPTY_BYTES)
        );
    }

    /** Pure client-thread remote subscription sync after a {@code marrow.xray*} config change. */
    void syncRemoteSubscriptionCore(
        ClientState st,
        boolean isRemote,
        Consumer<byte[]> c2sSink,
        Runnable clearRemoteView
    ) {
        if (st != null) {
            setKeyCode(st.keyCode());
        }
        if (!isRemote) {
            return;
        }
        boolean enabled = st != null && st.enabled();
        int radius = st != null ? PackSyncCodec.clampServerRadius(st.radius()) : PackSyncCodec.MXR1_MAX_SERVER_RADIUS;
        int mask = st != null ? (st.domainMask() & PackSyncCodec.MXR1_DOMAIN_MASK_ALL) : PackSyncCodec.MXR1_DOMAIN_MASK_ALL;
        if (mask == 0) {
            mask = PackSyncCodec.MXR1_DOMAIN_MASK_ALL;
        }
        if (enabled || clientSubscribedRemote) {
            clientSubscribedRemote = enabled;
            if (c2sSink != null) {
                c2sSink.accept(PackSyncCodec.encodeXraySubscribe(enabled, radius, mask));
            }
        }
        if (!enabled && clientHasRemoteView) {
            clientHasRemoteView = false;
            if (clearRemoteView != null) {
                clearRemoteView.run();
            }
        }
    }

    /**
     * Applies a decoded S2C {@code marrow:xray} frame on the client main thread.
     * Drops late or unsolicited frames whenever {@code !isRemote || !clientSubscribedRemote}.
     */
    public ClientPayloadOutcome applyClientPayload(
        PackSyncCodec.Mxr1Message msg,
        byte[] raw,
        boolean isRemote,
        HostCoreRuntime runtime
    ) {
        if (msg == null || raw == null || runtime == null || !runtime.isInitialized()) {
            return ClientPayloadOutcome.INVALID;
        }
        return applyClientPayloadCore(
            msg,
            isRemote,
            () -> runtime.setControlBytes(CTL_REMOTE_APPLY, raw),
            () -> {
                runtime.setControlBytes(CTL_REMOTE_APPLY, EMPTY_BYTES);
                runtime.setConfig(CFG_XRAY, "0");
            }
        );
    }

    /** Pure client-thread state transition for an already-decoded S2C {@code MXR1} frame. */
    ClientPayloadOutcome applyClientPayloadCore(
        PackSyncCodec.Mxr1Message msg,
        boolean isRemote,
        IntSupplier applySnapshot,
        Runnable onDenied
    ) {
        if (msg == null) {
            return ClientPayloadOutcome.INVALID;
        }
        if (!isRemote || !clientSubscribedRemote) {
            return ClientPayloadOutcome.IGNORED;
        }
        if (msg instanceof PackSyncCodec.XraySnapshot) {
            int rc = applySnapshot != null ? applySnapshot.getAsInt() : -1;
            if (rc < 0) {
                return ClientPayloadOutcome.INVALID;
            }
            clientHasRemoteView = true;
            return ClientPayloadOutcome.APPLIED_SNAPSHOT;
        }
        if (msg instanceof PackSyncCodec.XrayDenied) {
            clientSubscribedRemote = false;
            clientHasRemoteView = false;
            if (onDenied != null) {
                onDenied.run();
            }
            return ClientPayloadOutcome.DENIED_REQUIRES_OP;
        }
        return ClientPayloadOutcome.INVALID;
    }

    /**
     * Unsubscribes, clears any cached remote {@code MXR1} view, and resets {@code marrow.xray = 0}
     * when disconnecting from a remote server with an active subscription (zero-tax if unused).
     */
    public void onClientDisconnect(HostCoreRuntime runtime, Connection conn) {
        boolean wasSub = clientSubscribedRemote;
        boolean hadView = clientHasRemoteView;
        clientSubscribedRemote = false;
        clientHasRemoteView = false;
        if (wasSub && conn != null && conn.isConnected()) {
            sendC2s(conn, PackSyncCodec.encodeXraySubscribe(false, PackSyncCodec.MXR1_MIN_RADIUS, PackSyncCodec.MXR1_DOMAIN_MASK_ALL));
        }
        if ((wasSub || hadView) && runtime != null && runtime.isInitialized()) {
            runtime.setControlBytes(CTL_REMOTE_APPLY, EMPTY_BYTES);
            if (wasSub) {
                runtime.setConfig(CFG_XRAY, "0");
            }
        }
    }

    /** Parses the top-level scalar fields of a {@code QUERY_XRAY_JSON} UTF-8 payload. */
    public static ClientState parseClientStateJson(byte[] jsonBytes) {
        if (jsonBytes == null || jsonBytes.length < 2) {
            return null;
        }
        String s = new String(jsonBytes, StandardCharsets.UTF_8);
        // Restrict scan to the top-level scalar prefix before the first nested object/array ("totals").
        int stop = s.indexOf("\"totals\"");
        String head = stop > 0 ? s.substring(0, stop) : s;
        boolean enabled = parseJsonBool(head, "\"enabled\":", false);
        int mask = parseJsonInt(head, "\"domain_mask\":", PackSyncCodec.MXR1_DOMAIN_MASK_ALL);
        int radius = parseJsonInt(head, "\"radius\":", PackSyncCodec.MXR1_MAX_SERVER_RADIUS);
        int key = parseJsonInt(head, "\"key\":", DEFAULT_KEY_CODE);
        boolean allowAll = parseJsonBool(head, "\"allow_all\":", false);
        return new ClientState(enabled, radius, mask, key, allowAll);
    }

    private static boolean parseJsonBool(String head, String key, boolean fallback) {
        int idx = head.indexOf(key);
        if (idx < 0) {
            return fallback;
        }
        int p = idx + key.length();
        while (p < head.length() && head.charAt(p) == ' ') {
            p++;
        }
        if (head.startsWith("true", p)) {
            return true;
        }
        if (head.startsWith("false", p)) {
            return false;
        }
        return fallback;
    }

    private static int parseJsonInt(String head, String key, int fallback) {
        int idx = head.indexOf(key);
        if (idx < 0) {
            return fallback;
        }
        int p = idx + key.length();
        while (p < head.length() && head.charAt(p) == ' ') {
            p++;
        }
        int end = p;
        while (end < head.length() && head.charAt(end) >= '0' && head.charAt(end) <= '9') {
            end++;
        }
        if (end == p) {
            return fallback;
        }
        try {
            return Integer.parseInt(head.substring(p, end));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static ClientState queryClientState(HostCoreRuntime runtime) {
        byte[] raw = runtime.queryBytes(HostCoreRuntime.QUERY_XRAY_JSON, 0L);
        return parseClientStateJson(raw);
    }

    private static boolean queryAllowAll(HostCoreRuntime runtime) {
        String prop = System.getProperty(CFG_XRAY_ALLOW_ALL);
        if (prop != null) {
            String t = prop.trim();
            if ("1".equals(t) || "true".equalsIgnoreCase(t) || "on".equalsIgnoreCase(t)) {
                return true;
            }
        }
        ClientState st = queryClientState(runtime);
        return st != null && st.allowAll();
    }

    private static void releaseRuntimeSnapshots(HostCoreRuntime runtime) {
        if (runtime != null && runtime.isInitialized()) {
            runtime.setControlBytes(CTL_SNAP_BUILD, EMPTY_BYTES);
        }
    }

    private static void sendS2c(ServerPlayer player, byte[] frame) {
        if (player == null || player.connection == null || frame == null) {
            return;
        }
        player.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_XRAY), frame)
        ));
    }

    private static void sendC2s(Connection conn, byte[] frame) {
        if (conn == null || frame == null) {
            return;
        }
        conn.send(new ServerboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_XRAY), frame)
        ));
    }
}
