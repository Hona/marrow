package com.marrow.hostcore;

/**
 * Pure-{@code java.base} little-endian codec and budget helpers for the off-heap distant-terrain
 * LOD command ring ({@code MLD1}, Blood to Java, {@code marrow.lod_cmd_ring}) and GPU metadata
 * mirror ring ({@code MGM1}, Java to Blood, {@code marrow.gpu_meta_ring}).
 *
 * <p>Matches {@code packages/sdk/lod.blood} and {@code packages/runtime/lod_bridge.blood}
 * byte-for-byte without changing {@link HostAbi#ABI_SCHEMA_HASH}.
 */
public final class LodBridgeCodec {
    /** Four-byte little-endian magic {@code "MLD1"} ({@code 0x31444C4D}). */
    public static final int MLD1_MAGIC = 0x3144_4C4D;
    /** Four-byte little-endian magic {@code "MGM1"} ({@code 0x314D474D}). */
    public static final int MGM1_MAGIC = 0x314D_474D;

    /** {@code MLD1} opcode: insert or replace one LOD region ({@code 96 + vertBytes} bytes). */
    public static final int OP_UPSERT = 1;
    /** {@code MLD1} opcode: remove one LOD region ({@code 24} bytes). */
    public static final int OP_REMOVE = 2;
    /** {@code MLD1} opcode: update visibility and fade ({@code 32} bytes). */
    public static final int OP_SET_VISIBLE = 3;
    /** {@code MLD1} opcode: remove all LOD regions owned by {@code modSlot} ({@code 16} bytes). */
    public static final int OP_CLEAR_MOD = 4;
    /** {@code MLD1} opcode: remove all LOD regions across all mods ({@code 16} bytes). */
    public static final int OP_CLEAR_ALL = 5;
    /** {@code MLD1} opcode: toggle CPU-side {@code MRS2} seam-mask publishing ({@code 16} bytes; {@code arg0 = 0|1}). */
    public static final int OP_SEAM_SUBSCRIBE = 6;

    /** {@code MGM1} opcode: GPU memory and LOD renderer telemetry snapshot ({@code 100} bytes). */
    public static final int MGM1_OP_MEM_INFO = 1;
    /** {@code MGM1} opcode: unmodified vanilla atmosphere/fog/sky/cloud snapshot ({@code 108} bytes). */
    public static final int MGM1_OP_ATMOSPHERE_INFO = 2;
    /** {@code MGM1} opcode: compiled-section seam-mask epoch and metadata ({@code 36} bytes). */
    public static final int MGM1_OP_RENDERED_SECTIONS_EPOCH = 3;
    /** {@code MGM1} opcode: live unscaled {@code CameraState} snapshot ({@code 24} bytes). */
    public static final int MGM1_OP_CAMERA_STATE = 4;
    /** {@code MGM1} opcode: exact per-frame {@code CameraMatrices} snapshot ({@code 168} bytes). */
    public static final int MGM1_OP_CAMERA_MATRICES = 5;
    /** {@code MGM1} opcode: intercepted mouse-look delta in degrees ({@code 16} bytes). */
    public static final int MGM1_OP_CAPTURED_LOOK = 6;

    /** Four-byte little-endian magic {@code "MRS2"} ({@code 0x3253524D}); distinct from {@code MRS1} redstone. */
    public static final int MRS2_MAGIC = 0x3253_524D;
    /** {@code MRS2} snapshot format version. */
    public static final int MRS2_VERSION = 1;
    /** {@code MRS2} chunk-column grid side length ({@code 128 x 128}, covers {@code radius <= 63}). */
    public static final int MRS2_GRID_SIZE = 128;
    /** {@code MRS2} center offset inside the {@code 128 x 128} grid ({@code gx = dx + 64}). */
    public static final int MRS2_GRID_HALF = 64;
    /** Maximum chunk radius covered by {@code MRS2} ({@code 63}). */
    public static final int MRS2_MAX_RADIUS = 63;
    /** Maximum vertical sections packed into each {@code u64} column bitmask ({@code 64}). */
    public static final int MRS2_MAX_SECTIONS = 64;
    /** Cache-line-aligned {@code MRS2} header size in bytes ({@code 64}). */
    public static final int MRS2_HEADER_BYTES = 64;
    /** Byte offset of the 8-byte-aligned {@code MRS2} seqlock counter (even = stable, odd = writing). */
    public static final int MRS2_OFF_SEQ = 8;
    /** {@code MRS2} bitmask payload size in bytes ({@code 128 * 128 * 8 = 131,072} B = {@code 128 KiB}). */
    public static final int MRS2_DATA_BYTES = MRS2_GRID_SIZE * MRS2_GRID_SIZE * 8;
    /** Exact total byte size of an {@code MRS2} off-heap region ({@code 131,136} B). */
    public static final int MRS2_TOTAL_BYTES = MRS2_HEADER_BYTES + MRS2_DATA_BYTES;
    /** Width of the {@code RGBA8_UNORM} GPU seam-mask texture ({@code 128}). */
    public static final int SEAM_TEX_WIDTH = MRS2_GRID_SIZE;
    /** Height of the {@code RGBA8_UNORM} GPU seam-mask texture ({@code 256}, 2 rows per column Z). */
    public static final int SEAM_TEX_HEIGHT = MRS2_GRID_SIZE * 2;
    /** Byte size of the {@code 128 x 256} {@code RGBA8_UNORM} GPU seam-mask texture ({@code 128 KiB}). */
    public static final int SEAM_TEX_BYTES = SEAM_TEX_WIDTH * SEAM_TEX_HEIGHT * 4;

    /** {@code CMD_MRHI_RESOURCE} sub-op: composed far-plane override ({@code 16} bytes). */
    public static final int MRHI_RES_FAR_PLANE = 22;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed fog override ({@code 56} bytes). */
    public static final int MRHI_RES_FOG_OVERRIDE = 23;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed cloud-range override ({@code 16} bytes). */
    public static final int MRHI_RES_CLOUD_RANGE = 24;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed camera view-control override ({@code 16} bytes). */
    public static final int MRHI_RES_CAMERA_CTRL = 25;
    /** Exact byte size of {@link #MRHI_RES_CAMERA_CTRL}. */
    public static final int MRHI_RES_CAMERA_CTRL_BYTES = 16;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batched per-frame additive entity pose offsets. */
    public static final int MRHI_RES_ENTITY_POSE = 29;
    /** Byte size of the {@link #MRHI_RES_ENTITY_POSE} header ({@code 16} bytes). */
    public static final int MRHI_RES_ENTITY_POSE_HDR_BYTES = 16;
    /** Byte size of one {@link #MRHI_RES_ENTITY_POSE} entry ({@code 32} bytes). */
    public static final int MRHI_RES_ENTITY_POSE_ENTRY_BYTES = 32;
    /** Maximum entries packed into one {@link #MRHI_RES_ENTITY_POSE} packet ({@code 64}). */
    public static final int MRHI_RES_ENTITY_POSE_MAX_BATCH = 64;
    /** Maximum byte size of one {@link #MRHI_RES_ENTITY_POSE} packet ({@code 2064} bytes). */
    public static final int MRHI_RES_ENTITY_POSE_MAX_BYTES =
        MRHI_RES_ENTITY_POSE_HDR_BYTES + MRHI_RES_ENTITY_POSE_MAX_BATCH * MRHI_RES_ENTITY_POSE_ENTRY_BYTES;
    /** {@link #MRHI_RES_ENTITY_POSE} flag: clear the host's per-frame pose table before applying entries. */
    public static final int ENTITY_POSE_FLAG_CLEAR = 1;
    /** Bitmask of all recognized {@link #MRHI_RES_ENTITY_POSE} flags. */
    public static final int ENTITY_POSE_FLAG_VALID_MASK = ENTITY_POSE_FLAG_CLEAR;

    /** {@code CMD_MRHI_RESOURCE} sub-op: composed opt-in terrain quad subdivision class mask ({@code 16} bytes). */
    public static final int MRHI_RES_TERRAIN_SUBDIV = 33;
    /** Exact byte size of {@link #MRHI_RES_TERRAIN_SUBDIV}. */
    public static final int MRHI_RES_TERRAIN_SUBDIV_BYTES = 16;
    /** {@code CMD_MRHI_RESOURCE} sub-op: latched composed detached camera override ({@code 84} bytes). */
    public static final int MRHI_RES_DETACHED_CAMERA = 34;
    /** Exact byte size of {@link #MRHI_RES_DETACHED_CAMERA} ({@code 4 + 80}). */
    public static final int MRHI_RES_DETACHED_CAMERA_BYTES = 84;
    /** {@code CMD_MRHI_RESOURCE} sub-op: composed {@code INPUT_CAP_*} mask and lightmap brightness ({@code 16} bytes). */
    public static final int MRHI_RES_CAMERA_EXT = 35;
    /** Exact byte size of {@link #MRHI_RES_CAMERA_EXT}. */
    public static final int MRHI_RES_CAMERA_EXT_BYTES = 16;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batched per-frame placed banner cloth shapes. */
    public static final int MRHI_RES_BANNER_CLOTH = 36;
    /** Byte size of the {@link #MRHI_RES_BANNER_CLOTH} header ({@code 16} bytes). */
    public static final int MRHI_RES_BANNER_CLOTH_HDR_BYTES = 16;
    /** Number of vertical cloth rows in a shaped banner ({@code 8}). */
    public static final int BANNER_CLOTH_ROWS = 8;
    /** Number of horizontal cloth columns in a shaped banner ({@code 4}). */
    public static final int BANNER_CLOTH_COLS = 4;
    /** Number of {@code f32} controls per row edge ({@code [right, up, out, twist, curl]}). */
    public static final int BANNER_CLOTH_FLOATS_PER_ROW = 5;
    /** Total {@code f32} controls per banner cloth entry ({@code 8 * 5 = 40}). */
    public static final int BANNER_CLOTH_ROW_FLOATS = BANNER_CLOTH_ROWS * BANNER_CLOTH_FLOATS_PER_ROW;
    /** Maximum distinct placed banners shaped in a single frame ({@code 256}). */
    public static final int BANNER_CLOTH_MAX_PER_FRAME = 256;
    /** Maximum allowed absolute value for any element of {@code BannerCloth.rows} ({@code 4.0}). */
    public static final float BANNER_CLOTH_MAX_ABS = 4.0f;
    /** Byte size of one {@link #MRHI_RES_BANNER_CLOTH} entry ({@code 12 + 40 * 4 = 172} bytes). */
    public static final int MRHI_RES_BANNER_CLOTH_ENTRY_BYTES = 12 + BANNER_CLOTH_ROW_FLOATS * 4;
    /** Maximum entries packed into one {@link #MRHI_RES_BANNER_CLOTH} packet ({@code 12}). */
    public static final int MRHI_RES_BANNER_CLOTH_MAX_BATCH = 12;
    /** Maximum byte size of one {@link #MRHI_RES_BANNER_CLOTH} packet ({@code 2080} bytes). */
    public static final int MRHI_RES_BANNER_CLOTH_MAX_BYTES =
        MRHI_RES_BANNER_CLOTH_HDR_BYTES + MRHI_RES_BANNER_CLOTH_MAX_BATCH * MRHI_RES_BANNER_CLOTH_ENTRY_BYTES;
    /** {@link #MRHI_RES_BANNER_CLOTH} flag: clear the host's banner cloth table before applying entries. */
    public static final int BANNER_CLOTH_FLAG_CLEAR = 1;
    /** Bitmask of all recognized {@link #MRHI_RES_BANNER_CLOTH} flags. */
    public static final int BANNER_CLOTH_FLAG_VALID_MASK = BANNER_CLOTH_FLAG_CLEAR;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batched per-frame block entity pose offsets. */
    public static final int MRHI_RES_BLOCK_ENTITY_POSE = 37;
    /** Byte size of the {@link #MRHI_RES_BLOCK_ENTITY_POSE} header ({@code 16} bytes). */
    public static final int MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES = 16;
    /** Byte size of one {@link #MRHI_RES_BLOCK_ENTITY_POSE} entry ({@code 4 * 4 + 10 * 4 = 56} bytes). */
    public static final int MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES = 56;
    /** Maximum entries packed into one {@link #MRHI_RES_BLOCK_ENTITY_POSE} packet ({@code 32}). */
    public static final int MRHI_RES_BLOCK_ENTITY_POSE_MAX_BATCH = 32;
    /** Maximum byte size of one {@link #MRHI_RES_BLOCK_ENTITY_POSE} packet ({@code 1808} bytes). */
    public static final int MRHI_RES_BLOCK_ENTITY_POSE_MAX_BYTES =
        MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES
            + MRHI_RES_BLOCK_ENTITY_POSE_MAX_BATCH * MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES;
    /** Maximum distinct {@code (dim, x, y, z)} block entities posed in a single frame ({@code 256}). */
    public static final int BE_POSE_MAX = 256;
    /** Maximum absolute {@code pivot} component per axis in blocks ({@code 16.0}). */
    public static final float BE_POSE_PIVOT_MAX_BLOCKS = 16.0f;
    /** Maximum absolute {@code pos_off} component per axis in blocks ({@code 16.0}). */
    public static final float BE_POSE_POS_MAX_BLOCKS = 16.0f;
    /** Maximum allowed {@code |len^2 - 1.0|} tolerance for a block entity pose unit quaternion. */
    public static final float BE_POSE_QUAT_LEN_SQ_TOL = 1.0e-3f;
    /** {@link #MRHI_RES_BLOCK_ENTITY_POSE} flag: clear the host's block entity pose table before applying entries. */
    public static final int BE_POSE_FLAG_CLEAR = 1;
    /** Bitmask of all recognized {@link #MRHI_RES_BLOCK_ENTITY_POSE} flags. */
    public static final int BE_POSE_FLAG_VALID_MASK = BE_POSE_FLAG_CLEAR;
    /** Exact byte size of {@link #MGM1_OP_CAPTURED_LOOK} ({@code 8 + 8}). */
    public static final int MGM1_CAPTURED_LOOK_BYTES = 16;

    public static final int CAM_DETACH_ACTIVE = 1;
    public static final int CAM_DETACH_LOCK_FIRST_PERSON = 1 << 1;
    public static final int CAM_DETACH_DISABLE_SMART_CULL = 1 << 2;
    public static final int CAM_DETACH_SHOW_LOCAL_PLAYER = 1 << 3;
    public static final int CAM_DETACH_OUTLINE_LOCAL_PLAYER = 1 << 4;
    public static final int CAM_DETACH_HAND_FOLLOW_CAMERA = 1 << 5;
    public static final int CAM_DETACH_HIDE_SUBMERSION_FOG = 1 << 6;
    public static final int CAM_DETACH_HIDE_IN_BLOCK_OVERLAY = 1 << 7;
    public static final int CAM_DETACH_PICK_FROM_CAMERA = 1 << 8;
    public static final int CAM_DETACH_SNAP_ROTATION = 1 << 9;
    public static final int CAM_DETACH_FLAG_MASK = (1 << 10) - 1;
    /** Largest absolute detached camera coordinate in blocks (mirrors {@code marrow.CAMERA_COORD_MAX}). */
    public static final double CAMERA_COORD_MAX = 30_000_000.0;

    public static final int INPUT_CAP_MOVEMENT = 1;
    public static final int INPUT_CAP_KEEP_SNEAK = 1 << 1;
    public static final int INPUT_CAP_FREEZE_SNEAK_TOGGLE = 1 << 2;
    public static final int INPUT_CAP_LOOK = 1 << 3;
    public static final int INPUT_CAP_FREEZE_LOCAL_PLAYER = 1 << 4;
    public static final int INPUT_CAP_BLOCK_INTERACT = 1 << 5;
    public static final int INPUT_CAP_BLOCK_SELF_TARGET = 1 << 6;
    public static final int INPUT_CAP_FLAG_MASK = (1 << 7) - 1;

    public static final float LIGHTMAP_BRIGHTNESS_INHERIT = -1.0f;
    public static final float LIGHTMAP_BRIGHTNESS_MAX = 16.0f;
    /**
     * Bitmask of valid {@code TerrainMaterialClassifier} classes accepted by
     * {@code Gpu.set_terrain_subdivision} ({@code 0x057E}: bits 1..6, 8, 10; excludes
     * {@code MAT_RIGID}=0, {@code MAT_LEAVES}=7, and {@code MAT_GROUND_COVER}=9).
     */
    public static final int TERRAIN_SUBDIV_VALID_MASK =
        (1 << 1) | (1 << 2) | (1 << 3) | (1 << 4) | (1 << 5) | (1 << 6) | (1 << 8) | (1 << 10);

    /** Canonical {@code Gpu.entity_pose_offset} body-part indices (mirrors {@code packages/sdk/entity_pose.blood}). */
    public static final int POSE_PART_HEAD = 0;
    public static final int POSE_PART_BODY = 1;
    public static final int POSE_PART_RIGHT_ARM = 2;
    public static final int POSE_PART_LEFT_ARM = 3;
    public static final int POSE_PART_RIGHT_LEG = 4;
    public static final int POSE_PART_LEFT_LEG = 5;
    public static final int POSE_PART_ROOT = 6;
    public static final int POSE_PART_COUNT = 7;
    /** Maximum distinct entities tracked in the per-frame additive pose table. */
    public static final int POSE_MAX_ENTITIES = 256;
    /** Maximum absolute additive rotation per axis in radians ({@code 2 * pi}). */
    public static final float POSE_ROT_MAX_RAD = 6.2831855f;
    /** Maximum absolute additive translation per axis in blocks ({@code 32} model pixels). */
    public static final float POSE_POS_MAX_BLOCKS = 2.0f;

    /** {@link #MRHI_RES_CAMERA_CTRL} flag: hide first-person hands and held items. */
    public static final int CAM_CTRL_FLAG_HAND_HIDDEN = 1;
    /** {@link #MRHI_RES_CAMERA_CTRL} flag: suppress vanilla single-block selection outline. */
    public static final int CAM_CTRL_FLAG_OUTLINE_HIDDEN = 2;
    /** {@link #MRHI_RES_CAMERA_CTRL} flag: apply {@code fovScale} at offset {@code 12}. */
    public static final int CAM_CTRL_FLAG_APPLY_FOV = 4;
    /** Bitmask of all recognized {@link #MRHI_RES_CAMERA_CTRL} flags. */
    public static final int CAM_CTRL_FLAG_VALID_MASK =
        CAM_CTRL_FLAG_HAND_HIDDEN | CAM_CTRL_FLAG_OUTLINE_HIDDEN | CAM_CTRL_FLAG_APPLY_FOV;

    /** {@code CameraState.camera_type} codes. */
    public static final int CAMERA_TYPE_FIRST_PERSON = 0;
    public static final int CAMERA_TYPE_THIRD_PERSON_BACK = 1;
    public static final int CAMERA_TYPE_THIRD_PERSON_FRONT = 2;

    /** {@code CameraState.flags} bits. */
    public static final int CAMERA_FLAG_SMOOTH = 1;
    public static final int CAMERA_FLAG_USER_SMOOTH = 2;
    public static final int CAMERA_FLAG_INITIALIZED = 4;
    public static final int CAMERA_FLAG_PANORAMIC = 8;
    public static final int CAMERA_FLAG_DETACHED = 16;
    public static final int CAMERA_FLAG_IN_WORLD = 32;
    public static final int CAMERA_FLAG_PAUSED = 64;
    public static final int CAMERA_FLAG_VALID_MASK =
        CAMERA_FLAG_SMOOTH | CAMERA_FLAG_USER_SMOOTH | CAMERA_FLAG_INITIALIZED
            | CAMERA_FLAG_PANORAMIC | CAMERA_FLAG_DETACHED | CAMERA_FLAG_IN_WORLD
            | CAMERA_FLAG_PAUSED;

    /** {@code Gpu.set_smooth_camera_override} modes. */
    public static final int SMOOTH_CAMERA_INHERIT = 0;
    public static final int SMOOTH_CAMERA_FORCE_ON = 1;
    public static final int SMOOTH_CAMERA_FORCE_OFF = 2;
    /** Exact byte size of {@link #MRHI_RES_FAR_PLANE} and {@link #MRHI_RES_CLOUD_RANGE}. */
    public static final int MRHI_RES_ATMO_SCALAR_BYTES = 16;
    /** Exact byte size of {@link #MRHI_RES_FOG_OVERRIDE} ({@code 8 B} hdr + {@code 48 B} {@code FogOverride}). */
    public static final int MRHI_RES_FOG_OVERRIDE_BYTES = 56;

    /** Maximum far-plane distance in blocks accepted by {@code Gpu.set_far_plane}. */
    public static final float FAR_PLANE_MAX_BLOCKS = 32_768.0f;
    /** Safe upper bound in chunks for {@code Gpu.set_cloud_range} (matches vanilla {@code Options.cloudRange}). */
    public static final int CLOUD_RANGE_MAX_CHUNKS = 128;

    /** {@code AtmosphereInfo.flags} bits. */
    public static final int ATMO_FLAG_IMPROVED_FOG = 1;
    public static final int ATMO_FLAG_OIT = 2;
    public static final int ATMO_FLAG_BLOODSTREAM_V2 = 4;
    public static final int ATMO_FLAG_BSZP_ZIP = 8;

    /** {@code AtmosphereInfo.fog_type} stable SDK codes (zero = clear air). */
    public static final int FOG_TYPE_NONE = 0;
    public static final int FOG_TYPE_WATER = 1;
    public static final int FOG_TYPE_LAVA = 2;
    public static final int FOG_TYPE_POWDER_SNOW = 3;
    public static final int FOG_TYPE_ATMOSPHERIC = 4;

    /** {@code FogOverride.mask} bits. */
    public static final int FOG_FLAG_RD_RANGE = 1;
    public static final int FOG_FLAG_ENV_RANGE = 2;
    public static final int FOG_FLAG_SKY_END = 4;
    public static final int FOG_FLAG_CLOUD_END = 8;
    public static final int FOG_FLAG_COLOR = 16;
    public static final int FOG_FLAG_INCLUDE_FLUID = 32;
    public static final int FOG_FLAG_FIELDS_MASK =
        FOG_FLAG_RD_RANGE | FOG_FLAG_ENV_RANGE | FOG_FLAG_SKY_END | FOG_FLAG_CLOUD_END | FOG_FLAG_COLOR;
    public static final int FOG_FLAG_VALID_MASK = FOG_FLAG_FIELDS_MASK | FOG_FLAG_INCLUDE_FLUID;

    /** Sentinel {@code modSlot} carried by {@link #OP_CLEAR_ALL}. */
    public static final int ALL_SLOTS = 0xFFFF_FFFF;
    /** Maximum mod slot count (matches {@code MAX_MOD_SLOTS}). */
    public static final int MAX_MOD_SLOTS = HostCoreRuntime.MAX_CLOT_SLOTS;

    /** Opaque LOD render pass. */
    public static final int PASS_OPAQUE = 0;
    /** Translucent LOD render pass. */
    public static final int PASS_TRANSLUCENT = 1;

    /** Unindexed 16-byte quad vertex stream (4 vertices / 64 bytes per quad). */
    public static final int FMT_QUAD_V16 = 0;
    /** Unindexed 16-byte triangle vertex stream (3 vertices / 48 bytes per triangle). */
    public static final int FMT_TRI_V16 = 1;

    /** Region flag: keep resident without drawing. */
    public static final int FLAG_HIDDEN = 1;
    /** Region flag: opt into automatic vanilla-chunk seam masking when active. */
    public static final int FLAG_AUTO_SEAM_MASK = 2;
    /** Region flag: disable backface culling. */
    public static final int FLAG_DOUBLE_SIDED = 4;
    /** Bitmask of all recognized {@code LodRegionDesc.flags} bits. */
    public static final int FLAG_VALID_MASK = FLAG_HIDDEN | FLAG_AUTO_SEAM_MASK | FLAG_DOUBLE_SIDED;

    /** {@code Gpu.lod_upsert} status codes. */
    public static final int STATUS_OK = 0;
    public static final int STATUS_BUSY = 1;
    public static final int STATUS_OVER_BUDGET = 2;
    public static final int STATUS_BAD_ARG = 3;
    public static final int STATUS_DENIED = 4;

    /** {@code GpuMemoryInfo.flags}: device budget/usage comes from an OS budget query. */
    public static final int GPU_MEM_FLAG_OS_BUDGET = 1;
    /** {@code GpuMemoryInfo.flags}: GPU shares unified memory with the CPU. */
    public static final int GPU_MEM_FLAG_UNIFIED = 2;

    /** Byte size of one packed {@code LodVertex16}. */
    public static final int VERTEX_BYTES = 16;
    /** Byte size of one {@link #FMT_QUAD_V16} quad. */
    public static final int QUAD_BYTES = 64;
    /** Byte size of one {@link #FMT_TRI_V16} triangle. */
    public static final int TRI_BYTES = 48;

    /** Common {@code MLD1} header size ({@code magic, op, mod_slot, arg0}). */
    public static final int MLD1_HEADER_BYTES = 16;
    /** Wire byte size of {@code LodRegionDesc}. */
    public static final int DESC_BYTES = 80;
    /** Total header byte size of {@link #OP_UPSERT} ({@code 16 + 80}). */
    public static final int UPSERT_HEADER_BYTES = MLD1_HEADER_BYTES + DESC_BYTES;
    /** Exact byte size of {@link #OP_REMOVE}. */
    public static final int REMOVE_BYTES = 24;
    /** Exact byte size of {@link #OP_SET_VISIBLE}. */
    public static final int SET_VISIBLE_BYTES = 32;
    /** Exact byte size of {@link #OP_CLEAR_MOD} and {@link #OP_CLEAR_ALL}. */
    public static final int CLEAR_BYTES = 16;

    /** Maximum total live LOD regions across all mods. */
    public static final int MAX_REGIONS = 65_536;
    /** Maximum raw vertex payload per {@link #OP_UPSERT} ({@code 16 MiB}). */
    public static final int MAX_UPSERT_BYTES = 16 * 1024 * 1024;
    /** Maximum byte size of a single {@code MLD1} record. */
    public static final int MAX_MLD1_RECORD_BYTES = UPSERT_HEADER_BYTES + MAX_UPSERT_BYTES;

    /** Common {@code MGM1} header size ({@code magic, op}). */
    public static final int MGM1_HEADER_BYTES = 8;
    /** Wire byte size of {@code GpuMemoryInfo}. */
    public static final int MEM_INFO_WIRE_BYTES = 84;
    /** Exact byte size of {@link #MGM1_OP_MEM_INFO} ({@code 8 + 4 epoch + 4 pad + 84}). */
    public static final int MGM1_MEM_INFO_BYTES = 100;
    /** Wire byte size of {@code AtmosphereInfo}. */
    public static final int ATMOSPHERE_INFO_WIRE_BYTES = 100;
    /** Exact byte size of {@link #MGM1_OP_ATMOSPHERE_INFO} ({@code 8 + 100}). */
    public static final int MGM1_ATMOSPHERE_INFO_BYTES = MGM1_HEADER_BYTES + ATMOSPHERE_INFO_WIRE_BYTES;
    /** Wire byte size of {@code FogOverride}. */
    public static final int FOG_OVERRIDE_WIRE_BYTES = 48;
    /** Wire byte size of {@code RenderedSectionsMeta}. */
    public static final int RENDERED_SECTIONS_META_WIRE_BYTES = 28;
    /** Exact byte size of {@link #MGM1_OP_RENDERED_SECTIONS_EPOCH} ({@code 8 + 28}). */
    public static final int MGM1_RENDERED_SECTIONS_EPOCH_BYTES = MGM1_HEADER_BYTES + RENDERED_SECTIONS_META_WIRE_BYTES;
    /** Wire byte size of {@code CameraState}. */
    public static final int CAMERA_STATE_WIRE_BYTES = 16;
    /** Exact byte size of {@link #MGM1_OP_CAMERA_STATE} ({@code 8 + 16}). */
    public static final int MGM1_CAMERA_STATE_BYTES = MGM1_HEADER_BYTES + CAMERA_STATE_WIRE_BYTES;
    /** Wire byte size of {@code CameraMatrices} ({@code 24 + 64 + 64 + 4 + 4}). */
    public static final int CAMERA_MATRICES_WIRE_BYTES = 160;
    /** Exact byte size of {@link #MGM1_OP_CAMERA_MATRICES} ({@code 8 + 160}). */
    public static final int MGM1_CAMERA_MATRICES_BYTES = MGM1_HEADER_BYTES + CAMERA_MATRICES_WIRE_BYTES;
    /** {@code CameraMatrices.flags} bit 0: snapshot is valid for the current in-world frame. */
    public static final int CAM_MAT_VALID = 1;
    /** {@code CameraMatrices.flags} bit 1: projection includes {@code bobHurt}/death-tilt/{@code bobView}. */
    public static final int CAM_MAT_HAS_BOB = 1 << 1;
    /** {@code CameraMatrices.flags} bit 2: projection includes portal/nausea warp. */
    public static final int CAM_MAT_HAS_WARP = 1 << 2;
    /** Bitmask of valid {@code CameraMatrices.flags} bits. */
    public static final int CAM_MAT_FLAG_MASK = CAM_MAT_VALID | CAM_MAT_HAS_BOB | CAM_MAT_HAS_WARP;

    /** Default per-frame LOD vertex upload budget ({@code 16 MiB}). */
    public static final int DEFAULT_UPLOAD_BUDGET_BYTES = 16 * 1024 * 1024;
    /** Fallback LOD VRAM budget when {@code deviceBudgetBytes == 0} ({@code 512 MiB}). */
    public static final long DEFAULT_FALLBACK_BUDGET_BYTES = 512L * 1024L * 1024L;
    /** Default upper cap on automatic LOD VRAM budget ({@code 2 GiB}). */
    public static final long DEFAULT_MAX_BUDGET_BYTES = 2L * 1024L * 1024L * 1024L;

    /** JVM system property overriding the per-frame LOD upload budget in MiB ({@code 1..1024}). */
    public static final String PROP_UPLOAD_BUDGET_MB = "marrow.lod.upload_budget_mb";
    /** JVM system property overriding the maximum LOD VRAM budget in MiB ({@code 16..65536}). */
    public static final String PROP_MAX_VRAM_MB = "marrow.lod.max_vram_mb";

    private static final long MIB = 1024L * 1024L;
    private static final long MIN_OVERRIDE_VRAM_MB = 16L;
    private static final long MAX_OVERRIDE_VRAM_MB = 65_536L;
    private static final long MIN_UPLOAD_MB = 1L;
    private static final long MAX_UPLOAD_MB = 1024L;

    private LodBridgeCodec() {}

    /** Decoded 80-byte {@code LodRegionDesc}. */
    public record RegionDesc(
        long id,
        int dim,
        int pass,
        int format,
        int lodLevel,
        int flags,
        double originX,
        double originY,
        double originZ,
        float scaleXz,
        float scaleY,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ,
        float minDist,
        float maxDist
    ) {}

    /** Decoded {@link #MGM1_OP_MEM_INFO} snapshot (including {@code worldEpoch}). */
    public record MemInfo(
        int worldEpoch,
        long deviceBudgetBytes,
        long deviceUsedBytes,
        long lodBudgetBytes,
        long lodUsedBytes,
        long modUsedBytes,
        long marrowUsedBytes,
        long uploadPendingBytes,
        int uploadBudgetPerFrame,
        int lodRegionsLive,
        int lodRegionsDrawn,
        long lodTrisDrawn,
        int flags,
        int reserved
    ) {}

    /**
     * Computes the effective LOD VRAM budget in bytes: {@code marrow.lod.max_vram_mb} (clamped to
     * {@code 16..65536} MiB) when set to a valid positive integer, otherwise
     * {@code min(deviceBudgetBytes / 2, 2 GiB)}, falling back to {@code 512 MiB} when
     * {@code deviceBudgetBytes == 0}.
     */
    public static long computeLodBudgetBytes(long deviceBudgetBytes, String overrideMbProp) {
        long parsed = parsePositiveLong(overrideMbProp);
        if (parsed > 0L) {
            long clamped = Math.max(MIN_OVERRIDE_VRAM_MB, Math.min(MAX_OVERRIDE_VRAM_MB, parsed));
            return clamped * MIB;
        }
        if (deviceBudgetBytes == 0L) {
            return DEFAULT_FALLBACK_BUDGET_BYTES;
        }
        long half = Long.divideUnsigned(deviceBudgetBytes, 2L);
        return Long.compareUnsigned(half, DEFAULT_MAX_BUDGET_BYTES) < 0 ? half : DEFAULT_MAX_BUDGET_BYTES;
    }

    /**
     * Parses {@code marrow.lod.upload_budget_mb} (clamped to {@code 1..1024} MiB), returning
     * {@link #DEFAULT_UPLOAD_BUDGET_BYTES} ({@code 16 MiB}) when unset or invalid.
     */
    public static int parseUploadBudgetBytes(String prop) {
        long parsed = parsePositiveLong(prop);
        if (parsed <= 0L) {
            return DEFAULT_UPLOAD_BUDGET_BYTES;
        }
        long clamped = Math.max(MIN_UPLOAD_MB, Math.min(MAX_UPLOAD_MB, parsed));
        return (int) (clamped * MIB);
    }

    private static long parsePositiveLong(String raw) {
        if (raw == null) {
            return -1L;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 12) {
            return -1L;
        }
        long acc = 0L;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
            acc = acc * 10L + (c - '0');
        }
        return acc > 0L ? acc : -1L;
    }

    /** Returns {@code true} when {@code d} and {@code vertBytes} satisfy all upsert invariants. */
    public static boolean isValidUpsert(RegionDesc d, int vertBytes) {
        if (d == null) {
            return false;
        }
        if (d.pass < PASS_OPAQUE || d.pass > PASS_TRANSLUCENT) {
            return false;
        }
        if (d.format < FMT_QUAD_V16 || d.format > FMT_TRI_V16) {
            return false;
        }
        if (d.lodLevel < 0 || d.lodLevel > 255) {
            return false;
        }
        if ((d.flags & ~FLAG_VALID_MASK) != 0) {
            return false;
        }
        if (!Double.isFinite(d.originX) || !Double.isFinite(d.originY) || !Double.isFinite(d.originZ)) {
            return false;
        }
        if (!Float.isFinite(d.scaleXz) || d.scaleXz <= 0.0f || !Float.isFinite(d.scaleY) || d.scaleY <= 0.0f) {
            return false;
        }
        if (!Float.isFinite(d.minX) || !Float.isFinite(d.maxX) || d.minX > d.maxX
            || !Float.isFinite(d.minY) || !Float.isFinite(d.maxY) || d.minY > d.maxY
            || !Float.isFinite(d.minZ) || !Float.isFinite(d.maxZ) || d.minZ > d.maxZ) {
            return false;
        }
        if (!Float.isFinite(d.minDist) || d.minDist < 0.0f || !Float.isFinite(d.maxDist) || d.maxDist < 0.0f) {
            return false;
        }
        if (d.maxDist > 0.0f && d.minDist > d.maxDist) {
            return false;
        }
        if (vertBytes <= 0 || vertBytes > MAX_UPSERT_BYTES) {
            return false;
        }
        int stride = d.format == FMT_QUAD_V16 ? QUAD_BYTES : TRI_BYTES;
        return (vertBytes % stride) == 0;
    }

    /** Returns {@code true} when {@code buf[off .. off + len)} starts with a valid {@code MLD1} header. */
    public static boolean hasValidMld1Header(byte[] buf, int off, int len) {
        return buf != null && off >= 0 && len >= MLD1_HEADER_BYTES
            && off <= buf.length - len && getIntLE(buf, off) == MLD1_MAGIC;
    }

    /** Encodes an 80-byte {@code LodRegionDesc} into {@code dst[off .. off + 80)}. */
    public static boolean encodeDesc(byte[] dst, int off, RegionDesc d) {
        if (dst == null || d == null || off < 0 || off > dst.length - DESC_BYTES) {
            return false;
        }
        putLongLE(dst, off, d.id);
        putIntLE(dst, off + 8, d.dim);
        dst[off + 12] = (byte) d.pass;
        dst[off + 13] = (byte) d.format;
        dst[off + 14] = (byte) d.lodLevel;
        dst[off + 15] = (byte) d.flags;
        putLongLE(dst, off + 16, Double.doubleToRawLongBits(d.originX));
        putLongLE(dst, off + 24, Double.doubleToRawLongBits(d.originY));
        putLongLE(dst, off + 32, Double.doubleToRawLongBits(d.originZ));
        putIntLE(dst, off + 40, Float.floatToRawIntBits(d.scaleXz));
        putIntLE(dst, off + 44, Float.floatToRawIntBits(d.scaleY));
        putIntLE(dst, off + 48, Float.floatToRawIntBits(d.minX));
        putIntLE(dst, off + 52, Float.floatToRawIntBits(d.minY));
        putIntLE(dst, off + 56, Float.floatToRawIntBits(d.minZ));
        putIntLE(dst, off + 60, Float.floatToRawIntBits(d.maxX));
        putIntLE(dst, off + 64, Float.floatToRawIntBits(d.maxY));
        putIntLE(dst, off + 68, Float.floatToRawIntBits(d.maxZ));
        putIntLE(dst, off + 72, Float.floatToRawIntBits(d.minDist));
        putIntLE(dst, off + 76, Float.floatToRawIntBits(d.maxDist));
        return true;
    }

    /** Decodes an 80-byte {@code LodRegionDesc} from {@code src[off .. off + 80)}. */
    public static RegionDesc decodeDesc(byte[] src, int off) {
        if (src == null || off < 0 || off > src.length - DESC_BYTES) {
            return null;
        }
        return new RegionDesc(
            getLongLE(src, off),
            getIntLE(src, off + 8),
            src[off + 12] & 0xFF,
            src[off + 13] & 0xFF,
            src[off + 14] & 0xFF,
            src[off + 15] & 0xFF,
            Double.longBitsToDouble(getLongLE(src, off + 16)),
            Double.longBitsToDouble(getLongLE(src, off + 24)),
            Double.longBitsToDouble(getLongLE(src, off + 32)),
            Float.intBitsToFloat(getIntLE(src, off + 40)),
            Float.intBitsToFloat(getIntLE(src, off + 44)),
            Float.intBitsToFloat(getIntLE(src, off + 48)),
            Float.intBitsToFloat(getIntLE(src, off + 52)),
            Float.intBitsToFloat(getIntLE(src, off + 56)),
            Float.intBitsToFloat(getIntLE(src, off + 60)),
            Float.intBitsToFloat(getIntLE(src, off + 64)),
            Float.intBitsToFloat(getIntLE(src, off + 68)),
            Float.intBitsToFloat(getIntLE(src, off + 72)),
            Float.intBitsToFloat(getIntLE(src, off + 76))
        );
    }

    /** Encodes a full {@link #OP_UPSERT} record, returning total bytes written or {@code -1}. */
    public static int encodeUpsert(
        byte[] dst, int off, int modSlot, RegionDesc desc, byte[] verts, int vOff, int vLen
    ) {
        if (dst == null || desc == null || verts == null || off < 0 || vOff < 0 || vLen < 0
            || vOff > verts.length - vLen || vLen > MAX_UPSERT_BYTES) {
            return -1;
        }
        int total = UPSERT_HEADER_BYTES + vLen;
        if (off > dst.length - total) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_UPSERT);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, vLen);
        encodeDesc(dst, off + MLD1_HEADER_BYTES, desc);
        System.arraycopy(verts, vOff, dst, off + UPSERT_HEADER_BYTES, vLen);
        return total;
    }

    /** Encodes a 24-byte {@link #OP_REMOVE} record, returning {@code 24} or {@code -1}. */
    public static int encodeRemove(byte[] dst, int off, int modSlot, long id) {
        if (dst == null || off < 0 || off > dst.length - REMOVE_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_REMOVE);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, 0);
        putLongLE(dst, off + 16, id);
        return REMOVE_BYTES;
    }

    /** Encodes a 32-byte {@link #OP_SET_VISIBLE} record, returning {@code 32} or {@code -1}. */
    public static int encodeSetVisible(byte[] dst, int off, int modSlot, long id, boolean visible, float fade) {
        if (dst == null || off < 0 || off > dst.length - SET_VISIBLE_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_SET_VISIBLE);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, visible ? 1 : 0);
        putLongLE(dst, off + 16, id);
        putIntLE(dst, off + 24, Float.floatToRawIntBits(fade));
        putIntLE(dst, off + 28, 0);
        return SET_VISIBLE_BYTES;
    }

    /** Encodes a 16-byte {@link #OP_CLEAR_MOD} record, returning {@code 16} or {@code -1}. */
    public static int encodeClearMod(byte[] dst, int off, int modSlot) {
        if (dst == null || off < 0 || off > dst.length - CLEAR_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_CLEAR_MOD);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, 0);
        return CLEAR_BYTES;
    }

    /** Encodes a 16-byte {@link #OP_CLEAR_ALL} record, returning {@code 16} or {@code -1}. */
    public static int encodeClearAll(byte[] dst, int off) {
        if (dst == null || off < 0 || off > dst.length - CLEAR_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_CLEAR_ALL);
        putIntLE(dst, off + 8, ALL_SLOTS);
        putIntLE(dst, off + 12, 0);
        return CLEAR_BYTES;
    }

    /** Encodes a 100-byte {@link #MGM1_OP_MEM_INFO} record, returning {@code 100} or {@code -1}. */
    public static int encodeMemInfo(
        byte[] dst,
        int off,
        int worldEpoch,
        long deviceBudgetBytes,
        long deviceUsedBytes,
        long lodBudgetBytes,
        long lodUsedBytes,
        long modUsedBytes,
        long marrowUsedBytes,
        long uploadPendingBytes,
        int uploadBudgetPerFrame,
        int lodRegionsLive,
        int lodRegionsDrawn,
        long lodTrisDrawn,
        int flags
    ) {
        if (dst == null || off < 0 || off > dst.length - MGM1_MEM_INFO_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_MEM_INFO);
        putIntLE(dst, off + 8, worldEpoch);
        putIntLE(dst, off + 12, 0);
        int p = off + 16;
        putLongLE(dst, p, deviceBudgetBytes);
        putLongLE(dst, p + 8, deviceUsedBytes);
        putLongLE(dst, p + 16, lodBudgetBytes);
        putLongLE(dst, p + 24, lodUsedBytes);
        putLongLE(dst, p + 32, modUsedBytes);
        putLongLE(dst, p + 40, marrowUsedBytes);
        putLongLE(dst, p + 48, uploadPendingBytes);
        putIntLE(dst, p + 56, uploadBudgetPerFrame);
        putIntLE(dst, p + 60, lodRegionsLive);
        putIntLE(dst, p + 64, lodRegionsDrawn);
        putLongLE(dst, p + 68, lodTrisDrawn);
        putIntLE(dst, p + 76, flags);
        putIntLE(dst, p + 80, 0);
        return MGM1_MEM_INFO_BYTES;
    }

    /** Decodes a 100-byte {@link #MGM1_OP_MEM_INFO} record, or returns {@code null} if invalid. */
    public static MemInfo decodeMemInfo(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MGM1_MEM_INFO_BYTES || off > src.length - len) {
            return null;
        }
        if (getIntLE(src, off) != MGM1_MAGIC || getIntLE(src, off + 4) != MGM1_OP_MEM_INFO) {
            return null;
        }
        int epoch = getIntLE(src, off + 8);
        int p = off + 16;
        return new MemInfo(
            epoch,
            getLongLE(src, p),
            getLongLE(src, p + 8),
            getLongLE(src, p + 16),
            getLongLE(src, p + 24),
            getLongLE(src, p + 32),
            getLongLE(src, p + 40),
            getLongLE(src, p + 48),
            getIntLE(src, p + 56),
            getIntLE(src, p + 60),
            getIntLE(src, p + 64),
            getLongLE(src, p + 68),
            getIntLE(src, p + 76),
            getIntLE(src, p + 80)
        );
    }

/** Decoded 48-byte {@code FogOverride} plus optional per-field {@code fluidMask} ({@code bits 0..4}). */
    public record FogOverrideSpec(
        int mask,
        int fluidMask,
        float rdStart,
        float rdEnd,
        float envStart,
        float envEnd,
        float skyEnd,
        float cloudEnd,
        float colorR,
        float colorG,
        float colorB,
        float colorA,
        float colorBlend
    ) {
        public static final FogOverrideSpec EMPTY = new FogOverrideSpec(
            0, 0, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
    }

    /** Decoded 28-byte {@code RenderedSectionsMeta}. */
    public record RenderedSectionsMeta(
        long epoch,
        int dim,
        int centerCx,
        int centerCz,
        short minSectionY,
        int sectionCount,
        int radius,
        int written
    ) {}

    /** Returns {@code true} when {@code farBlocks} is finite and in {@code 0.0..=32768.0}. */
    public static boolean isValidFarPlane(float farBlocks) {
        return Float.isFinite(farBlocks) && farBlocks >= 0.0f && farBlocks <= FAR_PLANE_MAX_BLOCKS;
    }

    /** Clamps an unsigned cloud-range chunk override into {@code 0..=128} ({@code 0} resets). */
    public static int clampCloudRange(int unsignedChunks) {
        if (unsignedChunks == 0) {
            return 0;
        }
        return Integer.compareUnsigned(unsignedChunks, CLOUD_RANGE_MAX_CHUNKS) > 0
            ? CLOUD_RANGE_MAX_CHUNKS : unsignedChunks;
    }

    /** Returns {@code true} when {@code ov} passes all {@code Gpu.set_fog_override} validation rules. */
    public static boolean isValidFogOverride(FogOverrideSpec ov) {
        if (ov == null || (ov.mask & ~FOG_FLAG_VALID_MASK) != 0) {
            return false;
        }
        if (!Float.isFinite(ov.rdStart) || !Float.isFinite(ov.rdEnd)
            || !Float.isFinite(ov.envStart) || !Float.isFinite(ov.envEnd)
            || !Float.isFinite(ov.skyEnd) || !Float.isFinite(ov.cloudEnd)
            || !Float.isFinite(ov.colorR) || !Float.isFinite(ov.colorG)
            || !Float.isFinite(ov.colorB) || !Float.isFinite(ov.colorA)
            || !Float.isFinite(ov.colorBlend)) {
            return false;
        }
        if (ov.colorBlend < 0.0f || ov.colorBlend > 1.0f) {
            return false;
        }
        if ((ov.mask & FOG_FLAG_RD_RANGE) != 0 && ov.rdStart > ov.rdEnd) {
            return false;
        }
        return (ov.mask & FOG_FLAG_ENV_RANGE) == 0 || ov.envStart <= ov.envEnd;
    }

    /** Encodes a 16-byte {@link #OP_SEAM_SUBSCRIBE} record, returning {@code 16} or {@code -1}. */
    public static int encodeSeamSubscribe(byte[] dst, int off, boolean active) {
        if (dst == null || off < 0 || off > dst.length - CLEAR_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_SEAM_SUBSCRIBE);
        putIntLE(dst, off + 8, ALL_SLOTS);
        putIntLE(dst, off + 12, active ? 1 : 0);
        return CLEAR_BYTES;
    }

    /** Encodes a 108-byte {@link #MGM1_OP_ATMOSPHERE_INFO} record, returning {@code 108} or {@code -1}. */
    public static int encodeAtmosphereInfo(
        byte[] dst,
        int off,
        float fogR, float fogG, float fogB, float fogA,
        float skyR, float skyG, float skyB, float sunAngle,
        float srR, float srG, float srB, float srA,
        float envStart, float envEnd, float rdStart, float rdEnd,
        float skyEnd, float cloudEnd, float cloudHeight, float rainBrightness,
        float vanillaDepthFar, float activeDepthFar,
        int cloudColorArgb, int renderDistance, int cloudRange,
        int fogType, int flags
    ) {
        if (dst == null || off < 0 || off > dst.length - MGM1_ATMOSPHERE_INFO_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_ATMOSPHERE_INFO);
        int p = off + MGM1_HEADER_BYTES;
        putIntLE(dst, p, Float.floatToRawIntBits(fogR));
        putIntLE(dst, p + 4, Float.floatToRawIntBits(fogG));
        putIntLE(dst, p + 8, Float.floatToRawIntBits(fogB));
        putIntLE(dst, p + 12, Float.floatToRawIntBits(fogA));
        putIntLE(dst, p + 16, Float.floatToRawIntBits(skyR));
        putIntLE(dst, p + 20, Float.floatToRawIntBits(skyG));
        putIntLE(dst, p + 24, Float.floatToRawIntBits(skyB));
        putIntLE(dst, p + 28, Float.floatToRawIntBits(sunAngle));
        putIntLE(dst, p + 32, Float.floatToRawIntBits(srR));
        putIntLE(dst, p + 36, Float.floatToRawIntBits(srG));
        putIntLE(dst, p + 40, Float.floatToRawIntBits(srB));
        putIntLE(dst, p + 44, Float.floatToRawIntBits(srA));
        putIntLE(dst, p + 48, Float.floatToRawIntBits(envStart));
        putIntLE(dst, p + 52, Float.floatToRawIntBits(envEnd));
        putIntLE(dst, p + 56, Float.floatToRawIntBits(rdStart));
        putIntLE(dst, p + 60, Float.floatToRawIntBits(rdEnd));
        putIntLE(dst, p + 64, Float.floatToRawIntBits(skyEnd));
        putIntLE(dst, p + 68, Float.floatToRawIntBits(cloudEnd));
        putIntLE(dst, p + 72, Float.floatToRawIntBits(cloudHeight));
        putIntLE(dst, p + 76, Float.floatToRawIntBits(rainBrightness));
        putIntLE(dst, p + 80, Float.floatToRawIntBits(vanillaDepthFar));
        putIntLE(dst, p + 84, Float.floatToRawIntBits(activeDepthFar));
        putIntLE(dst, p + 88, cloudColorArgb);
        putShortLE(dst, p + 92, Math.max(0, Math.min(0xFFFF, renderDistance)));
        putShortLE(dst, p + 94, Math.max(0, Math.min(0xFFFF, cloudRange)));
        dst[p + 96] = (byte) (fogType & 0xFF);
        dst[p + 97] = (byte) (flags & 0xFF);
        putShortLE(dst, p + 98, 0);
        return MGM1_ATMOSPHERE_INFO_BYTES;
    }

    /** Encodes a 36-byte {@link #MGM1_OP_RENDERED_SECTIONS_EPOCH} record, returning {@code 36} or {@code -1}. */
    public static int encodeRenderedSectionsEpoch(
        byte[] dst, int off,
        long epoch, int dim, int centerCx, int centerCz,
        int minSectionY, int sectionCount, int radius
    ) {
        if (dst == null || off < 0 || off > dst.length - MGM1_RENDERED_SECTIONS_EPOCH_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_RENDERED_SECTIONS_EPOCH);
        int p = off + MGM1_HEADER_BYTES;
        putLongLE(dst, p, epoch);
        putIntLE(dst, p + 8, dim);
        putIntLE(dst, p + 12, centerCx);
        putIntLE(dst, p + 16, centerCz);
        putShortLE(dst, p + 20, minSectionY);
        putShortLE(dst, p + 22, Math.max(0, Math.min(MRS2_MAX_SECTIONS, sectionCount)));
        putShortLE(dst, p + 24, Math.max(0, Math.min(MRS2_MAX_RADIUS, radius)));
        putShortLE(dst, p + 26, 0);
        return MGM1_RENDERED_SECTIONS_EPOCH_BYTES;
    }

    /** Decoded {@link #MGM1_OP_CAMERA_STATE} snapshot. */
    public record CameraStateSnapshot(
        float fovDeg, float optionFovDeg, float hudFovDeg, int cameraType, int flags, int respawnSeq
    ) {
        public CameraStateSnapshot(float fovDeg, float optionFovDeg, float hudFovDeg, int cameraType, int flags) {
            this(fovDeg, optionFovDeg, hudFovDeg, cameraType, flags, 0);
        }
    }

    /** Decoded {@link #MRHI_RES_CAMERA_CTRL} payload. */
    public record CameraCtrlSpec(
        int smoothMode, boolean handHidden, boolean blockOutlineHidden, boolean applyFov, float fovScale
    ) {}

    /** Encodes a 24-byte {@link #MGM1_OP_CAMERA_STATE} record, returning {@code 24} or {@code -1}. */
    public static int encodeCameraState(
        byte[] dst, int off,
        float fovDeg, float optionFovDeg, float hudFovDeg, int cameraType, int flags
    ) {
        return encodeCameraState(dst, off, fovDeg, optionFovDeg, hudFovDeg, cameraType, flags, 0);
    }

    /** Encodes a 24-byte {@link #MGM1_OP_CAMERA_STATE} record with wrapping {@code u16} {@code respawnSeq}. */
    public static int encodeCameraState(
        byte[] dst, int off,
        float fovDeg, float optionFovDeg, float hudFovDeg, int cameraType, int flags, int respawnSeq
    ) {
        if (dst == null || off < 0 || off > dst.length - MGM1_CAMERA_STATE_BYTES) {
            return -1;
        }
        float safeFov = (Float.isFinite(fovDeg) && fovDeg >= 0.0f) ? fovDeg : 0.0f;
        float safeOpt = (Float.isFinite(optionFovDeg) && optionFovDeg >= 0.0f) ? optionFovDeg : 0.0f;
        float safeHud = (Float.isFinite(hudFovDeg) && hudFovDeg >= 0.0f) ? hudFovDeg : 0.0f;
        int safeType = (cameraType >= 0 && cameraType <= CAMERA_TYPE_THIRD_PERSON_FRONT)
            ? cameraType : CAMERA_TYPE_FIRST_PERSON;
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_CAMERA_STATE);
        int p = off + MGM1_HEADER_BYTES;
        putIntLE(dst, p, Float.floatToRawIntBits(safeFov));
        putIntLE(dst, p + 4, Float.floatToRawIntBits(safeOpt));
        putIntLE(dst, p + 8, Float.floatToRawIntBits(safeHud));
        dst[p + 12] = (byte) safeType;
        dst[p + 13] = (byte) (flags & CAMERA_FLAG_VALID_MASK);
        putShortLE(dst, p + 14, respawnSeq & 0xFFFF);
        return MGM1_CAMERA_STATE_BYTES;
    }

    /** Decodes a 24-byte {@link #MGM1_OP_CAMERA_STATE} record, or {@code null} if invalid. */
    public static CameraStateSnapshot decodeCameraState(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MGM1_CAMERA_STATE_BYTES || off > src.length - len) {
            return null;
        }
        if (getIntLE(src, off) != MGM1_MAGIC || getIntLE(src, off + 4) != MGM1_OP_CAMERA_STATE) {
            return null;
        }
        int p = off + MGM1_HEADER_BYTES;
        float fov = Float.intBitsToFloat(getIntLE(src, p));
        float opt = Float.intBitsToFloat(getIntLE(src, p + 4));
        float hud = Float.intBitsToFloat(getIntLE(src, p + 8));
        int ct = src[p + 12] & 0xFF;
        if (!Float.isFinite(fov) || fov < 0.0f || !Float.isFinite(opt) || opt < 0.0f
            || !Float.isFinite(hud) || hud < 0.0f || ct > CAMERA_TYPE_THIRD_PERSON_FRONT) {
            return null;
        }
        int respawnSeq = (src[p + 14] & 0xFF) | ((src[p + 15] & 0xFF) << 8);
        return new CameraStateSnapshot(fov, opt, hud, ct, src[p + 13] & CAMERA_FLAG_VALID_MASK, respawnSeq);
    }

    /** Decoded {@link #MGM1_OP_CAMERA_MATRICES} snapshot. */
    public record CameraMatricesSnapshot(
        double camX, double camY, double camZ,
        float[] view, float[] proj,
        float partialTick, int flags
    ) {}

    /** Encodes a 168-byte {@link #MGM1_OP_CAMERA_MATRICES} record, returning {@code 168} or {@code -1}. */
    public static int encodeCameraMatrices(
        byte[] dst, int off,
        double camX, double camY, double camZ,
        float[] view16, float[] proj16,
        float partialTick, int flags
    ) {
        if (dst == null || off < 0 || off > dst.length - MGM1_CAMERA_MATRICES_BYTES
            || view16 == null || view16.length < 16 || proj16 == null || proj16.length < 16
            || (flags & ~CAM_MAT_FLAG_MASK) != 0
            || !Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)
            || !Float.isFinite(partialTick)) {
            return -1;
        }
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite(view16[i]) || !Float.isFinite(proj16[i])) {
                return -1;
            }
        }
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_CAMERA_MATRICES);
        int p = off + MGM1_HEADER_BYTES;
        putLongLE(dst, p, Double.doubleToRawLongBits(camX));
        putLongLE(dst, p + 8, Double.doubleToRawLongBits(camY));
        putLongLE(dst, p + 16, Double.doubleToRawLongBits(camZ));
        for (int i = 0; i < 16; i++) {
            putIntLE(dst, p + 24 + i * 4, Float.floatToRawIntBits(view16[i]));
            putIntLE(dst, p + 88 + i * 4, Float.floatToRawIntBits(proj16[i]));
        }
        putIntLE(dst, p + 152, Float.floatToRawIntBits(partialTick));
        putIntLE(dst, p + 156, flags);
        return MGM1_CAMERA_MATRICES_BYTES;
    }

    /** Decodes a 168-byte {@link #MGM1_OP_CAMERA_MATRICES} record, or {@code null} if invalid. */
    public static CameraMatricesSnapshot decodeCameraMatrices(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MGM1_CAMERA_MATRICES_BYTES || off > src.length - len) {
            return null;
        }
        if (getIntLE(src, off) != MGM1_MAGIC || getIntLE(src, off + 4) != MGM1_OP_CAMERA_MATRICES) {
            return null;
        }
        int p = off + MGM1_HEADER_BYTES;
        double cx = Double.longBitsToDouble(getLongLE(src, p));
        double cy = Double.longBitsToDouble(getLongLE(src, p + 8));
        double cz = Double.longBitsToDouble(getLongLE(src, p + 16));
        float pt = Float.intBitsToFloat(getIntLE(src, p + 152));
        int flags = getIntLE(src, p + 156);
        if (!Double.isFinite(cx) || !Double.isFinite(cy) || !Double.isFinite(cz)
            || !Float.isFinite(pt) || (flags & ~CAM_MAT_FLAG_MASK) != 0) {
            return null;
        }
        float[] view = new float[16];
        float[] proj = new float[16];
        for (int i = 0; i < 16; i++) {
            view[i] = Float.intBitsToFloat(getIntLE(src, p + 24 + i * 4));
            proj[i] = Float.intBitsToFloat(getIntLE(src, p + 88 + i * 4));
            if (!Float.isFinite(view[i]) || !Float.isFinite(proj[i])) {
                return null;
            }
        }
        return new CameraMatricesSnapshot(cx, cy, cz, view, proj, pt, flags);
    }

    /** Decoded {@link #MRHI_RES_DETACHED_CAMERA} payload ({@code roll} in degrees, positive to the right). */
    public record DetachedCameraSpec(
        int flags,
        double prevX, double prevY, double prevZ,
        double x, double y, double z,
        float yaw, float pitch,
        float xBobO, float yBobO, float xBob, float yBob,
        float roll
    ) {}

    /** Decoded {@link #MRHI_RES_CAMERA_EXT} payload. */
    public record CameraExtSpec(int inputCapFlags, float lightmapBrightness) {}

    private static boolean isValidCameraCoord(double v) {
        return Double.isFinite(v) && Math.abs(v) <= CAMERA_COORD_MAX;
    }

    /** Encodes an 84-byte {@link #MRHI_RES_DETACHED_CAMERA} packet with {@code roll = 0.0f}, returning {@code 84} or {@code -1}. */
    public static int encodeDetachedCamera(
        byte[] dst, int off, int flags,
        double prevX, double prevY, double prevZ,
        double x, double y, double z,
        float yaw, float pitch,
        float xBobO, float yBobO, float xBob, float yBob
    ) {
        return encodeDetachedCamera(dst, off, flags, prevX, prevY, prevZ, x, y, z, yaw, pitch, xBobO, yBobO, xBob, yBob, 0.0f);
    }

    /** Encodes an 84-byte {@link #MRHI_RES_DETACHED_CAMERA} packet with {@code roll} (degrees, positive to the right), returning {@code 84} or {@code -1}. */
    public static int encodeDetachedCamera(
        byte[] dst, int off, int flags,
        double prevX, double prevY, double prevZ,
        double x, double y, double z,
        float yaw, float pitch,
        float xBobO, float yBobO, float xBob, float yBob,
        float roll
    ) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_DETACHED_CAMERA_BYTES
            || (flags & ~CAM_DETACH_FLAG_MASK) != 0) {
            return -1;
        }
        boolean active = (flags & CAM_DETACH_ACTIVE) != 0;
        if (!active) {
            if (flags != 0) {
                return -1;
            }
            java.util.Arrays.fill(dst, off, off + MRHI_RES_DETACHED_CAMERA_BYTES, (byte) 0);
            putIntLE(dst, off, MRHI_RES_DETACHED_CAMERA);
            return MRHI_RES_DETACHED_CAMERA_BYTES;
        }
        if (!isValidCameraCoord(prevX) || !isValidCameraCoord(prevY) || !isValidCameraCoord(prevZ)
            || !isValidCameraCoord(x) || !isValidCameraCoord(y) || !isValidCameraCoord(z)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)
            || !Float.isFinite(xBobO) || !Float.isFinite(yBobO)
            || !Float.isFinite(xBob) || !Float.isFinite(yBob)
            || !Float.isFinite(roll)) {
            return -1;
        }
        float cp = Math.max(-90.0f, Math.min(90.0f, pitch));
        putIntLE(dst, off, MRHI_RES_DETACHED_CAMERA);
        putIntLE(dst, off + 4, flags);
        putLongLE(dst, off + 8, Double.doubleToRawLongBits(prevX));
        putLongLE(dst, off + 16, Double.doubleToRawLongBits(prevY));
        putLongLE(dst, off + 24, Double.doubleToRawLongBits(prevZ));
        putLongLE(dst, off + 32, Double.doubleToRawLongBits(x));
        putLongLE(dst, off + 40, Double.doubleToRawLongBits(y));
        putLongLE(dst, off + 48, Double.doubleToRawLongBits(z));
        putIntLE(dst, off + 56, Float.floatToRawIntBits(yaw));
        putIntLE(dst, off + 60, Float.floatToRawIntBits(cp));
        putIntLE(dst, off + 64, Float.floatToRawIntBits(xBobO));
        putIntLE(dst, off + 68, Float.floatToRawIntBits(yBobO));
        putIntLE(dst, off + 72, Float.floatToRawIntBits(xBob));
        putIntLE(dst, off + 76, Float.floatToRawIntBits(yBob));
        putIntLE(dst, off + 80, Float.floatToRawIntBits(roll));
        return MRHI_RES_DETACHED_CAMERA_BYTES;
    }

    /** Decodes an 84-byte {@link #MRHI_RES_DETACHED_CAMERA} packet, or {@code null} if invalid. */
    public static DetachedCameraSpec decodeDetachedCamera(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MRHI_RES_DETACHED_CAMERA_BYTES || off > src.length - len
            || getIntLE(src, off) != MRHI_RES_DETACHED_CAMERA) {
            return null;
        }
        int flags = getIntLE(src, off + 4);
        if ((flags & ~CAM_DETACH_FLAG_MASK) != 0) {
            return null;
        }
        if ((flags & CAM_DETACH_ACTIVE) == 0) {
            return flags == 0 ? new DetachedCameraSpec(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) : null;
        }
        double px = Double.longBitsToDouble(getLongLE(src, off + 8));
        double py = Double.longBitsToDouble(getLongLE(src, off + 16));
        double pz = Double.longBitsToDouble(getLongLE(src, off + 24));
        double x = Double.longBitsToDouble(getLongLE(src, off + 32));
        double y = Double.longBitsToDouble(getLongLE(src, off + 40));
        double z = Double.longBitsToDouble(getLongLE(src, off + 48));
        float yaw = Float.intBitsToFloat(getIntLE(src, off + 56));
        float pitch = Float.intBitsToFloat(getIntLE(src, off + 60));
        float xbo = Float.intBitsToFloat(getIntLE(src, off + 64));
        float ybo = Float.intBitsToFloat(getIntLE(src, off + 68));
        float xb = Float.intBitsToFloat(getIntLE(src, off + 72));
        float yb = Float.intBitsToFloat(getIntLE(src, off + 76));
        float roll = Float.intBitsToFloat(getIntLE(src, off + 80));
        if (!isValidCameraCoord(px) || !isValidCameraCoord(py) || !isValidCameraCoord(pz)
            || !isValidCameraCoord(x) || !isValidCameraCoord(y) || !isValidCameraCoord(z)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)
            || !Float.isFinite(xbo) || !Float.isFinite(ybo)
            || !Float.isFinite(xb) || !Float.isFinite(yb)
            || !Float.isFinite(roll)) {
            return null;
        }
        return new DetachedCameraSpec(flags, px, py, pz, x, y, z, yaw, Math.max(-90.0f, Math.min(90.0f, pitch)), xbo, ybo, xb, yb, roll);
    }

    /** Encodes a 16-byte {@link #MRHI_RES_CAMERA_EXT} packet, returning {@code 16} or {@code -1}. */
    public static int encodeCameraExt(byte[] dst, int off, int inputCapFlags, float lightmapBrightness) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_CAMERA_EXT_BYTES
            || (inputCapFlags & ~INPUT_CAP_FLAG_MASK) != 0
            || !Float.isFinite(lightmapBrightness) || lightmapBrightness > LIGHTMAP_BRIGHTNESS_MAX) {
            return -1;
        }
        float lb = lightmapBrightness < 0.0f ? LIGHTMAP_BRIGHTNESS_INHERIT : lightmapBrightness;
        putIntLE(dst, off, MRHI_RES_CAMERA_EXT);
        putIntLE(dst, off + 4, inputCapFlags);
        putIntLE(dst, off + 8, Float.floatToRawIntBits(lb));
        putIntLE(dst, off + 12, 0);
        return MRHI_RES_CAMERA_EXT_BYTES;
    }

    /** Decodes a 16-byte {@link #MRHI_RES_CAMERA_EXT} packet, or {@code null} if invalid. */
    public static CameraExtSpec decodeCameraExt(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MRHI_RES_CAMERA_EXT_BYTES || off > src.length - len
            || getIntLE(src, off) != MRHI_RES_CAMERA_EXT || getIntLE(src, off + 12) != 0) {
            return null;
        }
        int cap = getIntLE(src, off + 4);
        float lb = Float.intBitsToFloat(getIntLE(src, off + 8));
        if ((cap & ~INPUT_CAP_FLAG_MASK) != 0 || !Float.isFinite(lb) || lb > LIGHTMAP_BRIGHTNESS_MAX) {
            return null;
        }
        return new CameraExtSpec(cap, lb < 0.0f ? LIGHTMAP_BRIGHTNESS_INHERIT : lb);
    }

    /** Encodes a 16-byte {@link #MGM1_OP_CAPTURED_LOOK} record, returning {@code 16} or {@code -1}. */
    public static int encodeCapturedLook(byte[] dst, int off, float dyawDeg, float dpitchDeg) {
        if (dst == null || off < 0 || off > dst.length - MGM1_CAPTURED_LOOK_BYTES
            || !Float.isFinite(dyawDeg) || !Float.isFinite(dpitchDeg)) {
            return -1;
        }
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_CAPTURED_LOOK);
        putIntLE(dst, off + 8, Float.floatToRawIntBits(dyawDeg));
        putIntLE(dst, off + 12, Float.floatToRawIntBits(dpitchDeg));
        return MGM1_CAPTURED_LOOK_BYTES;
    }

    /** Encodes a 16-byte {@link #MRHI_RES_TERRAIN_SUBDIV} payload, returning {@code 16} or {@code -1}. */
    public static int encodeTerrainSubdiv(byte[] dst, int off, int classMask) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_TERRAIN_SUBDIV_BYTES
            || (classMask & ~TERRAIN_SUBDIV_VALID_MASK) != 0) {
            return -1;
        }
        putIntLE(dst, off, MRHI_RES_TERRAIN_SUBDIV);
        putIntLE(dst, off + 4, classMask);
        putIntLE(dst, off + 8, 0);
        putIntLE(dst, off + 12, 0);
        return MRHI_RES_TERRAIN_SUBDIV_BYTES;
    }

    /**
     * Decodes a 16-byte {@link #MRHI_RES_TERRAIN_SUBDIV} payload, returning the validated
     * {@code classMask} ({@code >= 0}) or {@code -1} when malformed or containing unknown bits.
     */
    public static int decodeTerrainSubdivMask(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MRHI_RES_TERRAIN_SUBDIV_BYTES || off > src.length - len) {
            return -1;
        }
        if (getIntLE(src, off) != MRHI_RES_TERRAIN_SUBDIV) {
            return -1;
        }
        int mask = getIntLE(src, off + 4);
        if ((mask & ~TERRAIN_SUBDIV_VALID_MASK) != 0) {
            return -1;
        }
        if (getIntLE(src, off + 8) != 0 || getIntLE(src, off + 12) != 0) {
            return -1;
        }
        return mask;
    }

    /**
     * Decodes a 16-byte {@link #MRHI_RES_TERRAIN_SUBDIV} payload from {@code bb} without mutating
     * its position or byte order, returning {@code classMask} ({@code >= 0}) or {@code -1}.
     */
    public static int decodeTerrainSubdivMask(java.nio.ByteBuffer bb) {
        if (bb == null || bb.remaining() != MRHI_RES_TERRAIN_SUBDIV_BYTES) {
            return -1;
        }
        java.nio.ByteBuffer dup = bb.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int pos = dup.position();
        if (dup.getInt(pos) != MRHI_RES_TERRAIN_SUBDIV) {
            return -1;
        }
        int mask = dup.getInt(pos + 4);
        if ((mask & ~TERRAIN_SUBDIV_VALID_MASK) != 0) {
            return -1;
        }
        if (dup.getInt(pos + 8) != 0 || dup.getInt(pos + 12) != 0) {
            return -1;
        }
        return mask;
    }

    /** Encodes a 16-byte {@link #MRHI_RES_CAMERA_CTRL} payload, returning {@code 16} or {@code -1}. */
    public static int encodeCameraCtrl(
        byte[] dst, int off,
        int smoothMode, boolean handHidden, boolean blockOutlineHidden, boolean applyFov, float fovScale
    ) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_CAMERA_CTRL_BYTES
            || smoothMode < 0 || smoothMode > SMOOTH_CAMERA_FORCE_OFF) {
            return -1;
        }
        if (applyFov && (!Float.isFinite(fovScale) || fovScale <= 0.0f)) {
            return -1;
        }
        int flags = (handHidden ? CAM_CTRL_FLAG_HAND_HIDDEN : 0)
            | (blockOutlineHidden ? CAM_CTRL_FLAG_OUTLINE_HIDDEN : 0)
            | (applyFov ? CAM_CTRL_FLAG_APPLY_FOV : 0);
        float fs = (Float.isFinite(fovScale) && fovScale > 0.0f) ? fovScale : 1.0f;
        putIntLE(dst, off, MRHI_RES_CAMERA_CTRL);
        putIntLE(dst, off + 4, flags);
        putIntLE(dst, off + 8, smoothMode);
        putIntLE(dst, off + 12, Float.floatToRawIntBits(fs));
        return MRHI_RES_CAMERA_CTRL_BYTES;
    }

    /** Decodes a 16-byte {@link #MRHI_RES_CAMERA_CTRL} payload, or {@code null} if invalid. */
    public static CameraCtrlSpec decodeCameraCtrl(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MRHI_RES_CAMERA_CTRL_BYTES || off > src.length - len) {
            return null;
        }
        if (getIntLE(src, off) != MRHI_RES_CAMERA_CTRL) {
            return null;
        }
        int flags = getIntLE(src, off + 4);
        if ((flags & ~CAM_CTRL_FLAG_VALID_MASK) != 0) {
            return null;
        }
        int sm = getIntLE(src, off + 8);
        if (sm < 0 || sm > SMOOTH_CAMERA_FORCE_OFF) {
            return null;
        }
        boolean applyFov = (flags & CAM_CTRL_FLAG_APPLY_FOV) != 0;
        float fs = Float.intBitsToFloat(getIntLE(src, off + 12));
        if (applyFov && (!Float.isFinite(fs) || fs <= 0.0f)) {
            return null;
        }
        return new CameraCtrlSpec(
            sm,
            (flags & CAM_CTRL_FLAG_HAND_HIDDEN) != 0,
            (flags & CAM_CTRL_FLAG_OUTLINE_HIDDEN) != 0,
            applyFov,
            applyFov ? fs : 1.0f
        );
    }

    /** Decoded 32-byte {@link #MRHI_RES_ENTITY_POSE} entry. */
    public record EntityPoseEntry(
        int entityId,
        int part,
        float rotX,
        float rotY,
        float rotZ,
        float posX,
        float posY,
        float posZ
    ) {}

    /** Clamps a finite pose rotation offset in radians to {@code [-POSE_ROT_MAX_RAD, POSE_ROT_MAX_RAD]}. */
    public static float clampPoseRot(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(-POSE_ROT_MAX_RAD, Math.min(POSE_ROT_MAX_RAD, v));
    }

    /** Clamps a finite pose translation offset in blocks to {@code [-POSE_POS_MAX_BLOCKS, POSE_POS_MAX_BLOCKS]}. */
    public static float clampPosePos(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(-POSE_POS_MAX_BLOCKS, Math.min(POSE_POS_MAX_BLOCKS, v));
    }

    /** Validates the 16-byte {@link #MRHI_RES_ENTITY_POSE} header against the exact packet byte length. */
    public static boolean isValidEntityPoseHeader(int subop, int flags, int count, int reserved, int totalBytes) {
        if (subop != MRHI_RES_ENTITY_POSE
            || (flags & ~ENTITY_POSE_FLAG_VALID_MASK) != 0
            || reserved != 0
            || count < 0
            || count > MRHI_RES_ENTITY_POSE_MAX_BATCH) {
            return false;
        }
        return totalBytes == MRHI_RES_ENTITY_POSE_HDR_BYTES + count * MRHI_RES_ENTITY_POSE_ENTRY_BYTES;
    }

    /** Encodes a 16-byte {@link #MRHI_RES_ENTITY_POSE} header into {@code dst[off..off+16]}, or {@code -1}. */
    public static int encodeEntityPoseHeader(byte[] dst, int off, int flags, int count) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_ENTITY_POSE_HDR_BYTES
            || (flags & ~ENTITY_POSE_FLAG_VALID_MASK) != 0
            || count < 0 || count > MRHI_RES_ENTITY_POSE_MAX_BATCH) {
            return -1;
        }
        putIntLE(dst, off, MRHI_RES_ENTITY_POSE);
        putIntLE(dst, off + 4, flags);
        putIntLE(dst, off + 8, count);
        putIntLE(dst, off + 12, 0);
        return MRHI_RES_ENTITY_POSE_HDR_BYTES;
    }

    /** Encodes one 32-byte {@link #MRHI_RES_ENTITY_POSE} entry into {@code dst[off..off+32]}, or {@code -1}. */
    public static int encodeEntityPoseEntry(
        byte[] dst, int off,
        int entityId, int part,
        float rotX, float rotY, float rotZ,
        float posX, float posY, float posZ
    ) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_ENTITY_POSE_ENTRY_BYTES
            || entityId == 0 || part < 0 || part >= POSE_PART_COUNT
            || !Float.isFinite(rotX) || !Float.isFinite(rotY) || !Float.isFinite(rotZ)
            || !Float.isFinite(posX) || !Float.isFinite(posY) || !Float.isFinite(posZ)) {
            return -1;
        }
        putIntLE(dst, off, entityId);
        putIntLE(dst, off + 4, part);
        putIntLE(dst, off + 8, Float.floatToRawIntBits(clampPoseRot(rotX)));
        putIntLE(dst, off + 12, Float.floatToRawIntBits(clampPoseRot(rotY)));
        putIntLE(dst, off + 16, Float.floatToRawIntBits(clampPoseRot(rotZ)));
        putIntLE(dst, off + 20, Float.floatToRawIntBits(clampPosePos(posX)));
        putIntLE(dst, off + 24, Float.floatToRawIntBits(clampPosePos(posY)));
        putIntLE(dst, off + 28, Float.floatToRawIntBits(clampPosePos(posZ)));
        return MRHI_RES_ENTITY_POSE_ENTRY_BYTES;
    }

    /** Decodes one 32-byte {@link #MRHI_RES_ENTITY_POSE} entry at {@code src[off..off+32]}, or {@code null}. */
    public static EntityPoseEntry decodeEntityPoseEntry(byte[] src, int off) {
        if (src == null || off < 0 || off > src.length - MRHI_RES_ENTITY_POSE_ENTRY_BYTES) {
            return null;
        }
        int entityId = getIntLE(src, off);
        int part = getIntLE(src, off + 4);
        if (entityId == 0 || part < 0 || part >= POSE_PART_COUNT) {
            return null;
        }
        float rx = Float.intBitsToFloat(getIntLE(src, off + 8));
        float ry = Float.intBitsToFloat(getIntLE(src, off + 12));
        float rz = Float.intBitsToFloat(getIntLE(src, off + 16));
        float px = Float.intBitsToFloat(getIntLE(src, off + 20));
        float py = Float.intBitsToFloat(getIntLE(src, off + 24));
        float pz = Float.intBitsToFloat(getIntLE(src, off + 28));
        if (!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz)
            || !Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)) {
            return null;
        }
        return new EntityPoseEntry(
            entityId, part,
            clampPoseRot(rx), clampPoseRot(ry), clampPoseRot(rz),
            clampPosePos(px), clampPosePos(py), clampPosePos(pz)
        );
    }

    /** Decoded 172-byte {@link #MRHI_RES_BANNER_CLOTH} entry (defensive copy of {@code rows}). */
    public record BannerClothEntry(int x, int y, int z, float[] rows) {
        public BannerClothEntry {
            if (rows == null || rows.length != BANNER_CLOTH_ROW_FLOATS) {
                throw new IllegalArgumentException("rows must have length " + BANNER_CLOTH_ROW_FLOATS);
            }
            rows = rows.clone();
        }

        @Override
        public float[] rows() {
            return rows.clone();
        }
    }

    /** Returns {@code true} when {@code v} is finite and within {@code [-4.0, 4.0]}. */
    public static boolean isValidBannerClothValue(float v) {
        return Float.isFinite(v) && v >= -BANNER_CLOTH_MAX_ABS && v <= BANNER_CLOTH_MAX_ABS;
    }

    /** Validates the 16-byte {@link #MRHI_RES_BANNER_CLOTH} header against the exact packet byte length. */
    public static boolean isValidBannerClothHeader(int subop, int flags, int count, int reserved, int totalBytes) {
        if (subop != MRHI_RES_BANNER_CLOTH
            || (flags & ~BANNER_CLOTH_FLAG_VALID_MASK) != 0
            || reserved != 0
            || count < 0
            || count > MRHI_RES_BANNER_CLOTH_MAX_BATCH) {
            return false;
        }
        return totalBytes == MRHI_RES_BANNER_CLOTH_HDR_BYTES + count * MRHI_RES_BANNER_CLOTH_ENTRY_BYTES;
    }

    /** Encodes a 16-byte {@link #MRHI_RES_BANNER_CLOTH} header into {@code dst[off..off+16]}, or {@code -1}. */
    public static int encodeBannerClothHeader(byte[] dst, int off, int flags, int count) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_BANNER_CLOTH_HDR_BYTES
            || (flags & ~BANNER_CLOTH_FLAG_VALID_MASK) != 0
            || count < 0 || count > MRHI_RES_BANNER_CLOTH_MAX_BATCH) {
            return -1;
        }
        putIntLE(dst, off, MRHI_RES_BANNER_CLOTH);
        putIntLE(dst, off + 4, flags);
        putIntLE(dst, off + 8, count);
        putIntLE(dst, off + 12, 0);
        return MRHI_RES_BANNER_CLOTH_HDR_BYTES;
    }

    /** Encodes one 172-byte {@link #MRHI_RES_BANNER_CLOTH} entry into {@code dst[off..off+172]}, or {@code -1}. */
    public static int encodeBannerClothEntry(byte[] dst, int off, int x, int y, int z, float[] rows) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_BANNER_CLOTH_ENTRY_BYTES
            || rows == null || rows.length < BANNER_CLOTH_ROW_FLOATS) {
            return -1;
        }
        for (int i = 0; i < BANNER_CLOTH_ROW_FLOATS; i++) {
            if (!isValidBannerClothValue(rows[i])) {
                return -1;
            }
        }
        putIntLE(dst, off, x);
        putIntLE(dst, off + 4, y);
        putIntLE(dst, off + 8, z);
        for (int i = 0; i < BANNER_CLOTH_ROW_FLOATS; i++) {
            putIntLE(dst, off + 12 + i * 4, Float.floatToRawIntBits(rows[i]));
        }
        return MRHI_RES_BANNER_CLOTH_ENTRY_BYTES;
    }

    /** Decodes one 172-byte {@link #MRHI_RES_BANNER_CLOTH} entry at {@code src[off..off+172]}, or {@code null}. */
    public static BannerClothEntry decodeBannerClothEntry(byte[] src, int off) {
        if (src == null || off < 0 || off > src.length - MRHI_RES_BANNER_CLOTH_ENTRY_BYTES) {
            return null;
        }
        float[] rows = new float[BANNER_CLOTH_ROW_FLOATS];
        for (int i = 0; i < BANNER_CLOTH_ROW_FLOATS; i++) {
            float v = Float.intBitsToFloat(getIntLE(src, off + 12 + i * 4));
            if (!isValidBannerClothValue(v)) {
                return null;
            }
            rows[i] = v;
        }
        return new BannerClothEntry(getIntLE(src, off), getIntLE(src, off + 4), getIntLE(src, off + 8), rows);
    }

    /** Decoded 56-byte {@link #MRHI_RES_BLOCK_ENTITY_POSE} entry (with normalized quaternion). */
    public record BlockEntityPoseEntry(
        int dim, int x, int y, int z,
        float pivotX, float pivotY, float pivotZ,
        float rotX, float rotY, float rotZ, float rotW,
        float offX, float offY, float offZ
    ) {}

    /** Returns {@code true} when {@code v} is finite and within {@code [-16.0, 16.0]}. */
    public static boolean isValidBlockEntityPosePivot(float v) {
        return Float.isFinite(v) && v >= -BE_POSE_PIVOT_MAX_BLOCKS && v <= BE_POSE_PIVOT_MAX_BLOCKS;
    }

    /** Returns {@code true} when {@code v} is finite and within {@code [-16.0, 16.0]}. */
    public static boolean isValidBlockEntityPoseOffset(float v) {
        return Float.isFinite(v) && v >= -BE_POSE_POS_MAX_BLOCKS && v <= BE_POSE_POS_MAX_BLOCKS;
    }

    /**
     * Returns {@code true} when {@code (qx, qy, qz, qw)} is finite and
     * {@code |len^2 - 1.0| <= BE_POSE_QUAT_LEN_SQ_TOL} (evaluated in {@code double} to avoid overflow).
     */
    public static boolean isValidBlockEntityPoseQuat(float qx, float qy, float qz, float qw) {
        if (!Float.isFinite(qx) || !Float.isFinite(qy) || !Float.isFinite(qz) || !Float.isFinite(qw)) {
            return false;
        }
        double lenSq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        return Double.isFinite(lenSq) && Math.abs(lenSq - 1.0) <= (double) BE_POSE_QUAT_LEN_SQ_TOL;
    }

    /** Validates all 10 float arguments of a block entity pose offset. */
    public static boolean isValidBlockEntityPoseArgs(
        float px, float py, float pz,
        float qx, float qy, float qz, float qw,
        float ox, float oy, float oz
    ) {
        return isValidBlockEntityPosePivot(px)
            && isValidBlockEntityPosePivot(py)
            && isValidBlockEntityPosePivot(pz)
            && isValidBlockEntityPoseOffset(ox)
            && isValidBlockEntityPoseOffset(oy)
            && isValidBlockEntityPoseOffset(oz)
            && isValidBlockEntityPoseQuat(qx, qy, qz, qw);
    }

    /** Validates the 16-byte {@link #MRHI_RES_BLOCK_ENTITY_POSE} header against the exact packet byte length. */
    public static boolean isValidBlockEntityPoseHeader(int subop, int flags, int count, int reserved, int totalBytes) {
        if (subop != MRHI_RES_BLOCK_ENTITY_POSE
            || (flags & ~BE_POSE_FLAG_VALID_MASK) != 0
            || reserved != 0
            || count < 0
            || count > MRHI_RES_BLOCK_ENTITY_POSE_MAX_BATCH) {
            return false;
        }
        return totalBytes == MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES + count * MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES;
    }

    /** Encodes a 16-byte {@link #MRHI_RES_BLOCK_ENTITY_POSE} header into {@code dst[off..off+16]}, or {@code -1}. */
    public static int encodeBlockEntityPoseHeader(byte[] dst, int off, int flags, int count) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES
            || (flags & ~BE_POSE_FLAG_VALID_MASK) != 0
            || count < 0 || count > MRHI_RES_BLOCK_ENTITY_POSE_MAX_BATCH) {
            return -1;
        }
        putIntLE(dst, off, MRHI_RES_BLOCK_ENTITY_POSE);
        putIntLE(dst, off + 4, flags);
        putIntLE(dst, off + 8, count);
        putIntLE(dst, off + 12, 0);
        return MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES;
    }

    /**
     * Encodes one 56-byte {@link #MRHI_RES_BLOCK_ENTITY_POSE} entry into {@code dst[off..off+56]},
     * normalizing the quaternion, or returns {@code -1} when invalid.
     */
    public static int encodeBlockEntityPoseEntry(
        byte[] dst, int off,
        int dim, int x, int y, int z,
        float px, float py, float pz,
        float qx, float qy, float qz, float qw,
        float ox, float oy, float oz
    ) {
        if (dst == null || off < 0 || off > dst.length - MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES
            || !isValidBlockEntityPoseArgs(px, py, pz, qx, qy, qz, qw, ox, oy, oz)) {
            return -1;
        }
        double lenSq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        double inv = 1.0 / Math.sqrt(lenSq);
        putIntLE(dst, off, dim);
        putIntLE(dst, off + 4, x);
        putIntLE(dst, off + 8, y);
        putIntLE(dst, off + 12, z);
        putIntLE(dst, off + 16, Float.floatToRawIntBits(px));
        putIntLE(dst, off + 20, Float.floatToRawIntBits(py));
        putIntLE(dst, off + 24, Float.floatToRawIntBits(pz));
        putIntLE(dst, off + 28, Float.floatToRawIntBits((float) (qx * inv)));
        putIntLE(dst, off + 32, Float.floatToRawIntBits((float) (qy * inv)));
        putIntLE(dst, off + 36, Float.floatToRawIntBits((float) (qz * inv)));
        putIntLE(dst, off + 40, Float.floatToRawIntBits((float) (qw * inv)));
        putIntLE(dst, off + 44, Float.floatToRawIntBits(ox));
        putIntLE(dst, off + 48, Float.floatToRawIntBits(oy));
        putIntLE(dst, off + 52, Float.floatToRawIntBits(oz));
        return MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES;
    }

    /**
     * Decodes one 56-byte {@link #MRHI_RES_BLOCK_ENTITY_POSE} entry at {@code src[off..off+56]},
     * normalizing the quaternion, or returns {@code null} when invalid.
     */
    public static BlockEntityPoseEntry decodeBlockEntityPoseEntry(byte[] src, int off) {
        if (src == null || off < 0 || off > src.length - MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES) {
            return null;
        }
        float px = Float.intBitsToFloat(getIntLE(src, off + 16));
        float py = Float.intBitsToFloat(getIntLE(src, off + 20));
        float pz = Float.intBitsToFloat(getIntLE(src, off + 24));
        float qx = Float.intBitsToFloat(getIntLE(src, off + 28));
        float qy = Float.intBitsToFloat(getIntLE(src, off + 32));
        float qz = Float.intBitsToFloat(getIntLE(src, off + 36));
        float qw = Float.intBitsToFloat(getIntLE(src, off + 40));
        float ox = Float.intBitsToFloat(getIntLE(src, off + 44));
        float oy = Float.intBitsToFloat(getIntLE(src, off + 48));
        float oz = Float.intBitsToFloat(getIntLE(src, off + 52));
        if (!isValidBlockEntityPoseArgs(px, py, pz, qx, qy, qz, qw, ox, oy, oz)) {
            return null;
        }
        double lenSq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        double inv = 1.0 / Math.sqrt(lenSq);
        return new BlockEntityPoseEntry(
            getIntLE(src, off), getIntLE(src, off + 4), getIntLE(src, off + 8), getIntLE(src, off + 12),
            px, py, pz,
            (float) (qx * inv), (float) (qy * inv), (float) (qz * inv), (float) (qw * inv),
            ox, oy, oz
        );
    }

    /** Decodes a 36-byte {@link #MGM1_OP_RENDERED_SECTIONS_EPOCH} record, or {@code null} if invalid. */
    public static RenderedSectionsMeta decodeRenderedSectionsEpoch(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MGM1_RENDERED_SECTIONS_EPOCH_BYTES || off > src.length - len) {
            return null;
        }
        if (getIntLE(src, off) != MGM1_MAGIC || getIntLE(src, off + 4) != MGM1_OP_RENDERED_SECTIONS_EPOCH) {
            return null;
        }
        int p = off + MGM1_HEADER_BYTES;
        return new RenderedSectionsMeta(
            getLongLE(src, p),
            getIntLE(src, p + 8),
            getIntLE(src, p + 12),
            getIntLE(src, p + 16),
            (short) getShortLE(src, p + 20),
            getShortLE(src, p + 22) & 0xFFFF,
            getShortLE(src, p + 24) & 0xFFFF,
            getShortLE(src, p + 26) & 0xFFFF
        );
    }

    /** Writes a 64-byte {@code MRS2} header into {@code dst[0..64)} (with even {@code seq}). */
    public static boolean encodeMrs2Header(
        byte[] dst, long seq, long epoch, int dim, int centerCx, int centerCz,
        int minSectionY, int sectionCount, int radius
    ) {
        if (dst == null || dst.length < MRS2_HEADER_BYTES) {
            return false;
        }
        java.util.Arrays.fill(dst, 0, MRS2_HEADER_BYTES, (byte) 0);
        putIntLE(dst, 0, MRS2_MAGIC);
        putShortLE(dst, 4, MRS2_VERSION);
        putShortLE(dst, 6, MRS2_GRID_SIZE);
        putLongLE(dst, MRS2_OFF_SEQ, seq);
        putLongLE(dst, 16, epoch);
        putIntLE(dst, 24, dim);
        putIntLE(dst, 28, centerCx);
        putIntLE(dst, 32, centerCz);
        putShortLE(dst, 36, minSectionY);
        putShortLE(dst, 38, Math.max(0, Math.min(MRS2_MAX_SECTIONS, sectionCount)));
        putShortLE(dst, 40, Math.max(0, Math.min(MRS2_MAX_RADIUS, radius)));
        return true;
    }

    /** Encodes a full {@code 131,136}-byte {@code MRS2} snapshot from a {@code 128 * 128} {@code long[]} grid. */
    public static boolean encodeMrs2Snapshot(
        byte[] dst, long seq, long epoch, int dim, int centerCx, int centerCz,
        int minSectionY, int sectionCount, int radius, long[] masks
    ) {
        if (dst == null || dst.length < MRS2_TOTAL_BYTES
            || masks == null || masks.length < MRS2_GRID_SIZE * MRS2_GRID_SIZE) {
            return false;
        }
        encodeMrs2Header(dst, seq, epoch, dim, centerCx, centerCz, minSectionY, sectionCount, radius);
        int n = MRS2_GRID_SIZE * MRS2_GRID_SIZE;
        for (int i = 0; i < n; i++) {
            putLongLE(dst, MRS2_HEADER_BYTES + (i << 3), masks[i]);
        }
        return true;
    }

    /**
     * Packs a {@code 128 x 128} {@code long[]} column bitmask grid into a {@code 128 x 256}
     * {@code RGBA8_UNORM} byte buffer ({@code 131,072} bytes, 2 rows per column Z:
     * row {@code 2*gz} holds bits {@code 0..31} LE, row {@code 2*gz + 1} holds bits {@code 32..63} LE).
     */
    public static void packSeamMaskRgba8(long[] masks, java.nio.ByteBuffer dst) {
        if (masks == null || masks.length < MRS2_GRID_SIZE * MRS2_GRID_SIZE
            || dst == null || dst.capacity() < SEAM_TEX_BYTES) {
            throw new IllegalArgumentException("Invalid seam mask buffer dimensions");
        }
        dst.clear();
        dst.order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int gz = 0; gz < MRS2_GRID_SIZE; gz++) {
            int rowBase = gz * MRS2_GRID_SIZE;
            for (int gx = 0; gx < MRS2_GRID_SIZE; gx++) {
                dst.putInt((int) masks[rowBase + gx]);
            }
            for (int gx = 0; gx < MRS2_GRID_SIZE; gx++) {
                dst.putInt((int) (masks[rowBase + gx] >>> 32));
            }
        }
        dst.flip();
    }

    /**
     * Exact CPU mirror of the GLSL {@code isSeamMasked} {@code texelFetch} decode on a packed
     * {@code 128 x 256} {@code RGBA8_UNORM} buffer (for unit tests and invariants).
     */
    public static boolean sampleSeamMaskRgba8(java.nio.ByteBuffer rgba8, int gx, int gz, int bitY) {
        if (gx < 0 || gx >= MRS2_GRID_SIZE || gz < 0 || gz >= MRS2_GRID_SIZE
            || bitY < 0 || bitY >= MRS2_MAX_SECTIONS) {
            return false;
        }
        int row = (gz << 1) + (bitY >= 32 ? 1 : 0);
        int bitInWord = bitY & 31;
        int ch = bitInWord >>> 3;
        int byteOff = (row * SEAM_TEX_WIDTH + gx) * 4 + ch;
        int raw = rgba8.get(byteOff) & 0xFF;
        // Simulate RGBA8_UNORM -> float -> floor(c * 255.0 + 0.5).
        float unorm = raw / 255.0f;
        int decoded = Math.max(0, Math.min(255, (int) Math.floor(unorm * 255.0f + 0.5f)));
        return ((decoded >>> (bitInWord & 7)) & 1) != 0;
    }

    /** Decodes a 56-byte {@link #MRHI_RES_FOG_OVERRIDE} little-endian {@link java.nio.ByteBuffer}. */
    public static FogOverrideSpec decodeMrhiFogOverride(java.nio.ByteBuffer bb) {
        if (bb == null || bb.remaining() < MRHI_RES_FOG_OVERRIDE_BYTES) {
            return null;
        }
        int base = bb.position();
        if (bb.getInt(base) != MRHI_RES_FOG_OVERRIDE) {
            return null;
        }
        int rawFluid = bb.getInt(base + 4) & FOG_FLAG_FIELDS_MASK;
        int p = base + 8;
        int mask = bb.getInt(p);
        int fluidMask = rawFluid;
        if (fluidMask == 0 && (mask & FOG_FLAG_INCLUDE_FLUID) != 0) {
            fluidMask = mask & FOG_FLAG_FIELDS_MASK;
        }
        FogOverrideSpec ov = new FogOverrideSpec(
            mask,
            fluidMask,
            bb.getFloat(p + 4),
            bb.getFloat(p + 8),
            bb.getFloat(p + 12),
            bb.getFloat(p + 16),
            bb.getFloat(p + 20),
            bb.getFloat(p + 24),
            bb.getFloat(p + 28),
            bb.getFloat(p + 32),
            bb.getFloat(p + 36),
            bb.getFloat(p + 40),
            bb.getFloat(p + 44)
        );
        return isValidFogOverride(ov) ? ov : null;
    }

    /** Returns the unsigned 16-bit little-endian integer at {@code b[off..off+2)}. */
    public static int getShortLE(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    /** Writes the low 16 bits of {@code v} in little-endian order at {@code b[off..off+2)}. */
    public static void putShortLE(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    public static int getIntLE(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    public static long getLongLE(byte[] b, int off) {
        return (getIntLE(b, off) & 0xFFFF_FFFFL) | ((long) getIntLE(b, off + 4) << 32);
    }

    public static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    public static void putLongLE(byte[] b, int off, long v) {
        putIntLE(b, off, (int) v);
        putIntLE(b, off + 4, (int) (v >>> 32));
    }
}