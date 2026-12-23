package com.marrow.hostcore;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure Java 8 collector and compact little-endian {@code VCAT} v1 codec for live vanilla
 * Minecraft item and fluid registries across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Uses zero hardcoded obfuscated literals: every Minecraft class, field, and method is
 * resolved through {@link SymbolTable} using canonical Mojang/MCP names, falling back only to
 * unambiguous structural checks (such as matching {@code BuiltInRegistries}'s static
 * {@code Registry} fields by registry key path).
 *
 * <p>Binary {@code VCAT} v1 layout (all multi-byte integers are little-endian):
 * <ul>
 *   <li>Header (16 bytes): magic {@code "VCAT"} ({@code 0x54414356}), {@code version: u16 = 1},
 *       {@code flags: u16 = 0}, {@code entry_count: u32}, {@code total_bytes: u32}.</li>
 *   <li>Per entry (variable-length, sorted lexicographically by {@code id} then {@code kind}):
 *       {@code kind: u8} ({@code 0 = item}, {@code 1 = fluid}), {@code max_stack: u8},
 *       {@code id_len: u16}, {@code name_len: u16}, {@code tab_len: u16},
 *       {@code max_damage: i32}, {@code id_hash_xxh64: u64}, {@code id_utf8[id_len]},
 *       {@code display_name_utf8[name_len]}, {@code tab_id_utf8[tab_len]}.</li>
 * </ul>
 */
public final class VanillaRegistryCatalog {
    /** Little-endian {@code "VCAT"} header magic ({@code 'V','C','A','T'}). */
    public static final int MAGIC = 0x54414356;

    /** Current binary format version stored at offset 4. */
    public static final int VERSION = 1;

    /** Header flags value for {@code VCAT} v1 (no flags defined). */
    public static final int FLAGS_NONE = 0;

    /** Fixed header byte size. */
    public static final int HEADER_BYTES = 16;

    /** Fixed per-entry prefix byte size (before variable UTF-8 payload). */
    public static final int ENTRY_FIXED_BYTES = 20;

    /** Maximum UTF-8 byte length of any single entry string field ({@code u16}). */
    public static final int MAX_STRING_BYTES = 0xFFFF;

    /** Maximum {@code max_stack} value representable in {@code u8}. */
    public static final int MAX_STACK_LIMIT = 0xFF;

    /** Entry kind discriminant for items (including block items). */
    public static final int KIND_ITEM = 0;

    /** Entry kind discriminant for fluids. */
    public static final int KIND_FLUID = 1;

    /** Default {@code max_stack} for items when registry metadata is unavailable. */
    public static final int DEFAULT_ITEM_MAX_STACK = 64;

    /** Default {@code max_stack} for fluids ({@code 0} = unspecified). */
    public static final int DEFAULT_FLUID_MAX_STACK = 0;

    /** Native config key carrying lowercase hex of an encoded {@code VCAT} v1 blob. */
    public static final String CONFIG_KEY_VCAT_HEX = "ui.vanilla_catalog_vcat_hex";

    /** Diagnostic code emitted when required registry classes or fields are absent. */
    public static final String DIAG_REGISTRY_MISSING = "VCAT_REGISTRY_MISSING";

    /** Diagnostic code emitted when a non-fatal per-entry or optional lookup fails. */
    public static final String DIAG_COLLECT_WARN = "VCAT_COLLECT_WARN";

    /** Diagnostic code emitted after catalog collection completes. */
    public static final String DIAG_COLLECTED = "VCAT_COLLECTED";

    private static final String DEFAULT_NAMESPACE = "minecraft";
    private static final String ID_AIR = "minecraft:air";
    private static final String ID_EMPTY = "minecraft:empty";
    private static final String ID_WATER = "minecraft:water";
    private static final String ID_LAVA = "minecraft:lava";

    private static final String MC17_BLOCK = "net/minecraft/block/Block";
    private static final String MC17_ITEM = "net/minecraft/item/Item";
    private static final String MC17_ITEM_STACK = "net/minecraft/item/ItemStack";
    private static final String MC17_REGISTRY_NAMESPACED = "net/minecraft/util/RegistryNamespaced";
    private static final String MC17_REGISTRY_SIMPLE = "net/minecraft/util/RegistrySimple";
    private static final String MC17_CREATIVE_TABS = "net/minecraft/creativetab/CreativeTabs";

    private static final String MC_BUILT_IN_REGISTRIES = "net/minecraft/core/registries/BuiltInRegistries";
    private static final String MC_REGISTRY = "net/minecraft/core/Registry";
    private static final String MC_ID_MAP = "net/minecraft/core/IdMap";
    private static final String MC_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    private static final String MC_RESOURCE_LOC = "net/minecraft/resources/ResourceLocation";
    private static final String MC_IDENTIFIER = "net/minecraft/resources/Identifier";
    private static final String MC_ITEM = "net/minecraft/world/item/Item";
    private static final String MC_ITEM_LIKE = "net/minecraft/world/level/ItemLike";
    private static final String MC_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String MC_FLUID = "net/minecraft/world/level/material/Fluid";
    private static final String MC_COMPONENT = "net/minecraft/network/chat/Component";
    private static final String MC_FORMATTED_TEXT = "net/minecraft/network/chat/FormattedText";
    private static final String MC_CREATIVE_MODE_TAB = "net/minecraft/world/item/CreativeModeTab";

    private static final String REG_PATH_BLOCK = "block";
    private static final String REG_PATH_ITEM = "item";
    private static final String REG_PATH_FLUID = "fluid";
    private static final String REG_PATH_CREATIVE_TAB = "creative_mode_tab";

    private static final String TAB_SEARCH = "search";
    private static final String TAB_HOTBAR = "hotbar";
    private static final String TAB_INVENTORY = "inventory";
    private static final String TAB_OP_BLOCKS = "op_blocks";

    private static final String[][] LEGACY_TAB_FIELDS = {
        { "tabBlock", "buildingBlocks" },
        { "tabDecorations", "decorations" },
        { "tabRedstone", "redstone" },
        { "tabTransport", "transportation" },
        { "tabMisc", "misc" },
        { "tabFood", "food" },
        { "tabTools", "tools" },
        { "tabCombat", "combat" },
        { "tabBrewing", "brewing" },
        { "tabMaterials", "materials" }
    };

    private static final Class<?>[] NO_PARAMS = new Class<?>[0];
    private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();
    private static final int MAX_FRAME_BYTES = Integer.MAX_VALUE - 8;

    private VanillaRegistryCatalog() {}

    /**
     * Immutable entry representing a single vanilla (or registry-backed) item or fluid.
     *
     * <p>Natural ordering ({@link #compareTo}) sorts lexicographically by {@link #id()} and breaks
     * ties by {@link #kind()} ascending.
     */
    public static final class CatalogEntry implements Comparable<CatalogEntry> {
        private final int kind;
        private final int maxStack;
        private final int maxDamage;
        private final long idHash;
        private final String id;
        private final String displayName;
        private final String tabId;

        /**
         * Creates an entry and computes {@code idHash = Xxh64.hash(id, 0L)}.
         *
         * @param kind        {@link #KIND_ITEM} or {@link #KIND_FLUID}.
         * @param maxStack    maximum stack size in {@code 0..255}.
         * @param maxDamage   maximum durability ({@code 0} for non-damageable entries).
         * @param id          non-empty canonical resource identifier ({@code "ns:path"}).
         * @param displayName localized display name (nullable; normalized to {@code ""}).
         * @param tabId       canonical creative tab identifier (nullable; normalized to {@code ""}).
         */
        public CatalogEntry(
            int kind,
            int maxStack,
            int maxDamage,
            String id,
            String displayName,
            String tabId
        ) {
            this(kind, maxStack, maxDamage, computeIdHash(id), id, displayName, tabId);
        }

        /**
         * Creates an entry with an explicit {@code idHash}, verifying it matches
         * {@code Xxh64.hash(id, 0L)}.
         */
        public CatalogEntry(
            int kind,
            int maxStack,
            int maxDamage,
            long idHash,
            String id,
            String displayName,
            String tabId
        ) {
            if (kind != KIND_ITEM && kind != KIND_FLUID) {
                throw new IllegalArgumentException("Invalid catalog entry kind: " + kind);
            }
            if (maxStack < 0 || maxStack > MAX_STACK_LIMIT) {
                throw new IllegalArgumentException("maxStack out of u8 range [0, 255]: " + maxStack);
            }
            if (id == null || id.isEmpty()) {
                throw new IllegalArgumentException("Catalog entry id must be non-empty");
            }
            String safeName = displayName == null ? "" : displayName;
            String safeTab = tabId == null ? "" : tabId;

            byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
            if (idBytes.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Catalog entry id UTF-8 exceeds 65535 bytes: " + idBytes.length);
            }
            byte[] nameBytes = safeName.getBytes(StandardCharsets.UTF_8);
            if (nameBytes.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException(
                    "Catalog entry displayName UTF-8 exceeds 65535 bytes: " + nameBytes.length);
            }
            byte[] tabBytes = safeTab.getBytes(StandardCharsets.UTF_8);
            if (tabBytes.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException(
                    "Catalog entry tabId UTF-8 exceeds 65535 bytes: " + tabBytes.length);
            }
            long expected = Xxh64.hash(idBytes, 0, idBytes.length, 0L);
            if (idHash != expected) {
                throw new IllegalArgumentException(
                    "Catalog entry idHash mismatch for '" + id + "': expected 0x"
                        + Long.toHexString(expected) + ", got 0x" + Long.toHexString(idHash));
            }

            this.kind = kind;
            this.maxStack = maxStack;
            this.maxDamage = maxDamage;
            this.idHash = idHash;
            this.id = id;
            this.displayName = safeName;
            this.tabId = safeTab;
        }

        private static long computeIdHash(String id) {
            if (id == null || id.isEmpty()) {
                throw new IllegalArgumentException("Catalog entry id must be non-empty");
            }
            return Xxh64.hash(id);
        }

        /** Entry kind ({@link #KIND_ITEM} or {@link #KIND_FLUID}). */
        public int kind() {
            return kind;
        }

        /** Returns {@code true} when {@link #kind()} is {@link #KIND_ITEM}. */
        public boolean isItem() {
            return kind == KIND_ITEM;
        }

        /** Returns {@code true} when {@link #kind()} is {@link #KIND_FLUID}. */
        public boolean isFluid() {
            return kind == KIND_FLUID;
        }

        /** Maximum stack size in {@code 0..255}. */
        public int maxStack() {
            return maxStack;
        }

        /** Maximum durability ({@code 0} for non-damageable entries). */
        public int maxDamage() {
            return maxDamage;
        }

        /** Standard 64-bit XXH64 (seed {@code 0}) of {@link #id()} UTF-8 bytes. */
        public long idHash() {
            return idHash;
        }

        /** Canonical resource identifier (for example {@code "minecraft:cobblestone"}). */
        public String id() {
            return id;
        }

        /** Display name (may be empty if omitted). */
        public String displayName() {
            return displayName;
        }

        /** Canonical creative tab identifier (empty when unknown). */
        public String tabId() {
            return tabId;
        }

        @Override
        public int compareTo(CatalogEntry other) {
            Objects.requireNonNull(other, "other");
            int cmp = this.id.compareTo(other.id);
            return cmp != 0 ? cmp : Integer.compare(this.kind, other.kind);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CatalogEntry)) {
                return false;
            }
            CatalogEntry other = (CatalogEntry) o;
            return kind == other.kind
                && maxStack == other.maxStack
                && maxDamage == other.maxDamage
                && idHash == other.idHash
                && id.equals(other.id)
                && displayName.equals(other.displayName)
                && tabId.equals(other.tabId);
        }

        @Override
        public int hashCode() {
            int h = kind;
            h = 31 * h + maxStack;
            h = 31 * h + maxDamage;
            h = 31 * h + (int) (idHash ^ (idHash >>> 32));
            h = 31 * h + id.hashCode();
            h = 31 * h + displayName.hashCode();
            h = 31 * h + tabId.hashCode();
            return h;
        }

        @Override
        public String toString() {
            return "CatalogEntry{kind=" + kind
                + ", id=" + id
                + ", maxStack=" + maxStack
                + ", maxDamage=" + maxDamage
                + ", displayName=" + displayName
                + ", tabId=" + tabId + "}";
        }
    }

    private static final class EntryKey {
        final int kind;
        final String id;

        EntryKey(int kind, String id) {
            this.kind = kind;
            this.id = id;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof EntryKey)) {
                return false;
            }
            EntryKey other = (EntryKey) o;
            return kind == other.kind && id.equals(other.id);
        }

        @Override
        public int hashCode() {
            return 31 * id.hashCode() + kind;
        }
    }

    private static final class EncodedRow {
        final CatalogEntry entry;
        final byte[] idBytes;
        final byte[] nameBytes;
        final byte[] tabBytes;

        EncodedRow(CatalogEntry entry, byte[] idBytes, byte[] nameBytes, byte[] tabBytes) {
            this.entry = entry;
            this.idBytes = idBytes;
            this.nameBytes = nameBytes;
            this.tabBytes = tabBytes;
        }
    }

    // -------------------------------------------------------------------------
    // VCAT v1 Binary Codec & Hex Encoding
    // -------------------------------------------------------------------------

    /**
     * Encodes {@code entries} into a deterministic little-endian {@code VCAT} v1 byte array.
     *
     * <p>Does not mutate {@code entries}. Deduplicates by {@code (kind, id)} keeping the first
     * occurrence, then sorts lexicographically by {@code id} with ties broken by {@code kind}.
     *
     * @param entries catalog entries to encode (may be empty, must not be null or contain nulls).
     * @return encoded {@code VCAT} v1 frame.
     * @throws NullPointerException     if {@code entries} is null.
     * @throws IllegalArgumentException if any entry is null or the total frame size overflows.
     */
    public static byte[] encode(List<CatalogEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        int rawCount = entries.size();
        Map<EntryKey, CatalogEntry> dedup = new LinkedHashMap<EntryKey, CatalogEntry>(rawCount);
        for (int i = 0; i < rawCount; i++) {
            CatalogEntry e = entries.get(i);
            if (e == null) {
                throw new IllegalArgumentException("entries[" + i + "] is null");
            }
            EntryKey key = new EntryKey(e.kind(), e.id());
            if (!dedup.containsKey(key)) {
                dedup.put(key, e);
            }
        }

        List<CatalogEntry> sorted = new ArrayList<CatalogEntry>(dedup.values());
        Collections.sort(sorted);

        int count = sorted.size();
        EncodedRow[] rows = new EncodedRow[count];
        long total = HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            CatalogEntry e = sorted.get(i);
            byte[] idBytes = e.id().getBytes(StandardCharsets.UTF_8);
            byte[] nameBytes = e.displayName().getBytes(StandardCharsets.UTF_8);
            byte[] tabBytes = e.tabId().getBytes(StandardCharsets.UTF_8);
            if (idBytes.length == 0 || idBytes.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Invalid id UTF-8 length: " + idBytes.length);
            }
            if (nameBytes.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Invalid displayName UTF-8 length: " + nameBytes.length);
            }
            if (tabBytes.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Invalid tabId UTF-8 length: " + tabBytes.length);
            }
            total += ENTRY_FIXED_BYTES + (long) idBytes.length + nameBytes.length + tabBytes.length;
            if (total > MAX_FRAME_BYTES) {
                throw new IllegalArgumentException("VCAT frame exceeds maximum byte length: " + total);
            }
            rows[i] = new EncodedRow(e, idBytes, nameBytes, tabBytes);
        }

        byte[] out = new byte[(int) total];
        Xxh64.putLe32(out, 0, MAGIC);
        putLe16(out, 4, VERSION);
        putLe16(out, 6, FLAGS_NONE);
        Xxh64.putLe32(out, 8, count);
        Xxh64.putLe32(out, 12, (int) total);

        int pos = HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            EncodedRow r = rows[i];
            CatalogEntry e = r.entry;
            out[pos] = (byte) e.kind();
            out[pos + 1] = (byte) e.maxStack();
            putLe16(out, pos + 2, r.idBytes.length);
            putLe16(out, pos + 4, r.nameBytes.length);
            putLe16(out, pos + 6, r.tabBytes.length);
            Xxh64.putLe32(out, pos + 8, e.maxDamage());
            putLe64(out, pos + 12, e.idHash());
            pos += ENTRY_FIXED_BYTES;

            System.arraycopy(r.idBytes, 0, out, pos, r.idBytes.length);
            pos += r.idBytes.length;
            if (r.nameBytes.length > 0) {
                System.arraycopy(r.nameBytes, 0, out, pos, r.nameBytes.length);
                pos += r.nameBytes.length;
            }
            if (r.tabBytes.length > 0) {
                System.arraycopy(r.tabBytes, 0, out, pos, r.tabBytes.length);
                pos += r.tabBytes.length;
            }
        }
        return out;
    }

    /**
     * Decodes and strictly validates a {@code VCAT} v1 byte array.
     *
     * <p>Rejects null inputs, truncated frames, trailing bytes, unknown magic/version/flags,
     * out-of-range kinds, empty IDs, invalid UTF-8 sequences, and mismatched {@code xxh64} ID
     * hashes with {@link IllegalArgumentException}.
     *
     * @param data raw {@code VCAT} v1 frame bytes.
     * @return immutable list of decoded entries in frame order.
     * @throws IllegalArgumentException if {@code data} is null or malformed.
     */
    public static List<CatalogEntry> decode(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("VCAT frame is null");
        }
        int len = data.length;
        if (len < HEADER_BYTES) {
            throw new IllegalArgumentException(
                "VCAT header truncated: " + len + " bytes (minimum " + HEADER_BYTES + ")");
        }
        int magic = Xxh64.le32(data, 0);
        if (magic != MAGIC) {
            throw new IllegalArgumentException(
                "VCAT bad magic: expected 0x" + Integer.toHexString(MAGIC)
                    + ", got 0x" + Integer.toHexString(magic));
        }
        int version = le16(data, 4);
        if (version != VERSION) {
            throw new IllegalArgumentException("VCAT unsupported version: " + version);
        }
        int flags = le16(data, 6);
        if (flags != FLAGS_NONE) {
            throw new IllegalArgumentException("VCAT unsupported flags: 0x" + Integer.toHexString(flags));
        }
        long entryCountLong = Integer.toUnsignedLong(Xxh64.le32(data, 8));
        long totalBytesLong = Integer.toUnsignedLong(Xxh64.le32(data, 12));
        if (totalBytesLong < HEADER_BYTES) {
            throw new IllegalArgumentException("VCAT declared total_bytes below header size: " + totalBytesLong);
        }
        if (totalBytesLong != (long) len) {
            throw new IllegalArgumentException(
                "VCAT length mismatch: declared total_bytes=" + totalBytesLong + ", actual=" + len);
        }
        int bodyLen = len - HEADER_BYTES;
        if (entryCountLong > (long) (bodyLen / ENTRY_FIXED_BYTES)) {
            throw new IllegalArgumentException(
                "VCAT entry_count " + entryCountLong + " exceeds remaining " + bodyLen + " bytes");
        }

        int entryCount = (int) entryCountLong;
        if (entryCount == 0) {
            if (bodyLen != 0) {
                throw new IllegalArgumentException("VCAT empty catalog has " + bodyLen + " trailing bytes");
            }
            return Collections.emptyList();
        }

        List<CatalogEntry> out = new ArrayList<CatalogEntry>(entryCount);
        int pos = HEADER_BYTES;
        for (int i = 0; i < entryCount; i++) {
            if (pos > len - ENTRY_FIXED_BYTES) {
                throw new IllegalArgumentException(
                    "VCAT entry " + i + " header truncated at offset " + pos + " (len=" + len + ")");
            }
            int kind = data[pos] & 0xFF;
            if (kind != KIND_ITEM && kind != KIND_FLUID) {
                throw new IllegalArgumentException("VCAT entry " + i + " has invalid kind: " + kind);
            }
            int maxStack = data[pos + 1] & 0xFF;
            int idLen = le16(data, pos + 2);
            int nameLen = le16(data, pos + 4);
            int tabLen = le16(data, pos + 6);
            int maxDamage = Xxh64.le32(data, pos + 8);
            long idHash = Xxh64.le64(data, pos + 12);
            pos += ENTRY_FIXED_BYTES;

            if (idLen == 0) {
                throw new IllegalArgumentException("VCAT entry " + i + " has empty id");
            }
            long payloadLen = (long) idLen + (long) nameLen + (long) tabLen;
            if (payloadLen > (long) (len - pos)) {
                throw new IllegalArgumentException(
                    "VCAT entry " + i + " payload truncated at offset " + pos
                        + ": need " + payloadLen + ", have " + (len - pos));
            }

            int idOff = pos;
            int nameOff = idOff + idLen;
            int tabOff = nameOff + nameLen;
            if (!isValidUtf8(data, idOff, idLen)) {
                throw new IllegalArgumentException("VCAT entry " + i + " id is not valid UTF-8");
            }
            if (!isValidUtf8(data, nameOff, nameLen)) {
                throw new IllegalArgumentException("VCAT entry " + i + " displayName is not valid UTF-8");
            }
            if (!isValidUtf8(data, tabOff, tabLen)) {
                throw new IllegalArgumentException("VCAT entry " + i + " tabId is not valid UTF-8");
            }
            long expectedHash = Xxh64.hash(data, idOff, idLen, 0L);
            if (idHash != expectedHash) {
                throw new IllegalArgumentException(
                    "VCAT entry " + i + " id_hash mismatch: expected 0x"
                        + Long.toHexString(expectedHash) + ", got 0x" + Long.toHexString(idHash));
            }

            String id = new String(data, idOff, idLen, StandardCharsets.UTF_8);
            String name = nameLen == 0 ? "" : new String(data, nameOff, nameLen, StandardCharsets.UTF_8);
            String tab = tabLen == 0 ? "" : new String(data, tabOff, tabLen, StandardCharsets.UTF_8);
            out.add(new CatalogEntry(kind, maxStack, maxDamage, idHash, id, name, tab));
            pos = tabOff + tabLen;
        }
        if (pos != len) {
            throw new IllegalArgumentException(
                "VCAT frame has " + (len - pos) + " trailing bytes after " + entryCount + " entries");
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Encodes {@code data} as lowercase hexadecimal (matching {@code setConfig} string values such
     * as {@link #CONFIG_KEY_VCAT_HEX}).
     *
     * @param data raw bytes (must not be null).
     * @return lowercase hex string of length {@code data.length * 2}.
     */
    public static String encodeHex(byte[] data) {
        Objects.requireNonNull(data, "data");
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX_LOWER[v >>> 4];
            out[i * 2 + 1] = HEX_LOWER[v & 0x0F];
        }
        return new String(out);
    }

    /**
     * Decodes a hexadecimal string (uppercase or lowercase) back into raw bytes.
     *
     * @param hex hexadecimal string of even length.
     * @return decoded byte array.
     * @throws IllegalArgumentException if {@code hex} is null, odd-length, or contains non-hex chars.
     */
    public static byte[] decodeHex(String hex) {
        if (hex == null) {
            throw new IllegalArgumentException("Hex string is null");
        }
        int len = hex.length();
        if ((len & 1) != 0) {
            throw new IllegalArgumentException("Hex string must have even length, got " + len);
        }
        byte[] out = new byte[len >>> 1];
        for (int i = 0; i < len; i += 2) {
            int hi = hexDigit(hex.charAt(i));
            int lo = hexDigit(hex.charAt(i + 1));
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex digit near index " + i);
            }
            out[i >>> 1] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /**
     * Formats a canonical resource identifier (for example {@code "minecraft:iron_ingot"}) into a
     * plain Title Case fallback display name ({@code "Iron Ingot"}).
     */
    public static String formatDisplayName(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        StringBuilder sb = new StringBuilder(path.length());
        boolean newWord = true;
        for (int i = 0; i < path.length(); i++) {
            char ch = path.charAt(i);
            if (ch == '_' || ch == '-' || ch == '/' || ch == '.' || Character.isWhitespace(ch)) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
                newWord = true;
            } else if (newWord) {
                sb.append(Character.toTitleCase(ch));
                newWord = false;
            } else {
                sb.append(Character.toLowerCase(ch));
            }
        }
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == ' ') {
            end--;
        }
        return end == 0 ? id : sb.substring(0, end);
    }

    // -------------------------------------------------------------------------
    // Live Registry Collection
    // -------------------------------------------------------------------------

    /**
     * Collects all live item and fluid entries from the target Minecraft version's vanilla
     * registries, skipping {@code minecraft:air} and {@code minecraft:empty}, deduplicating by
     * {@code (kind, id)}, computing exact {@code xxh64(id, 0)}, and sorting lexicographically by
     * {@code id} (then {@code kind}).
     *
     * <p>When required registry classes or fields are absent, logs {@link #DIAG_REGISTRY_MISSING}
     * and returns an empty list rather than throwing.
     *
     * @param mcVersion packed Minecraft version code (for example {@link HostAbi#MC_1_7_10},
     *                  {@link HostAbi#MC_1_21_1}, or {@link HostAbi#MC_26_1_2}).
     * @param syms      active {@link SymbolTable} for resolving Mojang/MCP names.
     * @param loader    classloader holding Minecraft classes (falls back to TCCL then this class's).
     * @param diag      optional diagnostic ring for structured warnings and status info.
     * @return immutable sorted list of collected catalog entries (empty if registries are missing).
     */
    public static List<CatalogEntry> collectFromRegistries(
        int mcVersion,
        SymbolTable syms,
        ClassLoader loader,
        HostDiagRing diag
    ) {
        if (syms == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "Cannot collect vanilla registry catalog: SymbolTable is null (mc=" + mcVersion + ")");
            return Collections.emptyList();
        }
        ClassLoader cl = resolveClassLoader(loader);
        if (mcVersion == HostAbi.MC_1_7_10) {
            return collectLegacy17(mcVersion, syms, cl, diag);
        }
        return collectModern(mcVersion, syms, cl, diag);
    }

    // -------------------------------------------------------------------------
    // Read-Only Block Registry Lookups (1.7.10, 1.21.1, 26.1.2)
    // -------------------------------------------------------------------------

    /**
     * Looks up a registered block instance by canonical key (such as {@code "minecraft:stone"} or
     * {@code "stone"}) across Minecraft {@code 1.7.10}, {@code 1.21.1}, and {@code 26.1.2}.
     *
     * <p>On {@code 1.21.1} and {@code 26.1.2}, checks {@code Registry.containsKey} before reading
     * the value so missing keys return {@code null} instead of {@code DefaultedRegistry}'s
     * {@code minecraft:air} default. Fails closed to {@code null} when {@code syms} is
     * {@code null}, {@code key} is invalid, or required registry symbols are absent.
     */
    public static Object findBlockByKey(
        int mcVersion,
        SymbolTable syms,
        ClassLoader loader,
        String key,
        HostDiagRing diag
    ) {
        BlockLookupResult res = lookupBlockInternal(mcVersion, syms, loader, key, diag, true, false);
        return res != null && res.found ? res.block : null;
    }

    /**
     * Returns {@code true} if the target Minecraft version's block registry contains {@code key}
     * (such as {@code "minecraft:stone"} or {@code "stone"}). Fails closed to {@code false} when
     * {@code syms} is {@code null}, {@code key} is invalid, or required registry symbols are
     * absent.
     */
    public static boolean hasBlock(
        int mcVersion,
        SymbolTable syms,
        ClassLoader loader,
        String key,
        HostDiagRing diag
    ) {
        BlockLookupResult res = lookupBlockInternal(mcVersion, syms, loader, key, diag, false, false);
        return res != null && res.found;
    }

    /**
     * Returns the non-negative numeric block registry ID for {@code key} across Minecraft
     * {@code 1.7.10}, {@code 1.21.1}, and {@code 26.1.2}, or {@code -1} when absent or when
     * required registry symbols are missing.
     */
    public static int lookupBlockId(
        int mcVersion,
        SymbolTable syms,
        ClassLoader loader,
        String key,
        HostDiagRing diag
    ) {
        BlockLookupResult res = lookupBlockInternal(mcVersion, syms, loader, key, diag, true, true);
        return res != null && res.found ? res.numericId : -1;
    }

    private static final class BlockLookupResult {
        final boolean found;
        final Object block;
        final int numericId;

        BlockLookupResult(boolean found, Object block, int numericId) {
            this.found = found;
            this.block = block;
            this.numericId = numericId;
        }
    }

    private static BlockLookupResult lookupBlockInternal(
        int mcVersion,
        SymbolTable syms,
        ClassLoader loader,
        String key,
        HostDiagRing diag,
        boolean fetchValue,
        boolean fetchId
    ) {
        if (syms == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "Cannot look up block: SymbolTable is null (mc=" + mcVersion + ")");
            return null;
        }
        String normalized = normalizeResourceId(key);
        if (!HostNetPayloadBridge.isValidChannelId(normalized)) {
            return null;
        }
        ClassLoader cl = resolveClassLoader(loader);
        if (mcVersion == HostAbi.MC_1_7_10) {
            return lookupBlockLegacy17(mcVersion, syms, cl, normalized, diag, fetchValue, fetchId);
        }
        return lookupBlockModern(mcVersion, syms, cl, normalized, diag, fetchValue, fetchId);
    }

    private static BlockLookupResult lookupBlockLegacy17(
        int mcVersion,
        SymbolTable syms,
        ClassLoader cl,
        String normalized,
        HostDiagRing diag,
        boolean fetchValue,
        boolean fetchId
    ) {
        Class<?> clsBlock = loadMappedClass(syms, cl, MC17_BLOCK);
        if (clsBlock == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "1.7.10 Block class not found (mc=" + mcVersion
                    + ", mapped=" + syms.findClass(MC17_BLOCK) + ")");
            return null;
        }
        Object blockRegistry = readMappedStaticField(syms, clsBlock, MC17_BLOCK, "blockRegistry", diag);
        if (blockRegistry == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "1.7.10 Block.blockRegistry is unavailable (mc=" + mcVersion + ")");
            return null;
        }
        Class<?> clsRegNs = loadMappedClass(syms, cl, MC17_REGISTRY_NAMESPACED);
        Class<?> clsRegSimple = loadMappedClass(syms, cl, MC17_REGISTRY_SIMPLE);
        Class<?> concrete = blockRegistry.getClass();
        Class<?>[] strParam = new Class<?>[] { String.class };
        Class<?>[] objParam = new Class<?>[] { Object.class };

        Method mContains = findMappedMethod(syms, clsRegNs, MC17_REGISTRY_NAMESPACED,
            "containsKey", "(Ljava/lang/String;)Z", false, strParam);
        if (mContains == null) {
            mContains = findMappedMethod(syms, concrete, MC17_REGISTRY_NAMESPACED,
                "containsKey", "(Ljava/lang/String;)Z", false, strParam);
        }

        Method mGetObject = findMappedMethod(syms, clsRegNs, MC17_REGISTRY_NAMESPACED,
            "getObject", "(Ljava/lang/String;)Ljava/lang/Object;", false, strParam);
        if (mGetObject == null) {
            mGetObject = findMappedMethod(syms, concrete, MC17_REGISTRY_NAMESPACED,
                "getObject", "(Ljava/lang/String;)Ljava/lang/Object;", false, strParam);
        }
        if (mGetObject == null) {
            mGetObject = findMappedMethod(syms, clsRegSimple, MC17_REGISTRY_SIMPLE,
                "getObject", "(Ljava/lang/Object;)Ljava/lang/Object;", false, objParam);
        }

        if (mContains != null) {
            Object present = invokeObj1(mContains, blockRegistry, normalized, diag,
                normalized, "RegistryNamespaced.containsKey");
            if (!Boolean.TRUE.equals(present)) {
                return null;
            }
            if (!fetchValue) {
                return new BlockLookupResult(true, null, -1);
            }
        } else if (mGetObject == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "1.7.10 blockRegistry exposes no mapped containsKey or getObject");
            return null;
        }

        if (mGetObject == null) {
            warn(diag, DIAG_REGISTRY_MISSING, "1.7.10 blockRegistry exposes no mapped getObject");
            return null;
        }
        Object block = invokeObj1(mGetObject, blockRegistry, normalized, diag,
            normalized, "RegistryNamespaced.getObject");
        if (block == null) {
            return null;
        }
        if (!fetchId) {
            return new BlockLookupResult(true, block, -1);
        }
        int id = resolveLegacyBlockId(syms, clsBlock, clsRegNs, blockRegistry, block, normalized, diag);
        return new BlockLookupResult(true, block, id);
    }

    private static int resolveLegacyBlockId(
        SymbolTable syms,
        Class<?> clsBlock,
        Class<?> clsRegNs,
        Object blockRegistry,
        Object block,
        String normalized,
        HostDiagRing diag
    ) {
        Class<?>[] objParam = new Class<?>[] { Object.class };
        Method mGetId = findMappedMethod(syms, clsRegNs, MC17_REGISTRY_NAMESPACED,
            "getIDForObject", "(Ljava/lang/Object;)I", false, objParam);
        if (mGetId == null) {
            mGetId = findMappedMethod(syms, blockRegistry.getClass(), MC17_REGISTRY_NAMESPACED,
                "getIDForObject", "(Ljava/lang/Object;)I", false, objParam);
        }
        if (mGetId != null) {
            Object raw = invokeObj1(mGetId, blockRegistry, block, diag,
                normalized, "RegistryNamespaced.getIDForObject");
            if (raw instanceof Number) {
                int id = ((Number) raw).intValue();
                return id >= 0 ? id : -1;
            }
        }
        Method mBlockId = findMappedMethod(syms, clsBlock, MC17_BLOCK,
            "getIdFromBlock", "(L" + MC17_BLOCK + ";)I", true, new Class<?>[] { clsBlock });
        if (mBlockId != null) {
            try {
                Object raw = mBlockId.invoke(null, block);
                if (raw instanceof Number) {
                    int id = ((Number) raw).intValue();
                    return id >= 0 ? id : -1;
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN,
                    "Block.getIdFromBlock failed for " + normalized + ": " + describeThrowable(t));
            }
        }
        return -1;
    }

    private static BlockLookupResult lookupBlockModern(
        int mcVersion,
        SymbolTable syms,
        ClassLoader cl,
        String normalized,
        HostDiagRing diag,
        boolean fetchValue,
        boolean fetchId
    ) {
        Class<?> clsBuiltIn = loadMappedClass(syms, cl, MC_BUILT_IN_REGISTRIES);
        if (clsBuiltIn == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "BuiltInRegistries class not found (mc=" + mcVersion
                    + ", mapped=" + syms.findClass(MC_BUILT_IN_REGISTRIES) + ")");
            return null;
        }
        ModernRegistryAccess access = ModernRegistryAccess.create(mcVersion, syms, cl);
        if (access.clsId == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "Identifier/ResourceLocation class not found for block lookup (mc=" + mcVersion + ")");
            return null;
        }
        Method regKeyMethod = resolveRegistryKeyMethod(syms, access.clsRegistry, access.clsResourceKey);
        Object blockRegistry = findBuiltInRegistry(
            syms, clsBuiltIn, access, regKeyMethod, "BLOCK", REG_PATH_BLOCK, diag);
        if (blockRegistry == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "BuiltInRegistries.BLOCK is unavailable (mc=" + mcVersion + ")");
            return null;
        }
        Object idObj = createModernIdentifier(syms, access.clsId, normalized, mcVersion, diag);
        if (idObj == null) {
            return null;
        }
        Class<?> concrete = blockRegistry.getClass();
        Method mContains = resolveRegistryContainsKey(syms, access, concrete, mcVersion);
        if (mContains == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "Registry.containsKey is unavailable for block lookup (mc=" + mcVersion + ")");
            return null;
        }
        Object present = invokeObj1(mContains, blockRegistry, idObj, diag,
            normalized, "Registry.containsKey");
        if (!Boolean.TRUE.equals(present)) {
            return null;
        }
        if (!fetchValue) {
            return new BlockLookupResult(true, null, -1);
        }
        Method mGet = resolveRegistryGet(syms, access, concrete);
        if (mGet == null || Optional.class.isAssignableFrom(mGet.getReturnType())) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "Registry.get/getValue is unavailable for block lookup (mc=" + mcVersion + ")");
            return null;
        }
        Object block = invokeObj1(mGet, blockRegistry, idObj, diag, normalized, "Registry.get");
        if (block == null || block instanceof Optional<?>) {
            return null;
        }
        if (!fetchId) {
            return new BlockLookupResult(true, block, -1);
        }
        int id = resolveModernBlockId(syms, cl, blockRegistry, block, normalized, diag);
        return new BlockLookupResult(true, block, id);
    }

    private static Object createModernIdentifier(
        SymbolTable syms,
        Class<?> clsId,
        String normalized,
        int mcVersion,
        HostDiagRing diag
    ) {
        String firstOwner = mcVersion >= HostAbi.MC_26_1_2 ? MC_IDENTIFIER : MC_RESOURCE_LOC;
        String secondOwner = mcVersion >= HostAbi.MC_26_1_2 ? MC_RESOURCE_LOC : MC_IDENTIFIER;
        String[] owners = { firstOwner, secondOwner };
        Class<?>[] twoStr = new Class<?>[] { String.class, String.class };
        Class<?>[] oneStr = new Class<?>[] { String.class };
        int colon = normalized.indexOf(':');
        String ns = normalized.substring(0, colon);
        String path = normalized.substring(colon + 1);

        try {
            for (int i = 0; i < owners.length; i++) {
                String owner = owners[i];
                Method m = findMappedMethod(syms, clsId, owner, "fromNamespaceAndPath",
                    "(Ljava/lang/String;Ljava/lang/String;)L" + owner + ";", true, twoStr);
                if (m != null) {
                    Object res = m.invoke(null, ns, path);
                    return clsId.isInstance(res) ? res : null;
                }
            }
            for (int i = 0; i < owners.length; i++) {
                String owner = owners[i];
                Method m = findMappedMethod(syms, clsId, owner, "tryParse",
                    "(Ljava/lang/String;)L" + owner + ";", true, oneStr);
                if (m != null) {
                    Object res = m.invoke(null, normalized);
                    return clsId.isInstance(res) ? res : null;
                }
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_COLLECT_WARN,
                "Failed building identifier for '" + normalized + "': " + describeThrowable(t));
            return null;
        }
        warn(diag, DIAG_REGISTRY_MISSING,
            "No fromNamespaceAndPath or tryParse method found on " + clsId.getName());
        return null;
    }

    private static Method resolveRegistryContainsKey(
        SymbolTable syms,
        ModernRegistryAccess access,
        Class<?> concrete,
        int mcVersion
    ) {
        String firstDesc = mcVersion >= HostAbi.MC_26_1_2
            ? "(L" + MC_IDENTIFIER + ";)Z"
            : "(L" + MC_RESOURCE_LOC + ";)Z";
        String secondDesc = mcVersion >= HostAbi.MC_26_1_2
            ? "(L" + MC_RESOURCE_LOC + ";)Z"
            : "(L" + MC_IDENTIFIER + ";)Z";
        Class<?>[] idParam = new Class<?>[] { access.clsId };
        Method m = findRegistryMethod(syms, access.clsRegistry, concrete, "containsKey", firstDesc, idParam);
        if (m != null) {
            return m;
        }
        return findRegistryMethod(syms, access.clsRegistry, concrete, "containsKey", secondDesc, idParam);
    }

    private static int resolveModernBlockId(
        SymbolTable syms,
        ClassLoader cl,
        Object blockRegistry,
        Object block,
        String normalized,
        HostDiagRing diag
    ) {
        Class<?> clsIdMap = loadMappedClass(syms, cl, MC_ID_MAP);
        Class<?>[] objParam = new Class<?>[] { Object.class };
        Method mGetId = findMappedMethod(syms, clsIdMap, MC_ID_MAP,
            "getId", "(Ljava/lang/Object;)I", false, objParam);
        if (mGetId == null) {
            mGetId = findMappedMethod(syms, blockRegistry.getClass(), MC_ID_MAP,
                "getId", "(Ljava/lang/Object;)I", false, objParam);
        }
        if (mGetId == null) {
            return -1;
        }
        Object raw = invokeObj1(mGetId, blockRegistry, block, diag, normalized, "IdMap.getId");
        if (raw instanceof Number) {
            int id = ((Number) raw).intValue();
            return id >= 0 ? id : -1;
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // Minecraft 1.21.1 & 26.1.2 (BuiltInRegistries)
    // -------------------------------------------------------------------------

    private static final class ModernRegistryAccess {
        final Class<?> clsRegistry;
        final Class<?> clsResourceKey;
        final Class<?> clsId;
        final Method rkLocation;
        final Method idNamespace;
        final Method idPath;

        ModernRegistryAccess(
            Class<?> clsRegistry,
            Class<?> clsResourceKey,
            Class<?> clsId,
            Method rkLocation,
            Method idNamespace,
            Method idPath
        ) {
            this.clsRegistry = clsRegistry;
            this.clsResourceKey = clsResourceKey;
            this.clsId = clsId;
            this.rkLocation = rkLocation;
            this.idNamespace = idNamespace;
            this.idPath = idPath;
        }

        static ModernRegistryAccess create(int mcVersion, SymbolTable syms, ClassLoader cl) {
            Class<?> clsRegistry = loadMappedClass(syms, cl, MC_REGISTRY);
            Class<?> clsResourceKey = loadMappedClass(syms, cl, MC_RESOURCE_KEY);
            Class<?> clsId = loadIdentifierClass(syms, cl, mcVersion);
            Method rkLoc = resolveResourceKeyLocation(syms, clsResourceKey, mcVersion);
            Method idNs = resolveIdPartMethod(syms, clsId, "getNamespace", mcVersion);
            Method idPath = resolveIdPartMethod(syms, clsId, "getPath", mcVersion);
            return new ModernRegistryAccess(clsRegistry, clsResourceKey, clsId, rkLoc, idNs, idPath);
        }

        String extractIdString(Object idObj, HostDiagRing diag) {
            if (idObj == null) {
                return null;
            }
            if (idObj instanceof String) {
                return normalizeResourceId((String) idObj);
            }
            if (idNamespace != null && idPath != null && idNamespace.getDeclaringClass().isInstance(idObj)) {
                try {
                    Object ns = idNamespace.invoke(idObj);
                    Object p = idPath.invoke(idObj);
                    if (ns instanceof String && p instanceof String) {
                        String nss = ((String) ns).trim();
                        String ps = ((String) p).trim();
                        if (!ps.isEmpty()) {
                            return nss.isEmpty() ? (DEFAULT_NAMESPACE + ":" + ps) : (nss + ":" + ps);
                        }
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_COLLECT_WARN, "Failed reading namespace/path from id: " + describeThrowable(t));
                }
            }
            return normalizeResourceId(idObj.toString());
        }

        String extractResourceKeyId(Object rkObj, HostDiagRing diag) {
            if (rkObj == null) {
                return null;
            }
            if (rkLocation != null && rkLocation.getDeclaringClass().isInstance(rkObj)) {
                try {
                    Object loc = rkLocation.invoke(rkObj);
                    String extracted = extractIdString(loc, diag);
                    if (extracted != null) {
                        return extracted;
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(diag, DIAG_COLLECT_WARN, "Failed reading ResourceKey location: " + describeThrowable(t));
                }
            }
            // ResourceKey.toString() is "ResourceKey[minecraft:root / minecraft:stone]".
            String s = rkObj.toString();
            int slash = s.lastIndexOf('/');
            int end = s.lastIndexOf(']');
            if (slash >= 0 && end > slash) {
                return normalizeResourceId(s.substring(slash + 1, end));
            }
            return normalizeResourceId(s);
        }

        String extractRegistryKeyPath(Object registry, Method regKeyMethod, HostDiagRing diag) {
            if (registry == null || regKeyMethod == null) {
                return null;
            }
            try {
                Object rk = regKeyMethod.invoke(registry);
                String full = extractResourceKeyId(rk, diag);
                return stripNamespace(full);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN, "Failed reading Registry.key(): " + describeThrowable(t));
                return null;
            }
        }
    }

    private static final class NamedObject {
        final String id;
        final Object value;

        NamedObject(String id, Object value) {
            this.id = id;
            this.value = value;
        }
    }

    private static final class TabWithKey {
        final String key;
        final Object tab;

        TabWithKey(String key, Object tab) {
            this.key = key;
            this.tab = tab;
        }
    }

    private static List<CatalogEntry> collectModern(
        int mcVersion,
        SymbolTable syms,
        ClassLoader cl,
        HostDiagRing diag
    ) {
        Class<?> clsBuiltIn = loadMappedClass(syms, cl, MC_BUILT_IN_REGISTRIES);
        if (clsBuiltIn == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "BuiltInRegistries class not found (mc=" + mcVersion
                    + ", mapped=" + syms.findClass(MC_BUILT_IN_REGISTRIES) + ")");
            return Collections.emptyList();
        }

        ModernRegistryAccess access = ModernRegistryAccess.create(mcVersion, syms, cl);
        Method regKeyMethod = resolveRegistryKeyMethod(syms, access.clsRegistry, access.clsResourceKey);

        Object itemRegistry = findBuiltInRegistry(
            syms, clsBuiltIn, access, regKeyMethod, "ITEM", REG_PATH_ITEM, diag);
        Object fluidRegistry = findBuiltInRegistry(
            syms, clsBuiltIn, access, regKeyMethod, "FLUID", REG_PATH_FLUID, diag);

        if (itemRegistry == null && fluidRegistry == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "BuiltInRegistries.ITEM and FLUID are both unavailable (mc=" + mcVersion + ")");
            return Collections.emptyList();
        }
        if (itemRegistry == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "BuiltInRegistries.ITEM is unavailable (mc=" + mcVersion + ")");
        }
        if (fluidRegistry == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "BuiltInRegistries.FLUID is unavailable (mc=" + mcVersion + ")");
        }

        Class<?> clsItem = loadMappedClass(syms, cl, MC_ITEM);
        Class<?> clsItemLike = loadMappedClass(syms, cl, MC_ITEM_LIKE);
        Class<?> clsStack = loadMappedClass(syms, cl, MC_ITEM_STACK);
        Class<?> clsFluid = loadMappedClass(syms, cl, MC_FLUID);
        Class<?> clsComponent = loadMappedClass(syms, cl, MC_COMPONENT);

        Method mComponentGetString = resolveComponentGetString(syms, cl, clsComponent);
        Method mItemDefaultStack = findMappedMethod(
            syms, clsItem, MC_ITEM, "getDefaultInstance", "()L" + MC_ITEM_STACK + ";", false, NO_PARAMS);
        Constructor<?> stackCtor = findModernStackCtor(clsStack, clsItemLike, clsItem);
        Method mItemDefaultMaxStack = findMappedMethod(
            syms, clsItem, MC_ITEM, "getDefaultMaxStackSize", "()I", false, NO_PARAMS);
        Method mItemMaxStackFallback = findMappedMethod(
            syms, clsItem, MC_ITEM, "getMaxStackSize", "()I", false, NO_PARAMS);
        Method mStackMaxStack = findMappedMethod(
            syms, clsStack, MC_ITEM_STACK, "getMaxStackSize", "()I", false, NO_PARAMS);
        Method mItemMaxDamage = findMappedMethod(
            syms, clsItem, MC_ITEM, "getMaxDamage", "()I", false, NO_PARAMS);
        Method mStackMaxDamage = findMappedMethod(
            syms, clsStack, MC_ITEM_STACK, "getMaxDamage", "()I", false, NO_PARAMS);
        Method mItemGetDescription = findMappedMethod(
            syms, clsItem, MC_ITEM, "getDescription", "()L" + MC_COMPONENT + ";", false, NO_PARAMS);
        Method mItemGetName0 = findMappedMethod(
            syms, clsItem, MC_ITEM, "getName", "()L" + MC_COMPONENT + ";", false, NO_PARAMS);
        Method mItemGetName1 = clsStack == null ? null : findMappedMethod(
            syms, clsItem, MC_ITEM, "getName", "(L" + MC_ITEM_STACK + ";)L" + MC_COMPONENT + ";",
            false, new Class<?>[] { clsStack });
        Method mStackHoverName = findMappedMethod(
            syms, clsStack, MC_ITEM_STACK, "getHoverName", "()L" + MC_COMPONENT + ";", false, NO_PARAMS);
        Method mFluidGetDescription = findMappedMethod(
            syms, clsFluid, MC_FLUID, "getDescription", "()L" + MC_COMPONENT + ";", false, NO_PARAMS);

        IdentityHashMap<Object, String> itemToTab = buildModernItemTabMap(
            syms, cl, clsBuiltIn, access, regKeyMethod, clsItem, clsStack, diag);

        Map<EntryKey, CatalogEntry> dedup = new LinkedHashMap<EntryKey, CatalogEntry>();
        int itemCount = 0;
        int fluidCount = 0;

        if (itemRegistry != null) {
            List<NamedObject> items = readModernRegistry(syms, itemRegistry, access, diag, "ITEM", true);
            for (int i = 0; i < items.size(); i++) {
                NamedObject pair = items.get(i);
                if (isSkippedId(pair.id)) {
                    continue;
                }
                EntryKey key = new EntryKey(KIND_ITEM, pair.id);
                if (dedup.containsKey(key)) {
                    continue;
                }
                Object item = pair.value;
                Object defaultStack = null;
                boolean stackAttempted = false;

                Integer maxStackObj = invokeInt0(mItemDefaultMaxStack, item, diag, pair.id, "getDefaultMaxStackSize");
                if (maxStackObj == null || maxStackObj.intValue() <= 0) {
                    maxStackObj = invokeInt0(mItemMaxStackFallback, item, diag, pair.id, "getMaxStackSize");
                }
                if ((maxStackObj == null || maxStackObj.intValue() <= 0) && mStackMaxStack != null && item != null) {
                    defaultStack = createModernStack(mItemDefaultStack, stackCtor, item, diag, pair.id);
                    stackAttempted = true;
                    maxStackObj = invokeInt0(mStackMaxStack, defaultStack, diag, pair.id, "ItemStack.getMaxStackSize");
                }
                int maxStack = clampItemMaxStack(maxStackObj);

                Integer maxDamageObj = invokeInt0(mItemMaxDamage, item, diag, pair.id, "getMaxDamage");
                if (maxDamageObj == null && mStackMaxDamage != null && item != null) {
                    if (!stackAttempted) {
                        defaultStack = createModernStack(mItemDefaultStack, stackCtor, item, diag, pair.id);
                        stackAttempted = true;
                    }
                    maxDamageObj = invokeInt0(mStackMaxDamage, defaultStack, diag, pair.id, "ItemStack.getMaxDamage");
                }
                int maxDamage = clampMaxDamage(maxDamageObj);

                String displayName = resolveComponentText(
                    invokeObj0(mItemGetDescription, item, diag, pair.id, "getDescription"),
                    mComponentGetString, syms, cl, diag);
                if (displayName == null) {
                    displayName = resolveComponentText(
                        invokeObj0(mItemGetName0, item, diag, pair.id, "getName"),
                        mComponentGetString, syms, cl, diag);
                }
                if (displayName == null && (mItemGetName1 != null || mStackHoverName != null) && item != null) {
                    if (!stackAttempted) {
                        defaultStack = createModernStack(mItemDefaultStack, stackCtor, item, diag, pair.id);
                    }
                    if (defaultStack != null) {
                        if (mItemGetName1 != null) {
                            displayName = resolveComponentText(
                                invokeObj1(mItemGetName1, item, defaultStack, diag, pair.id, "getName(ItemStack)"),
                                mComponentGetString, syms, cl, diag);
                        }
                        if (displayName == null && mStackHoverName != null) {
                            displayName = resolveComponentText(
                                invokeObj0(mStackHoverName, defaultStack, diag, pair.id, "getHoverName"),
                                mComponentGetString, syms, cl, diag);
                        }
                    }
                }
                if (displayName == null) {
                    displayName = formatDisplayName(pair.id);
                }

                String tabId = item != null ? itemToTab.get(item) : null;
                dedup.put(key, new CatalogEntry(KIND_ITEM, maxStack, maxDamage, pair.id, displayName, tabId));
                itemCount++;
            }
        }

        if (fluidRegistry != null) {
            List<NamedObject> fluids = readModernRegistry(syms, fluidRegistry, access, diag, "FLUID", true);
            for (int i = 0; i < fluids.size(); i++) {
                NamedObject pair = fluids.get(i);
                if (isSkippedId(pair.id)) {
                    continue;
                }
                EntryKey key = new EntryKey(KIND_FLUID, pair.id);
                if (dedup.containsKey(key)) {
                    continue;
                }
                String displayName = resolveComponentText(
                    invokeObj0(mFluidGetDescription, pair.value, diag, pair.id, "Fluid.getDescription"),
                    mComponentGetString, syms, cl, diag);
                if (displayName == null) {
                    displayName = formatDisplayName(pair.id);
                }
                dedup.put(key, new CatalogEntry(KIND_FLUID, DEFAULT_FLUID_MAX_STACK, 0, pair.id, displayName, ""));
                fluidCount++;
            }
        }

        List<CatalogEntry> result = new ArrayList<CatalogEntry>(dedup.values());
        Collections.sort(result);
        info(diag, DIAG_COLLECTED,
            "Collected " + result.size() + " catalog entries (" + itemCount + " items, "
                + fluidCount + " fluids, mc=" + mcVersion + ")");
        return Collections.unmodifiableList(result);
    }

    private static Object findBuiltInRegistry(
        SymbolTable syms,
        Class<?> clsBuiltIn,
        ModernRegistryAccess access,
        Method regKeyMethod,
        String fieldName,
        String expectedPath,
        HostDiagRing diag
    ) {
        Object direct = readMappedStaticField(syms, clsBuiltIn, MC_BUILT_IN_REGISTRIES, fieldName, diag);
        if (direct != null) {
            return direct;
        }
        if (access.clsRegistry == null || regKeyMethod == null) {
            return null;
        }
        Field[] fields = clsBuiltIn.getDeclaredFields();
        for (int i = 0; i < fields.length; i++) {
            Field f = fields[i];
            if (!Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (!access.clsRegistry.isAssignableFrom(f.getType())) {
                continue;
            }
            try {
                tryMakeAccessible(f, diag);
                Object candidate = f.get(null);
                if (candidate == null) {
                    continue;
                }
                String path = access.extractRegistryKeyPath(candidate, regKeyMethod, diag);
                if (expectedPath.equals(path)) {
                    return candidate;
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN,
                    "Failed inspecting BuiltInRegistries field " + f.getName() + ": " + describeThrowable(t));
            }
        }
        return null;
    }

    private static List<NamedObject> readModernRegistry(
        SymbolTable syms,
        Object registry,
        ModernRegistryAccess access,
        HostDiagRing diag,
        String label,
        boolean required
    ) {
        Class<?> concrete = registry.getClass();

        // 1. Prefer Registry.entrySet() when mapped (single pass, no per-key lookup).
        Method mEntrySet = findRegistryMethod(syms, access.clsRegistry, concrete, "entrySet", "()Ljava/util/Set;", NO_PARAMS);
        if (mEntrySet != null) {
            try {
                Object res = mEntrySet.invoke(registry);
                if (res instanceof Iterable<?>) {
                    List<NamedObject> out = new ArrayList<NamedObject>();
                    for (Object raw : (Iterable<?>) res) {
                        if (raw instanceof Map.Entry<?, ?>) {
                            Map.Entry<?, ?> e = (Map.Entry<?, ?>) raw;
                            Object k = e.getKey();
                            String id = (k != null && ((access.clsResourceKey != null && access.clsResourceKey.isInstance(k))
                                || k.toString().startsWith("ResourceKey[")))
                                ? access.extractResourceKeyId(k, diag)
                                : access.extractIdString(k, diag);
                            if (id != null && !id.isEmpty()) {
                                out.add(new NamedObject(id, e.getValue()));
                            }
                        }
                    }
                    return out;
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN,
                    "BuiltInRegistries." + label + ".entrySet() failed: " + describeThrowable(t));
            }
        }

        // 2. Registry.keySet() + Registry.get(id) / getValue(id).
        Method mKeySet = findRegistryMethod(syms, access.clsRegistry, concrete, "keySet", "()Ljava/util/Set;", NO_PARAMS);
        Method mGet = resolveRegistryGet(syms, access, concrete);
        if (mKeySet != null && mGet != null) {
            try {
                Object res = mKeySet.invoke(registry);
                if (res instanceof Iterable<?>) {
                    List<NamedObject> out = new ArrayList<NamedObject>();
                    for (Object rawKey : (Iterable<?>) res) {
                        if (rawKey == null) {
                            continue;
                        }
                        String id = access.extractIdString(rawKey, diag);
                        if (id == null || id.isEmpty()) {
                            continue;
                        }
                        Object val = null;
                        try {
                            val = mGet.invoke(registry, rawKey);
                            if (val instanceof Optional<?>) {
                                Optional<?> opt = (Optional<?>) val;
                                val = opt.isPresent() ? opt.get() : null;
                            }
                        } catch (Throwable t) {
                            rethrowIfFatal(t);
                            warn(diag, DIAG_COLLECT_WARN,
                                "BuiltInRegistries." + label + " lookup failed for " + id + ": " + describeThrowable(t));
                        }
                        out.add(new NamedObject(id, val));
                    }
                    return out;
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN,
                    "BuiltInRegistries." + label + ".keySet() failed: " + describeThrowable(t));
            }
        }

        // 3. Fallback: Registry extends IdMap extends Iterable, paired with Registry.getKey(value).
        Method mGetKey = resolveRegistryGetKey(syms, access, concrete);
        if (registry instanceof Iterable<?> && mGetKey != null) {
            List<NamedObject> out = new ArrayList<NamedObject>();
            try {
                for (Object val : (Iterable<?>) registry) {
                    if (val == null) {
                        continue;
                    }
                    try {
                        Object rawKey = mGetKey.invoke(registry, val);
                        String id = access.extractIdString(rawKey, diag);
                        if (id != null && !id.isEmpty()) {
                            out.add(new NamedObject(id, val));
                        }
                    } catch (Throwable t) {
                        rethrowIfFatal(t);
                        warn(diag, DIAG_COLLECT_WARN,
                            "BuiltInRegistries." + label + ".getKey() failed: " + describeThrowable(t));
                    }
                }
                return out;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN,
                    "Iterating BuiltInRegistries." + label + " failed: " + describeThrowable(t));
            }
        }

        warn(diag, required ? DIAG_REGISTRY_MISSING : DIAG_COLLECT_WARN,
            "BuiltInRegistries." + label + " exposes no usable entrySet, keySet+get, or Iterable+getKey");
        return Collections.emptyList();
    }

    private static IdentityHashMap<Object, String> buildModernItemTabMap(
        SymbolTable syms,
        ClassLoader cl,
        Class<?> clsBuiltIn,
        ModernRegistryAccess access,
        Method regKeyMethod,
        Class<?> clsItem,
        Class<?> clsStack,
        HostDiagRing diag
    ) {
        IdentityHashMap<Object, String> out = new IdentityHashMap<Object, String>();
        Class<?> clsTab = loadMappedClass(syms, cl, MC_CREATIVE_MODE_TAB);
        if (clsTab == null) {
            return out;
        }
        Object tabRegistry = findBuiltInRegistry(
            syms, clsBuiltIn, access, regKeyMethod, "CREATIVE_MODE_TAB", REG_PATH_CREATIVE_TAB, diag);

        List<TabWithKey> regularTabs = new ArrayList<TabWithKey>();
        List<TabWithKey> opTabs = new ArrayList<TabWithKey>();
        IdentityHashMap<Object, Boolean> seenTabs = new IdentityHashMap<Object, Boolean>();

        if (tabRegistry != null) {
            List<NamedObject> tabs = readModernRegistry(syms, tabRegistry, access, diag, "CREATIVE_MODE_TAB", false);
            for (int i = 0; i < tabs.size(); i++) {
                NamedObject pair = tabs.get(i);
                if (pair.value == null || seenTabs.put(pair.value, Boolean.TRUE) != null) {
                    continue;
                }
                addClassifiedTab(pair.id, pair.value, regularTabs, opTabs);
            }
        }

        if (regularTabs.isEmpty() && opTabs.isEmpty()) {
            return out;
        }

        Comparator<TabWithKey> byKey = new Comparator<TabWithKey>() {
            @Override
            public int compare(TabWithKey a, TabWithKey b) {
                return a.key.compareTo(b.key);
            }
        };
        Collections.sort(regularTabs, byKey);
        Collections.sort(opTabs, byKey);

        Method mGetDisplayItems = findMappedMethod(
            syms, clsTab, MC_CREATIVE_MODE_TAB, "getDisplayItems", "()Ljava/util/Collection;", false, NO_PARAMS);
        Field fDisplayItems = findMappedField(syms, clsTab, MC_CREATIVE_MODE_TAB, "displayItems", false);
        Field fDisplaySearch = findMappedField(syms, clsTab, MC_CREATIVE_MODE_TAB, "displayItemsSearchTab", false);
        if (mGetDisplayItems == null && fDisplayItems == null) {
            fDisplayItems = findUniqueInstanceFieldByType(clsTab, Collection.class);
        }
        Method mStackGetItem = findMappedMethod(
            syms, clsStack, MC_ITEM_STACK, "getItem", "()L" + MC_ITEM + ";", false, NO_PARAMS);
        if (mStackGetItem == null && clsStack != null && clsItem != null) {
            mStackGetItem = findUniqueMethodBySig(clsStack, false, clsItem, NO_PARAMS);
        }

        indexTabList(regularTabs, mGetDisplayItems, fDisplayItems, fDisplaySearch, clsItem, clsStack, mStackGetItem, out, diag);
        indexTabList(opTabs, mGetDisplayItems, fDisplayItems, fDisplaySearch, clsItem, clsStack, mStackGetItem, out, diag);
        return out;
    }

    private static void addClassifiedTab(
        String rawKey,
        Object tab,
        List<TabWithKey> regularTabs,
        List<TabWithKey> opTabs
    ) {
        String key = normalizeResourceId(rawKey);
        if (key == null || key.isEmpty()) {
            return;
        }
        String path = stripNamespace(key);
        if (TAB_SEARCH.equals(path) || TAB_HOTBAR.equals(path) || TAB_INVENTORY.equals(path)) {
            return;
        }
        if (TAB_OP_BLOCKS.equals(path)) {
            opTabs.add(new TabWithKey(key, tab));
        } else {
            regularTabs.add(new TabWithKey(key, tab));
        }
    }

    private static void indexTabList(
        List<TabWithKey> tabs,
        Method mGetDisplayItems,
        Field fDisplayItems,
        Field fDisplaySearch,
        Class<?> clsItem,
        Class<?> clsStack,
        Method mStackGetItem,
        IdentityHashMap<Object, String> out,
        HostDiagRing diag
    ) {
        for (int i = 0; i < tabs.size(); i++) {
            TabWithKey entry = tabs.get(i);
            Object itemsObj = null;
            if (mGetDisplayItems != null && mGetDisplayItems.getDeclaringClass().isInstance(entry.tab)) {
                itemsObj = invokeObj0(mGetDisplayItems, entry.tab, diag, entry.key, "getDisplayItems");
            }
            if (itemsObj == null && fDisplayItems != null) {
                itemsObj = readInstanceField(fDisplayItems, entry.tab, diag, entry.key);
            }
            if ((!(itemsObj instanceof Collection<?>) || ((Collection<?>) itemsObj).isEmpty()) && fDisplaySearch != null) {
                Object alt = readInstanceField(fDisplaySearch, entry.tab, diag, entry.key);
                if (alt instanceof Collection<?> && !((Collection<?>) alt).isEmpty()) {
                    itemsObj = alt;
                }
            }
            if (!(itemsObj instanceof Iterable<?>)) {
                continue;
            }
            try {
                for (Object elem : (Iterable<?>) itemsObj) {
                    if (elem == null) {
                        continue;
                    }
                    Object item = null;
                    if (clsItem != null && clsItem.isInstance(elem)) {
                        item = elem;
                    } else if (mStackGetItem != null && (clsStack == null || clsStack.isInstance(elem))) {
                        item = invokeObj0(mStackGetItem, elem, diag, entry.key, "ItemStack.getItem");
                    }
                    if (item != null && !out.containsKey(item)) {
                        out.put(item, entry.key);
                    }
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN,
                    "Failed iterating creative tab " + entry.key + ": " + describeThrowable(t));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Minecraft 1.7.10 (vanilla Item.itemRegistry + water/lava only)
    // -------------------------------------------------------------------------

    private static List<CatalogEntry> collectLegacy17(
        int mcVersion,
        SymbolTable syms,
        ClassLoader cl,
        HostDiagRing diag
    ) {
        Class<?> clsItem = loadMappedClass(syms, cl, MC17_ITEM);
        if (clsItem == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "1.7.10 Item class not found (mc=" + mcVersion
                    + ", mapped=" + syms.findClass(MC17_ITEM) + ")");
            return Collections.emptyList();
        }
        Object itemRegistry = readMappedStaticField(syms, clsItem, MC17_ITEM, "itemRegistry", diag);
        if (itemRegistry == null) {
            warn(diag, DIAG_REGISTRY_MISSING, "1.7.10 Item.itemRegistry is unavailable (mc=" + mcVersion + ")");
            return Collections.emptyList();
        }

        Class<?> clsRegNs = loadMappedClass(syms, cl, MC17_REGISTRY_NAMESPACED);
        Class<?> clsRegSimple = loadMappedClass(syms, cl, MC17_REGISTRY_SIMPLE);
        List<NamedObject> rawItems = readLegacy17Registry(syms, itemRegistry, clsRegNs, clsRegSimple, diag);
        if (rawItems == null) {
            warn(diag, DIAG_REGISTRY_MISSING,
                "1.7.10 Item.itemRegistry exposes no usable getKeys+getObject or Iterable+getNameForObject");
            return Collections.emptyList();
        }

        Class<?> clsStack = loadMappedClass(syms, cl, MC17_ITEM_STACK);
        Class<?> clsTabs = loadMappedClass(syms, cl, MC17_CREATIVE_TABS);

        Constructor<?> stackCtor = findLegacyStackCtor(clsStack, clsItem);
        Method mItemStackLimit = findMappedMethod(syms, clsItem, MC17_ITEM, "getItemStackLimit", "()I", false, NO_PARAMS);
        Method mStackMaxStack = findMappedMethod(syms, clsStack, MC17_ITEM_STACK, "getMaxStackSize", "()I", false, NO_PARAMS);
        Method mItemMaxDamage = findMappedMethod(syms, clsItem, MC17_ITEM, "getMaxDamage", "()I", false, NO_PARAMS);
        Method mStackMaxDamage = findMappedMethod(syms, clsStack, MC17_ITEM_STACK, "getMaxDamage", "()I", false, NO_PARAMS);
        Method mItemDisplayName = clsStack == null ? null : findMappedMethod(
            syms, clsItem, MC17_ITEM, "getItemStackDisplayName",
            "(L" + MC17_ITEM_STACK + ";)Ljava/lang/String;", false, new Class<?>[] { clsStack });
        Method mStackDisplayName = findMappedMethod(
            syms, clsStack, MC17_ITEM_STACK, "getDisplayName", "()Ljava/lang/String;", false, NO_PARAMS);
        Method mItemGetTab = findMappedMethod(
            syms, clsItem, MC17_ITEM, "getCreativeTab", "()L" + MC17_CREATIVE_TABS + ";", false, NO_PARAMS);
        if (mItemGetTab == null && clsTabs != null) {
            mItemGetTab = findUniqueMethodBySig(clsItem, false, clsTabs, NO_PARAMS);
        }
        Method mTabGetLabel = findMappedMethod(
            syms, clsTabs, MC17_CREATIVE_TABS, "getTabLabel", "()Ljava/lang/String;", false, NO_PARAMS);
        Field fTabLabel = findMappedField(syms, clsTabs, MC17_CREATIVE_TABS, "tabLabel", false);
        IdentityHashMap<Object, String> knownLegacyTabs = loadKnownLegacyTabs(syms, clsTabs, diag);

        Map<EntryKey, CatalogEntry> dedup = new LinkedHashMap<EntryKey, CatalogEntry>();
        int itemCount = 0;

        for (int i = 0; i < rawItems.size(); i++) {
            NamedObject pair = rawItems.get(i);
            if (isSkippedId(pair.id)) {
                continue;
            }
            EntryKey key = new EntryKey(KIND_ITEM, pair.id);
            if (dedup.containsKey(key)) {
                continue;
            }
            Object item = pair.value;
            Object defaultStack = null;
            boolean stackAttempted = false;

            Integer maxStackObj = invokeInt0(mItemStackLimit, item, diag, pair.id, "getItemStackLimit");
            if ((maxStackObj == null || maxStackObj.intValue() <= 0) && mStackMaxStack != null && item != null) {
                defaultStack = createLegacyStack(stackCtor, item, diag, pair.id);
                stackAttempted = true;
                maxStackObj = invokeInt0(mStackMaxStack, defaultStack, diag, pair.id, "ItemStack.getMaxStackSize");
            }
            int maxStack = clampItemMaxStack(maxStackObj);

            Integer maxDamageObj = invokeInt0(mItemMaxDamage, item, diag, pair.id, "getMaxDamage");
            if (maxDamageObj == null && mStackMaxDamage != null && item != null) {
                if (!stackAttempted) {
                    defaultStack = createLegacyStack(stackCtor, item, diag, pair.id);
                    stackAttempted = true;
                }
                maxDamageObj = invokeInt0(mStackMaxDamage, defaultStack, diag, pair.id, "ItemStack.getMaxDamage");
            }
            int maxDamage = clampMaxDamage(maxDamageObj);

            String displayName = null;
            if ((mItemDisplayName != null || mStackDisplayName != null) && item != null) {
                if (!stackAttempted) {
                    defaultStack = createLegacyStack(stackCtor, item, diag, pair.id);
                }
                if (defaultStack != null) {
                    if (mItemDisplayName != null) {
                        displayName = nonBlankString(
                            invokeObj1(mItemDisplayName, item, defaultStack, diag, pair.id, "getItemStackDisplayName"));
                    }
                    if (displayName == null && mStackDisplayName != null) {
                        displayName = nonBlankString(
                            invokeObj0(mStackDisplayName, defaultStack, diag, pair.id, "ItemStack.getDisplayName"));
                    }
                }
            }
            if (displayName == null) {
                displayName = formatDisplayName(pair.id);
            }

            String tabId = resolveLegacyTabId(
                item, mItemGetTab, mTabGetLabel, fTabLabel, knownLegacyTabs, diag, pair.id);
            dedup.put(key, new CatalogEntry(KIND_ITEM, maxStack, maxDamage, pair.id, displayName, tabId));
            itemCount++;
        }

        // Standalone vanilla 1.7.10 has no Forge FluidRegistry; register water and lava only.
        int fluidCount = 0;
        EntryKey waterKey = new EntryKey(KIND_FLUID, ID_WATER);
        if (!dedup.containsKey(waterKey)) {
            dedup.put(waterKey, new CatalogEntry(KIND_FLUID, DEFAULT_FLUID_MAX_STACK, 0, ID_WATER, "Water", ""));
            fluidCount++;
        }
        EntryKey lavaKey = new EntryKey(KIND_FLUID, ID_LAVA);
        if (!dedup.containsKey(lavaKey)) {
            dedup.put(lavaKey, new CatalogEntry(KIND_FLUID, DEFAULT_FLUID_MAX_STACK, 0, ID_LAVA, "Lava", ""));
            fluidCount++;
        }

        List<CatalogEntry> result = new ArrayList<CatalogEntry>(dedup.values());
        Collections.sort(result);
        info(diag, DIAG_COLLECTED,
            "Collected " + result.size() + " catalog entries (" + itemCount + " items, "
                + fluidCount + " fluids, mc=" + mcVersion + ")");
        return Collections.unmodifiableList(result);
    }

    private static List<NamedObject> readLegacy17Registry(
        SymbolTable syms,
        Object registry,
        Class<?> clsRegNs,
        Class<?> clsRegSimple,
        HostDiagRing diag
    ) {
        Class<?> concrete = registry.getClass();
        Method mGetKeys = findMappedMethod(syms, clsRegSimple, MC17_REGISTRY_SIMPLE, "getKeys", "()Ljava/util/Set;", false, NO_PARAMS);
        if (mGetKeys == null) {
            mGetKeys = findMappedMethod(syms, clsRegNs, MC17_REGISTRY_NAMESPACED, "getKeys", "()Ljava/util/Set;", false, NO_PARAMS);
        }
        if (mGetKeys == null) {
            mGetKeys = findMappedMethod(syms, concrete, MC17_REGISTRY_SIMPLE, "getKeys", "()Ljava/util/Set;", false, NO_PARAMS);
        }
        if (mGetKeys == null) {
            mGetKeys = findMappedMethod(syms, concrete, MC17_REGISTRY_NAMESPACED, "getKeys", "()Ljava/util/Set;", false, NO_PARAMS);
        }

        Method mGetObject = findMappedMethod(
            syms, clsRegNs, MC17_REGISTRY_NAMESPACED, "getObject",
            "(Ljava/lang/String;)Ljava/lang/Object;", false, new Class<?>[] { String.class });
        if (mGetObject == null) {
            mGetObject = findMappedMethod(
                syms, concrete, MC17_REGISTRY_NAMESPACED, "getObject",
                "(Ljava/lang/String;)Ljava/lang/Object;", false, new Class<?>[] { String.class });
        }
        if (mGetObject == null) {
            mGetObject = findMappedMethod(
                syms, clsRegSimple, MC17_REGISTRY_SIMPLE, "getObject",
                "(Ljava/lang/Object;)Ljava/lang/Object;", false, new Class<?>[] { Object.class });
        }
        if (mGetObject == null) {
            mGetObject = findMappedMethod(
                syms, concrete, MC17_REGISTRY_NAMESPACED, "getObject",
                "(Ljava/lang/Object;)Ljava/lang/Object;", false, new Class<?>[] { Object.class });
        }

        if (mGetKeys != null && mGetObject != null) {
            try {
                Object keysObj = mGetKeys.invoke(registry);
                if (keysObj instanceof Set<?> || keysObj instanceof Iterable<?>) {
                    List<NamedObject> out = new ArrayList<NamedObject>();
                    for (Object rawKey : (Iterable<?>) keysObj) {
                        if (rawKey == null) {
                            continue;
                        }
                        String id = normalizeResourceId(rawKey.toString());
                        if (id == null || id.isEmpty()) {
                            continue;
                        }
                        Object arg = mGetObject.getParameterTypes()[0] == String.class ? rawKey.toString() : rawKey;
                        Object val = invokeObj1(mGetObject, registry, arg, diag, id, "RegistryNamespaced.getObject");
                        out.add(new NamedObject(id, val));
                    }
                    return out;
                }
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN, "1.7.10 itemRegistry.getKeys() failed: " + describeThrowable(t));
            }
        }

        Method mGetName = findMappedMethod(
            syms, clsRegNs, MC17_REGISTRY_NAMESPACED, "getNameForObject",
            "(Ljava/lang/Object;)Ljava/lang/String;", false, new Class<?>[] { Object.class });
        if (mGetName == null) {
            mGetName = findMappedMethod(
                syms, concrete, MC17_REGISTRY_NAMESPACED, "getNameForObject",
                "(Ljava/lang/Object;)Ljava/lang/String;", false, new Class<?>[] { Object.class });
        }
        if (registry instanceof Iterable<?> && mGetName != null) {
            List<NamedObject> out = new ArrayList<NamedObject>();
            try {
                for (Object item : (Iterable<?>) registry) {
                    if (item == null) {
                        continue;
                    }
                    Object rawName = invokeObj1(
                        mGetName, registry, item, diag, item.getClass().getName(), "getNameForObject");
                    if (rawName != null) {
                        String id = normalizeResourceId(rawName.toString());
                        if (id != null && !id.isEmpty()) {
                            out.add(new NamedObject(id, item));
                        }
                    }
                }
                return out;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(diag, DIAG_COLLECT_WARN, "Iterating 1.7.10 itemRegistry failed: " + describeThrowable(t));
            }
        }
        return null;
    }

    private static IdentityHashMap<Object, String> loadKnownLegacyTabs(
        SymbolTable syms,
        Class<?> clsTabs,
        HostDiagRing diag
    ) {
        IdentityHashMap<Object, String> map = new IdentityHashMap<Object, String>();
        if (clsTabs == null) {
            return map;
        }
        for (int i = 0; i < LEGACY_TAB_FIELDS.length; i++) {
            String fieldName = LEGACY_TAB_FIELDS[i][0];
            String label = LEGACY_TAB_FIELDS[i][1];
            Object tab = readMappedStaticField(syms, clsTabs, MC17_CREATIVE_TABS, fieldName, diag);
            if (tab != null && !map.containsKey(tab)) {
                map.put(tab, DEFAULT_NAMESPACE + ":" + label);
            }
        }
        return map;
    }

    private static String resolveLegacyTabId(
        Object item,
        Method mItemGetTab,
        Method mTabGetLabel,
        Field fTabLabel,
        IdentityHashMap<Object, String> knownLegacyTabs,
        HostDiagRing diag,
        String itemId
    ) {
        Object tab = invokeObj0(mItemGetTab, item, diag, itemId, "getCreativeTab");
        if (tab == null) {
            return "";
        }
        String label = nonBlankString(invokeObj0(mTabGetLabel, tab, diag, itemId, "getTabLabel"));
        if (label == null && fTabLabel != null) {
            label = nonBlankString(readInstanceField(fTabLabel, tab, diag, itemId));
        }
        if (label != null) {
            String path = stripNamespace(label);
            if (TAB_SEARCH.equals(path) || TAB_INVENTORY.equals(path) || TAB_HOTBAR.equals(path)) {
                return "";
            }
            String norm = normalizeResourceId(label);
            return norm == null ? "" : norm;
        }
        String known = knownLegacyTabs.get(tab);
        return known == null ? "" : known;
    }

    // -------------------------------------------------------------------------
    // SymbolTable & Reflection Helpers (zero hardcoded obfuscated literals)
    // -------------------------------------------------------------------------

    private static ClassLoader resolveClassLoader(ClassLoader loader) {
        if (loader != null) {
            return loader;
        }
        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        return ctx != null ? ctx : VanillaRegistryCatalog.class.getClassLoader();
    }

    private static Class<?> loadIdentifierClass(SymbolTable syms, ClassLoader cl, int mcVersion) {
        if (mcVersion >= HostAbi.MC_26_1_2) {
            Class<?> c = loadMappedClass(syms, cl, MC_IDENTIFIER);
            return c != null ? c : loadMappedClass(syms, cl, MC_RESOURCE_LOC);
        }
        Class<?> c = loadMappedClass(syms, cl, MC_RESOURCE_LOC);
        return c != null ? c : loadMappedClass(syms, cl, MC_IDENTIFIER);
    }

    private static Method resolveResourceKeyLocation(SymbolTable syms, Class<?> clsResourceKey, int mcVersion) {
        if (clsResourceKey == null) {
            return null;
        }
        if (mcVersion >= HostAbi.MC_26_1_2) {
            Method m = findMappedMethod(syms, clsResourceKey, MC_RESOURCE_KEY, "identifier",
                "()L" + MC_IDENTIFIER + ";", false, NO_PARAMS);
            if (m != null) {
                return m;
            }
        }
        Method m = findMappedMethod(syms, clsResourceKey, MC_RESOURCE_KEY, "location",
            "()L" + MC_RESOURCE_LOC + ";", false, NO_PARAMS);
        if (m != null) {
            return m;
        }
        return findMappedMethod(syms, clsResourceKey, MC_RESOURCE_KEY, "identifier",
            "()L" + MC_IDENTIFIER + ";", false, NO_PARAMS);
    }

    private static Method resolveIdPartMethod(SymbolTable syms, Class<?> clsId, String name, int mcVersion) {
        if (clsId == null) {
            return null;
        }
        String firstOwner = mcVersion >= HostAbi.MC_26_1_2 ? MC_IDENTIFIER : MC_RESOURCE_LOC;
        String secondOwner = mcVersion >= HostAbi.MC_26_1_2 ? MC_RESOURCE_LOC : MC_IDENTIFIER;
        Method m = findMappedMethod(syms, clsId, firstOwner, name, "()Ljava/lang/String;", false, NO_PARAMS);
        if (m != null) {
            return m;
        }
        return findMappedMethod(syms, clsId, secondOwner, name, "()Ljava/lang/String;", false, NO_PARAMS);
    }

    private static Method resolveRegistryKeyMethod(
        SymbolTable syms,
        Class<?> clsRegistry,
        Class<?> clsResourceKey
    ) {
        if (clsRegistry == null || clsResourceKey == null) {
            return null;
        }
        Method m = findMappedMethod(syms, clsRegistry, MC_REGISTRY, "key",
            "()L" + MC_RESOURCE_KEY + ";", false, NO_PARAMS);
        if (m == null) {
            m = findUniqueMethodBySig(clsRegistry, false, clsResourceKey, NO_PARAMS);
        }
        return m;
    }

    private static Method resolveRegistryGet(SymbolTable syms, ModernRegistryAccess access, Class<?> concrete) {
        String[] names = { "getValue", "get" };
        String[] idDescs = {
            "(L" + MC_IDENTIFIER + ";)Ljava/lang/Object;",
            "(L" + MC_RESOURCE_LOC + ";)Ljava/lang/Object;"
        };
        if (access.clsId != null) {
            Class<?>[] idParam = new Class<?>[] { access.clsId };
            for (int ni = 0; ni < names.length; ni++) {
                for (int di = 0; di < idDescs.length; di++) {
                    Method m = findRegistryMethod(syms, access.clsRegistry, concrete, names[ni], idDescs[di], idParam);
                    if (m != null) {
                        return m;
                    }
                }
            }
        }
        Class<?>[] objParam = new Class<?>[] { Object.class };
        for (int ni = 0; ni < names.length; ni++) {
            for (int di = 0; di < idDescs.length; di++) {
                Method m = findRegistryMethod(syms, access.clsRegistry, concrete, names[ni], idDescs[di], objParam);
                if (m != null) {
                    return m;
                }
            }
            Method m = findRegistryMethod(syms, access.clsRegistry, concrete, names[ni],
                "(Ljava/lang/Object;)Ljava/lang/Object;", objParam);
            if (m != null) {
                return m;
            }
        }
        return null;
    }

    private static Method resolveRegistryGetKey(SymbolTable syms, ModernRegistryAccess access, Class<?> concrete) {
        Class<?>[] objParam = new Class<?>[] { Object.class };
        Method m = findRegistryMethod(syms, access.clsRegistry, concrete, "getKey",
            "(Ljava/lang/Object;)L" + MC_IDENTIFIER + ";", objParam);
        if (m != null) {
            return m;
        }
        m = findRegistryMethod(syms, access.clsRegistry, concrete, "getKey",
            "(Ljava/lang/Object;)L" + MC_RESOURCE_LOC + ";", objParam);
        if (m != null) {
            return m;
        }
        if (access.clsId != null && access.clsRegistry != null) {
            m = findUniqueMethodBySig(access.clsRegistry, false, access.clsId, objParam);
        }
        return m;
    }

    private static Method findRegistryMethod(
        SymbolTable syms,
        Class<?> clsRegistry,
        Class<?> concrete,
        String name,
        String desc,
        Class<?>[] params
    ) {
        Method m = findMappedMethod(syms, clsRegistry, MC_REGISTRY, name, desc, false, params);
        if (m != null) {
            return m;
        }
        return findMappedMethod(syms, concrete, MC_REGISTRY, name, desc, false, params);
    }

    private static Method resolveComponentGetString(SymbolTable syms, ClassLoader cl, Class<?> clsComponent) {
        Method m = findMappedMethod(syms, clsComponent, MC_COMPONENT, "getString", "()Ljava/lang/String;", false, NO_PARAMS);
        if (m != null) {
            return m;
        }
        Class<?> clsFormatted = loadMappedClass(syms, cl, MC_FORMATTED_TEXT);
        return findMappedMethod(syms, clsFormatted, MC_FORMATTED_TEXT, "getString", "()Ljava/lang/String;", false, NO_PARAMS);
    }

    private static String resolveComponentText(
        Object comp,
        Method cachedGetString,
        SymbolTable syms,
        ClassLoader cl,
        HostDiagRing diag
    ) {
        if (comp == null) {
            return null;
        }
        if (comp instanceof String) {
            return nonBlankString(comp);
        }
        Method m = cachedGetString;
        if (m == null || !m.getDeclaringClass().isInstance(comp)) {
            m = resolveComponentGetString(syms, cl, comp.getClass());
        }
        if (m != null) {
            return nonBlankString(invokeObj0(m, comp, diag, comp.getClass().getName(), "Component.getString"));
        }
        return null;
    }

    private static Constructor<?> findModernStackCtor(Class<?> clsStack, Class<?> clsItemLike, Class<?> clsItem) {
        if (clsStack == null) {
            return null;
        }
        if (clsItemLike != null) {
            Constructor<?> c = findCtor(clsStack, clsItemLike);
            if (c != null) {
                return c;
            }
        }
        if (clsItem != null) {
            Constructor<?> c = findCtor(clsStack, clsItem);
            if (c != null) {
                return c;
            }
        }
        if (clsItemLike != null) {
            Constructor<?> c = findCtor(clsStack, clsItemLike, int.class);
            if (c != null) {
                return c;
            }
        }
        if (clsItem != null) {
            return findCtor(clsStack, clsItem, int.class);
        }
        return null;
    }

    private static Constructor<?> findLegacyStackCtor(Class<?> clsStack, Class<?> clsItem) {
        if (clsStack == null || clsItem == null) {
            return null;
        }
        Constructor<?> c = findCtor(clsStack, clsItem);
        if (c != null) {
            return c;
        }
        return findCtor(clsStack, clsItem, int.class);
    }

    private static Object createModernStack(
        Method mDefaultStack,
        Constructor<?> stackCtor,
        Object item,
        HostDiagRing diag,
        String itemId
    ) {
        if (item == null) {
            return null;
        }
        Object stack = invokeObj0(mDefaultStack, item, diag, itemId, "getDefaultInstance");
        if (stack != null) {
            return stack;
        }
        return createLegacyStack(stackCtor, item, diag, itemId);
    }

    private static Object createLegacyStack(Constructor<?> stackCtor, Object item, HostDiagRing diag, String itemId) {
        if (stackCtor == null || item == null) {
            return null;
        }
        try {
            if (stackCtor.getParameterCount() == 1) {
                return stackCtor.newInstance(item);
            }
            return stackCtor.newInstance(item, Integer.valueOf(1));
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_COLLECT_WARN, "Failed constructing ItemStack for " + itemId + ": " + describeThrowable(t));
            return null;
        }
    }

    private static Class<?> loadMappedClass(SymbolTable syms, ClassLoader cl, String mojangInternal) {
        String runtime = syms.findClass(mojangInternal);
        if (runtime == null || runtime.isEmpty()) {
            return null;
        }
        String binary = runtime.replace('/', '.');
        try {
            return Class.forName(binary, false, cl);
        } catch (ClassNotFoundException | LinkageError | SecurityException miss) {
            return null;
        }
    }

    private static Field findMappedField(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        boolean expectStatic
    ) {
        if (owner == null) {
            return null;
        }
        SymbolTable.Entry entry = syms.findField(mojangOwner, mojangName);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        String name = entry.name();
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers()) == expectStatic) {
                    return f;
                }
            } catch (NoSuchFieldException miss) {
                // Continue walking superclass chain.
            }
        }
        return null;
    }

    private static Object readMappedStaticField(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        HostDiagRing diag
    ) {
        Field f = findMappedField(syms, owner, mojangOwner, mojangName, true);
        if (f == null) {
            return null;
        }
        try {
            tryMakeAccessible(f, diag);
            return f.get(null);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_COLLECT_WARN,
                "Failed reading static field " + mojangOwner + "." + mojangName + ": " + describeThrowable(t));
            return null;
        }
    }

    private static Object readInstanceField(Field f, Object target, HostDiagRing diag, String context) {
        if (f == null || target == null) {
            return null;
        }
        try {
            tryMakeAccessible(f, diag);
            return f.get(target);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_COLLECT_WARN,
                "Failed reading field " + f.getName() + " for " + context + ": " + describeThrowable(t));
            return null;
        }
    }

    private static Field findUniqueInstanceFieldByType(Class<?> owner, Class<?> fieldType) {
        if (owner == null || fieldType == null) {
            return null;
        }
        Field match = null;
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields = c.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == fieldType) {
                    if (match != null) {
                        return null;
                    }
                    match = f;
                }
            }
        }
        return match;
    }

    private static Method findMappedMethod(
        SymbolTable syms,
        Class<?> owner,
        String mojangOwner,
        String mojangName,
        String mojangDesc,
        boolean expectStatic,
        Class<?>[] paramTypes
    ) {
        if (owner == null) {
            return null;
        }
        SymbolTable.Entry entry = syms.findMethod(mojangOwner, mojangName, mojangDesc);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        return findMethodByNameAndParams(owner, entry.name(), expectStatic, paramTypes);
    }

    private static Method findMethodByNameAndParams(
        Class<?> owner,
        String name,
        boolean expectStatic,
        Class<?>[] paramTypes
    ) {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, paramTypes);
                if (Modifier.isStatic(m.getModifiers()) == expectStatic) {
                    tryMakeAccessibleQuiet(m);
                    return m;
                }
            } catch (NoSuchMethodException miss) {
                // Continue walking hierarchy.
            }
        }
        try {
            Method m = owner.getMethod(name, paramTypes);
            if (Modifier.isStatic(m.getModifiers()) == expectStatic) {
                tryMakeAccessibleQuiet(m);
                return m;
            }
        } catch (NoSuchMethodException miss) {
            // Fall through to interface scan for non-public interface declarations.
        }
        return null;
    }

    private static Method findUniqueMethodBySig(
        Class<?> owner,
        boolean expectStatic,
        Class<?> returnType,
        Class<?>[] paramTypes
    ) {
        if (owner == null || returnType == null) {
            return null;
        }
        Map<String, Method> found = new LinkedHashMap<String, Method>();
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            collectMatchingMethods(c.getDeclaredMethods(), expectStatic, returnType, paramTypes, found);
        }
        collectMatchingMethods(owner.getMethods(), expectStatic, returnType, paramTypes, found);
        if (found.size() == 1) {
            Method m = found.values().iterator().next();
            tryMakeAccessibleQuiet(m);
            return m;
        }
        return null;
    }

    private static void collectMatchingMethods(
        Method[] methods,
        boolean expectStatic,
        Class<?> returnType,
        Class<?>[] paramTypes,
        Map<String, Method> found
    ) {
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            int mod = m.getModifiers();
            if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(mod) != expectStatic) {
                continue;
            }
            if (m.getReturnType() != returnType || m.getParameterCount() != paramTypes.length) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            boolean match = true;
            for (int j = 0; j < paramTypes.length; j++) {
                if (pt[j] != paramTypes[j]) {
                    match = false;
                    break;
                }
            }
            if (match && !found.containsKey(m.getName())) {
                found.put(m.getName(), m);
            }
        }
    }

    private static Constructor<?> findCtor(Class<?> owner, Class<?>... params) {
        try {
            Constructor<?> c = owner.getDeclaredConstructor(params);
            tryMakeAccessibleQuiet(c);
            return c;
        } catch (NoSuchMethodException | SecurityException miss) {
            return null;
        }
    }

    private static void tryMakeAccessible(Field f, HostDiagRing diag) {
        if (Modifier.isPublic(f.getModifiers()) && Modifier.isPublic(f.getDeclaringClass().getModifiers())) {
            return;
        }
        try {
            f.setAccessible(true);
        } catch (RuntimeException e) {
            warn(diag, DIAG_COLLECT_WARN, "Could not make field accessible: " + f.getName() + ": " + e);
        }
    }

    private static void tryMakeAccessibleQuiet(AccessibleObject obj) {
        if (obj instanceof Method) {
            Method m = (Method) obj;
            if (Modifier.isPublic(m.getModifiers()) && Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                return;
            }
        } else if (obj instanceof Constructor<?>) {
            Constructor<?> c = (Constructor<?>) obj;
            if (Modifier.isPublic(c.getModifiers()) && Modifier.isPublic(c.getDeclaringClass().getModifiers())) {
                return;
            }
        }
        try {
            obj.setAccessible(true);
        } catch (RuntimeException inaccessible) {
            // Invoke caller will catch IllegalAccessException and report it via HostDiagRing.
        }
    }

    private static Object invokeObj0(Method m, Object target, HostDiagRing diag, String context, String op) {
        if (m == null || target == null) {
            return null;
        }
        try {
            return m.invoke(target);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_COLLECT_WARN, op + " failed for " + context + ": " + describeThrowable(t));
            return null;
        }
    }

    private static Object invokeObj1(
        Method m,
        Object target,
        Object arg,
        HostDiagRing diag,
        String context,
        String op
    ) {
        if (m == null || target == null) {
            return null;
        }
        try {
            return m.invoke(target, arg);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            warn(diag, DIAG_COLLECT_WARN, op + " failed for " + context + ": " + describeThrowable(t));
            return null;
        }
    }

    private static Integer invokeInt0(Method m, Object target, HostDiagRing diag, String context, String op) {
        Object res = invokeObj0(m, target, diag, context, op);
        if (res instanceof Number) {
            return Integer.valueOf(((Number) res).intValue());
        }
        return null;
    }

    private static int clampItemMaxStack(Integer value) {
        if (value == null || value.intValue() <= 0) {
            return DEFAULT_ITEM_MAX_STACK;
        }
        return Math.min(value.intValue(), MAX_STACK_LIMIT);
    }

    private static int clampMaxDamage(Integer value) {
        if (value == null || value.intValue() <= 0) {
            return 0;
        }
        return value.intValue();
    }

    private static String normalizeResourceId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.indexOf(':') < 0 ? (DEFAULT_NAMESPACE + ":" + trimmed) : trimmed;
    }

    private static String stripNamespace(String id) {
        if (id == null) {
            return null;
        }
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private static boolean isSkippedId(String id) {
        return ID_AIR.equals(id) || ID_EMPTY.equals(id);
    }

    private static String nonBlankString(Object value) {
        if (!(value instanceof String)) {
            return null;
        }
        String s = (String) value;
        return s.trim().isEmpty() ? null : s;
    }

    private static String describeThrowable(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) {
            return t.getCause().toString();
        }
        return t.toString();
    }

    private static void rethrowIfFatal(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) {
            rethrowIfFatal(t.getCause());
        }
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
    }

    private static void info(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.info(code, message);
        }
    }

    private static void warn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }

    // -------------------------------------------------------------------------
    // Little-Endian, Hex, and Strict UTF-8 Primitives
    // -------------------------------------------------------------------------

    private static int le16(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static void putLe16(byte[] d, int i, int v) {
        d[i] = (byte) v;
        d[i + 1] = (byte) (v >>> 8);
    }

    private static void putLe64(byte[] d, int i, long v) {
        Xxh64.putLe32(d, i, (int) v);
        Xxh64.putLe32(d, i + 4, (int) (v >>> 32));
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return 10 + (c - 'a');
        }
        if (c >= 'A' && c <= 'F') {
            return 10 + (c - 'A');
        }
        return -1;
    }

    /** Strict RFC 3629 UTF-8 validator rejecting overlong forms, surrogates, and out-of-range scalar values. */
    private static boolean isValidUtf8(byte[] d, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = d[i++] & 0xFF;
            if (b0 <= 0x7F) {
                continue;
            }
            if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i >= end || (d[i++] & 0xC0) != 0x80) {
                    return false;
                }
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                if (i + 1 >= end) {
                    return false;
                }
                int b1 = d[i++] & 0xFF;
                int b2 = d[i++] & 0xFF;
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
                int b1 = d[i++] & 0xFF;
                int b2 = d[i++] & 0xFF;
                int b3 = d[i++] & 0xFF;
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
}
