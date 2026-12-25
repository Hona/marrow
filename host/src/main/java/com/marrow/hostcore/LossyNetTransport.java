package com.marrow.hostcore;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

/**
 * Optional, session-bound, authenticated and encrypted ({@code ChaCha20-Poly1305}) lossy datagram
 * transport for {@code marrow.Net}, with automatic bounded TCP fallback over {@code marrow:udp}.
 *
 * <p>Off by default: the server only binds a UDP port when {@code marrow.net.udp.port} is set to
 * {@code 1..65535}. Session keys are minted per joined player with {@link SecureRandom}, delivered
 * exclusively over the authenticated Minecraft TCP connection via {@code MUC1_OFFER}, never exposed
 * to mods, and zeroed on disconnect or shutdown.
 *
 * <p>Wire formats (all little-endian):
 * <ul>
 *   <li>{@code MLN1}: off-heap {@link DualSpscRing} sideband records between native Blood and JVM.</li>
 *   <li>{@code MUC1}: {@code marrow:udp} TCP control ({@code OFFER}, {@code CLOSE}) and bounded
 *       fallback ({@code DATA}) frames.</li>
 *   <li>{@code MUD1}: UDP datagrams with a 24-byte authenticated header (AAD), 96-bit monotonic
 *       direction-separated nonce, encrypted inner frame ({@code PING}, {@code PONG}, {@code DATA}),
 *       and 16-byte Poly1305 tag.</li>
 * </ul>
 */
public final class LossyNetTransport implements AutoCloseable {

    /** Reserved Minecraft custom-payload channel for {@code MUC1} control and TCP fallback. */
    public static final String CHANNEL = "marrow:udp";
    /** {@code xxh64("marrow:udp", 0)} channel hash, blocked from mod {@code Net.send_*}. */
    public static final long CHANNEL_HASH = Xxh64.hash(CHANNEL);
    private static final long HANDSHAKE_CHANNEL_HASH = Xxh64.hash(VersionPolicy.HANDSHAKE_CHANNEL);

    /** System property namespace owned by the host for optional UDP lossy networking. */
    public static final String PROP_PREFIX = "marrow.net.udp.";
    /** UDP listen port ({@code 0} = disabled, default; {@code 1..65535} = enabled). */
    public static final String PROP_PORT = "marrow.net.udp.port";
    /** Optional local bind host/IP (empty = wildcard). */
    public static final String PROP_BIND = "marrow.net.udp.bind";
    /** Optional advertised host/IP sent in {@code MUC1_OFFER} (empty = TCP remote address). */
    public static final String PROP_HOST = "marrow.net.udp.host";
    /** Per-player packet rate limit (packets/sec). */
    public static final String PROP_PLAYER_PPS = "marrow.net.udp.player_pps";
    /** Per-player byte rate limit (KiB/sec). */
    public static final String PROP_PLAYER_KBPS = "marrow.net.udp.player_kbps";
    /** Global server packet rate limit (packets/sec). */
    public static final String PROP_SERVER_PPS = "marrow.net.udp.server_pps";
    /** Global server byte rate limit (KiB/sec). */
    public static final String PROP_SERVER_KBPS = "marrow.net.udp.server_kbps";

    /** Peer absent, disconnected, or has not completed {@code marrow:handshake}. */
    public static final byte TRANSPORT_NONE = 0;
    /** Lossy frames travel over the bounded TCP fallback (including singleplayer memory links). */
    public static final byte TRANSPORT_TCP = 1;
    /** Lossy frames travel over the verified, encrypted UDP session. */
    public static final byte TRANSPORT_UDP = 2;

    /** {@code MLN1} side tag: client. */
    public static final int SIDE_CLIENT = 0;
    /** {@code MLN1} side tag: server. */
    public static final int SIDE_SERVER = 1;
    /** {@code MLN1} side tag: both client and server. */
    public static final int SIDE_BOTH = 2;
    /** Peer ID representing the connected server on the client side. */
    public static final int SERVER_PEER_ID = 0;

    /** Maximum mod payload byte length per lossy message. */
    public static final int MAX_PAYLOAD_BYTES = 1200;

    /** Little-endian FourCC {@code "MLN1"} for off-heap sideband ring records. */
    public static final int MLN1_MAGIC = 0x314E_4C4D;
    /** {@code MLN1} format version. */
    public static final int MLN1_VERSION = 1;
    /** {@code MLN1} TX opcode: send lossy payload. */
    public static final int MLN1_TX_SEND = 1;
    /** {@code MLN1} RX opcode: inbound lossy payload. */
    public static final int MLN1_RX_DATA = 1;
    /** {@code MLN1} RX opcode: peer transport state update. */
    public static final int MLN1_RX_TRANSPORT = 2;
    /** {@code MLN1} RX opcode: clear side state. */
    public static final int MLN1_RX_RESET = 3;
    /** Fixed header byte length of {@code MLN1_TX_SEND} and {@code MLN1_RX_DATA}. */
    public static final int MLN1_DATA_HDR_BYTES = 24;
    /** Maximum {@code MLN1} record byte length ({@code 24 + 1200}). */
    public static final int MAX_MLN1_RECORD_BYTES = MLN1_DATA_HDR_BYTES + MAX_PAYLOAD_BYTES;
    /** Free bytes reserved in {@code marrow.lossy_net_rx_ring} for control records. */
    public static final long RX_RING_CONTROL_RESERVE_BYTES = 16L * 1024L;

    /** Little-endian FourCC {@code "MUC1"} for {@code marrow:udp} TCP frames. */
    public static final int MUC1_MAGIC = 0x3143_554D;
    /** {@code MUC1} format version. */
    public static final int MUC1_VERSION = 1;
    /** {@code MUC1} S2C offer carrying UDP port, optional host, session ID, and 256-bit key. */
    public static final int MUC1_OFFER = 1;
    /** {@code MUC1} S2C notice that the server closed UDP (return to TCP fallback). */
    public static final int MUC1_CLOSE = 2;
    /** {@code MUC1} bidirectional TCP fallback data frame. */
    public static final int MUC1_DATA = 3;
    /** Fixed {@code MUC1} header byte length. */
    public static final int MUC1_HDR_BYTES = 8;
    /** Fixed {@code MUC1_OFFER} byte length before optional advertise host. */
    public static final int MUC1_OFFER_FIXED_BYTES = 52;
    /** Fixed {@code MUC1_DATA} header byte length. */
    public static final int MUC1_DATA_HDR_BYTES = 16;
    /** Maximum UTF-8 byte length of {@code marrow.net.udp.host}. */
    public static final int MAX_HOST_BYTES = 255;
    /** Maximum {@code MUC1} TCP frame byte length ({@code 16 + 1200}). */
    public static final int MAX_MUC1_BYTES = MUC1_DATA_HDR_BYTES + MAX_PAYLOAD_BYTES;

    /** Little-endian FourCC {@code "MUD1"} for UDP datagrams. */
    public static final int MUD1_MAGIC = 0x3144_554D;
    /** {@code MUD1} format version. */
    public static final int MUD1_VERSION = 1;
    /** Unencrypted, AEAD-authenticated {@code MUD1} header byte length. */
    public static final int MUD1_HDR_BYTES = 24;
    /** Encrypted inner frame header byte length ({@code type: u8 + u64}). */
    public static final int MUD1_INNER_HDR_BYTES = 9;
    /** {@code ChaCha20-Poly1305} authentication tag byte length. */
    public static final int AEAD_TAG_BYTES = 16;
    /** {@code ChaCha20-Poly1305} nonce byte length (96 bits). */
    public static final int NONCE_BYTES = 12;
    /** {@code ChaCha20-Poly1305} key byte length (256 bits). */
    public static final int KEY_BYTES = 32;
    /** Direction bit for client-to-server UDP datagrams. */
    public static final int DIR_C2S = 0;
    /** Direction bit for server-to-client UDP datagrams. */
    public static final int DIR_S2C = 1;
    /** Inner packet type: client-to-server probe/keepalive. */
    public static final byte PKT_PING = 1;
    /** Inner packet type: server-to-client probe/keepalive reply. */
    public static final byte PKT_PONG = 2;
    /** Inner packet type: mod lossy payload. */
    public static final byte PKT_DATA = 3;
    /** Minimum valid {@code MUD1} UDP datagram byte length ({@code 49}). */
    public static final int MIN_WIRE_BYTES = MUD1_HDR_BYTES + MUD1_INNER_HDR_BYTES + AEAD_TAG_BYTES;
    /** Maximum {@code MUD1} plaintext byte length ({@code 1209}). */
    public static final int MAX_PLAINTEXT_BYTES = MUD1_INNER_HDR_BYTES + MAX_PAYLOAD_BYTES;
    /** Maximum valid {@code MUD1} UDP datagram byte length ({@code 1249}). */
    public static final int MAX_WIRE_BYTES = MUD1_HDR_BYTES + MAX_PLAINTEXT_BYTES + AEAD_TAG_BYTES;
    /** Hard sequence ceiling so a 96-bit nonce can never wrap under one session key. */
    public static final long MAX_SEQ = 1L << 62;
    /** Sliding anti-replay window width in packets. */
    public static final int REPLAY_WINDOW_BITS = 256;

    /** Maximum queued outbound UDP frames (drop-oldest). */
    public static final int MAX_UDP_TX_QUEUE = 256;
    /** Maximum queued outbound TCP fallback frames per peer (drop-oldest). */
    public static final int MAX_TCP_FALLBACK_QUEUE_PER_PEER = 32;
    /** Maximum queued inbound frames waiting to flush into {@code MLN1} RX ring (drop-oldest). */
    public static final int MAX_RX_QUEUE = 256;
    /** Maximum tracked peers on one transport instance. */
    public static final int MAX_PEERS = 4096;

    /** Default initial probe interval while establishing UDP (500 ms). */
    public static final long DEFAULT_PROBE_INTERVAL_NANOS = 500_000_000L;
    /** Default backed-off probe interval after repeated unanswered probes (5 s). */
    public static final long DEFAULT_PROBE_BACKOFF_NANOS = 5_000_000_000L;
    /** Default keepalive ping interval while UDP is active (2 s). */
    public static final long DEFAULT_KEEPALIVE_INTERVAL_NANOS = 2_000_000_000L;
    /** Default inactivity timeout before falling back from UDP to TCP (8 s). */
    public static final long DEFAULT_TIMEOUT_NANOS = 8_000_000_000L;

    private static final int FAST_PROBE_COUNT = 6;
    private static final int MAX_PONG_PPS = 10;
    private static final int MAX_RX_PER_LOOP = 128;
    private static final long WORKER_JOIN_TIMEOUT_MS = 2000L;
    private static final String CIPHER_ALGO = "ChaCha20-Poly1305";

    private static final int DEFAULT_PLAYER_PPS = 200;
    private static final int DEFAULT_PLAYER_KBPS = 128;
    private static final int DEFAULT_SERVER_PPS = 10_000;
    private static final int DEFAULT_SERVER_KBPS = 8_192;

    /** Operator configuration parsed from {@code marrow.net.udp.*} system properties. */
    public record Policy(
        int port,
        String bindHost,
        String advertiseHost,
        int playerPps,
        long playerBps,
        int serverPps,
        long serverBps
    ) {
        public Policy {
            port = (port >= 0 && port <= 65535) ? port : 0;
            bindHost = bindHost != null ? bindHost.trim() : "";
            advertiseHost = advertiseHost != null ? advertiseHost.trim() : "";
            playerPps = Math.clamp(playerPps, 1, 2000);
            playerBps = Math.clamp(playerBps, 1024L, 4096L * 1024L);
            serverPps = Math.clamp(serverPps, 1, 200_000);
            serverBps = Math.clamp(serverBps, 1024L, 131_072L * 1024L);
        }

        /** Returns the default policy (UDP disabled, {@code port = 0}). */
        public static Policy defaults() {
            return new Policy(
                0,
                "",
                "",
                DEFAULT_PLAYER_PPS,
                DEFAULT_PLAYER_KBPS * 1024L,
                DEFAULT_SERVER_PPS,
                DEFAULT_SERVER_KBPS * 1024L
            );
        }

        /** Returns {@code true} when the server owner explicitly enabled a UDP listen port. */
        public boolean udpEnabled() {
            return port > 0;
        }

        /** Parses {@code marrow.net.udp.*} from {@code props}, failing closed on invalid values. */
        public static Policy fromProperties(Properties props, Consumer<String> warn) {
            if (props == null) {
                return defaults();
            }
            int port = 0;
            String rawPort = props.getProperty(PROP_PORT);
            if (rawPort != null && !rawPort.trim().isEmpty()) {
                int parsed = parseStrictInt(rawPort.trim(), 0, 65535);
                if (parsed < 0) {
                    if (warn != null) {
                        warn.accept("Invalid " + PROP_PORT + " '" + rawPort + "'; expected 0..65535 (UDP stays disabled)");
                    }
                } else {
                    port = parsed;
                }
            }
            String bind = "";
            String rawBind = props.getProperty(PROP_BIND);
            if (rawBind != null && !rawBind.trim().isEmpty()) {
                String t = rawBind.trim();
                if (isValidHostSyntax(t)) {
                    bind = t;
                } else if (warn != null) {
                    warn.accept("Invalid " + PROP_BIND + "; ignoring and keeping wildcard bind");
                }
            }
            String host = "";
            String rawHost = props.getProperty(PROP_HOST);
            if (rawHost != null && !rawHost.trim().isEmpty()) {
                String t = rawHost.trim();
                if (isValidHostSyntax(t)) {
                    host = t;
                } else if (warn != null) {
                    warn.accept("Invalid " + PROP_HOST + "; ignoring and using TCP remote address");
                }
            }
            int playerPps = parseClamped(props, PROP_PLAYER_PPS, DEFAULT_PLAYER_PPS, 1, 2000, warn);
            int playerKbps = parseClamped(props, PROP_PLAYER_KBPS, DEFAULT_PLAYER_KBPS, 4, 4096, warn);
            int serverPps = parseClamped(props, PROP_SERVER_PPS, DEFAULT_SERVER_PPS, 10, 200_000, warn);
            int serverKbps = parseClamped(props, PROP_SERVER_KBPS, DEFAULT_SERVER_KBPS, 16, 131_072, warn);
            return new Policy(port, bind, host, playerPps, playerKbps * 1024L, serverPps, serverKbps * 1024L);
        }

        private static int parseClamped(
            Properties props, String key, int def, int min, int max, Consumer<String> warn
        ) {
            String raw = props.getProperty(key);
            if (raw == null || raw.trim().isEmpty()) {
                return def;
            }
            try {
                long v = Long.parseLong(raw.trim());
                if (v < min || v > max) {
                    int clamped = Math.clamp(v, min, max);
                    if (warn != null) {
                        warn.accept("Clamped " + key + "=" + raw.trim() + " to " + clamped);
                    }
                    return clamped;
                }
                return (int) v;
            } catch (NumberFormatException ex) {
                if (warn != null) {
                    warn.accept("Invalid " + key + " '" + raw + "'; using default " + def);
                }
                return def;
            }
        }

        private static int parseStrictInt(String s, int min, int max) {
            int val = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') {
                    return -1;
                }
                val = val * 10 + (c - '0');
                if (val > max) {
                    return -1;
                }
            }
            return val < min ? -1 : val;
        }
    }

    /** Probe, keepalive, and timeout intervals in nanoseconds. */
    public record Timings(
        long probeIntervalNanos,
        long probeBackoffNanos,
        long keepaliveIntervalNanos,
        long timeoutNanos
    ) {
        public static Timings defaults() {
            return new Timings(
                DEFAULT_PROBE_INTERVAL_NANOS,
                DEFAULT_PROBE_BACKOFF_NANOS,
                DEFAULT_KEEPALIVE_INTERVAL_NANOS,
                DEFAULT_TIMEOUT_NANOS
            );
        }
    }

    /** Snapshot of transport counters for diagnostics and tests. */
    public record Stats(
        long udpSentData,
        long udpRecvData,
        long tcpSentData,
        long tcpRecvData,
        long droppedBadSize,
        long droppedBadHeader,
        long droppedUnknownSession,
        long droppedReplay,
        long droppedAuthFail,
        long droppedRateLimit,
        long droppedReserved,
        long droppedTxFull,
        long droppedFallbackFull,
        long droppedRxFull,
        long natRebinds
    ) {}

    /** Sink receiving encoded {@code MLN1} RX records (copied synchronously before returning). */
    public interface RxSink {
        boolean push(byte[] record, int len, boolean isData);
    }

    /** Sender delivering one encoded {@code MUC1} frame over the peer's Minecraft TCP connection. */
    public interface TcpSender {
        boolean send(int peerId, byte[] frame);
    }

    /** Returns {@code true} when {@code name} is a recognized {@code marrow.net.udp.*} property. */
    public static boolean isKnownProperty(String name) {
        return PROP_PORT.equals(name)
            || PROP_BIND.equals(name)
            || PROP_HOST.equals(name)
            || PROP_PLAYER_PPS.equals(name)
            || PROP_PLAYER_KBPS.equals(name)
            || PROP_SERVER_PPS.equals(name)
            || PROP_SERVER_KBPS.equals(name);
    }

    /** Returns {@code true} when {@code channelHash} belongs to a reserved host-only channel. */
    public static boolean isReservedChannelHash(long channelHash) {
        return channelHash == CHANNEL_HASH
            || channelHash == BulkNetScheduler.CHANNEL_HASH
            || channelHash == HANDSHAKE_CHANNEL_HASH
            || WorldIdentity.isReservedChannelHash(channelHash)
            || PackSyncCodec.isReservedChannelHash(channelHash);
    }

    /** Validates an ASCII hostname or IPv4/IPv6 literal (no whitespace, control chars, or slashes). */
    public static boolean isValidHostSyntax(String host) {
        if (host == null || host.isEmpty() || host.length() > MAX_HOST_BYTES) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '.' || c == '-' || c == ':';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Rejects unsafe UDP offer targets (wildcard, multicast, broadcast, and cross-scope
     * loopback/link-local/private redirects from a remote server's explicit advertise host).
     */
    static boolean isAllowedTarget(InetAddress target, InetAddress tcpRemote, boolean explicitHost) {
        if (target == null || target.isAnyLocalAddress() || target.isMulticastAddress()) {
            return false;
        }
        if (target instanceof Inet4Address) {
            byte[] raw = target.getAddress();
            if ((raw[0] & 0xFF) == 255 && (raw[1] & 0xFF) == 255
                && (raw[2] & 0xFF) == 255 && (raw[3] & 0xFF) == 255) {
                return false;
            }
        }
        if (explicitHost && tcpRemote != null && !tcpRemote.isLoopbackAddress()) {
            if (target.isLoopbackAddress() || target.isLinkLocalAddress()) {
                return false;
            }
            if (!tcpRemote.isSiteLocalAddress() && target.isSiteLocalAddress()) {
                return false;
            }
        }
        return true;
    }

    /** Encodes an 8-byte {@code MLN1_RX_RESET} record for {@code side}. */
    public static byte[] encodeMln1Reset(int side) {
        byte[] out = new byte[8];
        putMln1Hdr(out, MLN1_RX_RESET, side, 0);
        return out;
    }

    /** Returns the {@code MLN1} side tag ({@code 0..2}) of {@code rec[0..len)}, or {@code -1}. */
    public static int peekMln1Side(byte[] rec, int len) {
        if (rec == null || len < 8 || getLe32(rec, 0) != MLN1_MAGIC || (rec[4] & 0xFF) != MLN1_VERSION) {
            return -1;
        }
        int side = rec[6] & 0xFF;
        return side <= SIDE_BOTH ? side : -1;
    }

    /** Encodes a {@code MUC1_OFFER} TCP frame (caller must not expose to mods). */
    static byte[] encodeMuc1Offer(int udpPort, String advertiseHost, long sessionId, byte[] key) {
        byte[] hostBytes = (advertiseHost == null || advertiseHost.isEmpty())
            ? new byte[0]
            : advertiseHost.getBytes(StandardCharsets.US_ASCII);
        if (hostBytes.length > MAX_HOST_BYTES) {
            throw new IllegalArgumentException("advertiseHost too long");
        }
        byte[] out = new byte[MUC1_OFFER_FIXED_BYTES + hostBytes.length];
        putLe32(out, 0, MUC1_MAGIC);
        out[4] = (byte) MUC1_VERSION;
        out[5] = (byte) MUC1_OFFER;
        putLe16(out, 6, 0);
        putLe16(out, 8, udpPort & 0xFFFF);
        putLe16(out, 10, hostBytes.length);
        putLe64(out, 12, sessionId);
        System.arraycopy(key, 0, out, 20, KEY_BYTES);
        if (hostBytes.length > 0) {
            System.arraycopy(hostBytes, 0, out, MUC1_OFFER_FIXED_BYTES, hostBytes.length);
        }
        return out;
    }

    /** Encodes an 8-byte {@code MUC1_CLOSE} TCP frame. */
    static byte[] encodeMuc1Close() {
        byte[] out = new byte[MUC1_HDR_BYTES];
        putLe32(out, 0, MUC1_MAGIC);
        out[4] = (byte) MUC1_VERSION;
        out[5] = (byte) MUC1_CLOSE;
        return out;
    }

    /** Encodes a {@code MUC1_DATA} TCP fallback frame. */
    static byte[] encodeMuc1Data(long channel, byte[] payload, int off, int len) {
        byte[] out = new byte[MUC1_DATA_HDR_BYTES + len];
        putLe32(out, 0, MUC1_MAGIC);
        out[4] = (byte) MUC1_VERSION;
        out[5] = (byte) MUC1_DATA;
        putLe64(out, 8, channel);
        if (len > 0) {
            System.arraycopy(payload, off, out, MUC1_DATA_HDR_BYTES, len);
        }
        return out;
    }

    /**
     * Seals a single {@code MUD1} datagram for unit tests using {@code ChaCha20-Poly1305}.
     * {@code dir} is {@link #DIR_C2S} or {@link #DIR_S2C}.
     */
    static byte[] sealMud1ForTest(
        byte[] key, int dir, long sessionId, long seq, byte pktType, long word, byte[] payload
    ) throws GeneralSecurityException {
        int plen = payload != null ? payload.length : 0;
        byte[] plain = new byte[MUD1_INNER_HDR_BYTES + plen];
        plain[0] = pktType;
        putLe64(plain, 1, word);
        if (plen > 0) {
            System.arraycopy(payload, 0, plain, MUD1_INNER_HDR_BYTES, plen);
        }
        byte[] out = new byte[MUD1_HDR_BYTES + plain.length + AEAD_TAG_BYTES];
        byte[] nonce = new byte[NONCE_BYTES];
        WipeableKey wk = new WipeableKey(key);
        try {
            Cipher c = Cipher.getInstance(CIPHER_ALGO);
            int n = sealInto(c, wk, dir, sessionId, seq, plain, plain.length, nonce, out);
            return n == out.length ? out : Arrays.copyOf(out, n);
        } finally {
            wk.wipe();
            Arrays.fill(plain, (byte) 0);
            Arrays.fill(nonce, (byte) 0);
        }
    }

    private static int sealInto(
        Cipher cipher,
        WipeableKey key,
        int dir,
        long sessionId,
        long seq,
        byte[] plain,
        int plainLen,
        byte[] nonce,
        byte[] out
    ) throws GeneralSecurityException {
        putLe32(out, 0, MUD1_MAGIC);
        out[4] = (byte) MUD1_VERSION;
        out[5] = (byte) (dir & 1);
        out[6] = 0;
        out[7] = 0;
        putLe64(out, 8, sessionId);
        putLe64(out, 16, seq);
        buildNonce(nonce, dir, seq);
        cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(nonce));
        cipher.updateAAD(out, 0, MUD1_HDR_BYTES);
        int ctLen = cipher.doFinal(plain, 0, plainLen, out, MUD1_HDR_BYTES);
        return MUD1_HDR_BYTES + ctLen;
    }

    private static void buildNonce(byte[] nonce, int dir, long seq) {
        nonce[0] = (byte) (dir & 1);
        nonce[1] = 0;
        nonce[2] = 0;
        nonce[3] = 0;
        putLe64(nonce, 4, seq);
    }

    /** Zeroable 256-bit {@link SecretKey} (unlike {@code SecretKeySpec}, whose {@code destroy} throws). */
    static final class WipeableKey implements SecretKey {
        private static final long serialVersionUID = 1L;
        private final byte[] bytes;
        private volatile boolean destroyed;

        WipeableKey(byte[] src) {
            if (src == null || src.length != KEY_BYTES) {
                throw new IllegalArgumentException("Expected 32-byte key");
            }
            this.bytes = src.clone();
        }

        @Override
        public String getAlgorithm() {
            return "ChaCha20";
        }

        @Override
        public String getFormat() {
            return "RAW";
        }

        @Override
        public synchronized byte[] getEncoded() {
            if (destroyed) {
                throw new IllegalStateException("Session key has been wiped");
            }
            return bytes.clone();
        }

        @Override
        public void destroy() {
            wipe();
        }

        @Override
        public boolean isDestroyed() {
            return destroyed;
        }

        synchronized void wipe() {
            Arrays.fill(bytes, (byte) 0);
            destroyed = true;
        }

        synchronized boolean isZeroed() {
            if (!destroyed) {
                return false;
            }
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] != 0) {
                    return false;
                }
            }
            return true;
        }
    }

    /** 256-bit O(1) zero-allocation sliding anti-replay window. */
    static final class ReplayWindow {
        private long maxSeq;
        private final long[] bits = new long[4];

        boolean canAccept(long seq) {
            if (seq <= 0L || seq > MAX_SEQ) {
                return false;
            }
            if (seq > maxSeq) {
                return true;
            }
            long diff = maxSeq - seq;
            if (diff >= REPLAY_WINDOW_BITS) {
                return false;
            }
            int d = (int) diff;
            return (bits[d >>> 6] & (1L << (d & 63))) == 0L;
        }

        boolean accept(long seq) {
            if (!canAccept(seq)) {
                return false;
            }
            if (seq > maxSeq) {
                long shift = seq - maxSeq;
                if (shift >= REPLAY_WINDOW_BITS) {
                    bits[0] = 0L;
                    bits[1] = 0L;
                    bits[2] = 0L;
                    bits[3] = 0L;
                } else {
                    int s = (int) shift;
                    int wordShift = s >>> 6;
                    int bitShift = s & 63;
                    for (int i = 3; i >= 0; i--) {
                        int src = i - wordShift;
                        long v = 0L;
                        if (src >= 0) {
                            v = bits[src] << bitShift;
                            if (bitShift != 0 && src > 0) {
                                v |= bits[src - 1] >>> (64 - bitShift);
                            }
                        }
                        bits[i] = v;
                    }
                }
                bits[0] |= 1L;
                maxSeq = seq;
                return true;
            }
            int d = (int) (maxSeq - seq);
            bits[d >>> 6] |= (1L << (d & 63));
            return true;
        }
    }

    /** Zero-allocation dual packet/byte token bucket. */
    static final class TokenBucket {
        private double pktRate;
        private double pktCap;
        private double byteRate;
        private double byteCap;
        private double pktTokens;
        private double byteTokens;
        private long lastNanos;

        TokenBucket(int pps, long bps, long nowNanos) {
            this.pktRate = Math.max(1, pps);
            this.pktCap = this.pktRate;
            this.byteRate = Math.max(1L, bps);
            this.byteCap = this.byteRate;
            this.pktTokens = this.pktCap;
            this.byteTokens = this.byteCap;
            this.lastNanos = nowNanos;
        }

        synchronized void reconfigure(int pps, long bps) {
            this.pktRate = Math.max(1, pps);
            this.pktCap = this.pktRate;
            this.byteRate = Math.max(1L, bps);
            this.byteCap = this.byteRate;
            if (this.pktTokens > this.pktCap) {
                this.pktTokens = this.pktCap;
            }
            if (this.byteTokens > this.byteCap) {
                this.byteTokens = this.byteCap;
            }
        }

        synchronized boolean tryConsume(long nowNanos, int bytes) {
            long dt = nowNanos - lastNanos;
            if (dt > 0L) {
                double sec = Math.min(dt, 1_000_000_000L) * 1.0e-9;
                pktTokens = Math.min(pktCap, pktTokens + sec * pktRate);
                byteTokens = Math.min(byteCap, byteTokens + sec * byteRate);
                lastNanos = nowNanos;
            }
            if (pktTokens < 1.0 || byteTokens < bytes) {
                return false;
            }
            pktTokens -= 1.0;
            byteTokens -= bytes;
            return true;
        }
    }

    /** Immutable copy-on-write primitive {@code long -> Session} table (zero boxing on lookup). */
    private static final class SessionTable {
        static final SessionTable EMPTY = new SessionTable(new long[16], new Session[16]);
        private final long[] keys;
        private final Session[] vals;
        private final int mask;

        private SessionTable(long[] keys, Session[] vals) {
            this.keys = keys;
            this.vals = vals;
            this.mask = keys.length - 1;
        }

        static SessionTable build(Map<Integer, PeerState> peers) {
            int count = 0;
            for (PeerState p : peers.values()) {
                if (p.session != null && !p.session.closed) {
                    count++;
                }
            }
            if (count == 0) {
                return EMPTY;
            }
            int cap = 16;
            while (cap < count * 2) {
                cap <<= 1;
            }
            long[] ks = new long[cap];
            Session[] vs = new Session[cap];
            int m = cap - 1;
            for (PeerState p : peers.values()) {
                Session s = p.session;
                if (s == null || s.closed) {
                    continue;
                }
                int idx = mixIndex(s.sessionId, m);
                while (ks[idx] != 0L) {
                    idx = (idx + 1) & m;
                }
                ks[idx] = s.sessionId;
                vs[idx] = s;
            }
            return new SessionTable(ks, vs);
        }

        Session get(long sessionId) {
            if (sessionId == 0L) {
                return null;
            }
            int idx = mixIndex(sessionId, mask);
            for (int probe = 0; probe <= mask; probe++) {
                long k = keys[idx];
                if (k == 0L) {
                    return null;
                }
                if (k == sessionId) {
                    return vals[idx];
                }
                idx = (idx + 1) & mask;
            }
            return null;
        }

        private static int mixIndex(long k, int mask) {
            long z = k + 0x9E37_79B9_7F4A_7C15L;
            z = (z ^ (z >>> 30)) * 0xBF58_476D_1CE4_E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D0_49BB_1331_11EBL;
            z ^= (z >>> 31);
            return ((int) z) & mask;
        }
    }

    static final class Session {
        final int peerId;
        final long sessionId;
        final WipeableKey key;
        final ReplayWindow replay = new ReplayWindow();
        final TokenBucket preAuthBucket;
        final TokenBucket pongBucket;
        final AtomicLong txSeq = new AtomicLong(0L);
        volatile InetSocketAddress remoteAddr;
        volatile long highestAuthSeq;
        volatile long lastRxNanos;
        volatile boolean udpActive;
        volatile boolean everVerified;
        volatile boolean closed;
        // Client-side probe tracking (accessed on worker thread).
        long lastPingSentNanos;
        boolean sentAnyPing;
        int unansweredProbes;
        long lastPingNonce;
        long prevPingNonce;

        Session(int peerId, long sessionId, byte[] rawKey, Policy policy, long nowNanos) {
            this.peerId = peerId;
            this.sessionId = sessionId;
            this.key = new WipeableKey(rawKey);
            int prePps = (int) Math.min((long) policy.serverPps, Math.max(32L, (long) policy.playerPps * 4L));
            long preBps = Math.min(policy.serverBps, Math.max(64L * 1024L, policy.playerBps * 4L));
            this.preAuthBucket = new TokenBucket(prePps, preBps, nowNanos);
            this.pongBucket = new TokenBucket(MAX_PONG_PPS, MAX_PONG_PPS * 256L, nowNanos);
        }

        long nextTxSeq() {
            long s = txSeq.incrementAndGet();
            if (s <= 0L || s > MAX_SEQ) {
                return -1L;
            }
            return s;
        }

        boolean isUdpUsable(long nowNanos, long timeoutNanos) {
            if (closed || !udpActive || remoteAddr == null) {
                return false;
            }
            if (nowNanos - lastRxNanos > timeoutNanos) {
                udpActive = false;
                return false;
            }
            return true;
        }

        void closeAndWipe() {
            closed = true;
            udpActive = false;
            key.wipe();
        }
    }

    private static final class PeerState {
        final int peerId;
        boolean memoryLocal;
        Session session;
        byte[] pendingControl;
        final ArrayDeque<byte[]> tcpFallbackQueue = new ArrayDeque<>();
        final TokenBucket rxDataBucket;
        final TokenBucket txDataBucket;
        byte publishedTransport = TRANSPORT_NONE;

        PeerState(int peerId, boolean memoryLocal, Policy policy, long nowNanos) {
            this.peerId = peerId;
            this.memoryLocal = memoryLocal;
            this.rxDataBucket = new TokenBucket(policy.playerPps, policy.playerBps, nowNanos);
            this.txDataBucket = new TokenBucket(policy.playerPps, policy.playerBps, nowNanos);
        }

        byte currentTransport(long nowNanos, long timeoutNanos) {
            Session s = this.session;
            if (!memoryLocal && s != null && s.isUdpUsable(nowNanos, timeoutNanos)) {
                return TRANSPORT_UDP;
            }
            return TRANSPORT_TCP;
        }

        void clearPendingControl() {
            if (pendingControl != null) {
                Arrays.fill(pendingControl, (byte) 0);
                pendingControl = null;
            }
        }
    }

    private record UdpTxItem(Session session, long channel, byte[] payload) {}

    private record RxFrame(int senderId, long channel, byte transport, byte[] payload) {}

    private final class UdpWorker implements Runnable {
        final boolean isServer;
        final Session clientSession;
        final String clientAdvHost;
        final int clientPort;
        final InetAddress clientTcpRemote;
        volatile DatagramChannel channel;
        volatile Selector selector;
        volatile int boundPort;
        volatile boolean stopped;
        volatile Thread thread;

        UdpWorker(DatagramChannel serverChannel, Selector serverSelector, int boundPort) {
            this.isServer = true;
            this.clientSession = null;
            this.clientAdvHost = "";
            this.clientPort = 0;
            this.clientTcpRemote = null;
            this.channel = serverChannel;
            this.selector = serverSelector;
            this.boundPort = boundPort;
        }

        UdpWorker(Session clientSession, String advHost, int port, InetAddress tcpRemote) {
            this.isServer = false;
            this.clientSession = clientSession;
            this.clientAdvHost = advHost;
            this.clientPort = port;
            this.clientTcpRemote = tcpRemote;
        }

        void wakeup() {
            Selector sel = this.selector;
            if (sel != null) {
                sel.wakeup();
            }
        }

        void requestStop() {
            stopped = true;
            Selector sel = this.selector;
            if (sel != null) {
                sel.wakeup();
            }
            DatagramChannel ch = this.channel;
            if (ch != null) {
                try {
                    ch.close();
                } catch (IOException ignored) {
                    // Closing on shutdown.
                }
            }
            if (sel != null) {
                try {
                    sel.close();
                } catch (IOException ignored) {
                    // Closing on shutdown.
                }
            }
        }

        void awaitStop() {
            Thread t = this.thread;
            if (t != null && t != Thread.currentThread()) {
                try {
                    t.join(WORKER_JOIN_TIMEOUT_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public void run() {
            if (!isServer && !openClientSocket()) {
                return;
            }
            final Cipher encCipher;
            final Cipher decCipher;
            try {
                encCipher = Cipher.getInstance(CIPHER_ALGO);
                decCipher = Cipher.getInstance(CIPHER_ALGO);
            } catch (GeneralSecurityException ex) {
                emitWarn("ChaCha20-Poly1305 unavailable; staying on TCP fallback: " + ex.getMessage());
                requestStop();
                return;
            }
            final byte[] nonce = new byte[NONCE_BYTES];
            final byte[] rxBytes = new byte[MAX_WIRE_BYTES + 1];
            final ByteBuffer rxBuf = ByteBuffer.wrap(rxBytes);
            final byte[] plainBuf = new byte[MAX_PLAINTEXT_BYTES];
            final byte[] txPlainBuf = new byte[MAX_PLAINTEXT_BYTES];
            final byte[] txBytes = new byte[MAX_WIRE_BYTES];
            final ByteBuffer txBuf = ByteBuffer.wrap(txBytes);
            final int txDir = isServer ? DIR_S2C : DIR_C2S;
            try {
                while (!stopped) {
                    DatagramChannel ch = this.channel;
                    Selector sel = this.selector;
                    if (ch == null || sel == null || !ch.isOpen() || !sel.isOpen()) {
                        break;
                    }
                    long now = clock.getAsLong();
                    if (!isServer) {
                        maybeSendClientPing(ch, encCipher, clientSession, now, nonce, txPlainBuf, txBytes, txBuf);
                    }
                    drainUdpTx(ch, encCipher, txDir, nonce, txPlainBuf, txBytes, txBuf);
                    for (int i = 0; i < MAX_RX_PER_LOOP && !stopped; i++) {
                        rxBuf.clear();
                        SocketAddress src;
                        try {
                            src = ch.receive(rxBuf);
                        } catch (ClosedChannelException ex) {
                            break;
                        } catch (IOException ex) {
                            // Ignore transient ICMP unreachable / UDP receive errors.
                            break;
                        }
                        if (src == null) {
                            break;
                        }
                        int len = rxBuf.position();
                        if (src instanceof InetSocketAddress isa) {
                            handleInboundDatagram(
                                ch, encCipher, decCipher, isa, rxBytes, len,
                                clock.getAsLong(), nonce, plainBuf, txPlainBuf, txBytes, txBuf
                            );
                        }
                    }
                    if (stopped) {
                        break;
                    }
                    long waitMs = computeSelectWaitMs(clock.getAsLong());
                    try {
                        sel.select(waitMs);
                        sel.selectedKeys().clear();
                    } catch (ClosedSelectorException | ClosedChannelException ex) {
                        break;
                    } catch (IOException ex) {
                        if (stopped) {
                            break;
                        }
                    }
                }
            } finally {
                Arrays.fill(nonce, (byte) 0);
                Arrays.fill(rxBytes, (byte) 0);
                Arrays.fill(plainBuf, (byte) 0);
                Arrays.fill(txPlainBuf, (byte) 0);
                Arrays.fill(txBytes, (byte) 0);
                requestStop();
            }
        }

        private boolean openClientSocket() {
            boolean explicit = clientAdvHost != null && !clientAdvHost.isEmpty();
            InetAddress target;
            try {
                target = explicit ? InetAddress.getByName(clientAdvHost) : clientTcpRemote;
            } catch (IOException ex) {
                emitWarn("Could not resolve UDP host '" + clientAdvHost + "'; staying on TCP fallback");
                return false;
            }
            if (stopped || clientSession.closed) {
                return false;
            }
            if (!isAllowedTarget(target, clientTcpRemote, explicit)) {
                emitWarn("Rejected unsafe UDP offer target; staying on TCP fallback");
                return false;
            }
            DatagramChannel ch = null;
            Selector sel = null;
            try {
                StandardProtocolFamily fam = (target instanceof Inet6Address)
                    ? StandardProtocolFamily.INET6
                    : StandardProtocolFamily.INET;
                ch = DatagramChannel.open(fam);
                ch.configureBlocking(false);
                ch.bind(new InetSocketAddress(0));
                sel = Selector.open();
                ch.register(sel, SelectionKey.OP_READ);
                if (stopped || clientSession.closed) {
                    closeQuietly(sel, ch);
                    return false;
                }
                SocketAddress local = ch.getLocalAddress();
                this.boundPort = (local instanceof InetSocketAddress isa) ? isa.getPort() : 0;
                this.channel = ch;
                this.selector = sel;
                clientSession.remoteAddr = new InetSocketAddress(target, clientPort);
                if (stopped || clientSession.closed) {
                    requestStop();
                    return false;
                }
                return true;
            } catch (IOException ex) {
                closeQuietly(sel, ch);
                emitWarn("Failed to open client UDP socket; staying on TCP fallback: " + ex.getMessage());
                return false;
            }
        }

        private long computeSelectWaitMs(long nowNanos) {
            if (isServer) {
                return 250L;
            }
            if (clientSession == null || clientSession.closed) {
                return 100L;
            }
            long interval = clientPingInterval(clientSession, nowNanos);
            long elapsed = clientSession.sentAnyPing ? (nowNanos - clientSession.lastPingSentNanos) : interval;
            long remNanos = interval - elapsed;
            if (remNanos <= 1_000_000L) {
                return 1L;
            }
            return Math.min(250L, (remNanos + 999_999L) / 1_000_000L);
        }
    }

    private final boolean serverSide;
    private final Timings timings;
    private final LongSupplier clock;
    private final Consumer<String> warnSink;
    private final SecureRandom rng = new SecureRandom();
    private final Object stateLock = new Object();
    private final Map<Integer, PeerState> peers = new HashMap<>();
    private final Set<Integer> pendingRemovedPeers = new HashSet<>();
    private final ArrayDeque<UdpTxItem> udpTxQueue = new ArrayDeque<>();
    private final ArrayDeque<RxFrame> rxQueue = new ArrayDeque<>();
    private final byte[] flushScratch = new byte[MAX_MLN1_RECORD_BYTES];
    private final TokenBucket globalPreAuthBucket;
    private final TokenBucket globalRxDataBucket;
    private final TokenBucket globalTxDataBucket;

    private volatile Policy policy;
    private volatile SessionTable sessionTable = SessionTable.EMPTY;
    private volatile UdpWorker worker;
    private boolean pendingReset;
    private boolean closed;

    // Atomic counters (zero allocation, readable from any thread).
    private final AtomicLong udpSentData = new AtomicLong();
    private final AtomicLong udpRecvData = new AtomicLong();
    private final AtomicLong tcpSentData = new AtomicLong();
    private final AtomicLong tcpRecvData = new AtomicLong();
    private final AtomicLong droppedBadSize = new AtomicLong();
    private final AtomicLong droppedBadHeader = new AtomicLong();
    private final AtomicLong droppedUnknownSession = new AtomicLong();
    private final AtomicLong droppedReplay = new AtomicLong();
    private final AtomicLong droppedAuthFail = new AtomicLong();
    private final AtomicLong droppedRateLimit = new AtomicLong();
    private final AtomicLong droppedReserved = new AtomicLong();
    private final AtomicLong droppedTxFull = new AtomicLong();
    private final AtomicLong droppedFallbackFull = new AtomicLong();
    private final AtomicLong droppedRxFull = new AtomicLong();
    private final AtomicLong natRebinds = new AtomicLong();

    /** Creates a transport with default timings and {@link System#nanoTime()}. */
    public LossyNetTransport(boolean serverSide, Policy policy, Consumer<String> warnSink) {
        this(serverSide, policy, Timings.defaults(), System::nanoTime, warnSink);
    }

    /** Creates a transport with custom timings and monotonic clock (used by deterministic tests). */
    public LossyNetTransport(
        boolean serverSide,
        Policy policy,
        Timings timings,
        LongSupplier clock,
        Consumer<String> warnSink
    ) {
        this.serverSide = serverSide;
        this.policy = Objects.requireNonNull(policy, "policy");
        this.timings = Objects.requireNonNull(timings, "timings");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.warnSink = warnSink;
        long now = clock.getAsLong();
        int prePps = (int) Math.min(400_000L, Math.max(64L, (long) policy.serverPps * 2L));
        long preBps = Math.max(128L * 1024L, policy.serverBps * 2L);
        this.globalPreAuthBucket = new TokenBucket(prePps, preBps, now);
        this.globalRxDataBucket = new TokenBucket(policy.serverPps, policy.serverBps, now);
        this.globalTxDataBucket = new TokenBucket(policy.serverPps, policy.serverBps, now);
    }

    public boolean isServerSide() {
        return serverSide;
    }

    public Policy policy() {
        return policy;
    }

    /** Updates rate-limit and UDP policy; caller triggers {@link #startServerFromPolicy()} or {@link #stopUdp()}. */
    public void setPolicy(Policy next) {
        Objects.requireNonNull(next, "policy");
        synchronized (stateLock) {
            this.policy = next;
            int prePps = (int) Math.min(400_000L, Math.max(64L, (long) next.serverPps * 2L));
            long preBps = Math.max(128L * 1024L, next.serverBps * 2L);
            globalPreAuthBucket.reconfigure(prePps, preBps);
            globalRxDataBucket.reconfigure(next.serverPps, next.serverBps);
            globalTxDataBucket.reconfigure(next.serverPps, next.serverBps);
            for (PeerState p : peers.values()) {
                p.rxDataBucket.reconfigure(next.playerPps, next.playerBps);
                p.txDataBucket.reconfigure(next.playerPps, next.playerBps);
                if (p.session != null) {
                    int sPrePps = (int) Math.min((long) next.serverPps, Math.max(32L, (long) next.playerPps * 4L));
                    long sPreBps = Math.min(next.serverBps, Math.max(64L * 1024L, next.playerBps * 4L));
                    p.session.preAuthBucket.reconfigure(sPrePps, sPreBps);
                }
            }
        }
    }

    /** Starts the server UDP listener only when {@link Policy#udpEnabled()} is {@code true}. */
    public boolean startServerFromPolicy() throws IOException {
        if (!serverSide) {
            return false;
        }
        Policy p = this.policy;
        if (!p.udpEnabled()) {
            return false;
        }
        startServer(p.bindHost, p.port);
        return true;
    }

    /**
     * Binds and starts the server UDP socket. Passing {@code port == 0} binds an OS-assigned
     * ephemeral port (intended for loopback tests; production uses {@link #startServerFromPolicy()}).
     */
    public int startServer(String bindHost, int port) throws IOException {
        if (!serverSide) {
            throw new IllegalStateException("startServer called on client transport");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        stopUdp();
        DatagramChannel ch = null;
        Selector sel = null;
        final int actualPort;
        try {
            InetSocketAddress bindAddr = (bindHost == null || bindHost.isEmpty())
                ? new InetSocketAddress(port)
                : new InetSocketAddress(bindHost, port);
            if (bindAddr.isUnresolved()) {
                throw new IOException("Unresolved UDP bind host: " + bindHost);
            }
            if (bindHost != null && !bindHost.isEmpty()) {
                StandardProtocolFamily fam = (bindAddr.getAddress() instanceof Inet6Address)
                    ? StandardProtocolFamily.INET6
                    : StandardProtocolFamily.INET;
                ch = DatagramChannel.open(fam);
            } else {
                ch = DatagramChannel.open();
            }
            ch.configureBlocking(false);
            ch.bind(bindAddr);
            sel = Selector.open();
            ch.register(sel, SelectionKey.OP_READ);
            SocketAddress local = ch.getLocalAddress();
            actualPort = (local instanceof InetSocketAddress isa) ? isa.getPort() : port;
        } catch (IOException ex) {
            closeQuietly(sel, ch);
            throw ex;
        }
        UdpWorker w = new UdpWorker(ch, sel, actualPort);
        Thread t = new Thread(w, "marrow-udp-server-" + actualPort);
        t.setDaemon(true);
        w.thread = t;
        synchronized (stateLock) {
            if (closed) {
                w.requestStop();
                return 0;
            }
            this.worker = w;
            long now = clock.getAsLong();
            for (PeerState p : peers.values()) {
                if (!p.memoryLocal && (p.session == null || p.session.closed)) {
                    issueServerOfferLocked(p, actualPort, now);
                }
            }
            sessionTable = SessionTable.build(peers);
        }
        t.start();
        return actualPort;
    }

    /** Stops any active UDP socket and worker thread, wiping all session keys and keeping TCP peers. */
    public void stopUdp() {
        UdpWorker prev;
        synchronized (stateLock) {
            prev = this.worker;
            this.worker = null;
            udpTxQueue.clear();
            for (PeerState p : peers.values()) {
                if (p.session != null) {
                    p.session.closeAndWipe();
                    p.session = null;
                    if (serverSide && !p.memoryLocal) {
                        p.clearPendingControl();
                        p.pendingControl = encodeMuc1Close();
                    }
                }
            }
            sessionTable = SessionTable.EMPTY;
        }
        if (prev != null) {
            prev.requestStop();
            prev.awaitStop();
        }
    }

    /** Returns the bound local UDP port, or {@code 0} when no UDP socket is open. */
    public int boundPort() {
        UdpWorker w = this.worker;
        return (w != null && !w.stopped) ? w.boundPort : 0;
    }

    /** Returns {@code true} when a UDP socket is currently open. */
    public boolean isSocketOpen() {
        UdpWorker w = this.worker;
        if (w == null) {
            return false;
        }
        DatagramChannel ch = w.channel;
        return ch != null && ch.isOpen();
    }

    /** Returns {@code true} when the UDP worker thread is currently alive. */
    public boolean isWorkerAlive() {
        UdpWorker w = this.worker;
        if (w == null) {
            return false;
        }
        Thread t = w.thread;
        return t != null && t.isAlive();
    }

    /** Returns {@code true} when any peer, queued frame, pending update, or UDP socket exists. */
    public boolean hasAnyState() {
        synchronized (stateLock) {
            return worker != null || !peers.isEmpty() || !pendingRemovedPeers.isEmpty()
                || !rxQueue.isEmpty() || pendingReset;
        }
    }

    /** Returns the number of connected peers tracked by this transport. */
    public int peerCount() {
        synchronized (stateLock) {
            return peers.size();
        }
    }

    /** Returns the number of live (non-wiped) UDP sessions. */
    public int activeSessionCount() {
        synchronized (stateLock) {
            int n = 0;
            for (PeerState p : peers.values()) {
                if (p.session != null && !p.session.closed) {
                    n++;
                }
            }
            return n;
        }
    }

    /** Package-private lookup of a peer's key handle so tests can verify zeroing on disconnect. */
    WipeableKey sessionKeyForTest(int peerId) {
        synchronized (stateLock) {
            PeerState p = peers.get(Integer.valueOf(peerId));
            return (p != null && p.session != null) ? p.session.key : null;
        }
    }

    /** Package-private lookup of a peer's current authenticated UDP remote address for tests. */
    InetSocketAddress sessionRemoteAddrForTest(int peerId) {
        synchronized (stateLock) {
            PeerState p = peers.get(Integer.valueOf(peerId));
            return (p != null && p.session != null) ? p.session.remoteAddr : null;
        }
    }

    /** Returns a snapshot of diagnostic counters. */
    public Stats stats() {
        return new Stats(
            udpSentData.get(),
            udpRecvData.get(),
            tcpSentData.get(),
            tcpRecvData.get(),
            droppedBadSize.get(),
            droppedBadHeader.get(),
            droppedUnknownSession.get(),
            droppedReplay.get(),
            droppedAuthFail.get(),
            droppedRateLimit.get(),
            droppedReserved.get(),
            droppedTxFull.get(),
            droppedFallbackFull.get(),
            droppedRxFull.get(),
            natRebinds.get()
        );
    }

    /**
     * Marks a Marrow peer ready after {@code marrow:handshake} succeeds.
     * On a server with UDP bound, mints a fresh session and queues {@code MUC1_OFFER} for
     * non-memory peers.
     */
    public void onPeerReady(int peerId, boolean memoryLocal) {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            Integer key = Integer.valueOf(peerId);
            pendingRemovedPeers.remove(key);
            PeerState p = peers.get(key);
            long now = clock.getAsLong();
            if (p == null) {
                if (peers.size() >= MAX_PEERS) {
                    return;
                }
                p = new PeerState(peerId, memoryLocal, policy, now);
                peers.put(key, p);
            } else {
                p.memoryLocal = memoryLocal;
            }
            if (serverSide && !memoryLocal) {
                UdpWorker w = this.worker;
                if (w != null && !w.stopped && w.boundPort > 0 && (p.session == null || p.session.closed)) {
                    issueServerOfferLocked(p, w.boundPort, now);
                    sessionTable = SessionTable.build(peers);
                }
            }
        }
    }

    /** Removes a disconnected peer, wiping its UDP session key and discarding queued frames. */
    public void onPeerDisconnect(int peerId) {
        UdpWorker stopClient = null;
        synchronized (stateLock) {
            Integer key = Integer.valueOf(peerId);
            PeerState p = peers.remove(key);
            if (p == null) {
                return;
            }
            if (p.session != null) {
                p.session.closeAndWipe();
                p.session = null;
            }
            p.clearPendingControl();
            p.tcpFallbackQueue.clear();
            if (p.publishedTransport != TRANSPORT_NONE) {
                pendingRemovedPeers.add(key);
            }
            sessionTable = SessionTable.build(peers);
            if (!serverSide && peerId == SERVER_PEER_ID) {
                stopClient = this.worker;
                this.worker = null;
                udpTxQueue.clear();
            }
        }
        if (stopClient != null) {
            stopClient.requestStop();
            stopClient.awaitStop();
        }
    }

    /** Removes any server-side peers no longer present in {@code livePeerIds}. */
    public void pruneMissingPeers(Set<Integer> livePeerIds) {
        if (!serverSide || livePeerIds == null) {
            return;
        }
        synchronized (stateLock) {
            boolean changed = false;
            Iterator<Map.Entry<Integer, PeerState>> it = peers.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, PeerState> e = it.next();
                if (!livePeerIds.contains(e.getKey())) {
                    PeerState p = e.getValue();
                    if (p.session != null) {
                        p.session.closeAndWipe();
                        p.session = null;
                    }
                    p.clearPendingControl();
                    p.tcpFallbackQueue.clear();
                    if (p.publishedTransport != TRANSPORT_NONE) {
                        pendingRemovedPeers.add(e.getKey());
                    }
                    it.remove();
                    changed = true;
                }
            }
            if (changed) {
                sessionTable = SessionTable.build(peers);
            }
        }
    }

    /** Marks all peer transports dirty so they are re-published after an {@code MLN1} ring reset. */
    public void markTransportsDirty() {
        synchronized (stateLock) {
            for (PeerState p : peers.values()) {
                p.publishedTransport = TRANSPORT_NONE;
            }
        }
    }

    /** Returns the current {@code TRANSPORT_*} value for {@code peerId}, expiring stale UDP sessions. */
    public byte transportFor(int peerId) {
        long now = clock.getAsLong();
        synchronized (stateLock) {
            PeerState p = peers.get(Integer.valueOf(peerId));
            return p != null ? p.currentTransport(now, timings.timeoutNanos) : TRANSPORT_NONE;
        }
    }

    /** Expires timed-out UDP sessions and wakes the client worker if a probe/keepalive is due. */
    public void tick() {
        long now = clock.getAsLong();
        UdpWorker w;
        synchronized (stateLock) {
            for (PeerState p : peers.values()) {
                if (p.session != null && p.session.udpActive) {
                    p.session.isUdpUsable(now, timings.timeoutNanos);
                }
            }
            w = this.worker;
        }
        if (!serverSide && w != null && !w.stopped) {
            w.wakeup();
        }
    }

    /** Applies one {@code MLN1} TX record (native to JVM). Returns {@code false} if rejected. */
    public boolean applyTxRecord(byte[] rec, int len) {
        if (rec == null || len < MLN1_DATA_HDR_BYTES || len > MAX_MLN1_RECORD_BYTES) {
            return false;
        }
        if (getLe32(rec, 0) != MLN1_MAGIC || (rec[4] & 0xFF) != MLN1_VERSION) {
            return false;
        }
        if ((rec[5] & 0xFF) != MLN1_TX_SEND) {
            return false;
        }
        int side = rec[6] & 0xFF;
        if (side != (serverSide ? SIDE_SERVER : SIDE_CLIENT)) {
            return false;
        }
        int peerId = serverSide ? getLe32(rec, 8) : SERVER_PEER_ID;
        int plen = getLe32(rec, 12);
        if (plen < 0 || plen > MAX_PAYLOAD_BYTES || len != MLN1_DATA_HDR_BYTES + plen) {
            return false;
        }
        long channel = getLe64(rec, 16);
        return sendLossy(peerId, channel, rec, MLN1_DATA_HDR_BYTES, plen);
    }

    /**
     * Queues a lossy payload to {@code peerId} ({@code 0} on client = server).
     * Uses UDP when verified and fresh, or falls back automatically to the bounded TCP queue.
     */
    public boolean sendLossy(int peerId, long channel, byte[] payload, int off, int len) {
        if (payload == null || off < 0 || len < 0 || off > payload.length - len || len > MAX_PAYLOAD_BYTES) {
            droppedBadSize.incrementAndGet();
            return false;
        }
        if (isReservedChannelHash(channel)) {
            droppedReserved.incrementAndGet();
            return false;
        }
        if (serverSide && (peerId == 0 || peerId == 0x8000_0000 || peerId == 0x8000_0001 || peerId == -1)) {
            return false;
        }
        long now = clock.getAsLong();
        UdpWorker wakeWorker = null;
        synchronized (stateLock) {
            if (closed) {
                return false;
            }
            PeerState p = peers.get(Integer.valueOf(peerId));
            if (p == null) {
                return false;
            }
            if (!p.txDataBucket.tryConsume(now, len) || !globalTxDataBucket.tryConsume(now, len)) {
                droppedRateLimit.incrementAndGet();
                return false;
            }
            Session s = p.session;
            UdpWorker w = this.worker;
            if (!p.memoryLocal && s != null && w != null && !w.stopped
                && s.isUdpUsable(now, timings.timeoutNanos)) {
                byte[] copy = Arrays.copyOfRange(payload, off, off + len);
                boolean wasEmpty = udpTxQueue.isEmpty();
                if (udpTxQueue.size() >= MAX_UDP_TX_QUEUE) {
                    udpTxQueue.pollFirst();
                    droppedTxFull.incrementAndGet();
                }
                udpTxQueue.addLast(new UdpTxItem(s, channel, copy));
                if (wasEmpty) {
                    wakeWorker = w;
                }
            } else {
                byte[] frame = encodeMuc1Data(channel, payload, off, len);
                if (p.tcpFallbackQueue.size() >= MAX_TCP_FALLBACK_QUEUE_PER_PEER) {
                    p.tcpFallbackQueue.pollFirst();
                    droppedFallbackFull.incrementAndGet();
                }
                p.tcpFallbackQueue.addLast(frame);
            }
        }
        if (wakeWorker != null) {
            wakeWorker.wakeup();
        }
        return true;
    }

    /** Handles an inbound {@code marrow:udp} ({@code MUC1}) TCP payload. */
    public void onInboundTcp(int peerId, byte[] data, boolean memoryLocal, InetAddress tcpRemoteAddr) {
        if (data == null || data.length < MUC1_HDR_BYTES || data.length > MAX_MUC1_BYTES) {
            droppedBadSize.incrementAndGet();
            return;
        }
        if (getLe32(data, 0) != MUC1_MAGIC || (data[4] & 0xFF) != MUC1_VERSION) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        int type = data[5] & 0xFF;
        if (type == MUC1_OFFER) {
            if (serverSide || memoryLocal) {
                droppedBadHeader.incrementAndGet();
                return;
            }
            handleClientOffer(data, tcpRemoteAddr);
        } else if (type == MUC1_CLOSE) {
            if (serverSide || data.length != MUC1_HDR_BYTES) {
                droppedBadHeader.incrementAndGet();
                return;
            }
            stopUdp();
        } else if (type == MUC1_DATA) {
            if (data.length < MUC1_DATA_HDR_BYTES) {
                droppedBadSize.incrementAndGet();
                return;
            }
            int plen = data.length - MUC1_DATA_HDR_BYTES;
            if (plen > MAX_PAYLOAD_BYTES) {
                droppedBadSize.incrementAndGet();
                return;
            }
            long channel = getLe64(data, 8);
            if (isReservedChannelHash(channel)) {
                droppedReserved.incrementAndGet();
                return;
            }
            long now = clock.getAsLong();
            int sender = serverSide ? peerId : SERVER_PEER_ID;
            synchronized (stateLock) {
                if (closed) {
                    return;
                }
                PeerState p = peers.get(Integer.valueOf(sender));
                if (p == null) {
                    return;
                }
                if (!p.rxDataBucket.tryConsume(now, plen) || !globalRxDataBucket.tryConsume(now, plen)) {
                    droppedRateLimit.incrementAndGet();
                    return;
                }
                byte[] copy = Arrays.copyOfRange(data, MUC1_DATA_HDR_BYTES, data.length);
                enqueueRxLocked(sender, channel, TRANSPORT_TCP, copy);
                tcpRecvData.incrementAndGet();
            }
        } else {
            droppedBadHeader.incrementAndGet();
        }
    }

    private void handleClientOffer(byte[] data, InetAddress tcpRemoteAddr) {
        if (data.length < MUC1_OFFER_FIXED_BYTES) {
            droppedBadSize.incrementAndGet();
            return;
        }
        int udpPort = getLe16(data, 8);
        int hostLen = getLe16(data, 10);
        if (udpPort <= 0 || udpPort > 65535 || hostLen > MAX_HOST_BYTES
            || data.length != MUC1_OFFER_FIXED_BYTES + hostLen) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        long sessionId = getLe64(data, 12);
        if (sessionId == 0L) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        String advHost = "";
        if (hostLen > 0) {
            advHost = new String(data, MUC1_OFFER_FIXED_BYTES, hostLen, StandardCharsets.US_ASCII);
            if (!isValidHostSyntax(advHost)) {
                droppedBadHeader.incrementAndGet();
                return;
            }
        } else if (tcpRemoteAddr == null) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        byte[] rawKey = Arrays.copyOfRange(data, 20, 20 + KEY_BYTES);
        UdpWorker prev;
        UdpWorker next = null;
        try {
            synchronized (stateLock) {
                if (closed) {
                    return;
                }
                long now = clock.getAsLong();
                Integer key = Integer.valueOf(SERVER_PEER_ID);
                pendingRemovedPeers.remove(key);
                PeerState p = peers.get(key);
                if (p == null) {
                    p = new PeerState(SERVER_PEER_ID, false, policy, now);
                    peers.put(key, p);
                }
                if (p.memoryLocal) {
                    return;
                }
                if (p.session != null) {
                    p.session.closeAndWipe();
                }
                prev = this.worker;
                udpTxQueue.clear();
                Session s = new Session(SERVER_PEER_ID, sessionId, rawKey, policy, now);
                p.session = s;
                sessionTable = SessionTable.build(peers);
                next = new UdpWorker(s, advHost, udpPort, tcpRemoteAddr);
                Thread t = new Thread(next, "marrow-udp-client");
                t.setDaemon(true);
                next.thread = t;
                this.worker = next;
            }
        } finally {
            Arrays.fill(rawKey, (byte) 0);
        }
        if (prev != null) {
            prev.requestStop();
            prev.awaitStop();
        }
        if (!next.stopped) {
            next.thread.start();
        }
    }

    /**
     * Drains pending {@code MUC1} control frames and (while {@code isPeerWritable} returns
     * {@code true}) bounded TCP fallback {@code MUC1_DATA} frames.
     */
    public int drainTcpOutbound(IntPredicate isPeerWritable, TcpSender sender) {
        Objects.requireNonNull(isPeerWritable, "isPeerWritable");
        Objects.requireNonNull(sender, "sender");
        List<Integer> ids;
        synchronized (stateLock) {
            if (peers.isEmpty()) {
                return 0;
            }
            ids = new ArrayList<>(peers.keySet());
        }
        int sent = 0;
        for (int i = 0; i < ids.size(); i++) {
            int peerId = ids.get(i).intValue();
            byte[] ctrl;
            synchronized (stateLock) {
                PeerState p = peers.get(ids.get(i));
                if (p == null) {
                    continue;
                }
                ctrl = p.pendingControl;
                p.pendingControl = null;
            }
            if (ctrl != null) {
                if (sender.send(peerId, ctrl)) {
                    sent++;
                } else {
                    synchronized (stateLock) {
                        PeerState p = peers.get(ids.get(i));
                        if (p != null && p.pendingControl == null) {
                            p.pendingControl = ctrl;
                        } else {
                            Arrays.fill(ctrl, (byte) 0);
                        }
                    }
                    continue;
                }
            }
            if (!isPeerWritable.test(peerId)) {
                continue;
            }
            for (int n = 0; n < MAX_TCP_FALLBACK_QUEUE_PER_PEER; n++) {
                byte[] frame;
                synchronized (stateLock) {
                    PeerState p = peers.get(ids.get(i));
                    if (p == null || p.tcpFallbackQueue.isEmpty()) {
                        break;
                    }
                    frame = p.tcpFallbackQueue.pollFirst();
                }
                if (sender.send(peerId, frame)) {
                    tcpSentData.incrementAndGet();
                    sent++;
                } else {
                    break;
                }
                if (!isPeerWritable.test(peerId)) {
                    break;
                }
            }
        }
        return sent;
    }

    /** Flushes pending {@code MLN1} reset, transport updates, and inbound data frames into {@code sink}. */
    public int flushRx(RxSink sink) {
        Objects.requireNonNull(sink, "sink");
        int side = serverSide ? SIDE_SERVER : SIDE_CLIENT;
        long now = clock.getAsLong();
        int pushed = 0;
        synchronized (stateLock) {
            if (pendingReset) {
                putMln1Hdr(flushScratch, MLN1_RX_RESET, side, 0);
                if (!sink.push(flushScratch, 8, false)) {
                    return pushed;
                }
                pendingReset = false;
                pushed++;
            }
            if (!pendingRemovedPeers.isEmpty()) {
                Iterator<Integer> it = pendingRemovedPeers.iterator();
                while (it.hasNext()) {
                    int pid = it.next().intValue();
                    putMln1Transport(flushScratch, side, pid, TRANSPORT_NONE);
                    if (!sink.push(flushScratch, 16, false)) {
                        return pushed;
                    }
                    it.remove();
                    pushed++;
                }
            }
            for (PeerState p : peers.values()) {
                byte cur = p.currentTransport(now, timings.timeoutNanos);
                if (cur != p.publishedTransport) {
                    putMln1Transport(flushScratch, side, p.peerId, cur);
                    if (!sink.push(flushScratch, 16, false)) {
                        return pushed;
                    }
                    p.publishedTransport = cur;
                    pushed++;
                }
            }
            while (!rxQueue.isEmpty()) {
                RxFrame f = rxQueue.pollFirst();
                int plen = f.payload.length;
                putMln1Hdr(flushScratch, MLN1_RX_DATA, side, f.transport);
                putLe32(flushScratch, 8, f.senderId);
                putLe32(flushScratch, 12, plen);
                putLe64(flushScratch, 16, f.channel);
                if (plen > 0) {
                    System.arraycopy(f.payload, 0, flushScratch, MLN1_DATA_HDR_BYTES, plen);
                }
                if (sink.push(flushScratch, MLN1_DATA_HDR_BYTES + plen, true)) {
                    pushed++;
                } else {
                    droppedRxFull.incrementAndGet();
                }
            }
        }
        return pushed;
    }

    /** Clears all peers, queues, and UDP sockets on world stop/disconnect (instance remains reusable). */
    public void resetWorld() {
        UdpWorker prev;
        synchronized (stateLock) {
            prev = this.worker;
            this.worker = null;
            for (PeerState p : peers.values()) {
                if (p.session != null) {
                    p.session.closeAndWipe();
                    p.session = null;
                }
                p.clearPendingControl();
                p.tcpFallbackQueue.clear();
            }
            peers.clear();
            pendingRemovedPeers.clear();
            udpTxQueue.clear();
            rxQueue.clear();
            sessionTable = SessionTable.EMPTY;
            pendingReset = true;
        }
        if (prev != null) {
            prev.requestStop();
            prev.awaitStop();
        }
    }

    /** Permanently closes this transport, wiping all keys and joining its UDP worker thread. */
    @Override
    public void close() {
        synchronized (stateLock) {
            closed = true;
        }
        resetWorld();
        synchronized (stateLock) {
            pendingReset = false;
            Arrays.fill(flushScratch, (byte) 0);
        }
    }

    private void issueServerOfferLocked(PeerState p, int udpPort, long nowNanos) {
        if (p.session != null) {
            p.session.closeAndWipe();
        }
        long sid;
        do {
            sid = rng.nextLong();
        } while (sid == 0L || hasSessionIdLocked(sid));
        byte[] rawKey = new byte[KEY_BYTES];
        rng.nextBytes(rawKey);
        try {
            p.session = new Session(p.peerId, sid, rawKey, policy, nowNanos);
            p.clearPendingControl();
            p.pendingControl = encodeMuc1Offer(udpPort, policy.advertiseHost, sid, rawKey);
        } finally {
            Arrays.fill(rawKey, (byte) 0);
        }
    }

    private boolean hasSessionIdLocked(long sid) {
        for (PeerState p : peers.values()) {
            if (p.session != null && p.session.sessionId == sid) {
                return true;
            }
        }
        return false;
    }

    private long clientPingInterval(Session s, long nowNanos) {
        if (s.isUdpUsable(nowNanos, timings.timeoutNanos)) {
            return timings.keepaliveIntervalNanos;
        }
        return s.unansweredProbes >= FAST_PROBE_COUNT
            ? timings.probeBackoffNanos
            : timings.probeIntervalNanos;
    }

    private void maybeSendClientPing(
        DatagramChannel ch,
        Cipher encCipher,
        Session s,
        long nowNanos,
        byte[] nonce,
        byte[] txPlainBuf,
        byte[] txBytes,
        ByteBuffer txBuf
    ) {
        if (s == null || s.closed) {
            return;
        }
        InetSocketAddress dst = s.remoteAddr;
        if (dst == null) {
            return;
        }
        long interval = clientPingInterval(s, nowNanos);
        if (s.sentAnyPing && (nowNanos - s.lastPingSentNanos) < interval) {
            return;
        }
        long seq = s.nextTxSeq();
        if (seq < 0L) {
            s.closeAndWipe();
            return;
        }
        long echo;
        do {
            echo = rng.nextLong();
        } while (echo == 0L);
        s.prevPingNonce = s.lastPingNonce;
        s.lastPingNonce = echo;
        s.lastPingSentNanos = nowNanos;
        s.sentAnyPing = true;
        if (!s.udpActive && s.unansweredProbes < Integer.MAX_VALUE) {
            s.unansweredProbes++;
        }
        txPlainBuf[0] = PKT_PING;
        putLe64(txPlainBuf, 1, echo);
        sendSealed(ch, encCipher, s, DIR_C2S, seq, dst, txPlainBuf, MUD1_INNER_HDR_BYTES, nonce, txBytes, txBuf);
    }

    private void drainUdpTx(
        DatagramChannel ch,
        Cipher encCipher,
        int txDir,
        byte[] nonce,
        byte[] txPlainBuf,
        byte[] txBytes,
        ByteBuffer txBuf
    ) {
        for (int i = 0; i < MAX_UDP_TX_QUEUE; i++) {
            UdpTxItem item;
            synchronized (stateLock) {
                item = udpTxQueue.pollFirst();
            }
            if (item == null) {
                break;
            }
            Session s = item.session;
            if (s.closed) {
                continue;
            }
            InetSocketAddress dst = s.remoteAddr;
            if (dst == null) {
                continue;
            }
            long seq = s.nextTxSeq();
            if (seq < 0L) {
                s.closeAndWipe();
                continue;
            }
            int plen = item.payload.length;
            txPlainBuf[0] = PKT_DATA;
            putLe64(txPlainBuf, 1, item.channel);
            if (plen > 0) {
                System.arraycopy(item.payload, 0, txPlainBuf, MUD1_INNER_HDR_BYTES, plen);
            }
            if (sendSealed(ch, encCipher, s, txDir, seq, dst, txPlainBuf, MUD1_INNER_HDR_BYTES + plen, nonce, txBytes, txBuf)) {
                udpSentData.incrementAndGet();
            }
        }
    }

    private boolean sendSealed(
        DatagramChannel ch,
        Cipher encCipher,
        Session s,
        int dir,
        long seq,
        InetSocketAddress dst,
        byte[] plain,
        int plainLen,
        byte[] nonce,
        byte[] txBytes,
        ByteBuffer txBuf
    ) {
        final int wireLen;
        try {
            wireLen = sealInto(encCipher, s.key, dir, s.sessionId, seq, plain, plainLen, nonce, txBytes);
        } catch (GeneralSecurityException | IllegalStateException ex) {
            return false;
        }
        txBuf.clear();
        txBuf.limit(wireLen);
        try {
            return ch.send(txBuf, dst) > 0;
        } catch (IOException ex) {
            return false;
        }
    }

    private void handleInboundDatagram(
        DatagramChannel ch,
        Cipher encCipher,
        Cipher decCipher,
        InetSocketAddress src,
        byte[] rxBytes,
        int len,
        long nowNanos,
        byte[] nonce,
        byte[] plainBuf,
        byte[] txPlainBuf,
        byte[] txBytes,
        ByteBuffer txBuf
    ) {
        // 1. O(1) zero-allocation size and header checks.
        if (len < MIN_WIRE_BYTES || len > MAX_WIRE_BYTES) {
            droppedBadSize.incrementAndGet();
            return;
        }
        if (getLe32(rxBytes, 0) != MUD1_MAGIC || (rxBytes[4] & 0xFF) != MUD1_VERSION) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        int flags = rxBytes[5] & 0xFF;
        if ((flags & ~1) != 0 || rxBytes[6] != 0 || rxBytes[7] != 0) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        int expectedDir = serverSide ? DIR_C2S : DIR_S2C;
        if ((flags & 1) != expectedDir) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        long sessionId = getLe64(rxBytes, 8);
        long seq = getLe64(rxBytes, 16);
        if (sessionId == 0L || seq <= 0L || seq > MAX_SEQ) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        // 2. Global pre-auth rate limit before lookup or AEAD.
        if (!globalPreAuthBucket.tryConsume(nowNanos, len)) {
            droppedRateLimit.incrementAndGet();
            return;
        }
        // 3. O(1) zero-boxing session lookup.
        Session s = sessionTable.get(sessionId);
        if (s == null || s.closed) {
            droppedUnknownSession.incrementAndGet();
            return;
        }
        // Client pins inbound packets to the configured server endpoint.
        if (!serverSide) {
            InetSocketAddress expected = s.remoteAddr;
            if (expected == null || !expected.equals(src)) {
                droppedAuthFail.incrementAndGet();
                return;
            }
        }
        // 4. Read-only replay window pre-check (never advances before AEAD passes).
        if (!s.replay.canAccept(seq)) {
            droppedReplay.incrementAndGet();
            return;
        }
        // 5. Per-session pre-auth bucket protects CPU while leaving headroom above data limit.
        if (!s.preAuthBucket.tryConsume(nowNanos, len)) {
            droppedRateLimit.incrementAndGet();
            return;
        }
        // 6. Authenticate and decrypt with ChaCha20-Poly1305.
        final int plainLen;
        try {
            buildNonce(nonce, expectedDir, seq);
            decCipher.init(Cipher.DECRYPT_MODE, s.key, new IvParameterSpec(nonce));
            decCipher.updateAAD(rxBytes, 0, MUD1_HDR_BYTES);
            plainLen = decCipher.doFinal(rxBytes, MUD1_HDR_BYTES, len - MUD1_HDR_BYTES, plainBuf, 0);
        } catch (GeneralSecurityException | IllegalStateException ex) {
            droppedAuthFail.incrementAndGet();
            return;
        }
        if (plainLen < MUD1_INNER_HDR_BYTES || s.closed) {
            droppedBadHeader.incrementAndGet();
            return;
        }
        // 7. Commit replay window only after AEAD verification succeeds.
        if (!s.replay.accept(seq)) {
            droppedReplay.incrementAndGet();
            return;
        }
        // 8. Allow server-side NAT rebinding only on a strictly newer authenticated packet.
        if (seq > s.highestAuthSeq) {
            s.highestAuthSeq = seq;
            if (serverSide) {
                InetSocketAddress prev = s.remoteAddr;
                if (prev == null) {
                    s.remoteAddr = src;
                } else if (!prev.equals(src)) {
                    s.remoteAddr = src;
                    natRebinds.incrementAndGet();
                }
            }
        }
        byte pktType = plainBuf[0];
        if (pktType == PKT_PING) {
            if (!serverSide || plainLen != MUD1_INNER_HDR_BYTES) {
                droppedBadHeader.incrementAndGet();
                return;
            }
            s.lastRxNanos = nowNanos;
            s.everVerified = true;
            s.udpActive = true;
            if (!s.pongBucket.tryConsume(nowNanos, MIN_WIRE_BYTES)) {
                droppedRateLimit.incrementAndGet();
                return;
            }
            long pongSeq = s.nextTxSeq();
            if (pongSeq < 0L) {
                s.closeAndWipe();
                return;
            }
            long echo = getLe64(plainBuf, 1);
            txPlainBuf[0] = PKT_PONG;
            putLe64(txPlainBuf, 1, echo);
            sendSealed(ch, encCipher, s, DIR_S2C, pongSeq, src, txPlainBuf, MUD1_INNER_HDR_BYTES, nonce, txBytes, txBuf);
        } else if (pktType == PKT_PONG) {
            if (serverSide || plainLen != MUD1_INNER_HDR_BYTES) {
                droppedBadHeader.incrementAndGet();
                return;
            }
            long echo = getLe64(plainBuf, 1);
            if (echo == 0L || (echo != s.lastPingNonce && echo != s.prevPingNonce)) {
                droppedAuthFail.incrementAndGet();
                return;
            }
            s.lastRxNanos = nowNanos;
            s.unansweredProbes = 0;
            s.everVerified = true;
            s.udpActive = true;
        } else if (pktType == PKT_DATA) {
            if (!s.everVerified) {
                droppedAuthFail.incrementAndGet();
                return;
            }
            int payloadLen = plainLen - MUD1_INNER_HDR_BYTES;
            if (payloadLen > MAX_PAYLOAD_BYTES) {
                droppedBadSize.incrementAndGet();
                return;
            }
            long channel = getLe64(plainBuf, 1);
            if (isReservedChannelHash(channel)) {
                droppedReserved.incrementAndGet();
                return;
            }
            s.lastRxNanos = nowNanos;
            synchronized (stateLock) {
                if (closed || s.closed) {
                    return;
                }
                PeerState p = peers.get(Integer.valueOf(s.peerId));
                if (p == null || p.session != s) {
                    return;
                }
                if (!p.rxDataBucket.tryConsume(nowNanos, payloadLen)
                    || !globalRxDataBucket.tryConsume(nowNanos, payloadLen)) {
                    droppedRateLimit.incrementAndGet();
                    return;
                }
                byte[] copy = Arrays.copyOfRange(plainBuf, MUD1_INNER_HDR_BYTES, plainLen);
                enqueueRxLocked(serverSide ? s.peerId : SERVER_PEER_ID, channel, TRANSPORT_UDP, copy);
                udpRecvData.incrementAndGet();
            }
        } else {
            droppedBadHeader.incrementAndGet();
        }
    }

    private void enqueueRxLocked(int senderId, long channel, byte transport, byte[] payload) {
        if (rxQueue.size() >= MAX_RX_QUEUE) {
            rxQueue.pollFirst();
            droppedRxFull.incrementAndGet();
        }
        rxQueue.addLast(new RxFrame(senderId, channel, transport, payload));
    }

    private void emitWarn(String msg) {
        if (warnSink != null) {
            warnSink.accept(msg);
        }
    }

    private static void closeQuietly(Selector sel, DatagramChannel ch) {
        if (ch != null) {
            try {
                ch.close();
            } catch (IOException ignored) {
                // Best-effort cleanup on open failure.
            }
        }
        if (sel != null) {
            try {
                sel.close();
            } catch (IOException ignored) {
                // Best-effort cleanup on open failure.
            }
        }
    }

    private static void putMln1Hdr(byte[] dst, int op, int side, int flags) {
        putLe32(dst, 0, MLN1_MAGIC);
        dst[4] = (byte) MLN1_VERSION;
        dst[5] = (byte) op;
        dst[6] = (byte) side;
        dst[7] = (byte) flags;
    }

    private static void putMln1Transport(byte[] dst, int side, int peerId, byte transport) {
        putMln1Hdr(dst, MLN1_RX_TRANSPORT, side, 0);
        putLe32(dst, 8, peerId);
        dst[12] = transport;
        dst[13] = 0;
        dst[14] = 0;
        dst[15] = 0;
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
        b[off + 4] = (byte) (v >>> 32);
        b[off + 5] = (byte) (v >>> 40);
        b[off + 6] = (byte) (v >>> 48);
        b[off + 7] = (byte) (v >>> 56);
    }

    private static int getLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int getLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    private static long getLe64(byte[] b, int off) {
        return (b[off] & 0xFFL)
            | ((b[off + 1] & 0xFFL) << 8)
            | ((b[off + 2] & 0xFFL) << 16)
            | ((b[off + 3] & 0xFFL) << 24)
            | ((b[off + 4] & 0xFFL) << 32)
            | ((b[off + 5] & 0xFFL) << 40)
            | ((b[off + 6] & 0xFFL) << 48)
            | ((b[off + 7] & 0xFFL) << 56);
    }
}
