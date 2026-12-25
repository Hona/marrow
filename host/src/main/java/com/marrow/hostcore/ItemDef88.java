package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Pure Java 8 decoder for all 88 bytes of an {@code MCNT} v1 {@code ItemDef} record
 * ({@code TBL_ITEM = 1}).
 *
 * <p>Exact little-endian wire layout verified against {@code packages/game/content/defs.blood}
 * and {@code packages/game/content/codec.blood} ({@code decode_item}):
 * <pre>
 *   0..8    id_hash        u64 LE   xxh64("ns:path", 0)
 *   8..12   name_off       u32 LE   byte offset in MCNT UTF-8 string pool
 *   12..16  name_len       u32 LE   byte length in MCNT UTF-8 string pool
 *   16..18  max_stack      u16 LE   maximum stack count
 *   18..20  enchantability u16 LE   enchanting table affinity
 *   20..24  durability     u32 LE   maximum durability (0 = indestructible)
 *   24      rarity         u8       RARITY_*
 *   25      category       u8       ITEM_*
 *   26      harvest_tier   u8       harvest tool tier
 *   27      armor_slot     u8       ARMOR_*
 *   28..32  attack_dmg     f32 LE   base melee attack damage bonus
 *   32..36  attack_speed   f32 LE   base melee attack speed modifier
 *   36..40  mining_speed   f32 LE   mining efficiency multiplier
 *   40..44  armor_pts      f32 LE   armor defense points
 *   44..48  toughness      f32 LE   armor toughness rating
 *   48..52  knockback_res  f32 LE   knockback resistance in [0.0, 1.0]
 *   52..54  nutrition      u16 LE   food hunger restoration points
 *   54..56  reserved54     u16 LE   alignment padding (0 in MCNT v1)
 *   56..60  saturation     f32 LE   food saturation modifier
 *   60..64  flags          u32 LE   ITEM_FIREPROOF / ITEM_GLINT / ITEM_STACKABLE_META
 *   64..72  energy_cap     u64 LE   internal energy capacity (FE/J; 0 if non-powered)
 *   72..76  block_id       u32 LE   linked block defId for ITEM_BLOCK_ITEM (0 if none)
 *   76..80  model_id       u32 LE   packed model identifier
 *   80..84  tab_id         u32 LE   creative tab identifier
 *   84..88  reserved84     u32 LE   trailing padding (0 in MCNT v1)
 * </pre>
 *
 * <p>Note: {@code tool_kind_mask} lives on {@code BlockDef}, not {@code ItemDef}.
 */
public final class ItemDef88 {
    /** Fixed serialized byte stride of one {@code ItemDef} record (88 bytes). */
    public static final int STRIDE = 88;

    /** MCNT v1 header magic word ({@code 0x4D434E54}, written little-endian). */
    public static final int MCNT_MAGIC = 0x4D434E54;

    /** MCNT v1 format version (1). */
    public static final int MCNT_VERSION = 1;

    /** MCNT v1 fixed header size (64 bytes). */
    public static final int MCNT_HEADER_BYTES = 64;

    /** MCNT v1 table directory entry size (16 bytes). */
    public static final int MCNT_DIR_ENTRY_BYTES = 16;

    /** MCNT v1 table directory count (16 tables). */
    public static final int MCNT_TABLE_COUNT = 16;

    /** Combined MCNT v1 header + directory byte length (320 bytes). */
    public static final int MCNT_HEADER_AND_DIR_BYTES = 320;

    /** Table directory index for {@code ItemDef} records (1). */
    public static final int TBL_ITEM = 1;

    public static final int OFF_ID_HASH = 0;
    public static final int OFF_NAME_OFF = 8;
    public static final int OFF_NAME_LEN = 12;
    public static final int OFF_MAX_STACK = 16;
    public static final int OFF_ENCHANTABILITY = 18;
    public static final int OFF_DURABILITY = 20;
    public static final int OFF_RARITY = 24;
    public static final int OFF_CATEGORY = 25;
    public static final int OFF_HARVEST_TIER = 26;
    public static final int OFF_ARMOR_SLOT = 27;
    public static final int OFF_ATTACK_DAMAGE = 28;
    public static final int OFF_ATTACK_SPEED = 32;
    public static final int OFF_MINING_SPEED = 36;
    public static final int OFF_ARMOR_DEFENSE = 40;
    public static final int OFF_ARMOR_TOUGHNESS = 44;
    public static final int OFF_KNOCKBACK_RES = 48;
    public static final int OFF_NUTRITION = 52;
    public static final int OFF_RESERVED_54 = 54;
    public static final int OFF_SATURATION = 56;
    public static final int OFF_FLAGS = 60;
    public static final int OFF_ENERGY_CAP = 64;
    public static final int OFF_BLOCK_ID = 72;
    public static final int OFF_MODEL_ID = 76;
    public static final int OFF_TAB_ID = 80;
    public static final int OFF_RESERVED_84 = 84;

    public static final int RARITY_COMMON = 0;
    public static final int RARITY_UNCOMMON = 1;
    public static final int RARITY_RARE = 2;
    public static final int RARITY_EPIC = 3;

    public static final int ITEM_PLAIN = 0;
    public static final int ITEM_TOOL = 1;
    public static final int ITEM_WEAPON = 2;
    public static final int ITEM_ARMOR = 3;
    public static final int ITEM_BOW = 4;
    public static final int ITEM_SHIELD = 5;
    public static final int ITEM_FOOD = 6;
    public static final int ITEM_BUCKET = 7;
    public static final int ITEM_DISK = 8;
    public static final int ITEM_UPGRADE = 9;
    public static final int ITEM_BLOCK_ITEM = 10;

    public static final int ARMOR_NONE = 0;
    public static final int ARMOR_HEAD = 1;
    public static final int ARMOR_CHEST = 2;
    public static final int ARMOR_LEGS = 3;
    public static final int ARMOR_FEET = 4;

    public static final int ITEM_FIREPROOF = 1 << 0;
    public static final int ITEM_GLINT = 1 << 1;
    public static final int ITEM_STACKABLE_META = 1 << 2;
    /** Client-side {@code useOn} returns {@code CONSUME} to stop {@code use()} and offhand fallthrough while still sending the packet. */
    public static final int ITEM_CONSUME_USE_ON_CLIENT = 1 << 3;
    /** Client-side in-air {@code use} returns {@code CONSUME} to stop offhand fallthrough while still sending the packet. */
    public static final int ITEM_CONSUME_USE_CLIENT = 1 << 4;
    /** {@code MarrowBlockItem.useOn} dispatches {@code HOOK_ITEM_ACTION} before placement on all blocks, not only Marrow blocks. */
    public static final int ITEM_USE_ON_HOOK = 1 << 5;
    /** Item cannot be placed inside vanilla container items (shulker boxes, bundles). */
    public static final int ITEM_NO_CONTAINER_NEST = 1 << 6;
    /** Item cannot be used in either input slot of a vanilla anvil ({@code AnvilMenu.createResult} veto). */
    public static final int ITEM_NO_ANVIL = 1 << 7;
    /** Dispatches {@code HOOK_ITEM_ACTION} with {@code EV_FLAG_USE_FIRST} before the clicked block's use handler. */
    public static final int ITEM_USE_FIRST = 1 << 8;
    /** Attaches {@code DataComponents.TOOL} with {@code canDestroyBlocksInCreative = false}. */
    public static final int ITEM_NO_CREATIVE_BREAK = 1 << 9;
    /** Item cannot be placed inside vanilla container items when its {@code DataComponentPatch} is non-empty. */
    public static final int ITEM_NO_CONTAINER_WHEN_META = 1 << 10;

    private static final int MAX_ITEMS = 1_000_000;

    /** Zero-based index inside {@code TBL_ITEM}, or {@code -1} when decoded standalone. */
    public final int defId;
    /** Resolved UTF-8 {@code "ns:path"} identifier, or {@code ""} when unavailable or invalid UTF-8. */
    public final String id;
    public final long idHash;
    public final int nameOff;
    public final int nameLen;
    public final int maxStack;
    public final int enchantability;
    public final int durability;
    public final int rarity;
    public final int category;
    public final int harvestTier;
    public final int armorSlot;
    public final float attackDamage;
    public final float attackSpeed;
    public final float miningSpeed;
    public final float armorDefense;
    public final float armorToughness;
    public final float knockbackRes;
    public final int nutrition;
    public final int reserved54;
    public final float saturation;
    public final int flags;
    public final long energyCap;
    public final int blockId;
    public final int modelId;
    public final int tabId;
    public final int reserved84;
    /** Optional trailing {@code MITX} v1 extended item properties (never {@code null}). */
    public final ItemExtras extras;
    /** Optional trailing {@code MITD} v1 item-display metadata (never {@code null}). */
    public final ItemDisplay display;

    /** Constructs an immutable {@code ItemDef88} covering all 88 serialized bytes. */
    public ItemDef88(
            int defId,
            String id,
            long idHash,
            int nameOff,
            int nameLen,
            int maxStack,
            int enchantability,
            int durability,
            int rarity,
            int category,
            int harvestTier,
            int armorSlot,
            float attackDamage,
            float attackSpeed,
            float miningSpeed,
            float armorDefense,
            float armorToughness,
            float knockbackRes,
            int nutrition,
            int reserved54,
            float saturation,
            int flags,
            long energyCap,
            int blockId,
            int modelId,
            int tabId,
            int reserved84) {
        this.defId = defId;
        this.id = id == null ? "" : id;
        this.idHash = idHash;
        this.nameOff = nameOff;
        this.nameLen = nameLen;
        this.maxStack = maxStack & 0xFFFF;
        this.enchantability = enchantability & 0xFFFF;
        this.durability = durability;
        this.rarity = rarity & 0xFF;
        this.category = category & 0xFF;
        this.harvestTier = harvestTier & 0xFF;
        this.armorSlot = armorSlot & 0xFF;
        this.attackDamage = attackDamage;
        this.attackSpeed = attackSpeed;
        this.miningSpeed = miningSpeed;
        this.armorDefense = armorDefense;
        this.armorToughness = armorToughness;
        this.knockbackRes = knockbackRes;
        this.nutrition = nutrition & 0xFFFF;
        this.reserved54 = reserved54 & 0xFFFF;
        this.saturation = saturation;
        this.flags = flags;
        this.energyCap = energyCap;
        this.blockId = blockId;
        this.modelId = modelId;
        this.tabId = tabId;
        this.reserved84 = reserved84;
        this.extras = ItemExtras.NONE;
        this.display = ItemDisplay.NONE;
    }

    private ItemDef88(ItemDef88 src, int newDefId, int newTabId, ItemExtras newExtras, ItemDisplay newDisplay) {
        this.defId = newDefId;
        this.id = src.id;
        this.idHash = src.idHash;
        this.nameOff = src.nameOff;
        this.nameLen = src.nameLen;
        this.maxStack = src.maxStack;
        this.enchantability = src.enchantability;
        this.durability = src.durability;
        this.rarity = src.rarity;
        this.category = src.category;
        this.harvestTier = src.harvestTier;
        this.armorSlot = src.armorSlot;
        this.attackDamage = src.attackDamage;
        this.attackSpeed = src.attackSpeed;
        this.miningSpeed = src.miningSpeed;
        this.armorDefense = src.armorDefense;
        this.armorToughness = src.armorToughness;
        this.knockbackRes = src.knockbackRes;
        this.nutrition = src.nutrition;
        this.reserved54 = src.reserved54;
        this.saturation = src.saturation;
        this.flags = src.flags;
        this.energyCap = src.energyCap;
        this.blockId = src.blockId;
        this.modelId = src.modelId;
        this.tabId = newTabId;
        this.reserved84 = src.reserved84;
        this.extras = newExtras == null ? ItemExtras.NONE : newExtras;
        this.display = newDisplay == null ? ItemDisplay.NONE : newDisplay;
    }

    /** Decodes a standalone 88-byte {@code ItemDef} record ({@code defId = -1}, {@code id = ""}). */
    public static ItemDef88 decodeRecord(byte[] raw, int offset) {
        return decodeRecord(raw, offset, -1, "");
    }

    /** Decodes an 88-byte {@code ItemDef} record with a caller-supplied {@code defId} and {@code id}. */
    public static ItemDef88 decodeRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE || offset > raw.length - STRIDE) {
            throw new IllegalArgumentException("ItemDef88 buffer out of bounds");
        }
        return new ItemDef88(
                defId,
                id,
                le64(raw, offset + OFF_ID_HASH),
                le32(raw, offset + OFF_NAME_OFF),
                le32(raw, offset + OFF_NAME_LEN),
                le16u(raw, offset + OFF_MAX_STACK),
                le16u(raw, offset + OFF_ENCHANTABILITY),
                le32(raw, offset + OFF_DURABILITY),
                raw[offset + OFF_RARITY] & 0xFF,
                raw[offset + OFF_CATEGORY] & 0xFF,
                raw[offset + OFF_HARVEST_TIER] & 0xFF,
                raw[offset + OFF_ARMOR_SLOT] & 0xFF,
                Float.intBitsToFloat(le32(raw, offset + OFF_ATTACK_DAMAGE)),
                Float.intBitsToFloat(le32(raw, offset + OFF_ATTACK_SPEED)),
                Float.intBitsToFloat(le32(raw, offset + OFF_MINING_SPEED)),
                Float.intBitsToFloat(le32(raw, offset + OFF_ARMOR_DEFENSE)),
                Float.intBitsToFloat(le32(raw, offset + OFF_ARMOR_TOUGHNESS)),
                Float.intBitsToFloat(le32(raw, offset + OFF_KNOCKBACK_RES)),
                le16u(raw, offset + OFF_NUTRITION),
                le16u(raw, offset + OFF_RESERVED_54),
                Float.intBitsToFloat(le32(raw, offset + OFF_SATURATION)),
                le32(raw, offset + OFF_FLAGS),
                le64(raw, offset + OFF_ENERGY_CAP),
                le32(raw, offset + OFF_BLOCK_ID),
                le32(raw, offset + OFF_MODEL_ID),
                le32(raw, offset + OFF_TAB_ID),
                le32(raw, offset + OFF_RESERVED_84));
    }

    /**
     * Decodes an 88-byte {@code ItemDef} record and resolves its UTF-8 {@code id} from the given
     * string pool slice (returning {@code ""} on out-of-bounds or invalid UTF-8, matching
     * {@code content.read_str}).
     */
    public static ItemDef88 decodeRecord(byte[] raw, int offset, int defId,
            byte[] pool, int poolOff, int poolLen) {
        if (raw == null || offset < 0 || raw.length < STRIDE || offset > raw.length - STRIDE) {
            throw new IllegalArgumentException("ItemDef88 buffer out of bounds");
        }
        int nOff = le32(raw, offset + OFF_NAME_OFF);
        int nLen = le32(raw, offset + OFF_NAME_LEN);
        String resolved = resolvePoolString(pool, poolOff, poolLen, nOff, nLen);
        return decodeRecord(raw, offset, defId, resolved);
    }

    /**
     * Returns a copy of this record with {@link #defId} set to {@code newDefId}, or {@code this}
     * when {@code this.defId == newDefId}.
     */
    public ItemDef88 withDefId(int newDefId) {
        if (this.defId == newDefId) {
            return this;
        }
        return new ItemDef88(this, newDefId, tabId, extras, display);
    }

    /**
     * Returns a copy of this record with {@link #tabId} set to {@code newTabId}, or {@code this}
     * when {@code this.tabId == newTabId}.
     */
    public ItemDef88 withTabId(int newTabId) {
        if (this.tabId == newTabId) {
            return this;
        }
        return new ItemDef88(this, defId, newTabId, extras, display);
    }

    /** Returns a copy of this record with {@link #extras} attached. */
    public ItemDef88 withExtras(ItemExtras newExtras) {
        ItemExtras ex = newExtras == null ? ItemExtras.NONE : newExtras;
        return this.extras == ex ? this : new ItemDef88(this, defId, tabId, ex, display);
    }

    /** Returns a copy of this record with {@link #display} attached. */
    public ItemDef88 withDisplay(ItemDisplay newDisplay) {
        ItemDisplay dp = newDisplay == null ? ItemDisplay.NONE : newDisplay;
        return this.display == dp ? this : new ItemDef88(this, defId, tabId, extras, dp);
    }

    /**
     * Decodes the entire {@code TBL_ITEM} table from an {@code MCNT} v1 blob starting at
     * definition index {@code 0}.
     *
     * @throws IllegalArgumentException if the MCNT header, string pool, or item table directory is invalid
     */
    public static ItemDef88[] decodeTableFromMcnt(byte[] mcntRaw) {
        return decodeTableFromMcnt(mcntRaw, 0);
    }

    /**
     * Decodes the entire {@code TBL_ITEM} table from an {@code MCNT} v1 blob, assigning sequential
     * {@link #defId} values starting at {@code baseDefIndex} so multiple unmerged {@code .clot}
     * sections do not collide at index {@code 0}.
     *
     * @param mcntRaw      raw {@code MCNT} v1 bytes.
     * @param baseDefIndex non-negative cumulative offset added to each row's zero-based index.
     * @throws IllegalArgumentException if {@code baseDefIndex} is negative, overflows {@code int},
     *                                  or the MCNT header, string pool, or item table directory is invalid
     */
    public static ItemDef88[] decodeTableFromMcnt(byte[] mcntRaw, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("invalid MCNT: negative baseDefIndex " + baseDefIndex);
        }
        if (mcntRaw == null || mcntRaw.length < MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("invalid MCNT: truncated header");
        }
        if (le32(mcntRaw, 0) != MCNT_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad magic");
        }
        if (le32(mcntRaw, 4) != MCNT_VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported version");
        }
        if (le32(mcntRaw, 12) != MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("invalid MCNT: bad table count");
        }
        long total = le64(mcntRaw, 16);
        if (total < MCNT_HEADER_AND_DIR_BYTES || total > mcntRaw.length) {
            throw new IllegalArgumentException("invalid MCNT: bad total length");
        }
        long poolOff = Integer.toUnsignedLong(le32(mcntRaw, 24));
        long poolLen = Integer.toUnsignedLong(le32(mcntRaw, 28));
        checkRange(poolOff, poolLen, total, "string pool");
        int dirBase = MCNT_HEADER_BYTES + TBL_ITEM * MCNT_DIR_ENTRY_BYTES;
        long itemOff = Integer.toUnsignedLong(le32(mcntRaw, dirBase));
        long itemCnt = Integer.toUnsignedLong(le32(mcntRaw, dirBase + 4));
        int stride = le32(mcntRaw, dirBase + 8);
        if (stride != STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: bad TBL_ITEM stride " + stride);
        }
        if (itemCnt > MAX_ITEMS) {
            throw new IllegalArgumentException("invalid MCNT: TBL_ITEM too large " + itemCnt);
        }
        if ((long) baseDefIndex + itemCnt > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "invalid MCNT: defId overflow for baseDefIndex=" + baseDefIndex + " count=" + itemCnt);
        }
        checkRange(itemOff, itemCnt * STRIDE, total, "TBL_ITEM");
        int count = (int) itemCnt;
        ItemDef88[] out = new ItemDef88[count];
        int base = (int) itemOff;
        int po = (int) poolOff;
        int pl = (int) poolLen;
        for (int i = 0; i < count; i++) {
            out[i] = decodeRecord(mcntRaw, base + i * STRIDE, baseDefIndex + i, mcntRaw, po, pl);
        }
        ItemExtras.applyFromMcnt(mcntRaw, total, po, pl, out);
        ItemDisplay.applyFromMcnt(mcntRaw, total, po, pl, out);
        return out;
    }

    /** Encodes all 88 bytes of this record into {@code dst[offset .. offset + 88)}. */
    public void encodeRecord(byte[] dst, int offset) {
        if (dst == null || offset < 0 || dst.length < STRIDE || offset > dst.length - STRIDE) {
            throw new IllegalArgumentException("ItemDef88 destination buffer out of bounds");
        }
        putI64Le(dst, offset + OFF_ID_HASH, idHash);
        putU32Le(dst, offset + OFF_NAME_OFF, nameOff);
        putU32Le(dst, offset + OFF_NAME_LEN, nameLen);
        putU16Le(dst, offset + OFF_MAX_STACK, maxStack);
        putU16Le(dst, offset + OFF_ENCHANTABILITY, enchantability);
        putU32Le(dst, offset + OFF_DURABILITY, durability);
        dst[offset + OFF_RARITY] = (byte) rarity;
        dst[offset + OFF_CATEGORY] = (byte) category;
        dst[offset + OFF_HARVEST_TIER] = (byte) harvestTier;
        dst[offset + OFF_ARMOR_SLOT] = (byte) armorSlot;
        putU32Le(dst, offset + OFF_ATTACK_DAMAGE, Float.floatToRawIntBits(attackDamage));
        putU32Le(dst, offset + OFF_ATTACK_SPEED, Float.floatToRawIntBits(attackSpeed));
        putU32Le(dst, offset + OFF_MINING_SPEED, Float.floatToRawIntBits(miningSpeed));
        putU32Le(dst, offset + OFF_ARMOR_DEFENSE, Float.floatToRawIntBits(armorDefense));
        putU32Le(dst, offset + OFF_ARMOR_TOUGHNESS, Float.floatToRawIntBits(armorToughness));
        putU32Le(dst, offset + OFF_KNOCKBACK_RES, Float.floatToRawIntBits(knockbackRes));
        putU16Le(dst, offset + OFF_NUTRITION, nutrition);
        putU16Le(dst, offset + OFF_RESERVED_54, reserved54);
        putU32Le(dst, offset + OFF_SATURATION, Float.floatToRawIntBits(saturation));
        putU32Le(dst, offset + OFF_FLAGS, flags);
        putI64Le(dst, offset + OFF_ENERGY_CAP, energyCap);
        putU32Le(dst, offset + OFF_BLOCK_ID, blockId);
        putU32Le(dst, offset + OFF_MODEL_ID, modelId);
        putU32Le(dst, offset + OFF_TAB_ID, tabId);
        putU32Le(dst, offset + OFF_RESERVED_84, reserved84);
    }

    /** Returns a fresh 88-byte little-endian encoding of this record. */
    public byte[] toBytes() {
        byte[] out = new byte[STRIDE];
        encodeRecord(out, 0);
        return out;
    }

    /** Returns {@link #durability} widened as an unsigned 32-bit integer. */
    public long durabilityUnsigned() {
        return Integer.toUnsignedLong(durability);
    }

    /** Returns true when {@link #ITEM_FIREPROOF} is set. */
    public boolean isFireproof() {
        return (flags & ITEM_FIREPROOF) != 0;
    }

    /** Returns true when {@link #ITEM_GLINT} is set. */
    public boolean hasGlint() {
        return (flags & ITEM_GLINT) != 0;
    }

    /** Returns true when {@link #ITEM_STACKABLE_META} is set. */
    public boolean isStackableMeta() {
        return (flags & ITEM_STACKABLE_META) != 0;
    }

    /** Returns true when {@link #ITEM_NO_ANVIL} is set. */
    public boolean isNoAnvil() {
        return (flags & ITEM_NO_ANVIL) != 0;
    }

    /** Returns true when both records have identical 88-byte wire values, {@code defId}, and {@code id}. */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ItemDef88)) {
            return false;
        }
        ItemDef88 o = (ItemDef88) obj;
        return defId == o.defId
                && id.equals(o.id)
                && idHash == o.idHash
                && nameOff == o.nameOff
                && nameLen == o.nameLen
                && maxStack == o.maxStack
                && enchantability == o.enchantability
                && durability == o.durability
                && rarity == o.rarity
                && category == o.category
                && harvestTier == o.harvestTier
                && armorSlot == o.armorSlot
                && Float.floatToRawIntBits(attackDamage) == Float.floatToRawIntBits(o.attackDamage)
                && Float.floatToRawIntBits(attackSpeed) == Float.floatToRawIntBits(o.attackSpeed)
                && Float.floatToRawIntBits(miningSpeed) == Float.floatToRawIntBits(o.miningSpeed)
                && Float.floatToRawIntBits(armorDefense) == Float.floatToRawIntBits(o.armorDefense)
                && Float.floatToRawIntBits(armorToughness) == Float.floatToRawIntBits(o.armorToughness)
                && Float.floatToRawIntBits(knockbackRes) == Float.floatToRawIntBits(o.knockbackRes)
                && nutrition == o.nutrition
                && reserved54 == o.reserved54
                && Float.floatToRawIntBits(saturation) == Float.floatToRawIntBits(o.saturation)
                && flags == o.flags
                && energyCap == o.energyCap
                && blockId == o.blockId
                && modelId == o.modelId
                && tabId == o.tabId
                && reserved84 == o.reserved84;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                Integer.valueOf(defId), id, Long.valueOf(idHash),
                Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                Integer.valueOf(maxStack), Integer.valueOf(enchantability),
                Integer.valueOf(durability), Integer.valueOf(rarity),
                Integer.valueOf(category), Integer.valueOf(harvestTier),
                Integer.valueOf(armorSlot),
                Integer.valueOf(Float.floatToRawIntBits(attackDamage)),
                Integer.valueOf(Float.floatToRawIntBits(attackSpeed)),
                Integer.valueOf(Float.floatToRawIntBits(miningSpeed)),
                Integer.valueOf(Float.floatToRawIntBits(armorDefense)),
                Integer.valueOf(Float.floatToRawIntBits(armorToughness)),
                Integer.valueOf(Float.floatToRawIntBits(knockbackRes)),
                Integer.valueOf(nutrition), Integer.valueOf(reserved54),
                Integer.valueOf(Float.floatToRawIntBits(saturation)),
                Integer.valueOf(flags), Long.valueOf(energyCap),
                Integer.valueOf(blockId), Integer.valueOf(modelId),
                Integer.valueOf(tabId), Integer.valueOf(reserved84));
    }

    @Override
    public String toString() {
        return "ItemDef88(defId=" + defId + ", id=" + id + ", stack=" + maxStack
                + ", dur=" + durabilityUnsigned() + ", cat=" + category + ", rarity=" + rarity + ")";
    }

    private static void checkRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException("invalid MCNT: " + name + " out of bounds");
        }
    }

    private static String resolvePoolString(byte[] pool, int poolOff, int poolLen, int nameOff, int nameLen) {
        if (pool == null || nameLen == 0 || poolOff < 0 || poolLen <= 0
                || poolOff > pool.length - poolLen) {
            return "";
        }
        long o = Integer.toUnsignedLong(nameOff);
        long l = Integer.toUnsignedLong(nameLen);
        if (o > poolLen || l > poolLen - o) {
            return "";
        }
        int start = poolOff + (int) o;
        int len = (int) l;
        if (!isValidUtf8(pool, start, len)) {
            return "";
        }
        return new String(pool, start, len, StandardCharsets.UTF_8);
    }

    private static boolean isValidUtf8(byte[] buf, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = buf[i] & 0xFF;
            if (b0 < 0x80) {
                i++;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i + 1 >= end || (buf[i + 1] & 0xC0) != 0x80) {
                    return false;
                }
                i += 2;
            } else if (b0 == 0xE0) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                if (b1 < 0xA0 || b1 > 0xBF || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if ((b0 >= 0xE1 && b0 <= 0xEC) || (b0 >= 0xEE && b0 <= 0xEF)) {
                if (i + 2 >= end || (buf[i + 1] & 0xC0) != 0x80 || (buf[i + 2] & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xED) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                if (b1 < 0x80 || b1 > 0x9F || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xF0) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int b3 = buf[i + 3] & 0xFF;
                if (b1 < 0x90 || b1 > 0xBF || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else if (b0 >= 0xF1 && b0 <= 0xF3) {
                if (i + 3 >= end || (buf[i + 1] & 0xC0) != 0x80
                        || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else if (b0 == 0xF4) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int b3 = buf[i + 3] & 0xFF;
                if (b1 < 0x80 || b1 > 0x8F || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else {
                return false;
            }
        }
        return true;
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
}
