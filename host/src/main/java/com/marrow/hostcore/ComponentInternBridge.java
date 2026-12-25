package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/**
 * Bidirectional {@code meta_id (u32) <-> canonical MCP1 bytes} intern bridge
 * matching {@code packages/game/component/{lib,intern}.blood} ({@code HJ-12}).
 *
 * <p>{@link #META_ID_EMPTY} ({@code 0}) permanently maps to the canonical
 * 12-byte empty {@code "MCP1"} v1 header and consumes zero tracked entries or
 * bytes. Non-zero entries are reference-counted with bounded capacity (default
 * {@code 65,536} entries / {@code 16 MiB}) and LRU eviction of unreferenced
 * ({@code refCount == 0}) entries. Referenced entries ({@code refCount > 0})
 * are never silently evicted; inserts fail closed when pinned entries leave
 * insufficient room.
 *
 * <p>JVM-originated IDs are allocated in {@code [1 .. 0x7FFFFFFF]} and optional
 * 24-byte {@code "MCD1"} {@code PacketArena} delta frames are emitted to a
 * {@link DeltaSink}. Blood-originated IDs (typically
 * {@code [0x80000000 .. 0xFFFFFFFE]}) are imported via
 * {@link #applyInternDelta(byte[], int, int)} or
 * {@link #insertWithId(int, byte[], int, int)}.
 */
public final class ComponentInternBridge {
    /** Canonical intern handle representing an empty component patch. */
    public static final int META_ID_EMPTY = 0;
    /** Reserved sentinel returned on invalid lookup, codec, or capacity failure ({@code 0xFFFFFFFF}). */
    public static final int META_ID_INVALID = 0xFFFFFFFF;

    /** Lowest JVM-originated {@code meta_id} ({@code 1}). */
    public static final int JVM_META_ID_MIN = 1;
    /** Highest JVM-originated {@code meta_id} ({@code 0x7FFFFFFF}). */
    public static final int JVM_META_ID_MAX = 0x7FFFFFFF;
    /** Lowest Blood-originated {@code meta_id} ({@code 0x80000000}). */
    public static final int BLOOD_META_ID_MIN = 0x80000000;
    /** Highest Blood-originated {@code meta_id} ({@code 0xFFFFFFFE}). */
    public static final int BLOOD_META_ID_MAX = 0xFFFFFFFE;

    /** Little-endian magic word {@code "MCP1"} ({@code [0x4D, 0x43, 0x50, 0x31]}). */
    public static final int PATCH_MAGIC = 0x3150434D;
    /** Current binary {@code "MCP1"} wire format version. */
    public static final int PATCH_VERSION = 1;
    /** Fixed byte length of a binary {@code "MCP1"} patch header. */
    public static final int PATCH_HEADER_BYTES = 12;
    /** Fixed byte length of each per-entry header inside {@code "MCP1"}. */
    public static final int PATCH_ENTRY_HEADER_BYTES = 16;
    /** Entry flag marking a {@code !minecraft:...} component removal tombstone. */
    public static final int ENTRY_FLAG_REMOVED = 1;
    /** Mask of reserved entry flag bits that must remain zero. */
    public static final int ENTRY_FLAG_RESERVED_MASK = 0xFE;

    /** Maximum encoded byte length accepted for one {@code "MCP1"} patch ({@code 1 MiB}). */
    public static final int MAX_PATCH_BYTES = 1_048_576;
    /** Maximum number of entries permitted in one {@code "MCP1"} patch. */
    public static final int MAX_PATCH_ENTRIES = 1024;
    /** Maximum UTF-8 byte length permitted for one component {@code key_id}. */
    public static final int MAX_KEY_BYTES = 1024;
    /** Maximum payload byte length permitted for one component entry. */
    public static final int MAX_PAYLOAD_BYTES =
            MAX_PATCH_BYTES - PATCH_HEADER_BYTES - PATCH_ENTRY_HEADER_BYTES - 1;
    /** Maximum number of lore lines accepted by {@link #decodeLorePayload(byte[])}. */
    public static final int MAX_LORE_LINES = 1024;
    /** Maximum number of enchantments accepted by {@link #decodeEnchantmentsPayload(byte[])}. */
    public static final int MAX_ENCHANTMENTS = 256;

    /** Default maximum number of live non-empty interned entries. */
    public static final int DEFAULT_MAX_ENTRIES = 65_536;
    /** Default maximum total canonical bytes stored across live entries ({@code 16 MiB}). */
    public static final long DEFAULT_MAX_BYTES = 16_777_216L;
    /**
     * Default number of completed command-drain epochs an unreferenced ({@code refCount == 0})
     * entry stays protected before becoming eligible for LRU eviction when hosted by
     * {@link HostCoreRuntime}.
     */
    public static final int DEFAULT_GRACE_EPOCHS = 2;

    /** Little-endian magic word {@code "MCD1"} ({@code [0x4D, 0x43, 0x44, 0x31]}). */
    public static final int DELTA_MAGIC = 0x3144434D;
    /** Current {@code PacketArena} intern delta frame wire version. */
    public static final int DELTA_VERSION = 1;
    /** {@code "MCD1"} header flag marking a 24-byte eviction tombstone (zero payload, zero hash). */
    public static final int DELTA_FLAG_EVICT = 1;
    /** Fixed byte length of an {@code "MCD1"} intern delta frame header. */
    public static final int DELTA_HEADER_BYTES = 24;
    /** Maximum payload length carried by one {@code wire.PacketArena} frame. */
    public static final int PACKET_MAX_PAYLOAD_BYTES = 130_800;
    /** Maximum canonical {@code "MCP1"} payload length inside one {@code "MCD1"} frame. */
    public static final int DELTA_MAX_PAYLOAD_BYTES = PACKET_MAX_PAYLOAD_BYTES - DELTA_HEADER_BYTES;
    /** Canonical {@code PacketArena} channel name for intern delta frames. */
    public static final String INTERN_DELTA_CHANNEL = "marrow:component_delta";

    /** Canonical key for item damage ({@code minecraft:damage}). */
    public static final String KEY_DAMAGE = "minecraft:damage";
    /** Canonical key for max durability ({@code minecraft:max_damage}). */
    public static final String KEY_MAX_DAMAGE = "minecraft:max_damage";
    /** Canonical key for unbreakable marker ({@code minecraft:unbreakable}). */
    public static final String KEY_UNBREAKABLE = "minecraft:unbreakable";
    /** Canonical key for custom display name ({@code minecraft:custom_name}). */
    public static final String KEY_CUSTOM_NAME = "minecraft:custom_name";
    /** Canonical key for base item name ({@code minecraft:item_name}). */
    public static final String KEY_ITEM_NAME = "minecraft:item_name";
    /** Canonical key for tooltip lore ({@code minecraft:lore}). */
    public static final String KEY_LORE = "minecraft:lore";
    /** Canonical key for active enchantments ({@code minecraft:enchantments}). */
    public static final String KEY_ENCHANTMENTS = "minecraft:enchantments";
    /** Canonical key for stored enchantments ({@code minecraft:stored_enchantments}). */
    public static final String KEY_STORED_ENCHANTMENTS = "minecraft:stored_enchantments";
    /** Canonical key for dyed leather color ({@code minecraft:dyed_color}). */
    public static final String KEY_DYED_COLOR = "minecraft:dyed_color";
    /** Canonical key for armor trim ({@code minecraft:trim}). */
    public static final String KEY_TRIM = "minecraft:trim";
    /** Canonical key for custom NBT data ({@code minecraft:custom_data}). */
    public static final String KEY_CUSTOM_DATA = "minecraft:custom_data";
    /** Canonical key for block entity NBT data ({@code minecraft:block_entity_data}). */
    public static final String KEY_BLOCK_ENTITY_DATA = "minecraft:block_entity_data";
    /** Canonical key for container contents ({@code minecraft:container}). */
    public static final String KEY_CONTAINER = "minecraft:container";
    /** Canonical key for Marrow energy ({@code marrow:energy}). */
    public static final String KEY_ENERGY = "marrow:energy";
    /** Canonical key for Marrow fluid ({@code marrow:fluid}). */
    public static final String KEY_FLUID = "marrow:fluid";
    /** Canonical key for custom model data ({@code minecraft:custom_model_data}). */
    public static final String KEY_CUSTOM_MODEL_DATA = "minecraft:custom_model_data";
    /** Canonical key for potion contents ({@code minecraft:potion_contents}). */
    public static final String KEY_POTION_CONTENTS = "minecraft:potion_contents";
    /** Canonical key for attribute modifiers ({@code minecraft:attribute_modifiers}). */
    public static final String KEY_ATTRIBUTE_MODIFIERS = "minecraft:attribute_modifiers";
    /** Canonical key for bundle contents ({@code minecraft:bundle_contents}). */
    public static final String KEY_BUNDLE_CONTENTS = "minecraft:bundle_contents";
    /** Canonical key for seeded container loot ({@code minecraft:container_loot}). */
    public static final String KEY_CONTAINER_LOOT = "minecraft:container_loot";
    /** Canonical key for tooltip display ({@code minecraft:tooltip_display}). */
    public static final String KEY_TOOLTIP_DISPLAY = "minecraft:tooltip_display";
    /** Canonical key for food properties ({@code minecraft:food}). */
    public static final String KEY_FOOD = "minecraft:food";
    /** Canonical key for consumable properties ({@code minecraft:consumable}). */
    public static final String KEY_CONSUMABLE = "minecraft:consumable";
    /** Canonical key for use remainder ({@code minecraft:use_remainder}). */
    public static final String KEY_USE_REMAINDER = "minecraft:use_remainder";
    /** Canonical key for equippable properties ({@code minecraft:equippable}). */
    public static final String KEY_EQUIPPABLE = "minecraft:equippable";
    /** Canonical key for block transformer ({@code minecraft:block_transformer}). */
    public static final String KEY_BLOCK_TRANSFORMER = "minecraft:block_transformer";
    /** Canonical key for Marrow's custom item durability/fill bar ({@code marrow:bar}, 5 bytes: {@code width: u8, rgb: u32 LE}). */
    public static final String KEY_BAR = "marrow:bar";
    /** Exact byte length of a {@link #KEY_BAR} payload ({@code 5}). */
    public static final int BAR_PAYLOAD_BYTES = 5;
    /** Canonical key for Marrow's custom lectern-book page count ({@code marrow:page_count}, 2 bytes: {@code u16 LE}, clamped {@code 1..=1024}). */
    public static final String KEY_PAGE_COUNT = "marrow:page_count";
    /** Exact byte length of a {@link #KEY_PAGE_COUNT} payload ({@code 2}). */
    public static final int PAGE_COUNT_PAYLOAD_BYTES = 2;

    private static final int ENCH_KIND_NUMERIC = 0;
    private static final int ENCH_KIND_NAMED = 1;
    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final byte[] EMPTY_PATCH_CANONICAL = new byte[] {
        0x4D, 0x43, 0x50, 0x31, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    };

    private static final long XXH_P1 = 0x9E3779B185EBCA87L;
    private static final long XXH_P2 = 0xC2B2AE3D27D4EB4FL;
    private static final long XXH_P3 = 0x165667B19E3779F9L;
    private static final long XXH_P4 = 0x85EBCA77C2B2AE63L;
    private static final long XXH_P5 = 0x27D4EB2F165667C5L;

    /** Canonical {@code xxh64} channel hash for {@link #INTERN_DELTA_CHANNEL}. */
    public static final long INTERN_DELTA_CHANNEL_HASH = xxh64(INTERN_DELTA_CHANNEL);
    /** Canonical {@code xxh64} hash of the 12-byte empty {@code "MCP1"} patch. */
    public static final long EMPTY_PATCH_HASH = xxh64(EMPTY_PATCH_CANONICAL, 0, PATCH_HEADER_BYTES, 0L);

    /**
     * Pluggable adapter converting version-specific Minecraft item stacks
     * ({@code 1.21.1}/{@code 26.1.2} {@code DataComponentPatch} or {@code 1.7.10}
     * {@code damage + NBTTagCompound}) to and from canonical {@code "MCP1"} bytes.
     *
     * @param <S> host item stack type
     */
    public interface StackSerializer<S> {
        /**
         * Serializes {@code stack}'s metadata into canonical {@code "MCP1"} v1 bytes.
         * Returning {@code null}, a zero-length array, or the 12-byte empty
         * {@code "MCP1"} header maps to {@link #META_ID_EMPTY}.
         */
        byte[] encodeComponents(S stack);

        /**
         * Reconstructs a host item stack for {@code itemHash} and {@code count}
         * with {@code canonicalMcp1} applied. Never called for an unknown
         * {@code metaId}. Return {@code null} if reconstruction fails.
         */
        S decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1);
    }

    /**
     * Package-private {@link StackSerializer} extension notified after an owning
     * {@link #internStack} succeeds, with the bridge and {@link #clearEpoch()} active
     * when {@code metaId} was resolved. Implementations must not call {@link #retain(int)}
     * or re-enter {@link #internStack}.
     */
    interface EpochStackSerializer<S> extends StackSerializer<S> {
        void onInterned(ComponentInternBridge bridge, S stack, int metaId, long clearEpoch);
    }

    /**
     * Receives freshly encoded {@code "MCD1"} delta frames whenever a new
     * JVM-originated {@code meta_id} is allocated. Implementations must be
     * non-blocking and must not re-enter this {@code ComponentInternBridge}.
     */
    public interface DeltaSink {
        /**
         * Pushes one {@code "MCD1"} frame on {@code channelHash}. Returning
         * {@code false} aborts and rolls back the new intern allocation.
         */
        boolean onDelta(long channelHash, int metaId, byte[] frame, int offset, int length);
    }

    /** Immutable single component patch entry. */
    public static final class ComponentEntry {
        private final String keyId;
        private final boolean removed;
        private final byte[] payload;

        private ComponentEntry(String keyId, boolean removed, byte[] payload) {
            this.keyId = Objects.requireNonNull(keyId, "keyId");
            this.removed = removed;
            if (removed || payload == null || payload.length == 0) {
                this.payload = EMPTY_BYTES;
            } else {
                this.payload = Arrays.copyOf(payload, payload.length);
            }
        }

        /** Creates a present ({@code removed == false}) component entry. */
        public static ComponentEntry present(String keyId, byte[] payload) {
            return new ComponentEntry(keyId, false, payload);
        }

        /** Creates a removal tombstone ({@code removed == true}, empty payload). */
        public static ComponentEntry removed(String keyId) {
            return new ComponentEntry(keyId, true, EMPTY_BYTES);
        }

        /** Returns the namespaced component key string. */
        public String keyId() {
            return keyId;
        }

        /** Returns {@code true} when this entry is a component removal tombstone. */
        public boolean isRemoved() {
            return removed;
        }

        /** Returns a copy of the raw component payload bytes (empty when removed). */
        public byte[] payload() {
            return payload.length == 0 ? EMPTY_BYTES : Arrays.copyOf(payload, payload.length);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ComponentEntry)) {
                return false;
            }
            ComponentEntry other = (ComponentEntry) o;
            return removed == other.removed
                    && keyId.equals(other.keyId)
                    && Arrays.equals(payload, other.payload);
        }

        @Override
        public int hashCode() {
            int h = keyId.hashCode();
            h = 31 * h + (removed ? 1 : 0);
            h = 31 * h + Arrays.hashCode(payload);
            return h;
        }
    }

    /** Immutable enchantment entry matching {@code component.EnchantmentEntry}. */
    public static final class EnchantmentEntry {
        private final boolean named;
        private final int numericId;
        private final String namedId;
        private final int level;

        private EnchantmentEntry(boolean named, int numericId, String namedId, int level) {
            this.named = named;
            this.numericId = numericId;
            this.namedId = namedId;
            this.level = level;
        }

        /** Creates a legacy numeric enchantment entry. */
        public static EnchantmentEntry numeric(int numericId, int level) {
            return new EnchantmentEntry(false, numericId, null, level);
        }

        /** Creates a namespaced string enchantment entry. */
        public static EnchantmentEntry named(String namedId, int level) {
            return new EnchantmentEntry(true, 0, Objects.requireNonNull(namedId, "namedId"), level);
        }

        /** Returns {@code true} for a named enchantment, {@code false} for numeric. */
        public boolean isNamed() {
            return named;
        }

        /** Returns the legacy numeric ID (only meaningful when {@link #isNamed()} is {@code false}). */
        public int numericId() {
            return numericId;
        }

        /** Returns the namespaced ID (only meaningful when {@link #isNamed()} is {@code true}). */
        public String namedId() {
            return namedId;
        }

        /** Returns the enchantment level. */
        public int level() {
            return level;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof EnchantmentEntry)) {
                return false;
            }
            EnchantmentEntry other = (EnchantmentEntry) o;
            return named == other.named
                    && numericId == other.numericId
                    && level == other.level
                    && Objects.equals(namedId, other.namedId);
        }

        @Override
        public int hashCode() {
            int h = named ? 1 : 0;
            h = 31 * h + numericId;
            h = 31 * h + (namedId == null ? 0 : namedId.hashCode());
            h = 31 * h + level;
            return h;
        }
    }

    /** Zero-copy view coordinates of a validated {@code "MCD1"} intern delta frame. */
    public static final class DecodedDelta {
        private final int metaId;
        private final int payloadOffset;
        private final int payloadLength;

        DecodedDelta(int metaId, int payloadOffset, int payloadLength) {
            this.metaId = metaId;
            this.payloadOffset = payloadOffset;
            this.payloadLength = payloadLength;
        }

        /** Returns the unsigned 32-bit {@code meta_id}. */
        public int metaId() {
            return metaId;
        }

        /** Returns the starting offset of the canonical {@code "MCP1"} payload inside the source buffer. */
        public int payloadOffset() {
            return payloadOffset;
        }

        /** Returns the byte length of the canonical {@code "MCP1"} payload. */
        public int payloadLength() {
            return payloadLength;
        }
    }

    private static final class ByteSliceKey {
        final byte[] data;
        final int offset;
        final int length;
        final long xxh;
        final int hashCode;

        ByteSliceKey(byte[] data, int offset, int length, long xxh) {
            this.data = data;
            this.offset = offset;
            this.length = length;
            this.xxh = xxh;
            this.hashCode = (int) (xxh ^ (xxh >>> 32));
        }

        boolean matches(byte[] other, int otherOff, int otherLen) {
            if (length != otherLen) {
                return false;
            }
            for (int i = 0; i < length; i++) {
                if (data[offset + i] != other[otherOff + i]) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ByteSliceKey)) {
                return false;
            }
            ByteSliceKey other = (ByteSliceKey) o;
            return xxh == other.xxh && matches(other.data, other.offset, other.length);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class Entry {
        final int metaId;
        final byte[] canonical;
        final long hash;
        final ByteSliceKey key;
        int refCount;
        boolean inGrace;
        long releasedEpoch;
        Entry lruPrev;
        Entry lruNext;
        /** Optional cross-range (JVM <-> Blood) alias holding identical canonical MCP1 bytes. */
        Entry alias;

        Entry(int metaId, byte[] canonical, long hash, int refCount) {
            this.metaId = metaId;
            this.canonical = canonical;
            this.hash = hash;
            this.key = new ByteSliceKey(canonical, 0, canonical.length, hash);
            this.refCount = refCount;
        }
    }

    private static final class IndexedEntry {
        final int origIndex;
        final long keyHash;
        final byte[] keyBytes;
        final boolean removed;
        final byte[] payload;

        IndexedEntry(int origIndex, long keyHash, byte[] keyBytes, boolean removed, byte[] payload) {
            this.origIndex = origIndex;
            this.keyHash = keyHash;
            this.keyBytes = keyBytes;
            this.removed = removed;
            this.payload = payload;
        }
    }

    private static final Comparator<IndexedEntry> INDEXED_ENTRY_ORDER = new Comparator<IndexedEntry>() {
        @Override
        public int compare(IndexedEntry a, IndexedEntry b) {
            int c = Long.compareUnsigned(a.keyHash, b.keyHash);
            if (c != 0) {
                return c;
            }
            c = compareUnsignedBytes(a.keyBytes, 0, a.keyBytes.length, b.keyBytes, 0, b.keyBytes.length);
            if (c != 0) {
                return c;
            }
            return Integer.compare(a.origIndex, b.origIndex);
        }
    };

    private static final class IndexedEnchant {
        final EnchantmentEntry entry;
        final byte[] nameBytes;

        IndexedEnchant(EnchantmentEntry entry, byte[] nameBytes) {
            this.entry = entry;
            this.nameBytes = nameBytes;
        }
    }

    private static final Comparator<IndexedEnchant> INDEXED_ENCHANT_ORDER = new Comparator<IndexedEnchant>() {
        @Override
        public int compare(IndexedEnchant a, IndexedEnchant b) {
            if (!a.entry.isNamed()) {
                if (b.entry.isNamed()) {
                    return -1;
                }
                int c = Integer.compare(a.entry.numericId(), b.entry.numericId());
                return c != 0 ? c : Integer.compare(a.entry.level(), b.entry.level());
            }
            if (!b.entry.isNamed()) {
                return 1;
            }
            int c = compareUnsignedBytes(a.nameBytes, 0, a.nameBytes.length, b.nameBytes, 0, b.nameBytes.length);
            return c != 0 ? c : Integer.compare(a.entry.level(), b.entry.level());
        }
    };

    private final Object lock = new Object();
    private final int maxEntries;
    private final long maxBytes;
    private final HashMap<Integer, Entry> byId = new HashMap<Integer, Entry>();
    private final HashMap<ByteSliceKey, Entry> byContent = new HashMap<ByteSliceKey, Entry>();
    private DeltaSink deltaSink;
    private Entry graceHead;
    private Entry graceTail;
    private Entry lruHead;
    private Entry lruTail;
    private int pinnedCount;
    private int graceCount;
    private int evictableCount;
    private long liveBytes;
    private long graceBytes;
    private long evictableBytes;
    private int graceEpochs;
    private long drainEpoch;
    private int nextJvmId = JVM_META_ID_MIN;
    private boolean jvmIdsExhausted;
    private long evictedCount;
    private long emittedDeltaBytes;
    private volatile long clearEpoch;

    /** Creates a bridge with default limits ({@code 65,536} entries, {@code 16 MiB}) and no delta sink. */
    public ComponentInternBridge() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_BYTES, null, 0);
    }

    /** Creates a bridge with default limits and the given {@link DeltaSink}. */
    public ComponentInternBridge(DeltaSink deltaSink) {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_BYTES, deltaSink, 0);
    }

    /** Creates a bridge enforcing {@code maxEntries} and {@code maxBytes}. */
    public ComponentInternBridge(int maxEntries, long maxBytes) {
        this(maxEntries, maxBytes, null, 0);
    }

    /** Creates a bridge enforcing {@code maxEntries} and {@code maxBytes} with an optional {@link DeltaSink}. */
    public ComponentInternBridge(int maxEntries, long maxBytes, DeltaSink deltaSink) {
        this(maxEntries, maxBytes, deltaSink, 0);
    }

    /**
     * Creates a bridge enforcing {@code maxEntries}, {@code maxBytes}, and a deferred eviction
     * grace window of {@code graceEpochs} completed {@link #advanceDrainEpoch()} calls.
     */
    public ComponentInternBridge(int maxEntries, long maxBytes, DeltaSink deltaSink, int graceEpochs) {
        if (maxEntries < 0) {
            throw new IllegalArgumentException("maxEntries must be >= 0: " + maxEntries);
        }
        if (maxBytes < 0L) {
            throw new IllegalArgumentException("maxBytes must be >= 0: " + maxBytes);
        }
        if (graceEpochs < 0) {
            throw new IllegalArgumentException("graceEpochs must be >= 0: " + graceEpochs);
        }
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
        this.deltaSink = deltaSink;
        this.graceEpochs = graceEpochs;
    }

    /** Installs or replaces the {@link DeltaSink} notified on new JVM allocations. */
    public void setDeltaSink(DeltaSink deltaSink) {
        synchronized (lock) {
            this.deltaSink = deltaSink;
        }
    }

    /** Returns {@code true} when a {@link DeltaSink} is currently installed. */
    public boolean hasDeltaSink() {
        synchronized (lock) {
            return deltaSink != null;
        }
    }

    /** Returns the configured maximum number of resident non-empty entries. */
    public int maxEntries() {
        return maxEntries;
    }

    /** Returns the configured maximum total canonical byte size across resident entries. */
    public long maxBytes() {
        return maxBytes;
    }

    /** Returns the total number of resident non-empty entries (pinned + unreferenced). */
    public int size() {
        synchronized (lock) {
            return byId.size();
        }
    }

    /** Returns the number of resident entries with {@code refCount > 0}. */
    public int pinnedCount() {
        synchronized (lock) {
            return pinnedCount;
        }
    }

    /**
     * Returns the number of resident entries with {@code refCount == 0} (both grace-protected
     * and currently eligible for LRU eviction).
     */
    public int unreferencedCount() {
        synchronized (lock) {
            return evictableCount + graceCount;
        }
    }

    /** Returns the number of unreferenced entries still inside the deferred eviction grace window. */
    public int graceCount() {
        synchronized (lock) {
            return graceCount;
        }
    }

    /** Returns the number of unreferenced entries past the grace window and eligible for LRU eviction. */
    public int evictableCount() {
        synchronized (lock) {
            return evictableCount;
        }
    }

    /** Returns the configured number of drain epochs before a newly released entry may be evicted. */
    public int graceEpochs() {
        synchronized (lock) {
            return graceEpochs;
        }
    }

    /** Updates the deferred eviction grace window and promotes any newly expired entries to LRU. */
    public void setGraceEpochs(int graceEpochs) {
        if (graceEpochs < 0) {
            throw new IllegalArgumentException("graceEpochs must be >= 0: " + graceEpochs);
        }
        synchronized (lock) {
            this.graceEpochs = graceEpochs;
            promoteExpiredGraceLocked();
        }
    }

    /** Returns the current monotonic command-drain epoch (reset to {@code 0} on {@link #clear()}). */
    public long drainEpoch() {
        synchronized (lock) {
            return drainEpoch;
        }
    }

    /**
     * Advances the command-drain epoch by 1 after queued commands have drained to empty and
     * promotes unreferenced entries whose grace window has elapsed into the evictable LRU queue.
     * Does not evict any entry; eviction happens only when capacity is needed or via
     * {@link #evictUnreferenced()}.
     */
    public long advanceDrainEpoch() {
        synchronized (lock) {
            if (drainEpoch < Long.MAX_VALUE) {
                drainEpoch++;
            }
            promoteExpiredGraceLocked();
            return drainEpoch;
        }
    }

    /** Returns the sum of canonical {@code "MCP1"} byte lengths across all resident entries. */
    public long liveBytes() {
        synchronized (lock) {
            return liveBytes;
        }
    }

    /** Returns total unreferenced entries evicted by capacity pressure or {@link #evictUnreferenced()}. */
    public long evictedCount() {
        synchronized (lock) {
            return evictedCount;
        }
    }

    /**
     * Returns the monotonic count of {@code "MCD1"} delta bytes accepted by the installed
     * {@link DeltaSink} (both definition and eviction frames). Never decreases on eviction or
     * {@link #clear()}.
     */
    public long emittedDeltaBytes() {
        synchronized (lock) {
            return emittedDeltaBytes;
        }
    }

    /** Returns {@code true} when {@code metaId} resolves to a live entry ({@code 0} is always live). */
    public boolean contains(int metaId) {
        if (metaId == META_ID_EMPTY) {
            return true;
        }
        if (metaId == META_ID_INVALID) {
            return false;
        }
        synchronized (lock) {
            return byId.containsKey(Integer.valueOf(metaId));
        }
    }

    /** Alias for {@link #contains(int)} ({@code 0} is always live; {@link #META_ID_INVALID} is {@code false}). */
    public boolean containsMetaId(int metaId) {
        return contains(metaId);
    }

    /**
     * Resolves {@code metaId} to its preferred live handle, returning {@link #META_ID_INVALID} if
     * absent. When a JVM-range entry has been aliased by a live Blood-range entry with identical
     * canonical bytes (for example after a world reload), returns the Blood-range {@code meta_id}.
     */
    public int resolveCanonicalId(int metaId) {
        return resolveCanonicalIdAtEpoch(metaId, -1L);
    }

    /**
     * Atomically resolves {@code metaId} to its preferred live handle without incrementing its
     * reference count or refreshing its grace or LRU position. Returns {@link #META_ID_INVALID} if
     * absent or if {@code expectedClearEpoch >= 0} and {@link #clearEpoch()} no longer matches.
     */
    public int resolveCanonicalIdAtEpoch(int metaId, long expectedClearEpoch) {
        if (metaId == META_ID_EMPTY) {
            return META_ID_EMPTY;
        }
        if (metaId == META_ID_INVALID) {
            return META_ID_INVALID;
        }
        synchronized (lock) {
            if (expectedClearEpoch >= 0L && clearEpoch != expectedClearEpoch) {
                return META_ID_INVALID;
            }
            Entry e = byId.get(Integer.valueOf(metaId));
            if (e == null) {
                return META_ID_INVALID;
            }
            Entry peer = e.alias;
            if (peer != null && isBloodMetaId(peer.metaId)) {
                return peer.metaId;
            }
            return metaId;
        }
    }

    /**
     * Atomically resolves {@code metaId} to its preferred live handle (promoting a JVM-range entry
     * to a live Blood-range alias when present) and increments the resolved entry's reference count
     * by 1. Writes {@link #clearEpoch()} to {@code epochOut[0]} when non-null. Returns
     * {@link #META_ID_INVALID} without retaining if absent or if {@code expectedClearEpoch >= 0}
     * and {@link #clearEpoch()} no longer matches.
     */
    public int resolveAndRetainCanonicalId(int metaId, long expectedClearEpoch, long[] epochOut) {
        if (metaId == META_ID_EMPTY) {
            return META_ID_EMPTY;
        }
        if (metaId == META_ID_INVALID) {
            return META_ID_INVALID;
        }
        synchronized (lock) {
            if (expectedClearEpoch >= 0L && clearEpoch != expectedClearEpoch) {
                return META_ID_INVALID;
            }
            Entry e = byId.get(Integer.valueOf(metaId));
            if (e == null) {
                return META_ID_INVALID;
            }
            Entry peer = e.alias;
            Entry target = (peer != null && isBloodMetaId(peer.metaId)) ? peer : e;
            retainLocked(target);
            if (epochOut != null) {
                epochOut[0] = clearEpoch;
            }
            return target.metaId;
        }
    }

    /**
     * Atomically resolves {@code metaId} to its preferred live handle without incrementing its
     * reference count. When the resolved entry is unreferenced, refreshes its grace window (or LRU
     * recency when {@link #graceEpochs()} is {@code 0}). Returns {@link #META_ID_INVALID} if absent
     * or if {@code expectedClearEpoch >= 0} and {@link #clearEpoch()} no longer matches.
     */
    public int resolveAndTouchCanonicalId(int metaId, long expectedClearEpoch) {
        if (metaId == META_ID_EMPTY) {
            return META_ID_EMPTY;
        }
        if (metaId == META_ID_INVALID) {
            return META_ID_INVALID;
        }
        synchronized (lock) {
            if (expectedClearEpoch >= 0L && clearEpoch != expectedClearEpoch) {
                return META_ID_INVALID;
            }
            Entry e = byId.get(Integer.valueOf(metaId));
            if (e == null) {
                return META_ID_INVALID;
            }
            Entry peer = e.alias;
            Entry target = (peer != null && isBloodMetaId(peer.metaId)) ? peer : e;
            if (target.refCount == 0) {
                refreshGraceLocked(target);
            }
            return target.metaId;
        }
    }

    /**
     * Returns the current unsigned reference count of {@code metaId}, or {@code 0}
     * for {@link #META_ID_EMPTY}, absent entries, or LRU-queued entries.
     */
    public int refCount(int metaId) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return 0;
        }
        synchronized (lock) {
            Entry e = byId.get(metaId);
            return e == null ? 0 : e.refCount;
        }
    }

    /**
     * Returns a copy of the canonical {@code "MCP1"} bytes for {@code metaId},
     * or {@code null} if {@code metaId} is unknown. Touches LRU recency when
     * the entry is unreferenced and past its grace window.
     */
    public byte[] lookupBytes(int metaId) {
        if (metaId == META_ID_EMPTY) {
            return emptyPatchBytes();
        }
        if (metaId == META_ID_INVALID) {
            return null;
        }
        synchronized (lock) {
            Entry e = byId.get(metaId);
            if (e == null) {
                return null;
            }
            if (e.refCount == 0 && !e.inGrace) {
                touchLruLocked(e);
            }
            return Arrays.copyOf(e.canonical, e.canonical.length);
        }
    }

    /** Decodes and returns the component entries stored under {@code metaId}, or {@code null} if absent. */
    public List<ComponentEntry> lookupPatch(int metaId) {
        byte[] raw = lookupBytes(metaId);
        if (raw == null) {
            return null;
        }
        return decodePatch(raw, 0, raw.length);
    }

    /** Returns the cached {@code xxh64} hash for {@code metaId}, or {@code null} if absent. */
    public Long lookupHash(int metaId) {
        if (metaId == META_ID_EMPTY) {
            return Long.valueOf(EMPTY_PATCH_HASH);
        }
        if (metaId == META_ID_INVALID) {
            return null;
        }
        synchronized (lock) {
            Entry e = byId.get(metaId);
            return e == null ? null : Long.valueOf(e.hash);
        }
    }

    /**
     * Looks up the {@code meta_id} for canonical {@code "MCP1"} bytes without
     * inserting or changing reference counts. Returns {@link #META_ID_EMPTY} for
     * empty slices or the 12-byte empty patch, and {@link #META_ID_INVALID} if absent.
     */
    public int lookupIdByBytes(byte[] canonical, int off, int len) {
        if (canonical == null) {
            return META_ID_EMPTY;
        }
        if (!rangeValid(canonical, off, len)) {
            return META_ID_INVALID;
        }
        if (len == 0) {
            return META_ID_EMPTY;
        }
        if (isEmptyCanonicalPatch(canonical, off, len)) {
            return META_ID_EMPTY;
        }
        long hash = xxh64(canonical, off, len, 0L);
        ByteSliceKey probe = new ByteSliceKey(canonical, off, len, hash);
        synchronized (lock) {
            Entry e = byContent.get(probe);
            return e == null ? META_ID_INVALID : e.metaId;
        }
    }

    /**
     * Interns validated canonical {@code "MCP1"} bytes, incrementing the refcount
     * on hit or allocating a new JVM {@code meta_id} in {@code [1 .. 0x7FFFFFFF]}
     * on miss.
     *
     * <p>Returns {@link #META_ID_EMPTY} for empty input or the canonical 12-byte
     * empty patch. Returns {@link #META_ID_INVALID} if the bytes are not strictly
     * canonical {@code "MCP1"}, if the capacity limits cannot be satisfied by
     * evicting unreferenced entries, or if the configured {@link DeltaSink}
     * rejects the frame.
     */
    public int internCanonical(byte[] canonical) {
        return canonical == null ? META_ID_EMPTY : internCanonical(canonical, 0, canonical.length);
    }

    /** Slice overload of {@link #internCanonical(byte[])}. */
    public int internCanonical(byte[] canonical, int off, int len) {
        return internCanonicalImpl(canonical, off, len, true, null);
    }

    /**
     * Interns validated canonical {@code "MCP1"} bytes with an owned reference ({@code refCount++})
     * and writes the active {@link #clearEpoch()} to {@code epochOut[0]} when non-null.
     */
    public int internCanonicalAtEpoch(byte[] canonical, int off, int len, long[] epochOut) {
        return internCanonicalImpl(canonical, off, len, true, epochOut);
    }

    /**
     * Interns validated canonical {@code "MCP1"} bytes without adding a persistent reference.
     * New entries start with {@code refCount == 0} inside the deferred grace window (or LRU queue
     * when {@link #graceEpochs()} is {@code 0}); hits on existing unreferenced entries refresh
     * their grace window, and hits on pinned entries leave their reference count unchanged.
     */
    public int internCanonicalTransient(byte[] canonical) {
        return canonical == null ? META_ID_EMPTY : internCanonicalImpl(canonical, 0, canonical.length, false, null);
    }

    /** Slice overload of {@link #internCanonicalTransient(byte[])}. */
    public int internCanonicalTransient(byte[] canonical, int off, int len) {
        return internCanonicalImpl(canonical, off, len, false, null);
    }

    /**
     * Slice overload of {@link #internCanonicalTransient(byte[])} that also records the active
     * {@link #clearEpoch()} into {@code epochOut[0]} when non-null.
     */
    public int internCanonicalTransientAtEpoch(byte[] canonical, int off, int len, long[] epochOut) {
        return internCanonicalImpl(canonical, off, len, false, epochOut);
    }

    private int internCanonicalImpl(byte[] canonical, int off, int len, boolean retain, long[] epochOut) {
        if (canonical == null) {
            return META_ID_EMPTY;
        }
        if (!rangeValid(canonical, off, len)) {
            return META_ID_INVALID;
        }
        if (len == 0) {
            return META_ID_EMPTY;
        }
        if (isEmptyCanonicalPatch(canonical, off, len)) {
            return META_ID_EMPTY;
        }
        if (!isValidCanonicalPatch(canonical, off, len)) {
            return META_ID_INVALID;
        }
        long hash = xxh64(canonical, off, len, 0L);
        ByteSliceKey probe = new ByteSliceKey(canonical, off, len, hash);
        synchronized (lock) {
            Entry existing = byContent.get(probe);
            if (existing != null) {
                if (retain) {
                    retainLocked(existing);
                } else if (existing.refCount == 0) {
                    refreshGraceLocked(existing);
                }
                if (epochOut != null) {
                    epochOut[0] = clearEpoch;
                }
                return existing.metaId;
            }
            if (deltaSink != null && len > DELTA_MAX_PAYLOAD_BYTES) {
                return META_ID_INVALID;
            }
            if (!canMakeRoomLocked(len, 0, 0L)) {
                return META_ID_INVALID;
            }
            int savedNextJvmId = nextJvmId;
            boolean savedExhausted = jvmIdsExhausted;
            int assigned = allocJvmIdLocked();
            if (assigned == META_ID_INVALID) {
                return META_ID_INVALID;
            }
            // Emit eviction deltas before the new definition frame so bounded peer caches free
            // capacity and old content keys first.
            boolean madeRoom;
            try {
                madeRoom = evictToMakeRoomLocked(len);
            } catch (RuntimeException | Error ex) {
                nextJvmId = savedNextJvmId;
                jvmIdsExhausted = savedExhausted;
                throw ex;
            }
            if (!madeRoom) {
                nextJvmId = savedNextJvmId;
                jvmIdsExhausted = savedExhausted;
                return META_ID_INVALID;
            }
            if (deltaSink != null) {
                byte[] frame = new byte[DELTA_HEADER_BYTES + len];
                writeDeltaHeader(frame, 0, 0, assigned, len, hash);
                System.arraycopy(canonical, off, frame, DELTA_HEADER_BYTES, len);
                boolean accepted;
                try {
                    accepted = deltaSink.onDelta(INTERN_DELTA_CHANNEL_HASH, assigned, frame, 0, frame.length);
                } catch (RuntimeException | Error ex) {
                    nextJvmId = savedNextJvmId;
                    jvmIdsExhausted = savedExhausted;
                    throw ex;
                }
                if (!accepted) {
                    nextJvmId = savedNextJvmId;
                    jvmIdsExhausted = savedExhausted;
                    return META_ID_INVALID;
                }
                emittedDeltaBytes += frame.length;
            }
            byte[] copy = Arrays.copyOfRange(canonical, off, off + len);
            Entry added = new Entry(assigned, copy, hash, retain ? 1 : 0);
            byId.put(Integer.valueOf(assigned), added);
            byContent.put(added.key, added);
            liveBytes += len;
            if (retain) {
                pinnedCount++;
            } else {
                enqueueUnreferencedLocked(added);
            }
            if (epochOut != null) {
                epochOut[0] = clearEpoch;
            }
            return assigned;
        }
    }

    /** Canonicalizes, encodes, and interns {@code entries}. */
    public int internPatch(List<ComponentEntry> entries) {
        return internPatchAtEpoch(entries, null);
    }

    int internPatchAtEpoch(List<ComponentEntry> entries, long[] epochOut) {
        if (entries == null || entries.isEmpty()) {
            return META_ID_EMPTY;
        }
        byte[] encoded = encodePatchChecked(entries);
        if (encoded == null) {
            return META_ID_INVALID;
        }
        return internCanonicalAtEpoch(encoded, 0, encoded.length, epochOut);
    }

    /** Serializes {@code stack} via {@code serializer} and interns its canonical patch. */
    public <S> int internStack(S stack, StackSerializer<S> serializer) {
        Objects.requireNonNull(serializer, "serializer");
        if (stack == null) {
            return META_ID_EMPTY;
        }
        byte[] raw = serializer.encodeComponents(stack);
        if (raw == null || raw.length == 0) {
            return META_ID_EMPTY;
        }
        if (serializer instanceof EpochStackSerializer<?>) {
            long[] epochOut = new long[1];
            int metaId = internCanonicalAtEpoch(raw, 0, raw.length, epochOut);
            if (metaId != META_ID_EMPTY && metaId != META_ID_INVALID) {
                @SuppressWarnings("unchecked")
                EpochStackSerializer<S> epochSerializer = (EpochStackSerializer<S>) serializer;
                epochSerializer.onInterned(this, stack, metaId, epochOut[0]);
            }
            return metaId;
        }
        return internCanonical(raw, 0, raw.length);
    }

    /**
     * Reconstructs a host item stack using {@code serializer}. Fails closed by
     * returning {@code null} (without invoking {@code serializer}) when
     * {@code metaId} is unknown, preventing silent enchantment stripping.
     */
    public <S> S decodeStack(long itemHash, int count, int metaId, StackSerializer<S> serializer) {
        Objects.requireNonNull(serializer, "serializer");
        byte[] canonical = lookupBytes(metaId);
        if (canonical == null) {
            return null;
        }
        return serializer.decodeStack(itemHash, count, metaId, canonical);
    }

    /**
     * Registers an explicit {@code (metaId, canonical)} binding received from a
     * peer (for example Blood over {@code PacketArena}), preserving bijectivity
     * and capacity limits.
     *
     * <p>Re-inserting an identical live pair increments its reference count and
     * returns {@code true}. Conflicts against referenced ({@code refCount > 0})
     * entries return {@code false}; conflicts against unreferenced
     * ({@code refCount == 0}) entries replace them so peer lowest-ID-first reuse
     * works cleanly.
     */
    public boolean insertWithId(int metaId, byte[] canonical, int off, int len) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return false;
        }
        if (canonical == null || len == 0 || !rangeValid(canonical, off, len)) {
            return false;
        }
        if (isEmptyCanonicalPatch(canonical, off, len) || !isValidCanonicalPatch(canonical, off, len)) {
            return false;
        }
        long hash = xxh64(canonical, off, len, 0L);
        ByteSliceKey probe = new ByteSliceKey(canonical, off, len, hash);
        synchronized (lock) {
            Entry existingById = byId.get(Integer.valueOf(metaId));
            if (existingById != null) {
                if (existingById.hash == hash && existingById.key.matches(canonical, off, len)) {
                    retainLocked(existingById);
                    return true;
                }
                if (existingById.refCount != 0 || existingById.inGrace) {
                    return false;
                }
            }
            Entry existingByContent = byContent.get(probe);
            boolean dropContent = false;
            Entry dropPeer = null;
            Entry aliasTarget = null;
            if (existingByContent != null && existingByContent != existingById) {
                if (existingByContent.refCount != 0 || existingByContent.inGrace) {
                    // Allow a Blood-range ID to alias a pinned or grace-protected JVM-range entry
                    // with identical bytes (e.g. post-reload inventory mirror before lazy
                    // CMD_COMPONENT_INTERN) while keeping same-range and JVM-over-Blood strict.
                    if (isBloodMetaId(metaId)
                            && isJvmMetaId(existingByContent.metaId)
                            && existingByContent.alias == null) {
                        aliasTarget = existingByContent;
                    } else {
                        return false;
                    }
                } else {
                    Entry peer = existingByContent.alias;
                    if (peer != null && peer != existingById) {
                        if (isBloodMetaId(metaId) && isJvmMetaId(peer.metaId)) {
                            dropContent = true;
                            aliasTarget = peer;
                        } else if (peer.refCount != 0 || peer.inGrace) {
                            return false;
                        } else {
                            dropContent = true;
                            dropPeer = peer;
                        }
                    } else {
                        dropContent = true;
                    }
                }
            }
            int dropCount = 0;
            long dropBytes = 0L;
            if (existingById != null) {
                dropCount++;
                dropBytes += existingById.canonical.length;
            }
            if (dropContent) {
                dropCount++;
                dropBytes += existingByContent.canonical.length;
            }
            if (dropPeer != null) {
                dropCount++;
                dropBytes += dropPeer.canonical.length;
            }
            if (!canMakeRoomLocked(len, dropCount, dropBytes)) {
                return false;
            }
            if (existingById != null && !evictEntryLocked(existingById)) {
                return false;
            }
            if (dropContent && !evictEntryLocked(existingByContent)) {
                return false;
            }
            if (dropPeer != null && !evictEntryLocked(dropPeer)) {
                return false;
            }
            if (!evictToMakeRoomLocked(len)) {
                return false;
            }
            byte[] copy = Arrays.copyOfRange(canonical, off, off + len);
            Entry added = new Entry(metaId, copy, hash, 1);
            if (aliasTarget != null && byId.get(Integer.valueOf(aliasTarget.metaId)) == aliasTarget) {
                added.alias = aliasTarget;
                aliasTarget.alias = added;
            }
            byId.put(Integer.valueOf(metaId), added);
            byContent.put(added.key, added);
            pinnedCount++;
            liveBytes += len;
            return true;
        }
    }

    /**
     * Validates, decodes, and applies one {@code "MCD1"} definition or eviction delta frame.
     * Returns the inserted or evicted {@code meta_id}, or {@link #META_ID_INVALID} on failure.
     */
    public int applyInternDelta(byte[] raw, int off, int len) {
        int evictedId = decodeEvictDelta(raw, off, len);
        if (evictedId != META_ID_INVALID) {
            synchronized (lock) {
                Entry e = byId.get(Integer.valueOf(evictedId));
                if (e != null) {
                    removeEntryLocked(e, true);
                }
            }
            return evictedId;
        }
        DecodedDelta delta = decodeInternDelta(raw, off, len);
        if (delta == null) {
            return META_ID_INVALID;
        }
        return insertWithId(delta.metaId, raw, delta.payloadOffset, delta.payloadLength)
                ? delta.metaId
                : META_ID_INVALID;
    }

    /** Encodes an {@code "MCD1"} frame for a currently resident non-empty {@code metaId}. */
    public int encodeInternDeltaForId(int metaId, byte[] out, int outOff) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID || out == null || outOff < 0) {
            return 0;
        }
        synchronized (lock) {
            Entry e = byId.get(Integer.valueOf(metaId));
            if (e == null) {
                return 0;
            }
            int plen = e.canonical.length;
            if (plen == 0 || plen > DELTA_MAX_PAYLOAD_BYTES) {
                return 0;
            }
            int total = DELTA_HEADER_BYTES + plen;
            if (out.length - outOff < total) {
                return 0;
            }
            writeDeltaHeader(out, outOff, 0, metaId, plen, e.hash);
            System.arraycopy(e.canonical, 0, out, outOff + DELTA_HEADER_BYTES, plen);
            return total;
        }
    }

    /**
     * Increments the reference count of {@code metaId}, saturating at
     * {@code 0xFFFFFFFF}. Returns {@code true} for {@link #META_ID_EMPTY} and
     * resident entries; {@code false} when absent.
     */
    public boolean retain(int metaId) {
        if (metaId == META_ID_EMPTY) {
            return true;
        }
        if (metaId == META_ID_INVALID) {
            return false;
        }
        synchronized (lock) {
            Entry e = byId.get(Integer.valueOf(metaId));
            if (e == null) {
                return false;
            }
            retainLocked(e);
            return true;
        }
    }

    /**
     * Decrements the reference count of {@code metaId}. When the count reaches
     * {@code 0}, the entry moves to the MRU end of the eviction queue rather than
     * disappearing immediately. Saturated {@code 0xFFFFFFFF} entries remain pinned.
     */
    public boolean release(int metaId) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return false;
        }
        synchronized (lock) {
            return releaseLocked(metaId);
        }
    }

    /**
     * Decrements the reference count of {@code metaId} only when {@link #clearEpoch()} still
     * equals {@code expectedClearEpoch}, so a stale mirror handle cannot release a newly allocated
     * entry from a later world session.
     */
    public boolean releaseAtEpoch(int metaId, long expectedClearEpoch) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return false;
        }
        synchronized (lock) {
            if (clearEpoch != expectedClearEpoch) {
                return false;
            }
            return releaseLocked(metaId);
        }
    }

    private boolean releaseLocked(int metaId) {
        Entry e = byId.get(Integer.valueOf(metaId));
        if (e == null || e.refCount == 0) {
            return false;
        }
        if (e.refCount == 0xFFFFFFFF) {
            return true;
        }
        e.refCount--;
        if (e.refCount == 0) {
            pinnedCount--;
            enqueueUnreferencedLocked(e);
        }
        return true;
    }

    /**
     * Immediately evicts all unreferenced ({@code refCount == 0}) entries whose grace window has
     * elapsed and returns how many were removed. Stops early if a configured {@link DeltaSink}
     * rejects an eviction frame so peer caches stay consistent.
     */
    public int evictUnreferenced() {
        synchronized (lock) {
            int removed = 0;
            while (lruHead != null) {
                if (!evictEntryLocked(lruHead)) {
                    break;
                }
                removed++;
            }
            return removed;
        }
    }

    /**
     * Removes all resident non-empty entries (both pinned and unreferenced), clears the grace and
     * LRU queues and byte/reference counters, and resets the JVM ID cursor to
     * {@link #JVM_META_ID_MIN}. Preserves {@code maxEntries}, {@code maxBytes},
     * {@code graceEpochs}, {@link DeltaSink}, and cumulative {@link #evictedCount()}. Intended
     * for full world unload or server disconnect.
     */
    public void clear() {
        synchronized (lock) {
            for (Entry e : byId.values()) {
                e.inGrace = false;
                e.releasedEpoch = 0L;
                e.lruPrev = null;
                e.lruNext = null;
                e.alias = null;
            }
            byId.clear();
            byContent.clear();
            graceHead = null;
            graceTail = null;
            lruHead = null;
            lruTail = null;
            pinnedCount = 0;
            graceCount = 0;
            evictableCount = 0;
            liveBytes = 0L;
            graceBytes = 0L;
            evictableBytes = 0L;
            drainEpoch = 0L;
            nextJvmId = JVM_META_ID_MIN;
            jvmIdsExhausted = false;
            clearEpoch++;
        }
    }

    /** Returns the monotonic count of {@link #clear()} calls completed on this bridge. */
    public long clearEpoch() {
        return clearEpoch;
    }

    /** Package-private test hook for positioning the monotonic JVM ID cursor near exhaustion. */
    void setNextJvmIdForTest(int nextId) {
        if (nextId < JVM_META_ID_MIN) {
            throw new IllegalArgumentException("nextId must be in JVM range: " + nextId);
        }
        synchronized (lock) {
            this.nextJvmId = nextId;
            this.jvmIdsExhausted = false;
        }
    }

    private void retainLocked(Entry e) {
        if (e.refCount == 0) {
            unlinkUnreferencedLocked(e);
            pinnedCount++;
            e.refCount = 1;
        } else if (e.refCount != 0xFFFFFFFF) {
            e.refCount++;
        }
    }

    private void enqueueUnreferencedLocked(Entry e) {
        e.releasedEpoch = drainEpoch;
        if (graceEpochs > 0) {
            e.inGrace = true;
            graceCount++;
            graceBytes += e.canonical.length;
            appendGraceTailLocked(e);
        } else {
            e.inGrace = false;
            evictableCount++;
            evictableBytes += e.canonical.length;
            appendLruTailLocked(e);
        }
    }

    private void unlinkUnreferencedLocked(Entry e) {
        if (e.inGrace) {
            unlinkGraceLocked(e);
            e.inGrace = false;
            graceCount--;
            graceBytes -= e.canonical.length;
        } else {
            unlinkLruLocked(e);
            evictableCount--;
            evictableBytes -= e.canonical.length;
        }
    }

    private void refreshGraceLocked(Entry e) {
        if (graceEpochs > 0) {
            e.releasedEpoch = drainEpoch;
            if (e.inGrace) {
                if (e != graceTail) {
                    unlinkGraceLocked(e);
                    appendGraceTailLocked(e);
                }
            } else {
                unlinkLruLocked(e);
                evictableCount--;
                evictableBytes -= e.canonical.length;
                e.inGrace = true;
                graceCount++;
                graceBytes += e.canonical.length;
                appendGraceTailLocked(e);
            }
        } else {
            touchLruLocked(e);
        }
    }

    private void promoteExpiredGraceLocked() {
        while (graceHead != null && (drainEpoch - graceHead.releasedEpoch) >= graceEpochs) {
            Entry e = graceHead;
            unlinkGraceLocked(e);
            e.inGrace = false;
            graceCount--;
            graceBytes -= e.canonical.length;
            evictableCount++;
            evictableBytes += e.canonical.length;
            appendLruTailLocked(e);
        }
    }

    private boolean canMakeRoomLocked(int incomingBytes, int dropEvictableCount, long dropEvictableBytes) {
        if (maxEntries <= 0 || incomingBytes > maxBytes) {
            return false;
        }
        int remainingEvictable = evictableCount - dropEvictableCount;
        long remainingEvictableBytes = evictableBytes - dropEvictableBytes;
        int minEntries = (byId.size() - dropEvictableCount) - remainingEvictable;
        long minBytes = (liveBytes - dropEvictableBytes) - remainingEvictableBytes;
        return (minEntries < maxEntries) && (maxBytes - minBytes >= incomingBytes);
    }

    private boolean evictToMakeRoomLocked(int incomingBytes) {
        while ((byId.size() >= maxEntries || maxBytes - liveBytes < incomingBytes) && lruHead != null) {
            if (!evictEntryLocked(lruHead)) {
                return false;
            }
        }
        return byId.size() < maxEntries && maxBytes - liveBytes >= incomingBytes;
    }

    private boolean evictEntryLocked(Entry e) {
        if (deltaSink != null && isJvmMetaId(e.metaId)) {
            byte[] frame = new byte[DELTA_HEADER_BYTES];
            writeDeltaHeader(frame, 0, DELTA_FLAG_EVICT, e.metaId, 0, 0L);
            if (!deltaSink.onDelta(INTERN_DELTA_CHANNEL_HASH, e.metaId, frame, 0, DELTA_HEADER_BYTES)) {
                return false;
            }
            emittedDeltaBytes += DELTA_HEADER_BYTES;
        }
        removeEntryLocked(e, true);
        return true;
    }

    private void removeEntryLocked(Entry e, boolean countEviction) {
        if (e.refCount == 0) {
            unlinkUnreferencedLocked(e);
        } else {
            pinnedCount--;
        }
        Entry peer = e.alias;
        if (peer != null) {
            peer.alias = null;
            e.alias = null;
        }
        byId.remove(Integer.valueOf(e.metaId));
        if (byContent.get(e.key) == e) {
            if (peer != null) {
                byContent.put(peer.key, peer);
            } else {
                byContent.remove(e.key);
            }
        }
        liveBytes -= e.canonical.length;
        if (countEviction) {
            evictedCount++;
        }
    }

    private void appendGraceTailLocked(Entry e) {
        e.lruPrev = graceTail;
        e.lruNext = null;
        if (graceTail == null) {
            graceHead = e;
        } else {
            graceTail.lruNext = e;
        }
        graceTail = e;
    }

    private void unlinkGraceLocked(Entry e) {
        Entry prev = e.lruPrev;
        Entry next = e.lruNext;
        if (prev == null) {
            graceHead = next;
        } else {
            prev.lruNext = next;
        }
        if (next == null) {
            graceTail = prev;
        } else {
            next.lruPrev = prev;
        }
        e.lruPrev = null;
        e.lruNext = null;
    }

    private void appendLruTailLocked(Entry e) {
        e.lruPrev = lruTail;
        e.lruNext = null;
        if (lruTail == null) {
            lruHead = e;
        } else {
            lruTail.lruNext = e;
        }
        lruTail = e;
    }

    private void unlinkLruLocked(Entry e) {
        Entry prev = e.lruPrev;
        Entry next = e.lruNext;
        if (prev == null) {
            lruHead = next;
        } else {
            prev.lruNext = next;
        }
        if (next == null) {
            lruTail = prev;
        } else {
            next.lruPrev = prev;
        }
        e.lruPrev = null;
        e.lruNext = null;
    }

    private void touchLruLocked(Entry e) {
        if (e == lruTail) {
            return;
        }
        unlinkLruLocked(e);
        appendLruTailLocked(e);
    }

    /**
     * Allocates a strictly monotonic JVM-range {@code meta_id} in {@code [1 .. 0x7FFFFFFF]}
     * without reusing evicted IDs inside the same {@link #clearEpoch()}, failing closed with
     * {@link #META_ID_INVALID} if the range is exhausted so stale IDs never alias a new item.
     */
    private int allocJvmIdLocked() {
        if (jvmIdsExhausted) {
            return META_ID_INVALID;
        }
        int cand = nextJvmId;
        for (;;) {
            if (!byId.containsKey(Integer.valueOf(cand))) {
                if (cand == JVM_META_ID_MAX) {
                    jvmIdsExhausted = true;
                } else {
                    nextJvmId = cand + 1;
                }
                return cand;
            }
            if (cand == JVM_META_ID_MAX) {
                jvmIdsExhausted = true;
                return META_ID_INVALID;
            }
            cand++;
        }
    }

    /** Returns {@code true} when {@code metaId} lies in the JVM-originated range {@code [1 .. 0x7FFFFFFF]}. */
    public static boolean isJvmMetaId(int metaId) {
        return metaId >= JVM_META_ID_MIN;
    }

    /** Returns {@code true} when {@code metaId} lies in the Blood-originated range {@code [0x80000000 .. 0xFFFFFFFE]}. */
    public static boolean isBloodMetaId(int metaId) {
        return metaId < 0 && metaId != META_ID_INVALID;
    }

    /** Returns a fresh copy of the canonical 12-byte empty {@code "MCP1"} header. */
    public static byte[] emptyPatchBytes() {
        return Arrays.copyOf(EMPTY_PATCH_CANONICAL, PATCH_HEADER_BYTES);
    }

    /** Returns {@code true} when {@code raw[off..off+len)} is the exact 12-byte empty {@code "MCP1"} patch. */
    public static boolean isEmptyCanonicalPatch(byte[] raw, int off, int len) {
        if (raw == null || len != PATCH_HEADER_BYTES || !rangeValid(raw, off, len)) {
            return false;
        }
        return getI32Le(raw, off) == PATCH_MAGIC
                && getU16Le(raw, off + 4) == PATCH_VERSION
                && getU16Le(raw, off + 6) == 0
                && getI32Le(raw, off + 8) == 0;
    }

    /**
     * Validates that {@code raw[off..off+len)} is a strictly canonical, bounded,
     * well-formed {@code "MCP1"} v1 patch without allocating heap memory.
     */
    public static boolean isValidCanonicalPatch(byte[] raw, int off, int len) {
        if (raw == null || !rangeValid(raw, off, len)) {
            return false;
        }
        if (len < PATCH_HEADER_BYTES || len > MAX_PATCH_BYTES) {
            return false;
        }
        if (getI32Le(raw, off) != PATCH_MAGIC) {
            return false;
        }
        if (getU16Le(raw, off + 4) != PATCH_VERSION) {
            return false;
        }
        if (getU16Le(raw, off + 6) != 0) {
            return false;
        }
        long count = Integer.toUnsignedLong(getI32Le(raw, off + 8));
        if (count > MAX_PATCH_ENTRIES) {
            return false;
        }
        int bodyBytes = len - PATCH_HEADER_BYTES;
        int minEntryBytes = PATCH_ENTRY_HEADER_BYTES + 1;
        if (count > bodyBytes / minEntryBytes) {
            return false;
        }

        int pos = off + PATCH_HEADER_BYTES;
        int end = off + len;
        boolean hasPrev = false;
        long prevHash = 0L;
        int prevKeyOff = 0;
        int prevKeyLen = 0;
        int entryCount = (int) count;
        for (int i = 0; i < entryCount; i++) {
            if (end - pos < PATCH_ENTRY_HEADER_BYTES) {
                return false;
            }
            long kh = getI64Le(raw, pos);
            int klen = getU16Le(raw, pos + 8);
            int eflags = raw[pos + 10] & 0xFF;
            int resv = raw[pos + 11] & 0xFF;
            long plenUnsigned = Integer.toUnsignedLong(getI32Le(raw, pos + 12));
            pos += PATCH_ENTRY_HEADER_BYTES;

            if (klen == 0 || klen > MAX_KEY_BYTES) {
                return false;
            }
            if ((eflags & ENTRY_FLAG_RESERVED_MASK) != 0 || resv != 0) {
                return false;
            }
            boolean isRem = (eflags & ENTRY_FLAG_REMOVED) != 0;
            if (isRem && plenUnsigned != 0L) {
                return false;
            }
            if (plenUnsigned > MAX_PAYLOAD_BYTES) {
                return false;
            }
            int plen = (int) plenUnsigned;
            if (end - pos < klen) {
                return false;
            }
            int keyOff = pos;
            if (!isValidUtf8(raw, keyOff, klen)) {
                return false;
            }
            if (xxh64(raw, keyOff, klen, 0L) != kh) {
                return false;
            }
            if (hasPrev && compareKeyPair(prevHash, raw, prevKeyOff, prevKeyLen, kh, raw, keyOff, klen) >= 0) {
                return false;
            }
            pos += klen;
            if (end - pos < plen) {
                return false;
            }
            pos += plen;

            prevHash = kh;
            prevKeyOff = keyOff;
            prevKeyLen = klen;
            hasPrev = true;
        }
        return pos == end;
    }

    /**
     * Canonicalizes and encodes {@code entries} into {@code "MCP1"} v1 bytes.
     * Drops empty keys, clears payloads on removed entries, sorts ascending by
     * unsigned {@code (key_hash, key_utf8)}, and deduplicates duplicate keys by
     * last-write-wins. Returns {@code null} on lone UTF-16 surrogates or bounds
     * overflow.
     */
    public static byte[] encodePatchChecked(List<ComponentEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return emptyPatchBytes();
        }
        int n = entries.size();
        List<IndexedEntry> indexed = new ArrayList<IndexedEntry>(n);
        for (int i = 0; i < n; i++) {
            ComponentEntry e = Objects.requireNonNull(entries.get(i), "entries[" + i + "]");
            String key = e.keyId;
            if (key.isEmpty()) {
                continue;
            }
            if (hasLoneSurrogate(key)) {
                return null;
            }
            byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
            long hash = xxh64(keyBytes, 0, keyBytes.length, 0L);
            indexed.add(new IndexedEntry(i, hash, keyBytes, e.removed, e.removed ? EMPTY_BYTES : e.payload));
        }
        if (indexed.isEmpty()) {
            return emptyPatchBytes();
        }
        Collections.sort(indexed, INDEXED_ENTRY_ORDER);

        int m = indexed.size();
        List<IndexedEntry> dedup = new ArrayList<IndexedEntry>(m);
        for (int k = 0; k < m; k++) {
            IndexedEntry cur = indexed.get(k);
            boolean isLast = true;
            if (k + 1 < m) {
                IndexedEntry nxt = indexed.get(k + 1);
                if (cur.keyHash == nxt.keyHash && Arrays.equals(cur.keyBytes, nxt.keyBytes)) {
                    isLast = false;
                }
            }
            if (isLast) {
                dedup.add(cur);
            }
        }
        int count = dedup.size();
        if (count > MAX_PATCH_ENTRIES) {
            return null;
        }
        int total = PATCH_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            IndexedEntry s = dedup.get(i);
            int klen = s.keyBytes.length;
            if (klen == 0 || klen > MAX_KEY_BYTES) {
                return null;
            }
            int plen = s.removed ? 0 : s.payload.length;
            if (plen > MAX_PAYLOAD_BYTES) {
                return null;
            }
            int need = PATCH_ENTRY_HEADER_BYTES + klen + plen;
            if (MAX_PATCH_BYTES - total < need) {
                return null;
            }
            total += need;
        }

        byte[] out = new byte[total];
        putI32Le(out, 0, PATCH_MAGIC);
        putU16Le(out, 4, PATCH_VERSION);
        putU16Le(out, 6, 0);
        putI32Le(out, 8, count);

        int pos = PATCH_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            IndexedEntry s = dedup.get(i);
            int klen = s.keyBytes.length;
            int plen = s.removed ? 0 : s.payload.length;
            putI64Le(out, pos, s.keyHash);
            putU16Le(out, pos + 8, klen);
            out[pos + 10] = (byte) (s.removed ? ENTRY_FLAG_REMOVED : 0);
            out[pos + 11] = 0;
            putI32Le(out, pos + 12, plen);
            pos += PATCH_ENTRY_HEADER_BYTES;
            System.arraycopy(s.keyBytes, 0, out, pos, klen);
            pos += klen;
            if (plen > 0) {
                System.arraycopy(s.payload, 0, out, pos, plen);
                pos += plen;
            }
        }
        return out;
    }

    /** Decodes a strictly canonical {@code "MCP1"} patch, or returns {@code null} if invalid. */
    public static List<ComponentEntry> decodePatch(byte[] raw, int off, int len) {
        if (!isValidCanonicalPatch(raw, off, len)) {
            return null;
        }
        int count = getI32Le(raw, off + 8);
        if (count == 0) {
            return Collections.emptyList();
        }
        List<ComponentEntry> entries = new ArrayList<ComponentEntry>(count);
        int pos = off + PATCH_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            int klen = getU16Le(raw, pos + 8);
            int eflags = raw[pos + 10] & 0xFF;
            int plen = getI32Le(raw, pos + 12);
            pos += PATCH_ENTRY_HEADER_BYTES;
            String key = new String(raw, pos, klen, StandardCharsets.UTF_8);
            pos += klen;
            boolean isRem = (eflags & ENTRY_FLAG_REMOVED) != 0;
            if (isRem) {
                entries.add(ComponentEntry.removed(key));
            } else {
                byte[] pl = plen == 0 ? EMPTY_BYTES : Arrays.copyOfRange(raw, pos, pos + plen);
                entries.add(new ComponentEntry(key, false, pl));
                pos += plen;
            }
        }
        return entries;
    }

    /**
     * Encodes one {@code (metaId, canonical)} {@code "MCD1"} intern delta frame
     * into {@code out} starting at {@code outOff}. Returns total bytes written,
     * or {@code 0} without modifying {@code out} on failure.
     */
    public static int encodeInternDelta(
            int metaId, byte[] canonical, int canonOff, int canonLen, byte[] out, int outOff) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return 0;
        }
        if (canonical == null || out == null || outOff < 0 || !rangeValid(canonical, canonOff, canonLen)) {
            return 0;
        }
        if (canonLen == 0 || canonLen > DELTA_MAX_PAYLOAD_BYTES) {
            return 0;
        }
        if (isEmptyCanonicalPatch(canonical, canonOff, canonLen)
                || !isValidCanonicalPatch(canonical, canonOff, canonLen)) {
            return 0;
        }
        int total = DELTA_HEADER_BYTES + canonLen;
        if (out.length - outOff < total) {
            return 0;
        }
        long hash = xxh64(canonical, canonOff, canonLen, 0L);
        System.arraycopy(canonical, canonOff, out, outOff + DELTA_HEADER_BYTES, canonLen);
        writeDeltaHeader(out, outOff, 0, metaId, canonLen, hash);
        return total;
    }

    /**
     * Encodes one 24-byte {@code "MCD1"} eviction tombstone frame ({@link #DELTA_FLAG_EVICT}) for
     * {@code metaId} into {@code out} starting at {@code outOff}. Returns
     * {@link #DELTA_HEADER_BYTES}, or {@code 0} without modifying {@code out} on failure.
     */
    public static int encodeEvictDelta(int metaId, byte[] out, int outOff) {
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID || out == null || outOff < 0) {
            return 0;
        }
        if (out.length - outOff < DELTA_HEADER_BYTES) {
            return 0;
        }
        writeDeltaHeader(out, outOff, DELTA_FLAG_EVICT, metaId, 0, 0L);
        return DELTA_HEADER_BYTES;
    }

    /**
     * Validates and decodes one 24-byte {@code "MCD1"} eviction tombstone frame, returning the
     * evicted {@code meta_id} or {@link #META_ID_INVALID} if {@code raw[off..off+len)} is not a
     * valid eviction frame.
     */
    public static int decodeEvictDelta(byte[] raw, int off, int len) {
        if (raw == null || len != DELTA_HEADER_BYTES || !rangeValid(raw, off, len)) {
            return META_ID_INVALID;
        }
        if (getI32Le(raw, off) != DELTA_MAGIC
                || getU16Le(raw, off + 4) != DELTA_VERSION
                || getU16Le(raw, off + 6) != DELTA_FLAG_EVICT) {
            return META_ID_INVALID;
        }
        int metaId = getI32Le(raw, off + 8);
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return META_ID_INVALID;
        }
        if (getI32Le(raw, off + 12) != 0 || getI64Le(raw, off + 16) != 0L) {
            return META_ID_INVALID;
        }
        return metaId;
    }

    /**
     * Validates and decodes one {@code "MCD1"} intern definition delta frame, returning
     * payload slice coordinates into {@code raw} or {@code null} on failure.
     */
    public static DecodedDelta decodeInternDelta(byte[] raw, int off, int len) {
        if (raw == null || !rangeValid(raw, off, len)) {
            return null;
        }
        if (len < DELTA_HEADER_BYTES || len > PACKET_MAX_PAYLOAD_BYTES) {
            return null;
        }
        if (getI32Le(raw, off) != DELTA_MAGIC) {
            return null;
        }
        if (getU16Le(raw, off + 4) != DELTA_VERSION) {
            return null;
        }
        if (getU16Le(raw, off + 6) != 0) {
            return null;
        }
        int metaId = getI32Le(raw, off + 8);
        if (metaId == META_ID_EMPTY || metaId == META_ID_INVALID) {
            return null;
        }
        long plenUnsigned = Integer.toUnsignedLong(getI32Le(raw, off + 12));
        if (plenUnsigned == 0L || plenUnsigned > DELTA_MAX_PAYLOAD_BYTES) {
            return null;
        }
        int plen = (int) plenUnsigned;
        if (len - DELTA_HEADER_BYTES != plen) {
            return null;
        }
        long wantHash = getI64Le(raw, off + 16);
        int payloadOff = off + DELTA_HEADER_BYTES;
        if (xxh64(raw, payloadOff, plen, 0L) != wantHash) {
            return null;
        }
        if (isEmptyCanonicalPatch(raw, payloadOff, plen) || !isValidCanonicalPatch(raw, payloadOff, plen)) {
            return null;
        }
        return new DecodedDelta(metaId, payloadOff, plen);
    }

    /** Encodes a signed 32-bit integer payload as 4 little-endian bytes. */
    public static byte[] encodeI32Payload(int value) {
        byte[] out = new byte[4];
        putI32Le(out, 0, value);
        return out;
    }

    /** Decodes a 4-byte little-endian signed 32-bit integer payload, or returns {@code null}. */
    public static Integer decodeI32Payload(byte[] raw) {
        if (raw == null || raw.length != 4) {
            return null;
        }
        return Integer.valueOf(getI32Le(raw, 0));
    }

    /** Encodes a boolean payload as 1 byte ({@code 0} or {@code 1}). */
    public static byte[] encodeBoolPayload(boolean value) {
        return new byte[] { (byte) (value ? 1 : 0) };
    }

    /** Decodes a boolean payload ({@code []} or non-zero 1-byte = {@code true}, {@code [0]} = {@code false}). */
    public static Boolean decodeBoolPayload(byte[] raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length == 0) {
            return Boolean.TRUE;
        }
        if (raw.length == 1) {
            return Boolean.valueOf(raw[0] != 0);
        }
        return null;
    }

    /** Encodes UTF-8 lore lines into a canonical {@code minecraft:lore} payload, or {@code null} on overflow. */
    public static byte[] encodeLorePayload(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return new byte[4];
        }
        int count = lines.size();
        if (count > MAX_LORE_LINES) {
            return null;
        }
        byte[][] encoded = new byte[count][];
        int total = 4;
        for (int i = 0; i < count; i++) {
            String line = Objects.requireNonNull(lines.get(i), "lines[" + i + "]");
            if (hasLoneSurrogate(line)) {
                return null;
            }
            byte[] b = line.getBytes(StandardCharsets.UTF_8);
            if (b.length > MAX_PAYLOAD_BYTES || MAX_PAYLOAD_BYTES - total < 4 + b.length) {
                return null;
            }
            encoded[i] = b;
            total += 4 + b.length;
        }
        byte[] out = new byte[total];
        putI32Le(out, 0, count);
        int pos = 4;
        for (int i = 0; i < count; i++) {
            byte[] b = encoded[i];
            putI32Le(out, pos, b.length);
            pos += 4;
            if (b.length > 0) {
                System.arraycopy(b, 0, out, pos, b.length);
                pos += b.length;
            }
        }
        return out;
    }

    /** Decodes a canonical {@code minecraft:lore} payload, or returns {@code null} if invalid. */
    public static List<String> decodeLorePayload(byte[] raw) {
        if (raw == null || raw.length < 4 || raw.length > MAX_PAYLOAD_BYTES) {
            return null;
        }
        long countUnsigned = Integer.toUnsignedLong(getI32Le(raw, 0));
        if (countUnsigned > MAX_LORE_LINES || countUnsigned > (raw.length - 4) / 4) {
            return null;
        }
        int count = (int) countUnsigned;
        List<String> lines = new ArrayList<String>(count);
        int pos = 4;
        for (int i = 0; i < count; i++) {
            if (raw.length - pos < 4) {
                return null;
            }
            long slenUnsigned = Integer.toUnsignedLong(getI32Le(raw, pos));
            pos += 4;
            if (slenUnsigned > raw.length - pos) {
                return null;
            }
            int slen = (int) slenUnsigned;
            if (!isValidUtf8(raw, pos, slen)) {
                return null;
            }
            lines.add(new String(raw, pos, slen, StandardCharsets.UTF_8));
            pos += slen;
        }
        return pos == raw.length ? lines : null;
    }

    /** Encodes enchantment entries into a canonically sorted {@code minecraft:enchantments} payload. */
    public static byte[] encodeEnchantmentsPayload(List<EnchantmentEntry> items) {
        if (items == null || items.isEmpty()) {
            return new byte[4];
        }
        int n = items.size();
        if (n > MAX_ENCHANTMENTS) {
            return null;
        }
        List<IndexedEnchant> indexed = new ArrayList<IndexedEnchant>(n);
        int total = 4;
        for (int i = 0; i < n; i++) {
            EnchantmentEntry e = Objects.requireNonNull(items.get(i), "items[" + i + "]");
            byte[] nb = null;
            int need;
            if (e.isNamed()) {
                if (e.namedId.isEmpty() || hasLoneSurrogate(e.namedId)) {
                    return null;
                }
                nb = e.namedId.getBytes(StandardCharsets.UTF_8);
                if (nb.length == 0 || nb.length > MAX_KEY_BYTES) {
                    return null;
                }
                need = 7 + nb.length;
            } else {
                need = 9;
            }
            if (MAX_PAYLOAD_BYTES - total < need) {
                return null;
            }
            total += need;
            indexed.add(new IndexedEnchant(e, nb));
        }
        Collections.sort(indexed, INDEXED_ENCHANT_ORDER);

        byte[] out = new byte[total];
        putI32Le(out, 0, n);
        int pos = 4;
        for (int i = 0; i < n; i++) {
            IndexedEnchant ie = indexed.get(i);
            if (!ie.entry.isNamed()) {
                out[pos] = ENCH_KIND_NUMERIC;
                putI32Le(out, pos + 1, ie.entry.level());
                putI32Le(out, pos + 5, ie.entry.numericId());
                pos += 9;
            } else {
                out[pos] = ENCH_KIND_NAMED;
                putI32Le(out, pos + 1, ie.entry.level());
                putU16Le(out, pos + 5, ie.nameBytes.length);
                System.arraycopy(ie.nameBytes, 0, out, pos + 7, ie.nameBytes.length);
                pos += 7 + ie.nameBytes.length;
            }
        }
        return out;
    }

    /** Decodes a canonical {@code minecraft:enchantments} payload, or returns {@code null} if invalid. */
    public static List<EnchantmentEntry> decodeEnchantmentsPayload(byte[] raw) {
        if (raw == null || raw.length < 4 || raw.length > MAX_PAYLOAD_BYTES) {
            return null;
        }
        long countUnsigned = Integer.toUnsignedLong(getI32Le(raw, 0));
        if (countUnsigned > MAX_ENCHANTMENTS || countUnsigned > (raw.length - 4) / 8) {
            return null;
        }
        int count = (int) countUnsigned;
        List<EnchantmentEntry> out = new ArrayList<EnchantmentEntry>(count);
        int pos = 4;
        for (int i = 0; i < count; i++) {
            if (raw.length - pos < 5) {
                return null;
            }
            int kind = raw[pos] & 0xFF;
            int level = getI32Le(raw, pos + 1);
            pos += 5;
            if (kind == ENCH_KIND_NUMERIC) {
                if (raw.length - pos < 4) {
                    return null;
                }
                int nid = getI32Le(raw, pos);
                pos += 4;
                out.add(EnchantmentEntry.numeric(nid, level));
            } else if (kind == ENCH_KIND_NAMED) {
                if (raw.length - pos < 2) {
                    return null;
                }
                int slen = getU16Le(raw, pos);
                pos += 2;
                if (slen == 0 || slen > MAX_KEY_BYTES || raw.length - pos < slen) {
                    return null;
                }
                if (!isValidUtf8(raw, pos, slen)) {
                    return null;
                }
                out.add(EnchantmentEntry.named(new String(raw, pos, slen, StandardCharsets.UTF_8), level));
                pos += slen;
            } else {
                return null;
            }
        }
        return pos == raw.length ? out : null;
    }

    /** Computes standard 64-bit {@code XXH64} (seed {@code 0}) of a UTF-8 string. */
    public static long xxh64(String text) {
        byte[] bytes = Objects.requireNonNull(text, "text").getBytes(StandardCharsets.UTF_8);
        return xxh64(bytes, 0, bytes.length, 0L);
    }

    /** Computes standard 64-bit {@code XXH64} over {@code data[off..off+len)} without allocating. */
    public static long xxh64(byte[] data, int off, int len, long seed) {
        Objects.requireNonNull(data, "data");
        if (!rangeValid(data, off, len)) {
            throw new IndexOutOfBoundsException("off=" + off + ", len=" + len + ", arrayLen=" + data.length);
        }
        int i = off;
        int end = off + len;
        long h;
        if (len >= 32) {
            long v1 = seed + XXH_P1 + XXH_P2;
            long v2 = seed + XXH_P2;
            long v3 = seed;
            long v4 = seed - XXH_P1;
            int lim = end - 32;
            do {
                v1 = xxhRound(v1, getI64Le(data, i));
                v2 = xxhRound(v2, getI64Le(data, i + 8));
                v3 = xxhRound(v3, getI64Le(data, i + 16));
                v4 = xxhRound(v4, getI64Le(data, i + 24));
                i += 32;
            } while (i <= lim);
            h = Long.rotateLeft(v1, 1)
                    + Long.rotateLeft(v2, 7)
                    + Long.rotateLeft(v3, 12)
                    + Long.rotateLeft(v4, 18);
            h = xxhMergeRound(xxhMergeRound(xxhMergeRound(xxhMergeRound(h, v1), v2), v3), v4);
        } else {
            h = seed + XXH_P5;
        }
        h += len;
        while (end - i >= 8) {
            h = Long.rotateLeft(h ^ xxhRound(0L, getI64Le(data, i)), 27) * XXH_P1 + XXH_P4;
            i += 8;
        }
        while (end - i >= 4) {
            h = Long.rotateLeft(h ^ (Integer.toUnsignedLong(getI32Le(data, i)) * XXH_P1), 23) * XXH_P2 + XXH_P3;
            i += 4;
        }
        while (i < end) {
            h = Long.rotateLeft(h ^ ((data[i++] & 0xFFL) * XXH_P5), 11) * XXH_P1;
        }
        h = (h ^ (h >>> 33)) * XXH_P2;
        h = (h ^ (h >>> 29)) * XXH_P3;
        return h ^ (h >>> 32);
    }

    /** Validates strict RFC 3629 UTF-8 over {@code data[off..off+len)} without allocating. */
    public static boolean isValidUtf8(byte[] data, int off, int len) {
        if (data == null || !rangeValid(data, off, len)) {
            return false;
        }
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = data[i++] & 0xFF;
            if (b0 < 0x80) {
                continue;
            }
            if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i >= end || (data[i++] & 0xC0) != 0x80) {
                    return false;
                }
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                if (i + 1 >= end) {
                    return false;
                }
                int b1 = data[i++] & 0xFF;
                int b2 = data[i++] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                if (b0 == 0xE0 && b1 < 0xA0) {
                    return false;
                }
                if (b0 == 0xED && b1 >= 0xA0) {
                    return false;
                }
            } else if (b0 >= 0xF0 && b0 <= 0xF4) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = data[i++] & 0xFF;
                int b2 = data[i++] & 0xFF;
                int b3 = data[i++] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                if (b0 == 0xF0 && b1 < 0x90) {
                    return false;
                }
                if (b0 == 0xF4 && b1 >= 0x90) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    static boolean hasLoneSurrogate(String s) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= n || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    static boolean rangeValid(byte[] data, int off, int len) {
        return off >= 0 && len >= 0 && off <= data.length && len <= data.length - off;
    }

    private static void writeDeltaHeader(byte[] out, int outOff, int flags, int metaId, int plen, long hash) {
        putI32Le(out, outOff, DELTA_MAGIC);
        putU16Le(out, outOff + 4, DELTA_VERSION);
        putU16Le(out, outOff + 6, flags);
        putI32Le(out, outOff + 8, metaId);
        putI32Le(out, outOff + 12, plen);
        putI64Le(out, outOff + 16, hash);
    }

    private static int compareKeyPair(
            long ha, byte[] a, int aOff, int aLen, long hb, byte[] b, int bOff, int bLen) {
        int c = Long.compareUnsigned(ha, hb);
        if (c != 0) {
            return c;
        }
        return compareUnsignedBytes(a, aOff, aLen, b, bOff, bLen);
    }

    private static int compareUnsignedBytes(byte[] a, int aOff, int aLen, byte[] b, int bOff, int bLen) {
        int n = aLen < bLen ? aLen : bLen;
        for (int i = 0; i < n; i++) {
            int ba = a[aOff + i] & 0xFF;
            int bb = b[bOff + i] & 0xFF;
            if (ba != bb) {
                return ba - bb;
            }
        }
        return Integer.compare(aLen, bLen);
    }

    private static long xxhRound(long acc, long in) {
        return Long.rotateLeft(acc + in * XXH_P2, 31) * XXH_P1;
    }

    private static long xxhMergeRound(long acc, long val) {
        return (acc ^ xxhRound(0L, val)) * XXH_P1 + XXH_P4;
    }

    static int getU16Le(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    static int getI32Le(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    static long getI64Le(byte[] d, int i) {
        return Integer.toUnsignedLong(getI32Le(d, i))
                | (Integer.toUnsignedLong(getI32Le(d, i + 4)) << 32);
    }

    static void putU16Le(byte[] d, int i, int v) {
        d[i] = (byte) v;
        d[i + 1] = (byte) (v >>> 8);
    }

    static void putI32Le(byte[] d, int i, int v) {
        d[i] = (byte) v;
        d[i + 1] = (byte) (v >>> 8);
        d[i + 2] = (byte) (v >>> 16);
        d[i + 3] = (byte) (v >>> 24);
    }

    static void putI64Le(byte[] d, int i, long v) {
        putI32Le(d, i, (int) v);
        putI32Le(d, i + 4, (int) (v >>> 32));
    }
}