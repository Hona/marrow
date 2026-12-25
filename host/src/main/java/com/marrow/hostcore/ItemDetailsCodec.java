package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Pure-JDK little-endian encoder for bounded {@code MID1} v1 item-stack detail records
 * consumed by {@code world_mirror} ({@code WorldRead.player_item_*}) and the runtime's
 * open-menu mirror ({@code Ui.menu_item_*}).
 *
 * <p>Every text field is truncated on a valid UTF-8 code-point boundary and bounded by both
 * per-field caps and {@link #MAX_TOTAL_TEXT_BYTES} so oversized or malicious books cannot
 * exhaust host or native memory.
 */
public final class ItemDetailsCodec {
    /** Four-byte little-endian magic {@code "MID1"} ({@code 0x3144494D}). */
    public static final int MID1_MAGIC = 0x3144_494D;
    /** Supported {@code MID1} wire format version ({@code 1}). */
    public static final byte MID1_VERSION = 1;
    /** Fixed byte length of every {@code MID1} record header ({@code 20}). */
    public static final int MID1_HEADER_BYTES = 20;
    /** Fixed byte length of the {@code MID1_OP_SET} summary prefix ({@code 40}). */
    public static final int MID1_SET_FIXED_BYTES = 40;
    /** Fixed byte length of one encoded enchantment entry ({@code 12}). */
    public static final int MID1_ENCHANT_BYTES = 12;
    /** Fixed byte length of a standalone {@code ItemDetails} summary ({@code 36}). */
    public static final int SUMMARY_BYTES = 36;

    /** {@code MID1} opcode: clear all stored entries in the target store. */
    public static final byte OP_CLEAR_ALL = 0;
    /** {@code MID1} opcode: clear all stored entries belonging to {@code owner_id}. */
    public static final byte OP_CLEAR_OWNER = 1;
    /** {@code MID1} opcode: clear the single entry {@code (owner_id, slot)}. */
    public static final byte OP_CLEAR_SLOT = 2;
    /** {@code MID1} opcode: insert or replace {@code (owner_id, slot)}. */
    public static final byte OP_SET = 3;

    /** {@code ItemDetails.flags} bit 0: explicit {@code CUSTOM_NAME} component present. */
    public static final int FLAG_CUSTOM_NAME = 1;
    /** {@code ItemDetails.flags} bit 1: {@code UNBREAKABLE} component present. */
    public static final int FLAG_UNBREAKABLE = 2;
    /** {@code ItemDetails.flags} bit 2: other patched components present or metadata truncated. */
    public static final int FLAG_HAS_OTHER = 4;
    /** {@code ItemDetails.flags} bit 3: {@code enchant_count} includes {@code STORED_ENCHANTMENTS}. */
    public static final int FLAG_STORED_ENCHANTS = 8;
    /** {@code ItemDetails.flags} bit 4: stack shows the enchantment glow. */
    public static final int FLAG_GLINT = 16;
    /** Bit shift of the 3-bit {@code DataComponents.EQUIPPABLE} slot code in {@code flags} (bits {@code 5..7}). */
    public static final int FLAG_EQUIP_SLOT_SHIFT = 5;
    /** Bitmask of the 3-bit {@code DataComponents.EQUIPPABLE} slot code in {@code flags} (bits {@code 5..7}). */
    public static final int FLAG_EQUIP_SLOT_MASK = 7 << 5;
    /** Equippable slot code: no {@code EQUIPPABLE} component. */
    public static final int EQUIP_NONE = 0;
    /** Equippable slot code: {@code HEAD} (matches {@link ItemDef88#ARMOR_HEAD}). */
    public static final int EQUIP_HEAD = 1;
    /** Equippable slot code: {@code CHEST} (matches {@link ItemDef88#ARMOR_CHEST}). */
    public static final int EQUIP_CHEST = 2;
    /** Equippable slot code: {@code LEGS} (matches {@link ItemDef88#ARMOR_LEGS}). */
    public static final int EQUIP_LEGS = 3;
    /** Equippable slot code: {@code FEET} (matches {@link ItemDef88#ARMOR_FEET}). */
    public static final int EQUIP_FEET = 4;
    /** Equippable slot code: {@code BODY}. */
    public static final int EQUIP_BODY = 5;
    /** Equippable slot code: {@code SADDLE}. */
    public static final int EQUIP_SADDLE = 6;
    /** Equippable slot code: {@code MAINHAND} or {@code OFFHAND}. */
    public static final int EQUIP_HAND = 7;
    /** {@code ItemDetails.flags} bit 8: {@code TOOLTIP_DISPLAY.hideTooltip()} is {@code true}. */
    public static final int FLAG_HIDE_TOOLTIP = 1 << 8;
    /** {@code ItemDetails.flags} bit 9: {@code CONTAINER} component present. */
    public static final int FLAG_HAS_CONTAINER = 1 << 9;
    /** {@code ItemDetails.flags} bit 10: {@code BUNDLE_CONTENTS} component present. */
    public static final int FLAG_HAS_BUNDLE = 1 << 10;
    /** {@code ItemDetails.flags} bit 11: {@code CONTAINER_LOOT} component present (never unpacked). */
    public static final int FLAG_HAS_LOOT_TABLE = 1 << 11;
    /** {@code ItemDetails.flags} bit 12: {@code BLOCK_ENTITY_DATA} component present. */
    public static final int FLAG_HAS_BLOCK_ENTITY_DATA = 1 << 12;
    /** {@code ItemDetails.flags} bit 13: {@code BLOCK_TRANSFORMER} matches {@code BlockTransformers.SHOVEL}. */
    public static final int FLAG_TRANSFORMER_SHOVEL = 1 << 13;
    /** {@code ItemDetails.flags} bit 14: {@code BLOCK_TRANSFORMER} matches {@code BlockTransformers.AXE}. */
    public static final int FLAG_TRANSFORMER_AXE = 1 << 14;
    /** {@code ItemDetails.flags} bit 15: {@code BLOCK_TRANSFORMER} matches {@code BlockTransformers.HOE}. */
    public static final int FLAG_TRANSFORMER_HOE = 1 << 15;
    /** {@code ItemDetails.flags} bit 16: {@code BLOCK_TRANSFORMER} matches {@code BlockTransformers.HONEYCOMB}. */
    public static final int FLAG_TRANSFORMER_HONEYCOMB = 1 << 16;
    /** {@code ItemDetails.flags} bit 17: stack carries {@code DataComponents.GLIDER}. */
    public static final int FLAG_GLIDER = 1 << 17;
    /** {@code ItemDetails.flags} bit 18: stack carries {@code DataComponents.DEATH_PROTECTION}. */
    public static final int FLAG_DEATH_PROTECTION = 1 << 18;
    /** {@code ItemDetails.flags} bit 19: stack carries an enchantment with {@code PREVENT_ARMOR_CHANGE}. */
    public static final int FLAG_PREVENT_ARMOR_CHANGE = 1 << 19;
    /** {@code ItemDetails.flags} bit 20: stack carries an enchantment with {@code PREVENT_EQUIPMENT_DROP}. */
    public static final int FLAG_PREVENT_EQUIPMENT_DROP = 1 << 20;
    /** {@code ItemDetails.flags} bit 21: stack cannot be placed inside container items. */
    public static final int FLAG_NO_CONTAINER_NEST = 1 << 21;
    /** Bitmask of all defined {@code FLAG_*} bits (including {@link #FLAG_EQUIP_SLOT_MASK}). */
    public static final int FLAG_MASK = 0x003F_FFFF;

    /** Maximum enchantments encoded per stack ({@code 64}). */
    public static final int MAX_ENCHANTMENTS = 64;
    /** Maximum lore lines encoded per stack ({@code 64}). */
    public static final int MAX_LORE_LINES = 64;
    /** Maximum book pages encoded per stack ({@code 100}). */
    public static final int MAX_BOOK_PAGES = 100;
    /** Maximum UTF-8 bytes for display name or custom name ({@code 512}). */
    public static final int MAX_NAME_BYTES = 512;
    /** Maximum UTF-8 bytes for written book title ({@code 256}). */
    public static final int MAX_TITLE_BYTES = 256;
    /** Maximum UTF-8 bytes for written book author ({@code 256}). */
    public static final int MAX_AUTHOR_BYTES = 256;
    /** Maximum UTF-8 bytes for a single lore line ({@code 512}). */
    public static final int MAX_LORE_LINE_BYTES = 512;
    /** Maximum UTF-8 bytes for a single book page ({@code 1024}). */
    public static final int MAX_BOOK_PAGE_BYTES = 1024;
    /** Maximum combined UTF-8 text bytes across all text fields of one stack ({@code 32 KiB}). */
    public static final int MAX_TOTAL_TEXT_BYTES = 32_768;
    /** Custom data length marking data that did not fit in {@link #MAX_TOTAL_TEXT_BYTES}; no bytes follow it. */
    public static final int CUSTOM_DATA_TOO_LARGE = 0xFFFF;
    /** Hard upper bound on one {@code MID1} record ({@code 36 KiB}). */
    public static final int MID1_MAX_RECORD_BYTES = 36_864;

    private static final byte[] EMPTY_BYTES = new byte[0];

    private ItemDetailsCodec() {}

    /**
     * Encodes a 20-byte {@code MID1} control record ({@link #OP_CLEAR_ALL},
     * {@link #OP_CLEAR_OWNER}, or {@link #OP_CLEAR_SLOT}) at {@code dst[off..off+20]}.
     *
     * @return {@link #MID1_HEADER_BYTES} ({@code 20}), or {@code 0} when arguments are invalid
     */
    public static int encodeControl(byte[] dst, int off, byte op, long ownerId, int slot) {
        if (dst == null || off < 0 || dst.length - off < MID1_HEADER_BYTES
            || op < OP_CLEAR_ALL || op > OP_CLEAR_SLOT || slot < 0) {
            return 0;
        }
        ComponentInternBridge.putI32Le(dst, off, MID1_MAGIC);
        dst[off + 4] = MID1_VERSION;
        dst[off + 5] = op;
        ComponentInternBridge.putU16Le(dst, off + 6, 0);
        ComponentInternBridge.putI64Le(dst, off + 8, ownerId);
        ComponentInternBridge.putI32Le(dst, off + 16, slot);
        return MID1_HEADER_BYTES;
    }

    /**
     * Returns the largest byte offset {@code <= min(len, limit)} that does not split a
     * multi-byte UTF-8 sequence in {@code buf[0..len)}.
     */
    public static int utf8FloorBoundary(byte[] buf, int len, int limit) {
        if (buf == null || len <= 0 || limit <= 0) {
            return 0;
        }
        int end = Math.min(len, buf.length);
        if (limit >= end) {
            return end;
        }
        int cut = limit;
        // If buf[cut] is a continuation byte (10xxxxxx), step back to the sequence's lead byte.
        while (cut > 0 && (buf[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return cut;
    }

    /**
     * Encodes {@code s} as UTF-8 truncated on a valid code-point boundary to at most
     * {@code maxBytes} bytes (dropping any trailing unpaired high surrogate before encoding).
     */
    public static byte[] encodeBoundedUtf8(String s, int maxBytes) {
        return toBoundedUtf8(s, maxBytes, null);
    }

    /**
     * Encodes a 36-byte standalone {@code ItemDetails} summary at {@code dst[off..off+36]},
     * matching {@code marrow.encode_item_details} and {@code EEX1}'s per-hand summary layout.
     *
     * @return {@link #SUMMARY_BYTES} ({@code 36}), or {@code 0} when {@code dst} is null/too small
     */
    public static int encodeSummary(
        byte[] dst,
        int off,
        int maxStack,
        int damage,
        int maxDamage,
        int flags,
        long potionHash,
        int enchantCount,
        int loreLines,
        int bookPages
    ) {
        if (dst == null || off < 0 || dst.length - off < SUMMARY_BYTES) {
            return 0;
        }
        int cleanMaxStack = Math.max(0, maxStack);
        int cleanMaxDamage = Math.max(0, maxDamage);
        int cleanDamage = cleanMaxDamage > 0 ? Math.max(0, Math.min(damage, cleanMaxDamage)) : 0;
        int cleanFlags = flags & FLAG_MASK;
        int ec = Math.max(0, enchantCount);
        if (ec > MAX_ENCHANTMENTS) {
            ec = MAX_ENCHANTMENTS;
            cleanFlags |= FLAG_HAS_OTHER;
        }
        int lc = Math.max(0, loreLines);
        if (lc > MAX_LORE_LINES) {
            lc = MAX_LORE_LINES;
            cleanFlags |= FLAG_HAS_OTHER;
        }
        int pc = Math.max(0, bookPages);
        if (pc > MAX_BOOK_PAGES) {
            pc = MAX_BOOK_PAGES;
            cleanFlags |= FLAG_HAS_OTHER;
        }
        ComponentInternBridge.putI32Le(dst, off, cleanMaxStack);
        ComponentInternBridge.putI32Le(dst, off + 4, cleanDamage);
        ComponentInternBridge.putI32Le(dst, off + 8, cleanMaxDamage);
        ComponentInternBridge.putI32Le(dst, off + 12, cleanFlags);
        ComponentInternBridge.putI64Le(dst, off + 16, potionHash);
        ComponentInternBridge.putI32Le(dst, off + 24, ec);
        ComponentInternBridge.putI32Le(dst, off + 28, lc);
        ComponentInternBridge.putI32Le(dst, off + 32, pc);
        return SUMMARY_BYTES;
    }

    /**
     * Extracts the 36-byte {@code ItemDetails} summary from an already-encoded
     * {@link #OP_SET} {@code MID1} record in {@code mid1[0..mid1Len)} into {@code dst[off..off+36]}.
     *
     * @return {@link #SUMMARY_BYTES} ({@code 36}), or {@code 0} when inputs are invalid
     */
    public static int copySummaryFromMid1Set(byte[] mid1, int mid1Len, byte[] dst, int off) {
        if (mid1 == null || mid1Len < MID1_HEADER_BYTES + MID1_SET_FIXED_BYTES
            || mid1Len > mid1.length
            || Xxh64.le32(mid1, 0) != MID1_MAGIC
            || mid1[4] != MID1_VERSION
            || mid1[5] != OP_SET) {
            return 0;
        }
        int p = MID1_HEADER_BYTES;
        int maxStack = Xxh64.le32(mid1, p);
        int damage = Xxh64.le32(mid1, p + 4);
        int maxDamage = Xxh64.le32(mid1, p + 8);
        int flags = Xxh64.le32(mid1, p + 12);
        long potionHash = (Xxh64.le32(mid1, p + 16) & 0xFFFF_FFFFL)
            | (((long) Xxh64.le32(mid1, p + 20)) << 32);
        int ec = (mid1[p + 24] & 0xFF) | ((mid1[p + 25] & 0xFF) << 8);
        int lc = (mid1[p + 26] & 0xFF) | ((mid1[p + 27] & 0xFF) << 8);
        int pc = (mid1[p + 28] & 0xFF) | ((mid1[p + 29] & 0xFF) << 8);
        return encodeSummary(dst, off, maxStack, damage, maxDamage, flags, potionHash, ec, lc, pc);
    }

    private static byte[] toBoundedUtf8(String s, int maxBytes, boolean[] truncated) {
        if (s == null || s.isEmpty()) {
            return EMPTY_BYTES;
        }
        if (maxBytes <= 0) {
            if (truncated != null) {
                truncated[0] = true;
            }
            return EMPTY_BYTES;
        }
        String src = s;
        if (src.length() > maxBytes) {
            int cut = maxBytes;
            if (Character.isHighSurrogate(src.charAt(cut - 1))) {
                cut--;
            }
            src = src.substring(0, cut);
            if (truncated != null) {
                truncated[0] = true;
            }
        }
        byte[] raw = src.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= maxBytes) {
            return raw;
        }
        if (truncated != null) {
            truncated[0] = true;
        }
        int keep = utf8FloorBoundary(raw, raw.length, maxBytes);
        if (keep == 0) {
            return EMPTY_BYTES;
        }
        byte[] out = new byte[keep];
        System.arraycopy(raw, 0, out, 0, keep);
        return out;
    }

    /**
     * Encodes one bounded {@code MID1_OP_SET} record into {@code dst} starting at offset {@code 0}.
     *
     * <p>Sets {@link #FLAG_HAS_OTHER} automatically whenever {@code alreadyTruncated} is
     * {@code true} or any enchantment list, lore list, book page list, or UTF-8 text field is
     * truncated to fit the {@code MID1} limits.
     *
     * <p>{@code customData} is written whole or not at all, because a cut compound could pass for a
     * complete one. When {@code customDataTooLarge} is {@code true} or {@code customData} does not
     * fit in the text budget the other fields leave, its length is {@link #CUSTOM_DATA_TOO_LARGE}
     * and {@link #FLAG_HAS_OTHER} is set. {@code null} with {@code customDataTooLarge == false}
     * means the stack has none.
     *
     * @return exact number of bytes written, or {@code 0} if {@code dst} is null/too small or
     *     {@code slot < 0}
     */
    public static int encodeSet(
        byte[] dst,
        long ownerId,
        int slot,
        int maxStack,
        int damage,
        int maxDamage,
        int flags,
        long potionHash,
        long[] enchantHashes,
        int[] enchantLevels,
        int enchantCount,
        String displayName,
        String customName,
        String bookTitle,
        String bookAuthor,
        List<String> lore,
        List<String> pages,
        String customData,
        boolean customDataTooLarge,
        boolean alreadyTruncated
    ) {
        if (dst == null || slot < 0 || dst.length < MID1_HEADER_BYTES + MID1_SET_FIXED_BYTES) {
            return 0;
        }
        boolean[] trunc = new boolean[] { alreadyTruncated };
        int rawEnch = Math.max(0, enchantCount);
        if (enchantHashes == null || enchantLevels == null) {
            if (rawEnch > 0) {
                return 0;
            }
            rawEnch = 0;
        } else {
            rawEnch = Math.min(rawEnch, Math.min(enchantHashes.length, enchantLevels.length));
        }
        int ec = rawEnch;
        if (ec > MAX_ENCHANTMENTS) {
            ec = MAX_ENCHANTMENTS;
            trunc[0] = true;
        }

        int rem = MAX_TOTAL_TEXT_BYTES;
        byte[] dispBytes = toBoundedUtf8(displayName, Math.min(MAX_NAME_BYTES, rem), trunc);
        rem -= dispBytes.length;
        byte[] custBytes = toBoundedUtf8(customName, Math.min(MAX_NAME_BYTES, rem), trunc);
        rem -= custBytes.length;
        byte[] titleBytes = toBoundedUtf8(bookTitle, Math.min(MAX_TITLE_BYTES, rem), trunc);
        rem -= titleBytes.length;
        byte[] authBytes = toBoundedUtf8(bookAuthor, Math.min(MAX_AUTHOR_BYTES, rem), trunc);
        rem -= authBytes.length;

        int rawLore = lore != null ? lore.size() : 0;
        int loreCap = Math.min(rawLore, MAX_LORE_LINES);
        if (rawLore > MAX_LORE_LINES) {
            trunc[0] = true;
        }
        byte[][] loreBytes = loreCap > 0 ? new byte[loreCap][] : null;
        int lc = 0;
        boolean budgetHit = false;
        for (int i = 0; i < loreCap; i++) {
            String line = lore.get(i);
            if (line == null || line.isEmpty()) {
                if (budgetHit) {
                    trunc[0] = true;
                    break;
                }
                loreBytes[lc++] = EMPTY_BYTES;
                continue;
            }
            if (rem <= 0) {
                trunc[0] = true;
                budgetHit = true;
                break;
            }
            int lineCap = Math.min(MAX_LORE_LINE_BYTES, rem);
            boolean[] lineTrunc = new boolean[1];
            byte[] encoded = toBoundedUtf8(line, lineCap, lineTrunc);
            if (lineTrunc[0]) {
                trunc[0] = true;
                if (lineCap == rem && rem < MAX_LORE_LINE_BYTES) {
                    budgetHit = true;
                }
            }
            if (encoded.length == 0) {
                budgetHit = true;
                break;
            }
            loreBytes[lc++] = encoded;
            rem -= encoded.length;
            if (budgetHit) {
                if (i + 1 < loreCap) {
                    trunc[0] = true;
                }
                break;
            }
        }

        int rawPages = pages != null ? pages.size() : 0;
        int pageCap = Math.min(rawPages, MAX_BOOK_PAGES);
        if (rawPages > MAX_BOOK_PAGES) {
            trunc[0] = true;
        }
        byte[][] pageBytes = pageCap > 0 ? new byte[pageCap][] : null;
        int pc = 0;
        for (int i = 0; i < pageCap; i++) {
            String page = pages.get(i);
            if (page == null || page.isEmpty()) {
                if (budgetHit) {
                    trunc[0] = true;
                    break;
                }
                pageBytes[pc++] = EMPTY_BYTES;
                continue;
            }
            if (rem <= 0) {
                trunc[0] = true;
                budgetHit = true;
                break;
            }
            int pCap = Math.min(MAX_BOOK_PAGE_BYTES, rem);
            boolean[] pageTrunc = new boolean[1];
            byte[] encoded = toBoundedUtf8(page, pCap, pageTrunc);
            if (pageTrunc[0]) {
                trunc[0] = true;
                if (pCap == rem && rem < MAX_BOOK_PAGE_BYTES) {
                    budgetHit = true;
                }
            }
            if (encoded.length == 0) {
                budgetHit = true;
                break;
            }
            pageBytes[pc++] = encoded;
            rem -= encoded.length;
            if (budgetHit) {
                if (i + 1 < pageCap) {
                    trunc[0] = true;
                }
                break;
            }
        }

        byte[] dataBytes = EMPTY_BYTES;
        int dataLen = 0;
        if (customDataTooLarge) {
            dataLen = CUSTOM_DATA_TOO_LARGE;
            trunc[0] = true;
        } else if (customData != null) {
            byte[] raw = customData.length() <= rem ? customData.getBytes(StandardCharsets.UTF_8) : null;
            if (raw != null && raw.length <= rem) {
                dataBytes = raw;
                dataLen = raw.length;
                rem -= dataLen;
            } else {
                dataLen = CUSTOM_DATA_TOO_LARGE;
                trunc[0] = true;
            }
        }

        int totalText = MAX_TOTAL_TEXT_BYTES - rem;
        int total = MID1_HEADER_BYTES
            + MID1_SET_FIXED_BYTES
            + ec * MID1_ENCHANT_BYTES
            + (lc + pc) * 2
            + totalText;
        if (total > MID1_MAX_RECORD_BYTES || total > dst.length) {
            return 0;
        }

        int cleanFlags = flags & FLAG_MASK;
        if (trunc[0]) {
            cleanFlags |= FLAG_HAS_OTHER;
        }
        int cleanMaxStack = Math.max(0, maxStack);
        int cleanMaxDamage = Math.max(0, maxDamage);
        int cleanDamage = cleanMaxDamage > 0 ? Math.max(0, Math.min(damage, cleanMaxDamage)) : 0;

        ComponentInternBridge.putI32Le(dst, 0, MID1_MAGIC);
        dst[4] = MID1_VERSION;
        dst[5] = OP_SET;
        ComponentInternBridge.putU16Le(dst, 6, 0);
        ComponentInternBridge.putI64Le(dst, 8, ownerId);
        ComponentInternBridge.putI32Le(dst, 16, slot);

        int p = MID1_HEADER_BYTES;
        ComponentInternBridge.putI32Le(dst, p, cleanMaxStack);
        ComponentInternBridge.putI32Le(dst, p + 4, cleanDamage);
        ComponentInternBridge.putI32Le(dst, p + 8, cleanMaxDamage);
        ComponentInternBridge.putI32Le(dst, p + 12, cleanFlags);
        ComponentInternBridge.putI64Le(dst, p + 16, potionHash);
        ComponentInternBridge.putU16Le(dst, p + 24, ec);
        ComponentInternBridge.putU16Le(dst, p + 26, lc);
        ComponentInternBridge.putU16Le(dst, p + 28, pc);
        ComponentInternBridge.putU16Le(dst, p + 30, dispBytes.length);
        ComponentInternBridge.putU16Le(dst, p + 32, custBytes.length);
        ComponentInternBridge.putU16Le(dst, p + 34, titleBytes.length);
        ComponentInternBridge.putU16Le(dst, p + 36, authBytes.length);
        ComponentInternBridge.putU16Le(dst, p + 38, dataLen);

        int cur = p + MID1_SET_FIXED_BYTES;
        for (int i = 0; i < ec; i++) {
            ComponentInternBridge.putI64Le(dst, cur, enchantHashes[i]);
            ComponentInternBridge.putI32Le(dst, cur + 8, Math.max(0, enchantLevels[i]));
            cur += MID1_ENCHANT_BYTES;
        }
        for (int i = 0; i < lc; i++) {
            ComponentInternBridge.putU16Le(dst, cur, loreBytes[i].length);
            cur += 2;
        }
        for (int i = 0; i < pc; i++) {
            ComponentInternBridge.putU16Le(dst, cur, pageBytes[i].length);
            cur += 2;
        }
        cur = copyInto(dst, cur, dispBytes);
        cur = copyInto(dst, cur, custBytes);
        cur = copyInto(dst, cur, titleBytes);
        cur = copyInto(dst, cur, authBytes);
        for (int i = 0; i < lc; i++) {
            cur = copyInto(dst, cur, loreBytes[i]);
        }
        for (int i = 0; i < pc; i++) {
            cur = copyInto(dst, cur, pageBytes[i]);
        }
        return copyInto(dst, cur, dataBytes);
    }

    private static int copyInto(byte[] dst, int off, byte[] src) {
        if (src.length > 0) {
            System.arraycopy(src, 0, dst, off, src.length);
        }
        return off + src.length;
    }
}
