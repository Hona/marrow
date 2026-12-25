package com.marrow.hostcore;

/**
 * Shared opcode and wire-limit constants for the synchronous, bounded host-query FFM upcall
 * registered via host-only {@value #CTL_HOST_QUERY_FN}.
 *
 * <p>Signature: {@code long query(int op, long inPtr, int inLen, long outPtr, int outCap)}.
 * Handlers run on the calling JVM thread inside a non-critical {@code marrow_dispatch} downcall,
 * must never throw past the FFM boundary, and must never re-enter {@code marrow_dispatch} or
 * {@code marrow_set_config}.
 */
public final class HostQueryCodec {
    /** Host-only {@code marrow_set_config} control key carrying the 8-byte LE upcall stub address (empty clears). */
    public static final String CTL_HOST_QUERY_FN = "marrow.ctl.host_query_fn";
    /** Host-only {@code marrow_set_config} control key clearing the native {@code MCP1} delta cache (8-byte LE epoch or empty). */
    public static final String CTL_COMPONENT_RESET = "marrow.ctl.component_reset";
    /** Host-only {@code marrow_set_config} control key publishing the monotonic datapack revision (8-byte LE). */
    public static final String CTL_DATA_REVISION = "marrow.ctl.data_revision";

    /** Hard upper bound on any single upcall input or output buffer ({@code 16 MiB}). */
    public static final int MAX_BUFFER_BYTES = 16 * 1024 * 1024;
    /** Maximum canonical {@code MCP1} byte length accepted by {@link #OP_COMPONENT_INTERN_CLIENT} ({@code 256 KiB}). */
    public static final int CLIENT_INTERN_MAX_BYTES = 262_144;
    /** Maximum container/bundle nesting depth accepted for export, client intern, merge, and child-slot interning. */
    public static final int MAX_CONTAINER_DEPTH = 8;
    /** Maximum total nested item stacks visited during container-depth validation. */
    public static final int MAX_CONTAINER_TOTAL_ITEMS = 1024;
    /** Maximum non-empty container/bundle slots returned by {@link #OP_ITEM_CONTAINER_SLOTS}. */
    public static final int MAX_CONTAINER_SLOTS = 256;
    /** Maximum UTF-8 bytes returned by {@link #OP_ITEM_CONTAINER_LOOT_TABLE}. */
    public static final int MAX_LOOT_TABLE_BYTES = 256;
    /** Maximum {@code ItemConsumeEffect} entries returned by {@link #OP_ITEM_CONSUME_EFFECTS}. */
    public static final int MAX_CONSUME_EFFECTS = 32;
    /** Sentinel slot passed to {@link #OP_MENU_ITEM_META} for the cursor-carried stack. */
    public static final int MENU_SLOT_CARRIED = 0xFFFF_FFFE;

    /** {@link #OP_COMPONENT_READ} flag bit 0: strip {@code SeededContainerLoot.seed} recursively and enforce depth cap. */
    public static final int COMPONENT_READ_FLAG_REDACT_LOOT_SEED = 1 << 0;
    /** Return/status code: absent, unknown, invalid, or denied. */
    public static final long ERR_NOT_FOUND = -1L;
    /** Return/status code: exceeds size or container-nesting-depth limit. */
    public static final long ERR_OVERSIZED = -2L;

    /** Read canonical {@code MCP1} or single component payload (chunked, 20-byte response header). */
    public static final int OP_COMPONENT_READ = 1;
    /** Read 24-byte {@code ItemContainerInfo} for {@code meta_id}. */
    public static final int OP_ITEM_CONTAINER_INFO = 2;
    /** Read paginated 32-byte {@code ContainerSlot} entries for {@code meta_id} (8-byte header). */
    public static final int OP_ITEM_CONTAINER_SLOTS = 3;
    /** Read UTF-8 {@code SeededContainerLoot.lootTable().identifier()} for {@code meta_id} (never seed). */
    public static final int OP_ITEM_CONTAINER_LOOT_TABLE = 4;
    /** Read 32-byte {@code ItemFoodInfo} for {@code (item_hash, meta_id)}. */
    public static final int OP_ITEM_FOOD = 5;
    /** Read 24-byte {@code ItemConsumeEffect} entries for {@code (item_hash, meta_id)} (4-byte count header). */
    public static final int OP_ITEM_CONSUME_EFFECTS = 6;
    /** Read 36-byte {@code ItemDetails} summary for {@code (item_hash, meta_id)}. */
    public static final int OP_ITEM_DETAILS_FOR = 7;
    /** Read 12-byte {@code ItemEnchantment} entries for {@code (item_hash, meta_id)} (4-byte count header). */
    public static final int OP_ITEM_ENCHANTMENTS_FOR = 8;
    /** Read UTF-8 {@code ITEM_TEXT_*} field for {@code (item_hash, meta_id)} (8-byte header). */
    public static final int OP_ITEM_TEXT_FOR = 9;
    /** Lazily intern and return {@code meta_id} for an open client menu slot (or {@link #MENU_SLOT_CARRIED}). */
    public static final int OP_MENU_ITEM_META = 10;
    /** Validate, redact loot seeds, and intern a client-side canonical {@code MCP1} patch. */
    public static final int OP_COMPONENT_INTERN_CLIENT = 11;
    /** Merge canonical {@code overlay_mcp1} onto {@code base_meta_id}, validate, and intern synchronously. */
    public static final int OP_COMPONENT_MERGE = 12;
    /** Atomically extract matching items from a {@code count == 1} container/bundle in a player inventory slot. */
    public static final int OP_PLAYER_SLOT_CONTAINER_EXTRACT = 13;
    /** Read active 56-byte {@code TooltipContext} during {@code HOOK_ITEM_TOOLTIP}. */
    public static final int OP_TOOLTIP_CONTEXT = 14;
    /** OR {@code TT_SUPPRESS_*} bits into the active {@code HOOK_ITEM_TOOLTIP} session. */
    public static final int OP_TOOLTIP_SUPPRESS = 15;
    /** Append a styled line to the active {@code HOOK_ITEM_TOOLTIP} session. */
    public static final int OP_TOOLTIP_ADD_LINE = 16;
    /** Add an embedded {@code ClientTooltipComponent} (or {@code (0, 0)} tracker) to the active tooltip. */
    public static final int OP_TOOLTIP_ADD_COMPONENT = 17;
    /** Set the dynamic display name override for the active {@code HOOK_ITEM_TOOLTIP} session. */
    public static final int OP_TOOLTIP_SET_NAME = 18;
    /** Read 32-byte same-frame {@code TooltipPlacement} for {@code slot_tag}. */
    public static final int OP_TOOLTIP_PLACED_RECT = 19;
    /** Lock or unlock a container slot's vanilla tooltip. */
    public static final int OP_TOOLTIP_LOCK_SLOT = 20;
    /** Query encoded vanilla tooltip lines for {@code (item_hash, meta_id)} with hook suppressed. */
    public static final int OP_ITEM_TOOLTIP_LINES = 21;
    /** Queue a one-shot vanilla item tooltip for {@code (item_hash, meta_id, count, x, y)}. */
    public static final int OP_TOOLTIP_SHOW_ITEM = 22;
    /** Read active 48-byte {@code ItemStackClickContext} during slot-stacking {@code HOOK_ITEM_ACTION}. */
    public static final int OP_ITEM_STACK_CLICK_CONTEXT = 23;
    /** Stage (32 bytes) or clear (0 bytes) {@code ItemStackClickResult} for active slot stacking. */
    public static final int OP_ITEM_STACK_CLICK_SET_RESULT = 24;
    /** List stacked {@code ResourceManager} resources matching {@code (domain, dir_prefix, suffix)} (chunked, 20-byte header). */
    public static final int OP_DATA_LIST_RESOURCES = 25;
    /** Read one stacked {@code ResourceManager} resource layer {@code (domain, id, stack_index)} (chunked, 20-byte header). */
    public static final int OP_DATA_READ_RESOURCE = 26;
    /** Read packed {@code MobCategory} + flags bytes for {@code BuiltInRegistries.ENTITY_TYPE} (4-byte total header). */
    public static final int OP_ENTITY_TYPE_CATEGORIES = 27;
    /** Maximum entries returned by {@link #OP_ENTITY_TYPE_CATEGORIES}. */
    public static final int MAX_ENTITY_TYPE_CATEGORIES = 65_536;

    /** Tooltip & slot-stacking wire sizes and limits matching {@code packages/sdk/tooltip.blood}. */
    public static final int TOOLTIP_CONTEXT_BYTES = 56;
    public static final int TOOLTIP_PLACEMENT_BYTES = 32;
    public static final int TOOLTIP_LOCK_REQ_BYTES = 20;
    public static final int TOOLTIP_SHOW_REQ_BYTES = 24;
    public static final int STACK_CLICK_CTX_BYTES = 48;
    public static final int STACK_CLICK_RESULT_BYTES = 32;
    public static final int TOOLTIP_MAX_LINES = 64;
    public static final int TOOLTIP_MAX_LINE_BYTES = 512;
    public static final int TOOLTIP_MAX_TOTAL_LINE_BYTES = 16_384;
    public static final int TOOLTIP_MAX_NAME_BYTES = 256;
    public static final int TOOLTIP_MAX_COMPONENTS = 16;
    public static final int TOOLTIP_MAX_COMP_DIM = 1024;
    public static final int TOOLTIP_MAX_COMP_CMDS = 256;
    public static final int TOOLTIP_MAX_COMP_BYTES = 16_384;
    public static final int TOOLTIP_MAX_TOTAL_COMP_BYTES = 65_536;
    public static final int TOOLTIP_MAX_ID_BYTES = 256;
    public static final int TOOLTIP_MAX_ITEM_LABEL_BYTES = 64;
    public static final int TOOLTIP_MAX_QUERY_LINES = 64;
    public static final int TOOLTIP_MAX_QUERY_BYTES = 16_384;
    public static final float TOOLTIP_TEXT_SCALE_MIN = 0.25f;
    public static final float TOOLTIP_TEXT_SCALE_MAX = 4.0f;

    public static final byte TT_KIND_LINES = 0;
    public static final byte TT_KIND_NAME = 1;
    public static final int TT_FLAG_SHIFT = 1 << 0;
    public static final int TT_FLAG_CTRL = 1 << 1;
    public static final int TT_FLAG_ALT = 1 << 2;
    public static final int TT_FLAG_ADVANCED = 1 << 3;
    public static final int TT_FLAG_CREATIVE = 1 << 4;
    public static final int TT_FLAG_HIDE_TOOLTIP = 1 << 5;
    public static final int TT_FLAG_FROM_SLOT_WIDGET = 1 << 6;
    public static final int TT_FLAG_KEYBOARD_FOCUS = 1 << 7;
    public static final int TT_FLAG_LOCKED = 1 << 8;
    public static final int TT_FLAG_SHOW_ITEM = 1 << 9;
    public static final int TT_FLAG_MASK = 0x03FF;

    public static final int TT_SUPPRESS_CONTAINER = 1 << 0;
    public static final int TT_SUPPRESS_LORE = 1 << 1;
    public static final int TT_SUPPRESS_IMAGE = 1 << 2;
    public static final int TT_SUPPRESS_ALL = 1 << 3;
    public static final int TT_SUPPRESS_CONTAINER_LOOT = 1 << 4;
    public static final int TT_SUPPRESS_MASK = 0x001F;

    public static final int TT_STYLE_BOLD = 1 << 0;
    public static final int TT_STYLE_ITALIC = 1 << 1;
    public static final int TT_STYLE_UNDERLINE = 1 << 2;
    public static final int TT_STYLE_STRIKETHROUGH = 1 << 3;
    public static final int TT_STYLE_OBFUSCATED = 1 << 4;
    public static final int TT_LINE_TRANSLATABLE = 1 << 5;
    public static final int TT_LINE_AFTER_TITLE = 1 << 6;
    public static final int TT_STYLE_MASK = 0x1F;
    public static final int TT_LINE_FLAG_MASK = 0x7F;
    public static final int TT_NAME_FLAG_MASK = 0x3F;
    public static final int TT_LINES_TRUNCATED = 1 << 0;

    public static final int TT_CMD_FILL = 1;
    public static final int TT_CMD_BLIT_TEX = 2;
    public static final int TT_CMD_BLIT_SPRITE = 3;
    public static final int TT_CMD_ITEM = 4;
    public static final int TT_CMD_TEXT = 5;
    public static final int TT_ITEM_DECORATIONS = 1 << 0;
    public static final int TT_ITEM_FLAG_MASK = 0x01;
    public static final int TT_TEXT_SHADOW = 1 << 0;
    public static final int TT_TEXT_CENTERED = 1 << 1;
    public static final int TT_TEXT_TRANSLATABLE = 1 << 2;
    public static final int TT_TEXT_FLAG_MASK = 0x07;

    public static final byte STACK_CLICK_ON_ME = 0;
    public static final byte STACK_CLICK_ON_OTHER = 1;
    public static final byte CLICK_ACTION_PRIMARY = 0;
    public static final byte CLICK_ACTION_SECONDARY = 1;
    public static final int STACK_CLICK_FLAG_ALLOW_MOD = 1 << 0;
    public static final int STACK_CLICK_FLAG_CREATIVE = 1 << 1;
    public static final int STACK_CLICK_FLAG_SELF_IN_SLOT = 1 << 2;
    public static final int STACK_CLICK_FLAG_MASK = 0x0007;

    /** Wire byte sizes matching {@code packages/sdk/item_components.blood}. */
    public static final int COMPONENT_READ_REQ_BYTES = 24;
    public static final int COMPONENT_READ_RESP_HDR_BYTES = 20;
    public static final int CONTAINER_INFO_BYTES = 24;
    public static final int CONTAINER_SLOT_BYTES = 32;
    public static final int FOOD_INFO_BYTES = 32;
    public static final int CONSUME_EFFECT_BYTES = 24;
    public static final int CONTAINER_EXTRACT_REQ_BYTES = 24;

    /** {@code ItemContainerInfo.flags} bits. */
    public static final int CI_HAS_CONTAINER = 1 << 0;
    public static final int CI_HAS_BUNDLE = 1 << 1;
    public static final int CI_HAS_LOOT_TABLE = 1 << 2;
    public static final int CI_HAS_BLOCK_ENTITY_DATA = 1 << 3;
    public static final int CI_HIDE_TOOLTIP = 1 << 4;
    public static final int CI_HAS_CUSTOM_DATA = 1 << 5;
    public static final int CI_HAS_BLOCK_ENTITY_BOOK = 1 << 6;
    public static final int CI_TRUNCATED = 1 << 7;

    /** {@code ContainerSlot.flags} bits. */
    public static final int CS_GLINT = 1 << 0;
    public static final int CS_UNBREAKABLE = 1 << 1;
    public static final int CS_HAS_CONTAINER = 1 << 2;
    public static final int CS_HAS_BUNDLE = 1 << 3;
    public static final int CS_HAS_LOOT_TABLE = 1 << 4;
    public static final int CS_HIDE_TOOLTIP = 1 << 5;
    public static final int CS_DEPTH_LIMITED = 1 << 6;

    /** {@code ItemFoodInfo.flags} bits. */
    public static final int FOOD_HAS_FOOD = 1 << 0;
    public static final int FOOD_HAS_CONSUMABLE = 1 << 1;
    public static final int FOOD_CAN_ALWAYS_EAT = 1 << 2;
    public static final int FOOD_HAS_HARMFUL_EFFECT = 1 << 3;
    public static final int FOOD_HIDE_TOOLTIP = 1 << 4;
    public static final int FOOD_EFFECTS_TRUNCATED = 1 << 5;
    public static final int FOOD_HAS_CONSUME_PARTICLES = 1 << 6;
    public static final int FOOD_HAS_OTHER_EFFECT = 1 << 7;

    /** {@code ItemConsumeEffect.category} values. */
    public static final byte EFFECT_CAT_BENEFICIAL = 0;
    public static final byte EFFECT_CAT_HARMFUL = 1;
    public static final byte EFFECT_CAT_NEUTRAL = 2;

    /** Callback implemented by the active host adapter (for example {@code Mc264ItemComponents}). */
    @FunctionalInterface
    public interface Handler {
        /**
         * Handles one synchronous host query.
         *
         * @return non-negative number of bytes written to {@code out[0..out.length)}, or a negative
         *         error code (such as {@link #ERR_NOT_FOUND} or {@link #ERR_OVERSIZED}).
         */
        long handle(int op, byte[] in, byte[] out);
    }

    private HostQueryCodec() {}
}
