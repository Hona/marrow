package com.marrow.hostcore;

/**
 * Pure {@code java.base} constants and wire-layout helpers for client particles, per-mod particle
 * filters, biome climate, heightmaps, block tints, entity visual metadata, item attribute modifier
 * queries, and bounded client damage/block event rings.
 *
 * <p>Owns the canonical {@code CFG_HOST_SYNC_CALL} reserved range {@code 400..499}
 * (verified across Java and Blood by {@code SyncOpRegistryTest}).
 */
public final class ClientVfxCodec {
    private ClientVfxCodec() {}

    /** Inclusive start of the {@link ClientVfxCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_VFX_SYNC_OP_BASE = 400;
    /** Inclusive end of the {@link ClientVfxCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_VFX_SYNC_OP_END = 499;

    // ---- Client-only sync ops (400..409) ----

    /** Spawn one client-only particle via {@code ClientLevel.addParticle} with filter re-entry bypass. */
    public static final int SYNC_OP_SPAWN_CLIENT_PARTICLE = 400;
    /** Set or clear a mod slot's client particle suppress/intercept filter. */
    public static final int SYNC_OP_SET_PARTICLE_FILTER = 401;
    /** Drain intercepted particles queued for one mod slot. */
    public static final int SYNC_OP_POLL_INTERCEPTED_PARTICLES = 402;
    /** Thread-safely clear one mod slot's particle filter and queued intercepts on unload/quarantine. */
    public static final int SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT = 403;
    /** Query {@code BlockColors.getTintSource(state, idx).colorInWorld(state, level, pos)}. */
    public static final int SYNC_OP_BLOCK_TINT_AT = 404;
    /** Read bounded client-side entity damage events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_DAMAGE_EVENTS = 405;
    /** Read bounded client-side block attack/destroy/leaf-decay events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_BLOCK_EVENTS = 406;
    /** Set or clear one mod slot's vanilla weather suppression bitmask. */
    public static final int SYNC_OP_SET_WEATHER_SUPPRESS = 407;
    /** Set or clear one mod slot's client {@code SingleQuadParticle} tint rule. */
    public static final int SYNC_OP_SET_PARTICLE_TINT_RULE = 408;
    /** Set one mod slot's per-tick client particle wind acceleration and optional clear flags. */
    public static final int SYNC_OP_SET_CLIENT_PARTICLE_WIND = 409;

    // ---- Common (client + server) sync ops (410..413) ----

    /** Query a loaded chunk's {@code Heightmap.Types} Y coordinate. */
    public static final int SYNC_OP_HEIGHTMAP_Y = 410;
    /** Query biome precipitation, temperature, sea level, and (on client) blended {@code BiomeColors}. */
    public static final int SYNC_OP_BIOME_CLIMATE_AT = 411;
    /** Query an entity's variant registry-key hash, cube-mob size, and extra {@code ENTITY_FLAG_*} bits. */
    public static final int SYNC_OP_ENTITY_VISUAL_META = 412;
    /** Query an item's effective {@code DataComponents.ATTRIBUTE_MODIFIERS} value for an attribute and slot. */
    public static final int SYNC_OP_ITEM_ATTRIBUTE_MODIFIER = 413;

    /** Returns {@code true} when {@code op} is a client-only {@link ClientVfxCodec} sync op. */
    public static boolean isClientSyncOp(int op) {
        return op >= SYNC_OP_SPAWN_CLIENT_PARTICLE && op <= SYNC_OP_SET_CLIENT_PARTICLE_WIND;
    }

    /** Returns {@code true} when {@code op} is a common (client or server) {@link ClientVfxCodec} sync op. */
    public static boolean isCommonSyncOp(int op) {
        return op >= SYNC_OP_HEIGHTMAP_Y && op <= SYNC_OP_ITEM_ATTRIBUTE_MODIFIER;
    }

    // ---- Gpu.spawn_client_particle flags (bits 0..2 match ServerEventCodec.PARTICLE_FLAG_*) ----

    public static final int PARTICLE_FLAG_ITEM = ServerEventCodec.PARTICLE_FLAG_ITEM;
    public static final int PARTICLE_FLAG_OVERRIDE_LIMITER = ServerEventCodec.PARTICLE_FLAG_FORCE;
    public static final int PARTICLE_FLAG_BLOCK = ServerEventCodec.PARTICLE_FLAG_BLOCK;
    public static final int PARTICLE_FLAG_TINT = 1 << 3;
    public static final int PARTICLE_FLAG_ALWAYS_SHOW = 1 << 4;
    public static final int PARTICLE_FLAG_WIND_COUPLED = 1 << 5;
    public static final int CLIENT_PARTICLE_FLAG_MASK =
        PARTICLE_FLAG_ITEM | PARTICLE_FLAG_OVERRIDE_LIMITER | PARTICLE_FLAG_BLOCK
            | PARTICLE_FLAG_TINT | PARTICLE_FLAG_ALWAYS_SHOW | PARTICLE_FLAG_WIND_COUPLED;
    public static final int CLIENT_PARTICLE_MAX_PER_TICK = 1024;
    public static final int SPAWN_CLIENT_PARTICLE_REQ_BYTES = 72;

    // ---- Gpu.set_weather_suppress (407) ----

    public static final int WEATHER_SUPPRESS_RAIN_RENDER = 1 << 0;
    public static final int WEATHER_SUPPRESS_SNOW_RENDER = 1 << 1;
    public static final int WEATHER_SUPPRESS_SPLASH_PARTICLES = 1 << 2;
    public static final int WEATHER_SUPPRESS_RAIN_SOUND = 1 << 3;
    public static final int WEATHER_SUPPRESS_VALID_MASK =
        WEATHER_SUPPRESS_RAIN_RENDER | WEATHER_SUPPRESS_SNOW_RENDER
            | WEATHER_SUPPRESS_SPLASH_PARTICLES | WEATHER_SUPPRESS_RAIN_SOUND;
    public static final int SET_WEATHER_SUPPRESS_SYNC_BYTES = 8;

    // ---- Gpu.set_particle_tint_rule (408) ----

    public static final int PARTICLE_TINT_CLEAR = 0;
    public static final int PARTICLE_TINT_FIXED_RGB = 1;
    public static final int PARTICLE_TINT_BIOME_WATER_LERP = 2;
    public static final int PARTICLE_TINT_MAX_RULES_PER_SLOT = 64;
    public static final int SET_PARTICLE_TINT_RULE_SYNC_BYTES = 24;

    // ---- Gpu.set_client_particle_wind (409) ----

    public static final int PARTICLE_WIND_FLAG_CLEAR_TRACKED = 1 << 0;
    public static final int PARTICLE_WIND_FLAG_CLEAR_ALL = 1 << 1;
    public static final int PARTICLE_WIND_FLAG_MASK =
        PARTICLE_WIND_FLAG_CLEAR_TRACKED | PARTICLE_WIND_FLAG_CLEAR_ALL;
    public static final int PARTICLE_WIND_MAX_TRACKED_PER_SLOT = 1024;
    public static final int PARTICLE_WIND_MAX_AGE_TICKS = 6000;
    public static final float PARTICLE_WIND_MAX_ACCEL = 16.0f;
    public static final float PARTICLE_WIND_MAX_SCALE = 16.0f;
    public static final int SET_CLIENT_PARTICLE_WIND_SYNC_BYTES = 20;

    // ---- Gpu.set_particle_filter / poll_intercepted_particles ----

    public static final int FILTER_MODE_OFF = 0;
    public static final int FILTER_MODE_SUPPRESS = 1;
    public static final int FILTER_MODE_INTERCEPT = 2;

    public static final int FILTER_SCOPE_ALL = 0;
    public static final int FILTER_SCOPE_ANIMATE_TICK = 1 << 0;
    public static final int FILTER_SCOPE_ENTITY_TICK = 1 << 1;
    public static final int FILTER_SCOPE_MASK = FILTER_SCOPE_ANIMATE_TICK | FILTER_SCOPE_ENTITY_TICK;

    public static final int PARTICLE_SRC_OTHER = 0;
    public static final int PARTICLE_SRC_ANIMATE_TICK = 1;
    public static final int PARTICLE_SRC_ENTITY_TICK = 2;

    public static final int FILTER_MAX_HASHES = 128;
    public static final int INTERCEPT_RING_CAP = 256;
    public static final int INTERCEPT_POLL_MAX = 64;
    public static final int INTERCEPTED_PARTICLE_BYTES = 96;

    // ---- WorldRead.heightmap_y ----

    public static final int HEIGHTMAP_WORLD_SURFACE = 0;
    public static final int HEIGHTMAP_OCEAN_FLOOR = 1;
    public static final int HEIGHTMAP_MOTION_BLOCKING = 2;
    public static final int HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES = 3;

    // ---- WorldRead.biome_climate_at ----

    public static final int PRECIP_NONE = 0;
    public static final int PRECIP_RAIN = 1;
    public static final int PRECIP_SNOW = 2;

    public static final int CLIMATE_FLAG_WARM_ENOUGH_TO_RAIN = 1 << 0;
    public static final int CLIMATE_FLAG_HAS_PRECIPITATION = 1 << 1;
    public static final int CLIMATE_FLAG_IS_RAINING_AT = 1 << 2;
    public static final int CLIMATE_FLAG_CAN_HAVE_WEATHER = 1 << 3;
    public static final int CLIMATE_FLAG_BLENDED_TINTS = 1 << 4;
    public static final int BIOME_CLIMATE_BYTES = 40;

    // ---- WorldRead.entity_visual_meta ----

    public static final int ENTITY_VISUAL_META_BYTES = 16;

    // ---- WorldRead.item_attribute_modifier ----

    /** Slot wildcard matching any {@code EquipmentSlotGroup} entry. */
    public static final int ITEM_ATTR_SLOT_ANY = 255;

    // ---- WorldRead.client_damage_events ----

    public static final int CLIENT_DMG_KIND_HURT_CLIENT = 1;
    public static final int CLIENT_DMG_KIND_DAMAGE_EVENT = 2;

    public static final int CLIENT_DMG_FLAG_TARGET_LIVING = 1 << 0;
    public static final int CLIENT_DMG_FLAG_TARGET_ALIVE = 1 << 1;
    public static final int CLIENT_DMG_FLAG_ATTACKER_LIVING = 1 << 2;
    public static final int CLIENT_DMG_FLAG_DIRECT = 1 << 3;
    public static final int CLIENT_DMG_FLAG_PROJECTILE = 1 << 4;
    public static final int CLIENT_DMG_FLAG_HAS_WEAPON_DMG = 1 << 5;

    public static final int CLIENT_DMG_RING_CAP = 128;
    public static final int CLIENT_DMG_POLL_MAX = 64;
    public static final int CLIENT_DMG_EVENT_BYTES = 104;

    // ---- WorldRead.client_block_events ----

    public static final int CLIENT_BLK_EV_ATTACK_START = 1;
    public static final int CLIENT_BLK_EV_LEAF_DECAY = 2;
    public static final int CLIENT_BLK_EV_DESTROY_LOCAL = 3;

    public static final int CLIENT_BLK_FLAG_CREATIVE = 1 << 0;
    public static final int CLIENT_BLK_FLAG_SNEAKING = 1 << 1;

    public static final int CLIENT_BLK_RING_CAP = 256;
    public static final int CLIENT_BLK_POLL_MAX = 128;
    public static final int CLIENT_BLK_EVENT_BYTES = 32;

    /** Returns {@code true} when {@code flags} contains only valid, non-conflicting client-particle bits. */
    public static boolean isValidClientParticleFlags(int flags) {
        if ((flags & ~CLIENT_PARTICLE_FLAG_MASK) != 0) {
            return false;
        }
        int kindBits = flags & (PARTICLE_FLAG_ITEM | PARTICLE_FLAG_BLOCK | PARTICLE_FLAG_TINT);
        return (kindBits & (kindBits - 1)) == 0;
    }

    /** Returns {@code true} when {@code (particleHash, mode, mix)} is a valid particle tint rule. */
    public static boolean isValidParticleTintRule(long particleHash, int mode, float mix) {
        if (mode == PARTICLE_TINT_CLEAR) {
            return true;
        }
        if (particleHash == 0L || mode < PARTICLE_TINT_CLEAR || mode > PARTICLE_TINT_BIOME_WATER_LERP) {
            return false;
        }
        return Float.isFinite(mix) && mix >= 0.0f && mix <= 1.0f;
    }

    /** Returns {@code true} when {@code (ax, ay, az, flags)} is a valid particle wind request. */
    public static boolean isValidParticleWind(float ax, float ay, float az, int flags) {
        return (flags & ~PARTICLE_WIND_FLAG_MASK) == 0
            && Float.isFinite(ax) && Math.abs(ax) <= PARTICLE_WIND_MAX_ACCEL
            && Float.isFinite(ay) && Math.abs(ay) <= PARTICLE_WIND_MAX_ACCEL
            && Float.isFinite(az) && Math.abs(az) <= PARTICLE_WIND_MAX_ACCEL;
    }

    /**
     * Decodes the optional {@code f32} wind scale packed into {@code extra} for
     * {@link #PARTICLE_FLAG_WIND_COUPLED} ({@code 0} bits = {@code 1.0f}; fixed {@code 1.0f} when
     * {@link #PARTICLE_FLAG_ITEM} is set; high 32 bits when {@link #PARTICLE_FLAG_BLOCK} or
     * {@link #PARTICLE_FLAG_TINT} is set; low 32 bits otherwise).
     */
    public static float decodeWindScale(long extra, int flags) {
        if ((flags & PARTICLE_FLAG_ITEM) != 0) {
            return 1.0f;
        }
        int bits = (flags & (PARTICLE_FLAG_BLOCK | PARTICLE_FLAG_TINT)) != 0
            ? (int) (extra >>> 32)
            : (int) extra;
        if (bits == 0) {
            return 1.0f;
        }
        float s = Float.intBitsToFloat(bits);
        if (!Float.isFinite(s)) {
            return 1.0f;
        }
        return Math.clamp(s, -PARTICLE_WIND_MAX_SCALE, PARTICLE_WIND_MAX_SCALE);
    }

    /** Converts {@code 0xRRGGBBAA} to {@code 0xAARRGGBB}. */
    public static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | ((rgba >>> 8) & 0x00FF_FFFF);
    }

    /** Converts {@code 0xAARRGGBB} to {@code 0xRRGGBBAA}. */
    public static int argbToRgba(int argb) {
        return ((argb & 0x00FF_FFFF) << 8) | ((argb >>> 24) & 0xFF);
    }

    /** Encodes a 40-byte {@code BiomeClimate} record into {@code dst[off..off+40]}. */
    public static void encodeBiomeClimate(
        byte[] dst,
        int off,
        int precip,
        int flags,
        float baseTemp,
        int seaLevel,
        int waterRgb,
        int foliageRgb,
        int grassRgb,
        int dryFoliageRgb,
        long biomeHash
    ) {
        dst[off] = (byte) precip;
        dst[off + 1] = (byte) flags;
        dst[off + 2] = 0;
        dst[off + 3] = 0;
        float safeTemp = Float.isFinite(baseTemp) ? baseTemp : 0.0f;
        PlayerOpsCodec.putLe32(dst, off + 4, Float.floatToRawIntBits(safeTemp));
        PlayerOpsCodec.putLe32(dst, off + 8, seaLevel);
        PlayerOpsCodec.putLe32(dst, off + 12, waterRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 16, foliageRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 20, grassRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 24, dryFoliageRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 28, 0);
        PlayerOpsCodec.putLe64(dst, off + 32, biomeHash);
    }

    /** Encodes a 32-byte {@code ClientBlockEvent} record into {@code dst[off..off+32]}. */
    public static void encodeClientBlockEvent(
        byte[] dst,
        int off,
        long seq,
        int dim,
        int x,
        int y,
        int z,
        int stateId,
        int kind,
        int face,
        int flags
    ) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe32(dst, off + 8, dim);
        PlayerOpsCodec.putLe32(dst, off + 12, x);
        PlayerOpsCodec.putLe32(dst, off + 16, y);
        PlayerOpsCodec.putLe32(dst, off + 20, z);
        PlayerOpsCodec.putLe32(dst, off + 24, stateId);
        dst[off + 28] = (byte) kind;
        dst[off + 29] = (byte) face;
        dst[off + 30] = (byte) (flags & 0xFF);
        dst[off + 31] = (byte) ((flags >>> 8) & 0xFF);
    }
}
