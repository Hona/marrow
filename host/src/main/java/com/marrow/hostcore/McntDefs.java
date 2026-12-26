package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-data {@code MCNT} v1 table constants, entity/enchantment/effect decoders, enchantment JSON
 * synthesis, and shared resource/channel ID helpers. Zero bytecode emission and zero reflection.
 */
public final class McntDefs {
    public static final int TBL_BLOCK = 0;
    public static final int STRIDE_BLOCK = 48;
    public static final int RENDER_SOLID = 0;
    public static final int RENDER_CUTOUT = 1;
    public static final int RENDER_TRANSLUCENT = 2;
    public static final int BLK_REQUIRES_TOOL = 1 << 0;
    public static final int BLK_OPAQUE = 1 << 1;
    public static final int BLK_TICKLESS = 1 << 2;
    public static final int BLK_REPLACEABLE = 1 << 3;
    public static final int BLK_WATERLOGGABLE = 1 << 4;
    public static final int BLK_SUB_BOX_SHAPE = 1 << 5;
    public static final int BLK_EMITS_REDSTONE = 1 << 6;
    public static final int BLK_FACE_CLICKED = 1 << 7;
    public static final int BLK_NO_COLLISION = 1 << 8;
    public static final int BLK_DOUBLE_TALL = 1 << 9;
    /** Invisible, replaceable, non-selectable, non-colliding, silent air-like block (no {@code Properties.air()}). */
    public static final int BLK_AIR = 1 << 10;
    /** Block interacts on left-click via {@code HOOK_BLOCK_ATTACK}; defers Creative client break prediction. */
    public static final int BLK_ATTACK_INTERACT = 1 << 11;
    /** Block provides a redstone comparator (analog output) signal ({@code 0..15}) via {@code comparator_set}. */
    public static final int BLK_HAS_COMPARATOR = 1 << 12;
    /** Orient {@code STATE_FACING_6} outward along {@code ctx.getClickedFace()}. */
    public static final int BLK_FACE_CLICKED_OUTWARD = 1 << 13;
    /** Disable entity suffocation inside this block ({@code isSuffocating = false}). */
    public static final int BLK_NO_SUFFOCATE = 1 << 14;
    /** Disable redstone conduction through this block ({@code isRedstoneConductor = false}). */
    public static final int BLK_NO_REDSTONE_CONDUCT = 1 << 15;
    /** Require a water source on placement and lock {@code STATE_WATERLOGGED} to {@code true}. */
    public static final int BLK_ALWAYS_WATERLOGGED = 1 << 16;
    /** Intercept a facing vanilla {@code DispenserBlock} via {@code .BlockEvent} ({@code BEV_DISPENSE}). */
    public static final int BLK_DISPENSER_TARGET = 1 << 17;
    /** {@code BlockDef.flags} bit 18: returns {@code 0.0f} from {@code getDestroyProgress} while {@code STATE_ACTIVE} is {@code true}. */
    public static final int BLK_UNBREAKABLE_WHEN_ACTIVE = 1 << 18;
    /** {@code BlockDef.flags} bit 19: bypasses {@code DedicatedServer.isUnderSpawnProtection} for this block. */
    public static final int BLK_BYPASS_SPAWN_PROTECTION = 1 << 19;
    /** {@code BlockDef.flags} bit 20: prevents {@code EndPlatformFeature.createEndPlatform} from overwriting this block. */
    public static final int BLK_PROTECT_FROM_END_PLATFORM = 1 << 20;
    /** Classify this block as a crop ({@code PLANT_CROP} / {@code BLOCK_CROP} / {@code MAT_CROP}, reading {@code "age"}). */
    public static final int BLK_CROP = 1 << 21;
    /** Block cannot be destroyed or dropped by explosions ({@code shouldBlockExplode -> false}, {@code dropFromExplosion -> false}). */
    public static final int BLK_EXPLOSION_IMMUNE = 1 << 22;
    /** Take {@code STATE_AXIS} from {@code ctx.getNearestLookingDirection()} instead of the clicked face. */
    public static final int BLK_AXIS_FROM_LOOK = 1 << 23;
    /** {@code BlockDef.stateBits} flags matching {@code packages/game/content/defs.blood}. */
    public static final int STATE_FACING = 1 << 0;
    public static final int STATE_LIT = 1 << 1;
    public static final int STATE_TIER = 1 << 2;
    public static final int STATE_AXIS = 1 << 3;
    public static final int STATE_OPEN = 1 << 4;
    public static final int STATE_POWERED = 1 << 5;
    public static final int STATE_WATERLOGGED = 1 << 6;
    public static final int STATE_ACTIVE = 1 << 7;
    public static final int STATE_FACING_6 = 1 << 8;
    public static final int STATE_DOUBLE_HALF = 1 << 9;
    /** Table directory index for {@code FluidDef} records (2); its {@code +12} slot points to {@code MBLB}. */
    public static final int TBL_FLUID = 2;
    /** Table directory index for {@code ChemicalDef} records (3); its {@code +12} slot points to {@code MITM}. */
    public static final int TBL_CHEMICAL = 3;
    /** Table directory index for {@code KeybindDef} records (13). */
    public static final int TBL_KEYBIND = 13;
    /** Fixed serialized byte stride of one {@code KeybindDef} record (32 bytes). */
    public static final int STRIDE_KEYBIND = 32;
    /** Table directory index for {@code StatePropSpec} records (15); its {@code +12} slot points to {@code MBSP}. */
    public static final int TBL_STATE_PROP = 15;
    /** Fixed serialized byte stride of one {@code StatePropSpec} record (32 bytes). */
    public static final int STRIDE_STATE_PROP = 32;
    /** {@code MCNT} header flag indicating an optional trailing {@code MBSP} block-state-property linkage table. */
    public static final int MCNT_FLAG_BLOCK_STATE_PROPS = 1 << 3;
    /** Little-endian {@code "MBSP"} magic word ({@code 0x5053424D}). */
    public static final int MBSP_MAGIC = 0x5053424D;
    /** Fixed {@code MBSP} header size in bytes ({@code 16}). */
    public static final int MBSP_HEADER_BYTES = 16;
    /** Fixed {@code MBSP} block-linkage entry stride in bytes ({@code 8}). */
    public static final int STRIDE_MBSP_ENTRY = 8;
    /** Byte offset of the {@code MBSP} extension offset field inside {@code MCNT} ({@code 0x13C}). */
    public static final int MCNT_MBSP_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_STATE_PROP * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;
    /** {@code MCNT} header flag indicating an optional trailing {@code MITM} item metadata table. */
    public static final int MCNT_FLAG_ITEM_META = 1 << 6;
    /** Little-endian {@code "MITM"} magic word ({@code 0x4D54494D}). */
    public static final int MITM_MAGIC = 0x4D54494D;
    /** {@code MITM} format version ({@code 1}). */
    public static final int MITM_VERSION = 1;
    /** Fixed {@code MITM} header size in bytes ({@code 16}). */
    public static final int MITM_HEADER_BYTES = 16;
    /** Fixed {@code MITM} record stride in bytes ({@code 32}). */
    public static final int STRIDE_ITEM_META = 32;
    /** Byte offset of the {@code MITM} extension offset field inside {@code MCNT} ({@code 0x7C}). */
    public static final int MCNT_MITM_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_CHEMICAL * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;
    /** {@code MCNT} header flag indicating an optional trailing {@code MTTP} static item tooltip table. */
    public static final int MCNT_FLAG_ITEM_TOOLTIPS = 1 << 10;
    /** Little-endian {@code "MTTP"} magic word ({@code 0x5054544D}). */
    public static final int MTTP_MAGIC = 0x5054544D;
    /** {@code MTTP} format version ({@code 1}). */
    public static final int MTTP_VERSION = 1;
    /** Fixed {@code MTTP} header size in bytes ({@code 24}). */
    public static final int MTTP_HEADER_BYTES = 24;
    /** Fixed {@code MTTP} sparse item entry stride in bytes ({@code 8}). */
    public static final int STRIDE_ITEM_TOOLTIP_ENTRY = 8;
    /** Fixed {@code MTTP} tooltip line stride in bytes ({@code 16}). */
    public static final int STRIDE_ITEM_TOOLTIP_LINE = 16;
    /** Maximum static tooltip translation keys declared on one {@link ItemDef88} ({@code 16}). */
    public static final int MAX_ITEM_TOOLTIP_LINES = 16;
    /** Maximum UTF-8 byte length of one static tooltip translation key ({@code 256}). */
    public static final int MAX_ITEM_TOOLTIP_KEY_BYTES = 256;
    /** Maximum total static tooltip lines stored in one {@code MTTP} table ({@code 65535}). */
    public static final int ITEM_TOOLTIP_MAX_TOTAL = 65535;
    /** {@code MTTP} line style flag bit 0: italic. */
    public static final int ITEM_TOOLTIP_FLAG_ITALIC = 1 << 0;
    /** {@code MTTP} line style flag bit 1: bold. */
    public static final int ITEM_TOOLTIP_FLAG_BOLD = 1 << 1;
    /** {@code MTTP} line style flag bit 2: underlined. */
    public static final int ITEM_TOOLTIP_FLAG_UNDERLINED = 1 << 2;
    /** {@code MTTP} line style flag bit 3: strikethrough. */
    public static final int ITEM_TOOLTIP_FLAG_STRIKETHROUGH = 1 << 3;
    /** {@code MTTP} line style flag bit 4: explicit 24-bit RGB color (allows {@code 0x000000} black). */
    public static final int ITEM_TOOLTIP_FLAG_HAS_COLOR = 1 << 4;
    /** Bitmask of all defined {@code ITEM_TOOLTIP_FLAG_*} bits. */
    public static final int ITEM_TOOLTIP_FLAG_MASK = 0x1F;
    /** Maximum valid 24-bit RGB color value ({@code 0x00FFFFFF}). */
    public static final int ITEM_TOOLTIP_COLOR_MAX = 0x00FF_FFFF;
    /** Byte offset of the {@code MTTP} extension offset field inside {@code MCNT} ({@code 0xAC}, {@code TBL_EFFECT + 12}). */
    public static final int MCNT_MTTP_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + 6 * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;
    /** {@code StatePropSpec.kind} values matching {@code packages/game/content/defs.blood}. */
    public static final int PROP_BOOL = 0;
    public static final int PROP_INT = 1;
    public static final int PROP_ENUM = 2;
    public static final int PROP_DIR = 3;
    public static final int PROP_AXIS = 4;
    /** {@code KeybindDef.context} values matching {@code packages/game/content/defs.blood}. */
    public static final int KEYCTX_INGAME = 0;
    public static final int KEYCTX_GUI = 1;
    public static final int KEYCTX_UNIVERSAL = 2;
    public static final int KEYCTX_ANY = 3;
    /** {@code TBL_KEYBIND} byte {@code +29}: {@code defaultKey} is a GLFW keyboard keycode ({@code 0} = unbound). */
    public static final int KEYTYPE_KEYBOARD = 0;
    /** {@code TBL_KEYBIND} byte {@code +29}: {@code defaultKey} is a 1-based SDL3 mouse button ({@code 1..=32}). */
    public static final int KEYTYPE_MOUSE = 1;
    /** Maximum valid 1-based SDL3 mouse button index for {@link #KEYTYPE_MOUSE}. */
    public static final int KEYBIND_MAX_MOUSE_BUTTON = 32;
    /** {@code MCNT} header flag indicating an optional trailing {@code MBLB} vanilla block-base table. */
    public static final int MCNT_FLAG_BLOCK_BASES = 1 << 4;
    /** Little-endian {@code "MBLB"} magic word ({@code 0x424C424D}). */
    public static final int MBLB_MAGIC = 0x424C424D;
    /** {@code MBLB} format version ({@code 1}). */
    public static final int MBLB_VERSION = 1;
    /** Fixed {@code MBLB} header size in bytes ({@code 16}). */
    public static final int MBLB_HEADER_BYTES = 16;
    /** Fixed {@code MBLB} record stride in bytes ({@code 16}). */
    public static final int STRIDE_BLOCK_BASE = 16;
    /** Byte offset of the {@code MBLB} extension offset field inside {@code MCNT} ({@code 0x6C}). */
    public static final int MCNT_MBLB_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_FLUID * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** {@code MBLB} vanilla block-base kind IDs matching {@code packages/game/content/defs.blood}. */
    public static final int BLOCK_BASE_NONE = 0;
    public static final int BLOCK_BASE_STAIRS = 1;
    public static final int BLOCK_BASE_SLAB = 2;
    public static final int BLOCK_BASE_WALL = 3;
    public static final int BLOCK_BASE_FENCE = 4;
    public static final int BLOCK_BASE_FENCE_GATE = 5;
    public static final int BLOCK_BASE_PANE = 6;
    public static final int BLOCK_BASE_DOOR = 7;
    public static final int BLOCK_BASE_TRAPDOOR = 8;
    public static final int BLOCK_BASE_BUTTON = 9;
    public static final int BLOCK_BASE_PRESSURE_PLATE = 10;
    public static final int BLOCK_BASE_PILLAR = 11;
    public static final int BLOCK_BASE_STANDING_SIGN = 12;
    public static final int BLOCK_BASE_WALL_SIGN = 13;
    public static final int BLOCK_BASE_CEILING_HANGING_SIGN = 14;
    public static final int BLOCK_BASE_WALL_HANGING_SIGN = 15;
    public static final int BLOCK_BASE_SKULL = 16;
    public static final int BLOCK_BASE_WALL_SKULL = 17;
    public static final int BLOCK_BASE_FLOWER_POT = 18;
    public static final int BLOCK_BASE_FALLING = 19;
    public static final int BLOCK_BASE_CHEST = 20;
    public static final int BLOCK_BASE_SHULKER_BOX = 21;
    public static final int BLOCK_BASE_MAX = 21;
    /** {@code MBLB} {@code param} byte bit indicating an explicit {@code DyeColor} ID ({@code 0..15}) in bits {@code 0..3}. */
    public static final int BLOCK_BASE_SIGN_COLOR_SET = 0x80;
    /** {@code MBLB} {@code param} byte bit on {@link #BLOCK_BASE_FALLING} indicating an explicit 24-bit {@code 0x00RRGGBB} dust color at offset {@code +8}. */
    public static final int BLOCK_BASE_FALLING_DUST_COLOR_SET = 0x01;
    /** Maximum valid 24-bit RGB dust color for {@link #BLOCK_BASE_FALLING} ({@code 0x00FFFFFF}). */
    public static final int BLOCK_BASE_DUST_COLOR_MAX = 0x00FF_FFFF;
    /** {@code MBLB} {@code param} byte bit on {@link #BLOCK_BASE_CHEST} enabling same-block double-chest joining. */
    public static final int BLOCK_BASE_CHEST_DOUBLE = 0x01;

    /** {@code MCNT} header flag indicating an optional trailing {@code MBLX} block-extras table. */
    public static final int MCNT_FLAG_BLOCK_EXTRAS = 1 << 13;
    public static final int MBLX_MAGIC = 0x584C424D;
    public static final int MBLX_VERSION = 1;
    public static final int MBLX_VERSION_V2 = 2;
    public static final int MBLX_HEADER_BYTES = 16;
    public static final int STRIDE_BLOCK_EXTRAS = 48;
    public static final int STRIDE_BLOCK_EXTRAS_V2 = 56;
    /** Byte offset of the {@code MBLX} extension offset field inside {@code MCNT} ({@code TBL_DAMAGE_TYPE + 12}, {@code 0xBC}). */
    public static final int MCNT_MBLX_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + 7 * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;
    public static final int MBLX_RANDOM_TICKS = 1 << 0;
    public static final int MBLX_BONEMEALABLE = 1 << 1;
    public static final int MBLX_STEP_ON_EVENT = 1 << 2;
    public static final int MBLX_PLACE_CHECK = 1 << 3;
    public static final int MBLX_BOUNCE_SUPPRESS_FALL = 1 << 4;
    public static final int MBLX_CAMPFIRE_SIGNAL_SMOKE = 1 << 5;
    public static final int MBLX_DEFAULT_LIT = 1 << 6;
    public static final int MBLX_IGNITED_BY_LAVA = 1 << 7;
    public static final int MBLX_BLOCK_SET_IRON = 1 << 8;
    public static final int MBLX_NOT_PATHFINDABLE = 1 << 9;
    public static final int MBLX_PROPAGATES_SKYLIGHT = 1 << 10;
    public static final int MBLX_BURNING_PATH = 1 << 11;
    public static final int MBLX_ENTITY_INSIDE_EVENT = 1 << 12;
    public static final int MBLX_WATER_EXTINGUISHES = 1 << 13;
    public static final int MBLX_PROJECTILE_RELIGHT = 1 << 14;
    public static final int MBLX_PROJECTILE_HIT_EVENT = 1 << 15;
    public static final int MBLX_NEIGHBOR_EVENT = 1 << 16;
    public static final int MBLX_INSTRUMENT_BASS = 1 << 17;
    public static final int MBLX_FULL_SHADE_BRIGHTNESS = 1 << 18;
    public static final int MBLX_SKIP_SAME_NEIGHBOR = 1 << 19;
    public static final int MBLX_EMPTY_OCCLUSION = 1 << 20;
    public static final int MBLX_LIGHT_DAMPEN_WHEN_ACTIVE = 1 << 21;
    public static final int MBLX_FORCE_SOLID_ON = 1 << 22;
    public static final int MBLX_NO_LOOT_TABLE = 1 << 23;
    public static final int MBLX_LIGHT_FROM_PROP = 1 << 24;
    public static final int MBLX_SIGNAL_SOURCE_PROP = 1 << 25;
    public static final int MBLX_NO_MOB_SPAWN = 1 << 26;
    public static final int MBLX_FALL_ON_EVENT = 1 << 27;
    public static final int MBLX_NO_WATERLOG_FULL_CUBE = 1 << 28;
    public static final int MBLX_SUSTAIN_PLANT_WHEN_FULL = 1 << 29;
    public static final int MBLX_CLIMBABLE_PLAYER_DRY = 1 << 30;
    public static final int MBLX_DYNAMIC_SHAPE = 1 << 31;
    public static final int MBLX_FLAGS_MASK = 0xFFFF_FFFF;
    /** High {@code MBLX} flag ({@code flags_hi} bit 0): block can host a bound vanilla {@code Creaking} via {@code WorldWrite.entity_bind_home} and receives {@code BEV_CREAKING_HURT}. */
    public static final int MBLX_HI_CREAKING_HEART = 1 << 0;
    /** Bitmask of all defined high {@code MBLX} flags stored in {@code flags_hi} at record offset {@code +28}. */
    public static final int MBLX_HI_STICKY_SLIME = 1 << 1;
    /** {@code MBLX} {@code flags_hi} bit 2: allows {@code NetherFungusBlock} bonemeal and {@code HugeFungusFeature} placement on top. */
    public static final int MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL = 1 << 2;
    /** Bitmask of all defined high {@code MBLX} flags stored in {@code flags_hi} at record offset {@code +28}. */
    public static final int MBLX_FLAGS_HI_MASK = MBLX_HI_CREAKING_HEART | MBLX_HI_STICKY_SLIME | MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL;
    public static final int PUSH_DEFAULT = 0;
    public static final int PUSH_PULL = 1;
    public static final int PUSH_POPPED = 2;
    public static final int PUSH_IMMOVEABLE = 3;
    public static final int PUSH_IGNORE_ENTITY = 4;
    public static final int PUSH_ONLY = 5;
    public static final int OFFSET_NONE = 0;
    public static final int OFFSET_XZ = 1;
    public static final int OFFSET_XYZ = 2;
    public static final int SUPPORT_NONE = 0;
    public static final int SUPPORT_SOLID_BELOW = 1;
    public static final int SUPPORT_TAG_BELOW = 2;
    public static final int SUPPORT_BLOCK_ABOVE = 3;
    public static final int SUPPORT_TAG_ABOVE = 4;
    public static final int SUPPORT_STURDY_BELOW = 5;
    public static final int PARTNER_NONE = 0;
    public static final int PARTNER_CCW_HORIZONTAL = 1;
    public static final int PARTNER_CW_HORIZONTAL = 2;
    public static final int PARTNER_FORWARD_HORIZONTAL = 3;
    public static final int PARTNER_BACK_HORIZONTAL = 4;
    public static final int PARTNER_ABOVE = 5;
    public static final float MBLX_MAX_BOUNCE = 4.0f;

    /** Returns {@code true} when {@code MBLB} {@code kind} carries an {@code of} / {@code wood_type} identifier. */
    public static boolean blockBaseUsesOf(int kind) {
        return kind == BLOCK_BASE_STAIRS
            || kind == BLOCK_BASE_STANDING_SIGN
            || kind == BLOCK_BASE_WALL_SIGN
            || kind == BLOCK_BASE_CEILING_HANGING_SIGN
            || kind == BLOCK_BASE_WALL_HANGING_SIGN
            || kind == BLOCK_BASE_WALL_SKULL
            || kind == BLOCK_BASE_FLOWER_POT;
    }

    /** Returns {@code true} when {@code MBLB} {@code kind} references another block ID (registered in pass 2). */
    public static boolean blockBaseRefsBlock(int kind) {
        return kind == BLOCK_BASE_STAIRS
            || kind == BLOCK_BASE_WALL_SIGN
            || kind == BLOCK_BASE_WALL_HANGING_SIGN
            || kind == BLOCK_BASE_WALL_SKULL
            || kind == BLOCK_BASE_FLOWER_POT;
    }

    /** Returns {@code true} when {@code MBLB} {@code (param, rsvHi)} is valid for {@code kind}. */
    public static boolean blockBaseParamValid(int kind, int param, int rsvHi) {
        if (rsvHi != 0) return false;
        if (kind == BLOCK_BASE_STANDING_SIGN || kind == BLOCK_BASE_CEILING_HANGING_SIGN) {
            return param == 0 || (param >= BLOCK_BASE_SIGN_COLOR_SET && param <= (BLOCK_BASE_SIGN_COLOR_SET | 0x0F));
        }
        if (kind == BLOCK_BASE_FALLING) {
            return param == 0 || param == BLOCK_BASE_FALLING_DUST_COLOR_SET;
        }
        if (kind == BLOCK_BASE_CHEST) {
            return param == 0 || param == BLOCK_BASE_CHEST_DOUBLE;
        }
        return param == 0;
    }
    /** {@code MBLB} flag omitting a block from synthesized default {@code minecraft:*} tags. */
    public static final int BLOCK_BASE_FLAG_NO_DEFAULT_TAGS = 1 << 0;
    /** Bitmask of all defined {@code MBLB} flags. */
    public static final int BLOCK_BASE_FLAGS_MASK = BLOCK_BASE_FLAG_NO_DEFAULT_TAGS;

    /** Byte offset of the {@code BlockSound} preset ID inside a 48-byte {@code TBL_BLOCK} record. */
    public static final int BLOCK_SOUND_OFFSET = 27;
    /** Vanilla {@code BlockSoundSets} wire IDs matching {@code packages/game/content/block_sound.blood}. */
    public static final int BLOCK_SOUND_STONE = 0;
    public static final int BLOCK_SOUND_WOOD = 1;
    public static final int BLOCK_SOUND_GRAVEL = 2;
    public static final int BLOCK_SOUND_GRASS = 3;
    public static final int BLOCK_SOUND_LILY_PAD = 4;
    public static final int BLOCK_SOUND_METAL = 5;
    public static final int BLOCK_SOUND_GLASS = 6;
    public static final int BLOCK_SOUND_WOOL = 7;
    public static final int BLOCK_SOUND_FIRE = 8;
    public static final int BLOCK_SOUND_SAND = 9;
    public static final int BLOCK_SOUND_SNOW = 10;
    public static final int BLOCK_SOUND_POWDER_SNOW = 11;
    public static final int BLOCK_SOUND_LADDER = 12;
    public static final int BLOCK_SOUND_ANVIL = 13;
    public static final int BLOCK_SOUND_SLIME_BLOCK = 14;
    public static final int BLOCK_SOUND_HONEY_BLOCK = 15;
    public static final int BLOCK_SOUND_WET_GRASS = 16;
    public static final int BLOCK_SOUND_CORAL_BLOCK = 17;
    public static final int BLOCK_SOUND_BAMBOO = 18;
    public static final int BLOCK_SOUND_BAMBOO_SAPLING = 19;
    public static final int BLOCK_SOUND_SCAFFOLDING = 20;
    public static final int BLOCK_SOUND_SWEET_BERRY_BUSH = 21;
    public static final int BLOCK_SOUND_CROP = 22;
    public static final int BLOCK_SOUND_HARD_CROP = 23;
    public static final int BLOCK_SOUND_VINE = 24;
    public static final int BLOCK_SOUND_NETHER_WART = 25;
    public static final int BLOCK_SOUND_LANTERN = 26;
    public static final int BLOCK_SOUND_STEM = 27;
    public static final int BLOCK_SOUND_NYLIUM = 28;
    public static final int BLOCK_SOUND_FUNGUS = 29;
    public static final int BLOCK_SOUND_ROOTS = 30;
    public static final int BLOCK_SOUND_SHROOMLIGHT = 31;
    public static final int BLOCK_SOUND_WEEPING_VINES = 32;
    public static final int BLOCK_SOUND_SOUL_SAND = 33;
    public static final int BLOCK_SOUND_SOUL_SOIL = 34;
    public static final int BLOCK_SOUND_BASALT = 35;
    public static final int BLOCK_SOUND_WART_BLOCK = 36;
    public static final int BLOCK_SOUND_NETHERRACK = 37;
    public static final int BLOCK_SOUND_NETHER_BRICKS = 38;
    public static final int BLOCK_SOUND_NETHER_SPROUTS = 39;
    public static final int BLOCK_SOUND_NETHER_ORE = 40;
    public static final int BLOCK_SOUND_BONE_BLOCK = 41;
    public static final int BLOCK_SOUND_NETHERITE_BLOCK = 42;
    public static final int BLOCK_SOUND_ANCIENT_DEBRIS = 43;
    public static final int BLOCK_SOUND_LODESTONE = 44;
    public static final int BLOCK_SOUND_CHAIN = 45;
    public static final int BLOCK_SOUND_NETHER_GOLD_ORE = 46;
    public static final int BLOCK_SOUND_GILDED_BLACKSTONE = 47;
    public static final int BLOCK_SOUND_CANDLE = 48;
    public static final int BLOCK_SOUND_AMETHYST_BLOCK = 49;
    public static final int BLOCK_SOUND_AMETHYST_CLUSTER = 50;
    public static final int BLOCK_SOUND_SMALL_AMETHYST_BUD = 51;
    public static final int BLOCK_SOUND_MEDIUM_AMETHYST_BUD = 52;
    public static final int BLOCK_SOUND_LARGE_AMETHYST_BUD = 53;
    public static final int BLOCK_SOUND_TUFF = 54;
    public static final int BLOCK_SOUND_TUFF_BRICKS = 55;
    public static final int BLOCK_SOUND_POLISHED_TUFF = 56;
    public static final int BLOCK_SOUND_CALCITE = 57;
    public static final int BLOCK_SOUND_DRIPSTONE_BLOCK = 58;
    public static final int BLOCK_SOUND_POINTED_DRIPSTONE = 59;
    public static final int BLOCK_SOUND_COPPER = 60;
    public static final int BLOCK_SOUND_COPPER_BULB = 61;
    public static final int BLOCK_SOUND_COPPER_GRATE = 62;
    public static final int BLOCK_SOUND_COPPER_GOLEM_STATUE = 63;
    public static final int BLOCK_SOUND_CAVE_VINES = 64;
    public static final int BLOCK_SOUND_SPORE_BLOSSOM = 65;
    public static final int BLOCK_SOUND_CACTUS_FLOWER = 66;
    public static final int BLOCK_SOUND_AZALEA = 67;
    public static final int BLOCK_SOUND_FLOWERING_AZALEA = 68;
    public static final int BLOCK_SOUND_MOSS_CARPET = 69;
    public static final int BLOCK_SOUND_PINK_PETALS = 70;
    public static final int BLOCK_SOUND_LEAF_LITTER = 71;
    public static final int BLOCK_SOUND_MOSS = 72;
    public static final int BLOCK_SOUND_BIG_DRIPLEAF = 73;
    public static final int BLOCK_SOUND_SMALL_DRIPLEAF = 74;
    public static final int BLOCK_SOUND_ROOTED_DIRT = 75;
    public static final int BLOCK_SOUND_HANGING_ROOTS = 76;
    public static final int BLOCK_SOUND_AZALEA_LEAVES = 77;
    public static final int BLOCK_SOUND_SCULK_SENSOR = 78;
    public static final int BLOCK_SOUND_SCULK_CATALYST = 79;
    public static final int BLOCK_SOUND_SCULK = 80;
    public static final int BLOCK_SOUND_SCULK_VEIN = 81;
    public static final int BLOCK_SOUND_SCULK_SHRIEKER = 82;
    public static final int BLOCK_SOUND_GLOW_LICHEN = 83;
    public static final int BLOCK_SOUND_DEEPSLATE = 84;
    public static final int BLOCK_SOUND_DEEPSLATE_BRICKS = 85;
    public static final int BLOCK_SOUND_DEEPSLATE_TILES = 86;
    public static final int BLOCK_SOUND_POLISHED_DEEPSLATE = 87;
    public static final int BLOCK_SOUND_FROGLIGHT = 88;
    public static final int BLOCK_SOUND_FROGSPAWN = 89;
    public static final int BLOCK_SOUND_MANGROVE_ROOTS = 90;
    public static final int BLOCK_SOUND_MUDDY_MANGROVE_ROOTS = 91;
    public static final int BLOCK_SOUND_MUD = 92;
    public static final int BLOCK_SOUND_MUD_BRICKS = 93;
    public static final int BLOCK_SOUND_PACKED_MUD = 94;
    public static final int BLOCK_SOUND_HANGING_SIGN = 95;
    public static final int BLOCK_SOUND_NETHER_WOOD_HANGING_SIGN = 96;
    public static final int BLOCK_SOUND_BAMBOO_WOOD_HANGING_SIGN = 97;
    public static final int BLOCK_SOUND_BAMBOO_WOOD = 98;
    public static final int BLOCK_SOUND_NETHER_WOOD = 99;
    public static final int BLOCK_SOUND_CHERRY_WOOD = 100;
    public static final int BLOCK_SOUND_CHERRY_SAPLING = 101;
    public static final int BLOCK_SOUND_CHERRY_LEAVES = 102;
    public static final int BLOCK_SOUND_CHERRY_WOOD_HANGING_SIGN = 103;
    public static final int BLOCK_SOUND_CHISELED_BOOKSHELF = 104;
    public static final int BLOCK_SOUND_SHELF = 105;
    public static final int BLOCK_SOUND_SUSPICIOUS_SAND = 106;
    public static final int BLOCK_SOUND_SUSPICIOUS_GRAVEL = 107;
    public static final int BLOCK_SOUND_DECORATED_POT = 108;
    public static final int BLOCK_SOUND_DECORATED_POT_CRACKED = 109;
    public static final int BLOCK_SOUND_TRIAL_SPAWNER = 110;
    public static final int BLOCK_SOUND_SPONGE = 111;
    public static final int BLOCK_SOUND_WET_SPONGE = 112;
    public static final int BLOCK_SOUND_VAULT = 113;
    public static final int BLOCK_SOUND_CREAKING_HEART = 114;
    public static final int BLOCK_SOUND_HEAVY_CORE = 115;
    public static final int BLOCK_SOUND_COBWEB = 116;
    public static final int BLOCK_SOUND_SPAWNER = 117;
    public static final int BLOCK_SOUND_RESIN = 118;
    public static final int BLOCK_SOUND_RESIN_BRICKS = 119;
    public static final int BLOCK_SOUND_IRON = 120;
    public static final int BLOCK_SOUND_DRIED_GHAST = 121;
    public static final int BLOCK_SOUND_SULFUR = 122;
    public static final int BLOCK_SOUND_POTENT_SULFUR = 123;
    public static final int BLOCK_SOUND_SULFUR_SPIKE = 124;
    public static final int BLOCK_SOUND_CINNABAR = 125;
    public static final int BLOCK_SOUND_SHELF_MUSHROOM = 126;
    public static final int BLOCK_SOUND_POPLAR_LEAVES = 127;
    public static final int BLOCK_SOUND_STRAW_BED = 128;
    public static final int BLOCK_SOUND_RED_SHRUB = 129;
    public static final int BLOCK_SOUND_ICE = 130;
    public static final int BLOCK_SOUND_BLUE_ICE = 131;
    public static final int BLOCK_SOUND_BRITTLE_ICE = 132;
    public static final int BLOCK_SOUND_FROSTED_ICE = 133;
    public static final int BLOCK_SOUND_PACKED_ICE = 134;
    public static final int BLOCK_SOUND_ICE_CRYSTAL = 135;
    public static final int BLOCK_SOUND_ICICLE = 136;
    public static final int BLOCK_SOUND_CHISELED_SOULSHALE = 137;
    /** Highest valid {@code BlockSound} wire ID ({@code 137}). */
    public static final int BLOCK_SOUND_MAX = 137;

    /** Returns {@code true} when {@code soundId} is a valid {@code BlockSound} wire ID ({@code 0..=BLOCK_SOUND_MAX}). */
    public static boolean isValidBlockSound(int soundId) {
        return soundId >= BLOCK_SOUND_STONE && soundId <= BLOCK_SOUND_MAX;
    }

    private static final int MAX_BLOCKS = 1_000_000;

    /** Decoded optional {@code MBLX} v1/v2 sparse block-extras record. */
    public record BlockExtras(
        int flags,
        int pushReaction,
        int offsetType,
        int supportRule,
        int partnerRule,
        int fireIgnite,
        int fireBurn,
        float fallDamageMult,
        float bounceLiving,
        float bounceOther,
        long cloneItemHash,
        String supportTag,
        String descKey,
        int flagsHi
    ) {
        public static final BlockExtras NONE = new BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", 0);
        public BlockExtras(
            int flags,
            int pushReaction,
            int offsetType,
            int supportRule,
            int partnerRule,
            int fireIgnite,
            int fireBurn,
            float fallDamageMult,
            float bounceLiving,
            float bounceOther,
            long cloneItemHash,
            String supportTag,
            String descKey
        ) {
            this(flags, pushReaction, offsetType, supportRule, partnerRule, fireIgnite, fireBurn,
                fallDamageMult, bounceLiving, bounceOther, cloneItemHash, supportTag, descKey, 0);
        }
        public BlockExtras(
            int flags,
            int pushReaction,
            int offsetType,
            int supportRule,
            int partnerRule,
            int fireIgnite,
            int fireBurn,
            float fallDamageMult,
            float bounceLiving,
            float bounceOther,
            long cloneItemHash,
            String supportTag
        ) {
            this(flags, pushReaction, offsetType, supportRule, partnerRule, fireIgnite, fireBurn,
                fallDamageMult, bounceLiving, bounceOther, cloneItemHash, supportTag, "", 0);
        }
        public BlockExtras {
            supportTag = supportTag == null ? "" : supportTag;
            descKey = descKey == null ? "" : descKey;
        }
        public boolean isNone() { return this.equals(NONE); }
        public boolean hasFlag(int bit) { return (flags & bit) != 0; }
        public boolean hasFlagHi(int bit) { return (flagsHi & bit) != 0; }
    }

    /** Optional vanilla block behaviour attached to a {@link BlockDef} via trailing {@code MBLB}. */
    public record BlockBase(int kind, int flags, String of, int param, int data) {
        /** Default standalone {@code MarrowBlock} (no {@code MBLB} entry). */
        public static final BlockBase NONE = new BlockBase(BLOCK_BASE_NONE, 0, "", 0, 0);

        public BlockBase(int kind, int flags, String of) {
            this(kind, flags, of, 0, 0);
        }

        public BlockBase(int kind, int flags, String of, int param) {
            this(kind, flags, of, param, 0);
        }

        public BlockBase {
            of = of == null ? "" : of;
            param = param & 0xFF;
        }

        /** Returns the explicit default sign text {@code DyeColor} ID ({@code 0..15}), or {@code -1} for default black or non-sign kinds. */
        public int defaultTextColorId() {
            if (kind != BLOCK_BASE_STANDING_SIGN && kind != BLOCK_BASE_CEILING_HANGING_SIGN) {
                return -1;
            }
            return (param & BLOCK_BASE_SIGN_COLOR_SET) != 0 ? (param & 0x0F) : -1;
        }

        /** Returns the explicit 24-bit {@code 0x00RRGGBB} falling-dust color for {@link #BLOCK_BASE_FALLING}, or {@code -1} to use the block's map color. */
        public int dustColorRgb() {
            if (kind != BLOCK_BASE_FALLING || (param & BLOCK_BASE_FALLING_DUST_COLOR_SET) == 0) {
                return -1;
            }
            return data & BLOCK_BASE_DUST_COLOR_MAX;
        }

        /** Returns {@code true} when this is a {@link #BLOCK_BASE_CHEST} with {@link #BLOCK_BASE_CHEST_DOUBLE} enabled. */
        public boolean isDoubleChest() {
            return kind == BLOCK_BASE_CHEST && (param & BLOCK_BASE_CHEST_DOUBLE) != 0;
        }

        /** Returns {@code true} when this block uses the default standalone {@code MarrowBlock}. */
        public boolean isNone() {
            return kind == BLOCK_BASE_NONE;
        }

        /** Returns {@code true} when the mod opted out of default {@code minecraft:*} tags. */
        public boolean noDefaultTags() {
            return (flags & BLOCK_BASE_FLAG_NO_DEFAULT_TAGS) != 0;
        }
    }

    private static boolean isPropertyTokenChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }

    /** Returns {@code true} when {@code s} matches Minecraft's {@code [a-z0-9_]+} block-state property/value grammar. */
    public static boolean isValidPropertyToken(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!isPropertyTokenChar(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates a {@code TBL_STATE_PROP} identifier ({@code ns:name} or scoped
     * {@code ns:scope/name}, including nested scopes such as {@code ns:a/b/name}) and returns the
     * derived Minecraft block-state property name (the final {@code /}-separated path segment).
     *
     * <p>The namespace must be non-empty {@code [a-z0-9_.-]+}. Every {@code /}-separated path
     * segment must be non-empty {@code [a-z0-9_]+} (matching {@link #isValidPropertyToken}).
     *
     * @throws IllegalArgumentException if {@code id} is null, lacks a namespace or path, has an
     *     empty segment or trailing {@code /}, or contains invalid characters.
     */
    public static String parseStatePropName(String id) {
        if (id == null) {
            throw new IllegalArgumentException("invalid TBL_STATE_PROP id: null");
        }
        int len = id.length();
        int colon = id.indexOf(':');
        if (colon <= 0 || colon >= len - 1) {
            throw new IllegalArgumentException(
                "invalid TBL_STATE_PROP id (expected ns:name or ns:scope/name): '" + id + "'");
        }
        for (int i = 0; i < colon; i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                throw new IllegalArgumentException("invalid TBL_STATE_PROP namespace in id: '" + id + "'");
            }
        }
        int segStart = colon + 1;
        for (int i = segStart; i < len; i++) {
            char c = id.charAt(i);
            if (c == '/') {
                if (i == segStart) {
                    throw new IllegalArgumentException(
                        "invalid TBL_STATE_PROP id (empty path segment): '" + id + "'");
                }
                segStart = i + 1;
                continue;
            }
            if (!isPropertyTokenChar(c)) {
                throw new IllegalArgumentException("invalid TBL_STATE_PROP path in id: '" + id + "'");
            }
        }
        if (segStart >= len) {
            throw new IllegalArgumentException("invalid TBL_STATE_PROP id (trailing '/'): '" + id + "'");
        }
        return id.substring(segStart);
    }

    /**
     * Fails closed when {@code stateProps} contains two distinct {@link StatePropDef} entries that
     * resolve to the same Minecraft block-state {@link StatePropDef#propName()}.
     */
    public static void validateDistinctStatePropNames(String blockId, List<StatePropDef> stateProps) {
        if (stateProps == null || stateProps.size() < 2) {
            return;
        }
        LinkedHashMap<String, StatePropDef> seen = new LinkedHashMap<>(stateProps.size() * 2);
        for (StatePropDef sp : stateProps) {
            if (sp == null) {
                continue;
            }
            String name = sp.propName();
            StatePropDef prev = seen.putIfAbsent(name, sp);
            if (prev != null && !prev.equals(sp)) {
                String owner = (blockId == null || blockId.isEmpty()) ? "<unknown>" : blockId;
                throw new IllegalArgumentException(
                    "block '" + owner + "' links distinct TBL_STATE_PROP entries '"
                        + prev.id() + "' and '" + sp.id() + "' with duplicate property name '" + name + "'");
            }
        }
    }

    private static final Set<String> FACING_4_VALUES = Set.of("north", "south", "west", "east");
    private static final Set<String> FACING_6_VALUES = Set.of("down", "up", "north", "south", "west", "east");
    private static final Set<String> AXIS_VALUES = Set.of("x", "y", "z");

    /**
     * Returns the {@code BlockDef.stateBits} constant name (such as {@code "STATE_FACING"} or
     * {@code "STATE_ACTIVE"}) that already supplies the Minecraft block-state property
     * {@code propName} for {@code stateBits}, or {@code null} when {@code stateBits} does not
     * define {@code propName}. {@link #STATE_FACING_6} takes precedence over {@link #STATE_FACING}.
     */
    public static String stateBitNameForProperty(int stateBits, String propName) {
        if (stateBits == 0 || propName == null) {
            return null;
        }
        return switch (propName) {
            case "facing" -> {
                if ((stateBits & STATE_FACING_6) != 0) yield "STATE_FACING_6";
                if ((stateBits & STATE_FACING) != 0) yield "STATE_FACING";
                yield null;
            }
            case "lit" -> (stateBits & STATE_LIT) != 0 ? "STATE_LIT" : null;
            case "tier" -> (stateBits & STATE_TIER) != 0 ? "STATE_TIER" : null;
            case "axis" -> (stateBits & STATE_AXIS) != 0 ? "STATE_AXIS" : null;
            case "open" -> (stateBits & STATE_OPEN) != 0 ? "STATE_OPEN" : null;
            case "powered" -> (stateBits & STATE_POWERED) != 0 ? "STATE_POWERED" : null;
            case "waterlogged" -> (stateBits & STATE_WATERLOGGED) != 0 ? "STATE_WATERLOGGED" : null;
            case "active" -> (stateBits & STATE_ACTIVE) != 0 ? "STATE_ACTIVE" : null;
            case "half" -> (stateBits & STATE_DOUBLE_HALF) != 0 ? "STATE_DOUBLE_HALF" : null;
            default -> null;
        };
    }

    /**
     * Returns {@code true} when {@code sp} redundantly describes the same property already created
     * by {@code stateBits} (matching kind, value domain, and fixed default where encoded in
     * {@link StatePropDef}), so the host can skip it without emitting a duplicate warning.
     *
     * <p>Returns {@code false} when {@code stateBits} does not own {@code sp.propName()}, or when
     * {@code sp} conflicts with the built-in property (for example a {@link #PROP_ENUM}
     * {@code tier} against {@link #STATE_TIER}'s integer {@code 0..3}, a 6-way {@link #PROP_DIR}
     * against 4-way {@link #STATE_FACING}, a {@link #PROP_BOOL} with non-zero default against a
     * default-{@code false} flag, or {@code half=bottom|top} against {@link #STATE_DOUBLE_HALF}).
     */
    public static boolean matchesStateBitProperty(int stateBits, StatePropDef sp) {
        if (stateBits == 0 || sp == null) {
            return false;
        }
        return switch (sp.propName()) {
            case "facing" -> {
                if ((stateBits & STATE_FACING_6) != 0) {
                    yield (sp.kind() == PROP_DIR && sp.valueCount() == 6)
                        || (sp.kind() == PROP_ENUM && hasExactValues(sp.enumValues(), FACING_6_VALUES));
                }
                if ((stateBits & STATE_FACING) != 0) {
                    yield (sp.kind() == PROP_DIR && sp.valueCount() == 4)
                        || (sp.kind() == PROP_ENUM && hasExactValues(sp.enumValues(), FACING_4_VALUES));
                }
                yield false;
            }
            case "lit" -> (stateBits & STATE_LIT) != 0 && sp.kind() == PROP_BOOL && sp.defaultVal() == 0;
            case "open" -> (stateBits & STATE_OPEN) != 0 && sp.kind() == PROP_BOOL && sp.defaultVal() == 0;
            case "powered" -> (stateBits & STATE_POWERED) != 0 && sp.kind() == PROP_BOOL && sp.defaultVal() == 0;
            case "waterlogged" -> (stateBits & STATE_WATERLOGGED) != 0 && sp.kind() == PROP_BOOL && sp.defaultVal() == 0;
            case "active" -> (stateBits & STATE_ACTIVE) != 0 && sp.kind() == PROP_BOOL && sp.defaultVal() == 0;
            case "tier" -> (stateBits & STATE_TIER) != 0
                && sp.kind() == PROP_INT && sp.minVal() == 0 && sp.valueCount() == 4 && sp.defaultVal() == 0;
            case "axis" -> (stateBits & STATE_AXIS) != 0
                && ((sp.kind() == PROP_AXIS && sp.valueCount() == 3)
                    || (sp.kind() == PROP_ENUM && hasExactValues(sp.enumValues(), AXIS_VALUES)));
            case "half" -> {
                if ((stateBits & STATE_DOUBLE_HALF) == 0 || !sp.isDoubleBlockHalf()) {
                    yield false;
                }
                boolean lowerFirst = "lower".equals(sp.enumValues().getFirst());
                yield lowerFirst ? sp.defaultVal() == 0 : sp.defaultVal() != 0;
            }
            default -> false;
        };
    }

    private static boolean hasExactValues(List<String> actual, Set<String> expected) {
        return actual.size() == expected.size() && actual.containsAll(expected);
    }

    /**
     * Extracts 24-bit {@code 0xRRGGBB} from a {@code BlockDef.mapColor} word, accepting canonical
     * {@code 0xAARRGGBB} (and {@code 0x00RRGGBB}) as well as opaque {@code 0xRRGGBBFF}. Returns
     * {@code -1} when {@code raw == 0} (unspecified, leave default {@code MapColor.NONE}).
     */
    public static int extractMapColorRgb(int raw) {
        if (raw == 0) {
            return -1;
        }
        int hi = raw >>> 24;
        int lo = raw & 0xFF;
        if (hi != 0 && hi != 0xFF && lo == 0xFF) {
            return (raw >>> 8) & 0x00FF_FFFF;
        }
        return raw & 0x00FF_FFFF;
    }

    /**
     * Decoded 32-byte {@code MCNT} {@code TBL_STATE_PROP} (table 15) specification.
     *
     * <p>{@code id} is {@code ns:name} or scoped {@code ns:scope/name} (including nested scopes);
     * {@code propName} is the final {@code /}-separated path segment derived by
     * {@link #parseStatePropName(String)}.
     */
    public record StatePropDef(
        int propIdx,
        String id,
        String propName,
        long idHash,
        int kind,
        int bitWidth,
        int valueCount,
        int minVal,
        int defaultVal,
        List<String> enumValues
    ) {
        public StatePropDef {
            id = id == null ? "" : id;
            propName = propName == null ? "" : propName;
            enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        }

        /** Returns {@code true} when this property represents vanilla {@code half=lower|upper}. */
        public boolean isDoubleBlockHalf() {
            return kind == PROP_ENUM
                && "half".equals(propName)
                && enumValues.size() == 2
                && enumValues.contains("lower")
                && enumValues.contains("upper");
        }

        /** Returns the set of legal serialized blockstate value strings for {@code VirtualPackV2}. */
        public Set<String> allowedValueStrings() {
            return switch (kind) {
                case PROP_BOOL -> Set.of("false", "true");
                case PROP_INT -> {
                    if (valueCount <= 0 || valueCount > 256 || minVal < 0) {
                        yield Set.of();
                    }
                    LinkedHashSet<String> s = new LinkedHashSet<>(valueCount * 2);
                    for (int i = 0; i < valueCount; i++) {
                        s.add(Integer.toString(minVal + i));
                    }
                    yield Collections.unmodifiableSet(s);
                }
                case PROP_ENUM -> {
                    if (enumValues.isEmpty()) {
                        yield Set.of();
                    }
                    LinkedHashSet<String> s = new LinkedHashSet<>(enumValues);
                    yield Collections.unmodifiableSet(s);
                }
                case PROP_DIR -> Set.of("down", "up", "north", "south", "west", "east");
                case PROP_AXIS -> Set.of("x", "y", "z");
                default -> Set.of();
            };
        }
    }

    /** Optional {@code MITM} v1 metadata attached to an {@link ItemDef88} (repairable + equippable). */
    public record ItemMeta(String repairIngredient, String equipAsset, String equipSound) {
        /** Empty metadata sentinel. */
        public static final ItemMeta NONE = new ItemMeta("", "", "");

        public ItemMeta {
            repairIngredient = repairIngredient == null ? "" : repairIngredient;
            equipAsset = equipAsset == null ? "" : equipAsset;
            equipSound = equipSound == null ? "" : equipSound;
        }

        /** Returns {@code true} when no field is set. */
        public boolean isEmpty() {
            return repairIngredient.isEmpty() && equipAsset.isEmpty() && equipSound.isEmpty();
        }
    }

    /** One static translatable tooltip line from the optional trailing {@code MTTP} v1 table. */
    public record ItemTooltipLine(String key, int colorRgb, int flags) {
        public ItemTooltipLine {
            if (key == null || key.isEmpty()) {
                throw new IllegalArgumentException("MTTP tooltip key must be non-empty");
            }
            if (HudBridgeCodec.hasIsoControl(key)) {
                throw new IllegalArgumentException("MTTP tooltip key contains ISO control character");
            }
            int utf8Len = key.getBytes(StandardCharsets.UTF_8).length;
            if (utf8Len > MAX_ITEM_TOOLTIP_KEY_BYTES) {
                throw new IllegalArgumentException("MTTP tooltip key exceeds " + MAX_ITEM_TOOLTIP_KEY_BYTES + " bytes: " + utf8Len);
            }
            if ((colorRgb & ~ITEM_TOOLTIP_COLOR_MAX) != 0) {
                throw new IllegalArgumentException("MTTP tooltip color_rgb out of 24-bit range: 0x" + Integer.toHexString(colorRgb));
            }
            if ((flags & ~ITEM_TOOLTIP_FLAG_MASK) != 0) {
                throw new IllegalArgumentException("MTTP tooltip flags contain unknown bits: 0x" + Integer.toHexString(flags));
            }
        }
    }

    /** Decoded 32-byte {@code MCNT} {@code TBL_KEYBIND} (table 13) record. */
    public record KeybindDef(
        int defId,
        String id,
        long idHash,
        String category,
        int defaultKey,
        int modMask,
        int context,
        int keyType
    ) {
        public KeybindDef(
            int defId,
            String id,
            long idHash,
            String category,
            int defaultKey,
            int modMask,
            int context
        ) {
            this(defId, id, idHash, category, defaultKey, modMask, context, KEYTYPE_KEYBOARD);
        }

        public KeybindDef {
            id = id == null ? "" : id;
            category = category == null ? "" : category;
            validateKeybindType(keyType, defaultKey);
        }
    }

    private static void validateKeybindType(int keyType, int defaultKey) {
        if (keyType == KEYTYPE_KEYBOARD) {
            return;
        }
        if (keyType == KEYTYPE_MOUSE) {
            if (defaultKey < 1 || defaultKey > KEYBIND_MAX_MOUSE_BUTTON) {
                throw new IllegalArgumentException(
                    "TBL_KEYBIND KEYTYPE_MOUSE default_key out of 1.." + KEYBIND_MAX_MOUSE_BUTTON + ": " + defaultKey);
            }
            return;
        }
        throw new IllegalArgumentException("TBL_KEYBIND unknown key_type: " + keyType);
    }

    /** Decoded 48-byte {@code MCNT} {@code TBL_BLOCK} record plus optional {@code MBLB} and {@code MBSP}. */
    public record BlockDef(
        int defId,
        String id,
        long idHash,
        float hardness,
        float blastRes,
        int lightLevel,
        int minToolTier,
        int renderLayer,
        int toolKindMask,
        int stateBits,
        int flags,
        int modelId,
        int lootTableId,
        int mapColor,
        BlockBase base,
        List<StatePropDef> stateProps,
        int sound,
        BlockExtras extras
    ) {
        public BlockDef {
            base = base == null ? BlockBase.NONE : base;
            stateProps = stateProps == null ? List.of() : List.copyOf(stateProps);
            extras = extras == null ? BlockExtras.NONE : extras;
            if (!isValidBlockSound(sound)) {
                throw new IllegalArgumentException("unknown TBL_BLOCK sound ID " + sound + " for block '" + id + "'");
            }
            validateDistinctStatePropNames(id, stateProps);
        }

        public BlockDef(
            int defId, String id, long idHash, float hardness, float blastRes, int lightLevel,
            int minToolTier, int renderLayer, int toolKindMask, int stateBits, int flags,
            int modelId, int lootTableId, int mapColor, BlockBase base, List<StatePropDef> stateProps, int sound
        ) {
            this(defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                base, stateProps, sound, BlockExtras.NONE);
        }

        public BlockDef(
            int defId,
            String id,
            long idHash,
            float hardness,
            float blastRes,
            int lightLevel,
            int minToolTier,
            int renderLayer,
            int toolKindMask,
            int stateBits,
            int flags,
            int modelId,
            int lootTableId,
            int mapColor
        ) {
            this(defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                BlockBase.NONE, List.of(), BLOCK_SOUND_STONE);
        }

        public BlockDef(
            int defId,
            String id,
            long idHash,
            float hardness,
            float blastRes,
            int lightLevel,
            int minToolTier,
            int renderLayer,
            int toolKindMask,
            int stateBits,
            int flags,
            int modelId,
            int lootTableId,
            int mapColor,
            BlockBase base
        ) {
            this(defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                base, List.of(), BLOCK_SOUND_STONE);
        }

        public BlockDef(
            int defId,
            String id,
            long idHash,
            float hardness,
            float blastRes,
            int lightLevel,
            int minToolTier,
            int renderLayer,
            int toolKindMask,
            int stateBits,
            int flags,
            int modelId,
            int lootTableId,
            int mapColor,
            BlockBase base,
            List<StatePropDef> stateProps
        ) {
            this(defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                base, stateProps, BLOCK_SOUND_STONE);
        }

        /** Returns {@code true} when the block is axe-effective and not pickaxe-effective (wood-like). */
        public boolean isWoodLike() {
            return (toolKindMask & TOOL_AXE) != 0 && (toolKindMask & TOOL_PICKAXE) == 0;
        }

        BlockDef withBase(BlockBase newBase) {
            return new BlockDef(
                defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                newBase, stateProps, sound, extras
            );
        }

        BlockDef withStateProps(List<StatePropDef> newProps) {
            return new BlockDef(
                defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                base, newProps, sound, extras
            );
        }

        BlockDef withExtras(BlockExtras newExtras) {
            return new BlockDef(
                defId, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                base, stateProps, sound, newExtras
            );
        }
    }

    /**
     * Decodes {@code TBL_BLOCK} records and any optional trailing {@code MBLB} block-base table
     * from a raw {@code MCNT} v1 section, assigning {@code defId = baseDefIndex + i}. Rejects
     * malformed headers, strides, bounds, unknown sound IDs, unknown base kinds/flags, invalid/missing/self
     * {@code Stairs} targets, and non-zero {@code stateBits} on vanilla-base blocks.
     */
    public static BlockDef[] decodeBlocksFromMcnt(byte[] mcnt, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("baseDefIndex must be non-negative: " + baseDefIndex);
        }
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT too short for header and directory");
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        int hdrFlags = Xxh64.le32(mcnt, 8);
        long total = Xxh64.le64(mcnt, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcnt.length) {
            throw new IllegalArgumentException("bad MCNT total length: " + total);
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, 28));
        boolean poolValid = poolLen == 0L
            ? (poolOff == 0L || (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total))
            : (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total && poolLen <= total - poolOff);
        if (!poolValid) {
            throw new IllegalArgumentException("MCNT string pool out of bounds");
        }
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        long blkOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, dirBase));
        long blkCnt = Integer.toUnsignedLong(Xxh64.le32(mcnt, dirBase + 4));
        int stride = Xxh64.le32(mcnt, dirBase + 8);
        java.nio.charset.CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        if (blkCnt == 0L) {
            if (stride != 0 && stride != STRIDE_BLOCK) {
                throw new IllegalArgumentException("bad TBL_BLOCK stride: " + stride);
            }
            BlockDef[] empty = new BlockDef[0];
            if ((hdrFlags & MCNT_FLAG_BLOCK_BASES) != 0) {
                applyBlockBases(mcnt, total, poolOff, poolLen, empty, decoder);
            }
            if ((hdrFlags & MCNT_FLAG_BLOCK_EXTRAS) != 0) {
                applyBlockExtras(mcnt, total, poolOff, poolLen, empty, decoder);
            }
            return empty;
        }
        if (stride != STRIDE_BLOCK || blkCnt > MAX_BLOCKS || blkCnt > Integer.MAX_VALUE - baseDefIndex) {
            throw new IllegalArgumentException("bad TBL_BLOCK stride/count: " + stride + "/" + blkCnt);
        }
        long byteLen = blkCnt * STRIDE_BLOCK;
        if (blkOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || blkOff > total || byteLen > total - blkOff) {
            throw new IllegalArgumentException("TBL_BLOCK out of bounds");
        }
        int count = (int) blkCnt;
        int base = (int) blkOff;
        int po = (int) poolOff;
        BlockDef[] out = new BlockDef[count];
        for (int i = 0; i < count; i++) {
            int at = base + i * STRIDE_BLOCK;
            long idHash = Xxh64.le64(mcnt, at);
            long nameOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 8));
            long nameLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, at + 12));
            String id = "";
            if (nameLen > 0L && nameOff <= poolLen && nameLen <= poolLen - nameOff) {
                try {
                    id = decoder.reset().decode(java.nio.ByteBuffer.wrap(mcnt, po + (int) nameOff, (int) nameLen)).toString();
                } catch (java.nio.charset.CharacterCodingException ignored) {
                    id = "";
                }
            }
            float hardness = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 16));
            float blastRes = Float.intBitsToFloat(Xxh64.le32(mcnt, at + 20));
            int lightLevel = mcnt[at + 24] & 0xFF;
            int minToolTier = mcnt[at + 25] & 0xFF;
            int renderLayer = mcnt[at + 26] & 0xFF;
            int sound = mcnt[at + BLOCK_SOUND_OFFSET] & 0xFF;
            if (!isValidBlockSound(sound)) {
                throw new IllegalArgumentException("unknown TBL_BLOCK sound ID " + sound + " for block '" + id + "'");
            }
            int toolKindMask = (mcnt[at + 28] & 0xFF) | ((mcnt[at + 29] & 0xFF) << 8);
            int stateBits = (mcnt[at + 30] & 0xFF) | ((mcnt[at + 31] & 0xFF) << 8);
            int flags = Xxh64.le32(mcnt, at + 32);
            int modelId = Xxh64.le32(mcnt, at + 36);
            int lootTableId = Xxh64.le32(mcnt, at + 40);
            int mapColor = Xxh64.le32(mcnt, at + 44);
            out[i] = new BlockDef(
                baseDefIndex + i, id, idHash, hardness, blastRes, lightLevel, minToolTier,
                renderLayer, toolKindMask, stateBits, flags, modelId, lootTableId, mapColor,
                BlockBase.NONE, List.of(), sound
            );
        }
        if ((hdrFlags & MCNT_FLAG_BLOCK_STATE_PROPS) != 0) {
            applyBlockStateProps(mcnt, total, poolOff, poolLen, out);
        }
        if ((hdrFlags & MCNT_FLAG_BLOCK_BASES) != 0) {
            applyBlockBases(mcnt, total, poolOff, poolLen, out, decoder);
        }
        if ((hdrFlags & MCNT_FLAG_BLOCK_EXTRAS) != 0) {
            applyBlockExtras(mcnt, total, poolOff, poolLen, out, decoder);
        }
        return out;
    }

    private static long computeMcntTablesEnd(byte[] mcnt, long total, long poolOff, long poolLen) {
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
        return maxEnd;
    }

    /** Parses {@code TBL_STATE_PROP} (table 15, stride 32) from an {@code MCNT} v1 image. */
    public static StatePropDef[] parseStateProps(byte[] mcntRaw) {
        TableSlice slice = resolveTable(mcntRaw, TBL_STATE_PROP, STRIDE_STATE_PROP, "TBL_STATE_PROP", 0);
        StatePropDef[] out = new StatePropDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_STATE_PROP;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                le32(mcntRaw, at + 8), le32(mcntRaw, at + 12));
            String propName = parseStatePropName(id);
            int valLen = le32(mcntRaw, at + 20);
            String valuesRaw = valLen == 0 ? "" : readUtf8Checked(
                mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 16), valLen);
            int kind = mcntRaw[at + 24] & 0xFF;
            int bitWidth = mcntRaw[at + 25] & 0xFF;
            int valueCount = le16u(mcntRaw, at + 26);
            int minVal = (short) le16u(mcntRaw, at + 28);
            int defaultVal = le16u(mcntRaw, at + 30);
            List<String> enumValues = List.of();
            if (kind == PROP_ENUM && !valuesRaw.isEmpty()) {
                String[] parts = valuesRaw.split(",", -1);
                ArrayList<String> vals = new ArrayList<>(parts.length);
                for (String p : parts) {
                    String trimmed = p.trim();
                    if (!trimmed.isEmpty() && !vals.contains(trimmed)) {
                        vals.add(trimmed);
                    }
                }
                enumValues = List.copyOf(vals);
            }
            out[i] = new StatePropDef(
                i, id, propName, le64(mcntRaw, at), kind, bitWidth, valueCount, minVal, defaultVal, enumValues);
        }
        return out;
    }

    private static void applyBlockStateProps(
        byte[] mcnt,
        long total,
        long poolOff,
        long poolLen,
        BlockDef[] blocks
    ) {
        long maxEnd = computeMcntTablesEnd(mcnt, total, poolOff, poolLen);
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MBSP_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MBSP_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MBSP table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MBSP_MAGIC) {
            throw new IllegalArgumentException("bad MBSP magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        long indexCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 12));
        if (stride != STRIDE_MBSP_ENTRY) {
            throw new IllegalArgumentException("bad MBSP stride: " + stride);
        }
        long rem = total - extOff - MBSP_HEADER_BYTES;
        if (entryCount > blocks.length || entryCount > rem / STRIDE_MBSP_ENTRY) {
            throw new IllegalArgumentException("MBSP entry count out of bounds: " + entryCount);
        }
        long afterEntries = rem - entryCount * STRIDE_MBSP_ENTRY;
        if (indexCount > afterEntries / 4L) {
            throw new IllegalArgumentException("MBSP index pool out of bounds: " + indexCount);
        }
        if (entryCount == 0L) {
            return;
        }
        StatePropDef[] props = parseStateProps(mcnt);
        int entriesOff = eo + MBSP_HEADER_BYTES;
        int idxPoolOff = entriesOff + (int) entryCount * STRIDE_MBSP_ENTRY;
        int prevBlk = -1;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * STRIDE_MBSP_ENTRY;
            long blkIdxL = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec));
            if (blkIdxL >= blocks.length || (int) blkIdxL <= prevBlk) {
                throw new IllegalArgumentException("MBSP block_idx out of bounds or unsorted: " + blkIdxL);
            }
            int blkIdx = (int) blkIdxL;
            int propStart = le16u(mcnt, rec + 4);
            int propCount = mcnt[rec + 6] & 0xFF;
            int reserved = mcnt[rec + 7] & 0xFF;
            if (reserved != 0 || (long) propStart + propCount > indexCount) {
                throw new IllegalArgumentException("MBSP entry span out of bounds or reserved != 0");
            }
            if (propCount > 0) {
                ArrayList<StatePropDef> linked = new ArrayList<>(propCount);
                for (int k = 0; k < propCount; k++) {
                    long pidx = Integer.toUnsignedLong(Xxh64.le32(mcnt, idxPoolOff + (propStart + k) * 4));
                    if (pidx >= props.length) {
                        throw new IllegalArgumentException("MBSP prop_idx out of bounds: " + pidx);
                    }
                    linked.add(props[(int) pidx]);
                }
                blocks[blkIdx] = blocks[blkIdx].withStateProps(linked);
            }
            prevBlk = blkIdx;
        }
    }

    /**
     * Parses the optional trailing {@code MITM} v1 item metadata table from an {@code MCNT} v1
     * image, keyed by rebased item {@code defId = baseDefIndex + item_idx}.
     */
    public static Map<Integer, ItemMeta> parseItemMeta(byte[] mcnt, int itemCount, int baseDefIndex) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || itemCount <= 0) {
            return Map.of();
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        int hdrFlags = Xxh64.le32(mcnt, 8);
        if ((hdrFlags & MCNT_FLAG_ITEM_META) == 0) {
            return Map.of();
        }
        long total = Xxh64.le64(mcnt, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcnt.length) {
            throw new IllegalArgumentException("bad MCNT total length: " + total);
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, 28));
        if (poolLen > 0L && (poolOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || poolOff > total || poolLen > total - poolOff)) {
            throw new IllegalArgumentException("MCNT string pool out of bounds");
        }
        long maxEnd = computeMcntTablesEnd(mcnt, total, poolOff, poolLen);
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MITM_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MITM_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MITM table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MITM_MAGIC) {
            throw new IllegalArgumentException("bad MITM magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        if (stride != STRIDE_ITEM_META || version != MITM_VERSION) {
            throw new IllegalArgumentException("bad MITM stride/version: " + stride + "/" + version);
        }
        long rem = total - extOff - MITM_HEADER_BYTES;
        if (entryCount > itemCount || entryCount > rem / STRIDE_ITEM_META) {
            throw new IllegalArgumentException("MITM entry count out of bounds: " + entryCount);
        }
        LinkedHashMap<Integer, ItemMeta> out = new LinkedHashMap<>((int) entryCount * 2 + 1);
        int entriesOff = eo + MITM_HEADER_BYTES;
        int po = (int) poolOff;
        int pl = (int) poolLen;
        int prev = -1;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * STRIDE_ITEM_META;
            long idxL = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec));
            if (idxL >= itemCount || (int) idxL <= prev) {
                throw new IllegalArgumentException("MITM item_idx out of bounds or unsorted: " + idxL);
            }
            if (Xxh64.le32(mcnt, rec + 4) != 0) {
                throw new IllegalArgumentException("MITM reserved flags non-zero");
            }
            String rep = readOptUtf8(mcnt, po, pl, le32(mcnt, rec + 8), le32(mcnt, rec + 12));
            String ast = readOptUtf8(mcnt, po, pl, le32(mcnt, rec + 16), le32(mcnt, rec + 20));
            String snd = readOptUtf8(mcnt, po, pl, le32(mcnt, rec + 24), le32(mcnt, rec + 28));
            out.put(Integer.valueOf(baseDefIndex + (int) idxL), new ItemMeta(rep, ast, snd));
            prev = (int) idxL;
        }
        return out;
    }

    private static String readOptUtf8(byte[] raw, int poolOff, int poolLen, int off, int len) {
        if (len == 0) {
            if (off != 0) {
                throw new IllegalArgumentException("MITM empty string span has non-zero offset: " + off);
            }
            return "";
        }
        return readUtf8Checked(raw, poolOff, poolLen, off, len);
    }

    /**
     * Parses the optional trailing {@code MTTP} v1 static item tooltip CSR table from an
     * {@code MCNT} v1 image, keyed by rebased item {@code defId = baseDefIndex + item_idx}.
     *
     * <p>Returns an empty map when {@link #MCNT_FLAG_ITEM_TOOLTIPS} is clear or when the table
     * has zero entries. Throws {@link IllegalArgumentException} on any malformed, unaligned,
     * unsorted, out-of-bounds, or invalid-UTF-8 record.
     */
    public static Map<Integer, List<ItemTooltipLine>> parseItemTooltips(byte[] mcnt, int itemCount, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("MTTP negative baseDefIndex: " + baseDefIndex);
        }
        if (itemCount < 0) {
            throw new IllegalArgumentException("MTTP negative itemCount: " + itemCount);
        }
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            return Map.of();
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        int hdrFlags = Xxh64.le32(mcnt, 8);
        if ((hdrFlags & MCNT_FLAG_ITEM_TOOLTIPS) == 0) {
            return Map.of();
        }
        long total = Xxh64.le64(mcnt, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcnt.length) {
            throw new IllegalArgumentException("bad MCNT total length: " + total);
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, 28));
        boolean poolOk = poolLen == 0L
            ? (poolOff == 0L || (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total))
            : (poolOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && poolOff <= total && poolLen <= total - poolOff);
        if (!poolOk) {
            throw new IllegalArgumentException("MCNT string pool out of bounds");
        }
        long maxEnd = computeMcntTablesEnd(mcnt, total, poolOff, poolLen);
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MTTP_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MTTP_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MTTP table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MTTP_MAGIC) {
            throw new IllegalArgumentException("bad MTTP magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int entryStride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        long lineCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 16));
        int lineStride = Xxh64.le32(mcnt, eo + 20);
        if (entryStride != STRIDE_ITEM_TOOLTIP_ENTRY || lineStride != STRIDE_ITEM_TOOLTIP_LINE || version != MTTP_VERSION) {
            throw new IllegalArgumentException("bad MTTP stride/version: " + entryStride + "/" + lineStride + "/v" + version);
        }
        long rem = total - extOff - MTTP_HEADER_BYTES;
        if (entryCount > itemCount || lineCount > ITEM_TOOLTIP_MAX_TOTAL || entryCount > rem / STRIDE_ITEM_TOOLTIP_ENTRY) {
            throw new IllegalArgumentException("MTTP entry/line count out of bounds: " + entryCount + "/" + lineCount);
        }
        long entriesBytes = entryCount * STRIDE_ITEM_TOOLTIP_ENTRY;
        if (lineCount > (rem - entriesBytes) / STRIDE_ITEM_TOOLTIP_LINE) {
            throw new IllegalArgumentException("MTTP line pool out of bounds: " + lineCount);
        }
        if (entryCount == 0L) {
            if (lineCount != 0L) {
                throw new IllegalArgumentException("MTTP trailing unused lines: " + lineCount);
            }
            return Map.of();
        }
        int entriesOff = eo + MTTP_HEADER_BYTES;
        int linesOff = entriesOff + (int) entriesBytes;
        int po = (int) poolOff;
        int pl = (int) poolLen;
        LinkedHashMap<Integer, List<ItemTooltipLine>> out = new LinkedHashMap<>((int) entryCount * 2 + 1);
        int prev = -1;
        long nextLine = 0L;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * STRIDE_ITEM_TOOLTIP_ENTRY;
            long idxL = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec));
            if (idxL >= itemCount || (int) idxL <= prev || idxL > (long) Integer.MAX_VALUE - baseDefIndex) {
                throw new IllegalArgumentException("MTTP item_idx out of bounds or unsorted: " + idxL);
            }
            int lStart = (mcnt[rec + 4] & 0xFF) | ((mcnt[rec + 5] & 0xFF) << 8);
            int lCnt = mcnt[rec + 6] & 0xFF;
            int rsvd = mcnt[rec + 7] & 0xFF;
            if (rsvd != 0) {
                throw new IllegalArgumentException("MTTP entry reserved byte non-zero: " + rsvd);
            }
            if (lCnt == 0 || lCnt > MAX_ITEM_TOOLTIP_LINES) {
                throw new IllegalArgumentException("MTTP line_count out of range: " + lCnt);
            }
            if (lStart != nextLine || lCnt > lineCount - nextLine) {
                throw new IllegalArgumentException("MTTP line span not contiguous at entry " + i);
            }
            ItemTooltipLine[] arr = new ItemTooltipLine[lCnt];
            for (int k = 0; k < lCnt; k++) {
                int at = linesOff + (lStart + k) * STRIDE_ITEM_TOOLTIP_LINE;
                int kOff = le32(mcnt, at);
                int kLen = le32(mcnt, at + 4);
                long kLenU = Integer.toUnsignedLong(kLen);
                if (kLenU == 0L || kLenU > MAX_ITEM_TOOLTIP_KEY_BYTES) {
                    throw new IllegalArgumentException("MTTP key_len out of range: " + kLenU);
                }
                String key = readUtf8Checked(mcnt, po, pl, kOff, kLen);
                int colorRgb = Xxh64.le32(mcnt, at + 8);
                int flags = mcnt[at + 12] & 0xFF;
                if (mcnt[at + 13] != 0 || mcnt[at + 14] != 0 || mcnt[at + 15] != 0) {
                    throw new IllegalArgumentException("MTTP line reserved padding non-zero");
                }
                arr[k] = new ItemTooltipLine(key, colorRgb, flags);
            }
            out.put(Integer.valueOf(baseDefIndex + (int) idxL), List.of(arr));
            nextLine += lCnt;
            prev = (int) idxL;
        }
        if (nextLine != lineCount) {
            throw new IllegalArgumentException("MTTP trailing unused lines: expected " + nextLine + " got " + lineCount);
        }
        return Collections.unmodifiableMap(out);
    }

    /** Parses {@code TBL_KEYBIND} (table 13, stride 32) from an {@code MCNT} v1 image. */
    public static KeybindDef[] parseKeybinds(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_KEYBIND, STRIDE_KEYBIND, "TBL_KEYBIND", baseDefIndex);
        KeybindDef[] out = new KeybindDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_KEYBIND;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                le32(mcntRaw, at + 8), le32(mcntRaw, at + 12));
            int catLen = le32(mcntRaw, at + 20);
            String cat = catLen == 0 ? "" : readUtf8Checked(
                mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 16), catLen);
            int defaultKey = le16u(mcntRaw, at + 24);
            int keyType = mcntRaw[at + 29] & 0xFF;
            validateKeybindType(keyType, defaultKey);
            out[i] = new KeybindDef(
                baseDefIndex + i,
                id,
                le64(mcntRaw, at),
                cat,
                defaultKey,
                le16u(mcntRaw, at + 26),
                mcntRaw[at + 28] & 0xFF,
                keyType);
        }
        return out;
    }

    private static void applyBlockBases(
        byte[] mcnt,
        long total,
        long poolOff,
        long poolLen,
        BlockDef[] blocks,
        java.nio.charset.CharsetDecoder decoder
    ) {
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
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MBLB_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MBLB_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MBLB table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MBLB_MAGIC) {
            throw new IllegalArgumentException("bad MBLB magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        if (stride != STRIDE_BLOCK_BASE) {
            throw new IllegalArgumentException("bad MBLB stride: " + stride);
        }
        if (version != MBLB_VERSION) {
            throw new IllegalArgumentException("unsupported MBLB version: " + version);
        }
        long rem = total - extOff - MBLB_HEADER_BYTES;
        if (entryCount > blocks.length || entryCount > rem / STRIDE_BLOCK_BASE) {
            throw new IllegalArgumentException("MBLB entry count out of bounds: " + entryCount);
        }
        int entriesOff = eo + MBLB_HEADER_BYTES;
        int po = (int) poolOff;
        int prevIdx = -1;
        boolean hasStairs = false;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * STRIDE_BLOCK_BASE;
            long blkIdxL = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec));
            if (blkIdxL >= blocks.length || (int) blkIdxL <= prevIdx) {
                throw new IllegalArgumentException("MBLB block_idx out of bounds or unsorted: " + blkIdxL);
            }
            int blkIdx = (int) blkIdxL;
            int kind = mcnt[rec + 4] & 0xFF;
            int flags = mcnt[rec + 5] & 0xFF;
            int param = mcnt[rec + 6] & 0xFF;
            int rsvHi = mcnt[rec + 7] & 0xFF;
            long ofOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec + 8));
            long ofLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec + 12));
            if (kind < BLOCK_BASE_STAIRS || kind > BLOCK_BASE_MAX) {
                throw new IllegalArgumentException("unknown MBLB block base kind: " + kind);
            }
            if ((flags & ~BLOCK_BASE_FLAGS_MASK) != 0) {
                throw new IllegalArgumentException("unknown MBLB block base flags: 0x" + Integer.toHexString(flags));
            }
            if (!blockBaseParamValid(kind, param, rsvHi)) {
                throw new IllegalArgumentException("invalid MBLB param/reserved field: " + param + "/" + rsvHi);
            }
            BlockDef bd = blocks[blkIdx];
            if (bd.stateBits() != 0) {
                throw new IllegalArgumentException(
                    "block '" + bd.id() + "' cannot combine vanilla block base " + kind
                        + " with custom stateBits=0x" + Integer.toHexString(bd.stateBits()));
            }
            String of = "";
            int data = 0;
            if (blockBaseUsesOf(kind)) {
                if (ofLen == 0L || ofOff > poolLen || ofLen > poolLen - ofOff) {
                    throw new IllegalArgumentException("MBLB block '" + bd.id() + "' has missing or out-of-bounds 'of' ID");
                }
                try {
                    of = decoder.reset().decode(java.nio.ByteBuffer.wrap(mcnt, po + (int) ofOff, (int) ofLen)).toString();
                } catch (java.nio.charset.CharacterCodingException e) {
                    throw new IllegalArgumentException("MBLB block '" + bd.id() + "' has invalid UTF-8 'of' ID", e);
                }
                if (!isValidChannelId(of)) {
                    throw new IllegalArgumentException("MBLB block '" + bd.id() + "' has invalid 'of' ID: " + of);
                }
                if (blockBaseRefsBlock(kind)) {
                    if (of.equals(bd.id())) {
                        throw new IllegalArgumentException("MBLB block '" + bd.id() + "' cannot reference itself");
                    }
                    hasStairs = true;
                }
            } else if (kind == BLOCK_BASE_FALLING) {
                if (ofLen != 0L) {
                    throw new IllegalArgumentException("MBLB falling block '" + bd.id() + "' must have zero of_len");
                }
                if (param == BLOCK_BASE_FALLING_DUST_COLOR_SET) {
                    if (ofOff > BLOCK_BASE_DUST_COLOR_MAX) {
                        throw new IllegalArgumentException(
                            "MBLB falling block '" + bd.id() + "' dust color out of 24-bit RGB range: 0x"
                                + Long.toHexString(ofOff));
                    }
                    data = (int) ofOff;
                } else if (ofOff != 0L) {
                    throw new IllegalArgumentException(
                        "MBLB falling block '" + bd.id() + "' has non-zero dust color without BLOCK_BASE_FALLING_DUST_COLOR_SET");
                }
            } else if (ofOff != 0L || ofLen != 0L) {
                throw new IllegalArgumentException("MBLB block '" + bd.id() + "' must not specify 'of'");
            }
            blocks[blkIdx] = bd.withBase(new BlockBase(kind, flags, of, param, data));
            prevIdx = blkIdx;
        }
        if (hasStairs) {
            java.util.HashMap<String, BlockDef> byId = new java.util.HashMap<>(Math.max(16, blocks.length * 2));
            for (BlockDef bd : blocks) {
                if (!bd.id().isEmpty()) {
                    byId.put(bd.id(), bd);
                }
            }
            for (BlockDef bd : blocks) {
                int bk = bd.base().kind();
                if (blockBaseRefsBlock(bk)) {
                    String of = bd.base().of();
                    if (!of.startsWith("minecraft:")) {
                        BlockDef target = byId.get(of);
                        if (target == null) {
                            throw new IllegalArgumentException("MBLB block '" + bd.id() + "' references missing block '" + of + "'");
                        }
                        int tk = target.base().kind();
                        if (bk == BLOCK_BASE_STAIRS && tk == BLOCK_BASE_STAIRS) {
                            throw new IllegalArgumentException("MBLB stairs '" + bd.id() + "' cannot reference stairs block '" + of + "'");
                        }
                        if (bk == BLOCK_BASE_WALL_SIGN && tk != BLOCK_BASE_STANDING_SIGN) {
                            throw new IllegalArgumentException("MBLB wall sign '" + bd.id() + "' must reference a standing sign, got '" + of + "'");
                        }
                        if (bk == BLOCK_BASE_WALL_HANGING_SIGN && tk != BLOCK_BASE_CEILING_HANGING_SIGN) {
                            throw new IllegalArgumentException("MBLB wall hanging sign '" + bd.id() + "' must reference a ceiling hanging sign, got '" + of + "'");
                        }
                        if (bk == BLOCK_BASE_WALL_SKULL && tk != BLOCK_BASE_SKULL) {
                            throw new IllegalArgumentException("MBLB wall skull '" + bd.id() + "' must reference a standing skull, got '" + of + "'");
                        }
                        if (bk == BLOCK_BASE_FLOWER_POT && tk == BLOCK_BASE_FLOWER_POT) {
                            throw new IllegalArgumentException("MBLB flower pot '" + bd.id() + "' cannot reference another flower pot '" + of + "'");
                        }
                    }
                }
            }
        }
    }

    private static void applyBlockExtras(
        byte[] mcnt,
        long total,
        long poolOff,
        long poolLen,
        BlockDef[] blocks,
        java.nio.charset.CharsetDecoder decoder
    ) {
        long maxEnd = computeMcntTablesEnd(mcnt, total, poolOff, poolLen);
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MBLX_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MBLX_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MBLX table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MBLX_MAGIC) {
            throw new IllegalArgumentException("bad MBLX magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        final int expectedStride;
        if (version == MBLX_VERSION) {
            expectedStride = STRIDE_BLOCK_EXTRAS;
        } else if (version == MBLX_VERSION_V2) {
            expectedStride = STRIDE_BLOCK_EXTRAS_V2;
        } else {
            throw new IllegalArgumentException("unsupported MBLX version: " + version);
        }
        if (stride != expectedStride) {
            throw new IllegalArgumentException("bad MBLX stride: " + stride + " for version " + version);
        }
        boolean hasV2 = version == MBLX_VERSION_V2;
        long rem = total - extOff - MBLX_HEADER_BYTES;
        if (entryCount > blocks.length || entryCount > rem / expectedStride) {
            throw new IllegalArgumentException("MBLX entry count out of bounds: " + entryCount);
        }
        int entriesOff = eo + MBLX_HEADER_BYTES;
        int po = (int) poolOff;
        int prevIdx = -1;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * expectedStride;
            long blkIdxL = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec));
            if (blkIdxL >= blocks.length || (int) blkIdxL <= prevIdx) {
                throw new IllegalArgumentException("MBLX block_idx out of bounds or unsorted: " + blkIdxL);
            }
            int blkIdx = (int) blkIdxL;
            int flags = Xxh64.le32(mcnt, rec + 4);
            int pushR = mcnt[rec + 8] & 0xFF;
            int offT = mcnt[rec + 9] & 0xFF;
            int supR = mcnt[rec + 10] & 0xFF;
            int partR = mcnt[rec + 11] & 0xFF;
            int fireIgn = le16u(mcnt, rec + 12);
            int fireBurn = le16u(mcnt, rec + 14);
            float fallM = Float.intBitsToFloat(Xxh64.le32(mcnt, rec + 16));
            float bLiv = Float.intBitsToFloat(Xxh64.le32(mcnt, rec + 20));
            float bOth = Float.intBitsToFloat(Xxh64.le32(mcnt, rec + 24));
            int flagsHi = Xxh64.le32(mcnt, rec + 28);
            long cloneHash = Xxh64.le64(mcnt, rec + 32);
            long tagOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec + 40));
            long tagLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec + 44));
            if ((flags & ~MBLX_FLAGS_MASK) != 0 || (flagsHi & ~MBLX_FLAGS_HI_MASK) != 0
                || pushR > PUSH_ONLY || offT > OFFSET_XYZ || supR > SUPPORT_STURDY_BELOW || partR > PARTNER_ABOVE
                || !Float.isFinite(fallM) || fallM < 0.0f
                || !Float.isFinite(bLiv) || bLiv < 0.0f || bLiv > MBLX_MAX_BOUNCE
                || !Float.isFinite(bOth) || bOth < 0.0f || bOth > MBLX_MAX_BOUNCE) {
                throw new IllegalArgumentException("invalid MBLX fields for block '" + blocks[blkIdx].id() + "'");
            }
            String tag = "";
            if (supR == SUPPORT_TAG_BELOW || supR == SUPPORT_TAG_ABOVE) {
                if (tagLen == 0L || tagOff > poolLen || tagLen > poolLen - tagOff) {
                    throw new IllegalArgumentException("MBLX missing or out-of-bounds support_tag for '" + blocks[blkIdx].id() + "'");
                }
                try {
                    tag = decoder.reset().decode(java.nio.ByteBuffer.wrap(mcnt, po + (int) tagOff, (int) tagLen)).toString();
                } catch (java.nio.charset.CharacterCodingException e) {
                    throw new IllegalArgumentException("MBLX invalid UTF-8 support_tag for '" + blocks[blkIdx].id() + "'", e);
                }
                if (!isValidChannelId(tag)) {
                    throw new IllegalArgumentException("MBLX invalid support_tag ID: " + tag);
                }
            } else if (tagOff != 0L || tagLen != 0L) {
                throw new IllegalArgumentException("MBLX unexpected support_tag for '" + blocks[blkIdx].id() + "'");
            }
            String descKey = "";
            if (hasV2) {
                long descOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec + 48));
                long descLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, rec + 52));
                if (descLen > 0L) {
                    if (descOff > poolLen || descLen > poolLen - descOff) {
                        throw new IllegalArgumentException("MBLX out-of-bounds desc_key for '" + blocks[blkIdx].id() + "'");
                    }
                    try {
                        descKey = decoder.reset().decode(java.nio.ByteBuffer.wrap(mcnt, po + (int) descOff, (int) descLen)).toString();
                    } catch (java.nio.charset.CharacterCodingException e) {
                        throw new IllegalArgumentException("MBLX invalid UTF-8 desc_key for '" + blocks[blkIdx].id() + "'", e);
                    }
                    if (!ItemExtras.isValidDescKey(descKey)) {
                        throw new IllegalArgumentException("MBLX invalid desc_key for '" + blocks[blkIdx].id() + "'");
                    }
                } else if (descOff != 0L) {
                    throw new IllegalArgumentException("MBLX non-zero offset for empty desc_key on '" + blocks[blkIdx].id() + "'");
                }
            }
            blocks[blkIdx] = blocks[blkIdx].withExtras(new BlockExtras(
                flags, pushR, offT, supR, partR, fireIgn, fireBurn, fallM, bLiv, bOth, cloneHash, tag, descKey, flagsHi));
            prevIdx = blkIdx;
        }
    }
    public static final String FIELD_DEF_ID = "marrowDefId";
    public static final String CHANNEL_MARROW_RAW = "marrow:raw";
    public static final int MAX_CHANNELS = 256;
    public static final List<String> DEFAULT_CHANNELS = List.of(
        CHANNEL_MARROW_RAW,
        ContainerTransfer.CHANNEL,
        VersionPolicy.HANDSHAKE_CHANNEL,
        WorldIdentity.CHANNEL,
        BulkNetScheduler.CHANNEL,
        LossyNetTransport.CHANNEL,
        PackSyncCodec.CHANNEL_PACK_SYNC,
        PackSyncCodec.CHANNEL_CFG_SYNC,
        PackSyncCodec.CHANNEL_XRAY,
        PackSyncCodec.CHANNEL_SCREEN,
        WearablesCodec.CHANNEL_TRAITS,
        HostCallCodec.CHANNEL_BLOCK_SYNC
    );

    private static final ConcurrentHashMap<Integer, ItemDef88> ITEM_DEFS = new ConcurrentHashMap<>();

    private McntDefs() {}

    private static int clamp(int v, int lo, int hi) { return Math.clamp(v, lo, hi); }
    private static String hex2(int v) { return "" + HEX[(v >>> 4) & 0xF] + HEX[v & 0xF]; }
    private static boolean isNamespaceChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
    }
    private static float requireFiniteNonNeg(float v, String name) {
        if (!Float.isFinite(v) || v < 0.0f) {
            throw new IllegalArgumentException("invalid " + name + ": " + v);
        }
        return v;
    }

    public static void clearItemDefs() { ITEM_DEFS.clear(); }
    public static void registerItemDef(ItemDef88 def) {
        if (def != null) {
            ITEM_DEFS.put(def.defId, def);
        }
    }
    public static ItemDef88 getItemDef(int defId) { return ITEM_DEFS.get(defId); }

    public static int oppositeFace(int face) {
        return (face >= 0 && face < 6) ? (face ^ 1) : face;
    }

    /** Validates a lowercase {@code namespace:path} Minecraft identifier / channel ID. */
    public static boolean isValidChannelId(String id) {
        if (id == null) return false;
        int len = id.length();
        int colon = id.indexOf(':');
        if (colon <= 0 || colon >= len - 1) return false;
        for (int i = 0; i < colon; i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        for (int i = colon + 1; i < len; i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return true;
    }

    /** MCNT v1 header magic word ({@code 0x4D434E54}, written little-endian). */
    public static final int MCNT_MAGIC = ItemDef88.MCNT_MAGIC;
    /** MCNT v1 format version (1). */
    public static final int MCNT_VERSION = ItemDef88.MCNT_VERSION;
    /** MCNT v1 fixed header size (64 bytes). */
    public static final int MCNT_HEADER_BYTES = ItemDef88.MCNT_HEADER_BYTES;
    /** MCNT v1 table directory entry size (16 bytes). */
    public static final int MCNT_DIR_ENTRY_BYTES = ItemDef88.MCNT_DIR_ENTRY_BYTES;
    /** MCNT v1 table directory count (16 tables). */
    public static final int MCNT_TABLE_COUNT = ItemDef88.MCNT_TABLE_COUNT;
    /** Combined MCNT v1 header + directory byte length (320 bytes). */
    public static final int MCNT_HEADER_AND_DIR_BYTES = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;

    /** Table directory index for {@code EntityDef} records (4). */
    public static final int TBL_ENTITY = 4;
    /** Table directory index for {@code EnchantmentDef} records (5). */
    public static final int TBL_ENCHANTMENT = 5;
    /** Table directory index for {@code EffectDef} records (6). */
    public static final int TBL_EFFECT = 6;
    /** Table directory index for {@code SoundDef} records (8). */
    public static final int TBL_SOUND = 8;
    /** Table directory index for {@code ParticleDef} records (9). */
    public static final int TBL_PARTICLE = 9;
    /** Table directory index for {@code CreativeTabDef} records (12). */
    public static final int TBL_CREATIVE_TAB = 12;

    /** Fixed serialized byte stride of one {@code EntityDef} record (56 bytes). */
    public static final int STRIDE_ENTITY = 56;
    /** Fixed serialized byte stride of one {@code EnchantmentDef} record (40 bytes). */
    public static final int STRIDE_ENCHANTMENT = 40;
    /** Fixed serialized byte stride of one {@code EffectDef} record (32 bytes). */
    public static final int STRIDE_EFFECT = 32;
    /** Fixed serialized byte stride of one {@code SoundDef} record (40 bytes). */
    public static final int STRIDE_SOUND = 40;
    /** Fixed serialized byte stride of one {@code ParticleDef} record (40 bytes). */
    public static final int STRIDE_PARTICLE = 40;
    /** Fixed serialized byte stride of one {@code CreativeTabDef} record (32 bytes). */
    public static final int STRIDE_CREATIVE_TAB = 32;

    /** {@code KeybindDef.modMask}: Shift modifier. */
    public static final int KEYMOD_SHIFT = 1 << 0;
    /** {@code KeybindDef.modMask}: Ctrl modifier. */
    public static final int KEYMOD_CTRL = 1 << 1;
    /** {@code KeybindDef.modMask}: Alt modifier. */
    public static final int KEYMOD_ALT = 1 << 2;
    /** {@code KeybindDef.modMask}: Super/GUI modifier. */
    public static final int KEYMOD_SUPER = 1 << 3;
    /** Bitmask of all defined {@code KEYMOD_*} bits. */
    public static final int KEYMOD_MASK = KEYMOD_SHIFT | KEYMOD_CTRL | KEYMOD_ALT | KEYMOD_SUPER;


    /** {@code ParticleDef.flags}: bypass the client particle-distance/count limiter. */
    public static final int PART_FLAG_OVERRIDE_LIMITER = 1 << 0;
    /** {@code ParticleDef.flags}: collide with solid blocks during particle ticking. */
    public static final int PART_FLAG_PHYSICS = 1 << 1;
    /** {@code ParticleDef.flags}: render at full brightness regardless of world light. */
    public static final int PART_FLAG_FULLBRIGHT = 1 << 2;
    /** {@code TBL_PARTICLE} flag bit 3: render quad flat and horizontal ({@code rotateX(-90 deg)}). */
    public static final int PART_FLAG_FLAT_HORIZONTAL = 1 << 3;
    /** {@code TBL_PARTICLE} flag bit 4: pick one random sprite from {@code SpriteSet} at spawn instead of age-cycling. */
    public static final int PART_FLAG_RANDOM_SPRITE = 1 << 4;
    /** {@code TBL_PARTICLE} flag bit 5: fade alpha after {@code age > lifetime / 2}. */
    public static final int PART_FLAG_FADE_HALF = 1 << 5;
    /** {@code TBL_PARTICLE} flag bit 6: multiply particle RGB by blended {@code BiomeColors.getAverageWaterColor}. */
    public static final int PART_FLAG_BIOME_WATER_TINT = 1 << 6;
    /** {@code TBL_PARTICLE} flag bit 7: always use {@code SingleQuadParticle.Layer.TRANSLUCENT}. */
    public static final int PART_FLAG_TRANSLUCENT = 1 << 7;
    /** {@code TBL_PARTICLE} flag bit 8: register as {@code ParticleType<BlockParticleOption>} accepting {@code block_state}. */
    public static final int PART_FLAG_BLOCK_STATE = 1 << 8;
    /** {@code TBL_PARTICLE} flag bit 9: multiply particle RGB by {@code BlockColors} tint index 0 of {@code BlockParticleOption.getState()}. */
    public static final int PART_FLAG_BLOCK_TINT = 1 << 9;
    /** {@code TBL_PARTICLE} flag bit 10: skip registration when {@code config/<ns>.bcfg} sets {@code registerParticles = false}. */
    public static final int PART_FLAG_CONFIG_GATED = 1 << 10;
    /** {@code ParticleDef.flags} bit 11: register as {@code ParticleType<ColorParticleOption>}. */
    public static final int PART_FLAG_COLORED = 1 << 11;

    /** {@code SoundDef.flags}: stream audio from disk instead of buffering in memory. */
    public static final int SOUND_FLAG_STREAMING = 1 << 0;
    /** {@code SoundDef.flags}: use {@link SoundDef#range()} as a fixed attenuation distance. */
    public static final int SOUND_FLAG_FIXED_RANGE = 1 << 1;
    /** {@code SoundDef.flags}: preload audio buffers during resource reload. */
    public static final int SOUND_FLAG_PRELOAD = 1 << 2;
    /** First column index used for Marrow creative tabs, after vanilla columns {@code 0..6}. */
    public static final int CREATIVE_TAB_FIRST_MOD_COLUMN = 7;
    /** Resource ID of the default creative tab holding unassigned mod items. */
    public static final String DEFAULT_CREATIVE_TAB_ID = "marrow:mods";
    /** {@code ItemDef.tab_id} sentinel: unassigned item, routed to {@link #DEFAULT_CREATIVE_TAB_ID}. */
    public static final int CREATIVE_TAB_UNASSIGNED = 0xFFFF_FFFF;
    /** {@code ItemDef.tab_id} sentinel: intentionally hidden from all creative tabs. */
    public static final int CREATIVE_TAB_HIDDEN = 0xFFFF_FFFE;
    /** {@code CreativeTabDef.icon_item_id} sentinel: no explicit icon item; use first tab item. */
    public static final int CREATIVE_TAB_ICON_NONE = 0xFFFF_FFFF;

    /** Base Marrow wire ID for custom {@code TBL_EFFECT} entries ({@code 1000 + mcntIndex}). */
    public static final int EFFECT_WIRE_ID_BASE = 1000;
    /** Maximum unsigned 16-bit effect wire ID supported by {@code CMD_EFFECT_SYNC}. */
    public static final int EFFECT_WIRE_ID_MAX = 0xFFFF;

    /** First reserved 1.7.10 {@code EntityList} numeric ID for Marrow entities (inclusive). */
    public static final int ENTITY_17_MIN_ID = 201;
    /** Last 1.7.10 {@code EntityList} numeric ID fitting in vanilla unsigned-byte mob packets (inclusive). */
    public static final int ENTITY_17_MAX_ID = 255;

    /** First free vanilla 1.7.10 {@code Potion} registry array slot (inclusive). */
    public static final int POTION_17_MIN_SLOT = 24;
    /** Last free vanilla 1.7.10 {@code Potion} registry array slot (inclusive). */
    public static final int POTION_17_MAX_SLOT = 31;

    /** First reserved 1.7.10 {@code Enchantment} registry array slot for Marrow (inclusive). */
    public static final int ENCHANT_17_MIN_SLOT = 100;
    /** Last reserved 1.7.10 {@code Enchantment} registry array slot for Marrow (inclusive). */
    public static final int ENCHANT_17_MAX_SLOT = 255;

    /** Default {@code KnownPack} namespace for Marrow's virtual pack ({@code isVanilla()} requires {@code "minecraft"}). */
    public static final String KNOWN_PACK_NAMESPACE = "minecraft";
    /** Default {@code KnownPack} identifier for Marrow's virtual pack (distinct from {@code "core"}). */
    public static final String KNOWN_PACK_ID = "marrow_virtual";
    /** Default {@code KnownPack} version for Marrow's virtual pack. */
    public static final String KNOWN_PACK_VERSION = "1.0";

    /** {@code EntityDef.spawnGroup}: hostile monster. */
    public static final int SPAWN_MONSTER = 0;
    /** {@code EntityDef.spawnGroup}: passive creature. */
    public static final int SPAWN_CREATURE = 1;
    /** {@code EntityDef.spawnGroup}: ambient mob. */
    public static final int SPAWN_AMBIENT = 2;
    /** {@code EntityDef.spawnGroup}: aquatic creature. */
    public static final int SPAWN_WATER = 3;
    /** {@code EntityDef.spawnGroup}: non-living or miscellaneous entity. */
    public static final int SPAWN_MISC = 4;

    /** {@code EntityDef.flags}: immune to fire damage. */
    public static final int ENT_FIRE_IMMUNE = 1 << 0;
    /** {@code EntityDef.flags}: pushable by collisions. */
    public static final int ENT_PUSHABLE = 1 << 1;
    /** {@code EntityDef.flags}: accepts passengers. */
    public static final int ENT_RIDEABLE = 1 << 2;
    /** {@code EntityDef.flags}: summonable via command. */
    public static final int ENT_SUMMONABLE = 1 << 3;
    /** {@code EntityDef.flags}: persisted in chunk saves. */
    public static final int ENT_SAVEABLE = 1 << 4;
    /** {@code EntityDef.flags}: sneaking does not dismount seated players. */
    public static final int ENT_NO_SNEAK_DISMOUNT = 1 << 5;
    /** {@code EntityDef.flags}: gravity does not pull this entity down. */
    public static final int ENT_NO_GRAVITY = 1 << 6;
    /** {@code EntityDef.flags}: instantiate non-living {@code MarrowPlainEntity extends Entity}. */
    public static final int ENT_NON_LIVING = 1 << 7;
    /** {@code EntityDef.flags}: disable physics, gravity, and picking on {@code MarrowPlainEntity}. */
    public static final int ENT_NO_PHYSICS = 1 << 8;
    /** {@code EntityDef.flags}: ignore all {@code hurtServer} damage on {@code MarrowPlainEntity}. */
    public static final int ENT_INVULNERABLE = 1 << 9;
    /** {@code EntityDef.flags}: instantiate hostile {@code MarrowEntity.Hostile} implementing {@code Enemy}. */
    public static final int ENT_HOSTILE = 1 << 10;
    /** {@code EntityDef.flags}: never despawn when far from players ({@code removeWhenFarAway} returns {@code false}). */
    public static final int ENT_PERSISTENT = 1 << 11;
    /** {@code EntityDef.flags}: return {@code null} for default generic hurt and death sounds. */
    public static final int ENT_SILENT_DEFAULT_SOUNDS = 1 << 12;
    /** {@code EntityDef.flags}: render {@code MarrowEntity} with {@code Mc264MobRenderer} (shadow, hurt overlay, attachments). */
    public static final int ENT_MOB_RENDERER = 1 << 13;
    /** {@code EntityDef.flags}: force shadow radius {@code 0.0f} when {@link #ENT_MOB_RENDERER} is set. */
    public static final int ENT_NO_SHADOW = 1 << 14;
    /** {@code EntityDef.flags}: breathe underwater and never lose air supply. */
    public static final int ENT_NO_DROWN = 1 << 15;
    /** {@code EntityDef.flags}: ignore flowing-fluid push forces ({@code isPushedByFluid} returns {@code false}). */
    public static final int ENT_NO_FLUID_PUSH = 1 << 16;
    /** {@code EntityDef.flags}: allow {@code MarrowPlainEntity} to auto-board colliding boats when pushed. */
    public static final int ENT_CAN_RIDE_BOAT = 1 << 17;

    /** MCNT v1 header flag bit indicating an optional trailing {@code MSET} entity seat table is present. */
    public static final int MCNT_FLAG_ENTITY_SEATS = 1 << 5;
    /** Little-endian 4-byte magic word ({@code "MSET"}, {@code 0x5445534D}). */
    public static final int MSET_MAGIC = 0x5445534D;
    /** Fixed header size in bytes of the optional trailing {@code MSET} table (16 bytes). */
    public static final int MSET_HEADER_BYTES = 16;
    /** Fixed byte stride of one sparse {@code MSET} entity entry (8 bytes). */
    public static final int STRIDE_MSET_ENTRY = 8;
    /** Fixed byte stride of one {@code MSET} seat offset (12 bytes: {@code x, y, z} as {@code f32}). */
    public static final int STRIDE_MSET_SEAT = 12;
    /** {@code MSET} per-entity flag bit 0: sneaking does not dismount seated players. */
    public static final int MSET_FLAG_NO_SNEAK_DISMOUNT = 1;
    /** Maximum number of passenger seats one {@code EntityDef} may declare (16). */
    public static final int MAX_ENTITY_SEATS = 16;
    /** Maximum total seat offsets one {@code MSET} table can hold ({@code u16} {@code seat_start}). */
    public static final int MSET_MAX_TOTAL_SEATS = 65535;

    /** Immutable local-space passenger seat offset in blocks (rotated by entity yaw on attachment). */
    public record EntitySeat(float x, float y, float z) {
        /** Validates that all three seat coordinates are finite. */
        public EntitySeat {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IllegalArgumentException("EntitySeat coordinates must be finite: " + x + ", " + y + ", " + z);
            }
        }
    }

    /** {@code EffectDef.category}: beneficial status effect. */
    public static final int EFF_BENEFICIAL = 0;
    /** {@code EffectDef.category}: harmful status effect. */
    public static final int EFF_HARMFUL = 1;
    /** {@code EffectDef.category}: neutral status effect. */
    public static final int EFF_NEUTRAL = 2;
    /** {@code EffectDef.flags} bit 0: allows eating while hunger is full ({@code Player.canEat}). */
    public static final int EFF_FLAG_ALLOW_ALWAYS_EAT = 1;
    /** {@code EffectDef.flags} bit 1: prevents Enderman, Shulker, thrown Ender Pearl, and chorus-fruit teleports. */
    public static final int EFF_FLAG_PREVENT_TELEPORT = 1 << 1;

    /** Table directory index for {@code AdvancementDef} (14); its {@code +12} slot points to {@code MCST}. */
    public static final int TBL_ADVANCEMENT = 14;
    /** {@code MCNT} header flag indicating an optional trailing {@code MCST} custom statistic table. */
    public static final int MCNT_FLAG_CUSTOM_STATS = 1 << 7;
    /** Little-endian {@code "MCST"} magic word ({@code 0x5453434D}). */
    public static final int MCST_MAGIC = 0x5453434D;
    /** {@code MCST} format version ({@code 1}). */
    public static final int MCST_VERSION = 1;
    /** Fixed {@code MCST} header size in bytes ({@code 16}). */
    public static final int MCST_HEADER_BYTES = 16;
    /** Fixed {@code MCST} record stride in bytes ({@code 24}). */
    public static final int STRIDE_CUSTOM_STAT = 24;
    /** Maximum custom statistics allowed in one {@code MCST} table ({@code 4096}). */
    public static final int CUSTOM_STAT_MAX_COUNT = 4096;
    /** Byte offset of the {@code MCST} extension offset field inside {@code MCNT} ({@code 0x12C}). */
    public static final int MCNT_MCST_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_ADVANCEMENT * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;
    /** {@link CustomStatDef#formatter()}: {@code StatFormatter.DEFAULT}. */
    public static final int STAT_FMT_DEFAULT = 0;
    /** {@link CustomStatDef#formatter()}: {@code StatFormatter.DIVIDE_BY_TEN}. */
    public static final int STAT_FMT_DIVIDE_BY_TEN = 1;
    /** {@link CustomStatDef#formatter()}: {@code StatFormatter.DISTANCE}. */
    public static final int STAT_FMT_DISTANCE = 2;
    /** {@link CustomStatDef#formatter()}: {@code StatFormatter.TIME}. */
    public static final int STAT_FMT_TIME = 3;
    /** Highest valid {@link CustomStatDef#formatter()} value. */
    public static final int STAT_FMT_MAX = 3;

    /** Decoded 24-byte {@code MCST} custom player-statistic definition. */
    public record CustomStatDef(String id, long idHash, int formatter) {}

    /** Parses the optional trailing {@code MCST} custom player-statistic table from an {@code MCNT} v1 image. */
    public static CustomStatDef[] parseCustomStats(byte[] mcnt) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT truncated for MCST");
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        int hdrFlags = Xxh64.le32(mcnt, 8);
        if ((hdrFlags & MCNT_FLAG_CUSTOM_STATS) == 0) {
            return new CustomStatDef[0];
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
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MCST_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MCST_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MCST table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MCST_MAGIC) {
            throw new IllegalArgumentException("bad MCST magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        if (stride != STRIDE_CUSTOM_STAT) {
            throw new IllegalArgumentException("bad MCST stride: " + stride);
        }
        if (version != MCST_VERSION) {
            throw new IllegalArgumentException("unsupported MCST version: " + version);
        }
        long rem = total - extOff - MCST_HEADER_BYTES;
        if (entryCount > CUSTOM_STAT_MAX_COUNT || entryCount > rem / STRIDE_CUSTOM_STAT) {
            throw new IllegalArgumentException("MCST entry count out of bounds: " + entryCount);
        }
        int cnt = (int) entryCount;
        CustomStatDef[] out = new CustomStatDef[cnt];
        long prevHash = 0L;
        int entriesOff = eo + MCST_HEADER_BYTES;
        for (int i = 0; i < cnt; i++) {
            int at = entriesOff + i * STRIDE_CUSTOM_STAT;
            long h = le64(mcnt, at);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MCST id_hash unsorted or duplicate at index " + i);
            }
            int nOff = le32(mcnt, at + 8);
            int nLen = le32(mcnt, at + 12);
            if (nLen <= 0) {
                throw new IllegalArgumentException("MCST empty stat ID at index " + i);
            }
            int fmt = mcnt[at + 16] & 0xFF;
            if (fmt > STAT_FMT_MAX || mcnt[at + 17] != 0
                || mcnt[at + 18] != 0 || mcnt[at + 19] != 0 || le32(mcnt, at + 20) != 0) {
                throw new IllegalArgumentException("MCST invalid formatter or non-zero padding at index " + i);
            }
            String id = readUtf8Checked(mcnt, (int) poolOff, (int) poolLen, nOff, nLen);
            out[i] = new CustomStatDef(id, h, fmt);
            prevHash = h;
        }
        return out;
    }

    /** Fixed byte stride of one {@code MCNT} {@code TBL_FLUID} record ({@code 56}). */
    public static final int STRIDE_FLUID = 56;
    /** {@code MCNT} header flag indicating an optional trailing {@code MFLX} fluid-extras table. */
    public static final int MCNT_FLAG_FLUID_EXTRAS = 1 << 15;
    /** Little-endian {@code "MFLX"} magic word ({@code 0x584C464D}). */
    public static final int MFLX_MAGIC = 0x584C464D;
    /** {@code MFLX} format version ({@code 1}). */
    public static final int MFLX_VERSION = 1;
    /** Fixed {@code MFLX} header size in bytes ({@code 16}). */
    public static final int MFLX_HEADER_BYTES = 16;
    /** Fixed {@code MFLX} record stride in bytes ({@code 80}). */
    public static final int STRIDE_FLUID_EXTRAS = 80;
    /** Maximum {@code MFLX} records allowed in one table ({@code 4096}). */
    public static final int FLUID_EXTRAS_MAX_COUNT = 4096;
    /** Byte offset of the {@code MFLX} extension offset field inside {@code MCNT} ({@code 0x0CC}, {@code TBL_SOUND} dir {@code +12}). */
    public static final int MCNT_MFLX_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_SOUND * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    public static final int MFLX_CAN_CONVERT_SOURCE = 1 << 0;
    public static final int MFLX_REPLACEABLE = 1 << 1;
    public static final int MFLX_RANDOM_TICK = 1 << 2;
    public static final int MFLX_NO_BUCKET_PICKUP = 1 << 3;
    public static final int MFLX_DRAPE_DOWN_ONLY = 1 << 4;
    public static final int MFLX_NO_TINT = 1 << 5;
    public static final int MFLX_NO_PUSH = 1 << 6;
    public static final int MFLX_ENTITY_INSIDE_EVENT = 1 << 7;
    public static final int MFLX_NO_BLOCK = 1 << 8;
    public static final int MFLX_TRANSLUCENT = 1 << 9;
    public static final int MFLX_PATHFINDABLE = 1 << 10;
    public static final int MFLX_INVERTED_FLOW = 1 << 11;
    public static final int MFLX_FLAGS_MASK = (1 << 12) - 1;

    /** Decoded 80-byte {@code MFLX} v1 fluid-extras record. */
    public record FluidExtras(
        long fluidHash,
        long blockHash,
        long bucketHash,
        String stillTex,
        String flowTex,
        String overlayTex,
        int flags,
        int slopeFindDist,
        int dropOff,
        int tickDelay,
        float explosionRes,
        float fallDistMult,
        int fogRgba,
        float fogStart,
        float fogEnd,
        int fireIgnite,
        int fireBurn
    ) {
        /** Default fluid extras when no {@code MFLX} record is attached. */
        public static final FluidExtras DEFAULT = new FluidExtras(
            0L, 0L, 0L, "", "", "", 0, 4, 1, 5, 100.0f, 1.0f, 0, 0.25f, 1.0f, 0, 0
        );

        /** Returns {@code true} when {@code bit} is set in {@link #flags()}. */
        public boolean hasFlag(int bit) {
            return (flags & bit) != 0;
        }
    }

    /** Decoded 56-byte {@code MCNT} {@code TBL_FLUID} record paired with optional {@link FluidExtras}. */
    public record FluidDef(
        int defId,
        String id,
        long idHash,
        int colorRgba,
        int density,
        int viscosity,
        int tempMk,
        int luminosity,
        boolean isGas,
        int flags,
        FluidExtras extras
    ) {}

    /** Parses optional trailing {@code MFLX} v1 records keyed by {@code fluid_hash}. */
    public static java.util.Map<Long, FluidExtras> parseFluidExtras(byte[] mcnt) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            return java.util.Map.of();
        }
        if ((Xxh64.le32(mcnt, 8) & MCNT_FLAG_FLUID_EXTRAS) == 0) {
            return java.util.Map.of();
        }
        long total = le64(mcnt, 16);
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > mcnt.length) {
            throw new IllegalArgumentException("MCNT total_bytes out of bounds for MFLX");
        }
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(mcnt, 28));
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MFLX_DIR_EXT_OFF));
        if (extOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || (extOff & 7L) != 0L
            || extOff > total || MFLX_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MFLX offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MFLX_MAGIC) throw new IllegalArgumentException("bad MFLX magic");
        long cntL = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        if (Xxh64.le32(mcnt, eo + 8) != STRIDE_FLUID_EXTRAS) throw new IllegalArgumentException("bad MFLX stride");
        if (Xxh64.le32(mcnt, eo + 12) != MFLX_VERSION) throw new IllegalArgumentException("bad MFLX version");
        long rem = total - extOff - MFLX_HEADER_BYTES;
        if (cntL > FLUID_EXTRAS_MAX_COUNT || cntL > rem / STRIDE_FLUID_EXTRAS) {
            throw new IllegalArgumentException("MFLX count out of bounds: " + cntL);
        }
        int cnt = (int) cntL;
        java.util.HashMap<Long, FluidExtras> map = new java.util.HashMap<>(Math.max(4, cnt * 2));
        long prev = 0L;
        int base = eo + MFLX_HEADER_BYTES;
        for (int i = 0; i < cnt; i++) {
            int at = base + i * STRIDE_FLUID_EXTRAS;
            long fh = le64(mcnt, at);
            if (i > 0 && Long.compareUnsigned(fh, prev) <= 0) {
                throw new IllegalArgumentException("MFLX unsorted or duplicate fluid_hash at " + i);
            }
            long bh = le64(mcnt, at + 8);
            long bkh = le64(mcnt, at + 16);
            int sOff = le32(mcnt, at + 24), sLen = le32(mcnt, at + 28);
            int fOff = le32(mcnt, at + 32), fLen = le32(mcnt, at + 36);
            int oOff = le32(mcnt, at + 40), oLen = le32(mcnt, at + 44);
            int fl = le32(mcnt, at + 48);
            int slope = mcnt[at + 52] & 0xFF;
            int drop = mcnt[at + 53] & 0xFF;
            int delay = (mcnt[at + 54] & 0xFF) | ((mcnt[at + 55] & 0xFF) << 8);
            float expRes = Float.intBitsToFloat(le32(mcnt, at + 56));
            float fallMult = Float.intBitsToFloat(le32(mcnt, at + 60));
            int fogRgba = le32(mcnt, at + 64);
            float fogStart = Float.intBitsToFloat(le32(mcnt, at + 68));
            float fogEnd = Float.intBitsToFloat(le32(mcnt, at + 72));
            int fi = (mcnt[at + 76] & 0xFF) | ((mcnt[at + 77] & 0xFF) << 8);
            int fb = (mcnt[at + 78] & 0xFF) | ((mcnt[at + 79] & 0xFF) << 8);
            if ((fl & ~MFLX_FLAGS_MASK) != 0 || slope < 1 || slope > 8 || drop < 1 || drop > 8
                || delay < 1 || delay > 1200 || !Float.isFinite(expRes) || expRes < 0.0f
                || !Float.isFinite(fallMult) || fallMult < 0.0f
                || !Float.isFinite(fogStart) || !Float.isFinite(fogEnd) || fogEnd < fogStart) {
                throw new IllegalArgumentException("MFLX invalid fields at " + i);
            }
            String st = sLen == 0 ? "" : readUtf8Checked(mcnt, (int) poolOff, (int) poolLen, sOff, sLen);
            String ft = fLen == 0 ? "" : readUtf8Checked(mcnt, (int) poolOff, (int) poolLen, fOff, fLen);
            String ot = oLen == 0 ? "" : readUtf8Checked(mcnt, (int) poolOff, (int) poolLen, oOff, oLen);
            map.put(Long.valueOf(fh), new FluidExtras(fh, bh, bkh, st, ft, ot, fl, slope, drop, delay, expRes, fallMult, fogRgba, fogStart, fogEnd, fi, fb));
            prev = fh;
        }
        return map;
    }

    /** Parses {@code TBL_FLUID} (table 2, stride 56) paired with optional {@code MFLX} extras. */
    public static FluidDef[] parseFluids(byte[] mcntRaw, int baseDefIndex) {
        if (mcntRaw == null || mcntRaw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            return new FluidDef[0];
        }
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + TBL_FLUID * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        if (Xxh64.le32(mcntRaw, dirBase + 4) == 0 && Xxh64.le32(mcntRaw, dirBase + 8) == 0) {
            return new FluidDef[0];
        }
        TableSlice slice = resolveTable(mcntRaw, TBL_FLUID, STRIDE_FLUID, "TBL_FLUID", baseDefIndex);
        if (slice.count == 0) {
            return new FluidDef[0];
        }
        java.util.Map<Long, FluidExtras> extras = parseFluidExtras(mcntRaw);
        FluidDef[] out = new FluidDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_FLUID;
            long idHash = le64(mcntRaw, at);
            int nOff = le32(mcntRaw, at + 8);
            int nLen = le32(mcntRaw, at + 12);
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, nOff, nLen);
            int colorRgba = le32(mcntRaw, at + 16);
            int density = le32(mcntRaw, at + 20);
            int viscosity = le32(mcntRaw, at + 24);
            int tempMk = le32(mcntRaw, at + 28);
            int lum = mcntRaw[at + 32] & 0xFF;
            boolean isGas = mcntRaw[at + 33] != 0;
            int flags = le32(mcntRaw, at + 36);
            long lookupHash = idHash != 0L ? idHash : Xxh64.hash(id);
            FluidExtras ex = extras.getOrDefault(Long.valueOf(lookupHash), FluidExtras.DEFAULT);
            out[i] = new FluidDef(baseDefIndex + i, id, idHash, colorRgba, density, viscosity, tempMk, lum, isGas, flags, ex);
        }
        return out;
    }

    /** {@code MCNT} header flag indicating an optional trailing {@code MCRT} custom criterion-trigger table. */
    public static final int MCNT_FLAG_CRITERION_TRIGGERS = 1 << 14;
    /** Little-endian {@code "MCRT"} magic word ({@code 0x5452434D}). */
    public static final int MCRT_MAGIC = 0x5452434D;
    /** {@code MCRT} format version ({@code 1}). */
    public static final int MCRT_VERSION = 1;
    /** Fixed {@code MCRT} header size in bytes ({@code 16}). */
    public static final int MCRT_HEADER_BYTES = 16;
    /** Fixed {@code MCRT} record stride in bytes ({@code 24}). */
    public static final int STRIDE_CRITERION_TRIGGER = 24;
    /** Maximum custom criterion triggers allowed in one {@code MCRT} table ({@code 4096}). */
    public static final int CRITERION_TRIGGER_MAX_COUNT = 4096;
    /** Byte offset of the {@code MCRT} extension offset field inside {@code MCNT} ({@code 0x0DC}, {@code TBL_PARTICLE} dir {@code +12}). */
    public static final int MCNT_MCRT_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_PARTICLE * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;

    /** Decoded 24-byte {@code MCRT} custom {@code BuiltInRegistries.TRIGGER_TYPES} definition. */
    public record CriterionTriggerDef(String id, long idHash, int flags) {}

    /** Parses the optional trailing {@code MCRT} custom criterion-trigger table from an {@code MCNT} v1 image. */
    public static CriterionTriggerDef[] parseCriterionTriggers(byte[] mcnt) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT truncated for MCRT");
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        int hdrFlags = Xxh64.le32(mcnt, 8);
        if ((hdrFlags & MCNT_FLAG_CRITERION_TRIGGERS) == 0) {
            return new CriterionTriggerDef[0];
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
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MCRT_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MCRT_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MCRT table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MCRT_MAGIC) {
            throw new IllegalArgumentException("bad MCRT magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        if (stride != STRIDE_CRITERION_TRIGGER) {
            throw new IllegalArgumentException("bad MCRT stride: " + stride);
        }
        if (version != MCRT_VERSION) {
            throw new IllegalArgumentException("unsupported MCRT version: " + version);
        }
        long rem = total - extOff - MCRT_HEADER_BYTES;
        if (entryCount > CRITERION_TRIGGER_MAX_COUNT || entryCount > rem / STRIDE_CRITERION_TRIGGER) {
            throw new IllegalArgumentException("MCRT entry count out of bounds: " + entryCount);
        }
        int cnt = (int) entryCount;
        CriterionTriggerDef[] out = new CriterionTriggerDef[cnt];
        long prevHash = 0L;
        int entriesOff = eo + MCRT_HEADER_BYTES;
        for (int i = 0; i < cnt; i++) {
            int at = entriesOff + i * STRIDE_CRITERION_TRIGGER;
            long h = le64(mcnt, at);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MCRT id_hash unsorted or duplicate at index " + i);
            }
            int nOff = le32(mcnt, at + 8);
            int nLen = le32(mcnt, at + 12);
            if (nLen <= 0) {
                throw new IllegalArgumentException("MCRT empty trigger ID at index " + i);
            }
            int flags = le32(mcnt, at + 16);
            int reserved = le32(mcnt, at + 20);
            if (flags != 0 || reserved != 0) {
                throw new IllegalArgumentException("MCRT non-zero reserved field at index " + i);
            }
            String id = readUtf8Checked(mcnt, (int) poolOff, (int) poolLen, nOff, nLen);
            out[i] = new CriterionTriggerDef(id, h, flags);
            prevHash = h;
        }
        return out;
    }

    /** {@code MCNT} table directory index 11: {@code DimensionDef} (reserved {@code +12} holds {@code MGRL} offset). */
    public static final int TBL_DIMENSION = 11;
    /** {@code MCNT} header flag indicating an optional trailing {@code MGRL} custom game-rule table. */
    public static final int MCNT_FLAG_GAME_RULES = 1 << 11;
    /** Little-endian {@code "MGRL"} magic word ({@code 0x4C52474D}). */
    public static final int MGRL_MAGIC = 0x4C52474D;
    /** {@code MGRL} format version ({@code 1}). */
    public static final int MGRL_VERSION = 1;
    /** Fixed {@code MGRL} header size in bytes ({@code 16}). */
    public static final int MGRL_HEADER_BYTES = 16;
    /** Fixed {@code MGRL} record stride in bytes ({@code 32}). */
    public static final int STRIDE_GAME_RULE = 32;
    /** Maximum custom game rules allowed in one {@code MGRL} table ({@code 4096}). */
    public static final int GAME_RULE_MAX_COUNT = 4096;
    /** Byte offset of the {@code MGRL} extension offset field inside {@code MCNT} ({@code 0x0FC}). */
    public static final int MCNT_MGRL_DIR_EXT_OFF =
        ItemDef88.MCNT_HEADER_BYTES + TBL_DIMENSION * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12;
    /** {@link GameRuleDef#kind()}: boolean game rule. */
    public static final int GAME_RULE_KIND_BOOL = 1;
    /** {@link GameRuleDef#kind()}: signed 32-bit integer game rule. */
    public static final int GAME_RULE_KIND_INT = 2;
    /** {@link GameRuleDef#category()} values matching {@code GameRuleCategory}. */
    public static final int GAME_RULE_CAT_PLAYER = 0;
    public static final int GAME_RULE_CAT_MOBS = 1;
    public static final int GAME_RULE_CAT_SPAWNING = 2;
    public static final int GAME_RULE_CAT_DROPS = 3;
    public static final int GAME_RULE_CAT_UPDATES = 4;
    public static final int GAME_RULE_CAT_CHAT = 5;
    public static final int GAME_RULE_CAT_MISC = 6;
    public static final int GAME_RULE_CAT_MAX = 6;

    /** Decoded 32-byte {@code MGRL} custom {@code BuiltInRegistries.GAME_RULE} definition. */
    public record GameRuleDef(String id, long idHash, int kind, int category, int defaultValue, int minValue, int maxValue) {}

    /** Parses the optional trailing {@code MGRL} custom game-rule table from an {@code MCNT} v1 image. */
    public static GameRuleDef[] parseGameRules(byte[] mcnt) {
        if (mcnt == null || mcnt.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT truncated for MGRL");
        }
        if (Xxh64.le32(mcnt, 0) != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("bad MCNT magic");
        }
        int hdrFlags = Xxh64.le32(mcnt, 8);
        if ((hdrFlags & MCNT_FLAG_GAME_RULES) == 0) {
            return new GameRuleDef[0];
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
        long extOff = Integer.toUnsignedLong(Xxh64.le32(mcnt, MCNT_MGRL_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MGRL_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("MGRL table offset out of bounds or unaligned: " + extOff);
        }
        int eo = (int) extOff;
        if (Xxh64.le32(mcnt, eo) != MGRL_MAGIC) {
            throw new IllegalArgumentException("bad MGRL magic");
        }
        long entryCount = Integer.toUnsignedLong(Xxh64.le32(mcnt, eo + 4));
        int stride = Xxh64.le32(mcnt, eo + 8);
        int version = Xxh64.le32(mcnt, eo + 12);
        if (stride != STRIDE_GAME_RULE) {
            throw new IllegalArgumentException("bad MGRL stride: " + stride);
        }
        if (version != MGRL_VERSION) {
            throw new IllegalArgumentException("unsupported MGRL version: " + version);
        }
        long rem = total - extOff - MGRL_HEADER_BYTES;
        if (entryCount > GAME_RULE_MAX_COUNT || entryCount > rem / STRIDE_GAME_RULE) {
            throw new IllegalArgumentException("MGRL entry count out of bounds: " + entryCount);
        }
        int cnt = (int) entryCount;
        GameRuleDef[] out = new GameRuleDef[cnt];
        long prevHash = 0L;
        int entriesOff = eo + MGRL_HEADER_BYTES;
        for (int i = 0; i < cnt; i++) {
            int at = entriesOff + i * STRIDE_GAME_RULE;
            long h = le64(mcnt, at);
            if (i > 0 && Long.compareUnsigned(h, prevHash) <= 0) {
                throw new IllegalArgumentException("MGRL id_hash unsorted or duplicate at index " + i);
            }
            int nOff = le32(mcnt, at + 8);
            int nLen = le32(mcnt, at + 12);
            if (nLen <= 0) {
                throw new IllegalArgumentException("MGRL empty game rule ID at index " + i);
            }
            int kind = mcnt[at + 16] & 0xFF;
            int cat = mcnt[at + 17] & 0xFF;
            int flags = (mcnt[at + 18] & 0xFF) | ((mcnt[at + 19] & 0xFF) << 8);
            int defVal = le32(mcnt, at + 20);
            int minVal = le32(mcnt, at + 24);
            int maxVal = le32(mcnt, at + 28);
            boolean ok = cat <= GAME_RULE_CAT_MAX && flags == 0
                && ((kind == GAME_RULE_KIND_BOOL && (defVal == 0 || defVal == 1) && minVal == 0 && maxVal == 1)
                    || (kind == GAME_RULE_KIND_INT && minVal <= maxVal && defVal >= minVal && defVal <= maxVal));
            if (!ok) {
                throw new IllegalArgumentException("MGRL invalid rule fields at index " + i);
            }
            String id = readUtf8Checked(mcnt, (int) poolOff, (int) poolLen, nOff, nLen);
            out[i] = new GameRuleDef(id, h, kind, cat, defVal, minVal, maxVal);
            prevHash = h;
        }
        return out;
    }
    /** Tool kind bitmask values matching {@code packages/game/content/defs.blood}. */
    public static final int TOOL_PICKAXE = 1 << 0;
    public static final int TOOL_AXE = 1 << 1;
    public static final int TOOL_SHOVEL = 1 << 2;
    public static final int TOOL_HOE = 1 << 3;
    public static final int TOOL_SHEARS = 1 << 4;
    public static final int TOOL_SWORD = 1 << 5;

    /**
     * Canonical {@code BlockDef.minToolTier} and {@code BlockMiningOverride.minToolTier} values
     * matching {@code packages/game/content/defs.blood} ({@code 0} hand, {@code 1} wood/gold,
     * {@code 2} stone/copper, {@code 3} iron, {@code 4} diamond, {@code 5} netherite).
     * Distinct from {@link ItemDef88#harvestTier}, which uses {@code combat.TIER_*} ({@code 0..4}).
     */
    public static final int TOOL_TIER_HAND = 0;
    public static final int TOOL_TIER_WOOD = 1;
    public static final int TOOL_TIER_STONE = 2;
    public static final int TOOL_TIER_IRON = 3;
    public static final int TOOL_TIER_DIAMOND = 4;
    public static final int TOOL_TIER_NETHERITE = 5;
    public static final int TOOL_TIER_MAX = TOOL_TIER_NETHERITE;

    private static final String GENERATED_TAG_PREFIX = "#marrow:";
    private static final String GENERATED_TAG_PATH_PREFIX = "enchantable/mask_";

    private static final int MAX_RECORDS = 1_000_000;
    private static final int MAX_DIAGNOSTICS = 256;
    private static final int ENCHANT_MIN_WEIGHT = 1;
    private static final int ENCHANT_MAX_WEIGHT = 1024;
    private static final int ENCHANT_MIN_LEVEL = 1;
    private static final int ENCHANT_MAX_LEVEL = 255;
    private static final int MINING_LOOT_MASK = TOOL_PICKAXE | TOOL_AXE | TOOL_SHOVEL | TOOL_HOE;
    private static final int MINING_TOOL_MASK = MINING_LOOT_MASK | TOOL_SHEARS;
    private static final int ALL_TOOL_MASK = MINING_TOOL_MASK | TOOL_SWORD;
    private static final char[] HEX = "0123456789abcdef".toCharArray();


    /**
     * Synthesizes a vanilla {@code fire_aspect.json}-compatible
     * {@code data/<ns>/enchantment/<path>.json} payload for 1.21.1 or 26.1.2 with empty
     * {@code "effects": {}} and strict RFC 8259 JSON escaping on all string fields.
     */
    public static String synthesizeEnchantmentJson(EnchantmentDef def, int mcVersion, String id) {
        Objects.requireNonNull(def, "def");
        requireModernMcCode(mcVersion);
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("enchantment id must be non-empty");
        }
        int colon = id.indexOf(':');
        String ns;
        String path;
        if (colon >= 0) {
            ns = id.substring(0, colon);
            path = id.substring(colon + 1);
            if (ns.isEmpty() || path.isEmpty()) {
                throw new IllegalArgumentException("enchantment id must have non-empty namespace and path");
            }
        } else {
            ns = "minecraft";
            path = id;
        }
        String translateKey = "enchantment." + ns + "." + path.replace('/', '.');
        String supportedItems = supportedItemsTag(def.targetMask, mcVersion);
        int weight = clamp(def.weight, ENCHANT_MIN_WEIGHT, ENCHANT_MAX_WEIGHT);
        int maxLevel = clamp(def.maxLevel, ENCHANT_MIN_LEVEL, ENCHANT_MAX_LEVEL);
        int anvilCost = Math.max(0, def.anvilCost);

        StringBuilder sb = new StringBuilder(256);
        sb.append("{\n");
        sb.append("  \"anvil_cost\": ").append(anvilCost).append(",\n");
        sb.append("  \"description\": {\n");
        sb.append("    \"translate\": ");
        appendJsonString(sb, translateKey);
        sb.append("\n  },\n");
        sb.append("  \"effects\": {},\n");
        sb.append("  \"max_cost\": {\n");
        sb.append("    \"base\": ").append(def.maxCostBase).append(",\n");
        sb.append("    \"per_level_above_first\": ").append(def.maxCostPerLvl).append("\n");
        sb.append("  },\n");
        sb.append("  \"max_level\": ").append(maxLevel).append(",\n");
        sb.append("  \"min_cost\": {\n");
        sb.append("    \"base\": ").append(def.minCostBase).append(",\n");
        sb.append("    \"per_level_above_first\": ").append(def.minCostPerLvl).append("\n");
        sb.append("  },\n");
        sb.append("  \"slots\": [\n");
        sb.append("    \"mainhand\"\n");
        sb.append("  ],\n");
        sb.append("  \"supported_items\": ");
        appendJsonString(sb, supportedItems);
        sb.append(",\n");
        sb.append("  \"weight\": ").append(weight).append("\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Maps an {@link EnchantmentDef#targetMask} bitmask to an exact item tag for {@code mcVersion}.
     *
     * <p>Uses vanilla tags only when their item set matches the mask exactly (for example
     * {@code #minecraft:swords} and {@code #minecraft:pickaxes} on both 1.21.1 and 26.1.2, and
     * {@code #minecraft:enchantable/sharp_weapon} only on 1.21.1 where it excludes spears). Masks
     * without an exact vanilla tag return a deterministic {@code #marrow:enchantable/mask_XX} tag;
     * emit its JSON with {@link #synthesizeSupportedItemsTagJson(int, int)} at
     * {@link #supportedItemsTagResourcePath(int, int)}.
     */
    public static String supportedItemsTag(int targetMask, int mcVersion) {
        requireModernMcCode(mcVersion);
        int raw = targetMask & 0xFFFF;
        int mask = raw & ALL_TOOL_MASK;
        if (raw == 0 || mask == TOOL_SWORD) {
            return "#minecraft:swords";
        }
        if (mask == 0) {
            return "#minecraft:enchantable/durability";
        }
        switch (mask) {
            case TOOL_PICKAXE:
                return "#minecraft:pickaxes";
            case TOOL_AXE:
                return "#minecraft:axes";
            case TOOL_SHOVEL:
                return "#minecraft:shovels";
            case TOOL_HOE:
                return "#minecraft:hoes";
            case MINING_LOOT_MASK:
                return "#minecraft:enchantable/mining_loot";
            case MINING_TOOL_MASK:
                return "#minecraft:enchantable/mining";
            case TOOL_SWORD | TOOL_AXE:
                if (mcVersion == HostAbi.MC_1_21_1) {
                    return "#minecraft:enchantable/sharp_weapon";
                }
                break;
            default:
                break;
        }
        return GENERATED_TAG_PREFIX + GENERATED_TAG_PATH_PREFIX + hex2(mask);
    }

    /**
     * Returns the data-pack resource path ({@code data/marrow/tags/item/enchantable/mask_XX.json})
     * when {@link #supportedItemsTag(int, int)} requires a generated exact-union tag, or
     * {@link Optional#empty()} when a vanilla tag matches directly.
     */
    public static Optional<String> supportedItemsTagResourcePath(int targetMask, int mcVersion) {
        String tag = supportedItemsTag(targetMask, mcVersion);
        if (!tag.startsWith(GENERATED_TAG_PREFIX)) {
            return Optional.empty();
        }
        return Optional.of("data/marrow/tags/item/" + tag.substring(GENERATED_TAG_PREFIX.length()) + ".json");
    }

    /**
     * Synthesizes the JSON payload for a generated {@code #marrow:enchantable/mask_XX} item tag
     * containing the exact union of tool classes in {@code targetMask}, or {@link Optional#empty()}
     * when {@link #supportedItemsTag(int, int)} resolves to a vanilla tag.
     */
    public static Optional<String> synthesizeSupportedItemsTagJson(int targetMask, int mcVersion) {
        String tag = supportedItemsTag(targetMask, mcVersion);
        if (!tag.startsWith(GENERATED_TAG_PREFIX)) {
            return Optional.empty();
        }
        int mask = targetMask & ALL_TOOL_MASK;
        List<String> values = new ArrayList<String>(6);
        if ((mask & TOOL_PICKAXE) != 0) {
            values.add("#minecraft:pickaxes");
        }
        if ((mask & TOOL_AXE) != 0) {
            values.add("#minecraft:axes");
        }
        if ((mask & TOOL_SHOVEL) != 0) {
            values.add("#minecraft:shovels");
        }
        if ((mask & TOOL_HOE) != 0) {
            values.add("#minecraft:hoes");
        }
        if ((mask & TOOL_SHEARS) != 0) {
            values.add("minecraft:shears");
        }
        if ((mask & TOOL_SWORD) != 0) {
            values.add("#minecraft:swords");
        }
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\n");
        sb.append("  \"replace\": false,\n");
        sb.append("  \"values\": [\n");
        for (int i = 0; i < values.size(); i++) {
            sb.append("    ");
            appendJsonString(sb, values.get(i));
            if (i + 1 < values.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return Optional.of(sb.toString());
    }

    /**
     * Synthesizes all deduplicated {@code data/marrow/tags/item/enchantable/mask_XX.json} entries
     * needed by {@code defs} for {@code mcVersion}.
     */
    public static Map<String, String> synthesizeSupportedItemsTags(List<EnchantmentDef> defs, int mcVersion) {
        requireModernMcCode(mcVersion);
        if (defs == null || defs.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (int i = 0; i < defs.size(); i++) {
            EnchantmentDef def = defs.get(i);
            if (def == null) {
                continue;
            }
            Optional<String> path = supportedItemsTagResourcePath(def.targetMask, mcVersion);
            if (path.isPresent() && !out.containsKey(path.get())) {
                Optional<String> json = synthesizeSupportedItemsTagJson(def.targetMask, mcVersion);
                if (json.isPresent()) {
                    out.put(path.get(), json.get());
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Validates a {@code ns:path} enchantment identifier and returns its pack path
     * {@code data/<ns>/enchantment/<path>.json}.
     */
    public static String enchantmentResourcePath(String id) {
        if (id == null) {
            throw new IllegalArgumentException("enchantment id must not be null");
        }
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1 || id.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("invalid enchantment resource id: " + id);
        }
        String ns = id.substring(0, colon);
        String path = id.substring(colon + 1);
        for (int i = 0; i < ns.length(); i++) {
            char c = ns.charAt(i);
            if (!isNamespaceChar(c)) {
                throw new IllegalArgumentException("invalid enchantment namespace: " + ns);
            }
        }
        if (path.startsWith("/") || path.endsWith("/") || path.contains("//")) {
            throw new IllegalArgumentException("invalid enchantment path: " + path);
        }
        int segStart = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/') {
                String seg = path.substring(segStart, i);
                if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                    throw new IllegalArgumentException("invalid enchantment path segment: " + path);
                }
                segStart = i + 1;
            } else if (!isPathChar(path.charAt(i))) {
                throw new IllegalArgumentException("invalid enchantment path: " + path);
            }
        }
        return "data/" + ns + "/enchantment/" + path + ".json";
    }

    /** Parses {@code TBL_ENTITY} (table 4, stride 56) from an {@code MCNT} v1 image. */
    public static EntityDef[] parseEntities(byte[] mcntRaw) {
        return parseEntities(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_ENTITY} (table 4, stride 56) from an {@code MCNT} v1 image, assigning
     * sequential {@link EntityDef#defId} values starting at {@code baseDefIndex}.
     */
    public static EntityDef[] parseEntities(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_ENTITY, STRIDE_ENTITY, "TBL_ENTITY", baseDefIndex);
        EntityDef[] out = new EntityDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_ENTITY;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 8),
                    le32(mcntRaw, at + 12));
            out[i] = decodeEntityRecord(mcntRaw, at, baseDefIndex + i, id);
        }
        int headerFlags = le32(mcntRaw, 8);
        if ((headerFlags & MCNT_FLAG_ENTITY_SEATS) != 0) {
            applyEntitySeatsTable(mcntRaw, out);
        }
        EntityBase.applyFromMcnt(mcntRaw, out);
        return out;
    }

    private static void applyEntitySeatsTable(byte[] raw, EntityDef[] entities) {
        long total = le64(raw, 16);
        int dirExtOff = MCNT_HEADER_BYTES + TBL_ENTITY * MCNT_DIR_ENTRY_BYTES + 12;
        long extOff = Integer.toUnsignedLong(le32(raw, dirExtOff));
        if (extOff < MCNT_HEADER_AND_DIR_BYTES || (extOff & 7L) != 0L
                || extOff > total || MSET_HEADER_BYTES > total - extOff) {
            throw new IllegalArgumentException("invalid MCNT: MSET header out of bounds or unaligned");
        }
        int base = (int) extOff;
        if (le32(raw, base) != MSET_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad MSET magic");
        }
        long entryCount = Integer.toUnsignedLong(le32(raw, base + 4));
        int stride = le32(raw, base + 8);
        long seatCount = Integer.toUnsignedLong(le32(raw, base + 12));
        if (stride != STRIDE_MSET_ENTRY) {
            throw new IllegalArgumentException("invalid MCNT: bad MSET entry stride " + stride);
        }
        if (entryCount > entities.length || seatCount > MSET_MAX_TOTAL_SEATS) {
            throw new IllegalArgumentException("invalid MCNT: MSET count out of bounds");
        }
        long msetLen = MSET_HEADER_BYTES + entryCount * STRIDE_MSET_ENTRY + seatCount * STRIDE_MSET_SEAT;
        if (msetLen > total - extOff) {
            throw new IllegalArgumentException("invalid MCNT: MSET body out of bounds");
        }
        int entriesOff = base + MSET_HEADER_BYTES;
        int poolOff = entriesOff + (int) (entryCount * STRIDE_MSET_ENTRY);
        int prevEnt = -1;
        long nextSeat = 0L;
        for (int i = 0; i < (int) entryCount; i++) {
            int rec = entriesOff + i * STRIDE_MSET_ENTRY;
            long entIdxL = Integer.toUnsignedLong(le32(raw, rec));
            if (entIdxL >= entities.length || (int) entIdxL <= prevEnt) {
                throw new IllegalArgumentException("invalid MCNT: MSET entity index not strictly ascending");
            }
            int entIdx = (int) entIdxL;
            int sStart = le16u(raw, rec + 4);
            int sCnt = raw[rec + 6] & 0xFF;
            int sFlags = raw[rec + 7] & 0xFF;
            if (sCnt > MAX_ENTITY_SEATS || (sFlags & ~MSET_FLAG_NO_SNEAK_DISMOUNT) != 0) {
                throw new IllegalArgumentException("invalid MCNT: MSET seat count or reserved flags");
            }
            long expectedStart = sCnt == 0 ? 0L : nextSeat;
            if (sStart != expectedStart || sCnt > seatCount - nextSeat) {
                throw new IllegalArgumentException("invalid MCNT: MSET seat pool span not contiguous");
            }
            List<EntitySeat> seats;
            if (sCnt == 0) {
                seats = List.of();
            } else {
                EntitySeat[] arr = new EntitySeat[sCnt];
                for (int si = 0; si < sCnt; si++) {
                    int at = poolOff + (sStart + si) * STRIDE_MSET_SEAT;
                    float sx = Float.intBitsToFloat(le32(raw, at));
                    float sy = Float.intBitsToFloat(le32(raw, at + 4));
                    float sz = Float.intBitsToFloat(le32(raw, at + 8));
                    arr[si] = new EntitySeat(sx, sy, sz);
                }
                seats = List.of(arr);
            }
            EntityDef prev = entities[entIdx];
            boolean noSneak = prev.noSneakDismount || (sFlags & MSET_FLAG_NO_SNEAK_DISMOUNT) != 0;
            entities[entIdx] = prev.withSeats(seats, noSneak);
            nextSeat += sCnt;
            prevEnt = entIdx;
        }
        if (nextSeat != seatCount) {
            throw new IllegalArgumentException("invalid MCNT: MSET trailing unused seats");
        }
    }

    /** Decodes one 56-byte {@code EntityDef} record with strict bounds and finite float checks. */
    public static EntityDef decodeEntityRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE_ENTITY || offset > raw.length - STRIDE_ENTITY) {
            throw new IllegalArgumentException("EntityDef buffer out of bounds");
        }
        return new EntityDef(
                defId,
                id,
                le64(raw, offset),
                le32(raw, offset + 8),
                le32(raw, offset + 12),
                Float.intBitsToFloat(le32(raw, offset + 16)),
                Float.intBitsToFloat(le32(raw, offset + 20)),
                Float.intBitsToFloat(le32(raw, offset + 24)),
                Float.intBitsToFloat(le32(raw, offset + 28)),
                Float.intBitsToFloat(le32(raw, offset + 32)),
                Float.intBitsToFloat(le32(raw, offset + 36)),
                Float.intBitsToFloat(le32(raw, offset + 40)),
                le16u(raw, offset + 44),
                raw[offset + 46] & 0xFF,
                raw[offset + 47] & 0xFF,
                le32(raw, offset + 48),
                le32(raw, offset + 52));
    }

    /** Parses {@code TBL_ENCHANTMENT} (table 5, stride 40) from an {@code MCNT} v1 image. */
    public static EnchantmentDef[] parseEnchantments(byte[] mcntRaw) {
        return parseEnchantments(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_ENCHANTMENT} (table 5, stride 40) from an {@code MCNT} v1 image, assigning
     * sequential {@link EnchantmentDef#defId} values starting at {@code baseDefIndex}.
     */
    public static EnchantmentDef[] parseEnchantments(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_ENCHANTMENT, STRIDE_ENCHANTMENT, "TBL_ENCHANTMENT", baseDefIndex);
        EnchantmentDef[] out = new EnchantmentDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_ENCHANTMENT;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 8),
                    le32(mcntRaw, at + 12));
            out[i] = decodeEnchantmentRecord(mcntRaw, at, baseDefIndex + i, id);
        }
        return out;
    }

    /** Decodes one 40-byte {@code EnchantmentDef} record with strict bounds checks. */
    public static EnchantmentDef decodeEnchantmentRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE_ENCHANTMENT
                || offset > raw.length - STRIDE_ENCHANTMENT) {
            throw new IllegalArgumentException("EnchantmentDef buffer out of bounds");
        }
        return new EnchantmentDef(
                defId,
                id,
                le64(raw, offset),
                le32(raw, offset + 8),
                le32(raw, offset + 12),
                raw[offset + 16] & 0xFF,
                raw[offset + 17] & 0xFF,
                le16u(raw, offset + 18),
                le16u(raw, offset + 20),
                le16u(raw, offset + 22),
                le16u(raw, offset + 24),
                le16u(raw, offset + 26),
                le16u(raw, offset + 28),
                le16u(raw, offset + 30),
                le32(raw, offset + 32),
                le32(raw, offset + 36));
    }

    /** Parses {@code TBL_EFFECT} (table 6, stride 32) from an {@code MCNT} v1 image. */
    public static EffectDef[] parseEffects(byte[] mcntRaw) {
        return parseEffects(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_EFFECT} (table 6, stride 32) from an {@code MCNT} v1 image, assigning
     * sequential {@link EffectDef#defId} values starting at {@code baseDefIndex}.
     */
    public static EffectDef[] parseEffects(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_EFFECT, STRIDE_EFFECT, "TBL_EFFECT", baseDefIndex);
        EffectDef[] out = new EffectDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_EFFECT;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, le32(mcntRaw, at + 8),
                    le32(mcntRaw, at + 12));
            out[i] = decodeEffectRecord(mcntRaw, at, baseDefIndex + i, id);
        }
        return out;
    }

    /** Decodes one 32-byte {@code EffectDef} record with strict bounds checks. */
    public static EffectDef decodeEffectRecord(byte[] raw, int offset, int defId, String id) {
        if (raw == null || offset < 0 || raw.length < STRIDE_EFFECT || offset > raw.length - STRIDE_EFFECT) {
            throw new IllegalArgumentException("EffectDef buffer out of bounds");
        }
        return new EffectDef(
                defId,
                id,
                le64(raw, offset),
                le32(raw, offset + 8),
                le32(raw, offset + 12),
                le32(raw, offset + 16),
                raw[offset + 20] & 0xFF,
                raw[offset + 21] != 0,
                le32(raw, offset + 24),
                le32(raw, offset + 28));
    }

    /** Decoded 40-byte {@code MCNT} v1 {@code SoundDef} record ({@code TBL_SOUND = 8}). */
    public record SoundDef(
        int defId,
        String id,
        long idHash,
        String subtitle,
        float volume,
        float pitch,
        float range,
        int flags
    ) {
        public SoundDef {
            id = id == null ? "" : id;
            subtitle = subtitle == null ? "" : subtitle;
            if (!Float.isFinite(volume) || volume < 0.0f) {
                throw new IllegalArgumentException("SoundDef volume must be finite and non-negative: " + volume);
            }
            if (!Float.isFinite(pitch) || pitch < 0.0f) {
                throw new IllegalArgumentException("SoundDef pitch must be finite and non-negative: " + pitch);
            }
            if (!Float.isFinite(range) || range < 0.0f) {
                throw new IllegalArgumentException("SoundDef range must be finite and non-negative: " + range);
            }
        }

        /** Returns {@code true} when this sound declares a positive fixed attenuation range. */
        public boolean isFixedRange() {
            return (flags & SOUND_FLAG_FIXED_RANGE) != 0 && range > 0.0f;
        }
    }

    /** Decoded 32-byte {@code MCNT} v1 {@code CreativeTabDef} record ({@code TBL_CREATIVE_TAB = 12}). */
    public record CreativeTabDef(
        int defId,
        String id,
        long idHash,
        String title,
        int iconItemId,
        int sortOrder,
        int flags
    ) {
        public CreativeTabDef {
            id = id == null ? "" : id;
            title = title == null ? "" : title;
        }

        /** Returns a copy of this record with {@link #iconItemId()} set to {@code newIconItemId}. */
        public CreativeTabDef withIconItemId(int newIconItemId) {
            if (this.iconItemId == newIconItemId) {
                return this;
            }
            return new CreativeTabDef(defId, id, idHash, title, newIconItemId, sortOrder, flags);
        }
    }

    /**
     * Deterministic display ordering for mod creative tabs: grouped by {@code namespace}, then
     * ascending {@link CreativeTabDef#sortOrder()}, then full {@code id} (and {@code defId} tie-break).
     */
    public static final Comparator<CreativeTabDef> CREATIVE_TAB_ORDER = Comparator
        .comparing((CreativeTabDef td) -> namespaceOf(td.id()))
        .thenComparingInt(CreativeTabDef::sortOrder)
        .thenComparing(CreativeTabDef::id)
        .thenComparingInt(CreativeTabDef::defId);

    /** Returns the {@code namespace} prefix of a {@code namespace:path} ID, or {@code ""} if absent. */
    public static String namespaceOf(String id) {
        if (id == null) {
            return "";
        }
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "";
    }

    /** Parses {@code TBL_SOUND} (table 8, stride 40) from an {@code MCNT} v1 image. */
    public static SoundDef[] parseSounds(byte[] mcntRaw) {
        return parseSounds(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_SOUND} (table 8, stride 40) from an {@code MCNT} v1 image, assigning
     * sequential {@link SoundDef#defId()} values starting at {@code baseDefIndex}.
     */
    public static SoundDef[] parseSounds(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_SOUND, STRIDE_SOUND, "TBL_SOUND", baseDefIndex);
        SoundDef[] out = new SoundDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_SOUND;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                    le32(mcntRaw, at + 8), le32(mcntRaw, at + 12));
            String subtitle = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                    le32(mcntRaw, at + 16), le32(mcntRaw, at + 20));
            out[i] = new SoundDef(
                    baseDefIndex + i,
                    id,
                    le64(mcntRaw, at),
                    subtitle,
                    Float.intBitsToFloat(le32(mcntRaw, at + 24)),
                    Float.intBitsToFloat(le32(mcntRaw, at + 28)),
                    Float.intBitsToFloat(le32(mcntRaw, at + 32)),
                    le32(mcntRaw, at + 36));
        }
        return out;
    }

    /** Decoded 40-byte {@code MCNT} v1 {@code ParticleDef} record ({@code TBL_PARTICLE = 9}). */
    public record ParticleDef(
        int defId,
        String id,
        long idHash,
        int colorRgba,
        float size,
        float gravity,
        int lifetimeTicks,
        int texId,
        int flags
    ) {
        public ParticleDef {
            id = id == null ? "" : id;
            if (!Float.isFinite(size) || size < 0.0f) {
                throw new IllegalArgumentException("ParticleDef size must be finite and non-negative: " + size);
            }
            if (!Float.isFinite(gravity)) {
                throw new IllegalArgumentException("ParticleDef gravity must be finite: " + gravity);
            }
            if (lifetimeTicks < 0 || lifetimeTicks > 0xFFFF) {
                throw new IllegalArgumentException("ParticleDef lifetimeTicks out of u16 range: " + lifetimeTicks);
            }
        }

        /** Returns {@code true} when {@link #PART_FLAG_OVERRIDE_LIMITER} is set. */
        public boolean overrideLimiter() {
            return (flags & PART_FLAG_OVERRIDE_LIMITER) != 0;
        }
    }

    /** Parses {@code TBL_PARTICLE} (table 9, stride 40) from an {@code MCNT} v1 image. */
    public static ParticleDef[] parseParticles(byte[] mcntRaw) {
        return parseParticles(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_PARTICLE} (table 9, stride 40) from an {@code MCNT} v1 image, assigning
     * sequential {@link ParticleDef#defId()} values starting at {@code baseDefIndex}.
     */
    public static ParticleDef[] parseParticles(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_PARTICLE, STRIDE_PARTICLE, "TBL_PARTICLE", baseDefIndex);
        ParticleDef[] out = new ParticleDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_PARTICLE;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                    le32(mcntRaw, at + 8), le32(mcntRaw, at + 12));
            int lifetime = (mcntRaw[at + 28] & 0xFF) | ((mcntRaw[at + 29] & 0xFF) << 8);
            out[i] = new ParticleDef(
                    baseDefIndex + i,
                    id,
                    le64(mcntRaw, at),
                    le32(mcntRaw, at + 16),
                    Float.intBitsToFloat(le32(mcntRaw, at + 20)),
                    Float.intBitsToFloat(le32(mcntRaw, at + 24)),
                    lifetime,
                    le32(mcntRaw, at + 32),
                    le32(mcntRaw, at + 36));
        }
        return out;
    }

    /** Parses {@code TBL_CREATIVE_TAB} (table 12, stride 32) from an {@code MCNT} v1 image. */
    public static CreativeTabDef[] parseCreativeTabs(byte[] mcntRaw) {
        return parseCreativeTabs(mcntRaw, 0);
    }

    /**
     * Parses {@code TBL_CREATIVE_TAB} (table 12, stride 32) from an {@code MCNT} v1 image,
     * assigning sequential {@link CreativeTabDef#defId()} values starting at {@code baseDefIndex}.
     */
    public static CreativeTabDef[] parseCreativeTabs(byte[] mcntRaw, int baseDefIndex) {
        TableSlice slice = resolveTable(mcntRaw, TBL_CREATIVE_TAB, STRIDE_CREATIVE_TAB, "TBL_CREATIVE_TAB", baseDefIndex);
        CreativeTabDef[] out = new CreativeTabDef[slice.count];
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_CREATIVE_TAB;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                    le32(mcntRaw, at + 8), le32(mcntRaw, at + 12));
            String title = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                    le32(mcntRaw, at + 16), le32(mcntRaw, at + 20));
            out[i] = new CreativeTabDef(
                    baseDefIndex + i,
                    id,
                    le64(mcntRaw, at),
                    title,
                    le32(mcntRaw, at + 24),
                    le16u(mcntRaw, at + 28),
                    le16u(mcntRaw, at + 30));
        }
        return out;
    }


    /** Parses {@code TBL_KEYBIND} (table 13, stride 32) from an {@code MCNT} v1 image. */
    public static KeybindDef[] parseKeybinds(byte[] mcntRaw) {
        return parseKeybinds(mcntRaw, 0, null);
    }

    /**
     * Parses {@code TBL_KEYBIND} (table 13, stride 32) from an {@code MCNT} v1 image, assigning
     * sequential {@link KeybindDef#defId()} values starting at {@code baseDefIndex} and
     * deduplicating by {@code idHash} (recording keys in {@code seenHashes} before skipping empty
     * or invalid categories to match {@code rt_collect_merged_keybind_hashes_view}).
     */
    public static KeybindDef[] parseKeybinds(byte[] mcntRaw, int baseDefIndex, Set<Long> seenHashes) {
        TableSlice slice = resolveTable(mcntRaw, TBL_KEYBIND, STRIDE_KEYBIND, "TBL_KEYBIND", baseDefIndex);
        if (slice.count == 0) {
            return new KeybindDef[0];
        }
        Set<Long> seen = seenHashes != null ? seenHashes : new LinkedHashSet<>();
        List<KeybindDef> out = new ArrayList<>(slice.count);
        for (int i = 0; i < slice.count; i++) {
            int at = slice.offset + i * STRIDE_KEYBIND;
            String id = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength,
                    le32(mcntRaw, at + 8), le32(mcntRaw, at + 12));
            int colon = id.indexOf(':');
            if (colon <= 0 || colon >= id.length() - 1) {
                continue;
            }
            long recHash = le64(mcntRaw, at);
            long keyHash = recHash != 0L ? recHash : Xxh64.hash(id);
            if (!seen.add(Long.valueOf(keyHash))) {
                continue;
            }
            int catOff = le32(mcntRaw, at + 16);
            int catLen = le32(mcntRaw, at + 20);
            if (catLen <= 0) {
                continue;
            }
            String category;
            try {
                category = readUtf8Checked(mcntRaw, slice.poolOffset, slice.poolLength, catOff, catLen);
            } catch (IllegalArgumentException badCat) {
                continue;
            }
            if (category.isEmpty()) {
                continue;
            }
            int defaultKey = le16u(mcntRaw, at + 24);
            int modMask = le16u(mcntRaw, at + 26) & KEYMOD_MASK;
            int ctx = mcntRaw[at + 28] & 0xFF;
            if (ctx > KEYCTX_ANY) {
                ctx = KEYCTX_INGAME;
            }
            int keyType = mcntRaw[at + 29] & 0xFF;
            validateKeybindType(keyType, defaultKey);
            out.add(new KeybindDef(baseDefIndex + out.size(), id, keyHash, category, defaultKey, modMask, ctx, keyType));
        }
        return out.toArray(new KeybindDef[0]);
    }

    /**
     * Maps a {@code TBL_KEYBIND} {@code ns:path} ID to its vanilla {@code KeyMapping} translation
     * key {@code "key.<ns>.<path>"} (replacing {@code '/'} with {@code '.'}), or {@code ""} when invalid.
     */
    public static String keyMappingName(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        int colon = id.indexOf(':');
        if (colon <= 0 || colon >= id.length() - 1) {
            return "";
        }
        String ns = id.substring(0, colon);
        String path = id.substring(colon + 1).replace('/', '.');
        return "key." + ns + "." + path;
    }

    /**
     * Parses a {@code TBL_KEYBIND} category string into a sanitized {@code {namespace, path}} pair
     * suitable for {@code Identifier.tryBuild}, or {@code null} when empty.
     *
     * <p>Accepts {@code "key.category.<ns>.<path>"}, {@code "<ns>:<path>"}, legacy
     * {@code "key.categories.<name>"} (mapping the 8 vanilla names to {@code minecraft:<name>}),
     * and bare names.
     */
    public static String[] parseKeybindCategory(String raw, String fallbackNs) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        String fb = sanitizeIdPart(fallbackNs == null || fallbackNs.isEmpty() ? "marrow" : fallbackNs, false);
        if (fb.isEmpty()) {
            fb = "marrow";
        }
        String ns;
        String path;
        if (s.startsWith("key.category.")) {
            String rest = s.substring("key.category.".length());
            int dot = rest.indexOf('.');
            if (dot > 0 && dot < rest.length() - 1) {
                ns = rest.substring(0, dot);
                path = rest.substring(dot + 1);
            } else {
                ns = fb;
                path = rest;
            }
        } else if (s.startsWith("key.categories.")) {
            String name = s.substring("key.categories.".length());
            String lower = name.toLowerCase(Locale.ROOT);
            if (isVanillaKeyCategory(lower)) {
                ns = "minecraft";
                path = lower;
            } else {
                ns = fb;
                path = name;
            }
        } else {
            int colon = s.indexOf(':');
            if (colon > 0 && colon < s.length() - 1) {
                ns = s.substring(0, colon);
                path = s.substring(colon + 1);
            } else {
                String lower = s.toLowerCase(Locale.ROOT);
                if (isVanillaKeyCategory(lower)) {
                    ns = "minecraft";
                    path = lower;
                } else {
                    ns = fb;
                    path = s;
                }
            }
        }
        ns = sanitizeIdPart(ns, false);
        path = sanitizeIdPart(path, true);
        if (ns.isEmpty() || path.isEmpty()) {
            return null;
        }
        return new String[] { ns, path };
    }

    private static boolean isVanillaKeyCategory(String lower) {
        return switch (lower) {
            case "movement", "misc", "multiplayer", "gameplay", "inventory", "creative", "spectator", "debug" -> true;
            default -> false;
        };
    }

    private static String sanitizeIdPart(String s, boolean allowSlash) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.'
                || (allowSlash && c == '/');
            sb.append(ok ? c : '_');
        }
        return sb.toString();
    }

    /**
     * Resolves which declared {@link CreativeTabDef} owns an item with {@code itemId} and
     * {@code tabId}, or returns {@code null} when {@code tabId} is {@link #CREATIVE_TAB_UNASSIGNED},
     * {@link #CREATIVE_TAB_HIDDEN}, or does not match any declared tab.
     *
     * <p>{@code tabId} is a canonical zero-based {@link CreativeTabDef#defId()} (including
     * {@code 0} for cross-namespace items explicitly assigned to tab {@code 0}). Callers must check
     * {@code tabId == CREATIVE_TAB_HIDDEN} before routing {@code null} into
     * {@link #DEFAULT_CREATIVE_TAB_ID}.
     */
    public static CreativeTabDef resolveCreativeTab(
            String itemId, int tabId, Map<Integer, CreativeTabDef> tabsByDefId) {
        if (tabId < 0 || tabsByDefId == null || tabsByDefId.isEmpty()) {
            return null;
        }
        return tabsByDefId.get(Integer.valueOf(tabId));
    }

    /**
     * Rebases a pack-local {@code ItemDef.tab_id} into a concatenated multi-pack tab table starting
     * at {@code baseTabIndex}, preserving {@link #CREATIVE_TAB_HIDDEN} and mapping out-of-range or
     * unassigned values (including {@code 0} in a zero-tab pack) to {@link #CREATIVE_TAB_UNASSIGNED}.
     */
    public static int rebaseCreativeTabId(int tabId, int packTabCount, int baseTabIndex) {
        if (tabId == CREATIVE_TAB_HIDDEN) {
            return CREATIVE_TAB_HIDDEN;
        }
        if (tabId >= 0 && tabId < packTabCount) {
            return baseTabIndex + tabId;
        }
        return CREATIVE_TAB_UNASSIGNED;
    }

    /**
     * Rebases a pack-local {@code CreativeTabDef.icon_item_id} into a concatenated multi-pack item
     * table starting at {@code baseItemIndex}, mapping out-of-range or unset values to
     * {@link #CREATIVE_TAB_ICON_NONE}.
     */
    public static int rebaseCreativeTabIconId(int iconItemId, int packItemCount, int baseItemIndex) {
        if (iconItemId >= 0 && iconItemId < packItemCount) {
            return baseItemIndex + iconItemId;
        }
        return CREATIVE_TAB_ICON_NONE;
    }

    /**
     * Packs a creative tab {@code (rowOrdinal, column)} slot into one 64-bit key for duplicate
     * checks matching {@code CreativeModeTabs.validate()}.
     */
    public static long packCreativeTabSlot(int rowOrdinal, int column) {
        return (((long) rowOrdinal) << 32) | (column & 0xFFFFFFFFL);
    }

    /**
     * Allocates the next unoccupied {@code (rowOrdinal, column)} slot (alternating row {@code 0}
     * and row {@code 1} starting at {@link #CREATIVE_TAB_FIRST_MOD_COLUMN}), records it in
     * {@code occupied}, and returns the packed key from {@link #packCreativeTabSlot(int, int)}.
     */
    public static long allocateCreativeTabSlot(Set<Long> occupied) {
        Objects.requireNonNull(occupied, "occupied");
        for (int col = CREATIVE_TAB_FIRST_MOD_COLUMN; col < Integer.MAX_VALUE; col++) {
            for (int row = 0; row < 2; row++) {
                long packed = packCreativeTabSlot(row, col);
                if (occupied.add(Long.valueOf(packed))) {
                    return packed;
                }
            }
        }
        throw new IllegalStateException("exhausted creative tab (row, column) slots");
    }

    /** Immutable 56-byte {@code MCNT} v1 {@code EntityDef} record ({@code TBL_ENTITY = 4}). */
    public static final class EntityDef {
        public final int defId;
        public final String id;
        public final long idHash;
        public final int nameOff;
        public final int nameLen;
        public final float width;
        public final float height;
        public final float eyeHeight;
        public final float maxHp;
        public final float moveSpeed;
        public final float attackDmg;
        public final float armor;
        public final int trackingRange;
        public final int updateInterval;
        public final int spawnGroup;
        public final int flags;
        public final int modelId;
        public final List<EntitySeat> seats;
        public final boolean noSneakDismount;
        /** Optional trailing {@code MENB} v1 entity-base specification (never {@code null}). */
        public final EntityBase base;

        /** Constructs an immutable {@code EntityDef} with no declared seats. */
        public EntityDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                float width,
                float height,
                float eyeHeight,
                float maxHp,
                float moveSpeed,
                float attackDmg,
                float armor,
                int trackingRange,
                int updateInterval,
                int spawnGroup,
                int flags,
                int modelId) {
            this(defId, id, idHash, nameOff, nameLen, width, height, eyeHeight, maxHp, moveSpeed,
                    attackDmg, armor, trackingRange, updateInterval, spawnGroup, flags, modelId,
                    List.of(), (flags & ENT_NO_SNEAK_DISMOUNT) != 0);
        }

        /** Constructs an immutable {@code EntityDef} with optional declared seats and dismount policy. */
        public EntityDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                float width,
                float height,
                float eyeHeight,
                float maxHp,
                float moveSpeed,
                float attackDmg,
                float armor,
                int trackingRange,
                int updateInterval,
                int spawnGroup,
                int flags,
                int modelId,
                List<EntitySeat> seats,
                boolean noSneakDismount) {
            this(defId, id, idHash, nameOff, nameLen, width, height, eyeHeight, maxHp, moveSpeed,
                    attackDmg, armor, trackingRange, updateInterval, spawnGroup, flags, modelId,
                    seats, noSneakDismount, EntityBase.NONE);
        }

        /** Constructs an immutable {@code EntityDef} with optional seats and {@code MENB} entity base. */
        public EntityDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                float width,
                float height,
                float eyeHeight,
                float maxHp,
                float moveSpeed,
                float attackDmg,
                float armor,
                int trackingRange,
                int updateInterval,
                int spawnGroup,
                int flags,
                int modelId,
                List<EntitySeat> seats,
                boolean noSneakDismount,
                EntityBase base) {
            this.defId = defId;
            this.id = id == null ? "" : id;
            this.idHash = idHash;
            this.nameOff = nameOff;
            this.nameLen = nameLen;
            this.width = requireFiniteNonNeg(width, "width");
            this.height = requireFiniteNonNeg(height, "height");
            this.eyeHeight = requireFiniteNonNeg(eyeHeight, "eyeHeight");
            this.maxHp = requireFiniteNonNeg(maxHp, "maxHp");
            this.moveSpeed = requireFiniteNonNeg(moveSpeed, "moveSpeed");
            this.attackDmg = requireFiniteNonNeg(attackDmg, "attackDmg");
            this.armor = requireFiniteNonNeg(armor, "armor");
            this.trackingRange = trackingRange & 0xFFFF;
            this.updateInterval = updateInterval & 0xFF;
            this.spawnGroup = spawnGroup & 0xFF;
            this.flags = flags;
            this.modelId = modelId;
            List<EntitySeat> copy = seats == null ? List.of() : List.copyOf(seats);
            if (copy.size() > MAX_ENTITY_SEATS) {
                throw new IllegalArgumentException("EntityDef exceeds MAX_ENTITY_SEATS: " + copy.size());
            }
            this.seats = copy;
            this.noSneakDismount = noSneakDismount || (flags & ENT_NO_SNEAK_DISMOUNT) != 0;
            this.base = base == null ? EntityBase.NONE : base;
        }

        /** Returns a copy of this {@code EntityDef} with {@code seats} and {@code noSneakDismount} attached. */
        public EntityDef withSeats(List<EntitySeat> newSeats, boolean newNoSneakDismount) {
            return new EntityDef(
                    defId, id, idHash, nameOff, nameLen, width, height, eyeHeight, maxHp, moveSpeed,
                    attackDmg, armor, trackingRange, updateInterval, spawnGroup, flags, modelId,
                    newSeats, newNoSneakDismount, base);
        }

        /** Returns a copy of this {@code EntityDef} with {@code newBase} attached. */
        public EntityDef withBase(EntityBase newBase) {
            EntityBase b = newBase == null ? EntityBase.NONE : newBase;
            return this.base == b ? this : new EntityDef(
                    defId, id, idHash, nameOff, nameLen, width, height, eyeHeight, maxHp, moveSpeed,
                    attackDmg, armor, trackingRange, updateInterval, spawnGroup, flags, modelId,
                    seats, noSneakDismount, b);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EntityDef)) {
                return false;
            }
            EntityDef o = (EntityDef) obj;
            return defId == o.defId
                    && id.equals(o.id)
                    && idHash == o.idHash
                    && nameOff == o.nameOff
                    && nameLen == o.nameLen
                    && Float.floatToRawIntBits(width) == Float.floatToRawIntBits(o.width)
                    && Float.floatToRawIntBits(height) == Float.floatToRawIntBits(o.height)
                    && Float.floatToRawIntBits(eyeHeight) == Float.floatToRawIntBits(o.eyeHeight)
                    && Float.floatToRawIntBits(maxHp) == Float.floatToRawIntBits(o.maxHp)
                    && Float.floatToRawIntBits(moveSpeed) == Float.floatToRawIntBits(o.moveSpeed)
                    && Float.floatToRawIntBits(attackDmg) == Float.floatToRawIntBits(o.attackDmg)
                    && Float.floatToRawIntBits(armor) == Float.floatToRawIntBits(o.armor)
                    && trackingRange == o.trackingRange
                    && updateInterval == o.updateInterval
                    && spawnGroup == o.spawnGroup
                    && flags == o.flags
                    && modelId == o.modelId
                    && seats.equals(o.seats)
                    && noSneakDismount == o.noSneakDismount;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(defId), id, Long.valueOf(idHash),
                    Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                    Integer.valueOf(Float.floatToRawIntBits(width)),
                    Integer.valueOf(Float.floatToRawIntBits(height)),
                    Integer.valueOf(Float.floatToRawIntBits(eyeHeight)),
                    Integer.valueOf(Float.floatToRawIntBits(maxHp)),
                    Integer.valueOf(Float.floatToRawIntBits(moveSpeed)),
                    Integer.valueOf(Float.floatToRawIntBits(attackDmg)),
                    Integer.valueOf(Float.floatToRawIntBits(armor)),
                    Integer.valueOf(trackingRange), Integer.valueOf(updateInterval),
                    Integer.valueOf(spawnGroup), Integer.valueOf(flags), Integer.valueOf(modelId),
                    seats, Boolean.valueOf(noSneakDismount));
        }

        @Override
        public String toString() {
            return "EntityDef(defId=" + defId + ", id=" + id + ", size=" + width + "x" + height
                    + ", hp=" + maxHp + ", group=" + spawnGroup + ")";
        }
    }

    /** Immutable 40-byte {@code MCNT} v1 {@code EnchantmentDef} record ({@code TBL_ENCHANTMENT = 5}). */
    public static final class EnchantmentDef {
        public final int defId;
        public final String id;
        public final long idHash;
        public final int nameOff;
        public final int nameLen;
        public final int minLevel;
        public final int maxLevel;
        public final int weight;
        public final int minCostBase;
        public final int minCostPerLvl;
        public final int maxCostBase;
        public final int maxCostPerLvl;
        public final int anvilCost;
        public final int targetMask;
        public final int flags;
        public final int exclusiveGroup;

        /** Constructs an immutable {@code EnchantmentDef}. */
        public EnchantmentDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                int minLevel,
                int maxLevel,
                int weight,
                int minCostBase,
                int minCostPerLvl,
                int maxCostBase,
                int maxCostPerLvl,
                int anvilCost,
                int targetMask,
                int flags,
                int exclusiveGroup) {
            this.defId = defId;
            this.id = id == null ? "" : id;
            this.idHash = idHash;
            this.nameOff = nameOff;
            this.nameLen = nameLen;
            this.minLevel = minLevel & 0xFF;
            this.maxLevel = maxLevel & 0xFF;
            this.weight = weight & 0xFFFF;
            this.minCostBase = minCostBase & 0xFFFF;
            this.minCostPerLvl = minCostPerLvl & 0xFFFF;
            this.maxCostBase = maxCostBase & 0xFFFF;
            this.maxCostPerLvl = maxCostPerLvl & 0xFFFF;
            this.anvilCost = anvilCost & 0xFFFF;
            this.targetMask = targetMask & 0xFFFF;
            this.flags = flags;
            this.exclusiveGroup = exclusiveGroup;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EnchantmentDef)) {
                return false;
            }
            EnchantmentDef o = (EnchantmentDef) obj;
            return defId == o.defId
                    && id.equals(o.id)
                    && idHash == o.idHash
                    && nameOff == o.nameOff
                    && nameLen == o.nameLen
                    && minLevel == o.minLevel
                    && maxLevel == o.maxLevel
                    && weight == o.weight
                    && minCostBase == o.minCostBase
                    && minCostPerLvl == o.minCostPerLvl
                    && maxCostBase == o.maxCostBase
                    && maxCostPerLvl == o.maxCostPerLvl
                    && anvilCost == o.anvilCost
                    && targetMask == o.targetMask
                    && flags == o.flags
                    && exclusiveGroup == o.exclusiveGroup;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(defId), id, Long.valueOf(idHash),
                    Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                    Integer.valueOf(minLevel), Integer.valueOf(maxLevel),
                    Integer.valueOf(weight), Integer.valueOf(minCostBase),
                    Integer.valueOf(minCostPerLvl), Integer.valueOf(maxCostBase),
                    Integer.valueOf(maxCostPerLvl), Integer.valueOf(anvilCost),
                    Integer.valueOf(targetMask), Integer.valueOf(flags),
                    Integer.valueOf(exclusiveGroup));
        }

        @Override
        public String toString() {
            return "EnchantmentDef(defId=" + defId + ", id=" + id + ", levels=" + minLevel + ".."
                    + maxLevel + ", weight=" + weight + ", mask=0x" + Integer.toHexString(targetMask) + ")";
        }
    }

    /** Immutable 32-byte {@code MCNT} v1 {@code EffectDef} record ({@code TBL_EFFECT = 6}). */
    public static final class EffectDef {
        public final int defId;
        public final String id;
        public final long idHash;
        public final int nameOff;
        public final int nameLen;
        public final int colorRgba;
        public final int category;
        public final boolean isInstant;
        public final int tickInterval;
        public final int flags;

        /** Constructs an immutable {@code EffectDef}. */
        public EffectDef(
                int defId,
                String id,
                long idHash,
                int nameOff,
                int nameLen,
                int colorRgba,
                int category,
                boolean isInstant,
                int tickInterval,
                int flags) {
            this.defId = defId;
            this.id = id == null ? "" : id;
            this.idHash = idHash;
            this.nameOff = nameOff;
            this.nameLen = nameLen;
            this.colorRgba = colorRgba;
            this.category = category & 0xFF;
            this.isInstant = isInstant;
            this.tickInterval = tickInterval;
            this.flags = flags;
        }

        /** Returns the 24-bit RGB color ({@code colorRgba >>> 8}) expected by Minecraft. */
        public int colorRgb() {
            return colorRgba >>> 8;
        }

        /** Returns {@code true} when {@link #category} is {@link #EFF_HARMFUL}. */
        public boolean isHarmful() {
            return category == EFF_HARMFUL;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EffectDef)) {
                return false;
            }
            EffectDef o = (EffectDef) obj;
            return defId == o.defId
                    && id.equals(o.id)
                    && idHash == o.idHash
                    && nameOff == o.nameOff
                    && nameLen == o.nameLen
                    && colorRgba == o.colorRgba
                    && category == o.category
                    && isInstant == o.isInstant
                    && tickInterval == o.tickInterval
                    && flags == o.flags;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(defId), id, Long.valueOf(idHash),
                    Integer.valueOf(nameOff), Integer.valueOf(nameLen),
                    Integer.valueOf(colorRgba), Integer.valueOf(category),
                    Boolean.valueOf(isInstant), Integer.valueOf(tickInterval),
                    Integer.valueOf(flags));
        }

        @Override
        public String toString() {
            return "EffectDef(defId=" + defId + ", id=" + id + ", color=0x"
                    + Integer.toHexString(colorRgba) + ", cat=" + category + ", instant=" + isInstant + ")";
        }
    }

    private static final class TableSlice {
        final int offset;
        final int count;
        final int poolOffset;
        final int poolLength;

        TableSlice(int offset, int count, int poolOffset, int poolLength) {
            this.offset = offset;
            this.count = count;
            this.poolOffset = poolOffset;
            this.poolLength = poolLength;
        }
    }

    private static TableSlice resolveTable(
            byte[] raw, int tableIdx, int expectedStride, String tableName, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("invalid MCNT: negative baseDefIndex " + baseDefIndex);
        }
        if (raw == null || raw.length < MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("invalid MCNT: truncated header");
        }
        if (le32(raw, 0) != MCNT_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad magic");
        }
        if (le32(raw, 4) != MCNT_VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported version");
        }
        if (le32(raw, 12) != MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("invalid MCNT: bad table count");
        }
        long total = le64(raw, 16);
        if (total < MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            throw new IllegalArgumentException("invalid MCNT: bad total length");
        }
        long poolOff = Integer.toUnsignedLong(le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(le32(raw, 28));
        checkRange(poolOff, poolLen, total, "string pool");

        int dirBase = MCNT_HEADER_BYTES + tableIdx * MCNT_DIR_ENTRY_BYTES;
        long off = Integer.toUnsignedLong(le32(raw, dirBase));
        long cnt = Integer.toUnsignedLong(le32(raw, dirBase + 4));
        int stride = le32(raw, dirBase + 8);
        if (stride != expectedStride) {
            throw new IllegalArgumentException("invalid MCNT: bad " + tableName + " stride " + stride);
        }
        if (cnt > MAX_RECORDS) {
            throw new IllegalArgumentException("invalid MCNT: " + tableName + " too large " + cnt);
        }
        if ((long) baseDefIndex + cnt > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "invalid MCNT: defId overflow for baseDefIndex=" + baseDefIndex + " count=" + cnt);
        }
        if (cnt > total / expectedStride) {
            throw new IllegalArgumentException("invalid MCNT: " + tableName + " size overflow");
        }
        checkRange(off, cnt * expectedStride, total, tableName);
        return new TableSlice((int) off, (int) cnt, (int) poolOff, (int) poolLen);
    }

    private static void validateMcCode(int mcCode) {
        if (mcCode != HostAbi.MC_1_7_10
            && mcCode != HostAbi.MC_1_21_1
            && mcCode != HostAbi.MC_26_1_2
            && mcCode != HostAbi.MC_26_4_1) {
            throw new IllegalArgumentException("unsupported Minecraft version code: " + mcCode);
        }
    }

    private static void requireModernMcCode(int mcCode) {
        if (mcCode != HostAbi.MC_1_21_1 && mcCode < HostAbi.MC_26_1_2) {
            throw new IllegalArgumentException(
                    "expected modern Minecraft version (1.21.1 or 26.1.2), got: " + mcCode);
        }
    }


    private static boolean isPathChar(char c) {
        return isNamespaceChar(c);
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        sb.append("\\u")
                                .append(HEX[(c >>> 12) & 0xF])
                                .append(HEX[(c >>> 8) & 0xF])
                                .append(HEX[(c >>> 4) & 0xF])
                                .append(HEX[c & 0xF]);
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    private static void checkRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException("invalid MCNT: " + name + " out of bounds");
        }
    }

    private static String readUtf8Checked(byte[] buf, int poolOff, int poolLen, int off, int len) {
        if (len == 0) {
            return "";
        }
        long o = Integer.toUnsignedLong(off);
        long l = Integer.toUnsignedLong(len);
        if (o > poolLen || l > poolLen - o) {
            throw new IllegalArgumentException("invalid MCNT: string pool slice out of bounds");
        }
        int start = poolOff + (int) o;
        int n = (int) l;
        if (!isValidUtf8(buf, start, n)) {
            throw new IllegalArgumentException("invalid MCNT: invalid UTF-8 in string pool");
        }
        return new String(buf, start, n, StandardCharsets.UTF_8);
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
                if (b1 < 0xA0 || b1 > 0xBF || (buf[i + 2] & 0xC0) != 0x80) {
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
                if (b1 < 0x80 || b1 > 0x9F || (buf[i + 2] & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xF0) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x90 || b1 > 0xBF || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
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
                if (b1 < 0x80 || b1 > 0x8F || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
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
}
