package com.marrow.hostcore;

/**
 * Shared binary codec constants and {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes
 * for staged chunk decoration, batched {@code LevelChunkSection} writes, unloaded-chunk
 * column sampling, structure reference queries, least-privilege spawner entity writes,
 * and world-spawn overrides.
 */
public final class WorldGenCodec {
    private WorldGenCodec() {}

    /** Inclusive start of {@link WorldGenCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int WORLDGEN_SYNC_OP_BASE = 700;
    /** Inclusive end of {@link WorldGenCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int WORLDGEN_SYNC_OP_END = 799;

    /** Batched {@code LevelChunkSection} write during {@code HOOK_CHUNK_GEN} / {@code HOOK_CHUNK_DECORATE}. */
    public static final int SYNC_OP_WRITE_CHUNK_SECTION = 700;
    /** Batched unloaded-chunk terrain height and noise-biome sampling (read-only). */
    public static final int SYNC_OP_SAMPLE_GEN_COLUMNS = 701;
    /** {@code ChunkAccess.getAllReferences} structure ID hash query (read-only). */
    public static final int SYNC_OP_CHUNK_STRUCTURE_REFS = 702;
    /** Set global world spawn or override the active {@code .WorldSpawn} dispatch. */
    public static final int SYNC_OP_SET_WORLD_SPAWN = 703;
    /** Read a block box from the active {@code HOOK_CHUNK_DECORATE} {@code WorldGenRegion} (read-only). */
    public static final int SYNC_OP_READ_STAGED_BLOCKS = 704;
    /** Assign a {@code RandomizableContainer} loot table during {@code HOOK_CHUNK_DECORATE}. */
    public static final int SYNC_OP_STAGED_SET_LOOT_TABLE = 705;
    /** Assign a {@code SpawnerBlockEntity} entity type during {@code HOOK_CHUNK_DECORATE}. */
    public static final int SYNC_OP_SET_SPAWNER_ENTITY = 706;
    /** Set the per-block biome at {@code (dim, x, y, z)} on a loaded or promoting chunk (mutating, server-only). */
    public static final int SYNC_OP_SET_BIOME = 707;
    /** Set one plain-text line on a placed {@code SignBlockEntity} (mutating, server-only). */
    public static final int SYNC_OP_SET_SIGN_TEXT = 708;
    /** Non-blocking query for loaded structure starts whose box (or piece) contains {@code (dim, x, y, z)} (read-only, server-only). */
    public static final int SYNC_OP_STRUCTURES_AT = 709;

    /** Returns {@code true} when {@code op} belongs to {@link WorldGenCodec}. */
    public static boolean isWorldGenSyncOp(int op) {
        return op >= WORLDGEN_SYNC_OP_BASE && op <= WORLDGEN_SYNC_OP_END;
    }

    // --- Chunk-generation stage ordinals (EventContext.flags & 0xFF) ---
    public static final int CHUNK_STAGE_FULL = 0;
    public static final int CHUNK_STAGE_RAW_GEN = 1;
    public static final int CHUNK_STAGE_TOP_LAYER = 2;

    // --- write_chunk_sections ---
    public static final int CHUNK_SECTION_VOL = 4096;
    public static final int CHUNK_SECTION_UNCHANGED = 0xFFFF;
    public static final int CHUNK_SECTION_MAX_PALETTE = 4096;
    public static final int WRITE_CHUNK_SECTION_HDR_BYTES = 24;
    public static final int WRITE_CHUNK_SECTION_INDICES_BYTES = CHUNK_SECTION_VOL * 2;
    public static final int SEC_FLAG_SYNC_POI = 1 << 0;
    public static final int SEC_FLAG_PRIME_HEIGHTMAPS_NOW = 1 << 1;
    public static final int SEC_FLAGS_MASK = SEC_FLAG_SYNC_POI | SEC_FLAG_PRIME_HEIGHTMAPS_NOW;

    // --- sample_gen_columns ---
    public static final int HEIGHTMAP_WORLD_SURFACE = 0;
    public static final int HEIGHTMAP_OCEAN_FLOOR = 1;
    public static final int HEIGHTMAP_MOTION_BLOCKING = 2;
    public static final int HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES = 3;
    public static final int HEIGHTMAP_WORLD_SURFACE_WG = 4;
    public static final int HEIGHTMAP_OCEAN_FLOOR_WG = 5;
    public static final int GEN_HEIGHTMAP_MAX = HEIGHTMAP_OCEAN_FLOOR_WG;

    public static final int GEN_SAMPLE_FLAG_SKIP_HEIGHT = 1 << 0;
    public static final int GEN_SAMPLE_FLAG_SKIP_BIOME = 1 << 1;
    public static final int GEN_SAMPLE_FLAG_OCCUPIED = 1 << 2;
    public static final int GEN_SAMPLE_FLAGS_MASK =
        GEN_SAMPLE_FLAG_SKIP_HEIGHT | GEN_SAMPLE_FLAG_SKIP_BIOME | GEN_SAMPLE_FLAG_OCCUPIED;
    public static final int GEN_SAMPLE_MAX_COLUMNS = 256;
    public static final int GEN_SAMPLE_REQ_HDR_BYTES = 8;
    public static final int GEN_COLUMN_SAMPLE_BYTES = 16;

    // --- chunk_structure_refs ---
    public static final int CHUNK_STRUCTURE_REFS_MAX = 256;
    public static final int CHUNK_STRUCTURE_REFS_REQ_BYTES = 16;

    // --- structures_at ---
    /** Maximum {@code StructureAt} entries returned by one {@link #SYNC_OP_STRUCTURES_AT} call ({@code 4 + 64 * 32 = 2052 B <= 4096 B} scratch). */
    public static final int STRUCTURES_AT_MAX = 64;
    /** Fixed request length for {@link #SYNC_OP_STRUCTURES_AT} ({@code dim:i32, x:i32, y:i32, z:i32, flags:u32, max_out:u32}). */
    public static final int STRUCTURES_AT_REQ_BYTES = 24;
    /** Byte stride of one encoded {@code StructureAt} entry ({@code id_hash:u64, min_x..max_z:i32[6]}). */
    public static final int STRUCTURE_AT_BYTES = 32;
    /** {@link #SYNC_OP_STRUCTURES_AT} flag bit 0: require at least one {@code StructurePiece} box to contain {@code (x, y, z)}. */
    public static final int STRUCTURES_AT_FLAG_PIECES = 1 << 0;
    /** Bitmask of all valid {@link #SYNC_OP_STRUCTURES_AT} request flags. */
    public static final int STRUCTURES_AT_FLAGS_MASK = STRUCTURES_AT_FLAG_PIECES;

    // --- set_spawner_entity (CMD_PLAYER_OP sub-op 31 and SYNC_OP_SET_SPAWNER_ENTITY) ---
    public static final int SPAWNER_ENTITY_ID_MAX_BYTES = 256;
    public static final int SET_SPAWNER_ENTITY_CMD_HDR_BYTES = 36;

    // --- set_world_spawn & .WorldSpawn (MWS1) ---
    public static final int SET_WORLD_SPAWN_REQ_BYTES = 24;
    public static final int WORLD_SPAWN_INITIAL = 1;
    public static final int WORLD_SPAWN_FIND = 2;
    public static final int WORLD_SPAWN_FLAG_BONUS_CHEST = 1 << 0;
    public static final int WORLD_SPAWN_FLAG_DEBUG_WORLD = 1 << 1;
    public static final int WORLD_SPAWN_FLAGS_MASK =
        WORLD_SPAWN_FLAG_BONUS_CHEST | WORLD_SPAWN_FLAG_DEBUG_WORLD;

    // --- read_staged_blocks ---
    public static final int READ_STAGED_BLOCKS_REQ_BYTES = 28;
    public static final int STAGED_READ_MAX_CELLS = 65536;
    public static final int BLOCK_UNLOADED = 0xFFFF_FFFF;

    // --- set_biome ---
    /** Fixed request length for {@link #SYNC_OP_SET_BIOME} ({@code dim:i32, x:i32, y:i32, z:i32, biome_hash:u64}). */
    public static final int SET_BIOME_REQ_BYTES = 24;
    /** Fixed response length for {@link #SYNC_OP_SET_BIOME} ({@code ok:u8, raw_biome_id:u32}). */
    public static final int SET_BIOME_RESP_BYTES = 5;

    // --- set_sign_text (SYNC_OP_SET_SIGN_TEXT and CMD_PLAYER_OP sub-op 32) ---
    /** Fixed header length ({@code PlayerOps hdr:8, dim, x, y, z, front:u8, pad:u8[3], line:u32, slen:u32}). */
    public static final int SET_SIGN_TEXT_CMD_HDR_BYTES = 36;
    /** {@link #SYNC_OP_SET_SIGN_TEXT} reply: rejected (invalid input, no sign, unloaded, off-thread, or stopping). */
    public static final byte SET_SIGN_TEXT_REJECTED = 0;
    /** {@link #SYNC_OP_SET_SIGN_TEXT} reply: applied synchronously to the {@code SignBlockEntity}. */
    public static final byte SET_SIGN_TEXT_APPLIED = 1;
    /** {@link #SYNC_OP_SET_SIGN_TEXT} reply: pending sign {@code set_block} exists; enqueue {@link PlayerOpsCodec#SUB_SET_SIGN_TEXT}. */
    public static final byte SET_SIGN_TEXT_QUEUE = 2;

    /**
     * Strictly decodes and validates one plain-text sign line for {@code WorldWrite.set_sign_text}
     * (at most {@link WorldMetaCodec#SIGN_LINE_MAX_BYTES} UTF-8 bytes, valid UTF-8, only
     * {@link HudBridgeCodec#isAllowedChatChar} code points, no line breaks or section signs).
     * Returns {@code null} when invalid.
     */
    public static String decodeValidSignTextLine(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > WorldMetaCodec.SIGN_LINE_MAX_BYTES
            || off > buf.length - len) {
            return null;
        }
        String text = HudBridgeCodec.decodeStrictUtf8(buf, off, len);
        if (!HudBridgeCodec.isAllowedScreenText(text, WorldMetaCodec.SIGN_LINE_MAX_BYTES, false, 1)) {
            return null;
        }
        return text;
    }
}