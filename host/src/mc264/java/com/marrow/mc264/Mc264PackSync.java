package com.marrow.mc264;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.marrow.hostcore.Blake3;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.VersionPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

/**
 * Server-safe {@code marrow:pack_sync} ({@code MPS1}) manifest builder, {@code .clot} metadata
 * inspector, {@code marrow sync} NDJSON parser, {@code swap_begin} plan serializer, and
 * server-side {@link MarrowPackSyncTask} coordinator.
 *
 * <p>Never emits URLs or registry base URLs in {@code OFFER.manifest_json}. All server-side
 * configuration-phase packet handlers validate and decode on the Netty IO thread and hop state
 * mutations onto {@code server.execute(...)}.
 *
 * <p>Server-safe: zero {@code net.minecraft.client.*} references.
 */
public final class Mc264PackSync {
    /** Optional JVM property pointing at a pre-authored server {@code OFFER} manifest JSON file. */
    public static final String PROP_SERVER_MANIFEST = "marrow.server.manifest";
    /** Optional local-only JVM property overriding the registry dir/URL for {@code marrow sync}. */
    public static final String PROP_REGISTRY = "marrow.registry";
    /** Optional headless-only JVM property ({@code accept|accept-sensitive|decline}) for E2E tests. */
    public static final String PROP_AUTO_CONSENT = "marrow.packsync.auto";
    /** Startup-only opt-in JVM property enabling remote {@code .marrow} source-mod sync (off by default). */
    public static final String PROP_ALLOW_SOURCE_MODS = HostCoreRuntime.PROP_ALLOW_SOURCE_MODS;
    /** Optional server directory holding {@code .marrow} (and optional {@code assets.zip}) archives for Path B. */
    public static final String SOURCE_MODS_DIR_NAME = "marrow-sources";
    private static final int MAX_SOURCE_DIR_SCAN_FILES = 512;

    public static final String LOCK_FILE_NAME = "marrow.lock.json";

    /** Headless {@code -Dmarrow.packsync.auto} resolution (never auto-accepts remote source mods). */
    public enum AutoConsentAction {
        PROMPT,
        ACCEPT,
        ACCEPT_SENSITIVE,
        DECLINE,
        REFUSE_SOURCE
    }

    /**
     * Computes the {@code MPS1} {@code HELLO.client_flags} bitmask. Advertises
     * {@link PackSyncCodec#HELLO_FLAG_ALLOW_SOURCE_MODS} strictly when
     * {@code -Dmarrow.allow-source-mods=true} was set AND a local {@code blood} binary exists.
     */
    public static int computeClientHelloFlags(boolean allowSourceMods, Path bloodExe) {
        int flags = PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY;
        if (allowSourceMods && bloodExe != null) {
            flags |= PackSyncCodec.HELLO_FLAG_ALLOW_SOURCE_MODS;
        }
        return flags;
    }

    /**
     * Fail-closed client gate for offers containing {@link PackSyncCodec#ENTRY_KIND_SOURCE}.
     * Returns {@code null} when permitted, or a user-facing rejection reason otherwise.
     */
    public static String checkSourceOfferGate(
        PackSyncCodec.OfferManifest manifest,
        boolean allowSourceMods,
        Path bloodExe
    ) {
        if (manifest == null || !manifest.hasSourceEntries()) {
            return null;
        }
        if (!allowSourceMods) {
            return "Server offered remote source mods, which are disabled by default. "
                + "Only for servers you trust, restart with -Dmarrow.allow-source-mods=true.";
        }
        if (bloodExe == null) {
            return "Server offered remote source mods, but no local Blood toolchain was found. "
                + "Install Blood or set MARROW_BLOOD to an absolute blood binary path.";
        }
        return null;
    }

    /**
     * Resolves {@code -Dmarrow.packsync.auto} in headless mode. Any offer containing remote
     * {@code source} mods is <b>never</b> auto-accepted under {@code accept},
     * {@code accept-sensitive}, or any other auto-accept value; it returns
     * {@link AutoConsentAction#REFUSE_SOURCE} so callers fail closed and require explicit
     * interactive consent on {@code MarrowPackConsentScreen}.
     */
    public static AutoConsentAction resolveHeadlessAutoConsent(
        boolean headless,
        String rawProp,
        boolean hasSensitiveCaps,
        boolean hasSourceMods
    ) {
        if (!headless || rawProp == null) {
            return AutoConsentAction.PROMPT;
        }
        String auto = rawProp.trim().toLowerCase(Locale.ROOT);
        if (auto.isEmpty()) {
            return AutoConsentAction.PROMPT;
        }
        if ("decline".equals(auto)) {
            return AutoConsentAction.DECLINE;
        }
        if (hasSourceMods) {
            if (auto.startsWith("accept") || "true".equals(auto) || "yes".equals(auto) || "1".equals(auto) || "all".equals(auto)) {
                return AutoConsentAction.REFUSE_SOURCE;
            }
            return AutoConsentAction.PROMPT;
        }
        if ("accept".equals(auto) && !hasSensitiveCaps) {
            return AutoConsentAction.ACCEPT;
        }
        if ("accept-sensitive".equals(auto)) {
            return hasSensitiveCaps ? AutoConsentAction.ACCEPT_SENSITIVE : AutoConsentAction.ACCEPT;
        }
        return AutoConsentAction.PROMPT;
    }
    public static final int MAX_LOCK_FILE_BYTES = 4 * 1024 * 1024;
    public static final int MAX_CONCURRENT_TASKS = 512;
    public static final int MAX_CLOT_SLOTS = HostCoreRuntime.MAX_CLOT_SLOTS;
    public static final int MAX_MOD_SLOTS = HostCoreRuntime.MAX_CLOT_SLOTS;
    public static final int MAX_MCNT_INSPECT_BYTES = 64 * 1024 * 1024;

    // `SECT_MOD_TABLE` side tags (packages/core/pack/lib.blood).
    public static final int SIDE_CLIENT = 0;
    public static final int SIDE_SERVER = 1;
    public static final int SIDE_BOTH = 2;

    // `.clot` v1 binary constants (packages/core/pack/lib.blood).
    private static final byte[] CLOT_MAGIC = "CLOTIMG1".getBytes(StandardCharsets.US_ASCII);
    private static final int CLOT_FORMAT_VERSION = 1;
    private static final int CLOT_HEADER_BYTES = 64;
    private static final int CLOT_HEADER_AND_DIR_BYTES = 320;
    private static final int CLOT_MIN_SECTIONS = 10;
    private static final int CLOT_MAX_SECTIONS = 16;
    private static final int CLOT_MAX_BIN_ENTRIES = 4096;
    private static final int SECT_MOD_TABLE = 0;
    private static final int SECT_BIN_TABLES = 5;
    private static final int SECT_CLASS_PATCHES = 6;
    private static final int SECT_SHADER_CACHE = 8;
    private static final int SECT_DATA_ARENA = 9;
    private static final int SECT_CONTENT_DEFS = 10;
    private static final int MOD_ENTRY_BYTES = 32;
    private static final int MAX_SERVER_NAME_BYTES = 512;

    private static final String CLOT_LAYER_PREFIX = "clot-";
    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final SecureRandom NONCE_RNG = new SecureRandom();

    /** One decoded record from a {@code .clot}'s {@code SECT_MOD_TABLE}. */
    public record ClotModEntry(
        String id,
        String version,
        int side,
        int flags,
        long capsMask,
        long hooksMask
    ) {}

    /** Lightweight metadata summary of a {@code .clot} file (never loads {@code .bmod} or assets). */
    public record ClotSummary(
        Path path,
        long fileSize,
        VersionPolicy.ClotMeta meta,
        boolean hasAnyBmod,
        boolean hasClassPatches,
        boolean hasShaderCache,
        boolean hasContentDefs,
        boolean hasNonEmptyMcnt,
        List<ClotModEntry> mods,
        long unionCapsMask,
        long unionHooksMask
    ) {
        public ClotSummary {
            mods = mods != null ? List.copyOf(mods) : List.of();
        }

        /** Returns {@code true} when every declared mod has {@code side == SIDE_CLIENT}. */
        public boolean isAllClientSide() {
            if (mods.isEmpty()) {
                return false;
            }
            for (ClotModEntry m : mods) {
                if (m.side() != SIDE_CLIENT) {
                    return false;
                }
            }
            return true;
        }

        /** Returns {@code true} when every declared mod has {@code side == SIDE_SERVER}. */
        public boolean isAllServerSide() {
            if (mods.isEmpty()) {
                return false;
            }
            for (ClotModEntry m : mods) {
                if (m.side() != SIDE_SERVER) {
                    return false;
                }
            }
            return true;
        }

        /** Returns {@code true} when this {@code .clot} satisfies Path A.5 {@code data_only} invariants. */
        public boolean isEligibleDataOnly() {
            return !hasAnyBmod
                && !hasClassPatches
                && !hasShaderCache
                && unionCapsMask == 0L
                && unionHooksMask == 0L
                && fileSize > 0L
                && fileSize <= Mc264DataClotTransfer.MAX_ENTRY_BYTES;
        }
    }

    /** Immutable server-side {@code OFFER} snapshot and its servable Path A.5 / Path B files. */
    public record ServerOfferSpec(
        int mcCode,
        int bmodAbi,
        long requiredPackHash,
        long canonicalContentHash,
        long registryIdDigest,
        long sdkSchemaHash,
        String manifestJson,
        PackSyncCodec.OfferManifest manifest,
        Map<Integer, Mc264DataClotTransfer.ServerDataEntry> dataEntries,
        Set<String> serverModIds,
        boolean requiresMarrow,
        Map<Integer, Mc264DataClotTransfer.ServerDataEntry> sourceEntries
    ) {
        public ServerOfferSpec {
            Objects.requireNonNull(manifestJson, "manifestJson");
            Objects.requireNonNull(manifest, "manifest");
            dataEntries = dataEntries != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(dataEntries))
                : Map.of();
            serverModIds = serverModIds != null
                ? Collections.unmodifiableSet(new LinkedHashSet<>(serverModIds))
                : Set.of();
            sourceEntries = sourceEntries != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(sourceEntries))
                : Map.of();
        }

        public ServerOfferSpec(
            int mcCode,
            int bmodAbi,
            long requiredPackHash,
            long canonicalContentHash,
            long registryIdDigest,
            long sdkSchemaHash,
            String manifestJson,
            PackSyncCodec.OfferManifest manifest,
            Map<Integer, Mc264DataClotTransfer.ServerDataEntry> dataEntries,
            Set<String> serverModIds,
            boolean requiresMarrow
        ) {
            this(
                mcCode, bmodAbi, requiredPackHash, canonicalContentHash, registryIdDigest,
                sdkSchemaHash, manifestJson, manifest, dataEntries, serverModIds, requiresMarrow, Map.of()
            );
        }

        /** Returns {@code true} when this offer includes any Path B {@code source} entry. */
        public boolean hasSourceEntries() {
            return !sourceEntries.isEmpty() || manifest.hasSourceEntries();
        }
    }

    /** One locked mod parsed from {@code marrow.lock.json} (URLs are intentionally ignored). */
    public record LockedMod(
        String id,
        String version,
        boolean needsPcAccess,
        Map<String, String> targetBlake3
    ) {
        public LockedMod {
            targetBlake3 = targetBlake3 != null
                ? Collections.unmodifiableMap(new TreeMap<>(targetBlake3))
                : Map.of();
        }
    }

    /** One mod report from {@code marrow sync --server-manifest ... --json}. */
    public record SyncModReport(
        String id,
        String version,
        String name,
        String kind,
        boolean cached,
        long size,
        long downloadBytes,
        String blake3,
        String clotPath,
        List<String> caps,
        long capsMask,
        List<String> sensitiveCaps,
        long allowedSvcMask,
        long sensitiveSvcMask,
        String requiredPackHash,
        boolean localMatch
    ) {
        public SyncModReport {
            caps = caps != null ? List.copyOf(caps) : List.of();
            sensitiveCaps = sensitiveCaps != null ? List.copyOf(sensitiveCaps) : List.of();
        }

        public TrustedServersStore.PlannedModCaps toPlannedCaps() {
            return new TrustedServersStore.PlannedModCaps(id, kind, capsMask, caps, sensitiveCaps, version, blake3);
        }

        /**
         * Computes the effective {@code allowed_svc_mask} for {@code swap_begin}, ORing
         * {@code sensitiveSvcMask} strictly when {@code sensitiveConsented} is {@code true}.
         */
        public long effectiveAllowedSvcMask(boolean sensitiveConsented) {
            if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(kind)) {
                return 0L;
            }
            long base = allowedSvcMask & ~TrustedServersStore.SVC_BIT_ADMIN
                & ~TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK;
            if (sensitiveConsented) {
                base |= (sensitiveSvcMask & TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK);
            }
            return base;
        }
    }

    /** Parsed final NDJSON {@code result} line from {@code marrow sync --server-manifest ... --json}. */
    public record SyncResult(
        boolean ok,
        String mode,
        String serverName,
        String packId,
        String packVersion,
        long totalDownloadBytes,
        long totalSizeBytes,
        long totalDataBytes,
        List<SyncModReport> mods,
        List<String> errors,
        boolean policyRejected
    ) {
        public SyncResult {
            mods = mods != null ? List.copyOf(mods) : List.of();
            errors = errors != null ? List.copyOf(errors) : List.of();
        }

        public String errorSummary() {
            return errors.isEmpty() ? "Unknown pack sync error." : String.join("; ", errors);
        }

        public boolean hasSensitiveCaps() {
            for (SyncModReport m : mods) {
                if (!m.sensitiveCaps().isEmpty()
                    || (m.capsMask() & TrustedServersStore.CAP_SENSITIVE_MASK) != 0L
                    || m.sensitiveSvcMask() != 0L) {
                    return true;
                }
            }
            return false;
        }

        /** Returns {@code true} when any mod in this result is a Path B {@code source} entry. */
        public boolean hasSourceMods() {
            for (SyncModReport m : mods) {
                if (PackSyncCodec.ENTRY_KIND_SOURCE.equals(m.kind())) {
                    return true;
                }
            }
            return false;
        }

        public List<String> allSensitiveCaps() {
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (SyncModReport m : mods) {
                out.addAll(m.sensitiveCaps());
            }
            return List.copyOf(out);
        }

        public List<TrustedServersStore.PlannedModCaps> toPlannedCaps() {
            List<TrustedServersStore.PlannedModCaps> out = new ArrayList<>(mods.size());
            for (SyncModReport m : mods) {
                out.add(m.toPlannedCaps());
            }
            return out;
        }

        /** Maps a failed {@code SyncResult} to its {@code MPS1} {@code DECLINE} reason code. */
        public int declineReasonCode() {
            if (policyRejected) {
                return PackSyncCodec.DECLINE_POLICY_REJECT;
            }
            if (looksLikeVerifyError(errorSummary())) {
                return PackSyncCodec.DECLINE_VERIFY_FAIL;
            }
            return PackSyncCodec.DECLINE_FETCH_FAIL;
        }

        static SyncResult fail(String mode, String error, boolean policyRejected) {
            return new SyncResult(false, mode, "", "", "", 0L, 0L, 0L, List.of(), List.of(error), policyRejected);
        }
    }

    /** Parsed NDJSON {@code progress} event from {@code marrow sync --apply --json}. */
    public record SyncProgressEvent(String id, String phase, long doneBytes, long totalBytes) {}

    /** One slot entry in a {@code marrow.ctl.pack.swap_begin} JSON payload. */
    public record SwapSlotSpec(
        int slot,
        Path path,
        Long allowedSvcMask,
        boolean isServer,
        boolean dataOnly,
        boolean isSource
    ) {
        public SwapSlotSpec(int slot, Path path, Long allowedSvcMask, boolean isServer, boolean dataOnly) {
            this(slot, path, allowedSvcMask, isServer, dataOnly, false);
        }
    }

    /** Snapshot of {@code QUERY_PACK_SWAP_STATUS_JSON} fields used by the client swap driver. */
    public record SwapStatus(boolean staging, int activeSlots, String lastError) {}

    /**
     * Resolved remote swap slot plan (server slots, retained client-only slots,
     * {@code server_mod_ids}, and the subset {@code local_mod_ids} whose {@code .clot} matches a
     * locally installed baseline {@code .clot} byte-for-byte).
     */
    public record RemoteSwapPlan(
        List<SwapSlotSpec> slots,
        List<Path> slotPaths,
        List<ClotSummary> serverSummaries,
        List<String> serverModIds,
        List<String> localModIds,
        int retainedClientOnlyCount
    ) {}

    /** Maximum {@code .clot} byte size hashed when matching a remote slot against local baseline (128 MiB). */
    private static final long MAX_LOCAL_MATCH_HASH_BYTES = 134_217_728L;

    private final HostCoreRuntime runtime;
    private final MarrowServerConfigSync configSync;
    private final Mc264DataClotTransfer.GlobalBudget globalDataBudget = new Mc264DataClotTransfer.GlobalBudget();
    private final ConcurrentHashMap<ServerConfigurationPacketListenerImpl, MarrowPackSyncTask> activeTasks =
        new ConcurrentHashMap<>();
    private final Map<ServerCommonPacketListenerImpl, Connection> serverListenerConnections =
        Collections.synchronizedMap(new WeakHashMap<>());
    // Keyed by Connection identity (Object for 18-JAR compile-only unit tests without slf4j).
    private final Map<Object, Long> readyPackHashes =
        Collections.synchronizedMap(new WeakHashMap<>());
    private final Object offerLock = new Object();
    private long cachedOfferEpoch = Long.MIN_VALUE;
    private String cachedOfferOverride = null;
    private ServerOfferSpec cachedOffer;

    public Mc264PackSync(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.configSync = new MarrowServerConfigSync(runtime.diagnostics());
    }

    public MarrowServerConfigSync configSync() {
        return configSync;
    }

    public int activeTaskCount() {
        return activeTasks.size();
    }

    // -------------------------------------------------------------------------
    // Server-side CONFIGURATION-phase lifecycle hooks
    // -------------------------------------------------------------------------

    /** Records the underlying {@link Connection} for a server packet listener (zero reflection). */
    public void onServerListenerInit(ServerCommonPacketListenerImpl listener, Connection connection) {
        if (listener != null && connection != null) {
            serverListenerConnections.put(listener, connection);
        }
    }

    /** Returns {@code true} when {@code listener} is backed by an in-memory local connection. */
    public boolean isMemoryListener(ServerCommonPacketListenerImpl listener) {
        if (listener == null) {
            return false;
        }
        Connection conn = serverListenerConnections.get(listener);
        return conn != null && conn.isMemoryConnection();
    }

    /** Records the {@code requiredPackHash} reported by a client's accepted {@code MPS1 READY}. */
    void recordReadyPackHash(Object connectionKey, long requiredPackHash) {
        if (connectionKey != null) {
            readyPackHashes.put(connectionKey, Long.valueOf(requiredPackHash));
        }
    }

    /** Clears any recorded {@code MPS1 READY} pack hash for {@code connectionKey}. */
    void clearReadyPackHash(Object connectionKey) {
        if (connectionKey != null) {
            readyPackHashes.remove(connectionKey);
        }
    }

    /**
     * Verifies a {@code PLAY}-phase {@code MHS1} handshake. For a {@link Connection} that already
     * passed {@link MarrowPackSyncTask} {@code READY} (matching {@code canonical_content_hash} and
     * {@code registry_id_digest}), verifies {@code mcCode} and {@code netAbi} and matches the
     * {@code READY}-reported {@code requiredPackHash} so a split-{@code .clot} client is not kicked
     * when joining a fused-{@code .clot} server. Consumes the recorded entry on verification.
     */
    public VersionPolicy.Verdict verifyPlayHandshake(
        ServerCommonPacketListenerImpl listener,
        VersionPolicy.Handshake hs
    ) {
        Connection conn = listener != null ? serverListenerConnections.get(listener) : null;
        return verifyPlayHandshakeForConnection(conn, runtime.mcVersion(), runtime.requiredPackHash(), hs);
    }

    VersionPolicy.Verdict verifyPlayHandshakeForConnection(
        Object connectionKey,
        int serverMcCode,
        long serverRequiredPackHash,
        VersionPolicy.Handshake hs
    ) {
        Long readyHash = connectionKey != null ? readyPackHashes.remove(connectionKey) : null;
        if (readyHash == null) {
            return VersionPolicy.verifyHandshake(serverMcCode, serverRequiredPackHash, hs);
        }
        VersionPolicy.Verdict base = VersionPolicy.verifyHandshake(serverMcCode, 0L, hs);
        if (!base.ok()) {
            return base;
        }
        long expected = readyHash.longValue();
        if (hs.requiredPackHash() != expected) {
            return new VersionPolicy.Verdict(
                "NET_HANDSHAKE_PACK",
                "Incompatible modpack: client reported " + VersionPolicy.hex64(expected)
                    + " during pack sync, but sent " + VersionPolicy.hex64(hs.requiredPackHash())
                    + " on join."
            );
        }
        return VersionPolicy.Verdict.OK;
    }

    /** Cleans up tracked connection state when a player leaves {@code PLAY}. */
    public void onPlayerLeave(ServerPlayer player) {
        if (player == null || player.connection == null) {
            return;
        }
        Connection conn = serverListenerConnections.remove(player.connection);
        if (conn != null) {
            readyPackHashes.remove(conn);
        }
    }

    /**
     * Called at {@code HEAD} of {@code ServerConfigurationPacketListenerImpl.startConfiguration()}.
     * Skips in-memory (singleplayer / LAN local-owner) connections and prepends
     * {@link MarrowPackSyncTask} strictly before {@code SynchronizeRegistriesTask}.
     */
    public void onServerStartConfiguration(
        ServerConfigurationPacketListenerImpl listener,
        MinecraftServer server,
        Connection connection,
        Queue<ConfigurationTask> tasks
    ) {
        if (listener == null || server == null || tasks == null) {
            return;
        }
        if (connection != null) {
            serverListenerConnections.put(listener, connection);
            readyPackHashes.remove(connection);
            if (connection.isMemoryConnection()) {
                return;
            }
        }
        if (runtime.isDedicatedServer()) {
            runtime.ensureServerInitialized();
        }
        MarrowPackSyncTask prev = activeTasks.remove(listener);
        if (prev != null) {
            prev.onDisconnect();
        }
        if (activeTasks.size() >= MAX_CONCURRENT_TASKS) {
            runtime.diagnostics().warn("PACK_SYNC_BUSY", "Rejected configuring connection: activeTasks cap reached");
            listener.disconnect(Component.literal("Server is busy syncing other players. Please try again shortly."));
            return;
        }
        final ServerOfferSpec offer;
        try {
            offer = getOrBuildServerOffer(server);
        } catch (RuntimeException e) {
            runtime.diagnostics().error("PACK_SYNC_OFFER_BUILD_FAIL",
                "Failed building server pack-sync manifest: " + e.getMessage());
            listener.disconnect(Component.literal("Server modpack manifest is misconfigured. Contact the server admin."));
            return;
        }
        int nonce = nextNonZeroNonce();
        Path serverDir = server.getServerDirectory() != null ? server.getServerDirectory() : runtime.gameDir();
        MarrowPackSyncTask[] holder = new MarrowPackSyncTask[1];
        MarrowPackSyncTask task = new MarrowPackSyncTask(
            server,
            nonce,
            offer,
            () -> configSync.buildSnapshotFrame(
                serverDir, offer.serverModIds(), collectClientConfigKeys(runtime.mountedClotPaths()), true),
            readyHash -> recordReadyPackHash(connection, readyHash),
            reason -> listener.disconnect(Component.literal(reason)),
            () -> {
                MarrowPackSyncTask self = holder[0];
                if (self != null) {
                    activeTasks.remove(listener, self);
                }
            },
            runtime.diagnostics(),
            globalDataBudget
        );
        holder[0] = task;
        activeTasks.put(listener, task);
        prependTask(tasks, task);
    }

    /**
     * Handles an inbound C2S {@code marrow:pack_sync} frame on the Netty IO thread.
     * Decodes and bounds-checks immediately, then hops onto {@code server.execute(...)}.
     */
    public void onServerPackSyncPayload(ServerCommonPacketListenerImpl listener, byte[] data) {
        if (!(listener instanceof ServerConfigurationPacketListenerImpl cfgListener) || data == null) {
            return;
        }
        if (data.length > PackSyncCodec.MAX_C2S_FRAME_BYTES) {
            return;
        }
        MarrowPackSyncTask task = activeTasks.get(cfgListener);
        if (task == null || task.isTerminal()) {
            return;
        }
        final PackSyncCodec.Mps1Message msg;
        try {
            msg = PackSyncCodec.decodeMps1(data, true);
        } catch (IllegalArgumentException e) {
            runtime.diagnostics().warn("PACK_SYNC_C2S_INVALID",
                "Dropped malformed MPS1 C2S frame (" + data.length + " B): " + e.getMessage());
            return;
        }
        if (msg.nonce() != task.nonce()) {
            return;
        }
        boolean isDataReq = msg instanceof PackSyncCodec.DataReq;
        if (!task.tryReserveNettySlot(isDataReq)) {
            runtime.diagnostics().warn("PACK_SYNC_C2S_BACKPRESSURE",
                "Dropped excess queued MPS1 C2S frame type=" + msg.msgType());
            return;
        }
        MinecraftServer srv = task.server();
        if (srv == null) {
            task.releaseNettySlot(isDataReq);
            return;
        }
        try {
            srv.execute(() -> {
                try {
                    if (activeTasks.get(cfgListener) == task) {
                        task.handleMessage(msg);
                    }
                } finally {
                    task.releaseNettySlot(isDataReq);
                }
            });
        } catch (RuntimeException e) {
            task.releaseNettySlot(isDataReq);
            runtime.diagnostics().warn("PACK_SYNC_DISPATCH_FAIL", "Failed scheduling MPS1 C2S frame: " + e.getMessage());
        }
    }

    /**
     * Routes a {@code CONFIGURATION}-phase {@code MHS1} reply to the active {@link MarrowPackSyncTask}.
     * Returns {@code true} if handled (so the caller does not prematurely disconnect a syncing client).
     */
    public boolean onServerConfigHandshake(
        ServerCommonPacketListenerImpl listener,
        VersionPolicy.Handshake hs
    ) {
        if (!(listener instanceof ServerConfigurationPacketListenerImpl cfgListener)) {
            return false;
        }
        MarrowPackSyncTask task = activeTasks.get(cfgListener);
        if (task == null) {
            return false;
        }
        if (!task.tryReserveNettySlot(false)) {
            return true;
        }
        MinecraftServer srv = task.server();
        if (srv == null) {
            task.releaseNettySlot(false);
            return true;
        }
        try {
            srv.execute(() -> {
                try {
                    if (activeTasks.get(cfgListener) == task) {
                        task.handleLegacyHandshake(hs);
                    }
                } finally {
                    task.releaseNettySlot(false);
                }
            });
        } catch (RuntimeException e) {
            task.releaseNettySlot(false);
        }
        return true;
    }

    /** Handles {@code ServerCommonPacketListenerImpl.handlePong} on the Netty IO thread. */
    public void onServerPong(ServerCommonPacketListenerImpl listener, ServerboundPongPacket packet) {
        if (!(listener instanceof ServerConfigurationPacketListenerImpl cfgListener) || packet == null) {
            return;
        }
        MarrowPackSyncTask task = activeTasks.get(cfgListener);
        if (task == null || task.isTerminal()) {
            return;
        }
        int id = packet.getId();
        if (id != task.nonce()) {
            return;
        }
        if (!task.tryReserveNettySlot(false)) {
            return;
        }
        MinecraftServer srv = task.server();
        if (srv == null) {
            task.releaseNettySlot(false);
            return;
        }
        try {
            srv.execute(() -> {
                try {
                    if (activeTasks.get(cfgListener) == task) {
                        task.handlePong(id);
                    }
                } finally {
                    task.releaseNettySlot(false);
                }
            });
        } catch (RuntimeException e) {
            task.releaseNettySlot(false);
        }
    }

    /** Cleans up per-connection state when a configuring client disconnects. */
    public void onServerConfigDisconnect(ServerConfigurationPacketListenerImpl listener) {
        if (listener == null) {
            return;
        }
        Connection conn = serverListenerConnections.remove(listener);
        if (conn != null) {
            readyPackHashes.remove(conn);
        }
        MarrowPackSyncTask task = activeTasks.remove(listener);
        if (task != null) {
            task.onDisconnect();
        }
    }

    /** Cancels and clears all pending tasks, cached offer, and config-sync state on server stop. */
    public void onServerStop() {
        for (MarrowPackSyncTask task : activeTasks.values()) {
            task.onDisconnect();
        }
        activeTasks.clear();
        serverListenerConnections.clear();
        readyPackHashes.clear();
        synchronized (offerLock) {
            cachedOffer = null;
            cachedOfferEpoch = Long.MIN_VALUE;
            cachedOfferOverride = null;
        }
        configSync.reset();
    }

    /** Reloads server config files and broadcasts {@code MCS1} {@code DELTA} frames to remote players. */
    public MarrowServerConfigSync.ReloadResult reloadAndBroadcastConfig(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        Set<String> serverModIds = currentServerModIds(server);
        Set<String> clientKeys = collectClientConfigKeys(runtime.mountedClotPaths());
        return configSync.reloadAndBroadcast(
            server, runtime, serverModIds, clientKeys, p -> isMemoryListener(p.connection));
    }

    private Set<String> currentServerModIds(MinecraftServer server) {
        try {
            return getOrBuildServerOffer(server).serverModIds();
        } catch (RuntimeException e) {
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            for (Path p : runtime.mountedClotPaths()) {
                try {
                    ClotSummary s = inspectClot(p);
                    if (!isPureSideOnlyNoContent(s) && !s.isEligibleDataOnly()) {
                        for (ClotModEntry m : s.mods()) {
                            if (m.side() == SIDE_BOTH
                                && MarrowServerConfigSync.isValidModCfgId(m.id())
                                && !MarrowServerConfigSync.isDeniedOverlayModId(m.id())) {
                                ids.add(m.id());
                            }
                        }
                    }
                } catch (IOException | IllegalArgumentException ignored) {
                    // Skip unreadable .clot while reloading configs.
                }
            }
            return ids;
        }
    }

    private ServerOfferSpec getOrBuildServerOffer(MinecraftServer server) {
        long epoch = runtime.packEpoch();
        String overrideProp = System.getProperty(PROP_SERVER_MANIFEST);
        String normOverride = (overrideProp == null || overrideProp.trim().isEmpty()) ? null : overrideProp.trim();
        synchronized (offerLock) {
            if (cachedOffer != null && cachedOfferEpoch == epoch && Objects.equals(cachedOfferOverride, normOverride)) {
                return cachedOffer;
            }
            Path serverDir = server.getServerDirectory() != null ? server.getServerDirectory() : runtime.gameDir();
            List<Path> mounted = runtime.mountedClotPaths();
            byte[] mergedMcnt = runtime.queryBytes(HostAbi.QUERY_CLOT_SECTION, HostCoreRuntime.SECT_CONTENT_DEFS);
            long regDigest = Mc264RegistrySwap.vanillaSnapshot() != null
                ? Mc264RegistrySwap.computeRegistryIdDigest()
                : 0L;
            ServerOfferSpec built = buildServerOffer(
                runtime.mcVersion(),
                serverDir,
                server.getMotd(),
                mounted,
                mergedMcnt,
                runtime.requiredPackHash(),
                regDigest,
                normOverride,
                runtime.diagnostics()
            );
            this.cachedOffer = built;
            this.cachedOfferEpoch = epoch;
            this.cachedOfferOverride = normOverride;
            return built;
        }
    }

    static void prependTask(Queue<ConfigurationTask> tasks, ConfigurationTask first) {
        if (tasks.isEmpty()) {
            tasks.add(first);
            return;
        }
        List<ConfigurationTask> existing = new ArrayList<>(tasks.size());
        ConfigurationTask cur;
        while ((cur = tasks.poll()) != null) {
            existing.add(cur);
        }
        tasks.add(first);
        tasks.addAll(existing);
    }

    private static int nextNonZeroNonce() {
        int n;
        do {
            n = NONCE_RNG.nextInt();
        } while (n == 0);
        return n;
    }

    // -------------------------------------------------------------------------
    // Server manifest builder (pure, testable without MinecraftServer)
    // -------------------------------------------------------------------------

    /**
     * Builds a validated {@link ServerOfferSpec} from {@code <serverDir>/marrow.lock.json} +
     * mounted {@code .clot}s, or from an explicit {@code -Dmarrow.server.manifest=<path>} override.
     * Never emits URLs or registry base URLs.
     */
    public static ServerOfferSpec buildServerOffer(
        int mcCode,
        Path serverDir,
        String rawServerName,
        List<Path> mountedClots,
        byte[] mergedMcnt,
        long requiredPackHash,
        long registryIdDigest,
        String overrideManifestPath,
        HostDiagRing diag
    ) {
        List<Path> clots = mountedClots != null ? mountedClots : List.of();
        List<ClotSummary> summaries = new ArrayList<>(clots.size());
        for (Path p : clots) {
            if (p == null) {
                continue;
            }
            try {
                summaries.add(inspectClot(p));
            } catch (IOException | IllegalArgumentException e) {
                throw new IllegalStateException("Failed inspecting mounted .clot " + p + ": " + e.getMessage(), e);
            }
        }
        long canonicalHash = Mc264RegistrySwap.computeCanonicalContentHash(collectBothMods(summaries), mergedMcnt);
        LinkedHashMap<Integer, Mc264DataClotTransfer.ServerDataEntry> dataEntries = new LinkedHashMap<>();
        LinkedHashMap<Integer, Mc264DataClotTransfer.ServerDataEntry> sourceEntries = new LinkedHashMap<>();
        boolean isOverride = overrideManifestPath != null && !overrideManifestPath.trim().isEmpty();
        final PackSyncCodec.OfferManifest manifest;
        if (isOverride) {
            manifest = loadOverrideManifest(
                Path.of(overrideManifestPath.trim()), serverDir, summaries, dataEntries, sourceEntries
            );
        } else {
            Map<String, LockedMod> locked = readLockfile(serverDir, diag);
            manifest = buildAutoManifest(rawServerName, serverDir, summaries, locked, dataEntries, sourceEntries, diag);
        }
        String manifestJson = PackSyncCodec.encodeManifestJson(manifest);
        // Re-parse to guarantee strict wire-codec conformance (zero URL/registry keys, bounds).
        PackSyncCodec.OfferManifest validated = PackSyncCodec.parseManifestJson(manifestJson);
        LinkedHashSet<String> serverModIds = collectAdvertisedServerModIds(summaries, validated, isOverride);
        boolean requiresMarrow = requiredPackHash != 0L
            || registryIdDigest != 0L
            || !validated.entries().isEmpty();
        return new ServerOfferSpec(
            mcCode,
            VersionPolicy.BMOD_ABI_VERSION,
            requiredPackHash,
            canonicalHash,
            registryIdDigest,
            VersionPolicy.SDK_SCHEMA_HASH,
            manifestJson,
            validated,
            dataEntries,
            serverModIds,
            requiresMarrow,
            sourceEntries
        );
    }

    private static PackSyncCodec.OfferManifest loadOverrideManifest(
        Path path,
        Path serverDir,
        List<ClotSummary> mountedSummaries,
        Map<Integer, Mc264DataClotTransfer.ServerDataEntry> dataEntriesOut,
        Map<Integer, Mc264DataClotTransfer.ServerDataEntry> sourceEntriesOut
    ) {
        Path absManifest = path.toAbsolutePath().normalize();
        String raw = MarrowServerConfigSync.readRegularUtf8Bounded(
            absManifest,
            PackSyncCodec.MPS1_MAX_MANIFEST_JSON_BYTES
        );
        if (raw == null) {
            throw new IllegalArgumentException("Cannot read override server manifest: " + path);
        }
        PackSyncCodec.OfferManifest parsed = PackSyncCodec.parseManifestJson(raw);
        // Lazily hash mounted eligible data_only .clots only when the override lists data_only entries.
        Map<String, ClotSummary> byBlake3 = null;
        List<Path> sourceSearchDirs = null;
        List<PackSyncCodec.ManifestEntry> entries = parsed.entries();
        for (int i = 0; i < entries.size(); i++) {
            PackSyncCodec.ManifestEntry e = entries.get(i);
            if (PackSyncCodec.ENTRY_KIND_SOURCE.equals(e.kind())) {
                if (sourceSearchDirs == null) {
                    sourceSearchDirs = collectSourceSearchDirs(absManifest.getParent(), serverDir);
                }
                String wantSrc = e.blake3().toLowerCase(Locale.ROOT);
                Path srcMatch = findRegularArchiveByDigest(sourceSearchDirs, ".marrow", e.size(), wantSrc);
                if (srcMatch == null) {
                    throw new IllegalArgumentException(
                        "Override manifest source entry '" + e.id()
                            + "' (" + wantSrc + ", " + e.size() + " B) does not match any local .marrow archive"
                    );
                }
                sourceEntriesOut.put(
                    Integer.valueOf(i),
                    new Mc264DataClotTransfer.ServerDataEntry(i, e.id(), srcMatch, wantSrc, e.size())
                );
                if (e.hasAssets()) {
                    String wantAssets = e.assetsBlake3().toLowerCase(Locale.ROOT);
                    Path assetsMatch = findRegularArchiveByDigest(sourceSearchDirs, ".zip", e.assetsSize(), wantAssets);
                    if (assetsMatch == null) {
                        throw new IllegalArgumentException(
                            "Override manifest source assets for '" + e.id()
                                + "' (" + wantAssets + ", " + e.assetsSize() + " B) does not match any local .zip archive"
                        );
                    }
                    int aIdx = PackSyncCodec.sourceAssetsEntryIdx(i);
                    sourceEntriesOut.put(
                        Integer.valueOf(aIdx),
                        new Mc264DataClotTransfer.ServerDataEntry(aIdx, e.id(), assetsMatch, wantAssets, e.assetsSize())
                    );
                }
                continue;
            }
            if (!PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(e.kind())) {
                continue;
            }
            if (byBlake3 == null) {
                byBlake3 = new HashMap<>();
                for (ClotSummary s : mountedSummaries) {
                    if (s.isEligibleDataOnly()) {
                        try {
                            String b3 = computeFileBlake3Hex(s.path(), Mc264DataClotTransfer.MAX_ENTRY_BYTES);
                            byBlake3.putIfAbsent(b3, s);
                        } catch (IOException ex) {
                            throw new IllegalStateException("Failed hashing mounted data_only .clot " + s.path(), ex);
                        }
                    }
                }
            }
            String want = e.blake3().toLowerCase(Locale.ROOT);
            ClotSummary match = byBlake3.get(want);
            if (match == null || match.fileSize() != e.size()) {
                throw new IllegalArgumentException(
                    "Override manifest data_only entry '" + e.id()
                        + "' (" + want + ", " + e.size() + " B) does not match any mounted eligible data-only .clot"
                );
            }
            dataEntriesOut.put(
                Integer.valueOf(i),
                new Mc264DataClotTransfer.ServerDataEntry(i, e.id(), match.path(), want, e.size())
            );
        }
        return parsed;
    }

    private static List<Path> collectSourceSearchDirs(Path manifestDir, Path serverDir) {
        LinkedHashSet<Path> dirs = new LinkedHashSet<>();
        if (manifestDir != null) {
            dirs.add(manifestDir.toAbsolutePath().normalize());
        }
        if (serverDir != null) {
            Path sd = serverDir.toAbsolutePath().normalize();
            dirs.add(sd.resolve(SOURCE_MODS_DIR_NAME));
            dirs.add(sd.resolve(".marrow").resolve("sources"));
            dirs.add(sd.resolve("mods"));
        }
        return List.copyOf(dirs);
    }

    private static Path findRegularArchiveByDigest(List<Path> dirs, String extLower, int expectedSize, String wantBlake3) {
        int scanned = 0;
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path cand : ds) {
                    if (++scanned > MAX_SOURCE_DIR_SCAN_FILES) {
                        return null;
                    }
                    Path fn = cand.getFileName();
                    if (fn == null || !fn.toString().toLowerCase(Locale.ROOT).endsWith(extLower)) {
                        continue;
                    }
                    if (!Files.isRegularFile(cand, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    if (Files.size(cand) != expectedSize) {
                        continue;
                    }
                    String got = computeFileBlake3Hex(cand, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
                    if (wantBlake3.equals(got)) {
                        return cand.toAbsolutePath().normalize();
                    }
                }
            } catch (IOException ignored) {
                // Skip unreadable candidate directory.
            }
        }
        return null;
    }

    private static Path findAutoSourceArchive(Path sourceDir, String id, String ver) {
        if (sourceDir == null || !Files.isDirectory(sourceDir, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        for (String name : List.of(id + "-" + ver + ".marrow", id + ".marrow")) {
            Path cand = sourceDir.resolve(name).normalize();
            if (cand.startsWith(sourceDir) && Files.isRegularFile(cand, LinkOption.NOFOLLOW_LINKS)) {
                return cand;
            }
        }
        return null;
    }

    private static Path findAutoSourceAssetsArchive(Path sourceDir, String id, String ver) {
        if (sourceDir == null || !Files.isDirectory(sourceDir, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        for (String name : List.of(id + "-" + ver + "-assets.zip", id + "-assets.zip")) {
            Path cand = sourceDir.resolve(name).normalize();
            if (cand.startsWith(sourceDir) && Files.isRegularFile(cand, LinkOption.NOFOLLOW_LINKS)) {
                return cand;
            }
        }
        String prefix = id + "-assets-";
        Path matched = null;
        int scanned = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(sourceDir)) {
            for (Path cand : ds) {
                if (++scanned > MAX_SOURCE_DIR_SCAN_FILES) {
                    return null;
                }
                Path fn = cand.getFileName();
                if (fn == null) {
                    continue;
                }
                String nm = fn.toString();
                if (nm.startsWith(prefix) && nm.endsWith(".zip")
                    && nm.length() == prefix.length() + 8 + 4
                    && Files.isRegularFile(cand, LinkOption.NOFOLLOW_LINKS)) {
                    if (matched != null) {
                        // Ambiguous multiple content-hashed assets archives; require explicit manifest.
                        return null;
                    }
                    matched = cand.normalize();
                }
            }
        } catch (IOException ignored) {
            return null;
        }
        return matched;
    }

    /** Formats a sandbox-eligible capability mask into canonical PascalCase names (or {@code null} if disallowed). */
    static List<String> formatSourceCapsList(long capsMask) {
        long forbidden = TrustedServersStore.CAP_MIC | TrustedServersStore.CAP_FILES;
        if (TrustedServersStore.hasRemoteDeniedOrUnknownBits(capsMask) || (capsMask & forbidden) != 0L) {
            return null;
        }
        List<String> out = new ArrayList<>();
        if ((capsMask & (1L << 0)) != 0L) out.add("Render");
        if ((capsMask & (1L << 1)) != 0L) out.add("WorldRead");
        if ((capsMask & (1L << 2)) != 0L) out.add("WorldWrite");
        if ((capsMask & (1L << 3)) != 0L) out.add("Input");
        if ((capsMask & (1L << 4)) != 0L) out.add("Hud");
        if ((capsMask & (1L << 5)) != 0L) out.add("Assets");
        if ((capsMask & (1L << 6)) != 0L) out.add("Net");
        if ((capsMask & (1L << 7)) != 0L) out.add("Gen");
        if ((capsMask & (1L << 8)) != 0L) out.add("Machine");
        if ((capsMask & (1L << 10)) != 0L) out.add("InputWrite");
        if ((capsMask & (1L << 11)) != 0L) out.add("MenuWrite");
        if ((capsMask & (1L << 12)) != 0L) out.add("Save");
        if ((capsMask & (1L << 13)) != 0L) out.add("Audio");
        if ((capsMask & (1L << 19)) != 0L) out.add("Cache");
        return List.copyOf(out);
    }

    private static PackSyncCodec.OfferManifest buildAutoManifest(
        String rawServerName,
        Path serverDir,
        List<ClotSummary> summaries,
        Map<String, LockedMod> locked,
        Map<Integer, Mc264DataClotTransfer.ServerDataEntry> dataEntriesOut,
        Map<Integer, Mc264DataClotTransfer.ServerDataEntry> sourceEntriesOut,
        HostDiagRing diag
    ) {
        Path sourceDir = serverDir != null ? serverDir.toAbsolutePath().normalize().resolve(SOURCE_MODS_DIR_NAME) : null;
        List<PackSyncCodec.ManifestEntry> entries = new ArrayList<>();
        HashSet<String> seenIds = new HashSet<>();
        long totalDataBytes = 0L;
        for (ClotSummary s : summaries) {
            if (isPureSideOnlyNoContent(s)) {
                continue;
            }
            if (!s.mods().isEmpty() && allModsLockedInRegistry(s, locked)) {
                for (ClotModEntry m : s.mods()) {
                    if (m.side() == SIDE_SERVER || m.side() == SIDE_CLIENT) {
                        continue;
                    }
                    if (!seenIds.add(m.id())) {
                        continue;
                    }
                    if (entries.size() >= PackSyncCodec.MPS1_MAX_ENTRIES) {
                        throw new IllegalStateException("Server manifest exceeds 256 entries");
                    }
                    LockedMod lm = locked.get(m.id());
                    entries.add(PackSyncCodec.ManifestEntry.registry(lm.id(), lm.version(), lm.targetBlake3()));
                }
                continue;
            }
            if (entries.size() >= PackSyncCodec.MPS1_MAX_ENTRIES) {
                throw new IllegalStateException("Server manifest exceeds 256 entries");
            }
            String id = pickEntryId(s, seenIds);
            String ver = pickEntryVersion(s);
            if (s.isEligibleDataOnly()
                && s.fileSize() <= Mc264DataClotTransfer.MAX_TOTAL_BYTES - totalDataBytes) {
                final String b3;
                try {
                    b3 = computeFileBlake3Hex(s.path(), Mc264DataClotTransfer.MAX_ENTRY_BYTES);
                } catch (IOException e) {
                    throw new IllegalStateException("Failed hashing data_only .clot " + s.path(), e);
                }
                int idx = entries.size();
                int sz = (int) s.fileSize();
                entries.add(PackSyncCodec.ManifestEntry.dataOnly(id, ver, b3, sz));
                dataEntriesOut.put(
                    Integer.valueOf(idx),
                    new Mc264DataClotTransfer.ServerDataEntry(idx, id, s.path(), b3, sz)
                );
                totalDataBytes += sz;
                seenIds.add(id);
            } else {
                PackSyncCodec.ManifestEntry srcEntry = null;
                if (!s.isEligibleDataOnly() && !s.hasClassPatches() && !s.hasShaderCache()
                    && s.mods().size() == 1 && !PackSyncCodec.isReservedRemoteModId(id)) {
                    List<String> srcCaps = formatSourceCapsList(s.unionCapsMask());
                    Path srcPath = srcCaps != null ? findAutoSourceArchive(sourceDir, id, ver) : null;
                    if (srcPath != null) {
                        Path assetsPath = findAutoSourceAssetsArchive(sourceDir, id, ver);
                        try {
                            long srcSz = Files.size(srcPath);
                            long assetsSz = assetsPath != null ? Files.size(assetsPath) : 0L;
                            boolean sizesOk = srcSz > 0L && srcSz <= Mc264DataClotTransfer.MAX_ENTRY_BYTES
                                && (assetsPath == null || (assetsSz > 0L && assetsSz <= Mc264DataClotTransfer.MAX_ENTRY_BYTES))
                                && srcSz <= Mc264DataClotTransfer.MAX_TOTAL_BYTES - totalDataBytes
                                && assetsSz <= Mc264DataClotTransfer.MAX_TOTAL_BYTES - totalDataBytes - srcSz;
                            if (sizesOk) {
                                String srcB3 = computeFileBlake3Hex(srcPath, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
                                String assetsB3 = assetsPath != null
                                    ? computeFileBlake3Hex(assetsPath, Mc264DataClotTransfer.MAX_ENTRY_BYTES)
                                    : null;
                                int idx = entries.size();
                                srcEntry = PackSyncCodec.ManifestEntry.source(
                                    id, ver, srcB3, (int) srcSz, assetsB3, (int) assetsSz, srcCaps
                                );
                                sourceEntriesOut.put(
                                    Integer.valueOf(idx),
                                    new Mc264DataClotTransfer.ServerDataEntry(idx, id, srcPath, srcB3, (int) srcSz)
                                );
                                if (assetsPath != null) {
                                    int aIdx = PackSyncCodec.sourceAssetsEntryIdx(idx);
                                    sourceEntriesOut.put(
                                        Integer.valueOf(aIdx),
                                        new Mc264DataClotTransfer.ServerDataEntry(aIdx, id, assetsPath, assetsB3, (int) assetsSz)
                                    );
                                }
                                totalDataBytes += srcSz + assetsSz;
                            } else if (diag != null) {
                                diag.warn("PACK_SYNC_SOURCE_CAP",
                                    "Source archive for '" + id + "' exceeds transfer size cap; advertising as unlisted_binary.");
                            }
                        } catch (IOException e) {
                            throw new IllegalStateException("Failed hashing source archive " + srcPath, e);
                        }
                    }
                }
                if (srcEntry != null) {
                    entries.add(srcEntry);
                    seenIds.add(id);
                } else {
                    long req = s.meta() != null ? s.meta().requiredPackHash() : 0L;
                    if (s.isEligibleDataOnly() && diag != null) {
                        diag.warn("PACK_SYNC_DATA_CAP",
                            "Mounted data_only .clot " + s.path().getFileName()
                                + " exceeds 64 MiB total cap; advertising as unlisted_binary.");
                    }
                    entries.add(PackSyncCodec.ManifestEntry.unlistedBinary(
                        id, ver, String.format(Locale.ROOT, "%016x", req)
                    ));
                    seenIds.add(id);
                }
            }
        }
        return new PackSyncCodec.OfferManifest(
            PackSyncCodec.MPS1_MANIFEST_SCHEMA,
            sanitizeServerName(rawServerName),
            "",
            "",
            entries
        );
    }

    private static LinkedHashSet<String> collectAdvertisedServerModIds(
        List<ClotSummary> summaries,
        PackSyncCodec.OfferManifest manifest,
        boolean isOverride
    ) {
        HashSet<String> advertisedNonDataIds = new HashSet<>();
        HashSet<Long> advertisedUnlistedHashes = new HashSet<>();
        if (isOverride) {
            for (PackSyncCodec.ManifestEntry e : manifest.entries()) {
                if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(e.kind())) {
                    continue;
                }
                advertisedNonDataIds.add(e.id());
                if (PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(e.kind()) && e.requiredPackHash() != null) {
                    advertisedUnlistedHashes.add(Long.valueOf(TrustedServersStore.parseHexU64Strict(e.requiredPackHash())));
                }
            }
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (ClotSummary s : summaries) {
            if (isPureSideOnlyNoContent(s) || s.isEligibleDataOnly()) {
                continue;
            }
            boolean fusedUnlistedMatch = false;
            if (isOverride && s.meta() != null
                && advertisedUnlistedHashes.contains(Long.valueOf(s.meta().requiredPackHash()))) {
                for (ClotModEntry m : s.mods()) {
                    if (advertisedNonDataIds.contains(m.id())) {
                        fusedUnlistedMatch = true;
                        break;
                    }
                }
            }
            for (ClotModEntry m : s.mods()) {
                // Only SIDE_BOTH mods participate in server -> client config sync; never leak
                // SIDE_SERVER or SIDE_CLIENT sub-mod configs from a fused server .clot.
                if (m.side() != SIDE_BOTH) {
                    continue;
                }
                if (isOverride && !fusedUnlistedMatch && !advertisedNonDataIds.contains(m.id())) {
                    continue;
                }
                if (MarrowServerConfigSync.isValidModCfgId(m.id())
                    && !MarrowServerConfigSync.isDeniedOverlayModId(m.id())) {
                    out.add(m.id());
                }
            }
        }
        return out;
    }

    private static boolean isPureSideOnlyNoContent(ClotSummary s) {
        long req = s.meta() != null ? s.meta().requiredPackHash() : 0L;
        return req == 0L && !s.hasNonEmptyMcnt() && (s.isAllServerSide() || s.isAllClientSide());
    }

    private static boolean allModsLockedInRegistry(ClotSummary s, Map<String, LockedMod> locked) {
        if (locked.isEmpty()) {
            return false;
        }
        boolean sawShared = false;
        for (ClotModEntry m : s.mods()) {
            if (m.side() == SIDE_SERVER || m.side() == SIDE_CLIENT) {
                continue;
            }
            sawShared = true;
            LockedMod lm = locked.get(m.id());
            if (lm == null || lm.needsPcAccess()) {
                return false;
            }
            if (!m.version().isEmpty() && !lm.version().equals(m.version())) {
                return false;
            }
            if (!PackSyncCodec.isValidModId(lm.id()) || !PackSyncCodec.isValidSemVer(lm.version())) {
                return false;
            }
        }
        return sawShared;
    }

    private static String pickEntryId(ClotSummary s, Set<String> seen) {
        for (ClotModEntry m : s.mods()) {
            if (PackSyncCodec.isValidModId(m.id()) && !seen.contains(m.id())) {
                return m.id();
            }
        }
        Path fn = s.path().getFileName();
        String stem = fn != null ? fn.toString() : "pack";
        if (stem.endsWith(".clot")) {
            stem = stem.substring(0, stem.length() - 5);
        }
        StringBuilder sb = new StringBuilder();
        String lower = stem.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length() && sb.length() < 56; i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (sb.length() > 0 && ((c >= '0' && c <= '9') || c == '_' || c == '-'))) {
                sb.append(c);
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '-') {
                sb.append('-');
            }
        }
        if (sb.length() < 2) {
            sb.setLength(0);
            sb.append("pack-mod");
        }
        String base = sb.toString();
        String cand = base;
        int suffix = 2;
        while (seen.contains(cand) || !PackSyncCodec.isValidModId(cand)) {
            cand = base.substring(0, Math.min(base.length(), 50)) + "-" + suffix++;
        }
        return cand;
    }

    private static String pickEntryVersion(ClotSummary s) {
        for (ClotModEntry m : s.mods()) {
            if (PackSyncCodec.isValidSemVer(m.version())) {
                return m.version();
            }
        }
        return "0.0.0";
    }

    /**
     * Reads {@code <serverDir>/marrow.lock.json} (schema 1), extracting only
     * {@code (id, version, needs_pc_access, target_blake3)} and ignoring all {@code urls}.
     */
    public static Map<String, LockedMod> readLockfile(Path serverDir, HostDiagRing diag) {
        if (serverDir == null) {
            return Map.of();
        }
        Path lockPath = serverDir.toAbsolutePath().normalize().resolve(LOCK_FILE_NAME);
        if (!Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS)) {
            return Map.of();
        }
        String raw = MarrowServerConfigSync.readRegularUtf8Bounded(lockPath, MAX_LOCK_FILE_BYTES);
        if (raw == null) {
            if (diag != null) {
                diag.warn("PACK_SYNC_LOCK_READ_FAIL", "Could not read " + LOCK_FILE_NAME + "; treating mods as unlisted.");
            }
            return Map.of();
        }
        try {
            JsonElement rootEl = JsonParser.parseString(raw);
            if (!rootEl.isJsonObject()) {
                return Map.of();
            }
            JsonObject root = rootEl.getAsJsonObject();
            if (Mc264DataClotTransfer.getLong(root, "schema", -1L) != 1L) {
                return Map.of();
            }
            JsonElement modsEl = root.get("mods");
            if (modsEl == null || !modsEl.isJsonArray()) {
                return Map.of();
            }
            LinkedHashMap<String, LockedMod> out = new LinkedHashMap<>();
            for (JsonElement item : modsEl.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject mo = item.getAsJsonObject();
                String id = Mc264DataClotTransfer.getStr(mo, "id");
                String ver = Mc264DataClotTransfer.getStr(mo, "version");
                if (!PackSyncCodec.isValidModId(id) || !PackSyncCodec.isValidSemVer(ver)) {
                    continue;
                }
                boolean needsPc = Mc264DataClotTransfer.getBool(mo, "needs_pc_access", false);
                TreeMap<String, String> targets = new TreeMap<>();
                JsonElement layersEl = mo.get("layers");
                if (layersEl != null && layersEl.isJsonArray()) {
                    for (JsonElement le : layersEl.getAsJsonArray()) {
                        if (!le.isJsonObject()) {
                            continue;
                        }
                        JsonObject lo = le.getAsJsonObject();
                        String kind = Mc264DataClotTransfer.getStr(lo, "kind");
                        if (!kind.startsWith(CLOT_LAYER_PREFIX)) {
                            continue;
                        }
                        String target = kind.substring(CLOT_LAYER_PREFIX.length());
                        String b3 = Mc264DataClotTransfer.getStr(lo, "blake3").toLowerCase(Locale.ROOT);
                        if (isValidTargetName(target)
                            && Mc264DataClotTransfer.isLowerHex64(b3)
                            && targets.size() < PackSyncCodec.MPS1_MAX_TARGETS_PER_ENTRY) {
                            targets.put(target, b3);
                        }
                    }
                }
                out.put(id, new LockedMod(id, ver, needsPc, targets));
            }
            return out;
        } catch (RuntimeException e) {
            if (diag != null) {
                diag.warn("PACK_SYNC_LOCK_PARSE_FAIL", "Failed parsing " + LOCK_FILE_NAME + ": " + e.getMessage());
            }
            return Map.of();
        }
    }

    /** Sanitizes a server MOTD/name for {@code OFFER.manifest_json} (no control chars, no URL schemes). */
    public static String sanitizeServerName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "Marrow Server";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), PackSyncCodec.MPS1_MAX_SERVER_NAME_CHARS));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u00A7' && i + 1 < raw.length()) {
                i++; // Skip legacy formatting code.
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString()
            .replaceAll("(?i)[a-z][a-z0-9+.-]*://", "")
            .replace("://", " ")
            .trim();
        while (cleaned.regionMatches(true, 0, "data:", 0, 5)
            || cleaned.regionMatches(true, 0, "javascript:", 0, 11)) {
            int colon = cleaned.indexOf(':');
            cleaned = cleaned.substring(colon + 1).trim();
        }
        if (cleaned.isEmpty()) {
            return "Marrow Server";
        }
        if (cleaned.length() > PackSyncCodec.MPS1_MAX_SERVER_NAME_CHARS) {
            cleaned = cleaned.substring(0, PackSyncCodec.MPS1_MAX_SERVER_NAME_CHARS).trim();
        }
        while (cleaned.getBytes(StandardCharsets.UTF_8).length > MAX_SERVER_NAME_BYTES && !cleaned.isEmpty()) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned.isEmpty() ? "Marrow Server" : cleaned;
    }

    // -------------------------------------------------------------------------
    // `.clot` header / SECT_MOD_TABLE / MMET inspection
    // -------------------------------------------------------------------------

    private record SectionBound(long offset, long elemCount, long byteLen) {}

    /**
     * Inspects a {@code .clot} file's 320-byte header, {@code SECT_BIN_TABLES} ({@code MMET} and
     * {@code BMOD}/{@code BWIN}/{@code BMAC}/{@code BLNX} presence), {@code SECT_MOD_TABLE},
     * {@code SECT_CLASS_PATCHES}, {@code SECT_SHADER_CACHE}, and {@code SECT_CONTENT_DEFS}
     * emptiness without loading {@code .bmod} or asset payloads into heap.
     */
    public static ClotSummary inspectClot(Path clotPath) throws IOException {
        Objects.requireNonNull(clotPath, "clotPath");
        Path abs = clotPath.toAbsolutePath().normalize();
        if (!Files.isRegularFile(abs, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not a regular file: " + abs);
        }
        try (RandomAccessFile raf = new RandomAccessFile(abs.toFile(), "r")) {
            long fileLen = raf.length();
            if (fileLen < CLOT_HEADER_AND_DIR_BYTES) {
                throw new IllegalArgumentException("Clot truncated: " + fileLen + " bytes");
            }
            byte[] hdr = readFullyAt(raf, 0L, CLOT_HEADER_AND_DIR_BYTES);
            for (int i = 0; i < CLOT_MAGIC.length; i++) {
                if (hdr[i] != CLOT_MAGIC[i]) {
                    throw new IllegalArgumentException("Clot bad magic at byte " + i);
                }
            }
            int version = le32(hdr, 8);
            if (version != CLOT_FORMAT_VERSION) {
                throw new IllegalArgumentException("Clot unsupported version: " + version);
            }
            long total = le64(hdr, 16);
            if (total < CLOT_HEADER_AND_DIR_BYTES || (total & 63L) != 0L || total > fileLen) {
                throw new IllegalArgumentException("Clot invalid total length: " + total);
            }
            int sectCount = le32(hdr, 28);
            if (sectCount < CLOT_MIN_SECTIONS || sectCount > CLOT_MAX_SECTIONS) {
                throw new IllegalArgumentException("Clot invalid section count: " + sectCount);
            }

            boolean hasClassPatches = hasNonEmptySection(hdr, SECT_CLASS_PATCHES);
            boolean hasShaderCache = hasNonEmptySection(hdr, SECT_SHADER_CACHE);
            SectionBound mcntBound = sectionBound(hdr, SECT_CONTENT_DEFS);
            boolean hasContentDefs = mcntBound != null;
            boolean hasNonEmptyMcnt = false;
            if (mcntBound != null) {
                if (mcntBound.byteLen() > MAX_MCNT_INSPECT_BYTES) {
                    hasNonEmptyMcnt = true; // Fail closed on oversized MCNT.
                } else {
                    byte[] mcntRaw = readFullyAt(raf, mcntBound.offset(), (int) mcntBound.byteLen());
                    hasNonEmptyMcnt = isMcntNonEmpty(mcntRaw);
                }
            }

            VersionPolicy.ClotMeta meta = null;
            boolean hasAnyBmod = false;
            SectionBound binBound = sectionBound(hdr, SECT_BIN_TABLES);
            if (binBound != null) {
                if (binBound.byteLen() < 16L) {
                    throw new IllegalArgumentException("Truncated SECT_BIN_TABLES header");
                }
                byte[] head16 = readFullyAt(raf, binBound.offset(), 16);
                long count = Integer.toUnsignedLong(le32(head16, 0));
                if (count > CLOT_MAX_BIN_ENTRIES || count * 16L > binBound.byteLen() - 16L) {
                    throw new IllegalArgumentException("Malformed SECT_BIN_TABLES count: " + count);
                }
                if (count > 0L) {
                    byte[] dir = readFullyAt(raf, binBound.offset() + 16L, (int) (count * 16L));
                    long dirBytes = 16L + count * 16L;
                    for (int i = 0; i < (int) count; i++) {
                        int e = i * 16;
                        int fourcc = le32(dir, e);
                        if (VersionPolicy.isBmodFourcc(fourcc)) {
                            hasAnyBmod = true;
                        } else if (fourcc == VersionPolicy.FOURCC_MMET && meta == null) {
                            long off = Integer.toUnsignedLong(le32(dir, e + 4));
                            long len = Integer.toUnsignedLong(le32(dir, e + 8));
                            if (off < dirBytes || off > binBound.byteLen()
                                || len > binBound.byteLen() - off || len > 4096L) {
                                throw new IllegalArgumentException("MMET subtable out of bounds");
                            }
                            byte[] mmetRaw = readFullyAt(raf, binBound.offset() + off, (int) len);
                            meta = VersionPolicy.decodeMmet(mmetRaw);
                        }
                    }
                }
            }

            List<ClotModEntry> mods = new ArrayList<>();
            long unionCaps = 0L;
            long unionHooks = 0L;
            SectionBound mtBound = sectionBound(hdr, SECT_MOD_TABLE);
            if (mtBound != null) {
                long n = mtBound.elemCount();
                if (n > MAX_MOD_SLOTS || n * MOD_ENTRY_BYTES != mtBound.byteLen()) {
                    throw new IllegalArgumentException("Malformed SECT_MOD_TABLE");
                }
                SectionBound arena = sectionBound(hdr, SECT_DATA_ARENA);
                if (n > 0L && arena == null) {
                    throw new IllegalArgumentException("Missing SECT_DATA_ARENA for SECT_MOD_TABLE");
                }
                byte[] mt = readFullyAt(raf, mtBound.offset(), (int) mtBound.byteLen());
                for (int i = 0; i < (int) n; i++) {
                    int base = i * MOD_ENTRY_BYTES;
                    long idOff = Integer.toUnsignedLong(le32(mt, base));
                    int idLen = (mt[base + 4] & 0xFF) | ((mt[base + 5] & 0xFF) << 8);
                    int side = mt[base + 6] & 0xFF;
                    int flags = mt[base + 7] & 0xFF;
                    long verOff = Integer.toUnsignedLong(le32(mt, base + 8));
                    long verLen = Integer.toUnsignedLong(le32(mt, base + 12));
                    long capsMask = le64(mt, base + 16);
                    long hooksMask = le64(mt, base + 24);
                    if (idLen <= 0 || idLen > 128 || idOff > arena.byteLen() || idLen > arena.byteLen() - idOff) {
                        throw new IllegalArgumentException("SECT_MOD_TABLE entry " + i + " id out of bounds");
                    }
                    if (verLen > 128L || verOff > arena.byteLen() || verLen > arena.byteLen() - verOff) {
                        throw new IllegalArgumentException("SECT_MOD_TABLE entry " + i + " version out of bounds");
                    }
                    String id = decodeUtf8Strict(readFullyAt(raf, arena.offset() + idOff, idLen));
                    String ver = verLen == 0L
                        ? ""
                        : decodeUtf8Strict(readFullyAt(raf, arena.offset() + verOff, (int) verLen));
                    mods.add(new ClotModEntry(id, ver, side, flags, capsMask, hooksMask));
                    unionCaps |= capsMask;
                    unionHooks |= hooksMask;
                }
            } else {
                int dirOff = CLOT_HEADER_BYTES + SECT_MOD_TABLE * 16;
                if (le32(hdr, dirOff + 4) != 0) {
                    throw new IllegalArgumentException("Corrupt empty SECT_MOD_TABLE elemCount");
                }
            }

            return new ClotSummary(
                abs, fileLen, meta, hasAnyBmod, hasClassPatches, hasShaderCache,
                hasContentDefs, hasNonEmptyMcnt, mods, unionCaps, unionHooks
            );
        }
    }

    private static boolean isMcntNonEmpty(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return false;
        }
        if (HostCoreRuntime.isEmptyMtagV1(raw)) {
            return false;
        }
        if (raw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || le32(raw, 0) != ItemDef88.MCNT_MAGIC) {
            return true; // Fail closed on non-empty MTAG, corrupt MTAG, or unrecognised payload.
        }
        try {
            if (!Mc264RegistrySwap.parseMcnt(raw).isEmpty()) {
                return true;
            }
            return McntDefs.parseEffects(raw, 0).length > 0
                || McntDefs.parseParticles(raw, 0).length > 0
                || McntDefs.parseCustomStats(raw).length > 0
                || McntDefs.parseKeybinds(raw, 0).length > 0
                || McntExtDir.parse(raw).vanillaBlockLights().length > 0;
        } catch (RuntimeException e) {
            return true; // Fail closed if MCNT cannot be parsed cleanly.
        }
    }

    /**
     * Returns {@code true} iff a baseline {@code .clot} may be retained as a local client-only mod
     * across a remote pack swap: {@code required_pack_hash == 0}, every {@code SECT_MOD_TABLE}
     * entry has {@code side == SIDE_CLIENT}, zero {@code MCNT} content (a valid 0-tag {@code MTAG} v1 counts as empty), zero
     * {@code SECT_CLASS_PATCHES}, and zero {@code mod_id} collision with {@code serverSlotModIds}.
     */
    public static boolean isRetainableClientOnly(ClotSummary summary, Set<String> serverSlotModIds) {
        if (summary == null || summary.meta() == null) {
            return false;
        }
        if (summary.meta().requiredPackHash() != 0L) {
            return false;
        }
        if (!summary.isAllClientSide()) {
            return false;
        }
        if (summary.hasNonEmptyMcnt() || summary.hasClassPatches()) {
            return false;
        }
        if (serverSlotModIds != null && !serverSlotModIds.isEmpty()) {
            for (ClotModEntry m : summary.mods()) {
                if (serverSlotModIds.contains(m.id())) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Collects all {@code side == SIDE_BOTH} {@code (id, version)} pairs for {@code canonical_content_hash}. */
    public static List<Mc264RegistrySwap.ModIdVersion> collectBothMods(Collection<ClotSummary> summaries) {
        if (summaries == null || summaries.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Mc264RegistrySwap.ModIdVersion> out = new LinkedHashSet<>();
        for (ClotSummary s : summaries) {
            if (s == null) {
                continue;
            }
            for (ClotModEntry m : s.mods()) {
                if (m.side() == SIDE_BOTH) {
                    out.add(new Mc264RegistrySwap.ModIdVersion(m.id(), m.version()));
                }
            }
        }
        return List.copyOf(out);
    }

    /** Computes the lowercase 64-hex outer BLAKE3-256 digest of a regular file bounded by {@code maxBytes}. */
    public static String computeFileBlake3Hex(Path path, long maxBytes) throws IOException {
        Objects.requireNonNull(path, "path");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not a regular file: " + path);
        }
        long size = Files.size(path);
        if (size < 0L || size > maxBytes) {
            throw new IOException("File exceeds max size (" + size + " > " + maxBytes + "): " + path);
        }
        Blake3.Hasher hasher = new Blake3.Hasher();
        byte[] buf = new byte[65_536];
        long total = 0L;
        try (InputStream in = Files.newInputStream(path)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) {
                    continue;
                }
                total += n;
                if (total > maxBytes) {
                    throw new IOException("File grew past max size while hashing: " + path);
                }
                hasher.update(buf, 0, n);
            }
        }
        return Blake3.toHex(hasher.digest()).toLowerCase(Locale.ROOT);
    }

    /** Returns the canonical {@code MPS1} {@code HELLO} target triple for the running JVM host. */
    public static String detectHostTarget() {
        return detectHostTarget(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    static String detectHostTarget(String osName, String osArch) {
        String os = (osName == null ? "" : osName).toLowerCase(Locale.ROOT);
        String arch = (osArch == null ? "" : osArch).toLowerCase(Locale.ROOT);
        String normOs;
        if (os.contains("win")) {
            normOs = "windows";
        } else if (os.contains("mac") || os.contains("darwin")) {
            normOs = "macos";
        } else if (os.contains("linux")) {
            normOs = "linux";
        } else {
            normOs = "unknown";
        }
        String normArch;
        if ("amd64".equals(arch) || "x86_64".equals(arch) || "x64".equals(arch)) {
            normArch = "x86_64";
        } else if ("aarch64".equals(arch) || "arm64".equals(arch)) {
            normArch = "arm64";
        } else {
            normArch = "unknown";
        }
        return normOs + "-" + normArch;
    }

    // -------------------------------------------------------------------------
    // `marrow sync` CLI argv + NDJSON parsing + `swap_begin` plan builder
    // -------------------------------------------------------------------------

    /**
     * Builds the argv-only command for {@code marrow sync --server-manifest}.
     * {@code registryOverride} must come strictly from the local {@code -Dmarrow.registry} JVM
     * property, never from server-supplied data.
     */
    public static List<String> buildSyncCommand(
        Path cliExe,
        Path manifestFile,
        boolean apply,
        String registryOverride,
        Path instanceDir,
        List<Path> localClots
    ) {
        return buildSyncCommand(cliExe, manifestFile, apply, registryOverride, instanceDir, localClots, false);
    }

    /**
     * Builds the argv-only command for {@code marrow sync --server-manifest}, appending
     * {@code --allow-source-mods} strictly when {@code allowSourceMods} is {@code true}.
     */
    public static List<String> buildSyncCommand(
        Path cliExe,
        Path manifestFile,
        boolean apply,
        String registryOverride,
        Path instanceDir,
        List<Path> localClots,
        boolean allowSourceMods
    ) {
        Objects.requireNonNull(cliExe, "cliExe");
        Objects.requireNonNull(manifestFile, "manifestFile");
        List<String> argv = new ArrayList<>();
        argv.add(cliExe.toAbsolutePath().normalize().toString());
        argv.add("sync");
        argv.add("--server-manifest");
        argv.add(manifestFile.toAbsolutePath().normalize().toString());
        argv.add(apply ? "--apply" : "--plan");
        argv.add("--strict-remote");
        if (allowSourceMods) {
            argv.add("--allow-source-mods");
        }
        if (registryOverride != null && !registryOverride.trim().isEmpty()) {
            argv.add("--registry");
            argv.add(registryOverride.trim());
        }
        if (instanceDir != null) {
            argv.add("--instance");
            argv.add(instanceDir.toAbsolutePath().normalize().toString());
        }
        if (localClots != null) {
            int added = 0;
            for (Path p : localClots) {
                if (p != null && added < MAX_CLOT_SLOTS) {
                    argv.add("--local-clot");
                    argv.add(p.toAbsolutePath().normalize().toString());
                    added++;
                }
            }
        }
        argv.add("--json");
        return List.copyOf(argv);
    }

    /** Parses one NDJSON {@code progress} line, or returns {@code null} if not a progress event. */
    public static SyncProgressEvent parseProgressLine(String line) {
        if (line == null || line.isEmpty() || !line.startsWith("{")) {
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(line);
            if (!el.isJsonObject()) {
                return null;
            }
            JsonObject obj = el.getAsJsonObject();
            if (!"progress".equals(Mc264DataClotTransfer.getStr(obj, "event"))) {
                return null;
            }
            return new SyncProgressEvent(
                Mc264DataClotTransfer.getStr(obj, "id"),
                Mc264DataClotTransfer.getStr(obj, "phase"),
                Math.max(0L, Mc264DataClotTransfer.getLong(obj, "done_bytes", 0L)),
                Math.max(0L, Mc264DataClotTransfer.getLong(obj, "total_bytes", 0L))
            );
        } catch (JsonParseException e) {
            return null;
        }
    }

    /** Strictly parses and policy-checks the final NDJSON {@code result} from {@code marrow sync}. */
    public static SyncResult parseSyncResult(String stdout, int exitCode, String expectedMode) {
        return parseSyncResult(stdout, exitCode, expectedMode, false);
    }

    /**
     * Strictly parses and policy-checks the final NDJSON {@code result} from {@code marrow sync}.
     * Rejects {@link PackSyncCodec#ENTRY_KIND_SOURCE} entries unless {@code allowSourceMods} is {@code true}.
     */
    public static SyncResult parseSyncResult(String stdout, int exitCode, String expectedMode, boolean allowSourceMods) {
        JsonObject obj = Mc264DataClotTransfer.findLastResultEvent(stdout);
        if (obj == null) {
            return SyncResult.fail(
                expectedMode,
                "marrow sync returned no JSON result (exit " + exitCode + ").",
                false
            );
        }
        String mode = Mc264DataClotTransfer.getStr(obj, "mode");
        boolean ok = Mc264DataClotTransfer.getBool(obj, "ok", false);
        List<String> errors = readStringArray(obj.get("errors"));
        if (exitCode != 0 || !ok || !errors.isEmpty()) {
            String summary = errors.isEmpty()
                ? ("marrow sync --" + expectedMode + " failed (exit " + exitCode + ").")
                : String.join("; ", errors);
            return new SyncResult(
                false, mode, "", "", "", 0L, 0L, 0L, List.of(),
                errors.isEmpty() ? List.of(summary) : errors,
                looksLikePolicyError(summary)
            );
        }
        if (expectedMode != null && !expectedMode.equals(mode)) {
            return SyncResult.fail(expectedMode, "Unexpected marrow sync mode: " + mode, false);
        }
        long totalDl = Mc264DataClotTransfer.getLong(obj, "total_download_bytes", -1L);
        long totalSize = Mc264DataClotTransfer.getLong(obj, "total_size_bytes", -1L);
        long totalData = Mc264DataClotTransfer.getLong(obj, "total_data_bytes", 0L);
        if (totalDl < 0L || totalSize < 0L || totalData < 0L) {
            return SyncResult.fail(expectedMode, "marrow sync reported negative byte totals.", true);
        }
        if (totalData > PackSyncCodec.MPS1_MAX_DATA_TOTAL_BYTES) {
            return SyncResult.fail(expectedMode, "Total data_only pack size exceeds 64 MiB.", true);
        }
        JsonElement modsEl = obj.get("mods");
        if (modsEl == null || !modsEl.isJsonArray()) {
            return SyncResult.fail(expectedMode, "marrow sync result is missing 'mods' array.", false);
        }
        JsonArray modsArr = modsEl.getAsJsonArray();
        if (modsArr.size() > PackSyncCodec.MPS1_MAX_ENTRIES) {
            return SyncResult.fail(expectedMode, "marrow sync returned more than 256 mods.", true);
        }
        List<SyncModReport> mods = new ArrayList<>(modsArr.size());
        long pathADownloadSum = 0L;
        for (int i = 0; i < modsArr.size(); i++) {
            JsonElement me = modsArr.get(i);
            if (!me.isJsonObject()) {
                return SyncResult.fail(expectedMode, "Malformed mod entry " + i + " in marrow sync output.", false);
            }
            JsonObject mo = me.getAsJsonObject();
            String id = Mc264DataClotTransfer.getStr(mo, "id");
            String ver = Mc264DataClotTransfer.getStr(mo, "version");
            String name = Mc264DataClotTransfer.getStr(mo, "name");
            String kind = Mc264DataClotTransfer.getStr(mo, "kind");
            boolean cached = Mc264DataClotTransfer.getBool(mo, "cached", false);
            long size = Mc264DataClotTransfer.getLong(mo, "size", -1L);
            long dlBytes = Mc264DataClotTransfer.getLong(mo, "download_bytes", 0L);
            String b3 = Mc264DataClotTransfer.getStr(mo, "blake3").toLowerCase(Locale.ROOT);
            String clotPath = Mc264DataClotTransfer.getStr(mo, "clot_path");
            List<String> caps = readStringArray(mo.get("caps"));
            List<String> sensCaps = readStringArray(mo.get("sensitive_caps"));
            String reqHex = Mc264DataClotTransfer.getStr(mo, "required_pack_hash");
            boolean localMatch = Mc264DataClotTransfer.getBool(mo, "local_match", false);
            if (!PackSyncCodec.isValidModId(id) || !PackSyncCodec.isValidSemVer(ver) || size < 0L || dlBytes < 0L) {
                return SyncResult.fail(expectedMode, "Invalid mod metadata for entry " + i + ".", true);
            }
            final long capsMask;
            final long allowedSvc;
            final long sensSvc;
            try {
                capsMask = TrustedServersStore.parseHexU64Strict(Mc264DataClotTransfer.getStr(mo, "caps_mask_hex"));
                allowedSvc = TrustedServersStore.parseHexU64Strict(
                    Mc264DataClotTransfer.getStr(mo, "allowed_svc_mask_hex"));
                sensSvc = TrustedServersStore.parseHexU64Strict(
                    Mc264DataClotTransfer.getStr(mo, "sensitive_svc_mask_hex"));
            } catch (IllegalArgumentException e) {
                return SyncResult.fail(expectedMode, "Invalid capability mask for mod '" + id + "'.", true);
            }
            if (TrustedServersStore.hasRemoteDeniedOrUnknownBits(capsMask)) {
                return SyncResult.fail(expectedMode, "Mod '" + id + "' declares forbidden or unknown capabilities.", true);
            }
            for (String c : caps) {
                if (TrustedServersStore.isDeniedCapName(c)) {
                    return SyncResult.fail(expectedMode, "Mod '" + id + "' declares forbidden capability " + c + ".", true);
                }
            }
            if ((allowedSvc & TrustedServersStore.SVC_BIT_ADMIN) != 0L
                || (allowedSvc & ~HostCoreRuntime.SVC_ALL_MASK) != 0L
                || (allowedSvc & TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK) != 0L) {
                return SyncResult.fail(expectedMode, "Mod '" + id + "' returned disallowed base service mask.", true);
            }
            if ((sensSvc & ~TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK) != 0L) {
                return SyncResult.fail(expectedMode, "Mod '" + id + "' returned disallowed sensitive service mask.", true);
            }
            if (PackSyncCodec.ENTRY_KIND_REGISTRY.equals(kind)) {
                if (size > PackSyncCodec.MPS1_MAX_PATH_A_LAYER_BYTES) {
                    return SyncResult.fail(expectedMode, "Mod '" + id + "' exceeds 128 MiB layer limit.", true);
                }
                if (dlBytes > PackSyncCodec.MPS1_MAX_PATH_A_TOTAL_BYTES - pathADownloadSum) {
                    return SyncResult.fail(expectedMode, "Total registry download exceeds 512 MiB limit.", true);
                }
                pathADownloadSum += dlBytes;
            } else if (PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(kind)) {
                if (capsMask != 0L || allowedSvc != 0L || sensSvc != 0L || !caps.isEmpty() || !sensCaps.isEmpty()) {
                    return SyncResult.fail(expectedMode, "data_only mod '" + id + "' must have zero capabilities.", true);
                }
                if (size <= 0L || size > PackSyncCodec.MPS1_MAX_DATA_ENTRY_BYTES) {
                    return SyncResult.fail(expectedMode, "data_only mod '" + id + "' size out of range.", true);
                }
                if (!Mc264DataClotTransfer.isLowerHex64(b3)) {
                    return SyncResult.fail(expectedMode, "data_only mod '" + id + "' has invalid blake3 digest.", true);
                }
            } else if (PackSyncCodec.ENTRY_KIND_SOURCE.equals(kind)) {
                if (!allowSourceMods) {
                    return SyncResult.fail(
                        expectedMode,
                        "Remote source mod '" + id + "' rejected: -Dmarrow.allow-source-mods=true is not enabled.",
                        true
                    );
                }
                if (PackSyncCodec.isReservedRemoteModId(id)) {
                    return SyncResult.fail(expectedMode, "Remote source mod '" + id + "' uses a reserved mod id.", true);
                }
                if ((capsMask & (TrustedServersStore.CAP_MIC | TrustedServersStore.CAP_FILES)) != 0L
                    || (sensSvc & (TrustedServersStore.SVC_BIT_MIC | TrustedServersStore.SVC_BIT_FILES)) != 0L) {
                    return SyncResult.fail(expectedMode, "Remote source mod '" + id + "' declares forbidden Mic or Files capability.", true);
                }
                if (size <= 0L || size > PackSyncCodec.MPS1_MAX_DATA_TOTAL_BYTES) {
                    return SyncResult.fail(expectedMode, "source mod '" + id + "' size out of range.", true);
                }
                if (!Mc264DataClotTransfer.isLowerHex64(b3)) {
                    return SyncResult.fail(expectedMode, "source mod '" + id + "' has invalid blake3 digest.", true);
                }
                if (localMatch) {
                    return SyncResult.fail(expectedMode, "source mod '" + id + "' must never report local_match=true.", true);
                }
            } else if (!PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(kind)) {
                return SyncResult.fail(expectedMode, "Unsupported mod kind '" + kind + "' for '" + id + "'.", true);
            }
            mods.add(new SyncModReport(
                id, ver, name.isEmpty() ? id : name, kind, cached, size, dlBytes,
                b3, clotPath, caps, capsMask, sensCaps, allowedSvc, sensSvc, reqHex, localMatch
            ));
        }
        return new SyncResult(
            true,
            mode,
            Mc264DataClotTransfer.getStr(obj, "server_name"),
            Mc264DataClotTransfer.getStr(obj, "pack_id"),
            Mc264DataClotTransfer.getStr(obj, "pack_version"),
            totalDl,
            totalSize,
            totalData,
            mods,
            List.of(),
            false
        );
    }

    /**
     * Resolves a remote {@link RemoteSwapPlan}: inspects every server {@code .clot}, populates
     * {@code server_mod_ids} with every {@code SECT_MOD_TABLE} {@code mod_id} (including fused
     * sub-mods) of all {@code is_server && !data_only} {@code .clot}s, enforces {@code data_only}
     * invariants, and appends retainable local {@code side: .Client} zero-{@code MCNT} baseline
     * {@code .clot}s strictly disjoint from all server {@code mod_id}s.
     */
    public static RemoteSwapPlan buildRemoteSwapPlan(
        List<SyncModReport> appliedMods,
        Map<Integer, Path> verifiedDataPaths,
        boolean sensitiveConsented,
        boolean keepClientOnlyMods,
        List<Path> localBaselineClots
    ) throws IOException {
        return buildRemoteSwapPlan(
            appliedMods, verifiedDataPaths, Map.of(), sensitiveConsented, keepClientOnlyMods, localBaselineClots, false
        );
    }

    /**
     * Resolves a remote {@link RemoteSwapPlan}, permitting {@link PackSyncCodec#ENTRY_KIND_SOURCE}
     * entries strictly when {@code allowSourceMods} is {@code true} (both
     * {@code -Dmarrow.allow-source-mods=true} and explicit per-join interactive consent).
     * Server-sent {@code source} mods are <b>never</b> added to {@code local_mod_ids}, even if
     * their compiled {@code .clot} matches a local baseline {@code .clot} byte-for-byte.
     */
    public static RemoteSwapPlan buildRemoteSwapPlan(
        List<SyncModReport> appliedMods,
        Map<Integer, Path> verifiedDataPaths,
        Map<Integer, Mc264DataClotTransfer.SourceCompileResult> compiledSources,
        boolean sensitiveConsented,
        boolean keepClientOnlyMods,
        List<Path> localBaselineClots,
        boolean allowSourceMods
    ) throws IOException {
        List<SwapSlotSpec> slots = new ArrayList<>();
        List<Path> slotPaths = new ArrayList<>();
        List<ClotSummary> serverSummaries = new ArrayList<>();
        LinkedHashSet<String> serverModIds = new LinkedHashSet<>();
        LinkedHashSet<String> matchedLocalModIds = new LinkedHashSet<>();
        HashSet<String> unmatchedServerModIds = new HashSet<>();
        HashSet<String> allServerSlotModIds = new HashSet<>();
        HashSet<Path> seenServerPaths = new HashSet<>();
        HashSet<Path> baselinePaths = new HashSet<>();
        HashMap<Long, List<Path>> baselineBySize = new HashMap<>();
        HashMap<Path, String> blake3Cache = new HashMap<>();
        if (localBaselineClots != null) {
            for (Path bp : localBaselineClots) {
                if (bp == null) {
                    continue;
                }
                Path absBp = bp.toAbsolutePath().normalize();
                if (!Files.isRegularFile(absBp, LinkOption.NOFOLLOW_LINKS) || !baselinePaths.add(absBp)) {
                    continue;
                }
                try {
                    long sz = Files.size(absBp);
                    if (sz > 0L && sz <= MAX_LOCAL_MATCH_HASH_BYTES) {
                        baselineBySize.computeIfAbsent(Long.valueOf(sz), k -> new ArrayList<>()).add(absBp);
                    }
                } catch (IOException ignored) {
                    // Fail closed for unreadable baseline .clot.
                }
            }
        }

        for (int i = 0; i < appliedMods.size(); i++) {
            SyncModReport mod = appliedMods.get(i);
            boolean dataOnly = PackSyncCodec.ENTRY_KIND_DATA_ONLY.equals(mod.kind());
            boolean isSource = PackSyncCodec.ENTRY_KIND_SOURCE.equals(mod.kind());
            if (isSource && !allowSourceMods) {
                throw new IllegalArgumentException(
                    "Remote source mod '" + mod.id() + "' rejected: source mods are disabled or not consented."
                );
            }
            Mc264DataClotTransfer.SourceCompileResult compiled =
                (isSource && compiledSources != null) ? compiledSources.get(Integer.valueOf(i)) : null;
            final Path path;
            if (dataOnly && verifiedDataPaths != null && verifiedDataPaths.containsKey(Integer.valueOf(i))) {
                path = verifiedDataPaths.get(Integer.valueOf(i)).toAbsolutePath().normalize();
            } else if (isSource && compiled != null) {
                if (!compiled.ok() || compiled.storePath() == null) {
                    throw new IllegalArgumentException("Source mod '" + mod.id() + "' failed compilation.");
                }
                path = compiled.storePath().toAbsolutePath().normalize();
            } else if (isSource && verifiedDataPaths != null && verifiedDataPaths.containsKey(Integer.valueOf(i))) {
                path = verifiedDataPaths.get(Integer.valueOf(i)).toAbsolutePath().normalize();
            } else {
                if (!mod.cached() || mod.clotPath().isEmpty()) {
                    throw new IllegalArgumentException("Mod '" + mod.id() + "' is not cached after sync.");
                }
                try {
                    Path p = Path.of(mod.clotPath());
                    if (!p.isAbsolute()) {
                        throw new IllegalArgumentException("Non-absolute .clot path for '" + mod.id() + "'.");
                    }
                    path = p.normalize();
                } catch (InvalidPathException e) {
                    throw new IllegalArgumentException("Invalid .clot path for '" + mod.id() + "'.", e);
                }
            }
            if (!seenServerPaths.add(path)) {
                if (isSource) {
                    throw new IllegalArgumentException(
                        "Remote source mod '" + mod.id() + "' cannot share a .clot path with another server slot."
                    );
                }
                // Two unlisted_binary entries may share one fused local .clot; mount it once.
                continue;
            }
            if (slots.size() >= MAX_CLOT_SLOTS) {
                throw new IllegalArgumentException("Remote pack exceeds " + MAX_CLOT_SLOTS + " .clot slots.");
            }
            ClotSummary summary = inspectClot(path);
            if (summary.hasClassPatches()) {
                throw new IllegalArgumentException("Remote .clot '" + mod.id() + "' contains forbidden SECT_CLASS_PATCHES.");
            }
            if (dataOnly) {
                if (!summary.isEligibleDataOnly()) {
                    throw new IllegalArgumentException(
                        "data_only .clot '" + mod.id() + "' must have zero .bmod, zero shader cache, and zero caps/hooks."
                    );
                }
                for (ClotModEntry e : summary.mods()) {
                    if (!MarrowServerConfigSync.isValidModCfgId(e.id())) {
                        throw new IllegalArgumentException("data_only .clot '" + mod.id() + "' has invalid mod_id.");
                    }
                    allServerSlotModIds.add(e.id());
                    unmatchedServerModIds.add(e.id());
                }
            } else {
                if (isSource) {
                    if (summary.hasShaderCache()) {
                        throw new IllegalArgumentException(
                            "Remote source .clot '" + mod.id() + "' contains forbidden SECT_SHADER_CACHE."
                        );
                    }
                    if (summary.mods().isEmpty()) {
                        throw new IllegalArgumentException(
                            "Remote source .clot '" + mod.id() + "' has an empty SECT_MOD_TABLE."
                        );
                    }
                    long srcForbidden = TrustedServersStore.CAP_MIC | TrustedServersStore.CAP_FILES;
                    if ((summary.unionCapsMask() & srcForbidden) != 0L) {
                        throw new IllegalArgumentException(
                            "Remote source .clot '" + mod.id() + "' declares forbidden Mic or Files capability."
                        );
                    }
                    boolean foundTarget = false;
                    for (ClotModEntry e : summary.mods()) {
                        if (mod.id().equals(e.id()) && mod.version().equals(e.version())) {
                            foundTarget = true;
                            break;
                        }
                    }
                    if (!foundTarget) {
                        throw new IllegalArgumentException(
                            "Remote source .clot '" + mod.id() + "' does not match expected id/version."
                        );
                    }
                    long srcSens = summary.unionCapsMask() & TrustedServersStore.CAP_SENSITIVE_MASK;
                    if (srcSens != 0L && (!sensitiveConsented || (srcSens & ~mod.capsMask()) != 0L)) {
                        throw new IllegalArgumentException(
                            "Remote source .clot '" + mod.id() + "' declares undeclared or unconsented sensitive capabilities."
                        );
                    }
                }
                if (summary.hasAnyBmod() && summary.mods().isEmpty()) {
                    throw new IllegalArgumentException(
                        "Remote .clot '" + mod.id() + "' with .bmod has an empty SECT_MOD_TABLE."
                    );
                }
                if (TrustedServersStore.hasRemoteDeniedOrUnknownBits(summary.unionCapsMask())) {
                    throw new IllegalArgumentException(
                        "Remote .clot '" + mod.id() + "' declares forbidden or unknown capabilities."
                    );
                }
                if (!sensitiveConsented && (summary.unionCapsMask() & TrustedServersStore.CAP_SENSITIVE_MASK) != 0L) {
                    throw new IllegalArgumentException(
                        "Remote .clot '" + mod.id() + "' requires unconsented sensitive capabilities."
                    );
                }
                // Server-sent source mods are ALWAYS excluded from local_mod_ids (never read/write
                // local config/<mod_id>.bcfg), even if their compiled .clot matches a baseline file.
                boolean isLocalBaselineMatch = !isSource && matchesLocalBaselineClot(
                    path, summary.fileSize(), baselinePaths, baselineBySize, blake3Cache);
                for (ClotModEntry e : summary.mods()) {
                    if (!MarrowServerConfigSync.isValidModCfgId(e.id())) {
                        throw new IllegalArgumentException(
                            "Remote .clot '" + mod.id() + "' contains invalid mod_id '" + e.id() + "'."
                        );
                    }
                    if (MarrowServerConfigSync.isDeniedOverlayModId(e.id())
                        || (isSource && PackSyncCodec.isReservedRemoteModId(e.id()))) {
                        throw new IllegalArgumentException(
                            "Remote .clot '" + mod.id() + "' declares reserved mod_id '" + e.id() + "'."
                        );
                    }
                    if (isLocalBaselineMatch && e.side() != SIDE_SERVER) {
                        if (!matchedLocalModIds.add(e.id())) {
                            // Duplicate mod_id across server slots fails closed.
                            unmatchedServerModIds.add(e.id());
                        }
                    } else {
                        unmatchedServerModIds.add(e.id());
                    }
                    serverModIds.add(e.id());
                    allServerSlotModIds.add(e.id());
                }
            }
            if (serverModIds.size() > MAX_MOD_SLOTS) {
                throw new IllegalArgumentException("Remote pack exceeds " + MAX_MOD_SLOTS + " server_mod_ids.");
            }
            int slot = slots.size();
            final long svcMask;
            if (isSource && compiled != null) {
                long base = compiled.allowedSvcMask()
                    & ~TrustedServersStore.SVC_BIT_ADMIN
                    & ~TrustedServersStore.SVC_REMOTE_SENSITIVE_MASK;
                if (sensitiveConsented && (mod.capsMask() & TrustedServersStore.CAP_SENSITIVE_MASK) != 0L) {
                    long allowedIw = TrustedServersStore.SVC_BIT_INPUT_WRITE | TrustedServersStore.SVC_BIT_MENU_WRITE;
                    base |= (compiled.sensitiveSvcMask() & mod.sensitiveSvcMask() & allowedIw);
                }
                svcMask = base;
            } else if (isSource) {
                long deniedSrcSvc = TrustedServersStore.SVC_BIT_ADMIN
                    | TrustedServersStore.SVC_BIT_MIC
                    | TrustedServersStore.SVC_BIT_FILES;
                svcMask = mod.effectiveAllowedSvcMask(sensitiveConsented) & ~deniedSrcSvc;
            } else {
                svcMask = mod.effectiveAllowedSvcMask(sensitiveConsented);
            }
            slots.add(new SwapSlotSpec(slot, path, Long.valueOf(svcMask), true, dataOnly, isSource));
            slotPaths.add(path);
            serverSummaries.add(summary);
        }

        int retained = 0;
        if (keepClientOnlyMods && localBaselineClots != null) {
            HashSet<String> claimedIds = new HashSet<>(allServerSlotModIds);
            for (Path bp : localBaselineClots) {
                if (bp == null || slots.size() >= MAX_CLOT_SLOTS) {
                    continue;
                }
                Path abs = bp.toAbsolutePath().normalize();
                if (seenServerPaths.contains(abs)) {
                    continue;
                }
                final ClotSummary bs;
                try {
                    bs = inspectClot(abs);
                } catch (IOException | IllegalArgumentException e) {
                    continue;
                }
                if (!isRetainableClientOnly(bs, claimedIds)) {
                    continue;
                }
                for (ClotModEntry e : bs.mods()) {
                    claimedIds.add(e.id());
                }
                int slot = slots.size();
                // Omit allowed_svc_mask_hex so PS_POLICY_LOCAL defaults to SVC_ALL_MASK.
                slots.add(new SwapSlotSpec(slot, abs, null, false, false));
                slotPaths.add(abs);
                retained++;
            }
        }
        matchedLocalModIds.removeAll(unmatchedServerModIds);
        return new RemoteSwapPlan(
            List.copyOf(slots),
            List.copyOf(slotPaths),
            List.copyOf(serverSummaries),
            List.copyOf(serverModIds),
            List.copyOf(matchedLocalModIds),
            retained
        );
    }

    /** Counts how many baseline {@code .clot}s are eligible for {@code Keep local client-only mods}. */
    public static int countRetainableClientOnly(List<Path> baselineClots, Set<String> serverModIds) {
        if (baselineClots == null || baselineClots.isEmpty()) {
            return 0;
        }
        int count = 0;
        HashSet<String> claimed = serverModIds != null ? new HashSet<>(serverModIds) : new HashSet<>();
        for (Path p : baselineClots) {
            if (p == null) {
                continue;
            }
            try {
                ClotSummary s = inspectClot(p);
                if (isRetainableClientOnly(s, claimed)) {
                    for (ClotModEntry e : s.mods()) {
                        claimed.add(e.id());
                    }
                    count++;
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // Skip unreadable baseline .clot.
            }
        }
        return count;
    }

    private static boolean matchesLocalBaselineClot(
        Path serverPath,
        long serverSize,
        Set<Path> baselinePaths,
        Map<Long, List<Path>> baselineBySize,
        Map<Path, String> blake3Cache
    ) {
        if (baselinePaths.isEmpty() || !Files.isRegularFile(serverPath, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (baselinePaths.contains(serverPath)) {
            return true;
        }
        if (serverSize <= 0L || serverSize > MAX_LOCAL_MATCH_HASH_BYTES) {
            return false;
        }
        List<Path> cands = baselineBySize.get(Long.valueOf(serverSize));
        if (cands == null || cands.isEmpty()) {
            return false;
        }
        String srvHash = cachedBlake3Hex(serverPath, blake3Cache);
        if (srvHash == null) {
            return false;
        }
        for (Path bp : cands) {
            String bpHash = cachedBlake3Hex(bp, blake3Cache);
            if (srvHash.equals(bpHash)) {
                return true;
            }
        }
        return false;
    }

    private static String cachedBlake3Hex(Path path, Map<Path, String> cache) {
        if (cache.containsKey(path)) {
            return cache.get(path);
        }
        try {
            String hex = computeFileBlake3Hex(path, MAX_LOCAL_MATCH_HASH_BYTES);
            cache.put(path, hex);
            return hex;
        } catch (IOException e) {
            cache.put(path, null);
            return null;
        }
    }

    /**
     * Collects all declared scoped {@code <mod_id>.<subkey>} {@code client_config} keys from
     * {@code MCFG} v1 subtables across {@code clotPaths}, strictly binding each {@code .clot}'s
     * {@code MCFG} entries to its own {@code SECT_MOD_TABLE}. Unreadable or malformed
     * {@code .clot}s and {@code MCFG} subtables are skipped.
     */
    public static Set<String> collectClientConfigKeys(List<Path> clotPaths) {
        if (clotPaths == null || clotPaths.isEmpty()) {
            return Set.of();
        }
        HashSet<String> out = new HashSet<>();
        for (Path p : clotPaths) {
            if (p == null) {
                continue;
            }
            Path abs = p.toAbsolutePath().normalize();
            if (!Files.isRegularFile(abs, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                ClotSummary summary = inspectClot(abs);
                if (summary.mods().isEmpty()) {
                    continue;
                }
                byte[] mcfgRaw = readMcfgSubtable(abs);
                if (mcfgRaw == null) {
                    continue;
                }
                HashSet<String> allowed = new HashSet<>();
                for (ClotModEntry m : summary.mods()) {
                    if (m.side() != SIDE_SERVER) {
                        allowed.add(m.id());
                    }
                }
                out.addAll(MarrowServerConfigSync.decodeMcfgScopedKeys(mcfgRaw, allowed));
            } catch (IOException | IllegalArgumentException ignored) {
                // Skip unreadable or malformed .clot.
            }
        }
        return out.isEmpty() ? Set.of() : Set.copyOf(out);
    }

    private static byte[] readMcfgSubtable(Path abs) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(abs.toFile(), "r")) {
            if (raf.length() < CLOT_HEADER_AND_DIR_BYTES) {
                return null;
            }
            byte[] hdr = readFullyAt(raf, 0L, CLOT_HEADER_AND_DIR_BYTES);
            SectionBound binBound = sectionBound(hdr, SECT_BIN_TABLES);
            if (binBound == null || binBound.byteLen() < 16L) {
                return null;
            }
            byte[] head16 = readFullyAt(raf, binBound.offset(), 16);
            long count = Integer.toUnsignedLong(le32(head16, 0));
            if (count == 0L || count > CLOT_MAX_BIN_ENTRIES || count * 16L > binBound.byteLen() - 16L) {
                return null;
            }
            byte[] dir = readFullyAt(raf, binBound.offset() + 16L, (int) (count * 16L));
            long dirBytes = 16L + count * 16L;
            for (int i = 0; i < (int) count; i++) {
                int e = i * 16;
                if (le32(dir, e) == MarrowServerConfigSync.FOURCC_MCFG) {
                    long off = Integer.toUnsignedLong(le32(dir, e + 4));
                    long len = Integer.toUnsignedLong(le32(dir, e + 8));
                    if (off < dirBytes || off > binBound.byteLen()
                        || len < MarrowServerConfigSync.MCFG_HEADER_BYTES
                        || len > binBound.byteLen() - off
                        || len > MarrowServerConfigSync.MCFG_MAX_BYTES) {
                        return null;
                    }
                    return readFullyAt(raf, binBound.offset() + off, (int) len);
                }
            }
            return null;
        }
    }

    /** Serializes a {@code marrow.ctl.pack.swap_begin} UTF-8 JSON payload without {@code local_mod_ids}. */
    public static String buildSwapBeginJson(
        boolean remote,
        Path remoteCfgDir,
        Collection<String> serverModIds,
        List<SwapSlotSpec> slots
    ) {
        return buildSwapBeginJson(remote, remoteCfgDir, serverModIds, List.of(), slots);
    }

    /**
     * Serializes a {@code marrow.ctl.pack.swap_begin} UTF-8 JSON payload, including
     * {@code local_mod_ids} when {@code remote} is {@code true} and {@code localModIds} is
     * non-empty.
     */
    public static String buildSwapBeginJson(
        boolean remote,
        Path remoteCfgDir,
        Collection<String> serverModIds,
        Collection<String> localModIds,
        List<SwapSlotSpec> slots
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("mode", remote ? "remote" : "baseline");
        root.addProperty(
            "remote_cfg_dir",
            (remote && remoteCfgDir != null) ? remoteCfgDir.toAbsolutePath().normalize().toString() : ""
        );
        JsonArray idsArr = new JsonArray();
        if (remote && serverModIds != null) {
            for (String id : serverModIds) {
                idsArr.add(id);
            }
        }
        root.add("server_mod_ids", idsArr);
        if (remote && localModIds != null && !localModIds.isEmpty()) {
            JsonArray localArr = new JsonArray();
            for (String id : localModIds) {
                localArr.add(id);
            }
            root.add("local_mod_ids", localArr);
        }
        JsonArray slotsArr = new JsonArray();
        if (slots != null) {
            for (SwapSlotSpec s : slots) {
                JsonObject so = new JsonObject();
                so.addProperty("slot", s.slot());
                so.addProperty("path", s.path().toAbsolutePath().normalize().toString());
                if (s.dataOnly()) {
                    so.addProperty("allowed_svc_mask_hex", "0x0");
                } else if (s.allowedSvcMask() != null) {
                    so.addProperty("allowed_svc_mask_hex", TrustedServersStore.formatHexMask(s.allowedSvcMask().longValue()));
                }
                so.addProperty("is_server", remote && s.isServer());
                so.addProperty("data_only", s.dataOnly());
                if (remote && s.isSource()) {
                    so.addProperty("is_source", true);
                }
                slotsArr.add(so);
            }
        }
        root.add("slots", slotsArr);
        return COMPACT_GSON.toJson(root);
    }

    /** Parses {@code QUERY_PACK_SWAP_STATUS_JSON} ({@code 23}), or returns a default on missing/invalid input. */
    public static SwapStatus parseSwapStatus(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return new SwapStatus(false, -1, "");
        }
        try {
            String txt = new String(raw, StandardCharsets.UTF_8);
            JsonElement el = JsonParser.parseString(txt);
            if (!el.isJsonObject()) {
                return new SwapStatus(false, -1, "");
            }
            JsonObject obj = el.getAsJsonObject();
            boolean staging = Mc264DataClotTransfer.getBool(obj, "staging", false);
            int active = (int) Mc264DataClotTransfer.getLong(obj, "active_slots", -1L);
            String err = Mc264DataClotTransfer.getStr(obj, "last_error");
            return new SwapStatus(staging, active, err);
        } catch (RuntimeException e) {
            return new SwapStatus(false, -1, "");
        }
    }

    /** Formats a byte count into a crisp human-readable string (e.g. {@code 1.4 MiB}). */
    public static String formatBytes(long bytes) {
        if (bytes <= 0L) {
            return "0 B";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.ROOT, "%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    /** Truncates {@code s} so its UTF-8 encoding is at most {@code maxBytes} bytes without splitting surrogates. */
    public static String truncateUtf8(String s, int maxBytes) {
        if (s == null || s.isEmpty() || maxBytes <= 0) {
            return "";
        }
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (used + cpBytes > maxBytes) {
                break;
            }
            sb.appendCodePoint(cp);
            used += cpBytes;
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private static boolean looksLikePolicyError(String msg) {
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("forbidden")
            || lower.contains("policy")
            || lower.contains("needs_pc_access")
            || lower.contains("pc access")
            || lower.contains("capabilit")
            || lower.contains("class_patches")
            || lower.contains("unlisted_binary")
            || lower.contains("source mod")
            || lower.contains("allow-source-mods")
            || lower.contains("sandbox")
            || lower.contains("blood toolchain")
            || lower.contains("url")
            || lower.contains("untrusted");
    }

    static boolean looksLikeVerifyError(String msg) {
        if (msg == null || msg.isEmpty()) {
            return false;
        }
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("blake3")
            || lower.contains("digest")
            || lower.contains("corrupt")
            || lower.contains("tamper")
            || lower.contains("verify")
            || lower.contains("verification")
            || lower.contains("checksum")
            || lower.contains("size mismatch")
            || lower.contains("header validation")
            || lower.contains("archive validation");
    }

    private static List<String> readStringArray(JsonElement el) {
        if (el == null || !el.isJsonArray()) {
            return List.of();
        }
        JsonArray arr = el.getAsJsonArray();
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement item : arr) {
            if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                out.add(item.getAsString());
            }
        }
        return out;
    }

    private static boolean isValidTargetName(String target) {
        if (target == null || target.isEmpty() || target.length() > 64) {
            return false;
        }
        for (int i = 0; i < target.length(); i++) {
            char c = target.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasNonEmptySection(byte[] hdr, int sectIdx) {
        int sectCount = le32(hdr, 28);
        if (sectIdx < 0 || sectIdx >= sectCount) {
            return false;
        }
        int base = CLOT_HEADER_BYTES + sectIdx * 16;
        return le32(hdr, base + 4) != 0 || le64(hdr, base + 8) != 0L;
    }

    private static SectionBound sectionBound(byte[] hdr, int sectIdx) {
        int sectCount = le32(hdr, 28);
        if (sectIdx < 0 || sectIdx >= sectCount) {
            return null;
        }
        long total = le64(hdr, 16);
        int base = CLOT_HEADER_BYTES + sectIdx * 16;
        long offGranules = Integer.toUnsignedLong(le32(hdr, base));
        long elemCount = Integer.toUnsignedLong(le32(hdr, base + 4));
        long byteLen = le64(hdr, base + 8);
        if (byteLen == 0L) {
            return null;
        }
        long off = offGranules << 6;
        if (off < CLOT_HEADER_AND_DIR_BYTES || off > total || Long.compareUnsigned(byteLen, total - off) > 0) {
            throw new IllegalArgumentException("Clot section " + sectIdx + " out of bounds");
        }
        return new SectionBound(off, elemCount, byteLen);
    }

    static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    static long le64(byte[] b, int off) {
        return (le32(b, off) & 0xFFFF_FFFFL) | ((le32(b, off + 4) & 0xFFFF_FFFFL) << 32);
    }

    private static byte[] readFullyAt(RandomAccessFile raf, long offset, int len) throws IOException {
        byte[] out = new byte[len];
        if (len > 0) {
            raf.seek(offset);
            raf.readFully(out, 0, len);
        }
        return out;
    }

    private static String decodeUtf8Strict(byte[] raw) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid UTF-8 in .clot SECT_MOD_TABLE", e);
        }
    }
}