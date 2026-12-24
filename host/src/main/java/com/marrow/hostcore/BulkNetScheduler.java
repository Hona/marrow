package com.marrow.hostcore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Pure {@code java.base} scheduler, wire codec, reassembler, and operator policy engine for
 * Marrow's optional {@code marrow:bulk} ({@code MBL1}) channel and {@code MBN1} off-heap
 * sideband rings ({@code marrow.bulk_net_tx_ring} / {@code marrow.bulk_net_rx_ring}).
 *
 * <p>One instance manages a single logical side ({@link #SIDE_SERVER} or {@link #SIDE_CLIENT}) so
 * an integrated server / LAN host keeps server and local-client queues, subscriptions, and
 * reassembly buffers strictly isolated.
 *
 * <p>All {@code *_kbps} operator properties are in KiB/s ({@code 1024} bytes/s), and all
 * {@code *_bps} fields in {@code BulkPolicy} and {@code NetLinkStats} are in bytes/s.
 *
 * <p><b>Policy enforcement:</b> {@code marrow.net.bulk.*} properties (including
 * {@code marrow.net.bulk.mod.<id>.enabled} and {@code marrow.net.bulk.mod.<id>.player_kbps}) are
 * hard-enforced by the host. Because bulk payloads are opaque bytes, spatial privacy settings
 * under {@code marrow.share.*} are a canonical <em>cooperative</em> check exposed to server mods
 * via {@code Net.share_allowed}; {@code marrow.net.bulk.mod.<id>.enabled=false} is the hard
 * per-mod kill-switch.
 */
public final class BulkNetScheduler {

    /** Optional custom-payload channel name carrying {@code MBL1} frames. */
    public static final String CHANNEL = "marrow:bulk";
    /** Canonical {@code xxh64("marrow:bulk", 0)} reserved channel hash (blocked on {@code Net.send_*}). */
    public static final long CHANNEL_HASH = Xxh64.hash(CHANNEL);

    /** Little-endian FourCC {@code "MBL1"} for wire frames on {@value #CHANNEL}. */
    public static final int MBL1_MAGIC = 0x314C_424D;
    /** Current {@code MBL1} wire format version. */
    public static final int MBL1_VERSION = 1;
    /** Common {@code MBL1} header size in bytes. */
    public static final int MBL1_HDR_BYTES = 8;
    /** {@code MBL1} {@code HELLO} fixed header size in bytes. */
    public static final int MBL1_HELLO_HDR_BYTES = 12;
    /** {@code MBL1} {@code POLICY} exact frame size in bytes. */
    public static final int MBL1_POLICY_BYTES = 40;
    /** {@code MBL1} {@code DATA} fixed header size in bytes. */
    public static final int MBL1_DATA_HDR_BYTES = 40;
    /** {@code MBL1} {@code CANCEL} exact frame size in bytes. */
    public static final int MBL1_CANCEL_BYTES = 16;

    /** {@code MBL1} wire opcodes. */
    public static final int MBL1_OP_HELLO = 1;
    public static final int MBL1_OP_POLICY = 2;
    public static final int MBL1_OP_DATA = 3;
    public static final int MBL1_OP_CANCEL = 4;

    /** {@code MBL1_OP_HELLO} flags. */
    public static final int HELLO_FLAG_RESET = 1;
    public static final int HELLO_FLAG_REMOVE = 2;

    /** {@code MBL1_OP_CANCEL} flag: receiver is asking the sender to abort an outbound stream. */
    public static final int CANCEL_FLAG_RECEIVER = 1;

    /** Little-endian FourCC {@code "MBN1"} for off-heap {@code bulk_net_{tx,rx}_ring} records. */
    public static final int MBN1_MAGIC = 0x314E_424D;
    /** Current {@code MBN1} sideband format version. */
    public static final int MBN1_VERSION = 1;
    /** Common {@code MBN1} header size in bytes. */
    public static final int MBN1_HDR_BYTES = 8;

    /** Logical side tags used in {@code MBN1} headers. */
    public static final int SIDE_CLIENT = 0;
    public static final int SIDE_SERVER = 1;
    public static final int SIDE_BOTH = 2;

    /** {@code MBN1} TX opcodes (native runtime to JVM host). */
    public static final int MBN1_TX_SUBSCRIBE = 1;
    public static final int MBN1_TX_SEND = 2;
    public static final int MBN1_TX_CANCEL = 3;
    public static final int MBN1_TX_MOD_RESET = 4;
    public static final int MBN1_TX_RESET_ALL = 5;

    /** {@code MBN1} RX opcodes (JVM host to native runtime). */
    public static final int MBN1_RX_EVENT = 1;
    public static final int MBN1_RX_DATA = 2;
    public static final int MBN1_RX_POLICY = 3;
    public static final int MBN1_RX_SHARE_RULES = 4;
    public static final int MBN1_RX_PEER_SUBS = 5;
    public static final int MBN1_RX_LINK_STATS = 6;
    public static final int MBN1_RX_PLAYER_POS = 7;
    public static final int MBN1_RX_PEER_REMOVE = 8;
    public static final int MBN1_RX_RESET = 9;

    /** {@code BulkEvent.kind} values. */
    public static final int EVENT_RX_READY = 0;
    public static final int EVENT_TX_DONE = 1;

    /** {@code BulkEvent.status} values. */
    public static final int STATUS_OK = 0;
    public static final int STATUS_CANCELLED = 1;
    public static final int STATUS_PEER_MISSING = 2;
    public static final int STATUS_POLICY_DENIED = 3;
    public static final int STATUS_OVER_LIMIT = 4;
    public static final int STATUS_DISCONNECTED = 5;

    /** {@code Net.bulk_send_*} flags. */
    public static final int BULK_FLAG_CANCEL_ON_DIM = 1;
    public static final int BULK_FLAG_VALID_MASK = BULK_FLAG_CANCEL_ON_DIM;

    /** {@code NetLinkStats.flags} bits. */
    public static final int LINK_FLAG_WRITABLE = 1;
    public static final int LINK_FLAG_MEMORY_LOCAL = 2;
    public static final int LINK_FLAG_BULK_PEER = 4;

    /** {@code BulkPolicy.flags} bits. */
    public static final int POLICY_FLAG_BULK_ENABLED = 1;
    public static final int POLICY_FLAG_SHARE_ENABLED = 2;

    /** Client-side peer identifier representing the connected server. */
    public static final int SERVER_PEER_ID = 0;

    /** Maximum S2C bulk message payload size ({@code 4 MiB}). */
    public static final int S2C_MAX_MSG_BYTES = 4 * 1024 * 1024;
    /** Maximum C2S bulk message payload size ({@code 256 KiB}). */
    public static final int C2S_MAX_MSG_BYTES = 256 * 1024;
    /** Maximum S2C fragment payload size ({@code 32 KiB}). */
    public static final int S2C_FRAG_BYTES = 32 * 1024;
    /** Maximum C2S fragment payload size ({@code 16 KiB}; frame is 16,424 B &lt; 32,767 B). */
    public static final int C2S_FRAG_BYTES = 16 * 1024;
    /** Minimum partial fragment size when constrained by token bucket or watermark headroom. */
    public static final int MIN_PARTIAL_FRAG_BYTES = 1024;
    /** Minimum Netty {@code bytesBeforeUnwritable()} headroom strictly required before sending. */
    public static final long MIN_WRITABLE_HEADROOM_BYTES = 16L * 1024L;

    /** Default per-player S2C rate limit in KiB/s ({@code 2048} = 2 MiB/s). */
    public static final int DEFAULT_PLAYER_KBPS = 2048;
    /** Default global server S2C rate limit in KiB/s ({@code 16384} = 16 MiB/s). */
    public static final int DEFAULT_SERVER_KBPS = 16384;
    /** Default per-player C2S rate limit in KiB/s ({@code 256} = 256 KiB/s). */
    public static final int DEFAULT_C2S_KBPS = 256;
    /** Maximum configurable KiB/s so {@code kbps * 1024} fits in an unsigned 32-bit integer. */
    public static final long MAX_KBPS = 0xFFFF_FFFFL / 1024L;
    /** Per-player outbound queue cap in bytes ({@code 8192 KiB} = 8 MiB). */
    public static final long DEFAULT_PLAYER_QUEUE_BYTES = 8192L * 1024L;
    /** Maximum queued outbound streams per peer (guards against 0-byte stream floods). */
    public static final int MAX_QUEUED_STREAMS_PER_PEER = 4096;

    /** Hard C2S flood-defense limits per player. */
    public static final int C2S_MAX_STREAMS = 8;
    public static final int C2S_MAX_REASSEMBLY_BYTES = 512 * 1024;
    public static final int C2S_MAX_MSG_KB = 256;
    public static final int MAX_C2S_HELLO_PER_SEC = 64;

    /** Defensive S2C reassembly bounds on the client. */
    public static final int S2C_MAX_STREAMS = 64;
    public static final int S2C_MAX_REASSEMBLY_BYTES = 16 * 1024 * 1024;

    /** Stale in-flight reassembly stream timeout ({@code 30 s}). */
    public static final long STALE_STREAM_TIMEOUT_NANOS = 30_000_000_000L;

    /** Subscription bounds per peer. */
    public static final int MAX_SUBS_PER_MOD = 256;
    public static final int MAX_SUBS_PER_PEER = 4096;
    /** Maximum subscription entries packed into a single {@code MBL1_OP_HELLO} frame (12,300 B). */
    public static final int MAX_HELLO_ENTRIES_PER_FRAME = 1024;

    /** MSPT guard thresholds in milliseconds (20 TPS = 50 ms). */
    public static final double MSPT_HALVE_MS = 45.0;
    public static final double MSPT_PAUSE_MS = 55.0;

    /** High per-tick cap for in-memory integrated-server connections ({@code 4 MiB/tick}). */
    public static final long MEMORY_LOCAL_TICK_BYTES = 4L * 1024L * 1024L;
    /** Advertised high rate limit for in-memory connections ({@code 80 MiB/s}). */
    public static final long MEMORY_LOCAL_LIMIT_BPS = MEMORY_LOCAL_TICK_BYTES * 20L;

    /** Default cooperative {@code marrow.share.max_radius_chunks} (Chebyshev chunk distance). */
    public static final int DEFAULT_MAX_SHARE_RADIUS_CHUNKS = 256;

    /** Free-space reserve kept in {@code marrow.bulk_net_rx_ring} for small control records. */
    public static final long RX_RING_CONTROL_RESERVE_BYTES = 64L * 1024L;
    /** Maximum single {@code MBN1} TX record length accepted from {@code bulk_net_tx_ring}. */
    public static final int MAX_MBN1_TX_RECORD_BYTES = 40 + S2C_MAX_MSG_BYTES;
    /** Maximum buffered bytes waiting to enter {@code bulk_net_rx_ring}. */
    public static final long MAX_PENDING_RX_DATA_BYTES = 16L * 1024L * 1024L;
    /** Maximum buffered control records waiting to enter {@code bulk_net_rx_ring}. */
    public static final int MAX_PENDING_RX_CONTROL = 8192;
    /** Maximum pending outbound {@code MBL1_OP_CANCEL} frames queued per peer. */
    public static final int MAX_PENDING_CANCELS_PER_PEER = 512;

    /** Starting bit for host-assigned RX IDs so they never collide with native TX IDs. */
    public static final long RX_ID_BASE = 1L << 62;

    /** Operator system property names. */
    public static final String PROP_ENABLED = "marrow.net.bulk.enabled";
    public static final String PROP_PLAYER_KBPS = "marrow.net.bulk.player_kbps";
    public static final String PROP_SERVER_KBPS = "marrow.net.bulk.server_kbps";
    public static final String PROP_C2S_KBPS = "marrow.net.bulk.c2s_kbps";
    public static final String PROP_MOD_PREFIX = "marrow.net.bulk.mod.";
    public static final String PROP_SHARE_ENABLED = "marrow.share.enabled";
    public static final String PROP_SHARE_MAX_RADIUS = "marrow.share.max_radius_chunks";
    public static final String PROP_SHARE_DENIED_DIMS = "marrow.share.denied_dims";
    public static final String PROP_SHARE_DENIED_RECTS = "marrow.share.denied_rects";

    private static final long NANOS_PER_SEC = 1_000_000_000L;
    private static final long MAX_REFILL_NANOS = NANOS_PER_SEC;
    private static final long RATE_WINDOW_NANOS = NANOS_PER_SEC;
    private static final int RECENT_FINISHED_CAP = 64;
    private static final long U32_MAX = 0xFFFF_FFFFL;

    /** Result of validating and processing one inbound {@code MBL1} wire frame. */
    public enum InboundResult {
        ACCEPTED,
        REJECTED_MALFORMED,
        REJECTED_POLICY,
        REJECTED_UNSUBSCRIBED,
        REJECTED_RATE_LIMIT,
        REJECTED_LIMIT,
        REJECTED_DUPLICATE,
        REJECTED_SEQUENCE,
        REJECTED_UNKNOWN_PEER
    }

    /** Subscription key pairing a mod's {@code xxh64(mod_id, 0)} with its 32-bit bulk channel. */
    public record SubKey(long modIdHash, int channel) {}

    /** Per-mod operator override parsed from {@code marrow.net.bulk.mod.<id>.*}. */
    public record ModPolicy(String modId, long modIdHash, boolean enabled, boolean hasPlayerBps, long playerBps) {}

    /** Inclusive chunk-coordinate rectangle denied by {@code marrow.share.denied_rects}. */
    public record DeniedRect(boolean allDims, int dim, int minCx, int minCz, int maxCx, int maxCz) {
        public DeniedRect {
            if (minCx > maxCx) {
                int t = minCx;
                minCx = maxCx;
                maxCx = t;
            }
            if (minCz > maxCz) {
                int t = minCz;
                minCz = maxCz;
                maxCz = t;
            }
        }

        /** Returns {@code true} when chunk {@code (dim, cx, cz)} lies inside this rectangle. */
        public boolean contains(int d, int cx, int cz) {
            return (allDims || this.dim == d)
                && cx >= minCx && cx <= maxCx
                && cz >= minCz && cz <= maxCz;
        }
    }

    /** Snapshot of a peer's underlying transport writability. */
    public record LinkState(boolean connected, boolean writable, long bytesBeforeUnwritable, boolean memoryLocal) {
        public static final LinkState DISCONNECTED = new LinkState(false, false, 0L, false);
    }

    /** Snapshot matching SDK {@code NetLinkStats} (32 B LE). */
    public record LinkStats(
        long queuedBytes,
        long bytesBeforeUnwritable,
        long rateBps,
        long limitBps,
        int activeStreams,
        int flags
    ) {}

    /** Callback querying live transport state for {@code peerId}. */
    @FunctionalInterface
    public interface LinkProbe {
        LinkState probe(int peerId);
    }

    /** Callback transmitting one already-framed {@code MBL1} payload to {@code peerId}. */
    @FunctionalInterface
    public interface FrameSender {
        boolean send(int peerId, byte[] frame);
    }

    /** Sink writing encoded {@code MBN1} records into {@code marrow.bulk_net_rx_ring}. */
    public interface RxSink {
        boolean pushControl(byte[] record);
        boolean pushData(byte[] record);
    }

    /** Immutable operator policy (hard {@code marrow.net.bulk.*} + cooperative {@code marrow.share.*}). */
    public static final class Policy {
        public final boolean bulkEnabled;
        public final boolean shareEnabled;
        public final long playerBps;
        public final long serverBps;
        public final long c2sBps;
        public final int maxS2cBytes;
        public final int maxC2sBytes;
        public final int maxShareRadiusChunks;
        public final Map<Long, ModPolicy> modPolicies;
        public final int[] deniedDims;
        public final List<DeniedRect> deniedRects;

        public Policy(
            boolean bulkEnabled,
            boolean shareEnabled,
            long playerBps,
            long serverBps,
            long c2sBps,
            int maxS2cBytes,
            int maxC2sBytes,
            int maxShareRadiusChunks,
            Map<Long, ModPolicy> modPolicies,
            int[] deniedDims,
            List<DeniedRect> deniedRects
        ) {
            this.bulkEnabled = bulkEnabled;
            this.shareEnabled = shareEnabled;
            this.playerBps = Math.clamp(playerBps, 0L, U32_MAX);
            this.serverBps = Math.clamp(serverBps, 0L, U32_MAX);
            this.c2sBps = Math.clamp(c2sBps, 0L, U32_MAX);
            this.maxS2cBytes = Math.clamp(maxS2cBytes, 0, S2C_MAX_MSG_BYTES);
            this.maxC2sBytes = Math.clamp(maxC2sBytes, 0, C2S_MAX_MSG_BYTES);
            this.maxShareRadiusChunks = Math.max(0, maxShareRadiusChunks);
            this.modPolicies = modPolicies == null || modPolicies.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(modPolicies));
            this.deniedDims = deniedDims == null ? new int[0] : deniedDims.clone();
            this.deniedRects = deniedRects == null || deniedRects.isEmpty()
                ? Collections.emptyList()
                : List.copyOf(deniedRects);
        }

        /** Returns the default operator policy. */
        public static Policy defaults() {
            return new Policy(
                true,
                true,
                (long) DEFAULT_PLAYER_KBPS * 1024L,
                (long) DEFAULT_SERVER_KBPS * 1024L,
                (long) DEFAULT_C2S_KBPS * 1024L,
                S2C_MAX_MSG_BYTES,
                C2S_MAX_MSG_BYTES,
                DEFAULT_MAX_SHARE_RADIUS_CHUNKS,
                Collections.emptyMap(),
                new int[0],
                Collections.emptyList()
            );
        }

        /** Returns {@code BulkPolicy.flags}. */
        public int flags() {
            int f = 0;
            if (bulkEnabled) {
                f |= POLICY_FLAG_BULK_ENABLED;
            }
            if (shareEnabled) {
                f |= POLICY_FLAG_SHARE_ENABLED;
            }
            return f;
        }

        /** Returns {@code true} when {@code modIdHash} is not disabled by {@code mod.<id>.enabled=false}. */
        public boolean isModEnabled(long modIdHash) {
            ModPolicy mp = modPolicies.get(Long.valueOf(modIdHash));
            return mp == null || mp.enabled();
        }

        /** Returns the effective per-player S2C rate limit in bytes/s for {@code modIdHash}. */
        public long effectiveModPlayerBps(long modIdHash) {
            ModPolicy mp = modPolicies.get(Long.valueOf(modIdHash));
            if (mp == null) {
                return playerBps;
            }
            if (!mp.enabled()) {
                return 0L;
            }
            return mp.hasPlayerBps() ? Math.min(playerBps, mp.playerBps()) : playerBps;
        }

        /** Returns {@code true} when {@code modIdHash} has an explicit per-mod rate override. */
        public boolean hasModRateOverride(long modIdHash) {
            ModPolicy mp = modPolicies.get(Long.valueOf(modIdHash));
            return mp != null && mp.hasPlayerBps();
        }

        /**
         * Evaluates the cooperative {@code marrow.share.*} policy for a player currently at
         * {@code (playerDim, playerCx, playerCz)} requesting chunk {@code (dim, cx, cz)}.
         */
        public boolean isShareAllowed(int playerDim, int playerCx, int playerCz, int dim, int cx, int cz) {
            if (!shareEnabled || playerDim != dim) {
                return false;
            }
            long dx = Math.abs((long) cx - (long) playerCx);
            long dz = Math.abs((long) cz - (long) playerCz);
            if (dx > (long) maxShareRadiusChunks || dz > (long) maxShareRadiusChunks) {
                return false;
            }
            for (int d : deniedDims) {
                if (d == dim) {
                    return false;
                }
            }
            for (int i = 0; i < deniedRects.size(); i++) {
                if (deniedRects.get(i).contains(dim, cx, cz)) {
                    return false;
                }
            }
            return true;
        }

        /** Parses {@code marrow.net.bulk.*} and {@code marrow.share.*} from {@code props}. */
        public static Policy fromProperties(Properties props, Consumer<String> warn) {
            if (props == null) {
                return defaults();
            }
            boolean bulkEnabled = parseBool(props, PROP_ENABLED, true, warn);
            boolean shareEnabled = parseBool(props, PROP_SHARE_ENABLED, true, warn);
            long playerBps = parseKbps(props, PROP_PLAYER_KBPS, DEFAULT_PLAYER_KBPS, warn) * 1024L;
            long serverBps = parseKbps(props, PROP_SERVER_KBPS, DEFAULT_SERVER_KBPS, warn) * 1024L;
            long c2sBps = parseKbps(props, PROP_C2S_KBPS, DEFAULT_C2S_KBPS, warn) * 1024L;
            int maxRadius = parseNonNegInt(props, PROP_SHARE_MAX_RADIUS, DEFAULT_MAX_SHARE_RADIUS_CHUNKS, warn);
            int[] deniedDims = parseDeniedDims(props.getProperty(PROP_SHARE_DENIED_DIMS), warn);
            List<DeniedRect> deniedRects = parseDeniedRects(props.getProperty(PROP_SHARE_DENIED_RECTS), warn);

            Map<String, Boolean> modEn = new HashMap<>();
            Map<String, Long> modRate = new HashMap<>();
            List<String> names = new ArrayList<>(props.stringPropertyNames());
            Collections.sort(names);
            for (String name : names) {
                if (!name.startsWith(PROP_MOD_PREFIX)) {
                    continue;
                }
                if (name.endsWith(".enabled")) {
                    String id = name.substring(PROP_MOD_PREFIX.length(), name.length() - ".enabled".length());
                    if (isValidModId(id)) {
                        modEn.put(id, Boolean.valueOf(parseBool(props, name, true, warn)));
                    }
                } else if (name.endsWith(".player_kbps")) {
                    String id = name.substring(PROP_MOD_PREFIX.length(), name.length() - ".player_kbps".length());
                    if (isValidModId(id)) {
                        modRate.put(id, Long.valueOf(parseKbps(props, name, DEFAULT_PLAYER_KBPS, warn) * 1024L));
                    }
                }
            }
            Set<String> modIds = new LinkedHashSet<>();
            List<String> sortedIds = new ArrayList<>();
            modIds.addAll(modEn.keySet());
            modIds.addAll(modRate.keySet());
            sortedIds.addAll(modIds);
            Collections.sort(sortedIds);
            Map<Long, ModPolicy> mods = new LinkedHashMap<>();
            for (String id : sortedIds) {
                long h = Xxh64.hash(id);
                boolean en = modEn.getOrDefault(id, Boolean.TRUE).booleanValue();
                Long rate = modRate.get(id);
                mods.put(Long.valueOf(h), new ModPolicy(id, h, en, rate != null, rate != null ? rate.longValue() : 0L));
            }
            return new Policy(
                bulkEnabled,
                shareEnabled,
                playerBps,
                serverBps,
                c2sBps,
                S2C_MAX_MSG_BYTES,
                C2S_MAX_MSG_BYTES,
                maxRadius,
                mods,
                deniedDims,
                deniedRects
            );
        }

        private static boolean parseBool(Properties props, String key, boolean def, Consumer<String> warn) {
            String raw = props.getProperty(key);
            if (raw == null) {
                return def;
            }
            String v = raw.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(v) || "1".equals(v)) {
                return true;
            }
            if ("false".equals(v) || "0".equals(v)) {
                return false;
            }
            emitWarn(warn, "Invalid boolean for " + key + "='" + raw + "'; using " + def);
            return def;
        }

        private static long parseKbps(Properties props, String key, int def, Consumer<String> warn) {
            String raw = props.getProperty(key);
            if (raw == null) {
                return def;
            }
            String v = raw.trim();
            try {
                long parsed = Long.parseLong(v);
                if (parsed < 0L) {
                    emitWarn(warn, "Negative value for " + key + "='" + raw + "'; clamping to 0");
                    return 0L;
                }
                if (parsed > MAX_KBPS) {
                    emitWarn(warn, "Value for " + key + "='" + raw + "' exceeds " + MAX_KBPS + "; clamping");
                    return MAX_KBPS;
                }
                return parsed;
            } catch (NumberFormatException ex) {
                emitWarn(warn, "Invalid integer for " + key + "='" + raw + "'; using " + def);
                return def;
            }
        }

        private static int parseNonNegInt(Properties props, String key, int def, Consumer<String> warn) {
            String raw = props.getProperty(key);
            if (raw == null) {
                return def;
            }
            try {
                long parsed = Long.parseLong(raw.trim());
                if (parsed < 0L) {
                    emitWarn(warn, "Negative value for " + key + "='" + raw + "'; clamping to 0");
                    return 0;
                }
                return (int) Math.min(parsed, (long) Integer.MAX_VALUE);
            } catch (NumberFormatException ex) {
                emitWarn(warn, "Invalid integer for " + key + "='" + raw + "'; using " + def);
                return def;
            }
        }

        private static int[] parseDeniedDims(String raw, Consumer<String> warn) {
            if (raw == null || raw.isBlank()) {
                return new int[0];
            }
            LinkedHashSet<Integer> set = new LinkedHashSet<>();
            for (String part : raw.split("[,;]")) {
                String tok = part.trim();
                if (tok.isEmpty()) {
                    continue;
                }
                Integer dim = parseDimToken(tok);
                if (dim == null) {
                    emitWarn(warn, "Ignoring invalid dimension '" + tok + "' in " + PROP_SHARE_DENIED_DIMS);
                } else {
                    set.add(dim);
                }
            }
            int[] out = new int[set.size()];
            int i = 0;
            for (Integer d : set) {
                out[i++] = d.intValue();
            }
            return out;
        }

        private static List<DeniedRect> parseDeniedRects(String raw, Consumer<String> warn) {
            if (raw == null || raw.isBlank()) {
                return Collections.emptyList();
            }
            List<DeniedRect> out = new ArrayList<>();
            for (String entry : raw.split(";")) {
                String tok = entry.trim();
                if (tok.isEmpty()) {
                    continue;
                }
                int colon = tok.lastIndexOf(':');
                if (colon <= 0 || colon >= tok.length() - 1) {
                    emitWarn(warn, "Ignoring invalid rect '" + tok + "' in " + PROP_SHARE_DENIED_RECTS
                        + " (expected dim:minCx,minCz,maxCx,maxCz)");
                    continue;
                }
                String dimTok = tok.substring(0, colon).trim();
                String coordsTok = tok.substring(colon + 1).trim();
                boolean allDims = "*".equals(dimTok);
                Integer dim = allDims ? Integer.valueOf(0) : parseDimToken(dimTok);
                String[] parts = coordsTok.split(",");
                if (dim == null || parts.length != 4) {
                    emitWarn(warn, "Ignoring invalid rect '" + tok + "' in " + PROP_SHARE_DENIED_RECTS
                        + " (expected dim:minCx,minCz,maxCx,maxCz)");
                    continue;
                }
                try {
                    int minCx = Integer.parseInt(parts[0].trim());
                    int minCz = Integer.parseInt(parts[1].trim());
                    int maxCx = Integer.parseInt(parts[2].trim());
                    int maxCz = Integer.parseInt(parts[3].trim());
                    out.add(new DeniedRect(allDims, dim.intValue(), minCx, minCz, maxCx, maxCz));
                } catch (NumberFormatException ex) {
                    emitWarn(warn, "Ignoring invalid rect coordinates '" + tok + "' in " + PROP_SHARE_DENIED_RECTS);
                }
            }
            return out;
        }

        /** Parses an integer dimension ID or canonical dimension name matching {@code Mc264Adapter.dimensionId}. */
        static Integer parseDimToken(String tok) {
            if (tok == null || tok.isEmpty()) {
                return null;
            }
            if ("overworld".equals(tok) || "minecraft:overworld".equals(tok)) {
                return Integer.valueOf(0);
            }
            if ("nether".equals(tok) || "the_nether".equals(tok) || "minecraft:the_nether".equals(tok)) {
                return Integer.valueOf(-1);
            }
            if ("end".equals(tok) || "the_end".equals(tok) || "minecraft:the_end".equals(tok)) {
                return Integer.valueOf(1);
            }
            if (tok.indexOf(':') > 0) {
                if (!McntDefs.isValidChannelId(tok)) {
                    return null;
                }
                return Integer.valueOf(WorldIdentity.dimensionIdForKey(tok));
            }
            try {
                return Integer.valueOf(Integer.parseInt(tok));
            } catch (NumberFormatException ex) {
                return null;
            }
        }

        private static void emitWarn(Consumer<String> warn, String msg) {
            if (warn != null) {
                warn.accept(msg);
            }
        }
    }

    /** Returns {@code true} when {@code name} is a recognized {@code marrow.net.bulk.*} or {@code marrow.share.*} key. */
    public static boolean isKnownProperty(String name) {
        if (name == null) {
            return false;
        }
        switch (name) {
            case PROP_ENABLED:
            case PROP_PLAYER_KBPS:
            case PROP_SERVER_KBPS:
            case PROP_C2S_KBPS:
            case PROP_SHARE_ENABLED:
            case PROP_SHARE_MAX_RADIUS:
            case PROP_SHARE_DENIED_DIMS:
            case PROP_SHARE_DENIED_RECTS:
                return true;
            default:
                break;
        }
        if (name.startsWith(PROP_MOD_PREFIX)) {
            if (name.endsWith(".enabled")) {
                return isValidModId(name.substring(PROP_MOD_PREFIX.length(), name.length() - ".enabled".length()));
            }
            if (name.endsWith(".player_kbps")) {
                return isValidModId(name.substring(PROP_MOD_PREFIX.length(), name.length() - ".player_kbps".length()));
            }
        }
        return false;
    }

    private static boolean isValidModId(String id) {
        if (id == null || id.isEmpty() || id.length() > 128) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == ':';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Byte-granularity token bucket with exact sub-byte nanosecond remainder accounting. */
    static final class TokenBucket {
        private long rateBps;
        private long capacity;
        private long tokens;
        private long remNanos;
        private long lastNanos;
        private boolean initialized;
        private final boolean startFull;

        TokenBucket(long rateBps, boolean startFull) {
            this.startFull = startFull;
            configure(rateBps);
        }

        void configure(long newRateBps) {
            long r = Math.max(0L, newRateBps);
            this.rateBps = r;
            this.capacity = r;
            if (this.tokens > this.capacity) {
                this.tokens = this.capacity;
                this.remNanos = 0L;
            }
        }

        void refill(long nowNanos) {
            if (!initialized) {
                initialized = true;
                lastNanos = nowNanos;
                tokens = startFull ? capacity : Math.min(capacity, rateBps / 20L);
                remNanos = 0L;
                return;
            }
            long elapsed = nowNanos - lastNanos;
            if (elapsed <= 0L) {
                return;
            }
            lastNanos = nowNanos;
            if (rateBps <= 0L || capacity <= 0L) {
                tokens = 0L;
                remNanos = 0L;
                return;
            }
            if (elapsed > MAX_REFILL_NANOS) {
                elapsed = MAX_REFILL_NANOS;
            }
            // rateBps <= 2^32 - 1 and elapsed <= 10^9, so rateBps * elapsed <= 4.3e18 < Long.MAX_VALUE.
            long numer = rateBps * elapsed + remNanos;
            long add = numer / NANOS_PER_SEC;
            remNanos = numer % NANOS_PER_SEC;
            if (add > 0L) {
                long room = capacity - tokens;
                if (add >= room) {
                    tokens = capacity;
                    remNanos = 0L;
                } else {
                    tokens += add;
                }
            }
        }

        long available() {
            return tokens;
        }

        boolean tryConsume(long amount) {
            if (amount <= 0L) {
                return true;
            }
            if (tokens < amount) {
                return false;
            }
            tokens -= amount;
            return true;
        }

        void consume(long amount) {
            if (amount <= 0L) {
                return;
            }
            tokens = amount >= tokens ? 0L : tokens - amount;
        }
    }

    private static final class TxStream {
        final long id;
        final long modIdHash;
        final int peerId;
        final int channel;
        final int priority; // 0 (highest) .. 255 (lowest)
        final int flags;
        final long enqueueSeq;
        final byte[] data;
        int sentBytes;
        boolean started;

        TxStream(long id, long modIdHash, int peerId, int channel, int priority, int flags, long enqueueSeq, byte[] data) {
            this.id = id;
            this.modIdHash = modIdHash;
            this.peerId = peerId;
            this.channel = channel;
            this.priority = priority & 0xFF;
            this.flags = flags;
            this.enqueueSeq = enqueueSeq;
            this.data = data;
        }

        int remaining() {
            return data.length - sentBytes;
        }
    }

    private static final class RxStream {
        final long modIdHash;
        final int channel;
        final int totalLen;
        final byte[] buf;
        int received;
        long lastNanos;

        RxStream(long modIdHash, int channel, int totalLen, long nowNanos) {
            this.modIdHash = modIdHash;
            this.channel = channel;
            this.totalLen = totalLen;
            this.buf = new byte[totalLen];
            this.lastNanos = nowNanos;
        }
    }

    private static final class PeerState {
        final int peerId;
        boolean marrowPeer;
        boolean bulkPeer;
        boolean helloDirty;
        boolean policyDirty;
        boolean sentInitialPolicy;
        boolean lastMemoryLocal;
        boolean hasDim;
        int dim;
        boolean hasPos;
        int cx;
        int cz;

        final LinkedHashSet<SubKey> remoteSubs = new LinkedHashSet<>();
        final HashMap<Long, Integer> remoteSubCountByMod = new HashMap<>();

        final LinkedHashMap<Long, ArrayList<TxStream>> modQueues = new LinkedHashMap<>();
        final ArrayList<Long> modOrder = new ArrayList<>();
        final HashMap<Long, TokenBucket> modBuckets = new HashMap<>();
        int modRrCursor;
        long queuedBytes;
        int activeStreams;
        int startedStreams;

        final TokenBucket txBucket;
        final TokenBucket c2sInBucket;
        long helloWindowStartNanos;
        int helloWindowCount;

        final HashMap<Long, RxStream> rxStreams = new HashMap<>();
        long rxReassemblyBytes;
        final long[] recentFinished = new long[RECENT_FINISHED_CAP];
        int recentFinishedPos;

        final ArrayDeque<byte[]> pendingCancels = new ArrayDeque<>();

        long rateWindowStartNanos;
        long rateWindowBytes;
        long measuredRateBps;
        LinkStats lastPublishedStats;

        // Per-tick scratch (only touched inside synchronized drainTick).
        long tickStartHeadroom;
        long tickSentBytes;
        long tickBudgetRemaining;
        boolean tickMemoryLocal;
        boolean tickEligible;

        PeerState(int peerId, long txRateBps, long c2sInRateBps) {
            this.peerId = peerId;
            this.txBucket = new TokenBucket(txRateBps, false);
            this.c2sInBucket = new TokenBucket(c2sInRateBps, true);
        }

        void markRecentlyFinished(long streamId) {
            recentFinished[recentFinishedPos] = streamId;
            recentFinishedPos = (recentFinishedPos + 1) & (RECENT_FINISHED_CAP - 1);
        }

        boolean wasRecentlyFinished(long streamId) {
            if (streamId == 0L) {
                return false;
            }
            for (long v : recentFinished) {
                if (v == streamId) {
                    return true;
                }
            }
            return false;
        }

        void queueCancel(long streamId, boolean receiverCancel) {
            if (pendingCancels.size() >= MAX_PENDING_CANCELS_PER_PEER) {
                pendingCancels.pollFirst();
            }
            pendingCancels.addLast(encodeCancel(streamId, receiverCancel));
        }

        void recordSentBytes(long bytes, long nowNanos) {
            rollRateWindow(nowNanos);
            rateWindowBytes += bytes;
        }

        void rollRateWindow(long nowNanos) {
            if (rateWindowStartNanos == 0L) {
                rateWindowStartNanos = nowNanos;
                return;
            }
            long elapsed = nowNanos - rateWindowStartNanos;
            if (elapsed >= RATE_WINDOW_NANOS) {
                long instant = elapsed >= 2L * RATE_WINDOW_NANOS && rateWindowBytes == 0L
                    ? 0L
                    : (long) (((double) rateWindowBytes * (double) NANOS_PER_SEC) / (double) elapsed);
                measuredRateBps = Math.clamp(instant, 0L, U32_MAX);
                rateWindowBytes = 0L;
                rateWindowStartNanos = nowNanos;
            }
        }

        long currentRateBps(long nowNanos) {
            rollRateWindow(nowNanos);
            if (measuredRateBps == 0L && rateWindowBytes > 0L) {
                long elapsed = Math.max(50_000_000L, nowNanos - rateWindowStartNanos);
                return Math.clamp(
                    (long) (((double) rateWindowBytes * (double) NANOS_PER_SEC) / (double) Math.max(elapsed, RATE_WINDOW_NANOS)),
                    0L,
                    U32_MAX
                );
            }
            return measuredRateBps;
        }
    }

    private final boolean serverSide;
    private final int sideTag;
    private final int maxFragBytes;
    private final int maxInboundStreams;
    private final long maxInboundReassemblyBytes;
    private final int maxStartedOutboundStreams;
    private final long playerQueueCapBytes;

    private Policy policy;
    private final TokenBucket globalTxBucket;
    private final LinkedHashSet<SubKey> localSubs = new LinkedHashSet<>();
    private final HashMap<Long, Integer> localSubCountByMod = new HashMap<>();
    private final LinkedHashMap<Integer, PeerState> peers = new LinkedHashMap<>();
    private final ArrayList<Integer> peerOrder = new ArrayList<>();
    private int peerRrCursor;
    private long nextEnqueueSeq = 1L;
    private long nextRxId = RX_ID_BASE + 1L;

    private final ArrayDeque<byte[]> pendingRxControl = new ArrayDeque<>();
    private final ArrayDeque<byte[]> pendingRxData = new ArrayDeque<>();
    private long pendingRxDataBytes;
    private boolean policyRxDirty = true;
    private long rejectedInboundFrames;
    private long droppedRxControl;
    private long droppedRxData;

    /** Creates a scheduler for either the server side ({@code true}) or client side ({@code false}). */
    public BulkNetScheduler(boolean serverSide, Policy initialPolicy) {
        this.serverSide = serverSide;
        this.sideTag = serverSide ? SIDE_SERVER : SIDE_CLIENT;
        this.maxFragBytes = serverSide ? S2C_FRAG_BYTES : C2S_FRAG_BYTES;
        this.maxInboundStreams = serverSide ? C2S_MAX_STREAMS : S2C_MAX_STREAMS;
        this.maxInboundReassemblyBytes = serverSide ? C2S_MAX_REASSEMBLY_BYTES : S2C_MAX_REASSEMBLY_BYTES;
        this.maxStartedOutboundStreams = serverSide ? S2C_MAX_STREAMS : C2S_MAX_STREAMS;
        this.playerQueueCapBytes = DEFAULT_PLAYER_QUEUE_BYTES;
        this.policy = initialPolicy != null ? initialPolicy : Policy.defaults();
        this.globalTxBucket = new TokenBucket(serverSide ? this.policy.serverBps : this.policy.c2sBps, false);
    }

    public boolean isServerSide() {
        return serverSide;
    }

    public int sideTag() {
        return sideTag;
    }

    public synchronized Policy policy() {
        return policy;
    }

    public synchronized long rejectedInboundFrames() {
        return rejectedInboundFrames;
    }

    public synchronized long droppedRxControl() {
        return droppedRxControl;
    }

    public synchronized long droppedRxData() {
        return droppedRxData;
    }

    public synchronized boolean hasAnyState() {
        return !peers.isEmpty() || !localSubs.isEmpty() || !pendingRxControl.isEmpty() || !pendingRxData.isEmpty();
    }

    public synchronized int localSubscriptionCount() {
        return localSubs.size();
    }

    public synchronized int peerCount() {
        return peers.size();
    }

    public synchronized int peerInFlightRxCount(int peerId) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        return p != null ? p.rxStreams.size() : 0;
    }

    public synchronized long peerInFlightRxBytes(int peerId) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        return p != null ? p.rxReassemblyBytes : 0L;
    }

    public synchronized long peerQueuedTxBytes(int peerId) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        return p != null ? p.queuedBytes : 0L;
    }

    public synchronized boolean peerHasChannel(int peerId, long modIdHash, int channel) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        return p != null && p.remoteSubs.contains(new SubKey(modIdHash, channel));
    }

    public synchronized boolean isBulkPeer(int peerId) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        return p != null && p.bulkPeer;
    }

    /** Marks {@code MBN1_RX_POLICY} (and {@code MBN1_RX_SHARE_RULES} on server) for re-publication. */
    public synchronized void markPolicyRxDirty() {
        this.policyRxDirty = true;
    }

    /** Updates the active operator policy and marks all connected Marrow peers for a fresh {@code POLICY} frame. */
    public synchronized void setPolicy(Policy next) {
        Objects.requireNonNull(next, "next");
        this.policy = next;
        this.globalTxBucket.configure(serverSide ? next.serverBps : next.c2sBps);
        this.policyRxDirty = true;
        for (PeerState p : peers.values()) {
            p.txBucket.configure(serverSide ? next.playerBps : next.c2sBps);
            p.c2sInBucket.configure(next.c2sBps);
            for (Map.Entry<Long, TokenBucket> e : p.modBuckets.entrySet()) {
                e.getValue().configure(next.effectiveModPlayerBps(e.getKey().longValue()));
            }
            if (serverSide && p.marrowPeer) {
                p.policyDirty = true;
            }
            if (!next.bulkEnabled) {
                cancelAllPeerTx(p, STATUS_POLICY_DENIED, true, true);
                dropAllPeerRx(p, true);
            } else if (serverSide) {
                for (Long modHash : new ArrayList<>(p.modOrder)) {
                    if (!next.isModEnabled(modHash.longValue())) {
                        cancelPeerModTx(p, modHash.longValue(), STATUS_POLICY_DENIED, true, true);
                    }
                }
            }
        }
    }

    /** Marks {@code peerId} as a Marrow-capable peer (after {@code marrow:handshake}) so {@code HELLO}/{@code POLICY} are sent. */
    public synchronized void onMarrowPeerReady(int peerId, boolean memoryLocal) {
        if (serverSide && peerId == 0) {
            return;
        }
        if (!serverSide && peerId != SERVER_PEER_ID) {
            return;
        }
        PeerState p = ensurePeer(peerId);
        p.lastMemoryLocal = memoryLocal;
        if (!p.marrowPeer) {
            p.marrowPeer = true;
            p.helloDirty = true;
            if (serverSide) {
                p.policyDirty = true;
            }
        }
    }

    /**
     * Updates a server player's authoritative {@code (dim, cx, cz)}. Cancels any outbound stream
     * flagged with {@link #BULK_FLAG_CANCEL_ON_DIM} when {@code dim} changes, and queues a
     * delta {@code MBN1_RX_PLAYER_POS} record when the tuple changes.
     */
    public synchronized void updatePlayerPos(int peerId, int dim, int cx, int cz) {
        if (!serverSide || peerId == 0) {
            return;
        }
        PeerState p = ensurePeer(peerId);
        boolean dimChanged = p.hasDim && p.dim != dim;
        boolean posChanged = !p.hasPos || p.dim != dim || p.cx != cx || p.cz != cz;
        p.hasDim = true;
        p.dim = dim;
        p.hasPos = true;
        p.cx = cx;
        p.cz = cz;
        if (dimChanged) {
            cancelPeerOnDimChange(p);
        }
        if (posChanged) {
            enqueueRxControl(encodeMbn1PlayerPos(sideTag, peerId, dim, cx, cz));
        }
    }

    /** Updates a peer's dimension (used on the client for {@link #BULK_FLAG_CANCEL_ON_DIM}). */
    public synchronized void updatePeerDimension(int peerId, int dim) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        if (p == null) {
            return;
        }
        boolean changed = p.hasDim && p.dim != dim;
        p.hasDim = true;
        p.dim = dim;
        if (changed) {
            cancelPeerOnDimChange(p);
        }
    }

    /** Removes any tracked server peers not present in {@code livePeerIds}. */
    public synchronized void pruneMissingPeers(Set<Integer> livePeerIds) {
        if (peers.isEmpty()) {
            return;
        }
        List<Integer> stale = null;
        for (Integer id : peerOrder) {
            if (!livePeerIds.contains(id)) {
                if (stale == null) {
                    stale = new ArrayList<>();
                }
                stale.add(id);
            }
        }
        if (stale != null) {
            for (Integer id : stale) {
                onPeerDisconnect(id.intValue());
            }
        }
    }

    /** Disconnects {@code peerId}, failing queued TX streams with {@link #STATUS_DISCONNECTED}. */
    public synchronized void onPeerDisconnect(int peerId) {
        PeerState p = peers.remove(Integer.valueOf(peerId));
        if (p == null) {
            return;
        }
        peerOrder.remove(Integer.valueOf(peerId));
        if (peerRrCursor >= peerOrder.size()) {
            peerRrCursor = 0;
        }
        cancelAllPeerTx(p, STATUS_DISCONNECTED, false, true);
        dropAllPeerRx(p, false);
        p.pendingCancels.clear();
        enqueueRxControl(encodeMbn1PeerRemove(sideTag, peerId));
    }

    /** Subscribes or unsubscribes local {@code (modIdHash, channel)} and schedules {@code MBL1_OP_HELLO}. */
    public synchronized boolean subscribe(long modIdHash, int channel, boolean accept) {
        if (modIdHash == 0L) {
            return false;
        }
        SubKey key = new SubKey(modIdHash, channel);
        Long modKey = Long.valueOf(modIdHash);
        if (accept) {
            if (localSubs.contains(key)) {
                return true;
            }
            int modCnt = localSubCountByMod.getOrDefault(modKey, Integer.valueOf(0)).intValue();
            if (modCnt >= MAX_SUBS_PER_MOD || localSubs.size() >= MAX_SUBS_PER_PEER) {
                return false;
            }
            localSubs.add(key);
            localSubCountByMod.put(modKey, Integer.valueOf(modCnt + 1));
        } else {
            if (!localSubs.remove(key)) {
                return true;
            }
            int modCnt = localSubCountByMod.getOrDefault(modKey, Integer.valueOf(0)).intValue();
            if (modCnt <= 1) {
                localSubCountByMod.remove(modKey);
            } else {
                localSubCountByMod.put(modKey, Integer.valueOf(modCnt - 1));
            }
            for (PeerState p : peers.values()) {
                dropPeerRxForChannel(p, modIdHash, channel, true);
            }
        }
        for (PeerState p : peers.values()) {
            if (p.marrowPeer) {
                p.helloDirty = true;
            }
        }
        return true;
    }

    /**
     * Enqueues one outbound bulk message. Returns {@link #STATUS_OK} when queued, or a non-zero
     * {@code STATUS_*} code (and enqueues a matching {@code TxDone} {@code MBN1_RX_EVENT}) when
     * rejected.
     */
    public synchronized int enqueueTx(
        long id,
        long modIdHash,
        int peerId,
        int channel,
        int priority,
        int flags,
        byte[] data
    ) {
        if (id == 0L || modIdHash == 0L || data == null) {
            return STATUS_OVER_LIMIT;
        }
        if ((flags & ~BULK_FLAG_VALID_MASK) != 0) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_POLICY_DENIED, data.length);
            return STATUS_POLICY_DENIED;
        }
        if (!policy.bulkEnabled || (serverSide && !policy.isModEnabled(modIdHash))) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_POLICY_DENIED, data.length);
            return STATUS_POLICY_DENIED;
        }
        int maxMsg = serverSide ? policy.maxS2cBytes : policy.maxC2sBytes;
        if (data.length > maxMsg) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_OVER_LIMIT, data.length);
            return STATUS_OVER_LIMIT;
        }
        if (serverSide && peerId == 0) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_PEER_MISSING, data.length);
            return STATUS_PEER_MISSING;
        }
        if (!serverSide && peerId != SERVER_PEER_ID) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_PEER_MISSING, data.length);
            return STATUS_PEER_MISSING;
        }
        PeerState p = peers.get(Integer.valueOf(peerId));
        if (p == null || !p.bulkPeer || !p.remoteSubs.contains(new SubKey(modIdHash, channel))) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_PEER_MISSING, data.length);
            return STATUS_PEER_MISSING;
        }
        if (!p.lastMemoryLocal) {
            long eff = serverSide
                ? Math.min(policy.serverBps, policy.effectiveModPlayerBps(modIdHash))
                : policy.c2sBps;
            if (eff <= 0L) {
                emitTxDone(modIdHash, id, peerId, channel, STATUS_POLICY_DENIED, data.length);
                return STATUS_POLICY_DENIED;
            }
        }
        if (p.queuedBytes + (long) data.length > playerQueueCapBytes
            || p.activeStreams >= MAX_QUEUED_STREAMS_PER_PEER) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_OVER_LIMIT, data.length);
            return STATUS_OVER_LIMIT;
        }
        if (hasActiveTxId(p, id)) {
            emitTxDone(modIdHash, id, peerId, channel, STATUS_OVER_LIMIT, data.length);
            return STATUS_OVER_LIMIT;
        }
        Long modKey = Long.valueOf(modIdHash);
        ArrayList<TxStream> q = p.modQueues.get(modKey);
        if (q == null) {
            q = new ArrayList<>();
            p.modQueues.put(modKey, q);
            p.modOrder.add(modKey);
        }
        q.add(new TxStream(id, modIdHash, peerId, channel, priority, flags, nextEnqueueSeq++, data));
        p.queuedBytes += data.length;
        p.activeStreams++;
        return STATUS_OK;
    }

    /**
     * Cancels outbound stream {@code id} owned by {@code modIdHash}, or all streams for
     * {@code modIdHash} when {@code id == 0}. Returns {@code true} if anything was cancelled.
     */
    public synchronized boolean cancel(long modIdHash, long id) {
        if (modIdHash == 0L) {
            return false;
        }
        boolean any = false;
        if (id == 0L) {
            for (PeerState p : peers.values()) {
                if (cancelPeerModTx(p, modIdHash, STATUS_CANCELLED, true, true) > 0) {
                    any = true;
                }
                if (dropPeerRxForMod(p, modIdHash, true) > 0) {
                    any = true;
                }
            }
            return any;
        }
        Long modKey = Long.valueOf(modIdHash);
        for (PeerState p : peers.values()) {
            ArrayList<TxStream> q = p.modQueues.get(modKey);
            if (q == null) {
                continue;
            }
            for (int i = 0; i < q.size(); i++) {
                TxStream s = q.get(i);
                if (s.id == id) {
                    q.remove(i);
                    onTxRemoved(p, modKey, q, s);
                    if (s.started) {
                        p.queueCancel(s.id, false);
                    }
                    emitTxDone(s.modIdHash, s.id, s.peerId, s.channel, STATUS_CANCELLED, s.data.length);
                    return true;
                }
            }
        }
        return false;
    }

    /** Cancels all TX/RX streams and clears all local subscriptions for {@code modIdHash}. */
    public synchronized void onModReset(long modIdHash) {
        if (modIdHash == 0L) {
            return;
        }
        boolean subsChanged = false;
        Iterator<SubKey> it = localSubs.iterator();
        while (it.hasNext()) {
            if (it.next().modIdHash() == modIdHash) {
                it.remove();
                subsChanged = true;
            }
        }
        localSubCountByMod.remove(Long.valueOf(modIdHash));
        for (PeerState p : peers.values()) {
            cancelPeerModTx(p, modIdHash, STATUS_CANCELLED, true, false);
            dropPeerRxForMod(p, modIdHash, true);
            p.modBuckets.remove(Long.valueOf(modIdHash));
            if (subsChanged && p.marrowPeer) {
                p.helloDirty = true;
            }
        }
    }

    /** Clears all peers, streams, and pending RX records on world reset, keeping local subscriptions. */
    public synchronized void resetWorld() {
        peers.clear();
        peerOrder.clear();
        peerRrCursor = 0;
        pendingRxControl.clear();
        pendingRxData.clear();
        pendingRxDataBytes = 0L;
        policyRxDirty = true;
        enqueueRxControl(encodeMbn1Reset(sideTag));
    }

    /** Clears all peers, streams, pending RX records, and local subscriptions. */
    public synchronized void resetAll() {
        localSubs.clear();
        localSubCountByMod.clear();
        resetWorld();
    }

    /** Applies one validated {@code MBN1} TX record read from {@code marrow.bulk_net_tx_ring}. */
    public synchronized boolean applyTxRecord(byte[] rec) {
        if (rec == null || rec.length < MBN1_HDR_BYTES) {
            return false;
        }
        if (le32(rec, 0) != MBN1_MAGIC || (rec[4] & 0xFF) != MBN1_VERSION) {
            return false;
        }
        int op = rec[5] & 0xFF;
        int side = rec[6] & 0xFF;
        if (side != sideTag && side != SIDE_BOTH) {
            return false;
        }
        switch (op) {
            case MBN1_TX_SUBSCRIBE: {
                if (rec.length != 24) {
                    return false;
                }
                long modHash = le64(rec, 8);
                int channel = le32(rec, 16);
                int accept = rec[20] & 0xFF;
                if (accept > 1) {
                    return false;
                }
                return subscribe(modHash, channel, accept == 1);
            }
            case MBN1_TX_SEND: {
                if (rec.length < 40 || side != sideTag) {
                    return false;
                }
                long id = le64(rec, 8);
                long modHash = le64(rec, 16);
                int peerId = le32(rec, 24);
                int channel = le32(rec, 28);
                int priority = rec[32] & 0xFF;
                int flags = le32(rec, 36);
                byte[] payload = Arrays.copyOfRange(rec, 40, rec.length);
                enqueueTx(id, modHash, peerId, channel, priority, flags, payload);
                return true;
            }
            case MBN1_TX_CANCEL: {
                if (rec.length != 24) {
                    return false;
                }
                long modHash = le64(rec, 8);
                long id = le64(rec, 16);
                cancel(modHash, id);
                return true;
            }
            case MBN1_TX_MOD_RESET: {
                if (rec.length != 16) {
                    return false;
                }
                onModReset(le64(rec, 8));
                return true;
            }
            case MBN1_TX_RESET_ALL: {
                if (rec.length != 8) {
                    return false;
                }
                resetAll();
                return true;
            }
            default:
                return false;
        }
    }

    /** Validates and handles one inbound {@code MBL1} wire frame from {@code peerId}. */
    public synchronized InboundResult onInboundFrame(int peerId, byte[] frame, long nowNanos, boolean memoryLocal) {
        if (serverSide && peerId == 0) {
            return reject(InboundResult.REJECTED_UNKNOWN_PEER);
        }
        if (!serverSide && peerId != SERVER_PEER_ID) {
            return reject(InboundResult.REJECTED_UNKNOWN_PEER);
        }
        if (frame == null || frame.length < MBL1_HDR_BYTES) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        if (le32(frame, 0) != MBL1_MAGIC || (frame[4] & 0xFF) != MBL1_VERSION) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        int op = frame[5] & 0xFF;
        int flags = le16(frame, 6);
        PeerState p = ensurePeer(peerId);
        p.lastMemoryLocal = memoryLocal;
        switch (op) {
            case MBL1_OP_HELLO:
                return handleHello(p, flags, frame, nowNanos, memoryLocal);
            case MBL1_OP_POLICY:
                return handlePolicy(p, flags, frame);
            case MBL1_OP_DATA:
                return handleData(p, flags, frame, nowNanos, memoryLocal);
            case MBL1_OP_CANCEL:
                return handleCancel(p, flags, frame);
            default:
                return reject(InboundResult.REJECTED_MALFORMED);
        }
    }

    private InboundResult handleHello(PeerState p, int flags, byte[] frame, long nowNanos, boolean memoryLocal) {
        if ((flags & ~(HELLO_FLAG_RESET | HELLO_FLAG_REMOVE)) != 0) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        boolean reset = (flags & HELLO_FLAG_RESET) != 0;
        boolean remove = (flags & HELLO_FLAG_REMOVE) != 0;
        if (reset && remove) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        if (frame.length < MBL1_HELLO_HDR_BYTES) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        long countU = Integer.toUnsignedLong(le32(frame, 8));
        if (countU > MAX_HELLO_ENTRIES_PER_FRAME) {
            return reject(InboundResult.REJECTED_LIMIT);
        }
        int count = (int) countU;
        if (frame.length != MBL1_HELLO_HDR_BYTES + count * 12) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        if (serverSide && !memoryLocal) {
            if (p.helloWindowStartNanos == 0L || nowNanos - p.helloWindowStartNanos >= NANOS_PER_SEC) {
                p.helloWindowStartNanos = nowNanos;
                p.helloWindowCount = 0;
            }
            if (++p.helloWindowCount > MAX_C2S_HELLO_PER_SEC) {
                return reject(InboundResult.REJECTED_RATE_LIMIT);
            }
        }
        List<SubKey> parsed = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int off = MBL1_HELLO_HDR_BYTES + i * 12;
            long modHash = le64(frame, off);
            int ch = le32(frame, off + 8);
            if (modHash == 0L) {
                return reject(InboundResult.REJECTED_MALFORMED);
            }
            parsed.add(new SubKey(modHash, ch));
        }
        if (!remove) {
            // Validate resulting per-mod and per-peer caps before mutating state.
            HashSet<SubKey> seenNew = new HashSet<>();
            HashMap<Long, Integer> deltaByMod = new HashMap<>();
            int baseTotal = reset ? 0 : p.remoteSubs.size();
            int added = 0;
            for (SubKey k : parsed) {
                if (!reset && p.remoteSubs.contains(k)) {
                    continue;
                }
                if (!seenNew.add(k)) {
                    continue;
                }
                added++;
                if (baseTotal + added > MAX_SUBS_PER_PEER) {
                    return reject(InboundResult.REJECTED_LIMIT);
                }
                Long mk = Long.valueOf(k.modIdHash());
                int baseMod = reset ? 0 : p.remoteSubCountByMod.getOrDefault(mk, Integer.valueOf(0)).intValue();
                int nextDelta = deltaByMod.getOrDefault(mk, Integer.valueOf(0)).intValue() + 1;
                if (baseMod + nextDelta > MAX_SUBS_PER_MOD) {
                    return reject(InboundResult.REJECTED_LIMIT);
                }
                deltaByMod.put(mk, Integer.valueOf(nextDelta));
            }
            if (reset) {
                p.remoteSubs.clear();
                p.remoteSubCountByMod.clear();
            }
            for (SubKey k : parsed) {
                if (p.remoteSubs.add(k)) {
                    Long mk = Long.valueOf(k.modIdHash());
                    p.remoteSubCountByMod.put(mk, Integer.valueOf(
                        p.remoteSubCountByMod.getOrDefault(mk, Integer.valueOf(0)).intValue() + 1));
                }
            }
            if (reset) {
                cancelUnsubscribedPeerTx(p);
            }
        } else {
            for (SubKey k : parsed) {
                if (p.remoteSubs.remove(k)) {
                    Long mk = Long.valueOf(k.modIdHash());
                    int cur = p.remoteSubCountByMod.getOrDefault(mk, Integer.valueOf(0)).intValue();
                    if (cur <= 1) {
                        p.remoteSubCountByMod.remove(mk);
                    } else {
                        p.remoteSubCountByMod.put(mk, Integer.valueOf(cur - 1));
                    }
                }
            }
            cancelUnsubscribedPeerTx(p);
        }
        p.marrowPeer = true;
        p.bulkPeer = true;
        if (serverSide && !p.sentInitialPolicy) {
            p.policyDirty = true;
            p.helloDirty = true;
        }
        enqueueRxControl(encodeMbn1PeerSubs(sideTag, p.peerId, flags, parsed));
        return InboundResult.ACCEPTED;
    }

    private InboundResult handlePolicy(PeerState p, int flags, byte[] frame) {
        if (serverSide) {
            return reject(InboundResult.REJECTED_POLICY);
        }
        if (flags != 0 || frame.length != MBL1_POLICY_BYTES) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        long playerBps = Integer.toUnsignedLong(le32(frame, 8));
        long serverBps = Integer.toUnsignedLong(le32(frame, 12));
        long c2sBps = Integer.toUnsignedLong(le32(frame, 16));
        int maxS2c = (int) Math.min(Integer.toUnsignedLong(le32(frame, 20)), (long) S2C_MAX_MSG_BYTES);
        int maxC2s = (int) Math.min(Integer.toUnsignedLong(le32(frame, 24)), (long) C2S_MAX_MSG_BYTES);
        int maxRad = (int) Math.min(Integer.toUnsignedLong(le32(frame, 28)), (long) Integer.MAX_VALUE);
        int pflags = le32(frame, 32);
        boolean bulkEn = (pflags & POLICY_FLAG_BULK_ENABLED) != 0;
        boolean shareEn = (pflags & POLICY_FLAG_SHARE_ENABLED) != 0;
        p.marrowPeer = true;
        p.bulkPeer = true;
        setPolicy(new Policy(
            bulkEn, shareEn, playerBps, serverBps, c2sBps, maxS2c, maxC2s, maxRad,
            Collections.emptyMap(), new int[0], Collections.emptyList()
        ));
        return InboundResult.ACCEPTED;
    }

    private InboundResult handleData(PeerState p, int flags, byte[] frame, long nowNanos, boolean memoryLocal) {
        if (flags != 0 || frame.length < MBL1_DATA_HDR_BYTES) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        long streamId = le64(frame, 8);
        long modHash = le64(frame, 16);
        int channel = le32(frame, 24);
        long totalLenU = Integer.toUnsignedLong(le32(frame, 28));
        long offsetU = Integer.toUnsignedLong(le32(frame, 32));
        long fragLenU = Integer.toUnsignedLong(le32(frame, 36));
        if (streamId == 0L || modHash == 0L) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        if ((long) frame.length != (long) MBL1_DATA_HDR_BYTES + fragLenU) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        int maxMsg = serverSide
            ? Math.min(policy.maxC2sBytes, C2S_MAX_MSG_BYTES)
            : Math.min(policy.maxS2cBytes, S2C_MAX_MSG_BYTES);
        int maxInFrag = serverSide ? C2S_FRAG_BYTES : S2C_FRAG_BYTES;
        if (totalLenU > (long) maxMsg || fragLenU > (long) maxInFrag) {
            return reject(InboundResult.REJECTED_LIMIT);
        }
        if (offsetU > totalLenU || fragLenU > totalLenU - offsetU) {
            return reject(InboundResult.REJECTED_SEQUENCE);
        }
        if (totalLenU > 0L && fragLenU == 0L) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        int totalLen = (int) totalLenU;
        int offset = (int) offsetU;
        int fragLen = (int) fragLenU;

        sweepStaleRx(p, nowNanos);

        if (!policy.bulkEnabled || (serverSide && !policy.isModEnabled(modHash))) {
            abortRx(p, streamId, true);
            return reject(InboundResult.REJECTED_POLICY);
        }
        if (!localSubs.contains(new SubKey(modHash, channel))) {
            abortRx(p, streamId, true);
            return reject(InboundResult.REJECTED_UNSUBSCRIBED);
        }
        if (serverSide && !memoryLocal) {
            p.c2sInBucket.refill(nowNanos);
            long cost = Math.max((long) fragLen, (long) MBL1_DATA_HDR_BYTES);
            if (!p.c2sInBucket.tryConsume(cost)) {
                abortRx(p, streamId, true);
                return reject(InboundResult.REJECTED_RATE_LIMIT);
            }
        }

        Long sidKey = Long.valueOf(streamId);
        RxStream rx = p.rxStreams.get(sidKey);
        if (rx == null) {
            if (p.wasRecentlyFinished(streamId)) {
                return reject(InboundResult.REJECTED_DUPLICATE);
            }
            if (offset != 0) {
                return reject(InboundResult.REJECTED_SEQUENCE);
            }
            if (fragLen == totalLen) {
                byte[] rec = encodeMbn1RxData(sideTag, modHash, nextRxId++, p.peerId, channel, frame, MBL1_DATA_HDR_BYTES, fragLen);
                if (!enqueueRxData(rec)) {
                    return reject(InboundResult.REJECTED_LIMIT);
                }
                p.markRecentlyFinished(streamId);
                return InboundResult.ACCEPTED;
            }
            if (p.rxStreams.size() >= maxInboundStreams
                || p.rxReassemblyBytes + (long) totalLen > maxInboundReassemblyBytes) {
                p.queueCancel(streamId, true);
                return reject(InboundResult.REJECTED_LIMIT);
            }
            RxStream created = new RxStream(modHash, channel, totalLen, nowNanos);
            System.arraycopy(frame, MBL1_DATA_HDR_BYTES, created.buf, 0, fragLen);
            created.received = fragLen;
            p.rxStreams.put(sidKey, created);
            p.rxReassemblyBytes += totalLen;
            return InboundResult.ACCEPTED;
        }

        if (rx.modIdHash != modHash || rx.channel != channel || rx.totalLen != totalLen) {
            abortRx(p, streamId, true);
            return reject(InboundResult.REJECTED_SEQUENCE);
        }
        if (offset < rx.received) {
            return reject(InboundResult.REJECTED_DUPLICATE);
        }
        if (offset > rx.received) {
            abortRx(p, streamId, true);
            return reject(InboundResult.REJECTED_SEQUENCE);
        }
        System.arraycopy(frame, MBL1_DATA_HDR_BYTES, rx.buf, offset, fragLen);
        rx.received += fragLen;
        rx.lastNanos = nowNanos;
        if (rx.received == rx.totalLen) {
            p.rxStreams.remove(sidKey);
            p.rxReassemblyBytes -= rx.totalLen;
            p.markRecentlyFinished(streamId);
            byte[] rec = encodeMbn1RxData(sideTag, modHash, nextRxId++, p.peerId, channel, rx.buf, 0, rx.totalLen);
            if (!enqueueRxData(rec)) {
                return reject(InboundResult.REJECTED_LIMIT);
            }
        }
        return InboundResult.ACCEPTED;
    }

    private InboundResult handleCancel(PeerState p, int flags, byte[] frame) {
        if ((flags & ~CANCEL_FLAG_RECEIVER) != 0 || frame.length != MBL1_CANCEL_BYTES) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        long streamId = le64(frame, 8);
        if (streamId == 0L) {
            return reject(InboundResult.REJECTED_MALFORMED);
        }
        if ((flags & CANCEL_FLAG_RECEIVER) == 0) {
            abortRx(p, streamId, false);
        } else {
            for (Long modKey : new ArrayList<>(p.modOrder)) {
                ArrayList<TxStream> q = p.modQueues.get(modKey);
                if (q == null) {
                    continue;
                }
                for (int i = 0; i < q.size(); i++) {
                    TxStream s = q.get(i);
                    if (s.id == streamId) {
                        q.remove(i);
                        onTxRemoved(p, modKey, q, s);
                        emitTxDone(s.modIdHash, s.id, s.peerId, s.channel, STATUS_CANCELLED, s.data.length);
                        return InboundResult.ACCEPTED;
                    }
                }
            }
        }
        return InboundResult.ACCEPTED;
    }

    /**
     * Sweeps stale RX streams, flushes control frames ({@code POLICY}/{@code HELLO}/{@code CANCEL}),
     * drains outbound {@code DATA} frames with fair round-robin across peers and mods (and
     * {@code priority} {@code 0..255} within each mod), and queues changed {@code MBN1_RX_LINK_STATS}.
     *
     * @return total payload bytes of {@code MBL1_OP_DATA} transmitted during this tick.
     */
    public synchronized long drainTick(long nowNanos, double msptMillis, LinkProbe probe, FrameSender sender) {
        Objects.requireNonNull(probe, "probe");
        Objects.requireNonNull(sender, "sender");

        boolean paused = serverSide && Double.isFinite(msptMillis) && msptMillis > MSPT_PAUSE_MS;
        boolean halved = serverSide && !paused && Double.isFinite(msptMillis) && msptMillis > MSPT_HALVE_MS;

        globalTxBucket.refill(nowNanos);
        long globalTickBudget = paused ? 0L : (halved ? globalTxBucket.available() / 2L : globalTxBucket.available());

        // 1. Sweep stale RX, flush control frames, and prepare per-peer tick budgets.
        for (int i = 0; i < peerOrder.size(); i++) {
            PeerState p = peers.get(peerOrder.get(i));
            if (p == null) {
                continue;
            }
            sweepStaleRx(p, nowNanos);
            p.txBucket.refill(nowNanos);
            for (TokenBucket mb : p.modBuckets.values()) {
                mb.refill(nowNanos);
            }
            LinkState ls = probe.probe(p.peerId);
            if (ls == null) {
                ls = LinkState.DISCONNECTED;
            }
            p.lastMemoryLocal = ls.memoryLocal();
            p.tickMemoryLocal = ls.memoryLocal();
            p.tickSentBytes = 0L;
            p.tickStartHeadroom = Math.max(0L, ls.bytesBeforeUnwritable());
            p.tickEligible = false;

            if (ls.connected()) {
                flushPeerControl(p, sender);
                if (!paused && policy.bulkEnabled && p.activeStreams > 0) {
                    if (ls.memoryLocal()) {
                        p.tickBudgetRemaining = halved ? MEMORY_LOCAL_TICK_BYTES / 2L : MEMORY_LOCAL_TICK_BYTES;
                        p.tickEligible = p.tickBudgetRemaining > 0L;
                    } else if (ls.writable() && ls.bytesBeforeUnwritable() > MIN_WRITABLE_HEADROOM_BYTES) {
                        long avail = p.txBucket.available();
                        p.tickBudgetRemaining = halved ? avail / 2L : avail;
                        p.tickEligible = p.tickBudgetRemaining > 0L;
                    }
                }
            }
        }

        // 2. Fair round-robin across peers, then mods, then lowest priority (0..255) + FIFO.
        long totalSentPayload = 0L;
        if (!paused && policy.bulkEnabled && !peerOrder.isEmpty()) {
            boolean progress = true;
            while (progress) {
                progress = false;
                int nPeers = peerOrder.size();
                if (nPeers == 0) {
                    break;
                }
                int start = peerRrCursor % nPeers;
                for (int step = 0; step < nPeers; step++) {
                    int idx = (start + step) % nPeers;
                    PeerState p = peers.get(peerOrder.get(idx));
                    if (p == null || !p.tickEligible || p.activeStreams == 0) {
                        continue;
                    }
                    long maxAllowed;
                    if (p.tickMemoryLocal) {
                        LinkState ls = probe.probe(p.peerId);
                        if (ls == null || !ls.connected()) {
                            p.tickEligible = false;
                            continue;
                        }
                        maxAllowed = p.tickBudgetRemaining;
                    } else {
                        if (globalTickBudget <= 0L || globalTxBucket.available() <= 0L) {
                            p.tickEligible = false;
                            continue;
                        }
                        LinkState ls = probe.probe(p.peerId);
                        if (ls == null || !ls.connected() || !ls.writable()
                            || ls.bytesBeforeUnwritable() <= MIN_WRITABLE_HEADROOM_BYTES) {
                            p.tickEligible = false;
                            continue;
                        }
                        long estHeadroom = Math.min(
                            ls.bytesBeforeUnwritable(),
                            Math.max(0L, p.tickStartHeadroom - p.tickSentBytes)
                        );
                        long usableHeadroom = estHeadroom - MIN_WRITABLE_HEADROOM_BYTES;
                        if (usableHeadroom <= 0L) {
                            p.tickEligible = false;
                            continue;
                        }
                        maxAllowed = Math.min(
                            Math.min(p.tickBudgetRemaining, p.txBucket.available()),
                            Math.min(Math.min(globalTickBudget, globalTxBucket.available()), usableHeadroom)
                        );
                    }
                    if (maxAllowed <= 0L) {
                        p.tickEligible = false;
                        continue;
                    }
                    int sent = sendOneFrameForPeer(p, maxAllowed, nowNanos, sender);
                    if (sent >= 0) {
                        long charge = sent == 0 ? (long) MBL1_DATA_HDR_BYTES : (long) sent;
                        long actualCharge = Math.min(charge, maxAllowed);
                        p.tickBudgetRemaining = Math.max(0L, p.tickBudgetRemaining - actualCharge);
                        p.tickSentBytes += (long) sent + (long) MBL1_DATA_HDR_BYTES;
                        if (!p.tickMemoryLocal) {
                            p.txBucket.consume(actualCharge);
                            globalTxBucket.consume(actualCharge);
                            globalTickBudget = Math.max(0L, globalTickBudget - actualCharge);
                        }
                        p.recordSentBytes(sent, nowNanos);
                        totalSentPayload += sent;
                        peerRrCursor = (idx + 1) % nPeers;
                        progress = true;
                    } else {
                        p.tickEligible = false;
                    }
                }
            }
        }

        // 3. Publish delta MBN1_RX_LINK_STATS for each peer.
        for (int i = 0; i < peerOrder.size(); i++) {
            PeerState p = peers.get(peerOrder.get(i));
            if (p == null) {
                continue;
            }
            LinkState ls = probe.probe(p.peerId);
            if (ls == null) {
                ls = LinkState.DISCONNECTED;
            }
            LinkStats stats = buildLinkStats(p, ls, nowNanos);
            if (!stats.equals(p.lastPublishedStats)) {
                p.lastPublishedStats = stats;
                enqueueRxControl(encodeMbn1LinkStats(sideTag, p.peerId, stats));
            }
        }
        return totalSentPayload;
    }

    /** Returns the current {@link LinkStats} snapshot for {@code peerId}. */
    public synchronized LinkStats linkStats(int peerId, LinkState ls, long nowNanos) {
        PeerState p = peers.get(Integer.valueOf(peerId));
        if (p == null) {
            return new LinkStats(0L, 0L, 0L, 0L, 0, 0);
        }
        return buildLinkStats(p, ls != null ? ls : LinkState.DISCONNECTED, nowNanos);
    }

    private LinkStats buildLinkStats(PeerState p, LinkState ls, long nowNanos) {
        int flags = 0;
        if (ls.connected() && (ls.memoryLocal() || ls.writable())) {
            flags |= LINK_FLAG_WRITABLE;
        }
        if (ls.memoryLocal()) {
            flags |= LINK_FLAG_MEMORY_LOCAL;
        }
        if (p.bulkPeer) {
            flags |= LINK_FLAG_BULK_PEER;
        }
        long limit = ls.memoryLocal()
            ? MEMORY_LOCAL_LIMIT_BPS
            : (serverSide ? policy.playerBps : policy.c2sBps);
        long bbu = ls.connected()
            ? (ls.memoryLocal() ? MEMORY_LOCAL_TICK_BYTES : Math.max(0L, ls.bytesBeforeUnwritable()))
            : 0L;
        return new LinkStats(
            p.queuedBytes,
            bbu,
            p.currentRateBps(nowNanos),
            Math.clamp(limit, 0L, U32_MAX),
            p.activeStreams,
            flags
        );
    }

    /** Flushes pending {@code MBN1} RX records into {@code sink}, keeping control records ahead of data. */
    public synchronized int flushRx(RxSink sink) {
        Objects.requireNonNull(sink, "sink");
        int flushed = 0;
        // Flush any queued MBN1_RX_RESET before republishing policy so the reset cannot wipe it.
        while (!pendingRxControl.isEmpty()) {
            byte[] head = pendingRxControl.peekFirst();
            if (head.length < MBN1_HDR_BYTES || (head[5] & 0xFF) != MBN1_RX_RESET) {
                break;
            }
            if (!sink.pushControl(head)) {
                return flushed;
            }
            pendingRxControl.pollFirst();
            flushed++;
        }
        if (policyRxDirty) {
            byte[] polRec = encodeMbn1Policy(sideTag, policy);
            if (!sink.pushControl(polRec)) {
                return flushed;
            }
            flushed++;
            if (serverSide) {
                byte[] shareRec = encodeMbn1ShareRules(sideTag, policy);
                if (!sink.pushControl(shareRec)) {
                    return flushed;
                }
                flushed++;
            }
            policyRxDirty = false;
        }
        while (!pendingRxControl.isEmpty()) {
            byte[] rec = pendingRxControl.peekFirst();
            if (!sink.pushControl(rec)) {
                break;
            }
            pendingRxControl.pollFirst();
            flushed++;
        }
        while (!pendingRxData.isEmpty()) {
            byte[] rec = pendingRxData.peekFirst();
            if (!sink.pushData(rec)) {
                break;
            }
            pendingRxData.pollFirst();
            pendingRxDataBytes = Math.max(0L, pendingRxDataBytes - rec.length);
            flushed++;
        }
        return flushed;
    }

    private void flushPeerControl(PeerState p, FrameSender sender) {
        if (serverSide && p.policyDirty && p.marrowPeer) {
            if (sender.send(p.peerId, encodePolicy(policy))) {
                p.policyDirty = false;
                p.sentInitialPolicy = true;
            }
        }
        if (p.helloDirty && p.marrowPeer) {
            List<SubKey> all = new ArrayList<>(localSubs);
            boolean ok = true;
            if (all.isEmpty()) {
                ok = sender.send(p.peerId, encodeHello(HELLO_FLAG_RESET, all, 0, 0));
            } else {
                for (int off = 0; off < all.size(); off += MAX_HELLO_ENTRIES_PER_FRAME) {
                    int cnt = Math.min(MAX_HELLO_ENTRIES_PER_FRAME, all.size() - off);
                    int flags = off == 0 ? HELLO_FLAG_RESET : 0;
                    if (!sender.send(p.peerId, encodeHello(flags, all, off, cnt))) {
                        ok = false;
                        break;
                    }
                }
            }
            if (ok) {
                p.helloDirty = false;
            }
        }
        while (!p.pendingCancels.isEmpty()) {
            byte[] frame = p.pendingCancels.peekFirst();
            if (!sender.send(p.peerId, frame)) {
                break;
            }
            p.pendingCancels.pollFirst();
        }
    }

    /** Sends one {@code MBL1_OP_DATA} frame for {@code p}; returns payload bytes sent, or {@code -1} if none. */
    private int sendOneFrameForPeer(PeerState p, long maxAllowed, long nowNanos, FrameSender sender) {
        int nMods = p.modOrder.size();
        if (nMods == 0) {
            return -1;
        }
        int start = p.modRrCursor % nMods;
        boolean allowNewStart = p.startedStreams < maxStartedOutboundStreams;
        for (int step = 0; step < nMods; step++) {
            int mi = (start + step) % nMods;
            Long modKey = p.modOrder.get(mi);
            ArrayList<TxStream> q = p.modQueues.get(modKey);
            if (q == null || q.isEmpty()) {
                continue;
            }
            long modHash = modKey.longValue();
            long modCap = maxAllowed;
            TokenBucket modBucket = null;
            if (serverSide && !p.tickMemoryLocal && policy.hasModRateOverride(modHash)) {
                modBucket = p.modBuckets.get(modKey);
                if (modBucket == null) {
                    modBucket = new TokenBucket(policy.effectiveModPlayerBps(modHash), false);
                    modBucket.refill(nowNanos);
                    p.modBuckets.put(modKey, modBucket);
                }
                modCap = Math.min(modCap, modBucket.available());
                if (modCap <= 0L) {
                    continue;
                }
            }
            int bestIdx = pickBestStream(q, allowNewStart);
            if (bestIdx < 0) {
                continue;
            }
            TxStream s = q.get(bestIdx);
            int rem = s.remaining();
            int fragLen;
            if (rem == 0) {
                fragLen = 0;
            } else {
                int want = Math.min(rem, maxFragBytes);
                if (modCap < (long) want) {
                    int minOk = Math.min(rem, MIN_PARTIAL_FRAG_BYTES);
                    if (modCap < (long) minOk) {
                        continue;
                    }
                    fragLen = (int) modCap;
                } else {
                    fragLen = want;
                }
            }
            // If this is a single-frame message it never occupies a peer reassembly slot,
            // so even when allowNewStart is false we already filtered via pickBestStream.
            byte[] frame = encodeData(s.id, s.modIdHash, s.channel, s.data.length, s.sentBytes, s.data, s.sentBytes, fragLen);
            if (!sender.send(p.peerId, frame)) {
                return -1;
            }
            if (modBucket != null) {
                long charge = fragLen == 0 ? Math.min((long) MBL1_DATA_HDR_BYTES, modCap) : (long) fragLen;
                modBucket.consume(charge);
            }
            if (!s.started) {
                s.started = true;
                p.startedStreams++;
            }
            s.sentBytes += fragLen;
            p.queuedBytes = Math.max(0L, p.queuedBytes - fragLen);
            if (s.sentBytes >= s.data.length) {
                q.remove(bestIdx);
                p.startedStreams = Math.max(0, p.startedStreams - 1);
                p.activeStreams = Math.max(0, p.activeStreams - 1);
                if (q.isEmpty()) {
                    p.modQueues.remove(modKey);
                    p.modOrder.remove(mi);
                    p.modRrCursor = p.modOrder.isEmpty() ? 0 : (mi % p.modOrder.size());
                } else {
                    p.modRrCursor = (mi + 1) % p.modOrder.size();
                }
                emitTxDone(s.modIdHash, s.id, s.peerId, s.channel, STATUS_OK, s.data.length);
            } else {
                p.modRrCursor = (mi + 1) % p.modOrder.size();
            }
            return fragLen;
        }
        return -1;
    }

    private static int pickBestStream(ArrayList<TxStream> q, boolean allowNewStart) {
        int bestIdx = -1;
        int bestPrio = Integer.MAX_VALUE;
        long bestSeq = Long.MAX_VALUE;
        for (int i = 0; i < q.size(); i++) {
            TxStream s = q.get(i);
            if (!allowNewStart && !s.started) {
                continue;
            }
            if (s.priority < bestPrio || (s.priority == bestPrio && s.enqueueSeq < bestSeq)) {
                bestPrio = s.priority;
                bestSeq = s.enqueueSeq;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private PeerState ensurePeer(int peerId) {
        Integer key = Integer.valueOf(peerId);
        PeerState p = peers.get(key);
        if (p == null) {
            p = new PeerState(peerId, serverSide ? policy.playerBps : policy.c2sBps, policy.c2sBps);
            peers.put(key, p);
            peerOrder.add(key);
        }
        return p;
    }

    private static boolean hasActiveTxId(PeerState p, long id) {
        for (ArrayList<TxStream> q : p.modQueues.values()) {
            for (int i = 0; i < q.size(); i++) {
                if (q.get(i).id == id) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void onTxRemoved(PeerState p, Long modKey, ArrayList<TxStream> q, TxStream s) {
        p.queuedBytes = Math.max(0L, p.queuedBytes - s.remaining());
        p.activeStreams = Math.max(0, p.activeStreams - 1);
        if (s.started) {
            p.startedStreams = Math.max(0, p.startedStreams - 1);
        }
        if (q.isEmpty()) {
            p.modQueues.remove(modKey);
            p.modOrder.remove(modKey);
            if (p.modRrCursor >= p.modOrder.size()) {
                p.modRrCursor = 0;
            }
        }
    }

    private int cancelPeerModTx(PeerState p, long modIdHash, int status, boolean sendWireCancel, boolean emitEvent) {
        Long modKey = Long.valueOf(modIdHash);
        ArrayList<TxStream> q = p.modQueues.remove(modKey);
        if (q == null || q.isEmpty()) {
            return 0;
        }
        p.modOrder.remove(modKey);
        if (p.modRrCursor >= p.modOrder.size()) {
            p.modRrCursor = 0;
        }
        int n = q.size();
        for (int i = 0; i < n; i++) {
            TxStream s = q.get(i);
            p.queuedBytes = Math.max(0L, p.queuedBytes - s.remaining());
            p.activeStreams = Math.max(0, p.activeStreams - 1);
            if (s.started) {
                p.startedStreams = Math.max(0, p.startedStreams - 1);
                if (sendWireCancel) {
                    p.queueCancel(s.id, false);
                }
            }
            if (emitEvent) {
                emitTxDone(s.modIdHash, s.id, s.peerId, s.channel, status, s.data.length);
            }
        }
        return n;
    }

    private void cancelAllPeerTx(PeerState p, int status, boolean sendWireCancel, boolean emitEvent) {
        if (p.modOrder.isEmpty()) {
            return;
        }
        for (Long modKey : new ArrayList<>(p.modOrder)) {
            cancelPeerModTx(p, modKey.longValue(), status, sendWireCancel, emitEvent);
        }
    }

    private void cancelPeerOnDimChange(PeerState p) {
        if (p.modOrder.isEmpty()) {
            return;
        }
        for (Long modKey : new ArrayList<>(p.modOrder)) {
            ArrayList<TxStream> q = p.modQueues.get(modKey);
            if (q == null) {
                continue;
            }
            for (int i = q.size() - 1; i >= 0; i--) {
                TxStream s = q.get(i);
                if ((s.flags & BULK_FLAG_CANCEL_ON_DIM) != 0) {
                    q.remove(i);
                    onTxRemoved(p, modKey, q, s);
                    if (s.started) {
                        p.queueCancel(s.id, false);
                    }
                    emitTxDone(s.modIdHash, s.id, s.peerId, s.channel, STATUS_CANCELLED, s.data.length);
                }
            }
        }
    }

    private void cancelUnsubscribedPeerTx(PeerState p) {
        if (p.modOrder.isEmpty()) {
            return;
        }
        for (Long modKey : new ArrayList<>(p.modOrder)) {
            ArrayList<TxStream> q = p.modQueues.get(modKey);
            if (q == null) {
                continue;
            }
            for (int i = q.size() - 1; i >= 0; i--) {
                TxStream s = q.get(i);
                if (!p.remoteSubs.contains(new SubKey(s.modIdHash, s.channel))) {
                    q.remove(i);
                    onTxRemoved(p, modKey, q, s);
                    if (s.started) {
                        p.queueCancel(s.id, false);
                    }
                    emitTxDone(s.modIdHash, s.id, s.peerId, s.channel, STATUS_PEER_MISSING, s.data.length);
                }
            }
        }
    }

    private static void abortRx(PeerState p, long streamId, boolean sendWireCancel) {
        RxStream rx = p.rxStreams.remove(Long.valueOf(streamId));
        if (rx != null) {
            p.rxReassemblyBytes = Math.max(0L, p.rxReassemblyBytes - rx.totalLen);
            p.markRecentlyFinished(streamId);
            if (sendWireCancel) {
                p.queueCancel(streamId, true);
            }
        }
    }

    private static void dropAllPeerRx(PeerState p, boolean sendWireCancel) {
        if (p.rxStreams.isEmpty()) {
            return;
        }
        if (sendWireCancel) {
            for (Long sid : p.rxStreams.keySet()) {
                p.queueCancel(sid.longValue(), true);
            }
        }
        p.rxStreams.clear();
        p.rxReassemblyBytes = 0L;
    }

    private static int dropPeerRxForMod(PeerState p, long modIdHash, boolean sendWireCancel) {
        if (p.rxStreams.isEmpty()) {
            return 0;
        }
        int dropped = 0;
        Iterator<Map.Entry<Long, RxStream>> it = p.rxStreams.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, RxStream> e = it.next();
            RxStream rx = e.getValue();
            if (rx.modIdHash == modIdHash) {
                it.remove();
                p.rxReassemblyBytes = Math.max(0L, p.rxReassemblyBytes - rx.totalLen);
                p.markRecentlyFinished(e.getKey().longValue());
                if (sendWireCancel) {
                    p.queueCancel(e.getKey().longValue(), true);
                }
                dropped++;
            }
        }
        return dropped;
    }

    private static void dropPeerRxForChannel(PeerState p, long modIdHash, int channel, boolean sendWireCancel) {
        if (p.rxStreams.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Long, RxStream>> it = p.rxStreams.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, RxStream> e = it.next();
            RxStream rx = e.getValue();
            if (rx.modIdHash == modIdHash && rx.channel == channel) {
                it.remove();
                p.rxReassemblyBytes = Math.max(0L, p.rxReassemblyBytes - rx.totalLen);
                p.markRecentlyFinished(e.getKey().longValue());
                if (sendWireCancel) {
                    p.queueCancel(e.getKey().longValue(), true);
                }
            }
        }
    }

    private static void sweepStaleRx(PeerState p, long nowNanos) {
        if (p.rxStreams.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Long, RxStream>> it = p.rxStreams.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, RxStream> e = it.next();
            RxStream rx = e.getValue();
            if (nowNanos - rx.lastNanos >= STALE_STREAM_TIMEOUT_NANOS) {
                it.remove();
                p.rxReassemblyBytes = Math.max(0L, p.rxReassemblyBytes - rx.totalLen);
                p.markRecentlyFinished(e.getKey().longValue());
            }
        }
    }

    private InboundResult reject(InboundResult r) {
        rejectedInboundFrames++;
        return r;
    }

    private void emitTxDone(long modIdHash, long id, int peerId, int channel, int status, int len) {
        enqueueRxControl(encodeMbn1Event(sideTag, modIdHash, id, peerId, channel, EVENT_TX_DONE, status, len));
    }

    private void enqueueRxControl(byte[] rec) {
        if (pendingRxControl.size() >= MAX_PENDING_RX_CONTROL) {
            pendingRxControl.pollFirst();
            droppedRxControl++;
        }
        pendingRxControl.addLast(rec);
    }

    private boolean enqueueRxData(byte[] rec) {
        if (pendingRxDataBytes + (long) rec.length > MAX_PENDING_RX_DATA_BYTES) {
            droppedRxData++;
            return false;
        }
        pendingRxData.addLast(rec);
        pendingRxDataBytes += rec.length;
        return true;
    }

    // -----------------------------------------------------------------------
    // MBL1 wire codecs (little-endian)
    // -----------------------------------------------------------------------

    /** Encodes an {@code MBL1_OP_HELLO} frame containing {@code entries[off .. off + count)}. */
    public static byte[] encodeHello(int flags, List<SubKey> entries, int off, int count) {
        byte[] out = new byte[MBL1_HELLO_HDR_BYTES + count * 12];
        putMbl1Hdr(out, MBL1_OP_HELLO, flags);
        putLe32(out, 8, count);
        for (int i = 0; i < count; i++) {
            SubKey k = entries.get(off + i);
            int p = MBL1_HELLO_HDR_BYTES + i * 12;
            putLe64(out, p, k.modIdHash());
            putLe32(out, p + 8, k.channel());
        }
        return out;
    }

    /** Encodes an {@code MBL1_OP_POLICY} frame (40 bytes). */
    public static byte[] encodePolicy(Policy pol) {
        byte[] out = new byte[MBL1_POLICY_BYTES];
        putMbl1Hdr(out, MBL1_OP_POLICY, 0);
        putPolicyBody(out, 8, pol);
        return out;
    }

    /** Encodes an {@code MBL1_OP_DATA} fragment frame ({@code 40 + fragLen} bytes). */
    public static byte[] encodeData(
        long streamId,
        long modIdHash,
        int channel,
        int totalLen,
        int offset,
        byte[] src,
        int srcOff,
        int fragLen
    ) {
        byte[] out = new byte[MBL1_DATA_HDR_BYTES + fragLen];
        putMbl1Hdr(out, MBL1_OP_DATA, 0);
        putLe64(out, 8, streamId);
        putLe64(out, 16, modIdHash);
        putLe32(out, 24, channel);
        putLe32(out, 28, totalLen);
        putLe32(out, 32, offset);
        putLe32(out, 36, fragLen);
        if (fragLen > 0) {
            System.arraycopy(src, srcOff, out, MBL1_DATA_HDR_BYTES, fragLen);
        }
        return out;
    }

    /** Encodes an {@code MBL1_OP_CANCEL} frame (16 bytes). */
    public static byte[] encodeCancel(long streamId, boolean receiverCancel) {
        byte[] out = new byte[MBL1_CANCEL_BYTES];
        putMbl1Hdr(out, MBL1_OP_CANCEL, receiverCancel ? CANCEL_FLAG_RECEIVER : 0);
        putLe64(out, 8, streamId);
        return out;
    }

    // -----------------------------------------------------------------------
    // MBN1 off-heap sideband codecs (little-endian)
    // -----------------------------------------------------------------------

    /** Encodes an {@code MBN1_RX_EVENT} record (40 bytes). */
    public static byte[] encodeMbn1Event(
        int side, long modIdHash, long id, int peerId, int channel, int kind, int status, int len
    ) {
        byte[] out = new byte[40];
        putMbn1Hdr(out, MBN1_RX_EVENT, side);
        putLe64(out, 8, modIdHash);
        putLe64(out, 16, id);
        putLe32(out, 24, peerId);
        putLe32(out, 28, channel);
        out[32] = (byte) kind;
        out[33] = (byte) status;
        putLe16(out, 34, 0);
        putLe32(out, 36, len);
        return out;
    }

    /** Encodes an {@code MBN1_RX_DATA} record ({@code 32 + len} bytes). */
    public static byte[] encodeMbn1RxData(
        int side, long modIdHash, long rxId, int peerId, int channel, byte[] src, int srcOff, int len
    ) {
        byte[] out = new byte[32 + len];
        putMbn1Hdr(out, MBN1_RX_DATA, side);
        putLe64(out, 8, modIdHash);
        putLe64(out, 16, rxId);
        putLe32(out, 24, peerId);
        putLe32(out, 28, channel);
        if (len > 0) {
            System.arraycopy(src, srcOff, out, 32, len);
        }
        return out;
    }

    /** Encodes an {@code MBN1_RX_POLICY} record ({@code 40 + modCount * 16} bytes). */
    public static byte[] encodeMbn1Policy(int side, Policy pol) {
        int nMods = pol.modPolicies.size();
        byte[] out = new byte[40 + nMods * 16];
        putMbn1Hdr(out, MBN1_RX_POLICY, side);
        putPolicyBody(out, 8, pol);
        int p = 40;
        for (ModPolicy mp : pol.modPolicies.values()) {
            putLe64(out, p, mp.modIdHash());
            putLe32(out, p + 8, (int) pol.effectiveModPlayerBps(mp.modIdHash()));
            out[p + 12] = (byte) (mp.enabled() ? 1 : 0);
            out[p + 13] = (byte) (mp.hasPlayerBps() ? 1 : 0);
            p += 16;
        }
        return out;
    }

    /** Encodes an {@code MBN1_RX_SHARE_RULES} record ({@code 16 + dims*4 + rects*24} bytes). */
    public static byte[] encodeMbn1ShareRules(int side, Policy pol) {
        int nd = pol.deniedDims.length;
        int nr = pol.deniedRects.size();
        byte[] out = new byte[16 + nd * 4 + nr * 24];
        putMbn1Hdr(out, MBN1_RX_SHARE_RULES, side);
        putLe32(out, 8, nd);
        putLe32(out, 12, nr);
        int p = 16;
        for (int d : pol.deniedDims) {
            putLe32(out, p, d);
            p += 4;
        }
        for (int i = 0; i < nr; i++) {
            DeniedRect r = pol.deniedRects.get(i);
            putLe32(out, p, r.allDims() ? 1 : 0);
            putLe32(out, p + 4, r.dim());
            putLe32(out, p + 8, r.minCx());
            putLe32(out, p + 12, r.minCz());
            putLe32(out, p + 16, r.maxCx());
            putLe32(out, p + 20, r.maxCz());
            p += 24;
        }
        return out;
    }

    /** Encodes an {@code MBN1_RX_PEER_SUBS} record ({@code 16 + count * 12} bytes). */
    public static byte[] encodeMbn1PeerSubs(int side, int peerId, int flags, List<SubKey> entries) {
        int count = entries.size();
        byte[] out = new byte[16 + count * 12];
        putMbn1Hdr(out, MBN1_RX_PEER_SUBS, side);
        putLe32(out, 8, peerId);
        putLe16(out, 12, flags);
        putLe16(out, 14, count);
        for (int i = 0; i < count; i++) {
            SubKey k = entries.get(i);
            int p = 16 + i * 12;
            putLe64(out, p, k.modIdHash());
            putLe32(out, p + 8, k.channel());
        }
        return out;
    }

    /** Encodes an {@code MBN1_RX_LINK_STATS} record (44 bytes). */
    public static byte[] encodeMbn1LinkStats(int side, int peerId, LinkStats s) {
        byte[] out = new byte[44];
        putMbn1Hdr(out, MBN1_RX_LINK_STATS, side);
        putLe32(out, 8, peerId);
        putLe64(out, 12, s.queuedBytes());
        putLe64(out, 20, s.bytesBeforeUnwritable());
        putLe32(out, 28, (int) s.rateBps());
        putLe32(out, 32, (int) s.limitBps());
        putLe32(out, 36, s.activeStreams());
        putLe32(out, 40, s.flags());
        return out;
    }

    /** Encodes an {@code MBN1_RX_PLAYER_POS} record (24 bytes). */
    public static byte[] encodeMbn1PlayerPos(int side, int playerId, int dim, int cx, int cz) {
        byte[] out = new byte[24];
        putMbn1Hdr(out, MBN1_RX_PLAYER_POS, side);
        putLe32(out, 8, playerId);
        putLe32(out, 12, dim);
        putLe32(out, 16, cx);
        putLe32(out, 20, cz);
        return out;
    }

    /** Encodes an {@code MBN1_RX_PEER_REMOVE} record (12 bytes). */
    public static byte[] encodeMbn1PeerRemove(int side, int peerId) {
        byte[] out = new byte[12];
        putMbn1Hdr(out, MBN1_RX_PEER_REMOVE, side);
        putLe32(out, 8, peerId);
        return out;
    }

    /** Encodes an {@code MBN1_RX_RESET} record (8 bytes). */
    public static byte[] encodeMbn1Reset(int side) {
        byte[] out = new byte[8];
        putMbn1Hdr(out, MBN1_RX_RESET, side);
        return out;
    }

    /** Reads the {@code side} byte from a valid {@code MBN1} record, or {@code -1} if invalid. */
    public static int peekMbn1Side(byte[] rec) {
        if (rec == null || rec.length < MBN1_HDR_BYTES) {
            return -1;
        }
        if (le32(rec, 0) != MBN1_MAGIC || (rec[4] & 0xFF) != MBN1_VERSION) {
            return -1;
        }
        return rec[6] & 0xFF;
    }

    private static void putPolicyBody(byte[] out, int off, Policy pol) {
        putLe32(out, off, (int) pol.playerBps);
        putLe32(out, off + 4, (int) pol.serverBps);
        putLe32(out, off + 8, (int) pol.c2sBps);
        putLe32(out, off + 12, pol.maxS2cBytes);
        putLe32(out, off + 16, pol.maxC2sBytes);
        putLe32(out, off + 20, pol.maxShareRadiusChunks);
        putLe32(out, off + 24, pol.flags());
        putLe32(out, off + 28, 0);
    }

    private static void putMbl1Hdr(byte[] out, int op, int flags) {
        putLe32(out, 0, MBL1_MAGIC);
        out[4] = (byte) MBL1_VERSION;
        out[5] = (byte) op;
        putLe16(out, 6, flags);
    }

    private static void putMbn1Hdr(byte[] out, int op, int side) {
        putLe32(out, 0, MBN1_MAGIC);
        out[4] = (byte) MBN1_VERSION;
        out[5] = (byte) op;
        out[6] = (byte) side;
        out[7] = 0;
    }

    static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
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

    static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }
}
