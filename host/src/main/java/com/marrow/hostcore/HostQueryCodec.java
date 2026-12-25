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
