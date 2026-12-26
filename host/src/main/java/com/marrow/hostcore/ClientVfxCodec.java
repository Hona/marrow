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

    // ---- Client-only block-scene & world-block sync ops (414..418) ----

    /** Queue immediate in-world textured {@code BlockState} (and optional fluid) draws for this frame. */
    public static final int SYNC_OP_WORLD_BLOCK_DRAW = 414;
    /** Chunked upsert (create/replace/append) of a mod-slot-scoped retained {@code BlockState} scene. */
    public static final int SYNC_OP_BLOCK_SCENE_UPSERT = 415;
    /** Queue one retained {@code BlockState} scene draw in world space for this frame. */
    public static final int SYNC_OP_BLOCK_SCENE_DRAW = 416;
    /** Free one retained {@code BlockState} scene (or all owned by a mod slot when {@code scene_id == 0}). */
    public static final int SYNC_OP_BLOCK_SCENE_FREE = 417;
    /** Queue one in-GUI 3D {@code Ui.block_scene} picture-in-picture preview for this frame. */
    public static final int SYNC_OP_UI_BLOCK_SCENE = 418;
    /** Set or clear one mod slot's 2D client particle wind field. */
    public static final int SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD = 419;
    /** Set or clear one mod slot's vanilla rain/snow column lean ({@code Gpu.set_weather_lean}). */
    public static final int SYNC_OP_SET_WEATHER_LEAN = 420;
    /** Set or clear batched client-side per-position {@code 0xRRGGBBAA} block-tint overrides. */
    public static final int SYNC_OP_SET_BLOCK_TINT_BATCH = 421;
    /** Queue batched in-world 3D miniature entity renders for the current frame ({@code Gpu.world_entity_draw}). */
    public static final int SYNC_OP_WORLD_ENTITY_DRAW = 422;
    /** Replace or clear one mod slot's client-side glowing entity override set ({@code Gpu.set_entity_glow_overrides}). */
    public static final int SYNC_OP_SET_ENTITY_GLOW_OVERRIDES = 423;
    /** Read bounded client-side {@code ClientboundEntityEventPacket} events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_ENTITY_EVENTS = 424;
    /** Read bounded server-sent client sound events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_SOUND_EVENTS = 425;
    /** Query {@code ItemEntity.getAge()} in ticks on client or server ({@code WorldRead.entity_age_ticks}). */
    public static final int SYNC_OP_ENTITY_AGE_TICKS = 426;
    /** Replace or clear one mod slot's client-side hidden entity override set ({@code Gpu.set_entity_hidden_overrides}). */
    public static final int SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES = 427;
    /** Set or clear one mod slot's render-only time-of-day and weather override ({@code Gpu.set_sky_override}). */
    public static final int SYNC_OP_SET_SKY_OVERRIDE = 428;
    /** Maximum entity IDs per mod slot in {@link #SYNC_OP_SET_ENTITY_GLOW_OVERRIDES}. */
    public static final int ENTITY_GLOW_MAX_PER_SLOT = 256;
    /** Maximum entity IDs per mod slot in {@link #SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES}. */
    public static final int ENTITY_HIDDEN_MAX_PER_SLOT = 256;

    /** Maximum {@code (x, y, z)} triples per {@link #SYNC_OP_SET_BLOCK_TINT_BATCH} call. */
    public static final int BLOCK_TINT_BATCH_MAX = 4096;
    /** Maximum active client-side per-position block-tint overrides across all slots. */
    public static final int BLOCK_TINT_MAX_ENTRIES = 65_536;
    /** Highest valid per-layer {@code tint_index} accepted by {@link #SYNC_OP_SET_BLOCK_TINT_BATCH}. */
    public static final int BLOCK_TINT_LAYER_MAX = 7;
    /** Sentinel {@code tint_index} meaning multiply all quads (legacy {@code Gpu.set_block_tint_batch}). */
    public static final int BLOCK_TINT_LAYER_ALL = 0xFF;

    /** Fixed wire byte size of one {@code WorldEntityInstance} record. */
    public static final int WORLD_ENTITY_INSTANCE_BYTES = 48;
    /** Maximum queued {@code Gpu.world_entity_draw} instances per rendered frame across all slots. */
    public static final int WORLD_ENTITY_MAX_PER_FRAME = 256;
    /** {@code WorldEntityInstance.flags} bit 0: normalize to a spawner cage via {@code SpawnerRenderer.submitEntityInSpawner}. */
    public static final int WORLD_ENTITY_FLAG_SPAWNER_FIT = 1 << 0;
    /** {@code WorldEntityInstance.flags} bit 1: render with full-bright packed light instead of world light. */
    public static final int WORLD_ENTITY_FLAG_FULLBRIGHT = 1 << 1;
    /** Bitmask of all valid {@code WorldEntityInstance.flags} bits. */
    public static final int WORLD_ENTITY_FLAGS_MASK =
        WORLD_ENTITY_FLAG_SPAWNER_FIT | WORLD_ENTITY_FLAG_FULLBRIGHT;
    /** Maximum finite {@code WorldEntityInstance.scale}. */
    public static final float WORLD_ENTITY_MAX_SCALE = 64.0f;

    /** Returns {@code true} when {@code op} is a client-only {@link ClientVfxCodec} sync op. */
    public static boolean isClientSyncOp(int op) {
        return (op >= SYNC_OP_SPAWN_CLIENT_PARTICLE && op <= SYNC_OP_SET_CLIENT_PARTICLE_WIND)
            || (op >= SYNC_OP_WORLD_BLOCK_DRAW && op <= SYNC_OP_CLIENT_SOUND_EVENTS)
            || (op >= SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES && op <= SYNC_OP_SET_SKY_OVERRIDE);
    }

    /** Returns {@code true} when {@code op} is a common (client or server) {@link ClientVfxCodec} sync op. */
    public static boolean isCommonSyncOp(int op) {
        return (op >= SYNC_OP_HEIGHTMAP_Y && op <= SYNC_OP_ITEM_ATTRIBUTE_MODIFIER)
            || op == SYNC_OP_ENTITY_AGE_TICKS;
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

    // ---- Gpu.set_weather_lean (420) ----

    public static final float WEATHER_LEAN_MAX = 0.75f;
    public static final int WEATHER_LEAN_TTL_TICKS = 10;
    public static final int SET_WEATHER_LEAN_SYNC_BYTES = 20;

    // ---- Gpu.set_sky_override (428) ----

    /** Sentinel {@code day_time} value meaning leave time of day un-overridden. */
    public static final long SKY_OVERRIDE_TIME_INHERIT = -1L;
    /** Sentinel {@code rain}/{@code thunder} value meaning leave that component un-overridden. */
    public static final float SKY_OVERRIDE_WEATHER_INHERIT = -1.0f;
    /** Wrap period for non-negative {@code day_time} ticks ({@code 8 * 24_000}, one full 8-phase lunar cycle). */
    public static final long SKY_OVERRIDE_DAY_TIME_PERIOD = 192_000L;
    /** Fixed sync-call payload length: {@code slot: u32, day_time: i64, rain: f32, thunder: f32}. */
    public static final int SET_SKY_OVERRIDE_SYNC_BYTES = 20;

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

    // ---- Gpu.set_client_particle_wind_field (419) ----

    public static final int PARTICLE_WIND_FIELD_MAX_DIM = 32;
    public static final int PARTICLE_WIND_FIELD_MAX_CELL = 64;
    public static final int PARTICLE_WIND_FIELD_MAX_FLOATS =
        PARTICLE_WIND_FIELD_MAX_DIM * PARTICLE_WIND_FIELD_MAX_DIM * 2;
    public static final float PARTICLE_WIND_FIELD_MAX_FLOW = 4.0f;
    public static final int PARTICLE_WIND_FIELD_TTL_TICKS = 10;
    public static final int SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES = 24;
    public static final int SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_MAX_BYTES =
        SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES + PARTICLE_WIND_FIELD_MAX_FLOATS * 4;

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
    /** Bitmask of {@code PARTICLE_FLAG_*} bits stored in {@code InterceptedParticle} byte 45. */
    public static final int INTERCEPTED_PARTICLE_FLAG_MASK =
        PARTICLE_FLAG_OVERRIDE_LIMITER | PARTICLE_FLAG_ALWAYS_SHOW;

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
    public static final int CLIENT_BLK_EV_PLACE_LOCAL = 4;

    public static final int CLIENT_BLK_FLAG_CREATIVE = 1 << 0;
    public static final int CLIENT_BLK_FLAG_SNEAKING = 1 << 1;

    public static final int CLIENT_BLK_RING_CAP = 256;
    public static final int CLIENT_BLK_POLL_MAX = 128;
    public static final int CLIENT_BLK_EVENT_BYTES = 32;

    // ---- WorldRead.client_entity_events ----

    /** Vanilla {@code EntityEvent.PROTECTED_FROM_DEATH} (totem of undying activation). */
    public static final int ENTITY_EVENT_TOTEM_USED = 35;

    public static final int CLIENT_ENT_RING_CAP = 256;
    public static final int CLIENT_ENT_POLL_MAX = 128;
    public static final int CLIENT_ENT_EVENT_BYTES = 24;
    /** Client ticks a demand-activated client event ring stays armed after its most recent read. */
    public static final int CLIENT_EVENT_RING_ARM_TICKS = 200;

    // ---- WorldRead.client_sound_events ----

    public static final int CLIENT_SND_RING_CAP = 256;
    public static final int CLIENT_SND_POLL_MAX = 64;
    public static final int CLIENT_SND_EVENT_BYTES = 56;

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

    /** Returns {@code true} when all four {@code Gpu.set_weather_lean} components are finite. */
    public static boolean isValidWeatherLean(float rainX, float rainZ, float snowX, float snowZ) {
        return Float.isFinite(rainX) && Float.isFinite(rainZ)
            && Float.isFinite(snowX) && Float.isFinite(snowZ);
    }

    /** Clamps one finite weather-lean component to {@code [-WEATHER_LEAN_MAX, WEATHER_LEAN_MAX]} and normalizes {@code -0.0f}. */
    public static float clampWeatherLean(float v) {
        float c = Math.clamp(v, -WEATHER_LEAN_MAX, WEATHER_LEAN_MAX);
        return c == 0.0f ? 0.0f : c;
    }

    /** Returns {@code true} when both {@code Gpu.set_sky_override} weather components are finite. */
    public static boolean isValidSkyOverride(float rain, float thunder) {
        return Float.isFinite(rain) && Float.isFinite(thunder);
    }

    /**
     * Normalizes a {@code Gpu.set_sky_override} {@code day_time}: negative values become
     * {@link #SKY_OVERRIDE_TIME_INHERIT} ({@code -1L}), and non-negative values wrap modulo
     * {@link #SKY_OVERRIDE_DAY_TIME_PERIOD} ({@code 192_000L}) to preserve time of day and moon phase.
     */
    public static long normalizeSkyDayTime(long dayTime) {
        return dayTime < 0L ? SKY_OVERRIDE_TIME_INHERIT : (dayTime % SKY_OVERRIDE_DAY_TIME_PERIOD);
    }

    /**
     * Normalizes one finite {@code Gpu.set_sky_override} weather component: negative values become
     * {@link #SKY_OVERRIDE_WEATHER_INHERIT} ({@code -1.0f}), values above {@code 1.0f} clamp to
     * {@code 1.0f}, and {@code -0.0f} normalizes to {@code +0.0f}.
     */
    public static float normalizeSkyWeather(float v) {
        if (v < 0.0f) {
            return SKY_OVERRIDE_WEATHER_INHERIT;
        }
        if (v > 1.0f) {
            return 1.0f;
        }
        return v == 0.0f ? 0.0f : v;
    }

    /** Returns {@code true} when {@code (ax, ay, az, flags)} is a valid particle wind request. */
    public static boolean isValidParticleWind(float ax, float ay, float az, int flags) {
        return (flags & ~PARTICLE_WIND_FLAG_MASK) == 0
            && Float.isFinite(ax) && Math.abs(ax) <= PARTICLE_WIND_MAX_ACCEL
            && Float.isFinite(ay) && Math.abs(ay) <= PARTICLE_WIND_MAX_ACCEL
            && Float.isFinite(az) && Math.abs(az) <= PARTICLE_WIND_MAX_ACCEL;
    }

    /** Returns {@code true} when {@code (cell, nx, nz)} are valid non-empty wind-field dimensions. */
    public static boolean isValidParticleWindFieldDims(int cell, int nx, int nz) {
        return cell >= 1 && cell <= PARTICLE_WIND_FIELD_MAX_CELL
            && nx >= 1 && nx <= PARTICLE_WIND_FIELD_MAX_DIM
            && nz >= 1 && nz <= PARTICLE_WIND_FIELD_MAX_DIM;
    }

    /** Returns {@code true} when one wind-field flow component is finite and within {@code +-4.0}. */
    public static boolean isValidParticleWindFieldComponent(float v) {
        return Float.isFinite(v) && Math.abs(v) <= PARTICLE_WIND_FIELD_MAX_FLOW;
    }

    /**
     * Returns {@code true} when {@code (cell, nx, nz, flow)} is a valid
     * {@code Gpu.set_client_particle_wind_field} request. A {@code null} or empty {@code flow}
     * is valid and clears the calling mod's field.
     */
    public static boolean isValidParticleWindField(int cell, int nx, int nz, float[] flow) {
        if (flow == null || flow.length == 0) {
            return true;
        }
        if (!isValidParticleWindFieldDims(cell, nx, nz) || flow.length != nx * nz * 2) {
            return false;
        }
        for (int i = 0; i < flow.length; i++) {
            if (!isValidParticleWindFieldComponent(flow[i])) {
                return false;
            }
        }
        return true;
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

    // ---- Gpu.world_block_draw / block_scene_* / Ui.block_scene (414..418) ----

    public static final int WORLD_BLOCK_MAX_PER_FRAME = 4096;
    public static final int WORLD_BLOCK_INSTANCE_BYTES = 60;
    public static final int WORLD_BLOCK_CULL_MASK_ALL = 0x3F;
    public static final float BLOCK_SCENE_MAX_SCALE = 256.0f;

    public static final int WORLD_BLOCK_FULLBRIGHT = 1 << 0;
    public static final int WORLD_BLOCK_AUTO_LIGHT = 1 << 1;
    public static final int WORLD_BLOCK_BIOME_TINT = 1 << 2;
    public static final int WORLD_BLOCK_DEPTH_BIAS = 1 << 3;
    public static final int WORLD_BLOCK_NO_DEPTH = 1 << 4;
    public static final int WORLD_BLOCK_CLIP_UV_ADJUST = 1 << 5;
    public static final int WORLD_BLOCK_CLIP_UV_BOTTOM_UP = 1 << 6;
    public static final int WORLD_BLOCK_INCLUDE_FLUID = 1 << 7;
    public static final int WORLD_BLOCK_GRAYSCALE = 1 << 8;
    public static final int WORLD_BLOCK_FLAGS_MASK =
        WORLD_BLOCK_FULLBRIGHT | WORLD_BLOCK_AUTO_LIGHT | WORLD_BLOCK_BIOME_TINT
            | WORLD_BLOCK_DEPTH_BIAS | WORLD_BLOCK_NO_DEPTH
            | WORLD_BLOCK_CLIP_UV_ADJUST | WORLD_BLOCK_CLIP_UV_BOTTOM_UP
            | WORLD_BLOCK_INCLUDE_FLUID | WORLD_BLOCK_GRAYSCALE;

    public static final int BLOCK_SCENE_MAX_BLOCKS = 100_000;
    public static final int BLOCK_SCENE_MAX_PER_SLOT = 64;
    public static final int BLOCK_SCENE_MAX_TOTAL_BLOCKS = 500_000;
    public static final int BLOCK_SCENE_MAX_DRAWS_PER_FRAME = 256;
    public static final int UI_BLOCK_SCENE_MAX_PER_FRAME = 16;
    public static final int UI_BLOCK_SCENE_MAX_DIM = 512;
    public static final float UI_BLOCK_SCENE_MIN_ZOOM = 0.05f;
    public static final float UI_BLOCK_SCENE_MAX_ZOOM = 64.0f;
    public static final int SCENE_BLOCK_BYTES = 16;
    public static final int BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES = 24;
    public static final int BLOCK_SCENE_DRAW_SYNC_BYTES = 56;
    public static final int BLOCK_SCENE_FREE_SYNC_BYTES = 8;
    public static final int UI_BLOCK_SCENE_SYNC_BYTES = 64;

    public static final int SCENE_CULL_NEIGHBORS = 1 << 0;
    public static final int SCENE_BIOME_TINT = 1 << 1;
    public static final int SCENE_APPEND = 1 << 2;
    public static final int SCENE_NO_FLUID = 1 << 3;
    public static final int SCENE_AMBIENT_OCCLUSION = 1 << 4;
    public static final int SCENE_UPSERT_FLAGS_MASK =
        SCENE_CULL_NEIGHBORS | SCENE_BIOME_TINT | SCENE_APPEND | SCENE_NO_FLUID | SCENE_AMBIENT_OCCLUSION;

    public static final int SCENE_DRAW_DEPTH_BIAS = 1 << 0;
    public static final int SCENE_DRAW_NO_DEPTH = 1 << 1;
    public static final int SCENE_DRAW_GRAYSCALE = 1 << 2;
    public static final int SCENE_DRAW_NO_DEPTH_WRITE = 1 << 3;
    public static final int SCENE_DRAW_ROTATE_CENTER = 1 << 4;
    public static final int SCENE_DRAW_FLAGS_MASK =
        SCENE_DRAW_DEPTH_BIAS | SCENE_DRAW_NO_DEPTH | SCENE_DRAW_GRAYSCALE
            | SCENE_DRAW_NO_DEPTH_WRITE | SCENE_DRAW_ROTATE_CENTER;

    public static final int UI_SCENE_ORTHO = 1 << 0;
    public static final int UI_SCENE_GRAYSCALE = 1 << 1;
    public static final int UI_SCENE_FLAGS_MASK = UI_SCENE_ORTHO | UI_SCENE_GRAYSCALE;

    /** Returns {@code true} when {@code flags} is a valid {@code WORLD_BLOCK_*} combination. */
    public static boolean isValidWorldBlockFlags(int flags) {
        if ((flags & ~WORLD_BLOCK_FLAGS_MASK) != 0) return false;
        int both = WORLD_BLOCK_CLIP_UV_ADJUST | WORLD_BLOCK_CLIP_UV_BOTTOM_UP;
        return (flags & both) != both;
    }

    /** Returns {@code true} when {@code (sx, sy, sz)} are finite and in {@code [0, BLOCK_SCENE_MAX_SCALE]}. */
    public static boolean isValidBlockSceneScale(float sx, float sy, float sz) {
        return Float.isFinite(sx) && sx >= 0.0f && sx <= BLOCK_SCENE_MAX_SCALE
            && Float.isFinite(sy) && sy >= 0.0f && sy <= BLOCK_SCENE_MAX_SCALE
            && Float.isFinite(sz) && sz >= 0.0f && sz <= BLOCK_SCENE_MAX_SCALE;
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

    /** Encodes a 24-byte {@code ClientEntityEvent} record into {@code dst[off..off+24]}. */
    public static void encodeClientEntityEvent(byte[] dst, int off, long seq, long entityId, int eventId) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe64(dst, off + 8, entityId);
        dst[off + 16] = (byte) (eventId & 0xFF);
        dst[off + 17] = 0;
        dst[off + 18] = 0;
        dst[off + 19] = 0;
        PlayerOpsCodec.putLe32(dst, off + 20, 0);
    }

    /**
     * Encodes a 56-byte {@code ClientSoundEvent} record into {@code dst[off..off+56]},
     * sanitizing any non-finite coordinate, volume, or pitch to {@code 0.0}.
     */
    public static void encodeClientSoundEvent(
        byte[] dst,
        int off,
        long seq,
        long soundHash,
        int category,
        double x,
        double y,
        double z,
        float volume,
        float pitch
    ) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe64(dst, off + 8, soundHash);
        PlayerOpsCodec.putLe64(dst, off + 16, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        PlayerOpsCodec.putLe32(dst, off + 40, Float.floatToRawIntBits(Float.isFinite(volume) ? volume : 0.0f));
        PlayerOpsCodec.putLe32(dst, off + 44, Float.floatToRawIntBits(Float.isFinite(pitch) ? pitch : 0.0f));
        dst[off + 48] = (byte) (category & 0xFF);
        dst[off + 49] = 0;
        dst[off + 50] = 0;
        dst[off + 51] = 0;
        PlayerOpsCodec.putLe32(dst, off + 52, 0);
    }
}
