package com.marrow.hostcore;

/**
 * Immutable decoded {@code MENB} v1 entity-base record attached to a {@link McntDefs.EntityDef}
 * from the optional trailing {@code MCNT} v1 table at {@code TBL_BIOME + 12} ({@code 0xEC}).
 *
 * <p>Mirrors {@code packages/game/content/entity_base.blood} and fails closed on any
 * out-of-bounds, unaligned, unsorted, reserved-bit, or malformed entry.
 */
public final class EntityBase {
    /** {@code MCNT} header flag bit indicating an optional trailing {@code MENB} table ({@code 1 << 12}). */
    public static final int CONTENT_FLAG_ENTITY_BASES = 1 << 12;
    /** Table directory index whose {@code +12} slot stores the {@code MENB} offset ({@code TBL_BIOME = 10}). */
    public static final int TBL_BIOME = 10;
    /** Byte offset of the {@code MENB} table pointer inside {@code MCNT} ({@code 0xEC}). */
    public static final int MCNT_MENB_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_BIOME * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** Little-endian {@code "MENB"} magic word ({@code 0x424E454D}). */
    public static final int MAGIC = 0x424E_454D;
    /** Supported {@code MENB} format version ({@code 1}). */
    public static final int VERSION = 1;
    /** Fixed {@code MENB} header size in bytes ({@code 16}). */
    public static final int HEADER_BYTES = 16;
    /** Fixed {@code MENB} entry stride in bytes ({@code 40}). */
    public static final int ENTRY_STRIDE = 40;

    public static final int KIND_NONE = 0;
    public static final int KIND_THROWN_ITEM = 1;
    public static final int KIND_ARROW = 2;
    public static final int KIND_THROWN_WEAPON = 3;
    public static final int KIND_FUSED_THROWN = 4;
    public static final int KIND_BOAT = 5;
    public static final int KIND_CHEST_BOAT = 6;
    public static final int KIND_ZOMBIE = 7;
    public static final int KIND_SLIME = 8;
    public static final int KIND_ARMOR_STAND = 9;
    public static final int KIND_ITEM_FRAME = 10;
    public static final int KIND_MAX = 10;

    public static final int FLAG_FULL_BRIGHT = 1 << 0;
    public static final int FLAG_NO_DISPENSE = 1 << 1;
    public static final int FLAG_NO_GRAVITY = 1 << 2;
    public static final int FLAG_TICK_HOOK = 1 << 3;
    public static final int FLAG_BOUNCE = 1 << 4;
    public static final int FLAG_NO_DESPAWN = 1 << 5;
    public static final int FLAGS_MASK = 0x3F;

    public static final int MAX_BREAK_PARTICLES = 64;

    /** Shared default instance representing {@link #KIND_NONE} ({@code MarrowEntity}). */
    public static final EntityBase NONE = new EntityBase(KIND_NONE, 0, 0, 0.0f, 0.0f, 0.0f, 0L, 0L);

    public final int kind;
    public final int breakParticleCount;
    public final int flags;
    public final float hitDamage;
    public final float gravity;
    public final float renderScale;
    public final long defaultItemHash;
    public final long hitSoundHash;

    public EntityBase(
        int kind,
        int breakParticleCount,
        int flags,
        float hitDamage,
        float gravity,
        float renderScale,
        long defaultItemHash,
        long hitSoundHash
    ) {
        this.kind = kind;
        this.breakParticleCount = breakParticleCount;
        this.flags = flags;
        this.hitDamage = hitDamage;
        this.gravity = gravity;
        this.renderScale = renderScale;
        this.defaultItemHash = defaultItemHash;
        this.hitSoundHash = hitSoundHash;
    }

    public boolean isNone() { return kind == KIND_NONE; }
    public boolean isThrownItem() { return kind == KIND_THROWN_ITEM; }
    public boolean isArrow() { return kind == KIND_ARROW; }
    public boolean isThrownWeapon() { return kind == KIND_THROWN_WEAPON; }
    public boolean isFusedThrown() { return kind == KIND_FUSED_THROWN; }
    public boolean isBoat() { return kind == KIND_BOAT; }
    public boolean isChestBoat() { return kind == KIND_CHEST_BOAT; }
    public boolean isAnyBoat() { return kind == KIND_BOAT || kind == KIND_CHEST_BOAT; }
    public boolean isZombie() { return kind == KIND_ZOMBIE; }
    public boolean isCustomProjectile() { return kind == KIND_ARROW || kind == KIND_THROWN_WEAPON || kind == KIND_FUSED_THROWN; }
    public boolean isSlime() { return kind == KIND_SLIME; }
    public boolean isArmorStand() { return kind == KIND_ARMOR_STAND; }
    public boolean isItemFrame() { return kind == KIND_ITEM_FRAME; }
    public boolean isExtendedBase() { return kind == KIND_SLIME || kind == KIND_ARMOR_STAND || kind == KIND_ITEM_FRAME; }
    public boolean fullBright() { return (flags & FLAG_FULL_BRIGHT) != 0; }
    public boolean autoDispense() { return (flags & FLAG_NO_DISPENSE) == 0; }
    public boolean noGravity() { return (flags & FLAG_NO_GRAVITY) != 0; }
    public boolean tickHook() { return (flags & FLAG_TICK_HOOK) != 0; }
    public boolean bounce() { return (flags & FLAG_BOUNCE) != 0; }
    public boolean noDespawn() { return (flags & FLAG_NO_DESPAWN) != 0; }
    public float effectiveRenderScale() { return renderScale > 0.0f ? renderScale : 1.0f; }

    /**
     * Decodes and attaches any trailing {@code MENB} v1 entries onto {@code entities} in place.
     * No-op when {@link #CONTENT_FLAG_ENTITY_BASES} is clear.
     */
    static void applyFromMcnt(byte[] raw, McntDefs.EntityDef[] entities) {
        int headerFlags = Xxh64.le32(raw, 8);
        if ((headerFlags & CONTENT_FLAG_ENTITY_BASES) == 0) {
            return;
        }
        long total = le64(raw, 16);
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
        long maxEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        if (poolLen > 0) {
            maxEnd = Math.max(maxEnd, poolOff + poolLen);
        }
        for (int t = 0; t < ItemDef88.MCNT_TABLE_COUNT; t++) {
            int db = ItemDef88.MCNT_HEADER_BYTES + t * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            long off = Integer.toUnsignedLong(Xxh64.le32(raw, db));
            long cnt = Integer.toUnsignedLong(Xxh64.le32(raw, db + 4));
            long str = Integer.toUnsignedLong(Xxh64.le32(raw, db + 8));
            if (cnt > 0 && str > 0) {
                if (off > total || cnt > (total - off) / str) {
                    throw new IllegalArgumentException("invalid MCNT: table " + t + " out of bounds");
                }
                maxEnd = Math.max(maxEnd, off + cnt * str);
            }
        }
        long extOff = Integer.toUnsignedLong(Xxh64.le32(raw, MCNT_MENB_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("invalid MCNT: MENB header out of bounds or unaligned: " + extOff);
        }
        int base = (int) extOff;
        if (Xxh64.le32(raw, base) != MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad MENB magic");
        }
        int ver = le16u(raw, base + 4);
        if (ver != VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported MENB version " + ver);
        }
        int stride = le16u(raw, base + 6);
        if (stride != ENTRY_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: bad MENB stride " + stride);
        }
        long count = Integer.toUnsignedLong(Xxh64.le32(raw, base + 8));
        if (Xxh64.le32(raw, base + 12) != 0) {
            throw new IllegalArgumentException("invalid MCNT: non-zero MENB header reserved field");
        }
        if (count > entities.length || count > (total - extOff - HEADER_BYTES) / ENTRY_STRIDE) {
            throw new IllegalArgumentException("invalid MCNT: MENB entries out of bounds");
        }
        int entriesOff = base + HEADER_BYTES;
        long prevIdx = -1L;
        for (int i = 0; i < (int) count; i++) {
            int rec = entriesOff + i * ENTRY_STRIDE;
            long idxL = Integer.toUnsignedLong(Xxh64.le32(raw, rec));
            if (idxL >= entities.length || idxL <= prevIdx) {
                throw new IllegalArgumentException("invalid MCNT: MENB entity_idx out of bounds or unsorted: " + idxL);
            }
            prevIdx = idxL;
            int kind = raw[rec + 4] & 0xFF;
            int particles = raw[rec + 5] & 0xFF;
            int flags = raw[rec + 6] & 0xFF;
            int rsv1 = raw[rec + 7] & 0xFF;
            float dmg = Float.intBitsToFloat(Xxh64.le32(raw, rec + 8));
            float grav = Float.intBitsToFloat(Xxh64.le32(raw, rec + 12));
            float scale = Float.intBitsToFloat(Xxh64.le32(raw, rec + 16));
            int rsv2 = Xxh64.le32(raw, rec + 20);
            long itemHash = le64(raw, rec + 24);
            long soundHash = le64(raw, rec + 32);
            if (rsv1 != 0 || rsv2 != 0
                || kind == KIND_NONE || kind > KIND_MAX
                || particles > MAX_BREAK_PARTICLES
                || (flags & ~FLAGS_MASK) != 0
                || !Float.isFinite(dmg) || dmg < 0.0f
                || !Float.isFinite(grav) || grav < 0.0f
                || !Float.isFinite(scale) || scale < 0.0f || scale > 16.0f
                || ((kind == KIND_THROWN_ITEM || kind == KIND_FUSED_THROWN || kind == KIND_BOAT || kind == KIND_CHEST_BOAT) && itemHash == 0L)) {
                throw new IllegalArgumentException("invalid MCNT: malformed MENB entry for entity " + idxL);
            }
            int idx = (int) idxL;
            entities[idx] = entities[idx].withBase(
                new EntityBase(kind, particles, flags, dmg, grav, scale, itemHash, soundHash));
        }
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static long le64(byte[] d, int i) {
        return (Xxh64.le32(d, i) & 0xFFFF_FFFFL) | ((Xxh64.le32(d, i + 4) & 0xFFFF_FFFFL) << 32);
    }
}
