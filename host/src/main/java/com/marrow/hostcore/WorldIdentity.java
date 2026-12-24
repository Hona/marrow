package com.marrow.hostcore;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Pure {@code java.base} world and dimension identity persistence, domain-separated derivation,
 * {@code marrow:world_id} ({@code MWI1}) S2C framing, and lifecycle tracking for
 * {@code WorldRead.world_identity}, {@code dimension_name}, and {@code dimension_list}.
 *
 * <p>Never reads, transmits, or hashes a world's raw generation seed. Remote and LAN identities
 * are domain-separated with {@link Blake3} (first 16 bytes of BLAKE3-256) so a rogue server cannot
 * spoof a singleplayer world or another server's ID, while proxy backends and world resets behind
 * one address still receive distinct IDs.
 */
public final class WorldIdentity {
    /** Reserved optional S2C custom-payload channel carrying {@code MWI1} (never exposed to mods). */
    public static final String CHANNEL = "marrow:world_id";
    /** {@code xxh64("marrow:world_id", 0)} used to block spoofed {@code marrow:raw} frames. */
    public static final long CHANNEL_HASH = Xxh64.hash(CHANNEL);

    /** Little-endian four-byte magic {@code "MWI1"} ({@code 0x3149574D}). */
    public static final int MWI1_MAGIC = 0x3149_574D;
    /** Current {@code MWI1} wire format version. */
    public static final int MWI1_VERSION = 1;
    /** Exact wire byte length of an {@code MWI1} frame ({@code magic:u32, ver:u16, flags:u16, uuid_hi:u64, uuid_lo:u64}). */
    public static final int MWI1_BYTES = 24;

    /** Byte length of {@code WorldIdentity.world_id}. */
    public static final int WORLD_ID_BYTES = 16;
    /** Client ticks after a remote/LAN login before {@link #FLAG_HANDSHAKE_PENDING} clears without {@code MWI1}. */
    public static final int HANDSHAKE_TIMEOUT_TICKS = 40;

    /** {@code WorldIdentity.source}: disconnected or no active world. */
    public static final int SOURCE_NONE = 0;
    /** {@code WorldIdentity.source}: local singleplayer, integrated server, or dedicated server. */
    public static final int SOURCE_LOCAL = 1;
    /** {@code WorldIdentity.source}: remote server verified via {@code marrow:world_id} ({@code MWI1}). */
    public static final int SOURCE_REMOTE_MARROW = 2;
    /** {@code WorldIdentity.source}: remote server without {@code MWI1} (or awaiting handshake). */
    public static final int SOURCE_REMOTE_VANILLA = 3;
    /** {@code WorldIdentity.source}: LAN server verified via {@code marrow:world_id} ({@code MWI1}). */
    public static final int SOURCE_LAN_MARROW = 4;
    /** {@code WorldIdentity.source}: LAN server without {@code MWI1} (or awaiting handshake). */
    public static final int SOURCE_LAN_VANILLA = 5;
    /** {@code WorldIdentity.source}: Minecraft Realm. */
    public static final int SOURCE_REALM = 6;
    /** Number of defined {@code SOURCE_*} constants ({@code 0..6}). */
    public static final int SOURCE_COUNT = 7;

    /** {@code WorldIdentity.confidence}: disconnected or unknown. */
    public static final int CONFIDENCE_UNKNOWN = 0;
    /** {@code WorldIdentity.confidence}: derived heuristically from login metadata (no {@code MWI1}). */
    public static final int CONFIDENCE_HEURISTIC = 1;
    /** {@code WorldIdentity.confidence}: backed by a persisted local UUID or server {@code MWI1}. */
    public static final int CONFIDENCE_AUTHORITATIVE = 2;
    /** Number of defined {@code CONFIDENCE_*} constants ({@code 0..2}). */
    public static final int CONFIDENCE_COUNT = 3;

    /** {@code WorldIdentity.flags} bit 0: waiting up to {@link #HANDSHAKE_TIMEOUT_TICKS} for {@code MWI1}. */
    public static final int FLAG_HANDSHAKE_PENDING = 1;
    /** {@code WorldIdentity.flags} bit 1: active dimension is a flat world. */
    public static final int FLAG_IS_FLAT = 1 << 1;
    /** {@code WorldIdentity.flags} bit 2: active world is hardcore. */
    public static final int FLAG_HARDCORE = 1 << 2;
    /** Bitmask of all defined {@code FLAG_*} bits. */
    public static final int FLAG_MASK = FLAG_HANDSHAKE_PENDING | FLAG_IS_FLAT | FLAG_HARDCORE;

    /** Canonical Overworld dimension identifier. */
    public static final String DIM_OVERWORLD = "minecraft:overworld";
    /** Canonical Nether dimension identifier. */
    public static final String DIM_NETHER = "minecraft:the_nether";
    /** Canonical End dimension identifier. */
    public static final String DIM_END = "minecraft:the_end";
    /** XOR mask applied when a custom dimension's {@code hashCode()} collides with {@code -1}, {@code 0}, or {@code 1}. */
    public static final int DIM_COLLISION_XOR = 0x4000_0000;

    /** Domain tag for BLAKE3 derivation of remote/LAN Marrow world IDs. */
    public static final String DOMAIN_REMOTE_MARROW = "marrow-remote-world-v1";
    /** Domain tag for BLAKE3 derivation of remote/LAN vanilla world IDs. */
    public static final String DOMAIN_REMOTE_VANILLA = "marrow-vanilla-world-v1";

    private static final String MARROW_DIR_NAME = ".marrow";
    private static final String WORLD_ID_FILE_NAME = "world_id";
    private static final long MAX_WORLD_ID_FILE_BYTES = 4096L;
    private static final byte[] DOMAIN_REMOTE_MARROW_BYTES = DOMAIN_REMOTE_MARROW.getBytes(StandardCharsets.UTF_8);
    private static final byte[] DOMAIN_REMOTE_VANILLA_BYTES = DOMAIN_REMOTE_VANILLA.getBytes(StandardCharsets.UTF_8);
    private static final byte[] ZERO_ID = new byte[WORLD_ID_BYTES];

    private WorldIdentity() {}

    /** Decoded 24-byte {@code MWI1} S2C frame. */
    public record Mwi1Frame(int version, int flags, long uuidHi, long uuidLo) {
        /** Returns the frame's {@link UUID}. */
        public UUID uuid() {
            return new UUID(uuidHi, uuidLo);
        }
    }

    /** Immutable snapshot of the active 56-byte {@code WorldIdentity}. */
    public record Snapshot(
        byte[] worldId,
        long dimKeyHash,
        long dimTypeHash,
        long worldEpoch,
        long dimEpoch,
        int dim,
        int source,
        int confidence,
        int flags
    ) {
        /** Copies {@code worldId} defensively (must be 16 bytes, or {@code null} for all zeros). */
        public Snapshot {
            if (worldId == null) {
                worldId = new byte[WORLD_ID_BYTES];
            } else if (worldId.length != WORLD_ID_BYTES) {
                throw new IllegalArgumentException("worldId must be 16 bytes, got " + worldId.length);
            } else {
                worldId = worldId.clone();
            }
        }

        /** Returns a defensive copy of the 16-byte {@code world_id}. */
        @Override
        public byte[] worldId() {
            return worldId.clone();
        }

        /** Returns {@code true} when this snapshot represents a connected world. */
        public boolean isConnected() {
            return source != SOURCE_NONE && !isAllZero(worldId);
        }
    }

    /** Returns {@code true} when {@code channel} is the reserved {@link #CHANNEL}. */
    public static boolean isReservedChannel(String channel) {
        return CHANNEL.equals(channel);
    }

    /** Returns {@code true} when {@code chanHash} equals {@link #CHANNEL_HASH}. */
    public static boolean isReservedChannelHash(long chanHash) {
        return chanHash == CHANNEL_HASH;
    }

    /**
     * Guards a custom dimension's {@code String.hashCode()} against colliding with the three
     * reserved vanilla dimension IDs ({@code -1}, {@code 0}, {@code 1}).
     */
    public static int guardCustomDimensionId(int hash) {
        if (hash == -1 || hash == 0 || hash == 1) {
            return hash ^ DIM_COLLISION_XOR;
        }
        return hash;
    }

    /** Maps a canonical dimension identifier (such as {@code "minecraft:overworld"}) to its compact ID. */
    public static int dimensionIdForKey(String canonicalId) {
        if (canonicalId == null || canonicalId.isEmpty() || DIM_OVERWORLD.equals(canonicalId)) {
            return 0;
        }
        if (DIM_NETHER.equals(canonicalId)) {
            return -1;
        }
        if (DIM_END.equals(canonicalId)) {
            return 1;
        }
        return guardCustomDimensionId(canonicalId.hashCode());
    }

    /** Returns {@code xxh64(canonicalId, 0)}, or {@code 0L} when {@code canonicalId} is null or empty. */
    public static long hashCanonicalId(String canonicalId) {
        if (canonicalId == null || canonicalId.isEmpty()) {
            return 0L;
        }
        return Xxh64.hash(canonicalId);
    }

    /** Converts a {@link UUID} into 16 big-endian (RFC 4122) bytes. */
    public static byte[] uuidToBytes(UUID uuid) {
        byte[] out = new byte[WORLD_ID_BYTES];
        if (uuid == null) {
            return out;
        }
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
        bb.putLong(0, uuid.getMostSignificantBits());
        bb.putLong(8, uuid.getLeastSignificantBits());
        return out;
    }

    /** Returns {@code true} when {@code id} is null or every byte is {@code 0}. */
    public static boolean isAllZero(byte[] id) {
        if (id == null) {
            return true;
        }
        int acc = 0;
        for (byte b : id) {
            acc |= (b & 0xFF);
        }
        return acc == 0;
    }

    /** Returns a new non-nil random UUIDv4. */
    public static UUID mintUuid() {
        UUID u = UUID.randomUUID();
        while (u.getMostSignificantBits() == 0L && u.getLeastSignificantBits() == 0L) {
            u = UUID.randomUUID();
        }
        return u;
    }

    /**
     * Encodes a 24-byte little-endian {@code MWI1} frame for {@code serverUuid}.
     * Returns {@code null} when {@code serverUuid} is null or the nil UUID, or {@code flags != 0}.
     */
    public static byte[] encodeMwi1(UUID serverUuid, int flags) {
        if (serverUuid == null || flags != 0) {
            return null;
        }
        long hi = serverUuid.getMostSignificantBits();
        long lo = serverUuid.getLeastSignificantBits();
        if (hi == 0L && lo == 0L) {
            return null;
        }
        byte[] out = new byte[MWI1_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MWI1_MAGIC);
        bb.putShort(4, (short) MWI1_VERSION);
        bb.putShort(6, (short) flags);
        bb.putLong(8, hi);
        bb.putLong(16, lo);
        return out;
    }

    /**
     * Decodes and strictly validates a 24-byte little-endian {@code MWI1} frame.
     * Rejects wrong length, bad magic, unsupported version, non-zero reserved flags, and nil UUIDs.
     */
    public static Mwi1Frame decodeMwi1(byte[] raw) {
        if (raw == null || raw.length != MWI1_BYTES) {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != MWI1_MAGIC) {
            return null;
        }
        int ver = Short.toUnsignedInt(bb.getShort(4));
        int flags = Short.toUnsignedInt(bb.getShort(6));
        if (ver != MWI1_VERSION || flags != 0) {
            return null;
        }
        long hi = bb.getLong(8);
        long lo = bb.getLong(16);
        if (hi == 0L && lo == 0L) {
            return null;
        }
        return new Mwi1Frame(ver, flags, hi, lo);
    }

    /**
     * Derives a 16-byte domain-separated ID for a remote or LAN Marrow server using
     * {@code BLAKE3("marrow-remote-world-v1" || 0x00 || len32(key) || key || uuid_be16)[0..16]}.
     */
    public static byte[] deriveRemoteMarrowId(String remoteServerKey, UUID serverUuid) {
        if (serverUuid == null || (serverUuid.getMostSignificantBits() == 0L && serverUuid.getLeastSignificantBits() == 0L)) {
            throw new IllegalArgumentException("serverUuid must be non-nil");
        }
        String key = remoteServerKey != null ? remoteServerKey : "";
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        byte[] uuidBytes = uuidToBytes(serverUuid);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(DOMAIN_REMOTE_MARROW_BYTES, 0, DOMAIN_REMOTE_MARROW_BYTES.length);
        updateByte(h, 0);
        updateLe32(h, keyBytes.length);
        h.update(keyBytes, 0, keyBytes.length);
        h.update(uuidBytes, 0, uuidBytes.length);
        return truncateNonZero16(h.digest());
    }

    /**
     * Derives a 16-byte heuristic ID for a remote or LAN vanilla server (no seed; Minecraft 26.4.1
     * removed {@code seed} from {@code CommonPlayerSpawnInfo}) using
     * {@code BLAKE3("marrow-vanilla-world-v1" || 0x00 || len32(key) || key || count32 || sorted(len32(lvl) || lvl) || hardcore || isFlat || seaLevel_le32)[0..16]}.
     */
    public static byte[] deriveRemoteVanillaId(
        String remoteServerKey,
        Collection<String> levelIds,
        boolean hardcore,
        boolean isFlat,
        int seaLevel
    ) {
        String key = remoteServerKey != null ? remoteServerKey : "";
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        TreeSet<String> sorted = new TreeSet<>();
        if (levelIds != null) {
            for (String id : levelIds) {
                if (id != null && !id.isEmpty()) {
                    sorted.add(id);
                }
            }
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(DOMAIN_REMOTE_VANILLA_BYTES, 0, DOMAIN_REMOTE_VANILLA_BYTES.length);
        updateByte(h, 0);
        updateLe32(h, keyBytes.length);
        h.update(keyBytes, 0, keyBytes.length);
        updateLe32(h, sorted.size());
        for (String id : sorted) {
            byte[] b = id.getBytes(StandardCharsets.UTF_8);
            updateLe32(h, b.length);
            h.update(b, 0, b.length);
        }
        updateByte(h, hardcore ? 1 : 0);
        updateByte(h, isFlat ? 1 : 0);
        updateLe32(h, seaLevel);
        return truncateNonZero16(h.digest());
    }

    private static void updateByte(Blake3.Hasher h, int v) {
        byte[] one = new byte[] { (byte) v };
        h.update(one, 0, 1);
    }

    private static void updateLe32(Blake3.Hasher h, int v) {
        byte[] four = new byte[4];
        Xxh64.putLe32(four, 0, v);
        h.update(four, 0, 4);
    }

    private static byte[] truncateNonZero16(byte[] digest) {
        byte[] out = Arrays.copyOf(digest, WORLD_ID_BYTES);
        if (isAllZero(out)) {
            out[WORLD_ID_BYTES - 1] = 1;
        }
        return out;
    }

    private record PersistedId(UUID uuid, String lastFolder) {}

    /**
     * Loads or creates the persistent UUIDv4 stored in {@code <worldDir>/.marrow/world_id}.
     *
     * <p>Uses {@link LinkOption#NOFOLLOW_LINKS} and regular-file checks so symlinks and special
     * files are never followed or overwritten. When {@code last_folder} differs from the current
     * folder name and sibling {@code ../<last_folder>/.marrow/world_id} still exists with the same
     * UUID (and is not the same directory on a case-insensitive filesystem), the directory is
     * treated as a copy and receives a fresh UUIDv4. Otherwise it is treated as a rename or move,
     * keeping the UUID and updating {@code last_folder} atomically via temp file plus move.
     */
    public static UUID loadOrCreateLocalId(Path worldDir, HostDiagRing diag) {
        if (worldDir == null) {
            return mintUuid();
        }
        Path normDir = worldDir.toAbsolutePath().normalize();
        String currentFolder = normDir.getFileName() != null ? normDir.getFileName().toString() : "";
        Path marrowDir = normDir.resolve(MARROW_DIR_NAME);
        Path idFile = marrowDir.resolve(WORLD_ID_FILE_NAME);

        if (Files.exists(marrowDir, LinkOption.NOFOLLOW_LINKS)
            && !Files.isDirectory(marrowDir, LinkOption.NOFOLLOW_LINKS)) {
            warn(diag, "WORLD_ID_UNSAFE_PATH", "Refusing non-directory or symlink .marrow path: " + marrowDir);
            return mintUuid();
        }
        if (Files.exists(idFile, LinkOption.NOFOLLOW_LINKS)
            && !Files.isRegularFile(idFile, LinkOption.NOFOLLOW_LINKS)) {
            warn(diag, "WORLD_ID_UNSAFE_PATH", "Refusing non-regular or symlink world_id path: " + idFile);
            return mintUuid();
        }

        PersistedId existing = readPersistedId(marrowDir, idFile, diag);
        if (existing != null) {
            if (currentFolder.equals(existing.lastFolder())) {
                return existing.uuid();
            }
            if (isCopiedFromSibling(normDir, existing.lastFolder(), existing.uuid())) {
                UUID fresh = mintUuid();
                writePersistedIdAtomic(marrowDir, idFile, fresh, currentFolder, diag);
                return fresh;
            }
            writePersistedIdAtomic(marrowDir, idFile, existing.uuid(), currentFolder, diag);
            return existing.uuid();
        }

        UUID fresh = mintUuid();
        writePersistedIdAtomic(marrowDir, idFile, fresh, currentFolder, diag);
        return fresh;
    }

    private static boolean isCopiedFromSibling(Path normDir, String lastFolder, UUID uuid) {
        if (!isSafeSingleFolderName(lastFolder)) {
            return false;
        }
        Path parent = normDir.getParent();
        if (parent == null) {
            return false;
        }
        final Path siblingDir;
        try {
            siblingDir = parent.resolve(lastFolder).normalize();
        } catch (InvalidPathException e) {
            return false;
        }
        if (!parent.equals(siblingDir.getParent()) || siblingDir.equals(normDir)) {
            return false;
        }
        if (!Files.isDirectory(siblingDir, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            if (Files.isSameFile(siblingDir, normDir)) {
                // Case-only rename on a case-insensitive filesystem (not a copy).
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        Path sibMarrow = siblingDir.resolve(MARROW_DIR_NAME);
        Path sibFile = sibMarrow.resolve(WORLD_ID_FILE_NAME);
        PersistedId sib = readPersistedId(sibMarrow, sibFile, null);
        return sib != null && uuid.equals(sib.uuid());
    }

    static boolean isSafeSingleFolderName(String name) {
        if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c == '\0') {
                return false;
            }
        }
        return true;
    }

    private static PersistedId readPersistedId(Path marrowDir, Path idFile, HostDiagRing diag) {
        if (!Files.isDirectory(marrowDir, LinkOption.NOFOLLOW_LINKS)
            || !Files.isRegularFile(idFile, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            long size = Files.size(idFile);
            if (size <= 0L || size > MAX_WORLD_ID_FILE_BYTES) {
                warn(diag, "WORLD_ID_READ_FAIL", "Ignoring invalid world_id size " + size + " at " + idFile);
                return null;
            }
            String raw = Files.readString(idFile, StandardCharsets.UTF_8);
            return parsePersistedId(raw);
        } catch (IOException e) {
            warn(diag, "WORLD_ID_READ_FAIL", "Could not read " + idFile + ": " + e.getMessage());
            return null;
        }
    }

    private static PersistedId parsePersistedId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String ver = null;
        String uuidStr = null;
        String lastFolder = null;
        String[] lines = raw.split("\n", -1);
        for (String line : lines) {
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.isEmpty()) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = line.substring(0, eq);
            String v = line.substring(eq + 1);
            if ("version".equals(k)) {
                ver = v;
            } else if ("uuid".equals(k)) {
                uuidStr = v;
            } else if ("last_folder".equals(k)) {
                lastFolder = unescapeFolder(v);
            }
        }
        if (!"1".equals(ver) || uuidStr == null || uuidStr.length() != 36 || lastFolder == null) {
            return null;
        }
        final UUID uuid;
        try {
            uuid = UUID.fromString(uuidStr);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (uuid.getMostSignificantBits() == 0L && uuid.getLeastSignificantBits() == 0L) {
            return null;
        }
        return new PersistedId(uuid, lastFolder);
    }

    private static void writePersistedIdAtomic(
        Path marrowDir,
        Path idFile,
        UUID uuid,
        String currentFolder,
        HostDiagRing diag
    ) {
        Path tmp = null;
        try {
            if (!Files.exists(marrowDir, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(marrowDir);
            }
            if (!Files.isDirectory(marrowDir, LinkOption.NOFOLLOW_LINKS)) {
                warn(diag, "WORLD_ID_UNSAFE_PATH", "Refusing non-directory .marrow path: " + marrowDir);
                return;
            }
            if (Files.exists(idFile, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(idFile, LinkOption.NOFOLLOW_LINKS)) {
                warn(diag, "WORLD_ID_UNSAFE_PATH", "Refusing non-regular world_id path: " + idFile);
                return;
            }
            String content = "version=1\nuuid=" + uuid + "\nlast_folder=" + escapeFolder(currentFolder) + "\n";
            tmp = Files.createTempFile(marrowDir, "world_id.", ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, idFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, idFile, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (IOException e) {
            warn(diag, "WORLD_ID_WRITE_FAIL", "Could not persist " + idFile + ": " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of the uncommitted temp file.
                }
            }
        }
    }

    private static String escapeFolder(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescapeFolder(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') {
                    sb.append('\n');
                } else if (n == 'r') {
                    sb.append('\r');
                } else if (n == '\\') {
                    sb.append('\\');
                } else {
                    return null;
                }
            } else if (c == '\\') {
                return null;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void warn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }

    /**
     * Thread-safe state machine tracking the active {@code WorldIdentity}, known dimension names,
     * monotonic {@code world_epoch}/{@code dim_epoch} counters, and the 40-tick remote
     * {@code MWI1} handshake window.
     */
    public static final class Tracker {
        private final byte[] worldId = new byte[WORLD_ID_BYTES];
        private long dimKeyHash;
        private long dimTypeHash;
        private long worldEpoch;
        private long dimEpoch;
        private int dim;
        private int source = SOURCE_NONE;
        private int confidence = CONFIDENCE_UNKNOWN;
        private int flags;

        private UUID localServerUuid;
        private String remoteServerKey;
        private boolean remoteIsLan;
        private boolean remoteIsRealm;
        private int pendingHandshakeTicks;
        private WeakReference<Object> activeClientListener;
        private WeakReference<Object> activeClientLevel;
        private WeakReference<Object> pendingMwi1Listener;
        private UUID pendingMwi1Uuid;

        private final TreeMap<Integer, String> dimNames = new TreeMap<>();
        private boolean identityDirty;
        private boolean dimsDirty;
        private long publishedClearSeq = -1L;
        private final byte[] idScratch = new byte[WorldMetaCodec.WORLD_IDENTITY_SET_BYTES];
        private final byte[] dimScratch = new byte[WorldMetaCodec.DIM_NAME_SET_HEADER_BYTES + WorldMetaCodec.DIM_NAME_MAX_BYTES];

        /** Creates an empty, disconnected tracker. */
        public Tracker() {}

        /** Returns the active local server UUID (for {@code MWI1} transmission), or {@code null}. */
        public synchronized UUID localServerUuid() {
            return localServerUuid;
        }

        /** Returns the current immutable {@link Snapshot}. */
        public synchronized Snapshot snapshot() {
            if (source == SOURCE_NONE) {
                return new Snapshot(ZERO_ID, 0L, 0L, 0L, 0L, 0, SOURCE_NONE, CONFIDENCE_UNKNOWN, 0);
            }
            return new Snapshot(worldId, dimKeyHash, dimTypeHash, worldEpoch, dimEpoch, dim, source, confidence, flags);
        }

        /** Returns a sorted copy of the currently known {@code dim -> canonicalName} map. */
        public synchronized Map<Integer, String> dimensionNames() {
            return new TreeMap<>(dimNames);
        }

        /** Returns {@code true} when an identity or dimension-name update still needs publishing. */
        public synchronized boolean isDirty() {
            return identityDirty || dimsDirty;
        }

        /**
         * Activates a local (integrated or dedicated) server world identity.
         * Always bumps {@code world_epoch} and {@code dim_epoch}.
         */
        public synchronized Snapshot onLocalServerLoad(
            UUID serverUuid,
            String activeDimKey,
            String activeDimTypeKey,
            Collection<String> allDimKeys,
            boolean isFlat,
            boolean hardcore
        ) {
            UUID id = (serverUuid != null
                && (serverUuid.getMostSignificantBits() != 0L || serverUuid.getLeastSignificantBits() != 0L))
                ? serverUuid
                : mintUuid();
            this.localServerUuid = id;
            this.remoteServerKey = null;
            this.remoteIsLan = false;
            this.remoteIsRealm = false;
            this.pendingHandshakeTicks = 0;
            this.pendingMwi1Listener = null;
            this.pendingMwi1Uuid = null;
            this.activeClientListener = null;
            this.activeClientLevel = null;

            System.arraycopy(uuidToBytes(id), 0, this.worldId, 0, WORLD_ID_BYTES);
            String dk = (activeDimKey != null && !activeDimKey.isEmpty()) ? activeDimKey : DIM_OVERWORLD;
            this.dim = dimensionIdForKey(dk);
            this.dimKeyHash = hashCanonicalId(dk);
            this.dimTypeHash = hashCanonicalId(activeDimTypeKey);
            this.source = SOURCE_LOCAL;
            this.confidence = CONFIDENCE_AUTHORITATIVE;
            this.flags = (isFlat ? FLAG_IS_FLAT : 0) | (hardcore ? FLAG_HARDCORE : 0);
            this.worldEpoch++;
            this.dimEpoch++;

            replaceDimNamesLocked(allDimKeys, dk);
            this.identityDirty = true;
            this.dimsDirty = true;
            return snapshot();
        }

        /**
         * Handles a client login to the local integrated server without double-bumping
         * {@code world_epoch} when the same local UUID is already active.
         */
        public synchronized Snapshot onLocalClientLogin(
            Object listener,
            Object clientLevel,
            UUID fallbackUuid,
            String activeDimKey,
            String activeDimTypeKey,
            Collection<String> allDimKeys,
            boolean isFlat,
            boolean hardcore
        ) {
            UUID id = this.localServerUuid != null ? this.localServerUuid : fallbackUuid;
            if (id == null || (id.getMostSignificantBits() == 0L && id.getLeastSignificantBits() == 0L)) {
                id = mintUuid();
            }
            this.localServerUuid = id;
            byte[] idBytes = uuidToBytes(id);
            boolean sameLocalWorld = this.source == SOURCE_LOCAL && Arrays.equals(this.worldId, idBytes);

            this.remoteServerKey = null;
            this.remoteIsLan = false;
            this.remoteIsRealm = false;
            this.pendingHandshakeTicks = 0;
            this.pendingMwi1Listener = null;
            this.pendingMwi1Uuid = null;
            this.activeClientListener = listener != null ? new WeakReference<>(listener) : null;

            String dk = (activeDimKey != null && !activeDimKey.isEmpty()) ? activeDimKey : DIM_OVERWORLD;
            int newDim = dimensionIdForKey(dk);
            long newDimKeyHash = hashCanonicalId(dk);
            long newDimTypeHash = hashCanonicalId(activeDimTypeKey);
            Object prevLevel = this.activeClientLevel != null ? this.activeClientLevel.get() : null;
            boolean dimChanged = !sameLocalWorld
                || newDim != this.dim
                || newDimKeyHash != this.dimKeyHash
                || newDimTypeHash != this.dimTypeHash
                || (prevLevel != null && clientLevel != prevLevel);
            this.activeClientLevel = clientLevel != null ? new WeakReference<>(clientLevel) : null;

            System.arraycopy(idBytes, 0, this.worldId, 0, WORLD_ID_BYTES);
            this.dim = newDim;
            this.dimKeyHash = newDimKeyHash;
            this.dimTypeHash = newDimTypeHash;
            this.source = SOURCE_LOCAL;
            this.confidence = CONFIDENCE_AUTHORITATIVE;
            this.flags = (isFlat ? FLAG_IS_FLAT : 0) | (hardcore ? FLAG_HARDCORE : 0);
            if (!sameLocalWorld) {
                this.worldEpoch++;
            }
            if (dimChanged) {
                this.dimEpoch++;
            }
            if (!sameLocalWorld) {
                replaceDimNamesLocked(allDimKeys, dk);
            } else {
                addDimNamesLocked(allDimKeys, dk);
            }
            this.identityDirty = true;
            this.dimsDirty = true;
            return snapshot();
        }

        /**
         * Handles a client login to a remote, LAN, or Realm server. Starts with a heuristic
         * identity and {@link #FLAG_HANDSHAKE_PENDING} set for up to {@link #HANDSHAKE_TIMEOUT_TICKS}
         * ticks unless a matching {@code MWI1} frame was already buffered for {@code listener}.
         */
        public synchronized Snapshot onRemoteClientLogin(
            Object listener,
            Object clientLevel,
            String serverKey,
            boolean isLan,
            boolean isRealm,
            String activeDimKey,
            String activeDimTypeKey,
            Collection<String> allDimKeys,
            boolean hardcore,
            boolean isFlat,
            int seaLevel
        ) {
            this.localServerUuid = null;
            this.remoteServerKey = serverKey != null ? serverKey : "";
            this.remoteIsLan = isLan;
            this.remoteIsRealm = isRealm;
            this.activeClientListener = listener != null ? new WeakReference<>(listener) : null;
            this.activeClientLevel = clientLevel != null ? new WeakReference<>(clientLevel) : null;

            String dk = (activeDimKey != null && !activeDimKey.isEmpty()) ? activeDimKey : DIM_OVERWORLD;
            this.dim = dimensionIdForKey(dk);
            this.dimKeyHash = hashCanonicalId(dk);
            this.dimTypeHash = hashCanonicalId(activeDimTypeKey);
            int baseFlags = (isFlat ? FLAG_IS_FLAT : 0) | (hardcore ? FLAG_HARDCORE : 0);

            UUID buffered = null;
            if (listener != null && this.pendingMwi1Uuid != null && this.pendingMwi1Listener != null
                && this.pendingMwi1Listener.get() == listener) {
                buffered = this.pendingMwi1Uuid;
            }
            this.pendingMwi1Listener = null;
            this.pendingMwi1Uuid = null;

            if (buffered != null) {
                byte[] derived = deriveRemoteMarrowId(this.remoteServerKey, buffered);
                System.arraycopy(derived, 0, this.worldId, 0, WORLD_ID_BYTES);
                this.source = marrowSourceFor(isLan, isRealm);
                this.confidence = CONFIDENCE_AUTHORITATIVE;
                this.flags = baseFlags;
                this.pendingHandshakeTicks = 0;
            } else {
                byte[] derived = deriveRemoteVanillaId(this.remoteServerKey, allDimKeys, hardcore, isFlat, seaLevel);
                System.arraycopy(derived, 0, this.worldId, 0, WORLD_ID_BYTES);
                this.source = isRealm ? SOURCE_REALM : (isLan ? SOURCE_LAN_VANILLA : SOURCE_REMOTE_VANILLA);
                this.confidence = CONFIDENCE_HEURISTIC;
                this.flags = baseFlags | FLAG_HANDSHAKE_PENDING;
                this.pendingHandshakeTicks = 0;
            }

            this.worldEpoch++;
            this.dimEpoch++;
            replaceDimNamesLocked(allDimKeys, dk);
            this.identityDirty = true;
            this.dimsDirty = true;
            return snapshot();
        }

        /**
         * Handles a client respawn, bumping {@code dim_epoch} on every dimension or
         * {@code ClientLevel} swap. Returns {@code true} when any field changed.
         */
        public synchronized boolean onClientRespawn(
            Object clientLevel,
            String activeDimKey,
            String activeDimTypeKey,
            boolean isFlat
        ) {
            if (this.source == SOURCE_NONE) {
                return false;
            }
            String dk = (activeDimKey != null && !activeDimKey.isEmpty()) ? activeDimKey : DIM_OVERWORLD;
            int newDim = dimensionIdForKey(dk);
            long newDimKeyHash = hashCanonicalId(dk);
            long newDimTypeHash = hashCanonicalId(activeDimTypeKey);
            Object prevLevel = this.activeClientLevel != null ? this.activeClientLevel.get() : null;
            boolean levelSwapped = clientLevel != null && clientLevel != prevLevel;
            boolean dimSwapped = levelSwapped
                || newDim != this.dim
                || newDimKeyHash != this.dimKeyHash
                || newDimTypeHash != this.dimTypeHash;
            int newFlags = (this.flags & ~FLAG_IS_FLAT) | (isFlat ? FLAG_IS_FLAT : 0);
            boolean flagsChanged = newFlags != this.flags;
            if (clientLevel != null) {
                this.activeClientLevel = new WeakReference<>(clientLevel);
            }
            boolean addedDim = putDimNameLocked(newDim, dk);
            if (!dimSwapped && !flagsChanged && !addedDim) {
                return false;
            }
            this.dim = newDim;
            this.dimKeyHash = newDimKeyHash;
            this.dimTypeHash = newDimTypeHash;
            this.flags = newFlags;
            if (dimSwapped) {
                this.dimEpoch++;
            }
            if (dimSwapped || flagsChanged) {
                this.identityDirty = true;
            }
            if (addedDim) {
                this.dimsDirty = true;
            }
            return true;
        }

        /**
         * Applies a validated inbound {@code MWI1} frame on the client. Ignored on local worlds,
         * malformed frames, or duplicate UUIDs already applied. Buffers the frame when it arrives
         * for a {@code listener} whose {@code handleLogin} has not yet completed.
         * Returns {@code true} when the active identity was upgraded or changed.
         */
        public synchronized boolean onClientMwi1(Object listener, byte[] rawPayload) {
            Mwi1Frame frame = decodeMwi1(rawPayload);
            if (frame == null || this.source == SOURCE_LOCAL) {
                return false;
            }
            UUID serverUuid = frame.uuid();
            Object curListener = this.activeClientListener != null ? this.activeClientListener.get() : null;
            if (this.source == SOURCE_NONE || (listener != null && curListener != null && listener != curListener)) {
                if (listener != null) {
                    this.pendingMwi1Listener = new WeakReference<>(listener);
                    this.pendingMwi1Uuid = serverUuid;
                }
                return false;
            }
            byte[] derived = deriveRemoteMarrowId(this.remoteServerKey, serverUuid);
            int nextSource = marrowSourceFor(this.remoteIsLan, this.remoteIsRealm);
            int nextFlags = this.flags & ~FLAG_HANDSHAKE_PENDING;
            if (this.confidence == CONFIDENCE_AUTHORITATIVE
                && this.source == nextSource
                && this.flags == nextFlags
                && Arrays.equals(this.worldId, derived)) {
                return false;
            }
            System.arraycopy(derived, 0, this.worldId, 0, WORLD_ID_BYTES);
            this.source = nextSource;
            this.confidence = CONFIDENCE_AUTHORITATIVE;
            this.flags = nextFlags;
            this.pendingHandshakeTicks = 0;
            this.worldEpoch++;
            this.identityDirty = true;
            return true;
        }

        /**
         * Advances the remote {@code MWI1} handshake timeout by one client tick.
         * Returns {@code true} on the tick {@link #FLAG_HANDSHAKE_PENDING} expires and clears.
         */
        public synchronized boolean tickClientHandshake() {
            if (this.source == SOURCE_NONE || (this.flags & FLAG_HANDSHAKE_PENDING) == 0) {
                return false;
            }
            this.pendingHandshakeTicks++;
            if (this.pendingHandshakeTicks < HANDSHAKE_TIMEOUT_TICKS) {
                return false;
            }
            this.flags &= ~FLAG_HANDSHAKE_PENDING;
            this.pendingHandshakeTicks = 0;
            this.identityDirty = true;
            return true;
        }

        /** Clears only client-side references while an integrated server is still shutting down. */
        public synchronized void clearClientRefsOnly() {
            this.activeClientListener = null;
            this.activeClientLevel = null;
            this.pendingMwi1Listener = null;
            this.pendingMwi1Uuid = null;
            this.pendingHandshakeTicks = 0;
        }

        /**
         * Resets the active identity and dimension names to disconnected while keeping
         * {@code world_epoch} and {@code dim_epoch} monotonic for future worlds in this session.
         */
        public synchronized void clear() {
            Arrays.fill(this.worldId, (byte) 0);
            this.dimKeyHash = 0L;
            this.dimTypeHash = 0L;
            this.dim = 0;
            this.source = SOURCE_NONE;
            this.confidence = CONFIDENCE_UNKNOWN;
            this.flags = 0;
            this.localServerUuid = null;
            this.remoteServerKey = null;
            this.remoteIsLan = false;
            this.remoteIsRealm = false;
            this.pendingHandshakeTicks = 0;
            this.activeClientListener = null;
            this.activeClientLevel = null;
            this.pendingMwi1Listener = null;
            this.pendingMwi1Uuid = null;
            this.dimNames.clear();
            this.identityDirty = false;
            this.dimsDirty = false;
        }

        /** Marks the active identity and dimension names dirty so the next {@link #flush} resends them. */
        public synchronized void markDirty() {
            if (this.source != SOURCE_NONE) {
                this.identityDirty = true;
                this.dimsDirty = true;
            }
        }

        /**
         * Publishes pending {@code OP_DIM_NAME_CLEAR}/{@code OP_DIM_NAME_SET} and
         * {@code OP_WORLD_IDENTITY_SET} records into {@code runtime}'s {@code MWM1} ring,
         * automatically republishing if {@link HostCoreRuntime#worldMetaClearSeq()} advanced.
         * Returns {@code true} when nothing remains dirty.
         */
        public synchronized boolean flush(HostCoreRuntime runtime) {
            if (runtime == null || this.source == SOURCE_NONE) {
                return true;
            }
            long clearSeq = runtime.worldMetaClearSeq();
            if (clearSeq != this.publishedClearSeq) {
                this.identityDirty = true;
                this.dimsDirty = true;
            }
            if (!this.identityDirty && !this.dimsDirty) {
                return true;
            }
            if (this.dimsDirty) {
                int clrLen = WorldMetaCodec.encodeDimNameClear(dimScratch, 0);
                if (clrLen <= 0 || !runtime.publishWorldIdentityRecord(dimScratch, 0, clrLen)) {
                    return false;
                }
                for (Map.Entry<Integer, String> e : dimNames.entrySet()) {
                    int n = WorldMetaCodec.encodeDimNameSet(dimScratch, 0, e.getKey().intValue(), e.getValue());
                    if (n > 0 && !runtime.publishWorldIdentityRecord(dimScratch, 0, n)) {
                        return false;
                    }
                }
                this.dimsDirty = false;
            }
            if (this.identityDirty) {
                int len = WorldMetaCodec.encodeWorldIdentitySet(
                    idScratch, 0,
                    this.worldId, this.dimKeyHash, this.dimTypeHash,
                    this.worldEpoch, this.dimEpoch,
                    this.dim, this.source, this.confidence, this.flags
                );
                if (len <= 0 || !runtime.publishWorldIdentityRecord(idScratch, 0, len)) {
                    return false;
                }
                this.identityDirty = false;
            }
            this.publishedClearSeq = clearSeq;
            return true;
        }

        /**
         * Clears the tracker and, when {@code runtime}'s {@code MWM1} ring is already allocated,
         * enqueues {@code OP_DIM_NAME_CLEAR} and a zeroed {@code OP_WORLD_IDENTITY_SET}.
         */
        public synchronized void clearAndPublish(HostCoreRuntime runtime) {
            boolean wasActive = this.source != SOURCE_NONE || !this.dimNames.isEmpty();
            clear();
            if (runtime == null || !wasActive || runtime.worldMetaRingAddress() == 0L) {
                return;
            }
            int clrLen = WorldMetaCodec.encodeDimNameClear(dimScratch, 0);
            if (clrLen > 0) {
                runtime.publishWorldIdentityRecord(dimScratch, 0, clrLen);
            }
            int idLen = WorldMetaCodec.encodeWorldIdentitySet(
                idScratch, 0, ZERO_ID, 0L, 0L, 0L, 0L, 0, SOURCE_NONE, CONFIDENCE_UNKNOWN, 0
            );
            if (idLen > 0) {
                runtime.publishWorldIdentityRecord(idScratch, 0, idLen);
            }
            this.publishedClearSeq = runtime.worldMetaClearSeq();
        }

        private static int marrowSourceFor(boolean isLan, boolean isRealm) {
            if (isRealm) {
                return SOURCE_REALM;
            }
            return isLan ? SOURCE_LAN_MARROW : SOURCE_REMOTE_MARROW;
        }

        private void replaceDimNamesLocked(Collection<String> keys, String activeDimKey) {
            this.dimNames.clear();
            addDimNamesLocked(keys, activeDimKey);
        }

        private void addDimNamesLocked(Collection<String> keys, String activeDimKey) {
            if (activeDimKey != null && !activeDimKey.isEmpty()) {
                putDimNameLocked(dimensionIdForKey(activeDimKey), activeDimKey);
            }
            if (keys == null) {
                return;
            }
            TreeSet<String> sorted = new TreeSet<>();
            for (String k : keys) {
                if (k != null && !k.isEmpty()) {
                    sorted.add(k);
                }
            }
            for (String k : sorted) {
                putDimNameLocked(dimensionIdForKey(k), k);
            }
        }

        private boolean putDimNameLocked(int dimId, String name) {
            if (!WorldMetaCodec.isValidDimName(name)) {
                return false;
            }
            Integer key = Integer.valueOf(dimId);
            String prev = this.dimNames.get(key);
            if (name.equals(prev)) {
                return false;
            }
            if (prev == null && this.dimNames.size() >= WorldMetaCodec.WORLD_INFO_MAX_DIMS) {
                return false;
            }
            this.dimNames.put(key, name);
            return true;
        }
    }
}