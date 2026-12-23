package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.VesselRuntime;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Unified lifecycle manager for all Marrow {@code hostcore} components across
 * Minecraft 1.7.10, 1.21.1, and 26.1.2 (Java 8..21 JNI and Java 22+ FFM).
 *
 * <p>Owns the 4096-byte, 128-byte-aligned {@code HostFrame}, five disjoint
 * cache-line-padded SPSC rings ({@link DualSpscRing.DualDomainRings}), the
 * rate-limited {@link HostDiagRing}, mappings, declarative {@code MCPT1} patch
 * table, persistent {@link TransformCache}, and all host-side gameplay/render
 * synchronization helpers. Client/render commands and server commands are
 * drained exclusively on their respective domain rings without cross-thread
 * contention.
 */
public final class HostCoreRuntime {
    /** Maximum number of mounted {@code .clot} image slots ({@code 0..15}). */
    public static final int MAX_CLOT_SLOTS = 16;

    /** Maximum byte size for streamed Minecraft font PNG textures (2 MiB, supporting HD 512x512 packs). */
    public static final int MAX_FONT_PNG_BYTES = 2_097_152;

    /** Maximum byte size for streamed Minecraft {@code default.json} font provider descriptors (512 KiB). */
    public static final int MAX_FONT_JSON_BYTES = 524_288;

    /** Native config key carrying lowercase hex of {@code assets/minecraft/textures/font/ascii.png}. */
    public static final String CFG_MC_FONT_ASCII_HEX = "ui.mc_font_ascii_hex";

    /** Native config key carrying lowercase hex of {@code assets/minecraft/textures/font/nonlatin_european.png}. */
    public static final String CFG_MC_FONT_NONLATIN_HEX = "ui.mc_font_nonlatin_hex";

    /** Native config key carrying lowercase hex of {@code assets/minecraft/font/default.json}. */
    public static final String CFG_MC_FONT_DEFAULT_JSON_HEX = "ui.mc_font_default_json_hex";

    /** Native config key carrying lowercase hex of {@code assets/minecraft/font/include/default.json}. */
    public static final String CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX = "ui.mc_font_include_default_json_hex";

    /** Native config key toggling server-side JEI cheat/utility actions (fail-closed {@code false}). */
    public static final String CFG_JEI_CHEAT_MODE = "jei.cheat_mode";

    /** Canonical XXH64 channel hash for {@link VanillaJeiTransferBridge#RECIPE_TRANSFER_CHANNEL}. */
    public static final long CHANNEL_HASH_RECIPE_TRANSFER =
        Xxh64.hash(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);

    /** Canonical XXH64 channel hash for {@link VanillaJeiTransferBridge#UTILITY_CHANNEL}. */
    public static final long CHANNEL_HASH_JEI_UTILITY =
        Xxh64.hash(VanillaJeiTransferBridge.UTILITY_CHANNEL);

    /** Native config key carrying the absolute path of the running {@code minecraft-*.jar}. */
    public static final String CFG_MC_JAR_PATH = "ui.mc_jar_path";

    /** Native config key reporting whether draw-scoped G-buffer geometry rendered this frame. */
    public static final String CFG_BLOODSTREAM_GEOM_DRAWN = "bloodstream.geom_drawn";

    /** Config key carrying {@link HostDiagRing#problemsJson} to the runtime, which serves it as {@code host_diag} in {@code GET /state}. */
    static final String CFG_HOST_DIAG = "host.diag";
    private static final int MAX_PUBLISHED_DIAG_CODES = 16;

    /** Native config key toggling vanilla directional block shading bypass ({@code "1"} = disabled). */
    public static final String CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED = "bloodstream.old_lighting_disabled";

    static final String CHANNEL_MARROW_RAW = "marrow:raw";
    static final int NET_TARGET_BROADCAST = 0xFFFFFFFF;
    static final int NET_TARGET_TRACKING = 0x80000000;

    /** Native config key publishing the retained off-heap {@code MMD2} model pack region descriptor. */
    public static final String CFG_VESSEL_MMDL2_REGION = "vessel.mmdl2_region";

    /** Relative byte offset of {@code BloodUbo.extra[22]} ({@code [r, g, b, a]: f32[4]}, host {@code 0xCE0..0xCEF}). */
    static final long UBO_EXTRA_TERRAIN_FOG_COLOR = 1760L;

    /** Relative byte offset of {@code BloodUbo.extra[23]} ({@code [start: f32, end: f32, shape: i32, valid: u32]}, host {@code 0xCF0..0xCFF}). */
    static final long UBO_EXTRA_TERRAIN_FOG_RANGE = 1776L;

    /** Spherical terrain linear fog shape ({@code gpu.TERRAIN_FOG_SHAPE_SPHERICAL}). */
    static final int TERRAIN_FOG_SHAPE_SPHERICAL = 0;

    /** Cylindrical terrain linear fog shape ({@code gpu.TERRAIN_FOG_SHAPE_CYLINDRICAL}). */
    static final int TERRAIN_FOG_SHAPE_CYLINDRICAL = 1;

    /**
     * Native config key publishing the off-heap {@code MCD1} component delta {@link DualSpscRing}
     * descriptor formatted as {@code "<addr>:<len>"} (unsigned decimal byte address and total
     * mapped region byte length).
     */
    public static final String CFG_COMPONENT_DELTA_RING = "marrow.component_delta_ring";

    /** Circular data byte capacity of the off-heap {@code MCD1} component delta ring ({@code 256 KiB}). */
    public static final long COMPONENT_DELTA_RING_CAPACITY = 256L * 1024L;

    /**
     * Native config key publishing the off-heap vanilla-container {@link HostAbi#CMD_PORT_MIRROR_SYNC}
     * {@link DualSpscRing} descriptor formatted as {@code "<addr>:<len>"}.
     */
    public static final String CFG_PORT_MIRROR_RING = "marrow.port_mirror_ring";

    /** Circular data byte capacity of the off-heap vanilla port mirror ring ({@code 256 KiB}). */
    public static final long PORT_MIRROR_RING_CAPACITY = 256L * 1024L;

    /**
     * Native config key publishing the retained dense UTF-8 LF-delimited
     * {@code Block.BLOCK_STATE_REGISTRY} off-heap region formatted as {@code "<addr>:<len>"}.
     */
    public static final String CFG_SHADER_BLOCK_STATES_REGION = "shader.block_states_region";

    /** Native config key carrying lowercase hex of host-exported vanilla {@code MRC2} recipes. */
    public static final String CFG_VANILLA_RECIPES_MRC2_HEX = "ui.vanilla_recipes_mrc2_hex";

    /** Native config key carrying lowercase hex of host-exported vanilla {@code MTAG} item tags. */
    public static final String CFG_VANILLA_TAGS_MTAG_HEX = "ui.vanilla_tags_mtag_hex";

    private static final String FONT_ASCII_REL_PATH = "textures/font/ascii.png";
    private static final String FONT_ASCII_FULL_PATH = "assets/minecraft/" + FONT_ASCII_REL_PATH;
    private static final String FONT_NONLATIN_REL_PATH = "textures/font/nonlatin_european.png";
    private static final String FONT_DEFAULT_JSON_REL_PATH = "font/default.json";
    private static final String FONT_INCLUDE_DEFAULT_JSON_REL_PATH = "font/include/default.json";
    private static final String MOJANG_MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String MOJANG_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    private static final String MOJANG_RENDER_GLOBAL = "net/minecraft/client/renderer/RenderGlobal";
    private static final String MOJANG_IDENTIFIER = "net/minecraft/resources/Identifier";
    private static final String MOJANG_RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    private static final String MOJANG_RESOURCE_MANAGER = "net/minecraft/server/packs/resources/ResourceManager";
    private static final String MOJANG_RESOURCE_PROVIDER = "net/minecraft/server/packs/resources/ResourceProvider";
    private static final String MOJANG_RESOURCE = "net/minecraft/server/packs/resources/Resource";
    private static final String MOJANG_LEGACY_RESOURCE_LOCATION = "net/minecraft/util/ResourceLocation";
    private static final String MOJANG_IRESOURCE_MANAGER = "net/minecraft/client/resources/IResourceManager";
    private static final String MOJANG_IRESOURCE = "net/minecraft/client/resources/IResource";
    private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();

    /** Maximum number of {@code .clot} sections in the fixed 256-byte directory. */
    public static final int CLOT_MAX_SECTIONS = 16;

    /** Minimum canonical {@code .clot} section count. */
    public static final int CLOT_MIN_SECTIONS = 10;

    /** {@code .clot} header byte size ({@code 0x000..0x03F}). */
    public static final int CLOT_HEADER_BYTES = 64;

    /** {@code .clot} combined header + directory byte size ({@code 0x000..0x13F}). */
    public static final int CLOT_HEADER_AND_DIR_BYTES = 320;

    /** {@code .clot} section index for tagged binary registry subtables. */
    public static final int SECT_BIN_TABLES = 5;

    /** {@code .clot} section index for SoA class-patch table. */
    public static final int SECT_CLASS_PATCHES = 6;

    /** {@code .clot} section index for immutable 64-byte-padded data arena. */
    public static final int SECT_DATA_ARENA = 9;

    /** {@code .clot} section index for declarative content definitions ({@code MCNT}/{@code MTAG}). */
    public static final int SECT_CONTENT_DEFS = 10;

    /** {@code .clot} section index for compiled recipe graphs ({@code MRCP} v2 / {@code MRC2}). */
    public static final int SECT_RECIPE_GRAPH = 11;

    /** Little-endian FourCC for embedded {@code MVMAP} v1 symbol table ({@code "MMAP"}). */
    public static final int FOURCC_MMAP = 0x50414D4D;

    /** Canonical class-patch key storing the compiled {@code MCPT1} patch table. */
    public static final String MCPT1_PATCH_ENTRY_NAME = "marrow/mcpt1";

    /** Optional {@code marrow_query} kind probing the 8-byte native ABI schema hash. */
    public static final long QUERY_ABI_SCHEMA_HASH = 13L;

    /** Compiled ABI schema hash fingerprint verified against {@link HostAbi#ABI_SCHEMA_HASH}. */
    public static final long COMPILED_ABI_SCHEMA_HASH = 0xDDF946659267068CL;

    /** Fixed 24-byte payload header length for {@link HostAbi#CMD_PORT_MIRROR_SYNC}. */
    public static final int CMD_PORT_MIRROR_HEADER_BYTES = 24;

    /** Fixed 16-byte payload header length for {@link HostAbi#CMD_COMPONENT_INTERN}. */
    public static final int CMD_COMPONENT_INTERN_HEADER_BYTES = 16;

    /** Fixed 16-byte payload length for {@link HostAbi#CMD_OPEN_SCREEN}: player:u16, screen:u16, dim:i32, pos64:u64. */
    public static final int CMD_OPEN_SCREEN_BYTES = 16;

    /** Fixed 16-byte payload length for {@link HostAbi#CMD_EFFECT_SYNC}. */
    public static final int CMD_EFFECT_SYNC_BYTES = 16;

    /** Flag bit on {@link HostAbi#CMD_OPEN_SCREEN} selecting open ({@code 1}) vs close ({@code 0}). */
    public static final int OPEN_SCREEN_FLAG_OPEN = 1 << 0;

    /** Flag bit on {@link HostAbi#CMD_PORT_MIRROR_SYNC} requesting removal when {@code slot_count == 0}. */
    public static final int PORT_SYNC_FLAG_REMOVE = 1 << 0;

    /** Elapsed HUD silence threshold (500 ms) before {@link #onClientTick} falls back to {@code pollControl} when minimized. */
    public static final long HUD_POLL_FALLBACK_NANOS = 500_000_000L;

    /** Extended HUD silence threshold (5 s) before {@link #onClientTick} falls back to {@code pollControl} on a visible framebuffer. */
    public static final long HUD_POLL_ACTIVE_FALLBACK_NANOS = 5_000_000_000L;

    /** Default {@link TransformCache} stage tag when callers do not specify a transformer stage. */
    public static final String CACHE_STAGE_DEFAULT = "default";

    /** {@link TransformCache} stage tag for Minecraft 1.7.10 adapter patches. */
    public static final String CACHE_STAGE_MC17 = "mc17";

    /** {@link TransformCache} stage tag for Minecraft 1.21.1 adapter patches. */
    public static final String CACHE_STAGE_MC21 = "mc21";

    /** {@link TransformCache} stage tag for Minecraft 26.1.2 adapter patches. */
    public static final String CACHE_STAGE_MC26 = "mc26";

    /** {@link TransformCache} stage tag for declarative {@code MCPT1} mod patches. */
    public static final String CACHE_STAGE_MCPT = "mcpt";

    private static final byte[] CACHE_DIGEST_DOMAIN = { 'M', 'R', 'W', 'M', 'D', 0, 0, 2 };
    private static final long MAX_QUERY_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_BLOCK_ENTITY_LUT_BYTES = 16L * 1024L * 1024L;
    private static final int MAX_DRAIN_PER_CALL = 1024;
    private static final int SCRATCH_CMD_BYTES = 65536;
    private static final int NATIVE_DIAG_HEADER_BYTES = 8;
    private static final byte[] CLOT_MAGIC = { 'C', 'L', 'O', 'T', 'I', 'M', 'G', '1' };
    private static final byte[] MVMAP_MAGIC = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
    private static final int CLOT_PATCH_STRIDE = 28;
    private static final int CLOT_FORMAT_VERSION = 1;
    private static final int CLOT_MAX_BIN_ENTRIES = 1024;

    /** Resolves the full 32-bit interned {@code meta_id} for a host item stack ({@code 0} when null or empty). */
    @FunctionalInterface
    public interface HeldStackMetaResolver {
        /** Returns the interned {@code meta_id} for {@code stack}, or {@code 0} when null or without metadata. */
        int resolveStackMetaId(Object stack);
    }

    /** Observer receiving validated inventory mutations and host-executed server commands. */
    public interface ServerCommandListener {
        /** Called when an inventory command on {@code serverCmd} passes player/meta_id validation. */
        default void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand command) {}

        /**
         * Validates and applies an inventory command on the host side before {@link HostCoreRuntime}
         * commits {@link HostAbi#CMD_SET_PLAYER_SLOT} or {@link HostAbi#CMD_SET_CARRIED} to the
         * {@link PlayerInvSync} mirror.
         *
         * <p>Return {@code true} only when the host explicitly accepted and applied the mutation
         * without syncing the mirror itself so {@link HostCoreRuntime} commits it afterward. Return
         * {@code false} when the host rejected the mutation (unknown item, missing player, out of
         * bounds slot, or deferred/self-synced adapter execution) so the mirror is never
         * transiently overwritten before validation.
         */
        default boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
            onValidatedInventoryCommand(command);
            return false;
        }

        /**
         * Called for other server-domain commands not handled internally by {@link HostCoreRuntime}.
         * Return {@code true} if handled.
         */
        default boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
            return false;
        }
    }

    /** Observer receiving host-executed client-domain commands. */
    public interface ClientCommandListener {
        /**
         * Called when a validated {@link HostAbi#CMD_OPEN_SCREEN} command arrives on {@code clientCmd}.
         *
         * @param player   unsigned 16-bit player index from payload bytes {@code 0..1}.
         * @param screenId unsigned 16-bit screen identifier from payload bytes {@code 2..3}.
         * @param dim      signed 32-bit dimension identifier from payload bytes {@code 4..7}.
         * @param pos64    64-bit packed block position from payload bytes {@code 8..15}.
         * @param open     {@code true} when opening ({@code (flags & 1) != 0}), {@code false} when closing.
         */
        default void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {}

        /**
         * Called for client-domain commands not handled internally by {@link HostCoreRuntime}.
         * Return {@code true} if handled.
         */
        boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length);
    }

    /** Server-authoritative recipe ingredient list and grid dimensions for a vanilla JEI transfer. */
    public static final class ResolvedJeiRecipe {
        public final VanillaJeiTransferBridge.RecipeSlot[] slots;
        public final int width;
        public final int height;

        public ResolvedJeiRecipe(VanillaJeiTransferBridge.RecipeSlot[] slots, int width, int height) {
            this.slots = slots != null ? slots.clone() : new VanillaJeiTransferBridge.RecipeSlot[0];
            this.width = width;
            this.height = height;
        }
    }

    /** Resolves a server-authoritative recipe for a vanilla JEI {@code [+]} transfer request. */
    public interface JeiRecipeResolver {
        ResolvedJeiRecipe resolveRecipe(
            int recipeId,
            long categoryHash,
            VanillaJeiTransferBridge.VanillaMenuLayout layout
        );
    }

    /** Handles decoded JEI custom-payload bytes routed from {@code PacketArena} C2S on the server thread. */
    public interface JeiPayloadHandler {
        boolean onJeiPayload(long senderPlayerId, String channel, byte[] payload, int off, int len);
    }

    /**
     * Gate consulted before {@link #drainJeiC2sPackets()} pops a {@code marrow:recipe_transfer}
     * packet for {@link VanillaJeiTransferBridge}. Returning {@code false} leaves the packet
     * untouched so Blood mod screens (RS2, Mekanism, Ember) can consume it instead.
     */
    public interface JeiTransferGate {
        boolean allowsVanillaRecipeTransfer(long senderPlayerId);
    }

    /** Immutable host-extracted vanilla recipe descriptor for compact {@code MRC2} encoding. */
    public static final class ExportedRecipe {
        public final long recipeIdHash;
        public final long typeHash;
        public final int kind;
        public final int width;
        public final int height;
        public final int durationTicks;
        public final float experience;
        public final long[][] slotAtomHashes;
        public final int[] patternCells;
        public final long outputItemHash;
        public final int outputCount;

        public ExportedRecipe(
            long recipeIdHash,
            long typeHash,
            int kind,
            int width,
            int height,
            int durationTicks,
            float experience,
            long[][] slotAtomHashes,
            int[] patternCells,
            long outputItemHash,
            int outputCount
        ) {
            this.recipeIdHash = recipeIdHash;
            this.typeHash = typeHash;
            this.kind = kind;
            this.width = width;
            this.height = height;
            this.durationTicks = durationTicks;
            this.experience = experience;
            this.slotAtomHashes = slotAtomHashes;
            this.patternCells = patternCells;
            this.outputItemHash = outputItemHash;
            this.outputCount = outputCount;
        }
    }

    /** Host-side transport delivering server-to-client custom payloads to a connected player. */
    public interface NetS2cSender {
        boolean sendS2c(long playerEntityId, String channel, byte[] payload, int off, int len);
    }

    private final NativeBackend backend;
    private final Path gameDir;
    private final int mcVersion;
    private final boolean headless;
    private final boolean agentEnabled;
    private final boolean dedicatedServer;
    private final long startNs;
    private final WorldLoadAccel.PhaseTracker worldLoadPhases = WorldLoadAccel.phases();
    private final WorldLoadAccel.FrameSpikeTracker frameSpikeTracker = new WorldLoadAccel.FrameSpikeTracker();
    private long lastSpikeFrameNs;
    private final long eventRingCap;
    private final long cmdRingCap;
    private final long diagRingCap;
    private volatile OffHeapRegion hostFrame;
    private final Object ringRebindLock = new Object();
    private volatile DualSpscRing.DualDomainRings rings;
    private static final int MAX_LOCAL_S2C_QUEUE = 1024;
    private static final class LocalS2cPacket {
        final long chanHash;
        final int targetOrPlayerId;
        final byte[] body;
        LocalS2cPacket(long chanHash, int targetOrPlayerId, byte[] body) {
            this.chanHash = chanHash;
            this.targetOrPlayerId = targetOrPlayerId;
            this.body = body;
        }
    }
    private final Object packetArenaLock = new Object();
    private volatile OffHeapRegion packetArena;
    private final ArrayDeque<LocalS2cPacket> localS2cQueue = new ArrayDeque<LocalS2cPacket>();
    private volatile boolean pendingS2cNotify;
    private final Object queryLock = new Object();
    private volatile OffHeapRegion queryBuf;
    private volatile boolean offHeapAddressesReady;
    private volatile boolean offHeapRebindFailed;
    private final HostDiagRing diagRing;

    private final WorldEventGate worldEventGate;
    private final ComponentInternBridge componentBridge;
    private final AtomicLong componentBridgeEpoch = new AtomicLong();
    private final Object componentDeltaPublishLock = new Object();
    private final Object componentDeltaLock = new Object();
    private volatile DualSpscRing componentDeltaRing;
    private volatile boolean componentDeltaPublishPending;
    private long componentDeltaPublishedAddr;
    private long componentDeltaPublishedLen;
    private final Object portMirrorPublishLock = new Object();
    private final Object portMirrorLock = new Object();
    private volatile DualSpscRing portMirrorRing;
    private volatile boolean portMirrorPublishPending;
    private long portMirrorPublishedAddr;
    private long portMirrorPublishedLen;
    private final Object blockStatesRegionLock = new Object();
    private OffHeapRegion blockStatesRegion;
    private long blockStatesPublishedAddr;
    private int blockStatesPublishedLen;
    private boolean blockStatesPublished;
    private final ComponentInternBridge.DeltaSink componentDeltaSink =
        new ComponentInternBridge.DeltaSink() {
            @Override
            public boolean onDelta(long channelHash, int metaId, byte[] frame, int offset, int length) {
                return enqueueComponentDelta(metaId, frame, offset, length);
            }
        };
    private final PlayerInvSync playerInvSync;
    private final PortMirrorContainer.Store portStore;
    private final InputDpiNormalizer inputNormalizer;
    private final RenderFrameSync renderFrameSync;
    private final LazyGbufferGlCallbacks gbufferGl;
    private final ShaderGbufferBridge gbufferBridge;
    private volatile int gbufferShadowFbo;
    private volatile int gbufferMainColorTex;
    private volatile int gbufferMainDepthTex;
    private volatile int gbufferDepthTex1;
    private volatile NativeShaderBridge nativeShaderBridge;
    private long lastNativeShaderSyncFrame = Long.MIN_VALUE;
    private final byte[] shaderStageFbosBytesScratch = new byte[HostAbi.SHADER_STAGE_FBOS_BYTES];
    private final int[] shaderStageFbosScratch = new int[HostAbi.SHADER_STAGE_FBOS_COUNT];
    private final int[] lastShaderStageFbos = new int[HostAbi.SHADER_STAGE_FBOS_COUNT];
    private boolean hasShaderStageFbos;
    private final byte[] shaderPackMetaBytesScratch = new byte[HostAbi.SHADER_PACK_META_BYTES];
    private long lastShaderPackMetaApplyCount = Long.MIN_VALUE;
    private boolean hasShaderPackMeta;
    private volatile int packWaterEntityId;
    private volatile int packLavaEntityId;
    private volatile int blockMapEpoch;
    private volatile int packBlockRuleCount;
    private boolean blockEntityLutQueried;
    private int blockEntityLutQueriedEpoch;
    private volatile boolean hasBlockEntityLut;
    private volatile int blockEntityLutEpoch;
    private volatile short[] cachedBlockEntityLut;
    private byte[] blockEntityLutBytesScratch;
    private short[] blockEntityLutScratch;
    private volatile BlockEntityLutListener blockEntityLutListener;
    private volatile Thread shaderRenderThread;
    private volatile boolean pendingShaderDisable;
    private volatile boolean pendingShaderDisableResetGl;
    private volatile boolean pendingShaderDisableClearFrame;
    private volatile boolean worldGbufferDispatchedThisFrame;
    private volatile boolean worldDeferredDispatchedThisFrame;
    private volatile boolean explicitShaderFogRange;
    private volatile Runnable shaderDisableListener;
    private volatile ShadowPass121Hook shadowPass121Hook;
    private final SoundCommandQueue soundQueue;
    private final VesselAotRuntime.StartupDeduplicator startupDeduplicator;
    private final VirtualPackV2 virtualPack;
    private static final long CHUNK_INGEST_DRAIN_HOOKS =
        HostAbi.HOOK_FRAME_BEGIN
        | HostAbi.HOOK_CLIENT_TICK
        | HostAbi.HOOK_SERVER_TICK
        | HostAbi.HOOK_WORLD_LOAD;
    /**
     * Serializes all {@code ChunkIngestRing} consumers (native draining hooks,
     * {@link #readChunkSection}, {@link #discardPendingChunkIngestRecords}, and shutdown cleanup).
     * Lock order: {@code eventContextLock} / {@code this} -> {@code chunkIngestConsumerLock} -> {@code chunkIngestLock}.
     */
    private final Object chunkIngestConsumerLock = new Object();
    private final Object chunkIngestLock = new Object();
    private volatile OffHeapRegion chunkIngestRing;
    private volatile boolean pendingWorldLoadChunkIngest;
    private final Set<String> registeredNetChannels =
        Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private static final class DestroyDropGuard {
        static final int MAX_DEPTH = 8;
        final Object[] levels = new Object[MAX_DEPTH];
        final long[] pos64s = new long[MAX_DEPTH];
        final boolean[] suppress = new boolean[MAX_DEPTH];
        int depth;
        int overflowDepth;
    }

    private final ThreadLocal<DestroyDropGuard> destroyDropGuard = new ThreadLocal<DestroyDropGuard>() {
        @Override
        protected DestroyDropGuard initialValue() {
            return new DestroyDropGuard();
        }
    };
    private final McComponentSerializers.Legacy1710Serializer legacyComponentSerializer;
    private volatile McComponentSerializers.ModernComponentSerializer modernComponentSerializer;
    private volatile boolean modernPatchBridgeBound;
    private volatile ProxyBlockFactory.StatePropTable blockStateProps;

    // Reusable thread-confined scratch buffers (zero allocation on hot paths).
    private final byte[] clientFrameScratch = new byte[(int) HostAbi.HOST_FRAME_BYTES];
    private final ByteBuffer clientFrameBuf =
        ByteBuffer.wrap(clientFrameScratch).order(ByteOrder.LITTLE_ENDIAN);
    private final byte[] clientCmdScratch = new byte[SCRATCH_CMD_BYTES];
    private final byte[] serverCmdScratch = new byte[SCRATCH_CMD_BYTES];
    private final Set<Integer> batchRejectedMetaIds = new HashSet<Integer>();
    private boolean batchCorruptComponentIntern;
    private volatile boolean batchMetaPoisonCarryOver;
    private volatile boolean pendingClearBatchMetaPoison;
    private DualSpscRing batchMetaPoisonRing;
    private long batchMetaPoisonUntilHead;
    private int serverCmdDrainDepth;
    private final PlayerInvSync.IntMetaPredicate batchPoisonedMetaPredicate =
        new PlayerInvSync.IntMetaPredicate() {
            @Override
            public boolean test(int metaId) {
                return isMetaIdPoisonedInBatch(metaId);
            }
        };
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final byte[] cmdEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final Object diagDrainLock = new Object();
    private final byte[] diagScratch = new byte[4096];

    private final Path[] mountedClots = new Path[MAX_CLOT_SLOTS];
    private final Path[] discoveredClots = new Path[MAX_CLOT_SLOTS];
    private final List<String> forwardedConfigKeys = new ArrayList<String>();

    private volatile int mountedClotCount;
    private volatile int discoveredClotCount;
    private volatile SymbolTable symbolTable;
    private volatile McptPatchReader.PatchTable patchTable;
    private volatile byte[] mcptDigest;
    private volatile TransformCache transformCache;
    private volatile Msh2ShapeReader shapeReader;
    private volatile ItemDef88[] itemDefs = new ItemDef88[0];
    private volatile Map<Long, ItemDef88> itemDefsByHash = Collections.emptyMap();
    private volatile WorldIdMap17 worldIdMap17;
    private volatile boolean worldIdMapLoadFailed;
    private volatile Path worldDir;

    /** EventContext.flags / HF_INTERACT_FLAGS bit 3 for committed block-break events. */
    static final int EV_FLAG_COMMITTED = 1 << 3;
    /** EventRecord.mods bit 5 (after face:3 | hand:1 | sneaking:1) for creative-mode EV_BLOCK_BREAK. */
    static final int EV_MOD_CREATIVE = 1 << 5;
    /** EventRecord.mods bit 6 (after EV_MOD_CREATIVE) for committed EV_BLOCK_BREAK. */
    static final int EV_MOD_COMMITTED = 1 << 6;

    private static final Object OLD_LIGHTING_LOCK = new Object();
    private static int oldLightingDisableOwners;

    private final Object eventContextLock = new Object();
    private volatile int clientDimensionId;
    private volatile boolean clientDimensionSet;
    private volatile int serverDimensionId;
    private boolean serverDimensionDispatchActive;
    private final ThreadLocal<ItemActionSnapshot> pendingItemActionSnapshot =
        new ThreadLocal<ItemActionSnapshot>();
    private boolean syncingNativeShaderState;
    private boolean oldLightingDisabledByConfig;
    private volatile boolean oldLightingDisabledByStateFlag;
    private volatile boolean oldLightingDisabled;
    private final AtomicBoolean pendingOldLightingChunkRebuild = new AtomicBoolean();
    private volatile ChunkRebuildHandles chunkRebuildHandles;
    private volatile Runnable chunkRebuildListener;
    private final AtomicBoolean lastBlockBreakSuppressVanillaDrops = new AtomicBoolean();
    private final Object keybindDefsLock = new Object();
    private volatile List<HostKeybindBridge.KeybindSpec> keybindDefs = Collections.emptyList();
    private final Object vesselMmdl2Lock = new Object();
    private OffHeapRegion vesselMmdl2Region;
    private int vesselMmdl2LastCrc;
    private int vesselMmdl2LastLen;
    private volatile boolean vesselMmdl2Published;
    private long vesselMmdl2ReloadEpoch;
    private long vesselMmdl2PublishedEpoch;
    private int vesselMmdl2TargetMcVersion;
    private int vesselMmdl2BiomeCount;
    private boolean vesselMmdl2HasBlockColors;
    private volatile int vesselMmdl2FancyLeaves = VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
    private volatile FancyProbeCache vesselFancyProbeCache;
    private WeakReference<Object> vesselMmdl2ModelManagerRef;
    private WeakReference<Object> vesselMmdl2BlockColorsRef;
    private WeakReference<SymbolTable> vesselMmdl2SymbolTableRef;
    private VesselMmdl2Exporter.ExportStats vesselMmdl2LastStats;
    private volatile boolean[] vesselOpaqueByState;

    private volatile long lastHudPollNanos;
    private volatile boolean hudActive;
    private volatile boolean framebufferMinimized;
    private volatile boolean contentLoaded;
    private volatile boolean hasContentDefs;

    private volatile long activeHooksMask;
    private volatile boolean initialized;
    private volatile boolean shutdownDone;
    private volatile boolean strictSchemaHash;
    private volatile boolean schemaHashVerified;
    private volatile boolean vesselReloadActive;
    private volatile boolean vesselSysPropsApplied;
    private volatile VesselSuite.Lease vesselSuiteLease;
    private final float[] shaderMvScratch = new float[16];
    private final float[] shaderProjScratch = new float[16];
    private final float[] shaderLightmapMatScratch = new float[16];
    private final float[] shaderMatProbeScratch = new float[16];
    private static final long VESSEL_LIGHTMAP_KEY_SEED = 0x56455353454C4C4DL;
    private static final ThreadLocal<byte[]> VESSEL_LIGHTMAP_SCRATCH = new ThreadLocal<byte[]>() {
        @Override
        protected byte[] initialValue() {
            return new byte[36];
        }
    };
    private volatile boolean bridgeInstalled;
    private volatile long clientTickCount;
    private long publishedDiagCount;
    private String publishedDiagJson = "[]";
    private volatile long serverTickCount;
    private volatile long frameCount;
    private volatile int lastOutFlags;

    private volatile WorldEventGate.DefIdResolver blockDefIdResolver;
    private volatile HeldStackMetaResolver heldStackMetaResolver;
    private volatile PlayerInvSync.ItemMaxStackResolver itemMaxStackResolverOverride;
    private volatile ServerCommandListener serverCommandListener;
    private volatile ClientCommandListener clientCommandListener;
    private final Object soundPlayerLock = new Object();
    private volatile SoundCommandQueue.SoundPlayer soundPlayer;
    private volatile SoundCommandQueue.MinecraftSoundDispatcher ownedDefaultSoundDispatcher;
    private volatile boolean defaultSoundBindAttempted;
    private volatile boolean defaultSoundBoundWithMc;
    private volatile Object lastClientInstance;
    private volatile Object bridgeAdapter;
    private volatile long lastInitGlLoaderAddr;
    private volatile boolean mcFontsAttemptedWithClient;
    private final Object fontStreamLock = new Object();
    private boolean hasAsciiFontHash;
    private long lastAsciiFontHash;
    private boolean hasNonlatinFontHash;
    private long lastNonlatinFontHash;
    private boolean hasDefaultFontJsonHash;
    private long lastDefaultFontJsonHash;
    private boolean hasIncludeDefaultFontJsonHash;
    private long lastIncludeDefaultFontJsonHash;
    private String lastMcJarPathSent;
    private final Object vcatPublishLock = new Object();
    private boolean hasPublishedVcat;
    private int lastVcatEntryCount;
    private long lastVcatHash;
    private final Object portBusLock = new Object();
    private volatile VanillaPortBusBridge portBusBridge;
    private volatile SymbolTable portBusBoundSymbols;
    private volatile ClassLoader portBusBoundLoader;
    private volatile ComponentInternBridge.StackSerializer<Object> portBusStackSerializer;
    private volatile ComponentInternBridge.StackSerializer<Object> portBusBoundSerializer;
    private final Object jeiHandlesLock = new Object();
    private volatile VanillaJeiTransferBridge.ReflectiveHandles jeiTransferHandles;
    private volatile SymbolTable jeiHandlesBoundSymbols;
    private volatile ClassLoader jeiHandlesBoundLoader;
    private volatile JeiRecipeResolver jeiRecipeResolver;
    private volatile JeiPayloadHandler jeiPayloadHandler;
    private volatile JeiTransferGate jeiTransferGate;
    private final Object vanillaDataLock = new Object();
    private volatile byte[] cachedVanillaMrcp;
    private volatile byte[] cachedVanillaMrcpDigest;
    private byte[] publishedVanillaMrcpDigest;
    private byte[] publishedVanillaMtagDigest;
    private volatile NetS2cSender netS2cSender;
    private volatile NetS2cSender adapterDefaultNetS2cSender;
    private volatile boolean jeiCheatEnabled;
    private final Object jeiRecipeCacheLock = new Object();
    private volatile boolean jeiRecipeCacheDirty = true;
    private String cachedMrcpSourceKey;
    private byte[] cachedMrcpDigest;
    private MrcpJeiIndex cachedMrcpIndex;

    private volatile int activeScreenPlayer;
    private volatile int activeScreenId;
    private volatile int activeScreenDim;
    private volatile long activeScreenPos64;
    private volatile boolean activeScreenOpen;

    private final PlayerInvSync.ItemMaxStackResolver effectiveMaxStackResolver =
        new PlayerInvSync.ItemMaxStackResolver() {
            @Override
            public int maxStackForItem(long itemHash) {
                PlayerInvSync.ItemMaxStackResolver override = itemMaxStackResolverOverride;
                if (override != null) {
                    return override.maxStackForItem(itemHash);
                }
                ItemDef88 def = itemDefsByHash.get(Long.valueOf(itemHash));
                return def != null && def.maxStack > 0 ? def.maxStack : PlayerInvSync.DEFAULT_MAX_STACK;
            }
        };

    private final WorldEventGate.EventSink blockEventSink = new WorldEventGate.EventSink() {
        @Override
        public int onEvent(
            long serverTick,
            int eventKind,
            long hookBit,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int face,
            int handOrdinal,
            boolean sneaking,
            int defId,
            int stateMeta,
            Object heldStack
        ) {
            return onEvent(
                serverTick, eventKind, hookBit, playerEntityId, dimId, blockPos64,
                face, handOrdinal, sneaking, defId, stateMeta, heldStack,
                WorldEventGate.packEventFlags(eventKind, handOrdinal, sneaking, 0)
            );
        }

        @Override
        public int onEvent(
            long serverTick,
            int eventKind,
            long hookBit,
            long playerEntityId,
            int dimId,
            long blockPos64,
            int face,
            int handOrdinal,
            boolean sneaking,
            int defId,
            int stateMeta,
            Object heldStack,
            int eventFlags
        ) {
            int interactFlags = WorldEventGate.packEventFlags(eventKind, handOrdinal, sneaking, eventFlags);
            int mods = WorldEventGate.packInteractMods(face, handOrdinal, sneaking);
            if (eventKind == HostAbi.EV_BLOCK_BREAK) {
                if ((eventFlags & WorldEventGate.EV_FLAG_CREATIVE) != 0) {
                    interactFlags |= WorldEventGate.EV_FLAG_CREATIVE;
                    mods |= EV_MOD_CREATIVE;
                }
                if ((eventFlags & EV_FLAG_COMMITTED) != 0) {
                    interactFlags |= EV_FLAG_COMMITTED;
                    mods |= EV_MOD_COMMITTED;
                }
            }
            int lo = (int) blockPos64;
            int hi = (int) (blockPos64 >>> 32);
            int payload = eventKind == HostAbi.EV_NEIGHBOR_CHANGED
                ? WorldEventGate.packNeighborPayload(stateMeta & 0x0F, face, defId)
                : WorldEventGate.packStatePayload(defId, stateMeta);
            encodeEventRecord(serverEventScratch, 0, eventKind, mods, lo, hi, payload);
            if (!tryPushEventRing(false, serverEventScratch, 0, serverEventScratch.length)) {
                diagRing.warn(
                    "SERVER_EVENT_RING_FULL",
                    "Dropped server event kind=" + eventKind + " pos64=0x" + Long.toHexString(blockPos64)
                        + " dropped=" + rings.serverEvent.dropped()
                );
            }
            if (dedicatedServer && !initialized) {
                ensureServerInitialized();
            }
            if (hookBit != 0L) {
                boolean carryStackMeta = eventKind == HostAbi.EV_BLOCK_PLACE
                    || eventKind == HostAbi.EV_BLOCK_INTERACT
                    || eventKind == HostAbi.EV_BLOCK_BREAK;
                int stackMetaId = carryStackMeta ? resolveHeldStackMeta(heldStack) : 0;
                int out;
                synchronized (eventContextLock) {
                    serverDimensionId = dimId;
                    boolean prevActive = serverDimensionDispatchActive;
                    int prevDim = hostFrame.getInt(HostAbi.HF_DIMENSION_ID);
                    long prevPos64 = carryStackMeta ? hostFrame.getLong(HostAbi.HF_COMBAT_LOOT_POS64) : 0L;
                    serverDimensionDispatchActive = true;
                    try {
                        hostFrame.putInt(HostAbi.HF_DIMENSION_ID, dimId);
                        hostFrame.putInt(HostAbi.HF_CLICKED_FACE, face);
                        hostFrame.putInt(HostAbi.HF_INTERACT_FLAGS, interactFlags);
                        if (carryStackMeta) {
                            hostFrame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, blockPos64);
                            hostFrame.putByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT, stackMetaId != 0 ? (byte) 1 : (byte) 0);
                            hostFrame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS, stackMetaId);
                            hostFrame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS + 4L, stateMeta & 0x0FFF);
                        }
                        out = dispatchIfActive(hookBit);
                    } finally {
                        if (carryStackMeta) {
                            hostFrame.putByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT, (byte) 0);
                            hostFrame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS, 0);
                            hostFrame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS + 4L, 0);
                            hostFrame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, prevPos64);
                        }
                        serverDimensionDispatchActive = prevActive;
                        if (prevActive || !dedicatedServer) {
                            int restoreDim = (!prevActive && clientDimensionSet) ? clientDimensionId : prevDim;
                            hostFrame.putInt(HostAbi.HF_DIMENSION_ID, restoreDim);
                        }
                    }
                }
                if (eventKind == HostAbi.EV_BLOCK_BREAK) {
                    lastBlockBreakSuppressVanillaDrops.set((out & HostAbi.OUT_SUPPRESS_VANILLA_DROPS) != 0);
                }
                drainServerCommands();
                return out;
            }
            if (eventKind == HostAbi.EV_BLOCK_BREAK) {
                lastBlockBreakSuppressVanillaDrops.set(false);
            }
            setServerDimension(dimId);
            return 0;
        }
    };

    /** Creates a runtime with default ring sizes (64 KiB event/cmd, 16 KiB diag) and a new {@link HostDiagRing}. */
    public HostCoreRuntime(
        NativeBackend backend,
        Path gameDir,
        int mcVersion,
        boolean headless,
        boolean agentEnabled,
        boolean dedicatedServer
    ) {
        this(
            backend,
            gameDir,
            mcVersion,
            headless,
            agentEnabled,
            dedicatedServer,
            DualSpscRing.DualDomainRings.DEFAULT_EVENT_CAP,
            DualSpscRing.DualDomainRings.DEFAULT_CMD_CAP,
            DualSpscRing.DualDomainRings.DEFAULT_DIAG_CAP,
            new HostDiagRing()
        );
    }

    /** Creates a runtime with explicit ring capacities and diagnostic ring (useful for deterministic testing). */
    public HostCoreRuntime(
        NativeBackend backend,
        Path gameDir,
        int mcVersion,
        boolean headless,
        boolean agentEnabled,
        boolean dedicatedServer,
        long eventRingCap,
        long cmdRingCap,
        long diagRingCap,
        HostDiagRing diagRing
    ) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.gameDir = Objects.requireNonNull(gameDir, "gameDir").toAbsolutePath();
        this.mcVersion = mcVersion;
        this.headless = headless;
        this.agentEnabled = agentEnabled;
        this.dedicatedServer = dedicatedServer;
        this.diagRing = Objects.requireNonNull(diagRing, "diagRing");
        this.startNs = System.nanoTime();

        // Confirm compiled HostAbi matches this runtime's expected schema hash.
        HostAbi.verifySchemaHash(COMPILED_ABI_SCHEMA_HASH);

        this.eventRingCap = eventRingCap;
        this.cmdRingCap = cmdRingCap;
        this.diagRingCap = diagRingCap;
        this.hostFrame = backend.allocAligned(HostAbi.HOST_FRAME_BYTES, HostAbi.ALIGNMENT);
        this.rings = DualSpscRing.DualDomainRings.allocate(backend, eventRingCap, cmdRingCap, diagRingCap);
        this.queryBuf = backend.allocAligned(4096L, HostAbi.ALIGNMENT);
        this.offHeapAddressesReady =
            this.hostFrame.address() != 0L
                && this.queryBuf.address() != 0L
                && !hasZeroRingAddress(this.rings);

        this.worldEventGate = new WorldEventGate();
        this.componentBridge = new ComponentInternBridge();
        this.componentBridge.setDeltaSink(this.componentDeltaSink);
        this.playerInvSync = new PlayerInvSync();
        this.shapeReader = Msh2ShapeReader.empty();
        this.portStore = new PortMirrorContainer.Store();
        this.worldIdMap17 = new WorldIdMap17();
        this.inputNormalizer = new InputDpiNormalizer();
        this.renderFrameSync = new RenderFrameSync();
        this.gbufferGl = new LazyGbufferGlCallbacks(mcVersion, this.diagRing);
        this.gbufferBridge = new ShaderGbufferBridge(
            this.gbufferGl, new ShaderGbufferBridge.ShaderFrameUniforms(), this.diagRing
        );
        this.soundQueue = new SoundCommandQueue(this.diagRing);
        this.startupDeduplicator = new VesselAotRuntime.StartupDeduplicator();
        this.virtualPack = new VirtualPackV2(mcVersion);
        if (mcVersion == HostAbi.MC_1_7_10) {
            this.legacyComponentSerializer = new McComponentSerializers.Legacy1710Serializer(diagRing);
            this.modernComponentSerializer = null;
        } else {
            this.legacyComponentSerializer = null;
            this.modernComponentSerializer = new McComponentSerializers.ModernComponentSerializer(
                McComponentSerializers.NbtOpsCodec.DEFAULT, null, diagRing
            );
        }

        this.symbolTable = defaultSymbolTable(mcVersion);
        this.patchTable = McptPatchReader.PatchTable.EMPTY;

        initializeHostFrameHeader();
    }

    private void initializeHostFrameHeader() {
        hostFrame.putInt(HostAbi.HF_MAGIC, HostAbi.FRAME_MAGIC);
        hostFrame.putInt(HostAbi.HF_ABI_VERSION, HostAbi.ABI_VERSION);
        hostFrame.putInt(HostAbi.HF_MC_VERSION_ID, mcVersion);
        composeHostFlagsAndCaps();
        hostFrame.putFloat(HostAbi.HF_OUT_FOV_SCALE, 1.0f);
        hostFrame.putShort(HostAbi.HF_BAKE_ICON_CAP, (short) HostAbi.BAKE_ICON_CAP);
        rings.bindToHostFrame(hostFrame);
        hostFrame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, chunkIngestRingAddress());
    }

    private void composeHostFlagsAndCaps() {
        int existingFlags = hostFrame.getInt(HostAbi.HF_HOST_FLAGS);
        long existingCaps = hostFrame.getLong(HostAbi.HF_HOST_CAPS_MASK);
        hostFrame.putInt(HostAbi.HF_HOST_FLAGS, existingFlags | computeHostFlags());
        hostFrame.putLong(HostAbi.HF_HOST_CAPS_MASK, existingCaps | computeHostCaps());
    }

    private void syncAotPatchesCap() {
        McptPatchReader.PatchTable pt = this.patchTable;
        long existingCaps = hostFrame.getLong(HostAbi.HF_HOST_CAPS_MASK);
        long updated = (existingCaps & ~HostAbi.HCAP_AOT_PATCHES) | computeHostCaps();
        if (pt == null || pt.isEmpty()) {
            updated &= ~HostAbi.HCAP_AOT_PATCHES;
        }
        hostFrame.putLong(HostAbi.HF_HOST_CAPS_MASK, updated);
    }

    private int computeHostFlags() {
        int flags = 0;
        if (headless) {
            flags |= HostAbi.HOST_FLAG_HEADLESS;
        }
        if (agentEnabled) {
            flags |= HostAbi.HOST_FLAG_AGENT;
        }
        if (dedicatedServer) {
            flags |= HostAbi.HOST_FLAG_SERVER;
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            flags |= HostAbi.HOST_FLAG_MACOS;
        }
        return flags;
    }

    private long computeHostCaps() {
        long caps = backend.hostCapBit() | HostAbi.HCAP_PLAYER_INV | HostAbi.HCAP_SOUND_OPENAL;
        McptPatchReader.PatchTable pt = patchTable;
        if (pt != null && !pt.isEmpty()) {
            caps |= HostAbi.HCAP_AOT_PATCHES;
        }
        return caps;
    }

    private static SymbolTable defaultSymbolTable(int mcCode) {
        if (Integer.compareUnsigned(mcCode, SymbolTable.IDENTITY_MIN_MC_CODE) >= 0) {
            return SymbolTable.identity(mcCode);
        }
        byte[] empty = new byte[SymbolTable.MIN_BYTES];
        System.arraycopy(MVMAP_MAGIC, 0, empty, 0, MVMAP_MAGIC.length);
        Xxh64.putLe32(empty, 8, mcCode);
        byte[] digest = Blake3.hash(empty, 0, SymbolTable.HEADER_BYTES);
        System.arraycopy(digest, 0, empty, SymbolTable.HEADER_BYTES, SymbolTable.CHECKSUM_BYTES);
        return SymbolTable.parse(empty);
    }

    /** Enables or disables failing startup if the native backend does not implement {@link #QUERY_ABI_SCHEMA_HASH}. */
    public void setStrictSchemaHash(boolean strict) {
        this.strictSchemaHash = strict;
    }

    /** Returns {@code true} when startup fails if {@link #QUERY_ABI_SCHEMA_HASH} is unavailable. */
    public boolean isStrictSchemaHash() {
        return strictSchemaHash;
    }

    /** Returns {@code true} after the native backend's {@link #QUERY_ABI_SCHEMA_HASH} matches {@link HostAbi#ABI_SCHEMA_HASH}. */
    public boolean isSchemaHashVerified() {
        return schemaHashVerified;
    }

    /** Sets the optional block defId resolver used by {@link WorldEventGate}. */
    public void setBlockDefIdResolver(WorldEventGate.DefIdResolver resolver) {
        this.blockDefIdResolver = resolver;
    }

    WorldEventGate.DefIdResolver blockDefIdResolver() {
        return this.blockDefIdResolver;
    }

    /** Sets the optional held-stack 32-bit {@code meta_id} resolver used on block events. */
    public void setHeldStackMetaResolver(HeldStackMetaResolver resolver) {
        this.heldStackMetaResolver = resolver;
    }

    HeldStackMetaResolver heldStackMetaResolver() {
        return this.heldStackMetaResolver;
    }

    private int resolveHeldStackMeta(Object heldStack) {
        if (heldStack == null) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        HeldStackMetaResolver resolver = this.heldStackMetaResolver;
        if (resolver == null) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        try {
            int resolved = resolver.resolveStackMetaId(heldStack);
            return resolved == ComponentInternBridge.META_ID_INVALID
                ? ComponentInternBridge.META_ID_EMPTY : resolved;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diagRing.warn("HELD_STACK_META_FAIL", "HeldStackMetaResolver failed: " + t);
            return ComponentInternBridge.META_ID_EMPTY;
        }
    }

    /** Overrides per-item max stack size resolution for {@link PlayerInvSync} command validation. */
    public void setItemMaxStackResolver(PlayerInvSync.ItemMaxStackResolver resolver) {
        this.itemMaxStackResolverOverride = resolver;
    }

    /** Sets the listener receiving validated inventory mutations and server-domain commands. */
    public void setServerCommandListener(ServerCommandListener listener) {
        this.serverCommandListener = listener;
    }

    /** Sets the listener receiving non-sound client-domain commands. */
    public void setClientCommandListener(ClientCommandListener listener) {
        this.clientCommandListener = listener;
    }

    /** Sets the server-authoritative recipe resolver for vanilla JEI transfers. */
    public void setJeiRecipeResolver(JeiRecipeResolver resolver) {
        synchronized (jeiHandlesLock) {
            this.jeiRecipeResolver = resolver;
        }
    }

    /** Returns the installed vanilla JEI recipe resolver, or {@code null} when unset. */
    public JeiRecipeResolver jeiRecipeResolver() {
        return jeiRecipeResolver;
    }

    void installDefaultJeiRecipeResolver(JeiRecipeResolver resolver) {
        if (resolver == null) {
            return;
        }
        synchronized (jeiHandlesLock) {
            if (this.jeiRecipeResolver == null) {
                this.jeiRecipeResolver = resolver;
            }
        }
    }

    void clearDefaultJeiRecipeResolver(JeiRecipeResolver resolver) {
        if (resolver == null) {
            return;
        }
        synchronized (jeiHandlesLock) {
            if (this.jeiRecipeResolver == resolver) {
                this.jeiRecipeResolver = null;
            }
        }
    }

    /** Sets the server-thread handler invoked for inbound JEI payloads in {@code PacketArena}. */
    public void setJeiPayloadHandler(JeiPayloadHandler handler) {
        synchronized (jeiHandlesLock) {
            this.jeiPayloadHandler = handler;
        }
    }

    /** Returns the installed JEI payload handler, or {@code null} when unset. */
    public JeiPayloadHandler jeiPayloadHandler() {
        return jeiPayloadHandler;
    }

    /** Installs or clears the {@link JeiTransferGate} protecting {@code marrow:recipe_transfer}. */
    public void setJeiTransferGate(JeiTransferGate gate) {
        this.jeiTransferGate = gate;
    }

    /** Returns the installed {@link JeiTransferGate}, or {@code null} when unset. */
    public JeiTransferGate jeiTransferGate() {
        return this.jeiTransferGate;
    }

    /** Sets the host-side S2C transport for custom-payload responses (for example 48 B JEI results). */
    public void setNetS2cSender(NetS2cSender sender) {
        synchronized (jeiHandlesLock) {
            this.netS2cSender = sender;
        }
    }

    void installDefaultNetS2cSender(NetS2cSender sender) {
        if (sender == null) {
            return;
        }
        synchronized (jeiHandlesLock) {
            this.adapterDefaultNetS2cSender = sender;
            if (this.netS2cSender == null) {
                this.netS2cSender = sender;
            }
        }
    }

    void clearDefaultNetS2cSender(NetS2cSender sender) {
        if (sender == null) {
            return;
        }
        synchronized (jeiHandlesLock) {
            if (this.adapterDefaultNetS2cSender == sender) {
                this.adapterDefaultNetS2cSender = null;
            }
            if (this.netS2cSender == sender) {
                this.netS2cSender = null;
            }
        }
    }

    /** Returns the installed host-side S2C transport, or {@code null} when unset. */
    public NetS2cSender netS2cSender() {
        return netS2cSender;
    }

    /** Enables or disables server-side JEI utility/cheat actions (defaults to {@code false}). */
    public void setJeiCheatEnabled(boolean enabled) {
        this.jeiCheatEnabled = enabled;
    }

    /** Returns {@code true} when server-side JEI utility/cheat mode is enabled. */
    public boolean isJeiCheatEnabled() {
        return jeiCheatEnabled;
    }

    /** Sets the sound player invoked when draining {@link SoundCommandQueue} on client ticks. */
    public void setSoundPlayer(SoundCommandQueue.SoundPlayer player) {
        SoundCommandQueue.MinecraftSoundDispatcher toShutdown = null;
        synchronized (soundPlayerLock) {
            SoundCommandQueue.SoundPlayer prev = this.soundPlayer;
            this.soundPlayer = player;
            if (ownedDefaultSoundDispatcher != null
                && player != ownedDefaultSoundDispatcher
                && prev == ownedDefaultSoundDispatcher) {
                toShutdown = ownedDefaultSoundDispatcher;
                ownedDefaultSoundDispatcher = null;
                defaultSoundBindAttempted = false;
                defaultSoundBoundWithMc = false;
            }
            if (player instanceof SoundCommandQueue.SoundDispatcher) {
                soundQueue.setDispatcher((SoundCommandQueue.SoundDispatcher) player);
            } else if (prev != null && soundQueue.getDispatcher() == prev) {
                soundQueue.setDispatcher(null);
            }
        }
        if (toShutdown != null) {
            shutdownSoundDispatcherSafely(toShutdown);
        }
    }

    /**
     * Installs {@code player} as the active sound player only when none is currently set.
     *
     * @return {@code true} if {@code player} was installed, {@code false} if a player is already
     *         installed or {@code player} is {@code null}.
     */
    public boolean setDefaultSoundPlayerIfUnset(SoundCommandQueue.SoundPlayer player) {
        if (player == null) {
            return false;
        }
        synchronized (soundPlayerLock) {
            if (this.soundPlayer != null) {
                return false;
            }
            this.soundPlayer = player;
            if (player instanceof SoundCommandQueue.SoundDispatcher) {
                soundQueue.setDispatcher((SoundCommandQueue.SoundDispatcher) player);
            }
            return true;
        }
    }

    /**
     * Verifies that the bound native backend reports {@code abiVersion() == 1} and matches
     * {@link HostAbi#ABI_SCHEMA_HASH} when queried.
     *
     * @throws IllegalStateException if the backend is not bound or reports a mismatched ABI/schema.
     */
    private static boolean hasZeroRingAddress(DualSpscRing.DualDomainRings r) {
        return r == null
            || r.clientEvent.address() == 0L
            || r.serverEvent.address() == 0L
            || r.clientCmd.address() == 0L
            || r.serverCmd.address() == 0L
            || r.diag.address() == 0L;
    }

    /**
     * Re-allocates any off-heap regions ({@code queryBuf}, {@code hostFrame},
     * {@code DualDomainRings}, and any already-allocated {@code chunkIngestRing}) whose native
     * address resolved to {@code 0} prior to {@link NativeBackend#bind(String)} (for example on
     * Java 16..21 JNI boots where {@code sun.nio.ch.DirectBuffer} is encapsulated before the native
     * library loads {@code MarrowNative.directBufferAddress}). Preserves all existing
     * {@code hostFrame} header bytes and re-binds ring pointers and bridge addresses.
     */
    public synchronized void ensureOffHeapAddressesBound() {
        if (offHeapAddressesReady || offHeapRebindFailed || shutdownDone || !backend.isBound()) {
            return;
        }
        boolean reboundAny = false;
        boolean allNonZero = true;

        // Probe queryBuf first so mock backends that always return 0L do not churn hostFrame/rings.
        synchronized (queryLock) {
            if (queryBuf.address() == 0L) {
                OffHeapRegion fresh = backend.allocAligned(queryBuf.byteSize(), HostAbi.ALIGNMENT);
                if (fresh.address() != 0L) {
                    queryBuf = fresh;
                    reboundAny = true;
                } else {
                    allNonZero = false;
                }
            }
        }
        if (!allNonZero) {
            offHeapRebindFailed = true;
            return;
        }

        OffHeapRegion curFrame = this.hostFrame;
        if (curFrame.address() == 0L) {
            OffHeapRegion freshFrame = backend.allocAligned(HostAbi.HOST_FRAME_BYTES, HostAbi.ALIGNMENT);
            if (freshFrame.address() != 0L) {
                byte[] copy = new byte[(int) HostAbi.HOST_FRAME_BYTES];
                curFrame.getBytes(0L, copy, 0, copy.length);
                freshFrame.putBytes(0L, copy, 0, copy.length);
                this.hostFrame = freshFrame;
                curFrame = freshFrame;
                reboundAny = true;
            } else {
                allNonZero = false;
            }
        }

        DualSpscRing.DualDomainRings curRings = this.rings;
        if (hasZeroRingAddress(curRings)) {
            DualSpscRing.DualDomainRings freshRings = DualSpscRing.DualDomainRings.allocate(
                backend, eventRingCap, cmdRingCap, diagRingCap
            );
            if (!hasZeroRingAddress(freshRings)) {
                synchronized (ringRebindLock) {
                    DualSpscRing.DualDomainRings oldRings = this.rings;
                    if (hasZeroRingAddress(oldRings)) {
                        migrateRingRecords(oldRings.clientEvent, freshRings.clientEvent);
                        migrateRingRecords(oldRings.serverEvent, freshRings.serverEvent);
                        migrateRingRecords(oldRings.clientCmd, freshRings.clientCmd);
                        migrateRingRecords(oldRings.serverCmd, freshRings.serverCmd);
                        migrateRingRecords(oldRings.diag, freshRings.diag);
                        this.rings = freshRings;
                        curRings = freshRings;
                        reboundAny = true;
                    } else {
                        curRings = oldRings;
                    }
                }
            } else {
                allNonZero = false;
            }
        }

        synchronized (ringRebindLock) {
            synchronized (packetArenaLock) {
                OffHeapRegion curArena = this.packetArena;
                if (curArena != null && curArena.address() == 0L) {
                    OffHeapRegion freshArena = backend.allocAligned(HostAbi.PACKET_ARENA_BYTES, HostAbi.ALIGNMENT);
                    if (freshArena.address() != 0L) {
                        byte[] copy = new byte[(int) HostAbi.PACKET_ARENA_BYTES];
                        curArena.getBytes(0L, copy, 0, copy.length);
                        freshArena.putBytes(0L, copy, 0, copy.length);
                        this.packetArena = freshArena;
                        reboundAny = true;
                    } else {
                        allNonZero = false;
                    }
                }
                // Always publish after resolution so in-place JNI address fills do not leave 0 in HostFrame.
                curFrame.storeLongRelease(HostAbi.HF_PACKET_ARENA_ADDR, packetArenaAddress());
            }
            synchronized (componentDeltaLock) {
                DualSpscRing curDelta = this.componentDeltaRing;
                if (curDelta != null && curDelta.address() == 0L) {
                    DualSpscRing freshDelta = allocateComponentDeltaRing();
                    if (freshDelta != null && freshDelta.address() != 0L) {
                        migrateRingRecords(curDelta, freshDelta);
                        this.componentDeltaRing = freshDelta;
                        this.componentDeltaPublishPending = true;
                        reboundAny = true;
                    } else {
                        allNonZero = false;
                    }
                }
            }
            synchronized (portMirrorLock) {
                DualSpscRing curPort = this.portMirrorRing;
                if (curPort != null && curPort.address() == 0L) {
                    DualSpscRing freshPort = allocatePortMirrorRing();
                    if (freshPort != null && freshPort.address() != 0L) {
                        migrateRingRecords(curPort, freshPort);
                        this.portMirrorRing = freshPort;
                        this.portMirrorPublishPending = true;
                        reboundAny = true;
                    } else {
                        allNonZero = false;
                    }
                }
            }
        }

        synchronized (chunkIngestLock) {
            OffHeapRegion curChunk = this.chunkIngestRing;
            if (curChunk != null && curChunk.address() == 0L) {
                long cap = ChunkIngestBridge.capacity(curChunk);
                OffHeapRegion freshChunk = ChunkIngestBridge.allocateRing(backend, cap);
                if (freshChunk.address() != 0L) {
                    this.chunkIngestRing = freshChunk;
                    reboundAny = true;
                } else {
                    allNonZero = false;
                }
            }
            curFrame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, chunkIngestRingAddress());
        }

        curRings.bindToHostFrame(curFrame);
        if (bridgeInstalled) {
            publishBridgeAddresses();
        }
        if (reboundAny) {
            diagRing.info(
                "OFFHEAP_REBOUND",
                "Re-resolved off-heap addresses after native bind: frame=0x"
                    + Long.toHexString(curFrame.address())
                    + " query=0x" + Long.toHexString(queryBuf.address())
            );
        }
        if (allNonZero) {
            offHeapAddressesReady = true;
        } else {
            offHeapRebindFailed = true;
        }
        if (initialized && this.componentDeltaRing != null) {
            publishComponentDeltaRingIfNeeded();
        }
        if (initialized && this.portMirrorRing != null) {
            publishPortMirrorRingIfNeeded();
        }
    }

    private void migrateRingRecords(DualSpscRing src, DualSpscRing dst) {
        if (src == null || dst == null || src == dst) {
            return;
        }
        long srcDropped = src.dropped();
        byte[] scratch = null;
        int migrated = 0;
        try {
            while (src.usedBytes() > 0L) {
                int len = src.peekLength();
                if (len < 0) {
                    break;
                }
                if (scratch == null || scratch.length < len) {
                    scratch = new byte[Math.max(len, 64)];
                }
                int got = src.tryPop(scratch, 0, len);
                if (got != len) {
                    break;
                }
                if (dst.tryPush(scratch, 0, len)) {
                    migrated++;
                }
                // DualSpscRing.tryPush already increments dst.dropped() when returning false.
            }
        } catch (IllegalStateException e) {
            diagRing.warn("RING_MIGRATE_CORRUPT", "Stopped migrating pre-bind ring after corrupt record: " + e.getMessage());
        }
        if (srcDropped > 0L) {
            dst.region().storeLongRelease(DualSpscRing.RING_OFF_DROPPED, dst.dropped() + srcDropped);
        }
        if (migrated > 0) {
            diagRing.info("RING_MIGRATED", "Migrated " + migrated + " pre-bind ring record(s) after native bind");
        }
    }

    boolean tryPushServerEvent(byte[] buf, int off, int len) {
        return tryPushEventRing(false, buf, off, len);
    }

    private boolean tryPushEventRing(boolean client, byte[] buf, int off, int len) {
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                DualSpscRing.DualDomainRings cur = this.rings;
                return (client ? cur.clientEvent : cur.serverEvent).tryPush(buf, off, len);
            }
        }
        DualSpscRing.DualDomainRings cur = this.rings;
        return (client ? cur.clientEvent : cur.serverEvent).tryPush(buf, off, len);
    }

    public void verifyNativeAbi() {
        if (!backend.isBound()) {
            throw new IllegalStateException("Cannot verify native ABI: backend is not bound");
        }
        ensureOffHeapAddressesBound();
        int magic = hostFrame.getInt(HostAbi.HF_MAGIC);
        if (magic != HostAbi.FRAME_MAGIC) {
            throw new IllegalStateException("HostFrame magic corrupted: 0x" + Integer.toHexString(magic));
        }
        int nativeAbi = backend.abiVersion();
        if (nativeAbi != HostAbi.ABI_VERSION) {
            String msg = "Marrow ABI version mismatch: java=" + HostAbi.ABI_VERSION + " native=" + nativeAbi;
            diagRing.error("ABI_VERSION_MISMATCH", msg);
            throw new IllegalStateException(msg);
        }
        synchronized (queryLock) {
            if (queryBuf.address() == 0L) {
                if (strictSchemaHash) {
                    throw new IllegalStateException("Cannot query native ABI schema hash: scratch address is 0");
                }
                diagRing.warn("ABI_SCHEMA_QUERY_SKIPPED", "Skipping native schema hash query (scratch address is 0)");
                return;
            }
            schemaHashVerified = false;
            long got = backend.query(QUERY_ABI_SCHEMA_HASH, 0L, queryBuf.address(), 8L);
            if (got == 8L) {
                long nativeHash = queryBuf.getLong(0L);
                verifySchemaHash(nativeHash);
                schemaHashVerified = true;
            } else if (got >= 0L) {
                String msg = "Unexpected native ABI schema hash byte length: " + got;
                diagRing.error("ABI_SCHEMA_BAD_LEN", msg);
                throw new IllegalStateException(msg);
            } else if (strictSchemaHash) {
                String msg = "Native backend does not report ABI schema hash (query returned " + got + ")";
                diagRing.error("ABI_SCHEMA_UNAVAILABLE", msg);
                throw new IllegalStateException(msg);
            } else {
                diagRing.warn(
                    "ABI_SCHEMA_UNAVAILABLE",
                    "Native backend returned " + got + " for ABI schema hash query; verified abiVersion=1 only"
                );
            }
        }
    }

    /**
     * Verifies an explicit native schema hash via {@link HostAbi#verifySchemaHash(long)},
     * recording an error to {@link HostDiagRing} before throwing on mismatch.
     */
    public void verifySchemaHash(long nativeSchemaHash) {
        try {
            HostAbi.verifySchemaHash(nativeSchemaHash);
        } catch (IllegalStateException mismatch) {
            schemaHashVerified = false;
            diagRing.error("ABI_SCHEMA_MISMATCH", mismatch.getMessage());
            throw mismatch;
        }
    }

    /** Initializes the native runtime against {@link #hostFrame()} with {@code glLoaderAddr = 0}. */
    public synchronized boolean init() {
        return init(0L);
    }

    /**
     * Verifies the native ABI (and schema hash if supported) and calls {@code backend.init}.
     *
     * @throws IllegalStateException on ABI version or schema hash mismatch, or if the backend rejects init.
     */
    public synchronized boolean init(long glLoaderAddr) {
        return initInternal(glLoaderAddr, false, 0L);
    }

    /**
     * Verifies the native ABI and an explicit {@code nativeSchemaHash} before calling {@code backend.init}.
     *
     * @throws IllegalStateException on ABI version or schema hash mismatch, or if the backend rejects init.
     */
    public synchronized boolean init(long glLoaderAddr, long nativeSchemaHash) {
        return initInternal(glLoaderAddr, true, nativeSchemaHash);
    }

    /**
     * Ensures the native runtime is initialized before the first server lifecycle event
     * (idempotent and thread-safe).
     *
     * <p>Dedicated servers skip client initialization hooks, leaving {@code activeHooksMask}
     * at zero until {@link #init(long)} runs with {@code glLoaderAddr = 0L}. Returns
     * {@code true} when initialized (or already initialized), and {@code false} if the
     * runtime has already shut down or the native backend is unbound.
     */
    public boolean ensureServerInitialized() {
        if (initialized) {
            return true;
        }
        if (shutdownDone || !backend.isBound()) {
            return false;
        }
        synchronized (this) {
            if (initialized) {
                return true;
            }
            if (shutdownDone || !backend.isBound()) {
                return false;
            }
            return init(0L);
        }
    }

    private boolean initInternal(long glLoaderAddr, boolean hasExplicitHash, long explicitHash) {
        if (shutdownDone) {
            throw new IllegalStateException("HostCoreRuntime has already been shut down");
        }
        if (initialized) {
            return true;
        }
        if (hasExplicitHash) {
            verifySchemaHash(explicitHash);
        }
        if (!backend.isBound()) {
            diagRing.warn("INIT_UNBOUND", "HostCoreRuntime.init called while native backend is unbound");
            return false;
        }
        ensureOffHeapAddressesBound();
        verifyNativeAbi();
        composeHostFlagsAndCaps();
        rings.bindToHostFrame(hostFrame);
        ensurePacketArena();
        synchronized (chunkIngestLock) {
            hostFrame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, chunkIngestRingAddress());
        }
        publishBridgeAddresses();

        int rc = backend.init(hostFrame.address(), glLoaderAddr);
        if (rc != 0) {
            String msg = "Native backend init failed with code " + rc;
            diagRing.error("NATIVE_INIT_FAILED", msg);
            throw new IllegalStateException(msg);
        }
        worldLoadPhases.markOnce(WorldLoadAccel.PHASE_NATIVE_INIT);
        long bootUs = Math.max(1L, (System.nanoTime() - startNs) / 1000L);
        if (hostFrame.getLong(HostAbi.HF_BOOT_US) == 0L) {
            hostFrame.putLong(HostAbi.HF_BOOT_US, bootUs);
        }
        this.lastInitGlLoaderAddr = glLoaderAddr;
        if (!vesselSysPropsApplied) {
            vesselSysPropsApplied = true;
            boolean suiteInitialized = false;
            try {
                VesselSuite suite = VesselSuite.getInstance();
                if (suite != null && vesselSuiteLease == null) {
                    VesselSuite.Lease lease = suite.acquire(mcVersion, false);
                    vesselSuiteLease = lease;
                    suiteInitialized = lease != null && lease.didInitialize();
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diagRing.warn("VESSEL_SUITE_INIT_FAIL", "VesselSuite.acquire failed: " + t);
            }
            if (!suiteInitialized) {
                VesselConfigBridge.applySystemProperties();
            }
        }
        initialized = true;
        if (this.componentDeltaRing != null) {
            publishComponentDeltaRingIfNeeded();
        }
        if (this.portMirrorRing != null) {
            publishPortMirrorRingIfNeeded();
        }
        if (!hasContentDefs) {
            contentLoaded = false;
        }
        syncHooksMask();
        diagRing.info(
            "RUNTIME_INIT",
            "Initialized backend=" + backend.backendName()
                + " mc=" + mcVersion
                + " clots=" + mountedClotCount
                + " hooks=0x" + Long.toHexString(activeHooksMask)
        );
        Object initClient = this.lastClientInstance;
        if (!dedicatedServer && (glLoaderAddr != 0L || initClient != null)) {
            if (initClient != null) {
                this.mcFontsAttemptedWithClient = true;
            }
            streamMinecraftFontsFromContext(initClient, true);
        }
        return true;
    }

    /**
     * Forwards {@code game_dir} and Marrow JVM system properties ({@code marrow.perf.*},
     * {@code marrow.bloodstream.*}, {@code marrow.vessel.*}, {@code marrow.agent},
     * {@code marrow.headless}, {@code marrow.world_dir}) to {@code backend.setConfig}.
     *
     * @return number of configuration entries forwarded to the backend.
     */
    public int forwardSystemProperties() {
        return forwardSystemProperties(System.getProperties());
    }

    /**
     * Forwards {@code game_dir} and Marrow configuration keys from {@code props} to
     * {@code backend.setConfig} in deterministic sorted key order.
     */
    public synchronized int forwardSystemProperties(Properties props) {
        Objects.requireNonNull(props, "props");
        String wd = props.getProperty("marrow.world_dir");
        if (wd != null && !wd.trim().isEmpty()) {
            try {
                this.worldDir = Paths.get(wd.trim()).toAbsolutePath();
            } catch (InvalidPathException e) {
                diagRing.warn("CONFIG_BAD_WORLD_DIR", "Invalid marrow.world_dir '" + wd + "': " + e.getMessage());
            }
        }
        if (!backend.isBound()) {
            return 0;
        }
        int sent = 0;
        long flags = computeHostFlags() & 0xFFFFFFFFL;
        if (sendConfig(flags, "game_dir", gameDir.toString())) {
            sent++;
        }
        List<String> keys = new ArrayList<String>();
        for (String name : props.stringPropertyNames()) {
            if (shouldForwardProperty(name)) {
                keys.add(name);
            }
        }
        Collections.sort(keys);
        for (int i = 0; i < keys.size(); i++) {
            String propName = keys.get(i);
            String val = props.getProperty(propName);
            if (val == null) {
                continue;
            }
            String configKey = propName.substring("marrow.".length());
            if (sendConfig(0L, configKey, val)) {
                sent++;
            }
        }
        return sent;
    }

    private static boolean shouldForwardProperty(String name) {
        if (name == null || !name.startsWith("marrow.")) {
            return false;
        }
        // Keep legacy top-level flags required by runtime/integration contract.
        if ("marrow.agent".equals(name) || "marrow.headless".equals(name) || "marrow.world_dir".equals(name)) {
            return true;
        }
        int nsStart = "marrow.".length();
        int dot = name.indexOf('.', nsStart);
        if (dot <= nsStart || dot + 1 >= name.length() || name.charAt(dot + 1) == '.' || name.endsWith(".")) {
            return false;
        }
        for (int i = nsStart; i < dot; i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        String ns = name.substring(nsStart, dot);
        return !isHostOnlyPropertyNamespace(ns);
    }

    private static boolean isHostOnlyPropertyNamespace(String ns) {
        return "agent".equals(ns)
            || "clot".equals(ns)
            || "dll".equals(ns)
            || "mvmap".equals(ns)
            || "mcpt".equals(ns)
            || "headless".equals(ns)
            || "token".equals(ns)
            || "mc".equals(ns)
            || "backend".equals(ns)
            || "abi".equals(ns)
            || "server".equals(ns)
            || "gamedir".equals(ns)
            || "game_dir".equals(ns)
            || "world_dir".equals(ns)
            || "cache_dir".equals(ns)
            || "cache".equals(ns)
            || "host".equals(ns)
            || "bridge".equals(ns)
            || "java".equals(ns);
    }

    /**
     * Applies a configuration entry to the native backend (when bound) and forwards any
     * {@code vessel.*} key to {@link VesselConfigBridge#applyConfig(String, String)}.
     */
    public int setConfig(String key, String value) {
        return setConfig(0L, key, value);
    }

    /**
     * Applies a flagged configuration entry to the native backend (when bound) and forwards any
     * {@code vessel.*} key to {@link VesselConfigBridge#applyConfig(String, String)}.
     */
    public int setConfig(long flags, String key, String value) {
        Objects.requireNonNull(key, "key");
        String safeVal = value != null ? value : "";
        if (CFG_JEI_CHEAT_MODE.equals(key)) {
            this.jeiCheatEnabled = parseBoolConfig(safeVal);
        } else if (CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED.equals(key)) {
            applyOldLightingConfig("1".equals(safeVal));
        }
        boolean isVessel = key.startsWith(VesselConfigBridge.PREFIX) && !CFG_VESSEL_MMDL2_REGION.equals(key);
        boolean vesselApplied = isVessel && applyVesselConfigSafely(key, safeVal);
        if (!backend.isBound()) {
            return (isVessel && vesselApplied) ? 0 : -1;
        }
        int rc = backend.setConfig(flags, key, safeVal);
        if (rc < 0) {
            diagRing.warn("CONFIG_REJECTED", "setConfig rejected key='" + key + "' rc=" + rc);
        }
        return rc;
    }

    private boolean sendConfig(long flags, String key, String val) {
        if (CFG_JEI_CHEAT_MODE.equals(key)) {
            this.jeiCheatEnabled = parseBoolConfig(val);
        } else if (CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED.equals(key)) {
            applyOldLightingConfig("1".equals(val));
        }
        if (key != null && key.startsWith(VesselConfigBridge.PREFIX) && !CFG_VESSEL_MMDL2_REGION.equals(key)) {
            applyVesselConfigSafely(key, val);
        }
        int rc = backend.setConfig(flags, key, val);
        if (rc < 0) {
            diagRing.warn("CONFIG_REJECTED", "setConfig rejected key='" + key + "' rc=" + rc);
            return false;
        }
        forwardedConfigKeys.add(key);
        return true;
    }

    private boolean applyVesselConfigSafely(String key, String value) {
        try {
            VesselSuite suite = VesselSuite.getInstance();
            if (suite != null) {
                return suite.applyConfig(key, value);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diagRing.warn("VESSEL_SUITE_CONFIG_FAIL", "VesselSuite.applyConfig failed for key='" + key + "': " + t);
        }
        return VesselConfigBridge.applyConfig(key, value);
    }

    private void applyOldLightingConfig(boolean disable) {
        if (shutdownDone && disable) {
            return;
        }
        synchronized (OLD_LIGHTING_LOCK) {
            if (shutdownDone && disable) {
                return;
            }
            this.oldLightingDisabledByConfig = disable;
            syncOldLightingOwnershipLocked();
        }
    }

    private NativeShaderBridge createNativeShaderBridge() {
        NativeShaderBridge bridge = new NativeShaderBridge(this.diagRing);
        bridge.setRequirePopulatedProjection(true);
        bridge.setLightingFlagsListener(new NativeShaderBridge.LightingFlagsListener() {
            @Override
            public void onLightingFlagsChanged(boolean oldLightingDisabled, boolean separateAoEnabled) {
                applyOldLightingStateFlag(oldLightingDisabled);
            }
        });
        return bridge;
    }

    private void applyOldLightingStateFlag(boolean disable) {
        if (shutdownDone && disable) {
            return;
        }
        if (!disable && !this.oldLightingDisabledByStateFlag && !this.oldLightingDisabled) {
            return;
        }
        synchronized (OLD_LIGHTING_LOCK) {
            if (shutdownDone && disable) {
                return;
            }
            if (this.oldLightingDisabledByStateFlag == disable) {
                return;
            }
            this.oldLightingDisabledByStateFlag = disable;
            syncOldLightingOwnershipLocked();
        }
    }

    private void syncOldLightingOwnershipLocked() {
        boolean want = !shutdownDone && (this.oldLightingDisabledByConfig || this.oldLightingDisabledByStateFlag);
        boolean changed = false;
        if (want) {
            if (!this.oldLightingDisabled) {
                this.oldLightingDisabled = true;
                oldLightingDisableOwners++;
                changed = true;
            }
            BridgeAdapter.setShaderDisableOldLighting(true);
        } else {
            if (this.oldLightingDisabled) {
                this.oldLightingDisabled = false;
                changed = true;
                if (oldLightingDisableOwners > 0) {
                    oldLightingDisableOwners--;
                }
            }
            if (oldLightingDisableOwners == 0) {
                BridgeAdapter.setShaderDisableOldLighting(false);
            }
        }
        if (changed && !shutdownDone && !dedicatedServer) {
            this.pendingOldLightingChunkRebuild.set(true);
        }
    }

    private void clearOldLightingOwnership() {
        synchronized (OLD_LIGHTING_LOCK) {
            this.oldLightingDisabledByConfig = false;
            this.oldLightingDisabledByStateFlag = false;
            if (this.oldLightingDisabled) {
                this.oldLightingDisabled = false;
                if (oldLightingDisableOwners > 0) {
                    oldLightingDisableOwners--;
                }
                if (oldLightingDisableOwners == 0) {
                    BridgeAdapter.setShaderDisableOldLighting(false);
                }
                if (!shutdownDone && !dedicatedServer) {
                    this.pendingOldLightingChunkRebuild.set(true);
                }
            }
            if (shutdownDone) {
                this.pendingOldLightingChunkRebuild.set(false);
            }
        }
    }

    private static final class ChunkRebuildHandles {
        final Class<?> mcClass;
        final SymbolTable symbols;
        final Field levelField;
        final Field rendererField;
        final Class<?> rendererClass;
        final Method rebuildMethod;

        ChunkRebuildHandles(
            Class<?> mcClass,
            SymbolTable symbols,
            Field levelField,
            Field rendererField,
            Class<?> rendererClass,
            Method rebuildMethod
        ) {
            this.mcClass = mcClass;
            this.symbols = symbols;
            this.levelField = levelField;
            this.rendererField = rendererField;
            this.rendererClass = rendererClass;
            this.rebuildMethod = rebuildMethod;
        }
    }

    void setChunkRebuildListener(Runnable listener) {
        this.chunkRebuildListener = listener;
    }

    boolean hasPendingOldLightingChunkRebuild() {
        return this.pendingOldLightingChunkRebuild.get();
    }

    /** Latches a single client chunk-mesh reload flushed on the next client tick or frame begin. */
    void requestClientChunkRebuild() {
        if (!shutdownDone && !dedicatedServer) {
            this.pendingOldLightingChunkRebuild.set(true);
        }
    }

    /**
     * Triggers a client chunk-mesh reload on the render/client thread once after
     * {@code oldLightingDisabled} flips while in-world so already-meshed chunks drop stale
     * {@code ClientLevel.getShade} vertex colors (or restore them when shaders disable).
     */
    private void flushPendingOldLightingChunkRebuild(Object mc) {
        if (!pendingOldLightingChunkRebuild.get()) {
            return;
        }
        if (shutdownDone || dedicatedServer) {
            pendingOldLightingChunkRebuild.set(false);
            return;
        }
        if (!pendingOldLightingChunkRebuild.compareAndSet(true, false)) {
            return;
        }
        Runnable listener = this.chunkRebuildListener;
        if (listener != null) {
            try {
                listener.run();
            } catch (Throwable t) {
                rethrowIfVmError(t);
                diagRing.warn("OLD_LIGHTING_CHUNK_REBUILD_FAIL", "Chunk rebuild listener failed: " + t);
            }
            return;
        }
        Object mcRef = mc != null ? mc : this.lastClientInstance;
        if (mcRef == null) {
            return;
        }
        invokeClientChunkRebuild(mcRef);
    }

    private void invokeClientChunkRebuild(Object mc) {
        SymbolTable sym = this.symbolTable;
        Class<?> mcCls = mc.getClass();
        boolean legacy = (mcVersion == HostAbi.MC_1_7_10);
        ChunkRebuildHandles cached = this.chunkRebuildHandles;
        Field levelField;
        Field rendererField;
        if (cached != null && cached.mcClass == mcCls && cached.symbols == sym) {
            levelField = cached.levelField;
            rendererField = cached.rendererField;
        } else {
            levelField = findMappedField(sym, mcCls, MOJANG_MINECRAFT, legacy ? "theWorld" : "level");
            rendererField = findMappedField(sym, mcCls, MOJANG_MINECRAFT, legacy ? "renderGlobal" : "levelRenderer");
        }
        if (levelField == null || rendererField == null) {
            if (cached == null || cached.mcClass != mcCls || cached.symbols != sym) {
                this.chunkRebuildHandles = new ChunkRebuildHandles(mcCls, sym, levelField, rendererField, null, null);
            }
            return;
        }
        try {
            Object level = levelField.get(mc);
            Object renderer = rendererField.get(mc);
            if (level == null || renderer == null) {
                return;
            }
            Class<?> lrCls = renderer.getClass();
            Method rebuildMethod;
            if (cached != null && cached.mcClass == mcCls && cached.symbols == sym && cached.rendererClass == lrCls) {
                rebuildMethod = cached.rebuildMethod;
            } else {
                String lrOwner = legacy ? MOJANG_RENDER_GLOBAL : MOJANG_LEVEL_RENDERER;
                String lrMethod = legacy ? "loadRenderers" : "allChanged";
                rebuildMethod = findMappedMethod0(sym, lrCls, lrOwner, lrMethod, "()V");
                if (rebuildMethod != null
                    && (!Modifier.isPublic(rebuildMethod.getModifiers()) || !Modifier.isPublic(lrCls.getModifiers()))) {
                    rebuildMethod.setAccessible(true);
                }
                this.chunkRebuildHandles = new ChunkRebuildHandles(
                    mcCls, sym, levelField, rendererField, lrCls, rebuildMethod
                );
            }
            if (rebuildMethod != null) {
                rebuildMethod.invoke(renderer);
            }
        } catch (InvocationTargetException e) {
            rethrowIfVmError(e.getCause());
            diagRing.warn("OLD_LIGHTING_CHUNK_REBUILD_FAIL", "Chunk rebuild invocation failed: " + e.getCause());
        } catch (Throwable t) {
            rethrowIfVmError(t);
            diagRing.warn("OLD_LIGHTING_CHUNK_REBUILD_FAIL", "Chunk rebuild invocation failed: " + t);
        }
    }

    private static boolean parseBoolConfig(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return "true".equalsIgnoreCase(trimmed) || "1".equals(trimmed);
    }

    /** Returns an immutable list of config keys successfully forwarded via {@link #forwardSystemProperties}. */
    public synchronized List<String> forwardedConfigKeys() {
        return Collections.unmodifiableList(new ArrayList<String>(forwardedConfigKeys));
    }
    // -------------------------------------------------------------------------
    // Minecraft bitmap font & JAR asset streaming (1.7.10 / 1.21.1 / 26.1.2)
    // -------------------------------------------------------------------------

    /**
     * Records the active client {@code Minecraft} instance and, on initialized non-dedicated
     * clients, streams Minecraft's active bitmap fonts and JAR path into the native backend so
     * resource-pack font overrides take effect immediately.
     */
    public void setClientInstance(Object mc) {
        this.lastClientInstance = mc;
        if (mc != null && !dedicatedServer && initialized && backend.isBound() && !shutdownDone) {
            this.mcFontsAttemptedWithClient = true;
            streamMinecraftFontsFromContext(mc, shouldLogMissingAsciiFont(mc));
        }
    }

    private boolean shouldLogMissingAsciiFont(Object mc) {
        return !dedicatedServer && (lastInitGlLoaderAddr != 0L || mc != null || this.lastClientInstance != null);
    }

    private static ClassLoader resolveClientClassLoader(Object mc) {
        if (mc != null && mc.getClass().getClassLoader() != null) {
            return mc.getClass().getClassLoader();
        }
        return resolveDefaultSoundClassLoader();
    }

    /**
     * Collects the live vanilla item and fluid registry catalog, encodes it as lowercase hex
     * {@code VCAT} v1, and publishes it under {@link VanillaRegistryCatalog#CONFIG_KEY_VCAT_HEX}
     * via {@code backend.setConfig}. Deduplicated by {@code entryCount} and {@link Xxh64} so
     * unchanged repeat calls skip hex encoding and backend writes. Safe when {@code backend} is
     * {@code null}, unbound, or already shut down.
     *
     * @return number of catalog entries published on this call, or {@code 0} when empty, skipped,
     *         or deduplicated.
     */
    public int publishVanillaCatalog(int mcVersion, SymbolTable syms, ClassLoader loader) {
        NativeBackend b = this.backend;
        if (b == null || !b.isBound() || shutdownDone) {
            return 0;
        }
        List<VanillaRegistryCatalog.CatalogEntry> entries =
            VanillaRegistryCatalog.collectFromRegistries(mcVersion, syms, loader, diagRing);
        if (entries == null || entries.isEmpty()) {
            return 0;
        }
        byte[] encoded = VanillaRegistryCatalog.encode(entries);
        int count = entries.size();
        long hash = Xxh64.hash(encoded, 0, encoded.length, 0L);
        synchronized (vcatPublishLock) {
            if (shutdownDone || !b.isBound()) {
                return 0;
            }
            if (hasPublishedVcat && lastVcatEntryCount == count && lastVcatHash == hash) {
                return 0;
            }
            String hex = VanillaRegistryCatalog.encodeHex(encoded);
            int rc = b.setConfig(0L, VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX, hex);
            if (rc == 0) {
                hasPublishedVcat = true;
                lastVcatEntryCount = count;
                lastVcatHash = hash;
                return count;
            }
            if (rc < 0) {
                diagRing.warn(
                    "VCAT_CONFIG_REJECTED",
                    "setConfig rejected key='" + VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX
                        + "' entries=" + count + " bytes=" + encoded.length + " rc=" + rc
                );
            }
            return 0;
        }
    }

    /**
     * Locates the running {@code minecraft-*.jar} from {@code mcInstance}'s code source, the
     * mapped {@code net/minecraft/client/Minecraft} class on {@code loader}, or a {@code jar:} URL
     * for {@code assets/minecraft/textures/font/ascii.png}. Returns {@code null} if no regular
     * {@code .jar} file can be resolved.
     */
    public Path discoverMcJarPath(ClassLoader loader, Object mcInstance) {
        if (mcInstance != null) {
            Path p = jarPathFromClass(mcInstance.getClass());
            if (p != null) {
                return p;
            }
        }
        SymbolTable sym = this.symbolTable;
        ClassLoader cl = loader != null ? loader : resolveDefaultSoundClassLoader();
        if (cl != null && sym != null) {
            String rtMc = sym.findClass(MOJANG_MINECRAFT);
            if (rtMc != null && !rtMc.isEmpty()) {
                try {
                    Class<?> mcCls = Class.forName(rtMc.replace('/', '.'), false, cl);
                    Path p = jarPathFromClass(mcCls);
                    if (p != null) {
                        return p;
                    }
                } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                    diagRing.info("MC_JAR_CLASS_MISS", "Could not inspect " + rtMc + " for JAR path: " + e.getMessage());
                }
            }
        }
        URL resUrl = cl != null ? cl.getResource(FONT_ASCII_FULL_PATH) : null;
        if (resUrl == null) {
            resUrl = ClassLoader.getSystemResource(FONT_ASCII_FULL_PATH);
        }
        return jarPathFromResourceUrl(resUrl);
    }

    /**
     * Streams active vanilla or resource-pack {@code ascii.png}, {@code nonlatin_european.png},
     * {@code default.json}, and {@code ui.mc_jar_path} into the native backend via
     * {@code setConfig(0L, ...)}. Reads from {@code resourceManager} first (so active resource
     * packs override vanilla fonts), then falls back to {@code loader}, the system
     * {@link ClassLoader}, and {@code mcJarPath}. Deduplicates uploads by content {@link Xxh64}.
     *
     * <p>When {@code default.json} references {@code minecraft:include/default} or
     * {@code minecraft:include/space}, also streams {@code assets/minecraft/font/include/default.json}
     * additively before {@code default.json} without altering the returned count.
     *
     * @return number of primary config entries uploaded on this call
     */
    public int streamMinecraftFonts(ClassLoader loader, Object resourceManager, Path mcJarPath) {
        return streamMinecraftFontsInternal(loader, resourceManager, mcJarPath, shouldLogMissingAsciiFont(null));
    }

    private int streamMinecraftFontsFromContext(Object mc, boolean logMissingAscii) {
        Object mcRef = mc != null ? mc : this.lastClientInstance;
        ClassLoader cl = resolveClientClassLoader(mcRef);
        Object rm = mcRef != null ? resolveClientResourceManager(mcRef, cl) : null;
        Path jar = discoverMcJarPath(cl, mcRef);
        return streamMinecraftFontsInternal(cl, rm, jar, logMissingAscii && !dedicatedServer);
    }

    private int streamMinecraftFontsInternal(
        ClassLoader loader, Object resourceManager, Path mcJarPath, boolean logMissingAscii
    ) {
        if (!backend.isBound() || shutdownDone) {
            return 0;
        }
        Path resolvedJar = mcJarPath != null ? mcJarPath : discoverMcJarPath(loader, this.lastClientInstance);
        synchronized (fontStreamLock) {
            if (!backend.isBound() || shutdownDone) {
                return 0;
            }
            int sent = 0;
            byte[] ascii = readMinecraftAsset(loader, resourceManager, resolvedJar, FONT_ASCII_REL_PATH, MAX_FONT_PNG_BYTES);
            if (ascii != null) {
                long h = Xxh64.hash(ascii, 0, ascii.length, 0L);
                if (!hasAsciiFontHash || h != lastAsciiFontHash) {
                    int rc = backend.setConfig(0L, CFG_MC_FONT_ASCII_HEX, toLowerHex(ascii));
                    if (rc == 0) {
                        lastAsciiFontHash = h;
                        hasAsciiFontHash = true;
                        sent++;
                    } else if (rc < 0) {
                        diagRing.warn(
                            "MC_FONT_CONFIG_REJECTED",
                            "setConfig rejected key='" + CFG_MC_FONT_ASCII_HEX + "' len=" + ascii.length + " rc=" + rc
                        );
                    }
                }
            } else {
                boolean wasLoaded = hasAsciiFontHash;
                if (wasLoaded) {
                    hasAsciiFontHash = false;
                    lastAsciiFontHash = 0L;
                    if (clearFontConfigKey(CFG_MC_FONT_ASCII_HEX)) {
                        sent++;
                    }
                }
                if (logMissingAscii || wasLoaded) {
                    String msg = (wasLoaded ? "Previously loaded " : "Failed to load ")
                        + FONT_ASCII_FULL_PATH
                        + (wasLoaded ? " is now missing from " : " from ")
                        + "resourceManager, ClassLoader, or mcJarPath=" + resolvedJar
                        + "; UI will fall back to built-in bitmap font";
                    // 1.7.10 passes gl_loader=0 on live LWJGL 2 clients (native wgl/glX/dlsym);
                    // modern versions with gl_loader=0 are headless/pre-GL, so log at WARN there.
                    if (lastInitGlLoaderAddr != 0L || mcVersion == HostAbi.MC_1_7_10) {
                        diagRing.error("MC_FONT_MISSING", msg);
                    } else {
                        diagRing.warn("MC_FONT_MISSING", msg);
                    }
                }
            }

            byte[] nonlatin = readMinecraftAsset(
                loader, resourceManager, resolvedJar, FONT_NONLATIN_REL_PATH, MAX_FONT_PNG_BYTES
            );
            if (nonlatin != null) {
                long h = Xxh64.hash(nonlatin, 0, nonlatin.length, 0L);
                if (!hasNonlatinFontHash || h != lastNonlatinFontHash) {
                    int rc = backend.setConfig(0L, CFG_MC_FONT_NONLATIN_HEX, toLowerHex(nonlatin));
                    if (rc == 0) {
                        lastNonlatinFontHash = h;
                        hasNonlatinFontHash = true;
                        sent++;
                    } else if (rc < 0) {
                        diagRing.warn(
                            "MC_FONT_CONFIG_REJECTED",
                            "setConfig rejected key='" + CFG_MC_FONT_NONLATIN_HEX + "' len=" + nonlatin.length + " rc=" + rc
                        );
                    }
                }
            } else if (hasNonlatinFontHash) {
                hasNonlatinFontHash = false;
                lastNonlatinFontHash = 0L;
                if (clearFontConfigKey(CFG_MC_FONT_NONLATIN_HEX)) {
                    sent++;
                }
                diagRing.warn(
                    "MC_FONT_MISSING",
                    "Previously loaded assets/minecraft/" + FONT_NONLATIN_REL_PATH
                        + " is now missing; cleared stale font hash and config"
                );
            }

            byte[] defJson = readMinecraftAsset(
                loader, resourceManager, resolvedJar, FONT_DEFAULT_JSON_REL_PATH, MAX_FONT_JSON_BYTES
            );
            if (defJson != null) {
                boolean includeChanged = false;
                if (referencesIncludeDefaultOrSpace(defJson)) {
                    byte[] incJson = readMinecraftAsset(
                        loader, resourceManager, resolvedJar, FONT_INCLUDE_DEFAULT_JSON_REL_PATH, MAX_FONT_JSON_BYTES
                    );
                    if (incJson != null) {
                        long ih = Xxh64.hash(incJson, 0, incJson.length, 0L);
                        if (!hasIncludeDefaultFontJsonHash || ih != lastIncludeDefaultFontJsonHash) {
                            int rc = backend.setConfig(0L, CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX, toLowerHex(incJson));
                            if (rc == 0) {
                                lastIncludeDefaultFontJsonHash = ih;
                                hasIncludeDefaultFontJsonHash = true;
                                includeChanged = true;
                            } else if (rc < 0) {
                                diagRing.warn(
                                    "MC_FONT_CONFIG_REJECTED",
                                    "setConfig rejected key='" + CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX
                                        + "' len=" + incJson.length + " rc=" + rc
                                );
                            }
                        }
                    } else if (hasIncludeDefaultFontJsonHash
                        && clearFontConfigKey(CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX)) {
                        hasIncludeDefaultFontJsonHash = false;
                        lastIncludeDefaultFontJsonHash = 0L;
                        includeChanged = true;
                    }
                } else if (hasIncludeDefaultFontJsonHash
                    && clearFontConfigKey(CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX)) {
                    hasIncludeDefaultFontJsonHash = false;
                    lastIncludeDefaultFontJsonHash = 0L;
                    includeChanged = true;
                }
                long h = Xxh64.hash(defJson, 0, defJson.length, 0L);
                if (!hasDefaultFontJsonHash || h != lastDefaultFontJsonHash || includeChanged) {
                    int rc = backend.setConfig(0L, CFG_MC_FONT_DEFAULT_JSON_HEX, toLowerHex(defJson));
                    if (rc == 0) {
                        lastDefaultFontJsonHash = h;
                        hasDefaultFontJsonHash = true;
                        sent++;
                    } else {
                        if (rc < 0) {
                            diagRing.warn(
                                "MC_FONT_CONFIG_REJECTED",
                                "setConfig rejected key='" + CFG_MC_FONT_DEFAULT_JSON_HEX + "' len=" + defJson.length + " rc=" + rc
                            );
                        }
                        if (includeChanged) {
                            // Force retry of default.json provider re-resolution on the next reload.
                            hasDefaultFontJsonHash = false;
                            lastDefaultFontJsonHash = 0L;
                        }
                    }
                }
            } else {
                if (hasIncludeDefaultFontJsonHash
                    && clearFontConfigKey(CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX)) {
                    hasIncludeDefaultFontJsonHash = false;
                    lastIncludeDefaultFontJsonHash = 0L;
                }
                if (hasDefaultFontJsonHash && clearFontConfigKey(CFG_MC_FONT_DEFAULT_JSON_HEX)) {
                    hasDefaultFontJsonHash = false;
                    lastDefaultFontJsonHash = 0L;
                    sent++;
                    diagRing.warn(
                        "MC_FONT_MISSING",
                        "Previously loaded assets/minecraft/" + FONT_DEFAULT_JSON_REL_PATH
                            + " is now missing; cleared stale font hash and config"
                    );
                }
            }

            if (resolvedJar != null && Files.isRegularFile(resolvedJar)) {
                String abs = resolvedJar.toAbsolutePath().toString();
                if (abs.toLowerCase(Locale.ROOT).endsWith(".jar") && !abs.equals(lastMcJarPathSent)) {
                    int rc = backend.setConfig(0L, CFG_MC_JAR_PATH, abs);
                    if (rc == 0) {
                        lastMcJarPathSent = abs;
                        sent++;
                    } else if (rc < 0) {
                        diagRing.warn(
                            "MC_FONT_CONFIG_REJECTED",
                            "setConfig rejected key='" + CFG_MC_JAR_PATH + "' rc=" + rc
                        );
                    }
                }
            }
            return sent;
        }
    }

    private static boolean referencesIncludeDefaultOrSpace(byte[] defJson) {
        String text = new String(defJson, StandardCharsets.UTF_8);
        return text.indexOf("\"minecraft:include/default\"") >= 0
            || text.indexOf("\"include/default\"") >= 0
            || text.indexOf("\"minecraft:include/space\"") >= 0
            || text.indexOf("\"include/space\"") >= 0;
    }

    private boolean clearFontConfigKey(String key) {
        int rc = backend.setConfig(0L, key, "");
        if (rc == 0) {
            return true;
        }
        if (rc < 0) {
            diagRing.info(
                "MC_FONT_CLEAR_REJECTED",
                "setConfig clear returned rc=" + rc + " for key='" + key + "'"
            );
        }
        return false;
    }

    private Object resolveClientResourceManager(Object mc, ClassLoader cl) {
        SymbolTable sym = this.symbolTable;
        Class<?> mcCls = mc.getClass();
        String[] descs = mcVersion == HostAbi.MC_1_7_10
            ? new String[] { "()L" + MOJANG_IRESOURCE_MANAGER + ";", "()L" + MOJANG_RESOURCE_MANAGER + ";" }
            : new String[] { "()L" + MOJANG_RESOURCE_MANAGER + ";", "()L" + MOJANG_IRESOURCE_MANAGER + ";" };
        if (sym != null) {
            for (int i = 0; i < descs.length; i++) {
                SymbolTable.Entry entry = sym.findMethod(MOJANG_MINECRAFT, "getResourceManager", descs[i]);
                if (entry != null && entry.name() != null && !entry.name().isEmpty()) {
                    try {
                        Method m = mcCls.getMethod(entry.name());
                        m.setAccessible(true);
                        return m.invoke(mc);
                    } catch (NoSuchMethodException absent) {
                        // Try next descriptor or direct method lookup below.
                    } catch (InvocationTargetException e) {
                        rethrowIfVmError(e.getCause());
                        diagRing.warn("MC_FONT_RM_WARN", "getResourceManager() threw: " + e.getCause());
                        return null;
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        diagRing.warn("MC_FONT_RM_WARN", "Failed invoking getResourceManager(): " + e.getMessage());
                    }
                }
            }
        }
        try {
            Method m = mcCls.getMethod("getResourceManager");
            m.setAccessible(true);
            return m.invoke(mc);
        } catch (NoSuchMethodException absent) {
            return null;
        } catch (InvocationTargetException e) {
            rethrowIfVmError(e.getCause());
            diagRing.warn("MC_FONT_RM_WARN", "getResourceManager() threw: " + e.getCause());
            return null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            diagRing.warn("MC_FONT_RM_WARN", "Failed invoking getResourceManager(): " + e.getMessage());
            return null;
        }
    }

    private byte[] readMinecraftAsset(
        ClassLoader loader, Object resourceManager, Path mcJarPath, String relPath, int maxBytes
    ) {
        if (resourceManager != null) {
            ClassLoader rmLoader = loader != null ? loader : resourceManager.getClass().getClassLoader();
            byte[] fromRm = readAssetFromResourceManager(rmLoader, resourceManager, relPath, maxBytes);
            if (fromRm != null) {
                return fromRm;
            }
        }
        String fullPath = "assets/minecraft/" + relPath;
        if (loader != null) {
            byte[] fromLoader = readAssetFromClassLoader(loader, fullPath, maxBytes);
            if (fromLoader != null) {
                return fromLoader;
            }
        }
        ClassLoader sysLoader = ClassLoader.getSystemClassLoader();
        if (sysLoader != null && sysLoader != loader) {
            byte[] fromSys = readAssetFromClassLoader(sysLoader, fullPath, maxBytes);
            if (fromSys != null) {
                return fromSys;
            }
        }
        if (mcJarPath != null && Files.isRegularFile(mcJarPath)) {
            return readAssetFromJar(mcJarPath, fullPath, maxBytes);
        }
        return null;
    }

    private byte[] readAssetFromResourceManager(
        ClassLoader loader, Object resourceManager, String relPath, int maxBytes
    ) {
        SymbolTable sym = this.symbolTable;
        ClassLoader cl = loader != null ? loader : resolveDefaultSoundClassLoader();
        if (mcVersion == HostAbi.MC_1_7_10) {
            byte[] leg = readAssetFromLegacyResourceManager(sym, cl, resourceManager, relPath, maxBytes);
            if (leg != null) {
                return leg;
            }
            return readAssetFromModernResourceManager(sym, cl, resourceManager, relPath, maxBytes);
        }
        byte[] mod = readAssetFromModernResourceManager(sym, cl, resourceManager, relPath, maxBytes);
        if (mod != null) {
            return mod;
        }
        return readAssetFromLegacyResourceManager(sym, cl, resourceManager, relPath, maxBytes);
    }

    private byte[] readAssetFromModernResourceManager(
        SymbolTable sym, ClassLoader cl, Object resourceManager, String relPath, int maxBytes
    ) {
        String[] idMojangs = mcVersion >= HostAbi.MC_26_1_2
            ? new String[] { MOJANG_IDENTIFIER, MOJANG_RESOURCE_LOCATION }
            : new String[] { MOJANG_RESOURCE_LOCATION, MOJANG_IDENTIFIER };
        for (int i = 0; i < idMojangs.length; i++) {
            String mojangId = idMojangs[i];
            Class<?> idCls = resolveMappedClass(sym, cl, mojangId);
            if (idCls == null) {
                continue;
            }
            Object idObj = createModernResourceId(sym, mojangId, idCls, relPath);
            if (idObj == null) {
                continue;
            }
            Method getRes = findMappedMethod1(
                sym, resourceManager.getClass(), MOJANG_RESOURCE_MANAGER, "getResource",
                "(L" + mojangId + ";)Ljava/util/Optional;", idCls
            );
            if (getRes == null) {
                getRes = findMappedMethod1(
                    sym, resourceManager.getClass(), MOJANG_RESOURCE_PROVIDER, "getResource",
                    "(L" + mojangId + ";)Ljava/util/Optional;", idCls
                );
            }
            if (getRes == null) {
                continue;
            }
            try {
                getRes.setAccessible(true);
                Object raw = getRes.invoke(resourceManager, idObj);
                Object res = raw instanceof Optional<?> ? ((Optional<?>) raw).orElse(null) : raw;
                if (res == null) {
                    return null;
                }
                Method open = findMappedMethod0(sym, res.getClass(), MOJANG_RESOURCE, "open", "()Ljava/io/InputStream;");
                if (open == null) {
                    open = findUniqueMethod0Returning(res.getClass(), InputStream.class);
                }
                if (open == null) {
                    return null;
                }
                open.setAccessible(true);
                Object streamObj = open.invoke(res);
                if (streamObj instanceof InputStream) {
                    try (InputStream in = (InputStream) streamObj) {
                        return readBoundedStream(in, maxBytes);
                    }
                }
                return null;
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                rethrowIfVmError(cause);
                if (!(cause instanceof FileNotFoundException)) {
                    diagRing.warn("MC_FONT_RM_READ_WARN", "ResourceManager failed reading '" + relPath + "': " + cause);
                }
                return null;
            } catch (IOException | ReflectiveOperationException | RuntimeException e) {
                if (!(e instanceof FileNotFoundException)) {
                    diagRing.warn("MC_FONT_RM_READ_WARN", "ResourceManager failed reading '" + relPath + "': " + e.getMessage());
                }
                return null;
            }
        }
        return null;
    }

    private byte[] readAssetFromLegacyResourceManager(
        SymbolTable sym, ClassLoader cl, Object resourceManager, String relPath, int maxBytes
    ) {
        Class<?> rlCls = resolveMappedClass(sym, cl, MOJANG_LEGACY_RESOURCE_LOCATION);
        if (rlCls == null) {
            return null;
        }
        Object rlObj;
        try {
            Constructor<?> ctor = rlCls.getConstructor(String.class, String.class);
            ctor.setAccessible(true);
            rlObj = ctor.newInstance("minecraft", relPath);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        Method getRes = findMappedMethod1(
            sym, resourceManager.getClass(), MOJANG_IRESOURCE_MANAGER, "getResource",
            "(L" + MOJANG_LEGACY_RESOURCE_LOCATION + ";)L" + MOJANG_IRESOURCE + ";", rlCls
        );
        Class<?> iResCls = resolveMappedClass(sym, cl, MOJANG_IRESOURCE);
        if (getRes == null && iResCls != null) {
            getRes = findUniqueMethod1Returning(resourceManager.getClass(), rlCls, iResCls);
        }
        if (getRes == null) {
            return null;
        }
        try {
            getRes.setAccessible(true);
            Object res = getRes.invoke(resourceManager, rlObj);
            if (res == null) {
                return null;
            }
            Method getStream = findMappedMethod0(
                sym, res.getClass(), MOJANG_IRESOURCE, "getInputStream", "()Ljava/io/InputStream;"
            );
            if (getStream == null) {
                getStream = findUniqueMethod0Returning(res.getClass(), InputStream.class);
            }
            if (getStream == null) {
                return null;
            }
            getStream.setAccessible(true);
            Object streamObj = getStream.invoke(res);
            if (streamObj instanceof InputStream) {
                try (InputStream in = (InputStream) streamObj) {
                    return readBoundedStream(in, maxBytes);
                }
            }
            return null;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            rethrowIfVmError(cause);
            if (!(cause instanceof FileNotFoundException)) {
                diagRing.warn("MC_FONT_RM_READ_WARN", "IResourceManager failed reading '" + relPath + "': " + cause);
            }
            return null;
        } catch (IOException | ReflectiveOperationException | RuntimeException e) {
            if (!(e instanceof FileNotFoundException)) {
                diagRing.warn("MC_FONT_RM_READ_WARN", "IResourceManager failed reading '" + relPath + "': " + e.getMessage());
            }
            return null;
        }
    }

    private Object createModernResourceId(SymbolTable sym, String mojangId, Class<?> idCls, String relPath) {
        String twoArgDesc = "(Ljava/lang/String;Ljava/lang/String;)L" + mojangId + ";";
        Method fromNs = findMappedStaticMethod(sym, idCls, mojangId, "fromNamespaceAndPath", twoArgDesc, String.class, String.class);
        if (fromNs != null) {
            try {
                fromNs.setAccessible(true);
                Object v = fromNs.invoke(null, "minecraft", relPath);
                if (v != null) {
                    return v;
                }
            } catch (InvocationTargetException e) {
                rethrowIfVmError(e.getCause());
                diagRing.warn("MC_FONT_ID_WARN", "fromNamespaceAndPath failed for '" + relPath + "': " + e.getCause());
            } catch (ReflectiveOperationException | RuntimeException e) {
                diagRing.warn("MC_FONT_ID_WARN", "fromNamespaceAndPath failed for '" + relPath + "': " + e.getMessage());
            }
        }
        String oneArgDesc = "(Ljava/lang/String;)L" + mojangId + ";";
        Method tryParse = findMappedStaticMethod(sym, idCls, mojangId, "tryParse", oneArgDesc, String.class);
        if (tryParse == null) {
            tryParse = findMappedStaticMethod(sym, idCls, mojangId, "parse", oneArgDesc, String.class);
        }
        if (tryParse != null) {
            try {
                tryParse.setAccessible(true);
                return tryParse.invoke(null, "minecraft:" + relPath);
            } catch (InvocationTargetException e) {
                rethrowIfVmError(e.getCause());
                diagRing.warn("MC_FONT_ID_WARN", "tryParse failed for '" + relPath + "': " + e.getCause());
            } catch (ReflectiveOperationException | RuntimeException e) {
                diagRing.warn("MC_FONT_ID_WARN", "tryParse failed for '" + relPath + "': " + e.getMessage());
            }
        }
        return null;
    }

    private static Class<?> resolveMappedClass(SymbolTable sym, ClassLoader cl, String mojangInternal) {
        if (cl == null) {
            return null;
        }
        String rt = sym != null ? sym.findClass(mojangInternal) : mojangInternal;
        if (rt == null || rt.isEmpty()) {
            return null;
        }
        try {
            return Class.forName(rt.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError | SecurityException absent) {
            return null;
        }
    }

    private static Method findMappedStaticMethod(
        SymbolTable sym, Class<?> cls, String mojangOwner, String mojangName, String mojangDesc, Class<?>... params
    ) {
        if (sym != null) {
            SymbolTable.Entry e = sym.findMethod(mojangOwner, mojangName, mojangDesc);
            if (e != null && e.name() != null && !e.name().isEmpty()) {
                Method m = tryGetMethod(cls, e.name(), params);
                if (m != null && Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            }
        }
        Method m = tryGetMethod(cls, mojangName, params);
        return (m != null && Modifier.isStatic(m.getModifiers())) ? m : null;
    }

    private static Method findMappedMethod0(
        SymbolTable sym, Class<?> cls, String mojangOwner, String mojangName, String mojangDesc
    ) {
        if (sym != null) {
            SymbolTable.Entry e = sym.findMethod(mojangOwner, mojangName, mojangDesc);
            if (e != null && e.name() != null && !e.name().isEmpty()) {
                Method m = tryGetMethod(cls, e.name());
                if (m != null && !Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            }
        }
        Method m = tryGetMethod(cls, mojangName);
        return (m != null && !Modifier.isStatic(m.getModifiers())) ? m : null;
    }

    private static Method findMappedMethod1(
        SymbolTable sym, Class<?> cls, String mojangOwner, String mojangName, String mojangDesc, Class<?> param
    ) {
        if (sym != null) {
            SymbolTable.Entry e = sym.findMethod(mojangOwner, mojangName, mojangDesc);
            if (e != null && e.name() != null && !e.name().isEmpty()) {
                Method m = tryGetMethod(cls, e.name(), param);
                if (m != null && !Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            }
        }
        Method m = tryGetMethod(cls, mojangName, param);
        return (m != null && !Modifier.isStatic(m.getModifiers())) ? m : null;
    }

    private static Field findMappedField(SymbolTable sym, Class<?> cls, String mojangOwner, String mojangName) {
        if (sym != null) {
            SymbolTable.Entry e = sym.findField(mojangOwner, mojangName);
            if (e != null && e.name() != null && !e.name().isEmpty()) {
                Field f = tryGetInstanceField(cls, e.name());
                if (f != null) {
                    return f;
                }
            }
        }
        return tryGetInstanceField(cls, mojangName);
    }

    private static Field tryGetInstanceField(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                if (!Modifier.isStatic(f.getModifiers())) {
                    if (!Modifier.isPublic(f.getModifiers()) || !Modifier.isPublic(cur.getModifiers())) {
                        f.setAccessible(true);
                    }
                    return f;
                }
            } catch (NoSuchFieldException | LinkageError | RuntimeException absent) {
                // Continue walking superclasses when the field is absent or inaccessible.
            }
        }
        return null;
    }

    private static Method tryGetMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException | SecurityException | LinkageError absent) {
            return null;
        }
    }

    private static Method findUniqueMethod0Returning(Class<?> cls, Class<?> retType) {
        Method match = null;
        Method[] methods = cls.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0 && m.getReturnType() == retType) {
                if (match != null && !match.getName().equals(m.getName())) {
                    return null;
                }
                match = m;
            }
        }
        return match;
    }

    private static Method findUniqueMethod1Returning(Class<?> cls, Class<?> paramType, Class<?> retType) {
        Method match = null;
        Method[] methods = cls.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                && m.getParameterTypes()[0] == paramType && retType.isAssignableFrom(m.getReturnType())) {
                if (match != null && !match.getName().equals(m.getName())) {
                    return null;
                }
                match = m;
            }
        }
        return match;
    }

    private byte[] readAssetFromClassLoader(ClassLoader cl, String fullPath, int maxBytes) {
        try (InputStream in = cl.getResourceAsStream(fullPath)) {
            if (in != null) {
                return readBoundedStream(in, maxBytes);
            }
        } catch (IOException | RuntimeException e) {
            diagRing.warn("MC_FONT_CL_READ_WARN", "ClassLoader failed reading '" + fullPath + "': " + e.getMessage());
        }
        return null;
    }

    private byte[] readAssetFromJar(Path jarPath, String fullPath, int maxBytes) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            ZipEntry ze = zf.getEntry(fullPath);
            if (ze == null || ze.isDirectory()) {
                return null;
            }
            long sz = ze.getSize();
            if (sz > maxBytes) {
                diagRing.warn("MC_FONT_TOO_LARGE", "JAR asset '" + fullPath + "' exceeds cap (" + sz + " > " + maxBytes + ")");
                return null;
            }
            try (InputStream in = zf.getInputStream(ze)) {
                return readBoundedStream(in, maxBytes);
            }
        } catch (IOException | RuntimeException e) {
            diagRing.warn("MC_FONT_JAR_READ_WARN", "JAR failed reading '" + fullPath + "' from " + jarPath + ": " + e.getMessage());
            return null;
        }
    }

    private static byte[] readBoundedStream(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n == 0) {
                continue;
            }
            total += n;
            if (total > maxBytes) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return total > 0 ? out.toByteArray() : null;
    }

    private static Path jarPathFromClass(Class<?> cls) {
        try {
            ProtectionDomain pd = cls.getProtectionDomain();
            CodeSource cs = pd != null ? pd.getCodeSource() : null;
            URL loc = cs != null ? cs.getLocation() : null;
            return jarPathFromFileUrl(loc);
        } catch (SecurityException e) {
            return null;
        }
    }

    private static Path jarPathFromResourceUrl(URL url) {
        if (url == null) {
            return null;
        }
        String proto = url.getProtocol();
        if ("jar".equalsIgnoreCase(proto)) {
            String spec = url.getFile();
            int bang = spec != null ? spec.indexOf("!/") : -1;
            if (bang > 0) {
                try {
                    return jarPathFromFileUrl(new URL(spec.substring(0, bang)));
                } catch (IOException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static Path jarPathFromFileUrl(URL url) {
        if (url == null || !"file".equalsIgnoreCase(url.getProtocol())) {
            return null;
        }
        try {
            Path p = Paths.get(url.toURI()).toAbsolutePath();
            if (Files.isRegularFile(p) && p.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                return p;
            }
        } catch (URISyntaxException | IllegalArgumentException | SecurityException e) {
            return null;
        }
        return null;
    }

    private static String toLowerHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_LOWER[v >>> 4];
            out[i * 2 + 1] = HEX_LOWER[v & 0x0F];
        }
        return new String(out);
    }

    private static void rethrowIfVmError(Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
    }

    /**
     * Parses a {@link File#pathSeparator}-delimited {@code -Dmarrow.clot} property (up to 16 slots),
     * falling back to {@code gameDir/pack.clot} or {@code gameDir/.marrow/pack.clot} when blank,
     * and mounts each file into the native backend if bound.
     *
     * @return number of {@code .clot} images mounted (when bound) or discovered on disk (when unbound).
     */
    public synchronized int mountClots(String clotProp) {
        return mountClots(resolveClotPaths(clotProp));
    }

    /** Mounts up to {@link #MAX_CLOT_SLOTS} (16) {@code .clot} files in slot order {@code 0..15}. */
    public synchronized int mountClots(List<Path> paths) {
        Arrays.fill(mountedClots, null);
        Arrays.fill(discoveredClots, null);
        mountedClotCount = 0;
        discoveredClotCount = 0;
        contentLoaded = false;
        hasContentDefs = false;
        invalidateJeiRecipeCache();
        virtualPack.clear();
        if (paths == null || paths.isEmpty()) {
            return 0;
        }
        long t0 = System.nanoTime();
        int disc = 0;
        int mounted = 0;
        for (int i = 0; i < paths.size(); i++) {
            Path p = paths.get(i);
            if (p == null) {
                continue;
            }
            if (disc >= MAX_CLOT_SLOTS) {
                diagRing.warn(
                    "CLOT_SLOT_LIMIT",
                    "Ignoring clot beyond " + MAX_CLOT_SLOTS + " slots: " + p
                );
                break;
            }
            Path abs = p.toAbsolutePath();
            if (!Files.isRegularFile(abs)) {
                diagRing.warn("CLOT_MISSING", "Clot file not found: " + abs);
                continue;
            }
            int discSlot = disc++;
            discoveredClots[discSlot] = abs;
            if (backend.isBound()) {
                long mapped = backend.mmapClot(mounted, abs.toString());
                if (mapped > 0L) {
                    int slot = mounted;
                    String cfgKey = slot == 0 ? "clot_path" : ("clot_path." + slot);
                    int rc = backend.setConfig(0L, cfgKey, abs.toString());
                    if (rc < 0) {
                        diagRing.warn("CLOT_CONFIG_WARN", "setConfig failed for " + cfgKey + " rc=" + rc);
                    }
                    mountedClots[mounted++] = abs;
                    mountVirtualPackSlot(slot, abs);
                } else {
                    diagRing.error(
                        "CLOT_MOUNT_FAIL",
                        "Failed to mount clot slot " + mounted + ": " + abs + " rc=" + mapped
                    );
                }
            } else {
                mountVirtualPackSlot(discSlot, abs);
            }
        }
        discoveredClotCount = disc;
        mountedClotCount = mounted;
        if (mounted > 0) {
            hostFrame.putLong(HostAbi.HF_CLOT_MMAP_US, Math.max(1L, (System.nanoTime() - t0) / 1000L));
            syncHooksMask();
        }
        return backend.isBound() ? mounted : disc;
    }

    private void mountVirtualPackSlot(int slot, Path clotPath) {
        try {
            virtualPack.mountClotFile(slot, clotPath);
        } catch (IOException | IllegalArgumentException e) {
            diagRing.warn(
                "VPACK_MOUNT_FAIL",
                "Failed mounting clot slot " + slot + " (" + clotPath + ") into VirtualPackV2: " + e.getMessage()
            );
        }
    }

    private List<Path> resolveClotPaths(String clotProp) {
        if (clotProp == null || clotProp.trim().isEmpty()) {
            Path p0 = gameDir.resolve("pack.clot");
            if (Files.isRegularFile(p0)) {
                return Collections.singletonList(p0);
            }
            Path p1 = gameDir.resolve(".marrow").resolve("pack.clot");
            if (Files.isRegularFile(p1)) {
                return Collections.singletonList(p1);
            }
            return Collections.emptyList();
        }
        List<String> raw = splitClotPaths(clotProp, File.pathSeparator);
        List<Path> out = new ArrayList<Path>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            String seg = raw.get(i);
            try {
                out.add(Paths.get(seg));
            } catch (InvalidPathException e) {
                diagRing.warn("CLOT_BAD_PATH", "Invalid clot path '" + seg + "': " + e.getMessage());
            }
        }
        return out;
    }

    /** Splits a path-separated clot list into trimmed non-empty segments (preserving entries beyond 16 so callers can warn). */
    public static List<String> splitClotPaths(String prop, String sep) {
        if (prop == null || prop.trim().isEmpty() || sep == null || sep.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        for (int i = 0, j; i <= prop.length(); i = j + sep.length()) {
            j = prop.indexOf(sep, i);
            if (j < 0) {
                j = prop.length();
            }
            String seg = prop.substring(i, j).trim();
            if (!seg.isEmpty()) {
                out.add(seg);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns an immutable list of active {@code .clot} paths discovered on disk (in slot order). */
    public synchronized List<Path> activeClotPaths() {
        int n = discoveredClotCount;
        if (n == 0) {
            return Collections.emptyList();
        }
        List<Path> out = new ArrayList<Path>(n);
        for (int i = 0; i < n; i++) {
            out.add(discoveredClots[i]);
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Parses and installs an {@code MVMAP} v1 binary symbol table (or resets to default empty/identity if empty).
     *
     * @throws IllegalStateException if the table was built for another Minecraft version
     */
    public SymbolTable loadMappings(byte[] mvmapRaw) {
        return loadMappings(mvmapRaw, "The symbol table", "<file>");
    }

    /** Loads an {@code MVMAP} v1 symbol table from disk. */
    public SymbolTable loadMappingsFromFile(Path filePath) throws IOException {
        Objects.requireNonNull(filePath, "filePath");
        return loadMappings(Files.readAllBytes(filePath), "Symbol table " + filePath, filePath.toString());
    }

    private SymbolTable loadMappings(byte[] mvmapRaw, String source, String outPath) {
        if (mvmapRaw == null || mvmapRaw.length == 0) {
            return installMappings(null);
        }
        return installMappings(parseMappings(mvmapRaw, source, "marrow mvmap dump", outPath));
    }

    /**
     * Installs the {@code MVMAP} v1 subtable ({@link #FOURCC_MMAP}) of the first mounted {@code .clot}
     * that carries one.
     *
     * @throws IllegalStateException if any mounted pack was fused for another Minecraft version. This
     *     holds on versions with readable names too: the pack's recipes and assets are just as foreign.
     */
    public SymbolTable loadMappingsFromMountedClots() {
        List<Path> clots = activeClotPaths();
        SymbolTable table = null;
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            byte[] raw = readMountedMvmap(clot, clots.size() == 1);
            if (raw != null && raw.length > 0) {
                SymbolTable parsed = parseMappings(raw, "Pack " + clot, "marrow fuse --compile <mod-dir>", clot.toString());
                if (table == null) {
                    table = parsed;
                }
            }
        }
        return installMappings(table);
    }

    private byte[] readMountedMvmap(Path clot, boolean onlyClot) {
        if (onlyClot) {
            // The backend verified this image when it mounted it, so asking it skips a second full hash.
            byte[] raw = queryBytes(HostAbi.QUERY_BIN_SUBTABLE, Integer.toUnsignedLong(FOURCC_MMAP));
            if (raw != null && raw.length > 0) {
                return raw;
            }
        }
        try {
            return ClotReader.readBinSubtable(clot, FOURCC_MMAP);
        } catch (IOException | IllegalArgumentException e) {
            diagRing.warn("CLOT_MVMAP_READ_FAIL", "Failed reading MVMAP from " + clot + ": " + e.getMessage());
            return null;
        }
    }

    private SymbolTable parseMappings(byte[] raw, String source, String rebuildCommand, String outPath) {
        SymbolTable parsed;
        try {
            parsed = SymbolTable.parse(raw);
        } catch (IllegalArgumentException e) {
            diagRing.error("MVMAP_INVALID", "Failed to parse MVMAP symbol table: " + e.getMessage());
            throw e;
        }
        if (parsed.mcCode() != mcVersion) {
            String running = HostCoreAgent.formatMcVersion(mcVersion);
            String msg = source + " is for Minecraft " + HostCoreAgent.formatMcVersion(parsed.mcCode())
                + ", but this game is Minecraft " + running + ". Rebuild it with: "
                + rebuildCommand + " --mc " + running + " -o " + outPath;
            diagRing.error("MVMAP_MC_MISMATCH", msg);
            throw new IllegalStateException(msg);
        }
        return parsed;
    }

    private SymbolTable installMappings(SymbolTable table) {
        if (table == null) {
            this.symbolTable = defaultSymbolTable(mcVersion);
            if (!symbolTable.isIdentityMode()) {
                String running = HostCoreAgent.formatMcVersion(mcVersion);
                diagRing.error(
                    "MVMAP_EMPTY",
                    "No symbol table for Minecraft " + running + ", whose names are obfuscated, so Marrow cannot hook"
                        + " the game. Load a pack built with: marrow fuse --compile <mod-dir> --mc " + running
                );
            }
        } else {
            this.symbolTable = table;
            ProxyBlockFactory.setSymbols(mcVersion, table);
            ProxyItemFactory.setSymbols(mcVersion, table);
        }
        resetOwnedDefaultSoundDispatcher();
        return symbolTable;
    }

    /** Parses and installs a declarative {@code MCPT1} patch table (or resets to empty if null/empty). */
    public McptPatchReader.PatchTable loadMcptPatches(byte[] mcptRaw) {
        if (mcptRaw == null || mcptRaw.length == 0) {
            this.patchTable = McptPatchReader.PatchTable.EMPTY;
            this.mcptDigest = null;
            syncAotPatchesCap();
            return this.patchTable;
        }
        try {
            McptPatchReader.PatchTable parsed = McptPatchReader.read(mcptRaw);
            this.patchTable = parsed;
            this.mcptDigest = Blake3.hash(mcptRaw);
            syncAotPatchesCap();
            return parsed;
        } catch (IllegalArgumentException e) {
            diagRing.error("MCPT_INVALID", "Failed to parse MCPT1 patch table: " + e.getMessage());
            throw e;
        }
    }

    /** Loads a declarative {@code MCPT1} patch table from disk. */
    public McptPatchReader.PatchTable loadMcptPatchesFromFile(Path filePath) throws IOException {
        Objects.requireNonNull(filePath, "filePath");
        return loadMcptPatches(Files.readAllBytes(filePath));
    }

    /**
     * Loads and merges {@code MCPT1} patch tables ({@link #MCPT1_PATCH_ENTRY_NAME}) from mounted
     * {@code .clot} {@link #SECT_CLASS_PATCHES} sections in slot order {@code 0..15}.
     */
    public McptPatchReader.PatchTable loadMcptPatchesFromMountedClots() {
        List<Path> clots = activeClotPaths();
        if (clots.size() <= 1 && backend.isBound()) {
            long keyHash = Xxh64.hash(MCPT1_PATCH_ENTRY_NAME, 0L);
            byte[] queried = queryBytes(HostAbi.QUERY_CLASS_PATCH, keyHash);
            if (queried != null && queried.length > 0) {
                return loadMcptPatches(queried);
            }
        }
        if (clots.isEmpty()) {
            return loadMcptPatches(null);
        }
        List<McptPatchReader.PatchEntry> merged = new ArrayList<McptPatchReader.PatchEntry>();
        Blake3.Hasher combined = new Blake3.Hasher();
        int totalPoolBytes = 0;
        int loadedTables = 0;
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            try {
                byte[] blob = ClotReader.readClassPatch(clot, MCPT1_PATCH_ENTRY_NAME);
                if (blob == null || blob.length == 0) {
                    continue;
                }
                McptPatchReader.PatchTable table = McptPatchReader.read(blob);
                merged.addAll(table.entries());
                totalPoolBytes += table.poolBytes();
                combined.updateIntLe(blob.length);
                combined.update(blob);
                loadedTables++;
            } catch (IOException | IllegalArgumentException e) {
                diagRing.warn("CLOT_MCPT_READ_FAIL", "Failed reading MCPT1 from " + clot + ": " + e.getMessage());
            }
        }
        if (loadedTables == 0) {
            return loadMcptPatches(null);
        }
        if (loadedTables > 1) {
            Collections.sort(merged, new Comparator<McptPatchReader.PatchEntry>() {
                @Override
                public int compare(McptPatchReader.PatchEntry a, McptPatchReader.PatchEntry b) {
                    int cmp = a.owner.compareTo(b.owner);
                    if (cmp != 0) {
                        return cmp;
                    }
                    cmp = a.member.compareTo(b.member);
                    if (cmp != 0) {
                        return cmp;
                    }
                    cmp = a.desc.compareTo(b.desc);
                    if (cmp != 0) {
                        return cmp;
                    }
                    return Short.compare(a.priority, b.priority);
                }
            });
        }
        McptPatchReader.PatchTable table = new McptPatchReader.PatchTable(merged, totalPoolBytes);
        this.patchTable = table;
        this.mcptDigest = combined.digest();
        syncAotPatchesCap();
        return table;
    }

    /** Loads {@link ItemDef88} records and optional {@link Msh2ShapeReader} shapes from an {@code MCNT} section at base index {@code 0}. */
    public void loadContentDefs(byte[] mcntRaw) {
        loadContentDefs(mcntRaw, 0);
    }

    /**
     * Loads {@link ItemDef88} records and optional {@link Msh2ShapeReader} shapes from an
     * {@code MCNT} section, assigning item {@code defId} values starting at {@code baseDefIndex}.
     * When {@code baseDefIndex == 0}, replaces prior item definitions; when
     * {@code baseDefIndex > 0}, appends to the existing definitions without clearing prior entries.
     *
     * @return the next cumulative definition index ({@code baseDefIndex + decodedCount}), or
     *         {@code baseDefIndex} if the section was empty, invalid, or failed to parse.
     */
    public int loadContentDefs(byte[] mcntRaw, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("baseDefIndex must be non-negative: " + baseDefIndex);
        }
        if (mcntRaw == null || mcntRaw.length < ItemDef88.MCNT_HEADER_BYTES) {
            return baseDefIndex;
        }
        if (Xxh64.le32(mcntRaw, 0) != ItemDef88.MCNT_MAGIC) {
            return baseDefIndex;
        }
        int nextBase = baseDefIndex;
        try {
            ItemDef88[] decoded = ItemDef88.decodeTableFromMcnt(mcntRaw, baseDefIndex);
            installItemDefs(decoded, baseDefIndex == 0);
            nextBase = baseDefIndex + decoded.length;
        } catch (IllegalArgumentException e) {
            diagRing.warn("MCNT_ITEM_PARSE_FAIL", "Failed parsing MCNT item table: " + e.getMessage());
        }
        try {
            Msh2ShapeReader shapes = Msh2ShapeReader.parseFromMcnt(mcntRaw);
            if (shapes != null) {
                this.shapeReader = shapes;
                ProxyBlockFactory.setShapeReader(shapes);
            }
        } catch (IllegalArgumentException e) {
            diagRing.warn("MCNT_SHAPE_PARSE_FAIL", "Failed parsing MCNT shapes: " + e.getMessage());
        }
        try {
            this.blockStateProps = ProxyBlockFactory.registerStatePropsFromMcnt(mcntRaw);
        } catch (IllegalArgumentException e) {
            diagRing.warn("MCNT_STATE_PROP_PARSE_FAIL", "Failed parsing MCNT block state props: " + e.getMessage());
        }
        if (baseDefIndex == 0 || mcntTableNonEmpty(mcntRaw, HostKeybindBridge.TBL_KEYBIND)) {
            List<HostKeybindBridge.KeybindSpec> decodedKb = mergeMcntKeybinds(
                Collections.singletonList(mcntRaw), diagRing, "MCNT_KEYBIND_PARSE_FAIL"
            );
            synchronized (keybindDefsLock) {
                if (baseDefIndex == 0) {
                    this.keybindDefs = decodedKb;
                } else if (!decodedKb.isEmpty()) {
                    Map<String, HostKeybindBridge.KeybindSpec> combined =
                        new LinkedHashMap<String, HostKeybindBridge.KeybindSpec>();
                    List<HostKeybindBridge.KeybindSpec> prev = this.keybindDefs;
                    for (int i = 0; i < prev.size(); i++) {
                        HostKeybindBridge.KeybindSpec s = prev.get(i);
                        combined.put(s.translationKey, s);
                    }
                    for (int i = 0; i < decodedKb.size(); i++) {
                        HostKeybindBridge.KeybindSpec s = decodedKb.get(i);
                        if (!combined.containsKey(s.translationKey)) {
                            combined.put(s.translationKey, s);
                        }
                    }
                    this.keybindDefs = Collections.unmodifiableList(
                        new ArrayList<HostKeybindBridge.KeybindSpec>(combined.values())
                    );
                }
            }
        }
        this.hasContentDefs = true;
        this.contentLoaded = true;
        return nextBase;
    }

    List<HostKeybindBridge.KeybindSpec> keybindDefs() {
        return keybindDefs;
    }

    /**
     * Ensures mounted {@code .clot} {@code MCNT} content definitions are parsed and published
     * to {@link ProxyBlockFactory} and {@link ProxyItemFactory}, even before client
     * initialization populates {@code activeHooksMask} (for example, prior to
     * {@code BuiltInRegistries.freeze()}).
     *
     * <p>Idempotent and thread-safe. Returns {@code true} when an {@code MCNT} section is loaded.
     */
    public boolean ensureContentLoaded() {
        if (contentLoaded) {
            return hasContentDefs;
        }
        synchronized (this) {
            if (contentLoaded) {
                return hasContentDefs;
            }
            loadContentDefsFromMountedClots();
            contentLoaded = true;
            if (hasContentDefs) {
                syncProxyFactories();
            }
            return hasContentDefs;
        }
    }

    /**
     * Loads optional {@code MCNT} content definitions from the merged native query section when
     * available, or from every mounted {@code .clot} containing {@code MCNT} using cumulative
     * {@code baseDefIndex} offsets so later sections do not overwrite index {@code 0}.
     */
    public void loadContentDefsFromMountedClots() {
        byte[] raw = queryBytes(HostAbi.QUERY_CLOT_SECTION, SECT_CONTENT_DEFS);
        if (raw != null && raw.length > 0) {
            loadContentDefs(raw, 0);
            return;
        }
        List<Path> clots = activeClotPaths();
        int nextBase = 0;
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            try {
                byte[] sec = ClotReader.readSection(clot, SECT_CONTENT_DEFS);
                if (sec != null && sec.length >= ItemDef88.MCNT_HEADER_BYTES
                    && Xxh64.le32(sec, 0) == ItemDef88.MCNT_MAGIC) {
                    nextBase = loadContentDefs(sec, nextBase);
                }
            } catch (IOException | IllegalArgumentException e) {
                diagRing.warn("CLOT_MCNT_READ_FAIL", "Failed reading MCNT from " + clot + ": " + e.getMessage());
            }
        }
    }

    /** Installs decoded {@link ItemDef88} metadata for max-stack validation and content queries. */
    public void loadItemDefs(ItemDef88[] defs) {
        installItemDefs(defs, true);
    }

    /**
     * Installs decoded {@link ItemDef88} metadata with a cumulative {@code baseDefIndex} offset.
     * When {@code baseDefIndex == 0}, replaces prior entries verbatim; when
     * {@code baseDefIndex > 0}, shifts each entry's {@code defId} by {@code baseDefIndex} and
     * appends without clearing existing entries.
     *
     * @return {@code baseDefIndex + (defs == null ? 0 : defs.length)}.
     */
    public int loadItemDefs(ItemDef88[] defs, int baseDefIndex) {
        if (baseDefIndex < 0) {
            throw new IllegalArgumentException("baseDefIndex must be non-negative: " + baseDefIndex);
        }
        if (defs == null || defs.length == 0) {
            if (baseDefIndex == 0) {
                installItemDefs(null, true);
            }
            return baseDefIndex;
        }
        long next = (long) baseDefIndex + defs.length;
        if (next > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                "defId overflow for baseDefIndex=" + baseDefIndex + " count=" + defs.length);
        }
        if (baseDefIndex == 0) {
            installItemDefs(defs, true);
            return defs.length;
        }
        ItemDef88[] rebased = new ItemDef88[defs.length];
        for (int i = 0; i < defs.length; i++) {
            ItemDef88 d = defs[i];
            if (d == null) {
                continue;
            }
            int shifted;
            if (d.defId < 0) {
                shifted = baseDefIndex + i;
            } else {
                long target = (long) d.defId + baseDefIndex;
                if (target > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException(
                        "defId overflow for defId=" + d.defId + " baseDefIndex=" + baseDefIndex);
                }
                shifted = (int) target;
            }
            rebased[i] = d.withDefId(shifted);
        }
        installItemDefs(rebased, false);
        return (int) next;
    }

    private synchronized void installItemDefs(ItemDef88[] defs, boolean clearExisting) {
        if (clearExisting) {
            ProxyItemFactory.clearItemDefs();
            if (defs == null || defs.length == 0) {
                this.itemDefs = new ItemDef88[0];
                this.itemDefsByHash = Collections.emptyMap();
                return;
            }
            ItemDef88[] copy = defs.clone();
            Map<Long, ItemDef88> map = new HashMap<Long, ItemDef88>(copy.length * 2);
            for (int i = 0; i < copy.length; i++) {
                ItemDef88 d = copy[i];
                if (d != null) {
                    map.put(Long.valueOf(d.idHash), d);
                    ProxyItemFactory.registerItemDef(d);
                }
            }
            this.itemDefs = copy;
            this.itemDefsByHash = Collections.unmodifiableMap(map);
            return;
        }
        if (defs == null || defs.length == 0) {
            return;
        }
        ItemDef88[] prev = this.itemDefs;
        ItemDef88[] combined = Arrays.copyOf(prev, prev.length + defs.length);
        System.arraycopy(defs, 0, combined, prev.length, defs.length);
        Map<Long, ItemDef88> map = new HashMap<Long, ItemDef88>(this.itemDefsByHash);
        for (int i = 0; i < defs.length; i++) {
            ItemDef88 d = defs[i];
            if (d != null) {
                Long key = Long.valueOf(d.idHash);
                if (!map.containsKey(key)) {
                    map.put(key, d);
                }
                ProxyItemFactory.registerItemDef(d);
            }
        }
        this.itemDefs = combined;
        this.itemDefsByHash = Collections.unmodifiableMap(map);
    }

    /** Parses and installs an {@code MSH2} block-shape table. */
    public Msh2ShapeReader loadShapes(byte[] msh2Raw) {
        if (msh2Raw == null || msh2Raw.length == 0) {
            this.shapeReader = Msh2ShapeReader.empty();
            ProxyBlockFactory.setShapeReader(this.shapeReader);
            return this.shapeReader;
        }
        try {
            Msh2ShapeReader parsed = Msh2ShapeReader.parse(msh2Raw);
            this.shapeReader = parsed;
            ProxyBlockFactory.setShapeReader(parsed);
            return parsed;
        } catch (IllegalArgumentException e) {
            diagRing.error("MSH2_INVALID", "Failed to parse MSH2 shape table: " + e.getMessage());
            throw e;
        }
    }

    /** Publishes this runtime's shape reader, port store, and item definitions into {@link ProxyBlockFactory} and {@link ProxyItemFactory}. */
    public synchronized void syncProxyFactories() {
        if (symbolTable != null) {
            ProxyBlockFactory.setSymbols(mcVersion, symbolTable);
            ProxyItemFactory.setSymbols(mcVersion, symbolTable);
        }
        ProxyBlockFactory.setShapeReader(shapeReader);
        ProxyBlockFactory.setPortStore(portStore);
        ItemDef88[] defs = itemDefs;
        ProxyItemFactory.clearItemDefs();
        for (int i = 0; i < defs.length; i++) {
            ItemDef88 d = defs[i];
            if (d != null) {
                ProxyItemFactory.registerItemDef(d);
            }
        }
    }

    /**
     * Opens the persistent {@link TransformCache} for the default stage using the active
     * {@link SymbolTable}, {@code MCPT1} digest, {@code mcVersion}, {@code headless}, and
     * {@code dedicatedServer} flags, and stores it on {@link #transformCache()}.
     */
    public TransformCache openTransformCache(Path cacheDir, byte[] agentJarBlake3) {
        TransformCache cache = openTransformCache(cacheDir, agentJarBlake3, CACHE_STAGE_DEFAULT);
        this.transformCache = cache;
        return cache;
    }

    /**
     * Opens a stage-scoped {@link TransformCache} (for example {@code "mc17"}, {@code "mc21"},
     * {@code "mc26"}, or {@code "mcpt"}) whose key folds in {@code headless},
     * {@code dedicatedServer}, {@code mcVersion}, {@link SymbolTable}, and {@code MCPT1}.
     */
    public TransformCache openTransformCache(Path cacheDir, byte[] agentJarBlake3, String stage) {
        Path dir = cacheDir != null ? cacheDir : TransformCache.defaultCacheDir(gameDir);
        return new TransformCache(dir, agentJarBlake3, computeMappingsDigest(stage), diagRing);
    }

    /**
     * Returns the 32-byte digest used to key {@link TransformCache} for the default stage.
     *
     * @see #computeMappingsDigest(String)
     */
    public byte[] computeMappingsDigest() {
        return computeMappingsDigest(CACHE_STAGE_DEFAULT);
    }

    /**
     * Returns the 32-byte digest used to key {@link TransformCache} for {@code stage}.
     * Always folds in {@code symbolTable.imageHash()}, the optional {@code MCPT1} digest,
     * {@code mcVersion}, {@code headless}, {@code dedicatedServer}, and a length-prefixed
     * transformer stage tag so reusing a game directory across modes or stages never returns
     * wrong-side cached bytecode.
     */
    public byte[] computeMappingsDigest(String stage) {
        String effectiveStage = stage != null ? stage : "";
        byte[] stageBytes = effectiveStage.getBytes(StandardCharsets.UTF_8);
        byte[] symHash = symbolTable.imageHash();
        byte[] patchHash = this.mcptDigest;
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(CACHE_DIGEST_DOMAIN);
        h.update(symHash);
        h.updateIntLe(patchHash != null ? patchHash.length : 0);
        if (patchHash != null) {
            h.update(patchHash);
        }
        h.updateIntLe(mcVersion);
        h.updateIntLe((headless ? 1 : 0) | (dedicatedServer ? 2 : 0));
        h.updateIntLe(stageBytes.length);
        h.update(stageBytes);
        return h.digest();
    }

    /**
     * Builds an unambiguous {@link TransformCache} lookup name scoped by transformer stage,
     * {@code headless}, and {@code dedicatedServer} flags so even callers sharing a single
     * {@link TransformCache} instance across modes or stages never collide.
     */
    public static String cacheKey(String stage, boolean headless, boolean dedicatedServer, String internalName) {
        String s = stage != null ? stage : "";
        String n = internalName != null ? internalName : "";
        return s.length() + ":" + s + "|h=" + (headless ? '1' : '0') + "|s=" + (dedicatedServer ? '1' : '0') + "|" + n;
    }

    /** Runs one fixed-rate client game tick on the client thread. */
    public int onClientTick() {
        return onClientTick(null, mcVersion);
    }

    /**
     * Records the client's active dimension ID and publishes it to {@code HF_DIMENSION_ID}
     * under {@code eventContextLock} so a concurrent server block event dispatch cannot
     * observe a clobbered dimension.
     */
    public void setClientDimension(int dimId) {
        synchronized (eventContextLock) {
            this.clientDimensionId = dimId;
            this.clientDimensionSet = true;
            if (!serverDimensionDispatchActive) {
                hostFrame.putInt(HostAbi.HF_DIMENSION_ID, dimId);
            }
        }
    }

    /**
     * Records the server's active dimension ID without overwriting the client dimension
     * tracked for client ticks and render passes. On a dedicated server, publishes the
     * dimension to {@code HF_DIMENSION_ID} when no server event dispatch is active.
     */
    public void setServerDimension(int dimId) {
        synchronized (eventContextLock) {
            this.serverDimensionId = dimId;
            if (dedicatedServer && !serverDimensionDispatchActive) {
                hostFrame.putInt(HostAbi.HF_DIMENSION_ID, dimId);
            }
        }
    }

    /** Returns {@code true} when {@link #onClientTick} may invoke {@code backend.pollControl}. */
    private boolean shouldPollControlOnClientTick() {
        return shouldPollControlOnClientTick(System.nanoTime());
    }

    boolean shouldPollControlOnClientTick(long nowNanos) {
        if (dedicatedServer) {
            return true;
        }
        if (!hudActive) {
            return true;
        }
        if (mcVersion == HostAbi.MC_1_7_10) {
            return false;
        }
        long elapsed = nowNanos - lastHudPollNanos;
        if (elapsed <= HUD_POLL_FALLBACK_NANOS) {
            return false;
        }
        if (isFramebufferMinimizedForHudPoll()) {
            return true;
        }
        return elapsed > HUD_POLL_ACTIVE_FALLBACK_NANOS;
    }

    private boolean isFramebufferMinimizedForHudPoll() {
        if (framebufferMinimized) {
            return true;
        }
        OffHeapRegion frame = this.hostFrame;
        return frame == null
            || frame.address() == 0L
            || frame.getInt(HostAbi.HF_FB_WIDTH) <= 0
            || frame.getInt(HostAbi.HF_FB_HEIGHT) <= 0;
    }

    private int dispatchClientHookWithDimension(long hookBit) {
        synchronized (eventContextLock) {
            if (clientDimensionSet) {
                hostFrame.putInt(HostAbi.HF_DIMENSION_ID, clientDimensionId);
            }
            return dispatchIfActive(hookBit);
        }
    }

    /** Runs one fixed-rate client game tick on the client thread. */
    public int onClientTick(Object mc, int versionTag) {
        if (mc != null) {
            boolean changed = (this.lastClientInstance != mc);
            this.lastClientInstance = mc;
            if ((changed || !mcFontsAttemptedWithClient) && !dedicatedServer && initialized && backend.isBound() && !shutdownDone) {
                this.mcFontsAttemptedWithClient = true;
                streamMinecraftFontsFromContext(mc, shouldLogMissingAsciiFont(mc));
            }
        }
        flushPendingOldLightingChunkRebuild(mc);
        clientTickCount++;
        hostFrame.putLong(HostAbi.HF_WALL_TIME_NS, System.nanoTime() - startNs);
        int out = dispatchClientHookWithDimension(HostAbi.HOOK_CLIENT_TICK);
        syncClientOutputs(out);
        if (initialized && agentEnabled && shouldPollControlOnClientTick()) {
            int rc = backend.pollControl(hostFrame.address());
            if (rc < 0) {
                diagRing.warn("POLL_CONTROL_FAIL", "pollControl returned " + rc);
            }
            syncHooksMask();
        }
        if (pendingS2cNotify) {
            pendingS2cNotify = false;
            dispatchClientHookWithDimension(HostAbi.HOOK_NET_S2C);
        }
        drainClientCommands();
        drainSoundQueueIfPlayerAttached(mc);
        drainNativeDiag();
        publishDiagnostics();
        return out;
    }

    /** Runs one fixed-rate server tick on the server thread. */
    public int onServerTick() {
        return onServerTick(null);
    }

    /** Runs one fixed-rate server tick on the server thread. */
    public int onServerTick(Object server) {
        if (dedicatedServer && !initialized) {
            ensureServerInitialized();
        }
        clearPendingWorldLoadChunkIngest();
        resetPlayerDestroyScopesOnTick();
        long tick = serverTickCount + 1L;
        serverTickCount = tick;
        hostFrame.putLong(HostAbi.HF_SERVER_TICK, tick);
        int out = dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
        drainServerCommands();
        if (hasPendingNetC2s()) {
            dispatchIfActive(HostAbi.HOOK_NET_C2S);
            drainServerCommands();
        }
        drainJeiC2sPackets();
        if (dedicatedServer) {
            drainNativeDiag();
            publishDiagnostics();
        }
        return out;
    }

    /** Runs the start-of-frame render hook on the client/render thread. */
    public int onFrameBegin() {
        return onFrameBegin(null);
    }

    /** Runs the start-of-frame render hook on the client/render thread. */
    public int onFrameBegin(Object mc) {
        if (mc != null) {
            boolean changed = (this.lastClientInstance != mc);
            this.lastClientInstance = mc;
            if ((changed || !mcFontsAttemptedWithClient) && !dedicatedServer && initialized && backend.isBound() && !shutdownDone) {
                this.mcFontsAttemptedWithClient = true;
                streamMinecraftFontsFromContext(mc, shouldLogMissingAsciiFont(mc));
            }
        }
        flushPendingOldLightingChunkRebuild(mc);
        inputNormalizer.beginFrame();
        long nowFrameNs = System.nanoTime();
        long frameIdx = frameCount + 1L;
        frameCount = frameIdx;
        if (frameIdx == 1L) {
            worldLoadPhases.markOnce(WorldLoadAccel.PHASE_FIRST_FRAME);
        }
        long prevSpikeNs = this.lastSpikeFrameNs;
        this.lastSpikeFrameNs = nowFrameNs;
        if (prevSpikeNs != 0L) {
            String spikeLine = frameSpikeTracker.recordFrameNanos(nowFrameNs - prevSpikeNs);
            if (spikeLine != null) {
                System.out.println(spikeLine);
            }
        }
        hostFrame.putLong(HostAbi.HF_FRAME_INDEX, frameIdx);
        hostFrame.putLong(HostAbi.HF_WALL_TIME_NS, nowFrameNs - startNs);
        flushInputToHostFrame();
        flushRenderToHostFrame();
        int out = dispatchClientHookWithDimension(HostAbi.HOOK_FRAME_BEGIN);
        syncClientOutputs(out);
        if (pendingS2cNotify) {
            pendingS2cNotify = false;
            dispatchClientHookWithDimension(HostAbi.HOOK_NET_S2C);
        }
        drainClientCommands();
        drainSoundQueueIfPlayerAttached(mc);
        return out;
    }

    /** Runs the post-world 3D render hook on the client/render thread. */
    public int onWorldPost() {
        return onWorldPost(null, null, null, mcVersion);
    }

    /** Runs the post-world 3D render hook on the client/render thread. */
    public int onWorldPost(Object target, Object mv, Object proj, int versionTag) {
        flushRenderToHostFrame();
        if (gbufferBridge.isEnabled()) {
            syncShaderUniforms();
            if (backend.isBound()) {
                boolean drawScoped = gbufferBridge.isDrawScopedSwap();
                boolean drawn = gbufferBridge.hasRenderedGbufferThisFrame()
                    || (!drawScoped && gbufferBridge.isGeometryDrawnThisFrame()
                        && (gbufferBridge.isGbufferClearedThisFrame() || gbufferBridge.getGbufferFbo() <= 0));
                if (drawScoped || drawn) {
                    setConfig(CFG_BLOODSTREAM_GEOM_DRAWN, drawn ? "1" : "0");
                }
            }
        }
        int out = dispatchClientHookWithDimension(HostAbi.HOOK_WORLD_POST);
        syncClientOutputs(out);
        return out;
    }

    /** Runs the 2D HUD render hook on the client/render thread. */
    public int onHud2d(float partialTick) {
        return onHud2d(null, partialTick, mcVersion);
    }

    /** Runs the 2D HUD render hook on the client/render thread. */
    public int onHud2d(Object target, float partialTick, int versionTag) {
        renderFrameSync.setPartialTick(partialTick);
        hostFrame.putFloat(HostAbi.HF_PARTIAL_TICK, partialTick);
        boolean hudDispatched;
        int out;
        synchronized (eventContextLock) {
            if (clientDimensionSet) {
                hostFrame.putInt(HostAbi.HF_DIMENSION_ID, clientDimensionId);
            }
            hudDispatched = initialized && (activeHooksMask & HostAbi.HOOK_HUD_2D) != 0L;
            out = dispatchIfActive(HostAbi.HOOK_HUD_2D);
        }
        if (hudDispatched) {
            lastHudPollNanos = System.nanoTime();
            hudActive = true;
        }
        syncClientOutputs(out);
        return out;
    }

    /** Runs the end-of-frame render hook on the client/render thread. */
    public int onFrameEnd(Object mc) {
        int out = dispatchIfActive(HostAbi.HOOK_FRAME_END);
        syncClientOutputs(out);
        return out;
    }

    /** Notifies the runtime and native backend of a framebuffer resize on the client/render thread. */
    public void onResize(Object target, int width, int height) {
        boolean minimized = (width <= 0 || height <= 0);
        framebufferMinimized = minimized;
        if (!minimized) {
            hostFrame.putInt(HostAbi.HF_FB_WIDTH, width);
            hostFrame.putInt(HostAbi.HF_FB_HEIGHT, height);
        }
        if (initialized) {
            backend.onResize(hostFrame.address(), width, height);
            syncHooksMask();
        }
    }

    /**
     * Authoritative single-fire block event entry point gated through {@link WorldEventGate}.
     * Client-side events, passive removals nested inside a player destroy, and duplicate
     * {@code (serverTick, eventKind, playerEntityId, blockPos64)} tuples are dropped cleanly.
     */
    public int onBlockEvent(
        boolean isClientSide,
        boolean fromPassiveRemoval,
        int eventKind,
        long playerEntityId,
        int dimId,
        int x,
        int y,
        int z,
        int face,
        Object blockStateOrBlock,
        int handOrdinal,
        boolean sneaking,
        Object heldStack
    ) {
        return onBlockEvent(
            isClientSide, fromPassiveRemoval, eventKind, playerEntityId, dimId,
            x, y, z, face, blockStateOrBlock, handOrdinal, sneaking, heldStack, 0
        );
    }

    /** Overload of {@link #onBlockEvent} forwarding {@code extraFlags} (such as {@link WorldEventGate#EV_FLAG_CREATIVE}). */
    public int onBlockEvent(
        boolean isClientSide,
        boolean fromPassiveRemoval,
        int eventKind,
        long playerEntityId,
        int dimId,
        int x,
        int y,
        int z,
        int face,
        Object blockStateOrBlock,
        int handOrdinal,
        boolean sneaking,
        Object heldStack,
        int extraFlags
    ) {
        return worldEventGate.fireAt(
            blockEventSink,
            blockDefIdResolver,
            isClientSide,
            fromPassiveRemoval,
            serverTickCount,
            eventKind,
            playerEntityId,
            dimId,
            x,
            y,
            z,
            face,
            blockStateOrBlock,
            handOrdinal,
            sneaking,
            heldStack,
            extraFlags
        );
    }

    /** Authoritative single-fire block event entry point when the caller already holds {@code (defId, stateMeta)}. */
    public int onBlockEvent(
        boolean isClientSide,
        boolean fromPassiveRemoval,
        int eventKind,
        long playerEntityId,
        int dimId,
        long blockPos64,
        int face,
        int defId,
        int stateMeta,
        int handOrdinal,
        boolean sneaking,
        Object heldStack
    ) {
        return onBlockEvent(
            isClientSide, fromPassiveRemoval, eventKind, playerEntityId, dimId,
            blockPos64, face, defId, stateMeta, handOrdinal, sneaking, heldStack, 0
        );
    }

    /** Overload of {@link #onBlockEvent} with explicit {@code (defId, stateMeta)} and {@code extraFlags}. */
    public int onBlockEvent(
        boolean isClientSide,
        boolean fromPassiveRemoval,
        int eventKind,
        long playerEntityId,
        int dimId,
        long blockPos64,
        int face,
        int defId,
        int stateMeta,
        int handOrdinal,
        boolean sneaking,
        Object heldStack,
        int extraFlags
    ) {
        return worldEventGate.fireWithDefId(
            blockEventSink,
            isClientSide,
            fromPassiveRemoval,
            serverTickCount,
            eventKind,
            playerEntityId,
            dimId,
            blockPos64,
            face,
            defId,
            stateMeta,
            handOrdinal,
            sneaking,
            heldStack,
            extraFlags
        );
    }

    /**
     * Discards unread {@code ChunkIngestRing} records immediately before a new world starts loading
     * so stale sections from a prior world never leak while spawn chunks published during
     * {@code loadLevel} remain intact.
     */
    public void onBeforeWorldLoad() {
        discardPendingChunkIngestRecords(true);
    }

    /** Handles world load: loads {@link WorldIdMap17} remap state if present and dispatches {@code HOOK_WORLD_LOAD}. */
    public int onWorldLoad(Path newWorldDir) {
        frameSpikeTracker.resetForWorldLoad();
        this.lastSpikeFrameNs = System.nanoTime();
        if (dedicatedServer && !initialized) {
            ensureServerInitialized();
        }
        if (newWorldDir != null) {
            Path abs = newWorldDir.toAbsolutePath();
            Path prevWorldDir = this.worldDir;
            this.worldDir = abs;
            if (prevWorldDir != null && !abs.equals(prevWorldDir)) {
                clearComponentInterns();
            }
            if (backend.isBound()) {
                sendConfig(0L, "world_dir", abs.toString());
            }
            Path remapPath = Paths.get(WorldIdMap17.buildRemapPath(abs.toString()));
            if (Files.isRegularFile(remapPath)) {
                try {
                    this.worldIdMap17 = WorldIdMap17.readFile(remapPath);
                    this.worldIdMapLoadFailed = false;
                } catch (IOException | IllegalArgumentException e) {
                    diagRing.error("WORLD_ID_MAP_LOAD_FAIL", "Failed loading " + remapPath + ": " + e.getMessage());
                    this.worldIdMap17 = new WorldIdMap17();
                    this.worldIdMapLoadFailed = true;
                }
            } else {
                this.worldIdMap17 = new WorldIdMap17();
                this.worldIdMapLoadFailed = false;
            }
        }
        worldEventGate.reset();
        lastBlockBreakSuppressVanillaDrops.set(false);
        resetPlayerDestroyScopesOnTick();
        invalidateNativeShaderDeduplication();
        if (initialized && backend.isBound() && !shutdownDone) {
            ensureComponentDeltaRing();
            publishComponentDeltaRingIfNeeded();
            if (this.portMirrorRing != null) {
                publishPortMirrorRingIfNeeded();
            }
        }
        // Do not discard unread ChunkIngestRing records at loadLevel completion: spawn chunks
        // published during loadLevel must survive for the first tick (stale records from a prior
        // world are discarded in onBeforeWorldLoad, onServerStop, and onDisconnect). Temporarily
        // hide HF_MAIN_CHUNK_BUF_ADDR across HOOK_WORLD_LOAD so native completion handling does
        // not discard those spawn chunks either.
        int out;
        synchronized (chunkIngestConsumerLock) {
            OffHeapRegion frame = this.hostFrame;
            OffHeapRegion ring;
            long addr = 0L;
            boolean unpublished = false;
            synchronized (chunkIngestLock) {
                this.pendingWorldLoadChunkIngest = false;
                ring = this.chunkIngestRing;
                if (ring != null && frame != null && !shutdownDone) {
                    addr = ring.address();
                    if (addr != 0L && frame.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR) == addr) {
                        frame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0L);
                        unpublished = true;
                    }
                }
            }
            try {
                out = dispatchIfActive(HostAbi.HOOK_WORLD_LOAD);
            } finally {
                if (unpublished) {
                    synchronized (chunkIngestLock) {
                        if (!shutdownDone && this.chunkIngestRing == ring && this.hostFrame == frame) {
                            frame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, addr);
                        }
                    }
                }
            }
        }
        drainServerCommands();
        return out;
    }

    /** Handles world load using the previously configured {@code worldDir}. */
    public int onWorldLoad(Object server) {
        return onWorldLoad(this.worldDir);
    }

    /** Handles world save: persists {@link WorldIdMap17} remap state when applicable and dispatches {@code HOOK_WORLD_SAVE}. */
    public int onWorldSave(Path targetWorldDir) {
        if (dedicatedServer && !initialized) {
            ensureServerInitialized();
        }
        clearPendingWorldLoadChunkIngest();
        Path dir = targetWorldDir != null ? targetWorldDir.toAbsolutePath() : this.worldDir;
        if (dir != null) {
            this.worldDir = dir;
            if (worldIdMapLoadFailed || mcVersion == HostAbi.MC_1_7_10 || hasWorldIdMapEntries(worldIdMap17)) {
                saveWorldIdMap(dir);
            }
        }
        int out = dispatchIfActive(HostAbi.HOOK_WORLD_SAVE);
        drainServerCommands();
        return out;
    }

    /** Handles world save using the previously configured {@code worldDir}. */
    public int onWorldSave() {
        return onWorldSave(this.worldDir);
    }

    /** Returns {@code true} if the most recent {@link WorldIdMap17} load failed and overwrite is latched off. */
    public boolean isWorldIdMapLoadFailed() {
        return worldIdMapLoadFailed;
    }

    /**
     * Persists {@link WorldIdMap17} to {@code <dir>/data/marrow/registry_remap.msav} unless the
     * load-failure overwrite latch is set. Returns {@code true} when the file was written.
     */
    public boolean saveWorldIdMap(Path targetWorldDir) {
        Path dir = targetWorldDir != null ? targetWorldDir.toAbsolutePath() : this.worldDir;
        if (dir == null) {
            return false;
        }
        if (worldIdMapLoadFailed) {
            diagRing.warn("WORLD_ID_MAP_SAVE_SKIPPED", "Refusing to overwrite remap file after load failure in " + dir);
            return false;
        }
        Path remapPath = Paths.get(WorldIdMap17.buildRemapPath(dir.toString()));
        try {
            worldIdMap17.writeFile(remapPath);
            return true;
        } catch (IOException e) {
            diagRing.error("WORLD_ID_MAP_SAVE_FAIL", "Failed saving " + remapPath + ": " + e.getMessage());
            return false;
        }
    }

    private static boolean hasWorldIdMapEntries(WorldIdMap17 map) {
        if (map == null) {
            return false;
        }
        for (WorldIdMap17.Kind k : WorldIdMap17.Kind.values()) {
            if (map.activeCount(k) > 0 || map.tombstoneCount(k) > 0) {
                return true;
            }
        }
        return false;
    }

    /** Returns {@code true} while a resource-reload deduplication window is currently open. */
    public boolean isVesselReloadActive() {
        return vesselReloadActive;
    }

    /** Opens a resource-reload deduplication window in {@link VesselAotRuntime.StartupDeduplicator} and {@link VesselRuntime}. */
    public void beginResourceReload() {
        boolean wasReloading = vesselReloadActive;
        startupDeduplicator.beginReload();
        vesselReloadActive = true;
        if (!wasReloading) {
            synchronized (vesselMmdl2Lock) {
                vesselMmdl2ReloadEpoch++;
            }
        }
        BridgeAdapter.beginVesselReload();
        virtualPack.invalidateIndex();
        invalidateNativeShaderDeduplication();
    }

    /** Closes the resource-reload deduplication window in {@link VesselAotRuntime.StartupDeduplicator} and {@link VesselRuntime}. */
    public void endResourceReload() {
        startupDeduplicator.endReload();
        vesselReloadActive = false;
        BridgeAdapter.endVesselReload();
        boolean suiteReloaded = false;
        try {
            VesselSuite suite = VesselSuite.getInstance();
            if (suite != null && suite.isInitialized()) {
                suite.onResourceReload();
                suiteReloaded = true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diagRing.warn("VESSEL_SUITE_RELOAD_FAIL", "VesselSuite.onResourceReload failed: " + t);
        }
        if (!suiteReloaded) {
            VesselPatchHooks.onResourceReload();
        }
        SoundCommandQueue.MinecraftSoundDispatcher dispatcher = ownedDefaultSoundDispatcher;
        if (dispatcher != null) {
            dispatcher.indexVirtualPack(virtualPack);
            dispatcher.refreshMinecraftSoundIndex();
        }
        invalidateJeiRecipeCache();
        invalidateNativeShaderDeduplication();
        if (!shutdownDone) {
            gbufferBridge.invalidateTextureDimensionCache();
        }
        if (!dedicatedServer && initialized && backend.isBound() && !shutdownDone) {
            Object mc = this.lastClientInstance;
            streamMinecraftFontsFromContext(mc, shouldLogMissingAsciiFont(mc));
            SymbolTable syms = this.symbolTable;
            if (mc != null && mcVersion != 0 && syms != null) {
                publishVanillaCatalog(mcVersion, syms, resolveClientClassLoader(mc));
            }
        }
    }

    /** Notifies the runtime that a resource reload has finished; delegates to {@link #endResourceReload()}. */
    public void onResourceReloadComplete() {
        endResourceReload();
    }

    /**
     * Clears world-scoped component intern entries and queued local broadcast packets on full
     * server stop (not per-dimension {@link #onWorldUnload(int)}).
     */
    public void onServerStop() {
        stopServerInternal(true);
    }

    /**
     * Clears world-scoped component intern entries and queued local broadcast packets when the
     * client disconnects from a world or remote server.
     */
    public void onDisconnect() {
        this.pendingOldLightingChunkRebuild.set(false);
        stopServerInternal(false);
    }

    private void stopServerInternal(boolean preservePendingWorldLoadChunks) {
        lastBlockBreakSuppressVanillaDrops.set(false);
        resetPlayerDestroyScopesOnTick();
        synchronized (packetArenaLock) {
            localS2cQueue.clear();
            pendingS2cNotify = false;
        }
        clearComponentInterns();
        boolean skipChunkDiscard = false;
        if (preservePendingWorldLoadChunks && this.pendingWorldLoadChunkIngest) {
            synchronized (chunkIngestLock) {
                if (this.pendingWorldLoadChunkIngest) {
                    this.pendingWorldLoadChunkIngest = false;
                    skipChunkDiscard = true;
                }
            }
        }
        if (!skipChunkDiscard) {
            discardPendingChunkIngestRecords(false);
        }
    }

    private void clearPendingWorldLoadChunkIngest() {
        if (this.pendingWorldLoadChunkIngest) {
            synchronized (chunkIngestLock) {
                this.pendingWorldLoadChunkIngest = false;
            }
        }
    }

    private void clearComponentInterns() {
        VanillaPortBusBridge pb;
        synchronized (portBusLock) {
            pb = this.portBusBridge;
        }
        if (pb != null) {
            pb.clearTracked();
        }
        if (componentBridge != null) {
            componentBridge.clear();
        }
        clearComponentDeltaRing();
        clearPortMirrorRing();
        if (this.batchMetaPoisonCarryOver) {
            this.pendingClearBatchMetaPoison = true;
        }
        componentBridgeEpoch.incrementAndGet();
    }

    long componentBridgeEpoch() {
        return componentBridgeEpoch.get();
    }

    private void invalidateNativeShaderDeduplication() {
        NativeShaderBridge nsb = this.nativeShaderBridge;
        if (nsb != null && !shutdownDone) {
            nsb.invalidateDeduplicationState();
        }
    }

    /** Notifies {@link VesselSuite} (or {@link VesselPatchHooks} when uninitialized) that the current dimension unloaded. */
    public void onWorldUnload() {
        OffHeapRegion frame = this.hostFrame;
        onWorldUnload(frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0);
    }

    /** Notifies {@link VesselSuite} (or {@link VesselPatchHooks} when uninitialized) that dimension {@code dim} unloaded. */
    public void onWorldUnload(int dim) {
        lastBlockBreakSuppressVanillaDrops.set(false);
        resetPlayerDestroyScopesOnTick();
        if (!dedicatedServer) {
            soundQueue.clear();
        }
        boolean suiteNotified = false;
        try {
            VesselSuite suite = VesselSuite.getInstance();
            if (suite != null && suite.isInitialized()) {
                suite.onWorldUnload(dim);
                suiteNotified = true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diagRing.warn("VESSEL_SUITE_WORLD_UNLOAD_FAIL", "VesselSuite.onWorldUnload failed: " + t);
        }
        if (!suiteNotified) {
            VesselPatchHooks.onWorldUnload(dim);
        }
    }

    /** Notifies {@link VesselSuite} (or {@link VesselPatchHooks} when uninitialized) that chunk {@code (dim, cx, cz)} unloaded. */
    public void onChunkUnload(int dim, int cx, int cz) {
        boolean suiteNotified = false;
        try {
            VesselSuite suite = VesselSuite.getInstance();
            if (suite != null && suite.isInitialized()) {
                suite.onChunkUnload(dim, cx, cz);
                suiteNotified = true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diagRing.warn("VESSEL_SUITE_CHUNK_UNLOAD_FAIL", "VesselSuite.onChunkUnload failed: " + t);
        }
        if (!suiteNotified && VesselPatchHooks.ENABLED) {
            VesselPatchHooks.onChunkUnload(dim, cx, cz);
        }
    }

    /** Notifies {@link VesselSuite} (or {@link VesselPatchHooks} when uninitialized) that section {@code (dim, sx, sy, sz)} became dirty. */
    public void onSectionDirty(int dim, int sx, int sy, int sz) {
        boolean suiteNotified = false;
        try {
            VesselSuite suite = VesselSuite.getInstance();
            if (suite != null && suite.isInitialized()) {
                suite.onSectionDirty(dim, sx, sy, sz);
                suiteNotified = true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diagRing.warn("VESSEL_SUITE_SECTION_DIRTY_FAIL", "VesselSuite.onSectionDirty failed: " + t);
        }
        if (!suiteNotified && VesselPatchHooks.ENABLED) {
            VesselPatchHooks.onSectionDirty(dim, sx, sy, sz);
        }
    }

    /** Forwards per-frame camera and clip state to {@link VesselSuite} (or {@link VesselPatchHooks} when uninitialized). */
    static void forwardVesselFrameBegin(
        int dim,
        double camX,
        double camY,
        double camZ,
        float yawDeg,
        float pitchDeg,
        float fovDeg,
        float aspect,
        float near,
        float far,
        long frameIdx,
        HostDiagRing diag
    ) {
        boolean suiteNotified = false;
        try {
            VesselSuite suite = VesselSuite.getInstance();
            if (suite != null && suite.isInitialized()) {
                suite.onFrameBegin(dim, camX, camY, camZ, yawDeg, pitchDeg, fovDeg, aspect, near, far, frameIdx);
                suiteNotified = true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("VESSEL_SUITE_FRAME_BEGIN_FAIL", "VesselSuite.onFrameBegin failed: " + t);
            }
        }
        if (!suiteNotified && VesselPatchHooks.ENABLED) {
            VesselPatchHooks.beginFrame(dim, camX, camY, camZ, yawDeg, pitchDeg, fovDeg, aspect, near, far, frameIdx);
        }
    }

    /** Writes a finite, non-inverted AABB inflated by {@code +0.5d} on every axis into {@code outMinMax6}. */
    static boolean writeInflatedEntityAabb(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        double[] outMinMax6
    ) {
        if (outMinMax6 == null || outMinMax6.length < 6
            || !Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
            || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
            || minX > maxX || minY > maxY || minZ > maxZ) {
            return false;
        }
        double x0 = minX - 0.5d;
        double y0 = minY - 0.5d;
        double z0 = minZ - 0.5d;
        double x1 = maxX + 0.5d;
        double y1 = maxY + 0.5d;
        double z1 = maxZ + 0.5d;
        if (!Double.isFinite(x0) || !Double.isFinite(y0) || !Double.isFinite(z0)
            || !Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(z1)) {
            return false;
        }
        outMinMax6[0] = x0;
        outMinMax6[1] = y0;
        outMinMax6[2] = z0;
        outMinMax6[3] = x1;
        outMinMax6[4] = y1;
        outMinMax6[5] = z1;
        return true;
    }

    /** Writes the {@code [x-2..x+2]} degenerate fallback AABB when an entity AABB is null or non-finite. */
    static boolean writeFallbackEntityAabb(double x, double y, double z, double[] outMinMax6) {
        if (outMinMax6 == null || outMinMax6.length < 6
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        double x0 = x - 2.0d;
        double y0 = y - 2.0d;
        double z0 = z - 2.0d;
        double x1 = x + 2.0d;
        double y1 = y + 2.0d;
        double z1 = z + 2.0d;
        if (!Double.isFinite(x0) || !Double.isFinite(y0) || !Double.isFinite(z0)
            || !Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(z1)) {
            return false;
        }
        outMinMax6[0] = x0;
        outMinMax6[1] = y0;
        outMinMax6[2] = z0;
        outMinMax6[3] = x1;
        outMinMax6[4] = y1;
        outMinMax6[5] = z1;
        return true;
    }

    /** Unpacks a modern Minecraft {@code BlockPos.asLong()} value (26-bit X, 26-bit Z, 12-bit Y) into {@code outXyz3}. */
    static void unpackBlockPosLong(long packed, int[] outXyz3) {
        outXyz3[0] = (int) (packed >> 38);
        outXyz3[1] = (int) ((packed << 52) >> 52);
        outXyz3[2] = (int) ((packed << 26) >> 38);
    }

    /**
     * Computes the zero-allocation 64-bit {@link Xxh64} lightmap environment key over
     * {@code (dim, worldTime, rain, thunder, gamma, nightVision, darkness, skyFlash)},
     * failing open ({@code false}) when {@code skyFlash > 0} or any float input is non-finite.
     */
    static boolean computeLightmapEnvKey(
        int dim,
        long worldTime,
        float rain,
        float thunder,
        float gamma,
        float nightVision,
        float darkness,
        int skyFlash,
        long[] outEnvKey1
    ) {
        if (skyFlash > 0 || outEnvKey1 == null || outEnvKey1.length < 1
            || !Float.isFinite(rain) || !Float.isFinite(thunder) || !Float.isFinite(gamma)
            || !Float.isFinite(nightVision) || !Float.isFinite(darkness)) {
            return false;
        }
        byte[] buf = VESSEL_LIGHTMAP_SCRATCH.get();
        Xxh64.putLe32(buf, 0, dim);
        putLe64(buf, 4, worldTime);
        Xxh64.putLe32(buf, 12, Float.floatToIntBits(rain == 0.0f ? 0.0f : rain));
        Xxh64.putLe32(buf, 16, Float.floatToIntBits(thunder == 0.0f ? 0.0f : thunder));
        Xxh64.putLe32(buf, 20, Float.floatToIntBits(gamma == 0.0f ? 0.0f : gamma));
        Xxh64.putLe32(buf, 24, Float.floatToIntBits(nightVision == 0.0f ? 0.0f : nightVision));
        Xxh64.putLe32(buf, 28, Float.floatToIntBits(darkness == 0.0f ? 0.0f : darkness));
        Xxh64.putLe32(buf, 32, skyFlash);
        outEnvKey1[0] = Xxh64.hash(buf, 0, 36, VESSEL_LIGHTMAP_KEY_SEED);
        return true;
    }

    /**
     * Resolves {@link VesselChunkRenderDriver.TerrainGl#bindAuto} and attaches it to {@code suite}
     * without clobbering a caller-owned backend or aborting boot when live GL handles block replacement.
     */
    static VesselChunkRenderDriver.TerrainGl attachVesselTerrainGl(
        int mcVersion,
        ClassLoader loader,
        VesselSuite suite,
        VesselChunkRenderDriver.TerrainGl previousOwned,
        HostDiagRing diag
    ) {
        if (suite == null) {
            return previousOwned;
        }
        VesselChunkRenderDriver.TerrainGl existing = suite.terrainGl();
        if (existing != null && existing != previousOwned) {
            return previousOwned;
        }
        VesselChunkRenderDriver.TerrainGl bound;
        try {
            bound = VesselChunkRenderDriver.TerrainGl.bindAuto(mcVersion, loader, diag);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("VESSEL_TERRAIN_GL_BIND_FAIL", "TerrainGl.bindAuto failed: " + t);
            }
            return previousOwned;
        }
        if (bound == null) {
            if (previousOwned != null && suite.terrainGl() == previousOwned) {
                suite.setTerrainGl(null);
            }
            return null;
        }
        try {
            suite.setTerrainGl(bound);
            return bound;
        } catch (IllegalStateException e) {
            if (diag != null) {
                diag.warn("VESSEL_TERRAIN_GL_ATTACH_SKIP", "Skipped replacing active TerrainGl: " + e.getMessage());
            }
            return previousOwned;
        }
    }

    /**
     * Resolves {@link VesselHudCacheBridge.HudGl#bindAuto} and attaches it to {@code suite}
     * without clobbering a caller-owned backend, cleanly releasing {@code previousOwned} when
     * replaced or detached.
     */
    static VesselHudCacheBridge.HudGl attachVesselHudGl(
        int mcVersion,
        ClassLoader loader,
        VesselSuite suite,
        VesselHudCacheBridge.HudGl previousOwned,
        HostDiagRing diag
    ) {
        if (suite == null) {
            return previousOwned;
        }
        VesselHudCacheBridge.HudGl existing = suite.hudGl();
        if (existing != null && existing != previousOwned) {
            return previousOwned;
        }
        VesselHudCacheBridge.HudGl bound;
        try {
            bound = VesselHudCacheBridge.HudGl.bindAuto(mcVersion, loader, diag);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("VESSEL_HUD_GL_BIND_FAIL", "HudGl.bindAuto failed: " + t);
            }
            return previousOwned;
        }
        if (bound == null) {
            detachVesselHudGl(suite, previousOwned, diag);
            return null;
        }
        if (bound == previousOwned) {
            if (suite.hudGl() != bound) {
                suite.setHudGl(bound);
            }
            return bound;
        }
        if (previousOwned != null) {
            detachVesselHudGl(suite, previousOwned, diag);
        }
        suite.setHudGl(bound);
        return bound;
    }

    /** Detaches {@code owned} from {@code suite} (if currently attached) and releases its GL resources. */
    static void detachVesselHudGl(
        VesselSuite suite,
        VesselHudCacheBridge.HudGl owned,
        HostDiagRing diag
    ) {
        if (owned == null) {
            return;
        }
        boolean wasAttached = false;
        if (suite != null && suite.hudGl() == owned) {
            suite.setHudGl(null);
            wasAttached = true;
        }
        try {
            VesselHudCacheBridge cache = (wasAttached && suite != null) ? suite.hudCacheBridge() : null;
            if (cache != null) {
                cache.destroy(owned);
            } else {
                owned.releaseResources();
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("VESSEL_HUD_GL_CLOSE_FAIL", "Failed releasing HudGl resources: " + t);
            }
        }
    }

    /**
     * Resolves {@link VesselImmediateBatcher.StreamingVboFlushSink#bindAuto} and attaches it to
     * {@code suite} without clobbering a caller-owned sink, closing {@code previousOwned} when
     * replaced or detached.
     */
    static VesselImmediateBatcher.StreamingVboFlushSink attachVesselImmediateBatchSink(
        ClassLoader loader,
        VesselSuite suite,
        VesselImmediateBatcher.StreamingVboFlushSink previousOwned,
        HostDiagRing diag
    ) {
        if (suite == null) {
            return previousOwned;
        }
        VesselImmediateBatcher.BatchFlushSink existing = suite.immediateBatchSink();
        if (existing != null && existing != previousOwned) {
            return previousOwned;
        }
        VesselImmediateBatcher.StreamingVboFlushSink bound;
        try {
            bound = VesselImmediateBatcher.StreamingVboFlushSink.bindAuto(
                loader,
                VesselImmediateBatcher.StreamingVboFlushSink.DEFAULT_RING_CAPACITY_BYTES,
                VesselImmediateBatcher.StreamingVboFlushSink.GL_TRIANGLES,
                null,
                diag
            );
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("VESSEL_BATCH_SINK_BIND_FAIL", "StreamingVboFlushSink.bindAuto failed: " + t);
            }
            return previousOwned;
        }
        if (bound == null) {
            detachVesselImmediateBatchSink(suite, previousOwned, diag);
            return null;
        }
        if (bound == previousOwned) {
            if (suite.immediateBatchSink() != bound) {
                suite.setImmediateBatchSink(bound);
            }
            return bound;
        }
        suite.setImmediateBatchSink(bound);
        if (previousOwned != null) {
            closeVesselImmediateBatchSinkSafely(previousOwned, diag);
        }
        return bound;
    }

    /** Detaches {@code owned} from {@code suite} (if currently attached) and closes its GL buffers. */
    static void detachVesselImmediateBatchSink(
        VesselSuite suite,
        VesselImmediateBatcher.StreamingVboFlushSink owned,
        HostDiagRing diag
    ) {
        if (owned == null) {
            return;
        }
        if (suite != null && suite.immediateBatchSink() == owned) {
            suite.setImmediateBatchSink(null);
        }
        closeVesselImmediateBatchSinkSafely(owned, diag);
    }

    private static void closeVesselImmediateBatchSinkSafely(
        VesselImmediateBatcher.StreamingVboFlushSink sink,
        HostDiagRing diag
    ) {
        try {
            sink.close();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("VESSEL_BATCH_SINK_CLOSE_FAIL", "StreamingVboFlushSink.close failed: " + t);
            }
        }
    }

    /**
     * Exports baked block-state models into a retained aligned {@link OffHeapRegion} when
     * {@link VesselSuite} is initialized and {@code sym} satisfies all required reflective
     * bindings, then publishes {@code addr:len:crc32} under {@value #CFG_VESSEL_MMDL2_REGION}.
     * Fails closed when inactive, unbound, or missing symbols.
     */
    boolean exportAndPublishVesselMmdl2(
        int targetMcVersion,
        SymbolTable sym,
        ClassLoader loader,
        Object modelManager,
        HostDiagRing diag
    ) {
        return exportAndPublishVesselMmdl2(
            targetMcVersion, sym, loader, modelManager, null, Collections.emptyList(), diag
        );
    }

    boolean exportAndPublishVesselMmdl2(
        int targetMcVersion,
        SymbolTable sym,
        ClassLoader loader,
        Object modelManager,
        Object blockColors,
        java.util.List<?> biomes,
        HostDiagRing diag
    ) {
        return exportAndPublishVesselMmdl2(
            targetMcVersion, sym, loader, modelManager, blockColors, biomes,
            VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN, diag
        );
    }

    boolean exportAndPublishVesselMmdl2(
        int targetMcVersion,
        SymbolTable sym,
        ClassLoader loader,
        Object modelManager,
        Object blockColors,
        java.util.List<?> biomes,
        int fancyLeavesOverride,
        HostDiagRing diag
    ) {
        if (shutdownDone || dedicatedServer || !initialized || sym == null) {
            return false;
        }
        NativeBackend b = this.backend;
        if (b == null || !b.isBound()) {
            return false;
        }
        VesselSuite suite = VesselSuite.getInstance();
        if (suite == null || !suite.isInitialized()) {
            return false;
        }
        HostDiagRing log = diag != null ? diag : this.diagRing;
        java.util.List<?> safeBiomes = biomes != null ? biomes : Collections.emptyList();
        synchronized (vesselMmdl2Lock) {
            if (shutdownDone || !initialized || !b.isBound()) {
                return false;
            }
            try {
                VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe fancyProbe =
                    resolveFancyLeavesProbe(targetMcVersion, sym, loader, log);
                int probedFancy = fancyProbe != null
                    ? fancyProbe.probe()
                    : VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
                int normOverride = (fancyLeavesOverride >= 0 && fancyProbe != null && fancyProbe.canOverrideLeaves())
                    ? (fancyLeavesOverride != 0
                        ? VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_FANCY
                        : VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_FAST)
                    : VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
                int effectiveFancy = normOverride >= 0 ? normOverride : probedFancy;
                int publishedFancy = effectiveFancy;
                VesselMmdl2Exporter.ExportResult res = null;
                boolean[] opaque = this.vesselOpaqueByState;
                boolean sameModels = vesselMmdl2Published
                    && vesselMmdl2Region != null
                    && vesselMmdl2Region.address() != 0L
                    && vesselMmdl2LastLen >= VesselMmdl2Exporter.HEADER_BYTES
                    && vesselMmdl2Region.byteSize() >= vesselMmdl2LastLen
                    && vesselMmdl2PublishedEpoch == vesselMmdl2ReloadEpoch
                    && vesselMmdl2TargetMcVersion == targetMcVersion
                    && vesselMmdl2FancyLeaves == effectiveFancy
                    && modelManager != null
                    && vesselMmdl2ModelManagerRef != null
                    && vesselMmdl2ModelManagerRef.get() == modelManager
                    && vesselMmdl2SymbolTableRef != null
                    && vesselMmdl2SymbolTableRef.get() == sym
                    && ((blockColors == null && !vesselMmdl2HasBlockColors)
                        || (blockColors != null && vesselMmdl2BlockColorsRef != null
                            && vesselMmdl2BlockColorsRef.get() == blockColors));
                int exportedBiomeCount = safeBiomes.size();
                if (sameModels) {
                    if (safeBiomes.isEmpty() && vesselMmdl2BiomeCount == 0) {
                        return true;
                    }
                    byte[] existing = new byte[vesselMmdl2LastLen];
                    vesselMmdl2Region.getBytes(0L, existing, 0, vesselMmdl2LastLen);
                    VesselMmdl2Exporter.BiomeColorEntry[] biomeEntries =
                        VesselMmdl2Exporter.ReflectiveModelExportSource.exportBiomesOnly(
                            targetMcVersion, sym, loader, safeBiomes, log
                        );
                    exportedBiomeCount = biomeEntries.length;
                    res = VesselMmdl2Exporter.replaceBiomes(existing, biomeEntries, vesselMmdl2LastStats);
                    suite.recordMmdl2Export(res);
                } else {
                    int exportOverride = (normOverride >= 0 && normOverride != probedFancy)
                        ? normOverride
                        : VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
                    VesselMmdl2Exporter.ReflectiveModelExportSource src =
                        VesselMmdl2Exporter.ReflectiveModelExportSource.createIfReady(
                            targetMcVersion, sym, loader, modelManager, blockColors, safeBiomes, exportOverride, log
                        );
                    if (src == null || !src.hasRequiredBindings() || src.stateCount() <= 0) {
                        return false;
                    }
                    publishedFancy = src.appliedFancyLeaves(probedFancy);
                    res = suite.exportMmdl2(src, true);
                    if (res == null || res.stats().stateCount() <= 0 || res.byteLength() <= 0) {
                        return false;
                    }
                    exportedBiomeCount = res.stats().biomeCount();
                    boolean trustOpacity = hasOpacitySymbol(targetMcVersion, sym);
                    opaque = trustOpacity ? extractOpaqueByState(res) : null;
                }
                int len = res.byteLength();
                int crc = res.crc32();
                if (vesselMmdl2Published
                    && vesselMmdl2Region != null
                    && vesselMmdl2LastLen == len
                    && vesselMmdl2LastCrc == crc) {
                    vesselMmdl2PublishedEpoch = vesselMmdl2ReloadEpoch;
                    vesselMmdl2TargetMcVersion = targetMcVersion;
                    vesselMmdl2BiomeCount = exportedBiomeCount;
                    vesselMmdl2HasBlockColors = blockColors != null;
                    vesselMmdl2FancyLeaves = publishedFancy;
                    vesselMmdl2ModelManagerRef = modelManager != null ? new WeakReference<Object>(modelManager) : null;
                    vesselMmdl2BlockColorsRef = blockColors != null ? new WeakReference<Object>(blockColors) : null;
                    vesselMmdl2SymbolTableRef = new WeakReference<SymbolTable>(sym);
                    vesselMmdl2LastStats = res.stats();
                    this.vesselOpaqueByState = opaque;
                    return true;
                }
                OffHeapRegion prev = vesselMmdl2Region;
                OffHeapRegion allocated = res.toOffHeap(b);
                if (allocated == null || allocated.address() == 0L || allocated.byteSize() < len) {
                    if (allocated != null && allocated != prev) {
                        retireMmdl2Region(allocated, log);
                    }
                    if (log != null) {
                        log.warn("MMDL2_REGION_ALLOC_FAIL", "Failed allocating off-heap MMD2 region len=" + len);
                    }
                    return false;
                }
                b.releaseFence();
                String descriptor = allocated.address() + ":" + len + ":" + Integer.toUnsignedLong(crc);
                int rc = setConfig(0L, CFG_VESSEL_MMDL2_REGION, descriptor);
                if (rc < 0) {
                    if (allocated != prev) {
                        retireMmdl2Region(allocated, log);
                    }
                    return false;
                }
                vesselMmdl2Region = allocated;
                if (prev != allocated) {
                    retireMmdl2Region(prev, log);
                }
                vesselMmdl2LastLen = len;
                vesselMmdl2LastCrc = crc;
                vesselMmdl2Published = true;
                vesselMmdl2PublishedEpoch = vesselMmdl2ReloadEpoch;
                vesselMmdl2TargetMcVersion = targetMcVersion;
                vesselMmdl2BiomeCount = exportedBiomeCount;
                vesselMmdl2HasBlockColors = blockColors != null;
                vesselMmdl2FancyLeaves = publishedFancy;
                vesselMmdl2ModelManagerRef = modelManager != null ? new WeakReference<Object>(modelManager) : null;
                vesselMmdl2BlockColorsRef = blockColors != null ? new WeakReference<Object>(blockColors) : null;
                vesselMmdl2SymbolTableRef = new WeakReference<SymbolTable>(sym);
                vesselMmdl2LastStats = res.stats();
                this.vesselOpaqueByState = opaque;
                return true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                if (log != null) {
                    log.warn("MMDL2_PUBLISH_FAIL", "Failed exporting/publishing MMD2 region: " + t);
                }
                return false;
            }
        }
    }

    boolean isVesselMmdl2Published() {
        return vesselMmdl2Published;
    }

    int vesselMmdl2FancyLeaves() {
        return vesselMmdl2FancyLeaves;
    }

    int probeVesselFancyLeaves(int targetMcVersion, SymbolTable sym, ClassLoader loader, HostDiagRing diag) {
        VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe probe =
            resolveFancyLeavesProbe(targetMcVersion, sym, loader, diag);
        return probe != null
            ? probe.probe()
            : VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
    }

    private VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe resolveFancyLeavesProbe(
        int targetMcVersion,
        SymbolTable sym,
        ClassLoader loader,
        HostDiagRing diag
    ) {
        if (sym == null || loader == null) {
            return null;
        }
        FancyProbeCache cached = this.vesselFancyProbeCache;
        if (cached != null
            && cached.mcVersion == targetMcVersion
            && cached.symRef.get() == sym
            && cached.loaderRef.get() == loader) {
            return cached.probe;
        }
        VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe created =
            VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe.create(
                targetMcVersion, sym, loader, diag
            );
        this.vesselFancyProbeCache = new FancyProbeCache(targetMcVersion, sym, loader, created);
        return created;
    }

    private static final class FancyProbeCache {
        final int mcVersion;
        final WeakReference<SymbolTable> symRef;
        final WeakReference<ClassLoader> loaderRef;
        final VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe probe;

        FancyProbeCache(
            int mcVersion,
            SymbolTable sym,
            ClassLoader loader,
            VesselMmdl2Exporter.ReflectiveModelExportSource.FancyLeavesProbe probe
        ) {
            this.mcVersion = mcVersion;
            this.symRef = new WeakReference<SymbolTable>(sym);
            this.loaderRef = new WeakReference<ClassLoader>(loader);
            this.probe = probe;
        }
    }

    /** Retires the retained {@code MMD2} region and optionally clears {@value #CFG_VESSEL_MMDL2_REGION}. */
    void clearVesselMmdl2Region(boolean clearNativeConfig) {
        synchronized (vesselMmdl2Lock) {
            OffHeapRegion prev = vesselMmdl2Region;
            vesselMmdl2Region = null;
            boolean wasPublished = vesselMmdl2Published;
            vesselMmdl2Published = false;
            vesselMmdl2LastLen = 0;
            vesselMmdl2LastCrc = 0;
            vesselMmdl2ReloadEpoch++;
            vesselMmdl2PublishedEpoch = 0L;
            vesselMmdl2TargetMcVersion = 0;
            vesselMmdl2BiomeCount = 0;
            vesselMmdl2HasBlockColors = false;
            vesselMmdl2FancyLeaves = VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
            vesselFancyProbeCache = null;
            vesselMmdl2ModelManagerRef = null;
            vesselMmdl2BlockColorsRef = null;
            vesselMmdl2SymbolTableRef = null;
            vesselMmdl2LastStats = null;
            this.vesselOpaqueByState = null;
            retireMmdl2Region(prev, this.diagRing);
            if (clearNativeConfig && wasPublished && backend != null && backend.isBound()) {
                try {
                    backend.setConfig(0L, CFG_VESSEL_MMDL2_REGION, "");
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diagRing.warn("MMDL2_CLEAR_CONFIG_FAIL", "Failed clearing " + CFG_VESSEL_MMDL2_REGION + ": " + t);
                }
            }
        }
    }

    OffHeapRegion vesselMmdl2RegionForTest() {
        synchronized (vesselMmdl2Lock) {
            return vesselMmdl2Region;
        }
    }

    boolean[] vesselOpaqueByState() {
        return this.vesselOpaqueByState;
    }

    private static boolean hasOpacitySymbol(int targetMcVersion, SymbolTable sym) {
        if (sym == null) {
            return false;
        }
        if (targetMcVersion == HostAbi.MC_1_7_10) {
            return sym.findMethod("net/minecraft/block/Block", "isOpaqueCube", "()Z") != null;
        }
        return sym.findMethod("net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", "canOcclude", "()Z") != null
            || sym.findMethod("net/minecraft/world/level/block/state/BlockState", "canOcclude", "()Z") != null;
    }

    private static boolean[] extractOpaqueByState(VesselMmdl2Exporter.ExportResult res) {
        int states = res.stats().stateCount();
        if (states <= 0) {
            return null;
        }
        byte[] raw = res.bytes();
        int statesOff = VesselMmdl2Exporter.HEADER_BYTES;
        int stride = VesselMmdl2Exporter.STATE_ENTRY_BYTES;
        if (raw.length < statesOff + (long) states * stride) {
            return null;
        }
        boolean[] out = new boolean[states];
        for (int i = 0; i < states; i++) {
            int flags = raw[statesOff + i * stride + 7] & 0xFF;
            out[i] = (flags & VesselMmdl2Exporter.STATE_FLAG_OPAQUE_FULL) != 0;
        }
        return out;
    }

    private static void retireMmdl2Region(OffHeapRegion region, HostDiagRing diag) {
        if (region == null) {
            return;
        }
        try {
            VesselMmdl2Exporter.clearReloadGuard(region);
            long sz = region.byteSize();
            if (sz > 0L) {
                region.fillZero(0L, Math.min(sz, VesselMmdl2Exporter.HEADER_BYTES));
            }
            if (region instanceof AutoCloseable) {
                ((AutoCloseable) region).close();
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (diag != null) {
                diag.warn("MMDL2_REGION_RETIRE_FAIL", "Failed retiring MMD2 off-heap region: " + t);
            }
        }
    }

    /**
     * Registers {@link VesselRuntime} renderer-cache member names resolved strictly from {@code sym}
     * (never using hardcoded obfuscated literals). Returns {@code true} when at least one non-null
     * symbol override was resolved and registered.
     */
    static boolean registerVesselRendererMemberNames(
        SymbolTable sym,
        String entityCls,
        String entityGetTypeMethod,
        String entityGetTypeDesc,
        String beCls,
        String beGetTypeMethod,
        String beGetTypeDesc,
        String entityDispCls,
        String entityRenderersField,
        String beDispCls,
        String beRenderersField,
        String playerCls,
        String mannequinCls
    ) {
        if (sym == null) {
            return false;
        }
        SymbolTable.Entry eGet = (entityCls != null && entityGetTypeMethod != null && entityGetTypeDesc != null)
            ? sym.findMethod(entityCls, entityGetTypeMethod, entityGetTypeDesc) : null;
        SymbolTable.Entry bGet = (beCls != null && beGetTypeMethod != null && beGetTypeDesc != null)
            ? sym.findMethod(beCls, beGetTypeMethod, beGetTypeDesc) : null;
        SymbolTable.Entry eFld = (entityDispCls != null && entityRenderersField != null)
            ? sym.findField(entityDispCls, entityRenderersField) : null;
        SymbolTable.Entry bFld = (beDispCls != null && beRenderersField != null)
            ? sym.findField(beDispCls, beRenderersField) : null;
        String pCls = playerCls != null ? sym.findClass(playerCls) : null;
        String mCls = mannequinCls != null ? sym.findClass(mannequinCls) : null;

        String eName = eGet != null ? eGet.name() : null;
        String eDesc = (eGet != null && eGet.desc() != null && !eGet.desc().isEmpty())
            ? eGet.desc() : null;
        String bName = bGet != null ? bGet.name() : null;
        String bDesc = (bGet != null && bGet.desc() != null && !bGet.desc().isEmpty())
            ? bGet.desc() : null;
        String efName = eFld != null ? eFld.name() : null;
        String bfName = bFld != null ? bFld.name() : null;

        VesselRuntime.registerRendererMemberNames(eName, eDesc, bName, bDesc, efName, bfName, pCls, mCls);
        return eName != null || eDesc != null || bName != null || bDesc != null
            || efName != null || bfName != null || pCls != null || mCls != null;
    }

    /** Restores {@link VesselRuntime} renderer-cache member names to built-in defaults. */
    static void resetVesselRendererMemberNames() {
        VesselRuntime.registerRendererMemberNames(null, null, null, null, null, null, null, null);
    }

    /** Shuts down the runtime cleanly (idempotent). */
    public synchronized void shutdown() {
        if (shutdownDone) {
            return;
        }
        shutdownDone = true;
        disableGbufferBridgeLocked(true, true);
        clearShaderPackMetaLocked();
        this.blockEntityLutListener = null;
        this.blockEntityLutBytesScratch = null;
        this.blockEntityLutScratch = null;
        clearOldLightingOwnership();
        this.chunkRebuildHandles = null;
        this.chunkRebuildListener = null;
        clearVesselMmdl2Region(true);
        lastBlockBreakSuppressVanillaDrops.set(false);
        resetPlayerDestroyScopesOnTick();
        destroyDropGuard.remove();
        registeredNetChannels.clear();
        pendingItemActionSnapshot.remove();
        if (this.nativeShaderBridge != null) {
            this.nativeShaderBridge.setLightingFlagsListener(null);
            this.nativeShaderBridge.reset();
            this.nativeShaderBridge = null;
        }
        this.lastNativeShaderSyncFrame = Long.MIN_VALUE;
        if (!this.pendingShaderDisable) {
            this.shaderDisableListener = null;
        }
        this.shadowPass121Hook = null;
        startupDeduplicator.endReload();
        if (vesselReloadActive) {
            vesselReloadActive = false;
            BridgeAdapter.endVesselReload();
        }
        VesselSuite.Lease lease = this.vesselSuiteLease;
        this.vesselSuiteLease = null;
        if (lease != null) {
            try {
                lease.release(VesselSuite.DEFAULT_SHUTDOWN_TIMEOUT_MS);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diagRing.warn("VESSEL_SUITE_SHUTDOWN_FAIL", "VesselSuite.Lease.release failed: " + t);
            }
        }
        virtualPack.clear();
        synchronized (packetArenaLock) {
            hostFrame.storeLongRelease(HostAbi.HF_PACKET_ARENA_ADDR, 0L);
            if (packetArena != null) {
                packetArena.fillZero(HostAbi.PACKET_C2S_OFF, HostAbi.RING_DATA_OFF);
                packetArena.fillZero(HostAbi.PACKET_S2C_OFF, HostAbi.RING_DATA_OFF);
                packetArena = null;
            }
            localS2cQueue.clear();
            pendingS2cNotify = false;
        }
        clearComponentDeltaRingOnShutdown();
        clearPortMirrorRingOnShutdown();
        clearShaderBlockStatesRegionOnShutdown();
        synchronized (chunkIngestConsumerLock) {
            synchronized (chunkIngestLock) {
                this.pendingWorldLoadChunkIngest = false;
                hostFrame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0L);
                if (chunkIngestRing != null) {
                    ChunkIngestBridge.resetRing(chunkIngestRing);
                    chunkIngestRing = null;
                }
            }
        }
        if (initialized) {
            try {
                dispatchIfActive(HostAbi.HOOK_SHUTDOWN);
            } catch (Throwable t) {
                diagRing.error("SHUTDOWN_HOOK_FAIL", "Shutdown hook threw: " + t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
            initialized = false;
        }
        activeHooksMask = 0L;
        hudActive = false;
        lastHudPollNanos = 0L;
        framebufferMinimized = false;
        activeScreenOpen = false;
        activeScreenPlayer = 0;
        activeScreenId = 0;
        activeScreenDim = 0;
        activeScreenPos64 = 0L;
        lastClientInstance = null;
        lastInitGlLoaderAddr = 0L;
        mcFontsAttemptedWithClient = false;
        synchronized (fontStreamLock) {
            hasAsciiFontHash = false;
            lastAsciiFontHash = 0L;
            hasNonlatinFontHash = false;
            lastNonlatinFontHash = 0L;
            hasDefaultFontJsonHash = false;
            lastDefaultFontJsonHash = 0L;
            hasIncludeDefaultFontJsonHash = false;
            lastIncludeDefaultFontJsonHash = 0L;
            lastMcJarPathSent = null;
        }
        synchronized (vcatPublishLock) {
            hasPublishedVcat = false;
            lastVcatEntryCount = 0;
            lastVcatHash = 0L;
        }
        VanillaPortBusBridge pb;
        synchronized (portBusLock) {
            pb = portBusBridge;
            portBusBridge = null;
            portBusBoundSymbols = null;
            portBusBoundLoader = null;
            portBusBoundSerializer = null;
            portBusStackSerializer = null;
        }
        if (pb != null) {
            pb.clearTracked();
        }
        if (componentBridge != null) {
            componentBridge.clear();
        }
        if (this.batchMetaPoisonCarryOver) {
            this.pendingClearBatchMetaPoison = true;
        }
        componentBridgeEpoch.incrementAndGet();
        synchronized (jeiHandlesLock) {
            jeiTransferHandles = null;
            jeiHandlesBoundSymbols = null;
            jeiHandlesBoundLoader = null;
        }
        synchronized (vanillaDataLock) {
            cachedVanillaMrcp = null;
            cachedVanillaMrcpDigest = null;
            publishedVanillaMrcpDigest = null;
            publishedVanillaMtagDigest = null;
        }
        this.jeiTransferGate = null;
        synchronized (jeiRecipeCacheLock) {
            jeiRecipeCacheDirty = true;
            cachedMrcpSourceKey = null;
            cachedMrcpDigest = null;
            cachedMrcpIndex = null;
        }
        SoundCommandQueue.MinecraftSoundDispatcher extraOwned;
        synchronized (soundPlayerLock) {
            extraOwned = ownedDefaultSoundDispatcher;
            ownedDefaultSoundDispatcher = null;
            defaultSoundBindAttempted = false;
            defaultSoundBoundWithMc = false;
            if (extraOwned != null && soundPlayer == extraOwned) {
                soundPlayer = null;
            }
        }
        SoundCommandQueue.SoundDispatcher queueDispatcher = soundQueue.getDispatcher();
        soundQueue.shutdown();
        if (extraOwned != null && extraOwned != queueDispatcher) {
            shutdownSoundDispatcherSafely(extraOwned);
        }
        drainNativeDiag();
        if (bridgeInstalled) {
            uninstallFromBridge();
        }
        try {
            backend.shutdown();
        } catch (Throwable t) {
            diagRing.error("BACKEND_SHUTDOWN_FAIL", "Backend shutdown threw: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Dispatches one hook bit directly if the runtime is initialized. */
    public int dispatch(long hookBit) {
        if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
            ItemActionSnapshot snap = pendingItemActionSnapshot.get();
            if (snap != null) {
                pendingItemActionSnapshot.remove();
            }
            synchronized (eventContextLock) {
                OffHeapRegion frame = this.hostFrame;
                if (frame != null && !shutdownDone) {
                    if (snap != null) {
                        applyItemActionSnapshotLocked(frame, snap);
                    } else {
                        clearUntargetedItemActionMailboxLocked(frame);
                    }
                }
                return dispatchCore(hookBit);
            }
        }
        return dispatchCore(hookBit);
    }

    private static final long RENDER_GL_HOOKS_MASK =
        HostAbi.HOOK_FRAME_BEGIN
        | HostAbi.HOOK_TERRAIN_DRAW
        | HostAbi.HOOK_WORLD_SHADOW
        | HostAbi.HOOK_WORLD_GBUFFER
        | HostAbi.HOOK_WORLD_DEFERRED
        | HostAbi.HOOK_WORLD_TRANSLUCENT
        | HostAbi.HOOK_WORLD_RENDER_INSTANCED
        | HostAbi.HOOK_WORLD_POST
        | HostAbi.HOOK_HUD_CACHE
        | HostAbi.HOOK_HUD_2D;

    private volatile Runnable preGlDispatchHook;

    public void setPreGlDispatchHook(Runnable hook) {
        this.preGlDispatchHook = hook;
    }

    private int dispatchCore(long hookBit) {
        if ((hookBit & CHUNK_INGEST_DRAIN_HOOKS) != 0L) {
            synchronized (chunkIngestConsumerLock) {
                return dispatchCoreLocked(hookBit);
            }
        }
        return dispatchCoreLocked(hookBit);
    }

    private int dispatchCoreLocked(long hookBit) {
        if (!initialized) {
            return 0;
        }
        if (componentDeltaPublishPending && hookBit != HostAbi.HOOK_SHUTDOWN) {
            publishComponentDeltaRingIfNeeded();
        }
        if (portMirrorPublishPending && hookBit != HostAbi.HOOK_SHUTDOWN) {
            publishPortMirrorRingIfNeeded();
        }
        if (hookBit == HostAbi.HOOK_WORLD_GBUFFER) {
            worldGbufferDispatchedThisFrame = true;
        }
        Runnable preGl = this.preGlDispatchHook;
        if (preGl != null && (hookBit & RENDER_GL_HOOKS_MASK) != 0L) {
            preGl.run();
        }
        int out = backend.dispatch(hostFrame.address(), hookBit);
        if (out < 0) {
            int trap = backend.lastTrap();
            if (trap != 0) {
                diagRing.error(
                    "NATIVE_TRAP",
                    "Mod trap during hook=0x" + Long.toHexString(hookBit) + " trapCode=" + trap
                );
            }
        }
        syncHooksMask();
        return out;
    }

    /** Dispatches {@code hookBit} only when set in {@code activeHooksMask}. */
    public int dispatchIfActive(long hookBit) {
        if (hookBit == HostAbi.HOOK_REGISTER_CONTENT) {
            ensureContentLoaded();
            if (dedicatedServer && !initialized) {
                ensureServerInitialized();
            }
        }
        if ((activeHooksMask & hookBit) == 0L) {
            if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
                pendingItemActionSnapshot.remove();
            }
            return 0;
        }
        return dispatch(hookBit);
    }

    /**
     * Dispatches {@link HostAbi#HOOK_COMMAND_EXEC} after stripping an optional leading {@code '/'},
     * clamping the UTF-8 payload to {@link HostAbi#STATUS_MAX_BYTES} on a complete codepoint
     * boundary, populating {@code HF_COMBAT_LOOT_ACTOR}, {@code HF_COMBAT_LOOT_HASH},
     * {@code HF_STATUS_LEN}, and {@code HF_STATUS_DATA}, pushing {@link HostAbi#EV_COMMAND_EXEC},
     * clearing {@code HF_STATUS_LEN} in {@code finally}, and draining server commands.
     *
     * @return {@code true} when {@link HostAbi#OUT_CANCEL_EVENT} is set on the dispatch output
     */
    public boolean dispatchCommandExec(long senderEntityId, String rawCommand) {
        return (dispatchCommandExecRaw(senderEntityId, rawCommand) & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    int dispatchCommandExecRaw(long senderEntityId, String rawCommand) {
        if (shutdownDone) {
            return 0;
        }
        if (dedicatedServer && !initialized) {
            ensureServerInitialized();
        }
        String text = rawCommand != null ? rawCommand : "";
        if (!text.isEmpty() && text.charAt(0) == '/') {
            text = text.substring(1);
        }
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        int n = clampUtf8Boundary(utf8, (int) HostAbi.STATUS_MAX_BYTES);
        long cmdHash = Xxh64.hash(utf8, 0, n, 0L);
        int out;
        synchronized (eventContextLock) {
            OffHeapRegion frame = this.hostFrame;
            if (frame == null) {
                return 0;
            }
            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, senderEntityId);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, cmdHash);
            frame.putInt(HostAbi.HF_STATUS_LEN, n);
            if (n > 0) {
                frame.putBytes(HostAbi.HF_STATUS_DATA, utf8, 0, n);
            }
            encodeEventRecord(
                cmdEventScratch, 0,
                HostAbi.EV_COMMAND_EXEC, 0,
                (int) senderEntityId, (int) cmdHash, (int) HostAbi.HF_STATUS_DATA
            );
            if (!tryPushEventRing(false, cmdEventScratch, 0, cmdEventScratch.length)) {
                diagRing.warn(
                    "SERVER_EVENT_RING_FULL",
                    "Dropped server event kind=" + HostAbi.EV_COMMAND_EXEC
                        + " dropped=" + rings.serverEvent.dropped()
                );
            }
            try {
                out = dispatchIfActive(HostAbi.HOOK_COMMAND_EXEC);
            } finally {
                frame.putInt(HostAbi.HF_STATUS_LEN, 0);
            }
        }
        drainServerCommands();
        return out;
    }

    /**
     * Dispatches {@link HostAbi#HOOK_COMBAT_DAMAGE} under {@code eventContextLock} after populating
     * the combat/loot mailbox header ({@code HF_COMBAT_LOOT_ACTOR}, {@code HF_COMBAT_LOOT_TARGET},
     * {@code HF_COMBAT_LOOT_HASH}, {@code HF_COMBAT_LOOT_IN_AMT}, {@code HF_COMBAT_LOOT_OUT_AMT},
     * and the single-byte {@code HF_COMBAT_LOOT_FLAGS} field at {@code 0x56A} so adjacent
     * {@code drop_count} and {@code ticks_held} bytes stay intact), then drains server commands
     * outside the lock.
     *
     * @return {@code true} when {@link HostAbi#OUT_CANCEL_EVENT} is set on the dispatch output
     */
    public boolean dispatchCombatDamage(
        long attackerId,
        long victimId,
        long weaponHash,
        float amount,
        int flags
    ) {
        return (dispatchCombatDamageRaw(attackerId, victimId, weaponHash, amount, flags)
            & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    int dispatchCombatDamageRaw(
        long attackerId,
        long victimId,
        long weaponHash,
        float amount,
        int flags
    ) {
        if (shutdownDone) {
            return 0;
        }
        if (dedicatedServer && !initialized) {
            ensureServerInitialized();
        }
        float safeAmount = Float.isFinite(amount) ? amount : 0.0f;
        int out;
        synchronized (eventContextLock) {
            OffHeapRegion frame = this.hostFrame;
            if (frame == null) {
                return 0;
            }
            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, attackerId);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_TARGET, victimId);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, weaponHash);
            frame.putFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT, safeAmount);
            frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, safeAmount);
            frame.putByte(HostAbi.HF_COMBAT_LOOT_FLAGS, (byte) (flags & 0xFF));
            out = dispatchIfActive(HostAbi.HOOK_COMBAT_DAMAGE);
        }
        drainServerCommands();
        return out;
    }

    private static final class ItemActionSnapshot {
        final long actorId;
        final long itemHash;
        final long pos64;
        final int face;
        final int interactFlags;
        final int count;
        final int metaId;

        ItemActionSnapshot(
            long actorId, long itemHash, long pos64, int face, int interactFlags, int count, int metaId
        ) {
            this.actorId = actorId;
            this.itemHash = itemHash;
            this.pos64 = pos64;
            this.face = face;
            this.interactFlags = interactFlags;
            this.count = count;
            this.metaId = metaId;
        }
    }

    /**
     * Stages a {@link ProxyItemFactory.UseOnTarget} snapshot on the calling thread; it is copied
     * into {@code HostFrame} under {@code eventContextLock} immediately before
     * {@link HostAbi#HOOK_ITEM_ACTION} dispatches so concurrent item hooks cannot clear each other.
     */
    void writeUseOnTarget(
        long actorId,
        long itemHash,
        long pos64,
        int face,
        int interactFlags,
        int count,
        int metaId
    ) {
        if (shutdownDone) {
            pendingItemActionSnapshot.remove();
            return;
        }
        int clampedFace = (face >= 0 && face <= 5) ? face : -1;
        int clampedFlags = interactFlags & (WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND);
        pendingItemActionSnapshot.set(new ItemActionSnapshot(
            actorId, itemHash, pos64, clampedFace, clampedFlags, Math.max(0, count), metaId
        ));
    }

    /**
     * Stages an untargeted item-action snapshot with zero interaction flags right before
     * {@link HostAbi#HOOK_ITEM_ACTION}.
     */
    void writeUntargetedItemAction(long actorId, long itemHash, int count, int metaId) {
        writeUntargetedItemAction(actorId, itemHash, 0, count, metaId);
    }

    /**
     * Stages an untargeted item-action snapshot right before {@link HostAbi#HOOK_ITEM_ACTION},
     * clearing stale block-hit fields ({@code pos64}, {@code clickedFace}) while forwarding masked
     * {@code interactFlags} ({@code sneaking} and {@code offhand}).
     */
    void writeUntargetedItemAction(long actorId, long itemHash, int interactFlags, int count, int metaId) {
        writeUseOnTarget(actorId, itemHash, 0L, -1, interactFlags, count, metaId);
    }

    private static void applyItemActionSnapshotLocked(OffHeapRegion frame, ItemActionSnapshot snap) {
        frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, snap.actorId);
        frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, snap.itemHash);
        frame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, snap.pos64);
        frame.putInt(HostAbi.HF_CLICKED_FACE, snap.face);
        frame.putInt(HostAbi.HF_INTERACT_FLAGS, snap.interactFlags);
        frame.putLong(HostAbi.HF_HELD_STACK, snap.itemHash);
        frame.putInt(HostAbi.HF_HELD_STACK + 8L, snap.count);
        frame.putInt(HostAbi.HF_HELD_STACK + 12L, snap.metaId);
    }

    private static void clearUntargetedItemActionMailboxLocked(OffHeapRegion frame) {
        frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 0L);
        frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0L);
        frame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, 0L);
        frame.putInt(HostAbi.HF_CLICKED_FACE, -1);
        frame.putInt(HostAbi.HF_INTERACT_FLAGS, 0);
        frame.putLong(HostAbi.HF_HELD_STACK, 0L);
        frame.putInt(HostAbi.HF_HELD_STACK + 8L, 0);
        frame.putInt(HostAbi.HF_HELD_STACK + 12L, ComponentInternBridge.META_ID_EMPTY);
    }

    /** Returns the largest byte prefix length {@code <= maxLen} ending on a complete UTF-8 codepoint boundary. */
    static int clampUtf8Boundary(byte[] bytes, int maxLen) {
        if (bytes == null || bytes.length == 0 || maxLen <= 0) {
            return 0;
        }
        if (bytes.length <= maxLen) {
            return bytes.length;
        }
        int end = maxLen;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return end;
    }

    /** Pushes a 16-byte client-domain event record into {@code rings.clientEvent} (client thread only). */
    public boolean pushClientEvent(int kind, int mods, int a, int b, int c) {
        byte[] rec = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
        encodeEventRecord(rec, 0, kind, mods, a, b, c);
        if (!tryPushEventRing(true, rec, 0, rec.length)) {
            diagRing.warn("CLIENT_EVENT_RING_FULL", "Dropped client event kind=" + kind);
            return false;
        }
        return true;
    }

    /** Pushes a pre-encoded 16-byte client-domain event record (for example from {@link InputDpiNormalizer}). */
    public boolean pushClientEventBytes(byte[] record, int off, int len) {
        if (len != HostAbi.EVENT_RECORD_BYTES) {
            diagRing.warn("CLIENT_EVENT_BAD_LEN", "Expected 16-byte EventRecord, got " + len);
            return false;
        }
        if (!tryPushEventRing(true, record, off, len)) {
            diagRing.warn("CLIENT_EVENT_RING_FULL", "Dropped client event record");
            return false;
        }
        return true;
    }

    /** Drains pending commands from {@code rings.serverCmd} (server thread only). */
    public int drainServerCommands() {
        int processed = 0;
        boolean rootDrain = (serverCmdDrainDepth == 0);
        serverCmdDrainDepth++;
        if (rootDrain) {
            if (this.pendingClearBatchMetaPoison) {
                this.pendingClearBatchMetaPoison = false;
                clearBatchMetaPoison();
            } else if (!this.batchMetaPoisonCarryOver) {
                clearBatchMetaPoison();
            }
        }
        boolean drainedToEmpty = false;
        try {
            while (processed < MAX_DRAIN_PER_CALL) {
                DualSpscRing cmdRing = rings.serverCmd;
                if (batchMetaPoisonCarryOver && batchMetaPoisonRing != cmdRing) {
                    clearBatchMetaPoison();
                }
                int peek = cmdRing.peekLength();
                if (peek < 0) {
                    drainedToEmpty = true;
                    break;
                }
                if (batchMetaPoisonCarryOver && (batchMetaPoisonUntilHead - cmdRing.tail()) <= 0L) {
                    clearBatchMetaPoison();
                }
                byte[] buf = peek <= serverCmdScratch.length ? serverCmdScratch : new byte[peek];
                int len = cmdRing.tryPop(buf, 0, buf.length);
                if (len < 0) {
                    drainedToEmpty = true;
                    break;
                }
                processed++;
                dispatchServerCommandRecord(buf, len);
            }
            if (!drainedToEmpty && hasBatchMetaPoison() && rings.serverCmd.peekLength() < 0) {
                drainedToEmpty = true;
            }
        } finally {
            serverCmdDrainDepth--;
            if (rootDrain) {
                DualSpscRing endRing = rings.serverCmd;
                if (drainedToEmpty
                    || this.pendingClearBatchMetaPoison
                    || !hasBatchMetaPoison()
                    || batchMetaPoisonRing != endRing
                    || (batchMetaPoisonUntilHead - endRing.tail()) <= 0L) {
                    this.pendingClearBatchMetaPoison = false;
                    clearBatchMetaPoison();
                } else {
                    batchMetaPoisonCarryOver = true;
                }
            }
        }
        return processed;
    }

    private void clearBatchMetaPoison() {
        batchCorruptComponentIntern = false;
        batchMetaPoisonCarryOver = false;
        batchMetaPoisonRing = null;
        batchMetaPoisonUntilHead = 0L;
        if (!batchRejectedMetaIds.isEmpty()) {
            batchRejectedMetaIds.clear();
        }
    }

    private void recordBatchMetaPoisonBoundary() {
        DualSpscRing cmdRing = this.rings.serverCmd;
        long head = cmdRing.head();
        if (this.batchMetaPoisonRing != cmdRing || (head - this.batchMetaPoisonUntilHead) > 0L) {
            this.batchMetaPoisonRing = cmdRing;
            this.batchMetaPoisonUntilHead = head;
        }
    }

    private void poisonAllBatchMetaIds() {
        batchCorruptComponentIntern = true;
        recordBatchMetaPoisonBoundary();
    }

    private void poisonBatchMetaId(int metaId) {
        if (metaId != ComponentInternBridge.META_ID_EMPTY) {
            batchRejectedMetaIds.add(Integer.valueOf(metaId));
            recordBatchMetaPoisonBoundary();
        }
    }

    private void poisonShortComponentIntern(byte[] buf, int payloadOff, int availableBytes) {
        if (availableBytes < 4) {
            poisonAllBatchMetaIds();
        } else {
            poisonBatchMetaId(Xxh64.le32(buf, payloadOff));
        }
    }

    private boolean hasBatchMetaPoison() {
        return batchCorruptComponentIntern || !batchRejectedMetaIds.isEmpty();
    }

    boolean isMetaIdPoisonedInBatch(int metaId) {
        return metaId != ComponentInternBridge.META_ID_EMPTY
            && (batchCorruptComponentIntern
                || (!batchRejectedMetaIds.isEmpty() && batchRejectedMetaIds.contains(Integer.valueOf(metaId))));
    }

    /** Drains pending commands from {@code rings.clientCmd} (client/render thread only). */
    public int drainClientCommands() {
        int processed = 0;
        while (processed < MAX_DRAIN_PER_CALL) {
            int peek = rings.clientCmd.peekLength();
            if (peek < 0) {
                break;
            }
            byte[] buf = peek <= clientCmdScratch.length ? clientCmdScratch : new byte[peek];
            int len = rings.clientCmd.tryPop(buf, 0, buf.length);
            if (len < 0) {
                break;
            }
            processed++;
            dispatchClientCommandRecord(buf, len);
        }
        return processed;
    }

    private void dispatchServerCommandRecord(byte[] buf, int len) {
        if (len < HostAbi.CMD_HEADER_BYTES) {
            if (len < 2 || readU16Le(buf, 0) == HostAbi.CMD_COMPONENT_INTERN) {
                poisonAllBatchMetaIds();
            }
            diagRing.warn("CMD_TRUNCATED", "Server command record truncated: len=" + len);
            return;
        }
        int opcode = readU16Le(buf, 0);
        int flags = readU16Le(buf, 2);
        long payloadLenLong = Integer.toUnsignedLong(Xxh64.le32(buf, 4));
        if (opcode == HostAbi.CMD_WRAP) {
            return;
        }
        int payloadOff = (int) HostAbi.CMD_HEADER_BYTES;
        int availablePayload = len - payloadOff;
        if (payloadLenLong > availablePayload) {
            if (opcode == HostAbi.CMD_COMPONENT_INTERN) {
                poisonShortComponentIntern(buf, payloadOff, availablePayload);
            }
            diagRing.warn(
                "CMD_BAD_LENGTH",
                "Server command opcode=" + opcode + " declared payload=" + payloadLenLong
                    + " but record only has " + availablePayload + " bytes"
            );
            return;
        }
        int payloadLen = (int) payloadLenLong;
        int minBytes = HostAbi.cmdMinPayloadBytes(opcode);
        if (payloadLen < minBytes) {
            if (opcode == HostAbi.CMD_COMPONENT_INTERN) {
                poisonShortComponentIntern(buf, payloadOff, payloadLen);
            }
            diagRing.warn(
                "CMD_SHORT_PAYLOAD",
                "Server command opcode=" + opcode + " payload=" + payloadLen + " < min=" + minBytes
            );
            return;
        }

        try {
            switch (opcode) {
                case HostAbi.CMD_SET_PLAYER_SLOT:
                case HostAbi.CMD_SET_CARRIED:
                case HostAbi.CMD_DROP_ITEM:
                    handlePlayerInventoryCommand(opcode, buf, payloadOff, payloadLen);
                    break;
                case HostAbi.CMD_COMPONENT_INTERN:
                    handleComponentInternCommand(buf, payloadOff, payloadLen);
                    break;
                case HostAbi.CMD_PORT_MIRROR_SYNC:
                    handlePortMirrorSyncCommand(flags, buf, payloadOff, payloadLen);
                    break;
                case HostAbi.CMD_DROP_ITEMS:
                    if (hasBatchMetaPoison() && hasPoisonedDropItemsMeta(buf, payloadOff, payloadLen)) {
                        break;
                    }
                    forwardToServerCommandListener(opcode, flags, buf, payloadOff, payloadLen);
                    break;
                case HostAbi.CMD_STORAGE_TRANSFER:
                    if (hasBatchMetaPoison()
                        && payloadLen >= VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES) {
                        int metaId = Xxh64.le32(buf, payloadOff + 20);
                        if (isMetaIdPoisonedInBatch(metaId)) {
                            diagRing.warn(
                                "CMD_STORAGE_TRANSFER_POISONED_META",
                                "Rejected CMD_STORAGE_TRANSFER metaId=0x" + Integer.toHexString(metaId)
                            );
                            break;
                        }
                    }
                    forwardToServerCommandListener(opcode, flags, buf, payloadOff, payloadLen);
                    break;
                case HostAbi.CMD_NET_SEND: {
                    drainJeiC2sPackets();
                    ServerCommandListener netListener = serverCommandListener;
                    if (netListener != null) {
                        netListener.onServerCommand(opcode, flags, buf, payloadOff, payloadLen);
                    }
                    break;
                }
                case HostAbi.CMD_SOUND:
                case HostAbi.CMD_PLAY_SOUND_OGG:
                    diagRing.warn(
                        "CMD_WRONG_DOMAIN",
                        "Client-only sound opcode=" + opcode + " arrived on serverCmd ring"
                    );
                    break;
                case HostAbi.CMD_SYNTH_MOUSE:
                    diagRing.warn(
                        "CMD_WRONG_DOMAIN",
                        "Client-only CMD_SYNTH_MOUSE arrived on serverCmd ring"
                    );
                    break;
                default:
                    if (isKnownCommandOpcode(opcode)) {
                        forwardToServerCommandListener(opcode, flags, buf, payloadOff, payloadLen);
                    } else {
                        diagRing.warn("CMD_UNKNOWN_OPCODE", "Unknown server command opcode=" + opcode);
                    }
                    break;
            }
        } catch (Throwable t) {
            diagRing.error("CMD_SERVER_ERROR", "Server command opcode=" + opcode + " failed: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private void forwardToServerCommandListener(int opcode, int flags, byte[] buf, int payloadOff, int payloadLen) {
        ServerCommandListener listener = serverCommandListener;
        if (listener == null || !listener.onServerCommand(opcode, flags, buf, payloadOff, payloadLen)) {
            diagRing.info("CMD_SERVER_UNHANDLED", "Unhandled server command opcode=" + opcode);
        }
    }

    private boolean hasPoisonedDropItemsMeta(byte[] buf, int off, int len) {
        if (len < HostWorldActions.CMD_DROP_ITEMS_HEADER_BYTES) {
            return false;
        }
        int count = readU16Le(buf, off + 2);
        long required = (long) HostWorldActions.CMD_DROP_ITEMS_HEADER_BYTES
            + (long) count * (long) HostWorldActions.CMD_DROP_ITEMS_ENTRY_BYTES;
        if (len != required) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            int base = off + HostWorldActions.CMD_DROP_ITEMS_HEADER_BYTES
                + i * HostWorldActions.CMD_DROP_ITEMS_ENTRY_BYTES;
            int metaId = HostWorldActions.unpackMetaId(Xxh64.le64(buf, base));
            if (isMetaIdPoisonedInBatch(metaId)) {
                diagRing.warn(
                    "CMD_DROP_POISONED_META",
                    "Rejected CMD_DROP_ITEMS index=" + i + " metaId=0x" + Integer.toHexString(metaId)
                );
                return true;
            }
        }
        return false;
    }

    private void handlePlayerInventoryCommand(int opcode, byte[] buf, int off, int len) {
        int expectedLen = opcode == HostAbi.CMD_SET_PLAYER_SLOT
            ? PlayerInvSync.CMD_SET_PLAYER_SLOT_BYTES
            : (opcode == HostAbi.CMD_SET_CARRIED
                ? PlayerInvSync.CMD_SET_CARRIED_BYTES
                : PlayerInvSync.CMD_DROP_ITEM_BYTES);
        if (len != expectedLen) {
            diagRing.warn("CMD_INV_REJECTED", "opcode=" + opcode + " reason=INVALID_PAYLOAD_LENGTH");
            return;
        }
        long cmdPlayerId = Xxh64.le64(buf, off + 16);
        PlayerInvSync.ValidatedCommand validated = playerInvSync.validateCommandForTrackedPlayer(
            opcode,
            cmdPlayerId,
            buf,
            off,
            len,
            componentBridge,
            effectiveMaxStackResolver,
            hasBatchMetaPoison() ? batchPoisonedMetaPredicate : null
        );
        if (!validated.isAccepted()) {
            diagRing.warn(
                "CMD_INV_REJECTED",
                "opcode=" + opcode + " player=" + cmdPlayerId + " reason=" + validated.rejectReason()
            );
            return;
        }
        boolean isMirrorMutation = (opcode == HostAbi.CMD_SET_PLAYER_SLOT || opcode == HostAbi.CMD_SET_CARRIED);
        ServerCommandListener listener = serverCommandListener;
        if (listener == null) {
            if (isMirrorMutation) {
                playerInvSync.applyCommandToMirror(validated);
            }
            return;
        }
        boolean accepted = listener.onApplyInventoryCommand(validated);
        if (isMirrorMutation && accepted) {
            playerInvSync.applyCommandToMirror(validated);
        }
    }

    private void handleComponentInternCommand(byte[] buf, int off, int len) {
        if (len < 4) {
            poisonAllBatchMetaIds();
            diagRing.warn("CMD_COMPONENT_BAD_LEN", "CMD_COMPONENT_INTERN too short: " + len);
            return;
        }
        int metaId = Xxh64.le32(buf, off);
        if (len < CMD_COMPONENT_INTERN_HEADER_BYTES) {
            poisonBatchMetaId(metaId);
            diagRing.warn("CMD_COMPONENT_BAD_LEN", "CMD_COMPONENT_INTERN too short: " + len);
            return;
        }
        int codecFlags = Xxh64.le32(buf, off + 4);
        long expectedHash = Xxh64.le64(buf, off + 8);
        if (codecFlags != 0) {
            poisonBatchMetaId(metaId);
            diagRing.warn("CMD_COMPONENT_BAD_FLAGS", "Unsupported codec_flags=0x" + Integer.toHexString(codecFlags));
            return;
        }
        int compOff = off + CMD_COMPONENT_INTERN_HEADER_BYTES;
        int compLen = len - CMD_COMPONENT_INTERN_HEADER_BYTES;
        long actualHash = Xxh64.hash(buf, compOff, compLen, 0L);
        if (actualHash != expectedHash) {
            poisonBatchMetaId(metaId);
            diagRing.warn(
                "CMD_COMPONENT_HASH_MISMATCH",
                "metaId=0x" + Integer.toHexString(metaId)
                    + " expected=0x" + Long.toHexString(expectedHash)
                    + " actual=0x" + Long.toHexString(actualHash)
            );
            return;
        }
        if (metaId == ComponentInternBridge.META_ID_EMPTY || metaId == ComponentInternBridge.META_ID_INVALID) {
            poisonBatchMetaId(metaId);
            diagRing.warn(
                "CMD_COMPONENT_INTERN_REJECTED",
                "ComponentInternBridge rejected metaId=0x" + Integer.toHexString(metaId) + " len=" + compLen
            );
            return;
        }
        boolean inserted = false;
        try {
            inserted = componentBridge.insertWithId(metaId, buf, compOff, compLen);
        } finally {
            if (!inserted) {
                poisonBatchMetaId(metaId);
            }
        }
        if (!inserted) {
            diagRing.warn(
                "CMD_COMPONENT_INTERN_REJECTED",
                "ComponentInternBridge rejected metaId=0x" + Integer.toHexString(metaId) + " len=" + compLen
            );
        }
    }

    private void handlePortMirrorSyncCommand(int flags, byte[] buf, int off, int len) {
        if (len < CMD_PORT_MIRROR_HEADER_BYTES) {
            diagRing.warn("CMD_PORT_MIRROR_BAD_LEN", "CMD_PORT_MIRROR_SYNC too short: " + len);
            return;
        }
        int dim = Xxh64.le32(buf, off);
        int face = buf[off + 4] & 0xFF;
        int slotCount = readU16Le(buf, off + 6);
        long pos64 = Xxh64.le64(buf, off + 8);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        int rem = len - CMD_PORT_MIRROR_HEADER_BYTES;
        long expected = (long) slotCount * PortMirrorContainer.PORT_SLOT_LE_BYTES;
        if (slotCount > PortMirrorContainer.MAX_SLOTS_PER_PORT || rem != expected) {
            diagRing.warn(
                "CMD_PORT_MIRROR_BAD_LEN",
                "dim=" + dim + " face=" + face + " slotCount=" + slotCount
                    + " expectedBytes=" + expected + " got=" + rem
            );
            return;
        }
        if (!PortMirrorContainer.isValidSide(face)) {
            diagRing.warn("CMD_PORT_MIRROR_BAD_SIDE", "Invalid port side=" + face);
            return;
        }
        if (slotCount == 0 && (flags & PORT_SYNC_FLAG_REMOVE) != 0) {
            portStore.removePort(dim, x, y, z, face);
            return;
        }
        if (hasBatchMetaPoison()) {
            int slotsBase = off + CMD_PORT_MIRROR_HEADER_BYTES;
            for (int i = 0; i < slotCount; i++) {
                int slotOff = slotsBase + i * PortMirrorContainer.PORT_SLOT_LE_BYTES;
                int slotFlags = Xxh64.le32(buf, slotOff + 4);
                long amount = Xxh64.le64(buf, slotOff + 16);
                boolean filtered = (slotFlags & PortMirrorContainer.PORT_SLOT_FILTERED) != 0;
                if (amount > 0L || filtered) {
                    int metaId = Xxh64.le32(buf, slotOff + 32);
                    if (isMetaIdPoisonedInBatch(metaId)) {
                        diagRing.warn(
                            "CMD_PORT_MIRROR_POISONED_META",
                            "dim=" + dim + " face=" + face + " slot=" + i
                                + " metaId=0x" + Integer.toHexString(metaId)
                        );
                        return;
                    }
                }
            }
        }
        PortMirrorContainer updated = portStore.syncPortFromLe(
            dim, x, y, z, face, 0, buf, off + CMD_PORT_MIRROR_HEADER_BYTES, slotCount
        );
        if (updated == null) {
            diagRing.warn("CMD_PORT_MIRROR_FAIL", "PortMirrorContainer.Store rejected port update at dim=" + dim);
        }
    }

    private void dispatchClientCommandRecord(byte[] buf, int len) {
        if (len < HostAbi.CMD_HEADER_BYTES) {
            diagRing.warn("CMD_TRUNCATED", "Client command record truncated: len=" + len);
            return;
        }
        int opcode = readU16Le(buf, 0);
        int flags = readU16Le(buf, 2);
        long payloadLenLong = Integer.toUnsignedLong(Xxh64.le32(buf, 4));
        if (opcode == HostAbi.CMD_WRAP) {
            return;
        }
        if (payloadLenLong > len - HostAbi.CMD_HEADER_BYTES) {
            diagRing.warn(
                "CMD_BAD_LENGTH",
                "Client command opcode=" + opcode + " declared payload=" + payloadLenLong
                    + " but record only has " + (len - HostAbi.CMD_HEADER_BYTES) + " bytes"
            );
            return;
        }
        int payloadOff = (int) HostAbi.CMD_HEADER_BYTES;
        int payloadLen = (int) payloadLenLong;
        int minBytes = HostAbi.cmdMinPayloadBytes(opcode);
        if (payloadLen < minBytes) {
            diagRing.warn(
                "CMD_SHORT_PAYLOAD",
                "Client command opcode=" + opcode + " payload=" + payloadLen + " < min=" + minBytes
            );
            return;
        }

        try {
            switch (opcode) {
                case HostAbi.CMD_SOUND:
                case HostAbi.CMD_PLAY_SOUND_OGG:
                    if (!soundQueue.enqueue(opcode, flags, buf, payloadOff, payloadLen)) {
                        diagRing.warn(
                            "CMD_SOUND_DROPPED",
                            "Sound command rejected/dropped opcode=" + opcode
                                + " dropped=" + soundQueue.getDroppedCount()
                                + " rejected=" + soundQueue.getRejectedCount()
                        );
                    }
                    break;
                case HostAbi.CMD_OPEN_SCREEN:
                    handleOpenScreenCommand(flags, buf, payloadOff, payloadLen);
                    break;
                case HostAbi.CMD_NET_SEND: {
                    ClientCommandListener netListener = clientCommandListener;
                    if (netListener != null) {
                        netListener.onClientCommand(opcode, flags, buf, payloadOff, payloadLen);
                    }
                    break;
                }
                case HostAbi.CMD_SET_PLAYER_SLOT:
                case HostAbi.CMD_SET_CARRIED:
                case HostAbi.CMD_DROP_ITEM:
                case HostAbi.CMD_COMPONENT_INTERN:
                case HostAbi.CMD_PORT_MIRROR_SYNC:
                    diagRing.warn(
                        "CMD_WRONG_DOMAIN",
                        "Server-only opcode=" + opcode + " arrived on clientCmd ring"
                    );
                    break;
                default:
                    if (isKnownCommandOpcode(opcode)) {
                        ClientCommandListener listener = clientCommandListener;
                        if (listener == null || !listener.onClientCommand(opcode, flags, buf, payloadOff, payloadLen)) {
                            diagRing.info("CMD_CLIENT_UNHANDLED", "Unhandled client command opcode=" + opcode);
                        }
                    } else {
                        diagRing.warn("CMD_UNKNOWN_OPCODE", "Unknown client command opcode=" + opcode);
                    }
                    break;
            }
        } catch (Throwable t) {
            diagRing.error("CMD_CLIENT_ERROR", "Client command opcode=" + opcode + " failed: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private void handleOpenScreenCommand(int flags, byte[] buf, int off, int len) {
        if (len < CMD_OPEN_SCREEN_BYTES) {
            diagRing.warn(
                "CMD_SHORT_PAYLOAD",
                "CMD_OPEN_SCREEN payload=" + len + " < min=" + CMD_OPEN_SCREEN_BYTES
            );
            return;
        }
        int player = readU16Le(buf, off);
        int screenId = readU16Le(buf, off + 2);
        int dim = Xxh64.le32(buf, off + 4);
        long pos64 = Xxh64.le64(buf, off + 8);
        boolean open = (flags & OPEN_SCREEN_FLAG_OPEN) != 0;
        if (open) {
            this.activeScreenPlayer = player;
            this.activeScreenId = screenId;
            this.activeScreenDim = dim;
            this.activeScreenPos64 = pos64;
            this.activeScreenOpen = true;
        } else {
            this.activeScreenOpen = false;
            this.activeScreenPlayer = 0;
            this.activeScreenId = 0;
            this.activeScreenDim = 0;
            this.activeScreenPos64 = 0L;
        }
        ClientCommandListener listener = clientCommandListener;
        if (listener != null) {
            listener.onOpenScreen(player, screenId, dim, pos64, open);
            // Also forward to legacy onClientCommand handlers that predate onOpenScreen.
            listener.onClientCommand(HostAbi.CMD_OPEN_SCREEN, flags, buf, off, len);
        }
    }

    private void drainSoundQueueIfPlayerAttached(Object mc) {
        if (soundQueue.isEmpty()) {
            return;
        }
        SoundCommandQueue.SoundPlayer player = soundPlayer;
        if (player == null
            || (mc != null && player == ownedDefaultSoundDispatcher && !defaultSoundBoundWithMc)) {
            player = resolveOrBindDefaultSoundPlayer(mc);
        }
        if (player != null) {
            soundQueue.drain(player);
        }
    }

    private SoundCommandQueue.SoundPlayer resolveOrBindDefaultSoundPlayer(Object mc) {
        SoundCommandQueue.MinecraftSoundDispatcher toShutdown = null;
        SoundCommandQueue.SoundPlayer resolved;
        synchronized (soundPlayerLock) {
            if (dedicatedServer || shutdownDone) {
                return soundPlayer;
            }
            SoundCommandQueue.SoundPlayer current = this.soundPlayer;
            boolean upgradingPlaceholder = mc != null
                && current != null
                && current == ownedDefaultSoundDispatcher
                && !defaultSoundBoundWithMc;
            if (current != null && !upgradingPlaceholder) {
                return current;
            }
            if (!upgradingPlaceholder) {
                SoundCommandQueue.SoundDispatcher existing = soundQueue.getDispatcher();
                if (existing != null) {
                    this.soundPlayer = existing;
                    return existing;
                }
                if (defaultSoundBindAttempted) {
                    return null;
                }
            }
            defaultSoundBindAttempted = true;
            if (upgradingPlaceholder) {
                toShutdown = ownedDefaultSoundDispatcher;
                ownedDefaultSoundDispatcher = null;
                if (soundQueue.getDispatcher() == toShutdown) {
                    soundQueue.setDispatcher(null);
                }
                this.soundPlayer = null;
            }
            Object mcRef = mc != null ? mc : lastClientInstance;
            ClassLoader cl = mcRef != null && mcRef.getClass().getClassLoader() != null
                ? mcRef.getClass().getClassLoader()
                : resolveDefaultSoundClassLoader();
            Supplier<Object> mcSupplier = mcRef != null
                ? new Supplier<Object>() {
                    @Override
                    public Object get() {
                        return lastClientInstance;
                    }
                }
                : null;
            SoundCommandQueue.MinecraftSoundDispatcher bound =
                SoundCommandQueue.MinecraftSoundDispatcher.bind(
                    symbolTable, cl, MethodHandles.publicLookup(), mcSupplier, virtualPack, null, diagRing
                );
            ownedDefaultSoundDispatcher = bound;
            defaultSoundBoundWithMc = (mcRef != null);
            soundQueue.setDispatcher(bound);
            this.soundPlayer = bound;
            resolved = bound;
        }
        if (toShutdown != null) {
            shutdownSoundDispatcherSafely(toShutdown);
        }
        return resolved;
    }

    private void resetOwnedDefaultSoundDispatcher() {
        SoundCommandQueue.MinecraftSoundDispatcher toShutdown = null;
        synchronized (soundPlayerLock) {
            if (ownedDefaultSoundDispatcher != null) {
                toShutdown = ownedDefaultSoundDispatcher;
                ownedDefaultSoundDispatcher = null;
                if (this.soundPlayer == toShutdown) {
                    this.soundPlayer = null;
                }
                if (soundQueue.getDispatcher() == toShutdown) {
                    soundQueue.setDispatcher(null);
                }
            }
            defaultSoundBindAttempted = false;
            defaultSoundBoundWithMc = false;
        }
        if (toShutdown != null) {
            shutdownSoundDispatcherSafely(toShutdown);
        }
    }

    private static ClassLoader resolveDefaultSoundClassLoader() {
        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        return ctx != null ? ctx : HostCoreRuntime.class.getClassLoader();
    }

    private void shutdownSoundDispatcherSafely(SoundCommandQueue.SoundDispatcher dispatcher) {
        try {
            dispatcher.shutdown();
        } catch (Throwable t) {
            diagRing.error("SOUND_SHUTDOWN_FAIL", "Default sound dispatcher shutdown threw: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private void publishDiagnostics() {
        long recorded = diagRing.totalRecorded();
        if (!initialized || !agentEnabled || recorded == publishedDiagCount) {
            return;
        }
        String json = diagRing.problemsJson(MAX_PUBLISHED_DIAG_CODES);
        // A busy runtime rejects the call; the count stays behind so the next tick tries again.
        if (json.equals(publishedDiagJson) || backend.setConfig(0L, CFG_HOST_DIAG, json) == 0) {
            publishedDiagCount = recorded;
            publishedDiagJson = json;
        }
    }

    /** Drains structured diagnostic records emitted by native code into {@link #diagnostics()}. */
    public int drainNativeDiag() {
        synchronized (diagDrainLock) {
            int count = 0;
            while (count < MAX_DRAIN_PER_CALL) {
                int peek = rings.diag.peekLength();
                if (peek < 0) {
                    break;
                }
                byte[] buf = peek <= diagScratch.length ? diagScratch : new byte[peek];
                int len = rings.diag.tryPop(buf, 0, buf.length);
                if (len < 0) {
                    break;
                }
                count++;
                if (len >= NATIVE_DIAG_HEADER_BYTES && buf[1] == 0) {
                    int sevRaw = buf[0] & 0xFF;
                    int modSlot = (short) readU16Le(buf, 2);
                    int codeLen = readU16Le(buf, 4);
                    int msgLen = readU16Le(buf, 6);
                    if (sevRaw <= 2 && NATIVE_DIAG_HEADER_BYTES + codeLen + msgLen == len) {
                        HostDiagRing.Severity sev = sevRaw == 0
                            ? HostDiagRing.Severity.INFO
                            : (sevRaw == 1 ? HostDiagRing.Severity.WARN : HostDiagRing.Severity.ERROR);
                        String code = new String(buf, NATIVE_DIAG_HEADER_BYTES, codeLen, StandardCharsets.UTF_8);
                        String msg = new String(buf, NATIVE_DIAG_HEADER_BYTES + codeLen, msgLen, StandardCharsets.UTF_8);
                        diagRing.record(sev, code, modSlot, msg);
                        continue;
                    }
                }
                diagRing.warn("NATIVE_DIAG", new String(buf, 0, len, StandardCharsets.UTF_8));
            }
            return count;
        }
    }

    /** Copies normalized viewport, mouse, and modifier fields into {@code hostFrame} (client thread only). */
    public void flushInputToHostFrame() {
        inputNormalizer.writeToHostFrame(clientFrameBuf, 0);
        copyScratchToHostFrame(InputDpiNormalizer.HF_FB_WIDTH, 20);
        copyScratchToHostFrame(InputDpiNormalizer.HF_MOUSE_X, 16);
        hostFrame.putByte(InputDpiNormalizer.HF_KEY_MODS_MASK, clientFrameScratch[InputDpiNormalizer.HF_KEY_MODS_MASK]);
    }

    /** Copies active render/camera fields and matrices into {@code hostFrame} (client thread only). */
    public void flushRenderToHostFrame() {
        renderFrameSync.writeToHostFrame(clientFrameBuf, 0);
        hostFrame.putFloat(RenderFrameSync.HF_PARTIAL_TICK, renderFrameSync.getPartialTick());
        hostFrame.putFloat(RenderFrameSync.HF_FOV_DEG, renderFrameSync.getFovDeg());
        hostFrame.putInt(RenderFrameSync.HF_MAIN_FBO_ID, renderFrameSync.getMainFboId());
        copyScratchToHostFrame(RenderFrameSync.HF_LIGHTMAP_TEX_ID, 8);
        copyScratchToHostFrame(RenderFrameSync.HF_CAM_POS, 56);
        hostFrame.putInt(RenderFrameSync.HF_EYE_IN_WATER, renderFrameSync.getEyeInWater());
        hostFrame.putFloat(RenderFrameSync.HF_DEPTH_FAR, renderFrameSync.getDepthFar());
        hostFrame.putFloat(RenderFrameSync.HF_RENDER_DISTANCE, renderFrameSync.getRenderDistanceBlocks());
        copyScratchToHostFrame(RenderFrameSync.HF_GBUFFER_MV, 128);
        copyScratchToHostFrame(RenderFrameSync.UBO_CAM_POS, 12);
        copyScratchToHostFrame(RenderFrameSync.UBO_NEAR_PLANE, 8);
    }

    private void copyScratchToHostFrame(int offset, int length) {
        hostFrame.putBytes(offset, clientFrameScratch, offset, length);
    }

    /** Reads native client-domain output flags (including {@code OUT_CAMERA_OVERRIDE}) from {@code hostFrame}. */
    public void syncClientOutputs(int dispatchOutFlags) {
        int frameOut = hostFrame.getInt(HostAbi.HF_OUT_FLAGS);
        int combined = dispatchOutFlags | frameOut;
        lastOutFlags = combined;
        boolean wantCam = (combined & HostAbi.OUT_CAMERA_OVERRIDE) != 0;
        if (wantCam || renderFrameSync.isCameraOverrideActive()) {
            hostFrame.getBytes(0L, clientFrameScratch, 0, RenderFrameSync.MIN_HOST_FRAME_READ_BYTES);
            Xxh64.putLe32(clientFrameScratch, RenderFrameSync.HF_OUT_FLAGS, combined);
            renderFrameSync.applyOverridesFromHostFrame(clientFrameBuf, 0);
        }
        if (bridgeInstalled) {
            BridgeAdapter.syncFogAndMask(hostFrame.getInt(HostAbi.HF_OUT_FOG_RGBA), activeHooksMask);
            boolean mcScreenOpen = hostFrame.getInt(HostAbi.HF_MC_SCREEN_OPEN) != 0;
            boolean drawerOpen = hostFrame.getInt(HostAbi.HF_DRAWER_OPEN) != 0;
            int rightExcl = (mcScreenOpen || drawerOpen)
                ? Math.max(0, hostFrame.getInt(HostAbi.HF_OUT_RIGHT_EXCL_X))
                : 0;
            BridgeAdapter.setRightExclusionX(rightExcl);
        }
    }

    /** Synchronizes {@code activeHooksMask} from {@code hostFrame} into this runtime and {@code MarrowBridge}. */
    public void syncHooksMask() {
        long mask = hostFrame.getLong(HostAbi.HF_ACTIVE_HOOKS_MASK);
        this.activeHooksMask = mask;
        if (bridgeInstalled) {
            BridgeAdapter.syncMask(mask);
        }
    }

    /** Executes a two-step {@code marrow_query} probe and copies the returned bytes, or returns {@code null}. */
    public byte[] queryBytes(long kind, long arg) {
        if (!backend.isBound()) {
            return null;
        }
        if (kind == HostAbi.QUERY_CLOT_SECTION && (arg < 0L || arg >= CLOT_MAX_SECTIONS)) {
            return null;
        }
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            ensureOffHeapAddressesBound();
        }
        synchronized (queryLock) {
            long need = backend.query(kind, arg, 0L, 0L);
            if (need <= 0L || need > MAX_QUERY_BYTES) {
                return null;
            }
            if (queryBuf.byteSize() < need) {
                long cap = queryBuf.byteSize();
                while (cap < need && cap < MAX_QUERY_BYTES) {
                    cap = Math.min(MAX_QUERY_BYTES, cap * 2L);
                }
                if (cap < need) {
                    cap = need;
                }
                queryBuf = backend.allocAligned(cap, HostAbi.ALIGNMENT);
            }
            if (queryBuf.address() == 0L) {
                return null;
            }
            long got = backend.query(kind, arg, queryBuf.address(), need);
            if (got != need) {
                return null;
            }
            byte[] out = new byte[(int) need];
            queryBuf.getBytes(0L, out, 0, out.length);
            return out;
        }
    }

    /** Wires this runtime's shared addresses, error sink, and hook callbacks into {@code com.marrow.bridge.MarrowBridge}. */
    public synchronized void installIntoBridge() {
        if (backend.isBound() && !offHeapAddressesReady && !offHeapRebindFailed) {
            ensureOffHeapAddressesBound();
        }
        syncProxyFactories();
        BridgeAdapter adapter = new BridgeAdapter(this);
        this.bridgeAdapter = adapter;
        this.bridgeInstalled = true;
        adapter.install();
        publishBridgeAddresses();
    }

    /** Detaches this runtime from {@code com.marrow.bridge.MarrowBridge}. */
    public synchronized void uninstallFromBridge() {
        if (!bridgeInstalled) {
            return;
        }
        bridgeInstalled = false;
        Object adapter = this.bridgeAdapter;
        this.bridgeAdapter = null;
        if (adapter instanceof BridgeAdapter) {
            ((BridgeAdapter) adapter).uninstall();
        }
        if (ProxyBlockFactory.getPortStore() == portStore) {
            ProxyBlockFactory.setPortStore(null);
        }
        if (ProxyBlockFactory.getShapeReader() == shapeReader) {
            ProxyBlockFactory.setShapeReader(null);
        }
        invalidateNativeShaderDeduplication();
    }

    private void publishBridgeAddresses() {
        if (bridgeInstalled) {
            BridgeAdapter.publishAddresses(hostFrame.address(), rings, packetArenaAddress(), activeHooksMask);
        }
    }

    /**
     * Enables or disables standalone OptiFine/Iris G-buffer and shadow stage switching.
     *
     * <p>When {@code enabled} is {@code false} (or after {@link #shutdown()}), the bridge listener
     * is detached ({@code null}) so patched render hooks incur a single volatile null branch.
     */
    public synchronized void setGbufferShaderPrograms(
        boolean enabled,
        int[] stagePrograms,
        int gbufferFbo,
        int shadowFbo,
        int shadowRes,
        int mainColorTex,
        int mainDepthTex,
        int depthTex1
    ) {
        setGbufferShaderPrograms(
            enabled, stagePrograms, gbufferFbo, shadowFbo, shadowRes,
            mainColorTex, mainDepthTex, depthTex1, 0
        );
    }

    /**
     * Enables or disables standalone OptiFine/Iris G-buffer and shadow stage switching with an
     * explicit destination framebuffer {@code depthSnapshotFbo} for pre-translucent
     * {@code depthtex1} snapshots. When {@code depthSnapshotFbo == 0} and {@code depthTex1 > 0},
     * {@link ShaderGbufferBridge} lazily creates and caches a scratch FBO on the OpenGL thread and
     * destroys it when disabled or shut down.
     */
    public synchronized void setGbufferShaderPrograms(
        boolean enabled,
        int[] stagePrograms,
        int gbufferFbo,
        int shadowFbo,
        int shadowRes,
        int mainColorTex,
        int mainDepthTex,
        int depthTex1,
        int depthSnapshotFbo
    ) {
        setGbufferShaderPrograms(
            enabled, stagePrograms, gbufferFbo, shadowFbo, shadowRes,
            mainColorTex, mainDepthTex, depthTex1, depthSnapshotFbo, this.syncingNativeShaderState
        );
    }

    /**
     * Enables or disables standalone OptiFine/Iris G-buffer and shadow stage switching with an
     * explicit destination framebuffer {@code depthSnapshotFbo} and an explicit
     * {@code stageProgramsFullyResolved} flag controlling whether {@code 0} entries in
     * {@code stagePrograms} skip {@link ShaderGbufferBridge#fallbackParent(int)} traversal.
     */
    public synchronized void setGbufferShaderPrograms(
        boolean enabled,
        int[] stagePrograms,
        int gbufferFbo,
        int shadowFbo,
        int shadowRes,
        int mainColorTex,
        int mainDepthTex,
        int depthTex1,
        int depthSnapshotFbo,
        boolean stageProgramsFullyResolved
    ) {
        if (!enabled || shutdownDone) {
            disableGbufferBridgeLocked(false, !shutdownDone);
            return;
        }
        this.pendingShaderDisable = false;
        this.pendingShaderDisableResetGl = false;
        this.pendingShaderDisableClearFrame = false;
        gbufferGl.ensureBound(this.lastClientInstance);
        boolean wasGbufferEnabled = gbufferBridge.isEnabled();
        int prevGbufferFbo = gbufferBridge.getGbufferFbo();
        int resolvedGbufferFbo = Math.max(0, gbufferFbo);
        int resolvedShadowFbo = Math.max(0, shadowFbo);
        int resolvedDepthSnapshotFbo = Math.max(0, depthSnapshotFbo);
        int resolvedShadowRes = shadowRes > 0
            ? Math.min(shadowRes, ShaderGbufferBridge.MAX_SHADOW_RESOLUTION)
            : ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION;
        gbufferShadowFbo = resolvedShadowFbo;
        gbufferMainColorTex = Math.max(0, mainColorTex);
        gbufferMainDepthTex = Math.max(0, mainDepthTex);
        gbufferDepthTex1 = Math.max(0, depthTex1);
        gbufferBridge.configureFramebuffers(
            resolvedGbufferFbo, resolvedDepthSnapshotFbo, resolvedShadowFbo, resolvedShadowRes);
        gbufferBridge.setDepthtex1Texture(gbufferDepthTex1);
        gbufferBridge.setStagePrograms(stagePrograms, stageProgramsFullyResolved);
        gbufferBridge.invalidateGbufferAttachmentCache();
        gbufferBridge.invalidateProgramUniformCache();
        this.hasShaderStageFbos = false;
        if (hostFrame != null && hostFrame.address() != 0L) {
            hostFrame.putInt(HostAbi.HF_GBUFFER_FBO, resolvedGbufferFbo);
            hostFrame.putInt(HostAbi.HF_SHADOW_FBO, resolvedShadowFbo);
            hostFrame.putInt(HostAbi.HF_DEPTHTEX1, gbufferDepthTex1);
            if (gbufferMainColorTex > 0) {
                hostFrame.putInt(HostAbi.HF_MAIN_COLOR_TEX, gbufferMainColorTex);
            }
            if (gbufferMainDepthTex > 0) {
                hostFrame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, gbufferMainDepthTex);
            }
        }
        ShaderGbufferBridge.computeVanillaLightmapTextureMatrix(shaderLightmapMatScratch, 0);
        gbufferBridge.setPackWaterEntityId(this.packWaterEntityId);
        gbufferBridge.setTextureMatrix(1, shaderLightmapMatScratch);
        gbufferBridge.setEnabled(true);
        syncGbufferUniformsFromHostFrameLocked(0.0f);
        syncGbufferBridgeListener(true);
        syncGbufferInterceptActive();
        if (!this.syncingNativeShaderState
            && wasGbufferEnabled
            && prevGbufferFbo > 0
            && resolvedGbufferFbo == prevGbufferFbo) {
            invalidateNativeShaderDeduplication();
        }
    }

    private boolean isShaderEnvironmentActive() {
        if (shutdownDone) {
            return false;
        }
        if (gbufferBridge.isEnabled()) {
            return true;
        }
        NativeShaderBridge nsb = this.nativeShaderBridge;
        return nsb != null && (nsb.isShaderEnabled() || nsb.shouldSuppressVanillaClouds());
    }

    private static float clampColor01(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) {
            return 0.0f;
        }
        return v >= 1.0f ? 1.0f : v;
    }

    private static float sanitizeFiniteFloat(float v) {
        if (!Float.isFinite(v) || v == 0.0f) {
            return 0.0f;
        }
        return v;
    }

    /**
     * Updates the shader {@code MSFU} environment colors ({@code fogColor}, {@code skyColor}) and
     * fog distance bounds ({@code fogStart}, {@code fogEnd}) without touching model-view or
     * projection matrices. Non-finite inputs are sanitized to {@code 0.0f} and RGB channels are
     * clamped to {@code [0, 1]}. Leaves existing values untouched when shaders are inactive.
     */
    public void setShaderEnvironmentColors(
        float fogR,
        float fogG,
        float fogB,
        float skyR,
        float skyG,
        float skyB,
        float fogStart,
        float fogEnd
    ) {
        if (!isShaderEnvironmentActive()) {
            return;
        }
        float fr = clampColor01(fogR);
        float fg = clampColor01(fogG);
        float fb = clampColor01(fogB);
        float sr = clampColor01(skyR);
        float sg = clampColor01(skyG);
        float sb = clampColor01(skyB);
        float fs = sanitizeFiniteFloat(fogStart);
        float fe = sanitizeFiniteFloat(fogEnd);
        synchronized (this) {
            if (!isShaderEnvironmentActive()) {
                return;
            }
            ShaderGbufferBridge.ShaderFrameUniforms u = gbufferBridge.getUniforms();
            u.fogColor[0] = fr;
            u.fogColor[1] = fg;
            u.fogColor[2] = fb;
            u.skyColor[0] = sr;
            u.skyColor[1] = sg;
            u.skyColor[2] = sb;
            u.fogStart = fs;
            u.fogEnd = fe;
            this.explicitShaderFogRange = true;
        }
    }

    /**
     * Returns {@code true} when any shader pack is active, including composite-only packs where
     * {@link #shaderGbufferBridge()} remains disabled, and {@code false} when off or shut down.
     */
    public boolean isShaderPackActive() {
        if (shutdownDone) {
            return false;
        }
        if (gbufferBridge.isEnabled()) {
            return true;
        }
        NativeShaderBridge nsb = this.nativeShaderBridge;
        if (nsb != null && (nsb.isShaderEnabled() || nsb.shouldSuppressVanillaClouds())) {
            return true;
        }
        if (bridgeInstalled && BridgeAdapter.isSuppressVanillaClouds()) {
            return true;
        }
        OffHeapRegion hf = this.hostFrame;
        return hf != null && hf.address() != 0L && hf.getInt(HostAbi.HF_ACTIVE_PACK_IDX) != 0;
    }

    /**
     * Returns {@code true} only when an external OptiFine/Iris {@code .zip} shader pack
     * ({@code HF_ACTIVE_PACK_IDX >= 1000} or active G-buffer bridge) is active. Built-in native
     * Tier-A Bloodstream presets ({@code 1..999}) return {@code false} so Vessel's unshaded MDI
     * terrain pipeline renders world terrain and feeds the native shadow map at full speed.
     */
    public boolean isExternalZipShaderActive() {
        if (shutdownDone) {
            return false;
        }
        if (gbufferBridge.isEnabled()) {
            return true;
        }
        OffHeapRegion hf = this.hostFrame;
        return hf != null
            && hf.address() != 0L
            && Integer.compareUnsigned(hf.getInt(HostAbi.HF_ACTIVE_PACK_IDX), 1000) >= 0;
    }

    /** Returns the lazily created {@link NativeShaderBridge}, or {@code null} after {@link #shutdown()}. */
    public NativeShaderBridge nativeShaderBridge() {
        if (shutdownDone) {
            return null;
        }
        NativeShaderBridge existing = this.nativeShaderBridge;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (shutdownDone) {
                return null;
            }
            if (this.nativeShaderBridge == null) {
                this.nativeShaderBridge = createNativeShaderBridge();
            }
            return this.nativeShaderBridge;
        }
    }

    private boolean canSyncNativeShaderState() {
        return initialized
            && !dedicatedServer
            && backend.isBound()
            && (lastInitGlLoaderAddr != 0L
                || (mcVersion == HostAbi.MC_1_7_10 && this.lastClientInstance != null));
    }

    /**
     * Begins a shader-wrapped frame on {@link ShaderGbufferBridge} using {@code frameAddr} to sync
     * fallback framebuffer dimensions when matching {@link #hostFrame()}. When the client OpenGL
     * runtime is live ({@code gl_loader != 0}, or {@code 1.7.10} with a client instance attached),
     * polls {@link NativeShaderBridge#syncShaderState(HostCoreRuntime)} and
     * {@link HostAbi#QUERY_SHADER_STAGE_FBOS} once per frame. Uniform {@code MSFU} packets are
     * pushed via {@link #syncShaderUniforms()} once the current frame's world matrices are flushed.
     */
    public void onShaderFrameBegin(long frameAddr) {
        if (shutdownDone) {
            return;
        }
        if (this.pendingShaderDisable && !gbufferBridge.isInFrame()) {
            finishPendingShaderDisableIfNeeded();
        }
        NativeShaderBridge nsb = null;
        if (!gbufferBridge.isInFrame() && canSyncNativeShaderState()) {
            long curFrame = this.frameCount;
            if (curFrame == 0L || curFrame != lastNativeShaderSyncFrame) {
                synchronized (this) {
                    if (!shutdownDone && !gbufferBridge.isInFrame() && canSyncNativeShaderState()) {
                        long lockedFrame = this.frameCount;
                        if (lockedFrame == 0L || lockedFrame != lastNativeShaderSyncFrame) {
                            lastNativeShaderSyncFrame = lockedFrame;
                            if (this.nativeShaderBridge == null) {
                                this.nativeShaderBridge = createNativeShaderBridge();
                            }
                            nsb = this.nativeShaderBridge;
                            boolean prevSync = this.syncingNativeShaderState;
                            this.syncingNativeShaderState = true;
                            try {
                                nsb.syncShaderState(this);
                            } finally {
                                this.syncingNativeShaderState = prevSync;
                            }
                            syncShaderStageFbosLocked(nsb);
                        }
                    }
                }
            }
        }
        if (shutdownDone) {
            BridgeAdapter.setSuppressVanillaClouds(false);
            syncGbufferInterceptActive();
            return;
        }
        NativeShaderBridge curNsb = nsb != null ? nsb : this.nativeShaderBridge;
        BridgeAdapter.setSuppressVanillaClouds(curNsb != null && curNsb.shouldSuppressVanillaClouds());
        applyOldLightingStateFlag(!this.pendingShaderDisable && curNsb != null && curNsb.isOldLightingDisabled());
        if (!gbufferBridge.isEnabled()) {
            syncGbufferInterceptActive();
            return;
        }
        float dtSec = 0.0f;
        if (frameAddr != 0L && hostFrame != null && hostFrame.address() == frameAddr) {
            int w = hostFrame.getInt(HostAbi.HF_FB_WIDTH);
            int h = hostFrame.getInt(HostAbi.HF_FB_HEIGHT);
            if (w > 0 && h > 0) {
                gbufferBridge.setViewportSize(w, h);
            }
            float rawDt = hostFrame.getFloat(HostAbi.HF_DT_SEC);
            if (Float.isFinite(rawDt) && rawDt > 0.0f) {
                dtSec = rawDt;
            }
        }
        Object mc = this.lastClientInstance;
        if (!gbufferGl.isBoundFor(mc)) {
            gbufferGl.ensureBound(mc);
        }
        synchronized (this) {
            if (shutdownDone || !gbufferBridge.isEnabled() || this.pendingShaderDisable) {
                BridgeAdapter.setSuppressVanillaClouds(
                    !shutdownDone && curNsb != null && curNsb.shouldSuppressVanillaClouds());
                syncGbufferInterceptActive();
                return;
            }
            this.shaderRenderThread = Thread.currentThread();
            this.worldGbufferDispatchedThisFrame = false;
            this.worldDeferredDispatchedThisFrame = false;
            this.explicitShaderFogRange = false;
            try {
                if (frameAddr != 0L && hostFrame != null && hostFrame.address() == frameAddr) {
                    gbufferBridge.syncRenderDistanceFromHostFrame(hostFrame);
                }
                syncGbufferUniformsFromHostFrameLocked(dtSec);
                if (dtSec > 0.0f) {
                    gbufferBridge.beginFrame(dtSec);
                } else {
                    gbufferBridge.beginFrame();
                }
            } finally {
                syncGbufferInterceptActive();
            }
        }
    }

    /** Ends the active shader-wrapped frame on {@link ShaderGbufferBridge}. Fast no-op when disabled. */
    public void onShaderFrameEnd() {
        if (!gbufferBridge.isEnabled() && !gbufferBridge.isInFrame() && !this.pendingShaderDisable) {
            syncGbufferInterceptActive();
            return;
        }
        this.worldGbufferDispatchedThisFrame = false;
        this.worldDeferredDispatchedThisFrame = false;
        try {
            if (gbufferBridge.isInFrame()) {
                gbufferBridge.endFrame();
            }
        } finally {
            if (this.pendingShaderDisable) {
                finishPendingShaderDisableIfNeeded();
            } else {
                this.shaderRenderThread = null;
            }
            syncGbufferInterceptActive();
        }
    }

    private void syncShaderStageFbosLocked(NativeShaderBridge nsb) {
        if (shutdownDone || nsb == null || !nsb.isGbuffersActive() || !gbufferBridge.isEnabled()) {
            clearShaderStageFbosLocked();
            clearShaderPackMetaLocked();
            return;
        }
        if (!backend.isBound()) {
            clearShaderStageFbosLocked();
            clearShaderPackMetaLocked();
            return;
        }
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            ensureOffHeapAddressesBound();
        }
        long applyCount = nsb.stateApplyCount();
        if (!hasShaderPackMeta || applyCount != lastShaderPackMetaApplyCount) {
            pollShaderPackMetaLocked(applyCount);
        }
        long rc;
        synchronized (queryLock) {
            if (queryBuf.address() == 0L || queryBuf.byteSize() < HostAbi.SHADER_STAGE_FBOS_BYTES) {
                return;
            }
            rc = backend.query(
                HostAbi.QUERY_SHADER_STAGE_FBOS, 0L, queryBuf.address(), HostAbi.SHADER_STAGE_FBOS_BYTES);
            if (rc == HostAbi.SHADER_STAGE_FBOS_BYTES) {
                backend.acquireFence();
                queryBuf.getBytes(0L, shaderStageFbosBytesScratch, 0, HostAbi.SHADER_STAGE_FBOS_BYTES);
            }
        }
        if (rc <= 0L) {
            clearShaderStageFbosLocked();
            return;
        }
        if (rc != HostAbi.SHADER_STAGE_FBOS_BYTES) {
            diagRing.warn(
                "SHADER_STAGE_FBOS_BAD_LENGTH",
                "QUERY_SHADER_STAGE_FBOS returned " + rc + " bytes (expected "
                    + HostAbi.SHADER_STAGE_FBOS_BYTES + ")");
            clearShaderStageFbosLocked();
            return;
        }
        for (int i = 0; i < HostAbi.SHADER_STAGE_FBOS_COUNT; i++) {
            int fbo = Xxh64.le32(shaderStageFbosBytesScratch, i * 4);
            if (i == ShaderGbufferBridge.STAGE_NONE) {
                shaderStageFbosScratch[i] = 0;
            } else if (fbo < 0) {
                diagRing.warn(
                    "SHADER_STAGE_FBO_NEGATIVE",
                    "Ignoring negative stage FBO handle stage=" + i + " fbo=" + fbo);
                shaderStageFbosScratch[i] = 0;
            } else {
                shaderStageFbosScratch[i] = fbo;
            }
        }
        if (!hasShaderStageFbos || !Arrays.equals(shaderStageFbosScratch, lastShaderStageFbos)) {
            gbufferBridge.setStageFbos(shaderStageFbosScratch);
            System.arraycopy(
                shaderStageFbosScratch, 0, lastShaderStageFbos, 0, HostAbi.SHADER_STAGE_FBOS_COUNT);
            hasShaderStageFbos = true;
        }
    }

    private void clearShaderStageFbosLocked() {
        gbufferBridge.clearStageFbos();
        if (hasShaderStageFbos) {
            Arrays.fill(lastShaderStageFbos, 0);
            hasShaderStageFbos = false;
        }
    }

    int packWaterEntityId() { return packWaterEntityId; }
    void setPackWaterEntityId(int id) {
        int next = Math.max(0, id);
        this.packWaterEntityId = next;
        gbufferBridge.setPackWaterEntityId(next);
    }
    int packLavaEntityId() { return packLavaEntityId; }
    void setPackLavaEntityId(int id) { this.packLavaEntityId = Math.max(0, id); }
    int blockMapEpoch() { return blockMapEpoch; }
    void setBlockMapEpoch(int epoch) { this.blockMapEpoch = epoch; }
    int packBlockRuleCount() { return packBlockRuleCount; }

    /**
     * Polls {@link HostAbi#QUERY_SHADER_PACK_META} (16 B) and updates cached water/lava entity IDs,
     * block-map epoch, and rule count. Returns {@code true} when a valid 16 B payload was read.
     */
    synchronized boolean pollShaderPackMeta() {
        NativeShaderBridge nsb = this.nativeShaderBridge;
        return pollShaderPackMetaLocked(nsb != null ? nsb.stateApplyCount() : Long.MIN_VALUE);
    }

    private boolean pollShaderPackMetaLocked(long applyCount) {
        if (shutdownDone || !backend.isBound()) {
            clearShaderPackMetaLocked();
            return false;
        }
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            ensureOffHeapAddressesBound();
        }
        long rc;
        synchronized (queryLock) {
            if (queryBuf.address() == 0L || queryBuf.byteSize() < HostAbi.SHADER_PACK_META_BYTES) {
                return false;
            }
            rc = backend.query(
                HostAbi.QUERY_SHADER_PACK_META, 0L, queryBuf.address(), HostAbi.SHADER_PACK_META_BYTES);
            if (rc == HostAbi.SHADER_PACK_META_BYTES) {
                backend.acquireFence();
                queryBuf.getBytes(0L, shaderPackMetaBytesScratch, 0, HostAbi.SHADER_PACK_META_BYTES);
            }
        }
        lastShaderPackMetaApplyCount = applyCount;
        if (rc <= 0L) {
            packWaterEntityId = 0;
            packLavaEntityId = 0;
            blockMapEpoch = 0;
            packBlockRuleCount = 0;
            gbufferBridge.setPackWaterEntityId(0);
            blockEntityLutQueried = false;
            blockEntityLutQueriedEpoch = 0;
            clearBlockEntityLutLocked();
            hasShaderPackMeta = true;
            return false;
        }
        if (rc != HostAbi.SHADER_PACK_META_BYTES) {
            diagRing.warn(
                "SHADER_PACK_META_BAD_LENGTH",
                "QUERY_SHADER_PACK_META returned " + rc + " bytes (expected "
                    + HostAbi.SHADER_PACK_META_BYTES + ")");
            clearShaderPackMetaLocked();
            lastShaderPackMetaApplyCount = applyCount;
            hasShaderPackMeta = true;
            return false;
        }
        int prevEpoch = this.blockMapEpoch;
        packWaterEntityId = Math.max(0, Xxh64.le32(shaderPackMetaBytesScratch, 0));
        packLavaEntityId = Math.max(0, Xxh64.le32(shaderPackMetaBytesScratch, 4));
        int nextEpoch = Xxh64.le32(shaderPackMetaBytesScratch, 8);
        blockMapEpoch = nextEpoch;
        int nextRules = Math.max(0, Xxh64.le32(shaderPackMetaBytesScratch, 12));
        packBlockRuleCount = nextRules;
        gbufferBridge.setPackWaterEntityId(packWaterEntityId);
        hasShaderPackMeta = true;
        boolean shouldQueryLut = !blockEntityLutQueried
            || nextEpoch != blockEntityLutQueriedEpoch
            || nextEpoch != prevEpoch
            || (!hasBlockEntityLut && nextRules > 0);
        if (shouldQueryLut) {
            pollBlockEntityLutLocked(nextEpoch);
        }
        return true;
    }

    private void pollBlockEntityLutLocked(int epoch) {
        if (shutdownDone || !backend.isBound()) {
            clearBlockEntityLutLocked();
            return;
        }
        int byteLen = 0;
        byte[] raw = null;
        boolean clearLut = false;
        boolean markQueried = false;
        String badLengthMsg = null;
        synchronized (queryLock) {
            long need = backend.query(HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT, 0L, 0L, 0L);
            if (need <= 0L) {
                markQueried = true;
                clearLut = true;
            } else if ((need & 1L) != 0L || need > MAX_BLOCK_ENTITY_LUT_BYTES) {
                badLengthMsg = "QUERY_SHADER_BLOCK_ENTITY_LUT returned invalid byte length " + need;
                markQueried = true;
                clearLut = true;
            } else {
                if (queryBuf.byteSize() < need) {
                    long cap = Math.max(4096L, queryBuf.byteSize());
                    while (cap < need && cap < MAX_BLOCK_ENTITY_LUT_BYTES) {
                        cap = Math.min(MAX_BLOCK_ENTITY_LUT_BYTES, cap * 2L);
                    }
                    if (cap < need) {
                        cap = need;
                    }
                    OffHeapRegion grown = backend.allocAligned(cap, HostAbi.ALIGNMENT);
                    if (grown != null) {
                        queryBuf = grown;
                    }
                }
                if (queryBuf == null || queryBuf.address() == 0L || queryBuf.byteSize() < need) {
                    blockEntityLutQueried = false;
                    return;
                }
                long got = backend.query(HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT, 0L, queryBuf.address(), need);
                if (got <= 0L) {
                    markQueried = true;
                    clearLut = true;
                } else if (got != need) {
                    badLengthMsg = "QUERY_SHADER_BLOCK_ENTITY_LUT returned " + got
                        + " bytes (expected " + need + ")";
                    clearLut = true;
                } else {
                    backend.acquireFence();
                    byteLen = (int) need;
                    raw = this.blockEntityLutBytesScratch;
                    if (raw == null || raw.length < byteLen) {
                        raw = new byte[byteLen];
                        this.blockEntityLutBytesScratch = raw;
                    }
                    queryBuf.getBytes(0L, raw, 0, byteLen);
                }
            }
        }
        if (badLengthMsg != null) {
            diagRing.warn("SHADER_BLOCK_ENTITY_LUT_BAD_LENGTH", badLengthMsg);
        }
        if (markQueried) {
            blockEntityLutQueried = true;
            blockEntityLutQueriedEpoch = epoch;
        }
        if (clearLut) {
            if (!markQueried) {
                blockEntityLutQueried = false;
            }
            clearBlockEntityLutLocked();
            return;
        }
        int count = byteLen >>> 1;
        short[] lut = this.blockEntityLutScratch;
        if (lut == null || lut.length != count) {
            lut = new short[count];
            this.blockEntityLutScratch = lut;
        }
        boolean anyNonZero = false;
        for (int i = 0; i < count; i++) {
            int lo = raw[i << 1] & 0xFF;
            int hi = raw[(i << 1) + 1] & 0xFF;
            short v = (short) ((hi << 8) | lo);
            lut[i] = v;
            if (v != 0) {
                anyNonZero = true;
            }
        }
        blockEntityLutQueried = true;
        blockEntityLutQueriedEpoch = epoch;
        if (!anyNonZero) {
            clearBlockEntityLutLocked();
            return;
        }
        boolean wasNonEmpty = this.hasBlockEntityLut;
        int prevPublishedEpoch = this.blockEntityLutEpoch;
        short[] prevSnap = this.cachedBlockEntityLut;
        boolean epochChanged = !wasNonEmpty || prevPublishedEpoch != epoch;
        boolean contentChanged = !wasNonEmpty || prevSnap == null || !Arrays.equals(prevSnap, lut);
        if (!epochChanged && !contentChanged) {
            return;
        }
        short[] snapshot = lut.clone();
        this.cachedBlockEntityLut = snapshot;
        this.blockEntityLutEpoch = epoch;
        this.hasBlockEntityLut = true;
        BlockEntityLutListener listener = this.blockEntityLutListener;
        if (listener != null) {
            notifyBlockEntityLutListener(listener, epoch, snapshot);
        }
        requestClientChunkRebuild();
    }

    private void clearBlockEntityLutLocked() {
        boolean wasNonEmpty = this.hasBlockEntityLut;
        this.hasBlockEntityLut = false;
        this.blockEntityLutEpoch = 0;
        this.cachedBlockEntityLut = null;
        if (!wasNonEmpty) {
            return;
        }
        BlockEntityLutListener listener = this.blockEntityLutListener;
        if (listener != null) {
            notifyBlockEntityLutListener(listener, 0, null);
        }
        requestClientChunkRebuild();
    }

    private void notifyBlockEntityLutListener(BlockEntityLutListener listener, int epoch, short[] lut) {
        try {
            listener.onBlockEntityLutChanged(epoch, lut);
        } catch (Throwable t) {
            rethrowIfVmError(t);
            diagRing.warn("BLOCK_ENTITY_LUT_LISTENER_FAIL", "Block entity LUT listener failed: " + t);
        }
    }

    private void clearShaderPackMetaLocked() {
        packWaterEntityId = 0;
        packLavaEntityId = 0;
        blockMapEpoch = 0;
        packBlockRuleCount = 0;
        gbufferBridge.setPackWaterEntityId(0);
        hasShaderPackMeta = false;
        lastShaderPackMetaApplyCount = Long.MIN_VALUE;
        blockEntityLutQueried = false;
        blockEntityLutQueriedEpoch = 0;
        clearBlockEntityLutLocked();
    }

    private void finishPendingShaderDisableIfNeeded() {
        synchronized (this) {
            if (!this.pendingShaderDisable) {
                return;
            }
            boolean rg = this.pendingShaderDisableResetGl;
            boolean cf = this.pendingShaderDisableClearFrame;
            this.pendingShaderDisable = false;
            this.pendingShaderDisableResetGl = false;
            this.pendingShaderDisableClearFrame = false;
            disableGbufferBridgeLocked(rg, cf);
        }
    }

    /**
     * Enters {@code stage} on {@link ShaderGbufferBridge}, or exits the active stage when
     * {@code stage == ShaderGbufferBridge.STAGE_NONE}. Dispatches {@link HostAbi#HOOK_WORLD_GBUFFER}
     * once per frame on the first G-buffer geometry stage when active and enabled. Fast no-op when disabled.
     */
    public void onShaderGbufferStage(int stage) {
        onShaderGbufferStage(stage, -2);
    }

    private void onShaderGbufferStage(int stage, int layerRenderStage) {
        if (shutdownDone || !gbufferBridge.isEnabled()) {
            syncGbufferInterceptActive();
            return;
        }
        try {
            if (stage == ShaderGbufferBridge.STAGE_NONE) {
                gbufferBridge.endStage();
            } else {
                syncShaderUniforms();
                // Dispatch HOOK_WORLD_GBUFFER before beginStage on the first non-shadow stage so
                // native first-bind clears and .Prepare passes run before any geometry draws.
                if (!worldGbufferDispatchedThisFrame
                    && stage >= ShaderGbufferBridge.STAGE_GBUFFERS_BASIC
                    && stage <= ShaderGbufferBridge.MAX_STAGE_ID
                    && (activeHooksMask & HostAbi.HOOK_WORLD_GBUFFER) != 0L) {
                    worldGbufferDispatchedThisFrame = true;
                    dispatch(HostAbi.HOOK_WORLD_GBUFFER);
                }
                // Unwind any active opaque stage and dispatch HOOK_WORLD_DEFERRED once per frame
                // before the first translucent water stage so deferred passes run prior to water.
                if (!worldDeferredDispatchedThisFrame
                    && !gbufferBridge.isInShadowPass()
                    && ShaderGbufferBridge.isTranslucentWaterStage(stage)
                    && (activeHooksMask & HostAbi.HOOK_WORLD_DEFERRED) != 0L) {
                    if (gbufferBridge.getCurrentStage() != ShaderGbufferBridge.STAGE_NONE) {
                        gbufferBridge.endStage();
                    }
                    worldDeferredDispatchedThisFrame = true;
                    dispatch(HostAbi.HOOK_WORLD_DEFERRED);
                }
                if (layerRenderStage >= -1) {
                    gbufferBridge.beginStage(stage, layerRenderStage);
                } else {
                    gbufferBridge.beginStage(stage);
                }
            }
        } finally {
            syncGbufferInterceptActive();
        }
    }

    /**
     * Populates {@link ShaderGbufferBridge#getUniforms()} from the latest {@link RenderFrameSync}
     * and {@code HostFrame} state, and pushes the {@code MSFU} packet via {@link NativeShaderBridge}
     * only when {@code gbufferProjection} has been populated with a non-zero, non-identity matrix.
     *
     * @return {@code true} when a new {@code MSFU} packet was transmitted to the native backend
     */
    public boolean syncShaderUniforms() {
        if (shutdownDone || !gbufferBridge.isEnabled()) {
            return false;
        }
        synchronized (this) {
            if (shutdownDone || !gbufferBridge.isEnabled()) {
                return false;
            }
            syncGbufferUniformsFromHostFrameLocked(0.0f);
            NativeShaderBridge nsb = this.nativeShaderBridge;
            ShaderGbufferBridge.ShaderFrameUniforms u = gbufferBridge.getUniforms();
            if (nsb != null && isPopulatedProjectionMatrix(u.gbufferProjection)) {
                if (this.explicitShaderFogRange) {
                    float savedStart = u.fogStart;
                    float savedEnd = u.fogEnd;
                    boolean pushed = nsb.pushUniforms(this);
                    if (Float.compare(u.fogStart, savedStart) != 0 || Float.compare(u.fogEnd, savedEnd) != 0) {
                        u.fogStart = savedStart;
                        u.fogEnd = savedEnd;
                        pushed = nsb.pushUniforms(gbufferBridge, backend) || pushed;
                    }
                    return pushed;
                }
                return nsb.pushUniforms(this);
            }
            return false;
        }
    }

    private void syncGbufferUniformsFromHostFrameLocked(float dtSec) {
        if (shutdownDone || !gbufferBridge.isEnabled()) {
            return;
        }
        ShaderGbufferBridge.ShaderFrameUniforms u = gbufferBridge.getUniforms();
        OffHeapRegion frame = this.hostFrame;
        boolean hasFrame = frame != null && frame.address() != 0L;

        renderFrameSync.copyModelView(shaderMvScratch, 0);
        if (hasFrame && (!isNonZeroFiniteMatrix(shaderMvScratch) || isIdentityMatrix(shaderMvScratch))) {
            readMat4FromHostFrame(frame, HostAbi.HF_GBUFFER_MV, shaderMatProbeScratch);
            if (isNonZeroFiniteMatrix(shaderMatProbeScratch) && !isIdentityMatrix(shaderMatProbeScratch)) {
                System.arraycopy(shaderMatProbeScratch, 0, shaderMvScratch, 0, 16);
            }
        }
        if (isNonZeroFiniteMatrix(shaderMvScratch) && !Arrays.equals(shaderMvScratch, u.gbufferModelView)) {
            u.setGbufferModelView(shaderMvScratch);
        }

        renderFrameSync.copyProjection(shaderProjScratch, 0);
        if (hasFrame && !isPopulatedProjectionMatrix(shaderProjScratch)) {
            readMat4FromHostFrame(frame, HostAbi.HF_GBUFFER_PROJ, shaderMatProbeScratch);
            if (isPopulatedProjectionMatrix(shaderMatProbeScratch)) {
                System.arraycopy(shaderMatProbeScratch, 0, shaderProjScratch, 0, 16);
            }
        }
        if (isNonZeroFiniteMatrix(shaderProjScratch) && !Arrays.equals(shaderProjScratch, u.gbufferProjection)) {
            u.setGbufferProjection(shaderProjScratch);
        }

        double cx = renderFrameSync.getCamX();
        double cy = renderFrameSync.getCamY();
        double cz = renderFrameSync.getCamZ();
        if (hasFrame && cx == 0.0d && cy == 0.0d && cz == 0.0d) {
            double hx = frame.getDouble(HostAbi.HF_CAM_POS);
            double hy = frame.getDouble(HostAbi.HF_CAM_POS + 8L);
            double hz = frame.getDouble(HostAbi.HF_CAM_POS + 16L);
            if (Double.isFinite(hx) && Double.isFinite(hy) && Double.isFinite(hz)
                && (hx != 0.0d || hy != 0.0d || hz != 0.0d)) {
                cx = hx;
                cy = hy;
                cz = hz;
            }
        }
        u.setCameraPosition(cx, cy, cz);

        int vw = hasFrame ? frame.getInt(HostAbi.HF_FB_WIDTH) : 0;
        int vh = hasFrame ? frame.getInt(HostAbi.HF_FB_HEIGHT) : 0;
        if (vw <= 0 || vh <= 0) {
            InputDpiNormalizer.Viewport vp = inputNormalizer.getCurrentViewport();
            if (vp != null && vp.fbWidth > 0 && vp.fbHeight > 0) {
                vw = vp.fbWidth;
                vh = vp.fbHeight;
            }
        }
        if (vw > 0 && vh > 0) {
            gbufferBridge.setViewportSize(vw, vh);
            u.setViewport((float) vw, (float) vh);
        }

        float near = renderFrameSync.getDepthNear();
        if (Float.isFinite(near) && near > 0.0f) {
            u.near = near;
        }
        float far = renderFrameSync.getDepthFar();
        if (hasFrame) {
            float hfDf = frame.getFloat(HostAbi.HF_DEPTH_FAR);
            if (Float.isFinite(hfDf) && hfDf > u.near && hfDf <= 1_000_000.0f
                && far == RenderFrameSync.DEFAULT_DEPTH_FAR && hfDf != far) {
                far = hfDf;
            }
        }
        float rdBlocks = renderFrameSync.getRenderDistanceBlocks();
        if (rdBlocks <= 0.0f && hasFrame) {
            rdBlocks = frame.getFloat(HostAbi.HF_RENDER_DISTANCE);
        }
        if (Float.isFinite(rdBlocks) && rdBlocks > u.near && rdBlocks <= 4096.0f) {
            far = rdBlocks;
        }
        if (Float.isFinite(far) && far > u.near) {
            u.far = far;
            if (!this.explicitShaderFogRange) {
                u.fogEnd = far;
                u.fogStart = far * 0.75f;
            }
        }

        if (hasFrame) {
            long ticks = frame.getLong(HostAbi.HF_WORLD_TIME_TICKS);
            long dayRem = ((ticks % 24000L) + 24000L) % 24000L;
            u.worldTime = (int) dayRem;
            long dayNum = ticks >= 0L ? (ticks / 24000L) : 0L;
            u.worldDay = (int) (dayNum % 2_147_483_647L);
            u.moonPhase = (int) (((dayNum % 8L) + 8L) % 8L);

            float sunRad = frame.getFloat(HostAbi.HF_SUN_ANGLE_RAD);
            float sunAngle;
            if (Float.isFinite(sunRad) && Math.abs(sunRad) > 1.0e-5f) {
                double frac = ((double) sunRad / (Math.PI * 2.0d)) + 0.25d;
                sunAngle = (float) (frac - Math.floor(frac));
            } else {
                sunAngle = (float) ((double) dayRem / 24000.0d);
            }
            u.computeCelestialPositions(sunAngle, 0.0f);

            long frameIdx = frame.getLong(HostAbi.HF_FRAME_INDEX);
            if (frameIdx > 0L) {
                u.frameCounter = (int) (frameIdx % 2_147_483_647L);
            }
            long vns = frame.getLong(HostAbi.HF_VIRTUAL_TIME_NS);
            long tns = vns > 0L ? vns : ((dtSec <= 0.0f && u.frameTimeCounter == 0.0f) ? frame.getLong(HostAbi.HF_WALL_TIME_NS) : 0L);
            if (tns > 0L) {
                double secs = (double) tns * 1.0e-9d;
                double wrapped = secs - Math.floor(secs / 3600.0d) * 3600.0d;
                u.frameTimeCounter = (float) wrapped;
            }

            float rawRain = frame.getFloat(HostAbi.HF_RAIN_STRENGTH);
            float rain = Float.isFinite(rawRain) ? Math.max(0.0f, Math.min(1.0f, rawRain)) : 0.0f;
            u.rainStrength = rain;
            if (!u.hasCommittedFrame() && dtSec <= 0.0f) {
                u.wetness = rain;
            }

            float rawNv = frame.getFloat(HostAbi.HF_NIGHT_VISION);
            u.nightVision = Float.isFinite(rawNv) ? Math.max(0.0f, Math.min(1.0f, rawNv)) : 0.0f;

            int eyeWater = frame.getInt(HostAbi.HF_EYE_IN_WATER);
            u.isEyeInWater = Math.max(0, eyeWater);

            int blk = Math.max(0, Math.min(240, frame.getInt(HostAbi.HF_EYE_BLOCK_LIGHT)));
            int sky = Math.max(0, Math.min(240, frame.getInt(HostAbi.HF_EYE_SKY_LIGHT)));
            u.eyeBrightness[0] = blk;
            u.eyeBrightness[1] = sky;
            if (!u.hasCommittedFrame() && dtSec <= 0.0f) {
                u.eyeBrightnessSmooth[0] = blk;
                u.eyeBrightnessSmooth[1] = sky;
            }

            u.dimensionId = frame.getInt(HostAbi.HF_DIMENSION_ID);
            float heldLight = frame.getFloat(HostAbi.HF_HELD_LIGHT);
            if (Float.isFinite(heldLight) && heldLight >= 0.0f) {
                u.heldBlockLightValue = Math.min(15, Math.round(heldLight <= 1.0f ? heldLight * 15.0f : heldLight));
            }
        }
    }

    /** Returns {@code true} when {@code m} is 16 finite floats that are neither all-zero nor identity. */
    static boolean isPopulatedProjectionMatrix(float[] m) {
        return isNonZeroFiniteMatrix(m) && !isIdentityMatrix(m);
    }

    private static boolean isNonZeroFiniteMatrix(float[] m) {
        if (m == null || m.length < 16) {
            return false;
        }
        boolean anyNonZero = false;
        for (int i = 0; i < 16; i++) {
            float v = m[i];
            if (!Float.isFinite(v)) {
                return false;
            }
            if (v != 0.0f) {
                anyNonZero = true;
            }
        }
        return anyNonZero;
    }

    private static boolean isIdentityMatrix(float[] m) {
        for (int i = 0; i < 16; i++) {
            float expected = (i % 5 == 0) ? 1.0f : 0.0f;
            if (Math.abs(m[i] - expected) > 1.0e-6f) {
                return false;
            }
        }
        return true;
    }

    private static void readMat4FromHostFrame(OffHeapRegion frame, long off, float[] dst) {
        for (int i = 0; i < 16; i++) {
            dst[i] = frame.getFloat(off + (long) i * 4L);
        }
    }

    /** Delegates a patched {@code glUseProgram} call to {@link ShaderGbufferBridge#interceptUseProgram(int)}. */
    public int onGlUseProgram(int program) {
        if (shutdownDone) {
            return program;
        }
        return gbufferBridge.interceptUseProgram(program);
    }

    /** Delegates a patched {@code glBindFramebuffer} call to {@link ShaderGbufferBridge#interceptBindFramebuffer(int, int)}. */
    public int onGlBindFramebuffer(int target, int fbo) {
        if (shutdownDone) {
            return fbo;
        }
        return gbufferBridge.interceptBindFramebuffer(target, fbo);
    }

    /** Syncs {@code MarrowBridge.gbufferInterceptActive} strictly to active in-stage/shadow state. */
    void syncGbufferInterceptActive() {
        boolean active = bridgeInstalled
            && !shutdownDone
            && !pendingShaderDisable
            && gbufferBridge.isEnabled()
            && gbufferBridge.isInterceptActive();
        BridgeAdapter.setGbufferInterceptActive(active);
    }

    interface ShadowPass121Hook {
        void onBeforeTerrainDraw(
            Object levelRenderer,
            Object renderType,
            double camX,
            double camY,
            double camZ,
            Object modelView,
            Object projection
        );
    }

    int gbufferShadowFbo() {
        return gbufferShadowFbo;
    }

    void setShaderDisableListener(Runnable listener) {
        this.shaderDisableListener = listener;
    }

    void setShadowPass121Hook(ShadowPass121Hook hook) {
        this.shadowPass121Hook = hook;
    }

    /** Listener notified when the decoded {@code u16} {@code mc_Entity} block-state LUT changes or clears. */
    interface BlockEntityLutListener {
        void onBlockEntityLutChanged(int epoch, short[] lut);
    }

    void setBlockEntityLutListener(BlockEntityLutListener listener) {
        int epoch = 0;
        short[] snapshot = null;
        synchronized (this) {
            this.blockEntityLutListener = listener;
            if (!shutdownDone && listener != null && this.hasBlockEntityLut
                    && this.cachedBlockEntityLut != null && this.cachedBlockEntityLut.length > 0) {
                epoch = this.blockEntityLutEpoch;
                snapshot = this.cachedBlockEntityLut;
            }
        }
        if (listener != null && snapshot != null) {
            notifyBlockEntityLutListener(listener, epoch, snapshot);
        }
    }

    boolean hasBlockEntityLut() { return this.hasBlockEntityLut; }
    int blockEntityLutEpoch() { return this.blockEntityLutEpoch; }
    short[] blockEntityLutSnapshot() {
        short[] snap = this.cachedBlockEntityLut;
        return snap != null ? snap.clone() : null;
    }

    void setGbufferGlCallbacksForTest(ShaderGbufferBridge.GlCallbacks callbacks) {
        gbufferGl.setDelegateForTest(callbacks);
    }

    void setLastHudPollNanosForTest(long nanos) {
        this.lastHudPollNanos = nanos;
    }

    private void disableGbufferBridgeLocked(boolean resetGl, boolean clearFrame) {
        if (gbufferBridge.isInFrame()) {
            Thread rtThread = this.shaderRenderThread;
            if (rtThread != null && rtThread != Thread.currentThread()) {
                this.pendingShaderDisable = true;
                this.pendingShaderDisableResetGl = this.pendingShaderDisableResetGl || resetGl;
                this.pendingShaderDisableClearFrame = this.pendingShaderDisableClearFrame || clearFrame;
                BridgeAdapter.setSuppressVanillaClouds(false);
                clearOldLightingOwnership();
                syncGbufferBridgeListener(false);
                if (!this.syncingNativeShaderState) {
                    invalidateNativeShaderDeduplication();
                }
                return;
            }
            try {
                gbufferBridge.endFrame();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diagRing.warn("SHADER_END_FRAME_FAIL", "endFrame before disable threw: " + t);
            }
        }
        this.pendingShaderDisable = false;
        this.pendingShaderDisableResetGl = false;
        this.pendingShaderDisableClearFrame = false;
        this.worldGbufferDispatchedThisFrame = false;
        this.worldDeferredDispatchedThisFrame = false;
        this.explicitShaderFogRange = false;
        this.shaderRenderThread = null;
        gbufferBridge.setEnabled(false);
        gbufferBridge.clearStagePrograms();
        clearShaderStageFbosLocked();
        clearShaderPackMetaLocked();
        gbufferBridge.releaseGlResources();
        gbufferBridge.setDepthtex1Texture(0);
        gbufferBridge.configureFramebuffers(0, 0, 0, ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION);
        gbufferShadowFbo = 0;
        gbufferMainColorTex = 0;
        gbufferMainDepthTex = 0;
        gbufferDepthTex1 = 0;
        if (resetGl) {
            gbufferGl.reset();
        }
        if (clearFrame && hostFrame != null && hostFrame.address() != 0L) {
            hostFrame.putInt(HostAbi.HF_GBUFFER_FBO, 0);
            hostFrame.putInt(HostAbi.HF_SHADOW_FBO, 0);
            hostFrame.putInt(HostAbi.HF_DEPTHTEX1, 0);
        }
        BridgeAdapter.setSuppressVanillaClouds(false);
        clearOldLightingOwnership();
        syncGbufferBridgeListener(false);
        if (!this.syncingNativeShaderState) {
            invalidateNativeShaderDeduplication();
        }
        Runnable disableListener = this.shaderDisableListener;
        if (disableListener != null) {
            try {
                disableListener.run();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diagRing.warn("SHADER_DISABLE_LISTENER_FAIL", "Shader disable listener threw: " + t);
            }
        }
        if (shutdownDone) {
            this.shaderDisableListener = null;
        }
    }

    private void syncGbufferBridgeListener(boolean enabled) {
        Object adapter = this.bridgeAdapter;
        if (bridgeInstalled && adapter instanceof BridgeAdapter) {
            ((BridgeAdapter) adapter).setGbufferEnabled(enabled);
        }
    }

    /** Serializes a compact RFC 8259 JSON snapshot of this runtime's state. */
    public String toStatusJson() {
        StringBuilder sb = new StringBuilder(384);
        sb.append("{\"ok\":true")
            .append(",\"abiVersion\":").append(HostAbi.ABI_VERSION)
            .append(",\"abiSchemaHash\":\"0x").append(Long.toHexString(HostAbi.ABI_SCHEMA_HASH)).append('"')
            .append(",\"javaFeature\":").append(NativeBackend.javaFeatureVersion())
            .append(",\"backend\":");
        HostDiagRing.appendJsonString(sb, backend.backendName());
        sb.append(",\"bound\":").append(backend.isBound())
            .append(",\"initialized\":").append(initialized)
            .append(",\"mcVersion\":").append(mcVersion)
            .append(",\"headless\":").append(headless)
            .append(",\"agent\":").append(agentEnabled)
            .append(",\"server\":").append(dedicatedServer)
            .append(",\"frameBytes\":").append(hostFrame.byteSize())
            .append(",\"mountedClots\":").append(mountedClotCount)
            .append(",\"discoveredClots\":").append(discoveredClotCount)
            .append(",\"mappingEntries\":").append(symbolTable.entryCount())
            .append(",\"identityMappings\":").append(symbolTable.isIdentityMode())
            .append(",\"mcptEntries\":").append(patchTable.size())
            .append(",\"itemDefs\":").append(itemDefs.length)
            .append(",\"shapeEntries\":").append(shapeReader.entryCount())
            .append(",\"diagSize\":").append(diagRing.size())
            .append(",\"activeHooksMask\":\"0x").append(Long.toHexString(activeHooksMask)).append('"')
            .append('}');
        return sb.toString();
    }

    private static boolean isKnownCommandOpcode(int opcode) {
        return opcode >= HostAbi.CMD_SET_BLOCK && opcode <= HostAbi.CMD_CHUNK_FORCE;
    }

    /** Encodes one 8-byte {@code CmdHeader} followed by its raw payload bytes for {@link DualSpscRing}. */
    public static byte[] encodeCommandRecord(int opcode, int flags, byte[] payload, int off, int len) {
        if (len < 0) {
            throw new IllegalArgumentException("Negative payload length: " + len);
        }
        if (len > 0 && (payload == null || off < 0 || off > payload.length - len)) {
            throw new IndexOutOfBoundsException("Invalid payload slice: off=" + off + " len=" + len);
        }
        byte[] out = new byte[(int) HostAbi.CMD_HEADER_BYTES + len];
        putU16Le(out, 0, opcode);
        putU16Le(out, 2, flags);
        Xxh64.putLe32(out, 4, len);
        if (len > 0) {
            System.arraycopy(payload, off, out, (int) HostAbi.CMD_HEADER_BYTES, len);
        }
        return out;
    }

    /** Encodes one 24-byte header + {@code slots.length * 40}-byte {@link HostAbi#CMD_PORT_MIRROR_SYNC} payload. */
    public static byte[] encodePortMirrorSyncPayload(
        int dim, int face, int kind, long pos64, long generation, PortMirrorContainer.Slot[] slots
    ) {
        int count = slots == null ? 0 : slots.length;
        byte[] out = new byte[CMD_PORT_MIRROR_HEADER_BYTES + count * PortMirrorContainer.PORT_SLOT_LE_BYTES];
        Xxh64.putLe32(out, 0, dim);
        out[4] = (byte) face;
        out[5] = (byte) kind;
        putU16Le(out, 6, count);
        putLe64(out, 8, pos64);
        putLe64(out, 16, generation);
        for (int i = 0; i < count; i++) {
            PortMirrorContainer.Slot s = slots[i] != null ? slots[i] : PortMirrorContainer.Slot.EMPTY;
            s.encodeLe(out, CMD_PORT_MIRROR_HEADER_BYTES + i * PortMirrorContainer.PORT_SLOT_LE_BYTES);
        }
        return out;
    }

    /** Encodes one 16-byte {@link HostAbi#CMD_OPEN_SCREEN} payload: player:u16, screen:u16, dim:i32, pos64:u64. */
    public static byte[] encodeOpenScreenPayload(int player, int screenId, int dim, long pos64) {
        byte[] out = new byte[CMD_OPEN_SCREEN_BYTES];
        putU16Le(out, 0, player);
        putU16Le(out, 2, screenId);
        Xxh64.putLe32(out, 4, dim);
        putLe64(out, 8, pos64);
        return out;
    }

    /** Encodes one 16-byte header + canonical component bytes for {@link HostAbi#CMD_COMPONENT_INTERN}. */
    public static byte[] encodeComponentInternPayload(int metaId, int codecFlags, byte[] canonical) {
        int len = canonical == null ? 0 : canonical.length;
        byte[] out = new byte[CMD_COMPONENT_INTERN_HEADER_BYTES + len];
        Xxh64.putLe32(out, 0, metaId);
        Xxh64.putLe32(out, 4, codecFlags);
        long hash = len == 0 ? Xxh64.hash(new byte[0], 0L) : Xxh64.hash(canonical, 0L);
        putLe64(out, 8, hash);
        if (len > 0) {
            System.arraycopy(canonical, 0, out, CMD_COMPONENT_INTERN_HEADER_BYTES, len);
        }
        return out;
    }

    /** Encodes one structured diagnostic record for {@code rings.diag}. */
    public static byte[] encodeNativeDiagRecord(HostDiagRing.Severity severity, int modSlot, String code, String message) {
        byte[] codeBytes = (code == null ? "" : code).getBytes(StandardCharsets.UTF_8);
        byte[] msgBytes = (message == null ? "" : message).getBytes(StandardCharsets.UTF_8);
        int cLen = Math.min(codeBytes.length, 0xFFFF);
        int mLen = Math.min(msgBytes.length, 0xFFFF);
        byte[] out = new byte[NATIVE_DIAG_HEADER_BYTES + cLen + mLen];
        out[0] = (byte) (severity == null ? 0 : severity.level());
        out[1] = 0;
        putU16Le(out, 2, modSlot);
        putU16Le(out, 4, cLen);
        putU16Le(out, 6, mLen);
        System.arraycopy(codeBytes, 0, out, NATIVE_DIAG_HEADER_BYTES, cLen);
        System.arraycopy(msgBytes, 0, out, NATIVE_DIAG_HEADER_BYTES + cLen, mLen);
        return out;
    }

    /** Encodes one 16-byte {@code EventRecord} into {@code dst[off .. off + 16)}. */
    public static void encodeEventRecord(byte[] dst, int off, int kind, int mods, int a, int b, int c) {
        putU16Le(dst, off, kind);
        putU16Le(dst, off + 2, mods);
        Xxh64.putLe32(dst, off + 4, a);
        Xxh64.putLe32(dst, off + 8, b);
        Xxh64.putLe32(dst, off + 12, c);
    }

    static int readU16Le(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    static void putU16Le(byte[] d, int i, int v) {
        d[i] = (byte) v;
        d[i + 1] = (byte) (v >>> 8);
    }

    static void putLe64(byte[] d, int i, long v) {
        Xxh64.putLe32(d, i, (int) v);
        Xxh64.putLe32(d, i + 4, (int) (v >>> 32));
    }

    // Accessors for all owned components and state.
    public NativeBackend backend() { return backend; }
    public Path gameDir() { return gameDir; }

    /** Returns the {@code t=0} microsecond phase profiler anchored at agent {@code premain}. */
    public WorldLoadAccel.PhaseTracker worldLoadPhases() { return worldLoadPhases; }

    /** Returns the continuous frame-1 spike counter tracker (reset only on world load). */
    public WorldLoadAccel.FrameSpikeTracker frameSpikeTracker() { return frameSpikeTracker; }
    public Path worldDir() { return worldDir; }
    public int mcVersion() { return mcVersion; }
    public boolean isHeadless() { return headless; }
    public boolean isAgentEnabled() { return agentEnabled; }
    public boolean isDedicatedServer() { return dedicatedServer; }
    public boolean isInitialized() { return initialized; }
    public boolean isShutdown() { return shutdownDone; }
    public boolean isHudActive() { return hudActive; }
    public long lastHudPollNanos() { return lastHudPollNanos; }
    public boolean isContentLoaded() { return contentLoaded; }
    public boolean hasContentDefs() { return hasContentDefs; }
    public int clientDimension() { return clientDimensionId; }
    public int serverDimension() { return serverDimensionId; }
    public boolean isBridgeInstalled() { return bridgeInstalled; }
    public long activeHooksMask() { return activeHooksMask; }

    /** Returns {@code true} when native terrain MDI draw dispatch ({@link HostAbi#HOOK_VESSEL_TERRAIN_DRAW}) is active. */
    boolean isVesselTerrainDrawActive() {
        return (activeHooksMask & HostAbi.HOOK_VESSEL_TERRAIN_DRAW) != 0L;
    }

    /** Keeps host-side G-buffer/deferred frame flags aligned when native shaded MDI draws a terrain layer. */
    void markShadedTerrainPassDispatched(int passBit) {
        if (shutdownDone || !gbufferBridge.isEnabled()) {
            return;
        }
        if (gbufferBridge.getCurrentStage() != ShaderGbufferBridge.STAGE_NONE && !gbufferBridge.isInShadowPass()) {
            gbufferBridge.endStage();
        }
        if (!gbufferBridge.isInShadowPass()) {
            worldGbufferDispatchedThisFrame = true;
            if ((passBit & HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT) != 0) {
                worldDeferredDispatchedThisFrame = true;
            }
        }
        syncGbufferInterceptActive();
    }

    /**
     * Returns {@code true} only when native terrain dispatch requested cancellation and reported
     * at least one matching pass bit in {@link HostAbi#HF_TERRAIN_DRAW_PASS_MASK}.
     * Always fails open ({@code false}) otherwise so vanilla terrain cannot disappear.
     */
    static boolean didTerrainPassDraw(OffHeapRegion frame, int outFlags, int passBit) {
        if (passBit == 0
            || (outFlags & HostAbi.OUT_CANCEL_EVENT) == 0
            || frame == null
            || frame.byteSize() < HostAbi.HF_TERRAIN_DRAW_PASS_MASK + 4L) {
            return false;
        }
        return (frame.getInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK) & passBit) != 0;
    }

    /**
     * Encodes live linear terrain fog into {@code BloodUbo.extra[22..23]} ({@code 0xCE0..0xCFF})
     * matching {@code rt_decode_terrain_fog_params}. Writes {@code fog_valid = 0} (clearing all
     * fields) when {@code valid} is {@code false} or any float argument is non-finite.
     */
    static void writeTerrainFogParams(
        OffHeapRegion frame,
        float r,
        float g,
        float b,
        float a,
        float start,
        float end,
        int shape,
        boolean valid
    ) {
        long colOff = HostAbi.HF_UBO + UBO_EXTRA_TERRAIN_FOG_COLOR;
        long rngOff = HostAbi.HF_UBO + UBO_EXTRA_TERRAIN_FOG_RANGE;
        if (frame == null || frame.byteSize() < rngOff + 16L) {
            return;
        }
        boolean ok = valid
            && Float.isFinite(r)
            && Float.isFinite(g)
            && Float.isFinite(b)
            && Float.isFinite(a)
            && Float.isFinite(start)
            && Float.isFinite(end);
        if (!ok) {
            frame.putFloat(colOff, 0.0f);
            frame.putFloat(colOff + 4L, 0.0f);
            frame.putFloat(colOff + 8L, 0.0f);
            frame.putFloat(colOff + 12L, 0.0f);
            frame.putFloat(rngOff, 0.0f);
            frame.putFloat(rngOff + 4L, 0.0f);
            frame.putInt(rngOff + 8L, TERRAIN_FOG_SHAPE_SPHERICAL);
            frame.putInt(rngOff + 12L, 0);
            return;
        }
        frame.putFloat(colOff, Math.max(0.0f, Math.min(1.0f, r)));
        frame.putFloat(colOff + 4L, Math.max(0.0f, Math.min(1.0f, g)));
        frame.putFloat(colOff + 8L, Math.max(0.0f, Math.min(1.0f, b)));
        frame.putFloat(colOff + 12L, Math.max(0.0f, Math.min(1.0f, a)));
        frame.putFloat(rngOff, start);
        frame.putFloat(rngOff + 4L, end);
        frame.putInt(rngOff + 8L, shape == TERRAIN_FOG_SHAPE_CYLINDRICAL
            ? TERRAIN_FOG_SHAPE_CYLINDRICAL : TERRAIN_FOG_SHAPE_SPHERICAL);
        frame.putInt(rngOff + 12L, 1);
    }
    public int lastOutFlags() { return lastOutFlags; }

    /**
     * Returns whether the most recent authoritative {@link HostAbi#EV_BLOCK_BREAK} dispatch set
     * {@link HostAbi#OUT_SUPPRESS_VANILLA_DROPS}, and atomically clears the latched flag.
     */
    public boolean consumeLastBlockBreakSuppressVanillaDrops() {
        return lastBlockBreakSuppressVanillaDrops.getAndSet(false);
    }

    /**
     * Pushes a thread-local scoped block-destroy drop-suppression guard for {@code (level, pos64)}.
     * Always pair with {@link #exitPlayerDestroyScope()} on every return path.
     */
    public void enterPlayerDestroyScope(Object level, long pos64, boolean suppressVanillaDrops) {
        DestroyDropGuard g = destroyDropGuard.get();
        if (g.depth < DestroyDropGuard.MAX_DEPTH) {
            int i = g.depth++;
            g.levels[i] = level;
            g.pos64s[i] = pos64;
            g.suppress[i] = level != null && suppressVanillaDrops;
        } else {
            g.overflowDepth++;
        }
    }

    /**
     * Returns {@code true} and consumes the suppression flag (one-shot) when the innermost active
     * player-destroy scope on the current thread matches {@code (level, pos64)} and requested
     * {@link HostAbi#OUT_SUPPRESS_VANILLA_DROPS}.
     */
    public boolean shouldSuppressPlayerDestroyDrops(Object level, long pos64) {
        if (level == null) {
            return false;
        }
        DestroyDropGuard g = destroyDropGuard.get();
        for (int i = g.depth - 1; i >= 0; i--) {
            if (g.levels[i] == level && g.pos64s[i] == pos64) {
                if (g.suppress[i]) {
                    g.suppress[i] = false;
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    /** Pops the innermost scoped block-destroy guard on the current thread (no-op if empty). */
    public void exitPlayerDestroyScope() {
        DestroyDropGuard g = destroyDropGuard.get();
        if (g.overflowDepth > 0) {
            g.overflowDepth--;
        } else if (g.depth > 0) {
            int i = --g.depth;
            g.levels[i] = null;
            g.suppress[i] = false;
        }
    }

    /** Clears all scoped block-destroy guards on the current thread at a tick or world boundary. */
    public void resetPlayerDestroyScopesOnTick() {
        DestroyDropGuard g = destroyDropGuard.get();
        if (g.depth > 0) {
            Arrays.fill(g.levels, 0, g.depth, null);
            Arrays.fill(g.suppress, 0, g.depth, false);
            g.depth = 0;
        }
        g.overflowDepth = 0;
    }
    public long clientTickCount() { return clientTickCount; }
    public long serverTickCount() { return serverTickCount; }
    public long frameCount() { return frameCount; }
    public int mountedClotCount() { return mountedClotCount; }
    public int discoveredClotCount() { return discoveredClotCount; }
    public OffHeapRegion hostFrame() { return hostFrame; }
    public DualSpscRing.DualDomainRings rings() { return rings; }
    public HostDiagRing diagnostics() { return diagRing; }
    public SymbolTable symbolTable() { return symbolTable; }
    public McptPatchReader.PatchTable patchTable() { return patchTable; }
    public TransformCache transformCache() { return transformCache; }
    public WorldEventGate worldEventGate() { return worldEventGate; }
    public ComponentInternBridge componentBridge() { return componentBridge; }
    public PlayerInvSync playerInvSync() { return playerInvSync; }
    public Msh2ShapeReader shapeReader() { return shapeReader; }
    public ItemDef88[] itemDefs() { return itemDefs.clone(); }
    public PortMirrorContainer.Store portStore() { return portStore; }
    public WorldIdMap17 worldIdMap17() { return worldIdMap17; }
    public InputDpiNormalizer inputNormalizer() { return inputNormalizer; }
    public RenderFrameSync renderFrameSync() { return renderFrameSync; }
    public ShaderGbufferBridge gbufferBridge() { return gbufferBridge; }
    public ShaderGbufferBridge shaderGbufferBridge() { return gbufferBridge; }

    /**
     * Installs or clears the raw-stack {@link ComponentInternBridge.StackSerializer} attached to
     * the runtime's lazily constructed {@link #portBusBridge()}. Changing the serializer retires
     * any cached bridge instance so subsequent calls re-bind with the new serializer instead of
     * keeping a {@code null} serializer (which refuses non-empty {@code meta_id} writes
     * fail-closed).
     *
     * <p>Version-specific Minecraft adapters currently construct their own
     * {@link VanillaPortBusBridge} instances directly with adapter-supplied serializers; this
     * setter supplies the runtime-level lazy bridge returned by {@link #portBusBridge()}.
     */
    public void setPortBusStackSerializer(ComponentInternBridge.StackSerializer<Object> serializer) {
        VanillaPortBusBridge retired = null;
        synchronized (portBusLock) {
            if (this.portBusStackSerializer == serializer) {
                return;
            }
            this.portBusStackSerializer = serializer;
            if (this.portBusBridge != null && this.portBusBoundSerializer != serializer) {
                retired = this.portBusBridge;
                this.portBusBridge = null;
                this.portBusBoundSymbols = null;
                this.portBusBoundLoader = null;
                this.portBusBoundSerializer = null;
            }
        }
        if (retired != null) {
            retired.clearTracked();
        }
    }

    /** Returns the raw-stack serializer installed for {@link #portBusBridge()}, or {@code null} when unset. */
    public ComponentInternBridge.StackSerializer<Object> portBusStackSerializer() {
        return this.portBusStackSerializer;
    }

    /**
     * Returns the runtime's reflectively bound {@link VanillaPortBusBridge}, lazily constructed and
     * re-bound whenever the active {@link SymbolTable}, client {@link ClassLoader}, or installed
     * {@link #setPortBusStackSerializer(ComponentInternBridge.StackSerializer) stack serializer}
     * changes. When no serializer has been installed, {@code VanillaPortBusBridge} runs with
     * {@code null} and rejects non-empty {@code meta_id} inserts fail-closed.
     */
    public VanillaPortBusBridge portBusBridge() {
        SymbolTable syms = this.symbolTable;
        ClassLoader cl = resolveClientClassLoader(this.lastClientInstance);
        ComponentInternBridge.StackSerializer<Object> ser = this.portBusStackSerializer;
        VanillaPortBusBridge existing = this.portBusBridge;
        if (existing != null
            && this.portBusBoundSymbols == syms
            && this.portBusBoundLoader == cl
            && this.portBusBoundSerializer == ser) {
            return existing;
        }
        VanillaPortBusBridge retired;
        VanillaPortBusBridge created;
        synchronized (portBusLock) {
            syms = this.symbolTable;
            cl = resolveClientClassLoader(this.lastClientInstance);
            ser = this.portBusStackSerializer;
            existing = this.portBusBridge;
            if (existing != null
                && this.portBusBoundSymbols == syms
                && this.portBusBoundLoader == cl
                && this.portBusBoundSerializer == ser) {
                return existing;
            }
            retired = existing;
            created = VanillaPortBusBridge.createReflective(
                mcVersion, syms, cl, null, componentBridge, ser, diagRing
            );
            this.portBusBoundSymbols = syms;
            this.portBusBoundLoader = cl;
            this.portBusBoundSerializer = ser;
            this.portBusBridge = created;
        }
        if (retired != null) {
            retired.clearTracked();
        }
        return created;
    }

    /**
     * Returns the off-heap {@code MCD1} component delta ring region ({@link DualSpscRing} with
     * {@value #COMPONENT_DELTA_RING_CAPACITY} bytes of circular data capacity), lazily allocating
     * it, or {@code null} after shutdown.
     */
    public OffHeapRegion componentDeltaRing() {
        DualSpscRing ring = ensureComponentDeltaRing();
        if (ring != null && initialized && backend.isBound()) {
            publishComponentDeltaRingIfNeeded();
        }
        return ring != null ? ring.region() : null;
    }

    /** Returns the current native address of the {@code MCD1} component delta ring, or {@code 0L} when unallocated or unpinned. */
    public long componentDeltaRingAddress() {
        DualSpscRing ring = this.componentDeltaRing;
        return ring != null ? ring.address() : 0L;
    }

    OffHeapRegion componentDeltaRingIfAllocated() {
        DualSpscRing ring = this.componentDeltaRing;
        return ring != null ? ring.region() : null;
    }

    DualSpscRing componentDeltaSpscRing() {
        return this.componentDeltaRing;
    }

    private DualSpscRing ensureComponentDeltaRing() {
        if (shutdownDone) {
            return null;
        }
        if (offHeapAddressesReady || offHeapRebindFailed) {
            DualSpscRing existing = this.componentDeltaRing;
            if (existing != null) {
                return existing;
            }
            synchronized (componentDeltaLock) {
                return ensureComponentDeltaRingLocked();
            }
        }
        synchronized (ringRebindLock) {
            synchronized (componentDeltaLock) {
                return ensureComponentDeltaRingLocked();
            }
        }
    }

    private DualSpscRing ensureComponentDeltaRingLocked() {
        if (shutdownDone) {
            return null;
        }
        DualSpscRing existing = this.componentDeltaRing;
        if (existing != null) {
            return existing;
        }
        DualSpscRing created = allocateComponentDeltaRing();
        if (created != null) {
            this.componentDeltaRing = created;
            this.componentDeltaPublishPending = true;
        }
        return created;
    }

    private DualSpscRing allocateComponentDeltaRing() {
        long total = DualSpscRing.totalBytesForCapacity(COMPONENT_DELTA_RING_CAPACITY);
        OffHeapRegion region = backend.allocAligned(total, HostAbi.ALIGNMENT);
        if (region == null || region.byteSize() < total) {
            diagRing.warn("COMPONENT_DELTA_ALLOC_FAIL", "Failed allocating MCD1 delta ring bytes=" + total);
            return null;
        }
        return DualSpscRing.initialize(region, COMPONENT_DELTA_RING_CAPACITY);
    }

    private boolean enqueueComponentDelta(int metaId, byte[] frame, int offset, int length) {
        if (shutdownDone
            || frame == null
            || length < ComponentInternBridge.DELTA_HEADER_BYTES
            || offset < 0
            || offset > frame.length - length) {
            return false;
        }
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                return enqueueComponentDeltaLocked(metaId, frame, offset, length);
            }
        }
        return enqueueComponentDeltaLocked(metaId, frame, offset, length);
    }

    private boolean enqueueComponentDeltaLocked(int metaId, byte[] frame, int offset, int length) {
        synchronized (componentDeltaLock) {
            if (shutdownDone) {
                return false;
            }
            DualSpscRing ring = ensureComponentDeltaRingLocked();
            if (ring == null) {
                return false;
            }
            boolean pushed = ring.tryPush(frame, offset, length);
            if (!pushed) {
                diagRing.warn(
                    "COMPONENT_DELTA_RING_FULL",
                    "Rejected MCD1 delta metaId=0x" + Integer.toHexString(metaId) + " len=" + length
                );
            }
            return pushed;
        }
    }

    /** Publishes {@value #CFG_COMPONENT_DELTA_RING} once per non-zero {@code (addr, len)} binding. */
    private void publishComponentDeltaRingIfNeeded() {
        if (shutdownDone || !initialized || !backend.isBound()) {
            return;
        }
        synchronized (componentDeltaPublishLock) {
            if (shutdownDone || !initialized || !backend.isBound()) {
                return;
            }
            DualSpscRing ring = this.componentDeltaRing;
            if (ring == null) {
                this.componentDeltaPublishPending = false;
                return;
            }
            long addr = ring.address();
            long len = ring.region().byteSize();
            if (addr == 0L || len <= 0L) {
                if (offHeapRebindFailed) {
                    this.componentDeltaPublishPending = false;
                }
                return;
            }
            synchronized (componentDeltaLock) {
                if (shutdownDone || this.componentDeltaRing != ring) {
                    return;
                }
                if (this.componentDeltaPublishedAddr == addr && this.componentDeltaPublishedLen == len) {
                    this.componentDeltaPublishPending = false;
                    return;
                }
            }
            this.componentDeltaPublishPending = false;
            String descriptor = Long.toUnsignedString(addr) + ":" + Long.toUnsignedString(len);
            int rc;
            try {
                rc = backend.setConfig(0L, CFG_COMPONENT_DELTA_RING, descriptor);
            } catch (Throwable t) {
                rethrowIfVmError(t);
                diagRing.warn("COMPONENT_DELTA_PUBLISH_FAIL", "Failed publishing " + CFG_COMPONENT_DELTA_RING + ": " + t);
                return;
            }
            if (rc < 0) {
                diagRing.warn("COMPONENT_DELTA_PUBLISH_FAIL", "setConfig rejected " + CFG_COMPONENT_DELTA_RING + " rc=" + rc);
                return;
            }
            synchronized (componentDeltaLock) {
                if (!shutdownDone && this.componentDeltaRing == ring) {
                    this.componentDeltaPublishedAddr = addr;
                    this.componentDeltaPublishedLen = len;
                }
            }
        }
    }

    private void clearComponentDeltaRing() {
        synchronized (componentDeltaLock) {
            DualSpscRing ring = this.componentDeltaRing;
            if (ring == null) {
                return;
            }
            OffHeapRegion region = ring.region();
            long cap = ring.capacity();
            long head = region.loadLongAcquire(DualSpscRing.RING_OFF_HEAD);
            long tail = region.loadLongAcquire(DualSpscRing.RING_OFF_TAIL);
            long used = head - tail;
            if (used != 0L && Long.compareUnsigned(used, cap) <= 0) {
                region.storeLongRelease(DualSpscRing.RING_OFF_TAIL, head);
            } else if (Long.compareUnsigned(used, cap) > 0) {
                ring.reset();
            }
        }
    }

    private void clearComponentDeltaRingOnShutdown() {
        DualSpscRing prev;
        synchronized (componentDeltaPublishLock) {
            if (componentBridge != null) {
                componentBridge.setDeltaSink(null);
            }
            boolean wasPublished;
            synchronized (componentDeltaLock) {
                prev = this.componentDeltaRing;
                wasPublished = (this.componentDeltaPublishedAddr != 0L);
                this.componentDeltaRing = null;
                this.componentDeltaPublishPending = false;
                this.componentDeltaPublishedAddr = 0L;
                this.componentDeltaPublishedLen = 0L;
            }
            if (wasPublished && backend.isBound()) {
                try {
                    backend.setConfig(0L, CFG_COMPONENT_DELTA_RING, "");
                } catch (Throwable t) {
                    rethrowIfVmError(t);
                    diagRing.warn(
                        "COMPONENT_DELTA_CLEAR_CONFIG_FAIL",
                        "Failed clearing " + CFG_COMPONENT_DELTA_RING + ": " + t
                    );
                }
            }
        }
        if (prev != null) {
            prev.reset();
        }
    }

    /**
     * Returns the off-heap vanilla-container {@link HostAbi#CMD_PORT_MIRROR_SYNC}
     * {@link DualSpscRing} backing region ({@value #PORT_MIRROR_RING_CAPACITY} bytes of circular
     * data capacity), lazily allocating it, or {@code null} after shutdown.
     */
    public OffHeapRegion portMirrorRing() {
        DualSpscRing ring = ensurePortMirrorRing();
        if (ring != null && initialized && backend.isBound()) {
            publishPortMirrorRingIfNeeded();
        }
        return ring != null ? ring.region() : null;
    }

    /** Returns the native address of the vanilla port mirror ring, or {@code 0L} when unallocated or unpinned. */
    public long portMirrorRingAddress() {
        DualSpscRing ring = this.portMirrorRing;
        return ring != null ? ring.address() : 0L;
    }

    OffHeapRegion portMirrorRingIfAllocated() {
        DualSpscRing ring = this.portMirrorRing;
        return ring != null ? ring.region() : null;
    }

    DualSpscRing portMirrorSpscRing() {
        return this.portMirrorRing;
    }

    /**
     * Enqueues one {@link VanillaPortBusBridge.InventoryDelta} into the off-heap
     * {@value #CFG_PORT_MIRROR_RING} ring using raw
     * {@link VanillaPortBusBridge.InventoryDelta#toPortMirrorSyncPayload()} framing
     * ({@code 24 B PortMirrorSyncHeader + slot_count * 40 B PortSlotDesc}, with
     * {@code slot_count == 0} for removals).
     */
    public boolean publishPortMirrorDelta(VanillaPortBusBridge.InventoryDelta delta) {
        if (shutdownDone || delta == null || delta.endpoint == null) {
            return false;
        }
        PortMirrorContainer.Slot[] slots = (delta.kind == VanillaPortBusBridge.InventoryDelta.Kind.REMOVED
                || delta.summary == null)
            ? new PortMirrorContainer.Slot[0]
            : delta.summary.toPortSlots();
        return publishPortMirrorSync(
            delta.endpoint.dim,
            delta.endpoint.face,
            PortMirrorContainer.PORT_KIND_ITEM,
            delta.endpoint.pos64(),
            delta.generation,
            0,
            slots
        );
    }

    /**
     * Encodes and pushes one raw {@code CMD_PORT_MIRROR_SYNC} payload ({@code 24 B} header plus
     * {@code slot_count * 40 B} {@code PortSlotDesc} records; {@code slot_count == 0} removes the
     * mirrored port) into the off-heap {@value #CFG_PORT_MIRROR_RING} ring for native
     * {@code world_mirror.ports} ingestion.
     */
    public boolean publishPortMirrorSync(
        int dim, int face, int kind, long pos64, long generation, int flags, PortMirrorContainer.Slot[] slots
    ) {
        if (shutdownDone || !PortMirrorContainer.isValidSide(face)) {
            return false;
        }
        int count = (flags & PORT_SYNC_FLAG_REMOVE) != 0 ? 0 : (slots == null ? 0 : slots.length);
        if (count > PortMirrorContainer.MAX_SLOTS_PER_PORT) {
            return false;
        }
        PortMirrorContainer.Slot[] effective = count == 0 ? new PortMirrorContainer.Slot[0] : slots;
        byte[] payload = encodePortMirrorSyncPayload(dim, face, kind, pos64, generation, effective);
        boolean pushed;
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                pushed = enqueuePortMirrorLocked(payload);
            }
        } else {
            pushed = enqueuePortMirrorLocked(payload);
        }
        if (pushed && initialized && backend.isBound() && portMirrorPublishPending) {
            publishPortMirrorRingIfNeeded();
        }
        return pushed;
    }

    private DualSpscRing ensurePortMirrorRing() {
        if (shutdownDone) {
            return null;
        }
        if (offHeapAddressesReady || offHeapRebindFailed) {
            DualSpscRing existing = this.portMirrorRing;
            if (existing != null) {
                return existing;
            }
            synchronized (portMirrorLock) {
                return ensurePortMirrorRingLocked();
            }
        }
        synchronized (ringRebindLock) {
            synchronized (portMirrorLock) {
                return ensurePortMirrorRingLocked();
            }
        }
    }

    private DualSpscRing ensurePortMirrorRingLocked() {
        if (shutdownDone) {
            return null;
        }
        DualSpscRing existing = this.portMirrorRing;
        if (existing != null) {
            return existing;
        }
        DualSpscRing created = allocatePortMirrorRing();
        if (created != null) {
            this.portMirrorRing = created;
            this.portMirrorPublishPending = true;
        }
        return created;
    }

    private DualSpscRing allocatePortMirrorRing() {
        long total = DualSpscRing.totalBytesForCapacity(PORT_MIRROR_RING_CAPACITY);
        OffHeapRegion region = backend.allocAligned(total, HostAbi.ALIGNMENT);
        if (region == null || region.byteSize() < total) {
            diagRing.warn("PORT_MIRROR_RING_ALLOC_FAIL", "Failed allocating port mirror ring bytes=" + total);
            return null;
        }
        return DualSpscRing.initialize(region, PORT_MIRROR_RING_CAPACITY);
    }

    private boolean enqueuePortMirrorLocked(byte[] record) {
        synchronized (portMirrorLock) {
            if (shutdownDone) {
                return false;
            }
            DualSpscRing ring = ensurePortMirrorRingLocked();
            if (ring == null) {
                return false;
            }
            boolean pushed = ring.tryPush(record, 0, record.length);
            if (!pushed) {
                diagRing.warn("PORT_MIRROR_RING_FULL", "Dropped CMD_PORT_MIRROR_SYNC snapshot len=" + record.length);
            }
            return pushed;
        }
    }

    private void publishPortMirrorRingIfNeeded() {
        if (shutdownDone || !initialized || !backend.isBound()) {
            return;
        }
        synchronized (portMirrorPublishLock) {
            if (shutdownDone || !initialized || !backend.isBound()) {
                return;
            }
            DualSpscRing ring = this.portMirrorRing;
            if (ring == null) {
                this.portMirrorPublishPending = false;
                return;
            }
            long addr = ring.address();
            long len = ring.region().byteSize();
            if (addr == 0L || len <= 0L) {
                if (offHeapRebindFailed) {
                    this.portMirrorPublishPending = false;
                }
                return;
            }
            boolean hadDifferentPublished;
            synchronized (portMirrorLock) {
                if (shutdownDone || this.portMirrorRing != ring) {
                    return;
                }
                if (this.portMirrorPublishedAddr == addr && this.portMirrorPublishedLen == len) {
                    this.portMirrorPublishPending = false;
                    return;
                }
                hadDifferentPublished = (this.portMirrorPublishedAddr != 0L);
            }
            this.portMirrorPublishPending = false;
            if (hadDifferentPublished) {
                try {
                    backend.setConfig(0L, CFG_PORT_MIRROR_RING, "");
                } catch (Throwable t) {
                    rethrowIfVmError(t);
                    diagRing.warn("PORT_MIRROR_CLEAR_CONFIG_FAIL",
                        "Failed clearing " + CFG_PORT_MIRROR_RING + " before rebind: " + t);
                }
            }
            String descriptor = Long.toUnsignedString(addr) + ":" + Long.toUnsignedString(len);
            int rc;
            try {
                rc = backend.setConfig(0L, CFG_PORT_MIRROR_RING, descriptor);
            } catch (Throwable t) {
                rethrowIfVmError(t);
                diagRing.warn("PORT_MIRROR_PUBLISH_FAIL", "Failed publishing " + CFG_PORT_MIRROR_RING + ": " + t);
                return;
            }
            if (rc < 0) {
                diagRing.warn("PORT_MIRROR_PUBLISH_FAIL", "setConfig rejected " + CFG_PORT_MIRROR_RING + " rc=" + rc);
                return;
            }
            synchronized (portMirrorLock) {
                if (!shutdownDone && this.portMirrorRing == ring) {
                    this.portMirrorPublishedAddr = addr;
                    this.portMirrorPublishedLen = len;
                }
            }
        }
    }

    private void clearPortMirrorRing() {
        synchronized (portMirrorLock) {
            DualSpscRing ring = this.portMirrorRing;
            if (ring == null) {
                return;
            }
            OffHeapRegion region = ring.region();
            long cap = ring.capacity();
            long head = region.loadLongAcquire(DualSpscRing.RING_OFF_HEAD);
            long tail = region.loadLongAcquire(DualSpscRing.RING_OFF_TAIL);
            long used = head - tail;
            if (used != 0L && Long.compareUnsigned(used, cap) <= 0) {
                region.storeLongRelease(DualSpscRing.RING_OFF_TAIL, head);
            } else if (Long.compareUnsigned(used, cap) > 0) {
                ring.reset();
            }
        }
    }

    private void clearPortMirrorRingOnShutdown() {
        DualSpscRing prev;
        synchronized (portMirrorPublishLock) {
            boolean wasPublished;
            synchronized (portMirrorLock) {
                prev = this.portMirrorRing;
                wasPublished = (this.portMirrorPublishedAddr != 0L);
                this.portMirrorRing = null;
                this.portMirrorPublishPending = false;
                this.portMirrorPublishedAddr = 0L;
                this.portMirrorPublishedLen = 0L;
            }
            if (wasPublished && backend.isBound()) {
                try {
                    backend.setConfig(0L, CFG_PORT_MIRROR_RING, "");
                } catch (Throwable t) {
                    rethrowIfVmError(t);
                    diagRing.warn(
                        "PORT_MIRROR_CLEAR_CONFIG_FAIL",
                        "Failed clearing " + CFG_PORT_MIRROR_RING + ": " + t
                    );
                }
            }
        }
        if (prev != null) {
            prev.reset();
        }
    }

    /**
     * Copies UTF-8 LF-delimited {@code Block.BLOCK_STATE_REGISTRY} state strings into a retained
     * off-heap buffer and publishes {@code "<addr>:<len>"} under
     * {@value #CFG_SHADER_BLOCK_STATES_REGION} on client runtimes.
     */
    public boolean publishShaderBlockStatesRegion(byte[] utf8LfBytes) {
        if (dedicatedServer || shutdownDone || utf8LfBytes == null || utf8LfBytes.length == 0
                || backend == null || !backend.isBound()) {
            return false;
        }
        synchronized (blockStatesRegionLock) {
            if (dedicatedServer || shutdownDone || !backend.isBound()) {
                return false;
            }
            int len = utf8LfBytes.length;
            OffHeapRegion prev = this.blockStatesRegion;
            OffHeapRegion allocated = backend.allocAligned((long) len, HostAbi.ALIGNMENT);
            if (allocated == null || allocated.address() == 0L || allocated.byteSize() < (long) len) {
                retireOffHeapRegion(allocated, "SHADER_BLOCK_STATES_RETIRE_FAIL");
                diagRing.warn("SHADER_BLOCK_STATES_ALLOC_FAIL", "Failed allocating block states region len=" + len);
                return false;
            }
            allocated.putBytes(0L, utf8LfBytes, 0, len);
            backend.releaseFence();
            long addr = allocated.address();
            String descriptor = Long.toUnsignedString(addr) + ":" + Integer.toUnsignedString(len);
            int rc;
            try {
                rc = backend.setConfig(0L, CFG_SHADER_BLOCK_STATES_REGION, descriptor);
            } catch (Throwable t) {
                rethrowIfVmError(t);
                retireOffHeapRegion(allocated, "SHADER_BLOCK_STATES_RETIRE_FAIL");
                diagRing.warn("SHADER_BLOCK_STATES_PUBLISH_FAIL",
                    "Failed publishing " + CFG_SHADER_BLOCK_STATES_REGION + ": " + t);
                return false;
            }
            if (rc < 0) {
                retireOffHeapRegion(allocated, "SHADER_BLOCK_STATES_RETIRE_FAIL");
                diagRing.warn("SHADER_BLOCK_STATES_PUBLISH_FAIL",
                    "setConfig rejected " + CFG_SHADER_BLOCK_STATES_REGION + " rc=" + rc);
                return false;
            }
            this.blockStatesRegion = allocated;
            this.blockStatesPublishedAddr = addr;
            this.blockStatesPublishedLen = len;
            this.blockStatesPublished = true;
            if (prev != null && prev != allocated) {
                retireOffHeapRegion(prev, "SHADER_BLOCK_STATES_RETIRE_FAIL");
            }
            return true;
        }
    }

    private void retireOffHeapRegion(OffHeapRegion region, String diagCode) {
        if (region == null) {
            return;
        }
        try {
            if (region instanceof AutoCloseable) {
                ((AutoCloseable) region).close();
            }
        } catch (Throwable t) {
            rethrowIfVmError(t);
            diagRing.warn(diagCode, "Failed retiring off-heap region: " + t);
        }
    }

    OffHeapRegion shaderBlockStatesRegionForTest() {
        synchronized (blockStatesRegionLock) {
            return this.blockStatesRegion;
        }
    }

    private void clearShaderBlockStatesRegionOnShutdown() {
        synchronized (blockStatesRegionLock) {
            OffHeapRegion prev = this.blockStatesRegion;
            boolean wasPublished = this.blockStatesPublished || this.blockStatesPublishedAddr != 0L;
            this.blockStatesRegion = null;
            this.blockStatesPublishedAddr = 0L;
            this.blockStatesPublishedLen = 0;
            this.blockStatesPublished = false;
            if (wasPublished && backend != null && backend.isBound()) {
                try {
                    backend.setConfig(0L, CFG_SHADER_BLOCK_STATES_REGION, "");
                } catch (Throwable t) {
                    rethrowIfVmError(t);
                    diagRing.warn("SHADER_BLOCK_STATES_CLEAR_FAIL",
                        "Failed clearing " + CFG_SHADER_BLOCK_STATES_REGION + ": " + t);
                }
            }
            if (prev != null) {
                retireOffHeapRegion(prev, "SHADER_BLOCK_STATES_RETIRE_FAIL");
            }
        }
    }

    /**
     * Publishes host-exported vanilla {@code MRC2} recipes and {@code MTAG} item tags under
     * {@value #CFG_VANILLA_RECIPES_MRC2_HEX} and {@value #CFG_VANILLA_TAGS_MTAG_HEX} (deduplicated
     * by BLAKE3 digest) and caches the {@code MRC2} blob for {@link #resolveMrcpJeiRecipe}.
     */
    public boolean publishVanillaRecipesAndTags(byte[] mrcp2, byte[] mtag) {
        if (shutdownDone) {
            return false;
        }
        boolean anyPublished = false;
        synchronized (vanillaDataLock) {
            if (shutdownDone) {
                return false;
            }
            if (mrcp2 != null && mrcp2.length >= MRCP2_COMPACT_HDR
                    && Xxh64.le32(mrcp2, 0) == MRCP2_MAGIC && Xxh64.le32(mrcp2, 4) == MRCP2_VERSION) {
                byte[] dig = blake3Digest(mrcp2);
                boolean cacheChanged = this.cachedVanillaMrcpDigest == null
                    || !Blake3.constantTimeEquals(this.cachedVanillaMrcpDigest, 0, dig, 0, Blake3.DIGEST_LEN);
                if (cacheChanged) {
                    this.cachedVanillaMrcp = Arrays.copyOf(mrcp2, mrcp2.length);
                    this.cachedVanillaMrcpDigest = dig;
                    invalidateJeiRecipeCache();
                }
                boolean cfgChanged = this.publishedVanillaMrcpDigest == null
                    || !Blake3.constantTimeEquals(this.publishedVanillaMrcpDigest, 0, dig, 0, Blake3.DIGEST_LEN);
                if (cfgChanged && backend != null && backend.isBound()) {
                    try {
                        int rc = backend.setConfig(0L, CFG_VANILLA_RECIPES_MRC2_HEX, toLowerHex(mrcp2));
                        if (rc == 0) {
                            this.publishedVanillaMrcpDigest = dig;
                            anyPublished = true;
                        } else {
                            diagRing.warn("VANILLA_MRC2_PUBLISH_REJECTED",
                                "setConfig rejected " + CFG_VANILLA_RECIPES_MRC2_HEX + " bytes=" + mrcp2.length + " rc=" + rc);
                        }
                    } catch (Throwable t) {
                        rethrowIfVmError(t);
                        diagRing.warn("VANILLA_MRC2_PUBLISH_ERR",
                            "Failed publishing " + CFG_VANILLA_RECIPES_MRC2_HEX + ": " + t);
                    }
                }
            }
            if (mtag != null && mtag.length >= MTAG_V1_HEADER_BYTES
                    && Xxh64.le32(mtag, 0) == MTAG_V1_MAGIC && Xxh64.le32(mtag, 4) == MTAG_V1_VERSION) {
                byte[] dig = blake3Digest(mtag);
                boolean cfgChanged = this.publishedVanillaMtagDigest == null
                    || !Blake3.constantTimeEquals(this.publishedVanillaMtagDigest, 0, dig, 0, Blake3.DIGEST_LEN);
                if (cfgChanged && backend != null && backend.isBound()) {
                    try {
                        int rc = backend.setConfig(0L, CFG_VANILLA_TAGS_MTAG_HEX, toLowerHex(mtag));
                        if (rc == 0) {
                            this.publishedVanillaMtagDigest = dig;
                            anyPublished = true;
                        } else {
                            diagRing.warn("VANILLA_MTAG_PUBLISH_REJECTED",
                                "setConfig rejected " + CFG_VANILLA_TAGS_MTAG_HEX + " bytes=" + mtag.length + " rc=" + rc);
                        }
                    } catch (Throwable t) {
                        rethrowIfVmError(t);
                        diagRing.warn("VANILLA_MTAG_PUBLISH_ERR",
                            "Failed publishing " + CFG_VANILLA_TAGS_MTAG_HEX + ": " + t);
                    }
                }
            }
        }
        return anyPublished;
    }

    byte[] cachedVanillaMrcpForTest() {
        byte[] b = this.cachedVanillaMrcp;
        return b != null ? Arrays.copyOf(b, b.length) : null;
    }

    private static byte[] blake3Digest(byte[] data) {
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(data, 0, data.length);
        return h.digest();
    }

    private static final int MTAG_V1_MAGIC = 0x4741544D;
    private static final int MTAG_V1_VERSION = 1;
    private static final int MTAG_V1_HEADER_BYTES = 48;
    private static final int MTAG_V1_DEF_BYTES = 16;

    /**
     * Encodes {@code recipes} into the compact 64-byte-header {@code MRC2} v2 format matching
     * {@code packages/game/datapack/recipes.blood} and {@link MrcpJeiIndex}.
     */
    public static byte[] encodeCompactMrcp2(int mcCode, List<ExportedRecipe> recipes) {
        List<ExportedRecipe> sorted = new ArrayList<ExportedRecipe>();
        if (recipes != null) {
            for (int i = 0; i < recipes.size(); i++) {
                ExportedRecipe r = recipes.get(i);
                if (r == null || r.recipeIdHash == 0L || r.outputItemHash == 0L || r.outputCount <= 0
                        || r.kind < 0 || r.kind > 9 || r.slotAtomHashes == null) {
                    continue;
                }
                if (r.kind == 0) {
                    if (r.width < 1 || r.width > 3 || r.height < 1 || r.height > 3
                            || r.patternCells == null || r.patternCells.length < r.width * r.height) {
                        continue;
                    }
                }
                if (r.slotAtomHashes.length > 255) {
                    continue;
                }
                sorted.add(r);
            }
        }
        Collections.sort(sorted, new Comparator<ExportedRecipe>() {
            @Override
            public int compare(ExportedRecipe a, ExportedRecipe b) {
                return Long.compareUnsigned(a.recipeIdHash, b.recipeIdHash);
            }
        });
        List<ExportedRecipe> deduped = new ArrayList<ExportedRecipe>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            ExportedRecipe r = sorted.get(i);
            if (!deduped.isEmpty() && deduped.get(deduped.size() - 1).recipeIdHash == r.recipeIdHash) {
                continue;
            }
            deduped.add(r);
        }

        int rn = deduped.size();
        int[] recInOff = new int[rn];
        int[] recInLen = new int[rn];
        int[] recOutOff = new int[rn];
        int[] recShapedIdx = new int[rn];

        List<long[]> flatSlots = new ArrayList<long[]>();
        List<Integer> flatSlotIndex = new ArrayList<Integer>();
        List<Long> flatAtoms = new ArrayList<Long>();
        List<int[]> flatShaped = new ArrayList<int[]>();

        Map<Long, List<Integer>> outCsr = new HashMap<Long, List<Integer>>();
        Map<Long, List<Integer>> inCsr = new HashMap<Long, List<Integer>>();

        for (int ri = 0; ri < rn; ri++) {
            ExportedRecipe r = deduped.get(ri);
            int inOff = flatSlots.size();
            int localCount = 0;
            int[] remap = new int[r.slotAtomHashes.length];
            for (int si = 0; si < r.slotAtomHashes.length; si++) {
                long[] atoms = r.slotAtomHashes[si];
                if (atoms == null || atoms.length == 0) {
                    remap[si] = MRCP2_NO_PATTERN;
                    continue;
                }
                int aOff = flatAtoms.size();
                int aLen = 0;
                for (int ai = 0; ai < atoms.length && aLen < 65535; ai++) {
                    long ah = atoms[ai];
                    if (ah == 0L) {
                        continue;
                    }
                    boolean dup = false;
                    for (int prev = 0; prev < aLen; prev++) {
                        if (flatAtoms.get(aOff + prev).longValue() == ah) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        flatAtoms.add(Long.valueOf(ah));
                        addCsrEdge(inCsr, ah, ri);
                        aLen++;
                    }
                }
                if (aLen == 0) {
                    remap[si] = MRCP2_NO_PATTERN;
                    continue;
                }
                remap[si] = localCount++;
                flatSlots.add(new long[] { aOff, aLen });
                flatSlotIndex.add(Integer.valueOf(r.kind == 0 ? (localCount - 1) : si));
            }
            recInOff[ri] = inOff;
            recInLen[ri] = localCount;
            recOutOff[ri] = ri;
            addCsrEdge(outCsr, r.outputItemHash, ri);
            if (r.kind == 0) {
                int[] pat = new int[11];
                pat[0] = r.width;
                pat[1] = r.height;
                Arrays.fill(pat, 2, 11, MRCP2_NO_PATTERN);
                int cells = r.width * r.height;
                for (int c = 0; c < cells; c++) {
                    int orig = r.patternCells[c];
                    pat[2 + c] = (orig >= 0 && orig < remap.length) ? remap[orig] : MRCP2_NO_PATTERN;
                }
                recShapedIdx[ri] = flatShaped.size();
                flatShaped.add(pat);
            } else {
                recShapedIdx[ri] = MRCP2_NO_PATTERN;
            }
        }

        List<Long> okKeys = sortedUnsignedKeys(outCsr);
        int okn = okKeys.size();
        int oen = countCsrEdges(outCsr, okKeys);
        List<Long> ikKeys = sortedUnsignedKeys(inCsr);
        int ikn = ikKeys.size();
        int ien = countCsrEdges(inCsr, ikKeys);

        int sln = flatSlots.size();
        int an = flatAtoms.size();
        int on = rn;
        int shn = flatShaped.size();

        long payloadOffL = (long) MRCP2_COMPACT_HDR
            + (long) rn * MRCP2_COMPACT_REC_STRIDE
            + (long) sln * MRCP2_COMPACT_SLOT_STRIDE
            + (long) an * MRCP2_COMPACT_ATOM_STRIDE
            + (long) on * MRCP2_COMPACT_OUT_STRIDE
            + (long) shn * MRCP2_COMPACT_SHAPED_STRIDE
            + (long) okn * 8L
            + (long) (okn + 1) * 4L
            + (long) oen * 4L
            + (long) ikn * 8L
            + (long) (ikn + 1) * 4L
            + (long) ien * 4L;
        if (payloadOffL > 64L * 1024L * 1024L) {
            return new byte[0];
        }
        int total = (int) payloadOffL;
        byte[] out = new byte[total];
        int p = 0;
        Xxh64.putLe32(out, p, MRCP2_MAGIC); p += 4;
        Xxh64.putLe32(out, p, MRCP2_VERSION); p += 4;
        Xxh64.putLe32(out, p, rn); p += 4;
        Xxh64.putLe32(out, p, sln); p += 4;
        Xxh64.putLe32(out, p, an); p += 4;
        Xxh64.putLe32(out, p, on); p += 4;
        Xxh64.putLe32(out, p, shn); p += 4;
        Xxh64.putLe32(out, p, okn); p += 4;
        Xxh64.putLe32(out, p, oen); p += 4;
        Xxh64.putLe32(out, p, ikn); p += 4;
        Xxh64.putLe32(out, p, ien); p += 4;
        Xxh64.putLe32(out, p, 0); p += 4;
        Xxh64.putLe32(out, p, 0); p += 4;
        Xxh64.putLe32(out, p, mcCode); p += 4;
        Xxh64.putLe32(out, p, MRCP2_COMPACT_HDR); p += 4;
        Xxh64.putLe32(out, p, total); p += 4;

        for (int ri = 0; ri < rn; ri++) {
            ExportedRecipe r = deduped.get(ri);
            putLe64(out, p, r.recipeIdHash); p += 8;
            putLe64(out, p, r.typeHash); p += 8;
            Xxh64.putLe32(out, p, recInOff[ri]); p += 4;
            Xxh64.putLe32(out, p, recOutOff[ri]); p += 4;
            Xxh64.putLe32(out, p, recShapedIdx[ri]); p += 4;
            Xxh64.putLe32(out, p, Math.max(0, r.durationTicks)); p += 4;
            Xxh64.putLe32(out, p, 0); p += 4;
            Xxh64.putLe32(out, p, Float.floatToRawIntBits(r.experience)); p += 4;
            Xxh64.putLe32(out, p, 0); p += 4;
            Xxh64.putLe32(out, p, 0); p += 4;
            out[p++] = (byte) r.kind;
            out[p++] = (byte) recInLen[ri];
            out[p++] = (byte) 1;
            out[p++] = (byte) 0;
            Xxh64.putLe32(out, p, 0); p += 4;
        }
        for (int si = 0; si < sln; si++) {
            long[] sl = flatSlots.get(si);
            Xxh64.putLe32(out, p, (int) sl[0]); p += 4;
            putU16Le(out, p, (int) sl[1]); p += 2;
            out[p++] = (byte) (flatSlotIndex.get(si).intValue() & 0xFF);
            out[p++] = (byte) 0;
        }
        for (int ai = 0; ai < an; ai++) {
            putLe64(out, p, flatAtoms.get(ai).longValue()); p += 8;
            out[p++] = (byte) MRCP2_COMPACT_ATOM_ITEM;
            out[p++] = (byte) 0;
            putU16Le(out, p, 0); p += 2;
            Xxh64.putLe32(out, p, 1); p += 4;
        }
        for (int ri = 0; ri < rn; ri++) {
            ExportedRecipe r = deduped.get(ri);
            putLe64(out, p, r.outputItemHash); p += 8;
            Xxh64.putLe32(out, p, r.outputCount); p += 4;
            putU16Le(out, p, 0xFFFF); p += 2;
            out[p++] = (byte) MRCP2_COMPACT_ATOM_ITEM;
            out[p++] = (byte) 0;
        }
        for (int pi = 0; pi < shn; pi++) {
            int[] pat = flatShaped.get(pi);
            out[p++] = (byte) pat[0];
            out[p++] = (byte) pat[1];
            putU16Le(out, p, 0); p += 2;
            for (int c = 0; c < 9; c++) {
                Xxh64.putLe32(out, p, pat[2 + c]); p += 4;
            }
        }
        p = writeCsr(out, p, okKeys, outCsr);
        writeCsr(out, p, ikKeys, inCsr);
        return out;
    }

    private static void addCsrEdge(Map<Long, List<Integer>> csr, long key, int recIdx) {
        Long k = Long.valueOf(key);
        List<Integer> list = csr.get(k);
        if (list == null) {
            list = new ArrayList<Integer>(2);
            csr.put(k, list);
            list.add(Integer.valueOf(recIdx));
        } else if (list.get(list.size() - 1).intValue() != recIdx) {
            list.add(Integer.valueOf(recIdx));
        }
    }

    private static List<Long> sortedUnsignedKeys(Map<Long, List<Integer>> csr) {
        List<Long> keys = new ArrayList<Long>(csr.keySet());
        Collections.sort(keys, new Comparator<Long>() {
            @Override
            public int compare(Long a, Long b) {
                return Long.compareUnsigned(a.longValue(), b.longValue());
            }
        });
        return keys;
    }

    private static int countCsrEdges(Map<Long, List<Integer>> csr, List<Long> keys) {
        int total = 0;
        for (int i = 0; i < keys.size(); i++) {
            total += csr.get(keys.get(i)).size();
        }
        return total;
    }

    private static int writeCsr(byte[] out, int p, List<Long> keys, Map<Long, List<Integer>> csr) {
        for (int i = 0; i < keys.size(); i++) {
            putLe64(out, p, keys.get(i).longValue()); p += 8;
        }
        int off = 0;
        Xxh64.putLe32(out, p, 0); p += 4;
        for (int i = 0; i < keys.size(); i++) {
            off += csr.get(keys.get(i)).size();
            Xxh64.putLe32(out, p, off); p += 4;
        }
        for (int i = 0; i < keys.size(); i++) {
            List<Integer> edges = csr.get(keys.get(i));
            for (int j = 0; j < edges.size(); j++) {
                Xxh64.putLe32(out, p, edges.get(j).intValue()); p += 4;
            }
        }
        return p;
    }

    /**
     * Encodes item tags ({@code tagHash -> memberItemHashes}) into the {@code MTAG} v1 CSR format
     * matching {@code packages/game/datapack/tags.blood} ({@code TagRegistryKind.Item = 1}).
     */
    public static byte[] encodeMtagV1(Map<Long, long[]> itemTags) {
        List<Long> tagKeys = new ArrayList<Long>();
        if (itemTags != null) {
            for (Long k : itemTags.keySet()) {
                if (k != null && k.longValue() != 0L) {
                    tagKeys.add(k);
                }
            }
        }
        Collections.sort(tagKeys, new Comparator<Long>() {
            @Override
            public int compare(Long a, Long b) {
                return Long.compareUnsigned(a.longValue(), b.longValue());
            }
        });
        int tagN = tagKeys.size();
        int[] memOffs = new int[tagN];
        int[] memLens = new int[tagN];
        List<Long> allMembers = new ArrayList<Long>();
        for (int i = 0; i < tagN; i++) {
            long[] raw = itemTags.get(tagKeys.get(i));
            memOffs[i] = allMembers.size();
            if (raw == null || raw.length == 0) {
                memLens[i] = 0;
                continue;
            }
            Long[] boxed = new Long[raw.length];
            int n = 0;
            for (int j = 0; j < raw.length; j++) {
                if (raw[j] != 0L) {
                    boxed[n++] = Long.valueOf(raw[j]);
                }
            }
            Arrays.sort(boxed, 0, n, new Comparator<Long>() {
                @Override
                public int compare(Long a, Long b) {
                    return Long.compareUnsigned(a.longValue(), b.longValue());
                }
            });
            int kept = 0;
            for (int j = 0; j < n; j++) {
                if (kept > 0 && allMembers.get(allMembers.size() - 1).longValue() == boxed[j].longValue()) {
                    continue;
                }
                allMembers.add(boxed[j]);
                kept++;
            }
            memLens[i] = kept;
        }
        int memN = allMembers.size();
        byte[] out = new byte[MTAG_V1_HEADER_BYTES + tagN * MTAG_V1_DEF_BYTES + memN * 8];
        int p = 0;
        Xxh64.putLe32(out, p, MTAG_V1_MAGIC); p += 4;
        Xxh64.putLe32(out, p, MTAG_V1_VERSION); p += 4;
        Xxh64.putLe32(out, p, tagN); p += 4;
        Xxh64.putLe32(out, p, memN); p += 4;
        // kind_offs[0..5]: Block=[0,0), Item=[0,tagN), Fluid/EntityType/Biome=[tagN,tagN).
        Xxh64.putLe32(out, p, 0); p += 4;
        Xxh64.putLe32(out, p, 0); p += 4;
        Xxh64.putLe32(out, p, tagN); p += 4;
        Xxh64.putLe32(out, p, tagN); p += 4;
        Xxh64.putLe32(out, p, tagN); p += 4;
        Xxh64.putLe32(out, p, tagN); p += 4;
        Xxh64.putLe32(out, p, 0); p += 4;
        Xxh64.putLe32(out, p, 0); p += 4;
        for (int i = 0; i < tagN; i++) {
            putLe64(out, p, tagKeys.get(i).longValue()); p += 8;
            Xxh64.putLe32(out, p, memOffs[i]); p += 4;
            Xxh64.putLe32(out, p, memLens[i]); p += 4;
        }
        for (int i = 0; i < memN; i++) {
            putLe64(out, p, allMembers.get(i).longValue()); p += 8;
        }
        return out;
    }

    /** Returns the canonical category hash for compact {@code MRC2} recipe kind {@code 0..6}. */
    public static long vanillaRecipeCategoryHash(int mrcpKind) {
        switch (mrcpKind) {
            case 0:
            case 1:
                return Xxh64.hash("minecraft:crafting");
            case 2:
                return Xxh64.hash("minecraft:smelting");
            case 3:
                return Xxh64.hash("minecraft:blasting");
            case 4:
                return Xxh64.hash("minecraft:smoking");
            case 5:
                return Xxh64.hash("minecraft:campfire_cooking");
            case 6:
                return Xxh64.hash("minecraft:stonecutting");
            default:
                return 0L;
        }
    }

    /**
     * Returns the lazily bound {@link VanillaJeiTransferBridge.ReflectiveHandles} for the active
     * {@link SymbolTable} and default client {@link ClassLoader} (zero startup/idle cost).
     */
    public VanillaJeiTransferBridge.ReflectiveHandles jeiTransferHandles() {
        return jeiTransferHandles(null);
    }

    /**
     * Returns the lazily bound {@link VanillaJeiTransferBridge.ReflectiveHandles} for the active
     * {@link SymbolTable} and {@code loader}, re-binding whenever either changes.
     */
    public VanillaJeiTransferBridge.ReflectiveHandles jeiTransferHandles(ClassLoader loader) {
        SymbolTable syms = this.symbolTable;
        ClassLoader cl = loader != null ? loader : resolveClientClassLoader(this.lastClientInstance);
        if (syms == null || cl == null) {
            return null;
        }
        VanillaJeiTransferBridge.ReflectiveHandles existing = this.jeiTransferHandles;
        if (existing != null && this.jeiHandlesBoundSymbols == syms && this.jeiHandlesBoundLoader == cl) {
            return existing;
        }
        synchronized (jeiHandlesLock) {
            syms = this.symbolTable;
            cl = loader != null ? loader : resolveClientClassLoader(this.lastClientInstance);
            if (syms == null || cl == null) {
                return null;
            }
            existing = this.jeiTransferHandles;
            if (existing != null && this.jeiHandlesBoundSymbols == syms && this.jeiHandlesBoundLoader == cl) {
                return existing;
            }
            VanillaJeiTransferBridge.ReflectiveHandles created;
            try {
                created = VanillaJeiTransferBridge.ReflectiveHandles.bind(
                    syms, cl, MethodHandles.publicLookup(), diagRing);
            } catch (TypeNotPresentException e) {
                diagRing.warn("JEI_HANDLES_BIND_FAIL", "Missing type binding VanillaJeiTransferBridge: " + e.getMessage());
                return null;
            }
            this.jeiHandlesBoundSymbols = syms;
            this.jeiHandlesBoundLoader = cl;
            this.jeiTransferHandles = created;
            return created;
        }
    }

    /** Returns the lazily allocated 256 KiB {@code PacketArena}, or {@code null} after {@link #shutdown()}. */
    public OffHeapRegion packetArena() {
        return ensurePacketArena();
    }

    /** Returns the current native address of {@code PacketArena}, or {@code 0L} when not allocated. */
    public long packetArenaAddress() {
        OffHeapRegion arena = this.packetArena;
        return arena != null ? arena.address() : 0L;
    }

    private OffHeapRegion ensurePacketArena() {
        if (shutdownDone) {
            return null;
        }
        if (offHeapAddressesReady || offHeapRebindFailed) {
            OffHeapRegion existing = this.packetArena;
            if (existing != null) {
                return existing;
            }
            synchronized (packetArenaLock) {
                return ensurePacketArenaLocked();
            }
        }
        synchronized (ringRebindLock) {
            synchronized (packetArenaLock) {
                return ensurePacketArenaLocked();
            }
        }
    }

    private OffHeapRegion ensurePacketArenaLocked() {
        if (shutdownDone) {
            return null;
        }
        OffHeapRegion existing = this.packetArena;
        if (existing != null) {
            return existing;
        }
        OffHeapRegion created = backend.allocAligned(HostAbi.PACKET_ARENA_BYTES, HostAbi.ALIGNMENT);
        created.fillZero(HostAbi.PACKET_C2S_OFF, HostAbi.RING_DATA_OFF);
        created.fillZero(HostAbi.PACKET_S2C_OFF, HostAbi.RING_DATA_OFF);
        this.packetArena = created;
        OffHeapRegion frame = this.hostFrame;
        if (frame != null) {
            frame.storeLongRelease(HostAbi.HF_PACKET_ARENA_ADDR, created.address());
        }
        if (bridgeInstalled) {
            publishBridgeAddresses();
        }
        return created;
    }

    private boolean pushPacketArenaGuarded(
        long halfOff, long chanHash, int senderId, byte[] payload, int off, int len
    ) {
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                return pushPacketArenaLocked(halfOff, chanHash, senderId, payload, off, len);
            }
        }
        return pushPacketArenaLocked(halfOff, chanHash, senderId, payload, off, len);
    }

    private boolean pushPacketArenaLocked(
        long halfOff, long chanHash, int senderId, byte[] payload, int off, int len
    ) {
        synchronized (packetArenaLock) {
            OffHeapRegion cur = ensurePacketArenaLocked();
            if (cur == null) {
                return false;
            }
            return tryPushPacketArena(cur, halfOff, chanHash, senderId, payload, off, len);
        }
    }

    private byte[] popPacketArenaGuarded(long halfOff, long wantChanHash, long[] metaOut) {
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                return popPacketArenaLocked(halfOff, wantChanHash, metaOut);
            }
        }
        if (this.packetArena == null) {
            return null;
        }
        return popPacketArenaLocked(halfOff, wantChanHash, metaOut);
    }

    private byte[] popPacketArenaLocked(long halfOff, long wantChanHash, long[] metaOut) {
        synchronized (packetArenaLock) {
            OffHeapRegion cur = this.packetArena;
            if (cur == null) {
                return null;
            }
            return tryPopPacketArena(cur, halfOff, wantChanHash, metaOut);
        }
    }

    boolean enqueueNetS2cLocal(long playerEntityId, String channel, byte[] payload, int off, int len) {
        if (shutdownDone || dedicatedServer || channel == null || channel.isEmpty() || payload == null) {
            return false;
        }
        if (off < 0 || len < 0 || off > payload.length - len || (long) len > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
            diagRing.warn("NET_S2C_BAD_SLICE", "Rejected S2C slice channel='" + channel + "' len=" + len);
            return false;
        }
        long chanHash = Xxh64.hash(channel);
        if (pushPacketArenaGuarded(HostAbi.PACKET_S2C_OFF, chanHash, (int) playerEntityId, payload, off, len)) {
            this.pendingS2cNotify = true;
            return true;
        }
        diagRing.warn("NET_S2C_RING_FULL", "Dropped S2C packet channel='" + channel + "' len=" + len);
        return false;
    }

    /** Delivers a server-to-client custom payload over the installed {@link NetS2cSender} and S2C {@code PacketArena}. */
    public boolean sendNetS2c(long playerEntityId, String channel, byte[] payload) {
        if (payload == null) {
            return false;
        }
        return sendNetS2c(playerEntityId, channel, payload, 0, payload.length);
    }

    /** Delivers a server-to-client custom payload slice over the installed {@link NetS2cSender} and S2C {@code PacketArena}. */
    public boolean sendNetS2c(long playerEntityId, String channel, byte[] payload, int off, int len) {
        if (shutdownDone || channel == null || channel.isEmpty() || payload == null) {
            return false;
        }
        if (off < 0 || len < 0 || off > payload.length - len || (long) len > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
            diagRing.warn("NET_S2C_BAD_SLICE", "Rejected S2C slice channel='" + channel + "' len=" + len);
            return false;
        }
        boolean delivered = false;
        NetS2cSender sender = this.netS2cSender;
        boolean isAdapterDefault = (sender != null && sender == this.adapterDefaultNetS2cSender);
        if (sender != null) {
            try {
                delivered = sender.sendS2c(playerEntityId, channel, payload, off, len);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diagRing.warn("NET_S2C_SENDER_FAIL", "NetS2cSender threw for channel='" + channel + "': " + t);
            }
        } else if (dedicatedServer) {
            diagRing.warn(
                "NET_S2C_NO_SENDER",
                "Dropped S2C packet on dedicated server (no NetS2cSender) channel='" + channel
                    + "' player=" + playerEntityId + " len=" + len
            );
        }
        if (!dedicatedServer && !isAdapterDefault) {
            if (enqueueNetS2cLocal(playerEntityId, channel, payload, off, len)) {
                delivered = true;
            }
        }
        return delivered;
    }

    /** Registers a validated {@code namespace:path} custom network channel for codec synthesis. */
    public boolean registerNetChannel(String channelId) {
        if (shutdownDone || !HostNetPayloadBridge.isValidChannelId(channelId)) {
            return false;
        }
        if (HostNetPayloadBridge.DEFAULT_CHANNELS.contains(channelId)
                || registeredNetChannels.contains(channelId)) {
            return true;
        }
        synchronized (registeredNetChannels) {
            if (shutdownDone) {
                return false;
            }
            if (registeredNetChannels.contains(channelId)) {
                return true;
            }
            if (registeredNetChannels.size() + HostNetPayloadBridge.DEFAULT_CHANNELS.size()
                    >= HostNetPayloadBridge.MAX_CHANNELS) {
                return false;
            }
            registeredNetChannels.add(channelId);
            return true;
        }
    }

    /** Returns {@code true} when {@code channelId} is a built-in or registered custom channel. */
    public boolean isNetChannelAllowed(String channelId) {
        if (channelId == null || !HostNetPayloadBridge.isValidChannelId(channelId)) {
            return false;
        }
        return HostNetPayloadBridge.DEFAULT_CHANNELS.contains(channelId)
            || registeredNetChannels.contains(channelId);
    }

    /** Returns a snapshot of dynamically registered custom network channels. */
    List<String> snapshotRegisteredNetChannels() {
        if (registeredNetChannels.isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<String>(registeredNetChannels);
    }

    /**
     * Validates an inbound remote custom payload (either a 16-byte framed {@code marrow:raw}
     * envelope or a direct registered channel body) and enqueues it into the matching
     * {@code PacketArena} half-ring. On C2S packets, {@code authSenderEntityId} overrides any
     * wire-supplied peer identifier so clients cannot spoof sender identity.
     */
    boolean decodeAndEnqueueRemotePayload(
        boolean serverToClient, long authSenderEntityId, String channel, byte[] wireData
    ) {
        if (shutdownDone || channel == null || channel.isEmpty() || wireData == null) {
            return false;
        }
        if (serverToClient && dedicatedServer) {
            return false;
        }
        final long chanHash;
        final int peerOrTarget;
        final int bodyOff;
        final int bodyLen;
        if (CHANNEL_MARROW_RAW.equals(channel)) {
            int hdr = (int) HostAbi.PACKET_HEADER_BYTES;
            if (wireData.length < hdr) {
                diagRing.warn("NET_RAW_FRAME_SHORT", "Rejected truncated marrow:raw frame len=" + wireData.length);
                return false;
            }
            chanHash = Xxh64.le64(wireData, 0);
            int wirePeer = Xxh64.le32(wireData, 8);
            bodyLen = Xxh64.le32(wireData, 12);
            if (bodyLen < 0 || bodyLen != wireData.length - hdr
                    || (long) bodyLen > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
                diagRing.warn(
                    "NET_RAW_FRAME_BAD_LEN",
                    "Rejected marrow:raw frame bodyLen=" + bodyLen + " wireLen=" + wireData.length);
                return false;
            }
            peerOrTarget = serverToClient ? wirePeer : (int) authSenderEntityId;
            bodyOff = hdr;
        } else {
            if (!isNetChannelAllowed(channel)) {
                return false;
            }
            if ((long) wireData.length > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
                diagRing.warn(
                    "NET_REMOTE_BAD_LEN",
                    "Rejected remote payload channel='" + channel + "' len=" + wireData.length);
                return false;
            }
            chanHash = Xxh64.hash(channel);
            peerOrTarget = serverToClient ? 0 : (int) authSenderEntityId;
            bodyOff = 0;
            bodyLen = wireData.length;
        }
        long halfOff = serverToClient ? HostAbi.PACKET_S2C_OFF : HostAbi.PACKET_C2S_OFF;
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                return pushRemotePacketLocked(serverToClient, halfOff, chanHash, peerOrTarget, wireData, bodyOff, bodyLen);
            }
        }
        return pushRemotePacketLocked(serverToClient, halfOff, chanHash, peerOrTarget, wireData, bodyOff, bodyLen);
    }

    private boolean pushRemotePacketLocked(
        boolean serverToClient, long halfOff, long chanHash, int peerOrTarget,
        byte[] wireData, int bodyOff, int bodyLen
    ) {
        synchronized (packetArenaLock) {
            if (shutdownDone) {
                return false;
            }
            OffHeapRegion cur = ensurePacketArenaLocked();
            if (cur == null) {
                return false;
            }
            boolean ok = tryPushPacketArena(cur, halfOff, chanHash, peerOrTarget, wireData, bodyOff, bodyLen);
            if (ok && serverToClient) {
                this.pendingS2cNotify = true;
            }
            return ok;
        }
    }

    /** Enqueues a client-to-server custom payload slice into the C2S {@code PacketArena} half-ring. */
    public boolean pushNetC2s(long senderPlayerId, String channel, byte[] payload, int off, int len) {
        if (shutdownDone || channel == null || channel.isEmpty() || payload == null) {
            return false;
        }
        if (off < 0 || len < 0 || off > payload.length - len || (long) len > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
            return false;
        }
        long chanHash = Xxh64.hash(channel);
        return pushPacketArenaGuarded(HostAbi.PACKET_C2S_OFF, chanHash, (int) senderPlayerId, payload, off, len);
    }

    /** Pops the head local or S2C {@code PacketArena} record when its channel matches {@code channel}, or returns {@code null}. */
    public byte[] popNetS2c(String channel) {
        if (channel == null || channel.isEmpty()) {
            return null;
        }
        long wantHash = Xxh64.hash(channel);
        synchronized (packetArenaLock) {
            LocalS2cPacket head = localS2cQueue.peekFirst();
            if (head != null && head.chanHash == wantHash) {
                localS2cQueue.removeFirst();
                return head.body;
            }
        }
        return popPacketArenaGuarded(HostAbi.PACKET_S2C_OFF, wantHash, null);
    }

    /**
     * Enqueues a local-client copy of a fanned-out S2C broadcast into a separate inbound queue so
     * outbound {@code PacketArena} drains never revisit or resend it to remote guests.
     */
    boolean enqueueNetS2cLocalRaw(long chanHash, int targetOrPlayerId, byte[] body) {
        if (shutdownDone || dedicatedServer || body == null) {
            return false;
        }
        if ((long) body.length > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
            return false;
        }
        byte[] copy = Arrays.copyOf(body, body.length);
        synchronized (packetArenaLock) {
            if (shutdownDone) {
                return false;
            }
            if (localS2cQueue.size() >= MAX_LOCAL_S2C_QUEUE) {
                diagRing.warn("NET_S2C_LOCAL_QUEUE_FULL", "Dropped local S2C packet len=" + copy.length);
                return false;
            }
            localS2cQueue.addLast(new LocalS2cPacket(chanHash, targetOrPlayerId, copy));
            this.pendingS2cNotify = true;
            return true;
        }
    }

    boolean peekPacketArenaMeta(boolean serverToClient, long[] metaOut) {
        if (shutdownDone || metaOut == null || metaOut.length < 3) {
            return false;
        }
        long halfOff = serverToClient ? HostAbi.PACKET_S2C_OFF : HostAbi.PACKET_C2S_OFF;
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                return peekPacketArenaMetaLocked(halfOff, metaOut);
            }
        }
        return peekPacketArenaMetaLocked(halfOff, metaOut);
    }

    private boolean peekPacketArenaMetaLocked(long halfOff, long[] metaOut) {
        synchronized (packetArenaLock) {
            OffHeapRegion cur = this.packetArena;
            return cur != null && peekPacketArenaMeta(cur, halfOff, metaOut);
        }
    }

    byte[] popAnyPacketArena(boolean serverToClient, long[] metaOut) {
        if (shutdownDone) {
            return null;
        }
        long halfOff = serverToClient ? HostAbi.PACKET_S2C_OFF : HostAbi.PACKET_C2S_OFF;
        if (!offHeapAddressesReady && !offHeapRebindFailed) {
            synchronized (ringRebindLock) {
                return popAnyPacketArenaLocked(halfOff, metaOut);
            }
        }
        return popAnyPacketArenaLocked(halfOff, metaOut);
    }

    private byte[] popAnyPacketArenaLocked(long halfOff, long[] metaOut) {
        synchronized (packetArenaLock) {
            OffHeapRegion cur = this.packetArena;
            if (cur == null) {
                return null;
            }
            long[] head = new long[3];
            if (!peekPacketArenaMeta(cur, halfOff, head)) {
                return null;
            }
            long headChan = head[2];
            byte[] payload = tryPopPacketArena(cur, halfOff, headChan, metaOut);
            if (payload != null && metaOut != null && metaOut.length >= 3) {
                metaOut[0] = Integer.toUnsignedLong((int) metaOut[0]);
                metaOut[2] = headChan;
            }
            return payload;
        }
    }

    static String resolvePacketChannelName(long chanHash) {
        if (chanHash == CHANNEL_HASH_RECIPE_TRANSFER) {
            return VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL;
        }
        if (chanHash == CHANNEL_HASH_JEI_UTILITY) {
            return VanillaJeiTransferBridge.UTILITY_CHANNEL;
        }
        return CHANNEL_MARROW_RAW;
    }

    static byte[] encodeMarrowRawFrame(long chanHash, int peerOrTarget, byte[] body) {
        int len = body != null ? body.length : 0;
        if ((long) len > (long) HostNetPayloadBridge.MAX_PAYLOAD_BYTES - HostAbi.PACKET_HEADER_BYTES) {
            return null;
        }
        byte[] frame = new byte[(int) HostAbi.PACKET_HEADER_BYTES + len];
        putLe64(frame, 0, chanHash);
        Xxh64.putLe32(frame, 8, peerOrTarget);
        Xxh64.putLe32(frame, 12, len);
        if (len > 0) {
            System.arraycopy(body, 0, frame, (int) HostAbi.PACKET_HEADER_BYTES, len);
        }
        return frame;
    }

    private boolean hasPendingNetC2s() {
        if (shutdownDone) {
            return false;
        }
        OffHeapRegion arena = this.packetArena;
        if (arena == null) {
            return false;
        }
        long r = arena.loadLongAcquire(HostAbi.PACKET_C2S_OFF + HostAbi.RING_READ_OFF);
        long w = arena.loadLongAcquire(HostAbi.PACKET_C2S_OFF + HostAbi.RING_WRITE_OFF);
        return r != w;
    }

    private boolean allowsVanillaRecipeTransfer(long senderPlayerId) {
        if (this.activeScreenOpen) {
            if (!dedicatedServer) {
                return false;
            }
            int activePid = this.activeScreenPlayer;
            if (activePid == 0 || (senderPlayerId != 0L && activePid == (int) senderPlayerId)) {
                return false;
            }
        }
        JeiTransferGate gate = this.jeiTransferGate;
        if (gate != null) {
            try {
                if (!gate.allowsVanillaRecipeTransfer(senderPlayerId)) {
                    return false;
                }
            } catch (Throwable t) {
                rethrowIfVmError(t);
                diagRing.warn("JEI_TRANSFER_GATE_FAIL", "JeiTransferGate threw: " + t);
                return false;
            }
        }
        return true;
    }

    private boolean peekJeiC2sHeadLocked(long[] metaOut) {
        synchronized (packetArenaLock) {
            OffHeapRegion cur = this.packetArena;
            return cur != null && peekPacketArenaMeta(cur, HostAbi.PACKET_C2S_OFF, metaOut);
        }
    }

    private byte[] popJeiC2sChannelLocked(long wantChan, long[] metaOut) {
        synchronized (packetArenaLock) {
            OffHeapRegion cur = this.packetArena;
            if (cur == null) {
                return null;
            }
            byte[] payload = tryPopPacketArena(cur, HostAbi.PACKET_C2S_OFF, wantChan, metaOut);
            if (payload != null) {
                metaOut[2] = wantChan;
            }
            return payload;
        }
    }

    /**
     * Drains contiguous head-of-line JEI C2S packets ({@code marrow:recipe_transfer} and
     * {@code marrow:jei_utility}) from {@code PacketArena} into the installed {@link JeiPayloadHandler}.
     * Leaves unrelated channels untouched at the head of the queue, and leaves
     * {@code marrow:recipe_transfer} untouched while a Marrow mod screen is open or when the
     * installed {@link JeiTransferGate} rejects vanilla handling.
     */
    public int drainJeiC2sPackets() {
        JeiPayloadHandler handler = this.jeiPayloadHandler;
        if (handler == null || shutdownDone) {
            return 0;
        }
        if (offHeapAddressesReady || offHeapRebindFailed) {
            if (!hasPendingNetC2s()) {
                return 0;
            }
        }
        int drained = 0;
        long[] meta = new long[3];
        while (drained < MAX_DRAIN_PER_CALL && !shutdownDone) {
            final boolean hasHead;
            if (!offHeapAddressesReady && !offHeapRebindFailed) {
                synchronized (ringRebindLock) {
                    hasHead = peekJeiC2sHeadLocked(meta);
                }
            } else {
                hasHead = peekJeiC2sHeadLocked(meta);
            }
            if (!hasHead) {
                break;
            }
            long headChan = meta[2];
            if (headChan == CHANNEL_HASH_RECIPE_TRANSFER) {
                long peekSender = Integer.toUnsignedLong((int) meta[0]);
                if (!allowsVanillaRecipeTransfer(peekSender)) {
                    break;
                }
            } else if (headChan != CHANNEL_HASH_JEI_UTILITY) {
                break;
            }
            final byte[] payload;
            if (!offHeapAddressesReady && !offHeapRebindFailed) {
                synchronized (ringRebindLock) {
                    payload = popJeiC2sChannelLocked(headChan, meta);
                }
            } else {
                payload = popJeiC2sChannelLocked(headChan, meta);
            }
            if (payload == null) {
                break;
            }
            long senderId = Integer.toUnsignedLong((int) meta[0]);
            String channel = meta[2] == CHANNEL_HASH_RECIPE_TRANSFER
                ? VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL
                : VanillaJeiTransferBridge.UTILITY_CHANNEL;
            drained++;
            try {
                handler.onJeiPayload(senderId, channel, payload, 0, payload.length);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diagRing.error("JEI_PAYLOAD_HANDLER_FAIL", "JeiPayloadHandler failed channel='" + channel + "': " + t);
            }
        }
        return drained;
    }

    private static boolean tryPushPacketArena(
        OffHeapRegion arena, long halfOff, long chanHash, int senderId, byte[] payload, int off, int len
    ) {
        if (len < 0 || (long) len > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
            return false;
        }
        long dataBytes = HostAbi.PACKET_RING_DATA_BYTES;
        long w = arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF);
        long r = arena.loadLongAcquire(halfOff + HostAbi.RING_READ_OFF);
        if (Long.compareUnsigned(w, dataBytes) >= 0 || Long.compareUnsigned(r, dataBytes) >= 0) {
            return false;
        }
        long step = HostAbi.PACKET_HEADER_BYTES + ((((long) len) + 7L) & ~7L);
        if (w < r) {
            if (w + step >= r) {
                return false;
            }
        } else if (w + step > dataBytes) {
            if (r == 0L || step >= r) {
                return false;
            }
            if (w + HostAbi.PACKET_HEADER_BYTES <= dataBytes) {
                long wrapBase = halfOff + HostAbi.RING_DATA_OFF + w;
                arena.putLong(wrapBase, 0L);
                arena.putInt(wrapBase + 8L, 0);
                arena.putInt(wrapBase + 12L, HostAbi.PACKET_WRAP_LEN);
            }
            w = 0L;
        }
        long nextW = (w + step >= dataBytes) ? 0L : (w + step);
        if (nextW == r) {
            return false;
        }
        long base = halfOff + HostAbi.RING_DATA_OFF + w;
        arena.putLong(base, chanHash);
        arena.putInt(base + 8L, senderId);
        arena.putInt(base + 12L, len);
        if (len > 0) {
            arena.putBytes(base + HostAbi.PACKET_HEADER_BYTES, payload, off, len);
        }
        arena.storeLongRelease(halfOff + HostAbi.RING_WRITE_OFF, nextW);
        return true;
    }

    private static boolean peekPacketArenaMeta(OffHeapRegion arena, long halfOff, long[] metaOut) {
        long dataBytes = HostAbi.PACKET_RING_DATA_BYTES;
        long r = arena.loadLongAcquire(halfOff + HostAbi.RING_READ_OFF);
        long w = arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF);
        for (int guard = 0; guard < 4 && r != w; guard++) {
            if (Long.compareUnsigned(r, dataBytes) >= 0 || Long.compareUnsigned(w, dataBytes) >= 0) {
                return false;
            }
            if (r + HostAbi.PACKET_HEADER_BYTES > dataBytes) {
                r = 0L;
                continue;
            }
            long base = halfOff + HostAbi.RING_DATA_OFF + r;
            int plen = arena.getInt(base + 12L);
            if (plen == HostAbi.PACKET_WRAP_LEN) {
                r = 0L;
                continue;
            }
            long plenU = Integer.toUnsignedLong(plen);
            if (r + HostAbi.PACKET_HEADER_BYTES + plenU > dataBytes) {
                return false;
            }
            if (metaOut != null && metaOut.length >= 3) {
                metaOut[0] = Integer.toUnsignedLong(arena.getInt(base + 8L));
                metaOut[1] = plenU;
                metaOut[2] = arena.getLong(base);
            }
            return true;
        }
        return false;
    }

    private static long peekPacketArenaChannel(OffHeapRegion arena, long halfOff) {
        long dataBytes = HostAbi.PACKET_RING_DATA_BYTES;
        long r = arena.loadLongAcquire(halfOff + HostAbi.RING_READ_OFF);
        long w = arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF);
        for (int guard = 0; guard < 4 && r != w; guard++) {
            if (Long.compareUnsigned(r, dataBytes) >= 0 || Long.compareUnsigned(w, dataBytes) >= 0) {
                return 0L;
            }
            if (r + HostAbi.PACKET_HEADER_BYTES > dataBytes) {
                r = 0L;
                continue;
            }
            long base = halfOff + HostAbi.RING_DATA_OFF + r;
            int plen = arena.getInt(base + 12L);
            if (plen == HostAbi.PACKET_WRAP_LEN) {
                r = 0L;
                continue;
            }
            return arena.getLong(base);
        }
        return 0L;
    }

    private static byte[] tryPopPacketArena(OffHeapRegion arena, long halfOff, long wantChanHash, long[] metaOut) {
        long dataBytes = HostAbi.PACKET_RING_DATA_BYTES;
        long r = arena.loadLongAcquire(halfOff + HostAbi.RING_READ_OFF);
        long w = arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF);
        for (int guard = 0; guard < 4 && r != w; guard++) {
            if (Long.compareUnsigned(r, dataBytes) >= 0 || Long.compareUnsigned(w, dataBytes) >= 0) {
                return null;
            }
            if (r + HostAbi.PACKET_HEADER_BYTES > dataBytes) {
                r = 0L;
                continue;
            }
            long base = halfOff + HostAbi.RING_DATA_OFF + r;
            int plen = arena.getInt(base + 12L);
            if (plen == HostAbi.PACKET_WRAP_LEN) {
                r = 0L;
                continue;
            }
            long ch = arena.getLong(base);
            long plenU = Integer.toUnsignedLong(plen);
            if (r + HostAbi.PACKET_HEADER_BYTES + plenU > dataBytes) {
                return null;
            }
            if (ch != wantChanHash) {
                return null;
            }
            int sender = arena.getInt(base + 8L);
            byte[] out = new byte[plen];
            if (plen > 0) {
                arena.getBytes(base + HostAbi.PACKET_HEADER_BYTES, out, 0, plen);
            }
            long step = HostAbi.PACKET_HEADER_BYTES + ((plenU + 7L) & ~7L);
            long nextR = (r + step >= dataBytes) ? 0L : (r + step);
            arena.storeLongRelease(halfOff + HostAbi.RING_READ_OFF, nextR);
            if (metaOut != null && metaOut.length >= 2) {
                metaOut[0] = sender;
                metaOut[1] = plenU;
            }
            return out;
        }
        return null;
    }

    /**
     * Decodes a v1/v2 vanilla JEI transfer payload ({@code decodeCompat}), executes it through
     * {@link VanillaJeiTransferBridge#executeTransfer}, and sends the encoded 48-byte
     * {@link VanillaJeiTransferBridge.JeiTransferResultS2c} back via {@link #sendNetS2c}.
     */
    public VanillaJeiTransferBridge.TransferResult dispatchJeiTransfer(
        byte[] payload,
        int off,
        int len,
        Object player,
        long authoritativePlayerId,
        Object menu,
        VanillaJeiTransferBridge.ItemIdentityResolver itemResolver,
        int currentRevision,
        boolean canReach,
        ClassLoader loader
    ) {
        final VanillaJeiTransferBridge.JeiTransferC2sV2 pkt;
        try {
            pkt = VanillaJeiTransferBridge.JeiTransferC2sV2.decodeCompat(payload, off, len);
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            diagRing.warn("JEI_TRANSFER_BAD_PAYLOAD", "Rejected JEI transfer payload: " + e.getMessage());
            return new VanillaJeiTransferBridge.TransferResult(
                VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST,
                VanillaJeiTransferBridge.TransferMode.CRAFT_ONE,
                false, 0, 0, -1, 0L, 0L, 0, currentRevision
            );
        }
        long targetPid = authoritativePlayerId != 0L ? authoritativePlayerId : pkt.playerEntityId;
        if (player == null) {
            return failAndSendJeiTransfer(
                targetPid, pkt, VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST, currentRevision);
        }
        if (authoritativePlayerId != 0L && pkt.playerEntityId != 0L && pkt.playerEntityId != authoritativePlayerId) {
            diagRing.warn(
                "JEI_TRANSFER_PLAYER_MISMATCH",
                "Rejected JEI transfer player mismatch: pkt=" + pkt.playerEntityId + " auth=" + authoritativePlayerId
            );
            return failAndSendJeiTransfer(
                authoritativePlayerId, pkt, VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST, currentRevision);
        }
        SymbolTable syms = this.symbolTable;
        VanillaJeiTransferBridge.VanillaMenuLayout layout =
            VanillaJeiTransferBridge.VanillaMenuLayout.classify(menu, syms);
        if (layout == null) {
            return failAndSendJeiTransfer(
                targetPid, pkt, VanillaJeiTransferBridge.JeiTransferStatus.INVALID_TARGET, currentRevision);
        }
        JeiRecipeResolver resolver = this.jeiRecipeResolver;
        ResolvedJeiRecipe recipe = resolver != null
            ? resolver.resolveRecipe(pkt.recipeId, pkt.categoryHash, layout)
            : null;
        if (recipe == null) {
            return failAndSendJeiTransfer(
                targetPid, pkt, VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST, currentRevision);
        }
        ClassLoader useCl = loader != null ? loader : player.getClass().getClassLoader();
        VanillaJeiTransferBridge.ReflectiveHandles handles = jeiTransferHandles(useCl);
        if (handles == null || !handles.isMenuReady() || itemResolver == null) {
            diagRing.warn("JEI_TRANSFER_UNBOUND", "VanillaJeiTransferBridge menu handles or itemResolver unavailable");
            return failAndSendJeiTransfer(
                targetPid, pkt, VanillaJeiTransferBridge.JeiTransferStatus.INVALID_TARGET, currentRevision);
        }
        VanillaJeiTransferBridge.ReflectiveMenuOps ops = new VanillaJeiTransferBridge.ReflectiveMenuOps(
            handles, menu, player, itemResolver, currentRevision, diagRing
        );
        VanillaJeiTransferBridge.TransferRequest req = new VanillaJeiTransferBridge.TransferRequest(
            targetPid, pkt.screenId, true, pkt.screenRev, pkt.recipeId, pkt.categoryHash,
            pkt.mode, pkt.allowPartialGhost, canReach, recipe.width, recipe.height
        );
        VanillaJeiTransferBridge.TransferResult result =
            VanillaJeiTransferBridge.executeTransfer(ops, layout, req, recipe.slots, diagRing);
        byte[] s2c = result.toPacket(targetPid, pkt.screenId, pkt.recipeId).encode();
        sendNetS2c(targetPid, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, s2c, 0, s2c.length);
        return result;
    }

    private VanillaJeiTransferBridge.TransferResult failAndSendJeiTransfer(
        long targetPid,
        VanillaJeiTransferBridge.JeiTransferC2sV2 pkt,
        VanillaJeiTransferBridge.JeiTransferStatus status,
        int currentRevision
    ) {
        VanillaJeiTransferBridge.TransferResult res = new VanillaJeiTransferBridge.TransferResult(
            status, pkt.mode, false, 0, 0, -1, 0L, 0L, 0, currentRevision
        );
        byte[] s2c = res.toPacket(targetPid, pkt.screenId, pkt.recipeId).encode();
        sendNetS2c(targetPid, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, s2c, 0, s2c.length);
        return res;
    }

    void invalidateJeiRecipeCache() {
        synchronized (jeiRecipeCacheLock) {
            jeiRecipeCacheDirty = true;
            cachedMrcpSourceKey = null;
            cachedMrcpDigest = null;
            cachedMrcpIndex = null;
        }
    }

    ResolvedJeiRecipe resolveMrcpJeiRecipe(
        int recipeId,
        long categoryHash,
        VanillaJeiTransferBridge.VanillaMenuLayout layout
    ) {
        MrcpJeiIndex index = loadMrcpJeiIndex();
        if (index == null) {
            return null;
        }
        return index.resolve(recipeId, categoryHash, layout);
    }

    static boolean layoutMatchesMrcpType(VanillaJeiTransferBridge.VanillaMenuLayout layout, int mrcpType) {
        if (layout == null) {
            return false;
        }
        switch (mrcpType) {
            case 0: // SHAPED
            case 1: // SHAPELESS
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING
                    || layout == VanillaJeiTransferBridge.VanillaMenuLayout.INVENTORY;
            case 2: // SMELTING
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.FURNACE;
            case 3: // BLASTING
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.BLAST_FURNACE;
            case 4: // SMOKING
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.SMOKER;
            case 6: // STONECUTTING
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.STONECUTTER;
            case 7: // SMITHING
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.SMITHING;
            case 8: // BREWING
                return layout == VanillaJeiTransferBridge.VanillaMenuLayout.BREWING_STAND
                    || layout == VanillaJeiTransferBridge.VanillaMenuLayout.BREWING_STAND_17;
            default:
                return false;
        }
    }

    private static void addUniqueMrcpSection(List<byte[]> sections, List<byte[]> digests, byte[] sec) {
        if (sec == null || sec.length < 4 || Xxh64.le32(sec, 0) != MRCP2_MAGIC) {
            return;
        }
        byte[] dig = blake3Digest(sec);
        for (int i = 0; i < digests.size(); i++) {
            if (Blake3.constantTimeEquals(digests.get(i), 0, dig, 0, Blake3.DIGEST_LEN)) {
                return;
            }
        }
        digests.add(dig);
        sections.add(sec);
    }

    private MrcpJeiIndex loadMrcpJeiIndex() {
        byte[] queried = backend.isBound() ? queryBytes(HostAbi.QUERY_CLOT_SECTION, SECT_RECIPE_GRAPH) : null;
        if (queried != null && (queried.length < 4 || Xxh64.le32(queried, 0) != MRCP2_MAGIC)) {
            queried = null;
        }
        byte[] queriedDigest = queried != null ? blake3Digest(queried) : null;
        byte[] vanilla = this.cachedVanillaMrcp;
        byte[] vanillaDigest = this.cachedVanillaMrcpDigest;
        List<Path> clots = activeClotPaths();
        if (queried == null && vanilla == null && clots.isEmpty()) {
            return null;
        }
        StringBuilder keySb = new StringBuilder("mrcp:");
        if (queriedDigest != null) {
            keySb.append("q=").append(toLowerHex(queriedDigest)).append(';');
        }
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            keySb.append(clot.toString()).append(':');
            try {
                keySb.append(Files.size(clot)).append(':').append(Files.getLastModifiedTime(clot).toMillis());
            } catch (IOException e) {
                keySb.append("missing");
            }
            keySb.append(';');
        }
        if (vanilla != null && vanillaDigest != null) {
            keySb.append("v=").append(toLowerHex(vanillaDigest)).append(';');
        }
        String sourceKey = keySb.toString();
        synchronized (jeiRecipeCacheLock) {
            if (!jeiRecipeCacheDirty && sourceKey.equals(cachedMrcpSourceKey)) {
                return cachedMrcpIndex;
            }
        }
        List<byte[]> sections = new ArrayList<byte[]>(clots.size() + 2);
        List<byte[]> digests = new ArrayList<byte[]>(clots.size() + 2);
        if (queried != null) {
            digests.add(queriedDigest);
            sections.add(queried);
        }
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            try {
                byte[] sec = ClotReader.readSection(clot, SECT_RECIPE_GRAPH);
                addUniqueMrcpSection(sections, digests, sec);
            } catch (IOException | IllegalArgumentException e) {
                diagRing.warn(
                    "JEI_MRCP_READ_FAIL",
                    "Failed reading SECT_RECIPE_GRAPH from " + clot + ": " + e.getMessage()
                );
            }
        }
        if (vanilla != null) {
            addUniqueMrcpSection(sections, digests, vanilla);
        }
        MrcpJeiIndex parsed = sections.isEmpty() ? null : MrcpJeiIndex.parseAll(sections, diagRing);
        synchronized (jeiRecipeCacheLock) {
            cachedMrcpSourceKey = sourceKey;
            cachedMrcpDigest = queriedDigest;
            cachedMrcpIndex = parsed;
            jeiRecipeCacheDirty = false;
        }
        return parsed;
    }

    private static final int MRCP2_MAGIC = 0x3243524D;
    private static final int MRCP2_VERSION = 2;
    private static final int MRCP2_SIGNED_HDR = 128;
    private static final int MRCP2_ALIGN = 64;
    private static final int MRCP2_DIGEST_OFF = 96;
    private static final int MRCP2_FLAG_BLAKE3 = 1;
    private static final int MRCP2_REC_STRIDE = 64;
    private static final int MRCP2_ING_STRIDE = 32;
    private static final int MRCP2_OUT_STRIDE = 24;
    private static final int MRCP2_PAT_STRIDE = 80;
    private static final int MRCP2_NO_PATTERN = 0xFFFFFFFF;
    private static final int MRCP2_ING_FLAG_IS_TAG = 1;
    private static final int MRCP2_SLOT_ANY = 0xFF;
    private static final int MRCP2_COMPACT_HDR = 64;
    private static final int MRCP2_COMPACT_MIN = 72;
    private static final int MRCP2_COMPACT_REC_STRIDE = 56;
    private static final int MRCP2_COMPACT_SLOT_STRIDE = 8;
    private static final int MRCP2_COMPACT_ATOM_STRIDE = 16;
    private static final int MRCP2_COMPACT_OUT_STRIDE = 16;
    private static final int MRCP2_COMPACT_SHAPED_STRIDE = 40;
    private static final int MRCP2_COMPACT_ATOM_ITEM = 0;

    private static final class MrcpJeiEntry {
        final int mrcpType;
        final long categoryHash;
        final ResolvedJeiRecipe recipe;

        MrcpJeiEntry(int mrcpType, long categoryHash, ResolvedJeiRecipe recipe) {
            this.mrcpType = mrcpType;
            this.categoryHash = categoryHash;
            this.recipe = recipe;
        }

        boolean matches(long reqCategoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout) {
            if (!layoutMatchesMrcpType(layout, mrcpType)) {
                return false;
            }
            if (reqCategoryHash == 0L) {
                return true;
            }
            if (categoryHash != 0L && categoryHash == reqCategoryHash) {
                return true;
            }
            return layout != null && layout.defaultCategoryHash() == reqCategoryHash;
        }
    }

    private static final class MrcpJeiIndex {
        private final Map<Integer, MrcpJeiEntry> byId = new HashMap<Integer, MrcpJeiEntry>();
        private final List<MrcpJeiEntry> byIndex = new ArrayList<MrcpJeiEntry>();

        ResolvedJeiRecipe resolve(
            int recipeId,
            long categoryHash,
            VanillaJeiTransferBridge.VanillaMenuLayout layout
        ) {
            MrcpJeiEntry hit = byId.get(Integer.valueOf(recipeId));
            if (hit != null && hit.matches(categoryHash, layout)) {
                return hit.recipe;
            }
            if (recipeId >= 0 && recipeId < byIndex.size()) {
                MrcpJeiEntry idxHit = byIndex.get(recipeId);
                if (idxHit != null && idxHit.matches(categoryHash, layout)) {
                    return idxHit.recipe;
                }
            }
            return null;
        }

        static MrcpJeiIndex parseAll(List<byte[]> blobs, HostDiagRing diag) {
            MrcpJeiIndex index = new MrcpJeiIndex();
            boolean any = false;
            for (int i = 0; i < blobs.size(); i++) {
                byte[] raw = blobs.get(i);
                if (raw == null || raw.length < 8) {
                    continue;
                }
                try {
                    if (Xxh64.le32(raw, 0) != MRCP2_MAGIC || Xxh64.le32(raw, 4) != MRCP2_VERSION) {
                        continue;
                    }
                    MrcpJeiIndex staged = new MrcpJeiIndex();
                    if (staged.parseSigned(raw) || staged.parseCompact(raw)) {
                        index.mergeFrom(staged);
                        any = true;
                    }
                } catch (IllegalArgumentException e) {
                    diag.warn("JEI_MRCP_INVALID", "Ignored invalid MRCP2 recipe graph: " + e.getMessage());
                }
            }
            return any ? index : null;
        }

        private void mergeFrom(MrcpJeiIndex other) {
            for (Map.Entry<Integer, MrcpJeiEntry> e : other.byId.entrySet()) {
                if (!byId.containsKey(e.getKey())) {
                    byId.put(e.getKey(), e.getValue());
                }
            }
            byIndex.addAll(other.byIndex);
        }

        private boolean parseSigned(byte[] raw) {
            if (raw.length < MRCP2_SIGNED_HDR) {
                return false;
            }
            int flags = Xxh64.le32(raw, 12);
            long total = Xxh64.le64(raw, 16);
            if (flags != MRCP2_FLAG_BLAKE3 || total != raw.length
                || (total & (MRCP2_ALIGN - 1L)) != 0L
                || Xxh64.le32(raw, 84) != 0 || Xxh64.le64(raw, 88) != 0L) {
                return false;
            }
            Blake3.Hasher hasher = new Blake3.Hasher();
            hasher.update(raw, 0, MRCP2_DIGEST_OFF);
            if (raw.length > MRCP2_SIGNED_HDR) {
                hasher.update(raw, MRCP2_SIGNED_HDR, raw.length - MRCP2_SIGNED_HDR);
            }
            byte[] digest = hasher.digest();
            if (!Blake3.constantTimeEquals(digest, 0, raw, MRCP2_DIGEST_OFF, Blake3.DIGEST_LEN)) {
                throw new IllegalArgumentException("signed MRCP2 BLAKE3 digest mismatch");
            }
            long recCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 8));
            long ingCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
            long outCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
            long recOff = Integer.toUnsignedLong(Xxh64.le32(raw, 32));
            long ingOff = Integer.toUnsignedLong(Xxh64.le32(raw, 36));
            long outOff = Integer.toUnsignedLong(Xxh64.le32(raw, 40));
            long patOff = Integer.toUnsignedLong(Xxh64.le32(raw, 44));
            long patCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 48));
            checkSpan(recOff, recCnt, MRCP2_REC_STRIDE, total);
            checkSpan(ingOff, ingCnt, MRCP2_ING_STRIDE, total);
            checkSpan(outOff, outCnt, MRCP2_OUT_STRIDE, total);
            checkSpan(patOff, patCnt, MRCP2_PAT_STRIDE, total);

            for (int i = 0; i < (int) recCnt; i++) {
                int ro = (int) recOff + i * MRCP2_REC_STRIDE;
                int rid = Xxh64.le32(raw, ro);
                int rtype = raw[ro + 14] & 0xFF;
                long catHash = Xxh64.le64(raw, ro + 24);
                long inOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 32));
                int inLen = (raw[ro + 36] & 0xFF) | ((raw[ro + 37] & 0xFF) << 8);
                int outLen = (raw[ro + 38] & 0xFF) | ((raw[ro + 39] & 0xFF) << 8);
                long oOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 40));
                int patIdx = Xxh64.le32(raw, ro + 44);
                if (inOff > ingCnt || inLen > ingCnt - inOff || oOff > outCnt || outLen > outCnt - oOff) {
                    throw new IllegalArgumentException("signed MRCP2 recipe span out of bounds");
                }
                ResolvedJeiRecipe resolved = decodeSignedRecipe(
                    raw, rtype, ingOff, inOff, inLen, patOff, patCnt, patIdx
                );
                if (resolved != null) {
                    Integer key = Integer.valueOf(rid);
                    if (!byId.containsKey(key)) {
                        byId.put(key, new MrcpJeiEntry(rtype, catHash, resolved));
                    }
                }
            }
            return true;
        }

        private static ResolvedJeiRecipe decodeSignedRecipe(
            byte[] raw, int rtype, long ingOff, long inOff, int inLen, long patOff, long patCnt, int patIdx
        ) {
            if (rtype == 0) {
                long patIdxU = Integer.toUnsignedLong(patIdx);
                if (patIdx == MRCP2_NO_PATTERN || patIdxU >= patCnt) {
                    return null;
                }
                int po = (int) (patOff + patIdxU * MRCP2_PAT_STRIDE);
                int gw = raw[po] & 0xFF;
                int gh = raw[po + 1] & 0xFF;
                int tagMask = (raw[po + 4] & 0xFF) | ((raw[po + 5] & 0xFF) << 8);
                if (gw < 1 || gw > 3 || gh < 1 || gh > 3) {
                    return null;
                }
                int n = gw * gh;
                VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[n];
                for (int c = 0; c < n; c++) {
                    if ((tagMask & (1 << c)) != 0) {
                        return null;
                    }
                    long key = Xxh64.le64(raw, po + 8 + c * 8);
                    slots[c] = key == 0L
                        ? VanillaJeiTransferBridge.RecipeSlot.empty(c)
                        : VanillaJeiTransferBridge.RecipeSlot.exact(c, key, 1);
                }
                return new ResolvedJeiRecipe(slots, gw, gh);
            }
            if (inLen <= 0 || inLen > 64) {
                return null;
            }
            VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[inLen];
            for (int k = 0; k < inLen; k++) {
                int io = (int) (ingOff + (inOff + k) * MRCP2_ING_STRIDE);
                long key = Xxh64.le64(raw, io);
                long countL = Xxh64.le64(raw, io + 8);
                int iflags = raw[io + 16] & 0xFF;
                int slotIdx = raw[io + 17] & 0xFF;
                if ((iflags & MRCP2_ING_FLAG_IS_TAG) != 0 || key == 0L || countL <= 0L) {
                    return null;
                }
                int count = (int) Math.min((long) VanillaJeiTransferBridge.DEFAULT_MAX_STACK, countL);
                int localIdx = (slotIdx != MRCP2_SLOT_ANY && slotIdx < 64) ? slotIdx : k;
                slots[k] = VanillaJeiTransferBridge.RecipeSlot.exact(localIdx, key, count);
            }
            return new ResolvedJeiRecipe(slots, 0, 0);
        }

        private boolean parseCompact(byte[] raw) {
            long n = raw.length;
            if (n < MRCP2_COMPACT_MIN || Xxh64.le32(raw, 56) != MRCP2_COMPACT_HDR) {
                return false;
            }
            long rn = Integer.toUnsignedLong(Xxh64.le32(raw, 8));
            long sln = Integer.toUnsignedLong(Xxh64.le32(raw, 12));
            long an = Integer.toUnsignedLong(Xxh64.le32(raw, 16));
            long on = Integer.toUnsignedLong(Xxh64.le32(raw, 20));
            long shn = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
            long okn = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
            long oen = Integer.toUnsignedLong(Xxh64.le32(raw, 32));
            long ikn = Integer.toUnsignedLong(Xxh64.le32(raw, 36));
            long ien = Integer.toUnsignedLong(Xxh64.le32(raw, 40));
            long pln = Integer.toUnsignedLong(Xxh64.le32(raw, 44));
            long cur = MRCP2_COMPACT_HDR;
            if (rn > 1_000_000L || rn > (n - cur) / MRCP2_COMPACT_REC_STRIDE) {
                throw new IllegalArgumentException("compact MRCP2 recipes span out of bounds");
            }
            long slotsOff = cur + rn * MRCP2_COMPACT_REC_STRIDE;
            if (sln > (n - slotsOff) / MRCP2_COMPACT_SLOT_STRIDE) {
                throw new IllegalArgumentException("compact MRCP2 slots span out of bounds");
            }
            long atomsOff = slotsOff + sln * MRCP2_COMPACT_SLOT_STRIDE;
            if (an > (n - atomsOff) / MRCP2_COMPACT_ATOM_STRIDE) {
                throw new IllegalArgumentException("compact MRCP2 atoms span out of bounds");
            }
            long outsOff = atomsOff + an * MRCP2_COMPACT_ATOM_STRIDE;
            if (on > (n - outsOff) / MRCP2_COMPACT_OUT_STRIDE) {
                throw new IllegalArgumentException("compact MRCP2 outputs span out of bounds");
            }
            long shapedOff = outsOff + on * MRCP2_COMPACT_OUT_STRIDE;
            if (shn > (n - shapedOff) / MRCP2_COMPACT_SHAPED_STRIDE) {
                throw new IllegalArgumentException("compact MRCP2 shaped span out of bounds");
            }
            long okKeysOff = shapedOff + shn * MRCP2_COMPACT_SHAPED_STRIDE;
            if (okn > (n - okKeysOff) / 8L) {
                throw new IllegalArgumentException("compact MRCP2 output CSR keys out of bounds");
            }
            long okOffsOff = okKeysOff + okn * 8L;
            if (okn + 1L > (n - okOffsOff) / 4L) {
                throw new IllegalArgumentException("compact MRCP2 output CSR offsets out of bounds");
            }
            long okEdgesOff = okOffsOff + (okn + 1L) * 4L;
            if (oen > (n - okEdgesOff) / 4L) {
                throw new IllegalArgumentException("compact MRCP2 output CSR edges out of bounds");
            }
            long ikKeysOff = okEdgesOff + oen * 4L;
            if (ikn > (n - ikKeysOff) / 8L) {
                throw new IllegalArgumentException("compact MRCP2 input CSR keys out of bounds");
            }
            long ikOffsOff = ikKeysOff + ikn * 8L;
            if (ikn + 1L > (n - ikOffsOff) / 4L) {
                throw new IllegalArgumentException("compact MRCP2 input CSR offsets out of bounds");
            }
            long ikEdgesOff = ikOffsOff + (ikn + 1L) * 4L;
            if (ien > (n - ikEdgesOff) / 4L) {
                throw new IllegalArgumentException("compact MRCP2 input CSR edges out of bounds");
            }
            long payloadOff = ikEdgesOff + ien * 4L;
            long declaredPayloadOff = Integer.toUnsignedLong(Xxh64.le32(raw, 60));
            if (declaredPayloadOff != payloadOff || pln != n - payloadOff) {
                throw new IllegalArgumentException("compact MRCP2 payload offset mismatch");
            }
            for (int i = 0; i < (int) rn; i++) {
                int ro = (int) (MRCP2_COMPACT_HDR + (long) i * MRCP2_COMPACT_REC_STRIDE);
                long idHash = Xxh64.le64(raw, ro);
                long typeHash = Xxh64.le64(raw, ro + 8);
                long inOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 16));
                int shapedIdx = Xxh64.le32(raw, ro + 24);
                int kind = raw[ro + 48] & 0xFF;
                int inLen = raw[ro + 49] & 0xFF;
                if (inOff > sln || inLen > sln - inOff) {
                    throw new IllegalArgumentException("compact MRCP2 recipe input span out of bounds");
                }
                int mrcpType = kind == 8 ? 7 : (kind == 9 ? 10 : kind);
                ResolvedJeiRecipe resolved = decodeCompactRecipe(
                    raw, mrcpType, slotsOff, sln, atomsOff, an, shapedOff, shn, inOff, inLen, shapedIdx
                );
                MrcpJeiEntry entry = resolved != null ? new MrcpJeiEntry(mrcpType, typeHash, resolved) : null;
                byIndex.add(entry);
                if (entry != null) {
                    Integer key = Integer.valueOf((int) idHash);
                    if (!byId.containsKey(key)) {
                        byId.put(key, entry);
                    }
                }
            }
            return true;
        }

        private static ResolvedJeiRecipe decodeCompactRecipe(
            byte[] raw,
            int mrcpType,
            long slotsOff,
            long sln,
            long atomsOff,
            long an,
            long shapedOff,
            long shn,
            long inOff,
            int inLen,
            int shapedIdx
        ) {
            if (mrcpType == 0) {
                long shIdxU = Integer.toUnsignedLong(shapedIdx);
                if (shapedIdx == MRCP2_NO_PATTERN || shIdxU >= shn) {
                    return null;
                }
                int po = (int) (shapedOff + shIdxU * MRCP2_COMPACT_SHAPED_STRIDE);
                int gw = raw[po] & 0xFF;
                int gh = raw[po + 1] & 0xFF;
                if (gw < 1 || gw > 3 || gh < 1 || gh > 3) {
                    return null;
                }
                int cells = gw * gh;
                VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[cells];
                for (int c = 0; c < cells; c++) {
                    int localSlot = Xxh64.le32(raw, po + 4 + c * 4);
                    if (localSlot == MRCP2_NO_PATTERN) {
                        slots[c] = VanillaJeiTransferBridge.RecipeSlot.empty(c);
                    } else if (localSlot < 0 || localSlot >= inLen) {
                        return null;
                    } else {
                        VanillaJeiTransferBridge.RecipeSlot rs = decodeCompactSlot(
                            raw, slotsOff, sln, atomsOff, an, inOff + localSlot, c
                        );
                        if (rs == null) {
                            return null;
                        }
                        slots[c] = rs;
                    }
                }
                return new ResolvedJeiRecipe(slots, gw, gh);
            }
            if (inLen <= 0 || inLen > 64) {
                return null;
            }
            VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[inLen];
            for (int k = 0; k < inLen; k++) {
                int so = (int) (slotsOff + (inOff + k) * MRCP2_COMPACT_SLOT_STRIDE);
                int slotIdx = raw[so + 6] & 0xFF;
                int localIdx = slotIdx < 64 ? slotIdx : k;
                VanillaJeiTransferBridge.RecipeSlot rs = decodeCompactSlot(
                    raw, slotsOff, sln, atomsOff, an, inOff + k, localIdx
                );
                if (rs == null) {
                    return null;
                }
                slots[k] = rs;
            }
            return new ResolvedJeiRecipe(slots, 0, 0);
        }

        private static VanillaJeiTransferBridge.RecipeSlot decodeCompactSlot(
            byte[] raw, long slotsOff, long sln, long atomsOff, long an, long globalSlot, int localIdx
        ) {
            if (globalSlot < 0L || globalSlot >= sln) {
                return null;
            }
            int so = (int) (slotsOff + globalSlot * MRCP2_COMPACT_SLOT_STRIDE);
            long atomOff = Integer.toUnsignedLong(Xxh64.le32(raw, so));
            int atomLen = (raw[so + 4] & 0xFF) | ((raw[so + 5] & 0xFF) << 8);
            if (atomLen <= 0 || atomOff > an || atomLen > an - atomOff) {
                return null;
            }
            long[] hashes = new long[atomLen];
            int count = 1;
            for (int i = 0; i < atomLen; i++) {
                int ao = (int) (atomsOff + (atomOff + i) * MRCP2_COMPACT_ATOM_STRIDE);
                long idHash = Xxh64.le64(raw, ao);
                int akind = raw[ao + 8] & 0xFF;
                long acount = Integer.toUnsignedLong(Xxh64.le32(raw, ao + 12));
                if (akind != MRCP2_COMPACT_ATOM_ITEM || idHash == 0L) {
                    return null;
                }
                hashes[i] = idHash;
                if (i == 0 && acount > 0L) {
                    count = (int) Math.min((long) VanillaJeiTransferBridge.DEFAULT_MAX_STACK, acount);
                }
            }
            return atomLen == 1
                ? VanillaJeiTransferBridge.RecipeSlot.exact(localIdx, hashes[0], count)
                : VanillaJeiTransferBridge.RecipeSlot.anyOf(localIdx, hashes, count);
        }

        private static void checkSpan(long off, long count, int stride, long total) {
            if (count == 0L) {
                if (off != 0L && (off < MRCP2_SIGNED_HDR || (off & (MRCP2_ALIGN - 1L)) != 0L || off > total)) {
                    throw new IllegalArgumentException("signed MRCP2 empty table offset invalid");
                }
                return;
            }
            if (count > 1_000_000L || off < MRCP2_SIGNED_HDR || (off & (MRCP2_ALIGN - 1L)) != 0L) {
                throw new IllegalArgumentException("signed MRCP2 table misaligned or too large");
            }
            long bytes = count * (long) stride;
            if (off > total || bytes > total - off) {
                throw new IllegalArgumentException("signed MRCP2 table span out of bounds");
            }
        }
    }

    /**
     * Decodes a {@code JUT1} (24 B), {@code JUT2} (32 B), or {@code JUP1} (36 B) JEI utility payload
     * and executes it through {@link VanillaJeiTransferBridge#executeUtility} respecting
     * {@link #isJeiCheatEnabled()} and the fail-closed OP level 2 / Creative gate.
     *
     * <p>{@code JUT2} payloads decode through {@link VanillaJeiTransferBridge.UtilityRequest#decodeJut2},
     * preserving {@code key}, {@code count}, and {@code metaId} (dropping {@code kind}, {@code target},
     * and {@code hotbarSlot} until {@link VanillaJeiTransferBridge.UtilityOps} supports extended placement).
     */
    public VanillaJeiTransferBridge.UtilityResult dispatchJeiUtility(
        byte[] payload,
        int off,
        int len,
        Object player,
        Object menu,
        VanillaJeiTransferBridge.ItemIdentityResolver itemResolver,
        ClassLoader loader
    ) {
        final VanillaJeiTransferBridge.UtilityRequest req;
        try {
            if (len == VanillaJeiTransferBridge.UTILITY_PKT_BYTES) {
                req = VanillaJeiTransferBridge.UtilityEnvelope.decode(payload, off, len).request;
            } else if (len == VanillaJeiTransferBridge.UTILITY_GIVE_EX_BYTES) {
                req = VanillaJeiTransferBridge.UtilityRequest.decodeJut2(payload, off, len);
            } else if (len == VanillaJeiTransferBridge.UTILITY_PACKET_BYTES) {
                req = VanillaJeiTransferBridge.UtilityRequest.decodeJut1(payload, off, len);
            } else {
                diagRing.warn("JEI_UTILITY_BAD_PAYLOAD", "Invalid JEI utility payload length: " + len);
                return new VanillaJeiTransferBridge.UtilityResult(
                    VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST,
                    null,
                    "Invalid utility payload length: " + len
                );
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            diagRing.warn("JEI_UTILITY_BAD_PAYLOAD", "Rejected JEI utility payload: " + e.getMessage());
            return new VanillaJeiTransferBridge.UtilityResult(
                VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST, null, e.getMessage()
            );
        }
        if (player == null) {
            diagRing.warn("JEI_UTILITY_NO_PLAYER", "Rejected JEI utility action=" + req.action + ": player is null");
            return new VanillaJeiTransferBridge.UtilityResult(
                VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE, req.action, "Player unavailable"
            );
        }
        ClassLoader useCl = loader != null ? loader : player.getClass().getClassLoader();
        VanillaJeiTransferBridge.ReflectiveHandles handles = jeiTransferHandles(useCl);
        if (handles == null) {
            return new VanillaJeiTransferBridge.UtilityResult(
                VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE, req.action, "Utility handles unavailable"
            );
        }
        VanillaJeiTransferBridge.ReflectiveUtilityOps ops = new VanillaJeiTransferBridge.ReflectiveUtilityOps(
            handles, player, menu, itemResolver, diagRing
        );
        VanillaJeiTransferBridge.UtilityResult res =
            VanillaJeiTransferBridge.executeUtility(ops, req, this.jeiCheatEnabled);
        if (res.statusCode == VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN) {
            diagRing.warn("JEI_UTILITY_DENIED", "Denied JEI utility action=" + req.action + ": " + res.message);
        }
        return res;
    }

    /** Extracts raw bytes from a custom payload object ({@code byte[]}, {@code ByteBuffer}, or Netty {@code ByteBuf}). */
    static byte[] extractRawPayloadBytes(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof byte[]) {
            return (byte[]) raw;
        }
        if (raw instanceof ByteBuffer) {
            ByteBuffer bb = ((ByteBuffer) raw).duplicate();
            byte[] out = new byte[bb.remaining()];
            bb.get(out);
            return out;
        }
        Class<?> cls = raw.getClass();
        String name = cls.getName();
        if (name.startsWith("io.netty.buffer.")) {
            try {
                Method mReadable = cls.getMethod("readableBytes");
                Method mReaderIdx = cls.getMethod("readerIndex");
                Method mGetBytes = cls.getMethod("getBytes", int.class, byte[].class);
                int n = ((Integer) mReadable.invoke(raw)).intValue();
                if (n < 0 || (long) n > HostAbi.PACKET_MAX_PAYLOAD_BYTES) {
                    return null;
                }
                int idx = ((Integer) mReaderIdx.invoke(raw)).intValue();
                byte[] out = new byte[n];
                if (n > 0) {
                    mGetBytes.invoke(raw, Integer.valueOf(idx), out);
                }
                return out;
            } catch (Exception | LinkageError e) {
                return null;
            }
        }
        return null;
    }

    public SoundCommandQueue soundQueue() { return soundQueue; }
    public SoundCommandQueue.SoundPlayer soundPlayer() { return soundPlayer; }
    public int activeScreenPlayer() { return activeScreenPlayer; }
    public int activeScreenId() { return activeScreenId; }
    public int activeScreenDim() { return activeScreenDim; }
    public long activeScreenPos64() { return activeScreenPos64; }
    public boolean isActiveScreenOpen() { return activeScreenOpen; }
    public VesselAotRuntime.StartupDeduplicator startupDeduplicator() { return startupDeduplicator; }
    public VirtualPackV2 getVirtualPack() { return virtualPack; }
    public ProxyBlockFactory.StatePropTable blockStateProps() { return blockStateProps; }

    /** Returns the active version-matched {@link ComponentInternBridge.StackSerializer} ({@code Legacy1710Serializer} on 1.7.10, {@code ModernComponentSerializer} on 1.21.1/26.1.2). */
    public ComponentInternBridge.StackSerializer<?> componentSerializer() {
        return legacyComponentSerializer != null ? legacyComponentSerializer : modernComponentSerializer;
    }

    /** Returns the 1.7.10 NBT stack serializer, or {@code null} on modern Minecraft versions. */
    public McComponentSerializers.Legacy1710Serializer legacyComponentSerializer() {
        return legacyComponentSerializer;
    }

    /** Returns the 1.21.1/26.1.2 {@code DataComponentPatch} serializer, or {@code null} on 1.7.10. */
    public McComponentSerializers.ModernComponentSerializer modernComponentSerializer() {
        return modernComponentSerializer;
    }

    /** Installs a host-bound {@link McComponentSerializers.ModernComponentSerializer} on modern Minecraft versions. */
    public void bindModernComponentPatchBridge(
        McComponentSerializers.NbtOpsCodec nbtOpsCodec,
        McComponentSerializers.HostPatchBridge patchBridge
    ) {
        if (mcVersion == HostAbi.MC_1_7_10) {
            throw new IllegalStateException("Modern component serializer is unavailable on Minecraft 1.7.10");
        }
        McComponentSerializers.NbtOpsCodec codec =
            nbtOpsCodec != null ? nbtOpsCodec : McComponentSerializers.NbtOpsCodec.DEFAULT;
        this.modernComponentSerializer = new McComponentSerializers.ModernComponentSerializer(codec, patchBridge, diagRing);
        this.modernPatchBridgeBound = patchBridge != null;
    }

    /** Returns {@code true} when a live {@link McComponentSerializers.HostPatchBridge} has been bound. */
    public boolean hasModernComponentPatchBridge() {
        return modernPatchBridgeBound;
    }

    /** Encodes a host {@code DataComponentPatch} into canonical {@code MCP1} bytes when a host bridge is bound, or returns {@code null}. */
    public byte[] encodeHostComponentPatch(Object hostPatch) {
        McComponentSerializers.ModernComponentSerializer ser = modernComponentSerializer;
        if (hostPatch == null || ser == null || !modernPatchBridgeBound) {
            return null;
        }
        return ser.encodeComponents(McComponentSerializers.ModernStack.ofHostPatch(0L, 1, hostPatch));
    }

    /** Interns a 1.7.10 stack via {@link #legacyComponentSerializer()} into {@link #componentBridge()}. */
    public int internLegacyStack(McComponentSerializers.LegacyStack stack) {
        if (legacyComponentSerializer == null) {
            throw new IllegalStateException("Legacy 1.7.10 component serializer is unavailable for mc=" + mcVersion);
        }
        return componentBridge.internStack(stack, legacyComponentSerializer);
    }

    /** Decodes a 1.7.10 stack via {@link #legacyComponentSerializer()} from {@link #componentBridge()}. */
    public McComponentSerializers.LegacyStack decodeLegacyStack(long itemHash, int count, int metaId) {
        if (legacyComponentSerializer == null) {
            throw new IllegalStateException("Legacy 1.7.10 component serializer is unavailable for mc=" + mcVersion);
        }
        return componentBridge.decodeStack(itemHash, count, metaId, legacyComponentSerializer);
    }

    /** Interns a modern 1.21.1/26.1.2 stack via {@link #modernComponentSerializer()} into {@link #componentBridge()}. */
    public int internModernStack(McComponentSerializers.ModernStack stack) {
        McComponentSerializers.ModernComponentSerializer ser = modernComponentSerializer;
        if (ser == null) {
            throw new IllegalStateException("Modern component serializer is unavailable for mc=" + mcVersion);
        }
        return componentBridge.internStack(stack, ser);
    }

    /** Decodes a modern 1.21.1/26.1.2 stack via {@link #modernComponentSerializer()} from {@link #componentBridge()}. */
    public McComponentSerializers.ModernStack decodeModernStack(long itemHash, int count, int metaId) {
        McComponentSerializers.ModernComponentSerializer ser = modernComponentSerializer;
        if (ser == null) {
            throw new IllegalStateException("Modern component serializer is unavailable for mc=" + mcVersion);
        }
        return componentBridge.decodeStack(itemHash, count, metaId, ser);
    }

    /** Returns the off-heap {@code ChunkIngestRing}, lazily allocating the default 8 MiB ring via {@link ChunkIngestBridge}. */
    public OffHeapRegion chunkIngestRing() {
        OffHeapRegion ring = chunkIngestRing;
        if (ring != null) {
            return ring;
        }
        return initChunkIngestRing(ChunkIngestBridge.DEFAULT_RING_CAPACITY);
    }

    /** Alias for {@link #chunkIngestRing()}. */
    public OffHeapRegion getChunkIngestRing() {
        return chunkIngestRing();
    }

    /** Allocates and initializes the off-heap {@code ChunkIngestRing} with {@code dataCapacity} bytes if not yet allocated. */
    public OffHeapRegion initChunkIngestRing(long dataCapacity) {
        synchronized (chunkIngestLock) {
            if (shutdownDone) {
                throw new IllegalStateException("HostCoreRuntime has already been shut down");
            }
            if (chunkIngestRing != null) {
                long existingCap = ChunkIngestBridge.capacity(chunkIngestRing);
                if (existingCap != dataCapacity) {
                    throw new IllegalStateException(
                        "ChunkIngestRing already allocated with capacity=" + existingCap + ", requested=" + dataCapacity
                    );
                }
                return chunkIngestRing;
            }
            OffHeapRegion allocated = ChunkIngestBridge.allocateRing(backend, dataCapacity);
            chunkIngestRing = allocated;
            hostFrame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, allocated.address());
            return allocated;
        }
    }

    /** Returns the {@code ChunkIngestRing} if already allocated, or {@code null} without allocating. */
    public OffHeapRegion chunkIngestRingIfAllocated() {
        return chunkIngestRing;
    }

    /** Returns the native base address of the {@code ChunkIngestRing}, or {@code 0L} when unallocated or unpinned. */
    public long chunkIngestRingAddress() {
        OffHeapRegion ring = chunkIngestRing;
        return ring != null ? ring.address() : 0L;
    }

    /** Resets the {@code ChunkIngestRing} cursors when allocated. */
    public void resetChunkIngestRing() {
        synchronized (chunkIngestConsumerLock) {
            OffHeapRegion ring = chunkIngestRing;
            if (ring != null) {
                ChunkIngestBridge.resetRing(ring);
            }
        }
    }

    /**
     * Discards unread {@code ChunkIngestRing} records at a world boundary by temporarily
     * unpublishing {@code HF_MAIN_CHUNK_BUF_ADDR} and advancing {@code TAIL} to the published
     * {@code HEAD} without modifying producer-owned {@code HEAD} or {@code DROPPED}. Serialized
     * with all chunk-ingest consumers via {@link #chunkIngestConsumerLock} so an in-flight drain
     * cannot overwrite the advanced {@code TAIL} with an earlier per-record cursor.
     */
    private void discardPendingChunkIngestRecords(boolean markPendingWorldLoad) {
        synchronized (chunkIngestConsumerLock) {
            synchronized (chunkIngestLock) {
                OffHeapRegion ring = this.chunkIngestRing;
                if (ring != null) {
                    OffHeapRegion frame = this.hostFrame;
                    long addr = ring.address();
                    boolean unpublished = false;
                    if (frame != null && addr != 0L && !shutdownDone
                            && frame.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR) == addr) {
                        frame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0L);
                        unpublished = true;
                    }
                    try {
                        long cap = ChunkIngestBridge.capacity(ring);
                        long head = ring.loadLongAcquire(ChunkIngestBridge.RING_OFF_HEAD);
                        long tail = ring.loadLongAcquire(ChunkIngestBridge.RING_OFF_TAIL);
                        long used = head - tail;
                        if (used != 0L
                                && (head & 7L) == 0L
                                && (tail & 7L) == 0L
                                && Long.compareUnsigned(used, cap) <= 0) {
                            ring.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, head);
                        }
                    } finally {
                        if (unpublished && !shutdownDone && this.chunkIngestRing == ring && this.hostFrame == frame) {
                            frame.storeLongRelease(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, addr);
                        }
                    }
                }
                this.pendingWorldLoadChunkIngest = markPendingWorldLoad && !shutdownDone;
            }
        }
    }

    /** Reads the next {@link ChunkIngestBridge.SectionRecord} if the ring is allocated and non-empty. */
    public boolean readChunkSection(ChunkIngestBridge.SectionRecord out) {
        synchronized (chunkIngestConsumerLock) {
            OffHeapRegion ring = chunkIngestRing;
            return ring != null && ChunkIngestBridge.readSection(ring, out);
        }
    }

    /**
     * Isolated nested class referencing {@code com.marrow.bridge.MarrowBridge} so
     * {@link HostCoreRuntime} can be loaded (for example during {@code --self-test})
     * before the bridge JAR is linked onto the bootstrap classpath.
     */
    private static final class LazyGbufferGlCallbacks implements ShaderGbufferBridge.GlCallbacks {
        private final int mcVersion;
        private final HostDiagRing diag;
        private volatile ShaderGbufferBridge.GlCallbacks delegate;
        private volatile boolean bindAttempted;
        private volatile boolean boundWithClient;

        LazyGbufferGlCallbacks(int mcVersion, HostDiagRing diag) {
            this.mcVersion = mcVersion;
            this.diag = diag;
        }

        boolean isBoundFor(Object clientInstance) {
            boolean hasClient = clientInstance != null;
            if (delegate != null && boundWithClient) {
                return true;
            }
            return bindAttempted && (!hasClient || boundWithClient);
        }

        synchronized void setDelegateForTest(ShaderGbufferBridge.GlCallbacks cb) {
            this.delegate = cb;
            this.bindAttempted = (cb != null);
            this.boundWithClient = (cb != null);
        }

        synchronized void ensureBound(Object clientInstance) {
            boolean hasClient = clientInstance != null;
            if (delegate != null && boundWithClient) {
                return;
            }
            if (bindAttempted && (!hasClient || boundWithClient)) {
                return;
            }
            bindAttempted = true;
            if (hasClient) {
                boundWithClient = true;
            }
            ClassLoader cl = hasClient
                ? clientInstance.getClass().getClassLoader()
                : Thread.currentThread().getContextClassLoader();
            ShaderGbufferBridge.GlCallbacks bound = mcVersion == HostAbi.MC_1_7_10
                ? ShaderGbufferBridge.Lwjgl2GlCallbacks.bind(cl, diag)
                : ShaderGbufferBridge.Lwjgl3GlCallbacks.bind(cl, diag);
            if (bound != null) {
                delegate = bound;
            }
        }

        synchronized void reset() {
            delegate = null;
            bindAttempted = false;
            boundWithClient = false;
        }

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.bindFramebuffer(target, framebuffer);
            }
        }

        @Override
        public void drawBuffers(int[] buffers) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.drawBuffers(buffers);
            }
        }

        @Override
        public void useProgram(int program) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.useProgram(program);
            }
        }

        @Override
        public void viewport(int x, int y, int width, int height) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.viewport(x, y, width, height);
            }
        }

        @Override
        public void activeTexture(int textureUnit) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.activeTexture(textureUnit);
            }
        }

        @Override
        public void bindTexture2D(int texture) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.bindTexture2D(texture);
            }
        }

        @Override
        public void blitDepth(int srcFbo, int dstFbo, int srcWidth, int srcHeight, int dstWidth, int dstHeight) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.blitDepth(srcFbo, dstFbo, srcWidth, srcHeight, dstWidth, dstHeight);
            }
        }

        @Override
        public int getBoundFramebuffer() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getBoundFramebuffer() : 0;
        }

        @Override
        public int getBoundReadFramebuffer() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getBoundReadFramebuffer() : 0;
        }

        @Override
        public int genFramebuffer() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.genFramebuffer() : 0;
        }

        @Override
        public void deleteFramebuffer(int framebuffer) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.deleteFramebuffer(framebuffer);
            }
        }

        @Override
        public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.framebufferTexture2D(target, attachment, textarget, texture, level);
            }
        }

        @Override
        public int getBoundProgram() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getBoundProgram() : 0;
        }

        @Override
        public boolean getViewport(int[] out4) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null && d.getViewport(out4);
        }

        @Override
        public int getUniformLocation(int program, String name) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getUniformLocation(program, name) : -1;
        }

        @Override
        public void uniformMatrix4fv(int location, int count, boolean transpose, float[] matrices) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniformMatrix4fv(location, count, transpose, matrices);
            }
        }

        @Override
        public void uniform1i(int location, int value) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniform1i(location, value);
            }
        }

        @Override
        public void uniform2i(int location, int v0, int v1) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniform2i(location, v0, v1);
            }
        }

        @Override
        public void uniform1f(int location, float value) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniform1f(location, value);
            }
        }

        @Override
        public void uniform3f(int location, float x, float y, float z) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniform3f(location, x, y, z);
            }
        }

        @Override
        public void uniform4f(int location, float x, float y, float z, float w) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniform4f(location, x, y, z, w);
            }
        }

        @Override
        public void uniformMatrix3fv(int location, boolean transpose, float[] mat9) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.uniformMatrix3fv(location, transpose, mat9);
            }
        }

        @Override
        public boolean hasExtendedGlOps() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null && d.hasExtendedGlOps();
        }

        @Override
        public void clearColor(float r, float g, float b, float a) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.clearColor(r, g, b, a);
            }
        }

        @Override
        public void clearDepth(double depth) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.clearDepth(depth);
            }
        }

        @Override
        public void clear(int mask) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.clear(mask);
            }
        }

        @Override
        public void colorMask(boolean r, boolean g, boolean b, boolean a) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.colorMask(r, g, b, a);
            }
        }

        @Override
        public void depthMask(boolean flag) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.depthMask(flag);
            }
        }

        @Override
        public void setGlCapEnabled(int cap, boolean enabled) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.setGlCapEnabled(cap, enabled);
            }
        }

        @Override
        public boolean isGlCapEnabled(int cap) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null && d.isGlCapEnabled(cap);
        }

        @Override
        public boolean supportsIndexedGlCaps() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null && d.supportsIndexedGlCaps();
        }

        @Override
        public boolean isGlCapEnabledIndexed(int cap, int index) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d == null) {
                throw new UnsupportedOperationException("Indexed GL capability queries are unsupported");
            }
            return d.isGlCapEnabledIndexed(cap, index);
        }

        @Override
        public void setGlCapEnabledIndexed(int cap, int index, boolean enabled) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d == null) {
                throw new UnsupportedOperationException("Indexed GL capability toggles are unsupported");
            }
            d.setGlCapEnabledIndexed(cap, index, enabled);
        }

        @Override
        public void getColorWriteMask(boolean[] out4) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.getColorWriteMask(out4);
            }
        }

        @Override
        public boolean getDepthWriteMask() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d == null || d.getDepthWriteMask();
        }

        @Override
        public void getClearColor(float[] out4) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.getClearColor(out4);
            }
        }

        @Override
        public double getClearDepth() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getClearDepth() : 1.0d;
        }

        @Override
        public int getGlInteger(int pname) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getGlInteger(pname) : 0;
        }

        @Override
        public int getFramebufferAttachmentObjectType(int target, int attachment) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getFramebufferAttachmentObjectType(target, attachment) : -1;
        }

        @Override
        public int genTexture() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.genTexture() : 0;
        }

        @Override
        public void deleteTexture(int texture) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.deleteTexture(texture);
            }
        }

        @Override
        public void texImage2D(
                int target, int level, int internalFormat, int width, int height,
                int format, int type, ByteBuffer pixels) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.texImage2D(target, level, internalFormat, width, height, format, type, pixels);
            }
        }

        @Override
        public void texParameteri(int target, int pname, int param) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.texParameteri(target, pname, param);
            }
        }

        @Override
        public void pixelStorei(int pname, int param) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.pixelStorei(pname, param);
            }
        }

        @Override
        public int getTexLevelParameteri(int target, int level, int pname) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.getTexLevelParameteri(target, level, pname) : 0;
        }

        @Override
        public int genVertexArray() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.genVertexArray() : 0;
        }

        @Override
        public void deleteVertexArray(int vao) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.deleteVertexArray(vao);
            }
        }

        @Override
        public void bindVertexArray(int vao) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.bindVertexArray(vao);
            }
        }

        @Override
        public int genBuffer() {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            return d != null ? d.genBuffer() : 0;
        }

        @Override
        public void deleteBuffer(int buffer) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.deleteBuffer(buffer);
            }
        }

        @Override
        public void bindBuffer(int target, int buffer) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.bindBuffer(target, buffer);
            }
        }

        @Override
        public void bufferData(int target, ByteBuffer data, int usage) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.bufferData(target, data, usage);
            }
        }

        @Override
        public void enableVertexAttribArray(int index) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.enableVertexAttribArray(index);
            }
        }

        @Override
        public void vertexAttribPointer(
                int index, int size, int type, boolean normalized, int stride, long pointerOffset) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.vertexAttribPointer(index, size, type, normalized, stride, pointerOffset);
            }
        }

        @Override
        public void vertexAttrib4f(int index, float x, float y, float z, float w) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.vertexAttrib4f(index, x, y, z, w);
            }
        }

        @Override
        public void drawArrays(int mode, int first, int count) {
            ShaderGbufferBridge.GlCallbacks d = delegate;
            if (d != null) {
                d.drawArrays(mode, first, count);
            }
        }
    }

    private static final String[] CANONICAL_VANILLA_EFFECTS = new String[] {
        null,
        "minecraft:speed",
        "minecraft:slowness",
        "minecraft:haste",
        "minecraft:mining_fatigue",
        "minecraft:strength",
        "minecraft:instant_health",
        "minecraft:instant_damage",
        "minecraft:jump_boost",
        "minecraft:nausea",
        "minecraft:regeneration",
        "minecraft:resistance",
        "minecraft:fire_resistance",
        "minecraft:water_breathing",
        "minecraft:invisibility",
        "minecraft:blindness",
        "minecraft:night_vision",
        "minecraft:hunger",
        "minecraft:weakness",
        "minecraft:poison",
        "minecraft:wither",
        "minecraft:health_boost",
        "minecraft:absorption",
        "minecraft:saturation",
        "minecraft:glowing",
        "minecraft:levitation",
        "minecraft:luck",
        "minecraft:unluck",
        "minecraft:slow_falling",
        "minecraft:conduit_power",
        "minecraft:dolphins_grace",
        "minecraft:bad_omen",
        "minecraft:hero_of_the_village",
        "minecraft:darkness"
    };

    /**
     * Translates a canonical 1-based status effect ID from {@code combat.EFFECT_*} into its
     * vanilla resource key (for example {@code 1 -> "minecraft:speed"}). Returns {@code null} for
     * {@code EFFECT_NONE} ({@code 0}) and any unknown or out-of-range ID.
     */
    static String canonicalVanillaEffectId(int effectId) {
        if (effectId <= 0 || effectId >= CANONICAL_VANILLA_EFFECTS.length) {
            return null;
        }
        return CANONICAL_VANILLA_EFFECTS[effectId];
    }

    static boolean mcntTableNonEmpty(byte[] sec, int tableIdx) {
        if (sec == null || tableIdx < 0 || tableIdx >= ProxyEntityFactory.MCNT_TABLE_COUNT
            || sec.length < ProxyEntityFactory.MCNT_HEADER_AND_DIR_BYTES) {
            return false;
        }
        int dirBase = ProxyEntityFactory.MCNT_HEADER_BYTES + tableIdx * ProxyEntityFactory.MCNT_DIR_ENTRY_BYTES;
        return Xxh64.le32(sec, dirBase + 4) != 0;
    }

    static String normalizeContentId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.indexOf(':') >= 0 ? trimmed : ("minecraft:" + trimmed);
    }

    static List<ProxyEntityFactory.EntityDef> mergeMcntEntities(
        List<byte[]> validMcnts, HostDiagRing diag, String errCode
    ) {
        if (validMcnts == null || validMcnts.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, ProxyEntityFactory.EntityDef> merged = new LinkedHashMap<String, ProxyEntityFactory.EntityDef>();
        int offset = 0;
        for (int i = 0; i < validMcnts.size(); i++) {
            byte[] sec = validMcnts.get(i);
            if (!mcntTableNonEmpty(sec, ProxyEntityFactory.TBL_ENTITY)) {
                continue;
            }
            try {
                ProxyEntityFactory.EntityDef[] part = ProxyEntityFactory.parseEntities(sec, offset);
                for (int j = 0; j < part.length; j++) {
                    ProxyEntityFactory.EntityDef d = part[j];
                    if (d == null || d.id == null || d.id.isEmpty()) {
                        continue;
                    }
                    String key = normalizeContentId(d.id);
                    if (key == null) {
                        key = d.id;
                    }
                    if (!merged.containsKey(key)) {
                        merged.put(key, d);
                    }
                }
                offset += part.length;
            } catch (IllegalArgumentException e) {
                if (diag != null) {
                    diag.warn(errCode, "Invalid MCNT entity table: " + e.getMessage());
                }
            }
        }
        return merged.isEmpty()
            ? Collections.<ProxyEntityFactory.EntityDef>emptyList()
            : new ArrayList<ProxyEntityFactory.EntityDef>(merged.values());
    }

    static List<ProxyEntityFactory.EnchantmentDef> mergeMcntEnchantments(
        List<byte[]> validMcnts, HostDiagRing diag, String errCode
    ) {
        if (validMcnts == null || validMcnts.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, ProxyEntityFactory.EnchantmentDef> merged =
            new LinkedHashMap<String, ProxyEntityFactory.EnchantmentDef>();
        int offset = 0;
        for (int i = 0; i < validMcnts.size(); i++) {
            byte[] sec = validMcnts.get(i);
            if (!mcntTableNonEmpty(sec, ProxyEntityFactory.TBL_ENCHANTMENT)) {
                continue;
            }
            try {
                ProxyEntityFactory.EnchantmentDef[] part = ProxyEntityFactory.parseEnchantments(sec, offset);
                for (int j = 0; j < part.length; j++) {
                    ProxyEntityFactory.EnchantmentDef d = part[j];
                    if (d == null || d.id == null || d.id.isEmpty()) {
                        continue;
                    }
                    String key = normalizeContentId(d.id);
                    if (key == null) {
                        key = d.id;
                    }
                    if (!merged.containsKey(key)) {
                        merged.put(key, d);
                    }
                }
                offset += part.length;
            } catch (IllegalArgumentException e) {
                if (diag != null) {
                    diag.warn(errCode, "Invalid MCNT enchantment table: " + e.getMessage());
                }
            }
        }
        return merged.isEmpty()
            ? Collections.<ProxyEntityFactory.EnchantmentDef>emptyList()
            : new ArrayList<ProxyEntityFactory.EnchantmentDef>(merged.values());
    }

    /**
     * Collects custom {@code TBL_EFFECT} entries across mounted {@code MCNT} sections in the exact
     * order used by {@code rtw_resolve_mcnt_effect_id}: exact table index order when a single pack
     * declares effects, or deduplicated unsigned {@code idHash} ascending order when multiple packs
     * declare effects.
     */
    static List<ProxyEntityFactory.EffectDef> mergeMcntEffectsInRuntimeOrder(
        List<byte[]> validMcnts, HostDiagRing diag, String errCode
    ) {
        if (validMcnts == null || validMcnts.isEmpty()) {
            return Collections.emptyList();
        }
        int nonEmptyPacks = 0;
        ProxyEntityFactory.EffectDef[] singlePack = null;
        List<ProxyEntityFactory.EffectDef> all = null;
        for (int i = 0; i < validMcnts.size(); i++) {
            byte[] sec = validMcnts.get(i);
            if (!mcntTableNonEmpty(sec, ProxyEntityFactory.TBL_EFFECT)) {
                continue;
            }
            ProxyEntityFactory.EffectDef[] part;
            try {
                part = ProxyEntityFactory.parseEffects(sec, 0);
            } catch (IllegalArgumentException e) {
                if (diag != null) {
                    diag.warn(errCode, "Invalid MCNT effect table: " + e.getMessage());
                }
                continue;
            }
            if (part.length == 0) {
                continue;
            }
            nonEmptyPacks++;
            if (nonEmptyPacks == 1) {
                singlePack = part;
            } else {
                if (all == null) {
                    all = new ArrayList<ProxyEntityFactory.EffectDef>(singlePack.length + part.length);
                    for (int j = 0; j < singlePack.length; j++) {
                        all.add(singlePack[j]);
                    }
                }
                for (int j = 0; j < part.length; j++) {
                    all.add(part[j]);
                }
            }
        }
        if (nonEmptyPacks == 0) {
            return Collections.emptyList();
        }
        if (nonEmptyPacks == 1) {
            List<ProxyEntityFactory.EffectDef> out =
                new ArrayList<ProxyEntityFactory.EffectDef>(singlePack.length);
            for (int i = 0; i < singlePack.length; i++) {
                out.add(singlePack[i]);
            }
            return out;
        }
        Collections.sort(all, new Comparator<ProxyEntityFactory.EffectDef>() {
            @Override
            public int compare(ProxyEntityFactory.EffectDef a, ProxyEntityFactory.EffectDef b) {
                if (a == null && b == null) {
                    return 0;
                }
                if (a == null) {
                    return 1;
                }
                if (b == null) {
                    return -1;
                }
                return Long.compareUnsigned(a.idHash, b.idHash);
            }
        });
        List<ProxyEntityFactory.EffectDef> deduped = new ArrayList<ProxyEntityFactory.EffectDef>(all.size());
        Set<Long> seenHashes = new HashSet<Long>(all.size() * 2);
        for (int i = 0; i < all.size(); i++) {
            ProxyEntityFactory.EffectDef d = all.get(i);
            if (d != null && seenHashes.add(Long.valueOf(d.idHash))) {
                deduped.add(d);
            }
        }
        return deduped;
    }

    static List<HostKeybindBridge.KeybindSpec> mergeMcntKeybinds(
        List<byte[]> validMcnts, HostDiagRing diag, String errCode
    ) {
        if (validMcnts == null || validMcnts.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, HostKeybindBridge.KeybindSpec> merged =
            new LinkedHashMap<String, HostKeybindBridge.KeybindSpec>();
        for (int i = 0; i < validMcnts.size(); i++) {
            byte[] sec = validMcnts.get(i);
            if (!mcntTableNonEmpty(sec, HostKeybindBridge.TBL_KEYBIND)) {
                continue;
            }
            try {
                List<HostKeybindBridge.KeybindSpec> part = HostKeybindBridge.decodeTableFromMcnt(sec);
                for (int j = 0; j < part.size(); j++) {
                    HostKeybindBridge.KeybindSpec spec = part.get(j);
                    if (spec == null || spec.translationKey == null || spec.translationKey.isEmpty()) {
                        continue;
                    }
                    if (!merged.containsKey(spec.translationKey)) {
                        merged.put(spec.translationKey, spec);
                    }
                }
            } catch (IllegalArgumentException e) {
                if (diag != null) {
                    diag.warn(errCode, "Invalid MCNT keybind table: " + e.getMessage());
                }
            }
        }
        return merged.isEmpty()
            ? Collections.<HostKeybindBridge.KeybindSpec>emptyList()
            : Collections.unmodifiableList(new ArrayList<HostKeybindBridge.KeybindSpec>(merged.values()));
    }

    static Map<String, Object> indexRegisteredEntitiesById() {
        ProxyEntityFactory.RegisteredEntity[] reg = ProxyEntityFactory.registeredEntities();
        if (reg.length == 0) {
            return Collections.emptyMap();
        }
        Map<String, Object> byId = new HashMap<String, Object>(reg.length * 2);
        for (int i = 0; i < reg.length; i++) {
            ProxyEntityFactory.RegisteredEntity re = reg[i];
            if (re != null && re.id != null && re.entityType != null) {
                String norm = normalizeContentId(re.id);
                if (norm != null) {
                    byId.put(norm, re.entityType);
                }
            }
        }
        return byId;
    }

    static Object findRegisteredEntityTypeByDefId(int defId) {
        ProxyEntityFactory.RegisteredEntity[] reg = ProxyEntityFactory.registeredEntities();
        for (int i = 0; i < reg.length; i++) {
            ProxyEntityFactory.RegisteredEntity re = reg[i];
            if (re != null && re.def != null && re.def.defId == defId && re.entityType != null) {
                return re.entityType;
            }
        }
        return null;
    }

    static Map<String, Object> indexRegisteredEffectsById() {
        ProxyEntityFactory.RegisteredEffect[] reg = ProxyEntityFactory.registeredEffects();
        if (reg.length == 0) {
            return Collections.emptyMap();
        }
        Map<String, Object> byId = new HashMap<String, Object>(reg.length * 2);
        for (int i = 0; i < reg.length; i++) {
            ProxyEntityFactory.RegisteredEffect re = reg[i];
            if (re != null && re.id != null && re.effect != null) {
                String norm = normalizeContentId(re.id);
                if (norm != null) {
                    byId.put(norm, re.effect);
                }
            }
        }
        return byId;
    }

    private static final ClassValue<Optional<Field>> PROXY_DEF_ID_FIELDS = new ClassValue<Optional<Field>>() {
        @Override
        protected Optional<Field> computeValue(Class<?> type) {
            try {
                Field f = type.getField(ProxyBlockFactory.FIELD_DEF_ID);
                if (f.getType() == int.class && !Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    return Optional.of(f);
                }
            } catch (NoSuchFieldException | SecurityException e) {
                return Optional.empty();
            }
            return Optional.empty();
        }
    };

    /** Reads a generated proxy block's public 0-based {@code int marrowDefId} field, or {@code -1} if absent. */
    static int readProxyDefIdField(Object blockOrState) {
        if (blockOrState == null) {
            return -1;
        }
        Optional<Field> opt = PROXY_DEF_ID_FIELDS.get(blockOrState.getClass());
        if (!opt.isPresent()) {
            return -1;
        }
        try {
            int val = opt.get().getInt(blockOrState);
            return val >= 0 ? val : -1;
        } catch (IllegalAccessException e) {
            return -1;
        }
    }

    private static int classifyGbufferRenderType(Object renderTypeOrName, boolean shadowPass) {
        String name = (renderTypeOrName instanceof String) ? (String) renderTypeOrName : String.valueOf(renderTypeOrName);
        int stage = ShaderGbufferBridge.classifyRenderTypeName(name, shadowPass);
        if (stage == ShaderGbufferBridge.STAGE_NONE && "OPAQUE".equalsIgnoreCase(name.trim())) {
            return shadowPass
                ? ShaderGbufferBridge.STAGE_SHADOW_SOLID
                : ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN;
        }
        return stage;
    }

    private static final class BridgeAdapter
        implements MarrowBridge.Dispatcher, MarrowBridge.Hooks17, MarrowBridge.GbufferListener, MarrowBridge.ErrorSink {
        private final HostCoreRuntime rt;

        BridgeAdapter(HostCoreRuntime rt) {
            this.rt = rt;
        }

        void install() {
            MarrowBridge.errorSink = this;
            MarrowBridge.dispatcher = this;
            MarrowBridge.hooks17 = this;
            if (rt.gbufferBridge.isEnabled()) {
                MarrowBridge.setGbufferListener(this);
            }
            setGbufferInterceptActive(
                !rt.shutdownDone && !rt.pendingShaderDisable
                    && rt.gbufferBridge.isEnabled() && rt.gbufferBridge.isInterceptActive());
        }

        void setGbufferEnabled(boolean enabled) {
            if (enabled) {
                MarrowBridge.setGbufferListener(this);
            } else {
                setGbufferInterceptActive(false);
                if (MarrowBridge.gbufferListener == this) {
                    MarrowBridge.setGbufferListener(null);
                }
            }
        }

        void uninstall() {
            MarrowBridge.gbufferInterceptActive = false;
            if (MarrowBridge.gbufferListener == this) {
                MarrowBridge.setGbufferListener(null);
            }
            if (MarrowBridge.dispatcher == this) {
                MarrowBridge.dispatcher = null;
            }
            if (MarrowBridge.hooks17 == this) {
                MarrowBridge.hooks17 = null;
            }
            if (MarrowBridge.errorSink == this) {
                MarrowBridge.errorSink = null;
            }
            MarrowBridge.packetArenaAddr = 0L;
            MarrowBridge.activeHooksMask = 0L;
            MarrowBridge.suppressVanillaClouds = false;
            MarrowBridge.setRightExclusionX(0);
        }

        static void setSuppressVanillaClouds(boolean suppress) {
            if (MarrowBridge.suppressVanillaClouds != suppress) {
                MarrowBridge.suppressVanillaClouds = suppress;
            }
        }

        static void setShaderDisableOldLighting(boolean disable) {
            if (MarrowBridge.isShaderDisableOldLighting() != disable) {
                MarrowBridge.setShaderDisableOldLighting(disable);
            }
        }

        static boolean isSuppressVanillaClouds() {
            return MarrowBridge.suppressVanillaClouds;
        }

        static void setGbufferInterceptActive(boolean active) {
            if (MarrowBridge.gbufferInterceptActive != active) {
                MarrowBridge.gbufferInterceptActive = active;
            }
        }

        @Override
        public void onGbufferPhase(int stage, boolean enter) {
            rt.onShaderGbufferStage(enter ? stage : ShaderGbufferBridge.STAGE_NONE);
        }

        @Override
        public void onGbufferRenderType(Object renderTypeOrName, boolean enter) {
            if (renderTypeOrName == null) {
                return;
            }
            String renderTypeName = String.valueOf(renderTypeOrName);
            int stage = classifyGbufferRenderType(renderTypeName, rt.gbufferBridge.isInShadowPass());
            if (stage == ShaderGbufferBridge.STAGE_NONE) {
                return;
            }
            if (enter) {
                if (rt.gbufferBridge.isEnabled()) {
                    rt.gbufferBridge.setAlphaTestRef(ShaderGbufferBridge.defaultAlphaTestRef(renderTypeName));
                }
                rt.onShaderGbufferStage(stage, ShaderGbufferBridge.renderStageForRenderType(renderTypeName, stage));
            } else {
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
            }
        }

        @Override
        public void onShadowPass121(
            Object levelRenderer,
            Object renderType,
            double camX,
            double camY,
            double camZ,
            Object modelView,
            Object projection
        ) {
            ShadowPass121Hook hook = rt.shadowPass121Hook;
            if (hook != null) {
                boolean enableForShadow = rt.bridgeInstalled
                    && !rt.shutdownDone
                    && !rt.pendingShaderDisable
                    && rt.gbufferBridge.isEnabled()
                    && ShaderShadowPassDriver.hasShadowProgram(rt.gbufferBridge);
                if (enableForShadow) {
                    setGbufferInterceptActive(true);
                }
                try {
                    hook.onBeforeTerrainDraw(levelRenderer, renderType, camX, camY, camZ, modelView, projection);
                } finally {
                    rt.syncGbufferInterceptActive();
                }
            }
        }

        @Override
        public int onGlUseProgram(int program) {
            return rt.onGlUseProgram(program);
        }

        @Override
        public int onGlBindFramebuffer(int target, int fbo) {
            return rt.onGlBindFramebuffer(target, fbo);
        }

        @Override
        public void onModelReloadBegin() {
            rt.beginResourceReload();
        }

        static void publishAddresses(
            long frameAddr, DualSpscRing.DualDomainRings rings, long packetArenaAddr, long activeMask
        ) {
            MarrowBridge.frameAddr = frameAddr;
            MarrowBridge.eventRingAddr = 0L;
            MarrowBridge.cmdRingAddr = 0L;
            MarrowBridge.clientEventRingAddr = rings.clientEvent.address();
            MarrowBridge.serverEventRingAddr = rings.serverEvent.address();
            MarrowBridge.clientCmdRingAddr = rings.clientCmd.address();
            MarrowBridge.serverCmdRingAddr = rings.serverCmd.address();
            MarrowBridge.diagRingAddr = rings.diag.address();
            MarrowBridge.packetArenaAddr = packetArenaAddr;
            MarrowBridge.activeHooksMask = activeMask;
        }

        static void syncMask(long mask) {
            MarrowBridge.activeHooksMask = mask;
        }

        static void syncFogAndMask(int fogRgba, long mask) {
            MarrowBridge.fogOverrideRgba = fogRgba;
            MarrowBridge.activeHooksMask = mask;
        }

        static void setRightExclusionX(int x) {
            MarrowBridge.setRightExclusionX(x);
        }

        static void beginVesselReload() {
            VesselRuntime.beginReload();
        }

        static void endVesselReload() {
            VesselRuntime.endReload();
        }

        @Override
        public void onHookError(String hook, Throwable error) {
            rt.diagRing.error("BRIDGE_" + (hook == null ? "UNKNOWN" : hook), String.valueOf(error));
        }

        @Override
        public int onHook(long hookBit) {
            return rt.dispatchIfActive(hookBit);
        }

        @Override
        public void onInit(Object mc, int versionTag) {
            if (mc != null) {
                rt.lastClientInstance = mc;
                if (rt.gbufferBridge.isEnabled()) {
                    rt.gbufferGl.ensureBound(mc);
                }
            }
            if (rt.backend.isBound() && !rt.initialized) {
                rt.init(0L);
            }
        }

        @Override
        public void onTick(Object mc, int versionTag) {
            rt.onClientTick(mc, versionTag);
        }

        @Override
        public void onShutdown(Object mc) {
            rt.shutdown();
        }

        @Override
        public void onResize(Object target, int w, int h) {
            rt.onResize(target, w, h);
        }

        @Override
        public void onFrameBegin(Object mc) {
            rt.onFrameBegin(mc);
        }

        @Override
        public void onFrameEnd(Object mc) {
            rt.onFrameEnd(mc);
        }

        @Override
        public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {
            rt.onWorldPost(target, mv, proj, versionTag);
        }

        @Override
        public void onHud(Object target, float partialTick, int versionTag) {
            rt.onHud2d(target, partialTick, versionTag);
        }

        @Override
        public void onServerTick(Object server) {
            rt.onServerTick(server);
        }

        private void ensureServerReady() {
            if (rt.dedicatedServer && !rt.initialized) {
                rt.ensureServerInitialized();
            }
        }

        @Override
        public void onPlayerJoin(Object player) {
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
        }

        @Override
        public void onPlayerLeave(Object player) {
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE);
        }

        @Override
        public void onNetC2S(Object packet) {
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_NET_C2S);
        }

        @Override
        public void onDestroyBlockTail(int versionTag) {
            rt.exitPlayerDestroyScope();
        }

        @Override
        public void onBeforeWorldLoad(Object server, int versionTag) {
            rt.onBeforeWorldLoad();
        }

        @Override
        public void onRegisterContent(int tag) {
            rt.ensureContentLoaded();
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
        }

        @Override
        public boolean onCommandExecVeto(Object source, String command) {
            ensureServerReady();
            return rt.dispatchCommandExec(0L, command);
        }

        @Override
        public void onWorldEvent(int hookBitIdx, Object server, int tag) {
            if (hookBitIdx == 25) {
                rt.onWorldLoad(server);
            } else if (hookBitIdx == 26) {
                rt.onWorldSave();
            } else {
                ensureServerReady();
                rt.dispatchIfActive(1L << (hookBitIdx & 63));
            }
        }

        @Override
        public byte[] queryAsset(long pathHash) {
            return rt.queryBytes(HostAbi.QUERY_ASSET_BYTES, pathHash);
        }

        @Override
        public byte[] queryClotSection(long sectionId) {
            return rt.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectionId);
        }

        @Override
        public double[] getBlockShapeBox(int defId) {
            double[][] boxes = rt.shapeReader.lookupOutline(defId, Msh2ShapeReader.STATE_DEFAULT);
            if (boxes != null && boxes.length > 0 && boxes[0] != null && boxes[0].length >= 6) {
                double[] b = boxes[0];
                return new double[] {
                    b[0] * 16.0d, b[1] * 16.0d, b[2] * 16.0d,
                    b[3] * 16.0d, b[4] * 16.0d, b[5] * 16.0d
                };
            }
            return null;
        }

        @Override
        public void onReloadResources(Object resourceManager, Object packList) {
            rt.endResourceReload();
        }

        @Override
        public void onRegisterBlocks(ClassLoader loader) {
            rt.ensureContentLoaded();
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
        }

        @Override
        public void onRegisterItems(ClassLoader loader) {
            rt.ensureContentLoaded();
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
        }

        @Override
        public void onWorldPre(Object entityRenderer, float partialTick) {
            rt.dispatchIfActive(HostAbi.HOOK_WORLD_GBUFFER);
        }

        @Override
        public void onFogColor(Object entityRenderer, int rgba) {
            // Fog override color is published directly to MarrowBridge.fogOverrideRgba.
        }

        @Override
        public void onBeforeDisplayCreate() {
            rt.diagRing.info("MC17_DISPLAY", "Before 1.7.10 Display.create");
        }

        @Override
        public void onChunkLoad(Object chunk) {
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_CHUNK_LOAD);
        }

        @Override
        public void onChunkUnload(Object chunk) {
            ensureServerReady();
            rt.dispatchIfActive(HostAbi.HOOK_CHUNK_UNLOAD);
        }

        @Override
        public int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) {
            return rt.onBlockEvent(
                false, false, WorldEventGate.EV_BLOCK_INTERACT, 0L, 0, x, y, z, face, null, 0, false, stack
            );
        }
    }

    /**
     * Pure Java 8 streaming reader and BLAKE3-256 verifier for {@code .clot} v1 images,
     * matching {@code packages/core/pack/lib.blood}.
     */
    static final class ClotReader {
        private ClotReader() {}

        static final class SectionBound {
            final long offset;
            final long elemCount;
            final long byteLen;

            SectionBound(long offset, long elemCount, long byteLen) {
                this.offset = offset;
                this.elemCount = elemCount;
                this.byteLen = byteLen;
            }
        }

        static byte[] readSection(Path clotPath, int sectIdx) throws IOException {
            if (sectIdx < 0 || sectIdx >= CLOT_MAX_SECTIONS) {
                throw new IllegalArgumentException("Invalid clot section index: " + sectIdx);
            }
            try (RandomAccessFile raf = new RandomAccessFile(clotPath.toFile(), "r")) {
                byte[] hdr = readAndVerifyHeader(raf);
                SectionBound bound = sectionBound(hdr, sectIdx);
                if (bound == null) {
                    return null;
                }
                if (bound.byteLen > MAX_QUERY_BYTES) {
                    throw new IllegalArgumentException("Clot section " + sectIdx + " exceeds 64 MiB: " + bound.byteLen);
                }
                return readFullyAt(raf, bound.offset, (int) bound.byteLen);
            }
        }

        static byte[] readBinSubtable(Path clotPath, int fourcc) throws IOException {
            try (RandomAccessFile raf = new RandomAccessFile(clotPath.toFile(), "r")) {
                byte[] hdr = readAndVerifyHeader(raf);
                SectionBound bound = sectionBound(hdr, SECT_BIN_TABLES);
                if (bound == null || bound.byteLen < 16L) {
                    return null;
                }
                byte[] head16 = readFullyAt(raf, bound.offset, 16);
                long count = Integer.toUnsignedLong(Xxh64.le32(head16, 0));
                if (count == 0L || count > CLOT_MAX_BIN_ENTRIES || count * 16L > bound.byteLen - 16L) {
                    return null;
                }
                byte[] dir = readFullyAt(raf, bound.offset + 16L, (int) (count * 16L));
                for (int i = 0; i < (int) count; i++) {
                    int e = i * 16;
                    if (Xxh64.le32(dir, e) == fourcc) {
                        long off = Integer.toUnsignedLong(Xxh64.le32(dir, e + 4));
                        long len = Integer.toUnsignedLong(Xxh64.le32(dir, e + 8));
                        if (off <= bound.byteLen && len <= bound.byteLen - off && len <= MAX_QUERY_BYTES) {
                            return readFullyAt(raf, bound.offset + off, (int) len);
                        }
                        return null;
                    }
                }
                return null;
            }
        }

        static byte[] readClassPatch(Path clotPath, String entryName) throws IOException {
            long targetHash = Xxh64.hash(entryName, 0L);
            try (RandomAccessFile raf = new RandomAccessFile(clotPath.toFile(), "r")) {
                byte[] hdr = readAndVerifyHeader(raf);
                SectionBound patchBound = sectionBound(hdr, SECT_CLASS_PATCHES);
                SectionBound arenaBound = sectionBound(hdr, SECT_DATA_ARENA);
                if (patchBound == null || arenaBound == null || patchBound.elemCount == 0L) {
                    return null;
                }
                long n = patchBound.elemCount;
                if (n > Integer.MAX_VALUE / CLOT_PATCH_STRIDE || n * CLOT_PATCH_STRIDE != patchBound.byteLen) {
                    throw new IllegalArgumentException("Malformed SECT_CLASS_PATCHES size");
                }
                if (patchBound.byteLen > MAX_QUERY_BYTES) {
                    throw new IllegalArgumentException("SECT_CLASS_PATCHES exceeds 64 MiB");
                }
                byte[] sec = readFullyAt(raf, patchBound.offset, (int) patchBound.byteLen);
                int count = (int) n;
                int lo = 0;
                int hi = count;
                while (lo < hi) {
                    int mid = lo + ((hi - lo) >>> 1);
                    long h = Xxh64.le64(sec, mid * 8);
                    if (Long.compareUnsigned(h, targetHash) < 0) {
                        lo = mid + 1;
                    } else {
                        hi = mid;
                    }
                }
                if (lo >= count || Xxh64.le64(sec, lo * 8) != targetHash) {
                    return null;
                }
                long dataOff = Xxh64.le64(sec, 8 * count + lo * 8);
                long dataLen = Integer.toUnsignedLong(Xxh64.le32(sec, 24 * count + lo * 4));
                if (Long.compareUnsigned(dataOff, arenaBound.byteLen) > 0
                    || Long.compareUnsigned(dataLen, arenaBound.byteLen - dataOff) > 0
                    || dataLen > MAX_QUERY_BYTES) {
                    throw new IllegalArgumentException("Class patch arena slice out of bounds");
                }
                return readFullyAt(raf, arenaBound.offset + dataOff, (int) dataLen);
            }
        }

        private static byte[] readAndVerifyHeader(RandomAccessFile raf) throws IOException {
            long fileLen = raf.length();
            if (fileLen < CLOT_HEADER_AND_DIR_BYTES) {
                throw new IllegalArgumentException("Clot truncated: " + fileLen + " bytes");
            }
            byte[] hdr = readFullyAt(raf, 0L, CLOT_HEADER_AND_DIR_BYTES);
            for (int i = 0; i < CLOT_MAGIC.length; i++) {
                if (hdr[i] != CLOT_MAGIC[i]) {
                    throw new IllegalArgumentException("Clot bad magic at byte " + i);
                }
            }
            int version = Xxh64.le32(hdr, 8);
            if (version != CLOT_FORMAT_VERSION) {
                throw new IllegalArgumentException("Clot unsupported version: " + version);
            }
            long total = Xxh64.le64(hdr, 16);
            if (total < CLOT_HEADER_AND_DIR_BYTES || (total & 63L) != 0L || total > fileLen) {
                throw new IllegalArgumentException("Clot invalid total length: " + total + " (file=" + fileLen + ")");
            }
            int sectCount = Xxh64.le32(hdr, 28);
            if (sectCount < CLOT_MIN_SECTIONS || sectCount > CLOT_MAX_SECTIONS) {
                throw new IllegalArgumentException("Clot invalid section count: " + sectCount);
            }
            Blake3.Hasher hasher = new Blake3.Hasher();
            hasher.update(hdr, 0, 32);
            hasher.update(hdr, CLOT_HEADER_BYTES, CLOT_HEADER_AND_DIR_BYTES - CLOT_HEADER_BYTES);
            long remaining = total - CLOT_HEADER_AND_DIR_BYTES;
            byte[] buf = new byte[16384];
            while (remaining > 0L) {
                int want = (int) Math.min(buf.length, remaining);
                raf.readFully(buf, 0, want);
                hasher.update(buf, 0, want);
                remaining -= want;
            }
            byte[] digest = hasher.digest();
            if (!Blake3.constantTimeEquals(digest, 0, hdr, 32, Blake3.DIGEST_LEN)) {
                throw new IllegalArgumentException("Clot BLAKE3-256 digest mismatch");
            }
            return hdr;
        }

        private static SectionBound sectionBound(byte[] hdr, int sectIdx) {
            int sectCount = Xxh64.le32(hdr, 28);
            if (sectIdx < 0 || sectIdx >= sectCount) {
                return null;
            }
            long total = Xxh64.le64(hdr, 16);
            int base = CLOT_HEADER_BYTES + sectIdx * 16;
            long offGranules = Integer.toUnsignedLong(Xxh64.le32(hdr, base));
            long elemCount = Integer.toUnsignedLong(Xxh64.le32(hdr, base + 4));
            long byteLen = Xxh64.le64(hdr, base + 8);
            if (byteLen == 0L) {
                return null;
            }
            long off = offGranules << 6;
            if (off < CLOT_HEADER_AND_DIR_BYTES || off > total || Long.compareUnsigned(byteLen, total - off) > 0) {
                throw new IllegalArgumentException("Clot section " + sectIdx + " out of bounds");
            }
            return new SectionBound(off, elemCount, byteLen);
        }

        private static byte[] readFullyAt(RandomAccessFile raf, long offset, int len) throws IOException {
            byte[] out = new byte[len];
            if (len > 0) {
                raf.seek(offset);
                raf.readFully(out, 0, len);
            }
            return out;
        }
    }
}