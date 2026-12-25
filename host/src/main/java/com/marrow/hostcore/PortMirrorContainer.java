package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Version-neutral flat hopper and redstone comparator backing container synced with
 * {@code world_mirror.PortMirrorArena} ({@code packages/engine/world_mirror/ports.blood}).
 *
 * <p>Keyed by {@code (dim, x, y, z, side)} where {@code side} is one of the 6 canonical cube faces
 * ({@code 0..=5}) or {@link #FACE_NONE} ({@code 255}) for un-sided ports. Ready to back
 * {@code MarrowProxyBlock.getContainer} ({@code WorldlyContainerHolder} on 1.21.1/26.1.2 and
 * {@code ISidedInventory} on 1.7.10).
 *
 * <p>Binary slot encoding matches {@code world_mirror.encode_port_slot_le} and
 * {@code decode_port_slot_le} (40 little-endian bytes per {@link Slot}). Comparator level
 * computation matches {@code port_recompute_summary} ({@code 0..=15}).
 */
public final class PortMirrorContainer {
    /** Slot kind: item stack (vanilla Container / ISidedInventory). */
    public static final int PORT_KIND_ITEM = 0;

    /** Slot kind: fluid tank. */
    public static final int PORT_KIND_FLUID = 1;

    /** Slot kind: energy buffer. */
    public static final int PORT_KIND_ENERGY = 2;

    /** Kind bitmask bit for {@link #PORT_KIND_ITEM}. */
    public static final int PORT_MASK_ITEM = 1 << 0;

    /** Kind bitmask bit for {@link #PORT_KIND_FLUID}. */
    public static final int PORT_MASK_FLUID = 1 << 1;

    /** Kind bitmask bit for {@link #PORT_KIND_ENERGY}. */
    public static final int PORT_MASK_ENERGY = 1 << 2;

    /** Transfer access: neither insertion nor extraction permitted. */
    public static final int PORT_DIR_NONE = 0;

    /** Transfer access: external hoppers or pipes may insert into this slot. */
    public static final int PORT_DIR_INSERT = 1 << 0;

    /** Transfer access: external hoppers or pipes may extract from this slot. */
    public static final int PORT_DIR_EXTRACT = 1 << 1;

    /** Transfer access: both insertion and extraction permitted. */
    public static final int PORT_DIR_BOTH = PORT_DIR_INSERT | PORT_DIR_EXTRACT;

    /** Slot flag: slot only accepts its currently configured filter resourceHash and metaId. */
    public static final int PORT_SLOT_FILTERED = 1 << 0;

    /** Slot flag: slot is locked against external insertion and extraction. */
    public static final int PORT_SLOT_LOCKED = 1 << 1;

    /**
     * Slot flag: when empty, insertion is gated by a host-side item or component filter.
     * The runtime consults its bounded port-filter cache and probes the host on miss.
     */
    public static final int PORT_SLOT_HOST_FILTERED = 1 << 2;

    /**
     * Slot flag: after an optimistic insert into this slot, clear {@link #PORT_DIR_INSERT} on the
     * mirrored copy until the host republishes it (for example, {@code CrafterBlockEntity}).
     */
    public static final int PORT_SLOT_RECHECK_INSERT = 1 << 3;

    /** Bit shift of the 16-bit host filter-class key packed in the upper half of {@code Slot.flags}. */
    public static final int PORT_SLOT_FILTER_KEY_SHIFT = 16;

    /** Bitmask covering the 16-bit host filter-class key in {@code Slot.flags}. */
    public static final int PORT_SLOT_FILTER_KEY_MASK = 0xFFFF_0000;

    /** Sentinel host filter-class key meaning no filter class is assigned. */
    public static final int PORT_FILTER_KEY_NONE = 0;

    /** Sentinel host filter-class key for containers that must fail closed without sharing cache entries. */
    public static final int PORT_FILTER_KEY_UNCACHEABLE = 0xFFFF;

    /** Wildcard slot index in {@link #PORT_FILTER_OP_INVALIDATE} matching every slot on a face. */
    public static final int PORT_FILTER_SLOT_ALL = 0xFFFF;

    /** Little-endian magic tag ({@code "MPF1"}) for 32-byte host port-filter sideband records. */
    public static final int PORT_FILTER_RECORD_MAGIC = 0x3146_504D;

    /** Fixed byte length of one {@code MPF1} host port-filter record (32 bytes; disjoint from {@code 24 + 40 * k}). */
    public static final int PORT_FILTER_RECORD_BYTES = 32;

    /** {@code MPF1} operation storing a probed empty-slot verdict. */
    public static final int PORT_FILTER_OP_SET = 1;

    /** {@code MPF1} operation clearing the entire runtime port-filter cache and advancing its epoch. */
    public static final int PORT_FILTER_OP_CLEAR_ALL = 2;

    /** {@code MPF1} operation removing one cached entry (or all slots on a face for {@link #PORT_FILTER_SLOT_ALL}). */
    public static final int PORT_FILTER_OP_INVALIDATE = 3;

    /** {@code MPF1} verdict flag: the host allows inserting this item into the empty slot. */
    public static final int PORT_FILTER_ALLOW_INSERT = 1 << 0;

    /** {@code MPF1} verdict flag: subsequent same-tick inserts may merge into the newly filled slot. */
    public static final int PORT_FILTER_ALLOW_MERGE = 1 << 1;

    /** {@code MPF1} verdict flag: the host allows extracting this item through the same face once inserted. */
    public static final int PORT_FILTER_ALLOW_EXTRACT = 1 << 2;

    /** Mask of all defined {@code MPF1} verdict flag bits. */
    public static final int PORT_FILTER_VERDICT_MASK =
            PORT_FILTER_ALLOW_INSERT | PORT_FILTER_ALLOW_MERGE | PORT_FILTER_ALLOW_EXTRACT;

    /** Extracts the 16-bit host filter-class key packed in the upper half of {@code flags}. */
    public static int slotFilterKey(int flags) {
        return (flags & PORT_SLOT_FILTER_KEY_MASK) >>> PORT_SLOT_FILTER_KEY_SHIFT;
    }

    /** Returns {@code flags} with {@link #PORT_SLOT_HOST_FILTERED} set and {@code filterKey} in bits 16..31. */
    public static int withHostFilter(int flags, int filterKey) {
        return (flags & ~PORT_SLOT_FILTER_KEY_MASK)
                | PORT_SLOT_HOST_FILTERED
                | ((filterKey & 0xFFFF) << PORT_SLOT_FILTER_KEY_SHIFT);
    }

    /** Returns {@code true} when {@code filterKey} identifies a cacheable host container filter class. */
    public static boolean isCacheableFilterKey(int filterKey) {
        int k = filterKey & 0xFFFF;
        return k != PORT_FILTER_KEY_NONE && k != PORT_FILTER_KEY_UNCACHEABLE;
    }

    /**
     * Decoded 32-byte {@code MPF1} host port-filter sideband record matching
     * {@code world_mirror.PortFilterRecord}.
     */
    public record FilterRecord(
            int op,
            int face,
            int filterKey,
            int slot,
            int verdictFlags,
            int maxStack,
            long itemHash,
            int metaId,
            int epoch
    ) {
        /** Encodes this record as a new 32-byte little-endian {@code MPF1} payload, or {@code null} if invalid. */
        public byte[] encodeLe() {
            byte[] out = new byte[PORT_FILTER_RECORD_BYTES];
            return encodeFilterRecord(this, out, 0) ? out : null;
        }
    }

    /**
     * Encodes one 32-byte little-endian {@code MPF1} {@link FilterRecord} into {@code dst[offset..offset+32)}.
     * Returns {@code false} without writing when {@code dst} is too short or {@code rec} is invalid.
     */
    public static boolean encodeFilterRecord(FilterRecord rec, byte[] dst, int offset) {
        if (rec == null || dst == null || offset < 0 || dst.length - offset < PORT_FILTER_RECORD_BYTES) {
            return false;
        }
        int op = rec.op();
        int face = rec.face() & 0xFF;
        int filterKey = rec.filterKey() & 0xFFFF;
        int slot = rec.slot() & 0xFFFF;
        if (op == PORT_FILTER_OP_SET) {
            if (!isValidSide(rec.face()) || !isCacheableFilterKey(filterKey)
                    || slot >= MAX_SLOTS_PER_PORT || rec.itemHash() == 0L) {
                return false;
            }
        } else if (op == PORT_FILTER_OP_INVALIDATE) {
            if (!isValidSide(rec.face()) || !isCacheableFilterKey(filterKey)
                    || (slot != PORT_FILTER_SLOT_ALL && slot >= MAX_SLOTS_PER_PORT)
                    || rec.itemHash() == 0L) {
                return false;
            }
        } else if (op != PORT_FILTER_OP_CLEAR_ALL) {
            return false;
        }
        int cleanFlags = op == PORT_FILTER_OP_SET ? (rec.verdictFlags() & PORT_FILTER_VERDICT_MASK) : 0;
        int clampedMax = Math.max(0, Math.min(0xFFFF, rec.maxStack()));
        int cleanMax = (cleanFlags & PORT_FILTER_ALLOW_INSERT) != 0 ? clampedMax : 0;
        int finalFlags = cleanMax == 0 ? 0 : cleanFlags;
        boolean clear = op == PORT_FILTER_OP_CLEAR_ALL;
        putU32Le(dst, offset, PORT_FILTER_RECORD_MAGIC);
        dst[offset + 4] = (byte) op;
        dst[offset + 5] = (byte) (clear ? FACE_NONE : face);
        putU16Le(dst, offset + 6, clear ? 0 : filterKey);
        putU16Le(dst, offset + 8, clear ? PORT_FILTER_SLOT_ALL : slot);
        dst[offset + 10] = (byte) finalFlags;
        dst[offset + 11] = 0;
        putU16Le(dst, offset + 12, cleanMax);
        putU16Le(dst, offset + 14, 0);
        putI64Le(dst, offset + 16, clear ? 0L : rec.itemHash());
        putU32Le(dst, offset + 24, clear ? 0 : rec.metaId());
        putU32Le(dst, offset + 28, rec.epoch());
        return true;
    }

    /**
     * Decodes one exact 32-byte little-endian {@code MPF1} {@link FilterRecord} from {@code src[offset..offset+length)},
     * returning {@code null} when length, magic, opcode, reserved bytes, or key fields are invalid.
     */
    public static FilterRecord decodeFilterRecord(byte[] src, int offset, int length) {
        if (src == null || offset < 0 || length != PORT_FILTER_RECORD_BYTES || src.length - offset < length) {
            return null;
        }
        if (le32(src, offset) != PORT_FILTER_RECORD_MAGIC) {
            return null;
        }
        if (src[offset + 11] != 0 || le16u(src, offset + 14) != 0) {
            return null;
        }
        int op = src[offset + 4] & 0xFF;
        int face = src[offset + 5] & 0xFF;
        int filterKey = le16u(src, offset + 6);
        int slot = le16u(src, offset + 8);
        int rawFlags = src[offset + 10] & 0xFF;
        int rawMax = le16u(src, offset + 12);
        long itemHash = le64(src, offset + 16);
        int metaId = le32(src, offset + 24);
        int epoch = le32(src, offset + 28);
        if (op == PORT_FILTER_OP_CLEAR_ALL) {
            return new FilterRecord(op, FACE_NONE, 0, PORT_FILTER_SLOT_ALL, 0, 0, 0L, 0, epoch);
        }
        if (!isValidSide(face) || !isCacheableFilterKey(filterKey) || itemHash == 0L) {
            return null;
        }
        if (op == PORT_FILTER_OP_SET) {
            if (slot >= MAX_SLOTS_PER_PORT) {
                return null;
            }
            int cleanFlags = rawFlags & PORT_FILTER_VERDICT_MASK;
            int cleanMax = (cleanFlags & PORT_FILTER_ALLOW_INSERT) != 0 ? rawMax : 0;
            int finalFlags = cleanMax == 0 ? 0 : cleanFlags;
            return new FilterRecord(op, face, filterKey, slot, finalFlags, cleanMax, itemHash, metaId, epoch);
        }
        if (op == PORT_FILTER_OP_INVALIDATE) {
            if (slot != PORT_FILTER_SLOT_ALL && slot >= MAX_SLOTS_PER_PORT) {
                return null;
            }
            return new FilterRecord(op, face, filterKey, slot, 0, 0, itemHash, metaId, epoch);
        }
        return null;
    }

    /** Port flag: port changed since the last synchronization. */
    public static final int PORT_FLAG_DIRTY = 1 << 0;

    /** Canonical downward face index (-Y). */
    public static final int FACE_DOWN = 0;

    /** Canonical upward face index (+Y). */
    public static final int FACE_UP = 1;

    /** Canonical northward face index (-Z). */
    public static final int FACE_NORTH = 2;

    /** Canonical southward face index (+Z). */
    public static final int FACE_SOUTH = 3;

    /** Canonical westward face index (-X). */
    public static final int FACE_WEST = 4;

    /** Canonical eastward face index (+X). */
    public static final int FACE_EAST = 5;

    /** Number of canonical cube faces (6). */
    public static final int FACE_COUNT = 6;

    /** Sentinel face representing an un-sided port (255). */
    public static final int FACE_NONE = 255;

    /** Bitmask covering the 6 directional cube faces ({@code 0..=5}) in {@link SyncTracker}. */
    public static final int FACE_MASK_SIDED = (1 << FACE_COUNT) - 1;

    /** Bitmask bit representing {@link #FACE_NONE} in {@link SyncTracker}. */
    public static final int FACE_MASK_NONE = 1 << FACE_COUNT;

    /** Bitmask covering all 6 directional faces plus {@link #FACE_NONE} in {@link SyncTracker}. */
    public static final int FACE_MASK_ALL = FACE_MASK_SIDED | FACE_MASK_NONE;

    /** Returns the {@link SyncTracker} bit for {@code face}, or {@code 0} when invalid. */
    public static int faceBit(int face) {
        if (face == FACE_NONE) {
            return FACE_MASK_NONE;
        }
        if (face >= 0 && face < FACE_COUNT) {
            return 1 << face;
        }
        return 0;
    }

    /** Converts a {@link SyncTracker} bit index ({@code 0..=6}) back into a canonical face or {@link #FACE_NONE}. */
    public static int faceFromBitIndex(int bit) {
        return bit == FACE_COUNT ? FACE_NONE : bit;
    }

    /** Maximum vanilla redstone comparator signal strength (15). */
    public static final int REDSTONE_MAX = 15;

    /** Maximum number of distinct {@code (dim, x, y, z, side)} ports per {@link Store} (65,536). */
    public static final int MAX_PORTS = 65536;

    /** Maximum number of exposed slots on a single port (1,024). */
    public static final int MAX_SLOTS_PER_PORT = 1024;

    /** Serialized little-endian byte size of one {@link Slot} (40 bytes). */
    public static final int PORT_SLOT_LE_BYTES = 40;

    private static final int[] EMPTY_INTS = new int[0];
    private static final Slot[] EMPTY_SLOTS = new Slot[0];

    /**
     * Immutable key identifying one exposed port: {@code (dim, x, y, z, side)}.
     */
    public static final class PortKey {
        public final int dim;
        public final int x;
        public final int y;
        public final int z;
        public final int side;

        /** Constructs a validated {@code PortKey}. */
        public PortKey(int dim, int x, int y, int z, int side) {
            if (!isValidSide(side)) {
                throw new IllegalArgumentException("invalid port side: " + side);
            }
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.side = side;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof PortKey)) {
                return false;
            }
            PortKey o = (PortKey) obj;
            return dim == o.dim && x == o.x && y == o.y && z == o.z && side == o.side;
        }

        @Override
        public int hashCode() {
            long h = splitmix(Integer.toUnsignedLong(dim) ^ 0x9E3779B97F4A7C15L);
            h = splitmix(Integer.toUnsignedLong(x) ^ h);
            h = splitmix(Integer.toUnsignedLong(y) ^ h);
            h = splitmix(Integer.toUnsignedLong(z) ^ h);
            h = splitmix((side & 0xFFL) ^ h);
            return (int) (h ^ (h >>> 32));
        }

        private static long splitmix(long z) {
            z += 0x9E3779B97F4A7C15L;
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }

        @Override
        public String toString() {
            return "PortKey(" + dim + ", " + x + ", " + y + ", " + z + ", side=" + side + ")";
        }
    }

    /**
     * Immutable descriptor for one exposed item, fluid, or energy slot, matching
     * {@code world_mirror.PortSlotDesc}.
     */
    public static final class Slot {
        /** Shared zero-initialized empty slot descriptor. */
        public static final Slot EMPTY = new Slot(0, PORT_KIND_ITEM, PORT_DIR_NONE, 0, 0L, 0L, 0L, 0, 0);

        /** Vanilla container slot index (u16, 0..=65535). */
        public final int slotIndex;
        /** Resource kind (u8: {@link #PORT_KIND_ITEM}, {@link #PORT_KIND_FLUID}, {@link #PORT_KIND_ENERGY}). */
        public final int kind;
        /** Transfer access bitmask (u8: {@link #PORT_DIR_NONE}..{@link #PORT_DIR_BOTH}). */
        public final int access;
        /** Slot flag bitmask (u32: {@link #PORT_SLOT_FILTERED}, {@link #PORT_SLOT_LOCKED}). */
        public final int flags;
        /** Canonical resource hash (u64 bits; 0 when empty and unfiltered). */
        public final long resourceHash;
        /** Current stored quantity (clamped to >= 0). */
        public final long amount;
        /** Maximum capacity of this slot (clamped to >= 0). */
        public final long capacity;
        /** Interned component metadata ID (u32 bits; 0 when plain). */
        public final int metaId;
        /** Monotonic non-zero slot revision counter (u32 bits). */
        public final int generation;

        /** Constructs a slot descriptor, clamping {@code amount} and {@code capacity} to {@code >= 0}. */
        public Slot(int slotIndex, int kind, int access, int flags,
                long resourceHash, long amount, long capacity, int metaId, int generation) {
            this.slotIndex = slotIndex & 0xFFFF;
            this.kind = kind & 0xFF;
            this.access = access & 0xFF;
            this.flags = flags;
            this.resourceHash = resourceHash;
            this.amount = amount < 0L ? 0L : amount;
            this.capacity = capacity < 0L ? 0L : capacity;
            this.metaId = metaId;
            this.generation = generation;
        }

        /** Returns the shared zero-initialized empty slot descriptor. */
        public static Slot empty() {
            return EMPTY;
        }

        /**
         * Constructs an item-kind slot matching {@code world_mirror.port_slot_item}.
         * Clears {@code itemHash} and {@code metaId} to 0 when {@code amount <= 0}.
         */
        public static Slot item(int slotIndex, int access, long itemHash,
                long amount, long capacity, int metaId) {
            return itemWithFlags(slotIndex, access, 0, itemHash, amount, capacity, metaId);
        }

        /**
         * Constructs an item-kind slot with explicit {@code flags} (such as
         * {@link #PORT_SLOT_HOST_FILTERED} and its packed filter-class key).
         * Clears {@code itemHash} and {@code metaId} to 0 when {@code amount <= 0}.
         */
        public static Slot itemWithFlags(int slotIndex, int access, int flags, long itemHash,
                long amount, long capacity, int metaId) {
            long cleanAmt = amount < 0L ? 0L : amount;
            long cleanCap = capacity < 0L ? 0L : capacity;
            return new Slot(
                    slotIndex,
                    PORT_KIND_ITEM,
                    access,
                    flags,
                    cleanAmt == 0L ? 0L : itemHash,
                    cleanAmt,
                    cleanCap,
                    cleanAmt == 0L ? 0 : metaId,
                    0);
        }

        /** Returns a copy of this slot with {@code generation} replaced. */
        public Slot withGeneration(int newGeneration) {
            return new Slot(slotIndex, kind, access, flags, resourceHash,
                    amount, capacity, metaId, newGeneration);
        }

        /** Returns a copy of this slot with updated resource identity, amount, and generation. */
        public Slot withContents(long newResourceHash, long newAmount, int newMetaId, int newGeneration) {
            return new Slot(slotIndex, kind, access, flags, newResourceHash,
                    newAmount, capacity, newMetaId, newGeneration);
        }

        /** Returns true when {@code amount <= 0} or {@code resourceHash == 0}. */
        public boolean isEmpty() {
            return amount <= 0L || resourceHash == 0L;
        }

        /** Returns true when {@link #PORT_SLOT_FILTERED} is set. */
        public boolean isFiltered() {
            return (flags & PORT_SLOT_FILTERED) != 0;
        }

        /** Returns true when {@link #PORT_SLOT_LOCKED} is set. */
        public boolean isLocked() {
            return (flags & PORT_SLOT_LOCKED) != 0;
        }

        /** Returns true when {@link #PORT_SLOT_HOST_FILTERED} is set. */
        public boolean isHostFiltered() {
            return (flags & PORT_SLOT_HOST_FILTERED) != 0;
        }

        /** Returns the 16-bit host filter-class key packed in {@link #flags}. */
        public int filterKey() {
            return slotFilterKey(flags);
        }

        /**
         * Encodes this slot into 40 little-endian bytes at {@code dst[offset .. offset + 40)}.
         *
         * @return {@code true} on success, or {@code false} if {@code dst} cannot cover 40 bytes
         */
        public boolean encodeLe(byte[] dst, int offset) {
            if (dst == null || offset < 0 || dst.length < PORT_SLOT_LE_BYTES
                    || offset > dst.length - PORT_SLOT_LE_BYTES) {
                return false;
            }
            putU16Le(dst, offset, slotIndex);
            dst[offset + 2] = (byte) kind;
            dst[offset + 3] = (byte) access;
            putU32Le(dst, offset + 4, flags);
            putI64Le(dst, offset + 8, resourceHash);
            putI64Le(dst, offset + 16, amount);
            putI64Le(dst, offset + 24, capacity);
            putU32Le(dst, offset + 32, metaId);
            putU32Le(dst, offset + 36, generation);
            return true;
        }

        /**
         * Decodes one 40-byte little-endian {@code PortSlotDesc} from {@code src[offset .. offset + 40)}.
         *
         * @throws IllegalArgumentException if {@code src} cannot cover 40 bytes at {@code offset}
         */
        public static Slot decodeLe(byte[] src, int offset) {
            if (src == null || offset < 0 || src.length < PORT_SLOT_LE_BYTES
                    || offset > src.length - PORT_SLOT_LE_BYTES) {
                throw new IllegalArgumentException("PortSlotDesc buffer out of bounds");
            }
            return new Slot(
                    le16u(src, offset),
                    src[offset + 2] & 0xFF,
                    src[offset + 3] & 0xFF,
                    le32(src, offset + 4),
                    le64(src, offset + 8),
                    le64(src, offset + 16),
                    le64(src, offset + 24),
                    le32(src, offset + 32),
                    le32(src, offset + 36));
        }

        /**
         * Decodes one 40-byte little-endian {@code PortSlotDesc}, returning {@link #EMPTY}
         * when {@code src} cannot cover 40 bytes (matching {@code world_mirror.decode_port_slot_le}).
         */
        public static Slot decodeLeOrEmpty(byte[] src, int offset) {
            if (src == null || offset < 0 || src.length < PORT_SLOT_LE_BYTES
                    || offset > src.length - PORT_SLOT_LE_BYTES) {
                return EMPTY;
            }
            return decodeLe(src, offset);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Slot)) {
                return false;
            }
            Slot o = (Slot) obj;
            return slotIndex == o.slotIndex && kind == o.kind && access == o.access
                    && flags == o.flags && resourceHash == o.resourceHash
                    && amount == o.amount && capacity == o.capacity
                    && metaId == o.metaId && generation == o.generation;
        }

        @Override
        public int hashCode() {
            int h = slotIndex;
            h = 31 * h + kind;
            h = 31 * h + access;
            h = 31 * h + flags;
            h = 31 * h + Long.hashCode(resourceHash);
            h = 31 * h + Long.hashCode(amount);
            h = 31 * h + Long.hashCode(capacity);
            h = 31 * h + metaId;
            h = 31 * h + generation;
            return h;
        }

        @Override
        public String toString() {
            return "Slot(idx=" + slotIndex + ", kind=" + kind + ", access=" + access
                    + ", flags=" + flags + ", hash=0x" + Long.toHexString(resourceHash)
                    + ", amount=" + amount + "/" + capacity + ", meta=" + metaId
                    + ", gen=" + Integer.toUnsignedString(generation) + ")";
        }
    }

    /** Callback notified when host-side hopper or proxy code mutates a mirrored port. */
    public interface ChangeListener {
        /** Called after a single slot is changed via host-side mutation. */
        void onSlotChanged(PortMirrorContainer container, int localIdx, Slot slot);

        /** Called after a port's full slot array is replaced with {@code notifyListener == true}. */
        void onPortReplaced(PortMirrorContainer container);
    }

    /**
     * Thread-safe registry of {@link PortMirrorContainer} instances keyed by {@code (dim, x, y, z, side)},
     * mirroring {@code world_mirror.PortMirrorArena}.
     */
    public static final class Store {
        private final ConcurrentHashMap<PortKey, PortMirrorContainer> ports =
                new ConcurrentHashMap<PortKey, PortMirrorContainer>();
        private volatile ChangeListener listener;

        /** Sets the listener attached to existing and newly created containers in this store. */
        public synchronized void setChangeListener(ChangeListener listener) {
            this.listener = listener;
            for (PortMirrorContainer c : ports.values()) {
                c.setChangeListener(listener);
            }
        }

        /** Returns the number of active ports in this store. */
        public int portCount() {
            return ports.size();
        }

        /**
         * Inserts or replaces the port at {@code (dim, x, y, z, side)}.
         *
         * @return the updated container, or {@code null} if {@code side} is invalid,
         *         {@code slots.length > MAX_SLOTS_PER_PORT}, or {@link #MAX_PORTS} is exceeded
         */
        public PortMirrorContainer setPort(int dim, int x, int y, int z, int side,
                int ownerId, Slot[] slots) {
            if (!isValidSide(side)) {
                return null;
            }
            int count = slots == null ? 0 : slots.length;
            if (count > MAX_SLOTS_PER_PORT) {
                return null;
            }
            PortKey key = new PortKey(dim, x, y, z, side);
            PortMirrorContainer existing = ports.get(key);
            if (existing != null) {
                existing.replaceSlots(ownerId, slots, false);
                return existing;
            }
            synchronized (this) {
                existing = ports.get(key);
                if (existing != null) {
                    existing.replaceSlots(ownerId, slots, false);
                    return existing;
                }
                if (ports.size() >= MAX_PORTS) {
                    return null;
                }
                PortMirrorContainer created = new PortMirrorContainer(dim, x, y, z, side, ownerId, slots);
                created.setChangeListener(listener);
                ports.put(key, created);
                return created;
            }
        }

        /**
         * Inserts or updates a port directly from {@code slotCount * 40} little-endian bytes
         * encoded by {@code world_mirror.encode_port_slot_le}.
         */
        public PortMirrorContainer syncPortFromLe(int dim, int x, int y, int z, int side,
                int ownerId, byte[] src, int offset, int slotCount) {
            if (!isValidSide(side) || slotCount < 0 || slotCount > MAX_SLOTS_PER_PORT) {
                return null;
            }
            if (src == null || offset < 0 || (long) slotCount * PORT_SLOT_LE_BYTES > (long) (src.length - offset)) {
                return null;
            }
            Slot[] decoded = slotCount == 0 ? EMPTY_SLOTS : new Slot[slotCount];
            for (int i = 0; i < slotCount; i++) {
                decoded[i] = Slot.decodeLe(src, offset + i * PORT_SLOT_LE_BYTES);
            }
            return setPort(dim, x, y, z, side, ownerId, decoded);
        }

        /** Returns the container for {@code (dim, x, y, z, side)}, or {@code null} if absent or invalid. */
        public PortMirrorContainer getPort(int dim, int x, int y, int z, int side) {
            if (!isValidSide(side)) {
                return null;
            }
            return ports.get(new PortKey(dim, x, y, z, side));
        }

        /**
         * Returns the container for {@code side}, falling back to {@link #FACE_NONE} when
         * {@code side} has no dedicated port, or {@code null} if neither exists.
         */
        public PortMirrorContainer getOrFallbackPort(int dim, int x, int y, int z, int side) {
            if (!isValidSide(side)) {
                return null;
            }
            PortMirrorContainer exact = getPort(dim, x, y, z, side);
            if (exact != null || side == FACE_NONE) {
                return exact;
            }
            return getPort(dim, x, y, z, FACE_NONE);
        }

        /**
         * Returns a 7-element array of ports at {@code (dim, x, y, z)}: indices {@code 0..=5} for
         * canonical faces and index {@code 6} for {@link #FACE_NONE}.
         */
        public PortMirrorContainer[] getPortsAtBlock(int dim, int x, int y, int z) {
            PortMirrorContainer[] out = new PortMirrorContainer[FACE_COUNT + 1];
            for (int f = 0; f < FACE_COUNT; f++) {
                out[f] = ports.get(new PortKey(dim, x, y, z, f));
            }
            out[FACE_COUNT] = ports.get(new PortKey(dim, x, y, z, FACE_NONE));
            return out;
        }

        /** Returns the comparator level {@code 0..=15} for {@code (dim, x, y, z, side)}, or {@code 0} if absent. */
        public int getComparatorLevel(int dim, int x, int y, int z, int side) {
            PortMirrorContainer c = getPort(dim, x, y, z, side);
            return c == null ? 0 : c.getComparatorLevel();
        }

        /** Removes the port at {@code (dim, x, y, z, side)}, returning {@code true} if it existed. */
        public boolean removePort(int dim, int x, int y, int z, int side) {
            if (!isValidSide(side)) {
                return false;
            }
            return ports.remove(new PortKey(dim, x, y, z, side)) != null;
        }

        /** Removes all 6 face ports plus {@link #FACE_NONE} at {@code (dim, x, y, z)}. */
        public int removePortsAtBlock(int dim, int x, int y, int z) {
            int removed = 0;
            for (int f = 0; f < FACE_COUNT; f++) {
                if (ports.remove(new PortKey(dim, x, y, z, f)) != null) {
                    removed++;
                }
            }
            if (ports.remove(new PortKey(dim, x, y, z, FACE_NONE)) != null) {
                removed++;
            }
            return removed;
        }

        /** Removes all ports belonging to {@code dim} and returns the count removed. */
        public int clearDimension(int dim) {
            int removed = 0;
            Iterator<Map.Entry<PortKey, PortMirrorContainer>> it = ports.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getKey().dim == dim) {
                    it.remove();
                    removed++;
                }
            }
            return removed;
        }

        /** Removes all ports across every dimension. */
        public void clearAll() {
            ports.clear();
        }
    }

    private final PortKey key;
    private int ownerId;
    private Slot[] slots;
    private int kindMask;
    private int flags;
    private int comparatorLevel;
    private int generation;
    private volatile ChangeListener listener;

    /**
     * Constructs a {@code PortMirrorContainer} for {@code (dim, x, y, z, side)} initialized with
     * {@code initialSlots} (may be {@code null} or empty for a 0-slot port).
     */
    public PortMirrorContainer(int dim, int x, int y, int z, int side,
            int ownerId, Slot[] initialSlots) {
        this.key = new PortKey(dim, x, y, z, side);
        int count = initialSlots == null ? 0 : initialSlots.length;
        if (count > MAX_SLOTS_PER_PORT) {
            throw new IllegalArgumentException("slot count exceeds MAX_SLOTS_PER_PORT: " + count);
        }
        this.ownerId = ownerId;
        this.generation = 1;
        this.slots = copyAndStamp(initialSlots, this.generation);
        this.flags = PORT_FLAG_DIRTY;
        recomputeSummaryLocked();
    }

    /** Constructs a {@code PortMirrorContainer} with {@code slotCount} empty slots. */
    public PortMirrorContainer(int dim, int x, int y, int z, int side, int ownerId, int slotCount) {
        this.key = new PortKey(dim, x, y, z, side);
        if (slotCount < 0 || slotCount > MAX_SLOTS_PER_PORT) {
            throw new IllegalArgumentException("invalid slot count: " + slotCount);
        }
        this.ownerId = ownerId;
        this.generation = 1;
        this.slots = slotCount == 0 ? EMPTY_SLOTS : new Slot[slotCount];
        for (int i = 0; i < slotCount; i++) {
            this.slots[i] = new Slot(i, PORT_KIND_ITEM, PORT_DIR_NONE, 0, 0L, 0L, 0L, 0, 1);
        }
        this.flags = PORT_FLAG_DIRTY;
        recomputeSummaryLocked();
    }

    /** Returns true when {@code side} is in {@code 0..=5} or equals {@link #FACE_NONE} (255). */
    public static boolean isValidSide(int side) {
        return (side >= 0 && side < FACE_COUNT) || side == FACE_NONE;
    }

    /** Returns the immutable {@code (dim, x, y, z, side)} key of this container. */
    public PortKey getKey() {
        return key;
    }

    public int getDim() {
        return key.dim;
    }

    public int getX() {
        return key.x;
    }

    public int getY() {
        return key.y;
    }

    public int getZ() {
        return key.z;
    }

    public int getSide() {
        return key.side;
    }

    public synchronized int getOwnerId() {
        return ownerId;
    }

    public synchronized int getKindMask() {
        return kindMask;
    }

    public synchronized int getFlags() {
        return flags;
    }

    public synchronized boolean isDirty() {
        return (flags & PORT_FLAG_DIRTY) != 0;
    }

    public synchronized void markDirty() {
        flags |= PORT_FLAG_DIRTY;
    }

    public synchronized void clearDirty() {
        flags &= ~PORT_FLAG_DIRTY;
    }

    public synchronized int getGeneration() {
        return generation;
    }

    /** Attaches or clears the {@link ChangeListener} notified on host-side mutations. */
    public void setChangeListener(ChangeListener listener) {
        this.listener = listener;
    }

    /** Returns the number of exposed slots in this container. */
    public synchronized int getContainerSize() {
        return slots.length;
    }

    /** Returns the slot descriptor at {@code idx}, or {@code null} if out of range. */
    public synchronized Slot getSlot(int idx) {
        if (idx < 0 || idx >= slots.length) {
            return null;
        }
        return slots[idx];
    }

    /** Returns a snapshot copy of all slot descriptors in this container. */
    public synchronized Slot[] copySlots() {
        return slots.length == 0 ? EMPTY_SLOTS : slots.clone();
    }

    /** Finds the first local index whose {@link Slot#slotIndex} equals {@code slotIndex}, or {@code -1}. */
    public synchronized int findLocalIndexBySlotIndex(int slotIndex) {
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].slotIndex == slotIndex) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Returns local slot indices {@code 0..getContainerSize()-1} when {@code face} matches this
     * port's side (or when this port is {@link #FACE_NONE}), otherwise an empty array.
     */
    public synchronized int[] getSlotsForFace(int face) {
        if (!faceMatches(face) || slots.length == 0) {
            return EMPTY_INTS;
        }
        int[] out = new int[slots.length];
        for (int i = 0; i < slots.length; i++) {
            out[i] = i;
        }
        return out;
    }

    /**
     * Returns true when an external hopper or pipe may insert {@code (PORT_KIND_ITEM, resourceHash, metaId)}
     * into slot {@code idx} through {@code face}.
     */
    public boolean canPlaceItemThroughFace(int idx, long resourceHash, int metaId, int face) {
        return canPlaceItemThroughFace(idx, PORT_KIND_ITEM, resourceHash, metaId, face);
    }

    /**
     * Returns true when an external hopper or pipe may insert {@code (kind, resourceHash, metaId)}
     * into slot {@code idx} through {@code face}, matching {@code world_mirror.port_can_insert}.
     */
    public synchronized boolean canPlaceItemThroughFace(int idx, int kind,
            long resourceHash, int metaId, int face) {
        if (!faceMatches(face) || resourceHash == 0L || idx < 0 || idx >= slots.length) {
            return false;
        }
        return canInsertLocked(slots[idx], kind, resourceHash, metaId);
    }

    /**
     * Returns true when an external hopper or pipe may extract from slot {@code idx} through
     * {@code face}, matching {@code world_mirror.port_can_extract}.
     */
    public synchronized boolean canTakeItemThroughFace(int idx, int face) {
        if (!faceMatches(face) || idx < 0 || idx >= slots.length) {
            return false;
        }
        return canExtractLocked(slots[idx]);
    }

    /**
     * Returns true when an external hopper or pipe may extract {@code (resourceHash, metaId)}
     * from slot {@code idx} through {@code face}.
     */
    public synchronized boolean canTakeItemThroughFace(int idx, long resourceHash, int metaId, int face) {
        if (!faceMatches(face) || resourceHash == 0L || idx < 0 || idx >= slots.length) {
            return false;
        }
        Slot s = slots[idx];
        return canExtractLocked(s) && s.resourceHash == resourceHash && s.metaId == metaId;
    }

    /**
     * Replaces slot {@code idx} in place, matching {@code world_mirror.set_port_slot}.
     * Clamps {@code amount} and {@code capacity} to {@code >= 0}, advances {@code generation},
     * sets {@link #PORT_FLAG_DIRTY}, recomputes {@code kindMask} and {@code comparatorLevel},
     * and notifies the registered {@link ChangeListener}.
     *
     * @return {@code true} on success, or {@code false} if {@code idx} is out of range or {@code desc == null}
     */
    public boolean setSlot(int idx, Slot desc) {
        if (desc == null) {
            return false;
        }
        Slot clean;
        ChangeListener l;
        synchronized (this) {
            if (idx < 0 || idx >= slots.length) {
                return false;
            }
            generation = nextGen(generation);
            clean = desc.withGeneration(generation);
            slots[idx] = clean;
            flags |= PORT_FLAG_DIRTY;
            recomputeSummaryLocked();
            l = this.listener;
        }
        if (l != null) {
            l.onSlotChanged(this, idx, clean);
        }
        return true;
    }

    /** Inserts up to {@code amount} of an item into slot {@code idx} through {@code face}. */
    public long insertItemThroughFace(int idx, long resourceHash, int metaId, long amount, int face) {
        return insertThroughFace(idx, PORT_KIND_ITEM, resourceHash, metaId, amount, face);
    }

    /**
     * Inserts up to {@code amount} of {@code (kind, resourceHash, metaId)} into slot {@code idx}
     * through {@code face}.
     *
     * @return the actual quantity accepted (0 if rejected or {@code amount <= 0})
     */
    public long insertThroughFace(int idx, int kind, long resourceHash, int metaId,
            long amount, int face) {
        if (amount <= 0L || resourceHash == 0L || !faceMatches(face)) {
            return 0L;
        }
        long accepted;
        Slot updated;
        ChangeListener l;
        synchronized (this) {
            if (idx < 0 || idx >= slots.length) {
                return 0L;
            }
            Slot cur = slots[idx];
            if (!canInsertLocked(cur, kind, resourceHash, metaId)) {
                return 0L;
            }
            long room = cur.capacity - cur.amount;
            accepted = amount < room ? amount : room;
            generation = nextGen(generation);
            updated = cur.withContents(resourceHash, cur.amount + accepted, metaId, generation);
            slots[idx] = updated;
            flags |= PORT_FLAG_DIRTY;
            recomputeSummaryLocked();
            l = this.listener;
        }
        if (l != null) {
            l.onSlotChanged(this, idx, updated);
        }
        return accepted;
    }

    /**
     * Extracts up to {@code maxAmount} from slot {@code idx} through {@code face}.
     * Clears {@code resourceHash} and {@code metaId} to 0 when the slot empties unless
     * {@link #PORT_SLOT_FILTERED} is set.
     *
     * @return the actual quantity extracted (0 if rejected or {@code maxAmount <= 0})
     */
    public long extractThroughFace(int idx, long maxAmount, int face) {
        if (maxAmount <= 0L || !faceMatches(face)) {
            return 0L;
        }
        long taken;
        Slot updated;
        ChangeListener l;
        synchronized (this) {
            if (idx < 0 || idx >= slots.length) {
                return 0L;
            }
            Slot cur = slots[idx];
            if (!canExtractLocked(cur)) {
                return 0L;
            }
            taken = maxAmount < cur.amount ? maxAmount : cur.amount;
            long rem = cur.amount - taken;
            long nextHash = (rem == 0L && !cur.isFiltered()) ? 0L : cur.resourceHash;
            int nextMeta = (rem == 0L && !cur.isFiltered()) ? 0 : cur.metaId;
            generation = nextGen(generation);
            updated = cur.withContents(nextHash, rem, nextMeta, generation);
            slots[idx] = updated;
            flags |= PORT_FLAG_DIRTY;
            recomputeSummaryLocked();
            l = this.listener;
        }
        if (l != null) {
            l.onSlotChanged(this, idx, updated);
        }
        return taken;
    }

    /**
     * Returns the cached vanilla redstone comparator signal strength ({@code 0..=15}), matching
     * {@code world_mirror.port_comparator_level}.
     */
    public synchronized int getComparatorLevel() {
        return comparatorLevel;
    }

    /**
     * Replaces all slots in this container (used for full-port sync from {@code PortMirrorArena}).
     *
     * @return {@code true} on success, or {@code false} if {@code newSlots.length > MAX_SLOTS_PER_PORT}
     */
    public boolean replaceSlots(int newOwnerId, Slot[] newSlots, boolean notifyListener) {
        int count = newSlots == null ? 0 : newSlots.length;
        if (count > MAX_SLOTS_PER_PORT) {
            return false;
        }
        ChangeListener l;
        synchronized (this) {
            generation = nextGen(generation);
            this.ownerId = newOwnerId;
            this.slots = copyAndStamp(newSlots, generation);
            this.flags = PORT_FLAG_DIRTY;
            recomputeSummaryLocked();
            l = notifyListener ? this.listener : null;
        }
        if (l != null) {
            l.onPortReplaced(this);
        }
        return true;
    }

    /**
     * Syncs all slots from {@code slotCount * 40} little-endian bytes exported by
     * {@code world_mirror.encode_port_slot_le}. Does not trigger {@link ChangeListener}.
     */
    public boolean syncFromLe(byte[] src, int offset, int slotCount, int newOwnerId, boolean markDirty) {
        if (slotCount < 0 || slotCount > MAX_SLOTS_PER_PORT || src == null || offset < 0) {
            return false;
        }
        if ((long) slotCount * PORT_SLOT_LE_BYTES > (long) (src.length - offset)) {
            return false;
        }
        Slot[] decoded = slotCount == 0 ? EMPTY_SLOTS : new Slot[slotCount];
        for (int i = 0; i < slotCount; i++) {
            decoded[i] = Slot.decodeLe(src, offset + i * PORT_SLOT_LE_BYTES);
        }
        synchronized (this) {
            generation = nextGen(generation);
            this.ownerId = newOwnerId;
            this.slots = decoded;
            this.flags = markDirty ? PORT_FLAG_DIRTY : 0;
            recomputeSummaryLocked();
        }
        return true;
    }

    /**
     * Syncs a single slot from 40 little-endian bytes exported by {@code world_mirror.encode_port_slot_le}.
     * Does not trigger {@link ChangeListener}. Preserves {@link #PORT_FLAG_DIRTY} so pending local
     * edits on other slots remain visible until an explicit {@link #clearDirty()} or full
     * {@link #syncFromLe(byte[], int, int, int, boolean)}.
     */
    public boolean syncSlotFromLe(int idx, byte[] src, int offset) {
        if (src == null || offset < 0 || src.length < PORT_SLOT_LE_BYTES
                || offset > src.length - PORT_SLOT_LE_BYTES) {
            return false;
        }
        Slot decoded = Slot.decodeLe(src, offset);
        synchronized (this) {
            if (idx < 0 || idx >= slots.length) {
                return false;
            }
            generation = nextGen(generation);
            slots[idx] = decoded;
            recomputeSummaryLocked();
        }
        return true;
    }

    /**
     * Writes all slots into {@code dst} starting at {@code offset} as {@code 40}-byte LE records.
     *
     * @return number of slots written, or {@code -1} if {@code dst} cannot fit all slots
     */
    public synchronized int writeToLe(byte[] dst, int offset) {
        if (dst == null || offset < 0
                || (long) slots.length * PORT_SLOT_LE_BYTES > (long) (dst.length - offset)) {
            return -1;
        }
        for (int i = 0; i < slots.length; i++) {
            slots[i].encodeLe(dst, offset + i * PORT_SLOT_LE_BYTES);
        }
        return slots.length;
    }

    private boolean faceMatches(int face) {
        return isValidSide(face) && (key.side == FACE_NONE || face == key.side);
    }

    private static boolean canInsertLocked(Slot s, int kind, long resourceHash, int metaId) {
        if (s.kind != (kind & 0xFF) || (s.access & PORT_DIR_INSERT) == 0
                || (s.flags & PORT_SLOT_LOCKED) != 0) {
            return false;
        }
        if (s.capacity <= 0L || s.amount >= s.capacity) {
            return false;
        }
        if (s.amount == 0L) {
            if ((s.flags & PORT_SLOT_HOST_FILTERED) != 0) {
                return false;
            }
            if ((s.flags & PORT_SLOT_FILTERED) != 0 && s.resourceHash != 0L) {
                return s.resourceHash == resourceHash && s.metaId == metaId;
            }
            return true;
        }
        return s.resourceHash == resourceHash && s.metaId == metaId;
    }

    private static boolean canExtractLocked(Slot s) {
        if ((s.access & PORT_DIR_EXTRACT) == 0 || (s.flags & PORT_SLOT_LOCKED) != 0) {
            return false;
        }
        return s.resourceHash != 0L && s.amount > 0L;
    }

    private static Slot[] copyAndStamp(Slot[] src, int gen) {
        if (src == null || src.length == 0) {
            return EMPTY_SLOTS;
        }
        Slot[] out = new Slot[src.length];
        for (int i = 0; i < src.length; i++) {
            Slot s = src[i] == null ? Slot.EMPTY : src[i];
            out[i] = s.withGeneration(gen);
        }
        return out;
    }

    private void recomputeSummaryLocked() {
        int n = slots.length;
        if (n == 0) {
            kindMask = 0;
            comparatorLevel = 0;
            return;
        }
        int kmask = 0;
        int nonEmpty = 0;
        double sumRatio = 0.0;
        for (int i = 0; i < n; i++) {
            Slot s = slots[i];
            if (s.kind == PORT_KIND_ITEM) {
                kmask |= PORT_MASK_ITEM;
            } else if (s.kind == PORT_KIND_FLUID) {
                kmask |= PORT_MASK_FLUID;
            } else if (s.kind == PORT_KIND_ENERGY) {
                kmask |= PORT_MASK_ENERGY;
            }
            if (s.resourceHash != 0L && s.amount > 0L && s.capacity > 0L) {
                double ratio = s.amount >= s.capacity ? 1.0 : ((double) s.amount / (double) s.capacity);
                sumRatio += ratio;
                nonEmpty++;
            }
        }
        double avg = sumRatio / (double) n;
        int scaled = (int) Math.floor(avg * 14.0);
        int bonus = nonEmpty > 0 ? 1 : 0;
        int lvl = scaled + bonus;
        kindMask = kmask;
        comparatorLevel = lvl > REDSTONE_MAX ? REDSTONE_MAX : lvl;
    }

    private static int nextGen(int cur) {
        int n = cur + 1;
        return n == 0 ? 1 : n;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32);
    }

    private static void putU16Le(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putU32Le(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
        d[i + 2] = (byte) ((v >>> 16) & 0xFF);
        d[i + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putI64Le(byte[] d, int i, long v) {
        putU32Le(d, i, (int) v);
        putU32Le(d, i + 4, (int) (v >>> 32));
    }

    /**
     * Thread-safe, bounded dirty/removal tracker for publishing live vanilla server container ports
     * into {@link HostCoreRuntime#CFG_PORT_MIRROR_RING} without per-tick world scanning.
     *
     * <p>Tracks loaded server chunk coordinates so a mod mounted after chunks are already loaded
     * triggers a single scan of loaded chunks when {@link HostCoreRuntime#isPortMirrorActive()}
     * turns on. Tracks the published face bitmask ({@link #FACE_MASK_ALL}) per block position and
     * indexes published blocks by chunk so chunk unload queues removals in O(containers in chunk).
     */
    public static final class SyncTracker {

        /** Dimension-scoped packed block position key ({@link WorldEventGate#packBlockPos}). */
        public record BlockKey(int dim, long pos64) {}

        /** Dimension-scoped server chunk coordinate key. */
        public record ChunkKey(int dim, int cx, int cz) {}

        private final HashSet<ChunkKey> loadedChunks = new HashSet<>();
        private final LinkedHashSet<BlockKey> dirty = new LinkedHashSet<>();
        private final LinkedHashSet<BlockKey> pendingRemovals = new LinkedHashSet<>();
        private final HashMap<BlockKey, Integer> publishedFaces = new HashMap<>();
        private final HashMap<ChunkKey, HashSet<BlockKey>> publishedByChunk = new HashMap<>();
        private boolean wasActive;
        private boolean needsFullScan;
        private boolean overflowed;
        private volatile boolean hasPending;
        private volatile boolean hasPublished;

        private static ChunkKey chunkOf(int dim, long pos64) {
            return new ChunkKey(dim, WorldEventGate.unpackX(pos64) >> 4, WorldEventGate.unpackZ(pos64) >> 4);
        }

        private void updateFlagsLocked() {
            this.hasPending = !dirty.isEmpty() || !pendingRemovals.isEmpty();
            this.hasPublished = !publishedFaces.isEmpty();
        }

        /** Lock-free check whether any dirty position or pending removal awaits draining. */
        public boolean hasPending() {
            return hasPending;
        }

        /** Lock-free check whether at least one vanilla container port is currently published. */
        public boolean hasPublished() {
            return hasPublished;
        }

        /** Returns {@code true} when the tracker last observed an active port-mirror capability. */
        public synchronized boolean isActive() {
            return wasActive;
        }

        /** Returns the number of tracked loaded server chunks. */
        public synchronized int loadedChunkCount() {
            return loadedChunks.size();
        }

        /** Returns the number of queued dirty block positions. */
        public synchronized int dirtyCount() {
            return dirty.size();
        }

        /** Returns the number of queued port removals. */
        public synchronized int pendingRemovalCount() {
            return pendingRemovals.size();
        }

        /** Returns the number of block positions with at least one published port face. */
        public synchronized int publishedCount() {
            return publishedFaces.size();
        }

        /** Returns {@code true} when {@code (dim, cx, cz)} is currently tracked as a loaded server chunk. */
        public synchronized boolean isChunkLoaded(int dim, int cx, int cz) {
            return loadedChunks.contains(new ChunkKey(dim, cx, cz));
        }

        /** Records a loaded server chunk coordinate for one-time rescan on capability activation. */
        public synchronized void onChunkLoaded(int dim, int cx, int cz) {
            loadedChunks.add(new ChunkKey(dim, cx, cz));
        }

        /**
         * Removes an unloaded server chunk coordinate and queues removals for every published
         * container port inside that chunk.
         */
        public synchronized void onChunkUnloaded(int dim, int cx, int cz) {
            ChunkKey ck = new ChunkKey(dim, cx, cz);
            loadedChunks.remove(ck);
            HashSet<BlockKey> inChunk = publishedByChunk.get(ck);
            if (inChunk != null && !inChunk.isEmpty()) {
                for (BlockKey bk : inChunk) {
                    dirty.remove(bk);
                    pendingRemovals.add(bk);
                }
                updateFlagsLocked();
            }
        }

        /** Returns a snapshot of currently tracked loaded server chunks for a one-time scan. */
        public synchronized List<ChunkKey> snapshotLoadedChunks() {
            if (loadedChunks.isEmpty()) {
                return List.of();
            }
            return new ArrayList<>(loadedChunks);
        }

        /**
         * Updates the active capability state.
         *
         * @return {@code true} when the caller should perform a one-time scan of already-loaded
         *     server chunks (on {@code false -> true}, after world load, or after dirty overflow
         *     has drained)
         */
        public synchronized boolean updateActive(boolean active) {
            if (active) {
                boolean scan = !wasActive || needsFullScan || (overflowed && dirty.isEmpty());
                wasActive = true;
                if (scan) {
                    needsFullScan = false;
                    overflowed = false;
                }
                return scan;
            }
            if (wasActive || !dirty.isEmpty()) {
                wasActive = false;
                dirty.clear();
                overflowed = false;
                needsFullScan = false;
                if (!publishedFaces.isEmpty()) {
                    pendingRemovals.addAll(publishedFaces.keySet());
                }
                updateFlagsLocked();
            }
            return false;
        }

        /**
         * Resets published face bookkeeping after {@code HOOK_WORLD_LOAD} clears the native world
         * mirror, keeping loaded chunks and dirty entries gathered during {@code loadLevel} and
         * requesting one full scan on the next active drain.
         */
        public synchronized void requestFullScanAfterWorldLoad() {
            publishedFaces.clear();
            publishedByChunk.clear();
            pendingRemovals.clear();
            needsFullScan = true;
            updateFlagsLocked();
        }

        /**
         * Marks {@code (dim, pos64)} dirty for live inspection, cancelling any pending removal at
         * the same position. Returns {@code false} if the bounded queue ({@link #MAX_PORTS}) is
         * full (a recovery rescan is armed once the queue drains).
         */
        public synchronized boolean markDirty(int dim, long pos64) {
            BlockKey bk = new BlockKey(dim, pos64);
            pendingRemovals.remove(bk);
            if (dirty.contains(bk)) {
                updateFlagsLocked();
                return true;
            }
            if (dirty.size() >= MAX_PORTS) {
                overflowed = true;
                updateFlagsLocked();
                return false;
            }
            dirty.add(bk);
            hasPending = true;
            return true;
        }

        /**
         * Marks {@code (dim, pos64)} for removal, dropping any pending dirty entry and queueing a
         * removal only when at least one face is currently published.
         */
        public synchronized void markRemoved(int dim, long pos64) {
            BlockKey bk = new BlockKey(dim, pos64);
            dirty.remove(bk);
            if (publishedFaces.containsKey(bk)) {
                pendingRemovals.add(bk);
            }
            updateFlagsLocked();
        }

        /** Pops the next pending removal key, or {@code null} when none remain. */
        public synchronized BlockKey pollRemoval() {
            Iterator<BlockKey> it = pendingRemovals.iterator();
            if (!it.hasNext()) {
                return null;
            }
            BlockKey bk = it.next();
            it.remove();
            updateFlagsLocked();
            return bk;
        }

        /** Re-queues {@code bk} after ring backpressure if it is still published and not re-dirtied. */
        public synchronized void requeueRemoval(BlockKey bk) {
            if (bk == null || dirty.contains(bk) || !publishedFaces.containsKey(bk)) {
                return;
            }
            pendingRemovals.add(bk);
            hasPending = true;
        }

        /** Pops the next dirty block key, or {@code null} when none remain. */
        public synchronized BlockKey pollDirty() {
            Iterator<BlockKey> it = dirty.iterator();
            if (!it.hasNext()) {
                return null;
            }
            BlockKey bk = it.next();
            it.remove();
            updateFlagsLocked();
            return bk;
        }

        /** Re-queues {@code bk} after ring backpressure unless a removal superseded it. */
        public synchronized void requeueDirty(BlockKey bk) {
            if (bk == null || pendingRemovals.contains(bk)) {
                return;
            }
            if (dirty.size() < MAX_PORTS || dirty.contains(bk)) {
                dirty.add(bk);
                hasPending = true;
            } else {
                overflowed = true;
            }
        }

        /** Returns {@code true} when at least one face is currently published at {@code (dim, pos64)}. */
        public boolean isPublished(int dim, long pos64) {
            if (!hasPublished) {
                return false;
            }
            synchronized (this) {
                return publishedFaces.containsKey(new BlockKey(dim, pos64));
            }
        }

        /** Returns the published face bitmask ({@link #FACE_MASK_ALL}) at {@code (dim, pos64)}, or {@code 0}. */
        public int publishedMask(int dim, long pos64) {
            if (!hasPublished) {
                return 0;
            }
            synchronized (this) {
                Integer m = publishedFaces.get(new BlockKey(dim, pos64));
                return m != null ? m.intValue() : 0;
            }
        }

        /** Replaces the published face bitmask at {@code (dim, pos64)} and updates the chunk index. */
        public synchronized void setPublishedMask(int dim, long pos64, int mask) {
            int clean = mask & FACE_MASK_ALL;
            BlockKey bk = new BlockKey(dim, pos64);
            ChunkKey ck = chunkOf(dim, pos64);
            if (clean == 0) {
                if (publishedFaces.remove(bk) != null) {
                    HashSet<BlockKey> set = publishedByChunk.get(ck);
                    if (set != null) {
                        set.remove(bk);
                        if (set.isEmpty()) {
                            publishedByChunk.remove(ck);
                        }
                    }
                }
            } else {
                Integer prev = publishedFaces.put(bk, Integer.valueOf(clean));
                if (prev == null) {
                    publishedByChunk.computeIfAbsent(ck, k -> new HashSet<>()).add(bk);
                }
            }
            hasPublished = !publishedFaces.isEmpty();
        }

        /** Sets or clears a single face bit in the published mask for {@code (dim, pos64)}. */
        public synchronized void recordFacePublished(int dim, long pos64, int face, boolean present) {
            int bit = faceBit(face);
            if (bit == 0) {
                return;
            }
            Integer prev = publishedFaces.get(new BlockKey(dim, pos64));
            int cur = prev != null ? prev.intValue() : 0;
            int next = present ? (cur | bit) : (cur & ~bit);
            if (next != cur) {
                setPublishedMask(dim, pos64, next);
            }
        }

        /**
         * Returns a snapshot of all currently published {@code (BlockKey, faceMask)} entries and
         * clears all tracked state on server stop.
         */
        public synchronized List<Map.Entry<BlockKey, Integer>> drainAllForStop() {
            List<Map.Entry<BlockKey, Integer>> out;
            if (publishedFaces.isEmpty()) {
                out = List.of();
            } else {
                out = new ArrayList<>(publishedFaces.size());
                for (Map.Entry<BlockKey, Integer> e : publishedFaces.entrySet()) {
                    out.add(Map.entry(e.getKey(), e.getValue()));
                }
            }
            resetLocked();
            return out;
        }

        /** Clears all tracked chunks, dirty/removal queues, and published face masks. */
        public synchronized void reset() {
            resetLocked();
        }

        private void resetLocked() {
            loadedChunks.clear();
            dirty.clear();
            pendingRemovals.clear();
            publishedFaces.clear();
            publishedByChunk.clear();
            wasActive = false;
            needsFullScan = false;
            overflowed = false;
            hasPending = false;
            hasPublished = false;
        }
    }
}
