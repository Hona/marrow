package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JDK binary encoders and header validators for host-published localization ({@code MLC2} v2)
 * and UI sprite ({@code MSPR} v1) retained off-heap regions.
 *
 * <p>All multi-byte fields are little-endian and all hash tables are sorted strictly ascending by
 * unsigned {@link Xxh64#hash(String)} (seed {@code 0}) so the native runtime can binary-search
 * them with zero heap allocations.
 */
public final class HostAssetsCodec {
    /** Little-endian magic word {@code "MLC2"} ({@code 0x32434C4D}) for {@code MLOC} v2 tables. */
    public static final int MLC2_MAGIC = 0x32434C4D;
    /** Binary format version for {@code MLC2} tables. */
    public static final int MLC2_VERSION = 2;
    /** Fixed byte size of an {@code MLC2} v2 header. */
    public static final int MLC2_HEADER_BYTES = 24;
    /** Fixed byte size of one {@code MLC2} v2 locale directory entry. */
    public static final int MLC2_DIR_BYTES = 24;
    /** Fixed byte size of one {@code MLC2} v2 hash-to-span entry. */
    public static final int MLC2_ENTRY_BYTES = 16;
    /** Maximum ASCII byte length of an {@code MLC2} locale tag. */
    public static final int MLC2_MAX_TAG_BYTES = 16;
    /** Sentinel {@code default_idx} when {@code en_us} is absent from an {@code MLC2} table. */
    public static final int MLC2_NO_DEFAULT = 0xFFFF_FFFF;
    /** Canonical default locale tag. */
    public static final String DEFAULT_LOCALE = "en_us";
    /** Maximum byte size accepted for a host-published {@code MLC2} region (16 MiB). */
    public static final int MLC2_MAX_BYTES = 16 * 1024 * 1024;

    /** Little-endian magic word {@code "MSPR"} ({@code 0x5250534D}) for host sprite PNG bundles. */
    public static final int MSPR_MAGIC = 0x5250534D;
    /** Binary format version for {@code MSPR} bundles. */
    public static final int MSPR_VERSION = 1;
    /** Fixed byte size of an {@code MSPR} v1 header. */
    public static final int MSPR_HEADER_BYTES = 24;
    /** Fixed byte size of one {@code MSPR} v1 sorted alias entry. */
    public static final int MSPR_ENTRY_BYTES = 24;
    /** Maximum byte size accepted for a host-published {@code MSPR} region (16 MiB). */
    public static final int MSPR_MAX_BYTES = 16 * 1024 * 1024;
    /** Maximum byte size of a single raw PNG payload inside an {@code MSPR} bundle (4 MiB). */
    public static final int MSPR_MAX_PNG_BYTES = 4 * 1024 * 1024;

    /** {@code MSPR} entry flag: crop a tall animated vertical strip ({@code h > w && h % w == 0}) to its first {@code w x w} frame. */
    public static final int MSPR_FLAG_FIRST_FRAME = 1;
    /** {@code MSPR} entry flag: supplied by a non-vanilla, non-Marrow resource pack and overrides {@code .clot} assets. */
    public static final int MSPR_FLAG_PACK_OVERRIDE = 1 << 1;
    /** Bitmask of all defined {@code MSPR} v1 entry flags. */
    public static final int MSPR_FLAG_MASK = MSPR_FLAG_FIRST_FRAME | MSPR_FLAG_PACK_OVERRIDE;

    private static final String GUI_SPRITES_PREFIX = "textures/gui/sprites/";
    private static final String BLOCK_TEX_PREFIX = "textures/block/";
    private static final String FLUID_TEX_PREFIX = "textures/fluid/";
    private static final String MOB_EFFECT_TEX_PREFIX = "textures/mob_effect/";
    private static final String PNG_SUFFIX = ".png";

    private HostAssetsCodec() {
    }

    /**
     * Validates and ASCII-lowercases a locale tag for {@code MLC2} ({@code 1..16} printable ASCII
     * bytes, no NUL or control characters). Returns {@code null} when invalid.
     */
    public static String normalizeLocaleTag(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MLC2_MAX_TAG_BYTES) {
            return null;
        }
        char[] out = new char[raw.length()];
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c <= 0x20 || c >= 0x7F) {
                return null;
            }
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            out[i] = c;
        }
        return new String(out);
    }

    private record LocaleEntry(long hash, String key, byte[] valueUtf8) {
    }

    /**
     * Encodes a single-locale {@code MLC2} v2 binary table sorted strictly ascending by unsigned
     * {@code xxh64(key, 0)}. Returns {@code null} if the encoded table would exceed
     * {@link #MLC2_MAX_BYTES}.
     */
    public static byte[] encodeMlc2SingleLocale(String localeCode, Map<String, String> translations) {
        return encodeMlc2SingleLocale(localeCode, translations, MLC2_MAX_BYTES);
    }

    /**
     * Encodes a single-locale {@code MLC2} v2 binary table bounded by {@code maxBytes}. Returns
     * {@code null} if the encoded table would exceed {@code maxBytes}.
     */
    public static byte[] encodeMlc2SingleLocale(
        String localeCode,
        Map<String, String> translations,
        int maxBytes
    ) {
        String tag = normalizeLocaleTag(localeCode);
        if (tag == null) {
            throw new IllegalArgumentException("invalid MLC2 locale tag: " + localeCode);
        }
        if (maxBytes < MLC2_HEADER_BYTES + MLC2_DIR_BYTES) {
            return null;
        }
        int cap = translations != null ? translations.size() : 0;
        ArrayList<LocaleEntry> list = new ArrayList<>(cap);
        if (translations != null) {
            for (Map.Entry<String, String> e : translations.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k == null || v == null) {
                    continue;
                }
                list.add(new LocaleEntry(Xxh64.hash(k), k, v.getBytes(StandardCharsets.UTF_8)));
            }
        }
        list.sort((a, b) -> {
            int c = Long.compareUnsigned(a.hash, b.hash);
            return c != 0 ? c : a.key.compareTo(b.key);
        });

        // Deduplicate any 64-bit hash collisions deterministically (first lexicographic key wins).
        int unique = 0;
        long poolBytes = 0L;
        for (int i = 0; i < list.size(); i++) {
            LocaleEntry cur = list.get(i);
            if (unique > 0 && list.get(unique - 1).hash == cur.hash) {
                continue;
            }
            list.set(unique++, cur);
            poolBytes += cur.valueUtf8.length;
        }
        long total = (long) MLC2_HEADER_BYTES
            + (long) MLC2_DIR_BYTES
            + (long) unique * MLC2_ENTRY_BYTES
            + poolBytes;
        if (total > maxBytes || total > Integer.MAX_VALUE) {
            return null;
        }

        byte[] out = new byte[(int) total];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        int defaultIdx = DEFAULT_LOCALE.equals(tag) ? 0 : MLC2_NO_DEFAULT;
        bb.putInt(MLC2_MAGIC);
        bb.putInt(MLC2_VERSION);
        bb.putInt(1);
        bb.putInt(defaultIdx);
        bb.putInt(unique);
        bb.putInt((int) poolBytes);

        byte[] tagBytes = tag.getBytes(StandardCharsets.US_ASCII);
        bb.put(tagBytes);
        for (int i = tagBytes.length; i < MLC2_MAX_TAG_BYTES; i++) {
            bb.put((byte) 0);
        }
        bb.putInt(0);
        bb.putInt(unique);

        int poolOff = MLC2_HEADER_BYTES + MLC2_DIR_BYTES + unique * MLC2_ENTRY_BYTES;
        int cursor = 0;
        for (int i = 0; i < unique; i++) {
            LocaleEntry cur = list.get(i);
            bb.putLong(cur.hash);
            bb.putInt(cursor);
            bb.putInt(cur.valueUtf8.length);
            System.arraycopy(cur.valueUtf8, 0, out, poolOff + cursor, cur.valueUtf8.length);
            cursor += cur.valueUtf8.length;
        }
        return out;
    }

    /** Returns {@code true} when {@code buf} has valid {@code MLC2} v2 header framing and exact length. */
    public static boolean hasValidMlc2Header(byte[] buf, int maxBytes) {
        if (buf == null || buf.length < MLC2_HEADER_BYTES || buf.length > maxBytes) {
            return false;
        }
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != MLC2_MAGIC || bb.getInt(4) != MLC2_VERSION) {
            return false;
        }
        long localeCount = Integer.toUnsignedLong(bb.getInt(8));
        int defaultIdx = bb.getInt(12);
        long totalEntries = Integer.toUnsignedLong(bb.getInt(16));
        long poolBytes = Integer.toUnsignedLong(bb.getInt(20));
        if (defaultIdx != MLC2_NO_DEFAULT && Integer.toUnsignedLong(defaultIdx) >= localeCount) {
            return false;
        }
        long rem = buf.length - MLC2_HEADER_BYTES;
        if (localeCount > rem / MLC2_DIR_BYTES) {
            return false;
        }
        long afterDir = rem - localeCount * MLC2_DIR_BYTES;
        if (totalEntries > afterDir / MLC2_ENTRY_BYTES) {
            return false;
        }
        long afterEntries = afterDir - totalEntries * MLC2_ENTRY_BYTES;
        if (poolBytes != afterEntries) {
            return false;
        }
        return totalEntries != 0L || poolBytes == 0L;
    }

    /**
     * Returns the canonical {@code Ui.sprite} lookup keys for a {@code ResourceManager} PNG
     * resource at {@code (namespace, path)}.
     *
     * <p>Always includes {@code <ns>:<path>} and {@code assets/<ns>/<path>}. GUI sprites under
     * {@code textures/gui/sprites/<name>.png} also receive {@code <ns>:<name>}; block and fluid
     * textures receive {@code <ns>:block/<name>} and {@code <ns>:fluid/<name>}.
     */
    public static List<String> aliasesForResource(String namespace, String path) {
        if (namespace == null || namespace.isEmpty() || path == null || path.isEmpty()) {
            return List.of();
        }
        String full = namespace + ":" + path;
        String asset = "assets/" + namespace + "/" + path;
        if (path.endsWith(PNG_SUFFIX)) {
            int stemEnd = path.length() - PNG_SUFFIX.length();
            if (path.startsWith(GUI_SPRITES_PREFIX) && stemEnd > GUI_SPRITES_PREFIX.length()) {
                return List.of(full, asset, namespace + ":" + path.substring(GUI_SPRITES_PREFIX.length(), stemEnd));
            }
            if (path.startsWith(BLOCK_TEX_PREFIX) && stemEnd > BLOCK_TEX_PREFIX.length()) {
                return List.of(full, asset, namespace + ":block/" + path.substring(BLOCK_TEX_PREFIX.length(), stemEnd));
            }
            if (path.startsWith(FLUID_TEX_PREFIX) && stemEnd > FLUID_TEX_PREFIX.length()) {
                return List.of(full, asset, namespace + ":fluid/" + path.substring(FLUID_TEX_PREFIX.length(), stemEnd));
            }
            if (path.startsWith(MOB_EFFECT_TEX_PREFIX) && stemEnd > MOB_EFFECT_TEX_PREFIX.length()) {
                return List.of(full, asset, namespace + ":mob_effect/" + path.substring(MOB_EFFECT_TEX_PREFIX.length(), stemEnd));
            }
        }
        return List.of(full, asset);
    }

    /** Returns {@code true} for fluid still/flow strip texture paths that should crop to frame 0. */
    public static boolean isAnimatedFluidPath(String path) {
        if (path == null || !path.endsWith(PNG_SUFFIX)) {
            return false;
        }
        return path.endsWith("_still.png")
            || path.endsWith("_flow.png")
            || path.endsWith("_flowing.png")
            || path.endsWith("/still.png")
            || path.endsWith("/flow.png")
            || path.endsWith("/flowing.png");
    }

    /**
     * Converts an atlas sprite path (for example {@code "block/fluid/molten/ore/iron/still"})
     * into its {@code ResourceManager} PNG path ({@code "textures/block/fluid/molten/ore/iron/still.png"}).
     * Returns {@code null} when {@code spritePath} is null, empty, or contains {@code ".."}.
     */
    public static String spritePathToTexturePath(String spritePath) {
        if (spritePath == null || spritePath.isEmpty() || spritePath.contains("..")) {
            return null;
        }
        if (spritePath.startsWith("textures/") && spritePath.endsWith(PNG_SUFFIX)) {
            return spritePath;
        }
        if (spritePath.endsWith(PNG_SUFFIX)) {
            return "textures/" + spritePath;
        }
        return "textures/" + spritePath + PNG_SUFFIX;
    }

    /** Returns {@code true} when {@code buf} has valid {@code MSPR} v1 header framing and exact length. */
    public static boolean hasValidMsprHeader(byte[] buf, int maxBytes) {
        if (buf == null || buf.length < MSPR_HEADER_BYTES || buf.length > maxBytes) {
            return false;
        }
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != MSPR_MAGIC || bb.getInt(4) != MSPR_VERSION) {
            return false;
        }
        long entryCount = Integer.toUnsignedLong(bb.getInt(8));
        long blobCount = Integer.toUnsignedLong(bb.getInt(12));
        long poolBytes = Integer.toUnsignedLong(bb.getInt(16));
        int epoch = bb.getInt(20);
        if (epoch == 0 || blobCount > entryCount) {
            return false;
        }
        long rem = buf.length - MSPR_HEADER_BYTES;
        if (entryCount > rem / MSPR_ENTRY_BYTES) {
            return false;
        }
        long afterEntries = rem - entryCount * MSPR_ENTRY_BYTES;
        if (poolBytes != afterEntries) {
            return false;
        }
        return entryCount != 0L || poolBytes == 0L;
    }

    /**
     * Packs animated frame-0 dimensions {@code (frameWidth, frameHeight)} into the {@code MSPR} v1
     * entry word at offset 20 ({@code frameWidth | (frameHeight << 16)}). Returns {@code 0} when
     * either axis lies outside {@code 1..=65535}.
     */
    public static int packFrameDims(int frameWidth, int frameHeight) {
        if (frameWidth <= 0 || frameHeight <= 0 || frameWidth > 0xFFFF || frameHeight > 0xFFFF) {
            return 0;
        }
        return (frameWidth & 0xFFFF) | ((frameHeight & 0xFFFF) << 16);
    }

    /**
     * Reads big-endian PNG {@code IHDR} dimensions from {@code pngBytes} without decoding pixels.
     * Returns {@code ((long) width << 32) | (height & 0xFFFF_FFFFL)} when the 8-byte PNG signature
     * and 13-byte {@code IHDR} header are valid and both axes are positive, or {@code 0L} otherwise.
     */
    public static long peekPngDimensions(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length < 24) {
            return 0L;
        }
        if ((pngBytes[0] & 0xFF) != 0x89 || pngBytes[1] != 'P' || pngBytes[2] != 'N' || pngBytes[3] != 'G'
            || pngBytes[4] != 0x0D || pngBytes[5] != 0x0A || pngBytes[6] != 0x1A || pngBytes[7] != 0x0A) {
            return 0L;
        }
        if (pngBytes[8] != 0 || pngBytes[9] != 0 || pngBytes[10] != 0 || pngBytes[11] != 13
            || pngBytes[12] != 'I' || pngBytes[13] != 'H' || pngBytes[14] != 'D' || pngBytes[15] != 'R') {
            return 0L;
        }
        int w = ((pngBytes[16] & 0xFF) << 24)
            | ((pngBytes[17] & 0xFF) << 16)
            | ((pngBytes[18] & 0xFF) << 8)
            | (pngBytes[19] & 0xFF);
        int h = ((pngBytes[20] & 0xFF) << 24)
            | ((pngBytes[21] & 0xFF) << 16)
            | ((pngBytes[22] & 0xFF) << 8)
            | (pngBytes[23] & 0xFF);
        if (w <= 0 || h <= 0) {
            return 0L;
        }
        return (((long) w) << 32) | (h & 0xFFFF_FFFFL);
    }

    /** Deterministic, bounded builder for {@code MSPR} v1 host sprite PNG bundles. */
    public static final class SpriteBundleBuilder {
        private record AliasEntry(long hash, int dataOff, int dataLen, int flags, int frameDims) {
        }

        private final int epoch;
        private final int maxBytes;
        private final Set<Long> seenHashes = new HashSet<>();
        private final ArrayList<AliasEntry> entries = new ArrayList<>();
        private final ArrayList<byte[]> blobs = new ArrayList<>();
        private int poolBytes;
        private int skippedOverBudget;

        /** Creates a builder tagged with non-zero {@code epoch} and capped at {@code maxBytes}. */
        public SpriteBundleBuilder(int epoch, int maxBytes) {
            if (epoch == 0) {
                throw new IllegalArgumentException("MSPR epoch must be non-zero");
            }
            if (maxBytes < MSPR_HEADER_BYTES || maxBytes > MSPR_MAX_BYTES) {
                throw new IllegalArgumentException("invalid MSPR maxBytes: " + maxBytes);
            }
            this.epoch = epoch;
            this.maxBytes = maxBytes;
        }

        /**
         * Adds a PNG resource and all of its {@link #aliasesForResource} hashes, sharing a single
         * copy of {@code pngBytes}. Earlier insertions win on alias collision.
         */
        public boolean add(String namespace, String path, byte[] pngBytes, int flags) {
            return add(namespace, path, pngBytes, flags, 0, 0);
        }

        /**
         * Adds a PNG resource with optional explicit animated frame-0 dimensions
         * ({@code frameWidth, frameHeight} in {@code 1..=65535}, allowed only when
         * {@link #MSPR_FLAG_FIRST_FRAME} is set; pass {@code 0, 0} for static sprites or the
         * default square {@code w x w} vertical-strip crop).
         */
        public boolean add(
            String namespace,
            String path,
            byte[] pngBytes,
            int flags,
            int frameWidth,
            int frameHeight
        ) {
            if (pngBytes == null || pngBytes.length == 0 || (flags & ~MSPR_FLAG_MASK) != 0) {
                return false;
            }
            int frameDims = 0;
            if (frameWidth != 0 || frameHeight != 0) {
                if ((flags & MSPR_FLAG_FIRST_FRAME) == 0) {
                    return false;
                }
                frameDims = packFrameDims(frameWidth, frameHeight);
                if (frameDims == 0) {
                    return false;
                }
            }
            if (pngBytes.length > MSPR_MAX_PNG_BYTES) {
                skippedOverBudget++;
                return false;
            }
            List<String> aliases = aliasesForResource(namespace, path);
            if (aliases.isEmpty()) {
                return false;
            }
            long[] newHashes = new long[aliases.size()];
            int newCount = 0;
            for (String alias : aliases) {
                long h = Xxh64.hash(alias);
                if (h == 0L || seenHashes.contains(h)) {
                    continue;
                }
                boolean dup = false;
                for (int i = 0; i < newCount; i++) {
                    if (newHashes[i] == h) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    newHashes[newCount++] = h;
                }
            }
            if (newCount == 0) {
                return false;
            }
            long nextTotal = (long) MSPR_HEADER_BYTES
                + (long) (entries.size() + newCount) * MSPR_ENTRY_BYTES
                + (long) poolBytes
                + (long) pngBytes.length;
            if (nextTotal > maxBytes) {
                skippedOverBudget++;
                return false;
            }
            int off = poolBytes;
            byte[] copy = Arrays.copyOf(pngBytes, pngBytes.length);
            blobs.add(copy);
            poolBytes += copy.length;
            for (int i = 0; i < newCount; i++) {
                long h = newHashes[i];
                seenHashes.add(h);
                entries.add(new AliasEntry(h, off, copy.length, flags, frameDims));
            }
            return true;
        }

        /** Number of resources skipped because they exceeded per-PNG or total bundle limits. */
        public int skippedOverBudget() {
            return skippedOverBudget;
        }

        /** Number of deduplicated PNG blobs stored so far. */
        public int blobCount() {
            return blobs.size();
        }

        /** Number of alias entries stored so far. */
        public int entryCount() {
            return entries.size();
        }

        /** Serializes the bundle into a canonical {@code MSPR} v1 byte array. */
        public byte[] build() {
            entries.sort((a, b) -> Long.compareUnsigned(a.hash, b.hash));
            int total = MSPR_HEADER_BYTES + entries.size() * MSPR_ENTRY_BYTES + poolBytes;
            byte[] out = new byte[total];
            ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(MSPR_MAGIC);
            bb.putInt(MSPR_VERSION);
            bb.putInt(entries.size());
            bb.putInt(blobs.size());
            bb.putInt(poolBytes);
            bb.putInt(epoch);
            for (AliasEntry e : entries) {
                bb.putLong(e.hash);
                bb.putInt(e.dataOff);
                bb.putInt(e.dataLen);
                bb.putInt(e.flags);
                bb.putInt(e.frameDims);
            }
            int poolBase = MSPR_HEADER_BYTES + entries.size() * MSPR_ENTRY_BYTES;
            int cursor = 0;
            for (byte[] blob : blobs) {
                System.arraycopy(blob, 0, out, poolBase + cursor, blob.length);
                cursor += blob.length;
            }
            return out;
        }
    }
}
