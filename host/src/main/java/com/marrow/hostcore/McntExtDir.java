package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Pure {@code java.base} parser for the optional trailing {@code MEXT} v1 chained extension
 * directory inside {@code MCNT} v1 (pointed to by {@code TBL_KEYBIND} directory entry {@code +12},
 * byte offset {@code 0x11C}, when {@link #MCNT_FLAG_EXT_DIR} is set).
 *
 * <p>Currently decodes {@code MGEV} v1 (custom {@code GameEvent}s) and {@code MSEG} v1
 * ({@code SpawnEggItem} bindings keyed by {@code item_hash}). Unknown sub-table tags without
 * {@link #ENTRY_FLAG_REQUIRED} are skipped for forward compatibility.
 */
public final class McntExtDir {
    private McntExtDir() {}

    /** {@code MCNT} header flag indicating a trailing {@code MEXT} chained extension directory. */
    public static final int MCNT_FLAG_EXT_DIR = 1 << 16;
    /** Byte offset of the {@code MEXT} offset field inside {@code MCNT} ({@code 0x11C}). */
    public static final int MCNT_MEXT_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** Little-endian {@code "MEXT"} magic word ({@code 0x5458454D}). */
    public static final int MEXT_MAGIC = 0x5458_454D;
    public static final int MEXT_VERSION = 1;
    public static final int MEXT_HEADER_BYTES = 16;
    public static final int MEXT_ENTRY_BYTES = 16;
    public static final int MEXT_MAX_ENTRIES = 256;
    public static final int MEXT_MAX_CHAIN = 8;
    public static final int ENTRY_FLAG_REQUIRED = 1 << 0;
    public static final int ENTRY_FLAGS_MASK = 1;

    /** Little-endian {@code "MGEV"} magic word ({@code 0x5645474D}). */
    public static final int MGEV_MAGIC = 0x5645_474D;
    public static final int MGEV_VERSION = 1;
    public static final int STRIDE_GAME_EVENT = 24;
    public static final int GAME_EVENT_MAX_COUNT = 4096;
    public static final int GAME_EVENT_MAX_RADIUS = 256;
    public static final int GAME_EVENT_MAX_FREQ = 15;

    /** Little-endian {@code "MSEG"} magic word ({@code 0x4745534D}). */
    public static final int MSEG_MAGIC = 0x4745_534D;
    public static final int MSEG_VERSION = 1;
    public static final int STRIDE_SPAWN_EGG = 24;
    public static final int SPAWN_EGG_MAX_COUNT = 4096;

    /** One validated {@code MEXT} directory entry. */
    public record DirEntry(int tagMagic, int offset, int length, int version, int flags) {}

    /** Decoded 24-byte {@code MGEV} custom {@code GameEvent} definition. */
    public record GameEventDef(String id, long idHash, int radius, int vibrationFreq) {}

    /** Decoded 24-byte {@code MSEG} {@code SpawnEggItem} binding keyed by {@code itemHash}. */
    public record SpawnEggDef(long itemHash, String entityId, long entityHash) {}

    /** Parsed {@code MEXT} payload bundle (empty when {@link #MCNT_FLAG_EXT_DIR} is clear). */
    public record Parsed(
        Map<Integer, DirEntry> entries,
        GameEventDef[] gameEvents,
        SpawnEggDef[] spawnEggs
    ) {
        public static final Parsed EMPTY = new Parsed(Map.of(), new GameEventDef[0], new SpawnEggDef[0]);
    }

    private record Range(long start, long end) {}

    /** Parses and validates the {@code MEXT} chain and known sub-tables from an {@code MCNT} v1 image. */
    public static Parsed parse(byte[] mcnt) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT truncated for MEXT");
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        if ((Xxh64.le32(mcnt, 8) & MCNT_FLAG_EXT_DIR) == 0) {
            return Parsed.EMPTY;
        }
        long total = le64(mcnt, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcnt.length) {
            throw new IllegalArgumentException("MCNT total_bytes out of bounds");
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, 28));
        boolean poolOk = poolLen == 0L
            ? (poolOff == 0L || (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total))
            : (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total && poolLen <= total - poolOff);
        if (!poolOk) {
            throw new IllegalArgumentException("MCNT string pool out of bounds");
        }
        long maxEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        if (poolLen > 0L && poolOff + poolLen > maxEnd) {
            maxEnd = poolOff + poolLen;
        }
        for (int t = 0; t < ItemDef88.MCNT_TABLE_COUNT; t++) {
            int db = ItemDef88.MCNT_HEADER_BYTES + t * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            long tOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, db));
            long tCnt = Integer.toUnsignedLong(Xxh64.le32(mcnt, db + 4));
            long tStr = Integer.toUnsignedLong(Xxh64.le32(mcnt, db + 8));
            if (tCnt > 0L && tStr > 0L && tOff <= total && tCnt <= (total - tOff) / tStr) {
                long end = tOff + tCnt * tStr;
                if (end > maxEnd) {
                    maxEnd = end;
                }
            }
        }

        long curOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MEXT_DIR_EXT_OFF));
        long minNext = maxEnd;
        int depth = 0;
        ArrayList<Range> ranges = new ArrayList<>();
        HashSet<Integer> seenTags = new HashSet<>();
        HashMap<Integer, DirEntry> entries = new HashMap<>();
        while (true) {
            if (depth >= MEXT_MAX_CHAIN) {
                throw new IllegalArgumentException("MEXT chain exceeds max depth " + MEXT_MAX_CHAIN);
            }
            if (curOff < minNext || (curOff & 7L) != 0L || curOff > total || MEXT_HEADER_BYTES > total - curOff) {
                throw new IllegalArgumentException("MEXT block offset out of bounds or unaligned: " + curOff);
            }
            int bo = (int) curOff;
            if (Xxh64.le32(mcnt, bo) != MEXT_MAGIC) {
                throw new IllegalArgumentException("bad MEXT magic at " + curOff);
            }
            int ver = le16u(mcnt, bo + 4);
            int cnt = le16u(mcnt, bo + 6);
            long nextOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, bo + 8));
            int reserved = Xxh64.le32(mcnt, bo + 12);
            if (ver != MEXT_VERSION) {
                throw new IllegalArgumentException("unsupported MEXT version: " + ver);
            }
            if (reserved != 0) {
                throw new IllegalArgumentException("MEXT non-zero reserved header field");
            }
            long rem = total - curOff - MEXT_HEADER_BYTES;
            if (cnt > MEXT_MAX_ENTRIES || cnt > rem / MEXT_ENTRY_BYTES) {
                throw new IllegalArgumentException("MEXT entry count out of bounds: " + cnt);
            }
            long blockEnd = curOff + MEXT_HEADER_BYTES + (long) cnt * MEXT_ENTRY_BYTES;
            addDisjoint(ranges, curOff, blockEnd, "MEXT block");

            int prevTag = 0;
            for (int i = 0; i < cnt; i++) {
                int at = bo + MEXT_HEADER_BYTES + i * MEXT_ENTRY_BYTES;
                int tag = Xxh64.le32(mcnt, at);
                long eOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 4));
                long eLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 8));
                int eVer = le16u(mcnt, at + 12);
                int eFlags = le16u(mcnt, at + 14);
                if (tag == 0 || (i > 0 && Integer.compareUnsigned(tag, prevTag) <= 0)) {
                    throw new IllegalArgumentException("MEXT tag unsorted or zero at index " + i);
                }
                if ((eFlags & ~ENTRY_FLAGS_MASK) != 0) {
                    throw new IllegalArgumentException("MEXT unknown entry flags: " + eFlags);
                }
                if (!seenTags.add(Integer.valueOf(tag))) {
                    throw new IllegalArgumentException("MEXT duplicate tag across chain: 0x" + Integer.toHexString(tag));
                }
                if (eOff < maxEnd || (eOff & 7L) != 0L || eOff > total || eLen > total - eOff) {
                    throw new IllegalArgumentException("MEXT entry out of bounds or unaligned for tag 0x" + Integer.toHexString(tag));
                }
                if (eLen > 0L) {
                    addDisjoint(ranges, eOff, eOff + eLen, "MEXT entry");
                }
                if (!isKnownTag(tag) && (eFlags & ENTRY_FLAG_REQUIRED) != 0) {
                    throw new IllegalArgumentException("MEXT unsupported required tag: 0x" + Integer.toHexString(tag));
                }
                entries.put(Integer.valueOf(tag), new DirEntry(tag, (int) eOff, (int) eLen, eVer, eFlags));
                prevTag = tag;
            }
            if (nextOff == 0L) {
                break;
            }
            minNext = blockEnd;
            curOff = nextOff;
            depth++;
        }

        DirEntry mgev = entries.get(Integer.valueOf(MGEV_MAGIC));
        GameEventDef[] gameEvents = mgev != null
            ? parseGameEvents(mcnt, mgev, (int) poolOff, (int) poolLen)
            : new GameEventDef[0];
        DirEntry mseg = entries.get(Integer.valueOf(MSEG_MAGIC));
        SpawnEggDef[] spawnEggs = mseg != null
            ? parseSpawnEggs(mcnt, mseg, (int) poolOff, (int) poolLen)
            : new SpawnEggDef[0];
        return new Parsed(Collections.unmodifiableMap(entries), gameEvents, spawnEggs);
    }

    private static boolean isKnownTag(int tag) {
        return tag == MGEV_MAGIC || tag == MSEG_MAGIC;
    }

    private static GameEventDef[] parseGameEvents(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MGEV_VERSION) {
            throw new IllegalArgumentException("unsupported MGEV version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MGEV_MAGIC, STRIDE_GAME_EVENT, MGEV_VERSION, GAME_EVENT_MAX_COUNT, "MGEV");
        GameEventDef[] out = new GameEventDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_GAME_EVENT;
            long h = le64(mcnt, at);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MGEV id_hash unsorted or duplicate at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int radius = le16u(mcnt, at + 16);
            int freq = mcnt[at + 18] & 0xFF;
            int flags = mcnt[at + 19] & 0xFF;
            int rsv = Xxh64.le32(mcnt, at + 20);
            if (nLen <= 0 || radius <= 0 || radius > GAME_EVENT_MAX_RADIUS || freq > GAME_EVENT_MAX_FREQ || flags != 0 || rsv != 0) {
                throw new IllegalArgumentException("MGEV invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            out[i] = new GameEventDef(id, h, radius, freq);
            prevHash = h;
        }
        return out;
    }

    private static SpawnEggDef[] parseSpawnEggs(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSEG_VERSION) {
            throw new IllegalArgumentException("unsupported MSEG version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSEG_MAGIC, STRIDE_SPAWN_EGG, MSEG_VERSION, SPAWN_EGG_MAX_COUNT, "MSEG");
        SpawnEggDef[] out = new SpawnEggDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SPAWN_EGG;
            long itemHash = le64(mcnt, at);
            if (itemHash == 0L || (i > 0 && Long.compareUnsigned(itemHash, prevHash) <= 0)) {
                throw new IllegalArgumentException("MSEG item_hash invalid or unsorted at " + i);
            }
            int eOff = Xxh64.le32(mcnt, at + 8);
            int eLen = Xxh64.le32(mcnt, at + 12);
            long entityHash = le64(mcnt, at + 16);
            if (eLen <= 0) {
                throw new IllegalArgumentException("MSEG empty entity_id at " + i);
            }
            String entityId = readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            out[i] = new SpawnEggDef(itemHash, entityId, entityHash);
            prevHash = itemHash;
        }
        return out;
    }

    private static int validateFixedHeader(
        byte[] mcnt, DirEntry e, int wantMagic, int wantStride, int wantVer, int maxCount, String label
    ) {
        if (e.length() < 16) {
            throw new IllegalArgumentException(label + " truncated header");
        }
        int off = e.offset();
        if (Xxh64.le32(mcnt, off) != wantMagic) {
            throw new IllegalArgumentException("bad " + label + " magic");
        }
        long cnt = Integer.toUnsignedLong(Xxh64.le32(mcnt, off + 4));
        int stride = Xxh64.le32(mcnt, off + 8);
        int ver = Xxh64.le32(mcnt, off + 12);
        if (stride != wantStride) {
            throw new IllegalArgumentException("bad " + label + " stride: " + stride);
        }
        if (ver != wantVer) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + ver);
        }
        long rem = e.length() - 16L;
        if (cnt > maxCount || cnt > rem / wantStride || cnt * wantStride != rem) {
            throw new IllegalArgumentException(label + " count/length mismatch: " + cnt);
        }
        return (int) cnt;
    }

    private static void addDisjoint(List<Range> ranges, long start, long end, String label) {
        for (int i = 0; i < ranges.size(); i++) {
            Range r = ranges.get(i);
            if (start < r.end() && r.start() < end) {
                throw new IllegalArgumentException(label + " overlaps prior MEXT region");
            }
        }
        ranges.add(new Range(start, end));
    }

    private static String readUtf8(byte[] mcnt, int poolOff, int poolLen, int relOff, int len) {
        if (relOff < 0 || len < 0 || relOff > poolLen || len > poolLen - relOff) {
            throw new IllegalArgumentException("MEXT string span out of pool bounds");
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(mcnt, poolOff + relOff, len))
                .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("MEXT invalid UTF-8 string", ex);
        }
    }

    private static int le16u(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long le64(byte[] b, int off) {
        return Integer.toUnsignedLong(Xxh64.le32(b, off))
            | (Integer.toUnsignedLong(Xxh64.le32(b, off + 4)) << 32);
    }
}
