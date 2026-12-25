package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared binary codecs and constants for {@code MBX1} v1 extended block metadata,
 * the 16-byte {@code EventHit} mailbox, the 16 KiB {@code MLM1} v1
 * {@code HOOK_LOOT_MODIFY} mailbox, {@code CMD_DROP_BLOCK_LOOT}, and synchronous
 * FFM {@code host_call} opcodes.
 */
public final class HostCallCodec {
    private HostCallCodec() {}

    // --- Synchronous FFM host_call opcodes (Blood -> Java on active dispatch thread) ---
    public static final int HC_BLOCK_OPS_BASE = 100;
    public static final int HC_BLOCK_PLACEMENT_STATE = 101;
        public static final int HC_PLACE_BLOCK_AS = 102;
    public static final int HC_BLOCK_TOOL_CHECK = 103;

    public static final int HC_ERR_UNBOUND = -1;
    public static final int HC_ERR_BAD_ARG = -2;
    public static final int HC_ERR_UNKNOWN_OP = -3;
    public static final int HC_ERR_TOO_SMALL = -4;
    public static final int HC_ERR_EXCEPTION = -5;

    // --- CMD_DROP_BLOCK_LOOT flags & tool_slot sentinels ---
    public static final int DROP_LOOT_INCLUDE_BE = 1 << 0;
    public static final int DROP_LOOT_SUBTRACT_CLONE = 1 << 1;
    public static final int DROP_LOOT_SPAWN_AFTER_BREAK = 1 << 2;
    public static final int DROP_LOOT_DROP_XP = 1 << 3;
    public static final int DROP_LOOT_CHECK_MAY_INTERACT = 1 << 4;
    public static final int DROP_LOOT_TO_PLAYER_INV = 1 << 5;
    public static final int DROP_LOOT_FLAGS_MASK = 0x3F;

    public static final int TOOL_SLOT_OFFHAND = 0xFFFD;
    public static final int TOOL_SLOT_MAINHAND = 0xFFFE;
    public static final int TOOL_SLOT_NONE = 0xFFFF;

    // --- WorldRead.block_tool_check flags ---
    public static final int TOOL_CHECK_KNOWN = 1;
    public static final int TOOL_CHECK_CAN_HARVEST = 2;
    public static final int TOOL_CHECK_ITEM_CORRECT = 4;
    public static final int TOOL_CHECK_NEEDS_TOOL = 8;

    // --- EventHit mailbox (16 B) ---
    public static final int EVENT_HIT_MAILBOX_BYTES = 16;

    // --- MLM1 v1 HOOK_LOOT_MODIFY mailbox (16 KiB) ---
    public static final int MLM1_MAGIC = 0x314D_4C4D;
    public static final int MLM1_VERSION = 1;
    public static final int LOOT_MAILBOX_BYTES = 16_384;
    public static final int LOOT_MAX_STACKS = 256;
    public static final int LOOT_MAX_EDITS = 256;
    public static final int MLM1_INFO_OFF = 8;
    public static final int MLM1_EDIT_COUNT_OFF = 88;
    public static final int MLM1_OUT_FLAGS_OFF = 92;
    public static final int MLM1_STACKS_OFF = 96;
    public static final int MLM1_EDITS_OFF = 4192;

    public static final int LOOT_FLAG_ENTITY_ON_FIRE = 1 << 0;
    public static final int LOOT_FLAG_KILLER_IS_PLAYER = 1 << 1;
    public static final int LOOT_FLAG_HAS_BLOCK = 1 << 2;
    public static final int LOOT_FLAG_HAS_ENTITY = 1 << 3;
    public static final int LOOT_FLAG_HAS_TOOL = 1 << 4;
    public static final int LOOT_FLAG_HAS_ORIGIN = 1 << 5;
    public static final int LOOT_FLAG_SILK_TOUCH = 1 << 6;

    public static final int LOOT_EDIT_ADD = 1;
    public static final int LOOT_EDIT_ADD_TABLE = 2;
    public static final int LOOT_EDIT_REPLACE = 3;
    public static final int LOOT_EDIT_REMOVE = 4;
    public static final int LOOT_EDIT_CLEAR = 5;

    /** One rolled loot stack staged into an {@code MLM1} mailbox. */
    public record LootStackEntry(long itemHash, int count, int metaId) {}

    /** One queued {@code LootEdit} read back from an {@code MLM1} mailbox. */
    public record LootEditEntry(int op, int count, int metaId, int flags, long aHash, long bHash) {}

    /** Context header for one {@code HOOK_LOOT_MODIFY} dispatch. */
    public record LootContextHeader(
        long tableHash,
        long entityTypeHash,
        long toolHash,
        long blockHash,
        int blockStateId,
        int flags,
        int toolFortune,
        int toolLooting,
        int toolSilkTouch,
        int dim,
        float luck,
        double originX,
        double originY,
        double originZ
    ) {}

    /** Writes an {@code MLM1} v1 input payload into {@code region} and resets {@code out_edit_count} to {@code 0}. */
    public static void writeLootMailbox(OffHeapRegion region, LootContextHeader hdr, List<LootStackEntry> stacks) {
        int stackCount = stacks == null ? 0 : Math.min(stacks.size(), LOOT_MAX_STACKS);
        region.putInt(0L, MLM1_MAGIC);
        region.putInt(4L, MLM1_VERSION);
        region.putLong(8L, hdr.tableHash());
        region.putLong(16L, hdr.entityTypeHash());
        region.putLong(24L, hdr.toolHash());
        region.putLong(32L, hdr.blockHash());
        region.putInt(40L, hdr.blockStateId());
        region.putInt(44L, hdr.flags());
        region.putShort(48L, (short) Math.clamp(hdr.toolFortune(), 0, 0xFFFF));
        region.putShort(50L, (short) Math.clamp(hdr.toolLooting(), 0, 0xFFFF));
        region.putShort(52L, (short) Math.clamp(hdr.toolSilkTouch(), 0, 0xFFFF));
        region.putShort(54L, (short) stackCount);
        region.putInt(56L, hdr.dim());
        region.putFloat(60L, Float.isFinite(hdr.luck()) ? hdr.luck() : 0.0f);
        region.putDouble(64L, Double.isFinite(hdr.originX()) ? hdr.originX() : 0.0d);
        region.putDouble(72L, Double.isFinite(hdr.originY()) ? hdr.originY() : 0.0d);
        region.putDouble(80L, Double.isFinite(hdr.originZ()) ? hdr.originZ() : 0.0d);
        region.putInt(MLM1_EDIT_COUNT_OFF, 0);
        region.putInt(MLM1_OUT_FLAGS_OFF, 0);
        for (int i = 0; i < stackCount; i++) {
            LootStackEntry s = stacks.get(i);
            long off = MLM1_STACKS_OFF + (long) i * 16L;
            region.putLong(off, s.itemHash());
            region.putInt(off + 8L, Math.max(0, s.count()));
            region.putInt(off + 12L, s.metaId());
        }
    }

    /** Reads back up to {@link #LOOT_MAX_EDITS} queued {@link LootEditEntry} records from {@code region}. */
    public static List<LootEditEntry> readLootEdits(OffHeapRegion region) {
        int rawCount = region.getInt(MLM1_EDIT_COUNT_OFF);
        if (rawCount <= 0) {
            return List.of();
        }
        int count = Math.min(rawCount, LOOT_MAX_EDITS);
        ArrayList<LootEditEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long off = MLM1_EDITS_OFF + (long) i * 32L;
            out.add(new LootEditEntry(
                region.getInt(off),
                region.getInt(off + 4L),
                region.getInt(off + 8L),
                region.getInt(off + 12L),
                region.getLong(off + 16L),
                region.getLong(off + 24L)
            ));
        }
        return out;
    }

    // --- MBX1 v1 extended block metadata snapshot ---
    public static final int MBX1_MAGIC = 0x3158_424D;
    public static final int MBX1_VERSION = 1;
    public static final int MBX1_HEADER_BYTES = 40;
    public static final int MBX1_MAX_BYTES = 32 * 1024 * 1024;
    public static final int MBX1_MAX_STATES = 1_048_576;
    public static final int MBX1_MAX_BLOCKS = 262_144;
    public static final int MBX1_MAX_FLUIDS = 65_535;
    public static final int MBX1_HOST_SELF = 0xFFFF_FFFF;

    public static final int MBX1_STATE_KNOWN = 1;
    public static final int MBX1_STATE_HAS_FLUID = 2;
    public static final int MBX1_STATE_FLUID_SOURCE = 4;

    public static final int BLOCK_META_INFESTED = 1;
    public static final int BLOCK_META_PLANT = 2;
    public static final int BLOCK_META_BONEMEALABLE = 4;

    public static final int PLANT_NONE = 0;
    public static final int PLANT_CROP = 1;
    public static final int PLANT_COCOA = 2;
    public static final int PLANT_NETHER_WART = 3;
    public static final int PLANT_SUGAR_CANE = 4;
    public static final int PLANT_CACTUS = 5;
    public static final int PLANT_BERRY_BUSH = 6;
    public static final int PLANT_OTHER_AGED = 7;

    public static final int MBX1_PLANT_MATURE = 1;
    public static final int MBX1_PLANT_BONEMEALABLE = 2;

    /** Per-block metadata entry for {@link #encodeMbx1}. */
    public record MbxBlockEntry(
        long blockHash,
        long blockItemHash,
        long cloneItemHash,
        int hostStateId,
        String className,
        int metaFlags
    ) {}

    /** Per-state compact entry for {@link #encodeMbx1}. */
    public record MbxStateEntry(int blockId, int lightEmission, int stateFlags, int fluidIndex1Based) {}

    /** Fluid entry for {@link #encodeMbx1}. */
    public record MbxFluidEntry(long fluidHash, long bucketItemHash) {}

    /** Sparse crop/plant state entry for {@link #encodeMbx1}. */
    public record MbxPlantEntry(int stateId, int replantStateId, int age, int maxAge, int kind, int flags) {}

    /** {@code BlockItem} hash -> default block-state ID entry for {@link #encodeMbx1}. */
    public record MbxItemMapEntry(long itemHash, int defaultStateId) {}

    /** Returns {@code true} when {@code raw} starts with a valid {@code MBX1} v1 header. */
    public static boolean hasValidMbx1Header(byte[] raw) {
        if (raw == null || raw.length < MBX1_HEADER_BYTES || raw.length > MBX1_MAX_BYTES) {
            return false;
        }
        return getLe32(raw, 0) == MBX1_MAGIC && getLe32(raw, 4) == MBX1_VERSION;
    }

    /** Encodes a deterministic {@code MBX1} v1 snapshot matching {@code world_mirror/block_extra.blood}. */
    public static byte[] encodeMbx1(
        List<MbxBlockEntry> blocks,
        List<MbxStateEntry> states,
        List<MbxFluidEntry> fluids,
        List<MbxPlantEntry> plants,
        List<MbxItemMapEntry> itemMap
    ) {
        int bc = blocks.size();
        int sc = states.size();
        int fc = fluids.size();
        if (sc > MBX1_MAX_STATES || bc > MBX1_MAX_BLOCKS || fc > MBX1_MAX_FLUIDS) {
            throw new IllegalArgumentException("MBX1 table exceeds max bounds");
        }
        ArrayList<MbxPlantEntry> sortedPlants = new ArrayList<>(plants);
        sortedPlants.sort(Comparator.comparingInt(MbxPlantEntry::stateId));
        ArrayList<MbxItemMapEntry> sortedItems = new ArrayList<>(itemMap.size());
        for (MbxItemMapEntry e : itemMap) {
            if (e != null && e.itemHash() != 0L && e.defaultStateId() >= 0 && e.defaultStateId() < sc) {
                sortedItems.add(e);
            }
        }
        sortedItems.sort((a, b) -> Long.compareUnsigned(a.itemHash(), b.itemHash()));
        ArrayList<MbxItemMapEntry> dedupItems = new ArrayList<>(sortedItems.size());
        for (MbxItemMapEntry e : sortedItems) {
            if (dedupItems.isEmpty() || dedupItems.get(dedupItems.size() - 1).itemHash() != e.itemHash()) {
                dedupItems.add(e);
            }
        }

        ByteArrayOutputStream pool = new ByteArrayOutputStream(2048);
        Map<String, int[]> classSpans = new HashMap<>();
        int[] blockClassOff = new int[bc];
        int[] blockClassLen = new int[bc];
        for (int i = 0; i < bc; i++) {
            String cn = blocks.get(i).className();
            if (cn == null || cn.isEmpty()) {
                continue;
            }
            int[] span = classSpans.get(cn);
            if (span == null) {
                byte[] utf8 = cn.getBytes(StandardCharsets.UTF_8);
                span = new int[] { pool.size(), utf8.length };
                pool.write(utf8, 0, utf8.length);
                classSpans.put(cn, span);
            }
            blockClassOff[i] = span[0];
            blockClassLen[i] = span[1];
        }
        byte[] poolBytes = pool.toByteArray();
        int pc = sortedPlants.size();
        int ic = dedupItems.size();
        long totalLong = (long) MBX1_HEADER_BYTES
            + (long) bc * 40L
            + (long) sc * 8L
            + (long) fc * 16L
            + (long) pc * 16L
            + (long) ic * 16L
            + (long) poolBytes.length;
        if (totalLong > MBX1_MAX_BYTES) {
            throw new IllegalArgumentException("MBX1 payload too large: " + totalLong);
        }
        byte[] out = new byte[(int) totalLong];
        int p = 0;
        putLe32(out, p, MBX1_MAGIC); p += 4;
        putLe32(out, p, MBX1_VERSION); p += 4;
        putLe32(out, p, sc); p += 4;
        putLe32(out, p, bc); p += 4;
        putLe32(out, p, fc); p += 4;
        putLe32(out, p, pc); p += 4;
        putLe32(out, p, ic); p += 4;
        putLe32(out, p, poolBytes.length); p += 4;
        putLe32(out, p, 0); p += 4;
        putLe32(out, p, 0); p += 4;

        for (int i = 0; i < bc; i++) {
            MbxBlockEntry b = blocks.get(i);
            int host = (b.hostStateId() >= 0 && b.hostStateId() < sc) ? b.hostStateId() : MBX1_HOST_SELF;
            putLe64(out, p, b.blockHash()); p += 8;
            putLe64(out, p, b.blockItemHash()); p += 8;
            putLe64(out, p, b.cloneItemHash()); p += 8;
            putLe32(out, p, host); p += 4;
            putLe32(out, p, blockClassOff[i]); p += 4;
            putLe32(out, p, blockClassLen[i]); p += 4;
            putLe32(out, p, b.metaFlags() & 0x07); p += 4;
        }
        for (int i = 0; i < sc; i++) {
            MbxStateEntry s = states.get(i);
            if (s == null || (s.stateFlags() & MBX1_STATE_KNOWN) == 0) {
                p += 8;
                continue;
            }
            putLe32(out, p, s.blockId());
            out[p + 4] = (byte) Math.clamp(s.lightEmission(), 0, 15);
            out[p + 5] = (byte) (s.stateFlags() & 0x07);
            putLe16(out, p + 6, s.fluidIndex1Based());
            p += 8;
        }
        for (int i = 0; i < fc; i++) {
            MbxFluidEntry f = fluids.get(i);
            putLe64(out, p, f.fluidHash()); p += 8;
            putLe64(out, p, f.bucketItemHash()); p += 8;
        }
        for (int i = 0; i < pc; i++) {
            MbxPlantEntry pl = sortedPlants.get(i);
            putLe32(out, p, pl.stateId());
            putLe32(out, p + 4, (pl.replantStateId() >= 0 && pl.replantStateId() < sc) ? pl.replantStateId() : 0);
            putLe16(out, p + 8, Math.clamp(pl.age(), 0, 0xFFFF));
            putLe16(out, p + 10, Math.clamp(pl.maxAge(), 0, 0xFFFF));
            out[p + 12] = (byte) pl.kind();
            out[p + 13] = (byte) (pl.flags() & 0x03);
            putLe16(out, p + 14, 0);
            p += 16;
        }
        for (int i = 0; i < ic; i++) {
            MbxItemMapEntry im = dedupItems.get(i);
            putLe64(out, p, im.itemHash());
            putLe32(out, p + 8, im.defaultStateId());
            putLe32(out, p + 12, 0);
            p += 16;
        }
        System.arraycopy(poolBytes, 0, out, p, poolBytes.length);
        return out;
    }

    public static int getLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static int getLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    public static long getLe64(byte[] b, int off) {
        return Integer.toUnsignedLong(getLe32(b, off))
            | (Integer.toUnsignedLong(getLe32(b, off + 4)) << 32);
    }

    public static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    public static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    public static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }
}