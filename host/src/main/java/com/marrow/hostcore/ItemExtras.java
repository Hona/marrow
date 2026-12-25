package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable decoded {@code MITX} v1 extended item-properties record attached to an
 * {@link ItemDef88} from the optional trailing {@code MCNT} v1 table at
 * {@code TBL_ENCHANTMENT + 12} ({@code 0x9C}).
 *
 * <p>Mirrors {@code packages/game/content/item_extras.blood} and fails closed on any
 * out-of-bounds, unaligned, unsorted, reserved-bit, or malformed entry.
 */
public final class ItemExtras {
    /** {@code MCNT} header flag bit indicating an optional trailing {@code MITX} table ({@code 1 << 8}). */
    public static final int CONTENT_FLAG_ITEM_EXTRAS = 1 << 8;
    /** Table directory index whose {@code +12} slot stores the {@code MITX} offset ({@code TBL_ENCHANTMENT = 5}). */
    public static final int TBL_ENCHANTMENT = 5;
    /** Byte offset of the {@code MITX} table pointer inside {@code MCNT} ({@code 0x9C}). */
    public static final int MCNT_MITX_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_ENCHANTMENT * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** Little-endian {@code "MITX"} magic word ({@code 0x5854494D}). */
    public static final int MAGIC = 0x5854_494D;
    /** Supported {@code MITX} format version ({@code 1}). */
    public static final int VERSION = 1;
    /** Fixed {@code MITX} header size in bytes ({@code 16}). */
    public static final int HEADER_BYTES = 16;
    /** Fixed {@code MITX} sparse entry stride in bytes ({@code 104}). */
    public static final int ENTRY_STRIDE = 104;
    /** Fixed {@code MITX} effect pool entry stride in bytes ({@code 20}). */
    public static final int EFFECT_STRIDE = 20;
    /** Maximum consume or suspicious-stew effects per item ({@code 32}). */
    public static final int MAX_EFFECTS_PER_LIST = 32;
    /** Maximum total effect pool entries per {@code MITX} table ({@code 65535}). */
    public static final int MAX_TOTAL_EFFECTS = 65_535;
    /** Number of optional string-pool references per entry ({@code 9}). */
    public static final int STR_COUNT = 9;

    public static final int FLAG_ALWAYS_EDIBLE = 1 << 0;
    public static final int FLAG_HAS_CONSUMABLE = 1 << 1;
    public static final int FLAG_NO_CONSUME_PARTICLES = 1 << 2;
    public static final int FLAG_NO_CREATIVE_DESTROY = 1 << 3;
    public static final int FLAG_USE_ITEM_DESC_PREFIX = 1 << 4;
    public static final int FLAG_DOUBLE_HIGH = 1 << 5;
    public static final int FLAG_HAS_TOOL_DAMAGE = 1 << 6;
    public static final int FLAG_HAS_WEAPON_DAMAGE = 1 << 7;
    public static final int FLAG_NO_CONTAINER_NEST = 1 << 8;
    public static final int FLAG_EQUIP_UNSWAPPABLE = 1 << 9;
    public static final int FLAG_HAS_ATTACK_KNOCKBACK = 1 << 10;
    public static final int FLAG_NO_REEQUIP_ANIM = 1 << 11;
    public static final int FLAG_NO_BLOCK_TRANSFORM = 1 << 12;
    public static final int FLAG_UPRIGHT_SPEAR_HOLD = 1 << 13;
    public static final int FLAG_INDESTRUCTIBLE_AT_ONE = 1 << 14;
    public static final int FLAG_CAN_SWEEP = 1 << 15;
    public static final int FLAG_EXPLICIT_START_USE = 1 << 16;
    public static final int FLAG_LECTERN_BOOK = 1 << 17;
    public static final int FLAG_NO_BREAK_RESET = 1 << 18;
    public static final int FLAG_DYNAMIC_FUEL = 1 << 19;
    public static final int FLAG_ITEM_ENTITY_FLUID_EVENT = 1 << 20;
    /** Return {@code copyWithCount(1)} of the input stack (keeping data components) as the default crafting remainder. */
    public static final int FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS = 1 << 21;
    public static final int FLAGS_MASK = (1 << 22) - 1;

    public static final int EFF_AMBIENT = 1 << 0;
    public static final int EFF_HIDE_PARTICLES = 1 << 1;
    public static final int EFF_HIDE_ICON = 1 << 2;
    public static final int EFF_FLAGS_MASK = 7;

    public static final int USE_ANIM_NONE = 0;
    public static final int USE_ANIM_EAT = 1;
    public static final int USE_ANIM_DRINK = 2;
    public static final int USE_ANIM_BLOCK = 3;
    public static final int USE_ANIM_BOW = 4;
    public static final int USE_ANIM_TRIDENT = 5;
    public static final int USE_ANIM_CROSSBOW = 6;
    public static final int USE_ANIM_SPYGLASS = 7;
    public static final int USE_ANIM_TOOT_HORN = 8;
    public static final int USE_ANIM_BRUSH = 9;
    public static final int USE_ANIM_BUNDLE = 10;
    public static final int USE_ANIM_SPEAR = 11;
    public static final int USE_ANIM_MAX = 11;

    public static final int COMPOST_BPS_LOW = 3000;
    public static final int COMPOST_BPS_LOW_MEDIUM = 5000;
    public static final int COMPOST_BPS_MEDIUM = 6500;
    public static final int COMPOST_BPS_MEDIUM_HIGH = 8500;
    public static final int COMPOST_BPS_ALWAYS = 10_000;

    /** Shared empty instance for items without an {@code MITX} entry. */
    public static final ItemExtras NONE = new ItemExtras(
        0, 0.0f, 0, 0, 0, USE_ANIM_NONE, 0, 0, 0,
        "", "", "", "", "", "", "", "", "",
        Collections.emptyList(), Collections.emptyList()
    );

    /** One decoded {@code MITX} consume or suspicious-stew status effect entry. */
    public record Effect(String effectId, int durationTicks, int amplifier, int chanceBps, int flags) {
        public boolean ambient() { return (flags & EFF_AMBIENT) != 0; }
        public boolean showParticles() { return (flags & EFF_HIDE_PARTICLES) == 0; }
        public boolean showIcon() { return (flags & EFF_HIDE_ICON) == 0; }
        public float probability() { return Math.clamp(chanceBps / 10_000.0f, 0.0f, 1.0f); }
    }

    public final int flags;
    public final float consumeSeconds;
    public final int fuelBurnTicks;
    public final int continuousUseTicks;
    public final int compostChanceBps;
    public final int useAnim;
    public final int villagerFood;
    public final int toolDamagePerBlock;
    public final int weaponDamagePerAttack;
    /** Signed {@code Attributes.ATTACK_KNOCKBACK} delta in milli-units when {@link #FLAG_HAS_ATTACK_KNOCKBACK} is set. */
    public final int attackKnockbackMilli;
    public final String useRemainder;
    public final String craftRemainder;
    public final String repairId;
    public final String mineableTag;
    public final String blockId;
    public final String dispenseBehavior;
    public final String equipAsset;
    public final String equipSound;
    public final String descKey;
    public final List<Effect> consumeEffects;
    public final List<Effect> stewEffects;

    public ItemExtras(
        int flags,
        float consumeSeconds,
        int fuelBurnTicks,
        int continuousUseTicks,
        int compostChanceBps,
        int useAnim,
        int villagerFood,
        int toolDamagePerBlock,
        int weaponDamagePerAttack,
        String useRemainder,
        String craftRemainder,
        String repairId,
        String mineableTag,
        String blockId,
        String dispenseBehavior,
        String equipAsset,
        String equipSound,
        String descKey,
        List<Effect> consumeEffects,
        List<Effect> stewEffects
    ) {
        this(flags, consumeSeconds, fuelBurnTicks, continuousUseTicks, compostChanceBps, useAnim,
            villagerFood, toolDamagePerBlock, weaponDamagePerAttack, 0,
            useRemainder, craftRemainder, repairId, mineableTag, blockId, dispenseBehavior,
            equipAsset, equipSound, descKey, consumeEffects, stewEffects);
    }

    public ItemExtras(
        int flags,
        float consumeSeconds,
        int fuelBurnTicks,
        int continuousUseTicks,
        int compostChanceBps,
        int useAnim,
        int villagerFood,
        int toolDamagePerBlock,
        int weaponDamagePerAttack,
        int attackKnockbackMilli,
        String useRemainder,
        String craftRemainder,
        String repairId,
        String mineableTag,
        String blockId,
        String dispenseBehavior,
        String equipAsset,
        String equipSound,
        String descKey,
        List<Effect> consumeEffects,
        List<Effect> stewEffects
    ) {
        this.flags = flags;
        this.consumeSeconds = consumeSeconds;
        this.fuelBurnTicks = fuelBurnTicks;
        this.continuousUseTicks = continuousUseTicks;
        this.compostChanceBps = compostChanceBps;
        this.useAnim = useAnim;
        this.villagerFood = villagerFood;
        this.toolDamagePerBlock = toolDamagePerBlock;
        this.weaponDamagePerAttack = weaponDamagePerAttack;
        this.attackKnockbackMilli = attackKnockbackMilli;
        this.useRemainder = useRemainder == null ? "" : useRemainder;
        this.craftRemainder = craftRemainder == null ? "" : craftRemainder;
        this.repairId = repairId == null ? "" : repairId;
        this.mineableTag = mineableTag == null ? "" : mineableTag;
        this.blockId = blockId == null ? "" : blockId;
        this.dispenseBehavior = dispenseBehavior == null ? "" : dispenseBehavior;
        this.equipAsset = equipAsset == null ? "" : equipAsset;
        this.equipSound = equipSound == null ? "" : equipSound;
        this.descKey = descKey == null ? "" : descKey;
        this.consumeEffects = consumeEffects == null ? Collections.emptyList() : List.copyOf(consumeEffects);
        this.stewEffects = stewEffects == null ? Collections.emptyList() : List.copyOf(stewEffects);
    }

    public boolean isNone() {
        return this == NONE;
    }

    public boolean hasFlag(int bit) {
        return (flags & bit) != 0;
    }

    public static boolean isValidCompostBps(int bps) {
        return bps == 0
            || bps == COMPOST_BPS_LOW
            || bps == COMPOST_BPS_LOW_MEDIUM
            || bps == COMPOST_BPS_MEDIUM
            || bps == COMPOST_BPS_MEDIUM_HIGH
            || bps == COMPOST_BPS_ALWAYS;
    }

    /**
     * Decodes and attaches any trailing {@code MITX} v1 entries onto {@code items} in place.
     * No-op when {@link #CONTENT_FLAG_ITEM_EXTRAS} is clear in {@code mcntRaw}'s header flags.
     */
    static void applyFromMcnt(byte[] mcntRaw, long total, int poolOff, int poolLen, ItemDef88[] items) {
        int headerFlags = Xxh64.le32(mcntRaw, 8);
        if ((headerFlags & CONTENT_FLAG_ITEM_EXTRAS) == 0) {
            return;
        }
        long maxEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        if (poolLen > 0) {
            maxEnd = Math.max(maxEnd, (long) poolOff + poolLen);
        }
        for (int t = 0; t < ItemDef88.MCNT_TABLE_COUNT; t++) {
            int db = ItemDef88.MCNT_HEADER_BYTES + t * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            long off = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, db));
            long cnt = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, db + 4));
            long str = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, db + 8));
            if (cnt > 0 && str > 0) {
                if (off > total || cnt > (total - off) / str) {
                    throw new IllegalArgumentException("invalid MCNT: table " + t + " out of bounds");
                }
                maxEnd = Math.max(maxEnd, off + cnt * str);
            }
        }
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, MCNT_MITX_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("invalid MCNT: MITX header out of bounds or unaligned: " + extOff);
        }
        int base = (int) extOff;
        if (Xxh64.le32(mcntRaw, base) != MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad MITX magic");
        }
        int version = le16u(mcntRaw, base + 4);
        if (version != VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported MITX version " + version);
        }
        int stride = le16u(mcntRaw, base + 6);
        if (stride != ENTRY_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: bad MITX stride " + stride);
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, base + 8));
        long effectCount = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, base + 12));
        if (entryCount > items.length || effectCount > MAX_TOTAL_EFFECTS) {
            throw new IllegalArgumentException("invalid MCNT: MITX count out of bounds");
        }
        long rem = total - extOff - HEADER_BYTES;
        if (entryCount > rem / ENTRY_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: MITX entries truncated");
        }
        long entriesBytes = entryCount * ENTRY_STRIDE;
        if (effectCount > (rem - entriesBytes) / EFFECT_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: MITX effects truncated");
        }
        int entriesOff = base + HEADER_BYTES;
        int effOff = entriesOff + (int) entriesBytes;
        long prevIdx = -1L;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * ENTRY_STRIDE;
            long idxL = Integer.toUnsignedLong(Xxh64.le32(mcntRaw, rec));
            if (idxL >= items.length || idxL <= prevIdx) {
                throw new IllegalArgumentException("invalid MCNT: MITX item_idx out of bounds or unsorted: " + idxL);
            }
            prevIdx = idxL;
            int flags = Xxh64.le32(mcntRaw, rec + 4);
            float consumeSec = Float.intBitsToFloat(Xxh64.le32(mcntRaw, rec + 8));
            int fuelTicks = Xxh64.le32(mcntRaw, rec + 12);
            int contTicks = Xxh64.le32(mcntRaw, rec + 16);
            int compostBps = le16u(mcntRaw, rec + 20);
            int useAnim = mcntRaw[rec + 22] & 0xFF;
            int villagerFood = mcntRaw[rec + 23] & 0xFF;
            int toolDmg = mcntRaw[rec + 24] & 0xFF;
            int weaponDmg = mcntRaw[rec + 25] & 0xFF;
            int cCnt = mcntRaw[rec + 26] & 0xFF;
            int sCnt = mcntRaw[rec + 27] & 0xFF;
            int eStart = le16u(mcntRaw, rec + 28);
            int rsv = le16u(mcntRaw, rec + 30);
            boolean hasKb = (flags & FLAG_HAS_ATTACK_KNOCKBACK) != 0;
            int kbMilli = hasKb ? (short) rsv : 0;
            if ((!hasKb && rsv != 0)
                || (flags & ~FLAGS_MASK) != 0
                || !Float.isFinite(consumeSec) || consumeSec < 0.0f
                || !isValidCompostBps(compostBps)
                || useAnim > USE_ANIM_MAX
                || cCnt > MAX_EFFECTS_PER_LIST
                || sCnt > MAX_EFFECTS_PER_LIST) {
                throw new IllegalArgumentException("invalid MCNT: malformed MITX entry for item " + idxL);
            }
            int totEff = cCnt + sCnt;
            if (totEff == 0) {
                if (eStart != 0) {
                    throw new IllegalArgumentException("invalid MCNT: non-zero MITX effect_start with 0 effects");
                }
            } else if ((long) eStart > effectCount || (long) totEff > effectCount - eStart) {
                throw new IllegalArgumentException("invalid MCNT: MITX effect slice out of bounds");
            }
            String[] strs = new String[STR_COUNT];
            for (int fi = 0; fi < STR_COUNT; fi++) {
                int fa = rec + 32 + fi * 8;
                strs[fi] = readOptPoolStr(mcntRaw, poolOff, poolLen, Xxh64.le32(mcntRaw, fa), Xxh64.le32(mcntRaw, fa + 4));
                if (!strs[fi].isEmpty() && !isValidField(fi, strs[fi])) {
                    throw new IllegalArgumentException("invalid MCNT: bad MITX string field " + fi + ": " + strs[fi]);
                }
            }
            List<Effect> cEffs = cCnt == 0 ? Collections.emptyList() : new ArrayList<>(cCnt);
            List<Effect> sEffs = sCnt == 0 ? Collections.emptyList() : new ArrayList<>(sCnt);
            for (int ei = 0; ei < totEff; ei++) {
                int er = effOff + (eStart + ei) * EFFECT_STRIDE;
                int io = Xxh64.le32(mcntRaw, er);
                int il = Xxh64.le32(mcntRaw, er + 4);
                if (il == 0) {
                    throw new IllegalArgumentException("invalid MCNT: empty MITX effect ID");
                }
                String effId = readOptPoolStr(mcntRaw, poolOff, poolLen, io, il);
                int dur = Xxh64.le32(mcntRaw, er + 8);
                int amp = le16u(mcntRaw, er + 12);
                int chance = le16u(mcntRaw, er + 14);
                int ef = mcntRaw[er + 16] & 0xFF;
                boolean isStew = ei >= cCnt;
                if (mcntRaw[er + 17] != 0 || le16u(mcntRaw, er + 18) != 0
                    || !isValidNsId(effId)
                    || (isStew ? dur < 0 : dur < -1)
                    || amp > 255 || chance > 10_000
                    || (ef & ~EFF_FLAGS_MASK) != 0) {
                    throw new IllegalArgumentException("invalid MCNT: malformed MITX effect entry");
                }
                Effect e = new Effect(effId, dur, amp, chance, ef);
                if (isStew) {
                    sEffs.add(e);
                } else {
                    cEffs.add(e);
                }
            }
            int idx = (int) idxL;
            items[idx] = items[idx].withExtras(new ItemExtras(
                flags, consumeSec, fuelTicks, contTicks, compostBps, useAnim, villagerFood,
                toolDmg, weaponDmg, kbMilli,
                strs[0], strs[1], strs[2], strs[3], strs[4], strs[5], strs[6], strs[7], strs[8],
                cEffs, sEffs
            ));
        }
    }

    private static String readOptPoolStr(byte[] raw, int poolOff, int poolLen, int sOff, int sLen) {
        if (sLen == 0) {
            if (sOff != 0) {
                throw new IllegalArgumentException("invalid MCNT: non-zero MITX offset for empty string");
            }
            return "";
        }
        long o = Integer.toUnsignedLong(sOff);
        long l = Integer.toUnsignedLong(sLen);
        if (o > poolLen || l > poolLen - o) {
            throw new IllegalArgumentException("invalid MCNT: MITX string out of pool bounds");
        }
        int start = poolOff + (int) o;
        int len = (int) l;
        if (!ComponentInternBridge.isValidUtf8(raw, start, len)) {
            throw new IllegalArgumentException("invalid MCNT: MITX string is not valid UTF-8");
        }
        return new String(raw, start, len, StandardCharsets.UTF_8);
    }

    private static boolean isValidField(int idx, String s) {
        if (idx == 2 && s.startsWith("#")) {
            return isValidNsId(s.substring(1));
        }
        if (idx == 8) {
            return isValidDescKey(s);
        }
        return isValidNsId(s);
    }

    /** Validates a non-empty {@code desc_key} translation key (at most 256 UTF-8 bytes, no ASCII control chars). */
    static boolean isValidDescKey(String s) {
        if (s == null || s.isEmpty() || s.getBytes(StandardCharsets.UTF_8).length > 256) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    /** Validates a lowercase Minecraft {@code "namespace:path"} identifier with non-empty namespace and path. */
    static boolean isValidNsId(String s) {
        if (s == null) {
            return false;
        }
        int colon = s.indexOf(':');
        if (colon <= 0 || colon >= s.length() - 1 || s.indexOf(':', colon + 1) >= 0) {
            return false;
        }
        for (int i = 0; i < colon; i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        for (int i = colon + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return true;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }
}
