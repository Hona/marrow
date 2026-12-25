package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Pure {@code java.base} wire codec for retained off-heap {@code MRG1} v1 registry identifier
 * snapshots (host-to-native), published via {@link HostCoreRuntime#CFG_REGISTRY_IDS_STATIC_REGION}
 * and {@link HostCoreRuntime#CFG_REGISTRY_IDS_DYNAMIC_REGION}.
 *
 * <p>All multi-byte fields are little-endian. Using retained sideband regions keeps
 * {@link HostAbi#ABI_SCHEMA_HASH} unchanged.
 *
 * <p>Layout:
 * <ul>
 *   <li>Header ({@code 16 B}): {@code magic: u32, version: u32, registry_count: u32,
 *       reserved: u32 (0)}.</li>
 *   <li>Directory ({@code registry_count * 16 B}): {@code registry_hash: u64, data_off: u32,
 *       data_len: u32}, sorted strictly ascending by unsigned {@code registry_hash}. Offsets are
 *       relative to the start of the payload section and strictly contiguous starting at 0.</li>
 *   <li>Payload (exact sum of {@code data_len}): plain UTF-8 {@code "ns:path\n"} lines in exact
 *       registry order, with no NUL, CR, or empty lines.</li>
 * </ul>
 */
public final class RegistryIdsCodec {
    /** Little-endian magic {@code "MRG1"} ({@code 0x3147524D}). */
    public static final int MRG1_MAGIC = 0x3147_524D;
    /** Current {@code MRG1} format version. */
    public static final int MRG1_VERSION = 1;
    /** Fixed byte size of the {@code MRG1} v1 header. */
    public static final int MRG1_HEADER_BYTES = 16;
    /** Fixed byte size of one {@code MRG1} v1 directory entry. */
    public static final int MRG1_ENTRY_BYTES = 16;

    /** Maximum number of registries encoded in one {@code MRG1} v1 snapshot. */
    public static final int MAX_REGISTRIES = 64;
    /** Maximum identifier entries accepted for a single registry. */
    public static final int MAX_ENTRIES_PER_REGISTRY = 262_144;
    /** Maximum UTF-8 byte length of one {@code "ns:path"} identifier (excluding trailing LF). */
    public static final int MAX_ID_UTF8_BYTES = 1_024;
    /** Maximum total byte size of a static {@code MRG1} v1 snapshot ({@code 16 MiB}). */
    public static final int MRG1_MAX_BYTES = 16 * 1024 * 1024;
    /** Maximum total byte size of a dynamic world {@code MRG1} v1 snapshot ({@code 4 MiB}). */
    public static final int MRG1_MAX_DYNAMIC_BYTES = 4 * 1024 * 1024;

    /** Canonical identifier for the built-in item registry. */
    public static final String REG_ITEM = "minecraft:item";
    /** Canonical identifier for the built-in block registry. */
    public static final String REG_BLOCK = "minecraft:block";
    /** Canonical identifier for the built-in fluid registry. */
    public static final String REG_FLUID = "minecraft:fluid";
    /** Canonical identifier for the built-in entity type registry. */
    public static final String REG_ENTITY_TYPE = "minecraft:entity_type";
    /** Canonical identifier for the built-in menu type registry. */
    public static final String REG_MENU = "minecraft:menu";
    /** Canonical identifier for the built-in mob effect registry. */
    public static final String REG_MOB_EFFECT = "minecraft:mob_effect";
    /** Canonical identifier for the built-in potion registry. */
    public static final String REG_POTION = "minecraft:potion";
    /** Canonical registry ID for {@code BuiltInRegistries.ATTRIBUTE}. */
    public static final String REG_ATTRIBUTE = "minecraft:attribute";
    /** Canonical registry ID for {@code BuiltInRegistries.PARTICLE_TYPE}. */
    public static final String REG_PARTICLE_TYPE = "minecraft:particle_type";
    /** Canonical registry ID for {@code BuiltInRegistries.SOUND_EVENT}. */
    public static final String REG_SOUND_EVENT = "minecraft:sound_event";
    /** Canonical identifier for the dynamic world enchantment registry. */
    public static final String REG_ENCHANTMENT = "minecraft:enchantment";
    /** Canonical identifier for the dynamic world biome registry. */
    public static final String REG_BIOME = "minecraft:worldgen/biome";

    private static final byte[] EMPTY_BYTES = new byte[0];

    private RegistryIdsCodec() {}

    /**
     * One registry entry to encode into an {@code MRG1} v1 snapshot.
     *
     * @param registryHash {@code Xxh64.hash("ns:path")} (seed 0)
     * @param payload UTF-8 {@code "ns:path\n"} bytes in exact registry order (empty allowed)
     */
    public record RegistryEntry(long registryHash, byte[] payload) {
        /** Validates that {@code payload} is non-null. */
        public RegistryEntry {
            Objects.requireNonNull(payload, "payload");
        }
    }

    /**
     * Bounded byte buffer for streaming UTF-8 {@code "ns:path\n"} lines without ever allocating
     * past {@code maxBytes}.
     */
    public static final class LineBuffer {
        private final int maxBytes;
        private final int maxEntries;
        private byte[] buf;
        private int len;
        private int entries;

        /**
         * Creates a bounded line buffer.
         *
         * @param initialCapacity initial backing size hint (clamped to {@code 0..min(maxBytes, 65536)})
         * @param maxBytes hard upper bound on retained payload bytes ({@code >= 0})
         * @param maxEntries hard upper bound on appended lines ({@code >= 0})
         */
        public LineBuffer(int initialCapacity, int maxBytes, int maxEntries) {
            if (maxBytes < 0 || maxEntries < 0) {
                throw new IllegalArgumentException("negative limit");
            }
            this.maxBytes = maxBytes;
            this.maxEntries = maxEntries;
            int cap = Math.min(Math.max(0, initialCapacity), Math.min(maxBytes, 65_536));
            this.buf = cap == 0 ? EMPTY_BYTES : new byte[cap];
        }

        /**
         * Appends {@code id} followed by {@code '\n'}. Returns {@code false} without modifying the
         * buffer when {@code id} is null, empty, contains NUL/CR/LF, exceeds
         * {@link #MAX_ID_UTF8_BYTES}, or would exceed {@code maxBytes} or {@code maxEntries}.
         */
        public boolean append(String id) {
            if (id == null || id.isEmpty() || entries >= maxEntries) {
                return false;
            }
            int charLen = id.length();
            if (charLen > MAX_ID_UTF8_BYTES) {
                return false;
            }
            for (int i = 0; i < charLen; i++) {
                char c = id.charAt(i);
                if (c == '\0' || c == '\r' || c == '\n') {
                    return false;
                }
            }
            byte[] utf8 = id.getBytes(StandardCharsets.UTF_8);
            if (utf8.length > MAX_ID_UTF8_BYTES) {
                return false;
            }
            int add = utf8.length + 1;
            if (add > maxBytes - len) {
                return false;
            }
            int needed = len + add;
            if (needed > buf.length) {
                int grown = buf.length == 0 ? Math.min(256, maxBytes) : buf.length;
                while (grown < needed) {
                    if (grown > maxBytes / 2) {
                        grown = maxBytes;
                    } else {
                        grown *= 2;
                    }
                }
                buf = Arrays.copyOf(buf, grown);
            }
            System.arraycopy(utf8, 0, buf, len, utf8.length);
            buf[len + utf8.length] = (byte) '\n';
            len = needed;
            entries++;
            return true;
        }

        /** Returns the number of bytes written so far. */
        public int size() {
            return len;
        }

        /** Returns the number of lines appended so far. */
        public int entryCount() {
            return entries;
        }

        /** Returns an exact-sized copy of the buffered UTF-8 bytes. */
        public byte[] toByteArray() {
            return len == 0 ? EMPTY_BYTES : Arrays.copyOf(buf, len);
        }
    }

    /**
     * Encodes {@code ids} as plain UTF-8 {@code "ns:path\n"} lines in iteration order, returning
     * {@code null} if any entry is invalid or either cap is exceeded.
     */
    public static byte[] encodeLines(Iterable<String> ids, int maxPayloadBytes, int maxEntries) {
        Objects.requireNonNull(ids, "ids");
        if (maxPayloadBytes < 0 || maxEntries < 0) {
            return null;
        }
        LineBuffer lb = new LineBuffer(Math.min(256, maxPayloadBytes), maxPayloadBytes, maxEntries);
        for (String id : ids) {
            if (!lb.append(id)) {
                return null;
            }
        }
        return lb.toByteArray();
    }

    /**
     * Returns {@code true} when {@code payload} is empty or consists of non-empty LF-terminated
     * lines containing no NUL or CR bytes.
     */
    public static boolean hasValidLines(byte[] payload) {
        if (payload == null) {
            return false;
        }
        int n = payload.length;
        if (n == 0) {
            return true;
        }
        if (payload[n - 1] != (byte) '\n') {
            return false;
        }
        int lineLen = 0;
        for (int i = 0; i < n; i++) {
            byte b = payload[i];
            if (b == 0 || b == (byte) '\r') {
                return false;
            }
            if (b == (byte) '\n') {
                if (lineLen == 0) {
                    return false;
                }
                lineLen = 0;
            } else {
                lineLen++;
            }
        }
        return true;
    }

    /** Encodes {@code entries} into an {@code MRG1} v1 snapshot capped at {@link #MRG1_MAX_BYTES}. */
    public static byte[] encode(List<RegistryEntry> entries) {
        return encode(entries, MRG1_MAX_BYTES);
    }

    /**
     * Encodes {@code entries} into an {@code MRG1} v1 snapshot sorted strictly ascending by
     * unsigned {@code registryHash}.
     *
     * @return encoded {@code MRG1} v1 bytes, or {@code null} when the total size exceeds {@code maxBytes}
     * @throws IllegalArgumentException if {@code maxBytes} is out of range, {@code entries} has
     *     more than {@link #MAX_REGISTRIES} items, a duplicate {@code registryHash} is present, or
     *     any entry payload is invalid
     */
    public static byte[] encode(List<RegistryEntry> entries, int maxBytes) {
        Objects.requireNonNull(entries, "entries");
        if (maxBytes < MRG1_HEADER_BYTES || maxBytes > MRG1_MAX_BYTES) {
            throw new IllegalArgumentException("maxBytes out of range: " + maxBytes);
        }
        int count = entries.size();
        if (count > MAX_REGISTRIES) {
            throw new IllegalArgumentException("registry count exceeds MAX_REGISTRIES: " + count);
        }
        RegistryEntry[] sorted = new RegistryEntry[count];
        for (int i = 0; i < count; i++) {
            RegistryEntry e = entries.get(i);
            if (e == null) {
                throw new IllegalArgumentException("null RegistryEntry at index " + i);
            }
            if (!hasValidLines(e.payload())) {
                throw new IllegalArgumentException("invalid line payload at index " + i);
            }
            sorted[i] = e;
        }
        Arrays.sort(sorted, (a, b) -> Long.compareUnsigned(a.registryHash(), b.registryHash()));
        long dirEnd = (long) MRG1_HEADER_BYTES + (long) count * MRG1_ENTRY_BYTES;
        if (dirEnd > maxBytes) {
            return null;
        }
        long payloadBytes = 0L;
        for (int i = 0; i < count; i++) {
            if (i > 0 && sorted[i].registryHash() == sorted[i - 1].registryHash()) {
                throw new IllegalArgumentException("duplicate registryHash: "
                    + Long.toUnsignedString(sorted[i].registryHash(), 16));
            }
            payloadBytes += sorted[i].payload().length;
            if (dirEnd + payloadBytes > maxBytes) {
                return null;
            }
        }
        int total = (int) (dirEnd + payloadBytes);
        byte[] out = new byte[total];
        Xxh64.putLe32(out, 0, MRG1_MAGIC);
        Xxh64.putLe32(out, 4, MRG1_VERSION);
        Xxh64.putLe32(out, 8, count);
        Xxh64.putLe32(out, 12, 0);
        int cursor = 0;
        int payloadBase = (int) dirEnd;
        for (int i = 0; i < count; i++) {
            RegistryEntry e = sorted[i];
            byte[] p = e.payload();
            int off = MRG1_HEADER_BYTES + i * MRG1_ENTRY_BYTES;
            Xxh64.putLe32(out, off, (int) e.registryHash());
            Xxh64.putLe32(out, off + 4, (int) (e.registryHash() >>> 32));
            Xxh64.putLe32(out, off + 8, cursor);
            Xxh64.putLe32(out, off + 12, p.length);
            if (p.length > 0) {
                System.arraycopy(p, 0, out, payloadBase + cursor, p.length);
            }
            cursor += p.length;
        }
        return out;
    }

    /** Checks {@code bytes} against {@link #MRG1_MAX_BYTES}. */
    public static boolean hasValidHeader(byte[] bytes) {
        return hasValidHeader(bytes, MRG1_MAX_BYTES);
    }

    /**
     * Checks that {@code bytes} has a well-formed {@code MRG1} v1 header and directory within
     * {@code maxBytes}: strictly ascending unsigned hashes, contiguous payload slices summing to
     * {@code bytes.length}, and a trailing LF on every non-empty slice.
     */
    public static boolean hasValidHeader(byte[] bytes, int maxBytes) {
        if (bytes == null || maxBytes < MRG1_HEADER_BYTES || maxBytes > MRG1_MAX_BYTES
                || bytes.length < MRG1_HEADER_BYTES || bytes.length > maxBytes) {
            return false;
        }
        if (Xxh64.le32(bytes, 0) != MRG1_MAGIC
                || Xxh64.le32(bytes, 4) != MRG1_VERSION
                || Xxh64.le32(bytes, 12) != 0) {
            return false;
        }
        int count = Xxh64.le32(bytes, 8);
        if (count < 0 || count > MAX_REGISTRIES) {
            return false;
        }
        int dirEnd = MRG1_HEADER_BYTES + count * MRG1_ENTRY_BYTES;
        if (dirEnd > bytes.length) {
            return false;
        }
        int payloadLen = bytes.length - dirEnd;
        long prevHash = 0L;
        int cursor = 0;
        for (int i = 0; i < count; i++) {
            int off = MRG1_HEADER_BYTES + i * MRG1_ENTRY_BYTES;
            long h = Xxh64.le64(bytes, off);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                return false;
            }
            prevHash = h;
            int dataOff = Xxh64.le32(bytes, off + 8);
            int dataLen = Xxh64.le32(bytes, off + 12);
            if (dataOff != cursor || dataLen < 0 || dataLen > payloadLen - cursor) {
                return false;
            }
            if (dataLen > 0 && bytes[dirEnd + dataOff + dataLen - 1] != (byte) '\n') {
                return false;
            }
            cursor += dataLen;
        }
        return cursor == payloadLen;
    }

    /**
     * Binary-searches a valid {@code MRG1} v1 snapshot for {@code registryHash} and returns a copy
     * of its UTF-8 payload, or {@code null} when absent or invalid.
     */
    public static byte[] findPayload(byte[] mrg1, long registryHash) {
        if (!hasValidHeader(mrg1)) {
            return null;
        }
        int count = Xxh64.le32(mrg1, 8);
        int dirEnd = MRG1_HEADER_BYTES + count * MRG1_ENTRY_BYTES;
        int lo = 0;
        int hi = count;
        while (lo < hi) {
            int mid = lo + ((hi - lo) >>> 1);
            int off = MRG1_HEADER_BYTES + mid * MRG1_ENTRY_BYTES;
            long cur = Xxh64.le64(mrg1, off);
            int cmp = Long.compareUnsigned(cur, registryHash);
            if (cmp == 0) {
                int dataOff = Xxh64.le32(mrg1, off + 8);
                int dataLen = Xxh64.le32(mrg1, off + 12);
                return dataLen == 0
                    ? EMPTY_BYTES
                    : Arrays.copyOfRange(mrg1, dirEnd + dataOff, dirEnd + dataOff + dataLen);
            }
            if (cmp < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return null;
    }
}
