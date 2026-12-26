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

    /** Little-endian {@code "MPRJ"} magic word ({@code 0x4A52504D}). */
    public static final int MPRJ_MAGIC = 0x4A52_504D;
    public static final int MPRJ_VERSION = 1;
    public static final int STRIDE_PROJ_EXTRA = 40;
    public static final int PROJ_EXTRA_MAX_COUNT = 4096;
    public static final int PROJ_RENDER_ORIENTED = 0;
    public static final int PROJ_RENDER_SPIN_PITCH = 1;
    public static final int PROJ_RENDER_SPIN_YAW_FLAT = 2;
    public static final int PROJ_RENDER_MAX = 2;

    /** Little-endian {@code "MIT2"} magic word ({@code 0x3254494D}). */
    public static final int MIT2_MAGIC = 0x3254_494D;
    public static final int MIT2_VERSION = 1;
    public static final int MIT2_VERSION_V2 = 2;
    public static final int STRIDE_ITEM_EXT2 = 64;
    public static final int STRIDE_ITEM_EXT2_V2 = 72;
    public static final int ITEM_EXT2_MAX_COUNT = 8192;
    /** Minimum non-zero {@code MIT2} {@code max_anvil_name_len} (vanilla {@code AnvilMenu.MAX_NAME_LENGTH}). */
    public static final int MIT2_MIN_ANVIL_NAME_LEN = 50;
    /** Maximum {@code MIT2} {@code max_anvil_name_len}. */
    public static final int MIT2_MAX_ANVIL_NAME_LEN = 200;
    public static final int ITEM_BASE_DEFAULT = 0;
    public static final int ITEM_BASE_ARROW = 1;
    public static final int ITEM_BASE_BOW = 2;
    public static final int ITEM_BASE_CROSSBOW = 3;
    public static final int ITEM_BASE_SMITHING_TEMPLATE = 4;
    public static final int ITEM_BASE_FISHING_ROD = 5;
    public static final int ITEM_BASE_SHEARS = 6;
    public static final int ITEM_BASE_MAX = 6;
    public static final int MIT2_FLAG_BLOCKS_ATTACKS = 1 << 0;
    public static final int MIT2_FLAG_ALLOW_FIREWORKS = 1 << 1;
    public static final int MIT2_FLAG_EXTRA_ENCHANTS_PRIMARY = 1 << 2;
    public static final int MIT2_FLAGS_MASK = 7;

    /** Little-endian {@code "MIAM"} magic word ({@code 0x4D41494D}). */
    public static final int MIAM_MAGIC = 0x4D41_494D;
    public static final int MIAM_VERSION = 1;
    public static final int STRIDE_ITEM_ATTR_MOD = 48;
    public static final int ITEM_ATTR_MOD_MAX_COUNT = 16384;
    public static final int ITEM_ATTR_OP_MAX = 2;
    public static final int SLOT_GROUP_MAX = 10;

    /** Little-endian {@code "MSKL"} magic word ({@code 0x4C4B534D}). */
    public static final int MSKL_MAGIC = 0x4C4B_534D;
    public static final int MSKL_VERSION = 1;
    public static final int STRIDE_SKULL_DEF = 40;
    public static final int SKULL_DEF_MAX_COUNT = 4096;
    public static final int SKULL_PRESET_HUMANOID = 0;
    public static final int SKULL_PRESET_MOB = 1;
    public static final int SKULL_PRESET_PIGLIN = 2;
    public static final int SKULL_PRESET_ILLAGER = 3;
    public static final int SKULL_PRESET_WITCH = 4;
    public static final int SKULL_PRESET_ENDERMAN = 5;
    public static final int SKULL_PRESET_SPIDER = 6;
    public static final int SKULL_PRESET_MAX = 6;
    public static final int SKULL_FLAG_OVERLAY_EMISSIVE = 1 << 0;
    public static final int SKULL_FLAG_NO_HAT = 1 << 1;
    public static final int SKULL_FLAGS_MASK = 3;

    /** Little-endian {@code "MSMT"} magic word ({@code 0x544D534D}). */
    public static final int MSMT_MAGIC = 0x544D_534D;
    public static final int MSMT_VERSION = 1;
    public static final int STRIDE_SMITHING_TMPL = 56;
    public static final int SMITHING_TMPL_MAX_COUNT = 4096;

    /** Little-endian {@code "MBTN"} magic word ({@code 0x4E54424D}) for static block-tint bindings. */
    public static final int MBTN_MAGIC = 0x4E54_424D;
    public static final int MBTN_VERSION = 1;

    public static final int STICKY_NONE = 0;
    public static final int STICKY_ALL = 1;
    public static final int STICKY_SELF_ONLY = 2;
    public static final int STICKY_NOT_SELF = 3;
    public static final int STICKY_GROUP_A = 4;
    public static final int STICKY_GROUP_B = 5;
    public static final int STICKY_GROUP_C = 6;
    public static final int STICKY_GROUP_D = 7;
    public static final int STICKY_MODE_MAX = 7;

    /** Little-endian {@code "MPOT"} magic word ({@code 0x544F504D}) for custom {@code Potion} entries. */
    public static final int MPOT_MAGIC = 0x544F_504D;
    public static final int MPOT_VERSION = 1;
    public static final int STRIDE_POTION_DEF = 32;
    public static final int STRIDE_POTION_EFF = 16;
    public static final int POTION_DEF_MAX_COUNT = 4096;
    public static final int POTION_MAX_EFFECTS = 16;
    public static final int POTION_EFF_AMBIENT = 1 << 0;
    public static final int POTION_EFF_HIDE_PARTICLES = 1 << 1;
    public static final int POTION_EFF_HIDE_ICON = 1 << 2;
    public static final int POTION_EFF_FLAGS_MASK = 7;

    /** Little-endian {@code "MENX"} magic word ({@code 0x584E454D}) for extended entity-base descriptors. */
    public static final int MENX_MAGIC = 0x584E_454D;
    public static final int MENX_VERSION = 1;
    public static final int STRIDE_ENTITY_EXT = 40;
    public static final int ENTITY_EXT_MAX_COUNT = 4096;
    public static final int MENX_MAX_CUBE_SIZE = 127;
    public static final int MENX_FLAG_NO_OUTER_LAYER = 1 << 0;
    public static final int MENX_FLAG_SMALL = 1 << 1;
    public static final int MENX_FLAG_SHOW_ARMS = 1 << 2;
    public static final int MENX_FLAG_NO_BASE_PLATE = 1 << 3;
    public static final int MENX_FLAG_HIDE_WHEN_OCCUPIED = 1 << 4;
    public static final int MENX_FLAG_FULL_BRIGHT = 1 << 5;
    public static final int MENX_FLAG_ROTATIONS_16 = 1 << 6;
    public static final int MENX_FLAG_REVERSE_ROTATION = 1 << 7;
    public static final int MENX_FLAG_NO_SPLIT = 1 << 8;
    public static final int MENX_FLAG_PASSIVE = 1 << 9;
    public static final int MENX_FLAG_EXPLOSION_IMMUNE = 1 << 10;
    public static final int MENX_FLAG_SHOW_NAME_ALWAYS = 1 << 11;
    public static final int MENX_FLAGS_MASK = (1 << 12) - 1;

    /** Little-endian {@code "MVBL"} magic word ({@code 0x4C42564D}) for vanilla block light overrides. */
    public static final int MVBL_MAGIC = 0x4C42_564D;
    public static final int MVBL_VERSION = 1;
    public static final int STRIDE_VANILLA_BLOCK_LIGHT = 24;
    public static final int VANILLA_BLOCK_LIGHT_MAX_COUNT = 1024;
    public static final int VANILLA_BLOCK_LIGHT_MAX = 15;
    public static final int VANILLA_BLOCK_LIGHT_MIN_ID_BYTES = 11;
    public static final int VANILLA_BLOCK_LIGHT_MAX_ID_BYTES = 256;
    public static final int STRIDE_BLOCK_TINT = 16;
    public static final int BLOCK_TINT_MAX_COUNT = 8192;
    public static final int BLOCK_TINT_NONE = 0;
    public static final int BLOCK_TINT_GRASS = 1;
    public static final int BLOCK_TINT_FOLIAGE = 2;
    public static final int BLOCK_TINT_DRY_FOLIAGE = 3;
    public static final int BLOCK_TINT_WATER = 4;
    public static final int BLOCK_TINT_CONSTANT = 5;
    /** Highest valid static {@code BLOCK_TINT_*} kind in {@code MBTN} v1 ({@code 1..=5}). */
    public static final int BLOCK_TINT_STATIC_MAX = 5;
    /** Procedural position-based linear HSB tint stored in {@code MBTP} v1. */
    public static final int BLOCK_TINT_HSB_LINEAR = 6;
    /** Procedural position-based sine-wave HSB tint stored in {@code MBTP} v1. */
    public static final int BLOCK_TINT_HSB_SINE = 7;
    /** Static {@code MBTN} v1 tint: vanilla {@code BlockTintSources.grassBlock()} (biome grass, untinted terrain particles). */
    public static final int BLOCK_TINT_GRASS_BLOCK = 8;
    /** Highest valid {@code BLOCK_TINT_*} kind across {@code MBTN} and {@code MBTP}. */
    public static final int BLOCK_TINT_MAX = 8;

    /** Returns {@code true} when {@code kind} is a valid static {@code MBTN} v1 tint kind. */
    public static boolean isStaticBlockTintKind(int kind) {
        return (kind >= BLOCK_TINT_GRASS && kind <= BLOCK_TINT_STATIC_MAX) || kind == BLOCK_TINT_GRASS_BLOCK;
    }
    public static final int BLOCK_TINT_MAX_INDEX = 7;

    /** Little-endian {@code "MBAP"} magic word ({@code 0x5041424D}) for declarative {@code animateTick} particles. */
    public static final int MBAP_MAGIC = 0x5041_424D;
    public static final int MBAP_VERSION = 1;
    public static final int MBAP_VERSION_V2 = 2;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE = 24;
    public static final int STRIDE_BLOCK_ANIM_PARTICLE_V2 = 32;
    public static final int BLOCK_ANIM_PARTICLE_MAX_COUNT = 8192;
    public static final int BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES = 256;
    private static final int BLOCK_ANIM_PARTICLE_MAX_MOD_ID_BYTES = 64;
    private static final int BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_DEPTH = 64;
    public static final int BLOCK_ANIM_PARTICLE_TINT_LEAF = 1 << 0;
    public static final int BLOCK_ANIM_PARTICLE_BELOW = 1 << 1;
    public static final int BLOCK_ANIM_PARTICLE_RAIN_DRIP = 1 << 2;
    public static final int BLOCK_ANIM_PARTICLE_FLAGS_MASK =
        BLOCK_ANIM_PARTICLE_TINT_LEAF | BLOCK_ANIM_PARTICLE_BELOW | BLOCK_ANIM_PARTICLE_RAIN_DRIP;

    /** Little-endian {@code "MBTP"} magic word ({@code 0x5054424D}) for procedural HSB block-tint bindings. */
    public static final int MBTP_MAGIC = 0x5054_424D;
    public static final int MBTP_VERSION = 1;
    public static final int STRIDE_BLOCK_TINT_PROC = 48;
    public static final int BLOCK_TINT_PROC_MAX_COUNT = 8192;

    /** Little-endian {@code "MSPN"} magic word ({@code 0x4E50534D}) for declarative {@code SpawnPlacements}. */
    public static final int MSPN_MAGIC = 0x4E50_534D;
    public static final int MSPN_VERSION = 1;
    public static final int STRIDE_SPAWN_PLACEMENT = 16;
    public static final int SPAWN_PLACEMENT_MAX_COUNT = 4096;
    public static final int SPAWN_PLACE_ON_GROUND = 0;
    public static final int SPAWN_PLACE_IN_WATER = 1;
    public static final int SPAWN_PLACE_IN_LAVA = 2;
    public static final int SPAWN_PLACE_NO_RESTRICTIONS = 3;
    public static final int SPAWN_PLACE_MAX = 3;
    public static final int SPAWN_HM_MOTION_BLOCKING_NO_LEAVES = 0;
    public static final int SPAWN_HM_MOTION_BLOCKING = 1;
    public static final int SPAWN_HM_WORLD_SURFACE_WG = 2;
    public static final int SPAWN_HM_WORLD_SURFACE = 3;
    public static final int SPAWN_HM_OCEAN_FLOOR_WG = 4;
    public static final int SPAWN_HM_OCEAN_FLOOR = 5;
    public static final int SPAWN_HM_MAX = 5;
    public static final int SPAWN_PRED_MOB = 0;
    public static final int SPAWN_PRED_MONSTER = 1;
    public static final int SPAWN_PRED_ANIMAL = 2;
    public static final int SPAWN_PRED_WATER_CREATURE = 3;
    public static final int SPAWN_PRED_ANY_LIGHT_MONSTER = 4;
    public static final int SPAWN_PRED_SURFACE_MONSTER = 5;
    public static final int SPAWN_PRED_MAX = 5;

    /** Little-endian {@code "MZMB"} magic word ({@code 0x424D5A4D}) for {@code ENT_BASE_ZOMBIE} extras. */
    public static final int MZMB_MAGIC = 0x424D_5A4D;
    public static final int MZMB_VERSION = 1;
    public static final int STRIDE_ZOMBIE_DEF = 32;
    public static final int ZOMBIE_DEF_MAX_COUNT = 4096;
    public static final int ZOMBIE_FLAG_NO_SUN_BURN = 1 << 0;
    public static final int ZOMBIE_FLAG_NO_BABY = 1 << 1;
    public static final int ZOMBIE_FLAG_NO_WATER_CONVERT = 1 << 2;
    public static final int ZOMBIE_FLAGS_MASK = 7;
    public static final int ZOMBIE_SOUND_ZOMBIE = 0;
    public static final int ZOMBIE_SOUND_HUSK = 1;
    public static final int ZOMBIE_SOUND_DROWNED = 2;
    public static final int ZOMBIE_SOUND_ZOMBIFIED_PIGLIN = 3;
    public static final int ZOMBIE_SOUND_MAX = 3;

    /** Little-endian {@code "MBX2"} magic word ({@code 0x3258424D}) for block extras v2. */
    public static final int MBX2_MAGIC = 0x3258_424D;
    public static final int MBX2_VERSION = 1;
    public static final int STRIDE_BLOCK_EXT2 = 48;
    public static final int BLOCK_EXT2_MAX_COUNT = 8192;
    public static final int MBX2_BEACON_BEAM_RAINBOW = 1 << 0;
    public static final int MBX2_BEACON_BEAM_COLOR = 1 << 1;
    /** {@code MBX2} flag bit 2: always return {@code 15} from {@code getLightDampening} and {@code false} from {@code propagatesSkylightDown}. */
    public static final int MBX2_LIGHT_DAMPEN_FULL = 1 << 2;
    /** {@code MBX2} bit shift for the 3-bit piston stickiness mode ({@code STICKY_*}, bits {@code 3..5}). */
    public static final int MBX2_STICKY_SHIFT = 3;
    /** {@code MBX2} bitmask for the 3-bit piston stickiness mode ({@code STICKY_*}, bits {@code 3..5}). */
    public static final int MBX2_STICKY_MASK = 7 << MBX2_STICKY_SHIFT;
    /** {@code MBX2} flag bit 6: apply {@code BlockBehaviour.Properties.friction} from {@code f32} at offset {@code +36}. */
    public static final int MBX2_HAS_FRICTION = 1 << 6;
    public static final int MBX2_FLAGS_MASK =
        MBX2_BEACON_BEAM_RAINBOW | MBX2_BEACON_BEAM_COLOR | MBX2_LIGHT_DAMPEN_FULL | MBX2_STICKY_MASK | MBX2_HAS_FRICTION;

    /** Little-endian {@code "MPOI"} magic word ({@code 0x494F504D}) for declarative {@code PoiType} registration. */
    public static final int MPOI_MAGIC = 0x494F_504D;
    public static final int MPOI_VERSION = 1;
    public static final int STRIDE_POI_TYPE = 32;
    public static final int POI_TYPE_MAX_COUNT = 2048;
    public static final int POI_MAX_TICKETS = 1024;
    public static final int POI_MAX_RANGE = 128;

    /** Little-endian {@code "MVPR"} magic word ({@code 0x5250564D}) for declarative {@code VillagerProfession} registration. */
    public static final int MVPR_MAGIC = 0x5250_564D;
    public static final int MVPR_VERSION = 1;
    public static final int MVPR_VERSION_V2 = 2;
    public static final int STRIDE_VILLAGER_PROF = 48;
    public static final int STRIDE_VILLAGER_PROF_V2 = 56;
    public static final int VILLAGER_PROF_MAX_COUNT = 2048;

    /** One validated {@code MEXT} directory entry. */
    public record DirEntry(int tagMagic, int offset, int length, int version, int flags) {}

    /** Decoded 24-byte {@code MGEV} custom {@code GameEvent} definition. */
    public record GameEventDef(String id, long idHash, int radius, int vibrationFreq) {}

    /** Decoded 24-byte {@code MSEG} {@code SpawnEggItem} binding keyed by {@code itemHash}. */
    public record SpawnEggDef(long itemHash, String entityId, long entityHash) {}

    /** Decoded 40-byte {@code MPRJ} projectile extras keyed by {@code entityHash}. */
    public record ProjectileExtraDef(
        long entityHash,
        String texture,
        int renderMode,
        int fuseTicks,
        float waterInertia,
        float restitution,
        float spinDegPerTick,
        long damageTypeHash
    ) {
        public static final ProjectileExtraDef DEFAULT =
            new ProjectileExtraDef(0L, "", PROJ_RENDER_ORIENTED, 0, 0.0f, 0.0f, 0.0f, 0L);
    }

    /** Decoded 64-byte (v1) or 72-byte (v2) {@code MIT2} item base and combat component extras keyed by {@code itemHash}. */
    public record ItemExt2Def(
        long itemHash,
        int itemBase,
        int flags,
        int projRange,
        int drawTicks,
        float disableBlockingSecs,
        float blockDelaySecs,
        float blockDamageFactor,
        float blockAngleDeg,
        String refId,
        String blockTransformerId,
        String extraEnchants,
        float armorPiercePct,
        float velocityMult,
        int maxAnvilNameLen,
        float drawSpeedMult,
        float bonusDamage
    ) {
        public boolean blocksAttacks() { return (flags & MIT2_FLAG_BLOCKS_ATTACKS) != 0; }
        public boolean allowFireworks() { return (flags & MIT2_FLAG_ALLOW_FIREWORKS) != 0; }
        public boolean extraEnchantsPrimary() { return (flags & MIT2_FLAG_EXTRA_ENCHANTS_PRIMARY) != 0; }
    }

    /** Decoded 48-byte {@code MIAM} declarative {@code ItemAttributeModifiers} entry. */
    public record ItemAttrModDef(
        long itemHash,
        long modIdHash,
        String attrId,
        String modifierId,
        double amount,
        int operation,
        int slotGroup
    ) {}

    /** Decoded 40-byte {@code MSKL} custom skull descriptor keyed by standing {@code blockHash}. */
    public record SkullDef(
        long blockHash,
        String texture,
        String overlayTexture,
        int preset,
        int flags,
        int texW,
        int texH,
        String noteBlockSound
    ) {
        public boolean overlayEmissive() { return (flags & SKULL_FLAG_OVERLAY_EMISSIVE) != 0; }
        public boolean noHat() { return (flags & SKULL_FLAG_NO_HAT) != 0; }
    }

    /** Decoded 56-byte {@code MSMT} {@code SmithingTemplateItem} descriptor keyed by {@code itemHash}. */
    public record SmithingTemplateDef(
        long itemHash,
        String appliesToKey,
        String ingredientsKey,
        String baseSlotDescKey,
        String additionSlotDescKey,
        String baseSlotIconsCsv,
        String additionSlotIconsCsv
    ) {}

    /** Decoded 16-byte {@code MBTN} declarative static {@code BlockTintSource} binding. */
    public record BlockTintDef(long blockHash, int tintIndex, int tintKind, int tintArgb) {}

    /** Decoded {@code MBAP} v1 (24-byte) or v2 (32-byte) declarative {@code MarrowBlock.animateTick} particle binding. */
    public record BlockAnimParticleDef(long blockHash, long particleHash, float chance, int flags, String cfgKey) {
        public BlockAnimParticleDef {
            cfgKey = cfgKey == null ? "" : cfgKey;
        }

        public BlockAnimParticleDef(long blockHash, long particleHash, float chance, int flags) {
            this(blockHash, particleHash, chance, flags, "");
        }
    }

    /**
     * Decoded 48-byte {@code MBTP} declarative procedural position-based HSB {@code BlockTintSource}
     * binding ({@link #BLOCK_TINT_HSB_LINEAR} or {@link #BLOCK_TINT_HSB_SINE}).
     *
     * <p>For {@code BLOCK_TINT_HSB_LINEAR}: {@code (p0, p1, p2, p3) = (wx, wy, wz, period)} with
     * {@code period != 0}, {@code hue = (wx*x + wy*y + wz*z) / period + hueOffset}.
     * For {@code BLOCK_TINT_HSB_SINE}: {@code (p0, p1, p2, p3) = (sx, sz, ampIn, ampOut)} with
     * {@code sx != 0 && sz != 0}, {@code hue = sin(x/sx + sin((x+z)/sz)*ampIn)*ampOut + hueOffset}.
     */
    public record BlockTintProcDef(
        long blockHash,
        int tintIndex,
        int tintKind,
        int defaultArgb,
        float p0,
        float p1,
        float p2,
        float p3,
        float hueOffset,
        float saturation,
        float brightness
    ) {}

    /** Decoded 16-byte {@code MSPN} declarative {@code SpawnPlacements} entry keyed by {@code entityHash}. */
    public record SpawnPlacementDef(long entityHash, int placementType, int heightmap, int predicate) {}

    /** Decoded 32-byte {@code MZMB} custom {@code Zombie} descriptor keyed by {@code entityHash}. */
    public record ZombieDef(long entityHash, String texture, String eyesTexture, int flags, int soundPreset) {}

    /** Decoded 48-byte {@code MBX2} block extras v2 entry keyed by {@code blockHash}. */
    public record BlockExt2Def(
        long blockHash,
        int flags,
        int beaconBeamArgb,
        float speedFactor,
        float stuckSpeedXz,
        float stuckSpeedY,
        String soundSetId,
        long grazeRevertHash,
        float friction
    ) {
        public boolean beaconBeamRainbow() { return (flags & MBX2_BEACON_BEAM_RAINBOW) != 0; }
        public boolean isBeaconBeam() { return (flags & (MBX2_BEACON_BEAM_RAINBOW | MBX2_BEACON_BEAM_COLOR)) != 0; }
        public boolean lightDampenFull() { return (flags & MBX2_LIGHT_DAMPEN_FULL) != 0; }
        public int stickyMode() { return (flags & MBX2_STICKY_MASK) >>> MBX2_STICKY_SHIFT; }
        public boolean hasFriction() { return (flags & MBX2_HAS_FRICTION) != 0; }
    }

    /** Decoded 16-byte {@code MPOT} effect entry. */
    public record PotionEffectDef(String effectId, int durationTicks, int amplifier, int flags) {
        public boolean ambient() { return (flags & POTION_EFF_AMBIENT) != 0; }
        public boolean visible() { return (flags & POTION_EFF_HIDE_PARTICLES) == 0; }
        public boolean showIcon() { return (flags & POTION_EFF_HIDE_ICON) == 0; }
    }

    /** Decoded 32-byte {@code MPOT} custom {@code Potion} definition. */
    public record PotionDef(String id, long idHash, String baseName, PotionEffectDef[] effects) {}

    /** Decoded 40-byte {@code MENX} entity-base extras descriptor keyed by {@code entityHash}. */
    public record EntityExtDef(
        long entityHash, String texture, String auxId, int extraFlags,
        int tintArgb, int defaultSize, int minSize, int maxSize, float modelScale
    ) {
        public boolean noOuterLayer() { return (extraFlags & MENX_FLAG_NO_OUTER_LAYER) != 0; }
        public boolean small() { return (extraFlags & MENX_FLAG_SMALL) != 0; }
        public boolean showArms() { return (extraFlags & MENX_FLAG_SHOW_ARMS) != 0; }
        public boolean noBasePlate() { return (extraFlags & MENX_FLAG_NO_BASE_PLATE) != 0; }
        public boolean hideWhenOccupied() { return (extraFlags & MENX_FLAG_HIDE_WHEN_OCCUPIED) != 0; }
        public boolean fullBright() { return (extraFlags & MENX_FLAG_FULL_BRIGHT) != 0; }
        public boolean rotations16() { return (extraFlags & MENX_FLAG_ROTATIONS_16) != 0; }
        public boolean reverseRotation() { return (extraFlags & MENX_FLAG_REVERSE_ROTATION) != 0; }
        public boolean noSplit() { return (extraFlags & MENX_FLAG_NO_SPLIT) != 0; }
        public boolean passive() { return (extraFlags & MENX_FLAG_PASSIVE) != 0; }
        public boolean explosionImmune() { return (extraFlags & MENX_FLAG_EXPLOSION_IMMUNE) != 0; }
        public boolean showNameAlways() { return (extraFlags & MENX_FLAG_SHOW_NAME_ALWAYS) != 0; }
    }

    /** Decoded 32-byte {@code MPOI} declarative {@code PoiType} record. */
    public record PoiTypeDef(long idHash, String id, String blocksCsv, int maxTickets, int validRange) {}

    /** Decoded 48-byte {@code MVPR} v1 or 56-byte v2 declarative {@code VillagerProfession} record. */
    public record VillagerProfDef(
        long idHash, String id, String poiId, String workSoundId, String nameKey, String tradeSetsCsv,
        String heroGiftLootTable
    ) {
        public VillagerProfDef(
            long idHash, String id, String poiId, String workSoundId, String nameKey, String tradeSetsCsv
        ) {
            this(idHash, id, poiId, workSoundId, nameKey, tradeSetsCsv, "");
        }
        public VillagerProfDef {
            heroGiftLootTable = heroGiftLootTable == null ? "" : heroGiftLootTable;
        }
    }

    /** Decoded 24-byte {@code MVBL} vanilla block light-emission override ({@code 0..=15}). */
    public record VanillaBlockLightDef(long blockHash, String blockId, int light) {}

    /** Parsed {@code MEXT} payload bundle (empty when {@link #MCNT_FLAG_EXT_DIR} is clear). */
    public record Parsed(
        Map<Integer, DirEntry> entries,
        GameEventDef[] gameEvents,
        SpawnEggDef[] spawnEggs,
        ProjectileExtraDef[] projExtras,
        ItemExt2Def[] itemExt2,
        ItemAttrModDef[] itemAttrMods,
        SkullDef[] skulls,
        SmithingTemplateDef[] smithingTemplates,
        BlockTintDef[] blockTints,
        BlockAnimParticleDef[] blockAnimParticles,
        BlockTintProcDef[] blockTintProcs,
        SpawnPlacementDef[] spawnPlacements,
        ZombieDef[] zombies,
        BlockExt2Def[] blockExt2,
        PoiTypeDef[] poiTypes,
        VillagerProfDef[] villagerProfs,
        PotionDef[] potions,
        EntityExtDef[] entityExts,
        VanillaBlockLightDef[] vanillaBlockLights
    ) {
        public static final Parsed EMPTY = new Parsed(
            Map.of(), new GameEventDef[0], new SpawnEggDef[0],
            new ProjectileExtraDef[0], new ItemExt2Def[0], new ItemAttrModDef[0],
            new SkullDef[0], new SmithingTemplateDef[0], new BlockTintDef[0],
            new BlockAnimParticleDef[0], new BlockTintProcDef[0],
            new SpawnPlacementDef[0], new ZombieDef[0], new BlockExt2Def[0],
            new PoiTypeDef[0], new VillagerProfDef[0],
            new PotionDef[0], new EntityExtDef[0], new VanillaBlockLightDef[0]);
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
        DirEntry mprj = entries.get(Integer.valueOf(MPRJ_MAGIC));
        ProjectileExtraDef[] projExtras = mprj != null
            ? parseProjExtras(mcnt, mprj, (int) poolOff, (int) poolLen)
            : new ProjectileExtraDef[0];
        DirEntry mit2 = entries.get(Integer.valueOf(MIT2_MAGIC));
        ItemExt2Def[] itemExt2 = mit2 != null
            ? parseItemExt2(mcnt, mit2, (int) poolOff, (int) poolLen)
            : new ItemExt2Def[0];
        DirEntry miam = entries.get(Integer.valueOf(MIAM_MAGIC));
        ItemAttrModDef[] itemAttrMods = miam != null
            ? parseItemAttrMods(mcnt, miam, (int) poolOff, (int) poolLen)
            : new ItemAttrModDef[0];
        DirEntry mskl = entries.get(Integer.valueOf(MSKL_MAGIC));
        SkullDef[] skulls = mskl != null
            ? parseSkulls(mcnt, mskl, (int) poolOff, (int) poolLen)
            : new SkullDef[0];
        DirEntry msmt = entries.get(Integer.valueOf(MSMT_MAGIC));
        SmithingTemplateDef[] smithingTemplates = msmt != null
            ? parseSmithingTemplates(mcnt, msmt, (int) poolOff, (int) poolLen)
            : new SmithingTemplateDef[0];
        DirEntry mbtn = entries.get(Integer.valueOf(MBTN_MAGIC));
        BlockTintDef[] blockTints = mbtn != null ? parseBlockTints(mcnt, mbtn) : new BlockTintDef[0];
        DirEntry mbap = entries.get(Integer.valueOf(MBAP_MAGIC));
        BlockAnimParticleDef[] blockAnimParticles = mbap != null
            ? parseBlockAnimParticles(mcnt, mbap, (int) poolOff, (int) poolLen)
            : new BlockAnimParticleDef[0];
        DirEntry mbtp = entries.get(Integer.valueOf(MBTP_MAGIC));
        BlockTintProcDef[] blockTintProcs = mbtp != null ? parseBlockTintProcs(mcnt, mbtp) : new BlockTintProcDef[0];
        DirEntry mspn = entries.get(Integer.valueOf(MSPN_MAGIC));
        SpawnPlacementDef[] spawnPlacements = mspn != null ? parseSpawnPlacements(mcnt, mspn) : new SpawnPlacementDef[0];
        DirEntry mzmb = entries.get(Integer.valueOf(MZMB_MAGIC));
        ZombieDef[] zombies = mzmb != null ? parseZombies(mcnt, mzmb, (int) poolOff, (int) poolLen) : new ZombieDef[0];
        DirEntry mbx2 = entries.get(Integer.valueOf(MBX2_MAGIC));
        BlockExt2Def[] blockExt2 = mbx2 != null ? parseBlockExt2(mcnt, mbx2, (int) poolOff, (int) poolLen) : new BlockExt2Def[0];
        DirEntry mpoi = entries.get(Integer.valueOf(MPOI_MAGIC));
        PoiTypeDef[] poiTypes = mpoi != null ? parsePoiTypes(mcnt, mpoi, (int) poolOff, (int) poolLen) : new PoiTypeDef[0];
        DirEntry mvpr = entries.get(Integer.valueOf(MVPR_MAGIC));
        VillagerProfDef[] villagerProfs = mvpr != null ? parseVillagerProfs(mcnt, mvpr, (int) poolOff, (int) poolLen) : new VillagerProfDef[0];
        DirEntry mpot = entries.get(Integer.valueOf(MPOT_MAGIC));
        PotionDef[] potions = mpot != null
            ? parsePotions(mcnt, mpot, (int) poolOff, (int) poolLen)
            : new PotionDef[0];
        DirEntry menx = entries.get(Integer.valueOf(MENX_MAGIC));
        EntityExtDef[] entityExts = menx != null
            ? parseEntityExts(mcnt, menx, (int) poolOff, (int) poolLen)
            : new EntityExtDef[0];
        DirEntry mvbl = entries.get(Integer.valueOf(MVBL_MAGIC));
        VanillaBlockLightDef[] vanillaBlockLights = mvbl != null
            ? parseVanillaBlockLights(mcnt, mvbl, (int) poolOff, (int) poolLen)
            : new VanillaBlockLightDef[0];
        return new Parsed(Collections.unmodifiableMap(entries), gameEvents, spawnEggs,
            projExtras, itemExt2, itemAttrMods, skulls, smithingTemplates, blockTints, blockAnimParticles, blockTintProcs,
            spawnPlacements, zombies, blockExt2, poiTypes, villagerProfs, potions, entityExts, vanillaBlockLights);
    }

    private static boolean isKnownTag(int tag) {
        return tag == MGEV_MAGIC || tag == MSEG_MAGIC || tag == MPRJ_MAGIC
            || tag == MIT2_MAGIC || tag == MIAM_MAGIC || tag == MSKL_MAGIC || tag == MSMT_MAGIC
            || tag == MBTN_MAGIC || tag == MBAP_MAGIC || tag == MBTP_MAGIC
            || tag == MSPN_MAGIC || tag == MZMB_MAGIC || tag == MBX2_MAGIC
            || tag == MPOI_MAGIC || tag == MVPR_MAGIC
            || tag == MPOT_MAGIC || tag == MENX_MAGIC || tag == MVBL_MAGIC;
    }

    private static SpawnPlacementDef[] parseSpawnPlacements(byte[] mcnt, DirEntry e) {
        if (e.version() != MSPN_VERSION) {
            throw new IllegalArgumentException("unsupported MSPN version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSPN_MAGIC, STRIDE_SPAWN_PLACEMENT, MSPN_VERSION, SPAWN_PLACEMENT_MAX_COUNT, "MSPN");
        SpawnPlacementDef[] out = new SpawnPlacementDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SPAWN_PLACEMENT;
            long eh = le64(mcnt, at);
            int pt = mcnt[at + 8] & 0xFF;
            int hm = mcnt[at + 9] & 0xFF;
            int pred = mcnt[at + 10] & 0xFF;
            int rsv1 = mcnt[at + 11] & 0xFF;
            int rsv2 = Xxh64.le32(mcnt, at + 12);
            if (eh == 0L || pt > SPAWN_PLACE_MAX || hm > SPAWN_HM_MAX || pred > SPAWN_PRED_MAX || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MSPN invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(eh, prev) <= 0) {
                throw new IllegalArgumentException("MSPN entity_hash unsorted or duplicate at " + i);
            }
            out[i] = new SpawnPlacementDef(eh, pt, hm, pred);
            prev = eh;
        }
        return out;
    }

    private static PoiTypeDef[] parsePoiTypes(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPOI_VERSION) throw new IllegalArgumentException("unsupported MPOI version: " + e.version());
        int cnt = validateFixedHeader(mcnt, e, MPOI_MAGIC, STRIDE_POI_TYPE, MPOI_VERSION, POI_TYPE_MAX_COUNT, "MPOI");
        PoiTypeDef[] out = new PoiTypeDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_POI_TYPE;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prev) <= 0)) {
                throw new IllegalArgumentException("MPOI id_hash invalid or unsorted at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int bOff = Xxh64.le32(mcnt, at + 16);
            int bLen = Xxh64.le32(mcnt, at + 20);
            int tickets = le16u(mcnt, at + 24);
            int range = le16u(mcnt, at + 26);
            int rsv = Xxh64.le32(mcnt, at + 28);
            if (nLen <= 0 || bLen <= 0 || tickets < 1 || tickets > POI_MAX_TICKETS
                || range < 1 || range > POI_MAX_RANGE || rsv != 0) {
                throw new IllegalArgumentException("MPOI invalid record at " + i);
            }
            out[i] = new PoiTypeDef(h, readUtf8(mcnt, poolOff, poolLen, nOff, nLen),
                readUtf8(mcnt, poolOff, poolLen, bOff, bLen), tickets, range);
            prev = h;
        }
        return out;
    }

    private static ZombieDef[] parseZombies(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MZMB_VERSION) {
            throw new IllegalArgumentException("unsupported MZMB version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MZMB_MAGIC, STRIDE_ZOMBIE_DEF, MZMB_VERSION, ZOMBIE_DEF_MAX_COUNT, "MZMB");
        ZombieDef[] out = new ZombieDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ZOMBIE_DEF;
            long eh = le64(mcnt, at);
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int eOff = Xxh64.le32(mcnt, at + 16);
            int eLen = Xxh64.le32(mcnt, at + 20);
            int flags = mcnt[at + 24] & 0xFF;
            int sound = mcnt[at + 25] & 0xFF;
            int rsv1 = le16u(mcnt, at + 26);
            int rsv2 = Xxh64.le32(mcnt, at + 28);
            if (eh == 0L || (flags & ~ZOMBIE_FLAGS_MASK) != 0 || sound > ZOMBIE_SOUND_MAX || rsv1 != 0 || rsv2 != 0) {
                throw new IllegalArgumentException("MZMB invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(eh, prev) <= 0) {
                throw new IllegalArgumentException("MZMB entity_hash unsorted or duplicate at " + i);
            }
            String tex = tLen > 0 ? readUtf8(mcnt, poolOff, poolLen, tOff, tLen) : "";
            String eyes = eLen > 0 ? readUtf8(mcnt, poolOff, poolLen, eOff, eLen) : "";
            out[i] = new ZombieDef(eh, tex, eyes, flags, sound);
            prev = eh;
        }
        return out;
    }

    private static BlockExt2Def[] parseBlockExt2(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MBX2_VERSION) {
            throw new IllegalArgumentException("unsupported MBX2 version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MBX2_MAGIC, STRIDE_BLOCK_EXT2, MBX2_VERSION, BLOCK_EXT2_MAX_COUNT, "MBX2");
        BlockExt2Def[] out = new BlockExt2Def[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_EXT2;
            long bh = le64(mcnt, at);
            int flags = Xxh64.le32(mcnt, at + 8);
            int beamArgb = Xxh64.le32(mcnt, at + 12);
            float speed = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float stuckXz = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float stuckY = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            int sOff = Xxh64.le32(mcnt, at + 28);
            int sLen = Xxh64.le32(mcnt, at + 32);
            int rawFriction = Xxh64.le32(mcnt, at + 36);
            boolean hasFriction = (flags & MBX2_HAS_FRICTION) != 0;
            float friction = hasFriction ? Float.intBitsToFloat(rawFriction) : 0.0f;
            boolean frictionOk = hasFriction
                ? (Float.isFinite(friction) && friction > 0.0f && friction <= 1.0f)
                : (rawFriction == 0);
            long grazeHash = le64(mcnt, at + 40);
            boolean floatsOk = Float.isFinite(speed) && speed >= 0.0f && speed <= 16.0f
                && Float.isFinite(stuckXz) && stuckXz >= 0.0f && stuckXz <= 1.0f
                && Float.isFinite(stuckY) && stuckY >= 0.0f && stuckY <= 1.0f
                && frictionOk;
            if (bh == 0L || (flags & ~MBX2_FLAGS_MASK) != 0 || !floatsOk) {
                throw new IllegalArgumentException("MBX2 invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(bh, prev) <= 0) {
                throw new IllegalArgumentException("MBX2 block_hash unsorted or duplicate at " + i);
            }
            String soundSet = sLen > 0 ? readUtf8(mcnt, poolOff, poolLen, sOff, sLen) : "";
            out[i] = new BlockExt2Def(bh, flags, beamArgb, speed, stuckXz, stuckY, soundSet, grazeHash, friction);
            prev = bh;
        }
        return out;
    }

    private static VillagerProfDef[] parseVillagerProfs(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        if (ver != MVPR_VERSION && ver != MVPR_VERSION_V2) {
            throw new IllegalArgumentException("unsupported MVPR version: " + ver);
        }
        boolean hasV2 = ver == MVPR_VERSION_V2;
        int stride = hasV2 ? STRIDE_VILLAGER_PROF_V2 : STRIDE_VILLAGER_PROF;
        int cnt = validateFixedHeader(mcnt, e, MVPR_MAGIC, stride, ver, VILLAGER_PROF_MAX_COUNT, "MVPR");
        VillagerProfDef[] out = new VillagerProfDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prev) <= 0)) {
                throw new IllegalArgumentException("MVPR id_hash invalid or unsorted at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int pOff = Xxh64.le32(mcnt, at + 16);
            int pLen = Xxh64.le32(mcnt, at + 20);
            int sOff = Xxh64.le32(mcnt, at + 24);
            int sLen = Xxh64.le32(mcnt, at + 28);
            int kOff = Xxh64.le32(mcnt, at + 32);
            int kLen = Xxh64.le32(mcnt, at + 36);
            int tOff = Xxh64.le32(mcnt, at + 40);
            int tLen = Xxh64.le32(mcnt, at + 44);
            if (nLen <= 0 || pLen <= 0 || sLen < 0 || kLen < 0 || tLen < 0) {
                throw new IllegalArgumentException("MVPR invalid record at " + i);
            }
            String heroGift = "";
            if (hasV2) {
                int gOff = Xxh64.le32(mcnt, at + 48);
                int gLen = Xxh64.le32(mcnt, at + 52);
                if (gLen < 0 || (gLen == 0 && gOff != 0)) {
                    throw new IllegalArgumentException("MVPR invalid hero_gift span at " + i);
                }
                if (gLen > 0) {
                    heroGift = readUtf8(mcnt, poolOff, poolLen, gOff, gLen);
                    if (!ItemExtras.isValidNsId(heroGift)) {
                        throw new IllegalArgumentException("MVPR invalid hero_gift identifier at " + i);
                    }
                }
            }
            out[i] = new VillagerProfDef(
                h,
                readUtf8(mcnt, poolOff, poolLen, nOff, nLen),
                readUtf8(mcnt, poolOff, poolLen, pOff, pLen),
                sLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, sOff, sLen),
                kLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, kOff, kLen),
                tLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, tOff, tLen),
                heroGift);
            prev = h;
        }
        return out;
    }

    /**
     * Returns {@code true} when {@code key} is a valid canonical {@code MBAP} v2 scoped config key
     * ({@code "<mod_id>.<subkey>"}), matching {@code content.is_valid_block_anim_particle_cfg_key}.
     */
    public static boolean isValidBlockAnimParticleCfgKey(String key) {
        if (key == null || key.length() < 3 || key.length() > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES) {
            return false;
        }
        int utf8Len = 0;
        int len = key.length();
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if (c < 0x80) {
                utf8Len += 1;
            } else if (c < 0x800) {
                utf8Len += 2;
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= len || !Character.isLowSurrogate(key.charAt(i + 1))) {
                    return false;
                }
                utf8Len += 4;
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            } else {
                utf8Len += 3;
            }
            if (utf8Len > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES) {
                return false;
            }
        }
        int dot = key.indexOf('.');
        if (dot <= 0 || dot > BLOCK_ANIM_PARTICLE_MAX_MOD_ID_BYTES || dot + 1 >= len) {
            return false;
        }
        String modId = key.substring(0, dot);
        if ("marrow".equals(modId) || isWindowsReservedModId(modId)) {
            return false;
        }
        for (int i = 0; i < dot; i++) {
            char c = key.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        int subStart = dot + 1;
        if (key.charAt(subStart) == '.' || key.charAt(len - 1) == '.') {
            return false;
        }
        if (len - subStart >= 2 && key.charAt(subStart) == '_' && key.charAt(subStart + 1) == '_') {
            return false;
        }
        boolean prevDot = false;
        int depth = 1;
        for (int i = subStart; i < len; i++) {
            char c = key.charAt(i);
            if (c <= 0x20 || (c >= 0x7F && c <= 0x9F) || c == 0xFEFF) {
                return false;
            }
            if (c == '=' || c == ':' || c == '"' || c == '[' || c == ']' || c == '\\' || c == '#' || c == ';') {
                return false;
            }
            if (c == '/' && i + 1 < len && key.charAt(i + 1) == '/') {
                return false;
            }
            if (c == '.') {
                if (prevDot) {
                    return false;
                }
                depth++;
                if (depth > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_DEPTH) {
                    return false;
                }
                prevDot = true;
            } else {
                prevDot = false;
            }
        }
        return true;
    }

    private static boolean isWindowsReservedModId(String id) {
        return switch (id) {
            case "con", "prn", "aux", "nul",
                "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
                "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9" -> true;
            default -> false;
        };
    }

    private static BlockAnimParticleDef[] parseBlockAnimParticles(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        if (ver != MBAP_VERSION && ver != MBAP_VERSION_V2) {
            throw new IllegalArgumentException("unsupported MBAP version: " + ver);
        }
        boolean hasV2 = ver == MBAP_VERSION_V2;
        int stride = hasV2 ? STRIDE_BLOCK_ANIM_PARTICLE_V2 : STRIDE_BLOCK_ANIM_PARTICLE;
        int cnt = validateFixedHeader(mcnt, e, MBAP_MAGIC, stride, ver, BLOCK_ANIM_PARTICLE_MAX_COUNT, "MBAP");
        BlockAnimParticleDef[] out = new BlockAnimParticleDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long bh = le64(mcnt, at);
            long ph = le64(mcnt, at + 8);
            float chance = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            int flags = Xxh64.le32(mcnt, at + 20);
            if (bh == 0L || ph == 0L || !Float.isFinite(chance) || chance <= 0.0f || chance > 1.0f
                || (flags & ~BLOCK_ANIM_PARTICLE_FLAGS_MASK) != 0) {
                throw new IllegalArgumentException("MBAP invalid record at " + i);
            }
            if (i > 0 && Long.compareUnsigned(bh, prevHash) <= 0) {
                throw new IllegalArgumentException("MBAP block_hash unsorted or duplicate at " + i);
            }
            String cfgKey = "";
            if (hasV2) {
                int kOff = Xxh64.le32(mcnt, at + 24);
                int kLen = Xxh64.le32(mcnt, at + 28);
                if (kLen < 0 || kLen > BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES || (kLen == 0 && kOff != 0)) {
                    throw new IllegalArgumentException("MBAP invalid cfg_key span at " + i);
                }
                if (kLen > 0) {
                    cfgKey = readUtf8(mcnt, poolOff, poolLen, kOff, kLen);
                    if (!isValidBlockAnimParticleCfgKey(cfgKey)) {
                        throw new IllegalArgumentException("MBAP invalid cfg_key at " + i);
                    }
                }
            }
            out[i] = new BlockAnimParticleDef(bh, ph, chance, flags, cfgKey);
            prevHash = bh;
        }
        return out;
    }

    private static PotionDef[] parsePotions(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPOT_VERSION) {
            throw new IllegalArgumentException("unsupported MPOT version: " + e.version());
        }
        int off = e.offset();
        int len = e.length();
        if (len < 16 || off < 0 || len > mcnt.length - off) {
            throw new IllegalArgumentException("MPOT header out of bounds");
        }
        if (Xxh64.le32(mcnt, off) != MPOT_MAGIC) {
            throw new IllegalArgumentException("bad MPOT magic");
        }
        long cntL = Integer.toUnsignedLong(Xxh64.le32(mcnt, off + 4));
        int stride = Xxh64.le32(mcnt, off + 8);
        int ver = Xxh64.le32(mcnt, off + 12);
        if (ver != MPOT_VERSION || stride != STRIDE_POTION_DEF) {
            throw new IllegalArgumentException("bad MPOT version/stride");
        }
        int rem = len - 16;
        if (cntL > POTION_DEF_MAX_COUNT || cntL > rem / STRIDE_POTION_DEF) {
            throw new IllegalArgumentException("MPOT count out of bounds: " + cntL);
        }
        int cnt = (int) cntL;
        int hdrBytes = cnt * STRIDE_POTION_DEF;
        int effBytes = rem - hdrBytes;
        if ((effBytes % STRIDE_POTION_EFF) != 0) {
            throw new IllegalArgumentException("MPOT trailing effect bytes unaligned");
        }
        int effTotal = effBytes / STRIDE_POTION_EFF;
        if (effTotal > cnt * POTION_MAX_EFFECTS) {
            throw new IllegalArgumentException("MPOT effect count exceeds cap");
        }
        int hdrBase = off + 16;
        int effBase = hdrBase + hdrBytes;
        PotionDef[] out = new PotionDef[cnt];
        long prevHash = 0L;
        int expectedStart = 0;
        for (int i = 0; i < cnt; i++) {
            int at = hdrBase + i * STRIDE_POTION_DEF;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MPOT id_hash unsorted or duplicate at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int bOff = Xxh64.le32(mcnt, at + 16);
            int bLen = Xxh64.le32(mcnt, at + 20);
            int eStart = Xxh64.le32(mcnt, at + 24);
            int eCount = le16u(mcnt, at + 28);
            int flags = le16u(mcnt, at + 30);
            if (nLen <= 0 || flags != 0 || eCount > POTION_MAX_EFFECTS
                || eStart != expectedStart || eCount > effTotal - eStart) {
                throw new IllegalArgumentException("MPOT invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            String baseName = bLen > 0 ? readUtf8(mcnt, poolOff, poolLen, bOff, bLen) : "";
            PotionEffectDef[] effs = new PotionEffectDef[eCount];
            for (int k = 0; k < eCount; k++) {
                int ea = effBase + (eStart + k) * STRIDE_POTION_EFF;
                int efOff = Xxh64.le32(mcnt, ea);
                int efLen = Xxh64.le32(mcnt, ea + 4);
                int dur = Xxh64.le32(mcnt, ea + 8);
                int amp = mcnt[ea + 12] & 0xFF;
                int efl = mcnt[ea + 13] & 0xFF;
                int rsv = le16u(mcnt, ea + 14);
                if (efLen <= 0 || dur < -1 || (efl & ~POTION_EFF_FLAGS_MASK) != 0 || rsv != 0) {
                    throw new IllegalArgumentException("MPOT invalid effect at " + i + ":" + k);
                }
                effs[k] = new PotionEffectDef(readUtf8(mcnt, poolOff, poolLen, efOff, efLen), dur, amp, efl);
            }
            out[i] = new PotionDef(id, h, baseName, effs);
            expectedStart = eStart + eCount;
            prevHash = h;
        }
        if (expectedStart != effTotal) {
            throw new IllegalArgumentException("MPOT trailing orphan effects");
        }
        return out;
    }

    private static EntityExtDef[] parseEntityExts(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MENX_VERSION) {
            throw new IllegalArgumentException("unsupported MENX version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MENX_MAGIC, STRIDE_ENTITY_EXT, MENX_VERSION, ENTITY_EXT_MAX_COUNT, "MENX");
        EntityExtDef[] out = new EntityExtDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ENTITY_EXT;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MENX entity_hash unsorted or duplicate at " + i);
            }
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int aOff = Xxh64.le32(mcnt, at + 16);
            int aLen = Xxh64.le32(mcnt, at + 20);
            int fl = Xxh64.le32(mcnt, at + 24);
            int tint = Xxh64.le32(mcnt, at + 28);
            int ds = mcnt[at + 32] & 0xFF;
            int mn = mcnt[at + 33] & 0xFF;
            int mx = mcnt[at + 34] & 0xFF;
            int rsv = mcnt[at + 35] & 0xFF;
            float sc = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 36));
            if (rsv != 0 || (fl & ~MENX_FLAGS_MASK) != 0
                || ds > MENX_MAX_CUBE_SIZE || mn > MENX_MAX_CUBE_SIZE || mx > MENX_MAX_CUBE_SIZE
                || (mn > 0 && mx > 0 && mn > mx)
                || !Float.isFinite(sc) || sc < 0.0f || sc > 16.0f) {
                throw new IllegalArgumentException("MENX invalid record at " + i);
            }
            String tex = tLen > 0 ? readUtf8(mcnt, poolOff, poolLen, tOff, tLen) : "";
            String aux = aLen > 0 ? readUtf8(mcnt, poolOff, poolLen, aOff, aLen) : "";
            out[i] = new EntityExtDef(h, tex, aux, fl, tint, ds, mn, mx, sc);
            prevHash = h;
        }
        return out;
    }

    /** Returns {@code true} when {@code s} is a valid lowercase {@code minecraft:<path>} block ID (11..=256 bytes). */
    public static boolean isValidVanillaBlockId(String s) {
        return s != null
            && s.length() >= VANILLA_BLOCK_LIGHT_MIN_ID_BYTES
            && s.length() <= VANILLA_BLOCK_LIGHT_MAX_ID_BYTES
            && s.startsWith("minecraft:")
            && ItemExtras.isValidNsId(s);
    }

    private static VanillaBlockLightDef[] parseVanillaBlockLights(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MVBL_VERSION) {
            throw new IllegalArgumentException("unsupported MVBL version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MVBL_MAGIC, STRIDE_VANILLA_BLOCK_LIGHT, MVBL_VERSION, VANILLA_BLOCK_LIGHT_MAX_COUNT, "MVBL");
        VanillaBlockLightDef[] out = new VanillaBlockLightDef[cnt];
        long prevHash = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_VANILLA_BLOCK_LIGHT;
            long h = le64(mcnt, at);
            if (h == 0L || (i > 0 && Long.compareUnsigned(h, prevHash) <= 0)) {
                throw new IllegalArgumentException("MVBL block_hash unsorted or duplicate at " + i);
            }
            int nOff = Xxh64.le32(mcnt, at + 8);
            int nLen = Xxh64.le32(mcnt, at + 12);
            int light = mcnt[at + 16] & 0xFF;
            int flags = mcnt[at + 17] & 0xFF;
            int rsv0 = le16u(mcnt, at + 18);
            int rsv1 = Xxh64.le32(mcnt, at + 20);
            if (nLen < VANILLA_BLOCK_LIGHT_MIN_ID_BYTES || nLen > VANILLA_BLOCK_LIGHT_MAX_ID_BYTES
                || light > VANILLA_BLOCK_LIGHT_MAX || flags != 0 || rsv0 != 0 || rsv1 != 0) {
                throw new IllegalArgumentException("MVBL invalid record at " + i);
            }
            String id = readUtf8(mcnt, poolOff, poolLen, nOff, nLen);
            if (!isValidVanillaBlockId(id)) {
                throw new IllegalArgumentException("MVBL invalid vanilla block identifier at " + i);
            }
            if (Xxh64.hash(id) != h) {
                throw new IllegalArgumentException("MVBL block_hash mismatch at " + i);
            }
            out[i] = new VanillaBlockLightDef(h, id, light);
            prevHash = h;
        }
        return out;
    }
    private static BlockTintDef[] parseBlockTints(byte[] mcnt, DirEntry e) {
        if (e.version() != MBTN_VERSION) {
            throw new IllegalArgumentException("unsupported MBTN version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MBTN_MAGIC, STRIDE_BLOCK_TINT, MBTN_VERSION, BLOCK_TINT_MAX_COUNT, "MBTN");
        BlockTintDef[] out = new BlockTintDef[cnt];
        long prevHash = 0L;
        int prevIdx = -1;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_TINT;
            long h = le64(mcnt, at);
            int idx = mcnt[at + 8] & 0xFF;
            int kind = mcnt[at + 9] & 0xFF;
            int rsv = le16u(mcnt, at + 10);
            int argb = Xxh64.le32(mcnt, at + 12);
            if (h == 0L || idx > BLOCK_TINT_MAX_INDEX || !isStaticBlockTintKind(kind)
                || rsv != 0 || (kind != BLOCK_TINT_CONSTANT && argb != 0)) {
                throw new IllegalArgumentException("MBTN invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(h, prevHash);
                if (cmp < 0 || (cmp == 0 && idx <= prevIdx)) {
                    throw new IllegalArgumentException("MBTN (block_hash, tint_index) unsorted or duplicate at " + i);
                }
            }
            out[i] = new BlockTintDef(h, idx, kind, argb);
            prevHash = h;
            prevIdx = idx;
        }
        return out;
    }

    private static BlockTintProcDef[] parseBlockTintProcs(byte[] mcnt, DirEntry e) {
        if (e.version() != MBTP_VERSION) {
            throw new IllegalArgumentException("unsupported MBTP version: " + e.version());
        }
        int cnt = validateFixedHeader(
            mcnt, e, MBTP_MAGIC, STRIDE_BLOCK_TINT_PROC, MBTP_VERSION, BLOCK_TINT_PROC_MAX_COUNT, "MBTP");
        BlockTintProcDef[] out = new BlockTintProcDef[cnt];
        long prevHash = 0L;
        int prevIdx = -1;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_BLOCK_TINT_PROC;
            long h = le64(mcnt, at);
            int idx = mcnt[at + 8] & 0xFF;
            int kind = mcnt[at + 9] & 0xFF;
            int flags = le16u(mcnt, at + 10);
            int defArgb = Xxh64.le32(mcnt, at + 12);
            float p0 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float p1 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float p2 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            float p3 = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 28));
            float hueOff = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 32));
            float sat = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 36));
            float bri = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 40));
            int rsv = Xxh64.le32(mcnt, at + 44);
            boolean kindOk = kind == BLOCK_TINT_HSB_LINEAR || kind == BLOCK_TINT_HSB_SINE;
            boolean finiteOk = Float.isFinite(p0) && Float.isFinite(p1) && Float.isFinite(p2)
                && Float.isFinite(p3) && Float.isFinite(hueOff)
                && Float.isFinite(sat) && sat >= 0.0f && sat <= 1.0f
                && Float.isFinite(bri) && bri >= 0.0f && bri <= 1.0f;
            boolean divOk = (kind == BLOCK_TINT_HSB_LINEAR && p3 != 0.0f)
                || (kind == BLOCK_TINT_HSB_SINE && p0 != 0.0f && p1 != 0.0f);
            if (h == 0L || idx > BLOCK_TINT_MAX_INDEX || !kindOk || flags != 0 || rsv != 0
                || !finiteOk || !divOk) {
                throw new IllegalArgumentException("MBTP invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(h, prevHash);
                if (cmp < 0 || (cmp == 0 && idx <= prevIdx)) {
                    throw new IllegalArgumentException("MBTP (block_hash, tint_index) unsorted or duplicate at " + i);
                }
            }
            out[i] = new BlockTintProcDef(h, idx, kind, defArgb, p0, p1, p2, p3, hueOff, sat, bri);
            prevHash = h;
            prevIdx = idx;
        }
        return out;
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

    private static ProjectileExtraDef[] parseProjExtras(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MPRJ_VERSION) {
            throw new IllegalArgumentException("unsupported MPRJ version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MPRJ_MAGIC, STRIDE_PROJ_EXTRA, MPRJ_VERSION, PROJ_EXTRA_MAX_COUNT, "MPRJ");
        ProjectileExtraDef[] out = new ProjectileExtraDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_PROJ_EXTRA;
            long eh = le64(mcnt, at);
            if (eh == 0L || (i > 0 && Long.compareUnsigned(eh, prev) <= 0)) {
                throw new IllegalArgumentException("MPRJ entity_hash invalid or unsorted at " + i);
            }
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int mode = mcnt[at + 16] & 0xFF;
            int flags = mcnt[at + 17] & 0xFF;
            int fuse = le16u(mcnt, at + 18);
            float wi = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float rest = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            float spin = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 28));
            long dt = le64(mcnt, at + 32);
            if (tLen < 0 || mode > PROJ_RENDER_MAX || flags != 0
                || !Float.isFinite(wi) || wi < 0.0f || wi > 1.0f
                || !Float.isFinite(rest) || rest < 0.0f || rest > 1.0f
                || !Float.isFinite(spin) || spin < 0.0f || spin > 360.0f) {
                throw new IllegalArgumentException("MPRJ invalid record at " + i);
            }
            String tex = tLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            out[i] = new ProjectileExtraDef(eh, tex, mode, fuse, wi, rest, spin, dt);
            prev = eh;
        }
        return out;
    }

    private static ItemExt2Def[] parseItemExt2(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        int ver = e.version();
        if (ver != MIT2_VERSION && ver != MIT2_VERSION_V2) {
            throw new IllegalArgumentException("unsupported MIT2 version: " + ver);
        }
        int stride = ver == MIT2_VERSION_V2 ? STRIDE_ITEM_EXT2_V2 : STRIDE_ITEM_EXT2;
        int cnt = validateFixedHeader(mcnt, e, MIT2_MAGIC, stride, ver, ITEM_EXT2_MAX_COUNT, "MIT2");
        ItemExt2Def[] out = new ItemExt2Def[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * stride;
            long ih = le64(mcnt, at);
            if (ih == 0L || (i > 0 && Long.compareUnsigned(ih, prev) <= 0)) {
                throw new IllegalArgumentException("MIT2 item_hash invalid or unsorted at " + i);
            }
            int ib = mcnt[at + 8] & 0xFF;
            int flags = mcnt[at + 9] & 0xFF;
            int range = le16u(mcnt, at + 10);
            int draw = le16u(mcnt, at + 12);
            int maxAnvilLen = mcnt[at + 14] & 0xFF;
            int rsv = mcnt[at + 15] & 0xFF;
            float dis = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float bdel = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            float bfac = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 24));
            float bang = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 28));
            int rOff = Xxh64.le32(mcnt, at + 32);
            int rLen = Xxh64.le32(mcnt, at + 36);
            int tOff = Xxh64.le32(mcnt, at + 40);
            int tLen = Xxh64.le32(mcnt, at + 44);
            int eOff = Xxh64.le32(mcnt, at + 48);
            int eLen = Xxh64.le32(mcnt, at + 52);
            float ap = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 56));
            float vm = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 60));
            float dsm = ver == MIT2_VERSION_V2 ? Float.intBitsToFloat(Xxh64.le32(mcnt, at + 64)) : 0.0f;
            float bdmg = ver == MIT2_VERSION_V2 ? Float.intBitsToFloat(Xxh64.le32(mcnt, at + 68)) : 0.0f;
            if (rsv != 0
                || (maxAnvilLen != 0 && (maxAnvilLen < MIT2_MIN_ANVIL_NAME_LEN || maxAnvilLen > MIT2_MAX_ANVIL_NAME_LEN))
                || ib > ITEM_BASE_MAX || (flags & ~MIT2_FLAGS_MASK) != 0
                || rLen < 0 || tLen < 0 || eLen < 0 || (ib == ITEM_BASE_ARROW && rLen == 0)
                || !Float.isFinite(dis) || dis < 0.0f || dis > 3600.0f
                || !Float.isFinite(bdel) || bdel < 0.0f || bdel > 60.0f
                || !Float.isFinite(bfac) || bfac < 0.0f || bfac > 1.0f
                || !Float.isFinite(bang) || bang < 0.0f || bang > 360.0f
                || !Float.isFinite(ap) || ap < 0.0f || ap > 1.0f
                || !Float.isFinite(vm) || vm < 0.0f || vm > 16.0f
                || !Float.isFinite(dsm) || dsm < 0.0f || dsm > 16.0f
                || !Float.isFinite(bdmg) || bdmg < 0.0f || bdmg > 1024.0f) {
                throw new IllegalArgumentException("MIT2 invalid record at " + i);
            }
            String ref = rLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, rOff, rLen);
            String tr = tLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            String en = eLen == 0 ? "" : readUtf8(mcnt, poolOff, poolLen, eOff, eLen);
            out[i] = new ItemExt2Def(ih, ib, flags, range, draw, dis, bdel, bfac, bang, ref, tr, en, ap, vm, maxAnvilLen, dsm, bdmg);
            prev = ih;
        }
        return out;
    }

    private static ItemAttrModDef[] parseItemAttrMods(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MIAM_VERSION) {
            throw new IllegalArgumentException("unsupported MIAM version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MIAM_MAGIC, STRIDE_ITEM_ATTR_MOD, MIAM_VERSION, ITEM_ATTR_MOD_MAX_COUNT, "MIAM");
        ItemAttrModDef[] out = new ItemAttrModDef[cnt];
        long prevIh = 0L;
        long prevMh = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_ITEM_ATTR_MOD;
            long ih = le64(mcnt, at);
            long mh = le64(mcnt, at + 8);
            int aOff = Xxh64.le32(mcnt, at + 16);
            int aLen = Xxh64.le32(mcnt, at + 20);
            int mOff = Xxh64.le32(mcnt, at + 24);
            int mLen = Xxh64.le32(mcnt, at + 28);
            double amt = Double.longBitsToDouble(le64(mcnt, at + 32));
            int op = mcnt[at + 40] & 0xFF;
            int sg = mcnt[at + 41] & 0xFF;
            if (ih == 0L || aLen <= 0 || mLen <= 0 || !Double.isFinite(amt)
                || op > ITEM_ATTR_OP_MAX || sg > SLOT_GROUP_MAX
                || le16u(mcnt, at + 42) != 0 || Xxh64.le32(mcnt, at + 44) != 0) {
                throw new IllegalArgumentException("MIAM invalid record at " + i);
            }
            if (i > 0) {
                int cmp = Long.compareUnsigned(ih, prevIh);
                if (cmp < 0 || (cmp == 0 && Long.compareUnsigned(mh, prevMh) <= 0)) {
                    throw new IllegalArgumentException("MIAM unsorted or duplicate key at " + i);
                }
            }
            String attr = readUtf8(mcnt, poolOff, poolLen, aOff, aLen);
            String modId = readUtf8(mcnt, poolOff, poolLen, mOff, mLen);
            out[i] = new ItemAttrModDef(ih, mh, attr, modId, amt, op, sg);
            prevIh = ih;
            prevMh = mh;
        }
        return out;
    }

    private static SkullDef[] parseSkulls(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSKL_VERSION) {
            throw new IllegalArgumentException("unsupported MSKL version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSKL_MAGIC, STRIDE_SKULL_DEF, MSKL_VERSION, SKULL_DEF_MAX_COUNT, "MSKL");
        SkullDef[] out = new SkullDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SKULL_DEF;
            long bh = le64(mcnt, at);
            if (bh == 0L || (i > 0 && Long.compareUnsigned(bh, prev) <= 0)) {
                throw new IllegalArgumentException("MSKL block_hash unsorted, zero, or duplicate at " + i);
            }
            int tOff = Xxh64.le32(mcnt, at + 8);
            int tLen = Xxh64.le32(mcnt, at + 12);
            int oOff = Xxh64.le32(mcnt, at + 16);
            int oLen = Xxh64.le32(mcnt, at + 20);
            int preset = mcnt[at + 24] & 0xFF;
            int flags = mcnt[at + 25] & 0xFF;
            int tw = le16u(mcnt, at + 26);
            int th = le16u(mcnt, at + 28);
            int rsv = le16u(mcnt, at + 30);
            int nOff = Xxh64.le32(mcnt, at + 32);
            int nLen = Xxh64.le32(mcnt, at + 36);
            if (tLen <= 0 || preset > SKULL_PRESET_MAX || (flags & ~SKULL_FLAGS_MASK) != 0 || rsv != 0) {
                throw new IllegalArgumentException("MSKL invalid record at " + i);
            }
            String tex = readUtf8(mcnt, poolOff, poolLen, tOff, tLen);
            String ov = oLen > 0 ? readUtf8(mcnt, poolOff, poolLen, oOff, oLen) : "";
            String ns = nLen > 0 ? readUtf8(mcnt, poolOff, poolLen, nOff, nLen) : "";
            out[i] = new SkullDef(bh, tex, ov, preset, flags, tw, th, ns);
            prev = bh;
        }
        return out;
    }

    private static SmithingTemplateDef[] parseSmithingTemplates(byte[] mcnt, DirEntry e, int poolOff, int poolLen) {
        if (e.version() != MSMT_VERSION) {
            throw new IllegalArgumentException("unsupported MSMT version: " + e.version());
        }
        int cnt = validateFixedHeader(mcnt, e, MSMT_MAGIC, STRIDE_SMITHING_TMPL, MSMT_VERSION, SMITHING_TMPL_MAX_COUNT, "MSMT");
        SmithingTemplateDef[] out = new SmithingTemplateDef[cnt];
        long prev = 0L;
        int base = e.offset() + 16;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_SMITHING_TMPL;
            long ih = le64(mcnt, at);
            if (ih == 0L || (i > 0 && Long.compareUnsigned(ih, prev) <= 0)) {
                throw new IllegalArgumentException("MSMT item_hash unsorted, zero, or duplicate at " + i);
            }
            int l0 = Xxh64.le32(mcnt, at + 12);
            int l1 = Xxh64.le32(mcnt, at + 20);
            int l2 = Xxh64.le32(mcnt, at + 28);
            int l3 = Xxh64.le32(mcnt, at + 36);
            int l4 = Xxh64.le32(mcnt, at + 44);
            int l5 = Xxh64.le32(mcnt, at + 52);
            if (l0 <= 0 || l1 <= 0 || l2 <= 0 || l3 <= 0) {
                throw new IllegalArgumentException("MSMT missing required translation key at " + i);
            }
            String s0 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 8), l0);
            String s1 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 16), l1);
            String s2 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 24), l2);
            String s3 = readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 32), l3);
            String s4 = l4 > 0 ? readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 40), l4) : "";
            String s5 = l5 > 0 ? readUtf8(mcnt, poolOff, poolLen, Xxh64.le32(mcnt, at + 48), l5) : "";
            out[i] = new SmithingTemplateDef(ih, s0, s1, s2, s3, s4, s5);
            prev = ih;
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
